package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.ExtendRelation;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.VpModelLookup;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.DiagramManager;
import com.vp.plugin.diagram.IDiagramElement;
import com.vp.plugin.diagram.IDiagramUIModel;
import com.vp.plugin.diagram.IShapeUIModel;
import com.vp.plugin.diagram.IUseCaseDiagramUIModel;
import com.vp.plugin.diagram.connector.IIncludeUIModel;
import com.vp.plugin.diagram.shape.IActorUIModel;
import com.vp.plugin.diagram.shape.ISystemUIModel;
import com.vp.plugin.diagram.shape.IUseCaseUIModel;
import com.vp.plugin.model.IActor;
import com.vp.plugin.model.IAssociation;
import com.vp.plugin.model.IExtend;
import com.vp.plugin.model.IExtensionPoint;
import com.vp.plugin.model.IGeneralization;
import com.vp.plugin.model.IInclude;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IPackage;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.ISystem;
import com.vp.plugin.model.IUseCase;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Traduce il modello COSMIC in Use Case Diagram reali di Visual Paradigm, UNO USE CASE ALLA VOLTA.
 *
 * <h3>Separazione MODEL / VIEW (v5.0–v5.4)</h3>
 * In Visual Paradigm ogni cosa ha due facce:
 * <ul>
 *   <li><b>MODEL</b>: l'elemento nel database del progetto ({@code IUseCase}, {@code IActor}, {@code IInclude},
 *       {@code ISystem}, {@code IPackage}), con un id univoco. Si crea con {@code IModelElementFactory}.</li>
 *   <li><b>VIEW</b>: la forma grafica su UN diagramma ({@code IUseCaseUIModel}, {@code IActorUIModel},
 *       {@code ISystemUIModel}, connettore). Si crea con {@code DiagramManager.createDiagramElement(diagram, model)}
 *       e PUNTA a un elemento model esistente: lo stesso elemento puo' avere piu' viste (la prima e' la "master
 *       view", le altre "auxiliary view").</li>
 * </ul>
 *
 * <h3>Correzioni di rendering v5.4 (solo grafica/layout, nessuna modifica alla logica COSMIC)</h3>
 * <ul>
 *   <li><b>System Boundary con colore blu di default di VP</b>: nessun override del colore di riempimento.</li>
 *   <li><b>Fix visibilita' degli UC (es. F-SOG-07 Checkout)</b>: il diagramma viene aperto solo dopo aver inserito
 *       il primo use case nel boundary, lo Z-order garantisce il boundary in fondo e gli use case in primo piano,
 *       e a fine generazione il focus torna sul primo diagramma per forzare il flush grafico dell'ultimo tab.</li>
 *   <li><b>Caption di Attori e relazioni {@code <<include>>}/{@code <<extend>>}</b>: invoca {@code resetCaption()}
 *       e abilita {@code ICaptionUIModel} cosi' i nomi sotto gli omini e sulle frecce sono sempre visibili.</li>
 *   <li><b>Auto-layout nativo senza rotture post-layout</b>: usa {@code openAndLayoutDiagram(option)} via reflection
 *       (compatibile con tutte le edizioni VP, zero errori di compilazione su {@code LayoutOption}) e non sovrascrive
 *       il boundary con {@code enforceBoundary} quando il layout di VP e' gia' andato a buon fine.</li>
 * </ul>
 *
 * <h3>v6.0 - Idempotenza: rilanciare "Analizza" sullo stesso progetto non duplica nulla</h3>
 * Prima della v6.0 solo gli attori venivano riusati: una seconda analisi creava di nuovo sottosistemi, package, System
 * Boundary, diagrammi e use case (18 + 18 + 18 + 67 elementi in piu' nel DB per ogni rilancio). Ora ogni elemento si
 * RICONCILIA con quello che c'e' gia' su VP, nell'ordine: (1) l'id memorizzato nel modello precedente dello stesso
 * progetto; (2) il nome/gerarchia ({@link VpModelLookup}): package per nome sotto il suo genitore, ISystem per nome sotto
 * il package, diagramma "UCD - &lt;area&gt;", use case per intestazione "[id]" della descrizione o per nome sotto il
 * System Boundary. Un elemento trovato viene AGGIORNATO (nome, descrizione) e la sua forma sul diagramma riusata; solo
 * cio' che manca viene creato. Anche associazioni e relazioni &lt;&lt;include&gt;&gt;/&lt;&lt;extend&gt;&gt; gia' presenti non si
 * ricreano. Gli elementi di VP che il documento non cita piu' NON vengono cancellati.
 * Tutta la ricerca passa da reflection ({@link VpModelLookup}): se una firma manca nell'edizione di VP in uso si
 * ripiega sulla creazione, come nella v5.4.
 *
 * <h3>v7.0 - Un solo System Boundary per tutto il software</h3>
 * <ul>
 *   <li><b>Un unico {@code ISystem}</b> alla radice del progetto, con il nome del SOFTWARE (non dell'area). Ogni diagramma di package ne
 *       disegna una vista (il rettangolo blu): e' sempre la stessa istanza del model, mai una per package.</li>
 *   <li><b>{@code IPackage} = solo raggruppamento logico</b> (annidabile: sottosistema &gt; area). Contiene i diagrammi e gli use case,
 *       non e' mai disegnato come confine del sistema.</li>
 *   <li><b>Dentro il rettangolo blu stanno TUTTI gli use case del diagramma</b>, anche quelli chiamati da altri package (include/extend
 *       verso uno use case di un'altra area): fuori restano solo gli attori.</li>
 *   <li><b>Generalizzazione</b>: gli use case astratti sono disegnati (nome in corsivo) con le frecce {@code IGeneralization} verso i
 *       figli; le associazioni degli attori vanno ai figli concreti.</li>
 *   <li><b>Leggibilita'</b>: gli ovali con extension point si ingrandiscono per contenerli (nome dell'extension point senza il prefisso
 *       "Step No. N -"), e le etichette dei connettori vengono spostate fuori dagli ovali.</li>
 *   <li><b>Progetti creati dalle versioni precedenti</b>: i System Boundary per-area ormai inutili vengono svuotati (gli use case si
 *       spostano nel package) e rimossi, senza duplicare nulla.</li>
 * </ul>
 *
 * <h3>v7.1 - Correzioni UML e di rendering</h3>
 * <ul>
 *   <li><b>{@code <<extend>>} sempre completi</b>: la freccia si crea solo se ENTRAMBI gli estremi hanno una forma sul diagramma (dentro il
 *       rettangolo blu); l'{@code IExtensionPoint} ha il nome REALE dello use case estendente, e' creato prima del connettore e un'ultima
 *       riconciliazione elimina i segnaposto "ExtensionPoint" che VP inventa quando l'extend non ne ha uno.</li>
 *   <li><b>Generalizzazione di attori</b>: la gerarchia del documento (catalogo del parser, salvata nelle aree) diventa {@code IGeneralization}
 *       fra {@code IActor} (triangolo vuoto dal figlio al padre); le associazioni ridondanti dei figli non si disegnano.</li>
 *   <li><b>Generalizzazione di use case</b>: {@code createGeneralization()} diretto, un solo punto di disegno ({@link #generalize}) con
 *       l'orientamento in {@link #GENERALIZATION_FROM_IS_PARENT}; mai due frecce uguali.</li>
 *   <li><b>Un solo System Boundary</b> con il nome pulito del software; le varianti "sporche" (ALBERGATE-UC) si rinominano.</li>
 *   <li><b>Niente diagrammi tagliati</b>: layout {@link LayoutStyle#STRUCTURED} (attori a sinistra) e, dopo QUALSIASI layout, normalizzazione
 *       delle coordinate, boundary ricalcolato, contenimento/Z-order e controllo di integrita' dei connettori.</li>
 *   <li><b>Niente {@code <<CFP:0>>}</b>: gli use case astratti e i frammenti non hanno etichette di misura.</li>
 * </ul>
 *
 * TUTTI i metodi pubblici vanno invocati sul thread grafico (EDT): l'Open API di VP non e' thread-safe.
 */
public final class UseCaseDiagramGenerator {

    /** Algoritmo di auto-layout lanciato a fine generazione. */
    public enum LayoutStyle {
        /**
         * v7.1 - DEFAULT. Layout deterministico del plugin (nessun auto-layout di VP): attori e gerarchie di attori in colonne a SINISTRA del
         * System Boundary, use case su una griglia dentro il rettangolo blu con spazio per le etichette, coordinate sempre &gt;= 40.
         * Stesso input = stesso disegno (rilanci idempotenti).
         */
        STRUCTURED,
        /** A livelli (yFiles "Hierarchic"): attori -> use case -> use case inclusi. Dopo il layout di VP gira SEMPRE la normalizzazione. */
        HIERARCHICAL,
        /** Ortogonale (yFiles "Orthogonal"). */
        ORTHOGONAL,
        /** Nessun layout automatico: resta la griglia iniziale. */
        NONE
    }

    /** Nome del package globale degli attori. */
    public static final String ACTORS_PACKAGE_NAME = "Actors";

    // ---- griglia iniziale (usata durante il disegno incrementale e come ripiego se il layout non e' disponibile) ----
    private static final int ACTOR_X = 40;
    private static final int ACTOR_W = 60;
    private static final int ACTOR_H = 90;
    private static final int ACTOR_Y_STEP = 160;

    private static final int BOUNDARY_X = 200;
    private static final int BOUNDARY_Y = 40;
    private static final int BOUNDARY_PAD = 30;
    /** Fascia alta del boundary riservata al nome dell'area. */
    private static final int BOUNDARY_TITLE = 40;

    private static final int UC_COLS = 3;
    private static final int UC_W = 220;
    private static final int UC_H = 90;
    private static final int UC_COL_STEP = 260;
    private static final int UC_Y_STEP = 130;
    /** Spazio tra il boundary e la colonna delle viste ausiliarie / tra attori e boundary. */
    private static final int OUTSIDE_GAP = 60;

    // ---- v7.1: layout strutturato e normalizzazione ----
    /** Nessuna forma puo' stare a meno di questo margine dall'origine del diagramma (altrimenti VP la taglia in stampa/PDF). */
    private static final int NORMALIZE_MARGIN = 40;
    /** Passo orizzontale fra due colonne di attori (omino 60 px + spazio per la freccia di generalizzazione e per il nome). */
    private static final int ACTOR_COL_STEP = 190;
    /** Altezza di uno "slot" di attore: omino + nome sotto + respiro. */
    private static final int ACTOR_SLOT = ACTOR_H + 60;
    /**
     * Spazio libero fra due ovali (orizzontale / verticale): ci passa l'etichetta &lt;&lt;include&gt;&gt;/&lt;&lt;extend&gt;&gt;. v7.3: 100/70 -&gt; 130/95,
     * perche' con le colonne sfalsate le linee di associazione degli attori devono passare NEGLI SPAZI fra gli ovali.
     */
    private static final int UC_GAP_X = 130;
    private static final int UC_GAP_Y = 95;
    /**
     * v7.3 - Sfalsamento verticale delle colonne di use case ("a gradini"): la colonna {@code c} scende di {@code c * UC_STAGGER_Y}. Con le
     * colonne allineate le associazioni dall'attore (a sinistra) agli ovali della 2a e 3a colonna attraversavano orizzontalmente gli ovali
     * della 1a. Lo sfalsamento alternato {@code (c % 2) * 55} riallineerebbe la 3a colonna con la 1a (stesso problema per la 3a): con i
     * gradini nessuna coppia di colonne e' allineata e, per ovali di altezza standard, il centro della colonna c cade nello spazio libero
     * fra due ovali di ogni colonna precedente.
     */
    private static final int UC_STAGGER_Y = 55;
    /** v7.3 - Margine minimo a sinistra degli attori: il nome sotto l'omino e' piu' largo della figura (60 px) e non deve essere tagliato. */
    private static final int MIN_MARGIN_X = 60;

    /**
     * v7.1 - Orientamento di {@code IGeneralization} nel MODEL di VP. {@code true}: {@code from} = PADRE (supertipo), {@code to} = FIGLIO,
     * come in {@code IExtend} dove {@code from} e' il lato della punta della freccia (qui il triangolo vuoto sta sul padre). Non e'
     * verificabile senza un'istanza di VP: se sul vostro VP il triangolo comparisse sul figlio basta mettere questa costante a
     * {@code false} (e' l'UNICO punto in cui l'orientamento e' deciso: use case e attori passano da {@link #generalize}).
     */
    static final boolean GENERALIZATION_FROM_IS_PARENT = true;

    /** Nomi segnaposto che VP assegna da solo a un extension point appena creato: non devono mai restare nel modello. */
    private static final java.util.regex.Pattern PLACEHOLDER_EP = java.util.regex.Pattern.compile(
            "(?i)^\\s*extension\\s*[-_ ]?\\s*points?\\s*\\d*\\s*$");

    private final DiagramManager diagramManager = ApplicationManager.instance().getDiagramManager();

    private Consumer<String> logSink = message -> { };
    private LayoutStyle layoutStyle = LayoutStyle.STRUCTURED;

    // ---- stato della sessione incrementale ----
    private String projectName;

    /** v7.0 - L'UNICO ISystem del software (radice del progetto), riusato dalla vista di boundary di ogni diagramma. */
    private ISystem globalSystem;
    /** v7.0 - System Boundary per-area creati dalle versioni precedenti (areaId -> ISystem): da svuotare e rimuovere a fine sessione. */
    private final Map<String, ISystem> legacySystems = new LinkedHashMap<>();
    private int legacyUseCasesMoved;
    private int generalizationsDrawn;

    /** Package dei sottosistemi (nome -> IPackage). */
    private final Map<String, IPackage> subsystemPackages = new HashMap<>();
    /** Stato per area funzionale (areaId -> package + boundary + diagramma + viste). */
    private final Map<String, AreaState> areas = new LinkedHashMap<>();

    /** MODEL: l'UNICO IUseCase nel database per ogni use case (ucId -> elemento). */
    private final Map<String, IUseCase> useCaseElements = new HashMap<>();
    /** ucId -> id dell'area che lo possiede (dove sta la sua master view). */
    private final Map<String, String> useCaseHomeArea = new HashMap<>();

    /** Package globale "Actors" (creato o riusato al primo attore che serve). */
    private IPackage actorsPackage;
    /** MODEL: l'UNICO IActor per nome (chiave = {@link CosmicJsonModel#actorKey}); comprende quelli gia' nel DB. */
    private final Map<String, IActor> actorElements = new HashMap<>();
    private boolean existingActorsScanned;
    private int actorsCreated;
    private int actorsReused;
    private int actorAuxiliaryViews;
    /** Chiavi di attore che hanno gia' una master view in qualche diagramma di questa sessione. */
    private final Set<String> mastersOfActors = new HashSet<>();
    /** v7.1 - id degli IActor gia' rinominati col nome canonico in questa sessione (una sola volta). */
    private final Set<String> normalizedActors = new HashSet<>();

    // ---- v6.0: riconciliazione con gli elementi gia' presenti su VP ----
    private CosmicJsonModel previousModel;
    private ExistingIndex existing;
    private int reusedPackages;
    private int reusedSystems;
    private int reusedDiagrams;
    private int reusedUseCases;
    private int reusedAssociations;
    private int reusedRelations;

    private final List<PendingRelation> pending = new ArrayList<>();
    /** Relazioni gia' disegnate ("include|from|to"): un solo IInclude/IExtend nel model per coppia. */
    private final Set<String> drawnRelations = new HashSet<>();
    private int auxiliaryViews;
    /** v6.4 - "idBase\0nome" -> IExtensionPoint gia' agganciato allo use case base in questa sessione (uno per nome, mai doppioni). */
    private final Map<String, IExtensionPoint> extensionPoints = new HashMap<>();
    private int reusedAuxiliaryViews;
    /** v7.0 - ucId -> DTO dello use case (aggiornato in seguito da calcolatore e feedback: serve a dimensionare l'ovale). */
    private final Map<String, UseCase> useCaseDtos = new HashMap<>();
    private boolean containmentWarned;
    private boolean captionsWarned;
    private boolean abstractWarned;
    private int captionsMoved;
    /** v7.0 - id dell'IUseCase BASE -> nomi (puliti) dei suoi extension point: servono a dimensionare l'ovale. */
    private final Map<String, Set<String>> extensionPointNamesOf = new HashMap<>();
    /** v7.1 - ogni {@code <<extend>>} noto (disegnato ora o gia' su VP): serve a riconciliare gli extension point a fine sessione. */
    private final List<ExtendRecord> extendRecords = new ArrayList<>();
    /** v7.1 - generalizzazioni gia' disegnate su un diagramma ("idDiagramma|figlio|padre"): mai due frecce uguali sullo stesso diagramma. */
    private final Set<String> drawnGeneralizations = new HashSet<>();
    /** v7.1 - IGeneralization create in QUESTA sessione ("idA|idB" non orientata): un attore condiviso da piu' aree ha UNA generalizzazione nel model. */
    private final Map<String, IModelElement> createdGeneralizations = new HashMap<>();
    private int actorGeneralizationsDrawn;
    private int placeholderPointsFixed;
    private int integrityRepairs;
    private boolean integrityWarned;

    /** Tutto cio' che il generatore sa di UN'area: package, diagramma, vista del System Boundary UNICO e le viste che ci ha messo. */
    private static final class AreaState {
        final FunctionalArea area;
        final IPackage pkg;
        /** v7.0 - l'ISystem UNICO del software (lo stesso per tutte le aree). */
        final ISystem systemModel;
        /** VIEW del System Boundary UNICO su QUESTO diagramma. */
        final ISystemUIModel boundary;
        final IUseCaseDiagramUIModel diagram;
        boolean opened;
        /** VIEW: ucId -> forma su QUESTO diagramma (master view se lo use case e' dell'area, vista condivisa altrimenti). */
        final Map<String, IUseCaseUIModel> useCaseViews = new HashMap<>();
        /** Le viste degli use case PROPRI dell'area (master view). */
        final List<IUseCaseUIModel> ownedViews = new ArrayList<>();
        /**
         * v7.0 - Viste di use case di ALTRE aree chiamati da questo diagramma (include/extend): stanno DENTRO il rettangolo blu come
         * gli altri (sono use case del sistema), ma sono viste ausiliarie dell'unico IUseCase.
         */
        final List<IUseCaseUIModel> auxiliaryViews = new ArrayList<>();
        /** VIEW: chiave attore -> forma su questo diagramma (fuori dal boundary). */
        final Map<String, IActorUIModel> actorViews = new LinkedHashMap<>();
        /** Connettori <<include>>, <<extend>> e generalizzazioni su questo diagramma (per ripristinare le etichette dopo il layout). */
        final List<IDiagramElement> relationConnectors = new ArrayList<>();
        /** v7.0 - gli estremi di ogni connettore (per spostare le etichette fuori dagli ovali). */
        final List<ConnectorLink> connectorLinks = new ArrayList<>();
        /** v7.1 - TUTTI i connettori del diagramma (associazioni, include, extend, generalizzazioni) con i due estremi: serve al controllo di integrita'. */
        final List<ConnectorLink> allLinks = new ArrayList<>();
        /** v7.1 - chiave attore -> viste degli use case a cui e' associato SU QUESTO diagramma (serve a posizionarlo all'altezza giusta). */
        final Map<String, List<IUseCaseUIModel>> actorUcViews = new HashMap<>();
        /** v7.1 - generalizzazioni fra attori su questo diagramma: {chiave figlio, chiave padre}. */
        final List<String[]> actorEdges = new ArrayList<>();

        /** v7.0 - vista del System Boundary PER-AREA lasciato da una versione precedente su un diagramma riusato (null se non c'e'). */
        Object legacyBoundary;

        /** v6.0 - true se il diagramma esisteva gia' su VP (le forme gia' presenti vanno riusate, non ricreate). */
        boolean reusedDiagram;
        /** v6.0 - modelId -> forma gia' presente su un diagramma riusato (costruito al primo bisogno). */
        Map<String, Object> existingViews;

        AreaState(FunctionalArea area, IPackage pkg, ISystem systemModel, ISystemUIModel boundary,
                  IUseCaseDiagramUIModel diagram) {
            this.area = area;
            this.pkg = pkg;
            this.systemModel = systemModel;
            this.boundary = boundary;
            this.diagram = diagram;
        }
    }

    /** Un connettore disegnato e le due viste che collega. */
    private static final class ConnectorLink {
        final IDiagramElement connector;
        final IDiagramElement from;
        final IDiagramElement to;

        ConnectorLink(IDiagramElement connector, IDiagramElement from, IDiagramElement to) {
            this.connector = connector;
            this.from = from;
            this.to = to;
        }
    }

    /** Un {@code <<extend>>} e i suoi due use case (base = esteso, extension = estensione) con l'eventuale {@code IExtend} del model. */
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

    private enum RelationKind { INCLUDE, EXTEND, GENERALIZATION }

    private static final class PendingRelation {
        final RelationKind kind;
        final boolean include;
        final String fromUcId;
        final String toUcId;
        final String extensionPoint;

        PendingRelation(RelationKind kind, String fromUcId, String toUcId, String extensionPoint) {
            this.kind = kind;
            this.include = kind == RelationKind.INCLUDE;
            this.fromUcId = fromUcId;
            this.toUcId = toUcId;
            this.extensionPoint = extensionPoint;
        }

        String label() {
            switch (kind) {
                case INCLUDE: return "<<include>>";
                case EXTEND: return "<<extend>>";
                default: return "generalizzazione";
            }
        }
    }

    /** Collega il generatore al log della UI che ha invocato l'analisi. */
    public void setLogSink(Consumer<String> logSink) {
        this.logSink = (logSink != null) ? logSink : (message -> { });
    }

    /** Sceglie il layout di fine generazione (default {@link LayoutStyle#STRUCTURED}). */
    public void setLayoutStyle(LayoutStyle style) {
        this.layoutStyle = (style != null) ? style : LayoutStyle.STRUCTURED;
    }

    // ------------------------------------------------------------------
    // Ciclo di vita incrementale
    // ------------------------------------------------------------------

    /** Avvia una nuova sessione di disegno (package, boundary e diagrammi si creano al primo use case di ciascuna area). */
    public void begin(String projectName) {
        begin(projectName, null);
    }

    /**
     * Come {@link #begin(String)}, con il modello COSMIC PRECEDENTE dello stesso progetto (o null): gli id VP che
     * contiene (package, System Boundary, diagramma e use case di ogni area) permettono di riconoscere gli elementi gia'
     * generati anche se nel frattempo sono stati rinominati su VP.
     */
    public void begin(String projectName, CosmicJsonModel previous) {
        this.previousModel = previous;
        this.existing = null;
        reusedPackages = 0;
        reusedSystems = 0;
        reusedDiagrams = 0;
        reusedUseCases = 0;
        reusedAssociations = 0;
        reusedRelations = 0;
        this.projectName = projectName;
        subsystemPackages.clear();
        areas.clear();
        useCaseElements.clear();
        useCaseHomeArea.clear();
        actorsPackage = null;
        actorElements.clear();
        existingActorsScanned = false;
        actorsCreated = 0;
        actorsReused = 0;
        actorAuxiliaryViews = 0;
        mastersOfActors.clear();
        normalizedActors.clear();
        pending.clear();
        drawnRelations.clear();
        auxiliaryViews = 0;
        reusedAuxiliaryViews = 0;
        extensionPoints.clear();
        globalSystem = null;
        legacySystems.clear();
        legacyUseCasesMoved = 0;
        generalizationsDrawn = 0;
        useCaseDtos.clear();
        containmentWarned = false;
        captionsWarned = false;
        abstractWarned = false;
        captionsMoved = 0;
        extensionPointNamesOf.clear();
        extendRecords.clear();
        drawnGeneralizations.clear();
        createdGeneralizations.clear();
        actorGeneralizationsDrawn = 0;
        placeholderPointsFixed = 0;
        integrityRepairs = 0;
        integrityWarned = false;
    }

    /**
     * Disegna UN use case nel boundary del diagramma della SUA area (creando package, boundary e diagramma al primo
     * use case dell'area), gli attori che ancora non ci sono (fuori dal boundary), le associazioni e le relazioni di
     * include/extend ora risolvibili (comprese quelle verso use case di altre aree, via vista ausiliaria).
     */
    public void appendUseCase(CosmicJsonModel model, UseCase uc) {
        FunctionalArea area = model.areaOf(uc);
        if (area == null) {
            throw new IllegalStateException("Lo use case [" + uc.id + "] non appartiene ad alcuna area funzionale del modello.");
        }
        ISystem system = ensureGlobalSystem(model);
        AreaState st = ensureArea(area, system);

        // --- MODEL: l'unico IUseCase, figlio del PACKAGE dell'area (raggruppamento logico; v6.0: riusato se esiste gia') ---
        IUseCase ucModel = reuseUseCase(st, uc);
        boolean ucReused = ucModel != null;
        String description = UseCaseDescription.build(uc);
        if (ucReused) {
            reusedUseCases++;
            if (!Objects.equals(ucModel.getName(), uc.name)) {
                ucModel.setName(uc.name);
            }
            String current = ucModel.getDescription();
            if (current == null || !current.strip().equals(description.strip())) {
                ucModel.setDescription(description);
            }
            adoptIntoPackage(st, ucModel, uc);
        } else {
            ucModel = IModelElementFactory.instance().createUseCase();
            ucModel.setName(uc.name);
            ucModel.setDescription(description);
            st.pkg.addChild(ucModel);
        }
        markAbstract(ucModel, uc.abstractUc);
        if (!uc.isMeasurable()) {
            // v7.1 - astratti e frammenti inclusi NON sono processi funzionali: nessuna etichetta <<CFP:N>> (e mai <<CFP:0>>) / <<Violation>>,
            // nemmeno quelle lasciate da una generazione precedente.
            VisualFeedbackApplier.clearMeasurementStereotypes(ucModel);
        }
        useCaseDtos.put(uc.id, uc);

        // --- VIEW: la master view, CONTENUTA nella forma del boundary UNICO (containment di UI). Se il diagramma ne ha gia' una
        //     per questo use case (rilancio) si riusa e si sposta nel boundary; altrimenti si crea e si inserisce nel boundary. ---
        IUseCaseUIModel ucView = ucReused ? existingView(st, ucModel, IUseCaseUIModel.class) : null;
        if (ucView == null) {
            ucView = (IUseCaseUIModel) diagramManager.createDiagramElement(st.diagram, ucModel);
            int index = insideCount(st);
            placeInsideBoundary(st, ucView, uc.id, true);        // prima il containment, poi le coordinate (stesso ordine delle versioni precedenti)
            ucView.setBounds(ownedX(index % UC_COLS), ownedY(index / UC_COLS), UC_W, UC_H);
            st.ownedViews.add(ucView);
            fitBoundaryToGrid(st);
        } else {
            st.ownedViews.add(ucView);
            placeInsideBoundary(st, ucView, uc.id, false);
        }

        st.useCaseViews.put(uc.id, ucView);
        useCaseElements.put(uc.id, ucModel);
        useCaseHomeArea.put(uc.id, area.id);
        uc.vpElementId = ucModel.getId();          // Epic 4: ID tracking robusto (l'id del MODEL, uno solo)
        uc.diagramId = st.diagram.getId();         // diagramma master: le viste ausiliarie non lo cambiano

        // --- Attori + associazioni (primario, poi gli altri) ---
        List<String> actorIds = new ArrayList<>();
        if (uc.primaryActorId != null) {
            actorIds.add(uc.primaryActorId);
        }
        for (String co : uc.coActorIds) {
            if (co != null && !actorIds.contains(co)) {
                actorIds.add(co);
            }
        }
        // v7.0 - l'associazione attore-use case si disegna sugli use case CONCRETI: quelle dell'astratto sono gia' state propagate ai suoi
        // figli (UML: i figli ereditano le associazioni del padre, e l'astratto non viene mai istanziato da un attore).
        if (!uc.abstractUc) {
            List<Actor> associated = associationActors(area, model, actorIds);
            for (Actor actor : associated) {
                drawActorAssociation(st, model, actor.id, ucModel, ucView);
            }
            // v7.1 - gerarchia degli attori: ogni attore che compare sul diagramma porta con se' la sua famiglia (antenati e specializzazioni)
            // con le frecce di generalizzazione (triangolo vuoto dal figlio al padre).
            for (Actor actor : associated) {
                drawActorFamily(st, area, actor);
            }
        }

        // Apriamo il diagramma SOLO dopo aver inserito il primo use case e i suoi attori: evita il glitch
        // di rendering del boundary vuoto / figlio nascosto sul tab attivo.
        if (!st.opened) {
            st.opened = true;
            diagramManager.openDiagram(st.diagram);
            for (IActorUIModel a : st.actorViews.values()) {
                refreshCaption(a);
            }
        }

        // --- Relazioni (si disegnano quando esistono entrambi i model) ---
        for (String includedId : uc.includesIds) {
            pending.add(new PendingRelation(RelationKind.INCLUDE, uc.id, includedId, null));
        }
        for (ExtendRelation ext : uc.extendsList) {
            pending.add(new PendingRelation(RelationKind.EXTEND, uc.id, ext.targetId, ext.extensionPoint));
        }
        for (String childId : uc.generalizesIds) {
            pending.add(new PendingRelation(RelationKind.GENERALIZATION, uc.id, childId, null));
        }
        flushPendingRelations(false);
    }

    /**
     * Chiude la sessione: segnala le relazioni mai risolte, applica auto-layout, Z-order dei figli e caption
     * su OGNI diagramma ormai completo, e riporta il focus sul primo diagramma.
     */
    public void finish() {
        flushPendingRelations(true);
        removeLegacySystems();
        settleUseCaseParents();
        reconcileExtensionPoints();
        int laidOut = 0;
        String lastLayoutMode = "";
        IUseCaseDiagramUIModel firstDiagram = null;
        for (AreaState st : areas.values()) {
            if (firstDiagram == null) {
                firstDiagram = st.diagram;
            }
            String mode = layoutAndPolishDiagram(st);
            if (mode != null) {
                laidOut++;
                lastLayoutMode = mode;
            }
        }
        // Riporta il focus sul primo diagramma: forza il flush grafico dell'ultimo tab (es. F-SOG-07)
        // e lascia l'utente sulla prima area funzionale del progetto.
        if (firstDiagram != null && areas.size() > 1) {
            try {
                diagramManager.openDiagram(firstDiagram);
            } catch (RuntimeException ignored) { }
        }
        logSink.accept("Generati " + areas.size() + " diagrammi di package, tutti con la vista dello STESSO System Boundary "
                + "(\"" + (globalSystem == null ? "" : globalSystem.getName()) + "\"), "
                + useCaseElements.size() + " use case nel modello VP; "
                + auxiliaryViews + " viste degli use case chiamati da altri package (dentro il rettangolo blu)"
                + (reusedAuxiliaryViews > 0 ? " (+" + reusedAuxiliaryViews + " gia' presenti, riusate)" : "")
                + (generalizationsDrawn > 0 ? ", " + generalizationsDrawn + " generalizzazioni di use case" : "")
                + (actorGeneralizationsDrawn > 0 ? ", " + actorGeneralizationsDrawn + " generalizzazioni di attori" : "")
                + (placeholderPointsFixed > 0 ? ", " + placeholderPointsFixed + " extension point segnaposto eliminati" : "")
                + (integrityRepairs > 0 ? ", " + integrityRepairs + " forme ricreate dal controllo di integrita'" : "")
                + (captionsMoved > 0 ? ", " + captionsMoved + " etichette dei connettori spostate fuori dagli ovali" : "") + ". "
                + "Attori: " + actorsCreated + " creati nel package '" + ACTORS_PACKAGE_NAME + "', "
                + actorsReused + " riusati dal database, " + actorAuxiliaryViews + " viste ausiliarie aggiuntive. "
                + "Auto-layout: " + laidOut + "/" + areas.size() + " diagrammi (" + layoutStyle
                + (lastLayoutMode.isEmpty() ? "" : ", " + lastLayoutMode) + ").");
        if (reusedPackages + reusedSystems + reusedDiagrams + reusedUseCases + reusedAssociations + reusedRelations > 0) {
            logSink.accept("Riuso di elementi gia' presenti su VP (nessun duplicato): " + reusedPackages + " package, "
                    + reusedSystems + " System Boundary, " + reusedDiagrams + " diagrammi, " + reusedUseCases
                    + " use case (aggiornati), " + reusedAssociations + " associazioni, " + reusedRelations
                    + " relazioni <<include>>/<<extend>>.");
        }
        pending.clear();
    }

    /** Scorciatoia "a lotto": equivale a begin + appendUseCase per ogni use case + finish. */
    public void generate(CosmicJsonModel model) {
        begin(model.projectName);
        for (UseCase uc : model.allUseCases()) {
            appendUseCase(model, uc);
        }
        finish();
    }

    // ------------------------------------------------------------------
    // Package, boundary e diagramma dell'area
    // ------------------------------------------------------------------

    /**
     * L'UNICO ISystem del software, alla radice del progetto: riusato (id del modello precedente, poi nome alla radice) o creato.
     * Non e' figlio di nessun package: i package sono solo raggruppamento logico.
     */
    private ISystem ensureGlobalSystem(CosmicJsonModel model) {
        if (globalSystem != null) {
            return globalSystem;
        }
        // v7.1 - il nome e' SEMPRE quello pulito del software ("Albergate", mai "ALBERGATE-UC"): anche se il modello arriva da una
        // sessione che aveva salvato il nome "sporco" del file.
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
            sys = index().findSystem(null, name);                      // un System Boundary alla radice con questo nome
        }
        if (sys == null) {
            sys = index().findRootSystemByCleanName(name);              // v7.1 - una variante "sporca" (ALBERGATE-UC) dello stesso nome
        }
        if (sys == null) {
            sys = IModelElementFactory.instance().createSystem();
            sys.setName(name);
        } else {
            reusedSystems++;
            String current = sys.getName() == null ? "" : sys.getName().trim();
            // Si rinomina se il nome e' vuoto o se e' una variante "sporca" dello stesso nome (ALBERGATE-UC -> Albergate); un nome
            // scelto a mano dall'utente (diverso anche dopo la pulizia) non si tocca.
            boolean dirtyVariant = current.isEmpty()
                    || name.equalsIgnoreCase(CosmicJsonModel.cleanSystemName(current));
            if (dirtyVariant && !current.equals(name)) {
                sys.setName(name);
                logSink.accept("System Boundary rinominato \"" + current + "\" -> \"" + name + "\" (nome pulito del software).");
            }
        }
        globalSystem = sys;
        model.vpSystemId = sys.getId();
        // Eventuali altri System Boundary alla radice con lo stesso nome pulito: sono doppioni, non si cancellano (potrebbero avere
        // contenuto dell'utente) ma si segnalano.
        for (ISystem other : index().rootSystemsByCleanName(name)) {
            if (!Objects.equals(other.getId(), sys.getId())) {
                logSink.accept("ATTENZIONE: esiste un altro System Boundary alla radice (\"" + other.getName() + "\") con lo stesso nome del "
                        + "software; il plugin usa solo \"" + sys.getName() + "\". Eliminalo a mano se e' un doppione.");
            }
        }
        return sys;
    }

    /** Package + diagramma dell'area (riusati se esistono gia' su VP, v6.0) con la vista del System Boundary UNICO. */
    private AreaState ensureArea(FunctionalArea area, ISystem system) {
        AreaState st = areas.get(area.id);
        if (st != null) {
            return st;
        }

        Prior before = priorOf(area);
        if (before.subsystemPackage != null && area.subsystem != null && !area.subsystem.isBlank()) {
            subsystemPackages.putIfAbsent(area.subsystem.trim(), before.subsystemPackage);   // il sottosistema rinominato su VP si riusa
        }
        IPackage subsystemPkg = ensureSubsystemPackage(area.subsystem);

        // --- package dell'area: SOLO raggruppamento logico ---
        IPackage pkg = reuseAreaPackage(before, area, subsystemPkg);
        if (pkg == null) {
            pkg = IModelElementFactory.instance().createPackage();
            pkg.setName(area.label());
            if (subsystemPkg != null) {
                subsystemPkg.addChild(pkg);
            }
        } else {
            reusedPackages++;
        }
        area.vpPackageId = pkg.getId();

        // --- v7.0: il System Boundary per-area delle versioni precedenti non serve piu' (si ripulisce a fine sessione) ---
        collectLegacySystem(before, area, pkg, system);
        area.vpSystemId = null;

        // --- diagramma use case: DENTRO il package dell'area ---
        IUseCaseDiagramUIModel diagram = reuseDiagram(before, area, pkg);
        boolean diagramReused = diagram != null;
        if (diagram == null) {
            @SuppressWarnings("deprecation")
            String diagramType = DiagramManager.DIAGRAM_TYPE_USE_CASE_DIAGRAM;
            diagram = (IUseCaseDiagramUIModel) diagramManager.createDiagram(diagramType);
            diagram.setName(diagramName(area));
            pkg.addSubDiagram(diagram);                 // il diagramma sta FISICAMENTE dentro il package dell'area
        } else {
            reusedDiagrams++;
        }
        area.diagramId = diagram.getId();

        st = new AreaState(area, pkg, system, null, diagram);
        st.reusedDiagram = diagramReused;
        return finishAreaState(st, system, diagram);
    }

    /** Un System Boundary per-area di una generazione precedente (id noto, oppure figlio del package con il nome dell'area). */
    private void collectLegacySystem(Prior before, FunctionalArea area, IPackage pkg, ISystem global) {
        if (before.systemId != null) {
            Object o = VpModelLookup.elementById(index().project, before.systemId);
            if (o instanceof ISystem && !Objects.equals(((ISystem) o).getId(), global.getId())) {
                legacySystems.put(area.id, (ISystem) o);
                return;
            }
        }
        ISystem byName = index().findSystem(pkg.getId(), area.label());
        if (byName != null && !Objects.equals(byName.getId(), global.getId())) {
            legacySystems.putIfAbsent(area.id, byName);
        }
    }

    private AreaState finishAreaState(AreaState partial, ISystem systemModel, IUseCaseDiagramUIModel diagram) {
        // VIEW del System Boundary UNICO (mantiene il colore blu di default di Visual Paradigm): riusata se il diagramma ne ha gia' una.
        ISystemUIModel boundary = partial.reusedDiagram ? existingView(partial, systemModel, ISystemUIModel.class) : null;
        if (boundary == null) {
            boundary = (ISystemUIModel) diagramManager.createDiagramElement(diagram, systemModel);
            boundary.setBounds(BOUNDARY_X, BOUNDARY_Y, boundaryWidth(1), boundaryHeight(1));
        }
        AreaState st = new AreaState(partial.area, partial.pkg, systemModel, boundary, diagram);
        st.reusedDiagram = partial.reusedDiagram;
        st.existingViews = partial.existingViews;
        ISystem legacy = legacySystems.get(st.area.id);
        if (legacy != null && st.reusedDiagram) {
            st.legacyBoundary = existingView(st, legacy, ISystemUIModel.class);    // le sue forme figlie passano al boundary unico
        }
        areas.put(st.area.id, st);
        return st;
    }

    private static String diagramName(FunctionalArea area) {
        return "UCD - " + area.label();
    }

    private IPackage ensureSubsystemPackage(String subsystem) {
        if (subsystem == null || subsystem.isBlank()) {
            return null;
        }
        String key = subsystem.trim();
        IPackage pkg = subsystemPackages.get(key);
        if (pkg == null) {
            pkg = index().findPackage(null, key);                       // v6.0: un sottosistema gia' presente alla radice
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

    // ------------------------------------------------------------------
    // v6.0 - Riconciliazione con gli elementi gia' presenti su VP
    // ------------------------------------------------------------------

    /** Id VP gia' noti per un'area (dal modello precedente o ricavati dagli use case gia' presenti): package, System Boundary, diagramma. */
    private static final class Prior {
        String packageId;
        String systemId;
        String diagramId;
        /** Il package "sottosistema" che contiene il package dell'area (se e' un IPackage), null altrimenti. */
        IPackage subsystemPackage;
    }

    /**
     * Cosa c'e' gia' su VP per questa area. Fonti, in ordine: gli id del modello precedente dello stesso progetto;
     * poi, per cio' che manca (nessun .cosmic.json, oppure package/boundary/diagramma rinominati a mano), l'ANCORA degli
     * use case gia' presenti con l'intestazione "[id]" nella descrizione: il loro System Boundary/package/diagramma sono
     * quelli dell'area, qualunque nome abbiano ora.
     */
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
                    if (p.systemId == null) {
                        p.systemId = parent.getId();
                    }
                    IModelElement up = parent.getParent();
                    if (p.packageId == null && up instanceof IPackage) {
                        p.packageId = up.getId();
                    }
                } else if (parent instanceof IPackage && p.packageId == null) {
                    p.packageId = parent.getId();
                }
                break;
            }
            if (p.diagramId == null && p.packageId != null) {
                List<IUseCaseDiagramUIModel> inside = idx.diagramsByParent.get(p.packageId);
                if (inside != null && inside.size() == 1) {            // un solo diagramma use case dentro il package: e' il suo
                    p.diagramId = inside.get(0).getId();
                }
            }
        }
        if (p.packageId != null) {
            Object pkg = VpModelLookup.elementById(index().project, p.packageId);
            if (pkg instanceof IModelElement && ((IModelElement) pkg).getParent() instanceof IPackage) {
                p.subsystemPackage = (IPackage) ((IModelElement) pkg).getParent();
            }
        }
        return p;
    }

    /** Il package gia' esistente dell'area: per id (modello precedente), altrimenti per nome sotto il sottosistema (o alla radice). */
    private IPackage reuseAreaPackage(Prior before, FunctionalArea area, IPackage subsystemPkg) {
        if (before.packageId != null) {
            Object o = VpModelLookup.elementById(index().project, before.packageId);
            if (o instanceof IPackage) {
                return (IPackage) o;
            }
        }
        return index().findPackage(subsystemPkg == null ? null : subsystemPkg.getId(), area.label());
    }

    private IUseCaseDiagramUIModel reuseDiagram(Prior before, FunctionalArea area, IPackage pkg) {
        if (before.diagramId != null) {
            Object d = VpModelLookup.diagramOf(index().project, before.diagramId);
            if (d instanceof IUseCaseDiagramUIModel) {
                return (IUseCaseDiagramUIModel) d;
            }
        }
        List<IUseCaseDiagramUIModel> byName = index().diagramsByName.get(diagramName(area));
        if (byName == null || byName.isEmpty()) {
            return null;
        }
        for (IUseCaseDiagramUIModel d : byName) {                      // preferisce quello che sta dentro il package dell'area
            Object parent = VpModelLookup.endOf(d, "getParentModel");
            if (parent != null && Objects.equals(VpModelLookup.idOf(parent), pkg.getId())) {
                return d;
            }
        }
        return byName.get(0);
    }

    /**
     * v7.0 - Lo use case ora sta nel PACKAGE dell'area (raggruppamento logico), non in un System Boundary. Se una generazione
     * precedente l'aveva messo dentro un ISystem (per-area, v5.1-v6.x) lo si sposta nel package; se l'utente l'ha riorganizzato in
     * un altro package lo si lascia dov'e'.
     */
    private void adoptIntoPackage(AreaState st, IUseCase ucModel, UseCase uc) {
        IModelElement parent = ucModel.getParent();
        if (!(parent instanceof ISystem)) {
            return;
        }
        try {
            st.pkg.addChild(ucModel);
        } catch (RuntimeException e) {
            logSink.accept("[" + uc.id + "] spostamento nel package '" + st.area.label() + "' non riuscito (" + e + ").");
            return;
        }
        IModelElement now = ucModel.getParent();
        if (now != null && Objects.equals(now.getId(), st.pkg.getId())) {
            legacyUseCasesMoved++;
        } else {
            logSink.accept("[" + uc.id + "] e' ancora dentro il System Boundary precedente: spostalo a mano nel package '"
                    + st.area.label() + "' (la vista nel diagramma e' comunque corretta).");
        }
    }

    /**
     * v7.0 - Imposta la proprieta' "Abstract" dell'use case (nome in corsivo su VP). Per reflection: se l'edizione di VP in uso non
     * espone {@code setAbstract} l'astrazione resta comunque scritta nella descrizione e nelle frecce di generalizzazione.
     */
    private void markAbstract(IUseCase ucModel, boolean wanted) {
        Object current = invokeValue(ucModel, "isAbstract");
        if (current instanceof Boolean && ((Boolean) current) == wanted) {
            return;
        }
        if (!wanted && !(current instanceof Boolean)) {
            return;                                   // niente da disfare se l'API non risponde
        }
        try {
            if (invokePublic(ucModel, "setAbstract", Boolean.valueOf(wanted)) == InvocationResult.NOT_FOUND
                    && wanted && !abstractWarned) {
                abstractWarned = true;
                logSink.accept("Use case astratto '" + ucModel.getName() + "': questa edizione di VP non espone setAbstract(); "
                        + "l'astrazione e' riportata nella descrizione e nelle generalizzazioni.");
            }
        } catch (RuntimeException e) {
            if (wanted && !abstractWarned) {
                abstractWarned = true;
                logSink.accept("Use case astratto '" + ucModel.getName() + "': setAbstract non riuscito (" + e + ").");
            }
        }
    }

    /**
     * Lo use case gia' su VP che corrisponde a {@code uc}: per id (modello precedente), poi tra i figli del System
     * Boundary (o del package) dell'area per intestazione "[id]" della descrizione, infine per nome. Ognuno si assegna a
     * UN solo use case del documento ({@code claimed}).
     */
    private IUseCase reuseUseCase(AreaState st, UseCase uc) {
        ExistingIndex idx = index();
        UseCase before = previousModel == null ? null : previousModel.findUseCase(uc.id);
        if (before != null && before.vpElementId != null && !idx.claimed.contains(before.vpElementId)) {
            Object o = VpModelLookup.elementById(idx.project, before.vpElementId);
            if (o instanceof IUseCase) {
                idx.claimed.add(before.vpElementId);
                return (IUseCase) o;
            }
        }
        List<IUseCase> candidates = new ArrayList<>();
        ISystem legacy = legacySystems.get(st.area.id);               // v7.0: gli use case delle versioni precedenti stavano nel boundary per-area
        if (legacy != null) {
            addAll(candidates, idx.useCasesByParent.get(legacy.getId()));
        }
        addAll(candidates, idx.useCasesByParent.get(st.pkg.getId()));
        String header = "[" + uc.id + "]";
        for (IUseCase c : candidates) {
            String d = c.getDescription();
            if (!idx.claimed.contains(c.getId()) && d != null && d.stripLeading().startsWith(header)) {
                idx.claimed.add(c.getId());
                return c;
            }
        }
        // v6.4 - senza modello precedente, uno use case spostato su VP FUORI da questo System Boundary/package resta riconoscibile
        // dall'intestazione "[id]" della descrizione (indice di tutto il progetto): si riusa invece di crearne un doppione.
        IUseCase moved = idx.useCaseByHeader.get(uc.id);
        if (moved != null && !idx.claimed.contains(moved.getId())) {
            idx.claimed.add(moved.getId());
            return moved;
        }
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

    /** La forma gia' presente sul diagramma di {@code st} per questo elemento MODEL (null se non c'e' o l'API non risponde). */
    private <T> T existingView(AreaState st, IModelElement model, Class<T> type) {
        if (model == null) {
            return null;
        }
        if (st.existingViews == null) {
            st.existingViews = new HashMap<>();
            for (Object view : VpModelLookup.diagramElementsOf(st.diagram)) {
                String id = VpModelLookup.idOf(VpModelLookup.modelElementOf(view));
                if (id != null) {
                    st.existingViews.putIfAbsent(id, view);
                }
            }
        }
        Object view = st.existingViews.get(model.getId());
        return type.isInstance(view) ? type.cast(view) : null;
    }

    private ExistingIndex index() {
        if (existing == null) {
            existing = new ExistingIndex();
        }
        return existing;
    }

    /**
     * Fotografia (una per sessione) di cio' che il progetto VP contiene gia': package, System Boundary, diagrammi use
     * case, use case per genitore, associazioni e relazioni. Costruita per reflection tramite {@link VpModelLookup}; se
     * l'API non risponde le mappe restano vuote e il generatore crea tutto (comportamento della v5.4).
     */
    private static final class ExistingIndex {
        final IProject project;
        /** "idGenitore\0nome" -> package ("" come genitore = radice del progetto). */
        final Map<String, IPackage> packages = new HashMap<>();
        final Map<String, ISystem> systems = new HashMap<>();
        final Map<String, List<IUseCase>> useCasesByParent = new HashMap<>();
        final Map<String, List<IUseCaseDiagramUIModel>> diagramsByName = new HashMap<>();
        /** v6.0 - id del package che CONTIENE il diagramma -> diagrammi use case al suo interno. */
        final Map<String, List<IUseCaseDiagramUIModel>> diagramsByParent = new HashMap<>();
        /** v6.0 - id logico ("[id]" in testa alla descrizione) -> use case gia' su VP, per riconoscerli anche se rinominati/spostati. */
        final Map<String, IUseCase> useCaseByHeader = new HashMap<>();
        final Set<String> associations = new HashSet<>();
        /** v7.1 - chiave non orientata della coppia -> elemento IAssociation (per ridisegnarlo su un diagramma che non lo mostra). */
        final Map<String, IModelElement> associationElements = new HashMap<>();
        final Set<String> relations = new HashSet<>();
        /** v7.1 - "tipo|from|to" -> elemento relazione del model (per riusarlo nei diagrammi e riparare gli extension point). */
        final Map<String, IModelElement> relationElements = new HashMap<>();
        /** Id di elementi VP gia' assegnati a uno use case del documento in questa sessione. */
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
                    IUseCaseDiagramUIModel diagram = (IUseCaseDiagramUIModel) d;
                    String name = diagram.getName();
                    if (name != null) {
                        diagramsByName.computeIfAbsent(name, k -> new ArrayList<>()).add(diagram);
                    }
                    String parentId = VpModelLookup.idOf(VpModelLookup.endOf(diagram, "getParentModel"));
                    if (parentId != null) {
                        diagramsByParent.computeIfAbsent(parentId, k -> new ArrayList<>()).add(diagram);
                    }
                }
            }
            for (Object a : VpModelLookup.elementsOfType(p, IModelElementFactory.MODEL_TYPE_ASSOCIATION)) {
                String from = VpModelLookup.idOf(VpModelLookup.endOf(a, "getFrom"));
                String to = VpModelLookup.idOf(VpModelLookup.endOf(a, "getTo"));
                if (from != null && to != null) {
                    associations.add(pairKey(from, to));
                    if (a instanceof IModelElement) {
                        associationElements.putIfAbsent(pairKey(from, to), (IModelElement) a);
                    }
                }
            }
            collectRelations("include|", IModelElementFactory.MODEL_TYPE_INCLUDE);
            collectRelations("extend|", IModelElementFactory.MODEL_TYPE_EXTEND);
            collectRelations("generalization|", "Generalization");
        }

        private void collectRelations(String prefix, String modelType) {
            for (Object r : VpModelLookup.elementsOfType(project, modelType)) {
                String from = VpModelLookup.idOf(VpModelLookup.endOf(r, "getFrom"));
                String to = VpModelLookup.idOf(VpModelLookup.endOf(r, "getTo"));
                if (from != null && to != null) {
                    relations.add(prefix + from + "|" + to);
                    if (r instanceof IModelElement) {
                        relationElements.putIfAbsent(prefix + from + "|" + to, (IModelElement) r);
                    }
                }
            }
        }

        /** L'elemento relazione del model fra i due elementi (kind = "include"/"extend"/"generalization"), nell'orientamento dato. */
        IModelElement relationElement(String kind, IModelElement from, IModelElement to) {
            return relationElements.get(kind + "|" + from.getId() + "|" + to.getId());
        }

        /** L'IGeneralization fra i due elementi in QUALUNQUE orientamento (null se non c'e'). */
        IModelElement generalizationBetween(IModelElement a, IModelElement b) {
            IModelElement r = relationElement("generalization", a, b);
            return r != null ? r : relationElement("generalization", b, a);
        }

        /** Un System Boundary alla radice il cui nome, pulito, coincide con {@code cleanName} (anche se il nome attuale e' "sporco"). */
        ISystem findRootSystemByCleanName(String cleanName) {
            List<ISystem> all = rootSystemsByCleanName(cleanName);
            return all.isEmpty() ? null : all.get(0);
        }

        List<ISystem> rootSystemsByCleanName(String cleanName) {
            List<ISystem> out = new ArrayList<>();
            for (Map.Entry<String, ISystem> e : systems.entrySet()) {
                if (!e.getKey().startsWith("\u0000")) {
                    continue;                                            // solo la radice del progetto (genitore vuoto)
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

        boolean hasAssociation(IModelElement a, IModelElement b) {
            return associations.contains(pairKey(a.getId(), b.getId()));
        }

        IModelElement associationElement(IModelElement a, IModelElement b) {
            return associationElements.get(pairKey(a.getId(), b.getId()));
        }

        boolean hasRelation(boolean include, IModelElement from, IModelElement to) {
            return relations.contains((include ? "include|" : "extend|") + from.getId() + "|" + to.getId());
        }

        /** Generalizzazione fra i due use case, in qualunque orientamento (non si duplica mai). */
        boolean hasGeneralization(IModelElement a, IModelElement b) {
            return relations.contains("generalization|" + a.getId() + "|" + b.getId())
                    || relations.contains("generalization|" + b.getId() + "|" + a.getId());
        }

        /** "[UC-GES-01.1] Nome..." -> "UC-GES-01.1"; null se la descrizione non comincia con l'intestazione generata dal plugin. */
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

        private static String pairKey(String a, String b) {
            return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
        }
    }

    // ------------------------------------------------------------------
    // Geometria iniziale (griglia dentro il boundary)
    // ------------------------------------------------------------------

    private static int ownedX(int col) {
        return BOUNDARY_X + BOUNDARY_PAD + col * UC_COL_STEP;
    }

    private static int ownedY(int row) {
        return BOUNDARY_Y + BOUNDARY_TITLE + row * UC_Y_STEP;
    }

    private static int boundaryWidth(int cols) {
        return (cols - 1) * UC_COL_STEP + UC_W + 2 * BOUNDARY_PAD;
    }

    private static int boundaryHeight(int rows) {
        return (rows - 1) * UC_Y_STEP + UC_H + BOUNDARY_TITLE + BOUNDARY_PAD;
    }

    /** Numero di viste di use case DENTRO il rettangolo blu di questo diagramma (proprie + chiamate da altri package). */
    private static int insideCount(AreaState st) {
        return st.ownedViews.size() + st.auxiliaryViews.size();
    }

    /** Ridimensiona il boundary sulla griglia degli use case interni (mantiene l'origine fissa per non spostare i figli). */
    private void fitBoundaryToGrid(AreaState st) {
        int inside = Math.max(1, insideCount(st));
        int cols = Math.min(inside, UC_COLS);
        int rows = (inside + UC_COLS - 1) / UC_COLS;
        st.boundary.setBounds(BOUNDARY_X, BOUNDARY_Y, boundaryWidth(cols), boundaryHeight(rows));
    }

    /** Tutte le viste di use case che devono stare dentro il rettangolo blu (proprie e ausiliarie), nell'ordine di inserimento. */
    private static List<IUseCaseUIModel> insideViews(AreaState st) {
        List<IUseCaseUIModel> all = new ArrayList<>(st.ownedViews);
        for (IUseCaseUIModel v : st.auxiliaryViews) {
            if (!all.contains(v)) {
                all.add(v);
            }
        }
        return all;
    }

    /**
     * v7.0 - Inserisce la vista nella forma del System Boundary UNICO (containment di UI). Uno use case chiamato da un altro package
     * (include/extend) e' uno use case del SISTEMA: sta dentro il rettangolo blu come tutti gli altri, fuori restano solo gli attori.
     * Una vista riusata da una generazione precedente passa dal vecchio boundary per-area (se c'e') a quello unico.
     */
    private void placeInsideBoundary(AreaState st, IUseCaseUIModel view, String ucId, boolean fresh) {
        if (st.legacyBoundary != null) {
            try {
                invokePublic(st.legacyBoundary, "removeChild", view);
            } catch (RuntimeException ignored) { /* il vecchio boundary viene comunque rimosso a fine sessione */ }
        }
        boolean accepted;
        try {
            accepted = st.boundary.addChild((IShapeUIModel) view);
        } catch (RuntimeException e) {
            accepted = false;
        }
        if (!accepted && fresh && !containmentWarned) {
            containmentWarned = true;
            logSink.accept("[" + ucId + "] la forma non e' stata accettata come figlia del System Boundary di '"
                    + st.area.label() + "' (le altre vengono inserite con lo stesso metodo).");
        }
    }

    // ------------------------------------------------------------------
    // Attori: MODEL globale (package "Actors"), VIEW per diagramma
    // ------------------------------------------------------------------

    /**
     * v7.1 - Gli attori da associare davvero allo use case: se fra gli attori dello use case c'e' un ANTENATO di un altro (es. "Operator"
     * e "Hotel Operator"), l'associazione del figlio e' ridondante (UML: il figlio eredita le associazioni del padre) e si omette; le
     * associazioni specifiche del figlio (use case in cui compare solo lui) restano.
     */
    private List<Actor> associationActors(FunctionalArea area, CosmicJsonModel model, List<String> actorIds) {
        List<Actor> all = new ArrayList<>();
        for (String id : actorIds) {
            Actor a = model.findActor(id);
            if (a != null && !all.contains(a)) {
                all.add(a);
            }
        }
        List<Actor> out = new ArrayList<>();
        for (Actor a : all) {
            boolean redundant = false;
            for (Actor b : all) {
                if (b != a && area.isAncestor(b, a)) {
                    redundant = true;
                    break;
                }
            }
            if (!redundant) {
                out.add(a);
            }
        }
        return out;
    }

    /** Chiave di confronto di un attore (stessa chiave del catalogo: "Hotel operator" == "Hotel Operator" == "hotel operators"). */
    private static String actorKeyOf(Actor actor) {
        return CosmicJsonModel.actorNameKey(actor.name);
    }

    private void drawActorAssociation(AreaState st, CosmicJsonModel model, String actorId,
                                      IUseCase ucModel, IUseCaseUIModel ucView) {
        Actor actorDto = model.findActor(actorId);
        if (actorDto == null) {
            return;
        }
        IActor actorModel = actorModelFor(actorDto);
        IActorUIModel actorView = actorViewOf(st, actorDto);
        st.actorUcViews.computeIfAbsent(actorKeyOf(actorDto), k -> new ArrayList<>()).add(ucView);   // serve al layout (altezza dell'attore)

        IModelElement existingAssociation = index().associationElement(actorModel, ucModel);
        if (existingAssociation != null) {                      // v6.0: l'associazione esiste gia' nel DB (rilancio)
            reusedAssociations++;
            if (!(st.reusedDiagram && existingView(st, existingAssociation, Object.class) != null)) {
                connect(st, existingAssociation, actorView, ucView, false);   // v7.1: ma su QUESTO diagramma la freccia potrebbe mancare
            }
            return;
        }
        IAssociation associationModel = IModelElementFactory.instance().createAssociation();
        associationModel.setFrom(actorModel);
        associationModel.setTo(ucModel);
        connect(st, associationModel, actorView, ucView, false);
    }

    /**
     * v7.1 - La VIEW dell'attore su questo diagramma (la crea, a sinistra del boundary, se manca). La prima in assoluto e' la master view;
     * ogni altra e' ausiliaria. L'attore sta FUORI dal boundary: non si aggiunge mai come figlio.
     */
    private IActorUIModel actorViewOf(AreaState st, Actor actorDto) {
        String key = actorKeyOf(actorDto);
        IActor actorModel = actorModelFor(actorDto);
        actorDto.vpElementId = actorModel.getId();     // tutte le aree che lo usano puntano allo stesso id
        IActorUIModel actorView = st.actorViews.get(key);
        if (actorView == null) {
            actorView = st.reusedDiagram ? existingView(st, actorModel, IActorUIModel.class) : null;   // v6.0: forma gia' sul diagramma riusato
            if (actorView == null) {
                actorView = (IActorUIModel) diagramManager.createDiagramElement(st.diagram, actorModel);
                actorView.setBounds(ACTOR_X, BOUNDARY_Y + BOUNDARY_TITLE + st.actorViews.size() * ACTOR_Y_STEP, ACTOR_W, ACTOR_H);
            }
            refreshCaption(actorView);                      // rende visibile il nome sotto l'omino
            st.actorViews.put(key, actorView);              // fuori dal boundary: NON si aggiunge come figlio
            if (!mastersOfActors.add(key)) {
                actorAuxiliaryViews++;
            }
        }
        return actorView;
    }

    /**
     * v7.1 - Gerarchia degli attori sul diagramma di {@code st}: la FAMIGLIA di {@code seed} (lui, i suoi antenati e tutte le loro
     * specializzazioni) compare con una vista ciascuno e ogni coppia figlio -> padre e' collegata da una {@code IGeneralization}.
     * Nessun nome e' cablato: la gerarchia viene dal catalogo degli attori del documento (parser) ed e' salvata nell'area.
     */
    private void drawActorFamily(AreaState st, FunctionalArea area, Actor seed) {
        java.util.LinkedHashSet<Actor> family = new java.util.LinkedHashSet<>();
        family.add(seed);
        family.addAll(area.ancestorsOf(seed));
        Deque<Actor> todo = new ArrayDeque<>(family);
        while (!todo.isEmpty()) {
            Actor current = todo.poll();
            for (Actor child : area.childrenOf(current)) {
                if (family.add(child)) {
                    todo.add(child);
                }
            }
        }
        if (family.size() <= 1) {
            return;                                         // nessuna gerarchia: niente da disegnare
        }
        for (Actor member : family) {
            actorViewOf(st, member);
        }
        for (Actor child : family) {
            for (Actor parent : area.parentsOf(child)) {
                if (family.contains(parent)) {
                    drawActorGeneralization(st, child, parent);
                }
            }
        }
    }

    private void drawActorGeneralization(AreaState st, Actor childDto, Actor parentDto) {
        IActor childModel = actorModelFor(childDto);
        IActor parentModel = actorModelFor(parentDto);
        if (Objects.equals(childModel.getId(), parentModel.getId())) {
            return;                                         // stesso IActor (nomi equivalenti): nessuna generalizzazione di un attore su se' stesso
        }
        String dedupe = st.diagram.getId() + "|" + childModel.getId() + "|" + parentModel.getId();
        if (!drawnGeneralizations.add(dedupe)) {
            return;
        }
        IActorUIModel childView = actorViewOf(st, childDto);
        IActorUIModel parentView = actorViewOf(st, parentDto);
        st.actorEdges.add(new String[]{actorKeyOf(childDto), actorKeyOf(parentDto)});
        generalize(st, parentModel, childModel, parentView, childView, "attore " + childDto.name + " -> " + parentDto.name, true);
    }

    private IActor actorModelFor(Actor actorDto) {
        String key = actorKeyOf(actorDto);
        scanExistingActors();
        IActor actorModel = actorElements.get(key);
        String wanted = actorDto.name == null ? "Actor" : actorDto.name.trim();
        if (actorModel != null) {
            // v7.1 - stesso attore (stessa chiave) con grafia diversa ("Hotel operator" di una generazione precedente): nome normalizzato
            String current = actorModel.getName() == null ? "" : actorModel.getName().trim();
            if (!wanted.isEmpty() && !current.equals(wanted) && !normalizedActors.contains(actorModel.getId())) {
                normalizedActors.add(actorModel.getId());
                try {
                    actorModel.setName(wanted);
                } catch (RuntimeException e) {
                    logSink.accept("Attore '" + current + "': rinomina in '" + wanted + "' non riuscita (" + e + ").");
                }
            }
            return actorModel;
        }
        actorModel = IModelElementFactory.instance().createActor();
        actorModel.setName(wanted);
        actorModel.setDescription(actorDto.description == null ? "" : actorDto.description);
        ensureActorsPackage().addChild(actorModel);
        actorElements.put(key, actorModel);
        actorsCreated++;
        return actorModel;
    }

    /**
     * Una volta per sessione: censisce gli {@code IActor} gia' presenti nel database VP (generazioni precedenti,
     * attori disegnati a mano) per nome, preferendo quelli gia' nel package "Actors".
     */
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
            boolean inActorsPackage = actors != null && actor.getParent() != null
                    && actors.getId().equals(actor.getParent().getId());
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

    /** Un package "Actors" gia' presente alla radice del progetto (generazione precedente), altrimenti null. */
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
            actorsPackage = IModelElementFactory.instance().createPackage();   // senza genitore: alla radice del progetto
            actorsPackage.setName(ACTORS_PACKAGE_NAME);
        }
        return actorsPackage;
    }

    // ------------------------------------------------------------------
    // Relazioni <<include>> / <<extend>>
    // ------------------------------------------------------------------

    private void flushPendingRelations(boolean finalPass) {
        Iterator<PendingRelation> it = pending.iterator();
        while (it.hasNext()) {
            PendingRelation rel = it.next();
            IUseCase fromModel = useCaseElements.get(rel.fromUcId);
            IUseCase toModel = useCaseElements.get(rel.toUcId);
            String kind = rel.label();

            if (fromModel == null || toModel == null) {
                if (finalPass) {
                    logSink.accept(kind + " NON DISEGNATO: " + rel.fromUcId + " -> " + rel.toUcId
                            + " (use case di destinazione assente dal modello).");
                    it.remove();
                }
                continue; // l'altro estremo potrebbe comparire piu' avanti nel documento
            }
            it.remove();

            String key = rel.kind.name().toLowerCase(Locale.ROOT) + "|" + rel.fromUcId + "|" + rel.toUcId;
            if (!drawnRelations.add(key)) {
                continue;                                         // gia' nel model: mai un secondo IInclude/IExtend
            }
            if (rel.kind == RelationKind.EXTEND) {
                // v7.1 - l'extension point ha SEMPRE il nome reale dello use case estendente (mai un segnaposto): serve anche a
                // dimensionare l'ovale del base (anche al rilancio).
                registerExtensionPointName(toModel, extensionPointNameOf(fromModel, rel.fromUcId));
            }
            // La relazione si disegna sul diagramma dell'area del use case di PARTENZA.
            AreaState st = areas.get(useCaseHomeArea.get(rel.fromUcId));
            if (st == null) {
                logSink.accept(kind + " NON DISEGNATO: " + rel.fromUcId + " -> " + rel.toUcId + " (nessun diagramma per l'use case di partenza).");
                continue;
            }

            if (rel.kind == RelationKind.GENERALIZATION) {
                drawGeneralization(st, rel, fromModel, toModel);
                continue;
            }

            // v6.1 - include: from = base, to = incluso. Extend: from = BASE (esteso), to = ESTENSIONE (il PendingRelation ha
            // fromUcId = estensione, toUcId = base: si inverte qui, in un solo punto).
            boolean include = rel.kind == RelationKind.INCLUDE;
            boolean present = include ? index().hasRelation(true, fromModel, toModel)
                                      : index().hasRelation(false, toModel, fromModel);
            if (!present && !include && index().hasRelation(false, fromModel, toModel)) {
                // Su VP c'e' gia' un extend fra i due use case ma nell'orientamento opposto: tipico dei progetti generati da
                // v5.x/v6.0 (freccia invertita). Non si tocca (potrebbe essere una relazione disegnata a mano) e non si duplica.
                reusedRelations++;
                extendRecords.add(new ExtendRecord(toModel, fromModel, index().relationElement("extend", fromModel, toModel)));
                adoptExistingViews(st, rel);
                logSink.accept("<<extend>> " + rel.fromUcId + " -> " + rel.toUcId + ": su VP esiste gia' con la direzione opposta "
                        + "(tipico di v5.x/v6.0). Non lo modifico: per correggerlo elimina l'extend dal modello VP e rilancia l'analisi.");
                continue;
            }
            if (present) {
                reusedRelations++;                                // v6.0: gia' su VP da una generazione precedente
                IModelElement existingRelation = include ? index().relationElement("include", fromModel, toModel)
                                                         : index().relationElement("extend", toModel, fromModel);
                if (!include) {
                    extendRecords.add(new ExtendRecord(toModel, fromModel, existingRelation));   // gli extension point si riconciliano a fine sessione
                }
                if (existingRelation != null && !(st.reusedDiagram && existingView(st, existingRelation, Object.class) != null)) {
                    drawExisting(st, rel, existingRelation, include);     // v7.1: su QUESTO diagramma la freccia manca: si ridisegna (entrambi gli estremi)
                } else {
                    adoptExistingViews(st, rel);                  // v7.0: una vista ausiliaria v6 (fuori dal boundary) passa dentro il rettangolo blu
                }
                continue;
            }
            if (include) {
                drawInclude(st, rel, fromModel, toModel);
            } else {
                drawExtend(st, rel, fromModel, toModel);
            }
        }
    }

    /**
     * v7.1 - Disegna su {@code st} una relazione GIA' presente nel model di VP (rilancio su un diagramma che non la mostra). Entrambi gli
     * estremi hanno una forma (master o ausiliaria, dentro il rettangolo blu) prima che la freccia venga creata.
     */
    private void drawExisting(AreaState st, PendingRelation rel, IModelElement relationModel, boolean include) {
        IUseCaseUIModel fromView = viewOf(st, rel.fromUcId);
        IUseCaseUIModel toView = viewOf(st, rel.toUcId);
        if (fromView == null || toView == null) {
            logSink.accept(rel.label() + " " + rel.fromUcId + " -> " + rel.toUcId + " NON ridisegnato: manca la forma di un estremo.");
            return;
        }
        // include: from = base = rel.from; extend: from = base = rel.to (l'estensione e' rel.from)
        connect(st, relationModel, include ? fromView : toView, include ? toView : fromView, true);
    }

    /**
     * v7.1 - Crea il connettore di un elemento relazione del model fra due viste GIA' presenti sul diagramma. Non lascia mai un connettore con
     * un estremo mancante: gli estremi sono controllati prima e, se manca uno dei due, la freccia non si crea e il problema e' nel log.
     */
    private IDiagramElement connect(AreaState st, IModelElement relationModel, IDiagramElement fromView, IDiagramElement toView,
                                    boolean captioned) {
        if (fromView == null || toView == null) {
            logSink.accept("Connettore NON creato su '" + st.area.label() + "': manca la forma di un estremo.");
            return null;
        }
        Object connector;
        try {
            connector = diagramManager.createConnector(st.diagram, relationModel, fromView, toView, null);
        } catch (RuntimeException e) {
            logSink.accept("Connettore NON creato su '" + st.area.label() + "' (" + e + ").");
            return null;
        }
        if (!(connector instanceof IDiagramElement)) {
            return null;
        }
        IDiagramElement element = (IDiagramElement) connector;
        st.relationConnectors.add(element);
        ConnectorLink link = new ConnectorLink(element, fromView, toView);
        st.allLinks.add(link);
        if (captioned) {
            st.connectorLinks.add(link);
            refreshCaption(element);
        }
        return element;
    }

    /** Una relazione gia' presente su VP non si ridisegna, ma le viste dei suoi estremi gia' sul diagramma si portano dentro il boundary. */
    private void adoptExistingViews(AreaState st, PendingRelation rel) {
        if (st == null || !st.reusedDiagram) {
            return;
        }
        viewOf(st, rel.fromUcId, false);
        viewOf(st, rel.toUcId, false);
    }

    /**
     * La VIEW di {@code ucId} sul diagramma di {@code st}: la master view se lo use case e' dell'area; altrimenti una
     * VISTA AUSILIARIA creata sull'{@code IUseCase} ESISTENTE. v7.0: anche la vista ausiliaria sta DENTRO il rettangolo blu (e' uno
     * use case del sistema, chiamato da un altro package); fuori restano solo gli attori. Qui NON si chiama mai {@code createUseCase()}.
     */
    private IUseCaseUIModel viewOf(AreaState st, String ucId) {
        return viewOf(st, ucId, true);
    }

    /**
     * @param createIfMissing false = solo ADOZIONE: se il diagramma (riusato) mostra gia' una vista dello use case la si sposta dentro il
     *                        rettangolo blu, altrimenti non se ne crea una (usato per le relazioni gia' presenti su VP)
     */
    private IUseCaseUIModel viewOf(AreaState st, String ucId, boolean createIfMissing) {
        IUseCaseUIModel view = st.useCaseViews.get(ucId);
        if (view != null) {
            return view;
        }
        IUseCase existingModel = useCaseElements.get(ucId);      // l'elemento model gia' presente nel DB
        if (existingModel == null) {
            return null;
        }
        if (st.reusedDiagram) {
            // v6.4 - rilancio di "Analizza": la vista ausiliaria creata dalla generazione precedente c'e' gia' sul diagramma. Si riusa
            // (prima si creava un secondo ovale per ogni use case cross-area ad ogni rilancio).
            IUseCaseUIModel found = existingView(st, existingModel, IUseCaseUIModel.class);
            if (found != null) {
                st.useCaseViews.put(ucId, found);
                if (!st.ownedViews.contains(found) && !st.auxiliaryViews.contains(found)) {
                    st.auxiliaryViews.add(found);
                }
                placeInsideBoundary(st, found, ucId, false);     // v7.0: da "fuori a destra" (v6.x) a dentro il rettangolo blu
                fitBoundaryToGrid(st);
                reusedAuxiliaryViews++;
                return found;
            }
        }
        if (!createIfMissing) {
            return null;
        }
        view = (IUseCaseUIModel) diagramManager.createDiagramElement(st.diagram, existingModel);
        int index = insideCount(st);
        placeInsideBoundary(st, view, ucId, true);
        view.setBounds(ownedX(index % UC_COLS), ownedY(index / UC_COLS), UC_W, UC_H);
        st.useCaseViews.put(ucId, view);
        st.auxiliaryViews.add(view);
        fitBoundaryToGrid(st);
        auxiliaryViews++;
        logSink.accept("[" + ucId + "] chiamato dal diagramma '" + st.area.label() + "': vista dello stesso use case DENTRO il rettangolo "
                + "blu (use case dell'area " + useCaseHomeArea.get(ucId) + ", nessun duplicato nel modello).");
        return view;
    }

    private void drawInclude(AreaState st, PendingRelation rel, IUseCase baseModel, IUseCase includedModel) {
        IUseCaseUIModel baseView = viewOf(st, rel.fromUcId);
        IUseCaseUIModel includedView = viewOf(st, rel.toUcId);       // master view o vista ausiliaria
        if (baseView == null || includedView == null) {
            logSink.accept("<<include>> " + rel.fromUcId + " -> " + rel.toUcId + " NON disegnato: manca la forma di un estremo.");
            return;
        }
        // Nel modello COSMIC/UML la freccia <<include>> parte dal base use case verso lo use case incluso.
        IInclude includeModel = IModelElementFactory.instance().createInclude();
        includeModel.setFrom(baseModel);
        includeModel.setTo(includedModel);
        IDiagramElement connector = connect(st, includeModel, baseView, includedView, true);
        if (connector != null && !(connector instanceof IIncludeUIModel)) {
            logSink.accept("<<include>> " + rel.fromUcId + " -> " + rel.toUcId + ": il connettore creato non e' un IIncludeUIModel.");
        }
    }

    /**
     * v7.1 - {@code <<extend>>}: la freccia si crea SOLO se entrambi gli estremi (estensione e base) hanno una forma sul diagramma, DENTRO
     * il rettangolo blu (quella del base e' una vista ausiliaria se il base e' di un'altra area): niente frecce penzolanti. L'extension
     * point e' creato PRIMA del connettore, con il nome reale dello use case estendente e agganciato sia al base sia all'{@code IExtend}:
     * senza, VP ne inventa uno con il nome segnaposto "ExtensionPoint".
     */
    private void drawExtend(AreaState st, PendingRelation rel, IUseCase extensionModel, IUseCase baseModel) {
        IUseCaseUIModel extensionView = viewOf(st, rel.fromUcId);
        IUseCaseUIModel baseView = viewOf(st, rel.toUcId);            // master view o vista ausiliaria
        if (extensionView == null || baseView == null) {
            logSink.accept("<<extend>> " + rel.fromUcId + " -> " + rel.toUcId + " NON disegnato: manca la forma di "
                    + (extensionView == null ? rel.fromUcId : rel.toUcId) + " sul diagramma '" + st.area.label() + "'.");
            return;
        }
        // v6.1 - DIREZIONE VERIFICATA SU VP REALE: in IExtend "from" e' lo use case ESTESO (base) e "to" l'ESTENSIONE. La punta
        // della freccia e il compartimento "extension points" cadono su "from": con setFrom(estensione) (v5.x/v6.0) la punta
        // finiva sull'estensione. Qui "from" e' quindi il base, come quando si disegna a mano: primo clic sul base.
        IExtend extendModel = IModelElementFactory.instance().createExtend();
        extendModel.setFrom(baseModel);
        extendModel.setTo(extensionModel);
        String pointName = extensionPointNameOf(extensionModel, rel.fromUcId);
        IExtensionPoint point = extensionPointOn(baseModel, pointName, documentLabelOf(rel, pointName));
        extendModel.setExtensionPoint(point);
        IDiagramElement connector = connect(st, extendModel, baseView, extensionView, true);
        extendRecords.add(new ExtendRecord(baseModel, extensionModel, extendModel));
        if (connector == null) {
            logSink.accept("<<extend>> " + rel.fromUcId + " -> " + rel.toUcId + ": connettore non creato da VP.");
        }
        // v7.3 - VP puo' aver creato da solo un extension point "ExtensionPoint" alla nascita dell'IExtend/del connettore: si verifica che
        // l'extend punti ancora a quello col nome reale e si eliminano SUBITO i segnaposto dei due use case (la passata finale su tutto il
        // modello resta in reconcileExtensionPoints).
        IExtensionPoint attached = extensionPointOf(extendModel);
        if (attached == null || !Objects.equals(attached.getId(), point.getId())) {
            try {
                extendModel.setExtensionPoint(point);
            } catch (RuntimeException e) {
                logSink.accept("<<extend>> " + rel.fromUcId + " -> " + rel.toUcId + ": extension point non riagganciato (" + e + ").");
            }
        }
        purgePlaceholderExtensionPoints(Arrays.asList(baseModel, extensionModel));
    }

    /**
     * v7.1 - Generalizzazione UML di use case: la freccia con triangolo vuoto va dal FIGLIO (concreto) al PADRE (astratto o no). Si
     * crea con {@code IModelElementFactory.createGeneralization()} DIRETTAMENTE (niente reflection fragile) tramite {@link #generalize}.
     */
    private void drawGeneralization(AreaState st, PendingRelation rel, IUseCase parentModel, IUseCase childModel) {
        IUseCaseUIModel parentView = viewOf(st, rel.fromUcId);
        IUseCaseUIModel childView = viewOf(st, rel.toUcId);
        if (parentView == null || childView == null) {
            logSink.accept("Generalizzazione " + rel.fromUcId + " -> " + rel.toUcId + " NON disegnata: manca la forma di un estremo.");
            return;
        }
        generalize(st, parentModel, childModel, parentView, childView, rel.fromUcId + " -> " + rel.toUcId, false);
    }

    /**
     * v7.1 - L'UNICO punto in cui si disegna una {@code IGeneralization} (use case e attori): riusa quella gia' presente nel model fra i due
     * elementi (in qualunque orientamento: mai due generalizzazioni uguali), altrimenti ne crea una. L'orientamento del model segue
     * {@link #GENERALIZATION_FROM_IS_PARENT}; il connettore va sempre da {@code from} a {@code to} del model, quindi il triangolo cade
     * sul padre. Se sul diagramma la freccia c'e' gia' (rilancio) non se ne crea una seconda.
     */
    private void generalize(AreaState st, IModelElement parentModel, IModelElement childModel,
                            IDiagramElement parentView, IDiagramElement childView, String label, boolean actors) {
        String pairKey = parentModel.getId().compareTo(childModel.getId()) <= 0
                ? parentModel.getId() + "|" + childModel.getId() : childModel.getId() + "|" + parentModel.getId();
        IModelElement generalization = createdGeneralizations.get(pairKey);          // gia' creata in questa sessione (altro diagramma)
        if (generalization == null) {
            generalization = index().generalizationBetween(parentModel, childModel); // gia' su VP (rilancio)
        }
        boolean fromIsParent = GENERALIZATION_FROM_IS_PARENT;
        if (generalization == null) {
            IGeneralization created = IModelElementFactory.instance().createGeneralization();
            created.setFrom(fromIsParent ? parentModel : childModel);
            created.setTo(fromIsParent ? childModel : parentModel);
            generalization = created;
            createdGeneralizations.put(pairKey, created);
        } else {
            reusedRelations++;
            String existingFrom = VpModelLookup.idOf(VpModelLookup.endOf(generalization, "getFrom"));
            fromIsParent = existingFrom != null ? existingFrom.equals(parentModel.getId()) : GENERALIZATION_FROM_IS_PARENT;
            if (st.reusedDiagram && existingView(st, generalization, Object.class) != null) {
                return;                                           // la freccia e' gia' su questo diagramma
            }
        }
        IDiagramElement connector = connect(st, generalization,
                fromIsParent ? parentView : childView, fromIsParent ? childView : parentView, false);
        if (connector == null) {
            logSink.accept("Generalizzazione " + label + " non disegnata.");
        } else if (actors) {
            actorGeneralizationsDrawn++;
        } else {
            generalizationsDrawn++;
        }
    }

    /** Il nome dell'extension point di un {@code <<extend>>}: il nome REALE dello use case estendente, mai un segnaposto. */
    private static String extensionPointNameOf(IUseCase extension, String fallbackId) {
        String n = extension == null ? null : extension.getName();
        if (n == null || n.isBlank() || PLACEHOLDER_EP.matcher(n).matches()) {
            return "Extension " + fallbackId;
        }
        return n.trim();
    }

    /** L'etichetta scritta nel documento ("Step No. 6 - ..."), da conservare nella descrizione dell'extension point se aggiunge informazione. */
    private static String documentLabelOf(PendingRelation rel, String pointName) {
        String raw = rel.extensionPoint == null ? "" : rel.extensionPoint.trim();
        if (raw.isEmpty() || PLACEHOLDER_EP.matcher(raw).matches() || extensionPointLabel(raw).equalsIgnoreCase(pointName)) {
            return null;
        }
        return raw;
    }

    /**
     * v6.4 - L'{@code IExtensionPoint} di nome {@code name} dello use case {@code base}: quello gia' registrato in questa
     * sessione, oppure uno gia' presente sul base (lettura via reflection: {@code toExtensionPointArray} /
     * {@code extensionPointIterator}), altrimenti uno nuovo agganciato al base con {@code addExtensionPoint} (reflection, perche'
     * non c'e' in tutte le edizioni/stub) e, in mancanza, {@code addChild}. Mai due extension point omonimi sullo stesso base.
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
        created.setName(clean);                                  // il nome PRIMA dell'aggancio: VP non deve mai vedere "ExtensionPoint"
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

    private static final java.util.regex.Pattern STEP_PREFIX = java.util.regex.Pattern.compile(
            "(?i)^step\\s*(?:no\\.?|n\\.?|nr\\.?|number|#)?\\s*\\d+[a-z]?(?:\\.\\w+)*\\s*[-\u2013\u2014:.]\\s*");

    /**
     * v7.0 - Come si legge l'extension point dentro l'ovale: "Step No. 6 - View room details" -> "View room details". Il numero del
     * passo resta nella descrizione dello use case; nel compartimento (spazio ridotto, ovale) allungava ogni riga e faceva traboccare il testo.
     */
    static String extensionPointLabel(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        String stripped = STEP_PREFIX.matcher(trimmed).replaceFirst("").trim();
        return stripped.isEmpty() ? trimmed : stripped;
    }

    /** Ricorda il nome (pulito) dell'extension point per dimensionare l'ovale dello use case base. */
    private void registerExtensionPointName(IUseCase base, String rawName) {
        String label = extensionPointLabel(rawName);
        if (!label.isEmpty()) {
            extensionPointNamesOf.computeIfAbsent(base.getId(), k -> new java.util.LinkedHashSet<>()).add(label);
        }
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
     * Gli extension point attualmente agganciati allo use case (lista vuota se l'API non risponde).
     *
     * <p>v7.3 - CAUSA REALE del segnaposto "ExtensionPoint" rimasto negli ovali: nell'Open API di VP 17.3 ({@code openapi.jar}) l'interfaccia
     * {@code IUseCase} NON espone {@code toExtensionPointArray}/{@code extensionPointIterator}/{@code addExtensionPoint}; gli extension point
     * sono semplici FIGLI del model dello use case. La lettura via reflection restituiva quindi sempre una lista vuota: la riconciliazione
     * finale non trovava nulla da cancellare e {@link #findExtensionPoint} non riconosceva gli extension point gia' presenti. La sorgente
     * primaria e' ora {@code toChildArray(MODEL_TYPE_EXTENSION_POINT)} (API pubblica e stabile di {@code IModelElement}); la reflection resta
     * solo come ripiego per edizioni diverse.</p>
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
        } catch (RuntimeException ignored) { /* edizione senza filtro per tipo: si prova sotto */ }
        if (candidates.isEmpty()) {
            try {
                IModelElement[] all = base.toChildArray();
                if (all != null) {
                    candidates.addAll(Arrays.asList(all));
                }
            } catch (RuntimeException ignored) { /* nessun figlio leggibile */ }
        }
        Object array = invokeValue(base, "toExtensionPointArray");           // ripiego: edizioni che lo espongono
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

    /** Un extension point omonimo gia' sul base (null se non c'e' o l'API non risponde). Il confronto ignora il prefisso "Step No. N -". */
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

    /**
     * v7.1 - Riconciliazione finale degli extension point (idempotente). Per OGNI {@code <<extend>>} noto (disegnato ora o gia' su VP):
     * l'{@code IExtend} punta a un extension point del BASE che ha il nome reale dello use case estendente (si crea, si rinomina quello
     * di una generazione precedente se serve solo a lui, o si riusa). Poi si eliminano dai base gli extension point col nome segnaposto
     * "ExtensionPoint" (quelli che VP inventa quando l'extend non ne ha uno): non restano nel modello ne' dentro l'ovale.
     */
    private void reconcileExtensionPoints() {
        if (!extendRecords.isEmpty()) {
            reconcileKnownExtends();
        }
        // v7.3 - passata finale su TUTTI gli IUseCase del modello (non solo i base dei record di questa sessione): i segnaposto possono stare
        // anche sullo use case ESTENDENTE (screenshot F-SOG-04: "Calculate total bill" con la riga "ExtensionPoint") o essere rimasti da una
        // generazione precedente.
        purgePlaceholderExtensionPoints(null);
    }

    /** v7.1 - Riconciliazione degli {@code <<extend>>} noti: ogni {@code IExtend} punta all'extension point col nome reale dell'estensione. */
    private void reconcileKnownExtends() {
        for (ExtendRecord record : extendRecords) {
            String wanted = extensionPointNameOf(record.extension, record.extension == null ? "?" : String.valueOf(record.extension.getId()));
            registerExtensionPointName(record.base, wanted);
            if (!(record.extendModel instanceof IExtend)) {
                extensionPointOn(record.base, wanted, null);       // niente IExtend da riparare: almeno l'extension point col nome giusto c'e'
                continue;
            }
            IExtend extend = (IExtend) record.extendModel;
            IExtensionPoint current = extensionPointOf(extend);
            IExtensionPoint target;
            if (current != null && !isPlaceholderPoint(current) && extensionPointLabel(current.getName()).equalsIgnoreCase(wanted)) {
                target = current;
                extensionPoints.putIfAbsent(record.base.getId() + "\u0000" + wanted.toLowerCase(), current);
            } else if (current != null && !isPlaceholderPoint(current) && usersOf(current) == 1
                    && findExtensionPoint(record.base, wanted) == null) {
                renameIfLegacy(current, wanted);                  // di una generazione precedente ("Step No. 6 - ..."), serve solo a questo extend
                extensionPoints.put(record.base.getId() + "\u0000" + wanted.toLowerCase(), current);
                target = current;
            } else {
                target = extensionPointOn(record.base, wanted, null);
            }
            if (current == null || !Objects.equals(current.getId(), target.getId())) {
                try {
                    extend.setExtensionPoint(target);
                } catch (RuntimeException e) {
                    logSink.accept("<<extend>> " + record.extension.getName() + " -> " + record.base.getName()
                            + ": extension point non agganciato (" + e + ").");
                }
            }
        }
    }

    /** "Step No. 6 - ..." / "Step 6: ...": nome di extension point delle generazioni v5.x-v6.x (numero di passo, non il nome dell'estensione). */
    private static boolean isLegacyStepPoint(IExtensionPoint point) {
        String n = point == null ? null : point.getName();
        return n != null && STEP_PREFIX.matcher(n.trim()).find();
    }

    /**
     * v7.3 - Elimina dal MODELLO gli extension point che non rappresentano un'estensione reale: il segnaposto {@code "ExtensionPoint"} (o con
     * nome vuoto) che VP crea da solo quando un {@code IExtend} nasce/si collega senza extension point, e i vecchi {@code "Step No. N - ..."}
     * non piu' referenziati da alcun {@code IExtend}. Prima di cancellare un segnaposto ancora referenziato, l'{@code IExtend} viene
     * riagganciato all'extension point col nome REALE dello use case estendente (creato se manca), cosi' nessuna relazione resta senza punto.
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
        // tutti gli IExtend: quelli di questa sessione + quelli gia' nel progetto (anche disegnati a mano)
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
        // (1) un IExtend che punta a un segnaposto: riagganciato all'extension point col nome reale dell'estensione, sul suo use case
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
                registerExtensionPointName(ends[0], wanted);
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
        // (2) cancellazione: segnaposto non referenziati (dopo il riaggancio nessuno lo e' piu') e "Step No. ..." orfani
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
                    forgetExtensionPoint(point);
                } catch (RuntimeException e) {
                    logSink.accept("Extension point '" + point.getName() + "' di '" + uc.getName() + "' non eliminabile (" + e + "): eliminalo a mano.");
                }
            }
        }
    }

    /** Toglie dalla cache della sessione un extension point appena cancellato (mai riusare un elemento eliminato). */
    private void forgetExtensionPoint(IExtensionPoint point) {
        extensionPoints.values().removeIf(p -> p == point || (p.getId() != null && p.getId().equals(point.getId())));
    }

    /**
     * v7.3 - {base, estensione} di un {@code IExtend}. Il base e' lo use case che possiede l'extension point corrente (se c'e'); altrimenti
     * {@code from} (convenzione verificata su VP reale, vedi {@link #drawExtend}). Null se gli estremi non sono use case.
     */
    private static IUseCase[] extendEnds(IExtend extend, IExtensionPoint current) {
        Object from = VpModelLookup.endOf(extend, "getFrom");
        Object to = VpModelLookup.endOf(extend, "getTo");
        if (!(from instanceof IUseCase) || !(to instanceof IUseCase)) {
            return null;
        }
        IUseCase base = (IUseCase) from;
        IUseCase extension = (IUseCase) to;
        IModelElement owner = current == null ? null : current.getParent();
        if (owner != null && Objects.equals(owner.getId(), extension.getId())) {     // extend v5.x/v6.0 con la direzione invertita
            base = (IUseCase) to;
            extension = (IUseCase) from;
        }
        return new IUseCase[]{base, extension};
    }

    /** L'extension point attualmente collegato all'{@code IExtend} (per reflection: la lettura non e' in tutte le edizioni); null se non c'e'. */
    private static IExtensionPoint extensionPointOf(IExtend extend) {
        try {
            Object p = invokeValue(extend, "getExtensionPoint");
            return p instanceof IExtensionPoint ? (IExtensionPoint) p : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Quanti degli {@code <<extend>>} noti usano questo extension point. */
    private int usersOf(IExtensionPoint point) {
        int n = 0;
        for (ExtendRecord record : extendRecords) {
            if (record.extendModel instanceof IExtend) {
                IExtensionPoint p = extensionPointOf((IExtend) record.extendModel);
                if (p != null && Objects.equals(p.getId(), point.getId())) {
                    n++;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------
    // Auto-layout, Z-order e caption di fine generazione
    // ------------------------------------------------------------------

    /**
     * Apre il diagramma, ingrandisce gli ovali con extension point, esegue il layout scelto ({@link LayoutStyle#STRUCTURED} del plugin,
     * oppure quello di VP), poi SEMPRE la normalizzazione ({@link #postLayoutNormalize}): coordinate nel quadrante positivo, boundary
     * ricalcolato attorno agli use case, attori a sinistra, contenimento e Z-order ripristinati, controllo di integrita' dei connettori.
     * Infine sposta le etichette dei connettori fuori dagli ovali e rigenera le caption di attori e relazioni.
     *
     * @return nome del meccanismo di layout eseguito, oppure null se nessun layout automatico e' stato eseguito
     */
    private String layoutAndPolishDiagram(AreaState st) {
        try {
            diagramManager.openDiagram(st.diagram);
        } catch (RuntimeException ignored) { }

        // v7.0 - prima del layout: ogni ovale e' abbastanza grande per il proprio testo (nome + extension point), cosi' il layout
        // distanzia gia' le forme con le dimensioni definitive.
        enlargeForExtensionPoints(st);

        String mode = null;
        boolean actorsMayBeAnywhere = false;                  // true se il layout NON garantisce gli attori a sinistra del boundary
        switch (layoutStyle) {
            case STRUCTURED:
                layoutStructured(st);
                mode = "layout strutturato";
                break;
            case NONE:
                regridInside(st);                             // la griglia iniziale tiene conto delle nuove dimensioni
                actorsMayBeAnywhere = true;
                break;
            default:
                mode = runVpLayoutOn(diagramManager, st.diagram, layoutStyle, st.area.label(), logSink);
                if (mode == null) {
                    regridInside(st);
                }
                actorsMayBeAnywhere = true;
                break;
        }

        // v7.1 - SEMPRE dopo il layout (qualunque esso sia): niente piu' diagrammi tagliati ne' forme fuori dal boundary.
        try {
            postLayoutNormalize(st, actorsMayBeAnywhere);
        } catch (RuntimeException e) {
            logSink.accept("Diagramma '" + st.area.label() + "': normalizzazione finale non riuscita (" + e + ").");
        }

        // Ripristina le etichette di attori e frecce <<include>>/<<extend>> dopo il posizionamento finale
        for (IActorUIModel actorView : st.actorViews.values()) {
            refreshCaption(actorView);
        }
        // v6.3 - sui CONNETTORI niente resetCaption() dopo il layout: riportava l'etichetta alle coordinate pre-layout, lontana
        // dalla freccia (<<Extend>>/<<Include>> fluttuanti). Qui resta solo la visibilita'.
        for (IDiagramElement conn : st.relationConnectors) {
            refreshCaption(conn, false);
        }
        // v7.0 - le etichette <<include>>/<<extend>> non devono coprire il nome di nessuno use case (es. "Search for available rooms")
        separateCaptionsFromUseCases(st);
        return mode;
    }

    // ------------------------------------------------------------------
    // v7.1 - Layout strutturato, normalizzazione delle coordinate, contenimento e controllo di integrita'
    // ------------------------------------------------------------------

    /** Un'area rettangolare (x, y, larghezza, altezza) pianificata per una forma. */
    private static final class Plan {
        final int x;
        final int y;
        final int w;
        final int h;

        Plan(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    /**
     * Layout deterministico: attori e gerarchie di attori in colonne a SINISTRA del boundary (il padre nella colonna piu' vicina, le
     * specializzazioni alla sua sinistra), use case su una griglia DENTRO il rettangolo blu con {@code UC_GAP_X/Y} liberi per le etichette
     * dei connettori; il boundary e' dimensionato attorno alla griglia. Posizioni calcolate prima e applicate poi (boundary, use case,
     * attori), con verifica di lettura: se VP ha trascinato un figlio insieme al contenitore lo si riporta dove deve stare.
     */
    private void layoutStructured(AreaState st) {
        List<IUseCaseUIModel> views = insideViews(st);

        // ---- colonne degli attori: profondita' nella gerarchia (0 = radice) ----
        Map<String, Integer> depth = actorDepths(st);
        int maxDepth = 0;
        for (int d : depth.values()) {
            maxDepth = Math.max(maxDepth, d);
        }
        int actorCols = st.actorViews.isEmpty() ? 0 : maxDepth + 1;
        int actorLeft = actorMarginX(st);                         // v7.3: >= MIN_MARGIN_X, piu' largo se un nome sotto l'omino lo richiede
        int boundaryX = (actorCols == 0 ? NORMALIZE_MARGIN : actorLeft + (actorCols - 1) * ACTOR_COL_STEP + ACTOR_W + OUTSIDE_GAP);
        int boundaryY = NORMALIZE_MARGIN;

        // ---- griglia degli use case ----
        int n = views.size();
        int cols = Math.max(1, Math.min(UC_COLS, n));
        int rows = Math.max(1, (n + cols - 1) / cols);
        int[] colW = new int[cols];
        int[] rowH = new int[rows];
        for (int i = 0; i < n; i++) {
            colW[i % cols] = Math.max(colW[i % cols], Math.max(UC_W, views.get(i).getWidth()));
            rowH[i / cols] = Math.max(rowH[i / cols], Math.max(UC_H, views.get(i).getHeight()));
        }
        if (n == 0) {
            colW[0] = UC_W;
            rowH[0] = UC_H;
        }
        int[] colX = new int[cols];
        int x = boundaryX + BOUNDARY_PAD;
        for (int c = 0; c < cols; c++) {
            colX[c] = x;
            x += colW[c] + UC_GAP_X;
        }
        int[] rowY = new int[rows];
        int y = boundaryY + BOUNDARY_TITLE;
        for (int r = 0; r < rows; r++) {
            rowY[r] = y;
            y += rowH[r] + UC_GAP_Y;
        }
        int gridRight = colX[cols - 1] + colW[cols - 1];
        // v7.3 - colonne a gradini (vedi UC_STAGGER_Y): l'ultima colonna scende di (cols-1) gradini, la griglia e il boundary crescono di tanto
        int gridBottom = rowY[rows - 1] + rowH[rows - 1] + staggerOf(cols - 1, cols);
        List<Plan> ucPlans = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            IUseCaseUIModel v = views.get(i);
            int w = Math.max(UC_W, v.getWidth());
            int h = Math.max(UC_H, v.getHeight());
            int cx = colX[i % cols] + (colW[i % cols] - w) / 2;          // ovale centrato nella sua cella
            int cy = rowY[i / cols] + (rowH[i / cols] - h) / 2 + staggerOf(i % cols, cols);
            ucPlans.add(new Plan(cx, cy, w, h));
        }

        // ---- attori: colonna per profondita', altezza = media degli use case a cui sono associati ----
        Map<String, Double> desired = desiredActorCenters(st, views, ucPlans, boundaryY + (gridBottom - boundaryY) / 2.0);
        Map<String, Plan> actorPlans = new LinkedHashMap<>();
        int actorsBottom = gridBottom;
        for (int level = 0; level <= maxDepth && !st.actorViews.isEmpty(); level++) {
            List<String> column = new ArrayList<>();
            for (String key : st.actorViews.keySet()) {
                if (depth.getOrDefault(key, 0) == level) {
                    column.add(key);
                }
            }
            column.sort((a, b) -> Double.compare(desired.get(a), desired.get(b)));   // sort stabile: a parita' resta l'ordine di inserimento
            int ax = actorLeft + (maxDepth - level) * ACTOR_COL_STEP;
            int minY = boundaryY + 10;
            for (String key : column) {
                int ay = Math.max(minY, (int) Math.round(desired.get(key) - ACTOR_H / 2.0));
                actorPlans.put(key, new Plan(ax, ay, ACTOR_W, ACTOR_H));
                minY = ay + ACTOR_SLOT;
                actorsBottom = Math.max(actorsBottom, ay + ACTOR_H + 40);
            }
        }

        // ---- boundary attorno alla griglia (e abbastanza alto da affiancare gli attori; largo abbastanza per il nome del sistema) ----
        String title = globalSystem == null || globalSystem.getName() == null ? "" : globalSystem.getName();
        int bw = Math.max(gridRight - boundaryX + BOUNDARY_PAD, title.length() * 9 + 3 * BOUNDARY_PAD);
        int bh = Math.max(gridBottom - boundaryY + BOUNDARY_PAD, actorsBottom - boundaryY + BOUNDARY_PAD);

        // ---- applicazione: prima il contenitore, poi i figli (in coordinate assolute), poi gli attori ----
        st.boundary.setBounds(boundaryX, boundaryY, bw, bh);
        for (int pass = 0; pass < 3; pass++) {
            boolean drifted = false;
            for (int i = 0; i < n; i++) {
                drifted |= applyPlan(views.get(i), ucPlans.get(i));
            }
            for (Map.Entry<String, Plan> e : actorPlans.entrySet()) {
                drifted |= applyPlan(st.actorViews.get(e.getKey()), e.getValue());
            }
            if (!drifted) {
                break;
            }
        }
    }

    /** v7.3 - Discesa verticale della colonna {@code col} (0 per la prima o con una sola colonna). */
    static int staggerOf(int col, int cols) {
        return cols <= 1 ? 0 : col * UC_STAGGER_Y;
    }

    /** v7.3 - Larghezza stimata (px) del nome sotto l'omino di un attore. */
    private static int actorCaptionWidth(IActorUIModel a) {
        String name = null;
        try {
            IModelElement m = a.getModelElement();
            name = m == null ? null : m.getName();
        } catch (RuntimeException ignored) { /* nome non leggibile: si usa la larghezza dell'omino */ }
        return name == null ? ACTOR_W : (int) Math.ceil(name.length() * CHAR_PX) + 8;
    }

    /**
     * v7.3 - x minima della colonna di attori piu' a sinistra: almeno {@link #MIN_MARGIN_X} e comunque abbastanza perche' il nome centrato
     * sotto l'omino (piu' largo della figura) non esca dal bordo sinistro dell'immagine ("Hotel Manager" tagliato in Menu management).
     */
    private static int actorMarginX(AreaState st) {
        int margin = MIN_MARGIN_X;
        for (IActorUIModel a : st.actorViews.values()) {
            int overflow = Math.max(0, (actorCaptionWidth(a) - ACTOR_W) / 2);
            margin = Math.max(margin, overflow + 20);
        }
        return margin;
    }

    /** Applica il piano a una forma; true se la forma NON era gia' li' (quindi una verifica di lettura ulteriore e' utile). */
    private static boolean applyPlan(IDiagramElement element, Plan plan) {
        if (element.getX() == plan.x && element.getY() == plan.y && element.getWidth() == plan.w && element.getHeight() == plan.h) {
            return false;
        }
        element.setBounds(plan.x, plan.y, plan.w, plan.h);
        return element.getX() != plan.x || element.getY() != plan.y;
    }

    /** Profondita' di ogni attore del diagramma nella gerarchia (0 = nessun genitore sul diagramma; figlio = 1 + max dei genitori). */
    private static Map<String, Integer> actorDepths(AreaState st) {
        Map<String, Integer> depth = new HashMap<>();
        for (String key : st.actorViews.keySet()) {
            depth.put(key, 0);
        }
        for (int iteration = 0; iteration <= st.actorViews.size(); iteration++) {      // rilassamento: termina anche con cicli (limite iterazioni)
            boolean changed = false;
            for (String[] edge : st.actorEdges) {                                       // {figlio, padre}
                int candidate = depth.getOrDefault(edge[1], 0) + 1;
                if (candidate > depth.getOrDefault(edge[0], 0) && candidate <= st.actorViews.size()) {
                    depth.put(edge[0], candidate);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        return depth;
    }

    /**
     * Altezza (centro) desiderata per ogni attore: la media dei centri degli use case a cui e' associato; gli attori senza associazioni
     * (es. un padre che serve solo come generalizzazione) prendono la media dei figli, poi dei genitori, poi il centro del boundary.
     */
    private static Map<String, Double> desiredActorCenters(AreaState st, List<IUseCaseUIModel> views, List<Plan> plans, double fallback) {
        Map<String, Double> desired = new LinkedHashMap<>();
        for (String key : st.actorViews.keySet()) {
            List<IUseCaseUIModel> ucs = st.actorUcViews.get(key);
            double sum = 0;
            int count = 0;
            if (ucs != null) {
                for (IUseCaseUIModel uc : ucs) {
                    int index = views.indexOf(uc);
                    if (index >= 0) {
                        sum += plans.get(index).y + plans.get(index).h / 2.0;
                        count++;
                    }
                }
            }
            if (count > 0) {
                desired.put(key, sum / count);
            }
        }
        for (int iteration = 0; iteration <= st.actorViews.size(); iteration++) {
            boolean changed = false;
            for (String key : st.actorViews.keySet()) {
                if (desired.containsKey(key)) {
                    continue;
                }
                double sum = 0;
                int count = 0;
                for (String[] edge : st.actorEdges) {                       // {figlio, padre}: prima la media dei FIGLI di questo attore...
                    if (edge[1].equals(key) && desired.containsKey(edge[0])) {
                        sum += desired.get(edge[0]);
                        count++;
                    }
                }
                if (count == 0) {                                           // ...poi quella dei suoi genitori
                    for (String[] edge : st.actorEdges) {
                        if (edge[0].equals(key) && desired.containsKey(edge[1])) {
                            sum += desired.get(edge[1]);
                            count++;
                        }
                    }
                }
                if (count > 0) {
                    desired.put(key, sum / count);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        for (String key : st.actorViews.keySet()) {
            desired.putIfAbsent(key, fallback);
        }
        return desired;
    }

    /**
     * Passata di NORMALIZZAZIONE che gira SEMPRE dopo il layout (strutturato, di VP o nessuno):
     * (1) boundary ricalcolato attorno agli use case interni; (2) attori fuori dal boundary, a sinistra (se il layout non lo garantisce);
     * (3) nessuna forma a meno di {@link #NORMALIZE_MARGIN} dall'origine (traslazione di tutto il diagramma); (4) ogni ovale e' figlio del
     * boundary, dentro il suo rettangolo, e nello Z-order giusto (boundary dietro, ovali e attori davanti); (5) controllo di integrita'
     * dei connettori. E' idempotente: su un diagramma gia' normalizzato non sposta nulla.
     */
    private void postLayoutNormalize(AreaState st, boolean relocateActors) {
        refitBoundary(st);
        if (relocateActors) {
            placeActorsLeft(st);
        }
        normalizeCoordinates(st);
        ensureContainmentAndOrder(st);
        verifyIntegrity(st);
    }

    /** Il boundary si ridimensiona attorno agli ovali interni (padding fisso + fascia del titolo); i figli non si spostano. */
    private void refitBoundary(AreaState st) {
        List<IUseCaseUIModel> inside = insideViews(st);
        if (inside.isEmpty()) {
            return;
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (IUseCaseUIModel v : inside) {
            minX = Math.min(minX, v.getX());
            minY = Math.min(minY, v.getY());
            maxX = Math.max(maxX, v.getX() + v.getWidth());
            maxY = Math.max(maxY, v.getY() + v.getHeight());
        }
        int bx = minX - BOUNDARY_PAD;
        int by = minY - BOUNDARY_TITLE;
        int bw = (maxX - minX) + 2 * BOUNDARY_PAD;
        int bh = (maxY - minY) + BOUNDARY_TITLE + BOUNDARY_PAD;
        // il layout strutturato puo' aver reso il boundary piu' alto/largo (per affiancare gli attori o il titolo): non si restringe sotto
        // la sua dimensione attuale se contiene gia' tutti gli ovali
        if (st.boundary.getX() <= bx && st.boundary.getY() <= by
                && st.boundary.getX() + st.boundary.getWidth() >= bx + bw
                && st.boundary.getY() + st.boundary.getHeight() >= by + bh) {
            return;
        }
        int[] xs = new int[inside.size()];
        int[] ys = new int[inside.size()];
        for (int i = 0; i < inside.size(); i++) {
            xs[i] = inside.get(i).getX();
            ys[i] = inside.get(i).getY();
        }
        st.boundary.setBounds(bx, by, bw, bh);
        for (int i = 0; i < inside.size(); i++) {         // setBounds del contenitore puo' trascinare i figli: si riportano dove erano
            IUseCaseUIModel v = inside.get(i);
            if (v.getX() != xs[i] || v.getY() != ys[i]) {
                v.setBounds(xs[i], ys[i], v.getWidth(), v.getHeight());
            }
        }
    }

    /** Attori che toccano il boundary o stanno alla sua destra: si riportano in una colonna a sinistra, alla loro altezza. */
    private void placeActorsLeft(AreaState st) {
        int bx = st.boundary.getX();
        int columnX = bx - OUTSIDE_GAP - ACTOR_W;
        List<IActorUIModel> moved = new ArrayList<>();
        for (IActorUIModel a : st.actorViews.values()) {
            if (a.getX() + a.getWidth() > bx - OUTSIDE_GAP / 2) {
                moved.add(a);
            }
        }
        moved.sort((a, b) -> Integer.compare(a.getY(), b.getY()));
        int minY = Integer.MIN_VALUE;
        for (IActorUIModel a : moved) {
            int ay = Math.max(a.getY(), minY);
            a.setBounds(columnX, ay, ACTOR_W, ACTOR_H);
            minY = ay + ACTOR_SLOT;
        }
    }

    /** Traslazione dell'intero diagramma se qualche forma sta a meno di {@link #NORMALIZE_MARGIN} dall'origine (coordinate negative = diagramma tagliato). */
    private void normalizeCoordinates(AreaState st) {
        List<IUseCaseUIModel> inside = insideViews(st);
        int minX = st.boundary.getX();
        int minY = st.boundary.getY();
        for (IUseCaseUIModel v : inside) {
            minX = Math.min(minX, v.getX());
            minY = Math.min(minY, v.getY());
        }
        int minActorX = Integer.MAX_VALUE;
        for (IActorUIModel a : st.actorViews.values()) {
            minActorX = Math.min(minActorX, a.getX());
            minY = Math.min(minY, a.getY());
        }
        int dx = minX < NORMALIZE_MARGIN ? NORMALIZE_MARGIN - minX : 0;
        if (minActorX != Integer.MAX_VALUE) {
            // v7.3 - gli attori hanno un margine sinistro piu' ampio (MIN_MARGIN_X, o di piu' per un nome lungo sotto l'omino)
            dx = Math.max(dx, actorMarginX(st) - minActorX);
        }
        int dy = minY < NORMALIZE_MARGIN ? NORMALIZE_MARGIN - minY : 0;
        if (dx == 0 && dy == 0) {
            return;
        }
        int[][] childPos = new int[inside.size()][];
        for (int i = 0; i < inside.size(); i++) {
            IUseCaseUIModel v = inside.get(i);
            childPos[i] = new int[]{v.getX() + dx, v.getY() + dy};
        }
        Map<IActorUIModel, int[]> actorPos = new LinkedHashMap<>();
        for (IActorUIModel a : st.actorViews.values()) {
            actorPos.put(a, new int[]{a.getX() + dx, a.getY() + dy});
        }
        st.boundary.setBounds(st.boundary.getX() + dx, st.boundary.getY() + dy, st.boundary.getWidth(), st.boundary.getHeight());
        for (int i = 0; i < inside.size(); i++) {          // coordinate assolute esplicite: valgono sia se VP trascina i figli sia se no
            IUseCaseUIModel v = inside.get(i);
            v.setBounds(childPos[i][0], childPos[i][1], v.getWidth(), v.getHeight());
        }
        for (Map.Entry<IActorUIModel, int[]> e : actorPos.entrySet()) {
            IActorUIModel a = e.getKey();
            a.setBounds(e.getValue()[0], e.getValue()[1], a.getWidth(), a.getHeight());
        }
        shiftConnectorPoints(st, dx, dy);
        logSink.accept("Diagramma '" + st.area.label() + "': traslato di (" + dx + ", " + dy + ") per riportare tutte le forme "
                + "nel quadrante positivo (margine " + NORMALIZE_MARGIN + ").");
    }

    /** Best-effort: i punti intermedi dei connettori (se il layout di VP ne ha creati) seguono la traslazione; senza API restano com'e'. */
    private static void shiftConnectorPoints(AreaState st, int dx, int dy) {
        for (ConnectorLink link : st.allLinks) {
            try {
                Object pts = invokeValue(link.connector, "getPoints");
                if (!(pts instanceof java.awt.Point[])) {
                    continue;
                }
                java.awt.Point[] source = (java.awt.Point[]) pts;
                java.awt.Point[] shifted = new java.awt.Point[source.length];
                for (int i = 0; i < source.length; i++) {
                    shifted[i] = new java.awt.Point(source[i].x + dx, source[i].y + dy);
                }
                invokePublic(link.connector, "setPoints", (Object) shifted);
            } catch (RuntimeException ignored) { /* i connettori si riallineranno alle forme */ }
        }
    }

    /**
     * Ogni ovale e' figlio della forma del boundary UNICO (se VP l'avesse espulso lo si reinserisce) e sta dentro il suo rettangolo; poi
     * Z-order: boundary sullo sfondo, ovali davanti, attori davanti. Dopo un reinserimento le coordinate si ripristinano (addChild
     * potrebbe riposizionare il figlio).
     */
    private void ensureContainmentAndOrder(AreaState st) {
        String boundaryId = VpModelLookup.idOf(st.boundary);
        for (IUseCaseUIModel v : insideViews(st)) {
            int w = Math.max(UC_W, v.getWidth());
            int h = Math.max(UC_H, v.getHeight());
            int x = v.getX();
            int y = v.getY();
            // dentro il rettangolo del boundary (con il padding e la fascia del titolo)
            int minX = st.boundary.getX() + BOUNDARY_PAD / 2;
            int minY = st.boundary.getY() + BOUNDARY_TITLE;
            int maxX = st.boundary.getX() + st.boundary.getWidth() - BOUNDARY_PAD / 2 - w;
            int maxY = st.boundary.getY() + st.boundary.getHeight() - BOUNDARY_PAD / 2 - h;
            int nx = Math.max(minX, Math.min(x, Math.max(minX, maxX)));
            int ny = Math.max(minY, Math.min(y, Math.max(minY, maxY)));
            boolean geometryChanged = nx != x || ny != y || w != v.getWidth() || h != v.getHeight();
            Object parent = invokePublic(v, "getParent");
            boolean parentKnown = parent != InvocationResult.NOT_FOUND;       // se l'edizione non espone getParent non si puo' sapere
            String parentId = parentKnown && parent != InvocationResult.INVOKED_NULL ? VpModelLookup.idOf(parent) : null;
            if (parentKnown && boundaryId != null && !boundaryId.equals(parentId)) {
                placeInsideBoundary(st, v, "(ripristino)", false);          // espulso (o mai accettato) dal boundary: si reinserisce
                geometryChanged = true;
            }
            if (geometryChanged || v.getX() != nx || v.getY() != ny) {
                v.setBounds(nx, ny, w, h);
            }
        }
        sendToBack(st.diagram, st.boundary);
        for (IUseCaseUIModel ucView : insideViews(st)) {
            bringToFront(st.diagram, ucView);
        }
        for (IActorUIModel actorView : st.actorViews.values()) {
            bringToFront(st.diagram, actorView);
        }
    }

    /**
     * Controllo di integrita' del diagramma (diagnostica + riparazione di ultima istanza): (a) ogni connettore ha ENTRAMBI gli estremi fra le
     * forme del diagramma; se uno manca (VP puo' perdere una forma durante un riordino del contenuto) la forma viene ricreata sullo stesso
     * elemento del model, rimessa nel boundary e il connettore ricreato; (b) nessuna forma ha dimensioni nulle o coordinate negative.
     */
    private void verifyIntegrity(AreaState st) {
        List<Object> onDiagram = VpModelLookup.diagramElementsOf(st.diagram);
        Set<String> ids = new HashSet<>();
        for (Object o : onDiagram) {
            String id = VpModelLookup.idOf(o);
            if (id != null) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            if (!integrityWarned) {
                integrityWarned = true;
                logSink.accept("Controllo di integrita': questa edizione di VP non elenca le forme del diagramma; verifico solo la geometria.");
            }
        } else {
            List<IDiagramElement> missing = new ArrayList<>();                    // ogni forma mancante si ripara UNA volta sola
            for (ConnectorLink link : st.allLinks) {
                for (IDiagramElement end : new IDiagramElement[]{link.from, link.to}) {
                    String id = VpModelLookup.idOf(end);
                    if (id != null && !ids.contains(id) && !missing.contains(end)) {
                        missing.add(end);
                    }
                }
            }
            for (IDiagramElement end : missing) {
                repairMissingEnd(st, end);
            }
        }
        int bad = 0;
        List<IDiagramElement> shapes = new ArrayList<>();
        shapes.add(st.boundary);
        shapes.addAll(insideViews(st));
        shapes.addAll(st.actorViews.values());
        for (IDiagramElement e : shapes) {
            if (e.getWidth() <= 0 || e.getHeight() <= 0 || e.getX() < 0 || e.getY() < 0) {
                bad++;
            }
        }
        if (bad > 0) {
            logSink.accept("ATTENZIONE: diagramma '" + st.area.label() + "': " + bad + " forme con dimensioni nulle o coordinate negative.");
        }
    }

    /**
     * Ricrea la forma mancante e ricrea i connettori che la usavano come estremo (tutti: associazioni, include, extend, generalizzazioni).
     * Ultima istanza: se non riesce lo segnala e basta.
     */
    private void repairMissingEnd(AreaState st, IDiagramElement missing) {
        try {
            IModelElement model = missing.getModelElement();
            if (model == null) {
                return;
            }
            int w = Math.max(1, missing.getWidth());
            int h = Math.max(1, missing.getHeight());
            IDiagramElement fresh = diagramManager.createDiagramElement(st.diagram, model);
            fresh.setBounds(missing.getX(), missing.getY(), w, h);
            List<ConnectorLink> affected = new ArrayList<>();
            for (ConnectorLink link : st.allLinks) {
                if (link.from == missing || link.to == missing) {
                    affected.add(link);
                }
            }
            replaceView(st, missing, fresh);
            if (fresh instanceof IUseCaseUIModel) {
                placeInsideBoundary(st, (IUseCaseUIModel) fresh, "(riparazione)", false);
                fresh.setBounds(missing.getX(), missing.getY(), w, h);
            }
            int relinked = 0;
            for (ConnectorLink link : affected) {
                IModelElement relation = link.connector.getModelElement();
                boolean captioned = st.connectorLinks.contains(link);
                st.allLinks.remove(link);
                st.connectorLinks.remove(link);
                st.relationConnectors.remove(link.connector);
                if (relation == null) {
                    continue;
                }
                IDiagramElement from = link.from == missing ? fresh : link.from;
                IDiagramElement to = link.to == missing ? fresh : link.to;
                if (connect(st, relation, from, to, captioned) != null) {
                    relinked++;
                }
            }
            integrityRepairs++;
            logSink.accept("Integrita': ricreata la forma mancante di '" + model.getName() + "' su '" + st.area.label() + "' e ricollegati "
                    + relinked + " connettori.");
        } catch (RuntimeException e) {
            logSink.accept("ATTENZIONE: su '" + st.area.label() + "' un connettore ha un estremo senza forma e la riparazione non e' riuscita (" + e + ").");
        }
    }

    /** Sostituisce una vista con la sua ricreazione in tutte le strutture di stato del diagramma. */
    private static void replaceView(AreaState st, IDiagramElement old, IDiagramElement fresh) {
        for (Map.Entry<String, IUseCaseUIModel> e : st.useCaseViews.entrySet()) {
            if (e.getValue() == old && fresh instanceof IUseCaseUIModel) {
                e.setValue((IUseCaseUIModel) fresh);
            }
        }
        for (Map.Entry<String, IActorUIModel> e : st.actorViews.entrySet()) {
            if (e.getValue() == old && fresh instanceof IActorUIModel) {
                e.setValue((IActorUIModel) fresh);
            }
        }
        for (List<IUseCaseUIModel> list : Arrays.asList(st.ownedViews, st.auxiliaryViews)) {
            int index = list.indexOf(old);
            if (index >= 0 && fresh instanceof IUseCaseUIModel) {
                list.set(index, (IUseCaseUIModel) fresh);
            }
        }
        for (List<IUseCaseUIModel> list : st.actorUcViews.values()) {
            int index = list.indexOf(old);
            if (index >= 0 && fresh instanceof IUseCaseUIModel) {
                list.set(index, (IUseCaseUIModel) fresh);
            }
        }
    }

    // ------------------------------------------------------------------
    // v7.0 - Leggibilita': dimensioni degli ovali, griglia di ripiego, etichette dei connettori
    // ------------------------------------------------------------------

    /** Larghezza media di un carattere dei testi dentro l'ovale (font standard di VP, ~11 px). */
    private static final double CHAR_PX = 6.6;
    /** Frazione del riquadro dell'ovale effettivamente utilizzabile per il testo (rettangolo inscritto nell'ellisse). */
    private static final double INSCRIBED = 0.70;
    private static final int UC_MAX_W = 400;
    private static final int LINE_PX = 17;

    /**
     * Gli ovali con extension point mostrano il compartimento "extension points" sotto il nome: con la dimensione standard il testo
     * usciva dall'ellisse (pagine "Search for rooms", "View customer details"...). Altezza e larghezza si calcolano dal testo
     * (nome + una riga per extension point) diviso la frazione inscritta nell'ellisse.
     */
    private void enlargeForExtensionPoints(AreaState st) {
        for (Map.Entry<String, IUseCaseUIModel> e : st.useCaseViews.entrySet()) {
            IUseCase model = useCaseElements.get(e.getKey());
            Set<String> points = model == null ? null : extensionPointNamesOf.get(model.getId());
            IUseCaseUIModel view = e.getValue();
            String name = model == null ? "" : String.valueOf(model.getName());
            int chars = name.length();
            int lines = 1 + (name.length() > 28 ? 1 : 0);
            if (points != null && !points.isEmpty()) {
                lines += 2 + points.size();                       // intestazione + riga vuota/separatore + una riga per punto
                for (String p : points) {
                    chars = Math.max(chars, p.length());
                }
            }
            int width = (int) Math.min(UC_MAX_W, Math.max(UC_W, chars * CHAR_PX / INSCRIBED + 24));
            int height = Math.max(UC_H, (int) (lines * LINE_PX / INSCRIBED) + 16);
            if (width != view.getWidth() || height != view.getHeight()) {
                view.setBounds(view.getX(), view.getY(), width, height);
            }
        }
    }

    /**
     * Griglia iniziale dopo l'ingrandimento degli ovali (usata solo quando non c'e' un auto-layout): larghezza di colonna e altezza di
     * riga sono quelle del loro ovale piu' grande, cosi' nulla si sovrappone.
     */
    private void regridInside(AreaState st) {
        List<IUseCaseUIModel> views = insideViews(st);
        if (views.isEmpty()) {
            return;
        }
        int rows = (views.size() + UC_COLS - 1) / UC_COLS;
        int[] colW = new int[UC_COLS];
        int[] rowH = new int[rows];
        for (int i = 0; i < views.size(); i++) {
            colW[i % UC_COLS] = Math.max(colW[i % UC_COLS], views.get(i).getWidth());
            rowH[i / UC_COLS] = Math.max(rowH[i / UC_COLS], views.get(i).getHeight());
        }
        int[] colX = new int[UC_COLS];
        int x = BOUNDARY_X + BOUNDARY_PAD;
        for (int c = 0; c < UC_COLS; c++) {
            colX[c] = x;
            x += Math.max(colW[c], UC_W) + (UC_COL_STEP - UC_W);
        }
        int[] rowY = new int[rows];
        int y = BOUNDARY_Y + BOUNDARY_TITLE;
        for (int r = 0; r < rows; r++) {
            rowY[r] = y;
            y += Math.max(rowH[r], UC_H) + (UC_Y_STEP - UC_H);
        }
        for (int i = 0; i < views.size(); i++) {
            IUseCaseUIModel v = views.get(i);
            v.setBounds(colX[i % UC_COLS], rowY[i / UC_COLS], v.getWidth(), v.getHeight());
        }
    }

    /**
     * v7.3 - Posiziona OGNI etichetta dei connettori (&lt;&lt;include&gt;&gt;, &lt;&lt;extend&gt;&gt;) in modo deterministico, non solo quelle che
     * coprono un ovale.
     *
     * <p><b>Perche'</b>: negli screenshot della v7.1 alcune etichette finivano fuori dal rettangolo blu (Customers management, System
     * configuration, Blocked rooms management) o sopra il nome di un ovale (Edit room details, Print bill...). Le cause erano due: (1) la
     * caption resta alle coordinate in cui VP l'ha creata (prima del layout finale) e la v7.0 la spostava solo se si sovrapponeva a un ovale
     * e solo se era a meno di 600 px dal connettore (le etichette "rimaste indietro" venivano saltate); (2) il punto di riferimento era il
     * punto medio fra i CENTRI dei due ovali, che con ovali di altezza diversa (extension point) cade dentro l'ovale piu' grande.</p>
     *
     * <p><b>Regola</b>: il riferimento e' il punto medio del segmento fra i BORDI delle due ellissi (intersezione del segmento fra i centri
     * con ciascuna ellisse), la caption si scosta perpendicolarmente al connettore di meta' della propria altezza piu' un margine; i candidati
     * (prima i due lati, poi scorrendo lungo il segmento, poi una ricerca a spirale) sono accettati solo se non intersecano alcuna ellisse,
     * nessun attore, nessuna caption gia' collocata e stanno dentro il System Boundary. Alla fine il boundary viene allargato, se serve, in
     * modo da contenere TUTTE le caption (gli ovali non si spostano).</p>
     */
    private void separateCaptionsFromUseCases(AreaState st) {
        if (st.connectorLinks.isEmpty()) {
            return;
        }
        List<IUseCaseUIModel> ovals = insideViews(st);
        List<int[]> obstacles = new ArrayList<>();                  // attori (con il nome sotto l'omino): mai coperti da un'etichetta
        for (IActorUIModel a : st.actorViews.values()) {
            int cw = actorCaptionWidth(a);
            obstacles.add(new int[]{a.getX() + ACTOR_W / 2 - cw / 2, a.getY(), Math.max(ACTOR_W, cw), a.getHeight() + 22});
        }
        List<int[]> taken = new ArrayList<>();                      // caption gia' collocate (x, y, w, h)
        for (ConnectorLink link : st.connectorLinks) {
            Object caption = invokeValue(link.connector, "getCaptionUIModel");
            int[] box = boundsOf(caption);
            if (box == null) {
                if (!captionsWarned) {
                    captionsWarned = true;
                    logSink.accept("Etichette dei connettori: questa edizione di VP non espone la posizione delle caption; "
                            + "restano dove le mette l'auto-layout.");
                }
                continue;
            }
            int[] free = placeCaption(link.from, link.to, box[2], box[3], ovals, obstacles, taken, innerBoundary(st));
            if (free == null) {
                taken.add(box);
                continue;
            }
            if (free[0] == box[0] && free[1] == box[1]) {
                taken.add(box);
                continue;
            }
            if (moveTo(caption, free[0], free[1], box)) {
                taken.add(free);
                captionsMoved++;
            } else {
                taken.add(box);
                if (!captionsWarned) {
                    captionsWarned = true;
                    logSink.accept("Etichette dei connettori: spostamento non applicato da VP in questa edizione; "
                            + "restano dove le mette l'auto-layout.");
                }
            }
        }
        fitBoundaryToCaptions(st, taken);
    }

    /** Il rettangolo interno del boundary in cui un'etichetta puo' stare (sotto la fascia del titolo, con un piccolo margine). */
    private static int[] innerBoundary(AreaState st) {
        int m = 6;
        return new int[]{st.boundary.getX() + m, st.boundary.getY() + BOUNDARY_TITLE / 2,
                st.boundary.getWidth() - 2 * m, st.boundary.getHeight() - BOUNDARY_TITLE / 2 - m};
    }

    /**
     * v7.3 - Punto del BORDO dell'ellisse inscritta in (x, y, w, h) nella direzione (dx, dy) dal suo centro. Formula: per l'ellisse di
     * semiassi a, b il punto c + t·d con t = 1 / sqrt((dx/a)^2 + (dy/b)^2).
     */
    static double[] ellipseBorder(double x, double y, double w, double h, double dx, double dy) {
        double a = Math.max(1, w / 2.0);
        double b = Math.max(1, h / 2.0);
        double cx = x + a;
        double cy = y + b;
        double norm = Math.sqrt((dx / a) * (dx / a) + (dy / b) * (dy / b));
        if (norm < 1e-9) {
            return new double[]{cx, cy};
        }
        return new double[]{cx + dx / norm, cy + dy / norm};
    }

    /**
     * v7.3 - Calcolo PURO (testabile senza VP) della posizione di un'etichetta di connettore fra le forme {@code from} e {@code to}.
     *
     * @return (x, y, w, h) della posizione scelta; mai null se esiste un candidato libero, altrimenti il candidato al punto medio dei bordi
     */
    static int[] placeCaption(IDiagramElement from, IDiagramElement to, int capW, int capH, List<? extends IDiagramElement> ovals,
                              List<int[]> obstacles, List<int[]> taken, int[] inside) {
        double[] fromBox = {from.getX(), from.getY(), from.getWidth(), from.getHeight()};
        double[] toBox = {to.getX(), to.getY(), to.getWidth(), to.getHeight()};
        List<double[]> ellipses = new ArrayList<>();
        for (IDiagramElement o : ovals) {
            ellipses.add(new double[]{o.getX(), o.getY(), o.getWidth(), o.getHeight()});
        }
        return placeCaption(fromBox, toBox, capW, capH, ellipses, obstacles, taken, inside);
    }

    /** Come sopra, su rettangoli {x, y, w, h} (le ellissi sono quelle inscritte negli ovali). */
    static int[] placeCaption(double[] fromBox, double[] toBox, int capW, int capH, List<double[]> ellipses,
                              List<int[]> obstacles, List<int[]> taken, int[] inside) {
        double c1x = fromBox[0] + fromBox[2] / 2.0;
        double c1y = fromBox[1] + fromBox[3] / 2.0;
        double c2x = toBox[0] + toBox[2] / 2.0;
        double c2y = toBox[1] + toBox[3] / 2.0;
        double dx = c2x - c1x;
        double dy = c2y - c1y;
        double[] p1 = ellipseBorder(fromBox[0], fromBox[1], fromBox[2], fromBox[3], dx, dy);
        double[] p2 = ellipseBorder(toBox[0], toBox[1], toBox[2], toBox[3], -dx, -dy);
        double sx = p2[0] - p1[0];
        double sy = p2[1] - p1[1];
        // ovali sovrapposti o tangenti: il segmento fra i bordi e' degenere, si ripiega sui centri
        if (sx * dx + sy * dy <= 0) {
            p1 = new double[]{c1x, c1y};
            p2 = new double[]{c2x, c2y};
            sx = dx;
            sy = dy;
        }
        double len = Math.sqrt(sx * sx + sy * sy);
        double ux = len < 1e-9 ? 1 : sx / len;
        double uy = len < 1e-9 ? 0 : sy / len;
        double nx = -uy;                                              // normale al connettore
        double ny = ux;
        // scostamento: meta' dell'ingombro della caption lungo la normale + 6 px di aria dalla linea
        double half = Math.abs(nx) * capW / 2.0 + Math.abs(ny) * capH / 2.0 + 6;
        List<int[]> candidates = new ArrayList<>();
        for (double t : new double[]{0.5, 0.4, 0.6, 0.3, 0.7, 0.2, 0.8}) {
            double px = p1[0] + sx * t;
            double py = p1[1] + sy * t;
            for (double k : new double[]{1.0, 1.8, 2.8}) {
                for (int side : new int[]{1, -1}) {
                    double cx = px + nx * side * half * k;
                    double cy = py + ny * side * half * k;
                    candidates.add(new int[]{(int) Math.round(cx - capW / 2.0), (int) Math.round(cy - capH / 2.0), capW, capH});
                }
            }
        }
        double mx = p1[0] + sx * 0.5;
        double my = p1[1] + sy * 0.5;
        for (int radius = 16; radius <= 240; radius += 16) {           // ripiego: spirale attorno al punto medio dei bordi
            for (int[] dir : new int[][]{{0, -1}, {0, 1}, {1, 0}, {-1, 0}, {1, -1}, {-1, -1}, {1, 1}, {-1, 1}}) {
                candidates.add(new int[]{(int) Math.round(mx - capW / 2.0 + dir[0] * radius),
                        (int) Math.round(my - capH / 2.0 + dir[1] * radius), capW, capH});
            }
        }
        for (int[] cand : candidates) {
            if (isFree(cand, ellipses, obstacles, taken, inside)) {
                return cand;
            }
        }
        for (int[] cand : candidates) {                              // nessun posto dentro il boundary: almeno senza collisioni (il boundary si allarga)
            if (isFree(cand, ellipses, obstacles, taken, null)) {
                return cand;
            }
        }
        return candidates.get(0);
    }

    /** true se il rettangolo non tocca nessuna ellisse, ostacolo o caption e (se {@code inside} non e' null) sta dentro {@code inside}. */
    static boolean isFree(int[] box, List<double[]> ellipses, List<int[]> obstacles, List<int[]> taken, int[] inside) {
        if (inside != null && (box[0] < inside[0] || box[1] < inside[1]
                || box[0] + box[2] > inside[0] + inside[2] || box[1] + box[3] > inside[1] + inside[3])) {
            return false;
        }
        for (double[] e : ellipses) {
            if (rectHitsEllipse(box, e, 4)) {
                return false;
            }
        }
        for (List<int[]> list : Arrays.asList(obstacles, taken)) {
            for (int[] t : list) {
                if (box[0] < t[0] + t[2] && box[0] + box[2] > t[0] && box[1] < t[1] + t[3] && box[1] + box[3] > t[1]) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * true se il rettangolo interseca l'ellisse inscritta in {@code e} (allargata di {@code pad} px). Il punto del rettangolo piu' vicino al
     * centro dell'ellisse e' dentro l'ellisse se e solo se il rettangolo la interseca (test esatto per rettangoli allineati agli assi).
     */
    static boolean rectHitsEllipse(int[] box, double[] e, double pad) {
        double a = e[2] / 2.0 + pad;
        double b = e[3] / 2.0 + pad;
        double cx = e[0] + e[2] / 2.0;
        double cy = e[1] + e[3] / 2.0;
        double qx = Math.max(box[0], Math.min(cx, box[0] + box[2]));
        double qy = Math.max(box[1], Math.min(cy, box[1] + box[3]));
        double ex = (qx - cx) / a;
        double ey = (qy - cy) / b;
        return ex * ex + ey * ey < 1.0;
    }

    /**
     * v7.3 - Il System Boundary deve contenere anche le etichette dei connettori: se una caption sporge, il rettangolo blu si allarga del
     * necessario (i figli vengono riportati alle loro coordinate assolute, come in {@link #refitBoundary}).
     */
    private void fitBoundaryToCaptions(AreaState st, List<int[]> captions) {
        if (captions.isEmpty()) {
            return;
        }
        int bx = st.boundary.getX();
        int by = st.boundary.getY();
        int right = bx + st.boundary.getWidth();
        int bottom = by + st.boundary.getHeight();
        int nx = bx;
        int ny = by;
        int nr = right;
        int nb = bottom;
        int pad = 8;
        for (int[] c : captions) {
            nx = Math.min(nx, c[0] - pad);
            ny = Math.min(ny, c[1] - BOUNDARY_TITLE / 2);
            nr = Math.max(nr, c[0] + c[2] + pad);
            nb = Math.max(nb, c[1] + c[3] + pad);
        }
        int leftLimit = Integer.MIN_VALUE;                            // mai sopra gli attori: il boundary non scavalca la loro colonna
        for (IActorUIModel a : st.actorViews.values()) {
            leftLimit = Math.max(leftLimit, a.getX() + Math.max(ACTOR_W, actorCaptionWidth(a)) / 2 + ACTOR_W / 2 + 10);
        }
        nx = Math.max(nx, Math.min(bx, leftLimit));
        ny = Math.max(ny, NORMALIZE_MARGIN / 2);
        if (nx == bx && ny == by && nr == right && nb == bottom) {
            return;
        }
        List<IUseCaseUIModel> inside = insideViews(st);
        int[][] pos = new int[inside.size()][];
        for (int i = 0; i < inside.size(); i++) {
            pos[i] = new int[]{inside.get(i).getX(), inside.get(i).getY()};
        }
        st.boundary.setBounds(nx, ny, nr - nx, nb - ny);
        for (int i = 0; i < inside.size(); i++) {
            IUseCaseUIModel v = inside.get(i);
            if (v.getX() != pos[i][0] || v.getY() != pos[i][1]) {
                v.setBounds(pos[i][0], pos[i][1], v.getWidth(), v.getHeight());
            }
        }
        logSink.accept("Diagramma '" + st.area.label() + "': System Boundary allargato per contenere le etichette dei connettori.");
    }

    /** (x, y, w, h) di una caption per reflection; null se non leggibile o priva di dimensioni. */
    private static int[] boundsOf(Object caption) {
        if (caption == null) {
            return null;
        }
        Object x = invokeValue(caption, "getX");
        Object y = invokeValue(caption, "getY");
        Object w = invokeValue(caption, "getWidth");
        Object h = invokeValue(caption, "getHeight");
        if (!(x instanceof Number) || !(y instanceof Number) || !(w instanceof Number) || !(h instanceof Number)) {
            return null;
        }
        int width = ((Number) w).intValue();
        int height = ((Number) h).intValue();
        // v7.3 - caption appena creata e non ancora dimensionata da VP: ingombro stimato di "<<Include>>"/"<<Extend>>"
        if (width <= 0) {
            width = 72;
        }
        if (height <= 0) {
            height = 16;
        }
        return new int[]{((Number) x).intValue(), ((Number) y).intValue(), width, height};
    }

    /** Sposta la caption e verifica che la nuova posizione sia stata davvero applicata. */
    private static boolean moveTo(Object caption, int x, int y, int[] before) {
        try {
            if (invokePublic(caption, "setBounds", x, y, before[2], before[3]) == InvocationResult.NOT_FOUND) {
                if (invokePublic(caption, "setX", x) == InvocationResult.NOT_FOUND
                        || invokePublic(caption, "setY", y) == InvocationResult.NOT_FOUND) {
                    return false;
                }
            }
        } catch (RuntimeException e) {
            return false;
        }
        int[] after = boundsOf(caption);
        return after != null && Math.abs(after[0] - x) <= 2 && Math.abs(after[1] - y) <= 2;
    }

    /**
     * v7.0 - Rete di sicurezza: mettere la forma di uno use case dentro il rettangolo blu NON deve cambiarne il genitore nel MODEL
     * (che resta il package dell'area). Se questa edizione di VP lo avesse riassegnato al System Boundary, lo si rimette nel package:
     * il package e' il raggruppamento logico, il System Boundary e' solo il confine disegnato.
     */
    private void settleUseCaseParents() {
        int moved = 0;
        for (Map.Entry<String, IUseCase> entry : useCaseElements.entrySet()) {
            AreaState st = areas.get(useCaseHomeArea.get(entry.getKey()));
            IUseCase uc = entry.getValue();
            if (st == null || !(uc.getParent() instanceof ISystem)) {
                continue;
            }
            try {
                st.pkg.addChild(uc);
                moved++;
            } catch (RuntimeException e) {
                logSink.accept("[" + entry.getKey() + "] non riesco a rimettere lo use case nel package '" + st.area.label() + "' (" + e + ").");
            }
        }
        if (moved > 0) {
            logSink.accept("VP aveva assegnato " + moved + " use case al System Boundary: riportati nel package dell'area.");
        }
    }

    // ------------------------------------------------------------------
    // v7.0 - Pulizia dei System Boundary per-area delle versioni precedenti
    // ------------------------------------------------------------------

    /**
     * I System Boundary per-area (v5.1-v6.x) sono sostituiti dall'unico ISystem: gli use case sono gia' stati spostati nel package
     * (vedi {@link #adoptIntoPackage}); qui si recuperano gli eventuali elementi rimasti dentro e si elimina il contenitore, ma
     * SOLO se e' vuoto (mai si perde un elemento che l'utente ha aggiunto a mano). Tutto per reflection e in modo non fatale.
     */
    private void removeLegacySystems() {
        int removed = 0;
        for (Map.Entry<String, ISystem> entry : legacySystems.entrySet()) {
            ISystem legacy = entry.getValue();
            AreaState st = areas.get(entry.getKey());
            try {
                if (st != null) {
                    for (Object child : VpModelLookup.childrenOf(legacy)) {
                        if (child instanceof IUseCase) {
                            st.pkg.addChild((IUseCase) child);
                            legacyUseCasesMoved++;
                        }
                    }
                }
                if (!VpModelLookup.childrenOf(legacy).isEmpty()) {
                    logSink.accept("System Boundary precedente '" + legacy.getName() + "' NON rimosso: contiene ancora elementi "
                            + "non gestiti dal plugin (eliminalo a mano se non serve).");
                    continue;
                }
                if (invokePublic(legacy, "delete") != InvocationResult.NOT_FOUND) {
                    removed++;
                } else {
                    logSink.accept("System Boundary precedente '" + legacy.getName() + "' (vuoto) da eliminare a mano: "
                            + "questa edizione di VP non espone delete().");
                }
            } catch (RuntimeException e) {
                logSink.accept("System Boundary precedente '" + legacy.getName() + "': pulizia non riuscita (" + e + ").");
            }
        }
        if (!legacySystems.isEmpty()) {
            logSink.accept("Migrazione da una versione precedente: " + legacyUseCasesMoved + " use case spostati dal System Boundary "
                    + "per-area al package, " + removed + "/" + legacySystems.size() + " System Boundary per-area rimossi.");
        }
        legacySystems.clear();
    }

    /**
     * Lancia l'auto-layout di Visual Paradigm nel modo piu' compatibile con l'edizione corrente (zero dipendenze
     * a compile-time da classi interne di {@code LayoutOption}).
     */
    private static String runVpLayoutOn(DiagramManager dm, IUseCaseDiagramUIModel diagram,
                                        LayoutStyle style, String label, Consumer<String> log) {
        // 1) openAndLayoutDiagram(diagram, option) via reflection
        try {
            Object option = createLayoutOptionReflective(dm, style);
            if (option != null && invokePublic(dm, "openAndLayoutDiagram", diagram, option) != InvocationResult.NOT_FOUND) {
                return "openAndLayoutDiagram(option)";
            }
        } catch (RuntimeException | LinkageError ignored) {
            // prosegue con i ripieghi
        }

        // 2) openAndLayoutDiagram(diagram) a 1 parametro
        try {
            if (invokePublic(dm, "openAndLayoutDiagram", diagram) != InvocationResult.NOT_FOUND) {
                return "openAndLayoutDiagram";
            }
        } catch (RuntimeException | LinkageError ignored) {
            // prosegue con il ripiego base
        }

        // 3) layout(diagram, int) - garantito a compile-time su tutte le edizioni VP
        try {
            dm.layout(diagram, style == LayoutStyle.ORTHOGONAL
                    ? DiagramManager.LAYOUT_ORTHOGONAL : DiagramManager.LAYOUT_HIERARCHIC);
            return "layout(int)";
        } catch (RuntimeException | LinkageError e) {
            log.accept("Auto-layout di '" + label + "' non disponibile (" + e + "); resta la griglia iniziale.");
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
        if (opt == null) {
            opt = invokeValue(dm, "createHierarchicLayoutOption");
        }
        if (opt != null) {
            // v7.0 - piu' aria fra livelli e forme: l'etichetta <<include>>/<<extend>> sta a meta' del connettore e deve cadere nello spazio vuoto
            invokePublic(opt, "setMinimumConnectorDistance", 24);
            invokePublic(opt, "setMinimumLayerDistance", 90);
            invokePublic(opt, "setMinimumShapeDistance", 50);
        }
        return opt;
    }

    // ------------------------------------------------------------------
    // Helper di caption, Z-order e reflection sicura su VP
    // ------------------------------------------------------------------

    private static void refreshCaption(IDiagramElement element) {
        refreshCaption(element, true);
    }

    /** @param reset se false NON invoca resetCaption() (v6.3: usato sui connettori dopo il layout). */
    private static void refreshCaption(IDiagramElement element, boolean reset) {
        if (element == null) {
            return;
        }
        try {
            if (reset) {
                invokePublic(element, "resetCaption");
            }
            invokePublic(element, "setShowCaption", Boolean.TRUE);
            invokePublic(element, "setCaptionVisible", Boolean.TRUE);
            Object caption = invokeValue(element, "getCaptionUIModel");
            if (caption != null) {
                invokePublic(caption, "setVisible", Boolean.TRUE);
                invokePublic(caption, "fitSize");
            }
        } catch (RuntimeException ignored) { }
    }

    /** Nomi con cui le varie edizioni dell'Open API espongono il riordino Z (sul diagramma, con l'elemento come argomento). */
    private static final String[] TO_BACK_ON_DIAGRAM = {"moveToBack", "sendToBack", "moveBack", "toBack"};
    private static final String[] TO_FRONT_ON_DIAGRAM = {"moveToFront", "bringToFront", "moveFront", "toFront"};

    private static void sendToBack(IDiagramUIModel diagram, IDiagramElement element) {
        reorder(diagram, element, TO_BACK_ON_DIAGRAM, new String[]{"toBack", "sendToBack", "moveToBack"});
    }

    private static void bringToFront(IDiagramUIModel diagram, IDiagramElement element) {
        reorder(diagram, element, TO_FRONT_ON_DIAGRAM, new String[]{"toFront", "bringToFront", "moveToFront"});
    }

    /** Prova i nomi noti, prima sul diagramma (elemento come argomento), poi sull'elemento stesso; si ferma al primo che l'edizione espone. */
    private static void reorder(IDiagramUIModel diagram, IDiagramElement element, String[] onDiagram, String[] onElement) {
        try {
            for (String name : onDiagram) {
                if (invokePublic(diagram, name, element) != InvocationResult.NOT_FOUND) {
                    return;
                }
            }
            for (String name : onElement) {
                if (invokePublic(element, name) != InvocationResult.NOT_FOUND) {
                    return;
                }
            }
        } catch (RuntimeException ignored) { /* lo Z-order resta quello di creazione: boundary creato per primo = sullo sfondo */ }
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
