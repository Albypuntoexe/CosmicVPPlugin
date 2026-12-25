package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.generator.DiagramPlanner.ActorBox;
import com.cosmic.vpplugin.generator.DiagramPlanner.Box;
import com.cosmic.vpplugin.generator.DiagramPlanner.Link;
import com.cosmic.vpplugin.generator.DiagramPlanner.LinkKind;
import com.cosmic.vpplugin.generator.DiagramPlanner.NoteBox;
import com.cosmic.vpplugin.generator.DiagramPlanner.PackageBox;
import com.cosmic.vpplugin.generator.DiagramPlanner.Plan;
import com.cosmic.vpplugin.generator.DiagramPlanner.Structure;
import com.cosmic.vpplugin.generator.DiagramPlanner.UcBox;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.ExtendRelation;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.VpModelLookup;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.DiagramManager;
import com.vp.plugin.diagram.ICaptionUIModel;
import com.vp.plugin.diagram.IDiagramElement;
import com.vp.plugin.diagram.IShapeUIModel;
import com.vp.plugin.diagram.IDiagramUIModel;
import com.vp.plugin.diagram.IPackageDiagramUIModel;
import com.vp.plugin.diagram.IUseCaseDiagramUIModel;
import com.vp.plugin.diagram.format.IFillColor;
import com.vp.plugin.diagram.format.IShapeUIModelFillColor;
import com.vp.plugin.diagram.shape.ISystemUIModel;
import com.vp.plugin.diagram.shape.IUseCaseUIModel;
import com.vp.plugin.model.IActor;
import com.vp.plugin.model.IAnchor;
import com.vp.plugin.model.IAssociation;
import com.vp.plugin.model.IExtend;
import com.vp.plugin.model.IExtensionPoint;
import com.vp.plugin.model.IGeneralization;
import com.vp.plugin.model.IInclude;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.INOTE;
import com.vp.plugin.model.IPackage;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.ISystem;
import com.vp.plugin.model.IUseCase;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.awt.Point;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Traduce il modello COSMIC in Use Case Diagram reali di Visual Paradigm.
 *
 * <h3>v7.4 - Prima il piano, poi il disegno (causa e rimedio delle etichette "volanti")</h3>
 * Fino alla v7.3 il generatore disegnava in modo incrementale: forme su una griglia provvisoria, connettori creati subito (VP fissava
 * l'etichetta {@code <<include>>}/{@code <<extend>>} su quella geometria), poi un layout finale spostava le forme e le etichette restavano
 * dove erano nate. Dalla v7.4 il lavoro e' diviso: prima il piano completo, poi il disegno in posizione definitiva.
 *
 * <h3>v8.2 - Disegno progressivo con geometria definitiva (P-8.1.5)</h3>
 * Dalla v7.4 alla v8.1 tutti i diagrammi si disegnavano in {@link #finish}, a fine analisi (pagine vuote durante l'analisi, un blocco unico
 * sull'EDT alla fine). La struttura che serve al piano viene pero' dal DOCUMENTO, non dalla misura. Ora:
 * <ol>
 *   <li>{@link #appendUseCase} registra nel MODEL ogni use case del documento, misurato o no (scheletro), poi lo stesso use case misurato.</li>
 *   <li>{@link #planDiagrams} pianifica tutti i diagrammi con {@link DiagramPlanner} (puro Java, deterministico, verificato dai test);
 *       {@link #drawDiagram} ne disegna UNO per chiamata (System, package dai padri, use case, attori, note; poi apre il diagramma e SOLO
 *       ALLA FINE crea i connettori, con l'etichetta calcolata subito da VP, {@code resetCaption}, dalla v9.4); {@link #completeDrawing}
 *       fissa master view ed extension point. Il servizio chiama i tre passi all'inizio dell'analisi, ciascuno in un proprio task sull'EDT.</li>
 *   <li>Durante la misura cambiano solo stereotipo e tagged value delle forme ({@link VisualFeedbackApplier#applyToUseCase}).</li>
 *   <li>{@link #finish} (fine analisi o interruzione) ripianifica sul modello finale e ridisegna da capo solo i diagrammi il cui piano e'
 *       cambiato. Nessuna forma viene mai spostata dopo i connettori.</li>
 * </ol>
 *
 * <h3>v9.0 - Regole UML (OMG UML 2.5.1; vedi CLAUDE.md §4 per le citazioni complete)</h3>
 * <ul>
 *   <li><b>Subject</b>: un solo {@code ISystem} ("Albergate") alla radice; ogni use case diagram ne mostra una vista con dentro solo ellissi
 *       di use case [18.1.4, p. 641]. Su VP il subject di uno use case si esprime solo disegnandolo dentro il System.</li>
 *   <li><b>Proprieta'</b>: package di sottosistema (titolo 1 del documento) &gt; package d'area (titolo 2) &gt; use case; gli use case di un
 *       titolo 2 che e' esso stesso lo use case stanno nel package del sottosistema. "UseCases need not be owned by their subject"
 *       [18.1.5, p. 645]. Quando VP riassegna il genitore a una forma entrata nel System, {@link #settleOwnership} lo ripristina.</li>
 *   <li><b>Nessun package dentro il subject</b> (fino alla v8.5 si'): la proprieta' si vede nel package diagram d'insieme e nell'intestazione
 *       del diagramma [12.2.4, p. 248; Annex A, p. 683].</li>
 *   <li><b>Associazioni</b> attore - use case solo per gli FP (C3); mai attore - package [18.2.1.4, p. 647].</li>
 *   <li><b>{@code <<extend>>}</b>: {@code from} = base, {@code to} = estensione su VP; extension point col nome dell'estensione [18.2.2.4-18.2.2.5,
 *       p. 648]; condizione nel modello ({@code IExtend.setCondition}) e nota "condition: {...} / extension point: ..." sulla freccia
 *       [18.1.4, p. 642].</li>
 *   <li><b>Nessun {@code <<CFP:0>>}</b> e nessuna etichetta di misura sulle viste ausiliarie (vedi
 *       {@link VisualFeedbackApplier#hideMeasurementOnAuxiliaryViews}; [12.3.4, p. 263]: "A tool can choose whether it will display Stereotypes or not").</li>
 * </ul>
 *
 * <h3>Idempotenza</h3>
 * Ogni elemento MODEL si riconcilia con quello che c'e' gia' su VP (id del modello precedente, intestazione "[id]" della descrizione, nome
 * sotto il genitore). I diagrammi gestiti dal plugin si riusano e il loro CONTENUTO grafico si ridisegna da capo (le viste si eliminano con
 * {@code deleteViewOnly()}: il modello resta intatto), cosi' un rilancio produce esattamente lo stesso disegno, senza doppioni.
 *
 * TUTTI i metodi pubblici vanno invocati sul thread grafico (EDT): l'Open API di VP non e' thread-safe.
 */
public final class UseCaseDiagramGenerator {

    /** Nome del package globale degli attori. */
    public static final String ACTORS_PACKAGE_NAME = "Actors";

    /**
     * Orientamento di {@code IGeneralization} nel MODEL di VP. {@code true}: {@code from} = PADRE, {@code to} = FIGLIO, come in
     * {@code IExtend} dove {@code from} e' il lato della punta. Unico punto in cui l'orientamento e' deciso ({@link #generalization}).
     */
    static final boolean GENERALIZATION_FROM_IS_PARENT = true;

    /** Nome (marcatore) delle note di condizione create dal plugin: al rilancio si riconoscono e si ricreano. */
    static final String CONDITION_NOTE_NAME = "cosmic-extend-condition";

    /** Nomi segnaposto che VP assegna da solo a un extension point appena creato: non devono mai restare nel modello. */
    private static final java.util.regex.Pattern PLACEHOLDER_EP = java.util.regex.Pattern.compile(
            "(?i)^\\s*extension\\s*[-_ ]?\\s*points?\\s*\\d*\\s*$");


    private final DiagramManager diagramManager = ApplicationManager.instance().getDiagramManager();

    private Consumer<String> logSink = message -> { };

    // ---- stato della sessione ----
    private CosmicJsonModel model;
    private CosmicJsonModel previousModel;
    private ExistingIndex existing;

    /** L'UNICO ISystem del software. */
    private ISystem globalSystem;

    /** Package dei sottosistemi (nome grezzo -&gt; IPackage). */
    private final Map<String, IPackage> subsystemPackages = new HashMap<>();
    /** Package delle aree (areaId -&gt; IPackage). */
    private final Map<String, IPackage> areaPackages = new LinkedHashMap<>();

    /** MODEL: l'UNICO IUseCase per ogni use case (ucId -&gt; elemento). */
    private final Map<String, IUseCase> useCaseElements = new HashMap<>();
    /** ucId -&gt; DTO (in ordine di documento). */
    private final Map<String, UseCase> useCaseDtos = new LinkedHashMap<>();

    /** Package globale "Actors". */
    private IPackage actorsPackage;
    /** MODEL: l'UNICO IActor per nome (chiave = {@link CosmicJsonModel#actorNameKey}). */
    private final Map<String, IActor> actorElements = new HashMap<>();
    private boolean existingActorsScanned;
    private final Set<String> normalizedActors = new HashSet<>();

    /** Relazioni del MODEL create o riusate in questa sessione: "include|base|incluso", "extend|estensione|base", "gen|figlio|padre"... */
    private final Map<String, IModelElement> relationModels = new HashMap<>();
    /** "idBase\0nome" -&gt; IExtensionPoint gia' agganciato allo use case base in questa sessione. */
    private final Map<String, IExtensionPoint> extensionPoints = new HashMap<>();
    /** Ogni {@code <<extend>>} noto: serve a riconciliare gli extension point a fine sessione. */
    private final List<ExtendRecord> extendRecords = new ArrayList<>();

    // ---- contatori per il log ----
    private int actorsCreated;
    private int actorsReused;
    private int reusedPackages;
    private int reusedDiagrams;
    private int reusedUseCases;
    private int reusedRelations;
    private int placeholderPointsFixed;
    private int staleRelationsRemoved;
    private int connectorsCreated;
    private int connectorsFailed;
    /** v7.5 - Etichette di connettore gia' registrate nel log di diagnostica in questa esecuzione. */
    private int captionDiagnostics;
    /**
     * v8.0 (P-7.5.1) - Connettori con etichetta del run, per diagramma: la richiesta di ricalcolo si ripete come ULTIMA operazione del disegno,
     * dopo le note ancorate, gli extension point riconciliati e la proprieta' delle forme ristabilita (tutte modifiche successive alla prima
     * richiesta, che VP potrebbe annullare).
     */
    private final Map<String, List<IDiagramElement>> captionConnectors = new LinkedHashMap<>();
    /** v9.1 (P-9.1.4) - Per ogni diagramma disegnato: collegamento del piano -&gt; connettore su VP, per il confronto finale con il piano. */
    private final Map<String, Map<Link, IDiagramElement>> planConnectors = new LinkedHashMap<>();
    /** v9.3 (P-9.2.2) - Per ogni diagramma disegnato: il piano e le forme (chiave del piano -&gt; vista), per la sistemazione finale. */
    private final Map<String, Plan> drawnPlans = new LinkedHashMap<>();
    private final Map<String, Map<String, IDiagramElement>> planViews = new LinkedHashMap<>();
    /** v9.3 (P-9.2.5) - I punti passati a VP per ogni connettore (gia' nel verso del connettore), per la sistemazione finale. */
    private final Map<IDiagramElement, Point[]> passedPoints = new IdentityHashMap<>();
    /** v8.1 (P-7.5.3) - Ancore create nel run: {nome del diagramma, connettore, segmento pianificato}. */
    private final List<Object[]> anchorConnectors = new ArrayList<>();
    /** v8.0 - Richieste di etichetta del diagramma in costruzione: eseguite dopo le ancore delle note. */
    private final List<Object[]> pendingCaptions = new ArrayList<>();
    private boolean abstractWarned;

    /** Un {@code <<extend>>} e i suoi due use case (base = esteso, extension = estensione) con l'{@code IExtend} del model. */
    private static final class ExtendRecord {
        final IUseCase base;
        final IUseCase extension;
        final IModelElement extendModel;

        ExtendRecord(IUseCase base, IUseCase extension, IModelElement extendModel) {
            this.base = base;
            this.extension = extension;
            this.extendModel = extendModel;
        }
    }

    /** Collega il generatore al log della UI che ha invocato l'analisi. */
    public void setLogSink(Consumer<String> logSink) {
        this.logSink = (logSink != null) ? logSink : (message -> { });
    }

    // ------------------------------------------------------------------
    // Ciclo di vita
    // ------------------------------------------------------------------

    public void begin(String projectName) {
        begin(projectName, null);
    }

    /**
     * Avvia una sessione. {@code previous} e' il modello COSMIC precedente dello stesso progetto (o null): i suoi id VP permettono di
     * riconoscere gli elementi gia' generati anche se rinominati su VP.
     */
    public void begin(String projectName, CosmicJsonModel previous) {
        this.previousModel = previous;
        this.model = null;
        this.existing = null;
        globalSystem = null;
        subsystemPackages.clear();
        areaPackages.clear();
        useCaseElements.clear();
        useCaseDtos.clear();
        actorsPackage = null;
        actorElements.clear();
        existingActorsScanned = false;
        normalizedActors.clear();
        relationModels.clear();
        extensionPoints.clear();
        extendRecords.clear();
        actorsCreated = 0;
        actorsReused = 0;
        reusedPackages = 0;
        reusedDiagrams = 0;
        reusedUseCases = 0;
        reusedRelations = 0;
        placeholderPointsFixed = 0;
        staleRelationsRemoved = 0;
        connectorsCreated = 0;
        connectorsFailed = 0;
        captionDiagnostics = 0;
        captionConnectors.clear();
        planConnectors.clear();
        drawnPlans.clear();
        planViews.clear();
        passedPoints.clear();
        pendingCaptions.clear();
        anchorConnectors.clear();
        pendingPlans.clear();
        pendingDiagrams.clear();
        drawnSignatures.clear();
        drawnDiagrams.clear();
        masterUseCaseViews.clear();
        masterPackageViews.clear();
        firstSystemView = null;
        firstDiagram = null;
        drawnStructure = null;
        drawingCompleted = false;
        abstractWarned = false;
    }

    /**
     * Registra UN use case nel MODELLO di VP: l'unico {@code IUseCase} (riusato o creato) nel package che lo possiede, con nome, descrizione e
     * proprieta' "astratto". Nessuna forma: le forme si disegnano con {@link #planDiagrams} / {@link #drawDiagram}. Si chiama due volte per lo
     * stesso use case (scheletro dal documento, poi use case misurato): la seconda aggiorna lo stesso {@code IUseCase}, mai un doppione.
     * <p>v9.0 (P-8.3.6) - Il proprietario si decide qui, una volta: il package dell'area, oppure il package del sottosistema per lo use case di
     * un'area "inline" ({@link DiagramPlanner#isInlineArea}). Il chiamante registra lo scheletro dopo aver costruito TUTTO il modello, cosi'
     * la regola vede l'area completa. Fino alla v8.5 il package di un'area inline si creava e poi si ritirava.</p>
     */
    public void appendUseCase(CosmicJsonModel model, UseCase uc) {
        FunctionalArea area = model.areaOf(uc);
        if (area == null) {
            throw new IllegalStateException("Lo use case [" + uc.id + "] non appartiene ad alcuna area funzionale del modello.");
        }
        this.model = model;
        ensureGlobalSystem(model);
        IPackage owner = ownerPackageOf(area);

        IUseCase sessionElement = useCaseElements.get(uc.id);      // lo scheletro dal documento, ora sostituito dallo use case misurato
        UseCase sessionDto = useCaseDtos.get(uc.id);
        if (sessionDto != null && sessionDto != uc && uc.diagramId == null) uc.diagramId = sessionDto.diagramId;
        IUseCase ucModel = sessionElement != null ? sessionElement : reuseUseCase(area, owner, uc);
        String description = UseCaseDescription.build(uc);
        if (ucModel != null) {
            if (sessionElement == null) reusedUseCases++;
            if (!Objects.equals(ucModel.getName(), uc.name)) {
                ucModel.setName(uc.name);
            }
            String current = ucModel.getDescription();
            if (current == null || !current.strip().equals(description.strip())) {
                ucModel.setDescription(description);
            }
        } else {
            ucModel = IModelElementFactory.instance().createUseCase();
            ucModel.setName(uc.name);
            ucModel.setDescription(description);
        }
        if (owner != null && !sameId(ucModel.getParent(), owner)) owner.addChild(ucModel);
        markAbstract(ucModel, uc.abstractUc);
        if (!uc.isMeasurable()) {
            VisualFeedbackApplier.clearMeasurementStereotypes(ucModel);   // astratti e frammenti: nessuna misura
        }
        useCaseDtos.put(uc.id, uc);
        useCaseElements.put(uc.id, ucModel);
        uc.vpElementId = ucModel.getId();
    }

    /** v9.0 - Il package che possiede gli use case dell'area: quello del sottosistema per un'area inline, altrimenti quello dell'area. */
    private IPackage ownerPackageOf(FunctionalArea area) {
        if (DiagramPlanner.isInlineArea(area)) {
            IPackage sub = ensureSubsystemPackage(area.subsystem);
            area.vpPackageId = null;
            return sub;
        }
        return ensureAreaPackage(area);
    }

    // ---- v8.2 (P-8.1.5) - disegno progressivo: stato fra la pianificazione, il disegno dei singoli diagrammi e la chiusura ----
    /** Piani da disegnare (in ordine), dal modello costruito sul documento. */
    private final List<Plan> pendingPlans = new ArrayList<>();
    /** Diagrammi gia' preparati su VP per i piani di {@link #pendingPlans} (stesso indice; null se la preparazione e' fallita). */
    private final List<IDiagramUIModel> pendingDiagrams = new ArrayList<>();
    /** Nome del diagramma -&gt; impronta del piano disegnato ({@link DiagramPlanner#signature}). */
    private final Map<String, String> drawnSignatures = new LinkedHashMap<>();
    /** Nome del diagramma -&gt; diagramma di VP disegnato. */
    private final Map<String, IDiagramUIModel> drawnDiagrams = new LinkedHashMap<>();
    private final Map<String, IDiagramElement> masterUseCaseViews = new HashMap<>();
    private final Map<String, IDiagramElement> masterPackageViews = new HashMap<>();
    private IDiagramElement firstSystemView;
    private IDiagramUIModel firstDiagram;
    private Structure drawnStructure;
    private boolean drawingCompleted;
    /** v10.1.4 - false = "Genera i diagrammi: no" nelle impostazioni: solo il modello (use case, attori, relazioni). */
    private boolean drawDiagrams = true;

    public void setDrawDiagrams(boolean draw) {
        drawDiagrams = draw;
    }

    /** Proprieta' e relazioni nel MODELLO, senza diagrammi: servono alla sincronizzazione anche quando non si disegna. */
    private void updateModelOnly(Structure s, List<Plan> plans) {
        settleOwnership(s);
        Set<String> wanted = new HashSet<>();
        ensureUseCaseRelations(s, wanted);
        ensurePlannedAssociations(plans, wanted);
        removeStaleRelations(wanted);
    }

    /**
     * v8.2 (P-8.1.5) - Prima fase del disegno, sul modello costruito dal DOCUMENTO (tutti gli use case gia' registrati con
     * {@link #appendUseCase}, misurati o no): sistema il MODEL (proprieta' dei package, relazioni, extension point, associazioni del piano),
     * chiede a {@link DiagramPlanner} la geometria definitiva di tutti i diagrammi e li prepara su VP (riusati e svuotati, o creati), senza
     * ancora disegnare. Il disegno vero e' {@link #drawDiagram}, un diagramma per chiamata, cosi' fra due diagrammi l'EDT e' libero.
     *
     * @return quanti diagrammi ci sono da disegnare
     */
    public int planDiagrams() {
        pendingPlans.clear();
        pendingDiagrams.clear();
        drawingCompleted = false;
        if (model == null || useCaseDtos.isEmpty()) {
            logSink.accept("Nessuno use case da disegnare.");
            return 0;
        }
        drawnStructure = DiagramPlanner.analyze(model);
        logExtendingFragments(drawnStructure);
        if (!drawDiagrams) {
            updateModelOnly(drawnStructure, DiagramPlanner.planAll(model));
            return 0;
        }
        settleOwnership(drawnStructure);
        List<Plan> plans = DiagramPlanner.planAll(model);
        Set<String> wanted = new HashSet<>();
        ensureUseCaseRelations(drawnStructure, wanted);
        ensurePlannedAssociations(plans, wanted);
        removeStaleRelations(wanted);
        for (Plan plan : plans) {
            pendingPlans.add(plan);
            pendingDiagrams.add(prepareDiagram(plan));
        }
        return pendingPlans.size();
    }

    /**
     * v9.1 (P-9.1.7) - Segnala gli use case che il documento dichiara insieme come frammento incluso e come estensione di un altro use case
     * (Albergate: Reserve rooms, incluso da Book a room ed estensione di Search for available rooms; Select customer, incluso da Reserve
     * rooms ed estensione di View customer details). Scelta di progetto (SPECIFICA U6): un frammento non e' un processo funzionale e si esegue
     * dentro chi lo include (C3), quindi dichiararlo anche estensione di un altro use case e' un'incoerenza del documento; OMG non vieta che
     * uno use case sia insieme incluso ed estensione (revisione delle fonti del 2026-12-15). v9.2: tolta l'attribuzione a OMG di "include =
     * sempre" (18.1.3.3 dice solo "executed at a single location") ed "extend = sotto condizione" (senza vincolo l'extend e' incondizionato,
     * 18.2.2.4, p. 647). La
     * relazione si disegna comunque, perche' e' il documento a dichiararla (regola U6 A); la riga dice al lettore dove il documento e'
     * incoerente. Non e' una {@code <<Violation>>}: quella classifica i processi che violano la regola minima COSMIC, non i difetti del documento.
     */
    private void logExtendingFragments(DiagramPlanner.Structure s) {
        List<String> out = new ArrayList<>();
        for (DiagramPlanner.Rel r : s.relations) {
            if (r.kind != LinkKind.EXTEND) continue;
            UseCase ext = s.useCases.get(r.downstream);
            UseCase base = s.useCases.get(r.upstream);
            List<String> includers = DiagramPlanner.conflictingIncluders(s, r);
            if (base == null || includers.isEmpty()) continue;
            out.add("[" + ext.id + "] " + ext.name + ": incluso da " + includers + " ed estensione di " + base.name);
        }
        if (!out.isEmpty()) {
            logSink.accept("ATTENZIONE: " + out.size() + " use case dichiarati dal documento sia come frammento incluso sia come estensione "
                    + "(frammento = eseguito dentro chi lo include; relazioni disegnate come dichiarate, decide l'ingegnere): " + out + ".");
        }
    }

    /** Il nome del diagramma pianificato {@code i}, per il log. */
    public String plannedName(int i) {
        return i < 0 || i >= pendingPlans.size() ? "" : pendingPlans.get(i).name;
    }

    /** v8.2 (P-8.1.5) - Disegna il diagramma {@code i} pianificato da {@link #planDiagrams} (forme, poi connettori). Solo EDT. */
    public void drawDiagram(int i) {
        if (i < 0 || i >= pendingPlans.size()) return;
        Plan plan = pendingPlans.get(i);
        IDiagramUIModel d = pendingDiagrams.get(i);
        if (d == null) return;
        drawPlan(plan, d, masterUseCaseViews, masterPackageViews);
    }

    /** Disegna UN piano su un diagramma preparato e ne registra l'impronta; un errore lascia il diagramma senza impronta (si ridisegna in finish). */
    private void drawPlan(Plan plan, IDiagramUIModel d, Map<String, IDiagramElement> ucMasters, Map<String, IDiagramElement> pkgMasters) {
        drawnDiagrams.put(plan.name, d);
        drawnSignatures.remove(plan.name);
        try {
            IDiagramElement sys = materialize(plan, d, ucMasters, pkgMasters);
            if (sys != null && (firstSystemView == null || d == firstDiagram)) {
                firstSystemView = sys;
                firstDiagram = d;
            }
            drawnSignatures.put(plan.name, DiagramPlanner.signature(plan));
        } catch (RuntimeException ex) {
            logSink.accept("Diagramma '" + plan.name + "': disegno non completato (" + ex + "); si riprova a fine analisi.");
        }
    }

    /**
     * v8.2 (P-8.1.5) - Chiude la prima fase del disegno: master view (le etichette di misura stanno solo li'), tagged value nascosti sulle
     * altre viste, extension point riconciliati, proprieta' delle forme ristabilita, richiesta di etichetta ripetuta su tutti i connettori,
     * primo diagramma aperto. Da qui in poi, durante la misura, si toccano solo stereotipo e tagged value delle forme
     * ({@link VisualFeedbackApplier#applyToUseCase}): nessuna forma viene spostata.
     */
    public void completeDrawing() {
        if (pendingPlans.isEmpty()) return;
        for (Plan p : pendingPlans) {
            List<String> missing = missingShapes(p);
            if (!missing.isEmpty()) logSink.accept("Verifica del disegno [" + p.name + "] appena disegnato: su VP mancano " + missing + ".");
        }
        for (IDiagramElement v : masterUseCaseViews.values()) toBeMaster(v);
        for (IDiagramElement v : masterPackageViews.values()) toBeMaster(v);
        toBeMaster(firstSystemView);
        for (IUseCase uc : useCaseElements.values()) {
            VisualFeedbackApplier.hideMeasurementOnAuxiliaryViews(uc);
        }
        reconcileExtensionPoints();
        settleOwnership(drawnStructure);              // VP puo' riassegnare il genitore quando una forma entra nel System: si ripristina
        // v8.0 (P-7.5.1) - riconciliazione degli extension point e proprieta' delle forme modificano il MODELLO dopo i connettori: le etichette
        // si ricalcolano su tutti i connettori disegnati. v9.4: calcolo immediato (recomputeCaptions), non piu' la richiesta differita
        recomputeCaptions("fine disegno");
        if (firstDiagram != null) {
            try {
                diagramManager.openDiagram(firstDiagram);
            } catch (RuntimeException ignored) { }
        }
        drawingCompleted = true;
        for (Plan p : pendingPlans) {
            List<String> missing = missingShapes(p);
            if (!missing.isEmpty()) logSink.accept("Verifica del disegno [" + p.name + "] dopo la sistemazione del modello: su VP mancano " + missing + ".");
            logSubjectLayering(p);
        }
        logSink.accept("Diagrammi disegnati dal documento: " + drawnSignatures.size() + "/" + pendingPlans.size() + " ("
                + connectorsCreated + " connettori" + (connectorsFailed > 0 ? ", " + connectorsFailed + " NON creati" : "")
                + "). Durante la misura cambiano solo stereotipo e {cfp = N} degli use case misurati.");
    }

    /**
     * v8.5 (P-8.4.2) - Le forme del piano (use case, package, attori) assenti dal diagramma reale su VP. Si cercano fra tutti gli elementi del
     * diagramma e i loro figli: una forma conta se il suo elemento del modello e' quello pianificato. Vuota se il diagramma e' completo o se
     * l'API non risponde (nessun falso allarme).
     */
    private List<String> missingShapes(Plan plan) {
        List<String> out = new ArrayList<>();
        IDiagramUIModel d = drawnDiagrams.get(plan.name);
        if (d == null) return out;
        Set<String> present = new HashSet<>();
        try {
            Deque<IDiagramElement> todo = new ArrayDeque<>();
            IDiagramElement[] all = d.toDiagramElementArray();
            if (all == null) return out;
            for (IDiagramElement e : all) if (e != null) todo.add(e);
            while (!todo.isEmpty()) {
                IDiagramElement e = todo.poll();
                IModelElement m = e.getModelElement();
                if (m != null && e instanceof IShapeUIModel) present.add(m.getId());
                if (e instanceof IShapeUIModel) {
                    IShapeUIModel[] kids = ((IShapeUIModel) e).toChildArray();
                    if (kids != null) for (IShapeUIModel k : kids) if (k != null) todo.add(k);
                }
            }
        } catch (RuntimeException ex) {
            return out;
        }
        for (UcBox u : plan.useCases) {
            IUseCase um = useCaseElements.get(u.ucId);
            if (um != null && !present.contains(um.getId())) out.add(u.ucId);
        }
        for (PackageBox pb : plan.packages) {
            IPackage pm = packageModelFor(pb.areaId);
            if (pm != null && !present.contains(pm.getId())) out.add("package " + pb.name);
        }
        for (ActorBox ab : plan.actors) {
            IActor am = actorElements.get(CosmicJsonModel.actorNameKey(ab.actor.name));     // sola lettura: nessuna creazione o rinomina
            if (am != null && !present.contains(am.getId())) out.add("attore " + ab.name);
        }
        return out;
    }

    /**
     * Chiude la sessione, a fine analisi o a qualunque interruzione (annullamento, use case consecutivi non misurabili, errore imprevisto).
     * v8.2 (P-8.1.5): i diagrammi sono gia' stati disegnati dal documento ({@link #planDiagrams} / {@link #drawDiagram} /
     * {@link #completeDrawing}); qui si ripianifica sul modello FINALE e si ridisegnano da capo SOLO i diagrammi il cui piano e' cambiato
     * (riga {@code <<Violation>>}, attore ricavato dalla misura, diagramma non disegnato per un errore). Un diagramma ridisegnato viene
     * svuotato e rifatto con la geometria definitiva, connettori per ultimi, come al rilancio dell'analisi: nessuna forma viene spostata dopo
     * i connettori. Se il disegno non e' mai partito (es. {@link #generate}), lo fa tutto qui.
     */
    public void finish() {
        if (model == null || useCaseDtos.isEmpty()) {
            logSink.accept("Nessuno use case da disegnare.");
            return;
        }
        if (!drawDiagrams) {
            updateModelOnly(DiagramPlanner.analyze(model), DiagramPlanner.planAll(model));
            return;
        }
        if (pendingPlans.isEmpty()) {
            int n = planDiagrams();
            for (int i = 0; i < n; i++) drawDiagram(i);
            completeDrawing();
        } else if (!drawingCompleted) {
            completeDrawing();
        }
        Structure structure = DiagramPlanner.analyze(model);
        settleOwnership(structure);
        List<Plan> plans = DiagramPlanner.planAll(model);
        Set<String> wanted = new HashSet<>();
        ensureUseCaseRelations(structure, wanted);
        ensurePlannedAssociations(plans, wanted);
        removeStaleRelations(wanted);
        List<Plan> changed = DiagramPlanner.changedPlans(drawnSignatures, plans);
        // v8.5 (P-8.4.2) - il diagramma reale su VP si confronta con il piano: se mancano forme pianificate (run v8.4, Master data: 4 use case
        // d'ingresso assenti e le loro associazioni nel vuoto) il diagramma si ridisegna ora, a misura conclusa, e si ricontrolla
        for (Plan p : plans) {
            if (changed.contains(p)) continue;
            List<String> missing = missingShapes(p);
            if (!missing.isEmpty()) {
                logSink.accept("Verifica del disegno [" + p.name + "] a fine analisi: su VP mancano " + missing + "; il diagramma si ridisegna.");
                changed.add(p);
            }
        }
        if (!changed.isEmpty()) {
            Map<String, IDiagramElement> ucMasters = new HashMap<>();
            Map<String, IDiagramElement> pkgMasters = new HashMap<>();
            List<String> names = new ArrayList<>();
            for (Plan plan : changed) {
                captionConnectors.remove(plan.name);
                anchorConnectors.removeIf(an -> plan.name.equals(an[0]));
                IDiagramUIModel d = prepareDiagram(plan);
                if (d == null) continue;
                drawPlan(plan, d, ucMasters, pkgMasters);
                names.add(plan.name);
            }
            for (IDiagramElement v : ucMasters.values()) toBeMaster(v);
            for (IDiagramElement v : pkgMasters.values()) toBeMaster(v);
            toBeMaster(firstSystemView);
            masterUseCaseViews.putAll(ucMasters);
            masterPackageViews.putAll(pkgMasters);
            for (IUseCase uc : useCaseElements.values()) {
                VisualFeedbackApplier.hideMeasurementOnAuxiliaryViews(uc);
            }
            reconcileExtensionPoints();
            settleOwnership(structure);
            logSink.accept("Fine analisi: " + names.size() + " diagrammi ridisegnati (piano cambiato con la misura o forme mancanti su VP) " + names
                    + " (gli altri restano come disegnati all'inizio).");
            for (Plan p : changed) {
                logSubjectLayering(p);
                List<String> missing = missingShapes(p);
                logSink.accept("Verifica del disegno [" + p.name + "] dopo il ridisegno: "
                        + (missing.isEmpty() ? "tutte le forme del piano sono su VP." : "su VP mancano ancora " + missing + "."));
            }
        } else {
            logSink.accept("Fine analisi: nessun diagramma da ridisegnare (i piani coincidono con quelli disegnati all'inizio).");
        }
        finalizeDiagrams(structure);
        logAnchorMismatches();
        logOriginDiagnostics();

        int areaDiagrams = 0;
        int subsystemDiagrams = 0;
        int packageDiagrams = 0;
        for (Plan p : plans) {
            if (p.kind == DiagramPlanner.Kind.AREA) areaDiagrams++;
            else if (p.kind == DiagramPlanner.Kind.SUBSYSTEM) subsystemDiagrams++;
            else packageDiagrams++;
        }
        int associations = 0;
        int includes = 0;
        int extendsCount = 0;
        for (Plan p : plans) {
            associations += p.count(LinkKind.ASSOCIATION);
            includes += p.count(LinkKind.INCLUDE);
            extendsCount += p.count(LinkKind.EXTEND);
        }
        logSink.accept("Generati " + plans.size() + " diagrammi (" + packageDiagrams + " package diagram dei package, " + subsystemDiagrams
                + " use case diagram di sottosistema, " + areaDiagrams + " use case diagram di area); gli use case diagram mostrano tutti lo STESSO "
                + "subject \"" + (globalSystem == null ? "" : globalSystem.getName()) + "\"; "
                + useCaseElements.size() + " use case nel modello; connettori: " + associations + " associazioni, " + includes + " <<include>>, "
                + extendsCount + " <<extend>> (" + connectorsCreated + " creati" + (connectorsFailed > 0 ? ", " + connectorsFailed + " NON creati" : "")
                + "). Geometria: pianificatore, forme mai spostate dopo i connettori.");
        logSink.accept("Modello: attori " + actorsCreated + " creati / " + actorsReused + " riusati; riusati " + reusedPackages + " package, "
                + reusedDiagrams + " diagrammi, " + reusedUseCases + " use case, " + reusedRelations + " relazioni"
                + (staleRelationsRemoved > 0 ? "; " + staleRelationsRemoved + " relazioni/associazioni non piu' giustificate dal documento rimosse" : "")
                + (placeholderPointsFixed > 0 ? "; " + placeholderPointsFixed + " extension point segnaposto eliminati" : "")
                + ".");
    }

    /** v8.2 - L'elemento VP (gia' registrato in questa sessione) di uno use case, o null. */
    public IUseCase useCaseElement(String ucId) {
        return useCaseElements.get(ucId);
    }

    /** Scorciatoia "a lotto": begin + appendUseCase per ogni use case + finish. */
    public void generate(CosmicJsonModel model) {
        begin(model.projectName);
        for (UseCase uc : model.allUseCases()) {
            appendUseCase(model, uc);
        }
        finish();
    }

    // ------------------------------------------------------------------
    // MODEL: System, package, use case
    // ------------------------------------------------------------------

    /** v9.2 (P-9.1.12) - Keyword della metaclasse del subject (SPECIFICA U1). */
    static final String SUBJECT_KEYWORD = "component";

    /** L'UNICO ISystem del software (il subject), alla radice del progetto: riusato per id (modello precedente), poi per nome, o creato. */
    private ISystem ensureGlobalSystem(CosmicJsonModel model) {
        if (globalSystem != null) {
            return globalSystem;
        }
        String name = CosmicJsonModel.cleanSystemName(model.systemLabel());
        if (name == null || name.isBlank()) {
            name = model.systemLabel();
        }
        model.systemName = name;
        ISystem sys = null;
        String id = model.vpSystemId != null ? model.vpSystemId : (previousModel == null ? null : previousModel.vpSystemId);
        if (id != null) {
            Object o = VpModelLookup.elementById(index().project, id);
            if (o instanceof ISystem) {
                sys = (ISystem) o;
            }
        }
        if (sys == null) {
            sys = index().findSystem(null, name);
        }
        if (sys == null) {
            sys = IModelElementFactory.instance().createSystem();
            sys.setName(name);
        }
        // v9.2 (P-9.1.12, SPECIFICA U1) - keyword della metaclasse sopra il nome: "In cases where the metaclass of a subject is ambiguous, the
        // keyword corresponding to the notation for the metaclass of Classifier (see 9.2.4) shall be shown in guillemets above the name"
        // [OMG 18.1.4, p. 641]. L'ISystem di VP non dice quale Classifier sia; «component» come nella Figure 18.2 (p. 643). Keyword libera
        // di VP, non uno stereotipo del Profile COSMIC; VP la scrive <<component>> (stesso limite di U8)
        try {
            if (!sys.hasStereotype(SUBJECT_KEYWORD)) sys.addStereotype(SUBJECT_KEYWORD);
        } catch (RuntimeException e) {
            logSink.accept("Subject '" + name + "': keyword <<" + SUBJECT_KEYWORD + ">> non applicata (" + e + ").");
        }
        globalSystem = sys;
        model.vpSystemId = sys.getId();
        return sys;
    }

    /** Nome del package (e del diagramma) di un'area: il NOME dell'area, senza codice. */
    static String areaDisplayName(FunctionalArea area) {
        return area.name == null || area.name.isBlank() ? area.label() : area.name.trim();
    }

    /** Il package dell'area (riusato per id o per nome sotto il sottosistema, altrimenti creato), con il nome dell'area senza codice. */
    private IPackage ensureAreaPackage(FunctionalArea area) {
        IPackage pkg = areaPackages.get(area.id);
        if (pkg != null) {
            return pkg;
        }
        IPackage subsystemPkg = ensureSubsystemPackage(area.subsystem);
        String name = areaDisplayName(area);
        String priorId = priorPackageIdOf(area);
        if (priorId != null) {
            Object o = VpModelLookup.elementById(index().project, priorId);
            if (o instanceof IPackage) {
                pkg = (IPackage) o;
            }
        }
        if (pkg == null) pkg = index().findPackage(subsystemPkg == null ? null : subsystemPkg.getId(), name);
        if (pkg == null) {
            pkg = IModelElementFactory.instance().createPackage();
            pkg.setName(name);
        } else {
            reusedPackages++;
            if (!name.equals(pkg.getName())) {
                pkg.setName(name);
            }
        }
        if (subsystemPkg != null && !sameId(pkg.getParent(), subsystemPkg)) {
            subsystemPkg.addChild(pkg);
        }
        area.vpPackageId = pkg.getId();
        area.vpSystemId = null;
        areaPackages.put(area.id, pkg);
        return pkg;
    }

    /**
     * Il package del sottosistema (titolo 1 del documento), alla radice: riusato per nome o creato. v9.0: il nome e' quello SENZA codice
     * ("Master data", non "GES - Master data"), come per i package d'area e come nel piano del package diagram ({@link
     * DiagramPlanner#subsystemDisplayName}); la chiave della mappa resta il nome grezzo del documento.
     */
    private IPackage ensureSubsystemPackage(String subsystem) {
        if (subsystem == null || subsystem.isBlank()) {
            return null;
        }
        String key = subsystem.trim();
        IPackage pkg = subsystemPackages.get(key);
        if (pkg == null) {
            String name = DiagramPlanner.subsystemDisplayName(key);
            pkg = index().findPackage(null, name);
            if (pkg != null) {
                reusedPackages++;
            } else {
                pkg = IModelElementFactory.instance().createPackage();
                pkg.setName(name);
            }
            subsystemPackages.put(key, pkg);
        }
        return pkg;
    }

    /**
     * Proprieta' nel MODELLO, ripristinata dopo il disegno. Su VP una forma di use case messa dentro il rettangolo del System sposta lo use case
     * DENTRO il System nel modello: VP confonde subject e proprietario, che lo standard distingue ("UseCases need not be owned by their
     * subject", OMG UML 2.5.1, 18.1.5, p. 645). Qui ogni use case torna al package che lo possiede (area, o sottosistema per le aree inline)
     * e ogni package d'area al package del suo sottosistema, come dicono i titoli del documento. Ogni spostamento va nel log.
     */
    private void settleOwnership(Structure s) {
        List<String> moves = new ArrayList<>();
        for (FunctionalArea area : model.functionalAreas()) {
            IPackage sub = ensureSubsystemPackage(area.subsystem);
            IPackage owner = s.isInline(area.id) ? sub : areaPackages.get(area.id);
            if (owner == null) continue;
            for (UseCase uc : area.useCases()) {
                IUseCase m = useCaseElements.get(uc.id);
                if (m != null && !sameId(m.getParent(), owner)) {
                    IModelElement was = m.getParent();
                    moves.add(uc.id + " (era in " + (was == null ? "-" : was.getName()) + ") -> " + owner.getName());
                    moveInto(owner, m, uc.id);
                }
            }
            if (!s.isInline(area.id) && sub != null && !sameId(owner.getParent(), sub)) {
                IModelElement was = owner.getParent();
                moves.add("package " + owner.getName() + " (era in " + (was == null ? "-" : was.getName()) + ") -> " + sub.getName());
                moveInto(sub, owner, area.id);
            }
        }
        if (!moves.isEmpty()) logSink.accept("Proprieta' del modello ristabilita dopo il disegno (VP aveva riassegnato il genitore): " + moves + ".");
    }

    private void moveInto(IModelElement owner, IModelElement child, String label) {
        try {
            owner.addChild(child);
        } catch (RuntimeException e) {
            logSink.accept("[" + label + "] spostamento in '" + owner.getName() + "' non riuscito (" + e + ").");
        }
    }

    private static boolean sameId(IModelElement a, IModelElement b) {
        return a != null && b != null && Objects.equals(a.getId(), b.getId());
    }

    /** Proprieta' "Abstract" dell'use case (nome in corsivo su VP), per reflection. */
    private void markAbstract(IUseCase ucModel, boolean wanted) {
        Object current = invokeValue(ucModel, "isAbstract");
        if (current instanceof Boolean && ((Boolean) current) == wanted) {
            return;
        }
        if (!wanted && !(current instanceof Boolean)) {
            return;
        }
        try {
            if (invokePublic(ucModel, "setAbstract", Boolean.valueOf(wanted)) == InvocationResult.NOT_FOUND && wanted && !abstractWarned) {
                abstractWarned = true;
                logSink.accept("Use case astratto '" + ucModel.getName() + "': questa edizione di VP non espone setAbstract().");
            }
        } catch (RuntimeException e) {
            if (wanted && !abstractWarned) {
                abstractWarned = true;
                logSink.accept("Use case astratto '" + ucModel.getName() + "': setAbstract non riuscito (" + e + ").");
            }
        }
    }

    // ------------------------------------------------------------------
    // Riconciliazione con gli elementi gia' presenti su VP
    // ------------------------------------------------------------------

    /**
     * L'id del package dell'area gia' su VP: dal modello COSMIC precedente dello stesso progetto, altrimenti dal genitore di uno use case
     * dell'area riconosciuto dall'intestazione "[id]" della descrizione. null se non ce n'e'.
     */
    private String priorPackageIdOf(FunctionalArea area) {
        FunctionalArea before = previousModel == null ? null : previousModel.findArea(area.id);
        if (before != null && before.vpPackageId != null) return before.vpPackageId;
        ExistingIndex idx = index();
        for (UseCase uc : area.useCases()) {
            IUseCase ex = idx.useCaseByHeader.get(uc.id);
            if (ex != null && ex.getParent() instanceof IPackage) return ex.getParent().getId();
        }
        return null;
    }

    /**
     * Lo use case gia' su VP che corrisponde a {@code uc}: per id (modello precedente), per intestazione "[id]" della descrizione, infine
     * per nome fra i figli del package che lo possiede (o del System, dove VP lo sposta). Ognuno si assegna a UN solo use case.
     */
    private IUseCase reuseUseCase(FunctionalArea area, IPackage pkg, UseCase uc) {
        ExistingIndex idx = index();
        UseCase before = previousModel == null ? null : previousModel.findUseCase(uc.id);
        if (before != null && before.vpElementId != null && !idx.claimed.contains(before.vpElementId)) {
            Object o = VpModelLookup.elementById(idx.project, before.vpElementId);
            if (o instanceof IUseCase) {
                idx.claimed.add(before.vpElementId);
                return (IUseCase) o;
            }
        }
        IUseCase byHeader = idx.useCaseByHeader.get(uc.id);
        if (byHeader != null && !idx.claimed.contains(byHeader.getId())) {
            idx.claimed.add(byHeader.getId());
            return byHeader;
        }
        List<IUseCase> candidates = new ArrayList<>();
        if (pkg != null) addAll(candidates, idx.useCasesByParent.get(pkg.getId()));
        if (globalSystem != null) addAll(candidates, idx.useCasesByParent.get(globalSystem.getId()));   // spostato da VP nel System
        String key = CosmicJsonModel.actorKey(uc.name);
        for (IUseCase c : candidates) {
            if (!idx.claimed.contains(c.getId()) && key.equals(CosmicJsonModel.actorKey(c.getName()))) {
                idx.claimed.add(c.getId());
                return c;
            }
        }
        return null;
    }

    private static void addAll(List<IUseCase> into, List<IUseCase> from) {
        if (from != null) {
            into.addAll(from);
        }
    }

    private ExistingIndex index() {
        if (existing == null) {
            existing = new ExistingIndex();
        }
        return existing;
    }

    /**
     * Fotografia (una per sessione) di cio' che il progetto VP contiene gia', costruita per reflection tramite {@link VpModelLookup}; se
     * l'API non risponde le mappe restano vuote e il generatore crea tutto.
     */
    private static final class ExistingIndex {
        final IProject project;
        final Map<String, IPackage> packages = new HashMap<>();
        final Map<String, ISystem> systems = new HashMap<>();
        final Map<String, List<IUseCase>> useCasesByParent = new HashMap<>();
        /** id del package che CONTIENE il diagramma -&gt; diagrammi use case al suo interno. */
        final Map<String, List<IDiagramUIModel>> diagramsByParent = new HashMap<>();
        final Map<String, IUseCase> useCaseByHeader = new HashMap<>();
        /** chiave non orientata della coppia -&gt; associazioni del model. */
        final Map<String, List<IModelElement>> associationElements = new HashMap<>();
        /** "tipo|from|to" -&gt; elemento relazione del model. */
        final Map<String, IModelElement> relationElements = new LinkedHashMap<>();
        final Set<String> claimed = new HashSet<>();

        ExistingIndex() {
            IProject p = null;
            try {
                p = ApplicationManager.instance().getProjectManager().getProject();
            } catch (RuntimeException ignored) { /* nessun progetto: indice vuoto */ }
            project = p;
            if (p == null) {
                return;
            }
            for (Object o : VpModelLookup.elementsOfType(p, IModelElementFactory.MODEL_TYPE_PACKAGE)) {
                if (o instanceof IPackage) {
                    IPackage pkg = (IPackage) o;
                    packages.putIfAbsent(key(parentIdOf(pkg), pkg.getName()), pkg);
                }
            }
            for (Object o : VpModelLookup.elementsOfType(p, VpModelLookup.systemModelType())) {
                if (o instanceof ISystem) {
                    ISystem sys = (ISystem) o;
                    systems.putIfAbsent(key(parentIdOf(sys), sys.getName()), sys);
                }
            }
            for (Object o : VpModelLookup.elementsOfType(p, IModelElementFactory.MODEL_TYPE_USE_CASE)) {
                if (o instanceof IUseCase) {
                    IUseCase uc = (IUseCase) o;
                    useCasesByParent.computeIfAbsent(parentIdOf(uc), k -> new ArrayList<>()).add(uc);
                    String headerId = headerIdOf(uc.getDescription());
                    if (headerId != null) {
                        useCaseByHeader.putIfAbsent(headerId, uc);
                    }
                }
            }
            for (Object d : VpModelLookup.diagramsOf(p)) {
                if (d instanceof IUseCaseDiagramUIModel || d instanceof IPackageDiagramUIModel) {
                    Object parent = VpModelLookup.endOf(d, "getParentModel");
                    String parentId = parent instanceof IProject ? null : VpModelLookup.idOf(parent);
                    // v9.0 - i diagrammi alla radice (il package diagram d'insieme) sotto la chiave ""
                    diagramsByParent.computeIfAbsent(parentId == null ? "" : parentId, k -> new ArrayList<>()).add((IDiagramUIModel) d);
                }
            }
            collectPairs(IModelElementFactory.MODEL_TYPE_ASSOCIATION, associationElements);
            collectRelations("include|", IModelElementFactory.MODEL_TYPE_INCLUDE);
            collectRelations("extend|", IModelElementFactory.MODEL_TYPE_EXTEND);
            collectRelations("generalization|", IModelElementFactory.MODEL_TYPE_GENERALIZATION);
        }

        private void collectPairs(String modelType, Map<String, List<IModelElement>> into) {
            for (Object a : VpModelLookup.elementsOfType(project, modelType)) {
                String from = VpModelLookup.idOf(VpModelLookup.endOf(a, "getFrom"));
                String to = VpModelLookup.idOf(VpModelLookup.endOf(a, "getTo"));
                if (from != null && to != null && a instanceof IModelElement) {
                    into.computeIfAbsent(pairKey(from, to), k -> new ArrayList<>()).add((IModelElement) a);
                }
            }
        }

        private void collectRelations(String prefix, String modelType) {
            for (Object r : VpModelLookup.elementsOfType(project, modelType)) {
                String from = VpModelLookup.idOf(VpModelLookup.endOf(r, "getFrom"));
                String to = VpModelLookup.idOf(VpModelLookup.endOf(r, "getTo"));
                if (from != null && to != null && r instanceof IModelElement) {
                    relationElements.putIfAbsent(prefix + from + "|" + to, (IModelElement) r);
                }
            }
        }

        IModelElement relationElement(String kind, IModelElement from, IModelElement to) {
            return relationElements.get(kind + "|" + from.getId() + "|" + to.getId());
        }

        IModelElement generalizationBetween(IModelElement a, IModelElement b) {
            IModelElement r = relationElement("generalization", a, b);
            return r != null ? r : relationElement("generalization", b, a);
        }

        IModelElement firstPair(Map<String, List<IModelElement>> map, IModelElement a, IModelElement b) {
            List<IModelElement> l = map.get(pairKey(a.getId(), b.getId()));
            return l == null || l.isEmpty() ? null : l.get(0);
        }

        IPackage findPackage(String parentId, String name) {
            return packages.get(key(parentId == null ? "" : parentId, name));
        }

        ISystem findSystem(String parentId, String name) {
            return systems.get(key(parentId == null ? "" : parentId, name));
        }

        private static String headerIdOf(String description) {
            if (description == null) {
                return null;
            }
            String d = description.stripLeading();
            if (!d.startsWith("[")) {
                return null;
            }
            int end = d.indexOf(']');
            return end > 1 ? d.substring(1, end).trim() : null;
        }

        private static String parentIdOf(IModelElement e) {
            IModelElement parent = e.getParent();
            return parent == null || parent instanceof IProject ? "" : String.valueOf(parent.getId());
        }

        private static String key(String parentId, String name) {
            return parentId + "\u0000" + (name == null ? "" : name.trim());
        }

        static String pairKey(String a, String b) {
            return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
        }
    }

    // ------------------------------------------------------------------
    // MODEL: relazioni fra use case, associazioni, pulizia
    // ------------------------------------------------------------------

    /**
     * Le relazioni del documento fra use case, una per coppia nel MODEL (riusata se c'e' gia'): {@code <<include>>} (base -&gt; incluso),
     * {@code <<extend>>} (from = base, to = estensione, extension point reale, condizione) e generalizzazioni (vedi {@link #generalization}).
     */
    private void ensureUseCaseRelations(Structure s, Set<String> wanted) {
        for (UseCase uc : useCaseDtos.values()) {
            IUseCase self = useCaseElements.get(uc.id);
            for (String inc : uc.includesIds) {
                IUseCase target = useCaseElements.get(inc);
                if (target == null || inc.equals(uc.id)) continue;
                // v8.3 (P-8.2.1) - prima la relazione gia' creata in QUESTA sessione: l'indice dell'esistente e' la fotografia di inizio sessione
                // e non la contiene, quindi il secondo passaggio (fine analisi) la ricreava
                String key = "include|" + uc.id + "|" + inc;
                IModelElement rel = relationModels.get(key);
                if (rel == null) rel = include(self, target);
                relationModels.put(key, rel);
                wanted.add(rel.getId());
            }
            for (ExtendRelation ext : uc.extendsList) {
                IUseCase base = ext.targetId == null ? null : useCaseElements.get(ext.targetId);
                if (base == null || ext.targetId.equals(uc.id)) continue;
                String condition = DiagramPlanner.extendCondition(uc, useCaseDtos.get(ext.targetId), s);
                String key = "extend|" + uc.id + "|" + ext.targetId;
                IModelElement rel = extend(base, self, uc.id, ext.extensionPoint, condition, relationModels.get(key));
                relationModels.put(key, rel);
                wanted.add(rel.getId());
            }
            for (String child : uc.generalizesIds) {
                IUseCase c = useCaseElements.get(child);
                if (c == null || child.equals(uc.id)) continue;
                IModelElement rel = generalization(self, c);
                relationModels.put("gen|" + child + "|" + uc.id, rel);
                wanted.add(rel.getId());
            }
        }
    }

    private IModelElement include(IUseCase base, IUseCase included) {
        IModelElement existingRel = index().relationElement("include", base, included);
        if (existingRel != null) {
            reusedRelations++;
            return existingRel;
        }
        IInclude inc = IModelElementFactory.instance().createInclude();
        inc.setFrom(base);
        inc.setTo(included);
        return inc;
    }

    /**
     * v6.1 (verificato su VP reale): in {@code IExtend} "from" e' lo use case ESTESO (base) e "to" l'ESTENSIONE; la punta della freccia e il
     * compartimento "extension points" cadono su "from". L'extension point ha il nome reale dell'estensione ed e' creato PRIMA di agganciarlo
     * (senza, VP inventa il segnaposto "ExtensionPoint", che violerebbe "Each ExtensionPoint has a unique name within a UseCase" [OMG 18.1.3.2,
     * p. 641]). La condizione (clausola di stato della Entry Condition) sta nel modello ({@code setCondition}).
     */
    private IModelElement extend(IUseCase base, IUseCase extension, String extensionId, String documentLabel, String condition,
                                 IModelElement createdThisSession) {
        IModelElement found = createdThisSession != null ? createdThisSession : index().relationElement("extend", base, extension);
        IExtend ext;
        if (found instanceof IExtend) {
            reusedRelations++;
            ext = (IExtend) found;
        } else {
            ext = IModelElementFactory.instance().createExtend();
            ext.setFrom(base);
            ext.setTo(extension);
        }
        // v9.1 (P-9.1.8) - "<nome>: step N", con il passo dichiarato dal documento [OMG 18.1.4, p. 642]
        String pointName = DiagramPlanner.extensionPointText(extensionPointNameOf(extension, extensionId), documentLabel);
        IExtensionPoint point = extensionPointOn(base, pointName, documentLabelOf(documentLabel, pointName));
        IExtensionPoint attached = extensionPointOf(ext);
        if (attached == null || !Objects.equals(attached.getId(), point.getId())) {
            try {
                ext.setExtensionPoint(point);
            } catch (RuntimeException e) {
                logSink.accept("<<extend>> " + extension.getName() + " -> " + base.getName() + ": extension point non agganciato (" + e + ").");
            }
        }
        String wantedCondition = condition == null ? "" : condition;
        try {
            if (!Objects.equals(ext.getCondition() == null ? "" : ext.getCondition(), wantedCondition)) {
                ext.setCondition(wantedCondition);
            }
        } catch (RuntimeException e) {
            logSink.accept("<<extend>> " + extension.getName() + " -> " + base.getName() + ": condizione non impostata (" + e + ").");
        }
        extendRecords.add(new ExtendRecord(base, extension, ext));
        purgePlaceholderExtensionPoints(Arrays.asList(base, extension));
        return ext;
    }

    /**
     * L'UNICA {@code IGeneralization} fra figlio e padre (use case o attori): riusata in qualunque orientamento, altrimenti creata con
     * l'orientamento {@link #GENERALIZATION_FROM_IS_PARENT}.
     */
    private IModelElement generalization(IModelElement parent, IModelElement child) {
        String key = "generalization|" + ExistingIndex.pairKey(parent.getId(), child.getId());
        IModelElement known = relationModels.get(key);
        if (known != null) return known;
        IModelElement found = index().generalizationBetween(parent, child);
        if (found != null) {
            reusedRelations++;
        } else {
            IGeneralization created = IModelElementFactory.instance().createGeneralization();
            created.setFrom(GENERALIZATION_FROM_IS_PARENT ? parent : child);
            created.setTo(GENERALIZATION_FROM_IS_PARENT ? child : parent);
            found = created;
        }
        relationModels.put(key, found);
        return found;
    }

    /**
     * Associazioni attore - use case, collegamenti attore - package e generalizzazioni fra attori del PIANO: una sola per coppia nel MODEL,
     * condivisa da tutti i diagrammi che la mostrano.
     */
    private void ensurePlannedAssociations(List<Plan> plans, Set<String> wanted) {
        for (Plan plan : plans) {
            for (Link l : plan.links) {
                IModelElement rel = null;
                switch (l.kind) {
                    case ASSOCIATION: {
                        IActor actor = actorModelFor(plan.actor(l.from.substring(6)).actor);
                        IUseCase uc = useCaseElements.get(l.to.substring(3));
                        if (uc == null) break;
                        rel = association(actor, uc);
                        break;
                    }
                    case ACTOR_GENERALIZATION: {
                        IActor child = actorModelFor(plan.actor(l.from.substring(6)).actor);
                        IActor parent = actorModelFor(plan.actor(l.to.substring(6)).actor);
                        if (sameId(child, parent)) break;
                        rel = generalization(parent, child);
                        break;
                    }
                    default:
                        break;
                }
                if (rel != null) {
                    wanted.add(rel.getId());
                }
            }
        }
    }

    private IModelElement association(IActor actor, IUseCase uc) {
        String key = "assoc|" + actor.getId() + "|" + uc.getId();
        IModelElement known = relationModels.get(key);
        if (known != null) return known;
        IModelElement found = index().firstPair(index().associationElements, actor, uc);
        if (found != null) {
            reusedRelations++;
        } else {
            IAssociation a = IModelElementFactory.instance().createAssociation();
            a.setFrom(actor);
            a.setTo(uc);
            found = a;
        }
        relationModels.put(key, found);
        return found;
    }

    /**
     * v7.4 - Toglie dal MODELLO le relazioni del plugin che il documento non giustifica piu': associazioni attore - use case (es. verso uno
     * use case solo incluso, ridondanti nella v7.3), collegamenti attore - package, include/extend/generalizzazioni fra use case del documento.
     * Si toccano SOLO elementi i cui due estremi sono use case/package del documento o attori del catalogo: nulla di disegnato a mano su
     * altri elementi.
     */
    private void removeStaleRelations(Set<String> wanted) {
        Set<String> documentIds = new HashSet<>();
        for (IUseCase uc : useCaseElements.values()) documentIds.add(uc.getId());
        List<IModelElement> candidates = new ArrayList<>();
        for (List<IModelElement> l : index().associationElements.values()) candidates.addAll(l);
        candidates.addAll(index().relationElements.values());
        for (IModelElement rel : candidates) {
            if (rel == null || rel.getId() == null || wanted.contains(rel.getId())) continue;
            Object from = VpModelLookup.endOf(rel, "getFrom");
            Object to = VpModelLookup.endOf(rel, "getTo");
            String fromId = VpModelLookup.idOf(from);
            String toId = VpModelLookup.idOf(to);
            boolean ucUc = documentIds.contains(fromId) && documentIds.contains(toId);
            boolean actorUc = (from instanceof IActor && documentIds.contains(toId)) || (to instanceof IActor && documentIds.contains(fromId));
            boolean actorActor = from instanceof IActor && to instanceof IActor && rel instanceof IGeneralization
                    && actorElements.containsValue(from) && actorElements.containsValue(to);
            if (!(ucUc || actorUc || actorActor)) continue;
            try {
                rel.delete();
                staleRelationsRemoved++;
            } catch (RuntimeException e) {
                logSink.accept("Relazione non piu' giustificata dal documento non eliminabile (" + e + "): eliminala a mano.");
            }
        }
    }

    // ------------------------------------------------------------------
    // Attori (MODEL)
    // ------------------------------------------------------------------

    private IActor actorModelFor(Actor actorDto) {
        String key = CosmicJsonModel.actorNameKey(actorDto.name);
        scanExistingActors();
        IActor actorModel = actorElements.get(key);
        String wanted = actorDto.name == null ? "Actor" : actorDto.name.trim();
        if (actorModel != null) {
            String current = actorModel.getName() == null ? "" : actorModel.getName().trim();
            if (!wanted.isEmpty() && !current.equals(wanted) && normalizedActors.add(actorModel.getId())) {
                try {
                    actorModel.setName(wanted);
                } catch (RuntimeException e) {
                    logSink.accept("Attore '" + current + "': rinomina in '" + wanted + "' non riuscita (" + e + ").");
                }
            }
            actorDto.vpElementId = actorModel.getId();
            return actorModel;
        }
        actorModel = IModelElementFactory.instance().createActor();
        actorModel.setName(wanted);
        actorModel.setDescription(actorDto.description == null ? "" : actorDto.description);
        ensureActorsPackage().addChild(actorModel);
        actorElements.put(key, actorModel);
        actorsCreated++;
        actorDto.vpElementId = actorModel.getId();
        return actorModel;
    }

    private void scanExistingActors() {
        if (existingActorsScanned) {
            return;
        }
        existingActorsScanned = true;
        IPackage actors = findExistingActorsPackage();
        for (Object o : VpModelLookup.elementsOfType(IModelElementFactory.MODEL_TYPE_ACTOR)) {
            if (!(o instanceof IActor)) {
                continue;
            }
            IActor actor = (IActor) o;
            String key = CosmicJsonModel.actorNameKey(actor.getName());
            if (key.isEmpty()) {
                continue;
            }
            IActor known = actorElements.get(key);
            boolean inActorsPackage = actors != null && actor.getParent() != null && actors.getId().equals(actor.getParent().getId());
            if (known == null || inActorsPackage) {
                if (known == null) {
                    actorsReused++;
                }
                actorElements.put(key, actor);
            }
        }
        if (actors != null) {
            actorsPackage = actors;
        }
    }

    private IPackage findExistingActorsPackage() {
        for (Object o : VpModelLookup.elementsOfType(IModelElementFactory.MODEL_TYPE_PACKAGE)) {
            if (!(o instanceof IPackage)) {
                continue;
            }
            IPackage pkg = (IPackage) o;
            IModelElement parent = pkg.getParent();
            boolean atRoot = parent == null || parent instanceof IProject;
            if (atRoot && pkg.getName() != null && ACTORS_PACKAGE_NAME.equalsIgnoreCase(pkg.getName().trim())) {
                return pkg;
            }
        }
        return null;
    }

    private IPackage ensureActorsPackage() {
        if (actorsPackage == null) {
            actorsPackage = IModelElementFactory.instance().createPackage();
            actorsPackage.setName(ACTORS_PACKAGE_NAME);
        }
        return actorsPackage;
    }

    // ------------------------------------------------------------------
    // VIEW: diagrammi dal piano
    // ------------------------------------------------------------------

    /**
     * Il package che possiede il diagramma del piano: l'area, oppure il sottosistema; null (radice del progetto) per il package diagram
     * d'insieme. v9.0: e' il namespace che l'intestazione del diagramma nomina [OMG Annex A, p. 683: "The heading of a diagram represents
     * the kind, name, and parameters of the namespace enclosing or the model element owning elements that are represented by symbols in
     * the contents area"].
     */
    private IPackage ownerOf(Plan plan) {
        if (plan.kind == DiagramPlanner.Kind.OVERVIEW) return null;
        return plan.kind == DiagramPlanner.Kind.AREA ? areaPackages.get(plan.owner) : ensureSubsystemPackage(plan.owner);
    }

    /**
     * Il diagramma del piano: riusato (id del modello precedente, poi nome nel package proprietario, compreso il nome "UCD - ..." delle
     * versioni precedenti) o creato nel package proprietario; nome = nome dell'area/sottosistema; contenuto grafico svuotato.
     */
    private IDiagramUIModel prepareDiagram(Plan plan) {
        IPackage owner = ownerOf(plan);
        // v8.2 - il diagramma gia' disegnato in questa sessione (ridisegno a fine analisi): mai un doppione
        IDiagramUIModel diagram = drawnDiagrams.get(plan.name);
        boolean sameSession = diagram != null;
        FunctionalArea area = plan.kind == DiagramPlanner.Kind.AREA ? model.findArea(plan.owner) : null;
        if (diagram == null && area != null) {
            FunctionalArea before = previousModel == null ? null : previousModel.findArea(area.id);
            String id = before != null && before.diagramId != null ? before.diagramId : area.diagramId;
            if (id != null) {
                Object d = VpModelLookup.diagramOf(index().project, id);
                if (d instanceof IDiagramUIModel) {
                    diagram = (IDiagramUIModel) d;
                }
            }
        }
        boolean packageDiagram = plan.kind == DiagramPlanner.Kind.OVERVIEW;
        if (diagram == null) {
            List<IDiagramUIModel> inside = index().diagramsByParent.get(owner == null ? "" : owner.getId());
            if (inside != null) {
                for (IDiagramUIModel d : inside) {
                    if ((d instanceof IPackageDiagramUIModel) != packageDiagram) continue;
                    String n = d.getName() == null ? "" : d.getName().trim();
                    if (n.equals(plan.name)) {
                        diagram = d;
                        break;
                    }
                }
            }
        }
        try {
            if (diagram == null) {
                @SuppressWarnings("deprecation")
                String diagramType = packageDiagram ? DiagramManager.DIAGRAM_TYPE_PACKAGE_DIAGRAM : DiagramManager.DIAGRAM_TYPE_USE_CASE_DIAGRAM;
                diagram = diagramManager.createDiagram(diagramType);
                if (owner != null) owner.addSubDiagram(diagram);
            } else {
                if (!sameSession) reusedDiagrams++;
                if (owner != null && !Objects.equals(VpModelLookup.idOf(diagram.getParentModel()), owner.getId())) {
                    owner.addSubDiagram(diagram);
                }
                clearDiagram(diagram);
            }
            if (!plan.name.equals(diagram.getName())) {
                diagram.setName(plan.name);
            }
            // v9.1 (P-9.1.2) - nessuna cornice. La cornice e' facoltativa ("As an option, it may have a frame and a heading"; "In cases where
            // not needed, the frame may be omitted", OMG Annex A, p. 683) e VP non scrive l'intestazione dello standard [<kind>]<name>[<parameters>]
            // ma "uc [package] Room management [Room management]" (run v9.0). Il package che possiede il diagramma si legge dal nome del
            // diagramma, uguale a quello del package, e dall'albero del modello.
            if (diagram instanceof IUseCaseDiagramUIModel) {
                ((IUseCaseDiagramUIModel) diagram).setShowDiagramFrame(false);
                ((IUseCaseDiagramUIModel) diagram).setShowExtendCondition(false);   // la condizione e' nella nota sulla freccia [OMG 18.1.4, p. 642]
                // v9.4 (P-9.2.4) - la linea si disegna attraverso l'etichetta, che diventa trasparente: opzione documentata di VP ("Paint
                // connector through label", default true nelle opzioni di progetto: "Captions' background will become transparent, so that
                // connectors can show completely without having part of it covered by opaque caption", circle.visual-paradigm.com, Project
                // Options > Diagramming > Connector). Nei run v9.1-v9.3 l'etichetta copriva un tratto del connettore (ristorante, ramo di
                // Place order staccato dal tronco; Blocked rooms, extend interrotto per ~100 px): sui diagrammi creati dal plugin si imposta.
                try {
                    diagram.setPaintConnectorThroughLabel(IDiagramUIModel.PAINT_CONNECTOR_THROUGH_LABEL_YES);
                } catch (RuntimeException e) {
                    logSink.accept("Diagramma '" + plan.name + "': linea attraverso le etichette non impostata (" + e + ").");
                }
            } else if (diagram instanceof IPackageDiagramUIModel) {
                ((IPackageDiagramUIModel) diagram).setShowDiagramFrame(false);
            }
        } catch (RuntimeException e) {
            logSink.accept("Diagramma '" + plan.name + "' non preparato (" + e + ").");
            return null;
        }
        if (area != null) {
            area.diagramId = diagram.getId();
        }
        return diagram;
    }

    /**
     * Svuota il contenuto grafico di un diagramma riusato: le note di condizione del plugin (e le loro ancore) si eliminano dal modello, ogni
     * altra forma solo come VISTA ({@code deleteViewOnly}): use case, attori, package e relazioni restano intatti nel modello.
     */
    private void clearDiagram(IDiagramUIModel diagram) {
        for (IDiagramElement e : safeElements(diagram)) {
            IModelElement m = e.getModelElement();
            if (m instanceof IAnchor && (isConditionNote(VpModelLookup.endOf(m, "getFrom")) || isConditionNote(VpModelLookup.endOf(m, "getTo")))) {
                quietly(e::deleteModel);
            }
        }
        for (IDiagramElement e : safeElements(diagram)) {
            if (isConditionNote(e.getModelElement())) {
                quietly(e::deleteModel);
            }
        }
        for (int pass = 0; pass < 3; pass++) {
            IDiagramElement[] left = safeElements(diagram);
            if (left.length == 0) break;
            for (IDiagramElement e : left) quietly(e::deleteViewOnly);
        }
    }

    private static IDiagramElement[] safeElements(IDiagramUIModel diagram) {
        try {
            IDiagramElement[] arr = diagram.toDiagramElementArray();
            return arr == null ? new IDiagramElement[0] : arr;
        } catch (RuntimeException e) {
            return new IDiagramElement[0];
        }
    }

    private static boolean isConditionNote(Object o) {
        if (!(o instanceof INOTE)) return false;
        INOTE n = (INOTE) o;
        String d = n.getDescription();
        return CONDITION_NOTE_NAME.equals(n.getName()) || (d != null && d.contains("condition: {"));
    }

    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException ignored) { /* gia' eliminato insieme al contenitore o all'estremo */ }
    }

    /**
     * Materializza UN piano: le forme nelle posizioni FINALI (System, package dal piu' esterno, use case dentro il loro contenitore, attori,
     * note), poi apre il diagramma e SOLO ALLORA crea i connettori, ciascuno con la richiesta di ricalcolo dell'etichetta (v7.5). Nessuna forma viene spostata
     * dopo la nascita dei connettori: le etichette sono calcolate da VP sulla geometria definitiva.
     *
     * @return la vista del System su questo diagramma
     */
    private IDiagramElement materialize(Plan plan, IDiagramUIModel diagram,
                                        Map<String, IDiagramElement> masterUseCaseViews, Map<String, IDiagramElement> masterPackageViews) {
        Map<String, IDiagramElement> views = new HashMap<>();
        drawnPlans.put(plan.name, plan);
        planViews.put(plan.name, views);
        if (plan.kind == DiagramPlanner.Kind.OVERVIEW) {
            materializeOverview(plan, diagram, views, masterPackageViews);
            return null;
        }
        IDiagramElement sysView = diagramManager.createDiagramElement(diagram, globalSystem);
        place(sysView, plan.system);
        if (sysView instanceof ISystemUIModel) {
            try {
                ((ISystemUIModel) sysView).setCaptionAlignment(ISystemUIModel.INNER_TOP);   // v7.5: nome nella fascia alta riservata dal piano
            } catch (RuntimeException ignored) { /* resta l'allineamento di default */ }
        }

        // v9.0 - nel subject solo ellissi di use case (OMG UML 2.5.1, 18.1.4, pp. 641-642): nessuna forma di package
        // v9.1 (P-9.1.1) - l'ovale NON e' figlio grafico del System: su VP un figlio del System sposta lo use case nel System (modello), e
        // riportarlo nel package (settleOwnership) lo stacca dal System e lo lascia sotto il suo rettangolo opaco (run v9.0: ovali invisibili).
        // Lo standard non lega l'ovale al subject per proprieta': il rettangolo "does not imply that the subject classifier owns the contained
        // UseCases" (18.1.4, p. 642). Ovale di primo livello, System sullo sfondo e trasparente (subjectAsBackground).
        List<IDiagramElement> ovals = new ArrayList<>();
        for (UcBox ub : plan.useCases) {
            IUseCase um = useCaseElements.get(ub.ucId);
            if (um == null) continue;
            IDiagramElement v = diagramManager.createDiagramElement(diagram, um);
            ovals.add(v);
            if (v instanceof IUseCaseUIModel) {
                // v9.1 (P-9.1.8) - compartimento "extension points" solo sulla vista principale (facoltativo, OMG 18.1.4, p. 642)
                try {
                    ((IUseCaseUIModel) v).setShowExtensionPoint(!ub.auxiliary);
                } catch (RuntimeException e) {
                    logSink.accept("Diagramma '" + plan.name + "': compartimento extension points di " + ub.ucId + " non impostato (" + e + ").");
                }
            }
            place(v, ub);
            views.put("uc:" + ub.ucId, v);
            if (!ub.auxiliary) {
                masterUseCaseViews.putIfAbsent(ub.ucId, v);
                UseCase dto = useCaseDtos.get(ub.ucId);
                if (dto != null) dto.diagramId = diagram.getId();
            }
        }
        for (ActorBox ab : plan.actors) {
            IDiagramElement v = diagramManager.createDiagramElement(diagram, actorModelFor(ab.actor));
            place(v, ab);
            views.put("actor:" + ab.key, v);
        }
        Map<NoteBox, IDiagramElement> noteViews = new LinkedHashMap<>();
        for (NoteBox nb : plan.notes) {
            INOTE note = IModelElementFactory.instance().createNOTE();
            note.setName(CONDITION_NOTE_NAME);
            note.setDescription(nb.text);
            IDiagramElement v = diagramManager.createDiagramElement(diagram, note);
            // v7.5 - la nota sta DENTRO il System: come forma di primo livello finiva sotto il rettangolo opaco del System e restava visibile
            // solo la sua ancora tratteggiata (run v7.4, Reservation Management, Check-in management)
            if (DiagramPlanner.contains(plan.system, nb)) contain(sysView, v);
            place(v, nb);
            if (v instanceof IShapeUIModel) {
                try {
                    ((IShapeUIModel) v).bringToFront();
                } catch (RuntimeException ignored) { /* l'ordine resta quello del contenitore */ }
            }
            noteViews.put(nb, v);
        }
        // v8.2 (P-8.1.3) - i contenitori riprendono i bordi del piano DOPO il loro contenuto (prima dei connettori): run v8.1, Charge for services,
        // package pianificato 778x472 e disegnato da VP alto ~834 px con le forme interne nelle posizioni del piano
        reapplyContainerBounds(plan, sysView);
        subjectAsBackground(plan, sysView, ovals, noteViews.values());
        logContainerMismatch(plan, sysView, "dopo le forme");
        if (plan.kind == DiagramPlanner.Kind.SUBSYSTEM) {
            for (FunctionalArea a : model.functionalAreas()) {
                if (plan.owner.equals(a.subsystem == null ? "" : a.subsystem.trim()) && areaPackages.get(a.id) == null) {
                    a.diagramId = diagram.getId();                 // area inline: il suo use case e' disegnato qui
                }
            }
        }

        // il diagramma si apre con tutte le forme gia' al loro posto, poi i connettori
        try {
            diagramManager.openDiagram(diagram);
        } catch (RuntimeException ignored) { }
        for (IDiagramElement v : views.values()) {
            if (v.getModelElement() instanceof IActor) refreshCaption(v);
        }
        // v7.5 - il nome del System ("Albergate") e' una caption come quella dell'attore: VP non la calcola per una forma creata da plugin
        // (in tutti i 17 diagrammi del run v7.4 il titolo mancava). Stesso trattamento, gia' verificato su VP, del nome degli attori.
        refreshCaption(sysView);

        Map<Link, IDiagramElement> connectors = new HashMap<>();
        planConnectors.put(plan.name, connectors);
        for (Link l : plan.links) {
            IDiagramElement from = views.get(l.from);
            IDiagramElement to = views.get(l.to);
            if (from == null || to == null) {
                logSink.accept("Diagramma '" + plan.name + "': " + l + " NON disegnato (manca la forma di un estremo).");
                connectorsFailed++;
                continue;
            }
            IDiagramElement c = drawLink(plan, diagram, l, from, to);
            if (c != null) connectors.put(l, c);
        }
        for (Map.Entry<NoteBox, IDiagramElement> e : noteViews.entrySet()) {
            IDiagramElement target = connectors.get(e.getKey().link);
            // v8.0 (P-7.5.3): l'ancora segue il segmento pianificato (bordo della nota -> punto del connettore vicino all'estensione)
            double[][] seg = target != null ? DiagramPlanner.anchorSegment(plan, e.getKey()) : null;
            anchor(diagram, e.getValue(), target != null ? target : views.get(e.getKey().link.from), seg);
        }
        // v8.0 (P-7.5.1) - le etichette sono l'ULTIMA operazione sul diagramma: un'ancora di nota creata sul connettore dopo la richiesta
        // poteva farla decadere (nei due diagrammi senza etichette del run v7.5 c'era una nota ancorata a un <<extend>>).
        // v9.4 - calcolate subito da VP, non piu' richieste in differita (computeCaption)
        List<IDiagramElement> withCaption = captionConnectors.computeIfAbsent(plan.name, k -> new ArrayList<>());
        for (Object[] pc : pendingCaptions) {
            computeCaption(plan, (Link) pc[0], (IDiagramElement) pc[1], (Box) pc[2], (Box) pc[3]);
            withCaption.add((IDiagramElement) pc[1]);
        }
        pendingCaptions.clear();
        logContainerMismatch(plan, sysView, "dopo i connettori");
        return sysView;
    }

    /**
     * v9.0 - Il package diagram d'insieme: solo forme di package (sottosistemi con dentro le loro aree), dal piu' esterno, poi i bordi
     * riapplicati dal piu' interno. Nessun subject, nessun attore, nessun connettore [OMG 12.2.4, p. 248; 18.2.1.4, p. 647].
     */
    private void materializeOverview(Plan plan, IDiagramUIModel diagram, Map<String, IDiagramElement> views,
                                     Map<String, IDiagramElement> masterPackageViews) {
        List<PackageBox> packages = new ArrayList<>(plan.packages);
        packages.sort((a, b) -> Integer.compare(depthOf(plan, a), depthOf(plan, b)));
        for (PackageBox pb : packages) {
            IPackage pm = packageModelFor(pb.areaId);
            if (pm == null) {
                logSink.accept("Diagramma '" + plan.name + "': package " + pb.name + " assente nel modello.");
                continue;
            }
            IDiagramElement v = diagramManager.createDiagramElement(diagram, pm);
            if (pb.parentKey != null && views.containsKey("pkg:" + pb.parentKey)) contain(views.get("pkg:" + pb.parentKey), v);
            place(v, pb);
            views.put("pkg:" + pb.areaId, v);
            masterPackageViews.putIfAbsent(pb.areaId, v);
        }
        packages.sort((a, b) -> Integer.compare(depthOf(plan, b), depthOf(plan, a)));
        for (PackageBox pb : packages) {
            IDiagramElement v = views.get("pkg:" + pb.areaId);
            if (v != null) quietly(() -> place(v, pb));
        }
        try {
            diagramManager.openDiagram(diagram);
        } catch (RuntimeException ignored) { }
    }

    /** v9.0 - Il package del modello di una chiave di piano: "sub:NOME" = package del sottosistema, altrimenti l'id dell'area. */
    private IPackage packageModelFor(String key) {
        if (key == null) return null;
        return key.startsWith("sub:") ? ensureSubsystemPackage(key.substring(4)) : areaPackages.get(key);
    }

    /** v8.2 (P-8.1.3) - Bordi pianificati del System, riapplicati dopo che il contenuto e' stato creato e collocato. */
    private void reapplyContainerBounds(Plan plan, IDiagramElement sysView) {
        quietly(() -> place(sysView, plan.system));
    }

    /** v8.2 (P-8.1.3) - Una riga di log SOLO se il System su VP ha dimensioni diverse dal piano (oltre 2 px); {@code phase} dice in quale fase. */
    private void logContainerMismatch(Plan plan, IDiagramElement sysView, String phase) {
        StringBuilder sb = new StringBuilder();
        appendMismatch(sb, "System", sysView, plan.system);
        if (sb.length() > 0) logSink.accept("Geometria [" + plan.name + "] " + phase + ": su VP diversa dal piano: " + sb + ".");
    }

    private static void appendMismatch(StringBuilder sb, String what, IDiagramElement v, Box b) {
        if (v == null) return;
        try {
            // solo la DIMENSIONE: la posizione di una forma annidata potrebbe essere relativa al contenitore e differire ovunque
            if (Math.abs(v.getWidth() - b.w) > 2 || Math.abs(v.getHeight() - b.h) > 2) {
                sb.append(sb.length() == 0 ? "" : "; ").append(what).append(" piano ").append(b.x).append(",").append(b.y).append(" ").append(b.w)
                  .append("x").append(b.h).append(", VP ").append(v.getX()).append(",").append(v.getY()).append(" ").append(v.getWidth()).append("x")
                  .append(v.getHeight());
            }
        } catch (RuntimeException ignored) { /* vista eliminata */ }
    }

    private static int depthOf(Plan plan, PackageBox pb) {
        int d = 0;
        String p = pb.parentKey;
        Set<String> seen = new HashSet<>();
        while (p != null && seen.add(p)) {
            d++;
            PackageBox parent = plan.pkg(p);
            p = parent == null ? null : parent.parentKey;
        }
        return d;
    }

    /**
     * v9.1 (P-9.1.1) - Il rettangolo del subject sta SOTTO le forme che contiene: riempimento trasparente (IFillColor.TRANSPARENT = 100) e
     * {@code sendToBack}, poi ovali e note in primo piano. La trasparenza basta da sola se VP ignora l'ordine: un ovale coperto da un
     * rettangolo trasparente resta visibile. Il riempimento non e' notazione UML (18.1.4, p. 641, chiede solo un rettangolo con il nome).
     * Ogni passo che VP rifiuta va nel log, una volta per diagramma.
     */
    private void subjectAsBackground(Plan plan, IDiagramElement sysView, List<IDiagramElement> ovals, Collection<IDiagramElement> notes) {
        if (!(sysView instanceof IShapeUIModel)) return;
        IShapeUIModel sys = (IShapeUIModel) sysView;
        List<String> failed = new ArrayList<>();
        try {
            IShapeUIModelFillColor fill = sys.getFillColor();
            if (fill == null || !fill.setTransparency(IFillColor.TRANSPARENT)) failed.add("trasparenza");
        } catch (RuntimeException e) {
            failed.add("trasparenza (" + e + ")");
        }
        try {
            sys.sendToBack();
        } catch (RuntimeException e) {
            failed.add("sendToBack (" + e + ")");
        }
        int front = 0;
        List<IDiagramElement> top = new ArrayList<>(ovals);
        top.addAll(notes);
        for (IDiagramElement v : top) {
            if (!(v instanceof IShapeUIModel)) continue;
            try {
                ((IShapeUIModel) v).bringToFront();
                front++;
            } catch (RuntimeException ignored) { /* contato sotto */ }
        }
        if (front < top.size()) failed.add("bringToFront su " + (top.size() - front) + "/" + top.size() + " forme");
        if (!failed.isEmpty()) logSink.accept("Subject [" + plan.name + "]: VP non ha accettato " + failed + ".");
    }

    /**
     * v9.1 (P-9.1.1) - Diagnostica per il run: quanti ovali di questo diagramma VP ha reso figli del System (attesi 0) e se il riempimento
     * del System e' trasparente. Una riga solo se qualcosa non e' come previsto.
     */
    private void logSubjectLayering(Plan plan) {
        IDiagramUIModel d = drawnDiagrams.get(plan.name);
        if (d == null || plan.kind == DiagramPlanner.Kind.OVERVIEW) return;
        try {
            for (IDiagramElement e : safeElements(d)) {
                if (!(e.getModelElement() instanceof ISystem) || !(e instanceof IShapeUIModel)) continue;
                IShapeUIModel sys = (IShapeUIModel) e;
                int children = 0;
                IShapeUIModel[] kids = sys.toChildArray();
                if (kids != null) for (IShapeUIModel k : kids) if (k != null && k.getModelElement() instanceof IUseCase) children++;
                IShapeUIModelFillColor fill = sys.getFillColor();
                boolean transparent = fill != null && fill.getTransparency() >= IFillColor.TRANSPARENT;
                if (children > 0 || !transparent) {
                    logSink.accept("Subject [" + plan.name + "]: " + children + " ovali figli del System (attesi 0), riempimento "
                            + (fill == null ? "sconosciuto" : "trasparenza " + fill.getTransparency()) + " (attesa " + IFillColor.TRANSPARENT + ").");
                }
            }
        } catch (RuntimeException ignored) { /* nessun falso allarme */ }
    }

    private void contain(IDiagramElement container, IDiagramElement child) {
        if (container instanceof IShapeUIModel && child instanceof IShapeUIModel) {
            try {
                container.addChild((IShapeUIModel) child);
            } catch (RuntimeException e) {
                logSink.accept("Contenimento grafico non riuscito (" + e + ").");
            }
        }
    }

    private static void place(IDiagramElement v, Box b) {
        if (v instanceof IShapeUIModel) {
            ((IShapeUIModel) v).setBounds(b.x, b.y, b.w, b.h);
        }
    }

    /** Il connettore di un collegamento del piano, sul suo elemento MODEL, con i punti di bordo calcolati dal pianificatore (linea retta). */
    private IDiagramElement drawLink(Plan plan, IDiagramUIModel diagram, Link l, IDiagramElement from, IDiagramElement to) {
        IModelElement rel;
        IDiagramElement a = from;
        IDiagramElement b = to;
        Box boxA = plan.boxOf(l.from);
        Box boxB = plan.boxOf(l.to);
        boolean caption = false;
        switch (l.kind) {
            case ASSOCIATION:
                rel = relationModels.get("assoc|" + idOf(from) + "|" + idOf(to));
                break;
            case INCLUDE:
                rel = relationModels.get("include|" + l.from.substring(3) + "|" + l.to.substring(3));
                caption = true;
                break;
            case EXTEND:
                // from = base (la punta della freccia sul base), to = estensione: come l'IExtend del modello
                rel = relationModels.get("extend|" + l.from.substring(3) + "|" + l.to.substring(3));
                a = to;
                b = from;
                Box t = boxA;
                boxA = boxB;
                boxB = t;
                caption = true;
                break;
            case UC_GENERALIZATION:
            case ACTOR_GENERALIZATION: {
                IModelElement child = from.getModelElement();
                IModelElement parent = to.getModelElement();
                rel = relationModels.get("generalization|" + ExistingIndex.pairKey(parent.getId(), child.getId()));
                String modelFrom = rel == null ? null : VpModelLookup.idOf(VpModelLookup.endOf(rel, "getFrom"));
                if (rel != null && Objects.equals(modelFrom, parent.getId())) {      // il connettore segue l'orientamento del modello
                    a = to;
                    b = from;
                    Box swap = boxA;
                    boxA = boxB;
                    boxB = swap;
                }
                break;
            }
            default:
                rel = null;
        }
        if (rel == null) {
            logSink.accept("Diagramma '" + plan.name + "': " + l + " senza elemento nel modello.");
            connectorsFailed++;
            return null;
        }
        // v9.0 (P-9.0.14) - i punti passati a VP sono ESATTAMENTE quelli del piano (DiagramPlanner.path: estremi sul bordo, punti intermedi
        // delle associazioni instradate e delle parentesi), nel verso del connettore su VP. Fino alla v8.5 il generatore li ricalcolava per
        // conto suo, con la stessa formula: ora una sola fonte, cosi' il piano disegnato in immagine e' quello che riceve VP.
        List<double[]> pts = DiagramPlanner.path(plan, l);
        if (pts != null && a != from) {
            pts = new ArrayList<>(pts);
            java.util.Collections.reverse(pts);
        }
        IDiagramElement c = connect(diagram, rel, a, b, pts);
        if (c == null) {
            connectorsFailed++;
            logSink.accept("Diagramma '" + plan.name + "': connettore " + l + " NON creato da VP.");
            return null;
        }
        connectorsCreated++;
        if (caption) {
            pendingCaptions.add(new Object[]{l, c, boxA, boxB});    // v8.0: richiesta DOPO le ancore delle note (vedi materialize)
        }
        return c;
    }

    private static String idOf(IDiagramElement view) {
        IModelElement m = view.getModelElement();
        return m == null ? null : m.getId();
    }

    /**
     * Connettore fra due forme con i punti del piano: bordo di partenza, eventuali punti intermedi, bordo di arrivo (gia' nel verso del
     * connettore su VP). Se VP rifiuta i punti, si riprova senza.
     */
    private IDiagramElement connect(IDiagramUIModel diagram, IModelElement rel, IDiagramElement from, IDiagramElement to, List<double[]> pts) {
        Point[] points = null;
        if (pts != null && pts.size() >= 2) {
            // v9.4 (P-9.3.1) - i punti sono ESATTAMENTE quelli del piano: un connettore dritto ne ha due. La v9.3 aggiungeva un punto collineare
            // al centro, nell'ipotesi che VP rispettasse i connettori con punti intermedi; il run v9.3 l'ha smentita: VP conserva il punto e
            // ricalcola gli estremi con una regola propria, e la retta si spezza nel punto medio del piano (Room management, Room services
            // management, Check-in management). VP puo' raddrizzare alcuni connettori a due punti (P-9.0.14, P-7.5.3): limite dichiarato.
            points = new Point[pts.size()];
            for (int i = 0; i < pts.size(); i++) points[i] = new Point((int) Math.round(pts.get(i)[0]), (int) Math.round(pts.get(i)[1]));
        }
        try {
            IDiagramElement c = diagramManager.createConnector(diagram, rel, from, to, points);
            if (c == null && points != null) {
                c = diagramManager.createConnector(diagram, rel, from, to, null);
            } else if (c != null && points != null) {
                passedPoints.put(c, points);              // v9.3 (P-9.2.5): per la sistemazione finale
                if (USE_PINS) pinNow(c, points);
            }
            return c;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Ancora (linea tratteggiata) dalla nota di condizione al connettore {@code <<extend>>}; se VP non l'accetta, all'ovale dell'estensione. */
    private void anchor(IDiagramUIModel diagram, IDiagramElement noteView, IDiagramElement target, double[][] segment) {
        if (noteView == null || target == null) return;
        IAnchor a = IModelElementFactory.instance().createAnchor();
        a.setFrom(noteView.getModelElement());
        a.setTo(target.getModelElement());
        Point[] points = segment == null ? null : new Point[]{
                new Point((int) Math.round(segment[0][0]), (int) Math.round(segment[0][1])),
                new Point((int) Math.round(segment[1][0]), (int) Math.round(segment[1][1]))};
        try {
            IDiagramElement c = diagramManager.createConnector(diagram, a, noteView, target, points);
            if (c == null && points != null) c = diagramManager.createConnector(diagram, a, noteView, target, null);
            if (c != null) {
                anchorConnectors.add(new Object[]{diagram.getName(), c, segment, target, diagram, noteView});      // v8.1/v8.2: ancora reale e connettore annotato
                return;
            }
        } catch (RuntimeException ignored) { /* si elimina sotto */ }
        quietly(a::delete);
        logSink.accept("Nota di condizione: ancora non creata da VP (la condizione resta comunque nell'IExtend del modello).");
    }

    private static void toBeMaster(IDiagramElement v) {
        if (v == null) return;
        try {
            if (!v.isMasterView()) v.toBeMasterView();
        } catch (RuntimeException ignored) { /* resta la master view corrente */ }
    }

    // ------------------------------------------------------------------
    // Extension point
    // ------------------------------------------------------------------

    /** Il nome dell'extension point di un {@code <<extend>>}: il nome REALE dello use case estendente, mai un segnaposto. */
    private static String extensionPointNameOf(IUseCase extension, String fallbackId) {
        String n = extension == null ? null : extension.getName();
        if (n == null || n.isBlank() || PLACEHOLDER_EP.matcher(n).matches()) {
            return "Extension " + fallbackId;
        }
        return n.trim();
    }

    /** L'etichetta del documento ("Step No. 6 - ..."), da conservare nella descrizione dell'extension point se aggiunge informazione. */
    private static String documentLabelOf(String documentLabel, String pointName) {
        String raw = documentLabel == null ? "" : documentLabel.trim();
        if (raw.isEmpty() || PLACEHOLDER_EP.matcher(raw).matches() || extensionPointLabel(raw).equalsIgnoreCase(pointName)) {
            return null;
        }
        return raw;
    }

    /** "Step No. 6 - View room details" -&gt; "View room details" (delega a {@link DiagramPlanner#extensionPointLabel}). */
    static String extensionPointLabel(String raw) {
        return DiagramPlanner.extensionPointLabel(raw);
    }

    /**
     * L'{@code IExtensionPoint} di nome {@code name} dello use case {@code base}: quello gia' registrato in questa sessione, uno gia' presente
     * sul base, altrimenti uno nuovo (nome impostato PRIMA dell'aggancio). Mai due extension point omonimi sullo stesso base.
     */
    private IExtensionPoint extensionPointOn(IUseCase base, String name, String description) {
        String clean = name == null ? "" : name.trim();
        String key = base.getId() + "\u0000" + DiagramPlanner.extensionPointKey(clean).toLowerCase();
        IExtensionPoint known = extensionPoints.get(key);
        if (known == null) known = findExtensionPoint(base, clean);
        if (known != null) {
            // v9.1 (P-9.1.8) - stesso extension point (stessa chiave): prende la spiegazione del passo se la richiesta la porta; una richiesta
            // senza spiegazione (riconciliazione) non la toglie
            boolean explained = !DiagramPlanner.extensionPointKey(clean).equalsIgnoreCase(clean);
            if (explained && !clean.equals(known.getName())) {
                try {
                    known.setName(clean);
                } catch (RuntimeException e) {
                    logSink.accept("Extension point '" + clean + "': nome non aggiornato (" + e + ").");
                }
            }
            extensionPoints.put(key, known);
            return known;
        }
        IExtensionPoint created = IModelElementFactory.instance().createExtensionPoint();
        created.setName(clean);
        if (description != null && !description.isBlank()) {
            created.setDescription(description);
        }
        boolean attached = false;
        try {
            attached = invokePublic(base, "addExtensionPoint", created) != InvocationResult.NOT_FOUND;
        } catch (RuntimeException e) {
            logSink.accept("Extension point '" + clean + "': addExtensionPoint non riuscito (" + e + "); provo con addChild.");
        }
        if (!attached) {
            try {
                base.addChild(created);
            } catch (RuntimeException e) {
                logSink.accept("Extension point '" + clean + "': non agganciabile allo use case base (" + e + ").");
            }
        }
        extensionPoints.put(key, created);
        return created;
    }

    /**
     * Gli extension point agganciati allo use case. Nell'Open API di VP 17.3 sono FIGLI del model dello use case
     * ({@code toChildArray(MODEL_TYPE_EXTENSION_POINT)}); la reflection su {@code toExtensionPointArray} resta come ripiego.
     */
    private static List<IExtensionPoint> listExtensionPoints(IUseCase base) {
        List<IExtensionPoint> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<Object> candidates = new ArrayList<>();
        try {
            IModelElement[] children = base.toChildArray(IModelElementFactory.MODEL_TYPE_EXTENSION_POINT);
            if (children != null) {
                candidates.addAll(Arrays.asList(children));
            }
        } catch (RuntimeException ignored) { /* si prova sotto */ }
        if (candidates.isEmpty()) {
            try {
                IModelElement[] all = base.toChildArray();
                if (all != null) {
                    candidates.addAll(Arrays.asList(all));
                }
            } catch (RuntimeException ignored) { /* nessun figlio leggibile */ }
        }
        Object array = invokeValue(base, "toExtensionPointArray");
        if (array instanceof Object[]) {
            candidates.addAll(Arrays.asList((Object[]) array));
        }
        for (Object o : candidates) {
            if (o instanceof IExtensionPoint) {
                IExtensionPoint p = (IExtensionPoint) o;
                String id = p.getId();
                if (id == null || seen.add(id)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    private static IExtensionPoint findExtensionPoint(IUseCase base, String name) {
        for (IExtensionPoint point : listExtensionPoints(base)) {
            String n = point.getName();
            if (n != null && DiagramPlanner.extensionPointKey(n).equalsIgnoreCase(DiagramPlanner.extensionPointKey(name))) {
                return point;
            }
        }
        return null;
    }

    private static boolean isPlaceholderPoint(IExtensionPoint point) {
        String n = point == null ? null : point.getName();
        return n == null || n.isBlank() || PLACEHOLDER_EP.matcher(n).matches();
    }

    /** Riconciliazione finale: ogni extend punta all'extension point col nome reale; via i segnaposto di tutto il progetto. */
    private void reconcileExtensionPoints() {
        for (ExtendRecord record : extendRecords) {
            if (!(record.extendModel instanceof IExtend)) continue;
            IExtend extend = (IExtend) record.extendModel;
            String wanted = extensionPointNameOf(record.extension, String.valueOf(record.extension.getId()));
            IExtensionPoint current = extensionPointOf(extend);
            if (current != null && !isPlaceholderPoint(current) && DiagramPlanner.extensionPointKey(current.getName()).equalsIgnoreCase(wanted)) continue;
            IExtensionPoint target = extensionPointOn(record.base, wanted, null);
            try {
                extend.setExtensionPoint(target);
            } catch (RuntimeException e) {
                logSink.accept("<<extend>> " + record.extension.getName() + " -> " + record.base.getName() + ": extension point non agganciato (" + e + ").");
            }
        }
        purgePlaceholderExtensionPoints(null);
    }

    /**
     * Elimina dal MODELLO gli extension point che non rappresentano un'estensione reale: il segnaposto {@code "ExtensionPoint"} (o con nome
     * vuoto) che VP crea da solo, che violerebbe "Each ExtensionPoint has a unique name within a UseCase" (OMG UML 2.5.1, 18.1.3.2, p. 641). Prima di cancellare un segnaposto ancora
     * referenziato, l'{@code IExtend} e' riagganciato all'extension point col nome reale dell'estensione.
     *
     * @param scope use case da ripulire; {@code null} = tutti gli {@code IUseCase} del progetto (piu' quelli di questa sessione)
     */
    private void purgePlaceholderExtensionPoints(List<IUseCase> scope) {
        List<IUseCase> useCases = new ArrayList<>();
        Set<String> seenUc = new HashSet<>();
        List<Object> pool = new ArrayList<>();
        if (scope != null) {
            pool.addAll(scope);
        } else {
            pool.addAll(useCaseElements.values());
            pool.addAll(VpModelLookup.elementsOfType(IModelElementFactory.MODEL_TYPE_USE_CASE));
        }
        for (Object o : pool) {
            if (o instanceof IUseCase && seenUc.add(String.valueOf(((IUseCase) o).getId()))) {
                useCases.add((IUseCase) o);
            }
        }
        List<IExtend> extendsInModel = new ArrayList<>();
        Set<String> seenExt = new HashSet<>();
        for (ExtendRecord record : extendRecords) {
            if (record.extendModel instanceof IExtend && seenExt.add(String.valueOf(record.extendModel.getId()))) {
                extendsInModel.add((IExtend) record.extendModel);
            }
        }
        for (Object o : VpModelLookup.elementsOfType(IModelElementFactory.MODEL_TYPE_EXTEND)) {
            if (o instanceof IExtend && seenExt.add(String.valueOf(((IExtend) o).getId()))) {
                extendsInModel.add((IExtend) o);
            }
        }
        for (IExtend extend : extendsInModel) {
            IExtensionPoint current = extensionPointOf(extend);
            if (current != null && !isPlaceholderPoint(current)) {
                continue;
            }
            IUseCase[] ends = extendEnds(extend, current);
            if (ends == null) {
                continue;
            }
            String wanted = extensionPointNameOf(ends[1], String.valueOf(ends[1].getId()));
            IExtensionPoint target = extensionPointOn(ends[0], wanted, null);
            try {
                extend.setExtensionPoint(target);
            } catch (RuntimeException e) {
                logSink.accept("<<extend>> " + ends[1].getName() + " -> " + ends[0].getName() + ": extension point non riagganciato (" + e + ").");
            }
        }
        Set<String> referenced = new HashSet<>();
        for (IExtend extend : extendsInModel) {
            IExtensionPoint p = extensionPointOf(extend);
            if (p != null && p.getId() != null) {
                referenced.add(p.getId());
            }
        }
        for (IUseCase uc : useCases) {
            for (IExtensionPoint point : listExtensionPoints(uc)) {
                if (!isPlaceholderPoint(point) || referenced.contains(point.getId())) {
                    continue;
                }
                try {
                    point.delete();
                    placeholderPointsFixed++;
                    extensionPoints.values().removeIf(p -> p == point || (p.getId() != null && p.getId().equals(point.getId())));
                } catch (RuntimeException e) {
                    logSink.accept("Extension point '" + point.getName() + "' di '" + uc.getName() + "' non eliminabile (" + e + "): eliminalo a mano.");
                }
            }
        }
    }

    /** {base, estensione} di un {@code IExtend}: base = chi possiede l'extension point corrente, altrimenti {@code from}. */
    private static IUseCase[] extendEnds(IExtend extend, IExtensionPoint current) {
        Object from = VpModelLookup.endOf(extend, "getFrom");
        Object to = VpModelLookup.endOf(extend, "getTo");
        if (!(from instanceof IUseCase) || !(to instanceof IUseCase)) {
            return null;
        }
        IUseCase base = (IUseCase) from;
        IUseCase extension = (IUseCase) to;
        IModelElement owner = current == null ? null : current.getParent();
        if (owner != null && Objects.equals(owner.getId(), extension.getId())) {
            base = (IUseCase) to;
            extension = (IUseCase) from;
        }
        return new IUseCase[]{base, extension};
    }

    private static IExtensionPoint extensionPointOf(IExtend extend) {
        try {
            Object p = invokeValue(extend, "getExtensionPoint");
            return p instanceof IExtensionPoint ? (IExtensionPoint) p : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Helper di caption e reflection sicura su VP
    // ------------------------------------------------------------------

    /** Etichetta visibile e calcolata da VP sulla geometria corrente (chiamata UNA volta, dopo che le forme sono al loro posto). */
    static void refreshCaption(IDiagramElement element) {
        if (element == null) {
            return;
        }
        try {
            element.resetCaption();
            invokePublic(element, "setShowCaption", Boolean.TRUE);
            Object caption = invokeValue(element, "getCaptionUIModel");
            if (caption != null) {
                invokePublic(caption, "setVisible", Boolean.TRUE);
                invokePublic(caption, "fitSize");
            }
        } catch (RuntimeException ignored) { }
    }

    /**
     * v9.4 (P-7.5.1) - Etichetta {@code <<include>>}/{@code <<extend>>} di un connettore calcolata SUBITO da VP ({@code resetCaptionSize()},
     * {@code resetCaption()}), con lo stesso meccanismo che il plugin usa dalla v7.5 per il nome degli attori e del subject
     * ({@link #refreshCaption}). Evidenza: in tutti i run (v9.0-v9.3) nomi degli attori e titolo del subject sono comparsi in TUTTI i
     * diagrammi, compresi quelli senza etichette dei connettori; le sole etichette che mancavano erano quelle affidate alla richiesta
     * differita ({@code setRequestResetCaption}), che VP esegue alla validazione della vista e che in alcuni diagrammi, durante la sessione,
     * non esegue (le esegue solo al caricamento del progetto). Anche l'esempio ufficiale di VP per il diagramma C4 chiama
     * {@code resetCaption()} sul connettore subito dopo {@code createConnector} (knowhow.visual-paradigm.com/openapi/c4-system-context-diagram).
     * Il calcolo immediato era stato scartato per due cause che non esistono piu': v7.1, forme spostate dopo i connettori (dalla v7.4 nessuna
     * forma si sposta dopo i connettori); v7.4, scarto di ~170 px sui connettori con estremi FIGLI di package/System (dalla v9.1 gli ovali non
     * sono figli grafici del subject). Chiamato come ultima operazione sul diagramma (dopo le ancore delle note, v8.0) e ripetuto a fine disegno
     * e a fine analisi sulla geometria definitiva ({@link #recomputeCaptions}). Le prime due etichette del run vanno nel log con il punto
     * medio atteso e la caption calcolata.
     */
    private void computeCaption(Plan plan, Link l, IDiagramElement connector, Box boxA, Box boxB) {
        computeCaption(connector);
        try {
            ICaptionUIModel caption = connector.getCaptionUIModel();
            if (captionDiagnostics < 2 && caption != null && boxA != null && boxB != null) {
                captionDiagnostics++;
                double[] p0 = DiagramPlanner.border(boxA, boxB.cx() - boxA.cx(), boxB.cy() - boxA.cy());
                double[] p1 = DiagramPlanner.border(boxB, boxA.cx() - boxB.cx(), boxA.cy() - boxB.cy());
                logSink.accept("Diagnostica etichette (" + plan.name + ", " + l.kind + "): punto medio atteso ("
                        + Math.round((p0[0] + p1[0]) / 2) + ", " + Math.round((p0[1] + p1[1]) / 2) + "), caption calcolata da VP ("
                        + caption.getX() + ", " + caption.getY() + ", " + caption.getWidth() + "x" + caption.getHeight() + ", lato "
                        + caption.getSide() + ").");
            }
        } catch (RuntimeException ignored) { /* solo diagnostica */ }
    }

    /** v9.4 - Calcolo immediato della caption di un connettore: visibile, dimensione, posizione. */
    private static void computeCaption(IDiagramElement connector) {
        if (connector == null) return;
        try {
            invokePublic(connector, "setShowCaption", Boolean.TRUE);
            ICaptionUIModel caption = connector.getCaptionUIModel();
            if (caption != null) caption.setVisible(true);
            connector.resetCaptionSize();
            connector.resetCaption();
        } catch (RuntimeException ignored) { /* connettore rimosso */ }
    }

    /**
     * v9.4 (P-7.5.1) - Ricalcola subito le etichette di tutti i connettori {@code <<include>>}/{@code <<extend>>} disegnati e scrive nel log
     * che cosa VP ha calcolato. La diagnostica distingue perche' il calcolo e' sincrono: un'etichetta calcolata ha dimensione non nulla e il
     * centro vicino al punto medio del connettore; una non calcolata resta 0x0. Se al run le etichette risultano tutte calcolate ma mancano
     * nell'export, il difetto non e' nel calcolo ma nella resa di VP (ipotesi diversa, da indagare a parte).
     */
    private void recomputeCaptions(String moment) {
        int total = 0;
        int sized = 0;
        int maxDist = 0;
        String maxWhere = "";
        List<String> unsized = new ArrayList<>();
        for (Map.Entry<String, List<IDiagramElement>> e : captionConnectors.entrySet()) {
            int zeroHere = 0;
            for (IDiagramElement c : e.getValue()) {
                computeCaption(c);
                total++;
                try {
                    ICaptionUIModel cap = c.getCaptionUIModel();
                    if (cap == null || cap.getWidth() <= 0 || cap.getHeight() <= 0) {
                        zeroHere++;
                        continue;
                    }
                    sized++;
                    if (c instanceof com.vp.plugin.diagram.IConnectorUIModel) {
                        double[] mid = polylineMidpoint(((com.vp.plugin.diagram.IConnectorUIModel) c).getPoints());
                        if (mid != null) {
                            int d = (int) Math.round(Math.hypot(cap.getX() + cap.getWidth() / 2.0 - mid[0], cap.getY() + cap.getHeight() / 2.0 - mid[1]));
                            if (d > maxDist) {
                                maxDist = d;
                                maxWhere = e.getKey();
                            }
                        }
                    }
                } catch (RuntimeException ignored) { /* connettore rimosso */ }
            }
            if (zeroHere > 0) unsized.add(e.getKey() + " " + zeroHere);
        }
        if (total == 0) return;
        logSink.accept("Etichette <<include>>/<<extend>> calcolate subito da VP (" + moment + "): " + sized + "/" + total
                + " con dimensione; distanza massima del centro dell'etichetta dal punto medio del connettore " + maxDist + " px"
                + (maxWhere.isEmpty() ? "" : " [" + maxWhere + "]") + (unsized.isEmpty() ? "." : "; SENZA dimensione: " + unsized + "."));
    }

    /** v9.4 - Punto a meta' lunghezza di una spezzata (null se meno di due punti). */
    static double[] polylineMidpoint(Point[] pts) {
        if (pts == null || pts.length < 2) return null;
        double len = 0;
        for (int i = 1; i < pts.length; i++) len += pts[i].distance(pts[i - 1]);
        double half = len / 2;
        for (int i = 1; i < pts.length; i++) {
            double seg = pts[i].distance(pts[i - 1]);
            if (seg >= half && seg > 0) {
                double t = half / seg;
                return new double[]{pts[i - 1].x + t * (pts[i].x - pts[i - 1].x), pts[i - 1].y + t * (pts[i].y - pts[i - 1].y)};
            }
            half -= seg;
        }
        return new double[]{pts[pts.length - 1].x, pts[pts.length - 1].y};
    }

    /**
     * v9.2 (P-9.1.16, P-7.5.1) - Elementi di un diagramma che VP tiene vicino all'origine (entro {@link #ORIGIN_ZONE} px), dove il piano non
     * mette nulla (attori da x = 60, subject da y = 80): forme, connettori e loro etichette. Sostituisce le due diagnostiche della v9.1 (estremi
     * dei connettori a piu' di 12 px dal piano, etichette vuote), che al run davano lo stesso valore in diagrammi sani e rotti. L'unico segno
     * che al run v9.1 distingueva Charge for services dagli altri dodici e' l'export che parte dall'origine: qualcosa di invisibile sta
     * nell'angolo in alto a sinistra. Ipotesi da verificare: sono le etichette, rimaste a (0, 0). Un diagramma sano deve dare una lista vuota,
     * ma solo se letto DOPO che VP ha ricalcolato le etichette: a fine analisi le etichette possono non essere ancora calcolate (lo mostrava la
     * diagnostica della v9.1), quindi la stessa lettura si ripete da "Valida modello vs requisiti", dopo aver aperto i diagrammi.
     */
    public List<String> originDiagnostics() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, IDiagramUIModel> d : drawnDiagrams.entrySet()) {
            List<String> near = new ArrayList<>();
            int captionsZero = 0, captions = 0;
            // v9.3 - solo le etichette che si vedono: «include»/«extend». Le associazioni hanno una caption vuota, sempre 0x0, che alla
            // validazione del run v9.2 mescolava i conteggi (Services management 4/7 = le 4 associazioni, con le 3 etichette calcolate)
            Set<IDiagramElement> labelled = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            List<IDiagramElement> cc = captionConnectors.get(d.getKey());
            if (cc != null) labelled.addAll(cc);
            try {
                for (IDiagramElement e : d.getValue().toDiagramElementArray()) {
                    String what = e.getModelElement() == null ? e.getClass().getSimpleName() : e.getModelElement().getModelType() + " '"
                            + e.getModelElement().getName() + "'";
                    if (e.getX() < ORIGIN_ZONE && e.getY() < ORIGIN_ZONE) near.add(what + " a (" + e.getX() + "," + e.getY() + ")");
                    ICaptionUIModel cap = e.getCaptionUIModel();
                    if (cap != null && e instanceof com.vp.plugin.diagram.IConnectorUIModel && labelled.contains(e)) {
                        captions++;
                        if (cap.getWidth() <= 0 || cap.getHeight() <= 0) captionsZero++;
                        if (cap.getX() < ORIGIN_ZONE && cap.getY() < ORIGIN_ZONE) {
                            near.add("etichetta di " + what + " a (" + cap.getX() + "," + cap.getY() + ", " + cap.getWidth() + "x" + cap.getHeight() + ")");
                        }
                    }
                }
            } catch (RuntimeException ex) {
                out.add(d.getKey() + ": diagramma non leggibile (" + ex + ")");
                continue;
            }
            if (!near.isEmpty() || captionsZero > 0) {
                out.add(d.getKey() + ": " + near.size() + " elementi vicino all'origine" + (near.isEmpty() ? "" : " " + near.subList(0, Math.min(3, near.size())))
                        + ", " + captionsZero + "/" + captions + " etichette «include»/«extend» di dimensione nulla");
            }
        }
        return out;
    }

    /** v9.2 (P-9.1.16) - Lato del quadrato attorno all'origine in cui il piano non mette nulla (px). */
    static final int ORIGIN_ZONE = 30;

    /**
     * v9.4 (P-9.2.2, P-9.2.5, P-7.5.1) - Ultima operazione dell'analisi, a misura conclusa, SENZA chiudere ne' riaprire i diagrammi. La v9.3
     * chiudeva e riapriva ogni diagramma nell'ipotesi che equivalesse a ricaricare il progetto: il run v9.3 l'ha smentita (etichette ancora
     * assenti in 3 diagrammi), e chiudere e riaprire, a mano o dal plugin, e' escluso dall'utente (2026-12-16) come rimedio. Restano le due
     * correzioni che il run v9.3 ha verificato, fatte sul diagramma aperto come qualunque modifica:
     * <ol>
     *   <li>ovali e attori tornano ai bordi del piano, se VP li ha cambiati (oltre 2 px): VP adatta l'altezza dell'ovale al testo quando la
     *       misura scrive stereotipo e {cfp} (P-9.2.2, Room management);</li>
     *   <li>ogni connettore torna ai punti passati alla creazione, se VP li ha cambiati (oltre 2 px; P-9.2.5);</li>
     * </ol>
     * poi le etichette «include»/«extend» si ricalcolano subito sulla geometria definitiva ({@link #recomputeCaptions}). Il log separa i
     * connettori con un numero di punti diverso da quello passato (la v9.3 li sommava allo scarto con +1000, e lo scarto superava i mille
     * pixel in tutti i diagrammi, senza distinguere nulla).
     */
    private void finalizeDiagrams(Structure structure) {
        logPinDiagnostics("prima della sistemazione finale");
        int diagrams = 0;
        int shapesFixed = 0;
        int connectorsFixed = 0;
        int countChanged = 0;
        List<String> deviations = new ArrayList<>();
        for (Map.Entry<String, IDiagramUIModel> d : drawnDiagrams.entrySet()) {
            Plan plan = drawnPlans.get(d.getKey());
            Map<String, IDiagramElement> views = planViews.get(d.getKey());
            if (plan == null || views == null || plan.kind == DiagramPlanner.Kind.OVERVIEW) continue;
            int shapes = 0;
            int maxShape = 0;
            List<Box> boxes = new ArrayList<>();
            List<IDiagramElement> shapeViews = new ArrayList<>();
            for (UcBox ub : plan.useCases) {
                boxes.add(ub);
                shapeViews.add(views.get("uc:" + ub.ucId));
            }
            for (ActorBox ab : plan.actors) {
                boxes.add(ab);
                shapeViews.add(views.get("actor:" + ab.key));
            }
            for (int i = 0; i < boxes.size(); i++) {
                IDiagramElement v = shapeViews.get(i);
                Box b = boxes.get(i);
                if (!(v instanceof IShapeUIModel)) continue;
                try {
                    int dev = Math.max(Math.max(Math.abs(v.getX() - b.x), Math.abs(v.getY() - b.y)),
                            Math.max(Math.abs(v.getWidth() - b.w), Math.abs(v.getHeight() - b.h)));
                    maxShape = Math.max(maxShape, dev);
                    if (dev > 2) {
                        place(v, b);
                        shapes++;
                    }
                } catch (RuntimeException ignored) { /* forma rimossa */ }
            }
            int conns = 0;
            int maxPoint = 0;
            int countHere = 0;
            Map<Link, IDiagramElement> connectors = planConnectors.get(d.getKey());
            if (connectors != null) {
                for (IDiagramElement c : connectors.values()) {
                    Point[] want = passedPoints.get(c);
                    if (want == null || !(c instanceof com.vp.plugin.diagram.IConnectorUIModel)) continue;
                    com.vp.plugin.diagram.IConnectorUIModel cm = (com.vp.plugin.diagram.IConnectorUIModel) c;
                    try {
                        Point[] got = cm.getPoints();
                        int dev = pointsDeviation(got, want);
                        if (got != null && got.length == want.length) maxPoint = Math.max(maxPoint, dev);
                        else countHere++;
                        if (dev > 2) {
                            cm.clearPoints();
                            for (Point p : want) cm.addPoint(new Point(p));
                            conns++;
                        }
                    } catch (RuntimeException ignored) { /* connettore rimosso */ }
                }
            }
            diagrams++;
            shapesFixed += shapes;
            connectorsFixed += conns;
            countChanged += countHere;
            deviations.add(d.getKey() + " " + maxPoint + "/" + maxShape + (countHere > 0 ? " (" + countHere + " con altri punti)" : ""));
            if (shapes > 0 || conns > 0) {
                logSink.accept("Sistemazione finale [" + d.getKey() + "]: " + shapes + " forme riportate al piano (scarto massimo " + maxShape
                        + " px), " + conns + " connettori riportati ai punti del piano (scarto massimo " + maxPoint + " px fra quelli con lo"
                        + " stesso numero di punti; " + countHere + " con un numero di punti diverso).");
            }
        }
        if (shapesFixed > 0) settleOwnership(structure);          // un ovale rimesso al suo posto non deve cambiare proprietario
        if (USE_PINS) pinAll();
        logSink.accept("Sistemazione finale (diagrammi aperti, nessuna chiusura): " + diagrams + " diagrammi, " + shapesFixed + " forme e "
                + connectorsFixed + " connettori riportati al piano, " + countChanged + " connettori con un numero di punti diverso da quello"
                + " passato. Scarto massimo connettori/forme in px per diagramma: " + deviations + ".");
        recomputeCaptions("fine analisi");
    }

    /**
     * v10.1.3 (P-7.5.3, P-9.3.2, P-8.4.3) - Pin degli estremi. Con i pin di tipo "nessuno" (tutti, nei run v9.4-v10.1.2) VP ricalcola gli
     * estremi con una regola propria: per un attore usa il riquadro di figura ED etichetta, e un'associazione che scende ripida parte
     * dall'angolo sotto l'etichetta, staccata dalla figura (log v10.1.2, Room management: "relativo (1.480, 1.200)" della forma dell'attore;
     * Services management); in Hotel stay l'extend Calculate total bill -> View reservation details parte dal fondo dell'ovale invece che dal
     * lato del piano e barra una nota. Qui ogni connettore riceve pin di tipo ratio sui due estremi del piano. Il significato del ratio non e'
     * documentato (Javadoc di IConnectorUIModel senza descrizioni; guida utente, "Pinning connector ends": un pin permanente resta anche se le
     * forme si spostano): si usa la posizione relativa nella forma, da 0 a 1 dall'angolo in alto a sinistra, la stessa della diagnostica. Se
     * subito dopo VP riporta un estremo a piu' di {@link #PIN_TOLERANCE} px dal piano, il connettore torna a pin "nessuno" con i punti del
     * piano, come prima della v10.1.3: il pin non peggiora mai il disegno che VP accetta. Da verificare al run (diagnostica dopo i pin).
     */
    static final boolean USE_PINS = true;
    static final int PIN_TOLERANCE = 6;

    private void pinAll() {
        int pinned = 0, reverted = 0, failed = 0;
        List<String> revertedSamples = new ArrayList<>(), uncovered = new ArrayList<>();
        for (Map.Entry<String, Map<Link, IDiagramElement>> d : planConnectors.entrySet()) {
            Plan plan = drawnPlans.get(d.getKey());
            if (plan == null || plan.kind == DiagramPlanner.Kind.OVERVIEW) continue;
            for (Map.Entry<Link, IDiagramElement> e : d.getValue().entrySet()) {
                IDiagramElement c = e.getValue();
                Point[] want = passedPoints.get(c);
                if (want == null || want.length < 2 || !(c instanceof com.vp.plugin.diagram.IConnectorUIModel)) continue;
                com.vp.plugin.diagram.IConnectorUIModel cm = (com.vp.plugin.diagram.IConnectorUIModel) c;
                try {
                    int dev = pinEnds(cm, want);
                    if (dev < 0) {
                        failed++;
                    } else if (dev > PIN_TOLERANCE) {
                        reverted++;
                        if (revertedSamples.size() < 5) revertedSamples.add(d.getKey() + ": " + e.getKey() + " (" + (dev == Integer.MAX_VALUE ? "nessun punto" : dev + " px") + ")");
                    } else {
                        pinned++;
                    }
                    String outside = coverPoints(cm, want);
                    if (outside != null) uncovered.add(d.getKey() + ": " + e.getKey() + " " + outside);
                } catch (RuntimeException ex) {
                    failed++;
                }
            }
        }
        logSink.accept("Pin degli estremi (P-7.5.3): " + pinned + " connettori con pin di tipo ratio, " + reverted + " riportati a pin \"nessuno\" perche' "
                + "VP spostava un estremo di oltre " + PIN_TOLERANCE + " px dal piano" + (revertedSamples.isEmpty() ? "" : " " + revertedSamples) + ", "
                + failed + " non impostati.");
        logSink.accept("Area dei connettori (P-7.5.3): " + (uncovered.isEmpty() ? "contiene tutti i punti." : uncovered.size() + " connettori con punti fuori: " + uncovered + "."));
        logPinDiagnostics("dopo i pin");
    }

    /**
     * v10.1.8 (P-7.5.3) - I pin si mettono appena il connettore esiste. VP disegna un connettore solo dentro il rettangolo dei punti che aveva
     * quando lo ha calcolato, allargato di circa 50 px: se gli estremi li sposta dopo ({@link #pinAll}, sistemazione finale), il pezzo che esce
     * dal rettangolo non si vede. Era la causa dei connettori staccati e della punta mancante in Book a room, gli stessi quattro in tutti i
     * run dalla v9.4 alla v10.1.6 (misura sugli screenshot, out/s9/tool/ritaglio.py).
     */
    private void pinNow(IDiagramElement c, Point[] want) {
        if (!(c instanceof com.vp.plugin.diagram.IConnectorUIModel)) return;
        try {
            pinEnds((com.vp.plugin.diagram.IConnectorUIModel) c, want);
        } catch (RuntimeException ignored) { /* ci riprova pinAll */ }
    }

    /**
     * Pin di tipo ratio sui due estremi del piano. Restituisce di quanti px VP se ne scosta; oltre {@link #PIN_TOLERANCE} i pin sono stati
     * tolti e i punti rimessi, -1 se manca una forma.
     */
    static int pinEnds(com.vp.plugin.diagram.IConnectorUIModel cm, Point[] want) {
        java.awt.geom.Point2D rf = pinRatio(cm.getFromShape(), want[0]);
        java.awt.geom.Point2D rt = pinRatio(cm.getToShape(), want[want.length - 1]);
        if (rf == null || rt == null) return -1;
        cm.setFromPinType(com.vp.plugin.diagram.IConnectorUIModel.PINTYPE_RATIO);
        cm.setFromPinRatio(rf);
        cm.setToPinType(com.vp.plugin.diagram.IConnectorUIModel.PINTYPE_RATIO);
        cm.setToPinRatio(rt);
        Point[] got = cm.getPoints();
        int dev = got == null || got.length < 2 ? Integer.MAX_VALUE
                : Math.max(endDeviation(got[0], want[0]), endDeviation(got[got.length - 1], want[want.length - 1]));
        if (dev > PIN_TOLERANCE) {
            cm.setFromPinType(com.vp.plugin.diagram.IConnectorUIModel.PINTYPE_NONE);
            cm.setToPinType(com.vp.plugin.diagram.IConnectorUIModel.PINTYPE_NONE);
            setPoints(cm, want);
        }
        return dev;
    }

    private static void setPoints(com.vp.plugin.diagram.IConnectorUIModel cm, Point[] want) {
        cm.clearPoints();
        for (Point p : want) cm.addPoint(new Point(p));
    }

    /**
     * Se il rettangolo che VP tiene per il connettore non contiene i suoi punti, lo si allarga e si rimettono i punti se VP li ha mossi.
     * Restituisce che cosa ha trovato, per il log, o null se il rettangolo andava bene.
     */
    private static String coverPoints(com.vp.plugin.diagram.IConnectorUIModel cm, Point[] want) {
        java.awt.Rectangle now = new java.awt.Rectangle(cm.getX(), cm.getY(), cm.getWidth(), cm.getHeight());
        java.awt.Rectangle need = boundsOf(want);
        java.awt.Rectangle slack = new java.awt.Rectangle(now);
        slack.grow(2, 2);
        if (slack.contains(need)) return null;
        java.awt.Rectangle all = now.isEmpty() ? need : now.union(need);
        cm.setBounds(all.x, all.y, all.width, all.height);
        if (pointsDeviation(cm.getPoints(), want) > PIN_TOLERANCE) setPoints(cm, want);
        return "area " + text(now) + ", serviva " + text(need) + ", ora " + text(new java.awt.Rectangle(cm.getX(), cm.getY(), cm.getWidth(), cm.getHeight()))
                + ", scarto dei punti " + pointsDeviation(cm.getPoints(), want) + " px";
    }

    /** Il rettangolo dei punti, largo e alto almeno 1 px anche per una linea orizzontale o verticale. */
    static java.awt.Rectangle boundsOf(Point[] points) {
        java.awt.Rectangle r = new java.awt.Rectangle(points[0].x, points[0].y, 1, 1);
        for (Point p : points) r = r.union(new java.awt.Rectangle(p.x, p.y, 1, 1));
        return r;
    }

    private static String text(java.awt.Rectangle r) { return "(" + r.x + ", " + r.y + ", " + r.width + "x" + r.height + ")"; }

    /** Posizione relativa di un punto nella forma (0..1 dall'angolo in alto a sinistra), limitata alla forma; null se la forma non c'e'. */
    static java.awt.geom.Point2D pinRatio(IShapeUIModel shape, Point p) {
        if (shape == null || p == null || shape.getWidth() <= 0 || shape.getHeight() <= 0) return null;
        return pinRatio(shape.getX(), shape.getY(), shape.getWidth(), shape.getHeight(), p);
    }

    static java.awt.geom.Point2D pinRatio(int x, int y, int w, int h, Point p) {
        double rx = Math.max(0, Math.min(1, (p.x - x) / (double) w));
        double ry = Math.max(0, Math.min(1, (p.y - y) / (double) h));
        return new java.awt.geom.Point2D.Double(rx, ry);
    }

    private static int endDeviation(Point a, Point b) {
        if (a == null || b == null) return Integer.MAX_VALUE;
        return Math.max(Math.abs(a.x - b.x), Math.abs(a.y - b.y));
    }

    /** v9.4 (P-7.5.3) - Diagrammi campione della diagnostica dei pin: un diagramma senza note, quello di P-9.0.14, quello di P-8.4.3. */
    static final List<String> PIN_SAMPLE_DIAGRAMS = java.util.Arrays.asList("Room management", "Reservation Management", "Hotel stay",
            "Services management", "Customers management");

    /**
     * v9.4 (P-7.5.3, P-9.0.14, P-8.4.3, P-9.3.2) - SOLA LETTURA, prima che la sistemazione finale tocchi i punti: per ogni connettore dei
     * diagrammi campione, i valori con cui VP aggancia gli estremi alle forme ({@code getFromPinType}, {@code getFromPinRatio},
     * {@code isUseFromShapeCenter}, {@code getFromShapeXDiff/YDiff} e i corrispondenti "To"), accanto all'estremo reale e alla sua posizione
     * relativa nella forma ((x - X) / L, (y - Y) / A). L'API li ha (verificati con {@code javap}: {@code PINTYPE_NONE} = 1,
     * {@code PINTYPE_RATIO} = 2) ma il Javadoc di VP non ne descrive il significato. Il confronto fra ratio e posizione relativa dice se un
     * pin di tipo ratio fissa l'estremo in un punto della forma: e' la premessa per far rispettare a VP gli estremi del piano (VP oggi li
     * ricalcola, P-7.5.3). Nessuna modifica: la scelta si fa dopo il run, sui valori.
     */
    private void logPinDiagnostics(String stage) {
        int lines = 0;
        for (String name : PIN_SAMPLE_DIAGRAMS) {
            Map<Link, IDiagramElement> connectors = planConnectors.get(name);
            if (connectors == null) continue;
            for (Map.Entry<Link, IDiagramElement> e : connectors.entrySet()) {
                if (!(e.getValue() instanceof com.vp.plugin.diagram.IConnectorUIModel)) continue;
                com.vp.plugin.diagram.IConnectorUIModel c = (com.vp.plugin.diagram.IConnectorUIModel) e.getValue();
                try {
                    Point[] pts = c.getPoints();
                    Point first = pts == null || pts.length == 0 ? null : pts[0];
                    Point last = pts == null || pts.length == 0 ? null : pts[pts.length - 1];
                    logSink.accept("Diagnostica pin, " + stage + " [" + name + "] " + e.getKey().kind + " " + e.getKey().from + " -> " + e.getKey().to + " ("
                            + (pts == null ? 0 : pts.length) + " punti): DA " + pinEnd(c.getFromPinType(), c.getFromPinRatio(), c.isUseFromShapeCenter(),
                            c.getFromShapeXDiff(), c.getFromShapeYDiff(), first, c.getFromShape()) + "; A " + pinEnd(c.getToPinType(), c.getToPinRatio(),
                            c.isUseToShapeCenter(), c.getToShapeXDiff(), c.getToShapeYDiff(), last, c.getToShape()) + ".");
                    lines++;
                } catch (RuntimeException ex) {
                    logSink.accept("Diagnostica pin [" + name + "] " + e.getKey() + ": non leggibile (" + ex + ").");
                }
            }
        }
        if (lines > 0) logSink.accept("Diagnostica pin: " + lines + " connettori letti (PINTYPE_NONE = 1, PINTYPE_RATIO = 2), " + stage + ".");
    }

    /** v9.4 - Un estremo nella diagnostica dei pin: tipo, ratio, centro, diff, punto reale, forma e posizione relativa del punto nella forma. */
    static String pinEnd(int type, java.awt.geom.Point2D ratio, boolean center, int xDiff, int yDiff, Point p, IShapeUIModel shape) {
        StringBuilder sb = new StringBuilder();
        sb.append("pin ").append(type).append(" ratio ")
                .append(ratio == null ? "-" : String.format(java.util.Locale.ROOT, "(%.3f, %.3f)", ratio.getX(), ratio.getY()))
                .append(" centro ").append(center).append(" diff (").append(xDiff).append(", ").append(yDiff).append(")");
        sb.append(" punto ").append(p == null ? "-" : "(" + p.x + ", " + p.y + ")");
        if (shape != null) {
            int x = shape.getX(), y = shape.getY(), w = shape.getWidth(), h = shape.getHeight();
            sb.append(" forma (").append(x).append(", ").append(y).append(", ").append(w).append("x").append(h).append(")");
            if (p != null && w > 0 && h > 0) {
                sb.append(String.format(java.util.Locale.ROOT, " relativo (%.3f, %.3f)", (p.x - x) / (double) w, (p.y - y) / (double) h));
            }
        }
        return sb.toString();
    }

    /** v9.3 - Scarto massimo (px) fra i punti di un connettore su VP e quelli passati; numero di punti diverso = scarto massimo dei punti comuni + 1000. */
    static int pointsDeviation(Point[] got, Point[] want) {
        if (got == null || want == null) return 0;
        int dev = 0;
        int n = Math.min(got.length, want.length);
        for (int i = 0; i < n; i++) {
            if (got[i] == null || want[i] == null) continue;
            dev = Math.max(dev, Math.max(Math.abs(got[i].x - want[i].x), Math.abs(got[i].y - want[i].y)));
        }
        return got.length == want.length ? dev : dev + 1000;
    }

    /** v9.2 (P-9.1.16) - La diagnostica dell'origine nel log di fine analisi (vedi {@link #originDiagnostics}). */
    private void logOriginDiagnostics() {
        List<String> lines = originDiagnostics();
        if (lines.isEmpty()) {
            logSink.accept("Diagnostica dell'origine (P-7.5.1): nessun elemento vicino all'origine e nessuna etichetta vuota nei diagrammi disegnati.");
            return;
        }
        for (String l : lines) logSink.accept("Diagnostica dell'origine (P-7.5.1) [fine analisi, etichette forse non ancora ricalcolate] " + l + ".");
    }

    /**
     * v8.2 (P-7.5.3, P-8.1.4) - A fine analisi, senza aprire diagrammi: una riga SOLO per le ancore i cui punti su VP differiscono dal piano
     * (oltre 2 px), con i punti reali del connettore annotato. Run v8.1 (log dell'utente): le 4 ancore identiche al piano stanno tutte su
     * connettori ORIZZONTALI, le 7 diverse tutte su connettori OBLIQUI, con l'arrivo 22-46 px fuori dalla retta pianificata: VP traccia i
     * connettori obliqui diversamente dal piano. I punti del connettore servono a modellare come.
     */
    private void logAnchorMismatches() {
        int same = 0;
        for (Object[] an : anchorConnectors) {
            IDiagramElement c = (IDiagramElement) an[1];
            double[][] planned = (double[][]) an[2];
            Point[] pts = null;
            try {
                if (c instanceof com.vp.plugin.diagram.IConnectorUIModel) pts = ((com.vp.plugin.diagram.IConnectorUIModel) c).getPoints();
            } catch (RuntimeException ignored) { /* ancora eliminata (diagramma ridisegnato) */ }
            if (pts == null || pts.length < 2 || planned == null) continue;
            Point a = pts[0];
            Point b = pts[pts.length - 1];
            boolean equal = Math.abs(a.x - planned[0][0]) <= 2 && Math.abs(a.y - planned[0][1]) <= 2
                    && Math.abs(b.x - planned[1][0]) <= 2 && Math.abs(b.y - planned[1][1]) <= 2;
            if (equal || remakeAnchor(an, b, planned[1])) same++;
            else logSink.accept(describeAnchor((String) an[0], c, planned) + " Connettore annotato su VP: " + pointsOf(an.length > 3 ? an[3] : null) + ".");
        }
        if (!anchorConnectors.isEmpty()) logSink.accept("Ancore delle note: " + same + "/" + anchorConnectors.size() + " come pianificate.");
    }

    /**
     * P-9.1.18 - Un'ancora che VP ha portato lontano dal punto previsto (Hotel stay: all'angolo della linea spezzata, dove arrivano anche le
     * altre) si ricrea una volta, a disegno finito. A parita' di codice VP a volte la mette giusta e a volte no (Menu management: v10.1.5 e
     * v10.1.8). Se neanche la seconda e' al suo posto si tiene la prima.
     * @return true se la nuova e' dove dice il piano
     */
    private boolean remakeAnchor(Object[] an, Point end, double[] wanted) {
        if (Math.hypot(end.x - wanted[0], end.y - wanted[1]) < 30) return false;            // vicino al punto giusto si legge lo stesso
        IDiagramElement old = (IDiagramElement) an[1], target = (IDiagramElement) an[3], noteView = (IDiagramElement) an[5];
        double[][] seg = (double[][]) an[2];
        IAnchor a = IModelElementFactory.instance().createAnchor();
        try {
            a.setFrom(noteView.getModelElement());
            a.setTo(target.getModelElement());
            IDiagramElement c = diagramManager.createConnector((IDiagramUIModel) an[4], a, noteView, target, new Point[]{
                    new Point((int) Math.round(seg[0][0]), (int) Math.round(seg[0][1])), new Point((int) Math.round(seg[1][0]), (int) Math.round(seg[1][1]))});
            Point[] pts = c instanceof com.vp.plugin.diagram.IConnectorUIModel ? ((com.vp.plugin.diagram.IConnectorUIModel) c).getPoints() : null;
            if (pts != null && pts.length >= 2 && Math.hypot(pts[pts.length - 1].x - wanted[0], pts[pts.length - 1].y - wanted[1]) < 30) {
                IModelElement first = old.getModelElement();
                old.deleteViewOnly();
                if (first != null) quietly(first::delete);
                an[1] = c;
                logSink.accept("Ancora di una nota ricreata in [" + an[0] + "]: ora arriva a (" + pts[pts.length - 1].x + "," + pts[pts.length - 1].y + ").");
                return true;
            }
        } catch (RuntimeException e) {
            logSink.accept("Ancora di una nota non ricreata in [" + an[0] + "]: " + e + ".");
        }
        quietly(a::delete);
        return false;
    }

    /** v8.2 - I punti reali di un connettore ("?" se non e' un connettore o e' stato eliminato). */
    private static String pointsOf(Object connector) {
        StringBuilder sb = new StringBuilder();
        try {
            if (connector instanceof com.vp.plugin.diagram.IConnectorUIModel) {
                Point[] pts = ((com.vp.plugin.diagram.IConnectorUIModel) connector).getPoints();
                if (pts != null) for (Point p : pts) sb.append(sb.length() == 0 ? "" : " ").append("(").append(p.x).append(",").append(p.y).append(")");
            }
        } catch (RuntimeException ignored) { /* eliminato */ }
        return sb.length() == 0 ? "?" : sb.toString();
    }

    /** Punti reali dell'ancora di una nota contro il segmento pianificato (bordo della nota -> punto medio del connettore). */
    private static String describeAnchor(String diagram, IDiagramElement anchor, double[][] planned) {
        StringBuilder real = new StringBuilder();
        if (anchor instanceof com.vp.plugin.diagram.IConnectorUIModel) {
            Point[] pts = ((com.vp.plugin.diagram.IConnectorUIModel) anchor).getPoints();
            if (pts != null) for (Point p : pts) real.append(real.length() == 0 ? "" : " ").append("(").append(p.x).append(",").append(p.y).append(")");
        }
        String plan = planned == null ? "-" : "(" + Math.round(planned[0][0]) + "," + Math.round(planned[0][1]) + ") (" + Math.round(planned[1][0])
                + "," + Math.round(planned[1][1]) + ")";
        return "Diagnostica ancora [" + diagram + "]: reale " + (real.length() == 0 ? "?" : real) + ", pianificata " + plan + ".";
    }

    private enum InvocationResult { NOT_FOUND, INVOKED_NULL }

    private static Object invokePublic(Object target, String methodName, Object... args) {
        if (target == null) {
            return InvocationResult.NOT_FOUND;
        }
        Method m = findCompatiblePublicMethod(target.getClass(), methodName, args);
        if (m == null) {
            return InvocationResult.NOT_FOUND;
        }
        try {
            Object res = m.invoke(target, args);
            return res == null ? InvocationResult.INVOKED_NULL : res;
        } catch (IllegalAccessException | InvocationTargetException e) {
            Throwable cause = (e instanceof InvocationTargetException && e.getCause() != null) ? e.getCause() : e;
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof LinkageError) {
                throw (LinkageError) cause;
            }
            return InvocationResult.NOT_FOUND;
        }
    }

    static Object invokeValue(Object target, String methodName, Object... args) {
        Object res = invokePublic(target, methodName, args);
        return (res instanceof InvocationResult) ? null : res;
    }

    private static Method findCompatiblePublicMethod(Class<?> start, String name, Object[] args) {
        Deque<Class<?>> queue = new ArrayDeque<>();
        Set<Class<?>> seen = new HashSet<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            Class<?> k = queue.poll();
            if (k == null || !seen.add(k)) {
                continue;
            }
            if (Modifier.isPublic(k.getModifiers())) {
                for (Method m : k.getMethods()) {
                    if (!m.getName().equals(name) || m.getParameterCount() != args.length) {
                        continue;
                    }
                    if (!Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
                        continue;
                    }
                    if (paramsMatch(m.getParameterTypes(), args)) {
                        return m;
                    }
                }
            }
            if (k.getSuperclass() != null) {
                queue.add(k.getSuperclass());
            }
            queue.addAll(Arrays.asList(k.getInterfaces()));
        }
        return null;
    }

    private static boolean paramsMatch(Class<?>[] paramTypes, Object[] args) {
        for (int i = 0; i < paramTypes.length; i++) {
            Class<?> p = paramTypes[i];
            Object a = args[i];
            if (a == null) {
                if (p.isPrimitive()) {
                    return false;
                }
                continue;
            }
            Class<?> ac = a.getClass();
            if (p.isAssignableFrom(ac)) {
                continue;
            }
            if (p == int.class && ac == Integer.class) continue;
            if (p == boolean.class && ac == Boolean.class) continue;
            if (p == double.class && ac == Double.class) continue;
            if (p == float.class && ac == Float.class) continue;
            if (p == long.class && ac == Long.class) continue;
            return false;
        }
        return true;
    }
}
