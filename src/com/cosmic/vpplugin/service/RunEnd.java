package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;

/** Come e' finita un'analisi: il pannello ne fa il riepilogo, con i pulsanti che servono. */
public final class RunEnd {

    /** Dove si rimedia a un errore. */
    public enum Fix { NONE, SETTINGS, DOCUMENT }

    /** Il documento non si legge o non contiene use case: si rimedia scegliendone un altro. */
    static final class DocumentProblem extends java.io.IOException {
        private static final long serialVersionUID = 1L;
        DocumentProblem(String message) { super(message); }
    }

    public final AnalysisState.Outcome outcome;
    /** Che cosa e' successo, se non e' finita bene; altrimenti "". */
    public final String reason;
    public final Fix fix;
    public final int cfp, processes, useCases;
    /** Use case nell'ambito rimasti senza misura. */
    public final int missing;
    public final long millis;
    /** Si era fermata durante la lettura del documento: la parte gia' letta si puo' riprendere. */
    public final boolean reading;

    private RunEnd(AnalysisState.Outcome outcome, String reason, Fix fix, int cfp, int processes, int useCases, int missing, long millis, boolean reading) {
        this.outcome = outcome;
        this.reason = reason == null ? "" : reason;
        this.fix = fix;
        this.cfp = cfp;
        this.processes = processes;
        this.useCases = useCases;
        this.missing = missing;
        this.millis = millis;
        this.reading = reading;
    }

    /** @param open c'e' una lettura a meta' */
    RunEnd withReading(boolean open) { return new RunEnd(outcome, reason, fix, cfp, processes, useCases, missing, millis, open); }

    /** L'analisi non ha misurato niente: resta la misura di prima. */
    static RunEnd failed(Throwable error, String reason) {
        return new RunEnd(AnalysisState.Outcome.FAILED, reason, fixOf(error), 0, 0, 0, 0, 0, false);
    }

    static RunEnd cancelled() {
        return new RunEnd(AnalysisState.Outcome.INTERRUPTED, "", Fix.NONE, 0, 0, 0, 0, 0, false);
    }

    /** @param interrupted il motivo, se non e' arrivata in fondo; null = finita */
    static RunEnd measured(CosmicReport report, String interrupted, boolean byUser, long millis) {
        int processes = 0, missing = 0, all = 0;
        for (UseCaseReport u : report.allUseCases()) {
            all++;
            for (FunctionalProcessReport f : u.functionalProcesses) if (f.totalCfp > 0) processes++;
            if (u.measurable && !u.composite && u.totalCfp == 0) missing++;
        }
        return new RunEnd(interrupted == null ? AnalysisState.Outcome.COMPLETED : AnalysisState.Outcome.INTERRUPTED, byUser ? "" : interrupted,
                interrupted == null || byUser ? Fix.NONE : Fix.SETTINGS, report.totalCfp, processes, all, missing, millis, false);
    }

    /** Un progetto riaperto la cui misura si era interrotta: si puo' riprendere. */
    static RunEnd incomplete(CosmicReport report) {
        RunEnd e = measured(report, "", true, 0);
        return e.missing == 0 || e.cfp == 0 ? null : e;
    }

    private static Fix fixOf(Throwable e) {
        if (e instanceof DocumentProblem) return Fix.DOCUMENT;
        return e == null || e instanceof java.io.IOException || e instanceof PipelineDriver.StopRun ? Fix.SETTINGS : Fix.NONE;
    }

    /** true se l'analisi ha lasciato una misura, anche parziale. */
    public boolean hasMeasure() { return useCases > 0; }
}
