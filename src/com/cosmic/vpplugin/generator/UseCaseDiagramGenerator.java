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
 * TUTTI i metodi pubblici vanno invocati sul thread grafico (EDT): l'Open API di VP non e' thread-safe.
 */
public final class UseCaseDiagramGenerator {

    /** Algoritmo di auto-layout lanciato a fine generazione. */
    public enum LayoutStyle {
        /** A livelli (yFiles "Hierarchic"): attori -> use case -> use case inclusi. Default. */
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

    private final DiagramManager diagramManager = ApplicationManager.instance().getDiagramManager();

    private Consumer<String> logSink = message -> { };
    private LayoutStyle layoutStyle = LayoutStyle.HIERARCHICAL;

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
    private boolean generalizationWarned;
    private int captionsMoved;
    /** v7.0 - id dell'IUseCase BASE -> nomi (puliti) dei suoi extension point: servono a dimensionare l'ovale. */
    private final Map<String, Set<String>> extensionPointNamesOf = new HashMap<>();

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

    /** Sceglie l'algoritmo di auto-layout di fine generazione (default {@link LayoutStyle#HIERARCHICAL}). */
    public void setLayoutStyle(LayoutStyle style) {
        this.layoutStyle = (style != null) ? style : LayoutStyle.HIERARCHICAL;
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
        generalizationWarned = false;
        captionsMoved = 0;
        extensionPointNamesOf.clear();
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
            for (String actorId : actorIds) {
                drawActorAssociation(st, model, actorId, ucModel, ucView);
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
                + (generalizationsDrawn > 0 ? ", " + generalizationsDrawn + " generalizzazioni" : "")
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
        String name = model.systemLabel();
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
            sys = IModelElementFactory.instance().createSystem();
            sys.setName(name);
        } else {
            reusedSystems++;
            if (!Objects.equals(sys.getName(), name) && id == null) {
                sys.setName(name);
            }
        }
        globalSystem = sys;
        model.vpSystemId = sys.getId();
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
        final Set<String> relations = new HashSet<>();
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
                }
            }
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

    private void drawActorAssociation(AreaState st, CosmicJsonModel model, String actorId,
                                      IUseCase ucModel, IUseCaseUIModel ucView) {
        Actor actorDto = model.findActor(actorId);
        if (actorDto == null) {
            return;
        }
        String key = CosmicJsonModel.actorKey(actorDto.name);

        // MODEL: l'unico IActor per nome (sessione -> database VP -> nuovo nel package "Actors").
        IActor actorModel = actorModelFor(actorDto);
        actorDto.vpElementId = actorModel.getId();     // tutte le aree che lo usano puntano allo stesso id

        // VIEW: la forma su questo diagramma. La prima in assoluto e' la master view; ogni altra e' ausiliaria.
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

        if (index().hasAssociation(actorModel, ucModel)) {      // v6.0: l'associazione esiste gia' nel DB (rilancio)
            reusedAssociations++;
            return;
        }
        IAssociation associationModel = IModelElementFactory.instance().createAssociation();
        associationModel.setFrom(actorModel);
        associationModel.setTo(ucModel);
        diagramManager.createConnector(
                st.diagram, associationModel, (IDiagramElement) actorView, (IDiagramElement) ucView, null);
    }

    private IActor actorModelFor(Actor actorDto) {
        String key = CosmicJsonModel.actorKey(actorDto.name);
        scanExistingActors();
        IActor actorModel = actorElements.get(key);
        if (actorModel != null) {
            return actorModel;
        }
        actorModel = IModelElementFactory.instance().createActor();
        actorModel.setName(actorDto.name == null ? "Actor" : actorDto.name.trim());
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
            String key = CosmicJsonModel.actorKey(actor.getName());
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
            if (rel.kind == RelationKind.EXTEND && rel.extensionPoint != null && !rel.extensionPoint.isEmpty()) {
                registerExtensionPointName(toModel, rel.extensionPoint);       // serve a dimensionare l'ovale del base (anche al rilancio)
            }
            // La relazione si disegna sul diagramma dell'area del use case di PARTENZA.
            AreaState st = areas.get(useCaseHomeArea.get(rel.fromUcId));

            if (rel.kind == RelationKind.GENERALIZATION) {
                if (index().hasGeneralization(fromModel, toModel)) {
                    reusedRelations++;                            // gia' su VP da una generazione precedente
                    adoptExistingViews(st, rel);
                    continue;
                }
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
                adoptExistingViews(st, rel);
                logSink.accept("<<extend>> " + rel.fromUcId + " -> " + rel.toUcId + ": su VP esiste gia' con la direzione opposta "
                        + "(tipico di v5.x/v6.0). Non lo modifico: per correggerlo elimina l'extend dal modello VP e rilancia l'analisi.");
                continue;
            }
            if (present) {
                reusedRelations++;                                // v6.0: gia' su VP da una generazione precedente
                adoptExistingViews(st, rel);                      // v7.0: una vista ausiliaria v6 (fuori dal boundary) passa dentro il rettangolo blu
                if (!include && rel.extensionPoint != null && !rel.extensionPoint.isEmpty()) {
                    renameExistingExtensionPoint(toModel, rel.extensionPoint);   // v7.0: nome senza il prefisso "Step No. N -"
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
            return;
        }
        // Nel modello COSMIC/UML la freccia <<include>> parte dal base use case verso lo use case incluso.
        IInclude includeModel = IModelElementFactory.instance().createInclude();
        includeModel.setFrom(baseModel);
        includeModel.setTo(includedModel);
        Object connector = diagramManager.createConnector(
                st.diagram, includeModel, (IDiagramElement) baseView, (IDiagramElement) includedView, null);
        if (connector instanceof IDiagramElement) {
            IDiagramElement connEl = (IDiagramElement) connector;
            st.relationConnectors.add(connEl);
            st.connectorLinks.add(new ConnectorLink(connEl, (IDiagramElement) baseView, (IDiagramElement) includedView));
            refreshCaption(connEl);
        }
        if (!(connector instanceof IIncludeUIModel)) {
            logSink.accept("<<include>> " + rel.fromUcId + " -> " + rel.toUcId + ": il connettore creato non e' un IIncludeUIModel.");
        }
    }

    private void drawExtend(AreaState st, PendingRelation rel, IUseCase extensionModel, IUseCase baseModel) {
        IUseCaseUIModel extensionView = viewOf(st, rel.fromUcId);
        IUseCaseUIModel baseView = viewOf(st, rel.toUcId);            // master view o vista ausiliaria
        if (extensionView == null || baseView == null) {
            return;
        }
        // v6.1 - DIREZIONE VERIFICATA SU VP REALE: in IExtend "from" e' lo use case ESTESO (base) e "to" l'ESTENSIONE. La punta
        // della freccia e il compartimento "extension points" cadono su "from": con setFrom(estensione) (v5.x/v6.0) la punta
        // finiva sull'estensione. Qui "from" e' quindi il base, come quando si disegna a mano: primo clic sul base.
        IExtend extendModel = IModelElementFactory.instance().createExtend();
        extendModel.setFrom(baseModel);
        extendModel.setTo(extensionModel);
        if (rel.extensionPoint != null && !rel.extensionPoint.isEmpty()) {
            // v6.4 - l'extension point appartiene allo use case BASE: va agganciato anche li' (compartimento "Extension Points"),
            // non solo all'IExtend, altrimenti resta orfano.
            extendModel.setExtensionPoint(extensionPointOn(baseModel, rel.extensionPoint));
        }
        Object connector = diagramManager.createConnector(
                st.diagram, extendModel, (IDiagramElement) baseView, (IDiagramElement) extensionView, null);
        if (connector instanceof IDiagramElement) {
            IDiagramElement connEl = (IDiagramElement) connector;
            st.relationConnectors.add(connEl);
            st.connectorLinks.add(new ConnectorLink(connEl, (IDiagramElement) baseView, (IDiagramElement) extensionView));
            refreshCaption(connEl);
        }
    }

    /**
     * v7.0 - Generalizzazione UML: la freccia con triangolo vuoto va dal FIGLIO (concreto) al PADRE (astratto). Nel model VP
     * {@code IGeneralization} ha {@code from} = padre (supertipo) e {@code to} = figlio (come {@code IExtend}, dove {@code from} e' il
     * lato della punta). L'orientamento del model non e' verificabile senza VP: se l'edizione non offre {@code createGeneralization}
     * la freccia non si disegna e resta la sola descrizione testuale (con un avviso nel log).
     */
    private void drawGeneralization(AreaState st, PendingRelation rel, IUseCase parentModel, IUseCase childModel) {
        IUseCaseUIModel parentView = viewOf(st, rel.fromUcId);
        IUseCaseUIModel childView = viewOf(st, rel.toUcId);
        if (parentView == null || childView == null) {
            return;
        }
        Object generalization = invokeValue(IModelElementFactory.instance(), "createGeneralization");
        if (!(generalization instanceof IModelElement)) {
            if (!generalizationWarned) {
                generalizationWarned = true;
                logSink.accept("Generalizzazione " + rel.fromUcId + " -> " + rel.toUcId
                        + " NON disegnata: createGeneralization() non disponibile in questa edizione di VP.");
            }
            return;
        }
        try {
            invokePublic(generalization, "setFrom", parentModel);
            invokePublic(generalization, "setTo", childModel);
            diagramManager.createConnector(st.diagram, (IModelElement) generalization,
                    (IDiagramElement) parentView, (IDiagramElement) childView, null);
            generalizationsDrawn++;
        } catch (RuntimeException e) {
            logSink.accept("Generalizzazione " + rel.fromUcId + " -> " + rel.toUcId + " non disegnata (" + e + ").");
        }
    }

    /**
     * v6.4 - L'{@code IExtensionPoint} di nome {@code name} dello use case {@code base}: quello gia' registrato in questa
     * sessione, oppure uno gia' presente sul base (lettura via reflection: {@code toExtensionPointArray} /
     * {@code extensionPointIterator}), altrimenti uno nuovo agganciato al base con {@code addExtensionPoint} (reflection, perche'
     * non c'e' in tutte le edizioni/stub) e, in mancanza, {@code addChild}. Mai due extension point omonimi sullo stesso base.
     */
    private IExtensionPoint extensionPointOn(IUseCase base, String name) {
        String clean = extensionPointLabel(name);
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

    /** Un extension point creato dalle versioni precedenti ("Step No. N - ...") prende il nome pulito, senza crearne un doppione. */
    private void renameExistingExtensionPoint(IUseCase base, String rawName) {
        String clean = extensionPointLabel(rawName);
        IExtensionPoint found = findExtensionPoint(base, clean);
        if (found != null) {
            renameIfLegacy(found, clean);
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

    /** Un extension point omonimo gia' sul base (null se non c'e' o l'API non risponde). Il confronto ignora il prefisso "Step No. N -". */
    private static IExtensionPoint findExtensionPoint(IUseCase base, String name) {
        List<Object> candidates = new ArrayList<>();
        Object array = invokeValue(base, "toExtensionPointArray");
        if (array instanceof Object[]) {
            candidates.addAll(Arrays.asList((Object[]) array));
        } else {
            Object it = invokeValue(base, "extensionPointIterator");
            if (it instanceof Iterator) {
                Iterator<?> iterator = (Iterator<?>) it;
                while (iterator.hasNext()) {
                    candidates.add(iterator.next());
                }
            }
        }
        for (Object o : candidates) {
            if (o instanceof IExtensionPoint) {
                String n = ((IExtensionPoint) o).getName();
                if (n != null && (n.trim().equalsIgnoreCase(name) || extensionPointLabel(n).equalsIgnoreCase(extensionPointLabel(name)))) {
                    return (IExtensionPoint) o;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Auto-layout, Z-order e caption di fine generazione
    // ------------------------------------------------------------------

    /**
     * Apre il diagramma, ingrandisce gli ovali con extension point, esegue l'auto-layout di VP (senza sovrascrivere il boundary se
     * il layout riesce), garantisce lo Z-order dei figli dentro il boundary blu, sposta le etichette dei connettori fuori dagli ovali
     * e rigenera le caption di attori e relazioni.
     *
     * @return nome del meccanismo di layout eseguito, oppure null se nessun layout automatico e' stato eseguito
     */
    private String layoutAndPolishDiagram(AreaState st) {
        try {
            diagramManager.openDiagram(st.diagram);
        } catch (RuntimeException ignored) { }

        // v7.0 - prima del layout: ogni ovale e' abbastanza grande per il proprio testo (nome + extension point), cosi' il layout
        // di VP li distanzia gia' con le dimensioni definitive.
        enlargeForExtensionPoints(st);

        String mode = null;
        if (layoutStyle != LayoutStyle.NONE) {
            mode = runVpLayoutOn(diagramManager, st.diagram, layoutStyle, st.area.label(), logSink);
        }
        if (mode == null) {
            regridInside(st);                                   // nessun layout di VP: la griglia iniziale tiene conto delle nuove dimensioni
        }

        // Se il layout di VP e' andato a buon fine, VP ha gia' dimensionato il contenitore ISystemUIModel
        // attorno ai figli e instradato i connettori. enforceBoundary resta solo come ripiego di sicurezza.
        if (mode == null || hasBrokenGeometry(st)) {
            try {
                enforceBoundary(st);
            } catch (RuntimeException e) {
                logSink.accept("Boundary di '" + st.area.label() + "': riposizionamento non riuscito (" + e + ").");
            }
        }

        // Z-order esplicito: boundary blu sempre sullo sfondo, ovali UC (propri e chiamati da altri package) sempre davanti
        sendToBack(st.diagram, st.boundary);
        for (IUseCaseUIModel ucView : insideViews(st)) {
            bringToFront(st.diagram, ucView);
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
     * Sposta le etichette dei connettori (&lt;&lt;include&gt;&gt;, &lt;&lt;extend&gt;&gt;) che coprono un ovale: la caption nasce a meta' del
     * segmento fra i due centri e, con ovali larghi o vicini, finiva sopra il nome di uno use case. Per ogni caption che si sovrappone
     * a un ovale si cerca, attorno al punto medio, la posizione libera piu' vicina.
     *
     * <p>Best-effort e protetto: le coordinate della caption si usano solo se la lettura e' plausibile (vicina al connettore) e si
     * verifica che lo spostamento sia stato applicato; se l'edizione di VP non espone l'API si lascia la posizione di VP.
     */
    private void separateCaptionsFromUseCases(AreaState st) {
        if (st.connectorLinks.isEmpty()) {
            return;
        }
        List<IUseCaseUIModel> ovals = insideViews(st);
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
            int midX = (link.from.getX() + link.from.getWidth() / 2 + link.to.getX() + link.to.getWidth() / 2) / 2;
            int midY = (link.from.getY() + link.from.getHeight() / 2 + link.to.getY() + link.to.getHeight() / 2) / 2;
            int distance = Math.abs(box[0] + box[2] / 2 - midX) + Math.abs(box[1] + box[3] / 2 - midY);
            if (distance > 600) {
                continue;                                           // coordinate relative o fuori scala: non si interpretano
            }
            if (!collides(box, ovals, taken)) {
                taken.add(box);
                continue;
            }
            int[] free = null;
            outer:
            for (int radius = 14; radius <= 180; radius += 14) {
                for (int[] dir : new int[][]{{0, -1}, {0, 1}, {1, 0}, {-1, 0}, {1, -1}, {-1, -1}, {1, 1}, {-1, 1}}) {
                    int[] cand = {midX - box[2] / 2 + dir[0] * radius, midY - box[3] / 2 + dir[1] * radius, box[2], box[3]};
                    if (!collides(cand, ovals, taken)) {
                        free = cand;
                        break outer;
                    }
                }
            }
            if (free == null) {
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
    }

    private static boolean collides(int[] box, List<IUseCaseUIModel> ovals, List<int[]> taken) {
        for (IUseCaseUIModel o : ovals) {
            if (box[0] < o.getX() + o.getWidth() && box[0] + box[2] > o.getX()
                    && box[1] < o.getY() + o.getHeight() && box[1] + box[3] > o.getY()) {
                return true;
            }
        }
        for (int[] t : taken) {
            if (box[0] < t[0] + t[2] && box[0] + box[2] > t[0] && box[1] < t[1] + t[3] && box[1] + box[3] > t[1]) {
                return true;
            }
        }
        return false;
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
        return width <= 0 || height <= 0 ? null : new int[]{((Number) x).intValue(), ((Number) y).intValue(), width, height};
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

    private static boolean hasBrokenGeometry(AreaState st) {
        List<IUseCaseUIModel> inside = insideViews(st);
        if (inside.isEmpty()) {
            return false;
        }
        int bx = st.boundary.getX();
        int by = st.boundary.getY();
        int bw = st.boundary.getWidth();
        int bh = st.boundary.getHeight();
        if (bw <= 0 || bh <= 0) {
            return true;
        }
        for (IUseCaseUIModel v : inside) {                 // v7.0: TUTTI gli ovali (anche quelli chiamati da altri package) dentro il blu
            if (v.getX() < bx || v.getY() < by
                    || v.getX() + v.getWidth() > bx + bw
                    || v.getY() + v.getHeight() > by + bh) {
                return true;
            }
        }
        for (IActorUIModel a : st.actorViews.values()) {   // gli attori restano FUORI
            if (overlaps(a, bx, by, bw, bh)) {
                return true;
            }
        }
        return false;
    }

    private void enforceBoundary(AreaState st) {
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
        for (IActorUIModel a : st.actorViews.values()) {
            if (overlaps(a, bx, by, bw, bh)) {
                a.setBounds(bx - OUTSIDE_GAP - a.getWidth(), a.getY(), a.getWidth(), a.getHeight());
            }
        }
    }

    private static boolean overlaps(IDiagramElement e, int x, int y, int w, int h) {
        return e.getX() < x + w && e.getX() + e.getWidth() > x
                && e.getY() < y + h && e.getY() + e.getHeight() > y;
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

    private static void sendToBack(IDiagramUIModel diagram, IDiagramElement element) {
        try {
            if (invokePublic(diagram, "moveToBack", element) == InvocationResult.NOT_FOUND) {
                invokePublic(element, "toBack");
            }
        } catch (RuntimeException ignored) { }
    }

    private static void bringToFront(IDiagramUIModel diagram, IDiagramElement element) {
        try {
            if (invokePublic(diagram, "moveToFront", element) == InvocationResult.NOT_FOUND) {
                invokePublic(element, "toFront");
            }
        } catch (RuntimeException ignored) { }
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
