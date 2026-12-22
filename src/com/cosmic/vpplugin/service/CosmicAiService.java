package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.CosmicCalculator.AreaReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.document.ActorCatalog;
import com.cosmic.vpplugin.document.DocumentParserFactory;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.DocumentStructure;
import com.cosmic.vpplugin.document.LlmStructureReader;
import com.cosmic.vpplugin.document.LmStudioStructureClient;
import com.cosmic.vpplugin.document.StructureRecord;
import com.cosmic.vpplugin.document.StructureResult;
import com.cosmic.vpplugin.document.TextAnchor;
import com.cosmic.vpplugin.generator.UseCaseDescription;
import com.cosmic.vpplugin.generator.UseCaseDiagramGenerator;
import com.cosmic.vpplugin.generator.VisualFeedbackApplier;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.listener.CosmicModelChangeListener;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.model.CosmicModelSerializer;
import com.cosmic.vpplugin.persistence.ProjectData;
import com.cosmic.vpplugin.persistence.ProjectModelStore;
import com.cosmic.vpplugin.report.CallLog;
import com.cosmic.vpplugin.report.DiagnosticPackage;
import com.cosmic.vpplugin.report.ReportWorkbook;
import com.cosmic.vpplugin.report.RunRecord;
import com.cosmic.vpplugin.report.Strategy;
import com.cosmic.vpplugin.report.XlsxWriter;
import com.cosmic.vpplugin.document.StructureLlm;
import com.cosmic.vpplugin.settings.CosmicSettings;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.diagram.IDiagramUIModel;
import com.vp.plugin.model.IActor;
import com.vp.plugin.model.IAssociation;
import com.vp.plugin.model.IExtend;
import com.vp.plugin.model.IInclude;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.IUseCase;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Orchestratore del plugin COSMIC AI (v7.0).
 *
 * <h3>Pipeline v8.0 (metodo CosMet con Micro-Loop, riallineata alla misura esperta)</h3>
 * Gli use case si misurano in ordine di dipendenza ({@link UseCaseMeasurer}: prima gli use case inclusi e i padri astratti), uno alla volta:
 * <ol>
 *   <li><b>Ruolo</b> (dalle relazioni del modello, mai dai nomi): CONCRETO (processo funzionale proprio), FRAMMENTO (raggiungibile solo dentro
 *       il flusso di un altro use case: incluso e non punto d'ingresso del suo package, R15) o ASTRATTO (generalizzazione). Frammenti e
 *       astratti non hanno CFP propri e nessuna etichetta di misura.</li>
 *   <li><b>Scenario</b> ({@link ScenarioExpander}): i padri astratti sono ereditati dai figli; i punti di include scritti dentro una frase
 *       diventano righe "Include UC-X".</li>
 *   <li><b>Un processo funzionale per use case</b> (G-1): Split (SYSTEM_SPLIT_UC) e <b>Micro-Loop</b> ({@link CosmicMicroLoop}), una chiamata
 *       LLM per frase. Lo scenario di una sezione che richiama use case ("Book a room") e' un FP sullo use case che lo ospita (G-4).</li>
 *   <li><b>Riuso senza ricalcolo</b> (G-2, {@link IncludedMovements}): ogni use case incluso e' misurato UNA volta e i suoi movimenti sono
 *       inseriti nei chiamanti, dove contano.</li>
 *   <li>{@link CosmicCalculator} somma i CFP: una sola Exit di messaggio per FP e un solo Entry per i campi consecutivi della stessa form
 *       (G-6); nessun'altra deduplica.</li>
 * </ol>
 * Ogni {@code <<extend>>} con il suo extension point e' un processo separato: lo use case che estende si misura nel proprio scenario.
 *
 * <h3>Altre responsabilita'</h3>
 * <ul>
 *   <li>correzione manuale dei data movement con ricalcolo istantaneo ({@link #applyManualEdit});</li>
 *   <li>"Rimisura da VP": Visual Paradigm e' la Source of Truth ({@link #remeasureFromVp}), con lo stesso motore di misura;</li>
 *   <li>persistenza del modello COSMIC nel file .vpp e riconciliazione all'apertura ({@link ProjectModelStore});</li>
 *   <li>configurazione dell'LLM da {@link CosmicSettings} (niente piu' parametri -Dcosmic.llm.*).</li>
 * </ul>
 * v10.0 (fase 2 del refactoring "struttura all'LLM") - La STRUTTURA del documento (use case con id e nome come scritti, attori, include,
 * extend, aree, righe dello scenario) la legge l'LLM con {@link LlmStructureReader}, e il codice la verifica sul testo: nel modello entra
 * solo cio' che ha una prova ritrovata nel documento (SPECIFICA S1-S5). Fino alla v9.4 la leggeva {@code UseCaseChunker} con regole
 * costruite sul modello di tabella di Albergate (P-9.4.2, P-9.4.5). Dopo l'elenco l'utente sceglie l'ambito di misura (SPECIFICA C8).
 * Ogni chiamata contiene un solo use case (in media ~1.300 caratteri): niente piu' "Context Window Exceeded".
 *
 * <h3>Threading</h3>
 * Il thread di lavoro ({@code cosmic-ai-pipeline}) fa solo I/O (parsing, HTTP verso LM Studio). Tutto cio' che tocca Visual Paradigm o
 * Swing (modello, diagrammi, stereotipi, UI) gira sull'Event Dispatch Thread, UN passo alla volta ({@code invokeAndWait}, che da' anche
 * back-pressure); fra due passi l'EDT e' libero di ridisegnare. Il ciclo e le sue vie d'uscita sono in {@link PipelineDriver}.
 * <p>v8.2 (P-8.1.5) - Cosa vede l'utente durante "Analizza":</p>
 * <ol>
 *   <li>al primo use case misurato (prima VP non si tocca, v6.0) il modello riceve TUTTI gli use case del documento e i diagrammi si
 *       disegnano subito in posizione definitiva, uno per task EDT (dalla v7.4 alla v8.1 si disegnavano tutti insieme a fine analisi, in un
 *       solo blocco: pagine vuote per tutta l'analisi);</li>
 *   <li>poi, a ogni use case misurato, la sua forma riceve {@code <<COSMIC FP>>} e {@code {cfp = N}}: nessuna forma si sposta;</li>
 *   <li>a fine analisi (o a un'interruzione) si ridisegnano solo i diagrammi il cui piano e' cambiato con la misura (riga
 *       {@code <<Violation>>}, attore ricavato dalla misura).</li>
 * </ol>
 */
public final class CosmicAiService {

    static {
        // v6.0 - LM Studio (Node/Express) chiude i socket inattivi dopo ~5s, mentre il client HTTP del JDK li tiene in pool
        // per 30s: la richiesta successiva riusava una connessione gia' morta, falliva e il vecchio retry attendeva 5s
        // (GPU ferma 3-7s tra una frase e la successiva). Con un keep-alive piu' corto del server il pool scarta il
        // socket prima. Va impostato PRIMA che il JDK inizializzi il pool (lo legge una volta sola): e' un ripiego
        // "best effort", il caso residuo e' coperto dal retry immediato in callLlmWithRetry.
        if (System.getProperty("jdk.httpclient.keepalive.timeout") == null) {
            System.setProperty("jdk.httpclient.keepalive.timeout", "3");
        }
    }

    private static final CosmicAiService INSTANCE = new CosmicAiService();
    public static CosmicAiService getInstance() { return INSTANCE; }

    // ---- configurazione LLM: tutto da CosmicSettings (tab "Impostazioni"), fotografato all'avvio dell'analisi (cfg()) ----
    /** Rete di sicurezza: uno scenario piu' lungo viene diviso (stesso use case). Albergate: max ~2.700. */
    private static final int MAX_CHUNK_CHARS = 6000;
    /** Dopo N use case consecutivi falliti (LM Studio spento?) l'analisi si interrompe con un messaggio chiaro. */
    private static final int MAX_CONSECUTIVE_FAILURES = 3;

    private static final int PROJECT_WATCHER_INTERVAL_MS = 1500;
    private static final int DIAGRAM_SCOPE_WATCHER_INTERVAL_MS = 800;
    private static final int CHAT_HISTORY_MESSAGES = 16;
    /** Limiti (caratteri) del contesto modello inviato alla chat: sezione aree e totale con l'elenco degli use case. */
    private static final int AREA_CONTEXT_MAX_CHARS = 3500;
    private static final int CONTEXT_MAX_CHARS = 9000;
    /** Dopo l'ultima modifica al modello si aspetta questo tempo prima di scriverlo nel progetto (accorpa i salvataggi). */
    private static final int PERSIST_DEBOUNCE_MS = 1500;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private ExecutorService pipelineExecutor;
    private ExecutorService auxExecutor;
    private volatile Future<?> runningTask;
    /** v10.1.4 (P-10.1.32) - stato dell'analisi, log e chat: i pannelli si agganciano, la pipeline parla solo con questo. */
    private final AnalysisState state = new AnalysisState(new LogStore(), new ChatStore());
    private volatile Thread worker;
    /** Il modello e l'identita' del progetto su cui e' partita l'analisi: nessun passo scrive altrove. */
    private volatile CosmicJsonModel runModel;
    private volatile ProjectIdentity runIdentity;
    private volatile long runStart;
    private volatile String runDocumentSha = "";
    private volatile String runKind = "";
    private final CallLog callLog = new CallLog();
    /** v10.1.4 - Contesto e quantizzazione rilevati prima dell'analisi (0 = non verificabile). */
    private volatile int runContext;
    private volatile String runQuantization = "";
    /** Il client con il proxy delle impostazioni, ricreato solo se il proxy cambia. */
    private HttpClient proxyClient;
    private String proxyClientKey = "";
    /** Progetto a cui appartengono log, chat, storico e scheda in memoria. */
    private ProjectIdentity dataIdentity;
    private int savedLogRevision = -1;
    private int savedChatRevision = -1;
    private final List<RunRecord> history = new ArrayList<>();
    private Strategy strategy = new Strategy();
    private boolean strategyDirty;
    private boolean historyDirty;
    private boolean privacyNoted;

    /** > 0 mentre il plugin stesso crea/modifica elementi VP: i listener di sync ignorano i propri eventi. */
    private final AtomicInteger suppressSync = new AtomicInteger(0);
    private boolean recomputing;
    private int manualUseCaseCounter;

    // ---- v4.0: persistenza nel .vpp ----
    /** Il progetto VP a cui appartiene {@link #currentModel}: il modello non viene mai scritto in un altro progetto. */
    private IProject modelProject;
    /** v6.0 - Identita' LOGICA del progetto a cui appartiene {@link #currentModel} (VP puo' riusare la stessa istanza di IProject). */
    private ProjectIdentity modelIdentity;
    private Timer persistTimer;
    private boolean persistDirty;
    private String lastPersistError;

    private IProject watchedProject;
    /** v6.0 - Identita' logica del progetto osservato dal watcher (il confronto fra riferimenti Java non basta). */
    private ProjectIdentity watchedIdentity;
    private final CosmicModelChangeListener modelChangeListener = new CosmicModelChangeListener();
    private Timer projectWatcherTimer;
    private Timer diagramScopeWatcherTimer;
    private String lastActiveDiagramId;
    /** v6.0 - Contatore di revisione del modello (+1 a ogni modifica/ricarica): evita di ricalcolare lo scope se nulla e' cambiato. */
    private int modelRevision;
    private int publishedRevision = -1;
    private String publishedDiagramName;
    private CosmicReport publishedReport;
    private CosmicAnalysisListener publishedUi;

    // ---- stato dell'analisi corrente (scritto/letto SOLO sull'EDT, tranne i riferimenti volatile) ----
    private volatile CosmicJsonModel currentModel;
    private volatile CosmicReport lastReport;
    private volatile List<UseCaseChunk> lastChunks = Collections.emptyList();
    /** v8.0 (G-4) - Scenari propri delle sezioni (package) da misurare come FP sullo use case che li ospita (persistiti nel sidecar). */
    private volatile List<UseCaseChunk.SectionScenario> lastSectionScenarios = Collections.emptyList();
    /** v7.1 - Attori del documento (nomi canonici + gerarchia di specializzazione) dell'ULTIMO documento analizzato; null se non c'e' (modello caricato da file). */
    private volatile ActorCatalog lastActorCatalog;
    /** v10.0 - Registrazione della lettura della struttura (testo, prove, segnalazioni, ambito): sidecar e validazione; null nei file < 10.0. */
    private volatile StructureRecord lastStructure;
    /** v10.0 - Struttura appena letta, in attesa dell'avvio della sessione (beginSession la rende {@link #lastStructure}). */
    private volatile StructureRecord pendingStructure;
    private UseCaseDiagramGenerator activeGenerator;
    private Set<String> knownUseCaseIds = new HashSet<>();


    private CosmicAiService() {
        // P-10.1.39: vale anche per le modifiche a mano fatte prima della prima analisi dopo un riavvio di VP
        VisualFeedbackApplier.setShowCfpLabels(CosmicSettings.load().is(CosmicSettings.CFP_LABELS));
        modelChangeListener.setOnModelAdded(this::handleModelElementAdded);
        modelChangeListener.setOnModelRemoved(this::handleModelElementRemoved);
        modelChangeListener.setOnElementPropertyChanged(this::handleElementPropertyChanged);
        modelChangeListener.setOnIncludeChanged(this::handleIncludeChanged);
        modelChangeListener.setOnExtendChanged(this::handleExtendChanged);
        modelChangeListener.setOnProjectNewed(this::handleProjectNewed);
        modelChangeListener.setOnProjectAfterOpened(this::handleProjectAfterOpened);
        modelChangeListener.setOnProjectPreSave(this::handleProjectPreSave);
        modelChangeListener.setOnProjectSaved(this::handleProjectSaved);
    }

    // ======================================================================
    // Ciclo di vita
    // ======================================================================

    public void start() {
        ensureExecutors();
        persistTimer = new Timer(PERSIST_DEBOUNCE_MS, e -> flushPersistence());
        persistTimer.setRepeats(false);
        startProjectWatcher();
        startDiagramScopeWatcher();
    }

    public void stop() {
        cancelAnalysis();
        runOnEdt(this::flushPersistence);       // ultimo salvataggio del modello nel progetto
        if (persistTimer != null) { persistTimer.stop(); persistTimer = null; }
        if (projectWatcherTimer != null) { projectWatcherTimer.stop(); projectWatcherTimer = null; }
        if (diagramScopeWatcherTimer != null) { diagramScopeWatcherTimer.stop(); diagramScopeWatcherTimer = null; }
        detachModelChangeListener();
        synchronized (this) {
            if (pipelineExecutor != null) { pipelineExecutor.shutdownNow(); pipelineExecutor = null; }
            if (auxExecutor != null) { auxExecutor.shutdownNow(); auxExecutor = null; }
        }
    }

    private synchronized void ensureExecutors() {
        if (pipelineExecutor == null) {
            pipelineExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "cosmic-ai-pipeline");
                t.setDaemon(true);
                return t;
            });
        }
        if (auxExecutor == null) {
            auxExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "cosmic-ai-aux");
                t.setDaemon(true);
                return t;
            });
        }
    }

    /** Il pannello appena aperto: riceve stato, log, chat e, se c'e', il modello. */
    public void attach(CosmicAnalysisListener panel) {
        runOnEdt(() -> {
            state.attach(panel);
            CosmicJsonModel model = currentModel;
            CosmicReport report = lastReport;
            if (model != null && report != null && (!state.isRunning() || model == runModel)) {
                panel.onAnalysisCompleted(model, report);
            } else if (model == null && !state.isRunning()) {
                panel.onModelCleared();            // v6.0: nessun modello per il progetto attivo: mai mostrare uno stato vecchio
            }
            publishCurrentScope(true);
        });
    }

    public void detach(CosmicAnalysisListener panel) { state.detach(panel); }

    private CosmicAnalysisListener uiListener() { return state; }

    public boolean isAnalysisRunning() { return state.isRunning(); }

    /**
     * Interrompe l'analisi in corso (la misura si ferma al prossimo controllo; un passo gia' in corso sull'EDT finisce). v8.2: i diagrammi,
     * gia' disegnati dal documento, restano; gli use case gia' misurati restano con la loro misura (nel modello, sulla forma e nel
     * progetto); quelli non raggiunti restano nel modello e nei diagrammi senza misura. La sessione si chiude come una fine normale
     * ({@code finishSession}), e il riepilogo nel log elenca gli use case non raggiunti. Un secondo clic non fa niente.
     */
    public void cancelAnalysis() {
        if (!state.requestCancel()) return;
        Thread t = worker;
        if (t != null) t.interrupt();
    }

    /** Il lavoro di una analisi sul thread della pipeline: l'interruzione si consegna al thread, anche se arriva prima che parta. */
    private interface RunBody {
        void run() throws Exception;
    }

    private void submitRun(RunBody body) {
        runningTask = pipelineExecutor.submit(() -> {
            Thread.interrupted();                  // un'interruzione rimasta dall'analisi precedente
            worker = Thread.currentThread();
            try {
                checkCancelled();
                body.run();
            } catch (Throwable ex) {
                failRun(ex);
            } finally {
                worker = null;
            }
        });
    }

    // ======================================================================
    // Watcher di progetto e di diagramma
    // ======================================================================

    private void startProjectWatcher() {
        projectWatcherTimer = new Timer(PROJECT_WATCHER_INTERVAL_MS, e -> checkProjectChange());
        projectWatcherTimer.setRepeats(true);
        projectWatcherTimer.start();
    }

    /**
     * v6.0 - Un giro del watcher (EDT). Il progetto si riconosce dall'identita' LOGICA ({@link ProjectIdentity}), non
     * dal riferimento Java: VP riusa spesso la stessa istanza di {@code IProject} ricaricandone il contenuto. Cosi':
     * <ul>
     *   <li>progetto chiuso ({@code getProject() == null}) -> lo stato in memoria si azzera e la UI viene svuotata;</li>
     *   <li>progetto diverso (o stessa istanza con contenuto diverso) -> listener riagganciati, vecchio stato azzerato e
     *       modello del nuovo progetto ripristinato dal suo sidecar;</li>
     *   <li>mentre un'analisi e' in corso il cambio di progetto la annulla (apparteneva al progetto precedente) e il
     *       cambio viene gestito al giro successivo, a run finita.</li>
     * </ul>
     */
    void checkProjectChange() {
        IProject currentProject = ApplicationManager.instance().getProjectManager().getProject();
        if (currentProject == null) {
            if (watchedProject != null || watchedIdentity != null) {
                detachModelChangeListener();
            }
            if (currentModel != null || modelIdentity != null) {
                if (state.isRunning()) {            // l'analisi apparteneva al progetto che e' stato chiuso
                    cancelAnalysis();
                    return;
                }
                log("Progetto chiuso: azzero il modello COSMIC in memoria.");
                clearModelState();
            }
            return;
        }
        ProjectIdentity identity = ProjectIdentity.of(currentProject);
        boolean sameLogical = ProjectIdentity.same(watchedIdentity, identity);
        if (sameLogical && currentProject == watchedProject) {
            watchedIdentity = identity;                  // adotta un eventuale nuovo percorso (primo salvataggio / Salva con nome)
            return;
        }
        if (state.isRunning()) {
            if (!sameLogical) cancelAnalysis();          // altro progetto: la run non ha piu' senso
            return;
        }
        if (!sameLogical && watchedIdentity != null) {
            log("Cambio progetto rilevato: " + watchedIdentity + " -> " + identity);
        }
        bindProject(currentProject);
        loadPersistedModel(currentProject, false);       // v4.0: ripopola l'albero dal .vpp (azzerando il vecchio stato se serve)
    }

    /** Aggancia listener di progetto e di elemento al progetto indicato (staccando prima quelli del precedente). */
    private void bindProject(IProject project) {
        if (watchedProject != project || watchedIdentity == null) {
            detachModelChangeListener();
            attachModelChangeListener(project);
        }
        watchedIdentity = ProjectIdentity.of(project);
    }

    private void startDiagramScopeWatcher() {
        diagramScopeWatcherTimer = new Timer(DIAGRAM_SCOPE_WATCHER_INTERVAL_MS, e -> {
            if (currentModel == null) return;
            publishCurrentScope();
        });
        diagramScopeWatcherTimer.setRepeats(true);
        diagramScopeWatcherTimer.start();
    }

    private void attachModelChangeListener(IProject project) {
        try {
            project.addProjectListener(modelChangeListener);
            project.addProjectDiagramListener(modelChangeListener);
            project.addProjectModelListener(modelChangeListener);
            watchedProject = project;
            watchedIdentity = ProjectIdentity.of(project);
            // v6.0 - alla riapertura di un .vpp salvato modelAdded non scatta per gli elementi gia' presenti: i rename sul
            // canvas si intercettano solo agganciando il PropertyChangeListener a tutti gli IUseCase/IActor esistenti.
            modelChangeListener.attachToExistingElements(project);
        } catch (Exception ex) {
            System.out.println("[COSMIC AI] Listener err: " + ex);
        }
    }

    private void detachModelChangeListener() {
        modelChangeListener.detachAllPropertyListeners();
        watchedIdentity = null;
        if (watchedProject == null) return;
        try {
            watchedProject.removeProjectListener(modelChangeListener);
            watchedProject.removeProjectDiagramListener(modelChangeListener);
            watchedProject.removeProjectModelListener(modelChangeListener);
        } catch (Exception ignored) { }
        watchedProject = null;
    }

    private void log(String message) {
        runOnEdt(() -> state.onLog(message));
    }

    // ======================================================================
    // API pubblica: analisi
    // ======================================================================

    public void analyzeDocument(File file) {
        if (file == null || !file.isFile()) {
            log(Msg.get("log.noFile"));
            return;
        }
        if (!beginRun(false, "analisi di " + file.getName())) return;
        state.onLog(Msg.get("log.extracting", file.getName()));
        final String projectName = stripExtension(file.getName());
        submitRun(() -> {
            String text = DocumentParserFactory.extractText(file);
            postLog(state, Msg.get("log.extracted", text.length()));
            runPipeline(text, projectName, state);
        });
    }

    /**
     * P-10.1.37 - Il lettore della struttura ritenta gia' ogni richiesta una volta (tag "..._retry1"): qui si ritentano solo gli errori di
     * rete del primo tentativo. Un timeout non si ritenta qui, perche' ognuno dura almeno {@link #STRUCTURE_MIN_TIMEOUT_SEC} secondi; il
     * timeout di connessione invece e' breve e si ritenta.
     */
    static boolean retryStructure(Exception e, String tag, int attempt, int attempts) {
        boolean readTimeout = e.getCause() instanceof java.net.http.HttpTimeoutException
                && !(e.getCause() instanceof java.net.http.HttpConnectTimeoutException);
        return attempt < attempts && !readTimeout && !tag.contains("_retry");
    }

    /** La fotografia dell'analisi in corso, altrimenti le impostazioni salvate adesso. */
    private CosmicSettings.Snapshot cfg() {
        CosmicSettings.Snapshot run = state.runSettings();
        return run != null ? run : CosmicSettings.load();
    }

    private boolean beginRun(boolean incremental, String title) {
        CosmicSettings.Snapshot settings = CosmicSettings.load();
        if (!state.isRunning()) state.logs().setMaxSessions(settings.getInt(CosmicSettings.KEPT_RUNS));
        if (!state.tryBegin(incremental, title + " (" + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date()) + ")")) {
            return false;
        }
        state.setRunSettings(settings);
        ensureExecutors();
        applyRunSettings(settings);
        callLog.clear(settings.is(CosmicSettings.RECORD_CALLS));
        runContext = 0;
        runQuantization = "";
        runModel = null;
        runKind = Msg.get(incremental ? "run.remeasure" : "run.analysis");
        runDocumentSha = "";
        runStart = System.currentTimeMillis();
        runIdentity = ProjectIdentity.of(ApplicationManager.instance().getProjectManager().getProject());
        return true;
    }

    /**
     * Errore PRIMA della sessione (lettura del documento, LLM irraggiungibile) o della Rimisura: nulla da chiudere. v8.2: un errore imprevisto
     * DOPO l'avvio della sessione non arriva qui, lo cattura {@link PipelineDriver} e la sessione si chiude con {@code finishSession}.
     */
    private void failRun(Throwable ex) {
        Thread.interrupted(); // se il thread era stato interrotto dall'annullamento, non bloccare le notifiche
        SwingUtilities.invokeLater(() -> {
            if (state.isCancelRequested() || ex instanceof AnalysisCancelled || ex instanceof InterruptedException) {
                state.onLog(Msg.get("log.cancelled"));
            } else {
                state.onAnalysisFailed(ex);
            }
            state.onBusyStateChanged(false);
            restoreModelOnUi(state);
            persistAfterRun();
        });
    }

    /**
     * v6.0 - All'avvio di una nuova analisi la UI azzera l'albero; se la run termina senza aver toccato il modello
     * (LLM irraggiungibile, annullamento...) si ripubblica quello che c'era prima, cosi' la finestra non resta vuota
     * mentre il modello e il .cosmic.json sono intatti. Solo EDT.
     */
    private void restoreModelOnUi(CosmicAnalysisListener ui) {
        CosmicJsonModel model = currentModel;
        CosmicReport report = lastReport;
        if (ui != null && model != null && report != null) ui.onAnalysisCompleted(model, report);
        publishCurrentScope(true);
    }

    /** Eccezione interna di annullamento (non e' un errore da mostrare). */
    private static final class AnalysisCancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;
        AnalysisCancelled() { super("annullata", null, false, false); }
    }

    private void checkCancelled() {
        if (state.isCancelRequested() || Thread.currentThread().isInterrupted()) throw new AnalysisCancelled();
    }

    // ----------------------------------------------------------------------
    // Il loop principale (thread di lavoro)
    // ----------------------------------------------------------------------

    /** v10.1.1 (P-10.1.3): tempo passato dall'utente sul dialogo dell'ambito nell'ultima analisi, riportato a parte nei tempi. */
    private volatile long scopeWaitMs;

    private void runPipeline(String text, String projectName, CosmicAnalysisListener ui) throws Exception {
        final long t0 = System.currentTimeMillis();
        scopeWaitMs = 0;
        runDocumentSha = CallLog.sha(text);

        // --- v6.0: se l'LLM locale e' spento NON si inizia nulla (ne' sessione, ne' diagrammi, ne' .cosmic.json) ---
        // v10.0: il controllo viene PRIMA della lettura della struttura, che dalla v10.0 usa l'LLM
        String unreachable = preflightLlm();
        if (unreachable != null) throw new LlmUnreachableException(unreachable);
        checkHealth(ui);

        // --- v10.0 (fase 2 del refactoring): la struttura del documento la legge l'LLM (LlmStructureReader), il codice la verifica sul testo ---
        final Set<Integer> chosen = new HashSet<>();
        final int[] listedCount = {0};
        StructureResult read = readStructure(text, ui, listed -> {
            listedCount[0] = listed.size();
            Set<Integer> sel = askMeasurementScope(ui, listed);
            if (sel == null) throw new AnalysisCancelled();
            chosen.addAll(sel);
        });
        DocumentStructure chunking = read.chunking;
        final List<UseCaseChunk> chunks = chunking.chunks;
        if (chunks.isEmpty()) throw new IOException("Nessun use case individuato nel documento.");
        Set<String> outOfScope = new LinkedHashSet<>();
        if (listedCount[0] == chunks.size()) {
            for (int i = 0; i < chunks.size(); i++) if (!chosen.contains(i)) outOfScope.add(chunks.get(i).id);
        }
        // diventa la struttura del progetto solo all'avvio della sessione (beginSession): se l'analisi si ferma prima, modello e sidecar restano
        pendingStructure = StructureRecord.of(read, text, outOfScope);

        final int total = chunks.size();
        scopeWaitMs = Math.round(read.scopeWaitSeconds * 1000);
        postLog(ui, "Struttura letta dall'LLM: " + total + " use case in " + formatDuration(Math.round(read.seconds * 1000)) + " ("
                + read.llmCalls + " chiamate; passo 1 " + Math.round(read.pass1Seconds) + " s"
                + (scopeWaitMs > 0 ? "; in piu' " + formatDuration(scopeWaitMs) + " sul dialogo dell'ambito di misura" : "") + ").");
        if (!outOfScope.isEmpty()) {
            postLog(ui, "Ambito di misura scelto: " + (total - outOfScope.size()) + " use case su " + total + "; fuori ambito (nel modello e nei "
                    + "diagrammi, senza misura): " + outOfScope + ".");
        }
        int declaredExtensions = 0;
        for (UseCaseChunk c : chunks) declaredExtensions += c.extendsRefs.size();
        if (declaredExtensions > 0) postLog(ui, "Relazioni <<extend>> del documento: " + declaredExtensions + ".");
        logStructureFindings(ui, read);
        lastActorCatalog = chunking.actors;
        if (chunking.actors.hasHierarchy()) {
            StringBuilder h = new StringBuilder();
            for (String[] e : chunking.actors.edges()) h.append(h.length() == 0 ? "" : "; ").append(e[0]).append(" -> ").append(e[1]);
            postLog(ui, "Generalizzazione di attori riconosciuta (figlio -> genitore): " + h + ".");
        }

        // v7.0 - il motore decide COME misurare ogni use case (processi funzionali multipli, include di frammenti, generalizzazione) e
        // risolve le dipendenze in profondita': gli use case inclusi / i padri astratti si misurano PRIMA di chi li usa, ma gli use
        // case vengono scritti su VP nell'ordine del documento, come prima.
        final MeasureProgress progress = new MeasureProgress(ui, total);
        lastSectionScenarios = new ArrayList<>(chunking.sectionScenarios);
        final UseCaseMeasurer measurer = newMeasurer(chunks, progress);
        final long tMeasure = System.currentTimeMillis();          // v10.0: la stima del tempo residuo non conta la lettura della struttura

        // v8.2 (P-8.1.5) - il ciclo e tutte le sue vie d'uscita sono in PipelineDriver (testato senza VP); qui solo i passi
        final int[] diagramCount = {0};
        final int[] index = {0};
        PipelineDriver.Result result = PipelineDriver.run(chunks, MAX_CONSECUTIVE_FAILURES, new PipelineDriver.Steps() {
            @Override public UseCaseMeasurer.Outcome measure(UseCaseChunk chunk) throws Exception {
                int i = index[0]++;
                progress.begin(i, estimate(tMeasure, i, total));
                if (outOfScope.contains(chunk.id)) {
                    // v10.0 (SPECIFICA C8): fuori dall'ambito scelto dall'utente; resta nel modello e nei diagrammi senza misura propria
                    UseCaseMeasurer.Outcome o = new UseCaseMeasurer.Outcome(chunk);
                    UseCaseMeasurer.Role role = measurer.structuralRole(chunk.id);
                    if (role != null) o.role = role;
                    o.outOfScope = true;
                    o.notes.add("Fuori dall'ambito di misura scelto dall'utente: non misurato (SPECIFICA C8).");
                    return o;
                }
                progress.onStage(chunk, "Step 1/2: split");
                return measurer.measure(chunk.id);
            }
            @Override public UseCaseMeasurer.Role structuralRole(UseCaseChunk chunk) { return measurer.structuralRole(chunk.id); }
            @Override public boolean isCancellation(Throwable t) { return t instanceof AnalysisCancelled || t instanceof InterruptedException; }
            @Override public void checkCancelled() {
                CosmicAiService.this.checkCancelled();
                healthGate();                               // v10.1.4: modello tolto o ricaricato con meno contesto = ci si ferma
            }
            @Override public void beginSession() throws Exception {
                onEdtAndWait(() -> diagramCount[0] = CosmicAiService.this.beginSession(projectName, chunks, measurer, ui));
            }
            @Override public int diagramCount() { return diagramCount[0]; }
            @Override public void drawDiagram(int i) throws Exception {
                postProgress(ui, 0, total, "Disegno del diagramma " + (i + 1) + "/" + diagramCount[0] + " (dal documento)...");
                onEdtAndWait(() -> drawSessionDiagram(i));
            }
            @Override public void completeDrawing() throws Exception { onEdtAndWait(CosmicAiService.this::completeSessionDrawing); }
            @Override public void commit(UseCaseChunk chunk, UseCaseMeasurer.Outcome o, int processed, int tot) throws Exception {
                onEdtAndWait(() -> commitUseCase(chunk, o, processed, tot, ui));
            }
            @Override public void log(String message) { postLog(ui, message); }
        });
        Thread.interrupted();             // l'annullamento puo' aver interrotto il thread: le notifiche seguenti non devono fallire

        // --- Nessun use case misurato: niente da scrivere. Modello in memoria, diagrammi VP e dati salvati restano com'erano ---
        if (!result.sessionStarted) {
            SwingUtilities.invokeLater(() -> finishWithoutSession(ui, result.cancelled, result.reason, t0));
            return;
        }

        // --- Chiusura: la STESSA per ogni via d'uscita con la sessione avviata (non bloccante: invokeLater) ---
        SwingUtilities.invokeLater(() -> finishSession(ui, result, total, t0));
    }

    // ----------------------------------------------------------------------
    // v10.0 - Lettura della struttura con l'LLM (fase 2 del refactoring)
    // ----------------------------------------------------------------------

    /** Ragionamento della lettura della struttura: "medium" (P-9.4.10: "low" rinuncia sui documenti lunghi, "high" esaurisce i token). */
    static final String STRUCTURE_REASONING = "medium";
    /** Il passo 1 legge il documento intero in una chiamata (Albergate: 1-2 minuti, fino a ~11 con i passi 2): mai meno di 30 minuti. */
    static final int STRUCTURE_MIN_TIMEOUT_SEC = 1800;

    /**
     * Legge la struttura del documento con {@link LlmStructureReader} (thread di lavoro). Client proprio, con endpoint, modello e chiave della
     * tab Impostazioni ma parametri suoi (ragionamento "medium", temperatura 0, uscita vincolata da uno schema JSON): la misura resta con il suo
     * client e i suoi parametri. Durante la lettura la UI riceve l'avanzamento ogni secondo (il passo 1 e' una sola chiamata lunga).
     */
    private StructureResult readStructure(String text, CosmicAnalysisListener ui, LlmStructureReader.ListingHook hook) throws Exception {
        CosmicSettings.Snapshot cfg = cfg();
        LmStudioStructureClient client = new LmStudioStructureClient(cfg.endpointUrl, cfg.modelName, STRUCTURE_REASONING,
                Math.max(cfg.timeoutSec, STRUCTURE_MIN_TIMEOUT_SEC), cfg.hasApiKey() ? cfg.apiKey.trim() : null, cfg.proxySelector());
        final String path = requestPath(cfg.endpointUrl);
        final int attempts = cfg.getInt(CosmicSettings.ATTEMPTS);
        final long waitMs = cfg.getInt(CosmicSettings.RETRY_WAIT) * 1000L;
        // v10.1.4 - le chiamate della struttura si registrano (manifest, pacchetto di diagnosi); dopo "Interrompi" non ne parte nessuna.
        // Si ritentano qui solo gli errori di trasporto; una risposta non valida la ritenta il lettore, come prima.
        StructureLlm recorded = (system, user, schema, maxTokens, tag) -> {
            for (int attempt = 1; ; attempt++) {
                if (state.isRunning()) checkCancelled();
                long started = System.currentTimeMillis();
                try {
                    StructureLlm.Reply reply = client.call(system, user, schema, maxTokens, tag);
                    logCall(cfg, callLog.add("struttura", path, client.requestBody(system, user, schema, maxTokens), 200, reply.raw,
                            System.currentTimeMillis() - started));
                    return reply;
                } catch (LmStudioStructureClient.TransportException e) {
                    if (!retryStructure(e, tag, attempt, attempts)) throw e;
                    long wait = waitMs << (attempt - 1);
                    llmLog(Msg.get("llm.retry", attempt, attempts, describe(e), wait / 1000));
                    sleepUnlessCancelled(wait);
                }
            }
        };
        LlmStructureReader.Options options = new LlmStructureReader.Options();
        options.parallel = Integer.parseInt(cfg.effective(CosmicSettings.PARALLEL));
        LlmStructureReader reader = new LlmStructureReader(recorded, options, m -> {
            if (ui != null && !m.matches("^Passo 2: \\d+/\\d+ .*")) postLog(ui, "Struttura: " + m);
        });
        final long[] stageStart = {System.currentTimeMillis()};
        final Object[] stage = {"Lettura della struttura del documento con l'LLM", 0, 0};
        reader.setProgress((d, done, total) -> {
            synchronized (stage) {
                if (!d.equals(stage[0])) stageStart[0] = System.currentTimeMillis();
                stage[0] = d;
                stage[1] = done;
                stage[2] = total;
            }
        });
        reader.setListingHook(hook);
        Timer[] ticker = new Timer[1];
        if (ui != null) {
            final long t0 = System.currentTimeMillis();
            SwingUtilities.invokeLater(() -> {
                ticker[0] = new Timer(1000, e -> {
                    String d;
                    int done, total;
                    long since;
                    synchronized (stage) {
                        d = (String) stage[0];
                        done = (Integer) stage[1];
                        total = (Integer) stage[2];
                        since = stageStart[0];
                    }
                    ui.onStructureProgress(d, done, total, (System.currentTimeMillis() - since) / 1000, (System.currentTimeMillis() - t0) / 1000);
                });
                ticker[0].setRepeats(true);
                ticker[0].start();
            });
        }
        try {
            return reader.read(text);
        } finally {
            SwingUtilities.invokeLater(() -> {
                if (ticker[0] != null) ticker[0].stop();
            });
        }
    }

    /**
     * v10.0 (SPECIFICA C8) - L'ambito di misura lo sceglie l'utente dopo il passo 1: la UI mostra gli use case letti (per sezione) e restituisce
     * le posizioni da misurare; null = l'utente ha annullato. Il plugin non lo deduce. Senza UI: tutti.
     */
    private Set<Integer> askMeasurementScope(CosmicAnalysisListener ui, List<LlmStructureReader.ListedUseCase> listed) throws Exception {
        Set<Integer> all = new LinkedHashSet<>();
        for (LlmStructureReader.ListedUseCase u : listed) all.add(u.position);
        if (ui == null) return all;
        state.setPhase("scelta dell'ambito di misura");
        if (state.panel() == null) {
            SwingUtilities.invokeLater(() -> ApplicationManager.instance().getViewManager().showMessage(
                    Msg.get("log.scopeReopen")));
        }
        CosmicAnalysisListener panel = state.awaitPanel(() -> Thread.currentThread().isInterrupted());
        if (panel == null) return null;
        final Object[] out = {all};
        onEdtAndWait(() -> out[0] = panel.chooseMeasurementScope(listed));
        @SuppressWarnings("unchecked") Set<Integer> chosen = (Set<Integer>) out[0];
        return chosen;
    }

    /** v10.0 - Le segnalazioni della lettura nel log: un riepilogo per codice, poi una riga ciascuna (difetti del documento, verifiche). */
    private void logStructureFindings(CosmicAnalysisListener ui, StructureResult read) {
        if (read.findings.isEmpty()) return;
        Map<String, Integer> byCode = new java.util.TreeMap<>();
        for (StructureResult.Finding f : read.findings) byCode.merge(f.code, 1, Integer::sum);
        postLog(ui, "Segnalazioni della lettura della struttura (" + read.findings.size() + ", anche in \"Valida modello vs requisiti\"): " + byCode + ".");
        for (StructureResult.Finding f : read.findings) postLog(ui, "ATTENZIONE: " + f);
    }

    /** L'endpoint dell'LLM rifiuta le connessioni: si e' fermato prima di toccare qualunque cosa. */
    private static final class LlmUnreachableException extends IOException {
        private static final long serialVersionUID = 1L;
        LlmUnreachableException(String message) { super(message); }
    }

    /**
     * v6.0 - Verifica PRIMA di iniziare che il server dell'LLM locale accetti connessioni (solo una connessione TCP,
     * nessuna richiesta HTTP). Fallisce SOLO per "connection refused" su un host locale (LM Studio non avviato): con host
     * remoti, proxy, timeout o DNS lenti non si e' sicuri e si prosegue (ci pensa la sessione "lazy").
     *
     * @return il messaggio d'errore se l'LLM e' certamente irraggiungibile, altrimenti null
     */
    private String preflightLlm() {
        CosmicSettings.Snapshot cfg = cfg();
        if ("manual".equals(cfg.get(CosmicSettings.PROXY_MODE))) return null;
        URI uri;
        try {
            uri = URI.create(cfg.endpointUrl);
        } catch (IllegalArgumentException e) {
            return null;                                  // URL non valido: lo segnalera' la prima richiesta
        }
        String host = uri.getHost();
        if (host == null || !isLoopback(host)) return null;
        int port = uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 3000);
            return null;
        } catch (ConnectException e) {
            return Msg.get("health.unreachable", host + ":" + port) + " " + Msg.get("health.noChange");
        } catch (IOException | RuntimeException e) {
            return null;                                  // timeout/DNS/altro: non decisivo
        }
    }

    private static boolean isLoopback(String host) {
        String h = host.toLowerCase();
        return h.equals("localhost") || h.equals("::1") || h.equals("[::1]") || h.startsWith("127.");
    }

    /**
     * v6.0 - Fine di una run in cui NESSUN use case e' stato misurato: non c'e' sessione da chiudere. Nulla e' stato
     * scritto (modello, VP, sidecar); si ripubblica il modello precedente sulla UI e si segnala il motivo. Solo EDT.
     */
    private void finishWithoutSession(CosmicAnalysisListener ui, boolean cancelled, String reason, long t0) {
        try {
            ui.onBusyStateChanged(false);
            if (cancelled) {
                ui.onLog("Analisi interrotta dall'utente prima del primo use case misurato: nessuna modifica a modello, VP e dati salvati nel progetto.");
            } else {
                String msg = "Analisi non eseguita: " + reason + ". Modello, diagrammi di VP e dati salvati nel progetto NON sono stati "
                        + "modificati (" + formatDuration(System.currentTimeMillis() - t0) + ").";
                ui.onLog(msg);
                ui.onAnalysisFailed(new IOException(reason));
            }
            restoreModelOnUi(ui);
            persistAfterRun();
        } catch (Exception e) {
            ui.onBusyStateChanged(false);
            ui.onAnalysisFailed(e);
        }
    }

    private static String estimate(long t0, int done, int total) {
        if (done == 0) return "";
        long avg = (System.currentTimeMillis() - t0) / done;
        return "  (~" + formatDuration(avg * (total - done)) + " rimanenti)";
    }

    private static String formatDuration(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s >= 3600) return (s / 3600) + "h " + ((s % 3600) / 60) + "min";
        if (s >= 60) return (s / 60) + "min " + (s % 60) + "s";
        return s + "s";
    }

    // ----------------------------------------------------------------------
    // Misura di un singolo use case: Step 1 (Split) + Step 2 (Measure)
    // ----------------------------------------------------------------------

    /** Avanzamento del motore di misura sulla UI (thread di lavoro): etichetta "UC i/N [id] nome - fase" + stima del tempo. */
    private final class MeasureProgress implements UseCaseMeasurer.Hooks {
        private final CosmicAnalysisListener ui;
        private final int total;
        private volatile int done;
        private volatile String eta = "";

        MeasureProgress(CosmicAnalysisListener ui, int total) {
            this.ui = ui;
            this.total = total;
        }

        void begin(int doneBefore, String etaText) {
            this.done = doneBefore;
            this.eta = etaText == null ? "" : etaText;
        }

        private String label(UseCaseChunk chunk) {
            return "UC " + chunk.index + "/" + total + " [" + chunk.id + "] " + chunk.name;
        }

        @Override public void onStage(UseCaseChunk chunk, String stage) {
            postProgress(ui, done, total, label(chunk) + " - " + stage + eta);
        }

        @Override public void onSentence(UseCaseChunk chunk, int index, int count, String sentence, String stage) {
            postProgress(ui, done, total, label(chunk) + " - " + stage + ": frase " + index + "/" + count + eta);
        }

        @Override public void onLog(UseCaseChunk chunk, String message) {
            postLog(ui, "[" + chunk.id + "] " + message);
        }

        @Override public void checkCancelled() {
            CosmicAiService.this.checkCancelled();
        }
    }

    /** Il motore di misura (vedi {@link UseCaseMeasurer}) collegato all'LLM e allo Step 1 (Split) di questo servizio. */
    private UseCaseMeasurer newMeasurer(List<UseCaseChunk> chunks, UseCaseMeasurer.Hooks hooks) {
        // v10.1 (fase 3) - la misura passa lo schema JSON della risposta attesa; lo usa solo se MeasureConfig lo chiede
        CosmicMicroLoop.LlmCall measureCall = new CosmicMicroLoop.LlmCall() {
            @Override public String call(String systemPrompt, String userPrompt) throws IOException, InterruptedException {
                return callLlmWithRetry(systemPrompt, userPrompt, null);
            }
            @Override public String call(String systemPrompt, String userPrompt, String jsonSchema) throws IOException, InterruptedException {
                return callLlmWithRetry(systemPrompt, userPrompt, jsonSchema);
            }
        };
        return new UseCaseMeasurer(chunks, lastSectionScenarios, measureCall, this::splitScenarioPart, hooks, MAX_CHUNK_CHARS);
    }

    /**
     * Step 1 (Split): SYSTEM_SPLIT_UC + USER_SPLIT su una parte di scenario. Restituisce {testo diviso, scenario ripulito}; con uno Split
     * vuoto i due coincidono (stesso riferimento), cosi' lo Step 2 ripiega sullo scenario originale.
     */
    private String[] splitScenarioPart(String part) throws IOException, InterruptedException {
        // v6.2 - anche lo scenario ORIGINALE va ripulito: e' il ripiego del micro-loop quando lo Split ha meno frasi, e se
        // contiene "**MAIN SCENARIO**" (descrizione scritta a mano su VP) quella riga diventava una frase e il Triggering Event.
        final String cleanPart = cleanSplitOutput(part, part);
        String splitRaw = callLlmWithRetry(CosmicPrompts.SYSTEM_SPLIT_UC, CosmicPrompts.userSplit(part));
        return new String[]{cleanSplitOutput(splitRaw, cleanPart), cleanPart};
    }

    /** Riga fatta solo di un titolo markdown: tutta in grassetto (con ':' opzionale) oppure che comincia con '#'. */
    private static final java.util.regex.Pattern HEADER_ONLY_LINE = java.util.regex.Pattern.compile(
            "^\\s*(?:\\*\\*[^*\\r\\n]{1,80}\\*\\*\\s*:?|#{1,6}\\s+\\S.*)\\s*$");

    /** Pulisce l'output dello Split (fence markdown, "Split:" iniziale, intestazioni markdown); se vuoto restituisce {@code original} (stesso riferimento). */
    private static String cleanSplitOutput(String raw, String original) {
        String t = stripMarkdownFences(raw).trim();
        t = t.replaceFirst("(?i)^(?:\\*\\*)?\\s*split\\s*:\\s*(?:\\*\\*)?", "").trim();
        t = stripMarkdownFences(t).trim();                 // v6.2: "**Split:**" seguito da un blocco ``` (la fence non era in testa)
        // v6.1 - righe che sono solo un'intestazione ("**MAIN SCENARIO**", "**ALTERNATIVE FLOWS / EXCEPTIONS**", "## Steps"):
        // non sono frasi del processo e sporcavano Triggering Event e conteggio frasi.
        StringBuilder kept = new StringBuilder();
        for (String rawLine : t.split("\\r?\\n", -1)) {
            String line = normalizeScenarioLine(rawLine);
            // v6.2 - intestazione di sezione INCOLLATA in coda a una frase ("... message. **Alternative flow no. 1**"): si toglie
            String[] pieces = GLUED_SECTION_HEADER.matcher(line).replaceAll("\n").split("\n", -1);
            for (String piece : pieces) {
                if (pieces.length > 1 && piece.trim().isEmpty()) continue;
                if (HEADER_ONLY_LINE.matcher(piece).matches()) continue;
                if (kept.length() > 0) kept.append('\n');
                kept.append(pieces.length > 1 ? piece.trim() : piece);
            }
        }
        t = kept.toString().trim();
        return t.isEmpty() ? original : t;
    }

    /**
     * v6.2 - Versione del plugin e riepilogo dei comportamenti attesi, scritti nel log di ogni Analizza / Rimisura e nel
     * messaggio di caricamento: e' l'unico modo di sapere QUALE jar sta girando su VP (se manca, e' una build precedente).
     */
    public static final String PLUGIN_VERSION = "10.1.4";
    /**
     * Una riga sulle novita' di QUESTA versione (dalla v8.1 niente storico nel log, P-8.0.4). Lo storico delle versioni e' nel DIARIO_TESI.
     */
    public static final String BUILD_FEATURES = "novita': pulsante nella barra Plugin e nel menu del tasto destro; scheda Impostazioni "
            + "completa (profilo di misura, diagrammi, export, diagnostica); controllo del contesto caricato prima dell'analisi (P-10.1.25) e "
            + "ritentativi; dati COSMIC dentro il .vpp al posto del .cosmic.json; un solo export .xlsx con scheda di strategia e manifest; "
            + "pannello che si puo' chiudere e riaprire durante l'analisi (P-10.1.32). Misura e diagrammi come nella v10.1.3";

    /** v6.2 - "Spazi" esotici che l'LLM copia dal .docx: NBSP, U+202F (stretto), spazi larghi, ideografico. */
    private static final java.util.regex.Pattern EXOTIC_SPACES = java.util.regex.Pattern.compile(
            "[\\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000]+");
    private static final java.util.regex.Pattern ZERO_WIDTH = java.util.regex.Pattern.compile("[\\u200B-\\u200D\\u2060\\uFEFF]");
    /** Separatore di colonna di una riga tabellare ("1&lt;NNBSP&gt;Hotel manager&lt;EM SPACE&gt;frase"): em/en space o ideografico. */
    private static final java.util.regex.Pattern COLUMN_SEP = java.util.regex.Pattern.compile(
            "[\\u00A0\\u202F\\u2009 ]*[\\u2002\\u2003\\u3000][\\u00A0\\u202F\\u2009 ]*");
    private static final java.util.regex.Pattern NUMBER_PREFIX = java.util.regex.Pattern.compile(
            "^(\\s*\\d+(?:\\.?[A-Za-z]\\d*)?[.)]?)[\\u00A0\\u202F\\u2009 \\t]+(?=\\S)");
    /** Intestazione di sezione in grassetto ("**Alternative flow no. 1 - titolo**", "**Exceptions**") anche in coda a una frase. */
    private static final java.util.regex.Pattern GLUED_SECTION_HEADER = java.util.regex.Pattern.compile(
            "\\*\\*\\s*(?:alternat(?:ive|e)\\s+(?:flows?|scenarios?)|exceptions?|main\\s+(?:success\\s+)?scenario|extensions?)\\b"
                    + "[^*\\r\\n]{0,160}?\\*\\*\\s*:?", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * v6.2 - Normalizza gli spazi esotici di UNA riga. Una riga numerata con separatori di colonna larghi
     * ("1&lt;NNBSP&gt;Hotel manager&lt;EM SPACE&gt;frase") torna al formato tabellare "1&lt;TAB&gt;Hotel manager&lt;TAB&gt;frase" che il
     * micro-loop sa leggere (prima il numero e l'attore restavano dentro la frase e nel Triggering Event); ogni altro spazio
     * esotico diventa uno spazio normale (cosi' "MAIN&lt;NNBSP&gt;SCENARIO" torna riconoscibile come intestazione).
     */
    private static String normalizeScenarioLine(String line) {
        line = ZERO_WIDTH.matcher(line).replaceAll("");
        java.util.regex.Matcher np = NUMBER_PREFIX.matcher(line);
        if (np.find()) {
            String rest = line.substring(np.end());
            java.util.regex.Matcher cs = COLUMN_SEP.matcher(rest);
            if (cs.find()) {
                line = np.group(1).trim() + "\t" + rest.substring(0, cs.start()) + "\t" + rest.substring(cs.end());
            }
        }
        return EXOTIC_SPACES.matcher(line).replaceAll(" ");
    }

    // ----------------------------------------------------------------------
    // Sessione di analisi (EDT)
    // ----------------------------------------------------------------------

    /**
     * EDT. Avvia la sessione al primo use case misurato (v6.0: prima VP non si tocca). v8.2 (P-8.1.5): registra nel modello TUTTI gli use
     * case del documento come scheletri (identita', relazioni, attori dichiarati, ruolo strutturale; nessuna misura), toglie dalle forme le
     * misure di un'analisi precedente e pianifica i diagrammi.
     *
     * @return quanti diagrammi disegnare ({@link #drawSessionDiagram})
     */
    private int beginSession(String projectName, List<UseCaseChunk> chunks, UseCaseMeasurer measurer, CosmicAnalysisListener ui) {
        VisualFeedbackApplier.setLogSink(ui::onLog);          // v8.1: diagnostica dei tagged value nel log del plugin
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        if (!sameRunProject(project)) throw new AnalysisCancelled();
        // v6.0 - il modello precedente dello STESSO progetto serve al generatore per riconoscere package, boundary,
        // diagrammi e use case gia' su VP (rilanciare "Analizza" non deve duplicarli).
        CosmicJsonModel previous = (currentModel != null && isModelOf(project)) ? currentModel : null;
        CosmicJsonModel model = new CosmicJsonModel();
        model.projectName = projectName;
        // v7.0 - UN SOLO ISystem per l'intero software: porta il nome del progetto/software (non quello di un package) e, se il
        // progetto era gia' stato analizzato, l'id dell'elemento VP da riusare (nessun duplicato al rilancio)
        // v7.1 - nome PULITO ("Albergate", non "ALBERGATE-UC"): si toglie estensione/suffissi del file e il maiuscolo totale. Un nome scelto
        // a mano dall'utente nel rilancio si conserva; un nome "sporco" lasciato da una versione precedente viene sostituito.
        String cleanedName = CosmicJsonModel.cleanSystemName(projectName);
        model.systemName = cleanedName;
        if (previous != null) {
            model.vpSystemId = previous.vpSystemId;
            String prevName = previous.systemName == null ? "" : previous.systemName.trim();
            boolean dirty = prevName.isEmpty() || prevName.equals(projectName) || !prevName.equals(CosmicJsonModel.cleanSystemName(prevName));
            if (!dirty) model.systemName = prevName;
        }
        currentModel = model;
        runModel = model;
        modelProject = project;
        modelIdentity = ProjectIdentity.of(project);
        lastChunks = new ArrayList<>(chunks);
        lastStructure = pendingStructure;
        knownUseCaseIds = new HashSet<>();
        for (UseCaseChunk c : chunks) knownUseCaseIds.add(c.id);
        lastReport = new CosmicCalculator().compute(model);
        manualUseCaseCounter = 0;
        modelRevision++;

        suppressSync.incrementAndGet();
        try {
            activeGenerator = new UseCaseDiagramGenerator();
            activeGenerator.setLogSink(ui::onLog);
            activeGenerator.setDrawDiagrams(cfg().is(CosmicSettings.DRAW_DIAGRAMS));
            if (!cfg().is(CosmicSettings.DRAW_DIAGRAMS)) ui.onLog(Msg.get("log.noDiagrams"));
            activeGenerator.begin(projectName, previous);
        } finally {
            suppressSync.decrementAndGet();
        }
        ui.onLog("[COSMIC AI] plugin v" + PLUGIN_VERSION + " (" + BUILD_FEATURES + ").");
        ui.onLog("Pipeline (triggering event + Split + Measure) su " + chunks.size() + " use case, uno alla volta. "
                + "I diagrammi si disegnano ORA dal documento, in posizione definitiva; durante la misura ogni use case misurato riceve "
                + "<<COSMIC FP>> e {cfp = N} sulla sua forma."
                + (previous != null ? " Gli elementi gia' presenti su VP vengono riusati, non duplicati." : ""));
        int plans;
        suppressSync.incrementAndGet();
        try {
            // v9.0 (P-8.3.6) - prima lo scheletro COMPLETO del modello, poi la registrazione su VP: il generatore sceglie il package che
            // possiede ogni use case (area, o sottosistema per un'area "inline") guardando l'area intera, e non crea package da ritirare dopo
            List<UseCase> skeleton = new ArrayList<>();
            for (UseCaseChunk c : chunks) {
                FunctionalArea area = model.findOrCreateArea(c.functionalAreaRef, c.functionalAreaName, c.subsystem);
                boolean outside = lastStructure != null && lastStructure.outOfScope.contains(c.id);
                UseCase uc = ModelAssembler.buildSkeleton(model, c, measurer.structuralRole(c.id), outside, area, lastChunks, knownUseCaseIds,
                        lastActorCatalog);
                uc.specFingerprint = UseCaseDescription.fingerprint(uc.name,
                        UseCaseDescription.specificationOf(UseCaseDescription.build(uc), uc.id));
                area.addUseCase(uc);
                skeleton.add(uc);
            }
            for (UseCase uc : skeleton) {
                activeGenerator.appendUseCase(model, uc);
                VisualFeedbackApplier.applyToUseCase(uc, null);     // via le misure di un'analisi precedente: si vedono solo quelle nuove
            }
            lastReport = new CosmicCalculator().compute(model);
            plans = activeGenerator.planDiagrams();
        } finally {
            suppressSync.decrementAndGet();
        }
        ui.onLog("Struttura dal documento: " + chunks.size() + " use case nel modello, " + plans + " diagrammi da disegnare.");
        return plans;
    }

    /** EDT. v8.2 - Disegna UN diagramma pianificato da {@link #beginSession} (un task EDT per diagramma: fra due diagrammi VP ridisegna). */
    private void drawSessionDiagram(int i) {
        if (activeGenerator == null || currentModel != runModel) return;
        suppressSync.incrementAndGet();
        try {
            activeGenerator.drawDiagram(i);
        } finally {
            suppressSync.decrementAndGet();
        }
    }

    /** EDT. v8.2 - Chiude il disegno iniziale (master view, extension point, etichette). */
    private void completeSessionDrawing() {
        if (activeGenerator == null || currentModel != runModel) return;
        suppressSync.incrementAndGet();
        try {
            activeGenerator.completeDrawing();
        } finally {
            suppressSync.decrementAndGet();
        }
        publishCurrentScope();
    }

    /** v7.2 - "N CFP" solo per cio' che e' stato misurato; mai "0 CFP" per astratti, frammenti, contenitori o misure fallite. */
    static String cfpText(UseCaseReport r) {
        if (r == null) return "non misurato";
        if (!r.measurable) return "abstract".equals(r.role) ? "astratto (non misurato)"
                : "out-of-scope".equals(r.role) ? "fuori dall'ambito di misura" : "frammento (misurato nei chiamanti)";
        if (r.composite) return "contenitore (misurato negli use case inclusi)";
        return r.totalCfp > 0 ? r.totalCfp + " CFP" : "non misurato";
    }

    /**
     * Misura -> modello -> forma -> CFP -> UI, per UN use case (EDT). v8.2: lo use case misurato SOSTITUISCE il suo scheletro nel modello;
     * sulla forma, gia' disegnata, cambiano solo stereotipo e tagged value ({@link VisualFeedbackApplier#applyToUseCase}).
     */
    private void commitUseCase(UseCaseChunk chunk, UseCaseMeasurer.Outcome measured, int processed, int total, CosmicAnalysisListener ui) {
        CosmicJsonModel model = currentModel;
        if (model == null || model != runModel) return;
        suppressSync.incrementAndGet();
        try {
            // v5.0: l'area funzionale viene dalla gerarchia del documento (Chunker), mai dall'LLM
            FunctionalArea area = model.findOrCreateArea(chunk.functionalAreaRef, chunk.functionalAreaName, chunk.subsystem);
            UseCase uc = ModelAssembler.buildUseCase(model, chunk, measured, area, lastChunks, knownUseCaseIds, lastActorCatalog);
            // impronta di cio' che "Rimisura da VP" rileggera' dal campo Specification (vedi UseCaseDescription)
            uc.specFingerprint = UseCaseDescription.fingerprint(uc.name,
                    UseCaseDescription.specificationOf(UseCaseDescription.build(uc), uc.id));
            UseCase skeleton = area.replaceUseCase(uc);
            if (skeleton != null && uc.vpElementId == null) uc.vpElementId = skeleton.vpElementId;

            CosmicCalculator calculator = new CosmicCalculator();
            lastReport = calculator.compute(model);
            calculator.applyViolationFlags(model, lastReport);
            UseCaseReport ucReport = findUseCaseReport(lastReport, uc.id);

            try {
                activeGenerator.appendUseCase(model, uc);                 // stesso IUseCase dello scheletro: nome e descrizione
                VisualFeedbackApplier.applyToUseCase(uc, ucReport);       // <<COSMIC FP>> + {cfp = N} / <<Violation>> sulla forma gia' disegnata
            } catch (Exception drawEx) {
                ui.onLog("Errore nel disegno di [" + uc.id + "]: " + drawEx + " (i dati COSMIC sono comunque nel modello).");
            }

            markDirty();
            publishCurrentScope();
            ui.onUseCaseProcessed(uc, ucReport, lastReport, processed, total);
            ui.onProgress(processed, total, "UC " + processed + "/" + total + " completato: [" + uc.id + "] " + uc.name
                    + " -> " + cfpText(ucReport));
        } finally {
            suppressSync.decrementAndGet();
        }
    }



    private static UseCaseReport findUseCaseReport(CosmicReport report, String ucId) {
        return report == null ? null : report.findUseCase(ucId);
    }

    /**
     * EDT. Chiude la sessione: la STESSA procedura per ogni via d'uscita con la sessione avviata (fine normale, annullamento, use case
     * consecutivi non misurabili, errore imprevisto; vedi {@link PipelineDriver}). v8.2: misura riapplicata a tutte le forme (CFP e
     * violazioni finali), poi il generatore ridisegna solo i diagrammi il cui piano e' cambiato con la misura, poi persistenza.
     * Gli use case non raggiunti restano nel modello come "non ancora misurati", senza misura sulla forma.
     */
    private void finishSession(CosmicAnalysisListener ui, PipelineDriver.Result result, int total, long t0) {
        CosmicJsonModel model = currentModel;
        final int processed = result.processed;
        final int failures = result.failures;
        final boolean aborted = result.aborted;
        final String abortReason = result.reason;
        try {
            if (model == null || model != runModel) {
                ui.onLog(Msg.get("log.runDiscarded"));
                ui.onBusyStateChanged(false);
                return;
            }
            if (model != null) {
                CosmicCalculator calculator = new CosmicCalculator();
                lastReport = calculator.compute(model);
                calculator.applyViolationFlags(model, lastReport);
            }
            suppressSync.incrementAndGet();
            try {
                if (model != null && lastReport != null) VisualFeedbackApplier.applyAll(model, lastReport);
                if (activeGenerator != null) activeGenerator.finish();
            } finally {
                suppressSync.decrementAndGet();
            }
            int violations = 0;
            if (model != null) for (UseCase uc : model.allUseCases()) if (uc.violation != null) violations++;
            StringBuilder sum = new StringBuilder();
            sum.append(aborted ? "Analisi INTERROTTA (" + abortReason + "): " : "Analisi completata: ")
               .append(processed).append("/").append(total).append(" use case");
            if (lastReport != null) sum.append(", ").append(lastReport.totalCfp).append(" CFP totali");
            sum.append(", ").append(violations).append(" con violazioni COSMIC, ")
               .append(failures).append(" non misurati, in ").append(formatDuration(System.currentTimeMillis() - t0));
            if (scopeWaitMs > 0) sum.append(" (di cui ").append(formatDuration(scopeWaitMs)).append(" sul dialogo dell'ambito di misura)");   // v10.1.1, P-10.1.3
            sum.append(".");
            ui.onLog(sum.toString());
            if (!result.failedIds.isEmpty()) ui.onLog("Use case non misurati: " + String.join(", ", result.failedIds));
            if (!result.notReached.isEmpty()) {
                ui.onLog("Use case non raggiunti dall'analisi (" + result.notReached.size() + "): nel modello e nei diagrammi, senza misura; "
                        + "'Rimisura da VP' li misura: " + String.join(", ", result.notReached));
            }
            int unmeasured = model == null ? 0 : countUnmeasuredSentences(model);
            if (unmeasured > 0) {
                ui.onLog(unmeasured + " frasi non misurate dall'LLM (nessun data movement assegnato): sono evidenziate nella tab "
                        + "'Struttura COSMIC', dove puoi assegnare il data movement a mano.");
            }
            recordRun(model, aborted ? Msg.get("run.interrupted", abortReason) : Msg.get("run.completed"), processed + "/" + total);
            markDirty();
            ui.onBusyStateChanged(false);
            persistAfterRun();
            if (model != null && lastReport != null) ui.onAnalysisCompleted(model, lastReport);
            publishCurrentScope();
            if (result.error != null) ui.onAnalysisFailed(result.error);   // v8.2: errore imprevisto, ma la sessione e' stata chiusa
        } catch (Exception e) {
            ui.onBusyStateChanged(false);
            ui.onAnalysisFailed(e);
        }
    }

    // ======================================================================
    // Esportazione CSV
    // ======================================================================

    /**
     * Esporta il report finale. Il file scelto ha lo stesso formato di prima (Use Case ID; Use Case Name; FP ID; FP Name;
     * Entry; Exit; Read; Write; Total CFP; Warning) con in coda Triggering Event, Functional User, Subsystem e (v5.0) Functional Area.
     * Accanto viene scritto {@code <nome>_dettaglio.csv}: la tabella "Measurement" del professore (FU, Sub-process, DG,
     * OOI, DM, CFP per ogni frase) per confrontare con la Ground Truth anche a livello di data movement, e
     * {@code <nome>_aree.csv} (v5.0): totali CFP e numero di use case per area funzionale.
     */
    /**
     * v10.1.4 - Esporta il report: un solo .xlsx (processi, movimenti, aree, matrice, qualita' dei requisiti, strategia ed esecuzione, log;
     * gli ultimi facoltativi si scelgono nelle impostazioni). Con un nome che finisce in .csv scrive i tre CSV di prima (per
     * {@code GroundTruthCompare} e altri strumenti), che con l'opzione "anche i CSV" si aggiungono all'xlsx.
     */
    public void exportReport(File file) {
        ensureExecutors();
        runOnEdt(() -> {
            if (lastReport == null || currentModel == null || !currentModel.hasUseCases()) {
                state.onLog(Msg.get("log.nothingToExport"));
                return;
            }
            final CosmicSettings.Snapshot cfg = CosmicSettings.load();
            final boolean csv = file.getName().toLowerCase().endsWith(".csv");
            final Map<File, byte[]> out = new LinkedHashMap<>();
            String note = "";
            if (!csv) {
                List<String> missing = ReportWorkbook.missingMandatory(strategy());
                if (!missing.isEmpty()) {
                    List<String> labels = new ArrayList<>();
                    for (String key : missing) labels.add(Strategy.label(key));
                    state.onLog(Msg.get("log.exportIncomplete", String.join(", ", labels)));
                }
                try {
                    out.put(file, workbook(cfg));
                } catch (IOException | RuntimeException e) {
                    state.onLog(Msg.get("log.exportFailed", e));
                    return;
                }
            }
            if (csv || cfg.is(CosmicSettings.EXPORT_CSV)) {
                String baseName = file.getName().replaceFirst("(?i)\\.(csv|xlsx)$", "");
                File summaryFile = new File(file.getParentFile(), baseName + ".csv");
                File detailFile = new File(file.getParentFile(), baseName + "_dettaglio.csv");
                File areaFile = new File(file.getParentFile(), baseName + "_aree.csv");
                out.put(summaryFile, bom(buildSummaryCsv(currentModel, lastReport)));
                out.put(detailFile, bom(buildDetailCsv(currentModel)));
                out.put(areaFile, bom(buildAreaCsv(lastReport)));
                note = Msg.get("log.exportedCsv", detailFile.getName(), areaFile.getName());
            }
            final String logNote = note;
            final boolean open = cfg.is(CosmicSettings.EXPORT_OPEN);
            auxExecutor.submit(() -> {
                try {
                    for (Map.Entry<File, byte[]> f : out.entrySet()) Files.write(f.getKey().toPath(), f.getValue());
                    log(Msg.get("log.exported", file.getAbsolutePath(), logNote));
                } catch (IOException e) {
                    log(Msg.get("log.exportFailed", e.getMessage()));
                    return;
                }
                if (!open) return;
                try {
                    java.awt.Desktop.getDesktop().open(file);
                } catch (IOException | RuntimeException e) {
                    log(Msg.get("log.openFailed", e.getMessage()));
                }
            });
        });
    }

    /** L'xlsx con i fogli scelti nelle impostazioni. Solo EDT. */
    private byte[] workbook(CosmicSettings.Snapshot cfg) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        XlsxWriter.write(bytes, ReportWorkbook.build(currentModel, lastReport, lastStructure, strategy(),
                history.isEmpty() ? null : history.get(history.size() - 1), state.logs(), cfg.is(CosmicSettings.SHEET_MATRIX),
                cfg.is(CosmicSettings.SHEET_QUALITY), cfg.is(CosmicSettings.SHEET_LOG)));
        return bytes.toByteArray();
    }

    /**
     * v10.1.4 - Pacchetto di diagnosi: report, log, impostazioni senza API key e le chiamate dell'ultima analisi. Senza una misura il
     * report manca e il resto c'e' lo stesso (serve proprio quando qualcosa e' andato storto).
     */
    public void exportDiagnostic(File file) {
        ensureExecutors();
        runOnEdt(() -> {
            final CosmicSettings.Snapshot cfg = CosmicSettings.load();
            byte[] xlsx = null;
            try {
                if (lastReport != null && currentModel != null && currentModel.hasUseCases()) xlsx = workbook(cfg);
            } catch (IOException | RuntimeException e) {
                state.onLog(Msg.get("log.exportFailed", e));
            }
            final byte[] report = xlsx;
            final String text = state.logs().asText();
            final String settings = CosmicSettings.exportJson(cfg.values());
            final List<CallLog.Call> calls = callLog.calls();
            auxExecutor.submit(() -> {
                try {
                    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                    DiagnosticPackage.write(bytes, report, text, settings, calls);
                    Files.write(file.toPath(), bytes.toByteArray());
                    log(Msg.get("log.diagnosticSaved", file.getAbsolutePath()));
                } catch (IOException | RuntimeException e) {
                    log(Msg.get("log.diagnosticFailed", e.getMessage()));
                }
            });
        });
    }

    private static byte[] bom(String text) {
        return ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8);
    }

    /** Scrive il log intero (tutte le analisi tenute) nel file scelto. */
    public void saveLog(File file) {
        ensureExecutors();
        final String text = state.logs().asText();
        auxExecutor.submit(() -> {
            try {
                Files.write(file.toPath(), bom(text));
                log(Msg.get("log.saved", file.getAbsolutePath()));
            } catch (IOException e) {
                log(Msg.get("log.saveFailed", e.getMessage()));
            }
        });
    }

    // v7.2 - i tre CSV sono costruiti da CosmicCsvExporter (classe pura): niente righe per astratti/frammenti/contenitori, niente "0" al posto di
    // "non misurato", Functional User ripulito.
    private static String buildSummaryCsv(CosmicJsonModel model, CosmicReport report) {
        return CosmicCsvExporter.summary(model, report);
    }

    private static String buildAreaCsv(CosmicReport report) {
        return CosmicCsvExporter.areas(report);
    }

    private static String buildDetailCsv(CosmicJsonModel model) {
        return CosmicCsvExporter.detail(model);
    }

    private static String movementWord(String dm) {
        if (dm == null || dm.trim().isEmpty()) return "No data movement";
        switch (dm.trim().toUpperCase()) {
            case "E": return "Entry";
            case "X": return "Exit";
            case "R": return "Read";
            case "W": return "Write";
            default: return dm;
        }
    }

    // ======================================================================
    // Validazione Modello vs Requisiti
    // ======================================================================

    /**
     * Confronta il modello CORRENTE (comprese le modifiche manuali dell'utente in VP) con i requisiti originali,
     * use case per use case. E' un controllo deterministico (nessuna chiamata all'LLM): il documento completo non
     * entra in una finestra di contesto, ma i chunk per use case si'. Il risultato e' consegnato sull'EDT.
     */
    /**
     * I requisiti originali non sono associati al modello (salvataggio precedente alla v4.1, progetto costruito a
     * mano o solo rimisurato da VP). La UI la intercetta e propone di ricollegare il documento, senza rifare la misura.
     */
    public static final class RequirementsMissingException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        public RequirementsMissingException() {
            super("Al modello non sono associati i requisiti originali: seleziona il documento dei requisiti per ricollegarlo "
                    + "(non serve rifare la misura; il documento viene salvato nel progetto per le prossime volte).");
        }
    }

    /**
     * Ricollega il documento dei requisiti a un modello gia' misurato: estrae il testo e ne legge la struttura (v10.0: con l'LLM, come
     * l'analisi; richiede qualche minuto), la salva nel sidecar con il testo e le prove e, se richiesto, esegue subito la validazione. La
     * misura non si rifa'. Il risultato torna sull'EDT.
     */
    public void attachRequirementsDocument(File file) {
        ensureExecutors();
        state.addChat("Sistema", "Ricollego i requisiti dal documento '" + file.getName() + "' (nessuna nuova misura)...");
        state.chatStarted();
        final ProjectIdentity from = currentIdentity();
        auxExecutor.submit(() -> {
            try {
                String text = DocumentParserFactory.extractText(file);
                checkHealth(uiListener());
                StructureResult read = readStructure(text, uiListener(), null);
                if (read.chunking.chunks.isEmpty()) throw new IOException("Nessun use case individuato nel documento.");
                SwingUtilities.invokeLater(() -> {
                    state.chatFinished();
                    if (!ProjectIdentity.same(from, currentIdentity()) || currentModel == null) {
                        log("Requisiti non ricollegati: il progetto e' cambiato nel frattempo.");
                        return;
                    }
                    Set<String> outside = new LinkedHashSet<>();
                    for (UseCase uc : currentModel.allUseCases()) if (uc.outOfScope) outside.add(uc.id);
                    lastChunks = new ArrayList<>(read.chunking.chunks);
                    lastActorCatalog = read.chunking.actors;
                    lastStructure = StructureRecord.of(read, text, outside);
                    persistDirty = true;
                    flushPersistence();
                    log("Requisiti ricollegati dal documento '" + file.getName() + "': "
                            + read.chunking.chunks.size() + " use case letti dall'LLM, con testo e prove per la validazione.");
                    validateModelAgainstRequirements();
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    state.chatFinished();
                    state.addChat("Errore", String.valueOf(e.getMessage()));
                });
            }
        });
    }

    public void validateModelAgainstRequirements() {
        runOnEdt(() -> {
            try {
                CosmicJsonModel model = currentModel;
                List<UseCaseChunk> chunks = lastChunks;
                if (model == null) {
                    state.addChat("Errore", "Nessuna analisi eseguita: carica un documento e premi Analizza.");
                    return;
                }
                if (chunks.isEmpty()) {
                    CosmicAnalysisListener panel = state.panel();
                    if (panel != null) panel.onRequirementsMissing(new RequirementsMissingException().getMessage());
                    return;
                }
                StringBuilder report = new StringBuilder(buildValidationReport(model, chunks, lastStructure));
                if (activeGenerator != null) {           // v9.2 (P-9.1.16) - diagnostica grafica, informativa
                    try {
                        section(report, "Diagnostica grafica: etichette «include»/«extend» non calcolate da VP (P-7.5.1; vuota = etichette presenti)",
                                activeGenerator.originDiagnostics());
                    } catch (RuntimeException e) {
                        report.append("\nDiagnostica grafica non disponibile: ").append(e).append("\n");
                    }
                }
                state.addChat("Validazione", report.toString());
            } catch (Exception e) {
                state.addChat("Errore", String.valueOf(e.getMessage()));
            }
        });
    }

    /**
     * v10.0 (P-8.2.5) - Validazione "modello vs requisiti" basata sulle PROVE: il modello CORRENTE (comprese le modifiche fatte a mano su VP) si
     * confronta con il testo grezzo del documento e con le prove che la lettura della struttura ha citato, ritrovate di nuovo nel testo in modo
     * deterministico ({@link TextAnchor}). Fino alla v9.4 si confrontava il modello con l'uscita dello stesso chunker che l'aveva costruito
     * (validazione circolare). I controlli sulla sola misura (use case non misurati, frasi non coperte, violazioni) restano.
     */
    static String buildValidationReport(CosmicJsonModel model, List<UseCaseChunk> chunks, StructureRecord st) {
        Map<String, UseCase> modelById = new LinkedHashMap<>();
        for (UseCase uc : model.allUseCases()) modelById.put(uc.id, uc);
        StringBuilder sb = new StringBuilder();
        sb.append("=== VALIDAZIONE MODELLO vs REQUISITI ===\n");
        sb.append("Use case nei requisiti: ").append(chunks.size()).append(" | nel modello: ").append(model.useCaseCount()).append("\n");
        int issues = 0;
        List<String> fragments = new ArrayList<>(), outside = new ArrayList<>();
        if (st == null || st.documentText.isEmpty()) {
            sb.append("\nModello salvato prima della v10.0: i dati salvati non contengono il testo del documento ne' le prove della struttura, quindi la "
                    + "validazione sulle prove non e' disponibile. Rifare l'analisi (oppure ricollegare il documento) per averla.\n");
        } else {
            TextAnchor doc = new TextAnchor(st.documentText);
            int len = st.documentText.length();
            Map<String, StructureRecord.UseCaseEntry> stById = new LinkedHashMap<>();
            for (StructureRecord.UseCaseEntry e : st.useCases) stById.put(e.id, e);
            // 1. use case
            List<String> notInDoc = new ArrayList<>(), notInModel = new ArrayList<>(), renamed = new ArrayList<>();
            for (UseCase uc : model.allUseCases()) {
                StructureRecord.UseCaseEntry e = stById.get(uc.id);
                if (e == null || e.anchor.isEmpty() || doc.find(e.anchor, 0, len, false, true) == null) {
                    notInDoc.add("[" + uc.id + "] " + uc.name + (uc.id.startsWith("UC-USER-") ? " (aggiunto a mano su VP)" : ""));
                } else if (doc.find(safe(uc.name), 0, len, true, false) == null) {
                    renamed.add("[" + uc.id + "] modello \"" + uc.name + "\": nome non scritto nel documento (titolo: \"" + e.anchor + "\")");
                }
            }
            for (StructureRecord.UseCaseEntry e : st.useCases) {
                if (!modelById.containsKey(e.id) && !e.anchor.isEmpty() && doc.find(e.anchor, 0, len, false, true) != null) {
                    notInModel.add("[" + e.id + "] " + e.name + " (titolo nel documento: \"" + e.anchor + "\")");
                }
            }
            // 2. relazioni: ogni relazione del modello deve avere una prova ritrovata nel testo, e viceversa
            Map<String, List<StructureResult.Relation>> byKey = new LinkedHashMap<>();
            List<String> lostEvidence = new ArrayList<>(), leftOut = new ArrayList<>();
            for (StructureResult.Relation r : st.relations) {
                String k = relationKey(r);
                if (k == null) continue;
                byKey.computeIfAbsent(k, x -> new ArrayList<>()).add(r);
                if (!r.evidence.isEmpty() && doc.find(r.evidence, 0, len, true, false) == null) {
                    lostEvidence.add(r.kind + " " + r.from + " -> " + r.to + ": '" + abbreviate(r.evidence, 80) + "'");
                }
                if (!r.inModel && !"doppione".equals(r.reason) && !r.reason.startsWith("gia'")) {
                    leftOut.add(r.kind + " " + r.from + " -> " + r.to + ": " + r.reason + " (prova: '" + abbreviate(r.evidence, 80) + "')");
                }
            }
            Set<String> modelKeys = new LinkedHashSet<>();
            List<String> withoutEvidence = new ArrayList<>(), missingInModel = new ArrayList<>();
            for (UseCase uc : model.allUseCases()) {
                for (String inc : uc.includesIds) modelKeys.add("include|" + uc.id + "|" + inc);
                for (CosmicJsonModel.ExtendRelation e : uc.extendsList) modelKeys.add("extend|" + uc.id + "|" + e.targetId);
            }
            for (String k : modelKeys) {
                boolean proved = false;
                for (StructureResult.Relation r : byKey.getOrDefault(k, Collections.<StructureResult.Relation>emptyList())) {
                    if (r.evidence.isEmpty() || doc.find(r.evidence, 0, len, true, false) != null) proved = true;
                }
                if (!proved) withoutEvidence.add(k.replace('|', ' ').replaceFirst(" ", " [").replaceFirst(" ([^ ]+)$", "] -> $1"));
            }
            for (Map.Entry<String, List<StructureResult.Relation>> e : byKey.entrySet()) {
                boolean inStructure = false;
                for (StructureResult.Relation r : e.getValue()) if (r.inModel) inStructure = true;
                if (inStructure && !modelKeys.contains(e.getKey())) {
                    StructureResult.Relation r = e.getValue().get(0);
                    missingInModel.add(r.kind + " " + r.from + " -> " + r.to + " (prova: '" + abbreviate(r.evidence, 80) + "')");
                }
            }
            // 3. attori associati: il nome deve essere scritto nel documento
            List<String> actors = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (UseCase uc : model.allUseCases()) {
                List<String> ids = new ArrayList<>();
                if (uc.primaryActorId != null) ids.add(uc.primaryActorId);
                ids.addAll(uc.coActorIds);
                for (Actor a : model.allActors()) {
                    if (a.id == null || !ids.contains(a.id) || !seen.add(safe(a.name).toLowerCase())) continue;
                    if (doc.find(safe(a.name), 0, len, true, false) == null) actors.add("'" + a.name + "' (associato a [" + uc.id + "])");
                }
            }
            // 4. segnalazioni della lettura (difetti del documento e verifiche), per codice
            List<String> findings = new ArrayList<>();
            for (StructureResult.Finding f : st.findings) findings.add(f.toString());
            issues += section(sb, "Use case del modello senza titolo nel documento", notInDoc)
                    + section(sb, "Use case scritti nel documento assenti dal modello", notInModel)
                    + section(sb, "Use case del modello con un nome che il documento non scrive", renamed)
                    + section(sb, "Relazioni <<include>>/<<extend>> del modello senza prova nel documento", withoutEvidence)
                    + section(sb, "Relazioni con prova nel documento assenti dal modello", missingInModel)
                    + section(sb, "Prove della struttura non ritrovate nel testo del documento", lostEvidence)
                    + section(sb, "Attori del modello il cui nome non e' scritto nel documento", actors)
                    + section(sb, "Difetti del documento e verifiche della lettura della struttura (segnalazioni)", findings);
            section(sb, "Relazioni scritte nel documento e lasciate fuori dal modello, con il motivo (informativo)", leftOut);
        }
        // misura: use case senza misura, frasi non coperte, violazioni (dal modello e dalle righe lette)
        List<String> unmeasured = new ArrayList<>(), omissions = new ArrayList<>(), violations = new ArrayList<>();
        for (UseCaseChunk c : chunks) {
            UseCase uc = modelById.get(c.id);
            if (uc == null) continue;
            int measured = 0;
            for (FunctionalProcess fp : uc.functionalProcesses) measured += fp.subProcesses.size();
            if (uc.outOfScope) {
                outside.add("[" + c.id + "] " + c.name);
            } else if (!uc.isMeasurable()) {
                List<String> callers = new ArrayList<>();
                for (UseCase other : model.allUseCases()) if (other.includesIds.contains(uc.id)) callers.add(other.id);
                fragments.add("[" + c.id + "] " + c.name + (callers.isEmpty() ? "" : " (misurato in " + String.join(", ", callers) + ")"));
            } else if (measured == 0) {
                unmeasured.add("[" + c.id + "] " + c.name);
            } else if (measured < c.sentenceCount) {
                omissions.add("[" + c.id + "] i requisiti hanno " + c.sentenceCount + " frasi, il modello solo " + measured + " sotto-processi");
            }
            if (uc.violation != null) violations.add("[" + c.id + "] " + uc.violation);
        }
        // v9.2 (P-9.1.7) - frammento (non e' un processo funzionale, C3) dichiarato anche estensione: incoerenza del documento (SPECIFICA U6)
        List<String> docDefects = new ArrayList<>();
        for (UseCase uc : model.allUseCases()) {
            if (!uc.fragment || uc.extendsList.isEmpty()) continue;
            List<String> includers = new ArrayList<>();
            for (UseCase o : model.allUseCases()) if (o.includesIds.contains(uc.id)) includers.add(o.id);
            if (includers.isEmpty()) continue;
            List<String> bases = new ArrayList<>();
            for (CosmicJsonModel.ExtendRelation r : uc.extendsList) bases.add(r.targetId);
            docDefects.add("[" + uc.id + "] " + uc.name + ": frammento incluso da " + includers + " e dichiarato estensione di " + bases
                    + ": decidere quale relazione tenere");
        }
        issues += section(sb, "Use case senza alcuna misura COSMIC", unmeasured)
                + section(sb, "Possibili frasi non coperte", omissions)
                + section(sb, "Violazioni della regola minima COSMIC (>= 2 CFP, Entry + Write/Exit)", violations)
                + section(sb, "Difetti del documento dei requisiti: frammenti dichiarati anche estensione", docDefects);
        section(sb, "Fuori dall'ambito di misura scelto (nel modello e nei diagrammi, senza misura; SPECIFICA C8)", outside);
        section(sb, "Frammenti e use case astratti: non sono processi funzionali (i frammenti si misurano negli use case che li includono)", fragments);
        sb.append(issues == 0 ? "\nEsito: il modello e' coerente con i requisiti.\n"
                : "\nEsito: " + issues + " segnalazioni da verificare.\n");
        return sb.toString();
    }

    /** Chiave di confronto di una relazione della struttura col modello: "include|includente|incluso" o "extend|estensione|base". */
    private static String relationKey(StructureResult.Relation r) {
        if ("include".equals(r.kind)) return "include|" + r.from + "|" + r.to;
        if (r.kind.startsWith("extend")) return "extend|" + r.from + "|" + r.to;
        return null;
    }

    private static int section(StringBuilder sb, String title, List<String> items) {
        if (items.isEmpty()) return 0;
        sb.append("\n").append(title).append(" (").append(items.size()).append("):\n");
        int shown = Math.min(items.size(), 25);
        for (int i = 0; i < shown; i++) sb.append("  - ").append(items.get(i)).append("\n");
        if (items.size() > shown) sb.append("  ... e altri ").append(items.size() - shown).append("\n");
        return items.size();
    }

    private static String safe(String s) { return s == null ? "" : s.trim(); }

    // ======================================================================
    // Chat con contesto del modello
    // ======================================================================

    public void sendChatMessage(String userMessage) {
        ensureExecutors();
        runOnEdt(() -> {
            final String context = buildModelContext(userMessage);
            final List<String[]> messages = new ArrayList<>();
            messages.add(new String[]{"system",
                    "Sei l'assistente COSMIC AI integrato in Visual Paradigm. Rispondi in italiano, in modo conciso e preciso, "
                    + "su misurazione COSMIC (Entry/Exit/Read/Write), Use Case e CFP. Usa SOLO i dati del modello qui sotto: "
                    + "se un dato non c'e', dillo.\n\n=== MODELLO CORRENTE ===\n" + context});
            messages.addAll(state.chat().llmHistory(CHAT_HISTORY_MESSAGES));
            messages.add(new String[]{"user", userMessage});
            state.addChat(ChatStore.USER, userMessage);
            state.chatStarted();
            final ProjectIdentity from = currentIdentity();
            auxExecutor.submit(() -> {
                String reply = null;
                String error = null;
                try {
                    reply = extractAssistantContent(callLlmMessages(messages));
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                }
                final String r = reply;
                final String err = error;
                SwingUtilities.invokeLater(() -> {
                    if (!ProjectIdentity.same(from, currentIdentity())) {
                        state.onLog(Msg.get("log.replyDiscarded"));
                        return;
                    }
                    state.chatFinished();
                    state.addChat(r != null ? ChatStore.ASSISTANT : "Errore", r != null ? r : err);
                    markDataDirty();
                });
            });
        });
    }

    private ProjectIdentity currentIdentity() {
        return ProjectIdentity.of(ApplicationManager.instance().getProjectManager().getProject());
    }

    private boolean sameRunProject(IProject project) {
        return project != null && ProjectIdentity.same(runIdentity, ProjectIdentity.of(project));
    }

    private String buildModelContext(String userMessage) {
        CosmicJsonModel m = currentModel;
        CosmicReport r = lastReport;
        if (m == null || r == null || !m.hasUseCases()) return "Nessuna analisi eseguita: il modello e' vuoto.";
        StringBuilder sb = new StringBuilder();
        sb.append("Progetto: ").append(m.projectName).append(" | aree funzionali: ").append(r.areas.size())
          .append(" | use case: ").append(m.useCaseCount()).append(" | CFP totali: ").append(r.totalCfp).append("\n");

        // v6.0 - riepilogo per AREA FUNZIONALE (ID, nome, numero di use case, CFP dell'area): la chat risponde a
        // "quanti CFP ha l'area F-PRE-04?" senza dover sommare l'elenco degli use case.
        sb.append("\nAree funzionali (ID | nome | n. use case | CFP):\n");
        for (AreaReport a : r.areas) {
            if (sb.length() > AREA_CONTEXT_MAX_CHARS) { sb.append("(elenco aree troncato)\n"); break; }
            sb.append("- ").append(a.id).append(" | ").append(a.name == null || a.name.isEmpty() ? a.label : a.name)
              .append(" | ").append(a.useCases.size()).append(" UC | ").append(a.totalCfp).append(" CFP");
            if (a.subsystem != null && !a.subsystem.isEmpty()) sb.append(" | sottosistema: ").append(a.subsystem);
            sb.append("\n");
        }

        sb.append("\nUse case (per area):\n");
        Map<String, UseCaseReport> byId = new LinkedHashMap<>();
        for (UseCaseReport ur : r.allUseCases()) byId.put(ur.id, ur);
        for (UseCase uc : m.allUseCases()) {
            if (sb.length() > CONTEXT_MAX_CHARS) { sb.append("(elenco troncato)\n"); break; }
            UseCaseReport ur = byId.get(uc.id);
            sb.append("- [").append(uc.id).append("] ").append(uc.name).append(" | ")
              .append(cfpText(ur));
            if (uc.areaId != null) sb.append(" | area ").append(uc.areaId);
            if (uc.violation != null) sb.append(" | VIOLAZIONE");
            if (!uc.extendsList.isEmpty()) {
                sb.append(" | extend ->");
                for (CosmicJsonModel.ExtendRelation e : uc.extendsList) sb.append(' ').append(e.targetId);
            }
            sb.append("\n");
        }
        String lower = userMessage.toLowerCase();
        int shown = 0;
        for (UseCase uc : m.allUseCases()) {
            boolean mentioned = lower.contains(uc.id.toLowerCase()) || (uc.name.length() > 4 && lower.contains(uc.name.toLowerCase()));
            if (!mentioned) continue;
            sb.append("\nDettaglio [").append(uc.id).append("] ").append(uc.name).append(":\n");
            for (FunctionalProcess fp : uc.functionalProcesses) {
                sb.append("  Triggering Event: ").append(fp.triggeringEvent).append("\n");
                for (SubProcess sp : fp.subProcesses) {
                    sb.append("  ").append(sp.step).append(". ").append(sp.description).append(" [")
                      .append(movementWord(sp.dataMovementType)).append(" | DG: ").append(sp.dataGroup)
                      .append(" | OOI: ").append(sp.objectOfInterest).append("]\n");
                }
            }
            if (uc.violation != null) sb.append("  Violazione: ").append(uc.violation).append("\n");
            if (++shown >= 3) break;
        }
        return sb.toString();
    }

    // ======================================================================
    // Sincronizzazione real-time con le modifiche dell'utente su Visual Paradigm
    // ======================================================================

    private void handleModelElementAdded(IModelElement element) {
        if (suppressSync.get() > 0 || currentModel == null) return;
        SwingUtilities.invokeLater(() -> {
            if (currentModel == null) return;
            if (element instanceof IUseCase) {
                UseCase added = addUseCaseIfMissing((IUseCase) element);
                if (added != null) recomputeAndPublish("Use case aggiunto manualmente su VP: '" + added.name + "'.", added);
            } else if (element instanceof IAssociation) {
                if (applyAssociation((IAssociation) element, true)) recomputeAndPublish("Associazione attore-use case aggiunta su VP.", null);
            }
        });
    }

    private void handleModelElementRemoved(IModelElement element) {
        if (suppressSync.get() > 0 || currentModel == null) return;
        SwingUtilities.invokeLater(() -> {
            if (currentModel == null) return;
            if (element instanceof IUseCase) {
                if (removeUseCaseIfPresent((IUseCase) element)) recomputeAndPublish("Use case rimosso da VP: i CFP sono stati ricalcolati.", null);
            } else if (element instanceof IAssociation) {
                if (applyAssociation((IAssociation) element, false)) recomputeAndPublish("Associazione attore-use case rimossa su VP.", null);
            }
        });
    }

    /** Rename in tempo reale (PropertyChangeListener del {@link CosmicModelChangeListener}). */
    private void handleElementPropertyChanged(IModelElement element, String propertyName) {
        if (suppressSync.get() > 0 || currentModel == null) return;
        SwingUtilities.invokeLater(() -> {
            if (currentModel == null || propertyName == null || !propertyName.toLowerCase().contains("name")) return;
            String newName = safeTrim(element.getName());
            if (newName.isEmpty()) return;
            if (element instanceof IUseCase) {
                UseCase dto = findUseCaseByVpElementId((IUseCase) element);
                if (dto == null || newName.equals(dto.name)) return;
                String old = dto.name;
                dto.name = newName;
                for (FunctionalProcess fp : dto.functionalProcesses) {
                    if (fp.fpName == null || fp.fpName.equals(old)) fp.fpName = newName;
                    else if (fp.fpName.startsWith(old + " - ")) fp.fpName = newName + fp.fpName.substring(old.length());
                }
                recomputeAndPublish("Rinominato use case '" + old + "' -> '" + newName + "': CFP ricalcolati.", dto);
            } else if (element instanceof IActor) {
                List<Actor> sharing = currentModel.findActorsByVpId(element.getId());   // v5.1: un IActor, una voce per area
                if (sharing.isEmpty() || newName.equals(sharing.get(0).name)) return;
                String old = sharing.get(0).name;
                for (Actor actor : sharing) actor.name = newName;
                recomputeAndPublish("Rinominato attore '" + old + "' -> '" + newName + "'.", null);
            }
        });
    }

    private void handleIncludeChanged(IInclude include, boolean added) {
        if (suppressSync.get() > 0 || currentModel == null) return;
        SwingUtilities.invokeLater(() -> {
            UseCase base = findUseCaseByVpObject(endOf(include, "getFrom"));
            UseCase target = findUseCaseByVpObject(endOf(include, "getTo"));
            if (base == null || target == null) return;
            boolean changed = added ? (!base.includesIds.contains(target.id) && base.includesIds.add(target.id))
                                    : base.includesIds.remove(target.id);
            if (changed) recomputeAndPublish((added ? "Aggiunto" : "Rimosso") + " <<include>> " + base.id + " -> " + target.id + ".", null);
        });
    }

    private void handleExtendChanged(IExtend extend, boolean added) {
        if (suppressSync.get() > 0 || currentModel == null) return;
        SwingUtilities.invokeLater(() -> {
            // v6.1 - su VP (verificato) from = use case ESTESO (base), to = ESTENSIONE
            UseCase base = findUseCaseByVpObject(endOf(extend, "getFrom"));
            UseCase extension = findUseCaseByVpObject(endOf(extend, "getTo"));
            if (extension == null || base == null) return;
            boolean exists = false;
            for (CosmicJsonModel.ExtendRelation e : extension.extendsList) if (base.id.equals(e.targetId)) exists = true;
            boolean changed = false;
            if (added && !exists) {
                CosmicJsonModel.ExtendRelation rel = new CosmicJsonModel.ExtendRelation();
                rel.targetId = base.id;
                rel.extensionPoint = "";
                extension.extendsList.add(rel);
                changed = true;
            } else if (!added && exists) {
                changed = extension.extendsList.removeIf(e -> base.id.equals(e.targetId));
            }
            if (changed) recomputeAndPublish((added ? "Aggiunto" : "Rimosso") + " <<extend>> " + extension.id + " -> " + base.id + ".", null);
        });
    }

    private UseCase addUseCaseIfMissing(IUseCase vpUseCase) {
        if (findUseCaseByVpElementId(vpUseCase) != null) return null;   // es. creato dal generatore: gia' tracciato
        UseCase dto = new UseCase();
        dto.id = nextManualUseCaseId(currentModel);
        dto.name = safeTrim(vpUseCase.getName()).isEmpty() ? dto.id : safeTrim(vpUseCase.getName());
        dto.vpElementId = vpUseCase.getId();
        String activeId = null;
        try {
            IDiagramUIModel active = ApplicationManager.instance().getDiagramManager().getActiveDiagram();
            activeId = active == null ? null : active.getId();
        } catch (Exception ignored) { }
        dto.diagramId = activeId;
        addNewUseCase(areaForNewUseCase(currentModel, VpProjectReader.snapOf(vpUseCase), activeId), dto);
        return dto;
    }

    /**
     * v5.0 / v6.0 - In quale area finisce uno use case apparso su VP senza passare dal generatore, in quest'ordine:
     * <ol>
     *   <li>l'area il cui contenitore VP (ISystem o package) lo contiene gia' (id);</li>
     *   <li>v6.0: l'area omonima del contenitore reale di VP; se il modello non ne ha una (progetto disegnato a mano, senza
     *       .cosmic.json) la si CREA con il nome del contenitore e, se c'e', il package "sottosistema" nonno: gli use case
     *       si raggruppano nelle aree vere invece di finire tutti in General;</li>
     *   <li>l'area del DIAGRAMMA attivo;</li>
     *   <li>l'area di default.</li>
     * </ol>
     */
    private static FunctionalArea areaForNewUseCase(CosmicJsonModel model, VpProjectReader.UseCaseSnap snap, String activeDiagramId) {
        FunctionalArea a = model.findAreaByContainerId(snap.parentVpId);   // genitore = ISystem (v5.1) o package (v5.0)
        if (a != null) return a;
        VpProjectReader.ContainerSnap container = snap.areaContainer();
        if (container != null) {
            a = model.findAreaByVpName(container.name);
            if (a == null) a = model.findOrCreateArea(null, container.name, snap.subsystemName());
            if (VpProjectReader.ContainerSnap.SYSTEM.equals(container.kind) && a.vpSystemId == null) a.vpSystemId = container.vpId;
            VpProjectReader.ContainerSnap pkg = snap.areaPackage();
            if (pkg != null && a.vpPackageId == null) a.vpPackageId = pkg.vpId;
            else if (pkg == null && VpProjectReader.ContainerSnap.PACKAGE.equals(container.kind) && a.vpPackageId == null) a.vpPackageId = container.vpId;
            return a;
        }
        a = model.findAreaByDiagramId(activeDiagramId);
        return a != null ? a : model.defaultArea();
    }

    /** v6.1 - Aggiunge lo use case all'area e gli fa ereditare il sottosistema dell'area se non ne ha uno (colonna Subsystem vuota). */
    private static void addNewUseCase(FunctionalArea area, UseCase uc) {
        area.addUseCase(uc);
        // v6.4 - senza diagramma attivo lo use case restava con diagramId null e usciva dal conteggio CFP "nello scope" del diagramma:
        // eredita quello (master) dell'area
        if (uc.diagramId == null) {
            uc.diagramId = area.diagramId;
        }
        if ((uc.subsystem == null || uc.subsystem.trim().isEmpty()) && area.subsystem != null && !area.subsystem.trim().isEmpty()) {
            uc.subsystem = area.subsystem;
        }
    }

    private boolean removeUseCaseIfPresent(IUseCase vpUseCase) {
        UseCase dto = findUseCaseByVpElementId(vpUseCase);
        if (dto == null) return false;
        currentModel.removeUseCase(dto);      // toglie dall'area e ripulisce include/extend di ogni altra area
        return true;
    }

    /** Associazione Attore <-> Use Case disegnata/cancellata a mano: aggiorna gli attori dello use case. Idempotente. */
    private boolean applyAssociation(IAssociation association, boolean added) {
        Object from = endOf(association, "getFrom");
        Object to = endOf(association, "getTo");
        IActor vpActor = null;
        IUseCase vpUseCase = null;
        if (from instanceof IActor && to instanceof IUseCase) { vpActor = (IActor) from; vpUseCase = (IUseCase) to; }
        else if (from instanceof IUseCase && to instanceof IActor) { vpActor = (IActor) to; vpUseCase = (IUseCase) from; }
        if (vpActor == null) return false;
        UseCase dto = findUseCaseByVpElementId(vpUseCase);
        if (dto == null) return false;
        Actor actor = findOrCreateActor(vpActor, currentModel.areaOf(dto));
        if (added) {
            if (actor.id.equals(dto.primaryActorId) || dto.coActorIds.contains(actor.id)) return false;
            if (dto.primaryActorId == null) dto.primaryActorId = actor.id; else dto.coActorIds.add(actor.id);
            return true;
        }
        if (actor.id.equals(dto.primaryActorId)) {
            dto.primaryActorId = dto.coActorIds.isEmpty() ? null : dto.coActorIds.remove(0);
            return true;
        }
        return dto.coActorIds.remove(actor.id);
    }

    private UseCase findUseCaseByVpElementId(IUseCase vpUseCase) {
        if (currentModel == null || vpUseCase == null) return null;
        String id = vpUseCase.getId();
        for (UseCase uc : currentModel.allUseCases()) if (id != null && id.equals(uc.vpElementId)) return uc;
        return null;
    }

    private UseCase findUseCaseByVpObject(Object o) {
        return (o instanceof IUseCase) ? findUseCaseByVpElementId((IUseCase) o) : null;
    }

    private Actor findActorByVpElementId(String vpId) {
        if (currentModel == null || vpId == null) return null;
        for (Actor a : currentModel.allActors()) if (vpId.equals(a.vpElementId)) return a;
        return null;
    }

    /** L'attore VP e' gia' tracciato (in qualsiasi area)? Altrimenti se ne crea uno nell'area dello use case. */
    private Actor findOrCreateActor(IActor vpActor, FunctionalArea area) {
        Actor byId = area == null ? findActorByVpElementId(vpActor.getId()) : area.findActorByVpId(vpActor.getId());
        if (byId != null) return byId;
        Actor actor = ModelAssembler.findOrCreateActorByName(currentModel, area, safeTrim(vpActor.getName()).isEmpty() ? "Actor" : vpActor.getName());
        if (actor.vpElementId == null) actor.vpElementId = vpActor.getId();
        return actor;
    }

    /** Ricalcola i CFP dopo una modifica dell'utente, aggiorna lo stereotipo dello use case coinvolto e la UI. */
    private void recomputeAndPublish(String reason, UseCase affected) {
        if (currentModel == null || recomputing) return;
        recomputing = true;
        try {
            CosmicCalculator calculator = new CosmicCalculator();
            lastReport = calculator.compute(currentModel);
            calculator.applyViolationFlags(currentModel, lastReport);
            if (affected != null) {
                suppressSync.incrementAndGet();
                try {
                    VisualFeedbackApplier.applyToUseCase(affected, findUseCaseReport(lastReport, affected.id));
                } catch (Exception ex) {
                    System.out.println("[COSMIC AI] Feedback visivo non applicato: " + ex);
                } finally {
                    suppressSync.decrementAndGet();
                }
            }
            markDirty();
            CosmicAnalysisListener ui = uiListener();
            if (ui != null) ui.onModelSynchronized(currentModel, lastReport, reason);
            publishCurrentScope();
        } finally {
            recomputing = false;
        }
    }

    /** CFP "nello scope" del diagramma attivo (Epic 3) + totale di progetto, verso la UI. Solo EDT. */
    private void publishCurrentScope() {
        publishCurrentScope(false);
    }

    /**
     * v6.0 - Il watcher lo chiama ogni {@value #DIAGRAM_SCOPE_WATCHER_INTERVAL_MS} ms. Ricalcolare
     * {@code computeScoped(...)} (scansione di tutti gli use case) ha senso solo se e' cambiato qualcosa: il diagramma
     * attivo (id e nome), il modello (contatore di revisione e report) o il destinatario (dialog riaperto). Altrimenti il
     * giro costa solo una lettura di {@code getActiveDiagram()}.
     *
     * @param force ripubblica comunque (es. la UI ha appena ricevuto un albero nuovo)
     */
    private void publishCurrentScope(boolean force) {
        CosmicAnalysisListener ui = state.panel();
        CosmicJsonModel model = currentModel;
        CosmicReport total = lastReport;
        if (ui == null || model == null || total == null) return;
        IDiagramUIModel active;
        try {
            active = ApplicationManager.instance().getDiagramManager().getActiveDiagram();
        } catch (Exception ex) {
            return;
        }
        String id = active == null ? null : active.getId();
        String name = active == null ? null : active.getName();
        if (!force && ui == publishedUi && total == publishedReport && modelRevision == publishedRevision
                && Objects.equals(id, lastActiveDiagramId) && Objects.equals(name, publishedDiagramName)) {
            return;                                   // ne' diagramma ne' modello cambiati: niente ricalcolo
        }
        Set<String> ids = new HashSet<>();
        if (id != null) for (UseCase uc : model.allUseCases()) if (id.equals(uc.diagramId)) ids.add(uc.id);
        CosmicReport scoped = new CosmicCalculator().computeScoped(model, ids);
        lastActiveDiagramId = id;
        publishedDiagramName = name;
        publishedRevision = modelRevision;
        publishedReport = total;
        publishedUi = ui;
        scopeComputations++;
        ui.onScopeChanged(name, scoped, total);
    }

    /** Quante volte e' stato davvero ricalcolato lo scope (test e diagnostica). */
    private int scopeComputations;

    int scopeComputationCount() { return scopeComputations; }

    private static Object endOf(Object relationship, String getter) {
        return VpProjectReader.endOf(relationship, getter);
    }

    private static String safeTrim(String s) { return s == null ? "" : s.trim(); }

    // ======================================================================
    // v4.0 - Persistenza del modello COSMIC nel file .vpp
    // ======================================================================

    /** Segna il modello come modificato: verra' scritto nel progetto tra {@link #PERSIST_DEBOUNCE_MS} ms (EDT). */
    private void markDirty() {
        if (currentModel == null) return;
        modelRevision++;                 // v6.0: invalida la cache di publishCurrentScope
        markDataDirty();
    }

    /** Dati da scrivere (chat, scheda, storico) anche senza un modello. */
    private void markDataDirty() {
        persistDirty = true;
        if (persistTimer != null) persistTimer.restart();
    }

    private void persistAfterRun() {
        persistDirty = true;
        flushPersistence();
    }

    /**
     * v10.1.4 - Scrive nel progetto (proprieta', compresse) modello e requisiti, log, chat, scheda e storico: solo cio' che e' cambiato.
     * Solo EDT. Non scrive mai in un progetto diverso da quello a cui i dati appartengono. Il file si aggiorna quando l'utente salva.
     */
    private void flushPersistence() {
        if (!persistDirty) return;
        IProject active = ApplicationManager.instance().getProjectManager().getProject();
        if (active == null) return;
        boolean modelHere = currentModel != null && isModelOf(active);
        boolean dataHere = ProjectIdentity.same(dataIdentity, ProjectIdentity.of(active));
        if (!modelHere && !dataHere) return;
        suppressSync.incrementAndGet();
        try {
            ProjectData.Store store = ProjectData.of(active);
            if (modelHere) {
                modelProject = active;
                // requisiti originali inclusi: servono a "Valida Modello vs Requisiti" anche dopo un riavvio di VP
                String json = CosmicModelSerializer.toJson(currentModel, lastChunks, lastSectionScenarios, lastStructure);
                if (ProjectData.write(store, ProjectData.MODEL, json) && !privacyNoted) {
                    privacyNoted = true;
                    state.onLog(Msg.get("log.privacy"));
                }
            }
            if (dataHere) {
                LogStore logs = state.logs();
                ChatStore chat = state.chat();
                if (logs.revision() != savedLogRevision) {
                    savedLogRevision = logs.revision();
                    ProjectData.write(store, ProjectData.LOG, logs.isEmpty() ? null : logs.toJson());
                }
                if (chat.revision() != savedChatRevision) {
                    savedChatRevision = chat.revision();
                    ProjectData.write(store, ProjectData.CHAT, chat.entries().isEmpty() ? null : chat.toJson());
                }
                if (strategyDirty) {
                    ProjectData.write(store, ProjectData.STRATEGY, strategy.isEmpty() ? null : strategy.toJson());
                    strategyDirty = false;
                }
                if (historyDirty) {
                    ProjectData.write(store, ProjectData.HISTORY, history.isEmpty() ? null : RunRecord.toJson(history));
                    historyDirty = false;
                }
            }
            persistDirty = false;
            lastPersistError = null;
        } catch (RuntimeException e) {
            persistDirty = false;      // niente tempesta di tentativi: si riprova alla prossima modifica (o al salvataggio del .vpp)
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            if (!msg.equals(lastPersistError)) {          // un solo avviso per errore, non uno per ogni salvataggio
                lastPersistError = msg;
                state.onLog(Msg.get("log.persistFailed", msg));
            }
        } finally {
            suppressSync.decrementAndGet();
        }
    }

    /** Il manifest (e i movimenti senza testo) dell'analisi appena chiusa: va nello storico del progetto e nel foglio "Esecuzione". */
    private void recordRun(CosmicJsonModel model, String outcome, String processed) {
        RunRecord run = new RunRecord();
        CosmicSettings.Snapshot cfg = cfg();
        java.util.Map<String, String> m = run.manifest;
        m.put(Msg.get("manifest.date"), new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date()));
        m.put(Msg.get("manifest.operation"), Msg.get("manifest.operation.value", runKind, outcome, processed));
        m.put(Msg.get("manifest.version"), PLUGIN_VERSION);
        m.put(Msg.get("manifest.profile"), Msg.get(cfg.validated() ? "set.profile.validated" : "set.profile.experimental"));
        m.put(Msg.get("manifest.model"), cfg.modelName);
        if (!runQuantization.isEmpty()) m.put(Msg.get("manifest.quantization"), runQuantization);
        m.put(Msg.get("manifest.context"), runContext > 0 ? String.valueOf(runContext) : Msg.get("manifest.context.unknown"));
        m.put(Msg.get("manifest.structureParams"), Msg.get("manifest.structureParams.value", STRUCTURE_REASONING,
                cfg.effective(CosmicSettings.PARALLEL)));
        m.put(Msg.get("manifest.measureParams"), MeasureConfig.current().tag());
        m.put(Msg.get("manifest.prompts"), callLog.promptsFingerprint());
        m.put(Msg.get("manifest.document"), runDocumentSha);
        m.put(Msg.get("manifest.duration"), formatDuration(System.currentTimeMillis() - runStart));
        m.put(Msg.get("manifest.calls"), callLog.size() + " " + callLog.byKind());
        m.put(Msg.get("manifest.tokens"), Msg.get("manifest.tokens.value", callLog.promptTokens(), callLog.completionTokens()));
        run.takeMeasures(model, lastReport == null ? 0 : lastReport.totalCfp);
        history.add(run);
        while (history.size() > cfg.getInt(CosmicSettings.KEPT_RUNS)) history.remove(0);
        historyDirty = true;
    }

    /** La scheda di strategia del progetto attivo (copia); misuratore e organizzazione vuoti si precompilano dalle impostazioni. */
    public Strategy strategy() {
        Strategy copy = Strategy.fromJson(strategy.toJson());
        CosmicSettings.Snapshot cfg = CosmicSettings.load();
        if (copy.get("measurer").isEmpty()) copy.set("measurer", cfg.get(CosmicSettings.MEASURER));
        if (copy.get("organization").isEmpty()) copy.set("organization", cfg.get(CosmicSettings.ORGANIZATION));
        return copy;
    }

    public void saveStrategy(Strategy s) {
        runOnEdt(() -> {
            strategy = Strategy.fromJson(s.toJson());
            strategyDirty = true;
            if (dataIdentity == null) dataIdentity = currentIdentity();
            persistDirty = true;
            flushPersistence();
            state.onLog(Msg.get("log.strategySaved"));
        });
    }

    /**
     * v10.1.4 - "Rimuovi i dati COSMIC dal progetto": modello, requisiti, log, chat, scheda e storico. I diagrammi di VP restano.
     * @return false se c'e' un'analisi in corso o nessun progetto
     */
    public boolean removeProjectData() {
        IProject active = ApplicationManager.instance().getProjectManager().getProject();
        if (active == null || state.isRunning()) return false;
        suppressSync.incrementAndGet();
        try {
            ProjectData.Store store = ProjectData.of(active);
            ProjectData.removeAll(store);
            store.set(NO_SIDECAR, "1");            // un vecchio .cosmic.json non deve rientrare alla prossima apertura
        } finally {
            suppressSync.decrementAndGet();
        }
        clearModelState();
        dataIdentity = ProjectIdentity.of(active);
        state.onLog(Msg.get("log.dataRemoved",
                ProjectModelStore.projectFileOrNull(active) == null ? "." : Msg.get("log.dataRemoved.sidecar")));
        return true;
    }

    private static final String NO_SIDECAR = "cosmic.nosidecar";

    /** Log, chat, scheda e storico del progetto {@code project}; {@code reload}: il progetto e' stato riaperto. */
    private void loadProjectData(IProject project, boolean reload) {
        ProjectIdentity identity = ProjectIdentity.of(project);
        boolean same = ProjectIdentity.same(dataIdentity, identity);
        if (same && !reload) {
            dataIdentity = identity;
            return;
        }
        if (dataIdentity != null || reload) resetProjectData();
        dataIdentity = identity;
        try {
            ProjectData.Store store = ProjectData.of(project);
            state.logs().restore(ProjectData.read(store, ProjectData.LOG));
            state.chat().restore(ProjectData.read(store, ProjectData.CHAT));
            strategy = Strategy.fromJson(ProjectData.read(store, ProjectData.STRATEGY));
            history.clear();
            history.addAll(RunRecord.fromJson(ProjectData.read(store, ProjectData.HISTORY)));
            savedLogRevision = state.logs().revision();
            savedChatRevision = state.chat().revision();
        } catch (RuntimeException e) {
            state.onLog(Msg.get("log.dataUnreadable", e.getMessage()));
        }
        CosmicAnalysisListener panel = state.panel();
        if (panel != null) {
            panel.onLogReplay(state.logs().current());
            panel.onChatReplay(state.chat().entries());
        }
    }

    private void resetProjectData() {
        state.resetProjectData();
        dataIdentity = null;
        strategy = new Strategy();
        history.clear();
        strategyDirty = false;
        historyDirty = false;
        privacyNoted = false;
        savedLogRevision = state.logs().revision();
        savedChatRevision = state.chat().revision();
    }

    /** Subito prima del salvataggio del .vpp: il progetto deve contenere modello, log e chat aggiornati. */
    private void handleProjectPreSave(IProject project) {
        try {
            onEdtAndWait(() -> {
                persistDirty = true;
                flushPersistence();
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Dopo il salvataggio del .vpp: il file ha il suo percorso definitivo (primo salvataggio / Salva con nome). */
    private void handleProjectSaved(IProject project) {
        SwingUtilities.invokeLater(() -> {
            ProjectIdentity identity = ProjectIdentity.of(project);
            if (project == watchedProject) {
                if (dataIdentity != null && ProjectIdentity.same(watchedIdentity, dataIdentity)) dataIdentity = identity;
                watchedIdentity = identity;
            }
            if (currentModel == null || modelProject != project) return;
            modelIdentity = identity;                               // v6.0: adotta il nuovo percorso
            if (state.isRunning()) runIdentity = identity;
        });
    }

    /**
     * v6.0 - File > New Project: il modello COSMIC del progetto precedente NON appartiene al nuovo. Si azzera subito
     * tutto (modello, report, requisiti, chat, generatore) e si avvisa la UI con {@code onModelCleared()}, senza
     * aspettare il giro del watcher.
     */
    private void handleProjectNewed(IProject project) {
        SwingUtilities.invokeLater(() -> {
            if (state.isRunning()) cancelAnalysis();                // la run apparteneva al progetto che si sta chiudendo
            IProject active = project != null ? project : ApplicationManager.instance().getProjectManager().getProject();
            modelChangeListener.detachAllPropertyListeners();
            clearModelState();
            if (active != null) {
                bindProject(active);
                loadProjectData(active, false);
            }
        });
    }

    private void handleProjectAfterOpened(IProject project) {
        SwingUtilities.invokeLater(() -> {
            IProject active = project != null ? project : ApplicationManager.instance().getProjectManager().getProject();
            if (active == null) return;
            if (state.isRunning() && !sameRunProject(active)) cancelAnalysis();
            bindProject(active);                                    // listener + PropertyChangeListener sugli elementi gia' presenti
            loadPersistedModel(active, true);                       // forza il ricaricamento del progetto appena aperto
        });
    }

    /** true se {@code project} e' il progetto (logico) a cui appartiene il modello in memoria. */
    private boolean isModelOf(IProject project) {
        return project != null && ProjectIdentity.same(modelIdentity, ProjectIdentity.of(project));
    }

    /**
     * v6.0 - Azzera TUTTO lo stato in memoria legato a un progetto ({@code currentModel, lastReport, lastChunks, chat,
     * activeGenerator}, id noti, persistenza pendente) e notifica la UI con {@code onModelCleared()}. Non tocca mai il
     * sidecar su disco. Solo EDT.
     */
    private void clearModelState() {
        currentModel = null;
        lastReport = null;
        lastChunks = Collections.emptyList();
        lastSectionScenarios = Collections.emptyList();
        lastStructure = null;
        knownUseCaseIds = new HashSet<>();
        activeGenerator = null;
        persistDirty = false;
        if (persistTimer != null) persistTimer.stop();
        resetProjectData();
        modelProject = null;
        modelIdentity = null;
        lastPersistError = null;
        manualUseCaseCounter = 0;
        modelRevision++;
        publishedReport = null;
        publishedUi = null;
        lastActiveDiagramId = null;
        publishedDiagramName = null;
        CosmicAnalysisListener ui = uiListener();
        if (ui != null) ui.onModelCleared();
    }

    /**
     * Ripopola il modello dal progetto (se contiene un JSON COSMIC), lo riconcilia con quello che c'e' davvero sul
     * canvas e lo pubblica sulla UI. Se il progetto non ha un modello salvato e prima era attivo quello di un altro
     * progetto, lo stato viene azzerato (mai mescolare due progetti). Solo EDT; idempotente.
     *
     * @param reload true (progetto appena aperto): rilegge il sidecar anche se il modello in memoria e' dello stesso progetto
     */
    private void loadPersistedModel(IProject project, boolean reload) {
        if (project == null || (state.isRunning() && sameRunProject(project))) return;
        boolean sameProject = currentModel != null && isModelOf(project);
        if (sameProject && !reload) {                                    // il modello in memoria e' gia' quello di questo progetto
            modelProject = project;
            modelIdentity = ProjectIdentity.of(project);
            loadProjectData(project, false);
            return;
        }
        boolean foreignState = (currentModel != null || modelIdentity != null) && !isModelOf(project);
        CosmicAnalysisListener ui = uiListener();

        if (foreignState) clearModelState();          // il vecchio stato va svuotato PRIMA di mostrare qualunque cosa
        loadProjectData(project, reload);

        String json = null;
        boolean migrated = false;
        try {
            ProjectData.Store store = ProjectData.of(project);
            json = ProjectData.read(store, ProjectData.MODEL);
            if (json == null && !"1".equals(store.get(NO_SIDECAR))) {
                json = ProjectModelStore.load(project);             // salvataggio fino alla v10.1.3: si importa una volta
                migrated = json != null;
            }
        } catch (ProjectModelStore.StoreException | RuntimeException e) {
            state.onLog(Msg.get("log.modelUnusable", e.getMessage()));
        }

        if (json == null) {
            if (currentModel == null) {
                modelProject = project;
                modelIdentity = ProjectIdentity.of(project);
            }
            modelChangeListener.attachToExistingElements(project);
            return;
        }

        applyStoredModel(project, json, migrated);
    }

    /**
     * v10.1.4 - "Importa un vecchio .cosmic.json": il modello del file prende il posto di quello del progetto.
     *
     * @return false se c'e' un'analisi in corso, nessun progetto o il file non si legge
     */
    public boolean importModelFile(File file) {
        IProject active = ApplicationManager.instance().getProjectManager().getProject();
        if (active == null || state.isRunning()) {
            state.onLog(Msg.get("log.importRefused"));
            return false;
        }
        String json;
        try {
            json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).replace("\uFEFF", "");
            CosmicModelSerializer.fromJson(json);              // prima di toccare il progetto
        } catch (IOException | RuntimeException e) {
            state.onLog(Msg.get("log.importFailed", e.getMessage()));
            return false;
        }
        loadProjectData(active, false);
        applyStoredModel(active, json, false);
        markDirty();
        ProjectData.of(active).set(NO_SIDECAR, "");
        state.onLog(Msg.get("log.importDone", file.getName()));
        return true;
    }

    /** Il JSON diventa il modello del progetto, riallineato con VP e pubblicato sul pannello. Solo EDT. */
    private void applyStoredModel(IProject project, String json, boolean migrated) {
        CosmicAnalysisListener ui = uiListener();
        CosmicJsonModel model;
        List<UseCaseChunk> restoredChunks;
        List<UseCaseChunk.SectionScenario> restoredSections;
        StructureRecord restoredStructure;
        try {
            model = CosmicModelSerializer.fromJson(json);
            restoredChunks = CosmicModelSerializer.chunksFromJson(json);   // requisiti originali (vuoti nei file v1)
            restoredSections = CosmicModelSerializer.sectionScenariosFromJson(json);   // v8.0 (assenti nei file precedenti)
            restoredStructure = CosmicModelSerializer.structureFromJson(json);          // v10.0 (assente nei file precedenti: null)
        } catch (RuntimeException e) {
            state.onLog(Msg.get("log.modelUnreadable", e.getMessage()));
            return;
        }

        List<String> notes = new ArrayList<>();
        boolean changed = syncModelWithVp(project, model, notes);

        currentModel = model;
        modelProject = project;
        modelIdentity = ProjectIdentity.of(project);
        lastChunks = restoredChunks;
        lastSectionScenarios = restoredSections;
        lastStructure = restoredStructure;
        activeGenerator = null;
        knownUseCaseIds = new HashSet<>();
        for (UseCase uc : model.allUseCases()) knownUseCaseIds.add(uc.id);
        manualUseCaseCounter = 0;
        modelRevision++;
        CosmicCalculator calculator = new CosmicCalculator();
        lastReport = calculator.compute(model);
        calculator.applyViolationFlags(model, lastReport);
        if (changed || migrated) markDirty();
        if (migrated) {
            state.onLog(Msg.get("log.sidecarImported", ProjectModelStore.locationOf(project)));
        }
        modelChangeListener.attachToExistingElements(project);            // v6.0: rename in tempo reale anche dopo la riapertura

        if (ui != null) {
            ui.onLog("Modello COSMIC ripristinato dal progetto: " + model.useCaseCount() + " use case, "
                    + lastReport.totalCfp + " CFP totali, "
                    + (restoredChunks.isEmpty() ? "nessun requisito originale salvato (validazione: ricollega il documento)."
                                                : restoredChunks.size() + " requisiti originali per la validazione."));
            if (model.migratedFromFlatSchema) {
                ui.onLog("  NOTA: salvataggio di una versione precedente (use case senza aree funzionali): gli use case sono stati "
                        + "raggruppati per sottosistema. Riesegui l'analisi dal documento per ottenere le aree funzionali vere.");
            }
            for (String n : notes) ui.onLog("  riconciliazione: " + n);
            ui.onAnalysisCompleted(model, lastReport);
        }
        publishCurrentScope(true);
    }

    // ----------------------------------------------------------------------
    // Riconciliazione modello <-> progetto VP (Source of Truth = VP)
    // ----------------------------------------------------------------------

    /**
     * Allinea {@code model} a quello che c'e' davvero sul canvas di VP:
     * <ul>
     *   <li>use case cancellati su VP (anche mentre il plugin era chiuso) -> rimossi dal modello, con le loro relazioni;</li>
     *   <li>use case rinominati -> nome aggiornato; use case nuovi su VP -> aggiunti, NON misurati (si misurano con "Rimisura da VP");</li>
     *   <li>relazioni &lt;&lt;include&gt;&gt;/&lt;&lt;extend&gt;&gt; e associazioni attore-use case -> ricostruite da VP.</li>
     * </ul>
     * Salvaguardie contro un'enumerazione fallita (che cancellerebbe dati veri): se nessuno degli use case salvati e'
     * presente su VP non si rimuove nulla; se VP non restituisce alcuna relazione di un tipo, quelle del modello si conservano.
     *
     * @return true se il modello e' cambiato
     */
    private boolean syncModelWithVp(IProject project, CosmicJsonModel model, List<String> notes) {
        boolean changed = false;
        VpProjectReader.Snapshot snap = VpProjectReader.read(project);
        Map<String, VpProjectReader.UseCaseSnap> vpById = new LinkedHashMap<>();
        for (VpProjectReader.UseCaseSnap u : snap.useCases) vpById.put(u.vpId, u);

        // 1) use case cancellati su VP
        List<UseCase> gone = new ArrayList<>();
        int tracked = 0;
        for (UseCase uc : model.allUseCases()) {
            if (uc.vpElementId == null) continue;
            tracked++;
            if (vpById.containsKey(uc.vpElementId)) continue;
            IModelElement el = project.getModelElementById(uc.vpElementId);     // doppio controllo, indipendente dall'enumerazione
            if (!(el instanceof IUseCase)) gone.add(uc);
        }
        if (tracked > 0 && gone.size() == tracked) {
            notes.add("nessuno degli use case salvati e' presente nel progetto (progetto non ancora caricato del tutto, o modello "
                    + "appartenente a un altro file): non rimuovo nulla.");
            return false;
        }
        for (UseCase uc : gone) {
            model.removeUseCase(uc);                 // dall'area + include/extend di ogni altra area
            changed = true;
        }
        if (!gone.isEmpty()) {
            StringBuilder ids = new StringBuilder();
            for (UseCase uc : gone) ids.append(ids.length() == 0 ? "" : ", ").append(uc.id);
            notes.add(gone.size() + " use case non piu' presenti sul canvas, rimossi dal modello: " + ids);
        }

        // 2) rinomine e use case nuovi
        Map<String, UseCase> byVp = new LinkedHashMap<>();
        for (UseCase uc : model.allUseCases()) if (uc.vpElementId != null) byVp.put(uc.vpElementId, uc);
        int added = 0;
        int moved = 0;
        for (VpProjectReader.UseCaseSnap u : snap.useCases) {
            UseCase uc = byVp.get(u.vpId);
            if (uc == null) {
                uc = new UseCase();
                uc.id = nextManualUseCaseId(model);
                uc.vpElementId = u.vpId;
                uc.name = u.name.isEmpty() ? uc.id : u.name;
                addNewUseCase(areaForNewUseCase(model, u, null), uc);
                byVp.put(u.vpId, uc);
                added++;
                changed = true;
            } else {
                if (!u.name.isEmpty() && !u.name.equals(uc.name)) {
                    applyRename(uc, u.name);
                    changed = true;
                }
                if (relocateIfMoved(model, uc, u, notes)) {         // v6.4: spostato su VP in un altro contenitore/area
                    moved++;
                    changed = true;
                }
            }
        }
        if (moved > 0) notes.add(moved + " use case spostati su VP in un altro contenitore: area aggiornata nel modello.");
        if (added > 0) notes.add(added + " use case presenti su VP ma non nel modello: aggiunti senza misura (usa 'Rimisura da VP').");

        // 3) relazioni
        changed |= rebuildRelations(model, snap, byVp, notes);

        // 4) attori eliminati da VP e non piu' referenziati
        Set<String> referenced = new HashSet<>();
        for (UseCase uc : model.allUseCases()) {
            if (uc.primaryActorId != null) referenced.add(uc.primaryActorId);
            referenced.addAll(uc.coActorIds);
        }
        Set<String> vpActorIds = new HashSet<>();
        for (VpProjectReader.ActorSnap a : snap.actors) vpActorIds.add(a.vpId);
        if (!vpActorIds.isEmpty()) {
            changed |= model.removeActorsIf(a -> a.vpElementId != null && !vpActorIds.contains(a.vpElementId) && !referenced.contains(a.id));
        }
        return changed;
    }

    private boolean rebuildRelations(CosmicJsonModel model, VpProjectReader.Snapshot snap, Map<String, UseCase> byVp, List<String> notes) {
        boolean changed = false;

        // <<include>>: from = use case base, to = use case incluso
        boolean modelHasIncludes = false;
        boolean modelHasExtends = false;
        for (UseCase uc : model.allUseCases()) {
            if (!uc.includesIds.isEmpty()) modelHasIncludes = true;
            if (!uc.extendsList.isEmpty()) modelHasExtends = true;
        }
        if (!snap.includes.isEmpty() || !modelHasIncludes) {
            for (UseCase uc : model.allUseCases()) {
                if (uc.vpElementId == null) continue;
                List<String> fresh = new ArrayList<>();
                for (VpProjectReader.LinkSnap l : snap.includes) {
                    UseCase target = uc.vpElementId.equals(l.fromVpId) ? byVp.get(l.toVpId) : null;
                    if (target != null && target != uc && !fresh.contains(target.id)) fresh.add(target.id);
                }
                if (!fresh.equals(uc.includesIds)) { uc.includesIds.clear(); uc.includesIds.addAll(fresh); changed = true; }
            }
        } else {
            notes.add("nessuna relazione <<include>> letta da VP: conservo quelle del modello.");
        }

        // <<extend>>: from = use case estensione, to = use case base
        if (!snap.extendsLinks.isEmpty() || !modelHasExtends) {
            for (UseCase uc : model.allUseCases()) {
                if (uc.vpElementId == null) continue;
                List<CosmicJsonModel.ExtendRelation> fresh = new ArrayList<>();
                for (VpProjectReader.LinkSnap l : snap.extendsLinks) {
                    UseCase base = uc.vpElementId.equals(l.fromVpId) ? byVp.get(l.toVpId) : null;
                    if (base == null || base == uc) continue;
                    CosmicJsonModel.ExtendRelation rel = new CosmicJsonModel.ExtendRelation();
                    rel.targetId = base.id;
                    rel.extensionPoint = "";
                    for (CosmicJsonModel.ExtendRelation old : uc.extendsList) {
                        if (base.id.equals(old.targetId) && old.extensionPoint != null) rel.extensionPoint = old.extensionPoint;
                    }
                    boolean dup = false;
                    for (CosmicJsonModel.ExtendRelation f : fresh) if (f.targetId.equals(rel.targetId)) dup = true;
                    if (!dup) fresh.add(rel);
                }
                boolean same = fresh.size() == uc.extendsList.size();
                for (int i = 0; same && i < fresh.size(); i++) same = fresh.get(i).targetId.equals(uc.extendsList.get(i).targetId);
                if (!same) { uc.extendsList.clear(); uc.extendsList.addAll(fresh); changed = true; }
            }
        } else {
            notes.add("nessuna relazione <<extend>> letta da VP: conservo quelle del modello.");
        }

        // associazioni attore - use case
        boolean modelHasActors = false;
        for (UseCase uc : model.allUseCases()) if (uc.primaryActorId != null) modelHasActors = true;
        if (!snap.associations.isEmpty() || !modelHasActors) {
            for (UseCase uc : model.allUseCases()) {
                if (uc.vpElementId == null) continue;
                List<String> actorIds = new ArrayList<>();
                for (VpProjectReader.LinkSnap l : snap.associations) {
                    if (!uc.vpElementId.equals(l.toVpId)) continue;
                    Actor a = resolveActor(model, snap, model.areaOf(uc), l.fromVpId);
                    if (a != null && !actorIds.contains(a.id)) actorIds.add(a.id);
                }
                String primary = actorIds.contains(uc.primaryActorId) ? uc.primaryActorId : (actorIds.isEmpty() ? null : actorIds.get(0));
                List<String> co = new ArrayList<>(actorIds);
                if (primary != null) co.remove(primary);
                boolean same = java.util.Objects.equals(primary, uc.primaryActorId) && co.equals(uc.coActorIds);
                if (!same) {
                    uc.primaryActorId = primary;
                    uc.coActorIds.clear();
                    uc.coActorIds.addAll(co);
                    changed = true;
                }
            }
        } else {
            notes.add("nessuna associazione attore-use case letta da VP: conservo gli attori del modello.");
        }
        return changed;
    }

    private static Actor resolveActor(CosmicJsonModel model, VpProjectReader.Snapshot snap, FunctionalArea area, String actorVpId) {
        Actor inArea = area == null ? model.findActorByVpId(actorVpId) : area.findActorByVpId(actorVpId);   // v5.1: l'IActor puo' essere condiviso tra aree
        if (inArea != null) return inArea;
        for (VpProjectReader.ActorSnap s : snap.actors) {
            if (!s.vpId.equals(actorVpId)) continue;
            Actor a = ModelAssembler.findOrCreateActorByName(model, area, s.name.isEmpty() ? "Actor" : s.name);
            if (a.vpElementId == null) a.vpElementId = actorVpId;
            return a;
        }
        return null;
    }

    private String nextManualUseCaseId(CosmicJsonModel model) {
        Set<String> ids = new HashSet<>();
        for (UseCase uc : model.allUseCases()) ids.add(uc.id);
        int n = manualUseCaseCounter;
        String id;
        do { id = "UC-USER-" + (++n); } while (ids.contains(id));
        manualUseCaseCounter = n;
        return id;
    }

    /**
     * v6.4 - Lo use case e' gia' nel modello ma su VP sta in un contenitore diverso da quello della sua area: l'utente l'ha spostato.
     * Si sposta SOLO con prove chiare (mai per un'enumerazione incompleta o un contenitore rinominato):
     * <ul>
     *   <li>lo snapshot ha un contenitore con nome (anche oltre un System Boundary anonimo);</li>
     *   <li>nessun antenato dello use case e' il System Boundary/package registrato per l'area corrente
     *       (se l'area ha id registrati), oppure l'area corrente e' quella di default ("General");</li>
     *   <li>l'area di destinazione e' un'altra (esistente per id/nome del contenitore, oppure nuova col nome del contenitore).</li>
     * </ul>
     */
    private static boolean relocateIfMoved(CosmicJsonModel model, UseCase uc, VpProjectReader.UseCaseSnap u, List<String> notes) {
        FunctionalArea current = model.areaOf(uc);
        if (current == null || u.areaContainer() == null) return false;
        boolean defaultArea = CosmicJsonModel.DEFAULT_AREA_ID.equals(current.id);
        boolean hasIds = current.vpSystemId != null || current.vpPackageId != null;
        if (!defaultArea) {
            if (!hasIds) return false;                              // area senza contenitori registrati: non si puo' dire che e' stato spostato
            for (VpProjectReader.ContainerSnap c : u.ancestors) {
                if (c.vpId != null && (c.vpId.equals(current.vpSystemId) || c.vpId.equals(current.vpPackageId))) return false;   // e' ancora dentro
            }
        }
        FunctionalArea target = areaForNewUseCase(model, u, null);
        if (target == null || target == current) return false;
        String oldSubsystem = current.subsystem == null ? "" : current.subsystem.trim();
        String ucSubsystem = uc.subsystem == null ? "" : uc.subsystem.trim();
        if (!model.moveUseCase(uc, target)) return false;
        if (ucSubsystem.equals(oldSubsystem)) {                     // il sottosistema era quello ereditato dall'area: segue l'area
            uc.subsystem = target.subsystem;
        }
        if (uc.diagramId == null) uc.diagramId = target.diagramId;
        notes.add("[" + uc.id + "] " + uc.name + ": spostato dall'area '" + current.label() + "' a '" + target.label() + "'.");
        return true;
    }

    private static void applyRename(UseCase dto, String newName) {
        String old = dto.name;
        dto.name = newName;
        for (FunctionalProcess fp : dto.functionalProcesses) {
            if (fp.fpName == null || fp.fpName.equals(old)) fp.fpName = newName;
            else if (old != null && fp.fpName.startsWith(old + " - ")) fp.fpName = newName + fp.fpName.substring(old.length());
        }
    }

    private static int countUnmeasuredSentences(CosmicJsonModel model) {
        int n = 0;
        for (UseCase uc : model.allUseCases())
            for (FunctionalProcess fp : uc.functionalProcesses)
                for (SubProcess sp : fp.subProcesses) if (sp.unmeasured) n++;
        return n;
    }

    private static boolean hasAnySubProcess(UseCase uc) {
        for (FunctionalProcess fp : uc.functionalProcesses) if (!fp.subProcesses.isEmpty()) return true;
        return false;
    }

    // ======================================================================
    // v4.0 - Correzione manuale dei Data Movement (human-in-the-loop)
    // ======================================================================

    /** Campo di un sotto-processo modificabile dall'utente. */
    public enum ManualField { FUNCTIONAL_USER, DATA_MOVEMENT, DATA_GROUP, OBJECT_OF_INTEREST }

    /**
     * Applica la correzione di UNA cella della tabella dei data movement, ricalcola SUBITO i CFP (nessuna chiamata
     * all'LLM), aggiorna stereotipi {@code <<CFP:N>>}/{@code <<Violation>>} e descrizione dello use case su VP,
     * notifica la UI e programma il salvataggio nel .vpp. Solo EDT. Rifiutata mentre un'analisi e' in corso.
     *
     * @param value per {@link ManualField#DATA_MOVEMENT}: Entry/Exit/Read/Write/E/X/R/W oppure "No data movement"/vuoto
     * @return true se la modifica e' stata applicata (false: riga non trovata, valore non valido o nessun cambiamento)
     */
    public boolean applyManualEdit(String ucId, String fpId, int step, ManualField field, String value) {
        CosmicJsonModel model = currentModel;
        if (model == null || state.isRunning()) return false;
        UseCase uc = null;
        for (UseCase u : model.allUseCases()) if (u.id != null && u.id.equals(ucId)) uc = u;
        if (uc == null) return false;
        SubProcess target = null;
        for (FunctionalProcess fp : uc.functionalProcesses) {
            if (fpId != null && !fpId.equals(fp.fpId)) continue;
            for (SubProcess sp : fp.subProcesses) if (sp.step == step) target = sp;
        }
        if (target == null) return false;

        String text = value == null ? "" : value.trim();
        String description;
        switch (field) {
            case DATA_MOVEMENT: {
                String type = CosmicMicroLoop.canonicalMovement(text);
                if (CosmicMicroLoop.INVALID.equals(type)) return false;
                if (java.util.Objects.equals(type, target.dataMovementType) && !target.unmeasured) return false;
                target.dataMovementType = type;
                description = "data movement -> " + (type == null ? "No data movement" : type);
                break;
            }
            case FUNCTIONAL_USER:
                if (java.util.Objects.equals(emptyToNull(text), target.functionalUser)) return false;
                target.functionalUser = emptyToNull(text);
                description = "functional user -> " + text;
                break;
            case DATA_GROUP:
                if (java.util.Objects.equals(emptyToNull(text), target.dataGroup)) return false;
                target.dataGroup = emptyToNull(text);
                description = "data group -> " + text;
                break;
            case OBJECT_OF_INTEREST:
                if (java.util.Objects.equals(emptyToNull(text), target.objectOfInterest)) return false;
                target.objectOfInterest = emptyToNull(text);
                description = "object of interest -> " + text;
                break;
            default:
                return false;
        }
        target.manuallyEdited = true;
        target.unmeasured = false;
        recomputeAndPublish("Modifica manuale [" + uc.id + "] passo " + step + ": " + description + ". CFP ricalcolati.", uc);
        return true;
    }

    private static String emptyToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    // ======================================================================
    // v4.0 - "Rimisura da VP": Visual Paradigm come Source of Truth
    // ======================================================================

    /** Uno use case letto da VP, con quello che serve per decidere se rimisurarlo. */
    private static final class RemeasureItem {
        final String ucId;
        final String name;
        final String spec;
        final String fingerprint;
        final boolean measure;

        RemeasureItem(String ucId, String name, String spec, String fingerprint, boolean measure) {
            this.ucId = ucId;
            this.name = name;
            this.spec = spec;
            this.fingerprint = fingerprint;
            this.measure = measure;
        }
    }

    /**
     * Rilegge dal canvas di VP nome e testo (campo Specification/Description) di OGNI use case, li invia alla pipeline
     * Split + Micro-Loop e ricalcola l'albero; poi riallinea relazioni &lt;&lt;include&gt;&gt;/&lt;&lt;extend&gt;&gt;, attori ed
     * eventuali use case cancellati con lo stato reale di VP.
     *
     * @param onlyChanged true: rimisura solo use case nuovi, con testo/nome modificato dall'ultima misura o con frasi non
     *                    misurate; gli altri conservano la misura (comprese le correzioni manuali). false: rimisura tutto
     *                    (le correzioni manuali vengono sovrascritte).
     */
    public void remeasureFromVp(boolean onlyChanged) {
        if (!beginRun(true, "rimisura da VP")) return;
        submitRun(() -> runRemeasure(onlyChanged, state));
    }

    private void runRemeasure(boolean onlyChanged, CosmicAnalysisListener ui) throws Exception {
        final long t0 = System.currentTimeMillis();

        // --- v6.4: come Analizza (v6.0), se l'LLM locale e' spento NON si tocca nulla (nemmeno il modello in memoria creato da planRemeasure) ---
        String unreachable = preflightLlm();
        if (unreachable != null) throw new LlmUnreachableException(unreachable);
        checkHealth(ui);

        // --- Fase 1 (EDT): fotografia di VP e piano di lavoro ---
        final List<RemeasureItem> items = new ArrayList<>();
        onEdtAndWait(() -> planRemeasure(onlyChanged, items, ui));
        final List<RemeasureItem> work = new ArrayList<>();
        for (RemeasureItem it : items) if (it.measure) work.add(it);
        final int total = work.size();
        postLog(ui, "[COSMIC AI] plugin v" + PLUGIN_VERSION + " (" + BUILD_FEATURES + ").");
        postLog(ui, "Rimisura da VP (" + (onlyChanged ? "solo use case nuovi/modificati" : "tutti gli use case") + "): "
                + items.size() + " use case nel progetto, " + total + " da misurare.");

        int done = 0;
        int failures = 0;
        int consecutiveFailures = 0;
        boolean aborted = false;
        String abortReason = null;
        List<String> failedIds = new ArrayList<>();

        // v7.0 - stesso motore dell'analisi: processi funzionali multipli, frammenti inclusi, generalizzazione. Gli use case NON da
        // rimisurare conservano la misura ma servono a espandere quelli modificati (ruolo e passi da VP).
        final Map<String, UseCase> modelById = new LinkedHashMap<>();
        final CosmicJsonModel remeasureModel = currentModel;
        if (remeasureModel != null) for (UseCase u : remeasureModel.allUseCases()) modelById.put(u.id, u);
        final List<UseCaseChunk> remeasureChunks = new ArrayList<>();
        final Set<String> workIds = new HashSet<>();
        for (RemeasureItem it : work) workIds.add(it.ucId);
        int chunkIndex = 0;
        for (RemeasureItem it : items) remeasureChunks.add(chunkFromSpec(it, ++chunkIndex, modelById.get(it.ucId)));
        final MeasureProgress progress = new MeasureProgress(ui, Math.max(1, total));
        final UseCaseMeasurer measurer = newMeasurer(remeasureChunks, progress);
        for (RemeasureItem it : items) {
            if (workIds.contains(it.ucId)) continue;
            UseCase known = modelById.get(it.ucId);
            measurer.seed(it.ucId, known != null && known.abstractUc ? UseCaseMeasurer.Role.ABSTRACT
                    : known != null && known.fragment ? UseCaseMeasurer.Role.FRAGMENT : UseCaseMeasurer.Role.CONCRETE);
        }
        final Map<String, RemeasureItem> itemById = new LinkedHashMap<>();
        for (RemeasureItem it : items) itemById.put(it.ucId, it);

        final List<RemeasureItem> queue = new ArrayList<>(work);
        int grandTotal = total;
        try {
            for (int qi = 0; qi < queue.size(); qi++) {
                checkCancelled();
                healthGate();
                final RemeasureItem it = queue.get(qi);
                final int shownTotal = grandTotal;
                progress.begin(done, estimate(t0, done, Math.max(1, shownTotal)));
                UseCaseChunk chunk = null;
                for (UseCaseChunk c : remeasureChunks) if (c.id.equals(it.ucId)) chunk = c;
                if (chunk != null) progress.onStage(chunk, "Step 1/2: split");

                UseCaseMeasurer.Outcome measured;
                try {
                    measured = measurer.measure(it.ucId);
                    if (measured == null) throw new IOException("use case non trovato nel motore di misura");
                    if (measured.failed()) { failures++; consecutiveFailures++; failedIds.add(it.ucId); }
                    else consecutiveFailures = 0;
                } catch (AnalysisCancelled | InterruptedException c) {
                    throw c;
                } catch (Exception e) {
                    measured = new UseCaseMeasurer.Outcome(chunk != null ? chunk : remeasureChunks.get(0));
                    measured.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    failures++;
                    consecutiveFailures++;
                    failedIds.add(it.ucId);
                    postLog(ui, "ERRORE su [" + it.ucId + "] " + it.name + ": " + measured.error + " (nessuna modifica al modello per questo use case).");
                }
                final int doneAfter = ++done;
                final UseCaseMeasurer.Outcome fMeasured = measured;
                final boolean[] wasFragment = new boolean[1];
                UseCase before = modelById.get(it.ucId);
                wasFragment[0] = before != null && before.fragment;
                onEdtAndWait(() -> commitRemeasured(it, fMeasured, doneAfter, shownTotal, ui));

                // v8.0 (G-2): i movimenti di uno use case incluso sono inseriti nei chiamanti: se cambia, anche chi lo include va rimisurato
                // (il suo corpo appena misurato e' in cache: non si ricalcola)
                if (!measured.failed() && !measurer.includersOf(it.ucId).isEmpty()) {
                    for (String includerId : measurer.includersOf(it.ucId)) {
                        RemeasureItem dep = itemById.get(includerId);
                        if (dep == null || workIds.contains(includerId) || dep.spec.isEmpty()) continue;
                        workIds.add(includerId);
                        measurer.forget(includerId);
                        queue.add(new RemeasureItem(dep.ucId, dep.name, dep.spec, dep.fingerprint, true));
                        grandTotal++;
                        postLog(ui, "[" + includerId + "] include [" + it.ucId + "], appena rimisurato: i suoi movimenti inseriti vanno aggiornati, sara' rimisurato.");
                    }
                }

                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    aborted = true;
                    abortReason = MAX_CONSECUTIVE_FAILURES + " use case consecutivi non misurabili: l'LLM non risponde o e' mal configurato "
                            + "(controlla la tab Impostazioni e che il server sia avviato).";
                    break;
                }
            }
        } catch (AnalysisCancelled | InterruptedException c) {
            Thread.interrupted();
            aborted = true;
            abortReason = "interrotta dall'utente";
        } catch (PipelineDriver.StopRun stop) {
            aborted = true;
            abortReason = stop.getMessage();
        }

        final boolean fAborted = aborted;
        final String fReason = abortReason;
        final int fDone = done;
        final int fTotal = grandTotal;
        final int fFailures = failures;
        final List<String> fFailed = failedIds;
        SwingUtilities.invokeLater(() -> finishRemeasure(ui, fDone, fTotal, fFailures, fFailed, fAborted, fReason, t0));
    }

    /**
     * v7.0 - Lo use case com'e' ORA su VP (testo del campo Specification) come chunk per il motore di misura. I metadati che il testo non
     * porta (Entry Condition, generalizzazione, extension point) vengono dal modello; gli include sono quelli scritti nel testo.
     */
    private UseCaseChunk chunkFromSpec(RemeasureItem it, int index, UseCase known) {
        List<String> lines = new ArrayList<>(Arrays.asList(it.spec.split("\\R")));
        List<String> includes = new ArrayList<>();
        for (UseCaseChunk.StepRow r : UseCaseChunk.parseRows(lines)) {
            String target = UseCaseChunk.includeTargetOf(r.text);
            if (target != null && !target.equals(it.ucId) && !includes.contains(target)) includes.add(target);
        }
        UseCaseChunk template = null;
        for (UseCaseChunk c : lastChunks) if (c.id.equals(it.ucId)) template = c;
        UseCaseChunk.Meta meta = UseCaseChunk.Meta.EMPTY;
        if (known != null) {
            meta = new UseCaseChunk.Meta(null, known.entryCondition, known.generalizesIds,
                    known.abstractUc || !known.generalizesIds.isEmpty());
        } else if (template != null) {
            meta = template.meta;
        }
        return UseCaseChunk.restore(index, it.ucId, it.name,
                template == null ? null : template.reference, template == null ? null : template.subsystem,
                template == null ? null : template.functionalAreaRef, template == null ? null : template.functionalAreaName,
                template == null ? Collections.<String>emptyList() : template.primaryActors, includes,
                template == null ? Collections.<String>emptyList() : template.declaredExtensionPoints,
                template != null && !template.extendsRefs.isEmpty() ? template.extendsRefs : extendsOf(known),
                lines, meta);
    }

    /** Le relazioni extend che il modello conosce (ricostruite da VP): valgono anche senza i requisiti salvati. */
    static List<UseCaseChunk.ExtendRef> extendsOf(UseCase uc) {
        List<UseCaseChunk.ExtendRef> out = new ArrayList<>();
        if (uc != null) for (CosmicJsonModel.ExtendRelation r : uc.extendsList) out.add(new UseCaseChunk.ExtendRef(r.targetId, r.extensionPoint));
        return out;
    }

    /** EDT: legge VP e prepara gli use case (nome aggiornato, nuovi use case creati nel modello). */
    private void planRemeasure(boolean onlyChanged, List<RemeasureItem> items, CosmicAnalysisListener ui) {
        VisualFeedbackApplier.setLogSink(ui::onLog);
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        if (project == null) throw new IllegalStateException("Nessun progetto aperto in Visual Paradigm.");
        VpProjectReader.Snapshot snap = VpProjectReader.read(project);
        if (snap.useCases.isEmpty()) {
            throw new IllegalStateException("Il progetto non contiene use case (oppure l'Open API non ha permesso di enumerarli).");
        }
        CosmicJsonModel model = currentModel;
        if (model == null || !isModelOf(project)) {
            model = new CosmicJsonModel();
            String vpName = project.getName();
            model.projectName = (vpName == null || vpName.trim().isEmpty()) ? "Progetto Visual Paradigm" : vpName.trim();   // v6.4
            currentModel = model;
            modelProject = project;
            modelIdentity = ProjectIdentity.of(project);
            lastChunks = Collections.emptyList();
            lastSectionScenarios = Collections.emptyList();
            lastStructure = null;
            knownUseCaseIds = new HashSet<>();
            manualUseCaseCounter = 0;
            modelRevision++;
        }
        if (!sameRunProject(project)) throw new AnalysisCancelled();
        runModel = model;
        Map<String, UseCase> byVp = new LinkedHashMap<>();
        for (UseCase uc : model.allUseCases()) if (uc.vpElementId != null) byVp.put(uc.vpElementId, uc);

        for (VpProjectReader.UseCaseSnap u : snap.useCases) {
            UseCase uc = byVp.get(u.vpId);
            if (uc == null) {
                uc = new UseCase();
                uc.id = nextManualUseCaseId(model);
                uc.vpElementId = u.vpId;
                uc.name = u.name.isEmpty() ? uc.id : u.name;
                String activeId = null;
                try {
                    IDiagramUIModel active = ApplicationManager.instance().getDiagramManager().getActiveDiagram();
                    activeId = active == null ? null : active.getId();
                } catch (Exception ignored) { }
                uc.diagramId = activeId;
                addNewUseCase(areaForNewUseCase(model, u, activeId), uc);
                byVp.put(u.vpId, uc);
            } else if (!u.name.isEmpty() && !u.name.equals(uc.name)) {
                applyRename(uc, u.name);
            }
            knownUseCaseIds.add(uc.id);

            String spec = UseCaseDescription.specificationOf(u.description, uc.id);
            String fingerprint = UseCaseDescription.fingerprint(uc.name, spec);
            boolean unchanged = fingerprint.equals(uc.specFingerprint);
            boolean needs = !spec.isEmpty()
                    && (!onlyChanged || !hasAnySubProcess(uc) || !unchanged || hasUnmeasuredSentence(uc));
            if (spec.isEmpty()) {
                ui.onLog("[" + uc.id + "] " + uc.name + ": campo Specification vuoto, use case non misurabile.");
            }
            items.add(new RemeasureItem(uc.id, uc.name, spec, fingerprint, needs));
        }
    }

    private static boolean hasUnmeasuredSentence(UseCase uc) {
        for (FunctionalProcess fp : uc.functionalProcesses)
            for (SubProcess sp : fp.subProcesses) if (sp.unmeasured) return true;
        return false;
    }

    /** EDT: sostituisce la misura di UN use case, ricalcola, aggiorna VP e l'albero (upsert del nodo). */
    private void commitRemeasured(RemeasureItem item, UseCaseMeasurer.Outcome measured, int done, int total, CosmicAnalysisListener ui) {
        CosmicJsonModel model = currentModel;
        if (model == null) return;
        UseCase uc = null;
        for (UseCase u : model.allUseCases()) if (item.ucId.equals(u.id)) uc = u;
        if (uc == null) return;                       // cancellato su VP durante la misura
        suppressSync.incrementAndGet();
        try {
            boolean nonMeasurable = measured.role != UseCaseMeasurer.Role.CONCRETE && !measured.failed();
            boolean keepOld = !nonMeasurable && (measured.functionalProcesses.isEmpty()
                    || measured.error != null
                    || (measured.unusable && hasAnySubProcess(uc)));
            if (nonMeasurable) {
                // frammento incluso o use case astratto: nessun processo funzionale proprio (e quindi nessun CFP ne' stereotipo)
                uc.functionalProcesses.clear();
                uc.fragment = measured.role == UseCaseMeasurer.Role.FRAGMENT;
                uc.abstractUc = measured.role == UseCaseMeasurer.Role.ABSTRACT;
                uc.inlinedFragmentIds.clear();
                if (measured.expanded != null) uc.inlinedFragmentIds.addAll(measured.expanded.inlinedFragmentIds);
                uc.notes.clear();
                uc.notes.addAll(measured.notes);
                uc.specFingerprint = item.fingerprint;
            } else if (keepOld) {
                if (measured.error == null) ui.onLog("[" + uc.id + "] nessuna frase misurata: conservo la misura precedente.");
            } else {
                uc.fragment = false;
                uc.functionalProcesses.clear();
                int n = 1;
                for (FunctionalProcess fp : measured.functionalProcesses) {
                    fp.fpId = "FP" + n;
                    if (fp.fpName == null || fp.fpName.trim().isEmpty()) {             // v8.0: lo scenario di sezione ha il suo nome
                        fp.fpName = measured.functionalProcesses.size() == 1 ? uc.name : uc.name + " - FP" + n;
                    }
                    uc.functionalProcesses.add(fp);
                    n++;
                }
                uc.mainScenario.clear();
                uc.exceptions.clear();
                for (FunctionalProcess fp : uc.functionalProcesses) {          // v6.4: tutti gli FP, non solo il primo
                    // v7.0: le frasi sostituite da un frammento o ereditate da un padre non sono testo di QUESTO use case
                    for (SubProcess sp : fp.subProcesses) if (sp.inlinedFrom == null) uc.mainScenario.add(sp.description);
                }
                uc.inlinedFragmentIds.clear();
                if (measured.expanded != null) uc.inlinedFragmentIds.addAll(measured.expanded.inlinedFragmentIds);
                uc.notes.clear();
                uc.notes.addAll(measured.notes);
                uc.specFingerprint = item.fingerprint;
                if (uc.primaryActorId == null && !uc.functionalProcesses.isEmpty()) {
                    String fu = ModelAssembler.firstEntryUser(uc.functionalProcesses.get(0));
                    if (fu != null) uc.primaryActorId = ModelAssembler.findOrCreateActorByName(model, model.areaOf(uc), fu).id;
                }
                FunctionalUserResolver.normalizeUseCase(model, uc);        // v7.2: stesso trattamento della prima misura
            }

            CosmicCalculator calculator = new CosmicCalculator();
            lastReport = calculator.compute(model);
            calculator.applyViolationFlags(model, lastReport);
            UseCaseReport ucReport = findUseCaseReport(lastReport, uc.id);
            try {
                VisualFeedbackApplier.applyToUseCase(uc, ucReport);     // <<CFP:N>> / <<Violation>> + blocco COSMIC nella descrizione
            } catch (Exception drawEx) {
                ui.onLog("Errore nell'aggiornamento di [" + uc.id + "] su VP: " + drawEx);
            }
            markDirty();
            publishCurrentScope();
            ui.onUseCaseProcessed(uc, ucReport, lastReport, done, total);
            ui.onProgress(done, total, "UC " + done + "/" + total + " rimisurato: [" + uc.id + "] " + uc.name
                    + " -> " + cfpText(ucReport));
        } finally {
            suppressSync.decrementAndGet();
        }
    }

    /** EDT: riallinea relazioni/attori/use case cancellati con lo stato ATTUALE di VP (l'utente puo' aver lavorato durante la misura). */
    private void finishRemeasure(CosmicAnalysisListener ui, int done, int total, int failures, List<String> failedIds,
                                 boolean aborted, String abortReason, long t0) {
        CosmicJsonModel model = currentModel;
        try {
            if (model == null || model != runModel) {
                ui.onLog(Msg.get("log.runDiscarded"));
                ui.onBusyStateChanged(false);
                return;
            }
            List<String> notes = new ArrayList<>();
            IProject project = ApplicationManager.instance().getProjectManager().getProject();
            if (model != null && project != null && isModelOf(project)) {
                suppressSync.incrementAndGet();
                try {
                    syncModelWithVp(project, model, notes);
                } finally {
                    suppressSync.decrementAndGet();
                }
            }
            if (model != null) {
                CosmicCalculator calculator = new CosmicCalculator();
                lastReport = calculator.compute(model);
                calculator.applyViolationFlags(model, lastReport);
                // v6.0 - stereotipi/descrizioni si riscrivono con la sync sospesa: senza suppressSync ogni setDescription()
                // rimbalzerebbe sui listener (property change) e rilancerebbe ricalcoli a cascata.
                suppressSync.incrementAndGet();
                try {
                    for (UseCase uc : model.allUseCases()) {
                        try {
                            VisualFeedbackApplier.applyToUseCase(uc, findUseCaseReport(lastReport, uc.id));
                        } catch (Exception ignored) { /* use case senza elemento su VP */ }
                    }
                } finally {
                    suppressSync.decrementAndGet();
                }
            }
            StringBuilder sum = new StringBuilder();
            sum.append(aborted ? "Rimisura INTERROTTA (" + abortReason + "): " : "Rimisura completata: ")
               .append(Math.max(0, done - failures)).append("/").append(total).append(" use case misurati");   // v6.1: solo quelli riusciti
            if (lastReport != null) sum.append(", ").append(lastReport.totalCfp).append(" CFP totali");
            sum.append(", ").append(failures).append(" non riusciti, in ").append(formatDuration(System.currentTimeMillis() - t0)).append(".");
            ui.onLog(sum.toString());
            if (!failedIds.isEmpty()) ui.onLog("Use case non rimisurati: " + String.join(", ", failedIds));
            for (String n : notes) ui.onLog("  riallineamento con VP: " + n);
            int unmeasured = model == null ? 0 : countUnmeasuredSentences(model);
            if (unmeasured > 0) ui.onLog(unmeasured + " frasi non misurate: evidenziate nella tab 'Struttura COSMIC'.");
            recordRun(model, aborted ? Msg.get("run.interrupted", abortReason) : Msg.get("run.completed"), done + "/" + total);
            markDirty();
            ui.onBusyStateChanged(false);
            persistAfterRun();
            if (model != null && lastReport != null) ui.onAnalysisCompleted(model, lastReport);
            publishCurrentScope();
        } catch (Exception e) {
            ui.onBusyStateChanged(false);
            ui.onAnalysisFailed(e);
        }
    }

    /** Divide su confini di riga uno scenario piu' lungo di {@code max} caratteri (stesso use case, piu' parti). */
    static List<String> splitIntoParts(String text, int max) {
        List<String> parts = new ArrayList<>();
        if (text.length() <= max) { parts.add(text); return parts; }
        StringBuilder cur = new StringBuilder();
        for (String line : text.split("\\R")) {
            if (cur.length() > 0 && cur.length() + line.length() + 1 > max) {
                parts.add(cur.toString());
                cur.setLength(0);
            }
            cur.append(line).append('\n');
        }
        if (cur.length() > 0) parts.add(cur.toString());
        return parts;
    }

    // ======================================================================
    // Chiamate all'LLM (LM Studio, API OpenAI-compatibile)
    // ======================================================================

    private static final class LlmHttpException extends IOException {
        private static final long serialVersionUID = 1L;
        final int status;
        LlmHttpException(int status, String body) {
            super("HTTP " + status + (body == null || body.isEmpty() ? "" : ": " + abbreviate(body, 300)));
            this.status = status;
        }
    }

    /** Configurazione non valida (es. URL malformato): errore non ritentabile. */
    private static final class LlmConfigException extends IOException {
        private static final long serialVersionUID = 1L;
        LlmConfigException(String message, Throwable cause) { super(message, cause); }
    }

    private static String httpStatusHint(int status) {
        switch (status) {
            case 400: return " - probabile 'context length' troppo piccolo in LM Studio (servono almeno 65536 token) oppure nome del modello errato (tab Impostazioni).";
            case 401: case 403: return " - API key mancante o non valida (tab Impostazioni).";
            case 404: return " - endpoint non trovato: controlla l'URL nella tab Impostazioni (di norma termina con /v1/chat/completions).";
            default: return "";
        }
    }

    private static String abbreviate(String s, int max) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }

    /** Un errore I/O che arriva in meno di questo tempo su una connessione riusata e' quasi certamente un socket Keep-Alive morto. */
    private static final long STALE_CONNECTION_MAX_MS = 3_000L;

    /**
     * Come lo script del professore: ritenta con backoff esponenziale (5s, 10s, ...), ma con un numero massimo di tentativi.
     *
     * <h3>v6.0 - niente piu' pause silenziose</h3>
     * LM Studio chiude i socket inattivi dopo pochi secondi: la richiesta successiva, inviata su una connessione gia'
     * chiusa dal server, falliva subito con {@code IOException} (EOF / "header parser received no bytes" / reset) e il vecchio
     * ciclo dormiva 5s prima di riprovare (la GPU restava ferma). Ora:
     * <ul>
     *   <li>un fallimento VELOCE di quel tipo viene ritentato SUBITO, una volta per chiamata, senza attesa e senza
     *       consumare un tentativo (il JDK apre una connessione nuova);</li>
     *   <li>il backoff resta solo per gli errori veri o ripetuti (server giu', timeout, 5xx);</li>
     *   <li>ogni retry viene scritto nel log della UI con il motivo e l'attesa prevista.</li>
     * </ul>
     */
    private String callLlmWithRetry(String systemPrompt, String userText) throws IOException, InterruptedException {
        return callLlmWithRetry(systemPrompt, userText, null);
    }

    /**
     * v10.1 (fase 3) - Chiamata della MISURA (Split compreso) con i parametri di {@link MeasureConfig}: temperatura, top_p, sforzo di
     * ragionamento e, se la configurazione lo chiede e la chiamata ne ha uno, lo schema JSON della risposta ({@code jsonSchema}, null per le
     * risposte testuali). Con la configurazione di default la richiesta e' identica a quella di sempre.
     */
    private String callLlmWithRetry(String systemPrompt, String userText, String jsonSchema) throws IOException, InterruptedException {
        IOException last = null;
        boolean freeRetryUsed = false;
        final CosmicSettings.Snapshot settings = cfg();
        final int attempts = settings.getInt(CosmicSettings.ATTEMPTS);
        int attempt = 1;
        while (attempt <= attempts) {
            checkCancelled();
            final long started = System.currentTimeMillis();
            try {
                List<String[]> messages = new ArrayList<>();
                messages.add(new String[]{"system", CosmicPrompts.withFormatRule(systemPrompt)});   // v7.4: regola di formato in testa
                messages.add(new String[]{"user", userText});
                return extractAssistantContent(callLlmMessages(messages, MeasureConfig.current(), jsonSchema));
            } catch (LlmConfigException e) {
                throw e;    // URL non valido: riprovare non serve
            } catch (LlmHttpException e) {
                boolean retriable = e.status >= 500 || e.status == 408 || e.status == 429;
                if (!retriable) {
                    throw new IOException(e.getMessage() + httpStatusHint(e.status), e);
                }
                last = e;
            } catch (IOException e) {
                last = e;   // connessione rifiutata, timeout, risposta vuota, socket Keep-Alive chiuso dal server...
                if (!freeRetryUsed && isStaleConnection(e) && System.currentTimeMillis() - started < STALE_CONNECTION_MAX_MS) {
                    freeRetryUsed = true;
                    llmLog("LLM: connessione Keep-Alive chiusa dal server (" + describe(e) + "): ritento subito su una connessione nuova, senza attesa.");
                    continue;                // stesso numero di tentativo, nessuna pausa
                }
            }
            if (attempt < attempts) {
                long wait = (settings.getInt(CosmicSettings.RETRY_WAIT) * 1000L) << (attempt - 1);
                llmLog(Msg.get("llm.retry", attempt, attempts, describe(last), wait / 1000));
                Thread.sleep(wait);
            } else {
                llmLog(Msg.get("llm.retryLast", attempt, attempts, describe(last)));
            }
            attempt++;
        }
        if (last instanceof java.net.http.HttpTimeoutException) {
            throw new IOException(last.getMessage() + Msg.get("llm.timeoutHint", settings.timeoutSec), last);
        }
        throw last == null ? new IOException("LLM non raggiungibile") : last;
    }

    /**
     * Connessione riusata dal pool e gia' chiusa dal server (non un server spento: "connection refused", timeout di
     * connessione e DNS NON rientrano).
     */
    static boolean isStaleConnection(IOException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof java.net.UnknownHostException
                    || t instanceof java.net.http.HttpTimeoutException) {
                return false;
            }
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            String m = t.getMessage() == null ? "" : t.getMessage().toLowerCase();
            if (t instanceof java.io.EOFException || t instanceof java.net.SocketException
                    || m.contains("header parser received no bytes") || m.contains("connection reset")
                    || m.contains("unexpected end of file") || m.contains("broken pipe")
                    || m.contains("connection closed") || m.contains("eof")) {
                return true;
            }
        }
        return false;
    }

    private static String describe(Throwable e) {
        if (e == null) return "errore sconosciuto";
        String m = e.getMessage();
        return e.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + abbreviate(m, 160));
    }

    /** Scrive nel log della UI (EDT) o, se non c'e' una UI, sulla console con un prefisso chiaro. Chiamabile da qualunque thread. */
    private void llmLog(String message) {
        postLog(state, message);
    }

    private String callLlmMessages(List<String[]> messages) throws IOException, InterruptedException {
        return callLlmMessages(messages, null, null);
    }

    /**
     * v10.1 (fase 3) - Osservatore delle richieste e risposte grezze della misura (solo per l'harness, che le registra su disco: usage,
     * ragionamento). Null nel plugin.
     */
    public static volatile java.util.function.BiConsumer<String, String> exchangeObserver;

    /** @param measure parametri della misura ({@link MeasureConfig}); null = richiesta di sempre (chat) */
    private String callLlmMessages(List<String[]> messages, MeasureConfig measure, String jsonSchema) throws IOException, InterruptedException {
        // Durante un'analisi vale la fotografia presa all'avvio; fuori (chat) le impostazioni salvate adesso.
        CosmicSettings.Snapshot cfg = cfg();
        String requestBody = buildChatCompletionRequestJson(cfg.modelName, messages, measure, jsonSchema);
        HttpRequest.Builder builder;
        try {
            builder = HttpRequest.newBuilder().uri(URI.create(cfg.endpointUrl));
        } catch (IllegalArgumentException e) {
            throw new LlmConfigException("URL dell'LLM non valido ('" + cfg.endpointUrl + "'): correggilo nella tab Impostazioni.", e);
        }
        builder.timeout(Duration.ofSeconds(cfg.timeoutSec))
               .header("Content-Type", "application/json")
               .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8));
        if (cfg.hasApiKey()) {
            builder.header("Authorization", "Bearer " + cfg.apiKey.trim());     // mai scritta nei log
        }
        HttpRequest request = builder.build();
        long started = System.currentTimeMillis();
        HttpResponse<String> response = client(cfg).send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        java.util.function.BiConsumer<String, String> obs = exchangeObserver;
        if (obs != null) obs.accept(requestBody, response.statusCode() + " " + response.body());
        logCall(cfg, callLog.add(measure == null ? "assistente" : "misura", requestPath(cfg.endpointUrl), requestBody,
                response.statusCode(), response.body(), System.currentTimeMillis() - started));
        if (response.statusCode() / 100 != 2) throw new LlmHttpException(response.statusCode(), response.body());
        return response.body();
    }

    private String buildChatCompletionRequestJson(String model, List<String[]> messages, MeasureConfig measure, String jsonSchema) {
        StringBuilder sb = new StringBuilder();
        if (measure == null || MeasureConfig.DEFAULT.tag().equals(measure.tag()) && (jsonSchema == null || !measure.jsonSchema)) {
            sb.append("{\"model\":\"").append(escapeJson(model)).append("\",\"temperature\":0,\"stream\":false,\"messages\":[");
        } else {
            // v10.1 (fase 3) - parametri della misura (MeasureConfig); i campi non impostati non si inviano
            sb.append("{\"model\":\"").append(escapeJson(model)).append("\",\"temperature\":").append(measure.temperature);
            if (measure.topP != null) sb.append(",\"top_p\":").append(measure.topP);
            if (measure.reasoningEffort != null) sb.append(",\"reasoning_effort\":\"").append(escapeJson(measure.reasoningEffort)).append('"');
            if (measure.jsonSchema && jsonSchema != null) {
                sb.append(",\"response_format\":{\"type\":\"json_schema\",\"json_schema\":{\"name\":\"out\",\"strict\":true,\"schema\":")
                  .append(jsonSchema).append("}}");
            }
            sb.append(",\"stream\":false,\"messages\":[");
        }
        for (int i = 0; i < messages.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"role\":\"").append(messages.get(i)[0]).append("\",\"content\":\"")
              .append(escapeJson(messages.get(i)[1])).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private String extractAssistantContent(String responseBody) throws IOException {
        Object parsed;
        try {
            parsed = MiniJsonParser.parse(responseBody);
        } catch (RuntimeException e) {
            throw new IOException("risposta HTTP non in formato JSON: " + abbreviate(responseBody, 200));
        }
        if (!(parsed instanceof Map)) throw new IOException("risposta HTTP inattesa: " + abbreviate(responseBody, 200));
        Map<String, Object> root = (Map<String, Object>) parsed;
        if (root.get("error") != null) throw new IOException("errore dal server LLM: " + abbreviate(String.valueOf(root.get("error")), 300));
        Object choicesObj = root.get("choices");
        if (!(choicesObj instanceof List) || ((List<Object>) choicesObj).isEmpty()) throw new IOException("risposta senza 'choices'");
        Object first = ((List<Object>) choicesObj).get(0);
        Object message = (first instanceof Map) ? ((Map<String, Object>) first).get("message") : null;
        Object content = (message instanceof Map) ? ((Map<String, Object>) message).get("content") : null;
        String text = content == null ? "" : String.valueOf(content);
        text = stripReasoningArtifacts(text);
        if (text.trim().isEmpty()) {
            Object finish = (first instanceof Map) ? ((Map<String, Object>) first).get("finish_reason") : null;
            // v6.1 - diagnostica: il server ha lavorato ma 'content' e' vuoto (tipico dei modelli che ragionano: tutto l'output
            // e' finito in reasoning_content). Si riportano i token generati e quanto ragionamento c'e', senza usarlo come risposta.
            Object reasoning = (message instanceof Map) ? ((Map<String, Object>) message).get("reasoning_content") : null;
            Object usage = root.get("usage");
            Object completion = (usage instanceof Map) ? ((Map<String, Object>) usage).get("completion_tokens") : null;
            StringBuilder diag = new StringBuilder();
            if (completion != null) diag.append(", token generati=").append(completion);
            if (reasoning != null) diag.append(", ragionamento=").append(String.valueOf(reasoning).length()).append(" caratteri");
            throw new IOException("risposta vuota dall'LLM (finish_reason=" + finish + diag + "): il ragionamento del modello potrebbe aver esaurito il contesto "
                    + "(aumenta Context Length in LM Studio o riduci il ragionamento del modello)");
        }
        return text;
    }

    /** Alcune build di LM Studio lasciano nel testo i marcatori "harmony" di gpt-oss o i blocchi di ragionamento. */
    private static String stripReasoningArtifacts(String text) {
        String t = text;
        int ch = t.lastIndexOf("<|channel|>final<|message|>");
        if (ch >= 0) t = t.substring(ch + "<|channel|>final<|message|>".length());
        t = t.replaceAll("<\\|(?:return|end|start)\\|>", "");
        t = t.replaceAll("(?s)<think>.*?</think>", "");
        return t.trim();
    }

    private static String stripMarkdownFences(String content) {
        String trimmed = content.trim();
        if (!trimmed.startsWith("```")) return trimmed;
        int firstNewline = trimmed.indexOf('\n');
        String withoutOpeningFence = (firstNewline >= 0) ? trimmed.substring(firstNewline + 1) : trimmed;
        int closingFenceIndex = withoutOpeningFence.lastIndexOf("```");
        return (closingFenceIndex >= 0) ? withoutOpeningFence.substring(0, closingFenceIndex).trim() : withoutOpeningFence.trim();
    }

    private static String escapeJson(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); // caratteri di controllo invisibili di Word
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    // ======================================================================
    // v10.1.4 - Impostazioni, salute del server e prova di connessione
    // ======================================================================

    /** Le impostazioni che non si leggono a ogni richiesta: parametri della misura ed etichette dei diagrammi. */
    private void applyRunSettings(CosmicSettings.Snapshot cfg) {
        String reasoning = cfg.effective(CosmicSettings.REASONING);
        MeasureConfig.set(cfg.validated() ? MeasureConfig.DEFAULT : new MeasureConfig(MeasureConfig.Mode.MICRO,
                Double.parseDouble(cfg.get(CosmicSettings.TEMPERATURE)), null, reasoning, cfg.is(CosmicSettings.SCHEMA)));
        VisualFeedbackApplier.setShowCfpLabels(cfg.is(CosmicSettings.CFP_LABELS));
    }

    /** Dopo "Salva" nel pannello: cio' che vale subito se non c'e' un'analisi in corso. @return true se ce n'e' una */
    public boolean settingsSaved() {
        if (state.isRunning()) return true;
        CosmicSettings.Snapshot cfg = CosmicSettings.load();
        VisualFeedbackApplier.setShowCfpLabels(cfg.is(CosmicSettings.CFP_LABELS));
        state.logs().setMaxSessions(cfg.getInt(CosmicSettings.KEPT_RUNS));
        return false;
    }

    /** Il modello e' pronto? Lo carica se serve; se non va l'analisi non parte (thread di lavoro). */
    private void checkHealth(CosmicAnalysisListener ui) throws IOException, InterruptedException {
        CosmicSettings.Snapshot cfg = cfg();
        LlmHealth.Status status;
        try {
            status = LlmHealth.preflight(new LlmHttp(cfg), cfg.endpointUrl, cfg.modelName, cfg.validated(), m -> postLog(ui, m));
        } catch (LlmHealth.Unhealthy e) {
            throw new LlmUnreachableException(e.getMessage() + " " + Msg.get("health.noChange"));
        }
        runContext = status.model == null ? 0 : status.model.loadedContext;
        runQuantization = status.model == null ? "" : status.model.quantization;
    }

    /** Durante l'analisi: modello tolto o ricaricato con meno contesto = arresto, senza ricaricarlo. */
    private void healthGate() {
        if (runContext <= 0) return;
        CosmicSettings.Snapshot cfg = cfg();
        String why;
        try {
            why = LlmHealth.gate(new LlmHttp(cfg), cfg.endpointUrl, cfg.modelName, runContext);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AnalysisCancelled();
        }
        if (why != null) throw new PipelineDriver.StopRun(why);
    }

    /** L'attesa fra due tentativi della struttura, che gira su thread di un pool: "Interrompi" la chiude subito. */
    private void sleepUnlessCancelled(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (state.isRunning() && state.isCancelRequested()) throw new InterruptedException();
            Thread.sleep(Math.min(200, Math.max(1, end - System.currentTimeMillis())));
        }
    }

    private synchronized HttpClient client(CosmicSettings.Snapshot cfg) {
        java.net.ProxySelector proxy = cfg.proxySelector();
        if (proxy == null) return httpClient;                  // il default di Java: proxy di sistema
        String key = cfg.get(CosmicSettings.PROXY_MODE) + " " + cfg.get(CosmicSettings.PROXY_HOST) + ":" + cfg.get(CosmicSettings.PROXY_PORT);
        if (proxyClient == null || !key.equals(proxyClientKey)) {
            proxyClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(15))
                    .proxy(proxy).build();
            proxyClientKey = key;
        }
        return proxyClient;
    }

    /** Il percorso della richiesta, per il registro nel formato di proxy.py. */
    private static String requestPath(String endpoint) {
        try {
            String path = URI.create(endpoint).getRawPath();
            return path == null || path.isEmpty() ? "/" : path;
        } catch (IllegalArgumentException e) {
            return "/v1/chat/completions";
        }
    }

    /** Log dettagliato: una riga per chiamata. */
    private void logCall(CosmicSettings.Snapshot cfg, CallLog.Call call) {
        if (cfg.is(CosmicSettings.DETAILED_LOG)) {
            llmLog(Msg.get("llm.call", call.kind, String.format(java.util.Locale.ROOT, "%.1f", call.millis / 1000.0), call.promptTokens,
                    call.completionTokens));
        }
    }

    /**
     * "Prova connessione" della scheda Impostazioni, con i valori del modulo (anche non salvati). Non carica il modello. La risposta
     * arriva sull'EDT.
     */
    public void testConnection(CosmicSettings.Snapshot settings, java.util.function.Consumer<String> answer) {
        background(() -> {
            long t = System.currentTimeMillis();
            LlmHealth.Status s = LlmHealth.read(new LlmHttp(settings), settings.endpointUrl, settings.modelName);
            long ms = System.currentTimeMillis() - t;
            if (!s.lmStudio && s.ids.isEmpty()) throw new IOException(Msg.get("health.unverifiable"));
            String detail = "";
            if (s.lmStudio && s.model != null) {
                detail = s.model.loaded ? Msg.get("set.test.loaded", s.model.quantization, s.model.loadedContext)
                        : Msg.get("set.test.notLoaded", s.model.quantization);
            }
            String text = Msg.get("set.test.ok", s.lmStudio ? "LM Studio" : "API OpenAI", settings.modelName, detail, ms);
            if (s.lmStudio && s.model == null) text = Msg.get("health.modelMissing", settings.modelName, String.join(", ", s.ids));
            if (s.model != null && s.model.loaded && s.model.loadedContext < LlmHealth.MIN_CONTEXT) {
                text += Msg.get("set.test.low", LlmHealth.MIN_CONTEXT);
            }
            return text;
        }, answer, answer);
    }

    /** "Aggiorna" dell'elenco dei modelli. */
    public void listModels(CosmicSettings.Snapshot settings, java.util.function.Consumer<List<String>> models,
                           java.util.function.Consumer<String> error) {
        background(() -> {
            LlmHealth.Status s = LlmHealth.read(new LlmHttp(settings), settings.endpointUrl, settings.modelName);
            if (s.ids.isEmpty()) throw new IOException(Msg.get("health.unverifiable"));
            return s.ids;
        }, models, error);
    }

    /** Un lavoro breve di rete fuori dall'EDT (thread proprio: non deve aspettare la chat in coda). */
    private <T> void background(java.util.concurrent.Callable<T> work, java.util.function.Consumer<T> done,
                                java.util.function.Consumer<String> failed) {
        Thread t = new Thread(() -> {
            try {
                T result = work.call();
                SwingUtilities.invokeLater(() -> done.accept(result));
            } catch (Exception e) {
                String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                SwingUtilities.invokeLater(() -> failed.accept(m));
            }
        }, "cosmic-ai-check");
        t.setDaemon(true);
        t.start();
    }

    // ======================================================================
    // Utilita' di threading
    // ======================================================================

    private static void runOnEdt(Runnable r) {
        if (SwingUtilities.isEventDispatchThread()) r.run(); else SwingUtilities.invokeLater(r);
    }

    /** Esegue sull'EDT e attende: back-pressure naturale (il prossimo use case parte dopo il disegno del precedente). */
    private static void onEdtAndWait(Runnable r) throws InterruptedException {
        if (SwingUtilities.isEventDispatchThread()) { r.run(); return; }
        try {
            SwingUtilities.invokeAndWait(r);
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof RuntimeException) throw (RuntimeException) c;
            if (c instanceof Error) throw (Error) c;
            throw new RuntimeException(c);
        }
    }

    private static void postLog(CosmicAnalysisListener ui, String msg) {
        SwingUtilities.invokeLater(() -> ui.onLog(msg));
    }

    private static void postProgress(CosmicAnalysisListener ui, int done, int total, String desc) {
        SwingUtilities.invokeLater(() -> ui.onProgress(done, total, desc));
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
