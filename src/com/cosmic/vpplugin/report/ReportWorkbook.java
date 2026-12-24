package com.cosmic.vpplugin.report;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.document.StructureRecord;
import com.cosmic.vpplugin.document.StructureResult;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.CosmicCsvExporter;
import com.cosmic.vpplugin.service.ReviewStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * I fogli del report .xlsx. Processi, Movimenti e Aree hanno le stesse righe dei tre CSV (si ricavano da quei testi, cosi' non possono
 * divergere). L'ultimo foglio documenta la misura (COSMIC MM v5.0 Part 1, RULE 26) con cio' che il plugin sa: chi misura non deve
 * compilare niente.
 */
public final class ReportWorkbook {

    private ReportWorkbook() { }

    /** @param run la misura da documentare; null se il modello non viene da una misura registrata */
    public static List<XlsxWriter.Sheet> build(CosmicJsonModel model, CosmicReport report, StructureRecord structure, RunRecord run,
                                               String measurer, String organization) {
        return build(model, report, structure, run, measurer, organization, java.util.Collections.emptySet(), null);
    }

    /**
     * @param resolved le voci di "Da rivedere" chiuse da chi misura
     * @param changes  il confronto con una misura precedente; null se non c'e'
     */
    public static List<XlsxWriter.Sheet> build(CosmicJsonModel model, CosmicReport report, StructureRecord structure, RunRecord run,
                                               String measurer, String organization, Set<String> resolved, ChangeSize changes) {
        ReviewStatus review = ReviewStatus.of(model, report, structure, resolved);
        List<XlsxWriter.Sheet> sheets = new ArrayList<>();
        XlsxWriter.Sheet processes = fromCsv(Msg.get("sheet.processes"), CosmicCsvExporter.summary(model, report));
        labels(processes, model, report, review);
        sheets.add(processes);
        XlsxWriter.Sheet movements = fromCsv(Msg.get("sheet.movements"), CosmicCsvExporter.detail(model));
        trace(movements, model, review);
        sheets.add(movements);
        XlsxWriter.Sheet areas = fromCsv(Msg.get("sheet.areas"), CosmicCsvExporter.areas(report));
        areas.rows.get(0)[3] = Msg.get("report.areas.measuredUseCases");
        sheets.add(areas);
        sheets.add(matrix(model, report));
        sheets.add(quality(model, structure));
        sheets.add(information(model, report, movements, run, measurer, organization, review));
        if (changes != null) sheets.add(changes(changes));
        return sheets;
    }

    /** Accanto a ogni processo, la dimensione con la sua etichetta e chi l'ha rivista. */
    private static void labels(XlsxWriter.Sheet sheet, CosmicJsonModel model, CosmicReport report, ReviewStatus review) {
        Map<String, String[]> byProcess = new LinkedHashMap<>();
        for (UseCase uc : model.allUseCases()) {
            UseCaseReport ur = report.findUseCase(uc.id);
            if (ur == null || !uc.isMeasurable()) continue;
            for (FunctionalProcess fp : uc.functionalProcesses) {
                for (com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport f : ur.functionalProcesses) {
                    if (f.totalCfp > 0 && f.fpId != null && f.fpId.equals(fp.fpId)) {
                        byProcess.put(uc.id + "|" + fp.fpId, new String[]{review.size(fp, f.totalCfp), fp.reviewed == null ? "" : fp.reviewed});
                    }
                }
            }
        }
        List<String> head = java.util.Arrays.asList(sheet.rows.get(0));
        int id = head.indexOf("Use Case ID"), process = head.indexOf("FP ID");
        for (int i = 0; i < sheet.rows.size(); i++) {
            String[] r = sheet.rows.get(i), more = byProcess.get(r[id] + "|" + r[process]);
            sheet.rows.set(i, with(r, i == 0 ? new String[]{Msg.get("report.col.size"), Msg.get("report.col.reviewed")} : more == null ? new String[]{"", ""} : more));
        }
    }

    /** Accanto a ogni movimento, che cosa ha cambiato chi misura, la proposta dell'LLM e il motivo: le righe sono quelle di {@link CosmicCsvExporter#detail}. */
    private static void trace(XlsxWriter.Sheet sheet, CosmicJsonModel model, ReviewStatus review) {
        sheet.rows.set(0, with(sheet.rows.get(0), Msg.get("report.col.revision"), Msg.get("report.col.proposal"), Msg.get("report.col.reason")));
        int at = 1;
        for (UseCase uc : model.allUseCases()) {
            if (!uc.isMeasurable()) continue;
            for (FunctionalProcess fp : uc.functionalProcesses) {
                for (SubProcess sp : fp.subProcesses) {
                    sheet.rows.set(at, with(sheet.rows.get(at), ReviewStatus.action(sp), ReviewStatus.proposal(sp), review.reason(sp)));
                    at++;
                }
            }
        }
    }

    private static String[] with(String[] row, String... more) {
        String[] out = java.util.Arrays.copyOf(row, row.length + more.length);
        System.arraycopy(more, 0, out, row.length, more.length);
        return out;
    }

    /** Il foglio "Modifiche" (COSMIC MM Part 1, RULE 24): in testa i totali e gli avvisi, sotto un movimento per riga. */
    private static XlsxWriter.Sheet changes(ChangeSize c) {
        XlsxWriter.Sheet s = new XlsxWriter.Sheet(Msg.get("sheet.changes")).row(Msg.get("report.col.item"), Msg.get("report.col.value"));
        s.row(Msg.get("change.before"), describe(c.before));
        s.row(Msg.get("change.now"), describe(c.now));
        s.row(Msg.get("change.size"), Msg.get("change.size.value", c.size(), c.added, c.changed, c.deleted));
        s.row(Msg.get("change.software"), Msg.get("change.software.value", c.before.totalCfp, c.now.totalCfp));
        if (c.toCheck > 0) s.row(Msg.get("change.toCheck"), Msg.get("change.toCheck.value", c.toCheck));
        if (c.changed > 0) s.row(Msg.get("change.note"), Msg.get("change.note.value"));
        if (!c.reviewed()) s.row(Msg.get("change.warning"), Msg.get("change.warning.value"));
        s.row("");
        s.row(Msg.get("report.col.useCaseId"), Msg.get("report.col.process"), Msg.get("report.col.change"), Msg.get("report.col.type"), Msg.get("struct.col.object"),
                Msg.get("change.col.before"), Msg.get("change.col.now"), "CFP", Msg.get("report.col.note"));
        for (ChangeSize.Line l : c.lines) {
            s.row(l.process.substring(0, l.process.lastIndexOf('|')), l.name, Msg.get("change." + l.kind), l.type.isEmpty() ? "" : Msg.get("struct.type." + l.type), l.object,
                    l.before, l.now, String.valueOf(l.cfp), l.note);
        }
        return s;
    }

    /** Come si riconosce una misura fra le altre: versione dei requisiti, data, dimensione. */
    public static String describe(RunRecord r) {
        String version = r.get(RunRecord.SOFTWARE_VERSION);
        return (version.isEmpty() ? r.get(RunRecord.DOCUMENT) : version) + ", " + Msg.get("change.measuredOn", r.get(RunRecord.DATE), r.totalCfp);
    }

    static XlsxWriter.Sheet fromCsv(String name, String csv) {
        XlsxWriter.Sheet s = new XlsxWriter.Sheet(name);
        for (String[] r : parseCsv(csv)) s.rows.add(r);
        return s;
    }

    /** CSV con ';' e virgolette raddoppiate, come li scrive {@link CosmicCsvExporter}. */
    public static List<String[]> parseCsv(String text) {
        List<String[]> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c != '"') cell.append(c);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == ';') { row.add(cell.toString()); cell.setLength(0); }
            else if (c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row.toArray(new String[0]));
                row.clear();
            } else cell.append(c);
        }
        return rows;
    }

    /** Processi per gruppi di dati: in ogni cella i tipi di movimento contati (E, X, R, W) su quel gruppo. */
    private static XlsxWriter.Sheet matrix(CosmicJsonModel model, CosmicReport report) {
        CosmicCalculator calculator = new CosmicCalculator();
        Set<String> groups = new LinkedHashSet<>();
        List<String[]> heads = new ArrayList<>();
        List<Map<String, StringBuilder>> cells = new ArrayList<>();
        for (UseCase uc : model.allUseCases()) {
            UseCaseReport ur = report.findUseCase(uc.id);
            if (!uc.isMeasurable() || ur == null) continue;
            for (FunctionalProcess fp : uc.functionalProcesses) {
                int[] cfp = calculator.cfpPerSubProcess(fp);
                Map<String, StringBuilder> row = new LinkedHashMap<>();
                for (int i = 0; i < fp.subProcesses.size(); i++) {
                    SubProcess sp = fp.subProcesses.get(i);
                    if (cfp[i] == 0) continue;
                    String group = sp.dataGroup == null || sp.dataGroup.trim().isEmpty() ? Msg.get("report.matrix.noGroup") : sp.dataGroup.trim();
                    groups.add(group);
                    StringBuilder b = row.computeIfAbsent(group, g -> new StringBuilder());
                    String type = sp.dataMovementType.trim().toUpperCase();
                    if (b.indexOf(type) < 0) b.append(b.length() == 0 ? "" : " ").append(type);
                }
                if (row.isEmpty()) continue;
                heads.add(new String[]{uc.id, uc.name, fp.fpId});
                cells.add(row);
            }
        }
        XlsxWriter.Sheet sheet = new XlsxWriter.Sheet(Msg.get("sheet.matrix"));
        List<String> header = new ArrayList<>(java.util.Arrays.asList(Msg.get("report.col.useCaseId"), Msg.get("report.col.useCaseName"), Msg.get("report.col.fpId")));
        header.addAll(groups);
        sheet.rows.add(header.toArray(new String[0]));
        for (int i = 0; i < heads.size(); i++) {
            List<String> r = new ArrayList<>(java.util.Arrays.asList(heads.get(i)));
            for (String g : groups) r.add(cells.get(i).containsKey(g) ? cells.get(i).get(g).toString() : "");
            sheet.rows.add(r.toArray(new String[0]));
        }
        return sheet;
    }

    /** Qualita' dei requisiti: le segnalazioni della lettura della struttura, le frasi senza movimento, le violazioni. */
    private static XlsxWriter.Sheet quality(CosmicJsonModel model, StructureRecord structure) {
        XlsxWriter.Sheet s = new XlsxWriter.Sheet(Msg.get("sheet.quality")).row(Msg.get("report.col.useCaseId"), Msg.get("report.col.line"),
                Msg.get("report.col.type"), Msg.get("report.col.finding"), Msg.get("report.col.suggestion"));
        if (structure != null) {
            for (StructureResult.Finding f : structure.findings) {
                if (f.forUser()) s.row(f.useCase, "", f.title(), f.message, f.suggestion());
            }
        }
        for (UseCase uc : model.allUseCases()) {
            for (FunctionalProcess fp : uc.functionalProcesses) {
                for (SubProcess sp : fp.subProcesses) {
                    if (sp.unmeasured) {
                        s.row(uc.id, String.valueOf(sp.step), Msg.get("report.unmeasured"), sp.description,
                                Msg.get("report.suggest.unmeasured"));
                    }
                }
            }
            if (uc.violation != null) {
                s.row(uc.id, "", Msg.get("report.violation"), uc.violation, Msg.get("report.suggest.violation"));
            }
        }
        return s;
    }

    /**
     * Foglio "Informazioni sulla misura" (COSMIC MM Part 1, RULE 26 a-d). La dimensione si scrive "x CFP (v5.0)" (RULE 25) e si dice che e'
     * una stima automatica. Il rapporto con i functional user si ricava dai movimenti contati. "Un solo software, senza layer" e' una
     * scelta di progetto: il plugin misura il sistema descritto da un documento di requisiti.
     */
    private static XlsxWriter.Sheet information(CosmicJsonModel model, CosmicReport report, XlsxWriter.Sheet movements, RunRecord run,
                                                String measurer, String organization, ReviewStatus review) {
        XlsxWriter.Sheet s = new XlsxWriter.Sheet(Msg.get("sheet.information")).row(Msg.get("report.col.item"), Msg.get("report.col.value"));
        s.row(Msg.get("report.system"), model.systemName == null || model.systemName.isEmpty() ? model.projectName : model.systemName);
        s.row(Msg.get("report.softwareVersion"), given(run, RunRecord.SOFTWARE_VERSION));
        if (run != null) optional(s, "report.document", run.get(RunRecord.DOCUMENT));
        s.row(Msg.get("report.size"), review.described(report.totalCfp));
        s.row(Msg.get("report.purpose"), Msg.get("report.purpose.value"));

        int all = 0, measured = 0;
        List<String> outside = new ArrayList<>();
        for (UseCase uc : model.allUseCases()) {
            all++;
            UseCaseReport ur = report.findUseCase(uc.id);
            if (uc.outOfScope) outside.add(uc.id);
            else if (ur != null && ur.totalCfp > 0) measured++;
        }
        s.row(Msg.get("report.scope"), Msg.get("report.scope.value", all - outside.size(), all, measured));
        if (!outside.isEmpty()) s.row(Msg.get("report.scope.outside"), String.join(", ", outside));
        s.row(Msg.get("report.layers"), Msg.get("report.layers.value"));
        functionalUsers(s, movements);

        optional(s, "report.measurer", measurer);
        optional(s, "report.organization", organization);
        if (run == null) return s;
        s.row(Msg.get("report.date"), run.get(RunRecord.DATE));
        s.row(Msg.get("report.tool"), Msg.get("report.tool.value", run.get(RunRecord.VERSION), run.get(RunRecord.MODEL)
                + (run.get(RunRecord.QUANTIZATION).isEmpty() ? "" : " (" + run.get(RunRecord.QUANTIZATION) + ")")));
        if (!run.get(RunRecord.MEASURE_MODE).isEmpty()) s.row(Msg.get("report.mode"), Msg.get("report.mode." + run.get(RunRecord.MEASURE_MODE)));
        s.row(Msg.get("report.effort"), Msg.get("report.effort.value", run.get(RunRecord.DURATION), run.get(RunRecord.CALLS),
                run.get(RunRecord.TOKENS_IN), run.get(RunRecord.TOKENS_OUT)));
        optional(s, "report.remeasured", run.get(RunRecord.REMEASURED));
        optional(s, "report.interrupted", run.get(RunRecord.INTERRUPTED));
        return s;
    }

    private static void optional(XlsxWriter.Sheet s, String labelKey, String value) {
        if (value != null && !value.trim().isEmpty()) s.row(Msg.get(labelKey), value.trim());
    }

    /** Una riga per functional user: che cosa scambia con il software, dalle Entry e dalle Exit contate del foglio Movimenti. */
    private static String given(RunRecord run, String key) {
        String v = run == null ? "" : run.get(key);
        return v.isEmpty() ? Msg.get("report.notGiven") : v;
    }

    private static void functionalUsers(XlsxWriter.Sheet s, XlsxWriter.Sheet movements) {
        List<String> head = java.util.Arrays.asList(movements.rows.get(0));
        int id = head.indexOf("Use Case ID"), fp = head.indexOf("FP ID"), fu = head.indexOf("FU"), dm = head.indexOf("DM"), cfp = head.indexOf("CFP");
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, Set<String>> processes = new LinkedHashMap<>();
        for (String[] r : movements.rows.subList(1, movements.rows.size())) {
            boolean entry = "Entry".equals(r[dm]);
            if (!"1".equals(r[cfp]) || r[fu].isEmpty() || !entry && !"Exit".equals(r[dm])) continue;
            counts.computeIfAbsent(r[fu], k -> new int[2])[entry ? 0 : 1]++;
            processes.computeIfAbsent(r[fu], k -> new LinkedHashSet<>()).add(r[id] + "|" + r[fp]);
        }
        for (Map.Entry<String, int[]> e : counts.entrySet()) {
            s.row(Msg.get("report.functionalUser", e.getKey()), Msg.get("report.functionalUser.value", processes.get(e.getKey()).size(),
                    e.getValue()[0], e.getValue()[1]));
        }
    }
}
