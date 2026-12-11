import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.document.DocxDocumentParser;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.document.UseCaseChunker;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.service.CosmicMicroLoop;
import com.cosmic.vpplugin.service.ScenarioExpander;

import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * v7.4 - Ricalcolo "prima/dopo" sull'output REALE dell'LLM del run v7.3 (CSV di dettaglio): le risposte del modello restano quelle, si
 * riapplicano solo le regole deterministiche nuove del codice Java (richiami Caso B senza movimenti, use case contenitore, calcolatore con la
 * deduplica attuale). Serve a separare l'effetto delle regole da quello della variabilita' dell'LLM.
 *
 * uso: CsvReplay &lt;dettaglio.csv&gt; &lt;documento.docx&gt; &lt;out.md&gt;
 */
public final class CsvReplay {

    static final class Row {
        String uc, ucName, fp, step, text, fu, dg, ooi, dm, inlinedFrom;
        int cfpBefore;
    }

    public static void main(String[] args) throws Exception {
        List<String> lines = Files.readAllLines(new File(args[0]).toPath(), StandardCharsets.UTF_8);
        Map<String, Map<String, List<Row>>> byUc = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        Set<String> fragments = new HashSet<>();
        for (int i = 1; i < lines.size(); i++) {
            List<String> c = splitCsv(lines.get(i));
            if (c.size() < 10) continue;
            Row r = new Row();
            r.uc = c.get(0); r.ucName = c.get(1); r.fp = c.get(2); r.step = c.get(3); r.text = c.get(4);
            r.fu = c.get(5); r.dg = c.get(6); r.ooi = c.get(7); r.dm = c.get(8);
            r.cfpBefore = c.get(9).trim().isEmpty() ? 0 : Integer.parseInt(c.get(9).trim());
            r.inlinedFrom = c.size() > 10 ? c.get(10) : "";
            if (!r.inlinedFrom.trim().isEmpty()) fragments.add(norm(r.inlinedFrom));
            names.put(r.uc, r.ucName);
            byUc.computeIfAbsent(r.uc, k -> new LinkedHashMap<>()).computeIfAbsent(r.fp, k -> new ArrayList<>()).add(r);
        }
        String text = new DocxDocumentParser().extractText(new File(args[1]));
        Map<String, List<String>> includes = new LinkedHashMap<>();
        for (UseCaseChunk ch : UseCaseChunker.chunk(text).chunks) includes.put(norm(ch.id), ch.includedIds);

        CosmicCalculator calc = new CosmicCalculator();
        StringBuilder md = new StringBuilder();
        md.append("| Use case | FP | CFP prima | CFP dopo | E/X/R/W dopo | Minimo E+(X|W) | Causa della differenza |\n");
        md.append("|---|---|---:|---:|---|---|---|\n");
        int totBefore = 0, totAfter = 0, fpBefore = 0, fpAfter = 0, belowMin = 0;
        int dInclude = 0, dContainer = 0, dDedup = 0, dUnsourced = 0;
        for (Map.Entry<String, Map<String, List<Row>>> uce : byUc.entrySet()) {
            String uc = uce.getKey();
            Set<String> caseB = new HashSet<>();
            for (String inc : includes.getOrDefault(norm(uc), new ArrayList<>())) {
                if (!fragments.contains(norm(inc))) caseB.add(norm(inc));
            }
            // 1) righe di richiamo (Include UC-..., "(UC-X)" di un incluso autonomo): nessun movimento
            Map<String, FunctionalProcess> fps = new LinkedHashMap<>();
            Map<String, Integer> beforeByFp = new LinkedHashMap<>();
            Map<String, Integer> afterRulesByFp = new LinkedHashMap<>();
            boolean anyEntry = false;
            for (Map.Entry<String, List<Row>> fpe : uce.getValue().entrySet()) {
                ScenarioExpander.Expanded exp = ScenarioExpander.of(new ArrayList<StepRow>());
                for (Row r : fpe.getValue()) exp.rows.add(new StepRow(r.step, "", r.text, "MAIN SCENARIO", true));
                ScenarioExpander.rewriteIncludedReferences(exp, caseB);
                FunctionalProcess fp = new FunctionalProcess();
                int before = 0, afterRules = 0;
                for (int i = 0; i < fpe.getValue().size(); i++) {
                    Row r = fpe.getValue().get(i);
                    SubProcess sp = new SubProcess();
                    sp.step = i + 1;
                    sp.description = exp.rows.get(i).text;
                    boolean call = UseCaseChunk.includeTargetOf(sp.description) != null;
                    String dm = dmCode(r.dm);
                    if (!call && dm != null) {
                        sp.dataMovementType = dm; sp.dataGroup = r.dg; sp.objectOfInterest = r.ooi; sp.functionalUser = r.fu;
                        if ("E".equals(dm)) anyEntry = true;
                        afterRules += r.cfpBefore;
                    }
                    before += r.cfpBefore;
                    fp.subProcesses.add(sp);
                }
                fps.put(fpe.getKey(), fp);
                beforeByFp.put(fpe.getKey(), before);
                afterRulesByFp.put(fpe.getKey(), afterRules);
            }
            // 2) contenitore: richiama inclusi autonomi e non ha nessun Entry proprio
            boolean container = !caseB.isEmpty() && !anyEntry && hasCall(fps);
            for (Map.Entry<String, FunctionalProcess> fpe : fps.entrySet()) {
                FunctionalProcess fp = fpe.getValue();
                if (container) for (SubProcess sp : fp.subProcesses) sp.dataMovementType = null;
                // v7.5 - Exit prima dell'Entry che avvia il processo, senza Read: dati gia' mostrati da un altro processo
                int unsourced = container ? 0 : CosmicMicroLoop.dropUnsourcedExits(fp, new ArrayList<String>());
                int[] per = calc.cfpPerSubProcess(fp);
                int after = 0, e = 0, x = 0, rr = 0, w = 0;
                for (int i = 0; i < per.length; i++) {
                    after += per[i];
                    if (per[i] == 0) continue;
                    String dm = fp.subProcesses.get(i).dataMovementType;
                    if ("E".equals(dm)) e++; else if ("X".equals(dm)) x++; else if ("R".equals(dm)) rr++; else if ("W".equals(dm)) w++;
                }
                int before = beforeByFp.get(fpe.getKey());
                int afterRules = container ? 0 : afterRulesByFp.get(fpe.getKey()) - unsourced;
                totBefore += before;
                totAfter += after;
                if (before > 0) fpBefore++;
                if (after > 0) fpAfter++;
                boolean min = after == 0 || (e >= 1 && (x >= 1 || w >= 1));
                if (!min) belowMin++;
                List<String> why = new ArrayList<>();
                if (container) { why.add("contenitore (Caso B)"); dContainer += before - afterRules; }
                if (unsourced > 0) { why.add("Exit senza sorgente prima dell'Entry (" + unsourced + ")"); dUnsourced += unsourced; }
                int inc = before - afterRules - unsourced;
                if (!container && inc != 0) { why.add("richiamo Caso B senza movimenti (" + inc + ")"); dInclude += inc; }
                if (afterRules != after) { why.add("deduplica (" + (afterRules - after) + ")"); dDedup += afterRules - after; }
                if (why.isEmpty()) why.add("=");
                md.append("| ").append(uc).append(" ").append(names.get(uc)).append(" | ").append(fpe.getKey()).append(" | ").append(before)
                        .append(" | ").append(after).append(" | ").append(e).append("/").append(x).append("/").append(rr).append("/").append(w)
                        .append(" | ").append(after == 0 ? "non e' un FP" : (min ? "si" : "NO")).append(" | ").append(String.join("; ", why)).append(" |\n");
            }
        }
        String summary = "CFP prima " + totBefore + " (FP " + fpBefore + ") -> dopo " + totAfter + " (FP " + fpAfter + "); FP sotto il minimo: " + belowMin
                + "; differenza: richiami Caso B " + dInclude + ", contenitori " + dContainer + ", deduplica " + dDedup
                + ", Exit senza sorgente " + dUnsourced;
        try (PrintWriter out = new PrintWriter(new File(args[2]), "UTF-8")) {
            out.println(summary);
            out.println();
            out.print(md);
        }
        System.out.println(summary);
    }

    static boolean hasCall(Map<String, FunctionalProcess> fps) {
        for (FunctionalProcess fp : fps.values()) for (SubProcess sp : fp.subProcesses) if (UseCaseChunk.includeTargetOf(sp.description) != null) return true;
        return false;
    }

    static String dmCode(String dm) {
        String d = dm == null ? "" : dm.trim().toLowerCase(Locale.ROOT);
        if (d.startsWith("entry")) return "E";
        if (d.startsWith("exit")) return "X";
        if (d.startsWith("read")) return "R";
        if (d.startsWith("write")) return "W";
        return null;
    }

    static String norm(String id) {
        return UseCaseChunk.normalizeDashes(id).trim().toUpperCase(Locale.ROOT).replaceAll("[\\s.\\-_]+$", "");
    }

    static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        if (!line.isEmpty() && line.charAt(0) == '﻿') line = line.substring(1);
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (q) {
                if (ch == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else if (ch == '"') q = false;
                else cur.append(ch);
            } else if (ch == '"') q = true;
            else if (ch == ';') { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(ch);
        }
        out.add(cur.toString());
        return out;
    }
}
