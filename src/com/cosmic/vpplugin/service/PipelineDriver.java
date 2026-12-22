package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.UseCaseChunk;

import java.util.ArrayList;
import java.util.List;

/**
 * v8.2 (P-8.1.5) - Il ciclo di "Analizza", senza Visual Paradigm ne' Swing: l'ordine dei passi e TUTTE le vie d'uscita sono qui, cosi' i test
 * le verificano senza VP. {@link CosmicAiService} fornisce i passi ({@link Steps}): la misura gira sul thread di lavoro, tutto cio' che tocca
 * VP gira sull'EDT, un passo alla volta.
 *
 * <h3>Ordine</h3>
 * <ol>
 *   <li>Gli use case si misurano nell'ordine del documento.</li>
 *   <li>Sessione "lazy" (v6.0): finche' nessuno use case e' misurato, VP non si tocca. Al primo use case misurato: {@link Steps#beginSession}
 *       (modello costruito dal DOCUMENTO, tutti gli use case, e piano di tutti i diagrammi), poi un {@link Steps#drawDiagram} per diagramma
 *       (l'EDT e' libero fra due diagrammi), {@link Steps#completeDrawing}, e infine il commit degli use case misurati fino a quel momento.</li>
 *   <li>Da li' in poi ogni use case misurato e' un commit: nel modello sostituisce il suo scheletro e sulla forma riceve stereotipo e
 *       tagged value. I diagrammi non si ridisegnano.</li>
 * </ol>
 *
 * <h3>Vie d'uscita (il {@link Result} dice quale)</h3>
 * <ul>
 *   <li><b>fine normale</b>: tutti gli use case passati;</li>
 *   <li><b>annullamento dell'utente</b> ({@link Steps#isCancellation}), anche durante il disegno: {@code cancelled};</li>
 *   <li><b>{@code maxConsecutiveFailures} use case consecutivi non misurabili</b>: {@code aborted} con il motivo;</li>
 *   <li><b>errore imprevisto</b> in un passo su VP (disegno, commit): {@code aborted} con {@code error}; il ciclo NON rilancia l'eccezione,
 *       cosi' il servizio chiude comunque la sessione;</li>
 *   <li><b>nessuno use case misurato</b>: {@code sessionStarted == false}, VP mai toccato.</li>
 * </ul>
 * Con la sessione avviata il servizio chiude SEMPRE con la stessa procedura (generatore {@code finish}, persistenza): diagrammi coerenti con
 * il modello, use case misurati con la loro misura, use case non raggiunti ({@link Result#notReached}) nel modello come "non ancora misurati".
 */
public final class PipelineDriver {

    private PipelineDriver() { }

    /** I passi dell'analisi. {@link #measure} gira sul thread di lavoro; gli altri, tranne {@link #log}, toccano VP (EDT). */
    public interface Steps {
        /** Misura UNO use case (LLM). Un'eccezione che non e' un annullamento conta come misura fallita. */
        UseCaseMeasurer.Outcome measure(UseCaseChunk chunk) throws Exception;

        /** Il ruolo strutturale, per l'esito di una misura fallita con eccezione (un frammento resta frammento). */
        UseCaseMeasurer.Role structuralRole(UseCaseChunk chunk);

        /** true se {@code t} e' l'annullamento dell'utente (o l'interruzione del thread che lo accompagna). */
        boolean isCancellation(Throwable t);

        /** Lancia l'annullamento se l'utente l'ha chiesto. */
        void checkCancelled();

        /** EDT: modello costruito dal documento (tutti gli use case) e piano dei diagrammi. */
        void beginSession() throws Exception;

        /** Quanti diagrammi ha pianificato {@link #beginSession}. */
        int diagramCount();

        /** EDT: disegna il diagramma {@code i}. */
        void drawDiagram(int i) throws Exception;

        /** EDT: master view, extension point, etichette. */
        void completeDrawing() throws Exception;

        /** EDT: lo use case misurato (o fallito) nel modello e sulla sua forma. */
        void commit(UseCaseChunk chunk, UseCaseMeasurer.Outcome outcome, int processed, int total) throws Exception;

        /** Una riga di log (qualunque thread). */
        void log(String message);
    }

    /** Come e' finito il ciclo. */
    public static final class Result {
        public boolean sessionStarted;
        public boolean aborted;
        public boolean cancelled;
        public String reason;
        /** Errore imprevisto che ha interrotto la sessione (null se nessuno). */
        public Throwable error;
        /** Use case passati dal commit (misurati o falliti), in ordine di documento. */
        public int processed;
        public int failures;
        public String firstError;
        public final List<String> failedIds = new ArrayList<>();
        /** Use case che l'analisi non ha raggiunto (sessione avviata): restano nel modello "non ancora misurati". */
        public final List<String> notReached = new ArrayList<>();
        /** Passi eseguiti, in ordine (per i test e il log): "begin", "draw:i", "complete", "commit:ID". */
        public final List<String> trace = new ArrayList<>();
    }

    public static Result run(List<UseCaseChunk> chunks, int maxConsecutiveFailures, Steps s) {
        Result r = new Result();
        int total = chunks.size();
        int consecutive = 0;
        List<Object[]> deferred = new ArrayList<>();
        try {
            for (int i = 0; i < total; i++) {
                s.checkCancelled();
                UseCaseChunk chunk = chunks.get(i);
                UseCaseMeasurer.Outcome measured;
                boolean failed = false;
                try {
                    measured = s.measure(chunk);
                    if (measured == null) throw new java.io.IOException("use case non trovato nel motore di misura");
                    if (measured.unusable) {
                        failed = true;
                        if (r.firstError == null) r.firstError = "l'LLM risponde ma non nel formato atteso";
                    } else if (measured.error != null) {
                        failed = true;
                        if (r.firstError == null) r.firstError = measured.error;
                    }
                } catch (Exception e) {
                    if (s.isCancellation(e)) throw new CancelledSignal();
                    measured = new UseCaseMeasurer.Outcome(chunk);
                    UseCaseMeasurer.Role role = s.structuralRole(chunk);
                    if (role != null) measured.role = role;               // v8.2: un frammento fallito resta frammento (stesso piano)
                    measured.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    failed = true;
                    if (r.firstError == null) r.firstError = measured.error;
                    s.log("ERRORE su [" + chunk.id + "] " + chunk.name + ": " + measured.error
                            + (r.sessionStarted ? " (use case registrato senza misura, si prosegue)."
                                                : " (nessuna modifica a VP finche' un use case non viene misurato)."));
                }
                if (failed) {
                    r.failures++;
                    consecutive++;
                    r.failedIds.add(chunk.id);
                } else {
                    consecutive = 0;
                }
                if (!r.sessionStarted) {
                    if (failed) {
                        deferred.add(new Object[]{i, chunk, measured});
                        if (consecutive >= maxConsecutiveFailures) {
                            r.aborted = true;
                            r.reason = consecutiveReason(maxConsecutiveFailures);
                            break;
                        }
                        continue;
                    }
                    r.sessionStarted = true;                 // da qui la sessione si chiude SEMPRE con la stessa procedura
                    s.beginSession();
                    r.trace.add("begin");
                    int n = s.diagramCount();
                    for (int k = 0; k < n; k++) {
                        s.drawDiagram(k);
                        r.trace.add("draw:" + k);
                    }
                    s.completeDrawing();
                    r.trace.add("complete");
                    for (Object[] d : deferred) {
                        UseCaseChunk dc = (UseCaseChunk) d[1];
                        s.commit(dc, (UseCaseMeasurer.Outcome) d[2], (Integer) d[0] + 1, total);
                        r.trace.add("commit:" + dc.id);
                    }
                    deferred.clear();
                }
                s.commit(chunk, measured, i + 1, total);
                r.trace.add("commit:" + chunk.id);
                r.processed = i + 1;
                if (consecutive >= maxConsecutiveFailures) {
                    r.aborted = true;
                    r.reason = consecutiveReason(maxConsecutiveFailures);
                    break;
                }
            }
        } catch (Throwable t) {
            r.aborted = true;
            if (t instanceof StopRun) {
                r.reason = t.getMessage();                 // v10.1.4: arresto voluto dal plugin, il messaggio dice gia' tutto
            } else if (t instanceof CancelledSignal || s.isCancellation(t)) {
                r.cancelled = true;
                r.reason = "interrotta dall'utente";
            } else {
                r.error = t;
                r.reason = "errore imprevisto: " + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            }
        }
        if (!r.sessionStarted) {
            if (r.reason == null) {
                r.reason = "nessuno dei " + total + " use case e' stato misurato" + (r.firstError == null ? "" : " (" + r.firstError + ")");
            }
        } else {
            for (int i = r.processed; i < total; i++) r.notReached.add(chunks.get(i).id);
        }
        return r;
    }

    /** v10.1.4 - Il plugin ferma il ciclo (es. il modello e' stato tolto da LM Studio): il messaggio e' il motivo. */
    public static final class StopRun extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public StopRun(String reason) {
            super(reason, null, false, false);
        }
    }

    /** Annullamento arrivato durante la misura (rilanciato senza eccezioni controllate). */
    private static final class CancelledSignal extends RuntimeException {
        private static final long serialVersionUID = 1L;

        CancelledSignal() {
            super("annullata", null, false, false);
        }
    }

    private static String consecutiveReason(int n) {
        return n + " use case consecutivi non misurabili: l'LLM non risponde o e' mal configurato (LM Studio avviato? modello caricato? "
                + "context length sufficiente?).";
    }
}
