package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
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
import com.cosmic.vpplugin.generator.MeasureDiagramGenerator;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner;
import com.cosmic.vpplugin.generator.UseCaseDescription;
import com.cosmic.vpplugin.generator.UseCaseDiagramGenerator;
import com.cosmic.vpplugin.generator.VisualFeedbackApplier;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.llm.RetryPolicy;
import com.cosmic.vpplugin.llm.ServerDialect;
import com.cosmic.vpplugin.listener.CosmicModelChangeListener;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.model.CosmicModelSerializer;
import com.cosmic.vpplugin.persistence.ProjectData;
import com.cosmic.vpplugin.report.CallLog;
import com.cosmic.vpplugin.report.ChangeSize;
import com.cosmic.vpplugin.report.ReportWorkbook;
import com.cosmic.vpplugin.report.RunRecord;
import com.cosmic.vpplugin.report.XlsxWriter;
import com.cosmic.vpplugin.document.StructureLlm;
import com.cosmic.vpplugin.settings.CosmicSettings;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.diagram.IDiagramUIModel;
import com.vp.plugin.model.IActor;
import com.vp.plugin.model.IAssociation;
import com.vp.plugin.model.IClass;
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
 *   <li>persistenza del modello COSMIC nel file .vpp e riconciliazione all'apertura ({@link ProjectData});</li>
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
    private static final int CHAT_ATTEMPTS = 3;
    /** Dopo l'ultima modifica al modello si aspetta questo tempo prima di scriverlo nel progetto (accorpa i salvataggi). */
    private static final int PERSIST_DEBOUNCE_MS = 1500;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private ExecutorService pipelineExecutor;
    private ExecutorService auxExecutor;
    private volatile Future<?> runningTask;
    /** Stato dell'analisi, log e chat: i pannelli si agganciano, la pipeline parla solo con questo. */
    private final AnalysisState state = new AnalysisState(new LogStore(), new ChatStore());
    private volatile Thread worker;
    /** Il modello e l'identita' del progetto su cui e' partita l'analisi: nessun passo scrive altrove. */
    private volatile CosmicJsonModel runModel;
    private volatile ProjectIdentity runIdentity;
    private volatile long runStart;
    /** Le informazioni sulla misura in corso: diventano il suo {@link RunRecord}. */
    private volatile RunRecord run = new RunRecord();
    private final CallLog callLog = new CallLog();
    /** All'avvio dell'analisi il modello risultava caricato in LM Studio: se sparisce ci si ferma. */
    private volatile boolean runLoaded;
    /** Perche' ci si e' fermati, se il modello e' stato tolto da LM Studio; altrimenti null. */
    private volatile String modelGone;
    /** Nella prova con LM Studio vero (2026-12-23) il modello risultava tolto entro mezzo secondo dall'errore. */
    private static final long REFUSAL_RECHECK_MS = 1_500;
    /** Il client con il proxy delle impostazioni, ricreato solo se il proxy cambia. */
    private HttpClient proxyClient;
    private String proxyClientKey = "";
    /** Progetto a cui appartengono log, chat e storico in memoria. */
    private ProjectIdentity dataIdentity;
    private int savedLogRevision = -1;
    private int savedChatRevision = -1;
    private final List<RunRecord> history = new ArrayList<>();
    private boolean historyDirty;
    private final ScopeMemory scopeMemory = new ScopeMemory();
    private boolean scopeDirty;
    /** La lettura del documento in corso, o quella interrotta, del progetto aperto; si svuota quando la struttura entra nel progetto. */
    private volatile ReadingMemory reading = new ReadingMemory();
    /** Quella dell'analisi in corso: se si cambia progetto a meta', le sue risposte non finiscono nell'altro. */
    private volatile ReadingMemory runReading = reading;
    private boolean readingDirty;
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
    /** v8.0 (G-4) - Scenari propri delle sezioni (package) da misurare come FP sullo use case che li ospita (salvati nel progetto). */
    private volatile List<UseCaseChunk.SectionScenario> lastSectionScenarios = Collections.emptyList();
    /** v7.1 - Attori del documento (nomi canonici + gerarchia di specializzazione) dell'ULTIMO documento analizzato; null se non c'e' (modello caricato da file). */
    private volatile ActorCatalog lastActorCatalog;
    /** v10.0 - Registrazione della lettura della struttura (testo, prove, segnalazioni, ambito), per la validazione; null se il modello non viene da un documento. */
    private volatile StructureRecord lastStructure;
    /** v10.0 - Struttura appena letta, in attesa dell'avvio della sessione (beginSession la rende {@link #lastStructure}). */
    private volatile StructureRecord pendingStructure;
    private UseCaseDiagramGenerator activeGenerator;
    private Set<String> knownUseCaseIds = new HashSet<>();


    private CosmicAiService() {
        // P-10.1.39: vale anche per le modifiche a mano fatte prima della prima analisi dopo un riavvio di VP
        applyDiagramSettings(CosmicSettings.load());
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
        stopTrial();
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
            TechLog.add("Listener err: " + ex);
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

    /** Il testo del documento, senza le intestazioni e i pie' di pagina (P-10.1.61). */
    private String readDocument(File file) throws IOException {
        com.cosmic.vpplugin.document.RunningLines lines = com.cosmic.vpplugin.document.RunningLines.of(DocumentParserFactory.extractText(file));
        if (lines.removed > 0) log(Msg.get("log.pageLines", lines.removed, lines.example));
        return lines.text;
    }

    /** L'ultimo comando di misura, con i suoi dati: "Riprova" lo rida'. Solo EDT. */
    private Runnable lastCommand;

    public boolean canRetry() { return lastCommand != null; }

    public void retry() { if (lastCommand != null) lastCommand.run(); }

    public void analyzeDocument(File file) {
        if (file == null || !file.isFile()) {
            log(Msg.get("log.noFile"));
            return;
        }
        if (!beginRun(false, "log.start", file.getName(), file.getName())) return;
        lastCommand = () -> analyzeDocument(file);
        resumingReading = false;
        final String projectName = stripExtension(file.getName());
        submitRun(() -> {
            String text;
            try {
                text = readDocument(file);
            } catch (IOException e) {
                throw new RunEnd.DocumentProblem(e.getMessage() == null ? e.toString() : e.getMessage());
            }
            TechLog.add("Testo estratto: " + text.length() + " caratteri.");
            // stesso documento dell'ultima misura: vale la versione gia' indicata; altrimenti si propone la data del documento
            RunRecord previous = history.isEmpty() ? new RunRecord() : history.get(history.size() - 1);
            String version = previous.get(RunRecord.SOFTWARE_VERSION);
            if (version.isEmpty() || !previous.get(RunRecord.DOCUMENT_HASH).equals(RunRecord.hash(text))) {
                version = Msg.get("scope.version.default", new java.text.SimpleDateFormat("yyyy-MM-dd").format(new java.util.Date(file.lastModified())));
            }
            if (runReading.holds(text)) version = runReading.version();
            run.info.put(RunRecord.SOFTWARE_VERSION, version);
            runPipeline(text, projectName, state);
        });
    }

    /** true mentre si riprende una lettura: l'ambito gia' scelto non si richiede. */
    private volatile boolean resumingReading;

    /** Continua la lettura interrotta, anche dopo aver riaperto il progetto: il testo e le risposte gia' avute sono nel progetto. */
    public void resumeReading() {
        if (!reading.isOpen() || !beginRun(false, "log.startReading", reading.document(), reading.document())) return;
        lastCommand = this::resumeReading;
        resumingReading = true;
        final String text = reading.text(), document = reading.document();
        run.info.put(RunRecord.SOFTWARE_VERSION, reading.version());
        submitRun(() -> runPipeline(text, stripExtension(document), state));
    }

    /** Chi chiude il riquadro della lettura interrotta non la vuole piu': non si ripropone a ogni apertura. */
    public void forgetReading() {
        if (state.isRunning()) return;
        reading.clear();
        readingDirty = true;
        state.setRunEnd(null);
        markDataDirty();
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

    /** La fotografia dell'analisi in corso o i valori della prova del modello, altrimenti le impostazioni salvate adesso. */
    private CosmicSettings.Snapshot cfg() {
        Trial t = trial;
        if (t != null) return t.settings;
        CosmicSettings.Snapshot run = state.runSettings();
        return run != null ? run : CosmicSettings.load();
    }

    /** @param titleKey il messaggio di apertura del log, con {@code about}; {@code document} e' il file analizzato, null per la rimisura */
    private boolean beginRun(boolean incremental, String titleKey, String about, String document) {
        if (state.isChatBusy()) {
            state.onLog(Msg.get("log.waitChat"));
            return false;
        }
        if (trial != null) {
            state.onLog(Msg.get("trial.wait"));
            return false;
        }
        CosmicSettings.Snapshot settings = CosmicSettings.load();
        String now = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date());
        String title = Msg.get(titleKey, now, about);
        if (!state.tryBegin(incremental, title)) return false;
        keepCorrections();
        remeasuring = null;
        runReading = reading;
        state.setRunSettings(settings);
        MeasureConfig.set(MeasureConfig.forSetting(settings.get(CosmicSettings.MEASURE_MODE)));
        ensureExecutors();
        applyDiagramSettings(settings);
        callLog.clear();
        TechLog.add("======== " + title);
        TechLog.add("Server " + settings.endpointUrl + ", modello " + settings.modelName + ", API key " + (settings.hasApiKey() ? "presente" : "assente")
                + ", attesa massima " + settings.timeoutSec + " s, richieste contemporanee " + settings.get(CosmicSettings.PARALLEL)
                + ", misura " + settings.get(CosmicSettings.MEASURE_MODE)
                + ", proxy " + settings.get(CosmicSettings.PROXY_MODE));
        RunRecord previous = history.isEmpty() ? new RunRecord() : history.get(history.size() - 1);
        RunRecord r = new RunRecord();
        r.info.put(RunRecord.DATE, now);
        r.info.put(RunRecord.KIND, incremental ? "remeasure" : "analysis");
        r.info.put(RunRecord.VERSION, PLUGIN_VERSION);
        r.info.put(RunRecord.MODEL, settings.modelName);
        r.info.put(RunRecord.MEASURE_MODE, settings.get(CosmicSettings.MEASURE_MODE));
        r.info.put(RunRecord.DOCUMENT, document != null ? document : previous.get(RunRecord.DOCUMENT));
        r.info.put(RunRecord.SOFTWARE_VERSION, previous.get(RunRecord.SOFTWARE_VERSION));
        if (incremental) r.info.put(RunRecord.DOCUMENT_HASH, previous.get(RunRecord.DOCUMENT_HASH));
        run = r;
        edits.clear();
        runLoaded = false;
        runModel = null;
        scopeWaitMs = 0;
        runStart = System.currentTimeMillis();
        startClock();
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
            boolean cancelled = state.isCancelRequested() || ex instanceof AnalysisCancelled || ex instanceof InterruptedException;
            if (cancelled) {
                state.stoppedByUser();
                state.onLog(Msg.get("log.cancelled"));
            } else {
                state.onAnalysisFailed(ex instanceof PipelineDriver.StopRun
                        ? new IOException(sentence(ex.getMessage()) + " " + Msg.get("health.noChange")) : ex);
            }
            state.onBusyStateChanged(false);
            restoreModelOnUi(state);
            persistAfterRun();
            state.setRunEnd((cancelled ? RunEnd.cancelled() : RunEnd.failed(ex, state.failure())).withReading(remeasuring == null && reading.isOpen()));
        });
    }

    /**
     * v6.0 - All'avvio di una nuova analisi la UI azzera l'albero; se la run termina senza aver toccato il modello
     * (LLM irraggiungibile, annullamento...) si ripubblica quello che c'era prima, cosi' la finestra non resta vuota
     * mentre il modello e i dati salvati sono intatti. Solo EDT.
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
        Trial t = trial;
        if (t != null) {
            if (t.stopped) throw new AnalysisCancelled();
            if (System.currentTimeMillis() > t.end) throw new ModelTrial.TooLong();
            return;
        }
        if (state.isCancelRequested() || Thread.currentThread().isInterrupted()) throw new AnalysisCancelled();
    }

    // ----------------------------------------------------------------------
    // Il loop principale (thread di lavoro)
    // ----------------------------------------------------------------------

    /** v10.1.1 (P-10.1.3): tempo passato dall'utente sul dialogo dell'ambito nell'ultima analisi, riportato a parte nei tempi. */
    private volatile long scopeWaitMs;
    private volatile int runChars;

    /** La lunghezza del documento in analisi, in caratteri. */
    public int analyzedLength() { return runChars; }

    /** Tempo passato, tempo che manca e attesa di una risposta: il pannello e il pallino lo ricevono ogni secondo. */
    private final RunClock clock = new RunClock();
    /** Risposte della misura viste in questa analisi, e la piu' lenta: dicono quanto aspettare la prossima (P-10.1.74). */
    private volatile int answersSeen;
    private volatile long slowestAnswerMs;

    private void startClock() {
        clock.start();
        answersSeen = 0;
        slowestAnswerMs = 0;
        Timer ticker = new Timer(1000, null);
        ticker.addActionListener(e -> {
            if (state.isRunning()) state.onTime(clock.read());
            else ticker.stop();
        });
        ticker.start();
    }

    /** Il peso di uno use case nella stima: le sue frasi; 0 se e' fuori dall'ambito. */
    private static double weightOf(UseCaseChunk c, Set<String> outOfScope) {
        return outOfScope.contains(c.id) ? 0 : Math.max(1, c.sentenceCount);
    }

    private void runPipeline(String text, String projectName, CosmicAnalysisListener ui) throws Exception {
        run.info.put(RunRecord.DOCUMENT_HASH, RunRecord.hash(text));
        checkHealth(ui);                    // server spento o modello non pronto: non si inizia nulla
        runReading.start(run.get(RunRecord.DOCUMENT), text, cfg().modelName, run.get(RunRecord.SOFTWARE_VERSION));
        readingDirty = true;

        // --- v10.0 (fase 2 del refactoring): la struttura del documento la legge l'LLM (LlmStructureReader), il codice la verifica sul testo ---
        final Set<Integer> chosen = new HashSet<>();
        final int[] listedCount = {0};
        final long[] listMs = {0};
        final long readStart = System.currentTimeMillis();
        StructureResult read = readStructure(text, ui, listed -> {
            listMs[0] = System.currentTimeMillis() - readStart;
            listedCount[0] = listed.size();
            runChars = text.length();
            MeasurementScope scope = askMeasurementScope(ui, listed);
            if (scope == null) throw new AnalysisCancelled();
            chosen.addAll(scope.positions);
            run.info.put(RunRecord.SOFTWARE_VERSION, scope.softwareVersion);
            runReading.scopeChosen(scope.softwareVersion);
        });
        DocumentStructure chunking = read.chunking;
        final List<UseCaseChunk> chunks = chunking.chunks;
        final boolean timed = runReading.reused() == 0;      // i tempi di una lettura ripresa non dicono quanto dura una lettura
        if (chunks.isEmpty()) throw new RunEnd.DocumentProblem(Msg.get("log.noUseCases"));
        Set<String> outOfScope = new LinkedHashSet<>();
        if (listedCount[0] == chunks.size()) {
            for (int i = 0; i < chunks.size(); i++) if (!chosen.contains(i)) outOfScope.add(chunks.get(i).id);
        }
        // diventa la struttura del progetto solo all'avvio della sessione (beginSession): se l'analisi si ferma prima, modello e dati salvati restano
        pendingStructure = StructureRecord.of(read, text, outOfScope);

        final int total = chunks.size();
        scopeWaitMs = Math.round(read.scopeWaitSeconds * 1000);
        postLog(ui, Msg.get("log.read", total, RunClock.text(Math.round(read.seconds * 1000))));
        if (!outOfScope.isEmpty()) postLog(ui, Msg.get("log.scope", total - outOfScope.size(), total));
        logStructure(ui, read);
        lastActorCatalog = chunking.actors;

        // v7.0 - il motore decide COME misurare ogni use case (processi funzionali multipli, include di frammenti, generalizzazione) e
        // risolve le dipendenze in profondita': gli use case inclusi / i padri astratti si misurano PRIMA di chi li usa, ma gli use
        // case vengono scritti su VP nell'ordine del documento, come prima.
        final MeasureProgress progress = new MeasureProgress(ui, total);
        final double[] weights = new double[total];
        double work = 0;
        for (int i = 0; i < total; i++) work += weights[i] = weightOf(chunks.get(i), outOfScope);
        final double allWork = work;
        lastSectionScenarios = new ArrayList<>(chunking.sectionScenarios);
        final UseCaseMeasurer measurer = newMeasurer(chunks, progress);

        // v8.2 (P-8.1.5) - il ciclo e tutte le sue vie d'uscita sono in PipelineDriver (testato senza VP); qui solo i passi
        final int[] diagramCount = {0};
        final long[] drawingMs = {0}, measureStart = {0}, before = new long[3];
        final int[] index = {0};
        PipelineDriver.Result result = PipelineDriver.run(chunks, MAX_CONSECUTIVE_FAILURES, new PipelineDriver.Steps() {
            @Override public UseCaseMeasurer.Outcome measure(UseCaseChunk chunk) throws Exception {
                int i = index[0]++;
                if (i == 0) {
                    clock.beginWork(allWork, false);         // la stima non conta la lettura del documento
                    measureStart[0] = System.currentTimeMillis();
                    before[0] = callLog.size();
                    before[1] = callLog.promptTokens();
                    before[2] = callLog.completionTokens();
                }
                progress.begin(i, chunk, weights[i]);
                if (outOfScope.contains(chunk.id)) {
                    // v10.0 (SPECIFICA C8): fuori dall'ambito scelto dall'utente; resta nel modello e nei diagrammi senza misura propria
                    UseCaseMeasurer.Outcome o = new UseCaseMeasurer.Outcome(chunk);
                    UseCaseMeasurer.Role role = measurer.structuralRole(chunk.id);
                    if (role != null) o.role = role;
                    o.outOfScope = true;
                    o.notes.add(Msg.get("note.outOfScope"));
                    return o;
                }
                progress.onStage(chunk, Msg.get("ui.stage.split"));
                return measurer.measure(chunk.id);
            }
            @Override public UseCaseMeasurer.Role structuralRole(UseCaseChunk chunk) { return measurer.structuralRole(chunk.id); }
            @Override public boolean isCancellation(Throwable t) { return t instanceof AnalysisCancelled || t instanceof InterruptedException; }
            @Override public void checkCancelled() {
                CosmicAiService.this.checkCancelled();
                healthGate();                               // modello tolto da LM Studio: una richiesta lo ricaricherebbe
            }
            @Override public void beginSession() throws Exception {
                onEdtAndWait(() -> diagramCount[0] = CosmicAiService.this.beginSession(projectName, chunks, measurer, ui));
            }
            @Override public int diagramCount() { return diagramCount[0]; }
            @Override public void drawDiagram(int i) throws Exception {
                postProgress(ui, 0, total, Msg.get("ui.progress.diagram", i + 1, diagramCount[0]));
                long t = System.currentTimeMillis();
                onEdtAndWait(() -> drawSessionDiagram(i));
                long ms = System.currentTimeMillis() - t;
                drawingMs[0] += ms;
                TechLog.add("Disegno di '" + diagramName(i) + "': " + ms + " ms");
                if (i == diagramCount[0] - 1) postLog(ui, Msg.get("log.drawn", diagramCount[0], RunClock.text(drawingMs[0])));
                Thread.sleep(REPAINT_PAUSE_MS);
            }
            @Override public void completeDrawing() throws Exception { onEdtAndWait(CosmicAiService.this::completeSessionDrawing); }
            @Override public void commit(UseCaseChunk chunk, UseCaseMeasurer.Outcome o, int processed, int tot) throws Exception {
                onEdtAndWait(() -> commitUseCase(chunk, o, processed, tot, ui));
                drawActivities(chunk.id);
            }
            @Override public void log(String message) { postLog(ui, message); }
        });
        if (timed && result.sessionStarted && !result.aborted && measureStart[0] > 0) {
            int measured = 0;
            for (double w : weights) if (w > 0) measured++;
            Pace.remember(cfg(), text.length(), listMs[0], Math.max(0, Math.round(read.seconds * 1000) - listMs[0]), total,
                    System.currentTimeMillis() - measureStart[0] - drawingMs[0], measured, before[0], before[1], before[2],
                    callLog.size() - before[0], callLog.promptTokens() - before[1], callLog.completionTokens() - before[2]);
        }
        Thread.interrupted();             // l'annullamento puo' aver interrotto il thread: le notifiche seguenti non devono fallire

        // --- Nessun use case misurato: niente da scrivere. Modello in memoria, diagrammi VP e dati salvati restano com'erano ---
        if (!result.sessionStarted) {
            SwingUtilities.invokeLater(() -> finishWithoutSession(ui, result.cancelled, result.reason));
            return;
        }

        // --- Chiusura: la STESSA per ogni via d'uscita con la sessione avviata (non bloccante: invokeLater) ---
        SwingUtilities.invokeLater(() -> finishSession(ui, result));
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
        client.onRefused(this::fieldRefused);
        // dopo "Interrompi" non parte nessuna richiesta. Si ritentano qui solo gli errori di trasporto; una risposta non valida la ritenta il
        // lettore
        StructureLlm recorded = (system, user, schema, maxTokens, tag) -> {
            for (int attempt = 1; ; attempt++) {
                if (state.isRunning() || trial != null) checkCancelled();
                if (modelGone != null) throw new PipelineDriver.StopRun(modelGone);
                StructureLlm.Reply known = runReading.get(system, user, schema, maxTokens, tag);
                if (known != null) return known;
                boolean answered = false;
                clock.requestSent();
                try {
                    StructureLlm.Reply reply = client.call(system, user, schema, maxTokens, tag);
                    answered = true;
                    calls().add(reply.raw);
                    runReading.put(system, user, schema, maxTokens, tag, reply);
                    TechLog.add("LLM, struttura " + tag + ": " + reply.finishReason + ", " + reply.completionTokens + " token, " + reply.seconds + " s");
                    return reply;
                } catch (LmStudioStructureClient.TransportException e) {
                    healthGate();
                    if (!retryStructure(e, tag, attempt, RetryPolicy.attempts(e.status))) {
                        serverFailed(e);
                        recheckAfterRefusal();
                        throw e;
                    }
                    long wait = RetryPolicy.waitAfter(e.status, e.retryAfter, attempt);
                    llmLog(retryMessage(e.status, e, wait));
                    sleepUnlessCancelled(wait);
                    healthGate();
                } catch (IOException e) {
                    if (e.getMessage() != null && e.getMessage().startsWith("HTTP ")) serverFailed(e);
                    healthGate();
                    recheckAfterRefusal();
                    throw e;
                } finally {
                    clock.requestEnded(answered);
                }
            }
        };
        LlmStructureReader.Options options = new LlmStructureReader.Options();
        options.parallel = cfg.getInt(CosmicSettings.PARALLEL);
        LlmStructureReader reader = new LlmStructureReader(recorded, options, m -> TechLog.add("Struttura: " + m));
        final long[] stageStart = {System.currentTimeMillis()};
        final Object[] stage = {"", 0, 0};
        reader.setProgress((d, done, total) -> {
            synchronized (stage) {
                if (!d.equals(stage[0])) {
                    stageStart[0] = System.currentTimeMillis();
                    clock.beginWork(total, true);
                }
                clock.progress(done);
                stage[0] = d;
                stage[1] = done;
                stage[2] = total;
            }
        });
        clock.expect(Pace.listMs(cfg, text.length()));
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
            StructureResult read = reader.read(text);
            if (modelGone != null) throw new PipelineDriver.StopRun(modelGone);      // il lettore segnala gli errori e va avanti
            return read;
        } catch (IOException | RuntimeException e) {
            if (modelGone != null) throw new PipelineDriver.StopRun(modelGone);
            throw e;
        } finally {
            SwingUtilities.invokeLater(() -> {
                if (ticker[0] != null) ticker[0].stop();
            });
        }
    }

    /**
     * Ambito e versione del software li indica chi misura, letto l'elenco degli use case (SPECIFICA C8); null = analisi annullata. Il plugin
     * propone i valori dell'ultima misura del progetto. Senza UI: tutti gli use case.
     */
    private MeasurementScope askMeasurementScope(CosmicAnalysisListener ui, List<LlmStructureReader.ListedUseCase> listed) throws Exception {
        MeasurementScope proposed = new MeasurementScope(scopeMemory.propose(run.get(RunRecord.DOCUMENT_HASH), listed), run.get(RunRecord.SOFTWARE_VERSION));
        if (ui == null || resumingReading && runReading.isScopeChosen()) return proposed;
        clock.pause();
        if (state.panel() == null) {
            SwingUtilities.invokeLater(() -> ApplicationManager.instance().getViewManager().showMessage(
                    Msg.get("log.scopeReopen")));
        }
        CosmicAnalysisListener panel = state.awaitPanel(() -> Thread.currentThread().isInterrupted());
        if (panel == null) return null;
        final MeasurementScope[] out = {null};
        onEdtAndWait(() -> out[0] = panel.chooseMeasurementScope(listed, proposed));
        clock.resume();
        if (out[0] != null) {
            final MeasurementScope chosen = out[0];
            onEdtAndWait(() -> {
                scopeMemory.remember(run.get(RunRecord.DOCUMENT_HASH), listed, chosen.positions);
                scopeDirty = true;
                markDataDirty();
            });
        }
        return out[0];
    }

    /** Nel pannello solo quanti punti del documento sono da controllare; l'elenco sta nella validazione e nel report. */
    private void logStructure(CosmicAnalysisListener ui, StructureResult read) {
        TechLog.add("Struttura: " + read.chunking.chunks.size() + " use case, " + read.llmCalls + " chiamate, passo 1 "
                + Math.round(read.pass1Seconds) + " s, attesa sull'ambito " + RunClock.text(scopeWaitMs) + ".");
        for (String[] e : read.chunking.actors.edges()) TechLog.add("Generalizzazione di attori: " + e[0] + " -> " + e[1]);
        int toCheck = 0;
        for (StructureResult.Finding f : read.findings) {
            TechLog.add("Segnalazione: " + f);
            if (f.forUser()) toCheck++;
        }
        if (toCheck > 0) postLog(ui, Msg.count("log.toCheck", toCheck));
    }

    /**
     * v6.0 - Fine di una run in cui NESSUN use case e' stato misurato: non c'e' sessione da chiudere. Nulla e' stato
     * scritto (modello, VP, dati salvati); si ripubblica il modello precedente sulla UI e si segnala il motivo. Solo EDT.
     */
    private void finishWithoutSession(CosmicAnalysisListener ui, boolean cancelled, String reason) {
        try {
            if (cancelled) state.stoppedByUser();
            ui.onBusyStateChanged(false);
            if (cancelled) ui.onLog(Msg.get("log.cancelled"));
            else ui.onAnalysisFailed(new IOException(sentence(reason) + " " + Msg.get("health.noChange")));
            restoreModelOnUi(ui);
            persistAfterRun();
            state.setRunEnd((cancelled ? RunEnd.cancelled() : RunEnd.failed(null, state.failure())).withReading(reading.isOpen()));
        } catch (Exception e) {
            ui.onBusyStateChanged(false);
            ui.onAnalysisFailed(e);
        }
    }

    // ----------------------------------------------------------------------
    // Misura di un singolo use case: Step 1 (Split) + Step 2 (Measure)
    // ----------------------------------------------------------------------

    /** Avanzamento del motore di misura sulla UI (thread di lavoro): etichetta "[id] nome - fase"; le frasi misurate vanno all'orologio. */
    private final class MeasureProgress implements UseCaseMeasurer.Hooks {
        private final CosmicAnalysisListener ui;
        private final int total;
        private volatile int done;
        /** Lavoro finito prima dello use case in corso, il suo id e il suo peso. */
        private double doneWork, weight;
        private String current = "";

        MeasureProgress(CosmicAnalysisListener ui, int total) {
            this.ui = ui;
            this.total = total;
        }

        void begin(int doneBefore, UseCaseChunk chunk, double chunkWeight) {
            done = doneBefore;
            doneWork += weight;
            weight = chunkWeight;
            current = chunk == null ? "" : chunk.id;
            clock.progress(doneWork);
        }

        private String label(UseCaseChunk chunk) {
            return "[" + chunk.id + "] " + chunk.name;
        }

        @Override public void onStage(UseCaseChunk chunk, String stage) {
            postProgress(ui, done, total, label(chunk) + " - " + stage);
        }

        @Override public void onSentence(UseCaseChunk chunk, int index, int count, String sentence, String stage) {
            postProgress(ui, done, total, label(chunk) + ": " + Msg.get("ui.progress.sentence", index, count));
            // uno use case incluso, misurato dentro un altro, ha il suo peso al suo turno
            if (count > 0 && chunk.id.equals(current)) clock.progress(doneWork + weight * (index - 1) / count);
        }

        @Override public void onLog(UseCaseChunk chunk, String message) {
            TechLog.add("[" + chunk.id + "] " + message);
        }

        @Override public void checkCancelled() {
            CosmicAiService.this.checkCancelled();
        }
    }

    /** Il motore di misura (vedi {@link UseCaseMeasurer}) collegato all'LLM e allo Step 1 (Split) di questo servizio. */
    private UseCaseMeasurer newMeasurer(List<UseCaseChunk> chunks, UseCaseMeasurer.Hooks hooks) {
        return newMeasurer(chunks, lastSectionScenarios, hooks);
    }

    private UseCaseMeasurer newMeasurer(List<UseCaseChunk> chunks, List<UseCaseChunk.SectionScenario> sections, UseCaseMeasurer.Hooks hooks) {
        // v10.1 (fase 3) - la misura passa lo schema JSON della risposta attesa; lo usa solo se MeasureConfig lo chiede
        CosmicMicroLoop.LlmCall measureCall = new CosmicMicroLoop.LlmCall() {
            @Override public String call(String systemPrompt, String userPrompt) throws IOException, InterruptedException {
                return callLlmWithRetry(systemPrompt, userPrompt, null);
            }
            @Override public String call(String systemPrompt, String userPrompt, String jsonSchema) throws IOException, InterruptedException {
                return callLlmWithRetry(systemPrompt, userPrompt, jsonSchema);
            }
        };
        return new UseCaseMeasurer(chunks, sections, measureCall, this::splitScenarioPart, hooks, MAX_CHUNK_CHARS);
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
                String row = pieces.length > 1 ? piece.trim() : piece;
                kept.append(raw == original ? row : oneSentencePerRow(row));
            }
        }
        t = kept.toString().trim();
        return t.isEmpty() ? original : t;
    }

    /** L'inizio di una riga dello Split (numero e chi agisce) seguito da due o piu' frasi, ognuna con il sistema come soggetto. */
    private static final java.util.regex.Pattern SYSTEM_SENTENCES = java.util.regex.Pattern.compile("(?i)^(\\s*(?:[\\w.]+[\\t ]+)?(?:system[\\t ]+)?)(the system\\s.*?[.;]\\s+the system\\s.*)$");

    /**
     * P-10.1.120 - Lo Split deve lasciare una frase per riga ([CosMet], [Prompt]). Quando l'LLM ne tiene insieme piu' d'una ("The system checks A. The
     * system checks B. The system records C."), ognuna prende la sua riga con lo stesso inizio: cosi' un controllo si misura da solo e non diventa
     * una Read.
     */
    static String oneSentencePerRow(String row) {
        java.util.regex.Matcher m = SYSTEM_SENTENCES.matcher(row);
        return m.matches() ? m.group(1) + m.group(2).replaceAll("(?i)(?<=[.;])\\s+(?=the system\\s)", "\n" + java.util.regex.Matcher.quoteReplacement(m.group(1))) : row;
    }

    public static final String PLUGIN_VERSION = "10.1.10";
    /** Le novita' di questa versione, per chi usa il plugin: compaiono in Impostazioni, "Informazioni". */
    public static final String BUILD_FEATURES = "\"Prova il modello\", nelle Impostazioni, fa misurare al tuo modello un esempio breve e dice se è adatto. "
            + "Prima di misurare vedi quante richieste e quanti token servono. I diagrammi nuovi sono più leggibili, ci sono anche per i processi avviati da un timer, "
            + "e si possono unire due classi. La misura conta meno movimenti inventati. Il pallino resta dentro la finestra di Visual Paradigm.";
    public static final String BUILD_FEATURES_EN = "\"Try the model\", in the Settings, has your model measure a short example and tells you whether it is suitable. "
            + "Before measuring you see how many requests and tokens are needed. The new diagrams are easier to read, they are there also for processes started by a timer, "
            + "and two classes can be merged. The measurement counts fewer invented movements. The dot stays inside the Visual Paradigm window.";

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
        VisualFeedbackApplier.setLogSink(TechLog::add);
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
        reading.clear();
        readingDirty = true;
        knownUseCaseIds = new HashSet<>();
        for (UseCaseChunk c : chunks) knownUseCaseIds.add(c.id);
        lastReport = new CosmicCalculator().compute(model);
        manualUseCaseCounter = 0;
        modelRevision++;

        beginActivities();
        suppressSync.incrementAndGet();
        try {
            if (previous != null) overviews.takeOver(previous, model);
            else overviews.forget();
            activeGenerator = new UseCaseDiagramGenerator();
            activeGenerator.setLogSink(TechLog::add);
            activeGenerator.setDrawDiagrams(cfg().is(CosmicSettings.DRAW_DIAGRAMS));
            if (!cfg().is(CosmicSettings.DRAW_DIAGRAMS)) ui.onLog(Msg.get("log.noDiagrams"));
            if (previous != null) activities.removeAll(previous);
            activeGenerator.begin(projectName, previous);
        } finally {
            suppressSync.decrementAndGet();
        }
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
        if (plans > 0) ui.onLog(Msg.get("log.diagrams", plans));
        return plans;
    }

    private static void applyDiagramSettings(CosmicSettings.Snapshot settings) {
        VisualFeedbackApplier.setShowCfpLabels(settings.is(CosmicSettings.CFP_LABELS));
        com.cosmic.vpplugin.generator.DiagramPlanner.setShowConflictNotes(settings.is(CosmicSettings.CONFLICT_NOTES));
    }

    /** Fra un diagramma e l'altro VP ha il tempo di ridisegnare la finestra e rispondere ai clic (P-9.4.1). */
    private static final long REPAINT_PAUSE_MS = 60;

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

    private String diagramName(int i) {
        UseCaseDiagramGenerator g = activeGenerator;
        return g == null ? "" : g.plannedName(i);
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
                ui.onLog(Msg.get("log.drawFailed", uc.id, String.valueOf(drawEx.getMessage())));
                TechLog.add("Disegno di [" + uc.id + "]: " + drawEx);
            }

            markDirty();
            publishCurrentScope();
            ui.onUseCaseProcessed(uc, ucReport, lastReport, processed, total);
            ui.onProgress(processed, total, "[" + uc.id + "] " + uc.name + ": " + AssistantPrompt.measure(ucReport));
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
    private void finishSession(CosmicAnalysisListener ui, PipelineDriver.Result result) {
        CosmicJsonModel model = currentModel;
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
            activities.end();
            drawOverviews();
            RunEnd end = measuredEnd(aborted ? abortReason : null);
            recordRun(model, aborted ? abortReason : null);
            logSummary(ui, model, end, aborted ? abortReason : null, result.failedIds, result.notReached);
            markDirty();
            ui.onBusyStateChanged(false);
            persistAfterRun();
            if (model != null && lastReport != null) ui.onAnalysisCompleted(model, lastReport);
            publishCurrentScope();
            if (result.error != null) ui.onAnalysisFailed(result.error);   // v8.2: errore imprevisto, ma la sessione e' stata chiusa
            state.setRunEnd(end);
        } catch (Exception e) {
            ui.onBusyStateChanged(false);
            ui.onAnalysisFailed(e);
        }
    }

    /** Il riepilogo finale, uguale per l'analisi e per la rimisura: quanto misura il software, che cosa manca, che cosa e' costato. */
    private void logSummary(CosmicAnalysisListener ui, CosmicJsonModel model, RunEnd end, String interrupted, List<String> failed, List<String> notReached) {
        int violations = 0;
        for (UseCase uc : model.allUseCases()) if (uc.violation != null) violations++;
        if (interrupted != null) ui.onLog(Msg.get("log.interrupted", interrupted));
        ui.onLog(Msg.get("log.done", end.cfp, end.processes, end.useCases, RunClock.text(end.millis)));
        if (!failed.isEmpty()) ui.onLog(Msg.get("log.notMeasured", failed.size(), String.join(", ", failed)));
        if (!notReached.isEmpty()) ui.onLog(Msg.get("log.notReached", notReached.size(), String.join(", ", notReached)));
        int unmeasured = countUnmeasuredSentences(model);
        if (unmeasured > 0) ui.onLog(Msg.count("log.unmeasured", unmeasured));
        if (violations > 0) ui.onLog(Msg.count("log.violations", violations));
        ui.onLog(Msg.get("log.usage", callLog.size(), Msg.number(callLog.promptTokens()), Msg.number(callLog.completionTokens())));
    }

    private RunEnd measuredEnd(String interrupted) {
        return RunEnd.measured(lastReport, interrupted, state.isCancelRequested(), System.currentTimeMillis() - runStart - scopeWaitMs);
    }

    // ======================================================================
    // Esportazione
    // ======================================================================

    /** Esporta il report: un .xlsx, oppure (con un nome che finisce in .csv) le tre tabelle principali in CSV per altri strumenti. {@code done}: riuscito, sull'EDT. */
    public void exportReport(File file, Runnable done) {
        ensureExecutors();
        runOnEdt(() -> {
            if (lastReport == null || currentModel == null || !currentModel.hasUseCases()) {
                state.onLog(Msg.get("log.nothingToExport"));
                return;
            }
            final CosmicSettings.Snapshot cfg = CosmicSettings.load();
            final Map<File, byte[]> out = new LinkedHashMap<>();
            if (file.getName().toLowerCase().endsWith(".csv")) {
                String base = file.getName().substring(0, file.getName().length() - 4);
                out.put(file, bom(CosmicCsvExporter.summary(currentModel, lastReport)));
                out.put(new File(file.getParentFile(), base + "_" + Msg.get("csv.file.detail") + ".csv"), bom(CosmicCsvExporter.detail(currentModel)));
                out.put(new File(file.getParentFile(), base + "_" + Msg.get("csv.file.areas") + ".csv"), bom(CosmicCsvExporter.areas(lastReport)));
            } else {
                try {
                    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                    XlsxWriter.write(bytes, ReportWorkbook.build(currentModel, lastReport, lastStructure,
                            history.isEmpty() ? null : history.get(history.size() - 1), cfg.get(CosmicSettings.MEASURER),
                            cfg.get(CosmicSettings.ORGANIZATION), resolved, changes()));
                    out.put(file, bytes.toByteArray());
                } catch (IOException | RuntimeException e) {
                    state.onLog(Msg.get("log.exportFailed", e));
                    return;
                }
            }
            final boolean open = cfg.is(CosmicSettings.EXPORT_OPEN);
            auxExecutor.submit(() -> {
                try {
                    for (Map.Entry<File, byte[]> f : out.entrySet()) Files.write(f.getKey().toPath(), f.getValue());
                    for (File f : out.keySet()) log(Msg.get("log.exported", f.getAbsolutePath()));
                } catch (IOException e) {
                    log(Msg.get("log.exportFailed", e.getMessage()));
                    return;
                }
                SwingUtilities.invokeLater(done);
                if (!open) return;
                try {
                    java.awt.Desktop.getDesktop().open(file);
                } catch (IOException | RuntimeException e) {
                    log(Msg.get("log.openFailed", e.getMessage()));
                }
            });
        });
    }

    private static byte[] bom(String text) {
        return ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8);
    }

    // ======================================================================
    // Validazione Modello vs Requisiti
    // ======================================================================

    /**
     * Ricollega il documento dei requisiti a un modello gia' misurato: estrae il testo e ne legge la struttura (v10.0: con l'LLM, come
     * l'analisi; richiede qualche minuto), la salva nel progetto con il testo e le prove ed esegue subito la validazione. La misura non si
     * rifa'. Il risultato torna sull'EDT.
     */
    public void attachRequirementsDocument(File file) {
        if (refusedWhileRunning()) return;
        ensureExecutors();
        state.addChat(ChatStore.VALIDATION, Msg.get("valid.reading", file.getName()));
        state.chatStarted();
        final ProjectIdentity from = currentIdentity();
        auxExecutor.submit(() -> {
            try {
                String text = readDocument(file);
                checkHealth(uiListener());
                StructureResult read = readStructure(text, uiListener(), null);
                if (read.chunking.chunks.isEmpty()) throw new IOException(Msg.get("log.noUseCases"));
                SwingUtilities.invokeLater(() -> {
                    state.chatFinished();
                    if (!ProjectIdentity.same(from, currentIdentity()) || currentModel == null) {
                        log(Msg.get("log.replyDiscarded"));
                        return;
                    }
                    Set<String> outside = new LinkedHashSet<>();
                    for (UseCase uc : currentModel.allUseCases()) if (uc.outOfScope) outside.add(uc.id);
                    lastChunks = new ArrayList<>(read.chunking.chunks);
                    lastActorCatalog = read.chunking.actors;
                    lastStructure = StructureRecord.of(read, text, outside);
                    persistDirty = true;
                    flushPersistence();
                    validateModelAgainstRequirements();
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    state.chatFinished();
                    state.addChat(ChatStore.VALIDATION, Msg.get("log.error", String.valueOf(e.getMessage())));
                });
            }
        });
    }

    /** true (con una riga di log) se c'e' un'analisi in corso: Assistente e validazione leggerebbero un modello a meta'. */
    private boolean refusedWhileRunning() {
        if (!state.isRunning() && trial == null) return false;
        state.onLog(Msg.get(state.isRunning() ? "log.waitRun" : "trial.wait"));
        return true;
    }

    /**
     * Confronta il modello corrente, comprese le modifiche fatte a mano su VP, con il documento. E' un controllo deterministico: nessuna
     * richiesta all'LLM.
     */
    public void validateModelAgainstRequirements() {
        runOnEdt(() -> {
            if (refusedWhileRunning()) return;
            try {
                CosmicJsonModel model = currentModel;
                if (model == null) {
                    state.addChat(ChatStore.VALIDATION, Msg.get("valid.noModel"));
                } else if (lastChunks.isEmpty() || lastStructure == null) {
                    CosmicAnalysisListener panel = state.panel();
                    if (panel != null) panel.onRequirementsMissing(Msg.get("valid.noDocument"));
                } else {
                    state.addChat(ChatStore.VALIDATION, buildValidationReport(model, lastChunks, lastStructure));
                }
            } catch (RuntimeException e) {
                TechLog.error("Validazione", e);
                state.addChat(ChatStore.VALIDATION, Msg.get("log.error", String.valueOf(e.getMessage())));
            }
            markDataDirty();
        });
    }

    /**
     * Il testo della validazione: dove il modello si allontana dal documento, che cosa manca nella misura, che cosa controllare nel
     * documento. Le relazioni del modello si cercano fra quelle che la lettura ha provato con una frase del testo, e la frase si ritrova di
     * nuovo nel testo ({@link TextAnchor}): il confronto e' con il documento, non con l'uscita della lettura.
     */
    static String buildValidationReport(CosmicJsonModel model, List<UseCaseChunk> chunks, StructureRecord st) {
        Map<String, UseCase> modelById = new LinkedHashMap<>();
        for (UseCase uc : model.allUseCases()) modelById.put(uc.id, uc);
        StringBuilder sb = new StringBuilder(Msg.get("valid.head", chunks.size(), model.useCaseCount())).append("\n");
        TextAnchor doc = new TextAnchor(st.documentText);
        int len = st.documentText.length();
        Map<String, StructureRecord.UseCaseEntry> stById = new LinkedHashMap<>();
        for (StructureRecord.UseCaseEntry e : st.useCases) stById.put(e.id, e);

        // 1. use case
        List<String> notInDoc = new ArrayList<>(), notInModel = new ArrayList<>(), renamed = new ArrayList<>();
        for (UseCase uc : model.allUseCases()) {
            StructureRecord.UseCaseEntry e = stById.get(uc.id);
            if (e == null || e.anchor.isEmpty() || doc.find(e.anchor, 0, len, false, true) == null) {
                notInDoc.add("[" + uc.id + "] " + uc.name);
            } else if (doc.find(safe(uc.name), 0, len, true, false) == null) {
                renamed.add(Msg.get("valid.renamed.item", uc.id, uc.name, e.anchor));
            }
        }
        for (StructureRecord.UseCaseEntry e : st.useCases) {
            if (!modelById.containsKey(e.id) && !e.anchor.isEmpty() && doc.find(e.anchor, 0, len, false, true) != null) {
                notInModel.add("[" + e.id + "] " + e.name);
            }
        }
        // 2. relazioni: ogni relazione del modello deve avere una prova ritrovata nel testo, e viceversa
        Map<String, List<StructureResult.Relation>> byKey = new LinkedHashMap<>();
        for (StructureResult.Relation r : st.relations) {
            String k = relationKey(r);
            if (k != null) byKey.computeIfAbsent(k, x -> new ArrayList<>()).add(r);
        }
        Map<String, String> inModel = new LinkedHashMap<>();
        for (UseCase uc : model.allUseCases()) {
            for (String inc : uc.includesIds) inModel.put("include|" + uc.id + "|" + inc, Msg.get("rel.includes", uc.id, inc));
            for (CosmicJsonModel.ExtendRelation e : uc.extendsList) {
                inModel.put("extend|" + uc.id + "|" + e.targetId, Msg.get("rel.extends", uc.id, e.targetId));
            }
        }
        List<String> withoutEvidence = new ArrayList<>(), missingInModel = new ArrayList<>();
        for (Map.Entry<String, String> m : inModel.entrySet()) {
            boolean proved = false;
            for (StructureResult.Relation r : byKey.getOrDefault(m.getKey(), Collections.<StructureResult.Relation>emptyList())) {
                if (r.evidence.isEmpty() || doc.find(r.evidence, 0, len, true, false) != null) proved = true;
            }
            if (!proved) withoutEvidence.add(m.getValue());
        }
        for (Map.Entry<String, List<StructureResult.Relation>> e : byKey.entrySet()) {
            for (StructureResult.Relation r : e.getValue()) {
                if (!r.inModel || inModel.containsKey(e.getKey())) continue;
                missingInModel.add(r.sentence() + " ('" + abbreviate(r.evidence, 80) + "')");
                break;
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
                if (doc.find(safe(a.name), 0, len, true, false) == null) actors.add(a.name + " ([" + uc.id + "])");
            }
        }
        int issues = section(sb, "valid.notInDoc", notInDoc) + section(sb, "valid.notInModel", notInModel) + section(sb, "valid.renamed", renamed)
                + section(sb, "valid.withoutEvidence", withoutEvidence) + section(sb, "valid.missingInModel", missingInModel)
                + section(sb, "valid.actors", actors);

        // 4. la misura
        List<String> unmeasured = new ArrayList<>(), omissions = new ArrayList<>(), violations = new ArrayList<>(), outside = new ArrayList<>(),
                included = new ArrayList<>();
        for (UseCaseChunk c : chunks) {
            UseCase uc = modelById.get(c.id);
            if (uc == null) continue;
            String name = "[" + c.id + "] " + c.name;
            // le frasi, non i movimenti: una frase composta ne ha piu' d'uno. Due righe del documento uguali e vicine non si distinguono da
            // una frase composta, quindi si contano come una sola da tutte e due le parti (P-10.1.75)
            int measured = 0;
            for (FunctionalProcess fp : uc.functionalProcesses) {
                List<String> steps = new ArrayList<>();
                for (SubProcess sp : fp.subProcesses) steps.add(sp.description);
                measured += runsOf(steps);
            }
            List<String> sentences = new ArrayList<>(c.mainSentences);
            for (String o : c.otherSentences) sentences.add(o.replaceFirst("^\\[[^\\]]*\\]\\s*", ""));
            int merged = sentences.size() - runsOf(sentences);
            if (uc.outOfScope) {
                outside.add(name);
            } else if (!uc.isMeasurable()) {
                List<String> callers = new ArrayList<>();
                for (UseCase other : model.allUseCases()) if (other.includesIds.contains(uc.id)) callers.add(other.id);
                included.add(callers.isEmpty() ? name : Msg.get("valid.included.item", name, String.join(", ", callers)));
            } else if (measured == 0) {
                unmeasured.add(name);
            } else if (measured + merged < c.sentenceCount) {
                omissions.add(Msg.get("valid.omissions.item", name, c.sentenceCount, measured + merged));
            }
            if (uc.violation != null) violations.add("[" + c.id + "] " + uc.violation);
        }
        issues += section(sb, "valid.unmeasured", unmeasured) + section(sb, "valid.omissions", omissions)
                + section(sb, "valid.violations", violations);

        // 5. il documento: le segnalazioni della lettura, per tipo
        Map<String, List<String>> findings = new java.util.TreeMap<>();
        for (StructureResult.Finding f : st.findings) {
            if (!f.forUser()) continue;
            String id = "[" + f.useCase + "] ";
            findings.computeIfAbsent("finding." + f.code, k -> new ArrayList<>())
                    .add((f.useCase.isEmpty() || f.message.startsWith(id) ? "" : id) + f.message);
        }
        if (!findings.isEmpty()) sb.append("\n").append(Msg.get("valid.document")).append("\n");
        for (Map.Entry<String, List<String>> f : findings.entrySet()) {
            issues += section(sb, f.getKey(), f.getValue());
            sb.append("  ").append(Msg.get("report.col.suggestion")).append(": ").append(Msg.get("fix." + f.getKey().substring("finding.".length()))).append("\n");
        }

        section(sb, "valid.outside", outside);
        section(sb, "valid.included", included);
        return sb.append("\n").append(issues == 0 ? Msg.get("valid.ok") : Msg.count("valid.issues", issues)).append("\n").toString();
    }

    /** Quante frasi restano se quelle uguali e vicine valgono una sola (senza guardare maiuscole e punteggiatura). */
    static int runsOf(List<String> sentences) {
        int n = 0;
        String last = null;
        for (String s : sentences) {
            String k = s == null ? "" : s.toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
            if (!k.equals(last)) n++;
            last = k;
        }
        return n;
    }

    /** Chiave di confronto di una relazione della struttura col modello: "include|includente|incluso" o "extend|estensione|base". */
    private static String relationKey(StructureResult.Relation r) {
        if ("include".equals(r.kind)) return "include|" + r.from + "|" + r.to;
        if (r.kind.startsWith("extend")) return "extend|" + r.from + "|" + r.to;
        return null;
    }

    private static int section(StringBuilder sb, String titleKey, List<String> items) {
        if (items.isEmpty()) return 0;
        sb.append("\n").append(Msg.get(titleKey)).append(" (").append(items.size()).append("):\n");
        int shown = Math.min(items.size(), 25);
        for (int i = 0; i < shown; i++) sb.append("  - ").append(items.get(i)).append("\n");
        if (items.size() > shown) sb.append("  - ").append(Msg.get("valid.more", items.size() - shown)).append("\n");
        return items.size();
    }

    private static String safe(String s) { return s == null ? "" : s.trim(); }

    // ======================================================================
    // Chat con contesto del modello
    // ======================================================================

    /** "Nuova chat": cancella la conversazione, anche dal progetto. */
    public void clearChat() {
        runOnEdt(() -> {
            if (state.isChatBusy()) return;
            state.clearChat();
            markDataDirty();
        });
    }

    public void sendChatMessage(String userMessage) {
        ensureExecutors();
        runOnEdt(() -> {
            if (refusedWhileRunning()) return;
            final List<String[]> messages = new ArrayList<>();
            messages.add(new String[]{"system",
                    AssistantPrompt.system(currentModel, lastReport, userMessage)});
            messages.addAll(state.chat().llmHistory(CHAT_HISTORY_MESSAGES));
            messages.add(new String[]{"user", userMessage});
            state.addChat(ChatStore.USER, userMessage);
            state.chatStarted();
            final ProjectIdentity from = currentIdentity();
            auxExecutor.submit(() -> {
                String reply = null;
                String error = null;
                try {
                    checkHealth(state);
                    reply = AssistantPrompt.withoutNotes(chatReply(messages));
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
                    state.addChat(r != null ? ChatStore.ASSISTANT : ChatStore.ERROR, r != null ? r : err);
                    markDataDirty();
                });
            });
        });
    }

    /** Un modello che ragiona a volte si ferma prima di rispondere: la stessa domanda, rifatta, di solito riesce (P-10.1.95). */
    private String chatReply(List<String[]> messages) throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return extractAssistantContent(callLlmMessages(messages, null, null, cfg().timeoutSec), false);
            } catch (EmptyReply e) {
                if (attempt == CHAT_ATTEMPTS) throw e;
            }
        }
    }

    private ProjectIdentity currentIdentity() {
        return ProjectIdentity.of(ApplicationManager.instance().getProjectManager().getProject());
    }

    private boolean sameRunProject(IProject project) {
        return project != null && ProjectIdentity.same(runIdentity, ProjectIdentity.of(project));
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
                if (added != null) recomputeAndPublish(Msg.get("sync.added", added.name), added);
            } else if (element instanceof IAssociation) {
                if (applyAssociation((IAssociation) element, true)) recomputeAndPublish(Msg.get("sync.linked"), null);
            } else if (element instanceof IClass) {
                redrawLater(Collections.<UseCase>emptySet());           // due classi divise di nuovo da un Ctrl+Z in VP
            }
        });
    }

    private void handleModelElementRemoved(IModelElement element) {
        if (suppressSync.get() > 0 || currentModel == null) return;
        SwingUtilities.invokeLater(() -> {
            if (currentModel == null) return;
            if (element instanceof IUseCase) {
                if (removeUseCaseIfPresent((IUseCase) element)) recomputeAndPublish(Msg.get("sync.removed"), null);
            } else if (element instanceof IAssociation) {
                if (applyAssociation((IAssociation) element, false)) recomputeAndPublish(Msg.get("sync.unlinked"), null);
            } else if (element instanceof IClass) {
                redrawLater(Collections.<UseCase>emptySet());           // due classi unite da VP
            }
        });
    }

    /** Rename in tempo reale (PropertyChangeListener del {@link CosmicModelChangeListener}). */
    private void handleElementPropertyChanged(IModelElement element, String propertyName) {
        if (suppressSync.get() > 0 || currentModel == null) return;
        SwingUtilities.invokeLater(() -> {
            if (currentModel == null || propertyName == null || !propertyName.toLowerCase().contains("name")) return;
            String newName = safeTrim(element.getName());
            if (element instanceof IClass) {
                renameObject(element.getId(), newName);
                return;
            }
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
                recomputeAndPublish(Msg.get("sync.renamed", old, newName), dto);
            } else if (element instanceof IActor) {
                List<Actor> sharing = currentModel.findActorsByVpId(element.getId());   // v5.1: un IActor, una voce per area
                if (sharing.isEmpty() || newName.equals(sharing.get(0).name)) return;
                String old = sharing.get(0).name;
                for (Actor actor : sharing) actor.name = newName;
                recomputeAndPublish(Msg.get("sync.actorRenamed", old, newName), null);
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
        activities.replace(dto.functionalProcesses, Collections.<FunctionalProcess>emptyList());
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
        recomputeAndPublish(total -> reason, affected == null ? Collections.<UseCase>emptySet() : Collections.singleton(affected));
    }

    /** @param reason che cosa scrivere nel log, dato il nuovo totale */
    private void recomputeAndPublish(java.util.function.IntFunction<String> reason, Set<UseCase> affected) {
        if (currentModel == null || recomputing) return;
        recomputing = true;
        try {
            CosmicCalculator calculator = new CosmicCalculator();
            lastReport = calculator.compute(currentModel);
            calculator.applyViolationFlags(currentModel, lastReport);
            suppressSync.incrementAndGet();
            try {
                for (UseCase uc : affected) VisualFeedbackApplier.applyToUseCase(uc, findUseCaseReport(lastReport, uc.id));
                redrawLater(affected);
            } catch (Exception ex) {
                TechLog.add("Feedback visivo non applicato: " + ex);
            } finally {
                suppressSync.decrementAndGet();
            }
            markDirty();
            CosmicAnalysisListener ui = uiListener();
            if (ui != null) ui.onModelSynchronized(currentModel, lastReport, reason.apply(lastReport.totalCfp));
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
        CosmicJsonModel inScope = id == null ? null : processDrawnIn(model, id);
        boolean whole = id != null && (id.equals(model.contextDiagramId) || id.equals(model.classDiagramId));      // mostrano tutta la misura
        CosmicReport scoped = whole ? total : inScope != null ? new CosmicCalculator().compute(inScope) : new CosmicCalculator().computeScoped(model, ids);
        lastActiveDiagramId = id;
        publishedDiagramName = name;
        publishedRevision = modelRevision;
        publishedReport = total;
        publishedUi = ui;
        scopeComputations++;
        ui.onScopeChanged(name, scoped, total);
    }

    /** Il solo processo di un diagramma di attivita', come se fosse tutto il modello; null se il diagramma non e' uno di quelli. */
    private static CosmicJsonModel processDrawnIn(CosmicJsonModel model, String diagramId) {
        for (UseCase uc : model.allUseCases()) {
            for (FunctionalProcess fp : uc.functionalProcesses) {
                if (!diagramId.equals(fp.activityDiagramId)) continue;
                FunctionalArea area = model.areaOf(uc);
                CosmicJsonModel one = new CosmicJsonModel();
                UseCase only = new UseCase();
                only.id = uc.id;
                only.name = uc.name;
                only.functionalProcesses.add(fp);
                one.findOrCreateArea(area.id, area.name, area.subsystem).addUseCase(only);
                return one;
            }
        }
        return null;
    }

    /** Quante volte e' stato davvero ricalcolato lo scope (test e diagnostica). */
    private int scopeComputations;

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

    /** Dati da scrivere (chat, storico) anche senza un modello. */
    private void markDataDirty() {
        persistDirty = true;
        if (persistTimer != null) persistTimer.restart();
    }

    private void persistAfterRun() {
        persistDirty = true;
        flushPersistence();
    }

    /**
     * Scrive nel progetto (proprieta', compresse) modello e requisiti, log, chat e storico: solo cio' che e' cambiato.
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
                if (historyDirty) {
                    ProjectData.write(store, ProjectData.HISTORY, history.isEmpty() ? null : RunRecord.toJson(history));
                    historyDirty = false;
                }
                if (scopeDirty) {
                    ProjectData.write(store, ProjectData.SCOPE, scopeMemory.text());
                    scopeDirty = false;
                }
                if (readingDirty && !state.isRunning()) {
                    ProjectData.write(store, ProjectData.READING, reading.toJson());
                    readingDirty = false;
                }
                if (resolvedDirty) {
                    ProjectData.write(store, ProjectData.REVIEW, String.join("\n", resolved));
                    resolvedDirty = false;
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

    /** La misura che sta per essere sostituita resta nello storico con le correzioni di chi misura: e' quella da confrontare con la prossima. */
    private void keepCorrections() {
        if (history.isEmpty() || currentModel == null || lastReport == null || !currentModel.hasUseCases()) return;
        history.get(history.size() - 1).takeMeasures(currentModel, lastReport.totalCfp);
        historyDirty = true;
    }

    /** Le informazioni sulla misura appena chiusa (e i suoi movimenti, senza testo) vanno nello storico del progetto e nel report. */
    private void recordRun(CosmicJsonModel model, String interrupted) {
        RunRecord r = run;
        if (interrupted != null) r.info.put(RunRecord.INTERRUPTED, interrupted);
        r.info.put(RunRecord.DURATION, RunClock.text(System.currentTimeMillis() - runStart - scopeWaitMs));
        r.info.put(RunRecord.CALLS, String.valueOf(callLog.size()));
        r.info.put(RunRecord.TOKENS_IN, String.valueOf(callLog.promptTokens()));
        r.info.put(RunRecord.TOKENS_OUT, String.valueOf(callLog.completionTokens()));
        RunRecord last = history.isEmpty() ? null : history.get(history.size() - 1);
        if (last != null && remeasuring == Remeasure.ONE) {          // la stessa misura, con uno use case rifatto
            last.info.merge(RunRecord.REMEASURED, remeasuredOnly, (a, b) -> a.contains(b) ? a : a + ", " + b);
            r = last;
        } else if (last != null && remeasuring == Remeasure.MISSING) {  // la stessa misura, ripresa
            r = resumed(last, r, interrupted);
        }
        if (r == last) history.remove(last);
        r.takeMeasures(model, lastReport.totalCfp);
        history.add(r);
        while (history.size() > RunRecord.KEPT) history.remove(0);
        historyDirty = true;
    }

    /** Una misura ripresa e' una sola: data e documento della prima parte, tempi e richieste sommati, tutti i modelli usati. */
    static RunRecord resumed(RunRecord first, RunRecord rest, String interrupted) {
        first.info.merge(RunRecord.DURATION, rest.get(RunRecord.DURATION), (a, b) -> a + " + " + b);
        for (String k : new String[]{RunRecord.CALLS, RunRecord.TOKENS_IN, RunRecord.TOKENS_OUT}) {
            first.info.merge(k, rest.get(k), (a, b) -> String.valueOf(Long.parseLong(a) + Long.parseLong(b)));
        }
        for (String k : new String[]{RunRecord.MODEL, RunRecord.VERSION}) {
            first.info.merge(k, rest.get(k), (a, b) -> java.util.Arrays.asList(a.split(", ")).contains(b) ? a : a + ", " + b);
        }
        if (interrupted == null) first.info.remove(RunRecord.INTERRUPTED);
        else first.info.put(RunRecord.INTERRUPTED, interrupted);
        return first;
    }

    /**
     * "Rimuovi i dati COSMIC dal progetto": modello, requisiti, log, chat e storico. I diagrammi di VP restano.
     * @return false se c'e' un'analisi in corso o nessun progetto
     */
    public boolean removeProjectData() {
        IProject active = ApplicationManager.instance().getProjectManager().getProject();
        if (active == null || state.isRunning()) return false;
        suppressSync.incrementAndGet();
        try {
            ProjectData.removeAll(ProjectData.of(active));
        } finally {
            suppressSync.decrementAndGet();
        }
        clearModelState();
        reading.clear();
        dataIdentity = ProjectIdentity.of(active);
        state.onLog(Msg.get("log.dataRemoved"));
        return true;
    }

    /** Log, chat e storico del progetto {@code project}; {@code reload}: il progetto e' stato riaperto. */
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
            history.clear();
            history.addAll(RunRecord.fromJson(ProjectData.read(store, ProjectData.HISTORY)));
            scopeMemory.restore(ProjectData.read(store, ProjectData.SCOPE));
            reading.restore(ProjectData.read(store, ProjectData.READING));
            readingDirty = false;
            if (reading.isOpen()) state.setRunEnd(RunEnd.cancelled().withReading(true));
            String done = ProjectData.read(store, ProjectData.REVIEW);
            resolved.clear();
            if (done != null) resolved.addAll(Arrays.asList(done.split("\n")));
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
        history.clear();
        historyDirty = false;
        compareWith = null;
        compareChosen = false;
        scopeMemory.restore(null);
        scopeDirty = false;
        reading = new ReadingMemory();
        readingDirty = false;
        resolved.clear();
        resolvedDirty = false;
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
     * activeGenerator}, id noti, persistenza pendente) e notifica la UI con {@code onModelCleared()}. Non tocca i dati
     * salvati nel progetto. Solo EDT.
     */
    private void clearModelState() {
        edits.clear();
        toRedraw.clear();
        overviews.forget();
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
     * @param reload true (progetto appena aperto): rilegge i dati anche se il modello in memoria e' dello stesso progetto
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
        try {
            json = ProjectData.read(ProjectData.of(project), ProjectData.MODEL);
        } catch (RuntimeException e) {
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

        applyStoredModel(project, json);
    }

    /** Il JSON diventa il modello del progetto, riallineato con VP e pubblicato sul pannello. Solo EDT. */
    private void applyStoredModel(IProject project, String json) {
        edits.clear();
        CosmicAnalysisListener ui = uiListener();
        CosmicJsonModel model;
        List<UseCaseChunk> restoredChunks;
        List<UseCaseChunk.SectionScenario> restoredSections;
        StructureRecord restoredStructure;
        try {
            model = CosmicModelSerializer.fromJson(json);
            restoredChunks = CosmicModelSerializer.chunksFromJson(json);
            restoredSections = CosmicModelSerializer.sectionScenariosFromJson(json);
            restoredStructure = CosmicModelSerializer.structureFromJson(json);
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
        if (changed) markDirty();
        modelChangeListener.attachToExistingElements(project);            // v6.0: rename in tempo reale anche dopo la riapertura
        overviews.opened(model);
        followClasses(model);

        if (ui != null) {
            ui.onLog(Msg.get("log.restored", model.useCaseCount(), lastReport.totalCfp));
            for (String n : notes) ui.onLog(n);
            ui.onAnalysisCompleted(model, lastReport);
        }
        publishCurrentScope(true);
        if (!history.isEmpty() && !history.get(history.size() - 1).get(RunRecord.INTERRUPTED).isEmpty()) state.setRunEnd(RunEnd.incomplete(lastReport));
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
            notes.add(Msg.get("sync.nonePresent"));
            return false;
        }
        for (UseCase uc : gone) {
            model.removeUseCase(uc);                 // dall'area + include/extend di ogni altra area
            changed = true;
        }
        if (!gone.isEmpty()) {
            StringBuilder ids = new StringBuilder();
            for (UseCase uc : gone) ids.append(ids.length() == 0 ? "" : ", ").append(uc.id);
            notes.add(Msg.count("sync.gone", gone.size(), ids));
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
        if (moved > 0) notes.add(Msg.count("sync.moved", moved));
        if (added > 0) notes.add(Msg.count("sync.new", added));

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
            notes.add(Msg.get("sync.noIncludes"));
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
            notes.add(Msg.get("sync.noExtends"));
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
            notes.add(Msg.get("sync.noActors"));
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

    private final ManualEdits edits = new ManualEdits();

    /**
     * La stessa correzione su una o piu' righe: ricalcola SUBITO i CFP (nessuna chiamata all'LLM), aggiorna stereotipi e descrizione degli
     * use case in VP, avvisa il pannello e programma il salvataggio nel progetto. Solo EDT. Rifiutata mentre un'analisi e' in corso.
     *
     * @return false se non cambia niente: valori uguali o non validi, analisi in corso
     */
    public boolean applyManualEdits(java.util.Collection<SubProcess> rows, ManualEdits.Field field, String value) {
        if (currentModel == null || state.isRunning()) return false;
        return publishEdit(edits.apply(currentModel, rows, field, value), "edit.done");
    }

    /** Annulla l'ultima correzione a mano. @return false se non ce ne sono */
    public boolean undoManualEdit() {
        if (currentModel == null || state.isRunning()) return false;
        return publishEdit(edits.undo(currentModel), "edit.undone");
    }

    public boolean redoManualEdit() {
        if (currentModel == null || state.isRunning()) return false;
        return publishEdit(edits.redo(currentModel), "edit.redone");
    }

    /** Aggiunge un movimento al processo. {@code separate}: ne ripete uno, e chi misura dichiara che i requisiti lo chiedono separato. */
    public boolean addMovement(FunctionalProcess fp, SubProcess row, boolean separate) {
        if (currentModel == null || state.isRunning()) return false;
        Set<UseCase> changed = edits.add(currentModel, fp, row);
        if (separate) {
            for (UseCase uc : changed) {
                for (ConformityCheck.Repeat r : ConformityCheck.repeats(fp)) if (r.rows.contains(row)) setResolved(ReviewList.keyOf(r.key(uc.id, fp)), true);
            }
        }
        return publishEdit(changed, "edit.added");
    }

    /** Segna i processi come rivisti da chi misura, o toglie il segno. */
    public boolean setReviewed(java.util.Collection<FunctionalProcess> processes, boolean on) {
        if (currentModel == null || state.isRunning()) return false;
        String who = CosmicSettings.load().get(CosmicSettings.MEASURER).trim();
        String mark = new java.text.SimpleDateFormat("yyyy-MM-dd").format(new java.util.Date()) + (who.isEmpty() ? "" : ", " + who);
        Set<UseCase> changed = edits.review(currentModel, processes, on ? mark : null);
        if (changed.isEmpty()) return false;
        String ids = idsOf(changed);
        recomputeAndPublish(total -> Msg.get(on ? "edit.reviewed" : "edit.notReviewed", ids), Collections.<UseCase>emptySet());
        return true;
    }

    private static String idsOf(Set<UseCase> all) {
        List<String> ids = new ArrayList<>();
        for (UseCase uc : all) ids.add(uc.id);
        return String.join(", ", ids);
    }

    /** Quanto della misura attuale e' stato rivisto. Solo EDT. */
    public ReviewStatus reviewStatus() { return ReviewStatus.of(currentModel, lastReport, lastStructure, resolved); }

    /** Il testo del documento letto; null se il modello non viene da un documento. */
    public String documentText() { return lastStructure == null ? null : lastStructure.documentText; }

    /** Quanti processi con il lavoro di chi misura (rivisti, corretti) andrebbero persi rimisurando {@code ucId}; null = tutto il progetto. */
    public int handWork(String ucId) {
        int n = 0;
        if (currentModel == null) return n;
        for (UseCase uc : currentModel.allUseCases()) {
            if (ucId != null && !uc.id.equals(ucId) && !uc.inlinedFragmentIds.contains(ucId)) continue;
            for (FunctionalProcess fp : uc.functionalProcesses) {
                boolean touched = fp.reviewed != null;
                for (SubProcess sp : fp.subProcesses) touched |= sp.manuallyEdited;
                if (touched) n++;
            }
        }
        return n;
    }

    // ----------------------------------------------------------------------
    // Misura delle modifiche: la misura attuale contro una precedente
    // ----------------------------------------------------------------------

    /** La misura scelta per il confronto; null = quella proposta da {@link ChangeSize#baseline}. */
    private RunRecord compareWith;
    private boolean compareChosen;

    /** Le misure precedenti a quella attuale, dalla piu' vecchia. */
    public List<RunRecord> earlierMeasures() { return history.size() < 2 ? Collections.<RunRecord>emptyList() : new ArrayList<>(history.subList(0, history.size() - 1)); }

    /** @param record null = nessun confronto */
    public void compareWith(RunRecord record) {
        compareWith = record;
        compareChosen = true;
    }

    /** Il confronto scelto (o proposto) con la misura attuale, correzioni comprese; null se non c'e' niente da confrontare. Solo EDT. */
    public ChangeSize changes() {
        if (currentModel == null || lastReport == null || state.isRunning()) return null;
        List<RunRecord> earlier = earlierMeasures();
        int at = compareChosen ? earlier.indexOf(compareWith) : ChangeSize.baseline(history);
        if (at < 0 || at >= earlier.size()) return null;
        keepCorrections();
        return ChangeSize.between(earlier.get(at), history.get(history.size() - 1));
    }

    public boolean canUndoManualEdit() { return edits.canUndo(); }
    public boolean canRedoManualEdit() { return edits.canRedo(); }

    private boolean publishEdit(Set<UseCase> changed, String messageKey) {
        if (changed.isEmpty()) return false;
        String ids = idsOf(changed);
        recomputeAndPublish(total -> Msg.get(messageKey, ids, total), changed);
        return true;
    }

    /** Che cosa e' riuscito a mostrare {@link #showInVp}. */
    public enum Shown {
        /** Il diagramma con lo use case e' aperto. */
        DIAGRAM,
        /** Lo use case c'e', ma nessun diagramma lo disegna. */
        UNDRAWN,
        /** Il progetto aperto non e' quello della misura, o lo use case non c'e' piu'. */
        MISSING,
        /** Lo use case c'e', ma VP non lo ha mostrato. */
        FAILED
    }

    /**
     * Doppio clic nella Struttura COSMIC: apre il diagramma in cui lo use case e' disegnato (la sua vista principale). La selezione nel Model
     * Explorer non c'e' piu': {@code ViewManager.selectInModelExplorer} falliva sempre, con il pannello ridotto a linguetta (P-10.1.78). Solo EDT.
     */
    public Shown showInVp(String ucId) {
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        CosmicJsonModel model = currentModel;
        if (project == null || model == null || !isModelOf(project)) return Shown.MISSING;
        String elementId = null;
        for (UseCase u : model.allUseCases()) if (u.id != null && u.id.equals(ucId)) elementId = u.vpElementId;
        Object element = VpModelLookup.elementById(project, elementId);
        if (!(element instanceof IModelElement)) return Shown.MISSING;
        IModelElement useCase = (IModelElement) element;
        try {
            com.vp.plugin.diagram.IDiagramElement view = useCase.getMasterView();
            com.vp.plugin.diagram.IDiagramElement[] views = useCase.getDiagramElements();
            if (view == null && views != null && views.length > 0) view = views[0];
            if (view == null) return Shown.UNDRAWN;
            ApplicationManager.instance().getDiagramManager().openDiagramElement(view);
            return Shown.DIAGRAM;
        } catch (RuntimeException e) {
            TechLog.error("Diagramma di " + ucId + " non aperto", e);
            return Shown.FAILED;
        }
    }

    // ======================================================================
    // Diagrammi di attivita' (U11)
    // ======================================================================

    private final VpCanvas drawing = new VpCanvas();
    private final ActivityDiagrams activities = new ActivityDiagrams(drawing, this::textOf, this::log);

    /** Quanto si aspetta dopo l'ultima correzione: un processo lungo occupa VP per qualche secondo, e non a ogni tasto. */
    private static final int REDRAW_AFTER_MS = 1_500;
    private final Set<UseCase> toRedraw = new LinkedHashSet<>();
    private final javax.swing.Timer redrawTimer = new javax.swing.Timer(REDRAW_AFTER_MS, e -> redrawActivities());

    private void redrawLater(Set<UseCase> changed) {
        if (changed.isEmpty() && (currentModel == null || currentModel.contextDiagramId == null && currentModel.classDiagramId == null)) return;
        toRedraw.addAll(changed);
        redrawTimer.setRepeats(false);
        redrawTimer.restart();
    }

    private void redrawActivities() {
        List<UseCase> now = new ArrayList<>(toRedraw);
        toRedraw.clear();
        CosmicJsonModel model = currentModel;
        if (model == null || !isModelOf(ApplicationManager.instance().getProjectManager().getProject())) return;
        now.removeIf(uc -> model.findUseCase(uc.id) != uc);            // tolto o rimisurato nel frattempo
        if (!now.isEmpty()) activities.changed(model, lastReport, now);
        if (state.isRunning()) return;                                 // gli altri due a misura finita
        boolean corrected = false;
        for (MeasureDiagrams.Rename r; (r = overviews.fromVp(model)) != null; ) corrected |= renameObject(null, r);
        if (corrected) return;                                         // la correzione ha gia' chiesto il prossimo giro
        String before = overviewIds();
        overviews.update(model, lastReport, Collections.<MeasureDiagrams.Kind>emptySet());
        if (before.equals(overviewIds())) return;
        markDirty();
        followClasses(model);
    }

    /** Rinominare una classe della misura la corregge, anche se la classe c'era gia' quando il plugin l'ha riconosciuta. */
    private void followClasses(CosmicJsonModel model) {
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        for (String id : model.objectClasses.keySet()) {
            Object c = VpModelLookup.elementById(project, id);
            if (c instanceof IClass) modelChangeListener.follow((IClass) c);
        }
    }

    // ----------------------------------------------------------------------
    // Contesto COSMIC e classi del dominio (U12, U13)
    // ----------------------------------------------------------------------

    private final MeasureDiagrams overviews = new MeasureDiagrams(new OverviewCanvas(), this::log);

    /** A misura finita: nascono quelli scelti nelle Impostazioni, si aggiornano quelli che ci sono. */
    private void drawOverviews() {
        if (currentModel == null || lastReport == null) return;
        Set<MeasureDiagrams.Kind> wanted = java.util.EnumSet.noneOf(MeasureDiagrams.Kind.class);
        if (cfg().is(CosmicSettings.DRAW_DIAGRAMS)) {
            if (cfg().is(CosmicSettings.CONTEXT_DIAGRAM)) wanted.add(MeasureDiagrams.Kind.CONTEXT);
            if (cfg().is(CosmicSettings.CLASS_DIAGRAM)) wanted.add(MeasureDiagrams.Kind.CLASSES);
        }
        overviews.update(currentModel, lastReport, wanted);
    }

    /** Il contesto o le classi: si apre, e se non c'e' si disegna. Solo EDT. */
    public Shown showOverview(MeasureDiagrams.Kind kind) {
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        if (project == null || currentModel == null || !isModelOf(project)) return Shown.MISSING;
        String before = overviewIds();
        Shown shown = overviews.show(currentModel, lastReport, kind);
        if (!before.equals(overviewIds())) markDirty();
        return shown;
    }

    /** Che cosa il progetto salva di questi due diagrammi. */
    private String overviewIds() { return currentModel.contextDiagramId + "|" + currentModel.classDiagramId + "|" + currentModel.objectClasses; }

    /** Chi misura ha rinominato in VP la classe di un oggetto: e' una correzione della misura, come quelle fatte nella Struttura COSMIC. */
    private void renameObject(String classId, String name) {
        if (!currentModel.objectClasses.containsKey(classId)) return;
        overviews.touched();
        MeasureDiagrams.Rename r = name.isEmpty() ? null : MeasureDiagrams.renamed(currentModel, classId, name);
        if (r == null) {
            redrawLater(Collections.<UseCase>emptySet());               // senza nome: torna quello della misura
            return;
        }
        if (state.isRunning()) {
            log(Msg.get("sync.objectBusy", r.object.name));
            return;
        }
        renameObject(classId, r);
    }

    /** @param classId la classe rinominata; null se i collegamenti fra classi e oggetti sono gia' a posto */
    private boolean renameObject(String classId, MeasureDiagrams.Rename r) {
        Set<UseCase> changed = edits.apply(currentModel, r.rows, ManualEdits.Field.OBJECT_OF_INTEREST, r.to);
        if (changed.isEmpty()) return false;
        if (classId != null && r.joined != null) overviews.joined(classId, r);
        else if (classId != null) currentModel.objectClasses.put(classId, MeasureDiagramPlanner.objectKey(r.to));
        recomputeAndPublish(total -> Msg.get(r.joined == null ? "sync.objectRenamed" : "sync.objectsJoined", r.object.name, r.to, r.rows.size(), total), changed);
        return true;
    }

    private final class OverviewCanvas implements MeasureDiagrams.Canvas {
        private MeasureDiagramGenerator generator() {
            return new MeasureDiagramGenerator(ApplicationManager.instance().getDiagramManager(), TechLog::add);
        }

        private String draw(String title, java.util.function.Supplier<IDiagramUIModel> drawing) {
            long start = System.currentTimeMillis();
            suppressSync.incrementAndGet();
            try {
                IDiagramUIModel d = drawing.get();
                TechLog.add("Diagramma '" + title + "': " + (System.currentTimeMillis() - start) + " ms" + (d == null ? ", non disegnato" : ""));
                return d == null ? null : d.getId();
            } finally {
                suppressSync.decrementAndGet();
            }
        }

        @Override public String context(MeasureDiagramPlanner.ContextPlan plan, String diagramId, boolean numbersOnly) {
            MeasureDiagramGenerator.Texts t = new MeasureDiagramGenerator.Texts();
            t.title = Msg.get("context.title", plan.system).trim();
            t.note = plan.note(Msg::get);
            t.boundary = Msg.get("context.boundary");
            t.storage = Msg.get("context.storage");
            return draw(t.title, () -> generator().context(plan, t, drawing.diagram(diagramId), numbersOnly));
        }

        @Override public List<MeasureDiagramGenerator.ClassView> classViews(String diagramId) { return MeasureDiagramGenerator.classViews(drawing.diagram(diagramId)); }

        @Override public void removeView(String diagramId, String shapeId) {
            suppressSync.incrementAndGet();
            try {
                MeasureDiagramGenerator.removeView(drawing.diagram(diagramId), shapeId);
            } finally {
                suppressSync.decrementAndGet();
            }
        }

        @Override public String classes(MeasureDiagramPlanner.ClassPlan plan, String diagramId, Map<String, String> known, Map<String, Set<Object>> was, Map<String, int[]> spots) {
            MeasureDiagramGenerator.Texts t = new MeasureDiagramGenerator.Texts();
            t.title = Msg.get("classes.title", plan.system).trim();
            t.note = plan.note(Msg::get);
            return draw(t.title, () -> generator().classes(plan, t, drawing.diagram(diagramId), known, was, spots));
        }

        @Override public boolean exists(String diagramId) { return drawing.exists(diagramId); }
        @Override public boolean open(String diagramId) { return drawing.open(diagramId); }
    }

    private void beginActivities() {
        activities.begin(cfg().is(CosmicSettings.DRAW_DIAGRAMS) && ActivityDiagrams.ALL.equals(cfg().get(CosmicSettings.ACTIVITY_DIAGRAMS)));
    }

    /** I diagrammi di uno use case appena misurato: il disegno va avanti mentre il modello risponde per il prossimo. */
    private void drawActivities(String ucId) {
        final CosmicJsonModel model = runModel;
        SwingUtilities.invokeLater(() -> {
            UseCase uc = model == null || model != currentModel ? null : model.findUseCase(ucId);
            if (uc == null || !sameRunProject(ApplicationManager.instance().getProjectManager().getProject())) return;
            activities.measured(model, lastReport, uc);
            markDirty();
        });
    }

    /** Il diagramma di attivita' di un processo: si apre, e se non c'e' si disegna. Solo EDT. */
    public Shown showActivity(UseCase uc, FunctionalProcess fp) {
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        CosmicJsonModel model = currentModel;
        if (project == null || model == null || !isModelOf(project) || !(VpModelLookup.elementById(project, uc.vpElementId) instanceof IModelElement)) {
            return Shown.MISSING;
        }
        redrawActivities();
        String before = fp.activityDiagramId;
        Shown shown = activities.show(model, lastReport, uc, fp);
        if (!Objects.equals(before, fp.activityDiagramId)) markDirty();
        return shown;
    }

    /** Il testo da cui viene la misura: quello del documento, o quello scritto in VP se lo use case e' stato rimisurato da li'. */
    private UseCaseChunk textOf(String ucId) {
        UseCaseChunk document = null;
        for (UseCaseChunk c : lastChunks) if (c.id.equals(ucId)) document = c;
        UseCase uc = currentModel == null ? null : currentModel.findUseCase(ucId);
        if (uc == null || uc.specFingerprint == null || document != null && uc.specFingerprint.equals(documentFingerprint(document))) return document;
        Object element = VpModelLookup.elementById(ApplicationManager.instance().getProjectManager().getProject(), uc.vpElementId);
        if (!(element instanceof IUseCase)) return document;
        String spec = UseCaseDescription.specificationOf(((IUseCase) element).getDescription(), ucId);
        return spec.isEmpty() ? document : chunkFromSpec(new RemeasureItem(ucId, uc.name, spec, uc.specFingerprint, false), 0, uc);
    }

    private final class VpCanvas implements ActivityDiagrams.Canvas {
        private IProject project() { return ApplicationManager.instance().getProjectManager().getProject(); }

        private IDiagramUIModel diagram(String id) {
            Object d = VpModelLookup.diagramOf(project(), id);
            return d instanceof IDiagramUIModel ? (IDiagramUIModel) d : null;
        }

        private com.cosmic.vpplugin.generator.ActivityDiagramGenerator generator() {
            return new com.cosmic.vpplugin.generator.ActivityDiagramGenerator(ApplicationManager.instance().getDiagramManager(), TechLog::add);
        }

        @Override public String draw(com.cosmic.vpplugin.generator.ActivityPlanner.Plan plan, UseCase uc, String diagramId) {
            Object element = VpModelLookup.elementById(project(), uc.vpElementId);
            if (!(element instanceof IModelElement)) return null;
            long start = System.currentTimeMillis();
            suppressSync.incrementAndGet();
            try {
                IDiagramUIModel d = generator().draw(plan, (IModelElement) element, diagram(diagramId));
                TechLog.add("Diagramma di attivita' '" + plan.name + "': " + plan.nodes.size() + " nodi, " + plan.flows.size() + " archi, "
                        + (System.currentTimeMillis() - start) + " ms" + (d == null ? ", non disegnato" : ""));
                return d == null ? null : d.getId();
            } finally {
                suppressSync.decrementAndGet();
            }
        }

        @Override public boolean exists(String diagramId) { return diagram(diagramId) != null; }

        @Override public void remove(String diagramId) {
            IDiagramUIModel d = diagram(diagramId);
            if (d == null) return;
            suppressSync.incrementAndGet();
            try {
                generator().remove(d);
            } finally {
                suppressSync.decrementAndGet();
            }
        }

        @Override public boolean open(String diagramId) {
            try {
                ApplicationManager.instance().getDiagramManager().openDiagram(diagram(diagramId));
                return true;
            } catch (RuntimeException e) {
                TechLog.error("Diagramma di attivita' non aperto", e);
                return false;
            }
        }
    }

    // ======================================================================
    // Da rivedere
    // ======================================================================

    /** Le voci che chi misura ha segnato come risolte; stanno nel progetto. */
    private final Set<String> resolved = new LinkedHashSet<>();
    private boolean resolvedDirty;

    /** Che cosa resta da rivedere nella misura attuale. Solo EDT. */
    public List<ReviewList.Item> review() { return ReviewList.build(currentModel, lastReport, lastStructure, resolved); }

    public void setResolved(String key, boolean on) {
        if (!(on ? resolved.add(key) : resolved.remove(key))) return;
        resolvedDirty = true;
        markDataDirty();
    }

    /** Chi mostra solo l'andamento dell'analisi (il pallino); null = nessuno. */
    public void watch(CosmicAnalysisListener watcher) { runOnEdt(() -> state.setWatcher(watcher)); }

    /** I CFP della misura che il progetto ha adesso; null se non ce n'e' una. */
    public Integer currentCfp() {
        CosmicReport r = lastReport;
        return currentModel == null || r == null ? null : r.totalCfp;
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

    /** Che cosa rimisurare. */
    private enum Remeasure {
        /** Tutto: le correzioni a mano vanno perse. */
        ALL,
        /** Gli use case nuovi, cambiati in VP o con frasi senza misura. */
        CHANGED,
        /** Quelli dell'ambito rimasti senza misura dopo un'interruzione. */
        MISSING,
        /** Uno solo, piu' quelli che lo includono. */
        ONE
    }

    /** La rimisura in corso; null durante un'analisi. */
    private Remeasure remeasuring;
    private String remeasuredOnly;

    /** Riprende una misura interrotta: solo gli use case rimasti senza misura, con lo stesso testo, ambito e modo. */
    public void resume() { remeasure(Remeasure.MISSING, null); }

    /** Rimisura uno use case solo; quelli che lo includono contano i suoi movimenti e si rimisurano con lui. */
    public void remeasureOne(String ucId) { remeasure(Remeasure.ONE, ucId); }

    /**
     * Rilegge dal canvas di VP nome e testo (campo Specification/Description) di OGNI use case, li invia alla pipeline
     * Split + Micro-Loop e ricalcola l'albero; poi riallinea relazioni &lt;&lt;include&gt;&gt;/&lt;&lt;extend&gt;&gt;, attori ed
     * eventuali use case cancellati con lo stato reale di VP.
     *
     * @param onlyChanged true: rimisura solo use case nuovi, con testo/nome modificato dall'ultima misura o con frasi non
     *                    misurate; gli altri conservano la misura (comprese le correzioni manuali). false: rimisura tutto
     *                    (le correzioni manuali vengono sovrascritte).
     */
    public void remeasureFromVp(boolean onlyChanged) { remeasure(onlyChanged ? Remeasure.CHANGED : Remeasure.ALL, null); }

    private void remeasure(Remeasure which, String ucId) {
        if (!beginRun(true, which == Remeasure.MISSING ? "log.startResume" : which == Remeasure.ONE ? "log.startOne" : "log.startRemeasure", ucId, null)) return;
        remeasuring = which;
        remeasuredOnly = ucId;
        lastCommand = () -> remeasure(which, ucId);
        submitRun(() -> runRemeasure(which, ucId, state));
    }

    private void runRemeasure(Remeasure which, String only, CosmicAnalysisListener ui) throws Exception {
        checkHealth(ui);                    // come Analizza: server non pronto = non si tocca nulla

        // --- Fase 1 (EDT): fotografia di VP e piano di lavoro ---
        final List<RemeasureItem> items = new ArrayList<>();
        onEdtAndWait(() -> planRemeasure(which, only, items, ui));
        final List<RemeasureItem> work = new ArrayList<>();
        for (RemeasureItem it : items) if (it.measure) work.add(it);
        final int total = work.size();
        postLog(ui, Msg.get("log.toRemeasure", total, items.size()));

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
        double allWork = 0;
        for (UseCaseChunk c : remeasureChunks) if (workIds.contains(c.id)) allWork += weightOf(c, Collections.<String>emptySet());
        clock.beginWork(allWork, false);
        int grandTotal = total;
        try {
            for (int qi = 0; qi < queue.size(); qi++) {
                checkCancelled();
                healthGate();
                final RemeasureItem it = queue.get(qi);
                final int shownTotal = grandTotal;
                UseCaseChunk chunk = null;
                for (UseCaseChunk c : remeasureChunks) if (c.id.equals(it.ucId)) chunk = c;
                progress.begin(done, chunk, chunk == null ? 1 : weightOf(chunk, Collections.<String>emptySet()));
                if (chunk != null) progress.onStage(chunk, Msg.get("ui.stage.split"));

                UseCaseMeasurer.Outcome measured;
                try {
                    measured = measurer.measure(it.ucId);
                    if (measured == null) throw new IOException(Msg.get("note.notFound"));
                    if (measured.failed()) {
                        failures++;
                        consecutiveFailures++;
                        failedIds.add(it.ucId);
                        postLog(ui, Msg.get("log.ucFailed", it.ucId, it.name, measured.error != null ? measured.error : Msg.get("run.badAnswer")));
                    }
                    else consecutiveFailures = 0;
                } catch (AnalysisCancelled | PipelineDriver.StopRun | InterruptedException c) {
                    throw c;
                } catch (Exception e) {
                    measured = new UseCaseMeasurer.Outcome(chunk != null ? chunk : remeasureChunks.get(0));
                    measured.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    TechLog.error("Use case " + it.ucId, e);
                    failures++;
                    consecutiveFailures++;
                    failedIds.add(it.ucId);
                    postLog(ui, Msg.get("log.ucFailed", it.ucId, it.name, measured.error));
                }
                final int doneAfter = ++done;
                final UseCaseMeasurer.Outcome fMeasured = measured;
                final boolean[] wasFragment = new boolean[1];
                UseCase before = modelById.get(it.ucId);
                wasFragment[0] = before != null && before.fragment;
                onEdtAndWait(() -> commitRemeasured(it, fMeasured, doneAfter, shownTotal, ui));
                drawActivities(it.ucId);

                // v8.0 (G-2): i movimenti di uno use case incluso sono inseriti nei chiamanti: se cambia, anche chi lo include va rimisurato
                // (il suo corpo appena misurato e' in cache: non si ricalcola)
                // (in una ripresa il testo e' lo stesso: chi lo include ha gia' i suoi movimenti)
                if (which != Remeasure.MISSING && !measured.failed() && !measurer.includersOf(it.ucId).isEmpty()) {
                    for (String includerId : measurer.includersOf(it.ucId)) {
                        RemeasureItem dep = itemById.get(includerId);
                        if (dep == null || workIds.contains(includerId) || dep.spec.isEmpty()) continue;
                        workIds.add(includerId);
                        measurer.forget(includerId);
                        queue.add(new RemeasureItem(dep.ucId, dep.name, dep.spec, dep.fingerprint, true));
                        grandTotal++;
                        for (UseCaseChunk c : remeasureChunks) if (c.id.equals(includerId)) clock.addWork(weightOf(c, Collections.<String>emptySet()));
                        postLog(ui, Msg.get("log.remeasureCaller", includerId, it.ucId));
                    }
                }

                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    aborted = true;
                    abortReason = Msg.get("run.consecutive", MAX_CONSECUTIVE_FAILURES, measured.error != null ? measured.error : Msg.get("run.badAnswer"));
                    break;
                }
            }
        } catch (AnalysisCancelled | InterruptedException c) {
            Thread.interrupted();
            aborted = true;
            abortReason = Msg.get("run.byUser");
        } catch (PipelineDriver.StopRun stop) {
            aborted = true;
            abortReason = stop.getMessage();
        }

        final boolean fAborted = aborted;
        final String fReason = abortReason;
        final List<String> fFailed = failedIds;
        SwingUtilities.invokeLater(() -> finishRemeasure(ui, fFailed, fAborted ? fReason : null));
    }

    /**
     * v7.0 - Lo use case com'e' ORA su VP (testo del campo Specification) come chunk per il motore di misura. I metadati che il testo non
     * porta (Entry Condition, generalizzazione, extension point) vengono dal modello; gli include sono quelli scritti nel testo.
     */
    private UseCaseChunk chunkFromSpec(RemeasureItem it, int index, UseCase known) {
        UseCaseChunk template = null;
        for (UseCaseChunk c : lastChunks) if (c.id.equals(it.ucId)) template = c;
        // il testo in VP e' ancora quello del documento: si misura la riga del documento, come nell'analisi
        if (template != null && it.fingerprint.equals(documentFingerprint(template))) return template;
        List<String> lines = new ArrayList<>(Arrays.asList(it.spec.split("\\R")));
        List<String> includes = new ArrayList<>();
        for (UseCaseChunk.StepRow r : UseCaseChunk.parseRows(lines)) {
            String target = UseCaseChunk.includeTargetOf(r.text);
            if (target != null && !target.equals(it.ucId) && !includes.contains(target)) includes.add(target);
        }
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

    /** L'impronta che ha in VP uno use case con il nome e il testo del documento. */
    static String documentFingerprint(UseCaseChunk c) {
        UseCase uc = new UseCase();
        uc.id = c.id;
        uc.name = c.name;
        uc.mainScenario.addAll(c.sentences(true));
        uc.exceptions.addAll(c.sentences(false));
        return UseCaseDescription.fingerprint(uc.name, UseCaseDescription.specificationOf(UseCaseDescription.build(uc), uc.id));
    }

    /** Le relazioni extend che il modello conosce (ricostruite da VP): valgono anche senza i requisiti salvati. */
    static List<UseCaseChunk.ExtendRef> extendsOf(UseCase uc) {
        List<UseCaseChunk.ExtendRef> out = new ArrayList<>();
        if (uc != null) for (CosmicJsonModel.ExtendRelation r : uc.extendsList) out.add(new UseCaseChunk.ExtendRef(r.targetId, r.extensionPoint));
        return out;
    }

    /** EDT: legge VP e prepara gli use case (nome aggiornato, nuovi use case creati nel modello). */
    private void planRemeasure(Remeasure which, String only, List<RemeasureItem> items, CosmicAnalysisListener ui) {
        VisualFeedbackApplier.setLogSink(TechLog::add);
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        if (project == null) throw new IllegalStateException(Msg.get("sync.noProject"));
        VpProjectReader.Snapshot snap = VpProjectReader.read(project);
        if (snap.useCases.isEmpty()) {
            throw new IllegalStateException(Msg.get("sync.noUseCases"));
        }
        CosmicJsonModel model = currentModel;
        if (model == null || !isModelOf(project)) {
            model = new CosmicJsonModel();
            String vpName = project.getName();
            model.projectName = (vpName == null || vpName.trim().isEmpty()) ? Msg.get("sync.project") : vpName.trim();   // v6.4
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
        beginActivities();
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
            boolean needs = !spec.isEmpty() && toRemeasure(which, only, uc, unchanged, findUseCaseReport(lastReport, uc.id));
            if (spec.isEmpty()) {
                ui.onLog(Msg.get("log.noSpecification", uc.id, uc.name));
            }
            items.add(new RemeasureItem(uc.id, uc.name, spec, fingerprint, needs));
        }
    }

    /** Inclusi, astratti e use case fuori ambito non hanno una misura propria: si rileggono solo se e' cambiato il loro testo (P-10.1.89). */
    private static boolean toRemeasure(Remeasure which, String only, UseCase uc, boolean unchanged, UseCaseReport report) {
        switch (which) {
            case ALL: return !uc.outOfScope;
            case ONE: return uc.id.equals(only);
            case MISSING: return uc.isMeasurable() && (report == null || report.totalCfp == 0 && !report.composite);
            default: return !uc.outOfScope && (!unchanged || uc.isMeasurable() && (!hasAnySubProcess(uc) || hasUnmeasuredSentence(uc)));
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
        List<FunctionalProcess> before = new ArrayList<>(uc.functionalProcesses);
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
                if (measured.error == null) ui.onLog(Msg.get("log.keptMeasure", uc.id));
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
                boolean fromDocument = lastChunks.contains(measured.chunk);    // il testo e' quello del documento: resta
                if (!fromDocument) {
                    uc.mainScenario.clear();
                    uc.exceptions.clear();
                }
                for (FunctionalProcess fp : fromDocument ? Collections.<FunctionalProcess>emptyList() : uc.functionalProcesses) {     // v6.4: tutti gli FP, non solo il primo
                    // v7.0: le frasi sostituite da un frammento o ereditate da un padre non sono testo di QUESTO use case
                    String last = null;                                        // una frase con piu' movimenti e' una frase sola del testo
                    for (SubProcess sp : fp.subProcesses) {
                        if (sp.inlinedFrom == null && !java.util.Objects.equals(last, sp.description)) uc.mainScenario.add(sp.description);
                        last = sp.description;
                    }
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
            activities.replace(before, uc.functionalProcesses);

            CosmicCalculator calculator = new CosmicCalculator();
            lastReport = calculator.compute(model);
            calculator.applyViolationFlags(model, lastReport);
            UseCaseReport ucReport = findUseCaseReport(lastReport, uc.id);
            try {
                VisualFeedbackApplier.applyToUseCase(uc, ucReport);     // <<CFP:N>> / <<Violation>> + blocco COSMIC nella descrizione
            } catch (Exception drawEx) {
                ui.onLog(Msg.get("log.drawFailed", uc.id, String.valueOf(drawEx.getMessage())));
            }
            markDirty();
            publishCurrentScope();
            ui.onUseCaseProcessed(uc, ucReport, lastReport, done, total);
            ui.onProgress(done, total, "[" + uc.id + "] " + uc.name + ": " + AssistantPrompt.measure(ucReport));
        } finally {
            suppressSync.decrementAndGet();
        }
    }

    /** EDT: riallinea relazioni/attori/use case cancellati con lo stato ATTUALE di VP (l'utente puo' aver lavorato durante la misura). */
    private void finishRemeasure(CosmicAnalysisListener ui, List<String> failedIds, String interrupted) {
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
            for (String n : notes) ui.onLog(n);
            activities.end();
            drawOverviews();
            RunEnd end = measuredEnd(interrupted);
            recordRun(model, interrupted);
            logSummary(ui, model, end, interrupted, failedIds, Collections.<String>emptyList());
            markDirty();
            ui.onBusyStateChanged(false);
            persistAfterRun();
            if (model != null && lastReport != null) ui.onAnalysisCompleted(model, lastReport);
            publishCurrentScope();
            state.setRunEnd(end);
        } catch (Exception e) {
            ui.onBusyStateChanged(false);
            ui.onAnalysisFailed(e);
        }
    }

    // ======================================================================
    // Chiamate all'LLM (LM Studio, API OpenAI-compatibile)
    // ======================================================================

    private static final class LlmHttpException extends IOException {
        private static final long serialVersionUID = 1L;
        final int status;
        final String body;
        final String retryAfter;
        LlmHttpException(int status, String body, String retryAfter) {
            super("HTTP " + status + (body == null || body.isEmpty() ? "" : ": " + abbreviate(body, 300)));
            this.status = status;
            this.body = body;
            this.retryAfter = retryAfter;
        }
    }

    /** Un errore che si ripeterebbe uguale (URL malformato, risposta tagliata): non si ritenta. */
    private static final class LlmFinalException extends IOException {
        private static final long serialVersionUID = 1L;
        LlmFinalException(String message, Throwable cause) { super(message, cause); }
    }

    /** Maiuscola all'inizio e punto alla fine: i motivi si leggono anche dentro altre frasi. */
    private static String sentence(String s) {
        String t = s == null ? "" : s.trim();
        if (t.isEmpty()) return t;
        return Character.toUpperCase(t.charAt(0)) + t.substring(1) + (t.matches("(?s).*[.!?]") ? "" : ".");
    }

    private static String retryMessage(int status, Exception e, long waitMs) {
        if (e instanceof java.net.http.HttpTimeoutException) return Msg.get("llm.slow", waitMs / 1000);
        return status == 429 ? Msg.get("llm.busy", waitMs / 1000) : Msg.get("llm.retry", describe(e), waitMs / 1000);
    }

    /** Il server non accetta un parametro: si continua senza, e lo si dice una volta. */
    private void fieldRefused(ServerDialect.Field field) {
        llmLog(Msg.get("llm.refused", field.json));
    }

    private static String abbreviate(String s, int max) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }

    /** Un errore I/O che arriva in meno di questo tempo su una connessione riusata e' quasi certamente un socket Keep-Alive morto. */
    private static final long STALE_CONNECTION_MAX_MS = 3_000L;

    /**
     * Una chiamata della misura, ripetuta se l'errore puo' passare da solo ({@link RetryPolicy}). LM Studio chiude le connessioni inattive
     * dopo pochi secondi: un errore veloce su una connessione riusata si ritenta subito, una volta, senza attesa e senza consumare un
     * tentativo.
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
        boolean freeRetryUsed = false;
        for (int attempt = 1; ; attempt++) {
            checkCancelled();
            final long started = System.currentTimeMillis();
            IOException failure;
            int status = 0;
            String retryAfter = null;
            try {
                List<String[]> messages = new ArrayList<>();
                messages.add(new String[]{"system", CosmicPrompts.withFormatRule(systemPrompt)});   // v7.4: regola di formato in testa
                messages.add(new String[]{"user", userText});
                int wait = attempt == 1 ? RetryPolicy.firstWaitSec(answersSeen, slowestAnswerMs, cfg().timeoutSec) : cfg().timeoutSec;
                String answer = callLlmMessages(messages, MeasureConfig.current(), jsonSchema, wait);
                answersSeen++;
                slowestAnswerMs = Math.max(slowestAnswerMs, System.currentTimeMillis() - started);
                return extractAssistantContent(answer, true);
            } catch (LlmFinalException e) {
                throw e;
            } catch (LlmHttpException e) {
                healthGate();
                if (!RetryPolicy.temporary(e.status, e.body)) {
                    recheckAfterRefusal();
                    throw serverFailed(new IOException(e.getMessage() + RetryPolicy.hint(e.status, e.body), e));
                }
                failure = e;
                status = e.status;
                retryAfter = e.retryAfter;
            } catch (IOException e) {
                healthGate();
                failure = e;   // connessione rifiutata, timeout, risposta vuota, socket Keep-Alive chiuso dal server...
                if (!freeRetryUsed && isStaleConnection(e) && System.currentTimeMillis() - started < STALE_CONNECTION_MAX_MS) {
                    freeRetryUsed = true;
                    attempt--;
                    TechLog.add("Connessione chiusa dal server (" + describe(e) + "): ritento subito.");
                    continue;
                }
            }
            if (attempt >= RetryPolicy.attempts(status)) {
                if (failure instanceof java.net.http.HttpTimeoutException) {
                    throw serverFailed(new IOException(Msg.get("llm.timeout", cfg().timeoutSec), failure));
                }
                throw failure instanceof EmptyReply ? failure : serverFailed(failure);
            }
            long wait = RetryPolicy.waitAfter(status, retryAfter, attempt);
            llmLog(retryMessage(status, failure, wait));
            Thread.sleep(wait);
            healthGate();
        }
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
        if (e == null) return "?";
        String m = e.getMessage();
        return e.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + abbreviate(m, 160));
    }

    /** Scrive nel log della UI (EDT) o, se non c'e' una UI, sulla console con un prefisso chiaro. Chiamabile da qualunque thread. */
    private void llmLog(String message) {
        postLog(state, message);
    }

    /**
     * v10.1 (fase 3) - Osservatore delle richieste e risposte grezze della misura (solo per l'harness, che le registra su disco: usage,
     * ragionamento). Null nel plugin.
     */
    public static volatile java.util.function.BiConsumer<String, String> exchangeObserver;

    /** @param measure parametri della misura ({@link MeasureConfig}); null = la chat, con i valori predefiniti del server */
    private String callLlmMessages(List<String[]> messages, MeasureConfig measure, String jsonSchema, int waitSec)
            throws IOException, InterruptedException {
        // Durante un'analisi vale la fotografia presa all'avvio; fuori (chat) le impostazioni salvate adesso.
        CosmicSettings.Snapshot cfg = cfg();
        ServerDialect dialect = ServerDialect.of(cfg.endpointUrl, cfg.modelName);
        while (true) {
            String requestBody = buildChatCompletionRequestJson(cfg.modelName, messages, measure, jsonSchema, dialect);
            long sent = System.currentTimeMillis();
            HttpResponse<String> response = null;
            clock.requestSent();
            try {
                response = client(cfg).send(request(cfg, requestBody, waitSec), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } finally {
                clock.requestEnded(response != null);
            }
            String body = response.body() == null ? "" : response.body();
            TechLog.add("LLM, HTTP " + response.statusCode() + " in " + (System.currentTimeMillis() - sent) + " ms, " + body.length() + " caratteri"
                    + (response.statusCode() / 100 == 2 ? "" : ": " + body.substring(0, Math.min(1000, body.length()))));
            java.util.function.BiConsumer<String, String> obs = exchangeObserver;
            if (obs != null) obs.accept(requestBody, response.statusCode() + " " + response.body());
            if (measure != null) calls().add(response.body());            // il costo della misura, non dell'Assistente
            if (response.statusCode() / 100 == 2) return response.body();
            if (dialect.learn(response.statusCode(), response.body(), requestBody, this::fieldRefused)) continue;
            throw new LlmHttpException(response.statusCode(), response.body(), response.headers().firstValue("Retry-After").orElse(null));
        }
    }

    private static HttpRequest request(CosmicSettings.Snapshot cfg, String requestBody, int waitSec) throws LlmFinalException {
        HttpRequest.Builder builder;
        try {
            builder = HttpRequest.newBuilder().uri(URI.create(cfg.endpointUrl));
        } catch (IllegalArgumentException e) {
            throw new LlmFinalException(Msg.get("set.error.endpoint.bad", cfg.endpointUrl), e);
        }
        builder.timeout(Duration.ofSeconds(waitSec))
               .header("Content-Type", "application/json")
               .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8));
        if (cfg.hasApiKey()) {
            builder.header("Authorization", "Bearer " + cfg.apiKey.trim());     // mai scritta nei log
        }
        return builder.build();
    }

    private String buildChatCompletionRequestJson(String model, List<String[]> messages, MeasureConfig measure, String jsonSchema,
                                                  ServerDialect dialect) {
        StringBuilder sb = new StringBuilder();
        if (measure == null) {
            sb.append("{\"model\":\"").append(escapeJson(model)).append("\",\"stream\":false,\"messages\":[");
        } else {
            // v10.1 (fase 3) - parametri della misura (MeasureConfig); i campi non impostati non si inviano
            sb.append("{\"model\":\"").append(escapeJson(model)).append('"');
            if (dialect.accepts(ServerDialect.Field.TEMPERATURE)) sb.append(",\"temperature\":").append(measure.temperature);
            if (measure.topP != null) sb.append(",\"top_p\":").append(measure.topP);
            if (measure.reasoningEffort != null && dialect.accepts(ServerDialect.Field.REASONING)) sb.append(",\"reasoning_effort\":\"").append(escapeJson(measure.reasoningEffort)).append('"');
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
    private String extractAssistantContent(String responseBody, boolean measure) throws IOException {
        Object parsed;
        try {
            parsed = MiniJsonParser.parse(responseBody);
        } catch (RuntimeException e) {
            throw new IOException(Msg.get("llm.notJson", abbreviate(responseBody, 200)));
        }
        if (!(parsed instanceof Map)) throw new IOException(Msg.get("llm.unexpected", abbreviate(responseBody, 200)));
        Map<String, Object> root = (Map<String, Object>) parsed;
        if (root.get("error") != null) throw new IOException(Msg.get("llm.serverError", abbreviate(String.valueOf(root.get("error")), 300)));
        Object choicesObj = root.get("choices");
        if (!(choicesObj instanceof List) || ((List<Object>) choicesObj).isEmpty()) throw new IOException(Msg.get("llm.noChoices"));
        Object first = ((List<Object>) choicesObj).get(0);
        Object message = (first instanceof Map) ? ((Map<String, Object>) first).get("message") : null;
        Object content = (message instanceof Map) ? ((Map<String, Object>) message).get("content") : null;
        String text = content == null ? "" : String.valueOf(content);
        text = stripReasoningArtifacts(text);
        Object finish = (first instanceof Map) ? ((Map<String, Object>) first).get("finish_reason") : null;
        // P-10.1.28: una risposta tagliata si legge a meta' e la misura perderebbe movimenti in silenzio; a temperatura 0 si ripeterebbe uguale
        if (measure && "length".equals(finish)) throw new LlmFinalException(Msg.get("llm.truncated"), null);
        if (text.trim().isEmpty()) {
            // v6.1 - diagnostica: il server ha lavorato ma 'content' e' vuoto (tipico dei modelli che ragionano: tutto l'output
            // e' finito in reasoning_content). Si riportano i token generati e quanto ragionamento c'e', senza usarlo come risposta.
            Object reasoning = (message instanceof Map) ? ((Map<String, Object>) message).get("reasoning_content") : null;
            Object usage = root.get("usage");
            Object completion = (usage instanceof Map) ? ((Map<String, Object>) usage).get("completion_tokens") : null;
            StringBuilder diag = new StringBuilder();
            if (completion != null) diag.append(", token generati=").append(completion);
            if (reasoning != null) diag.append(", ragionamento=").append(String.valueOf(reasoning).length()).append(" caratteri");
            throw new EmptyReply(Msg.get("length".equals(finish) ? "llm.empty.context" : "llm.empty", finish + diag.toString()));
        }
        return text;
    }

    /** L'LLM ha risposto, ma senza testo. */
    private static final class EmptyReply extends IOException {
        private static final long serialVersionUID = 1L;
        EmptyReply(String message) { super(message); }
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
    // Impostazioni, stato del server e prova di connessione
    // ======================================================================

    /** Dopo "Salva" nel pannello: cio' che vale subito se non c'e' un'analisi in corso. @return true se ce n'e' una */
    public boolean settingsSaved() {
        if (state.isRunning()) return true;
        applyDiagramSettings(CosmicSettings.load());
        applyLanguage();
        return false;
    }

    /** La lingua scelta nelle Impostazioni; durante un'analisi non cambia, altrimenti il suo log sarebbe in due lingue. */
    public void applyLanguage() {
        if (!state.isRunning()) Msg.setLanguage(CosmicSettings.load().get(CosmicSettings.LANGUAGE));
    }

    /** Il server e' pronto? Se no la richiesta non parte, e il messaggio dice che cosa fare (thread di lavoro). */
    private void checkHealth(CosmicAnalysisListener ui) throws IOException, InterruptedException {
        checkHealth((Consumer<String>) m -> postLog(ui, m));
    }

    private void checkHealth(Consumer<String> warnings) throws IOException, InterruptedException {
        CosmicSettings.Snapshot cfg = cfg();
        LlmHealth.Status status = LlmHealth.preflight(new LlmHttp(cfg), cfg.endpointUrl, cfg.modelName, warnings);
        runLoaded = status.model != null && status.model.loaded;
        modelGone = null;
        if (state.isRunning() && status.model != null) run.info.put(RunRecord.QUANTIZATION, status.model.quantization);
    }

    /**
     * Prima di ogni use case e dopo ogni richiesta fallita: se il modello e' stato tolto da LM Studio ci si ferma, perche' la richiesta
     * successiva lo farebbe ricaricare. Chi lo toglie vuole la sua scheda grafica.
     */
    private void healthGate() {
        CosmicSettings.Snapshot cfg = cfg();
        String why;
        try {
            why = LlmHealth.gate(new LlmHttp(cfg), cfg.endpointUrl, cfg.modelName, runLoaded);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AnalysisCancelled();
        }
        if (why == null) return;
        modelGone = why;
        throw new PipelineDriver.StopRun(why);
    }

    /** LM Studio interrompe la richiesta prima di segnare il modello come tolto: dopo un errore senza attesa si ricontrolla (P-10.1.55). */
    private void recheckAfterRefusal() throws InterruptedException {
        if (!runLoaded) return;
        Thread.sleep(REFUSAL_RECHECK_MS);
        healthGate();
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

    /**
     * "Prova connessione" della scheda Impostazioni, con i valori del modulo (anche non salvati). Solo letture. Sull'EDT arrivano i modelli
     * del server e una frase che dice se si puo' misurare, oppure l'errore.
     */
    public void testConnection(CosmicSettings.Snapshot settings, java.util.function.BiConsumer<List<String>, String> answer, Consumer<String> failed) {
        background(() -> LlmHealth.read(new LlmHttp(settings), settings.endpointUrl, settings.modelName),
                s -> answer.accept(s.ids, connectionText(s, settings.modelName)), failed);
    }

    static String connectionText(LlmHealth.Status s, String model) {
        if (!s.lmStudio) {
            return s.ids.isEmpty() ? Msg.get("set.test.noList") : Msg.get(s.ids.contains(model) ? "set.test.ok" : "set.test.missing", model);
        }
        if (s.model == null) return Msg.get("set.test.missing", model);
        if (!s.model.loaded) return Msg.get("set.test.notLoaded", model);
        String text = Msg.get("set.test.loaded", model, s.model.loadedContext);
        return s.model.loadedContext >= LlmHealth.RECOMMENDED_CONTEXT ? text
                : text + " " + Msg.get("health.context", s.model.loadedContext, LlmHealth.RECOMMENDED_CONTEXT);
    }

    // ---- "Prova il modello" (ModelTrial): lo stesso client e le stesse regole dell'analisi, senza toccare il progetto

    /** Una prova in corso, con i valori del modulo e il suo conto delle richieste. */
    private static final class Trial {
        final CosmicSettings.Snapshot settings;
        final CallLog calls = new CallLog();
        final long end = System.currentTimeMillis() + ModelTrial.LIMIT_MS;
        volatile Thread thread;
        volatile boolean stopped;
        /** L'ultima richiesta rinunciata per colpa del server o della rete: il modello non c'entra, e non si giudica. */
        volatile IOException failure;

        Trial(CosmicSettings.Snapshot settings) {
            this.settings = settings;
        }
    }

    /** null = nessuna prova in corso. */
    private volatile Trial trial;

    private CallLog calls() {
        Trial t = trial;
        return t == null ? callLog : t.calls;
    }

    private IOException serverFailed(IOException e) {
        Trial t = trial;
        if (t != null) t.failure = e;
        return e;
    }

    /**
     * Prova il modello con i valori del modulo (anche non salvati), da chiamare sull'EDT; anche le risposte arrivano sull'EDT.
     *
     * @param document il documento scelto, per dire quanto durerebbe; null se non c'e'
     * @param stage    a che punto e'
     * @param answer   l'esito, e se il modello e' adatto
     * @param failed   perche' la prova non si e' potuta fare; null se l'ha interrotta l'utente
     */
    public void tryModel(CosmicSettings.Snapshot settings, File document, Consumer<String> stage, java.util.function.BiConsumer<String, ModelTrial.Verdict> answer,
                         Consumer<String> failed) {
        if (trial != null) return;
        if (state.isRunning() || state.isChatBusy()) {
            failed.accept(Msg.get("trial.busy"));
            return;
        }
        final Trial t = new Trial(settings);
        trial = t;
        final MeasureConfig before = MeasureConfig.current();
        final StringBuilder warnings = new StringBuilder();
        background(() -> {
            t.thread = Thread.currentThread();
            TechLog.add("======== Prova del modello " + settings.modelName + ", server " + settings.endpointUrl);
            try {
                answersSeen = 0;
                slowestAnswerMs = 0;
                runReading = new ReadingMemory();
                checkHealth(m -> warnings.append(' ').append(m));
                ModelTrial.Result r = ModelTrial.run(trialEngine(t), s -> SwingUtilities.invokeLater(() -> stage.accept(s)), System::currentTimeMillis);
                long chars = document == null ? 0 : com.cosmic.vpplugin.document.RunningLines.of(DocumentParserFactory.extractText(document)).text.length();
                String text = ModelTrial.text(r, settings.get(CosmicSettings.MEASURE_MODE), document == null ? null : document.getName(), chars, t.calls.size(),
                        t.calls.promptTokens() + t.calls.completionTokens(),
                        !com.cosmic.vpplugin.llm.ServerDialect.of(settings.endpointUrl, settings.modelName).accepts(com.cosmic.vpplugin.llm.ServerDialect.Field.JSON_SCHEMA));
                TechLog.add("Prova del modello: " + text);
                return new Object[]{text + warnings, r.verdict()};
            } catch (AnalysisCancelled | InterruptedException e) {
                return new Object[0];
            } finally {
                MeasureConfig.set(before);
                trial = null;
            }
        }, r -> {
            if (r.length == 0) failed.accept(null);
            else answer.accept((String) r[0], (ModelTrial.Verdict) r[1]);
        }, failed);
    }

    /** "Interrompi la prova". */
    public void stopTrial() {
        Trial t = trial;
        if (t == null) return;
        t.stopped = true;
        if (t.thread != null) t.thread.interrupt();
    }

    private ModelTrial.Engine trialEngine(Trial t) {
        return new ModelTrial.Engine() {
            @Override
            public StructureResult read(String text) throws Exception {
                StructureResult read = null;
                try {
                    read = readStructure(text, null, null);
                } catch (IOException | RuntimeException e) {
                    TechLog.add("Prova del modello, lettura: " + describe(e));       // una risposta che non si legge: giudica chi confronta
                }
                verify();
                return read;
            }

            @Override
            public Map<String, int[]> measure(StructureResult read, MeasureConfig mode) throws Exception {
                MeasureConfig.set(mode);
                List<UseCaseChunk> chunks = read.chunking.chunks;
                UseCaseMeasurer measurer = newMeasurer(chunks, read.chunking.sectionScenarios, new UseCaseMeasurer.Hooks() {
                    @Override public void onStage(UseCaseChunk c, String s) { }
                    @Override public void onSentence(UseCaseChunk c, int i, int n, String s, String at) { }
                    @Override public void onLog(UseCaseChunk c, String m) { TechLog.add("Prova del modello, " + c.id + ": " + m); }
                    @Override public void checkCancelled() { CosmicAiService.this.checkCancelled(); }
                });
                CosmicJsonModel model = new CosmicJsonModel();
                Set<String> known = new HashSet<>();
                for (UseCaseChunk c : chunks) known.add(c.id);
                for (UseCaseChunk c : chunks) {
                    CosmicJsonModel.FunctionalArea area = model.findOrCreateArea(c.functionalAreaRef, c.functionalAreaName, c.subsystem);
                    area.addUseCase(ModelAssembler.buildUseCase(model, c, measurer.measure(c.id), area, chunks, known, read.chunking.actors));
                    verify();
                }
                Map<String, int[]> out = new LinkedHashMap<>();
                for (CosmicCalculator.UseCaseReport u : new CosmicCalculator().compute(model).allUseCases()) {
                    int[] cfp = new int[4];
                    for (CosmicCalculator.FunctionalProcessReport f : u.functionalProcesses) {
                        cfp[0] += f.entryCount;
                        cfp[1] += f.exitCount;
                        cfp[2] += f.readCount;
                        cfp[3] += f.writeCount;
                    }
                    out.put(u.id, cfp);
                }
                return out;
            }

            /** Interrotta, troppo lunga, o il server non ha risposto: niente giudizio sul modello. */
            private void verify() throws IOException {
                checkCancelled();
                if (modelGone != null) throw new IOException(modelGone);
                if (t.failure != null) throw t.failure;
            }
        };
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
