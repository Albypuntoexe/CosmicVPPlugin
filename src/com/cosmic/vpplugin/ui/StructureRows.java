package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.CosmicCalculator.AreaReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.FunctionalUserResolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Le righe della Struttura COSMIC: area, use case, processo funzionale, movimento; con filtri e totali. Java puro, nessun componente. */
final class StructureRows {

    enum Kind { AREA, USE_CASE, NOTE, PROCESS, MOVEMENT }

    enum State {
        NONE(null), UNMEASURED("struct.state.unmeasured"), VIOLATION("struct.state.violation"), EDITED("struct.state.edited"),
        ADDED("struct.state.added"), REVIEWED("struct.state.reviewed"),
        COUNTED("struct.state.counted"), CONTAINER("struct.state.container"), ABSTRACT("struct.state.abstract"),
        FRAGMENT("struct.state.fragment"), OUT_OF_SCOPE("struct.state.outOfScope");

        private final String key;
        State(String key) { this.key = key; }
        String text() { return key == null ? "" : Msg.get(key); }
        String tip() { return key == null ? null : Msg.get(key + ".tip"); }
        boolean toCheck() { return this == UNMEASURED || this == VIOLATION; }
    }

    enum StateFilter { ALL, TO_CHECK, EDITED, NOT_REVIEWED }

    static final class Row {
        Kind kind;
        String key;
        String text = "", type = "", dataGroup = "", object = "", user = "", event = "";
        /** null = la cella resta vuota: mai "0 CFP" per cio' che non ha una misura. */
        Integer cfp;
        State state = State.NONE;
        String tip;
        UseCase uc;
        FunctionalProcess fp;
        SubProcess sp;
        boolean expandable, open;

        int depth() { return kind == Kind.AREA ? 0 : kind == Kind.USE_CASE ? 1 : kind == Kind.MOVEMENT ? 3 : 2; }
    }

    static final class Filter {
        final String text;
        /** null = tutti; "" = nessun movimento. */
        final String type;
        final StateFilter state;

        Filter(String text, String type, StateFilter state) {
            this.text = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
            this.type = type;
            this.state = state;
        }

        boolean active() { return !text.isEmpty() || type != null || state != StateFilter.ALL; }

        private boolean hits(Row r) {
            if (text.isEmpty()) return true;
            String all = r.text + "\n" + r.dataGroup + "\n" + r.object + "\n" + r.user + "\n" + r.event;
            return all.toLowerCase(Locale.ROOT).contains(text);
        }

        private boolean stateHits(State s) {
            return state == StateFilter.ALL || state == StateFilter.NOT_REVIEWED
                    || (state == StateFilter.EDITED ? s == State.EDITED || s == State.ADDED : s.toCheck());
        }
    }

    final List<Row> rows = new ArrayList<>();
    /** Quanto mostrano i filtri, righe chiuse comprese. I movimenti si contano come nel report: quelli gia' contati stanno a parte. */
    int useCases, processes, entries, exits, reads, writes, repeated, cfp;

    private final Filter filter;
    private final Set<String> open;
    private final boolean openAll;

    /**
     * @param open    le chiavi delle righe aperte
     * @param openAll apre tutto cio' che si mostra e ne aggiunge le chiavi a {@code open}
     */
    StructureRows(Map<String, UseCase> useCases, CosmicReport report, Filter filter, Set<String> open, boolean openAll) {
        this.filter = filter;
        this.open = open;
        this.openAll = openAll;
        if (report == null) return;
        for (AreaReport area : report.areas) {
            Row head = row(Kind.AREA, areaKey(area.id), null, null);
            head.text = area.label + (area.subsystem == null || area.subsystem.trim().isEmpty() ? "" : "  (" + area.subsystem + ")");
            head.cfp = area.totalCfp > 0 ? area.totalCfp : null;
            List<Row> inside = new ArrayList<>();
            boolean areaHit = filter.hits(head);
            for (UseCaseReport r : area.useCases) {
                UseCase uc = useCases.get(r.id);
                if (uc != null) inside.addAll(useCase(uc, r, areaHit));
            }
            add(rows, head, inside);
        }
    }

    static String areaKey(String areaId) { return "AREA|" + areaId; }

    private List<Row> useCase(UseCase uc, UseCaseReport report, boolean parentHit) {
        Row head = row(Kind.USE_CASE, "UC|" + uc.id, uc, null);
        head.text = "[" + uc.id + "] " + uc.name;
        head.cfp = report.totalCfp > 0 ? report.totalCfp : null;
        boolean measurable = uc.isMeasurable() && report.measurable;
        if (!measurable) head.state = uc.abstractUc ? State.ABSTRACT : uc.fragment ? State.FRAGMENT : State.OUT_OF_SCOPE;
        else if (report.composite) head.state = State.CONTAINER;
        else if (report.totalCfp == 0) head.state = State.UNMEASURED;
        else if (uc.violation != null && !uc.violation.trim().isEmpty()) head.state = State.VIOLATION;
        head.tip = head.state == State.VIOLATION ? uc.violation : head.state.tip();

        boolean text = parentHit || filter.hits(head), state = filter.stateHits(head.state);
        List<Row> inside = new ArrayList<>();
        if (uc.notes != null && filter.type == null && text && state) {
            for (int i = 0; i < uc.notes.size(); i++) {
                Row note = row(Kind.NOTE, head.key + "|N" + i, uc, null);
                note.text = Msg.get("struct.note", uc.notes.get(i));
                note.tip = note.text;
                inside.add(note);
            }
        }
        int shown = 0;
        for (FunctionalProcess fp : uc.functionalProcesses) {
            FunctionalProcessReport fr = null;
            for (FunctionalProcessReport x : report.functionalProcesses) if (x.fpId != null && x.fpId.equals(fp.fpId)) fr = x;
            List<Row> process = process(uc, fp, fr, text, state);
            if (!process.isEmpty()) shown++;
            inside.addAll(process);
        }
        List<Row> out = new ArrayList<>();
        if (shown == 0 && (filter.state == StateFilter.NOT_REVIEWED || !(filter.type == null && text && state))) return out;
        useCases++;
        processes += shown;
        add(out, head, inside);
        return out;
    }

    private List<Row> process(UseCase uc, FunctionalProcess fp, FunctionalProcessReport report, boolean parentText, boolean parentState) {
        Row head = row(Kind.PROCESS, "FP|" + uc.id + "|" + fp.fpId, uc, fp);
        head.text = fp.fpId + "  " + (fp.fpName == null ? "" : fp.fpName);
        head.event = fp.triggeringEvent == null ? "" : fp.triggeringEvent;
        head.user = fp.subProcesses.isEmpty() ? "" : new FunctionalUserResolver(Collections.<String>emptyList()).processUser(fp);
        head.cfp = report != null && report.totalCfp > 0 ? report.totalCfp : null;
        if (report != null && report.warning != null) {
            head.state = State.VIOLATION;
            head.tip = report.warning;
        } else if (fp.reviewed != null) {
            head.state = State.REVIEWED;
            head.tip = Msg.get("struct.state.reviewed.tip", fp.reviewed);
        }
        if (filter.state == StateFilter.NOT_REVIEWED && (fp.reviewed != null || head.cfp == null)) return new ArrayList<>();
        boolean text = parentText || filter.hits(head), state = filter.stateHits(head.state) || (parentState && filter.state == StateFilter.TO_CHECK);
        int[] each = new CosmicCalculator().cfpPerSubProcess(fp);
        List<Row> inside = new ArrayList<>();
        for (int i = 0; i < fp.subProcesses.size(); i++) {
            Row m = movement(uc, fp, fp.subProcesses.get(i), i, each[i]);
            if (filter.type != null && !filter.type.equals(m.type)) continue;
            if (!text && !filter.hits(m)) continue;
            if (!filter.stateHits(m.state) && !(state && filter.state == StateFilter.TO_CHECK)) continue;
            inside.add(m);
            if (m.type.isEmpty()) continue;
            cfp += each[i];
            if (each[i] == 0) repeated++;
            else if ("E".equals(m.type)) entries++;
            else if ("X".equals(m.type)) exits++;
            else if ("R".equals(m.type)) reads++;
            else writes++;
        }
        List<Row> out = new ArrayList<>();
        if (inside.isEmpty() && !(filter.type == null && text && state)) return out;
        add(out, head, inside);
        return out;
    }

    private static Row movement(UseCase uc, FunctionalProcess fp, SubProcess sp, int index, int cfp) {
        Row m = row(Kind.MOVEMENT, "SP|" + uc.id + "|" + fp.fpId + "|" + index, uc, fp);
        m.sp = sp;
        m.text = sp.step + ". " + (sp.description == null ? "" : sp.description);
        m.type = sp.dataMovementType == null ? "" : sp.dataMovementType.trim().toUpperCase(Locale.ROOT);
        m.dataGroup = sp.dataGroup == null ? "" : sp.dataGroup;
        m.object = sp.objectOfInterest == null ? "" : sp.objectOfInterest;
        m.user = sp.functionalUser == null ? "" : sp.functionalUser;
        if (cfp > 0) m.cfp = cfp;
        if (sp.unmeasured) m.state = State.UNMEASURED;
        else if (sp.manuallyEdited) m.state = sp.added ? State.ADDED : State.EDITED;
        else if (!m.type.isEmpty() && cfp == 0) m.state = State.COUNTED;
        m.tip = sp.unmeasured ? Msg.get("struct.state.unmeasured.sentence") : m.state.tip();
        return m;
    }

    private static Row row(Kind kind, String key, UseCase uc, FunctionalProcess fp) {
        Row r = new Row();
        r.kind = kind;
        r.key = key;
        r.uc = uc;
        r.fp = fp;
        return r;
    }

    private void add(List<Row> out, Row head, List<Row> inside) {
        if (head.kind == Kind.AREA && inside.isEmpty()) return;
        head.expandable = !inside.isEmpty();
        if (openAll && head.expandable) open.add(head.key);
        head.open = head.expandable && open.contains(head.key);
        out.add(head);
        if (head.open) out.addAll(inside);
    }
}
