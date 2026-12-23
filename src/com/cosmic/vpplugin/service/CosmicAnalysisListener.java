package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

/**
 * Canale Service -> UI. CONTRATTO DI THREADING (v3.0): il Service invoca TUTTI i metodi sul thread grafico
 * (Event Dispatch Thread), quindi le implementazioni possono toccare direttamente i componenti Swing.
 */
public interface CosmicAnalysisListener {

    /** Una riga di log gia' con l'ora. */
    void onLog(String message);

    /** v10.1.4 - Il pannello si aggancia: il log dell'ultima analisi, da mostrare al posto di quello che c'e'. */
    default void onLogReplay(java.util.List<String> lines) {}

    /** v10.1.4 - Un messaggio della chat o della validazione. */
    default void onChat(ChatStore.Entry entry) {}

    /** v10.1.4 - La conversazione salvata, da mostrare al posto di quella che c'e'. */
    default void onChatReplay(java.util.List<ChatStore.Entry> entries) {}

    /** v10.1.4 - true finche' una risposta dell'Assistente o della validazione e' in attesa. */
    default void onChatBusy(boolean busy) {}

    /** La validazione chiede il documento: al modello non sono associati i requisiti. */
    default void onRequirementsMissing(String reason) {}

    /**
     * v4.0 - Chiamato PRIMA di {@link #onBusyStateChanged(boolean) onBusyStateChanged(true)} quando parte una
     * misura. {@code incremental == true} per "Rimisura da VP": l'albero esistente va conservato e aggiornato use
     * case per use case; {@code false} per una nuova analisi del documento (albero da azzerare).
     */
    default void onRunStarted(boolean incremental) {}

    void onBusyStateChanged(boolean busy);

    /**
     * Avanzamento dell'analisi.
     *
     * @param current         numero di use case GIA' completati
     * @param total           numero totale di use case individuati
     * @param stepDescription testo descrittivo (use case corrente, step 1/2 o 2/2, tempo stimato)
     */
    default void onProgress(int current, int total, String stepDescription) {}

    /**
     * v3.0 - Rendering incrementale: chiamato subito dopo che UN use case e' stato misurato dall'LLM, aggiunto al
     * modello, disegnato sul diagramma di Visual Paradigm e conteggiato nel report di progetto.
     */
    default void onUseCaseProcessed(UseCase useCase, UseCaseReport useCaseReport, CosmicReport projectReport,
                                    int processed, int total) {}

    /**
     * v3.0 - Il modello e' cambiato dopo l'analisi (rename/aggiunta/rimozione fatta dall'utente su VP) e i CFP sono
     * stati ricalcolati. Di default logga il motivo e ripubblica il modello come se l'analisi fosse completata.
     */
    default void onModelSynchronized(CosmicJsonModel model, CosmicReport report, String reason) {
        onLog(reason);
        onAnalysisCompleted(model, report);
    }

    /**
     * v4.0 - Il progetto attivo e' cambiato e quello nuovo non contiene un modello COSMIC salvato: l'albero e le
     * tabelle vanno svuotati (mai mostrare dati di un altro progetto).
     */
    default void onModelCleared() {}

    void onAnalysisCompleted(CosmicJsonModel model, CosmicReport report);

    void onAnalysisFailed(Throwable error);

    /** Ogni secondo durante un'analisi: tempo passato, tempo che manca, attesa di una risposta. */
    default void onTime(RunClock.Reading time) { }

    /** L'analisi e' ferma finche' il pannello non si riapre (scelta dell'ambito); false = non lo e' piu'. */
    default void onPanelNeeded(boolean needed) { }

    /** Come e' finita l'analisi: dopo l'ultima notifica di fine, e di nuovo se un errore arriva dopo. */
    default void onRunEnded(AnalysisState.Outcome outcome) { }

    /** Il riepilogo dell'ultima analisi, dopo tutte le altre notifiche di fine; null = non vale piu' (il progetto e' cambiato). */
    default void onRunSummary(RunEnd end) { }

    default void onScopeChanged(String diagramName, CosmicReport scopedReport, CosmicReport projectTotalReport) {}

    /**
     * v10.0 - Avanzamento della lettura della struttura con l'LLM, ogni secondo: passo in corso, chiamate fatte e totale ({@code total} 0 =
     * durata non nota, per esempio il passo 1, una sola chiamata lunga), secondi dall'inizio del passo e dall'inizio della lettura.
     */
    default void onStructureProgress(String stage, int done, int total, long stageSeconds, long totalSeconds) {
        onProgress(done, total, stage + " (" + stageSeconds + " s)");
    }

    /**
     * Ambito di misura (SPECIFICA C8): letto l'elenco, chi misura vede gli use case del documento (con i titoli che li contengono), sceglie
     * quali misurare e indica la versione del software; {@code proposed} porta i valori di partenza. null = annulla l'analisi.
     * Default (nessuna UI): i valori proposti.
     */
    default MeasurementScope chooseMeasurementScope(java.util.List<com.cosmic.vpplugin.document.LlmStructureReader.ListedUseCase> useCases,
                                                    MeasurementScope proposed) {
        return proposed;
    }
}
