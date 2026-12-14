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
import com.vp.plugin.diagram.IUseCaseDiagramUIModel;
import com.vp.plugin.diagram.shape.ISystemUIModel;
import com.vp.plugin.model.IActor;
import com.vp.plugin.model.IAnchor;
import com.vp.plugin.model.IAssociation;
import com.vp.plugin.model.IDependency;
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
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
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
 *       ALLA FINE crea i connettori, con la RICHIESTA di ricalcolo dell'etichetta, {@code setRequestResetCaption}); {@link #completeDrawing}
 *       fissa master view ed extension point. Il servizio chiama i tre passi all'inizio dell'analisi, ciascuno in un proprio task sull'EDT.</li>
 *   <li>Durante la misura cambiano solo stereotipo e tagged value delle forme ({@link VisualFeedbackApplier#applyToUseCase}).</li>
 *   <li>{@link #finish} (fine analisi o interruzione) ripianifica sul modello finale e ridisegna da capo solo i diagrammi il cui piano e'
 *       cambiato. Nessuna forma viene mai spostata dopo i connettori.</li>
 * </ol>
 *
 * <h3>Regole UML 2.x applicate (dal documento, mai dai nomi)</h3>
 * <ul>
 *   <li><b>Un solo {@code ISystem}</b> alla radice del progetto, con il nome del software: ogni diagramma ne mostra una vista.</li>
 *   <li><b>{@code IPackage} = raggruppamento logico</b> (sottosistema &gt; area, e area &gt; area annidata): le forme dei package stanno
 *       DENTRO il System con i loro use case come figli reali. Uno use case di un altro package e' una vista ausiliaria dentro la forma del
 *       SUO package; fuori dal System restano solo gli attori.</li>
 *   <li><b>Il diagramma e' una proiezione del modello</b>: un package disegnato dentro un altro e' anche posseduto da lui nel modello; gli use
 *       case delle aree "inline" (intestazione che E' lo use case) appartengono al package del sottosistema.</li>
 *   <li><b>Associazioni</b> solo verso gli use case che l'attore avvia direttamente; le associazioni del plugin che il documento non
 *       giustifica piu' (es. verso uno use case solo incluso) sono rimosse dal modello.</li>
 *   <li><b>{@code <<extend>>}</b>: {@code from} = base, {@code to} = estensione, extension point reale col nome dell'estensione, condizione
 *       nel modello ({@code IExtend.setCondition}) e nota UML "condition: {...} / extension point: ..." ancorata al connettore.</li>
 *   <li><b>Nessun {@code <<CFP:0>>}</b> e nessuna etichetta di misura sulle viste ausiliarie (vedi
 *       {@link VisualFeedbackApplier#hideMeasurementOnAuxiliaryViews}).</li>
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

    /** Come si dispongono le forme. */
    public enum LayoutStyle {
        /** v7.4 - DEFAULT. Geometria del {@link DiagramPlanner}: deterministica, nessun auto-layout di VP, nessuna forma spostata dopo. */
        STRUCTURED,
        /** Geometria del pianificatore, poi auto-layout gerarchico di VP e riposizionamento delle etichette ({@code LAYOUT_LABEL}). */
        HIERARCHICAL,
        /** Come {@link #HIERARCHICAL} con il layout ortogonale di VP. */
        ORTHOGONAL,
        /** Geometria del pianificatore, senza alcun intervento successivo (equivale a {@link #STRUCTURED}). */
        NONE
    }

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

    private static final java.util.regex.Pattern STEP_PREFIX = java.util.regex.Pattern.compile(
            "(?i)^step\\s*(?:no\\.?|n\\.?|nr\\.?|number|#)?\\s*\\d+[a-z]?(?:\\.\\w+)*\\s*[-–—:.]\\s*");

    private final DiagramManager diagramManager = ApplicationManager.instance().getDiagramManager();

    private Consumer<String> logSink = message -> { };
    private LayoutStyle layoutStyle = LayoutStyle.STRUCTURED;

    // ---- stato della sessione ----
    private CosmicJsonModel model;
    private CosmicJsonModel previousModel;
    private ExistingIndex existing;

    /** L'UNICO ISystem del software. */
    private ISystem globalSystem;
    /** System Boundary per-area delle versioni v5.1-v6.x (areaId -&gt; ISystem): svuotati e rimossi. */
    private final Map<String, ISystem> legacySystems = new LinkedHashMap<>();
    private int legacyUseCasesMoved;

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
    /** v8.1 (P-7.5.3) - Ancore create nel run: {nome del diagramma, connettore, segmento pianificato}. */
    private final List<Object[]> anchorConnectors = new ArrayList<>();
    /** v8.0 - Richieste di etichetta del diagramma in costruzione: eseguite dopo le ancore delle note. */
    private final List<Object[]> pendingCaptions = new ArrayList<>();
    private int packageLinksAsDependency;
    private int retiredInlineAreas;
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

    /** Sceglie come disporre le forme (default {@link LayoutStyle#STRUCTURED}). */
    public void setLayoutStyle(LayoutStyle style) {
        this.layoutStyle = (style != null) ? style : LayoutStyle.STRUCTURED;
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
        legacySystems.clear();
        legacyUseCasesMoved = 0;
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
        packageLinksAsDependency = 0;
        retiredInlineAreas = 0;
        abstractWarned = false;
    }

    /**
     * v7.4 - Registra UN use case nel MODEL di VP: l'unico {@code IUseCase} (riusato o creato) nel package della sua area, con nome,
     * descrizione e proprieta' "astratto". Nessuna forma: le forme si disegnano con {@link #planDiagrams} / {@link #drawDiagram}.
     * v8.2 - Chiamato due volte per lo stesso use case: con lo scheletro dal documento (prima del disegno) e con lo use case misurato; la
     * seconda volta aggiorna lo stesso {@code IUseCase} della sessione (nome, descrizione), mai un doppione.
     */
    public void appendUseCase(CosmicJsonModel model, UseCase uc) {
        FunctionalArea area = model.areaOf(uc);
        if (area == null) {
            throw new IllegalStateException("Lo use case [" + uc.id + "] non appartiene ad alcuna area funzionale del modello.");
        }
        this.model = model;
        ensureGlobalSystem(model);
        IPackage pkg = ensureAreaPackage(area);

        IUseCase sessionElement = useCaseElements.get(uc.id);      // v8.2: lo scheletro dal documento, ora sostituito dallo use case misurato
        UseCase sessionDto = useCaseDtos.get(uc.id);
        if (sessionDto != null && sessionDto != uc && uc.diagramId == null) uc.diagramId = sessionDto.diagramId;
        IUseCase ucModel = sessionElement != null ? sessionElement : reuseUseCase(area, pkg, uc);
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
            if (ucModel.getParent() instanceof ISystem) {
                moveInto(pkg, ucModel, uc.id);                       // v5.1-v6.x: stava dentro un System Boundary per-area
                legacyUseCasesMoved++;
            }
        } else {
            ucModel = IModelElementFactory.instance().createUseCase();
            ucModel.setName(uc.name);
            ucModel.setDescription(description);
            pkg.addChild(ucModel);
        }
        markAbstract(ucModel, uc.abstractUc);
        if (!uc.isMeasurable()) {
            VisualFeedbackApplier.clearMeasurementStereotypes(ucModel);   // astratti e frammenti: mai <<CFP:..>> (nemmeno <<CFP:0>>)
        }
        useCaseDtos.put(uc.id, uc);
        useCaseElements.put(uc.id, ucModel);
        uc.vpElementId = ucModel.getId();
    }

    // ---- v8.2 (P-8.1.5) - disegno progressivo: stato fra la pianificazione, il disegno dei singoli diagrammi e la chiusura ----
    /** Piani da disegnare (in ordine), dal modello costruito sul documento. */
    private final List<Plan> pendingPlans = new ArrayList<>();
    /** Diagrammi gia' preparati su VP per i piani di {@link #pendingPlans} (stesso indice; null se la preparazione e' fallita). */
    private final List<IUseCaseDiagramUIModel> pendingDiagrams = new ArrayList<>();
    /** Nome del diagramma -&gt; impronta del piano disegnato ({@link DiagramPlanner#signature}). */
    private final Map<String, String> drawnSignatures = new LinkedHashMap<>();
    /** Nome del diagramma -&gt; diagramma di VP disegnato. */
    private final Map<String, IUseCaseDiagramUIModel> drawnDiagrams = new LinkedHashMap<>();
    private final Map<String, IDiagramElement> masterUseCaseViews = new HashMap<>();
    private final Map<String, IDiagramElement> masterPackageViews = new HashMap<>();
    private IDiagramElement firstSystemView;
    private IUseCaseDiagramUIModel firstDiagram;
    private Structure drawnStructure;
    private boolean drawingCompleted;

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
        removeLegacySystems();
        drawnStructure = DiagramPlanner.analyze(model);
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

    /** v8.2 (P-8.1.5) - Disegna il diagramma {@code i} pianificato da {@link #planDiagrams} (forme, poi connettori). Solo EDT. */
    public void drawDiagram(int i) {
        if (i < 0 || i >= pendingPlans.size()) return;
        Plan plan = pendingPlans.get(i);
        IUseCaseDiagramUIModel d = pendingDiagrams.get(i);
        if (d == null) return;
        drawPlan(plan, d, masterUseCaseViews, masterPackageViews);
    }

    /** Disegna UN piano su un diagramma preparato e ne registra l'impronta; un errore lascia il diagramma senza impronta (si ridisegna in finish). */
    private void drawPlan(Plan plan, IUseCaseDiagramUIModel d, Map<String, IDiagramElement> ucMasters, Map<String, IDiagramElement> pkgMasters) {
        drawnDiagrams.put(plan.name, d);
        drawnSignatures.remove(plan.name);
        try {
            IDiagramElement sys = materialize(plan, d, ucMasters, pkgMasters);
            if (firstSystemView == null || d == firstDiagram) {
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
        runOptionalVpLayout(pendingPlans);
        // v8.0 (P-7.5.1) - riconciliazione degli extension point e proprieta' delle forme modificano il MODELLO dopo i connettori: si ripete la
        // richiesta di etichetta su tutti i connettori disegnati (stesso meccanismo differito, mai resetCaption() immediato ne' setBounds)
        reissueCaptionRequests();
        if (firstDiagram != null) {
            try {
                diagramManager.openDiagram(firstDiagram);
            } catch (RuntimeException ignored) { }
        }
        drawingCompleted = true;
        for (Plan p : pendingPlans) {
            List<String> missing = missingShapes(p);
            if (!missing.isEmpty()) logSink.accept("Verifica del disegno [" + p.name + "] dopo la sistemazione del modello: su VP mancano " + missing + ".");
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
        IUseCaseDiagramUIModel d = drawnDiagrams.get(plan.name);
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
            IPackage pm = areaPackages.get(pb.areaId);
            if (pm != null && !present.contains(pm.getId())) out.add("package " + pb.name);
        }
        for (ActorBox ab : plan.actors) {
            IActor am = actorElements.get(CosmicJsonModel.actorNameKey(ab.actor.name));     // sola lettura: nessuna creazione o rinomina
            if (am != null && !present.contains(am.getId())) out.add("attore " + ab.name);
        }
        return out;
    }

    /** Auto-layout di VP solo con gli stili HIERARCHICAL / ORTHOGONAL (non il default). */
    private void runOptionalVpLayout(List<Plan> plans) {
        if (layoutStyle != LayoutStyle.HIERARCHICAL && layoutStyle != LayoutStyle.ORTHOGONAL) return;
        for (Plan p : plans) {
            IUseCaseDiagramUIModel d = drawnDiagrams.get(p.name);
            if (d == null) continue;
            String mode = runVpLayoutOn(diagramManager, d, layoutStyle, p.name, logSink);
            try {
                diagramManager.layout(d, DiagramManager.LAYOUT_LABEL);   // etichette ricalcolate DOPO il layout finale
            } catch (RuntimeException | LinkageError ex) {
                logSink.accept("Diagramma '" + p.name + "': riposizionamento delle etichette non disponibile (" + ex + ").");
            }
            if (mode == null) {
                logSink.accept("Diagramma '" + p.name + "': resta la geometria del pianificatore.");
            }
        }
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
                IUseCaseDiagramUIModel d = prepareDiagram(plan);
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
            runOptionalVpLayout(changed);
            logSink.accept("Fine analisi: " + names.size() + " diagrammi ridisegnati (piano cambiato con la misura o forme mancanti su VP) " + names
                    + " (gli altri restano come disegnati all'inizio).");
            for (Plan p : changed) {
                List<String> missing = missingShapes(p);
                logSink.accept("Verifica del disegno [" + p.name + "] dopo il ridisegno: "
                        + (missing.isEmpty() ? "tutte le forme del piano sono su VP." : "su VP mancano ancora " + missing + "."));
            }
        } else {
            logSink.accept("Fine analisi: nessun diagramma da ridisegnare (i piani coincidono con quelli disegnati all'inizio).");
        }
        logAnchorMismatches();
        if (Boolean.getBoolean("cosmic.diagnosticWalk")) {
            walkDiagramsForDiagnostics(new ArrayList<>(drawnDiagrams.values()), firstDiagram);
        }

        int areaDiagrams = 0;
        for (Plan p : plans) if (p.kind == DiagramPlanner.Kind.AREA) areaDiagrams++;
        int associations = 0;
        int includes = 0;
        int extendsCount = 0;
        for (Plan p : plans) {
            associations += p.count(LinkKind.ASSOCIATION);
            includes += p.count(LinkKind.INCLUDE);
            extendsCount += p.count(LinkKind.EXTEND);
        }
        logSink.accept("Generati " + plans.size() + " diagrammi (" + (plans.size() - areaDiagrams) + " di sottosistema, " + areaDiagrams
                + " di area), tutti con la vista dello STESSO System \"" + (globalSystem == null ? "" : globalSystem.getName()) + "\"; "
                + useCaseElements.size() + " use case nel modello; connettori: " + associations + " associazioni, " + includes + " <<include>>, "
                + extendsCount + " <<extend>> (" + connectorsCreated + " creati" + (connectorsFailed > 0 ? ", " + connectorsFailed + " NON creati" : "")
                + "). Geometria: " + (layoutStyle == LayoutStyle.HIERARCHICAL || layoutStyle == LayoutStyle.ORTHOGONAL
                ? "pianificatore + auto-layout di VP (" + layoutStyle + ")" : "pianificatore, forme mai spostate dopo i connettori") + ".");
        logSink.accept("Modello: attori " + actorsCreated + " creati / " + actorsReused + " riusati; riusati " + reusedPackages + " package, "
                + reusedDiagrams + " diagrammi, " + reusedUseCases + " use case, " + reusedRelations + " relazioni"
                + (staleRelationsRemoved > 0 ? "; " + staleRelationsRemoved + " relazioni/associazioni non piu' giustificate dal documento rimosse" : "")
                + (placeholderPointsFixed > 0 ? "; " + placeholderPointsFixed + " extension point segnaposto eliminati" : "")
                + (packageLinksAsDependency > 0 ? "; " + packageLinksAsDependency + " collegamenti attore-package come dipendenza (VP non accetta "
                + "l'associazione verso un package)" : "")
                + (retiredInlineAreas > 0 ? "; " + retiredInlineAreas + " package/diagrammi di aree 'inline' ritirati (lo use case e' nel sottosistema)" : "")
                + (legacyUseCasesMoved > 0 ? "; " + legacyUseCasesMoved + " use case spostati dai System Boundary per-area" : "") + ".");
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

    /** L'UNICO ISystem del software, alla radice del progetto: riusato (id, poi nome) o creato. */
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
            sys = index().findRootSystemByCleanName(name);
        }
        if (sys == null) {
            sys = IModelElementFactory.instance().createSystem();
            sys.setName(name);
        } else {
            String current = sys.getName() == null ? "" : sys.getName().trim();
            boolean dirtyVariant = current.isEmpty() || name.equalsIgnoreCase(CosmicJsonModel.cleanSystemName(current));
            if (dirtyVariant && !current.equals(name)) {
                sys.setName(name);
                logSink.accept("System rinominato \"" + current + "\" -> \"" + name + "\" (nome pulito del software).");
            }
        }
        globalSystem = sys;
        model.vpSystemId = sys.getId();
        for (ISystem other : index().rootSystemsByCleanName(name)) {
            if (!Objects.equals(other.getId(), sys.getId())) {
                logSink.accept("ATTENZIONE: esiste un altro System alla radice (\"" + other.getName() + "\") con lo stesso nome del software; il plugin "
                        + "usa solo \"" + sys.getName() + "\". Eliminalo a mano se e' un doppione.");
            }
        }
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
        Prior before = priorOf(area);
        if (before.subsystemPackage != null && area.subsystem != null && !area.subsystem.isBlank()) {
            subsystemPackages.putIfAbsent(area.subsystem.trim(), before.subsystemPackage);
        }
        IPackage subsystemPkg = ensureSubsystemPackage(area.subsystem);
        String name = areaDisplayName(area);
        if (before.packageId != null) {
            Object o = VpModelLookup.elementById(index().project, before.packageId);
            if (o instanceof IPackage) {
                pkg = (IPackage) o;
            }
        }
        String parentId = subsystemPkg == null ? null : subsystemPkg.getId();
        if (pkg == null) pkg = index().findPackage(parentId, name);
        if (pkg == null) pkg = index().findPackage(parentId, area.label());       // nome delle versioni precedenti (con il codice)
        if (pkg == null) {
            pkg = IModelElementFactory.instance().createPackage();
            pkg.setName(name);
            if (subsystemPkg != null) {
                subsystemPkg.addChild(pkg);
            }
        } else {
            reusedPackages++;
            if (!name.equals(pkg.getName())) {
                pkg.setName(name);
            }
        }
        collectLegacySystem(before, area, pkg);
        area.vpPackageId = pkg.getId();
        area.vpSystemId = null;
        areaPackages.put(area.id, pkg);
        return pkg;
    }

    private IPackage ensureSubsystemPackage(String subsystem) {
        if (subsystem == null || subsystem.isBlank()) {
            return null;
        }
        String key = subsystem.trim();
        IPackage pkg = subsystemPackages.get(key);
        if (pkg == null) {
            pkg = index().findPackage(null, key);
            if (pkg != null) {
                reusedPackages++;
            } else {
                pkg = IModelElementFactory.instance().createPackage();
                pkg.setName(key);
            }
            subsystemPackages.put(key, pkg);
        }
        return pkg;
    }

    /**
     * v7.4 - Proprieta' nel MODELLO coerente con il disegno (il diagramma e' una proiezione del modello):
     * <ul>
     *   <li>area annidata (es. Room services management) posseduta dal package dell'area padre; le altre dal package del sottosistema;</li>
     *   <li>use case di un'area "inline" posseduto dal package del sottosistema; il package e il diagramma dell'area inline creati dalle
     *       versioni precedenti si ritirano (eliminati solo se vuoti);</li>
     *   <li>nessun use case e nessun package dentro l'ISystem (VP puo' riassegnarli quando una forma entra nel System).</li>
     * </ul>
     */
    private void settleOwnership(Structure s) {
        List<String> moves = new ArrayList<>();                  // v8.5 (P-8.4.2): ogni spostamento nel modello va nel log
        for (FunctionalArea area : model.functionalAreas()) {
            IPackage pkg = areaPackages.get(area.id);
            IPackage sub = ensureSubsystemPackage(area.subsystem);
            if (s.isInline(area.id)) {
                IPackage owner = sub != null ? sub : pkg;
                for (UseCase uc : area.useCases()) {
                    IUseCase m = useCaseElements.get(uc.id);
                    if (m != null && owner != null && !sameId(m.getParent(), owner)) {
                        moves.add(uc.id + " -> " + owner.getName());
                        moveInto(owner, m, uc.id);
                    }
                }
                if (pkg != null && sub != null) {
                    retireInlineAreaPackage(area, pkg, sub);
                }
                continue;
            }
            if (pkg == null) {
                continue;
            }
            for (UseCase uc : area.useCases()) {
                IUseCase m = useCaseElements.get(uc.id);
                if (m != null && m.getParent() instanceof ISystem) {
                    moves.add(uc.id + " (era nel System) -> " + pkg.getName());
                    moveInto(pkg, m, uc.id);
                }
            }
            String parentArea = s.nestingParent.get(area.id);
            IPackage owner = parentArea != null && areaPackages.containsKey(parentArea) ? areaPackages.get(parentArea) : sub;
            if (owner != null && !sameId(pkg.getParent(), owner)) {
                IModelElement was = pkg.getParent();
                moves.add("package " + pkg.getName() + " (era in " + (was == null ? "-" : was.getName()) + ") -> " + owner.getName());
                moveInto(owner, pkg, area.id);
            }
        }
        if (!moves.isEmpty()) logSink.accept("Proprieta' del modello ristabilita dopo il disegno (VP aveva riassegnato il genitore): " + moves + ".");
    }

    /** Il package (e il diagramma) di un'area inline delle versioni precedenti: gli use case passano al sottosistema, il resto si elimina se vuoto. */
    private void retireInlineAreaPackage(FunctionalArea area, IPackage pkg, IPackage sub) {
        try {
            for (Object child : VpModelLookup.childrenOf(pkg)) {
                if (child instanceof IUseCase) {
                    moveInto(sub, (IUseCase) child, area.id);
                }
            }
            for (Object d : VpModelLookup.diagramsOf(index().project)) {
                if (d instanceof IUseCaseDiagramUIModel
                        && Objects.equals(VpModelLookup.idOf(VpModelLookup.endOf(d, "getParentModel")), pkg.getId())) {
                    ((IUseCaseDiagramUIModel) d).delete();
                }
            }
            if (VpModelLookup.childrenOf(pkg).isEmpty()) {
                pkg.delete();
                retiredInlineAreas++;
            } else {
                logSink.accept("Package '" + pkg.getName() + "' NON rimosso: contiene elementi non gestiti dal plugin (eliminalo a mano se non serve).");
            }
        } catch (RuntimeException e) {
            logSink.accept("Area inline '" + area.label() + "': pulizia del package precedente non riuscita (" + e + ").");
        }
        areaPackages.remove(area.id);
        area.vpPackageId = null;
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

    /** Id VP gia' noti per un'area: package, System Boundary per-area (v5.1-v6.x), diagramma. */
    private static final class Prior {
        String packageId;
        String systemId;
        String diagramId;
        IPackage subsystemPackage;
    }

    private Prior priorOf(FunctionalArea area) {
        Prior p = new Prior();
        FunctionalArea before = previousModel == null ? null : previousModel.findArea(area.id);
        if (before != null) {
            p.packageId = before.vpPackageId;
            p.systemId = before.vpSystemId;
            p.diagramId = before.diagramId;
        }
        if (p.packageId == null || p.systemId == null) {
            ExistingIndex idx = index();
            for (UseCase uc : area.useCases()) {
                IUseCase ex = idx.useCaseByHeader.get(uc.id);
                if (ex == null || idx.claimed.contains(ex.getId())) {
                    continue;
                }
                IModelElement parent = ex.getParent();
                if (parent instanceof ISystem) {
                    if (p.systemId == null) p.systemId = parent.getId();
                    IModelElement up = parent.getParent();
                    if (p.packageId == null && up instanceof IPackage) p.packageId = up.getId();
                } else if (parent instanceof IPackage && p.packageId == null && !isSubsystemName(parent.getName())) {
                    p.packageId = parent.getId();
                }
                break;
            }
        }
        if (p.packageId != null) {
            Object pkg = VpModelLookup.elementById(index().project, p.packageId);
            if (pkg instanceof IModelElement && ((IModelElement) pkg).getParent() instanceof IPackage) {
                IPackage parent = (IPackage) ((IModelElement) pkg).getParent();
                if (area.subsystem != null && area.subsystem.trim().equals(parent.getName() == null ? "" : parent.getName().trim())) {
                    p.subsystemPackage = parent;
                }
            }
        }
        return p;
    }

    /** true se il nome e' quello di un sottosistema del modello (un use case inline sta direttamente li': non e' il package dell'area). */
    private boolean isSubsystemName(String name) {
        if (name == null || model == null) return false;
        for (FunctionalArea a : model.functionalAreas()) {
            if (a.subsystem != null && a.subsystem.trim().equals(name.trim())) return true;
        }
        return false;
    }

    private void collectLegacySystem(Prior before, FunctionalArea area, IPackage pkg) {
        if (before.systemId != null) {
            Object o = VpModelLookup.elementById(index().project, before.systemId);
            if (o instanceof ISystem && !sameId((ISystem) o, globalSystem)) {
                legacySystems.put(area.id, (ISystem) o);
                return;
            }
        }
        ISystem byName = index().findSystem(pkg.getId(), area.label());
        if (byName != null && !sameId(byName, globalSystem)) {
            legacySystems.putIfAbsent(area.id, byName);
        }
    }

    /**
     * Lo use case gia' su VP che corrisponde a {@code uc}: per id (modello precedente), per intestazione "[id]" della descrizione, infine
     * per nome fra i figli del package (o del System Boundary per-area delle versioni precedenti). Ognuno si assegna a UN solo use case.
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
        ISystem legacy = legacySystems.get(area.id);
        if (legacy != null) addAll(candidates, idx.useCasesByParent.get(legacy.getId()));
        addAll(candidates, idx.useCasesByParent.get(pkg.getId()));
        IPackage sub = subsystemPackages.get(area.subsystem == null ? "" : area.subsystem.trim());
        if (sub != null) addAll(candidates, idx.useCasesByParent.get(sub.getId()));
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
        final Map<String, List<IUseCaseDiagramUIModel>> diagramsByParent = new HashMap<>();
        final Map<String, IUseCase> useCaseByHeader = new HashMap<>();
        /** chiave non orientata della coppia -&gt; associazioni del model. */
        final Map<String, List<IModelElement>> associationElements = new HashMap<>();
        /** chiave non orientata della coppia -&gt; dipendenze del model. */
        final Map<String, List<IModelElement>> dependencyElements = new HashMap<>();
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
                if (d instanceof IUseCaseDiagramUIModel) {
                    String parentId = VpModelLookup.idOf(VpModelLookup.endOf(d, "getParentModel"));
                    if (parentId != null) {
                        diagramsByParent.computeIfAbsent(parentId, k -> new ArrayList<>()).add((IUseCaseDiagramUIModel) d);
                    }
                }
            }
            collectPairs(IModelElementFactory.MODEL_TYPE_ASSOCIATION, associationElements);
            collectPairs(IModelElementFactory.MODEL_TYPE_DEPENDENCY, dependencyElements);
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

        ISystem findRootSystemByCleanName(String cleanName) {
            List<ISystem> all = rootSystemsByCleanName(cleanName);
            return all.isEmpty() ? null : all.get(0);
        }

        List<ISystem> rootSystemsByCleanName(String cleanName) {
            List<ISystem> out = new ArrayList<>();
            for (Map.Entry<String, ISystem> e : systems.entrySet()) {
                if (!e.getKey().startsWith("\u0000")) {
                    continue;
                }
                String n = e.getValue().getName();
                if (n != null && cleanName.equalsIgnoreCase(CosmicJsonModel.cleanSystemName(n))) {
                    out.add(e.getValue());
                }
            }
            return out;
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
     * Un {@code <<extend>>} di una versione precedente con la direzione INVERTITA viene sostituito da quello corretto.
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
     * (senza, VP inventa il segnaposto "ExtensionPoint"). La condizione derivata dagli attori sta nel modello ({@code setCondition}).
     */
    private IModelElement extend(IUseCase base, IUseCase extension, String extensionId, String documentLabel, String condition,
                                 IModelElement createdThisSession) {
        IModelElement reversed = createdThisSession != null ? null : index().relationElement("extend", extension, base);
        IModelElement found = createdThisSession != null ? createdThisSession : index().relationElement("extend", base, extension);
        if (found == null && reversed != null) {
            try {
                reversed.delete();
                index().relationElements.values().remove(reversed);
                staleRelationsRemoved++;
                logSink.accept("<<extend>> " + extension.getName() + " -> " + base.getName() + ": la relazione di una versione precedente aveva la "
                        + "direzione invertita ed e' stata sostituita da quella corretta (from = base, to = estensione).");
            } catch (RuntimeException e) {
                logSink.accept("<<extend>> invertito fra '" + extension.getName() + "' e '" + base.getName() + "' non eliminabile (" + e + ").");
            }
        }
        IExtend ext;
        if (found instanceof IExtend) {
            reusedRelations++;
            ext = (IExtend) found;
        } else {
            ext = IModelElementFactory.instance().createExtend();
            ext.setFrom(base);
            ext.setTo(extension);
        }
        String pointName = extensionPointNameOf(extension, extensionId);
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
                    case PACKAGE_LINK: {
                        IActor actor = actorModelFor(plan.actor(l.from.substring(6)).actor);
                        IPackage pkg = areaPackages.get(l.to.substring(4));
                        if (pkg == null) break;
                        rel = packageLink(actor, pkg);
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
     * Collegamento attore - package dei diagrammi di sottosistema e dei package annidati. Si usa l'{@code IAssociation} (come nei diagrammi
     * di riferimento) e, se VP la rifiuta al momento del disegno, la {@link IDependency} (connettore piu' vicino accettato: in UML 2.x
     * un'associazione collega classificatori e un package non lo e'). Al rilancio si riusa quella gia' presente.
     */
    private IModelElement packageLink(IActor actor, IPackage pkg) {
        String key = "plink|" + actor.getId() + "|" + pkg.getId();
        IModelElement known = relationModels.get(key);
        if (known != null) return known;
        IModelElement found = index().firstPair(index().associationElements, actor, pkg);
        if (found == null) found = index().firstPair(index().dependencyElements, actor, pkg);
        if (found != null) {
            reusedRelations++;
        } else {
            IAssociation a = IModelElementFactory.instance().createAssociation();
            a.setFrom(actor);
            a.setTo(pkg);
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
        Set<String> packageIds = new HashSet<>();
        for (IPackage p : areaPackages.values()) packageIds.add(p.getId());
        List<IModelElement> candidates = new ArrayList<>();
        for (List<IModelElement> l : index().associationElements.values()) candidates.addAll(l);
        for (List<IModelElement> l : index().dependencyElements.values()) candidates.addAll(l);
        candidates.addAll(index().relationElements.values());
        for (IModelElement rel : candidates) {
            if (rel == null || rel.getId() == null || wanted.contains(rel.getId())) continue;
            Object from = VpModelLookup.endOf(rel, "getFrom");
            Object to = VpModelLookup.endOf(rel, "getTo");
            String fromId = VpModelLookup.idOf(from);
            String toId = VpModelLookup.idOf(to);
            boolean ucUc = documentIds.contains(fromId) && documentIds.contains(toId);
            boolean actorUc = (from instanceof IActor && documentIds.contains(toId)) || (to instanceof IActor && documentIds.contains(fromId));
            boolean actorPkg = (from instanceof IActor && packageIds.contains(toId)) || (to instanceof IActor && packageIds.contains(fromId));
            boolean actorActor = from instanceof IActor && to instanceof IActor && rel instanceof IGeneralization
                    && actorElements.containsValue(from) && actorElements.containsValue(to);
            if (!(ucUc || actorUc || actorPkg || actorActor)) continue;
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

    /** Il package che possiede il diagramma del piano: l'area, oppure il sottosistema. */
    private IPackage ownerOf(Plan plan) {
        return plan.kind == DiagramPlanner.Kind.AREA ? areaPackages.get(plan.owner) : ensureSubsystemPackage(plan.owner);
    }

    /**
     * Il diagramma del piano: riusato (id del modello precedente, poi nome nel package proprietario, compreso il nome "UCD - ..." delle
     * versioni precedenti) o creato nel package proprietario; nome = nome dell'area/sottosistema; contenuto grafico svuotato.
     */
    private IUseCaseDiagramUIModel prepareDiagram(Plan plan) {
        IPackage owner = ownerOf(plan);
        // v8.2 - il diagramma gia' disegnato in questa sessione (ridisegno a fine analisi): mai un doppione
        IUseCaseDiagramUIModel diagram = drawnDiagrams.get(plan.name);
        boolean sameSession = diagram != null;
        FunctionalArea area = plan.kind == DiagramPlanner.Kind.AREA ? model.findArea(plan.owner) : null;
        if (diagram == null && area != null) {
            FunctionalArea before = previousModel == null ? null : previousModel.findArea(area.id);
            String id = before != null && before.diagramId != null ? before.diagramId : area.diagramId;
            if (id != null) {
                Object d = VpModelLookup.diagramOf(index().project, id);
                if (d instanceof IUseCaseDiagramUIModel) {
                    diagram = (IUseCaseDiagramUIModel) d;
                }
            }
        }
        if (diagram == null && owner != null) {
            List<IUseCaseDiagramUIModel> inside = index().diagramsByParent.get(owner.getId());
            if (inside != null) {
                for (IUseCaseDiagramUIModel d : inside) {
                    String n = d.getName() == null ? "" : d.getName().trim();
                    if (n.equals(plan.name) || (area != null && n.equals("UCD - " + area.label()))) {
                        diagram = d;
                        break;
                    }
                }
            }
        }
        try {
            if (diagram == null) {
                @SuppressWarnings("deprecation")
                String diagramType = DiagramManager.DIAGRAM_TYPE_USE_CASE_DIAGRAM;
                diagram = (IUseCaseDiagramUIModel) diagramManager.createDiagram(diagramType);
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
            diagram.setShowDiagramFrame(true);               // cornice "uc <nome>" come nei diagrammi di riferimento
            diagram.setShowExtendCondition(false);           // la condizione e' gia' nella nota UML ancorata al connettore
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
    private void clearDiagram(IUseCaseDiagramUIModel diagram) {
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

    private static IDiagramElement[] safeElements(IUseCaseDiagramUIModel diagram) {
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
    private IDiagramElement materialize(Plan plan, IUseCaseDiagramUIModel diagram,
                                        Map<String, IDiagramElement> masterUseCaseViews, Map<String, IDiagramElement> masterPackageViews) {
        Map<String, IDiagramElement> views = new HashMap<>();
        IDiagramElement sysView = diagramManager.createDiagramElement(diagram, globalSystem);
        place(sysView, plan.system);
        if (sysView instanceof ISystemUIModel) {
            try {
                ((ISystemUIModel) sysView).setCaptionAlignment(ISystemUIModel.INNER_TOP);   // v7.5: nome nella fascia alta riservata dal piano
            } catch (RuntimeException ignored) { /* resta l'allineamento di default */ }
        }

        // package: prima i contenitori (il System, poi i package padre), poi i figli
        List<PackageBox> packages = new ArrayList<>(plan.packages);
        packages.sort((a, b) -> Integer.compare(depthOf(plan, a), depthOf(plan, b)));
        for (PackageBox pb : packages) {
            IPackage pm = areaPackages.get(pb.areaId);
            if (pm == null) {
                logSink.accept("Diagramma '" + plan.name + "': package dell'area " + pb.areaId + " assente nel modello.");
                continue;
            }
            IDiagramElement v = diagramManager.createDiagramElement(diagram, pm);
            IDiagramElement container = pb.parentKey == null ? sysView : views.getOrDefault("pkg:" + pb.parentKey, sysView);
            contain(container, v);
            place(v, pb);
            views.put("pkg:" + pb.areaId, v);
            if (!pb.collapsed && !pb.auxiliary && plan.kind == DiagramPlanner.Kind.AREA && pb.areaId.equals(plan.owner)) {
                masterPackageViews.put(pb.areaId, v);
            }
        }
        for (UcBox ub : plan.useCases) {
            IUseCase um = useCaseElements.get(ub.ucId);
            if (um == null) continue;
            IDiagramElement v = diagramManager.createDiagramElement(diagram, um);
            IDiagramElement container = ub.containerKey == null ? sysView : views.getOrDefault("pkg:" + ub.containerKey, sysView);
            contain(container, v);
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
            // v7.5 - la nota sta DENTRO il System (o il package) che la racchiude: come forma di primo livello finiva sotto il rettangolo
            // opaco del System e restava visibile solo la sua ancora tratteggiata (run v7.4, Reservation Management, Check-in management)
            String holder = DiagramPlanner.innermostContainerOf(plan, nb);
            if (holder != null) {
                contain(holder.isEmpty() ? sysView : views.getOrDefault("pkg:" + holder, sysView), v);
            }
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
        reapplyContainerBounds(plan, sysView, views);
        logContainerMismatch(plan, sysView, views, "dopo le forme");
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
        // v8.0 (P-7.5.1) - le richieste di etichetta sono l'ULTIMA operazione sul diagramma: un'ancora di nota creata sul connettore dopo la
        // richiesta poteva farla decadere (nei due diagrammi senza etichette del run v7.5 c'era una nota ancorata a un <<extend>>)
        List<IDiagramElement> withCaption = captionConnectors.computeIfAbsent(plan.name, k -> new ArrayList<>());
        for (Object[] pc : pendingCaptions) {
            requestCaption(plan, (Link) pc[0], (IDiagramElement) pc[1], (Box) pc[2], (Box) pc[3]);
            withCaption.add((IDiagramElement) pc[1]);
        }
        pendingCaptions.clear();
        logContainerMismatch(plan, sysView, views, "dopo i connettori");
        return sysView;
    }

    /** v8.2 (P-8.1.3) - Bordi pianificati di package (dal piu' interno) e System, riapplicati dopo che il contenuto e' stato creato e collocato. */
    private void reapplyContainerBounds(Plan plan, IDiagramElement sysView, Map<String, IDiagramElement> views) {
        List<PackageBox> packages = new ArrayList<>(plan.packages);
        packages.sort((a, b) -> Integer.compare(depthOf(plan, b), depthOf(plan, a)));
        for (PackageBox pb : packages) {
            IDiagramElement v = views.get("pkg:" + pb.areaId);
            if (v != null) quietly(() -> place(v, pb));
        }
        quietly(() -> place(sysView, plan.system));
    }

    /**
     * v8.2 (P-8.1.3) - Una riga di log SOLO per i contenitori (System, package) che su VP hanno dimensioni diverse dal piano (oltre 2 px). Valore atteso
     * diverso fra i diagrammi: nessuna riga dove il package e' disegnato come pianificato (gli altri 16 diagrammi del run v8.1), una riga per
     * Charge for services se VP lo allarga ancora; "dopo le forme" o "dopo i connettori" dice in quale fase.
     */
    private void logContainerMismatch(Plan plan, IDiagramElement sysView, Map<String, IDiagramElement> views, String phase) {
        StringBuilder sb = new StringBuilder();
        appendMismatch(sb, "System", sysView, plan.system);
        for (PackageBox pb : plan.packages) appendMismatch(sb, "package " + pb.name, views.get("pkg:" + pb.areaId), pb);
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
    private IDiagramElement drawLink(Plan plan, IUseCaseDiagramUIModel diagram, Link l, IDiagramElement from, IDiagramElement to) {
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
            case PACKAGE_LINK:
                rel = relationModels.get("plink|" + idOf(from) + "|" + idOf(to));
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
        // v8.4 - punti intermedi del piano (associazioni instradate, parentesi fra use case della colonna), nel verso del connettore su VP
        List<int[]> wps = new ArrayList<>(l.waypoints);
        if (a != from) java.util.Collections.reverse(wps);
        IDiagramElement c = connect(diagram, rel, a, b, boxA, boxB, wps);
        if (c == null && l.kind == LinkKind.PACKAGE_LINK && rel instanceof IAssociation) {
            // VP non accetta l'associazione verso un package: la si sostituisce con la dipendenza (stesso verso, attore -> package)
            IModelElement actor = from.getModelElement();
            IModelElement pkg = to.getModelElement();
            IModelElement refused = rel;
            quietly(refused::delete);
            IDependency dep = IModelElementFactory.instance().createDependency();
            dep.setFrom(actor);
            dep.setTo(pkg);
            relationModels.put("plink|" + actor.getId() + "|" + pkg.getId(), dep);
            packageLinksAsDependency++;
            c = connect(diagram, dep, a, b, boxA, boxB, null);
        }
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
     * Connettore fra due forme. v8.4 (P-8.3.1) - {@code waypoints}: punti intermedi del percorso pianificato (associazioni che aggirano gli
     * ovali, {@link DiagramPlanner#routeAssociations}); i punti passati a VP sono bordo di partenza, punti intermedi, bordo di arrivo.
     */
    private IDiagramElement connect(IUseCaseDiagramUIModel diagram, IModelElement rel, IDiagramElement from, IDiagramElement to,
                                    Box fromBox, Box toBox, List<int[]> waypoints) {
        Point[] points = null;
        if (fromBox != null && toBox != null && waypoints != null && !waypoints.isEmpty()) {
            int[] first = waypoints.get(0);
            int[] last = waypoints.get(waypoints.size() - 1);
            double[] p0 = DiagramPlanner.border(fromBox, first[0] - fromBox.cx(), first[1] - fromBox.cy());
            double[] p1 = DiagramPlanner.border(toBox, last[0] - toBox.cx(), last[1] - toBox.cy());
            points = new Point[waypoints.size() + 2];
            points[0] = new Point((int) Math.round(p0[0]), (int) Math.round(p0[1]));
            for (int i = 0; i < waypoints.size(); i++) points[i + 1] = new Point(waypoints.get(i)[0], waypoints.get(i)[1]);
            points[points.length - 1] = new Point((int) Math.round(p1[0]), (int) Math.round(p1[1]));
        } else if (fromBox != null && toBox != null) {
            double[] p0 = DiagramPlanner.border(fromBox, toBox.cx() - fromBox.cx(), toBox.cy() - fromBox.cy());
            double[] p1 = DiagramPlanner.border(toBox, fromBox.cx() - toBox.cx(), fromBox.cy() - toBox.cy());
            points = new Point[]{new Point((int) Math.round(p0[0]), (int) Math.round(p0[1])),
                    new Point((int) Math.round(p1[0]), (int) Math.round(p1[1]))};
        }
        try {
            IDiagramElement c = diagramManager.createConnector(diagram, rel, from, to, points);
            if (c == null && points != null) {
                c = diagramManager.createConnector(diagram, rel, from, to, null);
            }
            return c;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Ancora (linea tratteggiata) dalla nota di condizione al connettore {@code <<extend>>}; se VP non l'accetta, all'ovale dell'estensione. */
    private void anchor(IUseCaseDiagramUIModel diagram, IDiagramElement noteView, IDiagramElement target, double[][] segment) {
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
                anchorConnectors.add(new Object[]{diagram.getName(), c, segment, target});      // v8.1/v8.2: ancora reale e connettore annotato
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
        String key = base.getId() + "\u0000" + clean.toLowerCase();
        IExtensionPoint known = extensionPoints.get(key);
        if (known != null) {
            return known;
        }
        IExtensionPoint found = findExtensionPoint(base, clean);
        if (found != null) {
            extensionPoints.put(key, found);
            renameIfLegacy(found, clean);
            return found;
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

    private static void renameIfLegacy(IExtensionPoint point, String clean) {
        try {
            String current = point.getName();
            if (current != null && !current.trim().equals(clean)) {
                point.setName(clean);
            }
        } catch (RuntimeException ignored) { /* resta il nome precedente */ }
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
            if (n != null && (n.trim().equalsIgnoreCase(name) || extensionPointLabel(n).equalsIgnoreCase(extensionPointLabel(name)))) {
                return point;
            }
        }
        return null;
    }

    private static boolean isPlaceholderPoint(IExtensionPoint point) {
        String n = point == null ? null : point.getName();
        return n == null || n.isBlank() || PLACEHOLDER_EP.matcher(n).matches();
    }

    private static boolean isLegacyStepPoint(IExtensionPoint point) {
        String n = point == null ? null : point.getName();
        return n != null && STEP_PREFIX.matcher(n.trim()).find();
    }

    /** Riconciliazione finale: ogni extend punta all'extension point col nome reale; via i segnaposto di tutto il progetto. */
    private void reconcileExtensionPoints() {
        for (ExtendRecord record : extendRecords) {
            if (!(record.extendModel instanceof IExtend)) continue;
            IExtend extend = (IExtend) record.extendModel;
            String wanted = extensionPointNameOf(record.extension, String.valueOf(record.extension.getId()));
            IExtensionPoint current = extensionPointOf(extend);
            if (current != null && !isPlaceholderPoint(current) && extensionPointLabel(current.getName()).equalsIgnoreCase(wanted)) continue;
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
     * vuoto) che VP crea da solo e i vecchi {@code "Step No. N - ..."} non piu' referenziati. Prima di cancellare un segnaposto ancora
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
                boolean placeholder = isPlaceholderPoint(point);
                boolean orphanLegacy = isLegacyStepPoint(point) && !referenced.contains(point.getId());
                if (!(placeholder || orphanLegacy) || (placeholder && referenced.contains(point.getId()))) {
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
    // Migrazione dalle versioni con un System Boundary per area (v5.1-v6.x)
    // ------------------------------------------------------------------

    /** I System Boundary per-area sono sostituiti dall'unico ISystem: gli use case rimasti passano al package, il contenitore vuoto si elimina. */
    private void removeLegacySystems() {
        int removed = 0;
        for (Map.Entry<String, ISystem> entry : legacySystems.entrySet()) {
            ISystem legacy = entry.getValue();
            IPackage pkg = areaPackages.get(entry.getKey());
            try {
                if (pkg != null) {
                    for (Object child : VpModelLookup.childrenOf(legacy)) {
                        if (child instanceof IUseCase) {
                            pkg.addChild((IUseCase) child);
                            legacyUseCasesMoved++;
                        }
                    }
                }
                if (!VpModelLookup.childrenOf(legacy).isEmpty()) {
                    logSink.accept("System Boundary precedente '" + legacy.getName() + "' NON rimosso: contiene elementi non gestiti dal plugin.");
                    continue;
                }
                legacy.delete();
                removed++;
            } catch (RuntimeException e) {
                logSink.accept("System Boundary precedente '" + legacy.getName() + "': pulizia non riuscita (" + e + ").");
            }
        }
        if (!legacySystems.isEmpty()) {
            logSink.accept("Migrazione da una versione precedente: " + removed + "/" + legacySystems.size() + " System Boundary per-area rimossi.");
        }
        legacySystems.clear();
    }

    // ------------------------------------------------------------------
    // Auto-layout di VP (solo HIERARCHICAL / ORTHOGONAL)
    // ------------------------------------------------------------------

    private static String runVpLayoutOn(DiagramManager dm, IUseCaseDiagramUIModel diagram, LayoutStyle style, String label, Consumer<String> log) {
        try {
            Object option = createLayoutOptionReflective(dm, style);
            if (option != null && invokePublic(dm, "openAndLayoutDiagram", diagram, option) != InvocationResult.NOT_FOUND) {
                return "openAndLayoutDiagram(option)";
            }
        } catch (RuntimeException | LinkageError ignored) {
            // prosegue con il ripiego
        }
        try {
            dm.layout(diagram, style == LayoutStyle.ORTHOGONAL ? DiagramManager.LAYOUT_ORTHOGONAL : DiagramManager.LAYOUT_HIERARCHIC);
            return "layout(int)";
        } catch (RuntimeException | LinkageError e) {
            log.accept("Auto-layout di '" + label + "' non disponibile (" + e + ").");
            return null;
        }
    }

    private static Object createLayoutOptionReflective(DiagramManager dm, LayoutStyle style) {
        if (style == LayoutStyle.ORTHOGONAL) {
            Object opt = invokeValue(dm, "createOrthogonalLayoutOption");
            if (opt != null) {
                invokePublic(opt, "setLayoutGridSize", 80);
            }
            return opt;
        }
        Object opt = invokeValue(dm, "createHierarchicalLayoutOption");
        if (opt != null) {
            invokePublic(opt, "setMinimumConnectorDistance", 24);
            invokePublic(opt, "setMinimumLayerDistance", 90);
            invokePublic(opt, "setMinimumShapeDistance", 50);
        }
        return opt;
    }

    // ------------------------------------------------------------------
    // Helper di caption e reflection sicura su VP
    // ------------------------------------------------------------------

    /** Etichetta visibile e calcolata da VP sulla geometria corrente (chiamata UNA volta, dopo che le forme sono al loro posto). */
    private static void refreshCaption(IDiagramElement element) {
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
     * v7.5 - Etichetta {@code <<include>>}/{@code <<extend>>} di un connettore: RICHIESTA di ricalcolo ({@code setRequestResetCaption}), non
     * calcolo immediato. Prove raccolte su VP:
     * <ul>
     *   <li>v6.3/v7.1: {@code resetCaption()} immediato metteva l'etichetta alle coordinate "pre-layout" (geometria non ancora aggiornata);</li>
     *   <li>v7.3: posizione assoluta imposta con {@code ICaptionUIModel.setBounds}: etichette comunque fuori posto (media_wrong2);</li>
     *   <li>v7.4: {@code resetCaption()} immediato a forme gia' definitive, ma con estremi FIGLI di package/System: etichette spostate di
     *       ~170 px a sinistra in modo sistematico (stesso scarto in Room, Services e Reservation management, media_wrong3).</li>
     * </ul>
     * La richiesta e' il meccanismo con cui VP stesso posiziona le caption create fuori dall'editor (proprieta' persistente
     * {@code PROPERTY_REQUEST_RESET_CAPTION}): la vista del diagramma la esegue alla validazione successiva, con le metriche del font e la
     * geometria effettiva di forme annidate e connettore. Le prime due etichette di ogni esecuzione sono registrate nel log con la posizione
     * attesa (punto medio del connettore), per confrontare il risultato con lo screenshot.
     */
    private void requestCaption(Plan plan, Link l, IDiagramElement connector, Box boxA, Box boxB) {
        try {
            invokePublic(connector, "setShowCaption", Boolean.TRUE);
            ICaptionUIModel caption = connector.getCaptionUIModel();
            if (caption != null) caption.setVisible(true);
            connector.setRequestResetCaptionSize(true);
            connector.setRequestResetCaption(true);
            if (captionDiagnostics < 2 && caption != null && boxA != null && boxB != null) {
                captionDiagnostics++;
                double[] p0 = DiagramPlanner.border(boxA, boxB.cx() - boxA.cx(), boxB.cy() - boxA.cy());
                double[] p1 = DiagramPlanner.border(boxB, boxA.cx() - boxB.cx(), boxA.cy() - boxB.cy());
                logSink.accept("Diagnostica etichette (" + plan.name + ", " + l.kind + "): punto medio atteso ("
                        + Math.round((p0[0] + p1[0]) / 2) + ", " + Math.round((p0[1] + p1[1]) / 2) + "), caption VP prima del ricalcolo ("
                        + caption.getX() + ", " + caption.getY() + ", " + caption.getWidth() + "x" + caption.getHeight() + ", lato "
                        + caption.getSide() + ").");
            }
        } catch (RuntimeException e) {
            refreshCaption(connector);                // edizione di VP senza la richiesta: ricalcolo immediato come nella v7.4
        }
    }

    /** v8.0 (P-7.5.1) - Ripete la richiesta differita di ricalcolo su tutte le etichette del run. */
    private void reissueCaptionRequests() {
        int n = 0;
        for (List<IDiagramElement> list : captionConnectors.values()) {
            for (IDiagramElement c : list) {
                try {
                    c.setRequestResetCaptionSize(true);
                    c.setRequestResetCaption(true);
                    n++;
                } catch (RuntimeException ignored) { /* connettore rimosso */ }
            }
        }
        if (n > 0) logSink.accept("Etichette <<include>>/<<extend>>: richiesta di ricalcolo ripetuta su " + n + " connettori a fine disegno.");
    }

    /** v8.1 - Attesa dopo l'apertura di un diagramma prima di rileggerne la geometria (VP elabora le richieste al disegno della vista). */
    static final int DIAGNOSTIC_DELAY_MS = 700;

    /**
     * v8.1 (P-7.5.1, P-7.5.3) - DATI VERI dal run. La diagnostica della v8.0 leggeva le caption subito dopo il disegno, quando nessun diagramma
     * era ancora stato visualizzato: segnava 0x0 per tutti i 14 diagrammi con etichette e non distingueva nulla. Ora ogni diagramma viene
     * APERTO ({@code openDiagram}), si attende che VP lo disegni e si rileggono: le richieste di ricalcolo ancora pendenti
     * ({@code isRequestResetCaption}), le caption senza geometria, la posizione della prima caption, i contenitori degli estremi dei connettori
     * e, per le note, i punti reali dell'ancora contro quelli pianificati. Una riga per diagramma: il confronto fra "Hotel stay" / "Charge for
     * services" e gli altri diagrammi si fa sul log, senza ipotesi.
     * v8.2 (P-8.1.1, P-7.5.1) - NON piu' nel run normale: al run v8.1 ha dato la stessa riga per tutti i diagrammi (nessuna distinzione) e
     * riapriva i 17 diagrammi a fine analisi, probabile causa degli scatti. Resta solo con {@code -Dcosmic.diagnosticWalk=true}.
     */
    private void walkDiagramsForDiagnostics(final List<IUseCaseDiagramUIModel> all, final IUseCaseDiagramUIModel backTo) {
        final List<IUseCaseDiagramUIModel> queue = new ArrayList<>();
        for (IUseCaseDiagramUIModel d : all) {
            if (d != null && captionConnectors.containsKey(d.getName())) queue.add(d);
        }
        final Map<String, List<IDiagramElement>> captions = new LinkedHashMap<>(captionConnectors);
        final List<Object[]> anchors = new ArrayList<>(anchorConnectors);
        final java.util.function.Consumer<String> sink = logSink;
        if (queue.isEmpty()) return;
        sink.accept("Diagnostica etichette/ancore: apro i " + queue.size() + " diagrammi con etichette uno alla volta e rileggo la geometria dopo "
                + DIAGNOSTIC_DELAY_MS + " ms.");
        final int[] index = {0};
        final Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (index[0] >= queue.size()) {
                try {
                    if (backTo != null) diagramManager.openDiagram(backTo);
                } catch (RuntimeException ignored) { }
                return;
            }
            final IUseCaseDiagramUIModel d = queue.get(index[0]++);
            try {
                diagramManager.openDiagram(d);
            } catch (RuntimeException ignored) { }
            javax.swing.Timer t = new javax.swing.Timer(DIAGNOSTIC_DELAY_MS, ev -> {
                try {
                    sink.accept(describeCaptions(d.getName(), captions.get(d.getName())));
                    for (Object[] an : anchors) {
                        if (d.getName().equals(an[0])) sink.accept(describeAnchor(d.getName(), (IDiagramElement) an[1], (double[][]) an[2]));
                    }
                } catch (RuntimeException ex) {
                    sink.accept("Diagnostica di '" + d.getName() + "' non riuscita: " + ex);
                }
                step[0].run();
            });
            t.setRepeats(false);
            t.start();
        };
        javax.swing.SwingUtilities.invokeLater(step[0]);
    }

    /** Una riga: richieste pendenti, caption 0x0, caption in (0,0), prima caption, contenitori degli estremi (System / package / altro). */
    private static String describeCaptions(String diagram, List<IDiagramElement> list) {
        int pending = 0, zero = 0, origin = 0, visible = 0;
        Map<String, Integer> ends = new LinkedHashMap<>();
        String first = "-";
        for (IDiagramElement c : list) {
            try {
                if (c.isRequestResetCaption()) pending++;
                ICaptionUIModel cap = c.getCaptionUIModel();
                if (cap != null) {
                    if (cap.isVisible()) visible++;
                    if (cap.getWidth() <= 0 && cap.getHeight() <= 0) zero++;
                    if (cap.getX() <= 0 && cap.getY() <= 0) origin++;
                    if ("-".equals(first)) {
                        first = "(" + cap.getX() + "," + cap.getY() + " " + cap.getWidth() + "x" + cap.getHeight() + ", lato " + cap.getSide()
                                + ", connettore " + c.getX() + "," + c.getY() + " " + c.getWidth() + "x" + c.getHeight() + ")";
                    }
                }
                if (c instanceof com.vp.plugin.diagram.IConnectorUIModel) {
                    com.vp.plugin.diagram.IConnectorUIModel cc = (com.vp.plugin.diagram.IConnectorUIModel) c;
                    ends.merge(containerKind(cc.getFromShape()) + "->" + containerKind(cc.getToShape()), 1, Integer::sum);
                }
            } catch (RuntimeException ignored) { }
        }
        return "Diagnostica etichette [" + diagram + "]: " + list.size() + " etichette; richieste ancora pendenti " + pending + "; senza geometria (0x0) "
                + zero + "; in (0,0) " + origin + "; visibili " + visible + "; prima " + first + "; estremi " + ends + ".";
    }

    private static String containerKind(com.vp.plugin.diagram.IShapeUIModel shape) {
        if (shape == null) return "?";
        try {
            IDiagramElement parent = shape.getParent();
            if (parent == null) return "diagramma";
            IModelElement m = parent.getModelElement();
            if (m instanceof com.vp.plugin.model.ISystem) return "System";
            if (m instanceof IPackage) return "package";
            return parent.getClass().getSimpleName();
        } catch (RuntimeException e) {
            return "?";
        }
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
            if (equal) same++;
            else logSink.accept(describeAnchor((String) an[0], c, planned) + " Connettore annotato su VP: " + pointsOf(an.length > 3 ? an[3] : null) + ".");
        }
        if (!anchorConnectors.isEmpty()) logSink.accept("Ancore delle note: " + same + "/" + anchorConnectors.size() + " come pianificate.");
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

    private static Object invokeValue(Object target, String methodName, Object... args) {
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
