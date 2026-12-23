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
        List<XlsxWriter.Sheet> sheets = new ArrayList<>();
        sheets.add(fromCsv(Msg.get("sheet.processes"), CosmicCsvExporter.summary(model, report)));
        XlsxWriter.Sheet movements = fromCsv(Msg.get("sheet.movements"), CosmicCsvExporter.detail(model));
        sheets.add(movements);
        XlsxWriter.Sheet areas = fromCsv(Msg.get("sheet.areas"), CosmicCsvExporter.areas(report));
        areas.rows.get(0)[3] = Msg.get("report.areas.measuredUseCases");
        sheets.add(areas);
        sheets.add(matrix(model, report));
        sheets.add(quality(model, structure));
        sheets.add(information(model, report, movements, run, measurer, organization));
        return sheets;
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
                                                String measurer, String organization) {
        XlsxWriter.Sheet s = new XlsxWriter.Sheet(Msg.get("sheet.information")).row(Msg.get("report.col.item"), Msg.get("report.col.value"));
        s.row(Msg.get("report.system"), model.systemName == null || model.systemName.isEmpty() ? model.projectName : model.systemName);
        s.row(Msg.get("report.softwareVersion"), given(run, RunRecord.SOFTWARE_VERSION));
        if (run != null) optional(s, "report.document", run.get(RunRecord.DOCUMENT));
        int edited = 0;
        for (UseCase uc : model.allUseCases()) {
            for (CosmicJsonModel.FunctionalProcess fp : uc.functionalProcesses) {
                for (CosmicJsonModel.SubProcess sp : fp.subProcesses) if (sp.manuallyEdited) edited++;
            }
        }
        s.row(Msg.get("report.size"), edited == 0 ? Msg.get("report.size.value", report.totalCfp)
                : Msg.get("report.size.edited", report.totalCfp, edited));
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
