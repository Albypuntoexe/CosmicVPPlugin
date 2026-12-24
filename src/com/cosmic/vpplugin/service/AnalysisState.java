package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.document.LlmStructureReader;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.settings.CosmicSettings;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Lo stato dell'analisi, il log e la chat vivono qui, nel servizio, e non nel pannello.
 * La pipeline parla solo con questa classe; il pannello si aggancia ({@link #attach}) e si stacca ({@link #detach}) quando vuole: un
 * pannello agganciato riceve subito lo stato vero, uno chiuso non riceve piu' niente, e l'analisi non dipende da lui.
 *
 * Java puro (nessuna chiamata a VP ne' a Swing): si prova fuori da Visual Paradigm ({@code LifecycleTests}). Il thread grafico e' del
 * chiamante: il Service invoca questi metodi sull'EDT.
 */
public final class AnalysisState implements CosmicAnalysisListener {

    /** Come e' finita (o sta andando) l'ultima analisi. */
    public enum Outcome { NONE, RUNNING, COMPLETED, INTERRUPTED, FAILED }

    private final LogStore logs;
    private final ChatStore chat;
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss");

    private CosmicAnalysisListener panel;
    /** Chi mostra solo l'andamento (il pallino): non conta come pannello e non riceve log ne' chat. */
    private CosmicAnalysisListener watcher;
    private boolean panelNeeded;
    private boolean running;
    private boolean cancelRequested;
    private boolean incremental;
    private boolean ran;
    private String failure;
    /** Come e' finita l'ultima analisi, per il riepilogo; null mentre ne gira una o prima della prima. */
    private RunEnd runEnd;
    /** true dopo un cambio di progetto a run in corso: le sue righe si vedono ma non entrano nel log del nuovo progetto. */
    private boolean orphan;
    private int chatPending;
    /** Le impostazioni fotografate quando e' partita l'analisi. */
    private CosmicSettings.Snapshot runSettings;

    // ultimo avanzamento, da ridare a un pannello che si riapre
    private int done, total;
    private String stepText;
    private String structStage;
    private int structDone, structTotal;
    private long structSeconds, structTotalSeconds;

    public AnalysisState(LogStore logs, ChatStore chat) {
        this.logs = logs;
        this.chat = chat;
    }

    public LogStore logs() { return logs; }
    public ChatStore chat() { return chat; }
    public synchronized boolean isRunning() { return running; }
    /** La fotografia delle impostazioni dell'analisi in corso; null se non c'e' un'analisi (si leggono quelle salvate). */
    public synchronized CosmicSettings.Snapshot runSettings() { return running ? runSettings : null; }
    public synchronized void setRunSettings(CosmicSettings.Snapshot settings) { runSettings = settings; }
    public synchronized boolean isCancelRequested() { return cancelRequested; }
    synchronized String failure() { return failure; }

    /** Dopo ogni altra notifica di fine: il pannello ne fa il riepilogo, anche se si apre piu' tardi. */
    public synchronized void setRunEnd(RunEnd end) {
        if (running) return;
        runEnd = end;
        if (panel != null) panel.onRunSummary(end);
    }
    public synchronized CosmicAnalysisListener panel() { return panel; }

    /** Il pallino, o null; riceve subito lo stato vero. */
    public synchronized void setWatcher(CosmicAnalysisListener w) {
        watcher = w;
        if (w == null) return;
        if (running) {
            w.onBusyStateChanged(true);
            if (stepText != null) w.onProgress(done, total, stepText);
            else if (structStage != null) w.onStructureProgress(structStage, structDone, structTotal, structSeconds, structTotalSeconds);
            w.onPanelNeeded(panelNeeded);
        } else {
            w.onRunEnded(outcome());
        }
    }

    public synchronized Outcome outcome() {
        if (running) return Outcome.RUNNING;
        if (!ran) return Outcome.NONE;
        if (cancelRequested) return Outcome.INTERRUPTED;
        return failure != null ? Outcome.FAILED : Outcome.COMPLETED;
    }

    // ------------------------------------------------------------------ ciclo di vita dell'analisi

    /** Inizia un'analisi. @return false (con una riga di log) se ce n'e' gia' una in corso. */
    public synchronized boolean tryBegin(boolean incrementalRun, String title) {
        if (running) {
            onLog(Msg.get("log.state.busy"));
            return false;
        }
        running = true;
        runSettings = null;
        ran = true;
        cancelRequested = false;
        orphan = false;
        incremental = incrementalRun;
        failure = null;
        runEnd = null;
        done = 0;
        total = 0;
        stepText = null;
        structStage = null;
        logs.start();
        if (panel != null) panel.onLogReplay(logs.current());
        onLog(title);
        if (panel != null) {
            panel.onRunStarted(incrementalRun);
            panel.onBusyStateChanged(true);
        }
        if (watcher != null) watcher.onBusyStateChanged(true);
        return true;
    }

    /** @return true solo per la prima richiesta di un'analisi in corso: un secondo clic non fa niente. */
    public synchronized boolean requestCancel() {
        if (!running || cancelRequested) return false;
        cancelRequested = true;
        onLog(Msg.get("log.state.cancel"));
        return true;
    }

    /** L'analisi si ferma perche' lo vuole l'utente, anche senza "Interrompi": per esempio chiudendo la scelta dell'ambito (P-10.1.84). */
    public synchronized void stoppedByUser() { if (running) cancelRequested = true; }

    /** Il progetto e' cambiato: log e chat in memoria sono del progetto nuovo, le righe della run ancora in corso no. */
    public synchronized void resetProjectData() {
        logs.clear();
        chat.clear();
        orphan = running;
        chatPending = 0;
        runEnd = null;
        if (panel != null) {
            panel.onRunSummary(null);
            panel.onLogReplay(logs.current());
            panel.onChatReplay(chat.entries());
            panel.onChatBusy(false);
        }
    }

    // ------------------------------------------------------------------ pannello

    public synchronized void attach(CosmicAnalysisListener p) {
        panel = p;
        p.onLogReplay(logs.current());
        p.onChatReplay(chat.entries());
        p.onChatBusy(chatPending > 0);
        if (running) {
            p.onRunStarted(incremental);
            p.onBusyStateChanged(true);
            if (stepText != null) p.onProgress(done, total, stepText);
            else if (structStage != null) p.onStructureProgress(structStage, structDone, structTotal, structSeconds, structTotalSeconds);
        } else if (runEnd != null) {
            p.onRunSummary(runEnd);
        }
        notifyAll();
    }

    public synchronized void detach(CosmicAnalysisListener p) {
        if (panel != p) return;
        panel = null;
        if (running) {
            onLog(Msg.get("log.state.panelClosed"));
        }
    }

    /** Attende un pannello (il dialogo dell'ambito non compare dal nulla). null se {@code stop} diventa vero prima. */
    public synchronized CosmicAnalysisListener awaitPanel(BooleanSupplier stop) throws InterruptedException {
        boolean said = false;
        while (panel == null) {
            if (stop.getAsBoolean() || cancelRequested) return null;
            if (!said) {
                onLog(Msg.get("log.state.scopeWaits"));
                said = true;
                needPanel(true);
            }
            wait(200);
        }
        needPanel(false);
        return panel;
    }

    private void needPanel(boolean needed) {
        if (panelNeeded == needed) return;
        panelNeeded = needed;
        final CosmicAnalysisListener w = watcher;      // il chiamante e' il thread di lavoro
        if (w != null) javax.swing.SwingUtilities.invokeLater(() -> w.onPanelNeeded(needed));
    }

    // ------------------------------------------------------------------ chat

    /** "Nuova chat": la conversazione si cancella; il risultato della validazione resta. */
    public synchronized void clearChat() {
        chat.clearConversation();
        if (panel != null) panel.onChatReplay(chat.entries());
    }

    public synchronized void addChat(String who, String text) {
        ChatStore.Entry e = chat.add(time.format(new Date()), who, text);
        if (panel != null) panel.onChat(e);
    }

    /** L'Assistente sta aspettando una risposta (o sta rileggendo il documento). */
    public synchronized boolean isChatBusy() { return chatPending > 0; }

    /** Richieste della chat o della validazione in attesa di risposta. */
    public synchronized void chatStarted() {
        chatPending++;
        if (panel != null) panel.onChatBusy(true);
    }

    public synchronized void chatFinished() {
        if (chatPending > 0) chatPending--;
        if (panel != null) panel.onChatBusy(chatPending > 0);
    }

    // ------------------------------------------------------------------ CosmicAnalysisListener (dalla pipeline)

    @Override
    public synchronized void onLog(String message) {
        String line = "[" + time.format(new Date()) + "] " + message;
        TechLog.add("Pannello: " + message);
        if (!orphan || !running) logs.add(line);
        if (panel != null) panel.onLog(line);
    }

    @Override
    public synchronized void onRunStarted(boolean incrementalRun) {
        incremental = incrementalRun;
        if (panel != null) panel.onRunStarted(incrementalRun);
    }

    @Override
    public synchronized void onBusyStateChanged(boolean busy) {
        if (!busy) {
            running = false;
            orphan = false;
            notifyAll();
        }
        if (panel != null) panel.onBusyStateChanged(busy);
        if (panel != null && !busy) panel.onRunEnded(outcome());
        if (watcher != null) {
            if (busy) watcher.onBusyStateChanged(true);
            else watcher.onRunEnded(outcome());
        }
        if (!busy) panelNeeded = false;
    }

    @Override
    public synchronized void onProgress(int current, int totalCount, String stepDescription) {
        done = current;
        total = totalCount;
        stepText = stepDescription;
        if (panel != null) panel.onProgress(current, totalCount, stepDescription);
        if (watcher != null) watcher.onProgress(current, totalCount, stepDescription);
    }

    @Override
    public synchronized void onTime(RunClock.Reading reading) {
        if (panel != null) panel.onTime(reading);
        if (watcher != null) watcher.onTime(reading);
    }

    @Override
    public synchronized void onStructureProgress(String stage, int stageDone, int stageTotal, long stageSeconds, long totalSeconds) {
        structStage = stage;
        structDone = stageDone;
        structTotal = stageTotal;
        structSeconds = stageSeconds;
        structTotalSeconds = totalSeconds;
        if (panel != null) panel.onStructureProgress(stage, stageDone, stageTotal, stageSeconds, totalSeconds);
        if (watcher != null) watcher.onStructureProgress(stage, stageDone, stageTotal, stageSeconds, totalSeconds);
    }

    @Override
    public synchronized void onUseCaseProcessed(UseCase useCase, UseCaseReport useCaseReport, CosmicReport projectReport,
                                                int processed, int totalCount) {
        if (panel != null) panel.onUseCaseProcessed(useCase, useCaseReport, projectReport, processed, totalCount);
    }

    @Override
    public synchronized void onModelSynchronized(CosmicJsonModel model, CosmicReport report, String reason) {
        onLog(reason);
        if (panel != null) panel.onModelSynchronized(model, report, reason);
    }

    @Override
    public synchronized void onModelCleared() {
        if (panel != null) panel.onModelCleared();
    }

    @Override
    public synchronized void onAnalysisCompleted(CosmicJsonModel model, CosmicReport report) {
        if (panel != null) panel.onAnalysisCompleted(model, report);
        if (watcher != null) watcher.onAnalysisCompleted(model, report);
    }

    @Override
    public synchronized void onAnalysisFailed(Throwable error) {
        failure = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        TechLog.error("Analisi interrotta da un errore", error);
        onLog(Msg.get("log.error", failure));
        if (panel != null) panel.onAnalysisFailed(error);
        if (panel != null && !running) panel.onRunEnded(outcome());
        if (watcher != null && !running) watcher.onRunEnded(outcome());
    }

    @Override
    public synchronized void onScopeChanged(String diagramName, CosmicReport scopedReport, CosmicReport projectTotalReport) {
        if (panel != null) panel.onScopeChanged(diagramName, scopedReport, projectTotalReport);
    }

    /** Senza pannello non si sceglie: null annulla (il Service aspetta prima con {@link #awaitPanel}). */
    @Override
    public MeasurementScope chooseMeasurementScope(List<LlmStructureReader.ListedUseCase> useCases, MeasurementScope proposed) {
        CosmicAnalysisListener p = panel();
        return p == null ? null : p.chooseMeasurementScope(useCases, proposed);
    }
}
