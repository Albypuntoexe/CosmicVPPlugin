package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.generator.ActivityPlanner;
import com.cosmic.vpplugin.generator.ActivityPlanner.Plan;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * I diagrammi di attivita' della misura (SPECIFICA U11): nascono con il processo, si rifanno quando la sua misura cambia, si aprono dalla
 * Struttura COSMIC. Un diagramma si disegna solo se, contando su di esso, tornano gli stessi E, X, R e W della misura. Solo EDT.
 */
public final class ActivityDiagrams {

    /** Quando nascono: con la misura, solo quando li chiede chi misura, mai. */
    public static final String ALL = "all", DEMAND = "demand", NONE = "none";
    /** Quanto tempo di disegno si aggiunge al massimo a una misura; i processi rimasti fuori si disegnano a richiesta. */
    static final long LIMIT_MS = 120_000;
    /** Dopo tanti rifiuti di fila di VP non si insiste con gli altri processi. */
    static final int MAX_REFUSED = 3;

    /** Dove si disegna: Visual Paradigm. */
    interface Canvas {
        /** @param diagramId il diagramma da rifare, o null. @return l'id del diagramma, null se VP non lo ha accettato */
        String draw(Plan plan, UseCase uc, String diagramId);
        boolean exists(String diagramId);
        void remove(String diagramId);
        boolean open(String diagramId);
    }

    private final Canvas canvas;
    private final Function<String, UseCaseChunk> texts;
    private final Consumer<String> log;
    /** Id del diagramma -&gt; che cosa mostra: se non cambia, non si ridisegna. */
    private final Map<String, String> shown = new HashMap<>();
    private boolean automatic;
    private long spentMs;
    private int drawn, refused;

    /**
     * @param texts il testo di uno use case, dall'id; null se non c'e'
     * @param log   i messaggi per chi misura
     */
    ActivityDiagrams(Canvas canvas, Function<String, UseCaseChunk> texts, Consumer<String> log) {
        this.canvas = canvas;
        this.texts = texts;
        this.log = log;
    }

    /** Comincia una misura. */
    void begin(boolean automatic) {
        this.automatic = automatic;
        spentMs = 0;
        drawn = 0;
        refused = 0;
    }

    /** Finisce una misura: quanti diagrammi ha disegnato e in quanto tempo. */
    void end() {
        if (drawn > 0) log.accept(Msg.get("log.activity.drawn", drawn, RunClock.text(spentMs)));
        automatic = false;
        drawn = 0;
    }

    /** I processi di uno use case appena misurato. */
    void measured(CosmicJsonModel model, CosmicReport report, UseCase uc) {
        for (FunctionalProcess fp : uc.functionalProcesses) {
            if (fp.activityDiagramId == null && !automatic) continue;
            long start = System.nanoTime();
            CosmicAiService.Shown result = draw(model, report, uc, fp);
            spentMs += (System.nanoTime() - start) / 1_000_000;
            if (result == CosmicAiService.Shown.DIAGRAM) {
                drawn++;
                refused = 0;
            } else if (result == CosmicAiService.Shown.FAILED && ++refused >= MAX_REFUSED && automatic) {
                automatic = false;
                log.accept(Msg.get("log.activity.refused"));
            }
            if (automatic && spentMs > LIMIT_MS) {
                automatic = false;
                log.accept(Msg.get("log.activity.limit", LIMIT_MS / 60_000));
            }
        }
    }

    /** Dopo una correzione: si rifanno solo i diagrammi che ci sono gia'. */
    void changed(CosmicJsonModel model, CosmicReport report, Collection<UseCase> useCases) {
        for (UseCase uc : useCases) {
            for (FunctionalProcess fp : uc.functionalProcesses) {
                if (fp.activityDiagramId == null) continue;
                if (canvas.exists(fp.activityDiagramId)) draw(model, report, uc, fp);
                else forget(fp);
            }
        }
    }

    /** Apre il diagramma del processo; se non c'e' lo disegna. */
    CosmicAiService.Shown show(CosmicJsonModel model, CosmicReport report, UseCase uc, FunctionalProcess fp) {
        if (fp.activityDiagramId == null || !canvas.exists(fp.activityDiagramId)) {
            forget(fp);
            CosmicAiService.Shown result = draw(model, report, uc, fp);
            if (result != CosmicAiService.Shown.DIAGRAM) return result;
        }
        return canvas.open(fp.activityDiagramId) ? CosmicAiService.Shown.DIAGRAM : CosmicAiService.Shown.FAILED;
    }

    /** I processi nuovi di uno use case prendono i diagrammi dei vecchi; quelli rimasti senza processo si tolgono. */
    void replace(List<FunctionalProcess> before, List<FunctionalProcess> now) {
        for (FunctionalProcess old : before) {
            if (old.activityDiagramId == null || now.contains(old)) continue;
            String id = old.activityDiagramId;
            old.activityDiagramId = null;
            boolean taken = false;
            for (FunctionalProcess fp : now) {
                if (taken || fp.activityDiagramId != null || fp.fpId == null || !fp.fpId.equals(old.fpId)) continue;
                fp.activityDiagramId = id;
                taken = true;
            }
            if (!taken) {
                shown.remove(id);
                canvas.remove(id);
            }
        }
    }

    /** Toglie tutti i diagrammi di una misura che non vale piu'. */
    void removeAll(CosmicJsonModel model) {
        for (UseCase uc : model.allUseCases()) replace(uc.functionalProcesses, Collections.<FunctionalProcess>emptyList());
    }

    private void forget(FunctionalProcess fp) {
        shown.remove(fp.activityDiagramId);
        fp.activityDiagramId = null;
    }

    private CosmicAiService.Shown draw(CosmicJsonModel model, CosmicReport report, UseCase uc, FunctionalProcess fp) {
        int[] measure = measureOf(report, uc, fp);
        if (measure == null) {                                                   // nessun movimento: non e' un processo da disegnare
            if (fp.activityDiagramId != null) canvas.remove(fp.activityDiagramId);
            forget(fp);
            return CosmicAiService.Shown.UNDRAWN;
        }
        Plan plan;
        List<String> wrong;
        try {
            plan = planOf(model, uc, fp, texts);
            wrong = ActivityPlanner.check(plan, measure);
        } catch (RuntimeException e) {
            TechLog.error("Diagramma di attivita' di " + uc.id, e);
            return CosmicAiService.Shown.FAILED;
        }
        if (!wrong.isEmpty()) {
            TechLog.add("Diagramma di attivita' di " + uc.id + " non disegnato: " + String.join("; ", wrong));
            log.accept(Msg.get("log.activity.wrong", uc.id));
            if (fp.activityDiagramId != null) canvas.remove(fp.activityDiagramId);       // mostrerebbe la misura di prima
            forget(fp);
            return CosmicAiService.Shown.UNDRAWN;
        }
        String signature = plan.signature();
        boolean there = fp.activityDiagramId != null && canvas.exists(fp.activityDiagramId);
        if (there && signature.equals(shown.get(fp.activityDiagramId))) return CosmicAiService.Shown.DIAGRAM;
        String id = canvas.draw(plan, uc, there ? fp.activityDiagramId : null);
        forget(fp);
        if (id == null) return CosmicAiService.Shown.FAILED;
        fp.activityDiagramId = id;
        shown.put(id, signature);
        return CosmicAiService.Shown.DIAGRAM;
    }

    /** E, X, R e W contati dalla misura; null se il processo non ne ha. */
    private static int[] measureOf(CosmicReport report, UseCase uc, FunctionalProcess fp) {
        UseCaseReport of = report == null ? null : report.findUseCase(uc.id);
        if (of != null) {
            for (FunctionalProcessReport r : of.functionalProcesses) {
                if (r.fpId == null || !r.fpId.equals(fp.fpId)) continue;
                int[] n = {r.entryCount, r.exitCount, r.readCount, r.writeCount};
                return n[0] + n[1] + n[2] + n[3] == 0 ? null : n;
            }
        }
        return null;
    }

    /** Il piano del diagramma di un processo. */
    public static Plan planOf(CosmicJsonModel model, UseCase uc, FunctionalProcess fp, Function<String, UseCaseChunk> texts) {
        Actor primary = uc.primaryActorId == null ? null : model.findActor(uc.primaryActorId);
        return ActivityPlanner.plan(uc, fp, primary == null ? null : primary.name, new ActivityPlanner.Source() {
            @Override public List<UseCaseChunk.StepRow> rows(String id) {
                UseCaseChunk c = texts.apply(id);
                return c == null ? new ArrayList<>() : c.stepRows();
            }
            @Override public String name(String id) {
                UseCase known = model.findUseCase(id);
                UseCaseChunk c = known == null ? texts.apply(id) : null;
                return known != null ? known.name : c == null ? null : c.name;
            }
        }, g -> Msg.get(g[2].equals(g[3]) ? "activity.included.one" : "activity.included", (Object[]) g));
    }
}
