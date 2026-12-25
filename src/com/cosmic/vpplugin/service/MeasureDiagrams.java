package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.generator.MeasureDiagramGenerator.ClassView;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.ClassBox;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.ClassPlan;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.ContextPlan;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * I due diagrammi di tutta la misura (SPECIFICA U12 e U13): il contesto COSMIC e le classi del dominio. Nascono a misura finita, si aggiornano
 * quando la misura cambia, si aprono dal Riepilogo. Se i loro conti non sono quelli della misura non si disegnano. Solo EDT.
 */
public final class MeasureDiagrams {

    public enum Kind { CONTEXT, CLASSES }

    /** Dove si disegna: Visual Paradigm. */
    interface Canvas {
        /** @param numbersOnly sono cambiati solo i CFP sulle frecce. @return l'id del diagramma, null se VP non lo ha accettato */
        String context(ContextPlan plan, String diagramId, boolean numbersOnly);
        /** @param known id della classe in VP -&gt; oggetto, da aggiornare. @param was le righe della misura di ogni classe all'ultimo disegno */
        String classes(ClassPlan plan, String diagramId, Map<String, String> known, Map<String, Set<Object>> was, Map<String, int[]> spots);
        /** Le classi che si vedono adesso sul diagramma. */
        List<ClassView> classViews(String diagramId);
        void removeView(String diagramId, String shapeId);
        boolean exists(String diagramId);
        boolean open(String diagramId);
    }

    private final Canvas canvas;
    private final Consumer<String> log;
    /** Che cosa mostrano adesso: se non cambia, non si ridisegna. */
    private String contextShown, contextShape, classesShown;
    private final Map<String, Set<Object>> rows = new HashMap<>();
    /** Le classi della misura com'erano all'ultimo disegno, per id. */
    private final Map<String, ClassView> seen = new HashMap<>();
    /** Oggetto -&gt; dove stava la sua classe. */
    private final Map<String, int[]> spots = new HashMap<>();
    /** Le classi finite dentro un'altra: se un Ctrl+Z in VP le riporta, tornano anche nella misura. */
    private final Map<String, Rename> gone = new HashMap<>();

    MeasureDiagrams(Canvas canvas, Consumer<String> log) {
        this.canvas = canvas;
        this.log = log;
    }

    /** Un altro progetto, o nessuno: di quello che c'e' nei diagrammi non si sa niente. */
    void forget() {
        contextShown = contextShape = classesShown = null;
        rows.clear();
        seen.clear();
        spots.clear();
        gone.clear();
    }

    /** Il progetto riaperto: i diagrammi salvati descrivono la misura salvata, e restano come li ha disposti chi misura. */
    void opened(CosmicJsonModel model) {
        forget();
        remember(model, MeasureDiagramPlanner.classes(model));
        if (model.contextDiagramId != null) contextShape = MeasureDiagramPlanner.context(model).shape();
    }

    /** Chi misura ha toccato una classe in VP: al prossimo giro il diagramma si riallinea anche se la misura e' la stessa. */
    void touched() { classesShown = null; }

    /** Una misura nuova dello stesso progetto aggiorna i diagrammi che ci sono: chi misura puo' averli completati. */
    void takeOver(CosmicJsonModel previous, CosmicJsonModel now) {
        now.contextDiagramId = previous.contextDiagramId;
        now.classDiagramId = previous.classDiagramId;
        now.objectClasses.putAll(previous.objectClasses);
    }

    private void remember(CosmicJsonModel model, ClassPlan plan) {
        rows.clear();
        for (Map.Entry<String, String> e : model.objectClasses.entrySet()) {
            ClassBox b = plan.find(e.getValue());
            if (b == null) continue;
            Set<Object> same = Collections.newSetFromMap(new IdentityHashMap<>());
            same.addAll(b.rows);
            rows.put(e.getKey(), same);
        }
        seen.clear();
        if (model.classDiagramId == null) return;
        for (ClassView v : canvas.classViews(model.classDiagramId)) {
            String key = model.objectClasses.get(v.classId);
            if (key == null || seen.containsKey(v.classId)) continue;
            seen.put(v.classId, v);
            spots.put(key, new int[]{v.x, v.y});
        }
    }

    /** A misura finita, o dopo una correzione: quelli chiesti nascono, quelli che ci sono si aggiornano. */
    void update(CosmicJsonModel model, CosmicReport report, Set<Kind> wanted) {
        for (Kind k : Kind.values()) {
            String id = idOf(model, k);
            if (id != null && !canvas.exists(id)) {                              // tolto da chi misura: torna solo se lo chiede
                set(model, k, null);
                if (!wanted.contains(k)) continue;
                id = null;
            }
            if (id != null || wanted.contains(k)) draw(model, report, k);
        }
    }

    /** Apre il diagramma; se non c'e' lo disegna. */
    CosmicAiService.Shown show(CosmicJsonModel model, CosmicReport report, Kind k) {
        update(model, report, Collections.singleton(k));
        String id = idOf(model, k);
        if (id == null) return total(report) == 0 ? CosmicAiService.Shown.UNDRAWN : CosmicAiService.Shown.FAILED;
        return canvas.open(id) ? CosmicAiService.Shown.DIAGRAM : CosmicAiService.Shown.FAILED;
    }

    private static String idOf(CosmicJsonModel m, Kind k) { return k == Kind.CONTEXT ? m.contextDiagramId : m.classDiagramId; }

    private void set(CosmicJsonModel m, Kind k, String id) {
        if (k == Kind.CONTEXT) {
            m.contextDiagramId = id;
            if (id == null) contextShown = contextShape = null;
        } else {
            m.classDiagramId = id;
            if (id != null) return;
            classesShown = null;
            m.objectClasses.clear();
            rows.clear();
            seen.clear();
            spots.clear();
            gone.clear();
        }
    }

    private void draw(CosmicJsonModel model, CosmicReport report, Kind k) {
        if (total(report) == 0) return;
        try {
            if (k == Kind.CONTEXT) context(model, report);
            else classes(model, report);
        } catch (RuntimeException e) {
            TechLog.error("Diagramma " + k, e);
        }
    }

    private void context(CosmicJsonModel model, CosmicReport report) {
        ContextPlan plan = MeasureDiagramPlanner.context(model);
        if (!right(MeasureDiagramPlanner.check(plan, measured(report)), "context.title")) return;
        String id = model.contextDiagramId;
        if (id != null && plan.signature().equals(contextShown)) return;
        id = canvas.context(plan, id, id != null && plan.shape().equals(contextShape));
        set(model, Kind.CONTEXT, id);
        if (id == null) return;
        contextShown = plan.signature();
        contextShape = plan.shape();
    }

    private void classes(CosmicJsonModel model, CosmicReport report) {
        ClassPlan plan = MeasureDiagramPlanner.classes(model);
        if (!right(MeasureDiagramPlanner.check(plan, measured(report)), "classes.title")) return;
        String id = model.classDiagramId;
        if (id == null || !plan.signature().equals(classesShown)) {
            id = canvas.classes(plan, id, model.objectClasses, rows, spots);
            set(model, Kind.CLASSES, id);
            if (id == null) return;
            classesShown = plan.signature();
        }
        remember(model, plan);
    }

    private boolean right(List<String> wrong, String title) {
        if (wrong.isEmpty()) return true;
        TechLog.add("Diagramma '" + Msg.get(title, "") + "' non disegnato: " + String.join("; ", wrong));
        log.accept(Msg.get("log.overview.wrong", Msg.get(title, "").trim()));
        return false;
    }

    /** Che cosa correggere quando chi misura rinomina in VP la classe di un oggetto. */
    static final class Rename {
        final ClassBox object;
        final String to;
        /** L'oggetto che aveva gia' quel nome: i due diventano uno. */
        final ClassBox joined;
        /** I movimenti da correggere. */
        final List<SubProcess> rows;

        private Rename(ClassBox object, String to, ClassBox joined, List<SubProcess> rows) {
            this.object = object;
            this.to = to;
            this.joined = joined;
            this.rows = rows;
        }
    }

    /**
     * Due classi unite, o divise di nuovo, direttamente in VP. Dando a una classe il nome di un'altra, VP chiede se farne una vista ausiliaria: col
     * si' cancella la prima e la sua forma mostra l'altra, senza dire che e' stata rinominata; Ctrl+Z in VP la riporta (P-10.1.114). Va chiamato
     * finche' risponde null: ogni volta dice una correzione sola, e aggiorna i collegamenti fra classi e oggetti.
     */
    Rename fromVp(CosmicJsonModel model) {
        if (model.classDiagramId == null || !canvas.exists(model.classDiagramId)) return null;
        List<ClassView> now = canvas.classViews(model.classDiagramId);
        Set<String> there = new HashSet<>();
        for (ClassView v : now) there.add(v.classId);
        ClassPlan plan = MeasureDiagramPlanner.classes(model);
        for (Map.Entry<String, String> e : new ArrayList<>(model.objectClasses.entrySet())) {
            ClassView before = seen.get(e.getKey());
            ClassBox object = plan.find(e.getValue());
            if (there.contains(e.getKey()) || before == null) continue;
            for (ClassView v : now) {
                ClassBox other = plan.find(model.objectClasses.getOrDefault(v.classId, ""));
                ClassView own = seen.get(v.classId);
                boolean same = v.shapeId.equals(before.shapeId) || v.x == before.x && v.y == before.y && (own == null || !own.shapeId.equals(v.shapeId));
                if (other == null || other == object || !same) continue;
                canvas.removeView(model.classDiagramId, v.shapeId);
                touched();
                model.objectClasses.remove(e.getKey());
                if (object == null) break;                                       // la misura li ha gia' uniti
                Rename r = new Rename(object, other.name, other, object.rows);
                joined(e.getKey(), r);
                return r;
            }
        }
        for (String id : new ArrayList<>(gone.keySet())) {
            if (!there.contains(id) || model.objectClasses.containsKey(id)) continue;
            Rename was = gone.remove(id);
            ClassBox into = plan.find(was.joined.key);
            List<SubProcess> back = new ArrayList<>();
            if (into != null) for (SubProcess sp : into.rows) if (was.object.rows.contains(sp)) back.add(sp);
            if (back.isEmpty()) continue;
            touched();
            model.objectClasses.put(id, was.object.key);
            return new Rename(into, was.object.name, null, back);
        }
        return null;
    }

    /** L'oggetto della classe {@code classId} e' diventato un altro: la classe sparisce. */
    void joined(String classId, Rename r) { gone.put(classId, r); }

    /** @return null se la classe non e' di questo diagramma, o se il nome e' quello di prima */
    static Rename renamed(CosmicJsonModel model, String classId, String name) {
        String key = model.objectClasses.get(classId);
        ClassPlan plan = key == null ? null : MeasureDiagramPlanner.classes(model);
        ClassBox object = plan == null ? null : plan.find(key);
        if (object == null || object.name.equals(name)) return null;
        ClassBox other = plan.find(MeasureDiagramPlanner.objectKey(name));
        return other == null || other == object ? new Rename(object, name, null, object.rows) : new Rename(object, other.name, other, object.rows);
    }

    static int[] measured(CosmicReport report) {
        int[] n = new int[4];
        for (UseCaseReport u : report.allUseCases()) {
            for (FunctionalProcessReport f : u.functionalProcesses) {
                n[0] += f.entryCount;
                n[1] += f.exitCount;
                n[2] += f.readCount;
                n[3] += f.writeCount;
            }
        }
        return n;
    }

    private static int total(CosmicReport report) { return report == null ? 0 : report.totalCfp; }
}
