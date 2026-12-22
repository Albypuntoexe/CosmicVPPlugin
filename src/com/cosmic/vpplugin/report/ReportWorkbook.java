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
import com.cosmic.vpplugin.service.LogStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * v10.1.4 - I fogli dell'unico export .xlsx. Processi, Movimenti e Aree hanno le STESSE righe dei tre CSV di prima (si ricavano da quei
 * testi, cosi' non possono divergere); in "Aree" la colonna dice che conta gli use case misurati (P-9.3.3).
 */
public final class ReportWorkbook {

    /**
     * RULE 25 (COSMIC MM Part 2, p. 18): un risultato si scrive "x CFP (v)", con la versione del metodo usata. L'etichetta ISO 19761
     * (Part 1, p. 17) va solo a una misura conforme, che il plugin non dichiara finche' non e' rivista (S8, scelta di progetto).
     */
    public static String unreviewedLabel() {
        return Msg.get("report.unreviewed");
    }

    private ReportWorkbook() { }

    public static List<XlsxWriter.Sheet> build(CosmicJsonModel model, CosmicReport report, StructureRecord structure,
                                               Strategy strategy, RunRecord run, LogStore logs) {
        return build(model, report, structure, strategy, run, logs, true, true, true);
    }

    /** I tre fogli facoltativi si possono togliere dalle impostazioni; gli altri ci sono sempre. */
    public static List<XlsxWriter.Sheet> build(CosmicJsonModel model, CosmicReport report, StructureRecord structure,
                                               Strategy strategy, RunRecord run, LogStore logs,
                                               boolean withMatrix, boolean withQuality, boolean withLog) {
        List<XlsxWriter.Sheet> sheets = new ArrayList<>();
        sheets.add(fromCsv(Msg.get("sheet.processes"), CosmicCsvExporter.summary(model, report)));
        sheets.add(fromCsv(Msg.get("sheet.movements"), CosmicCsvExporter.detail(model)));
        XlsxWriter.Sheet areas = fromCsv(Msg.get("sheet.areas"), CosmicCsvExporter.areas(report));
        areas.rows.get(0)[3] = Msg.get("report.areas.measuredUseCases");
        sheets.add(areas);
        if (withMatrix) sheets.add(matrix(model, report));
        if (withQuality) sheets.add(quality(model, structure));
        sheets.add(strategySheet(model, report, strategy, run));
        if (!withLog) return sheets;
        XlsxWriter.Sheet log = new XlsxWriter.Sheet(Msg.get("sheet.log")).row(Msg.get("report.col.analysis"), Msg.get("report.col.line"));
        if (logs != null) {
            for (LogStore.Session s : logs.sessions()) for (String line : s.lines) log.row(s.title, line);
        }
        sheets.add(log);
        return sheets;
    }

    /** RULE 26 (a-c): le voci obbligatorie della scheda ancora vuote. Il plugin non le inventa: le dichiara mancanti. */
    public static List<String> missingMandatory(Strategy strategy) {
        List<String> missing = new ArrayList<>();
        for (String key : Strategy.MANDATORY) {
            if (strategy == null || strategy.get(key).trim().isEmpty()) missing.add(key);
        }
        return missing;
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
                s.row(f.useCase, "", f.code, f.message, Msg.get("report.suggest.structure"));
            }
        }
        for (UseCase uc : model.allUseCases()) {
            for (FunctionalProcess fp : uc.functionalProcesses) {
                for (SubProcess sp : fp.subProcesses) {
                    if (sp.unmeasured) {
                        s.row(uc.id, String.valueOf(sp.step), "FRASE_NON_MISURATA", sp.description,
                                Msg.get("report.suggest.unmeasured"));
                    }
                }
            }
            if (uc.violation != null) {
                s.row(uc.id, "", "VIOLAZIONE_COSMIC", uc.violation, Msg.get("report.suggest.violation"));
            }
        }
        return s;
    }

    /** Foglio "Strategia e Esecuzione": RULE 26 (a-d), scheda compilata dal misuratore e manifest dell'ultima analisi. */
    private static XlsxWriter.Sheet strategySheet(CosmicJsonModel model, CosmicReport report, Strategy strategy, RunRecord run) {
        XlsxWriter.Sheet s = new XlsxWriter.Sheet(Msg.get("sheet.strategy")).row(Msg.get("report.col.item"), Msg.get("report.col.value"));
        s.row(Msg.get("report.size"), report.totalCfp + " " + unreviewedLabel());
        s.row(Msg.get("report.project"), model.projectName);
        s.row(Msg.get("report.system"), model.systemName);
        List<String> missing = missingMandatory(strategy);
        for (String key : Strategy.FIELDS) {
            s.row(Strategy.label(key), missing.contains(key) ? Msg.get("report.missing") : strategy == null ? "" : strategy.get(key));
        }
        if (run != null) {
            for (Map.Entry<String, String> m : run.manifest.entrySet()) s.row(m.getKey(), m.getValue());
        }
        return s;
    }
}
