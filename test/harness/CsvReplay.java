import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.MovementDeduper;
import com.cosmic.vpplugin.document.DocxDocumentParser;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.document.UseCaseChunker;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.CosmicCsvExporter;
import com.cosmic.vpplugin.service.CosmicMicroLoop;
import com.cosmic.vpplugin.service.ModelAssembler;
import com.cosmic.vpplugin.service.UseCaseMeasurer;

import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v8.0 - Ricalcolo DETERMINISTICO con le regole correnti sull'output REALE dell'LLM di un run precedente (CSV di dettaglio). Le risposte del
 * modello restano quelle del run; cambia solo il codice Java. Serve a separare l'effetto delle regole da quello della variabilita' dell'LLM.
 *
 * <h3>Come funziona (v8.0)</h3>
 * Il CSV viene "rigiocato" attraverso il VERO motore di misura del plugin ({@link UseCaseMeasurer}, {@code IncludedMovements}, micro-loop,
 * calcolatore, esportazione CSV), con un LLM di replay:
 * <ul>
 *   <li>lo Split di uno use case restituisce le frasi del CSV di quello use case (tutti i suoi FP, nell'ordine: G-1, un solo processo);</li>
 *   <li>la misura di una frase restituisce il movimento che il CSV riporta per la stessa frase (stesso use case, prima occorrenza non usata);</li>
 *   <li>i passi dei frammenti che il run precedente aveva sostituito come testo nel chiamante (colonna "Inlined From") diventano la misura
 *       del frammento, e nel chiamante torna la riga di include;</li>
 *   <li>frasi senza misura nel run (scenario della sezione "Book a room", scartato fino alla v7.5; use case "contenitore" azzerati dalla
 *       v7.4): si usa il movimento della stessa frase, identica, in un altro use case del CSV; altrimenti nessun movimento. Il numero di
 *       queste frasi e' stampato.</li>
 * </ul>
 * Scrive i CSV del plugin (riepilogo e dettaglio) nella cartella di uscita, pronti per {@code GroundTruthCompare}.
 *
 * uso: CsvReplay &lt;dettaglio.csv&gt; &lt;documento.docx&gt; &lt;cartella di uscita&gt; [FULL|MESSAGES_ONLY|MESSAGES_AND_FORM_ENTRIES]
 */
public final class CsvReplay {

    static final class Row {
        String uc, text, fu, dg, ooi, dm, inlinedFrom;
    }

    static final Map<String, List<Row>> rowsByUc = new LinkedHashMap<>();
    static final Map<String, List<Row>> globalByText = new HashMap<>();
    static final Set<String> containers = new HashSet<>();
    static final Map<String, Deque<Row>> queue = new HashMap<>();
    static UseCaseChunk current;
    static int answered, fromOtherUc, unanswered;

    public static void main(String[] args) throws Exception {
        if (args.length > 3) MovementDeduper.mode = MovementDeduper.Mode.valueOf(args[3]);
        List<String> lines = Files.readAllLines(new File(args[0]).toPath(), StandardCharsets.UTF_8);
        String text = new DocxDocumentParser().extractText(new File(args[1]));
        UseCaseChunker.ChunkingResult cr = UseCaseChunker.chunk(text);
        Map<String, UseCaseChunk> chunkById = new HashMap<>();
        for (UseCaseChunk c : cr.chunks) chunkById.put(norm(c.id), c);

        // 1) righe del CSV per use case (tutti gli FP in ordine: G-1)
        for (int i = 1; i < lines.size(); i++) {
            List<String> c = splitCsv(lines.get(i));
            if (c.size() < 10) continue;
            Row r = new Row();
            r.uc = c.get(0); r.text = c.get(4); r.fu = c.get(5); r.dg = c.get(6); r.ooi = c.get(7); r.dm = dmCode(c.get(8));
            r.inlinedFrom = c.size() > 10 ? c.get(10).trim() : "";
            // righe create dal programma e non dall'LLM: seguono la regola del codice corrente (P-8.0.1)
            if (r.text.startsWith(CosmicMicroLoop.IMPLICIT_READ_PREFIX) && !CosmicMicroLoop.IMPLICIT_READ_FOR_PRINT_OR_CALC) continue;
            rowsByUc.computeIfAbsent(norm(r.uc), k -> new ArrayList<>()).add(r);
            if (r.dm != null) globalByText.computeIfAbsent(key(r.text), k -> new ArrayList<>()).add(r);
        }
        // 2) frammenti sostituiti come testo dal run precedente -> misura del frammento (prima occorrenza) + riga di include nel chiamante
        Map<String, List<Row>> fragmentRows = new LinkedHashMap<>();
        for (Map.Entry<String, List<Row>> e : rowsByUc.entrySet()) {
            List<Row> out = new ArrayList<>();
            String open = null;
            List<Row> block = null;
            for (Row r : e.getValue()) {
                String f = r.inlinedFrom.isEmpty() ? null : norm(r.inlinedFrom);
                UseCaseChunk fc = f == null ? null : chunkById.get(f);
                if (f == null || (fc != null && fc.meta.abstractUc)) { out.add(r); open = null; continue; }
                if (!f.equals(open)) {
                    open = f;
                    Row inc = new Row();
                    inc.uc = r.uc;
                    inc.text = includeRowText(chunkById.get(e.getKey()), f);
                    inc.inlinedFrom = "";
                    out.add(inc);
                    block = new ArrayList<>();
                    if (!fragmentRows.containsKey(f)) fragmentRows.put(f, block);
                }
                block.add(r);
            }
            e.setValue(out);
        }
        for (Map.Entry<String, List<Row>> f : fragmentRows.entrySet()) rowsByUc.putIfAbsent(f.getKey(), f.getValue());
        // 3) use case "contenitore" (v7.4: tutti i movimenti azzerati): le frasi si cercano negli altri use case
        for (Map.Entry<String, List<Row>> e : rowsByUc.entrySet()) {
            boolean any = false;
            for (Row r : e.getValue()) if (r.dm != null) any = true;
            if (!any) containers.add(e.getKey());
        }

        UseCaseMeasurer.Hooks hooks = new UseCaseMeasurer.Hooks() {
            @Override public void onStage(UseCaseChunk c, String s) { if (s.startsWith("Step 1")) start(c); }
            @Override public void onSentence(UseCaseChunk c, int i, int t, String s, String st) { }
            @Override public void onLog(UseCaseChunk c, String m) { }
            @Override public void checkCancelled() { }
        };
        UseCaseMeasurer measurer = new UseCaseMeasurer(cr.chunks, cr.sectionScenarios, CsvReplay::llm, CsvReplay::split, hooks, 1_000_000);

        // 4) misura e modello, come CosmicAiService.commitUseCase (senza VP)
        CosmicJsonModel model = new CosmicJsonModel();
        model.projectName = "ALBERGATE-UC";
        Set<String> known = new HashSet<>();
        for (UseCaseChunk c : cr.chunks) known.add(c.id);
        for (UseCaseChunk c : cr.chunks) {
            UseCaseMeasurer.Outcome o = measurer.measure(c.id);
            FunctionalArea area = model.findOrCreateArea(c.functionalAreaRef, c.functionalAreaName, c.subsystem);
            UseCase uc = ModelAssembler.buildUseCase(model, c, o, area, cr.chunks, known, cr.actors);
            area.addUseCase(uc);
        }
        CosmicCalculator calc = new CosmicCalculator();
        CosmicCalculator.CosmicReport rep = calc.compute(model);
        calc.applyViolationFlags(model, rep);
        File outDir = new File(args[2]);
        outDir.mkdirs();
        Files.write(new File(outDir, "ALBERGATE-UC-cosmic.csv").toPath(), ("﻿" + CosmicCsvExporter.summary(model, rep)).getBytes(StandardCharsets.UTF_8));
        Files.write(new File(outDir, "ALBERGATE-UC-cosmic_dettaglio.csv").toPath(), ("﻿" + CosmicCsvExporter.detail(model)).getBytes(StandardCharsets.UTF_8));
        int fps = 0, violations = 0;
        for (CosmicCalculator.UseCaseReport u : rep.allUseCases()) {
            if (!u.measurable) continue;
            for (CosmicCalculator.FunctionalProcessReport f : u.functionalProcesses) if (f.totalCfp > 0) fps++;
        }
        for (UseCase u : model.allUseCases()) if (u.violation != null) violations++;
        String summary = "v8 replay (deduplica " + MovementDeduper.mode + "): " + rep.totalCfp + " CFP / " + fps + " FP; violazioni " + violations
                + "; frasi con risposta del run " + answered + ", da un altro use case (stessa frase) " + fromOtherUc + ", senza risposta " + unanswered;
        try (PrintWriter pw = new PrintWriter(new File(outDir, "replay.md"), "UTF-8")) {
            pw.println(summary);
        }
        System.out.println(summary);
    }

    /** Testo della riga "Include ..." del documento per il frammento {@code f} nel chiamante (cosi' il motore la riconosce). */
    static String includeRowText(UseCaseChunk caller, String f) {
        if (caller != null) {
            for (StepRow r : caller.stepRows()) {
                String t = UseCaseChunk.includeTargetOf(r.text);
                if (t != null && norm(t).equals(f)) return r.text;
            }
        }
        return "Include " + f;
    }

    static void start(UseCaseChunk c) {
        current = c;
        if (!queue.containsKey(norm(c.id))) {
            List<Row> rows = rowsByUc.get(norm(c.id));
            queue.put(norm(c.id), rows == null ? new ArrayDeque<Row>() : new ArrayDeque<>(rows));
        }
    }

    /** Split di replay: le frasi del run per lo use case corrente (righe del CSV), altrimenti lo scenario originale. */
    static String[] split(String part) {
        List<Row> rows = current == null ? null : rowsByUc.get(norm(current.id));
        if (rows == null || rows.isEmpty()) return new String[]{part, part};
        StringBuilder sb = new StringBuilder();
        int n = 1;
        for (Row r : rows) sb.append(n++).append(".\t").append(r.text.replace('\n', ' ')).append('\n');
        return new String[]{sb.toString(), part};
    }

    static final Pattern TARGET = Pattern.compile("TARGET SENTENCE \\(line \\d+\\): ([^\\n]*)");

    /** LLM di replay: il movimento che il run ha dato alla stessa frase. */
    static String llm(String system, String user) {
        Matcher m = TARGET.matcher(user);
        String target = m.find() ? m.group(1).trim() : "";
        String k = key(target);
        String ucKey = current == null ? "" : norm(current.id);
        if (!containers.contains(ucKey)) {
            Deque<Row> q = queue.get(ucKey);
            if (q != null) {
                for (Row r : q) {
                    String rk = key(r.text);
                    // v8.0 (P-7.5.6): il motore separa ora la cella dell'attore che lo Split aveva incollato alla frase ("System The system ...")
                    if (rk.equals(k) || (!k.isEmpty() && rk.endsWith(" " + k))) {
                        q.remove(r);
                        answered++;
                        return mv(r);
                    }
                }
            }
        }
        List<Row> other = globalByText.get(k);
        if (other != null && !other.isEmpty()) {
            fromOtherUc++;
            return mv(other.get(0));
        }
        if (current != null && rowsByUc.containsKey(ucKey) && !containers.contains(ucKey)) answered++;
        else unanswered++;
        return "{\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}";
    }

    static String mv(Row r) {
        return "{\"functionalUser\": " + q(blank(r.fu)) + ", \"dataMovementType\": " + q(r.dm) + ", \"dataGroup\": " + q(blank(r.dg))
                + ", \"objectOfInterest\": " + q(blank(r.ooi)) + "}";
    }

    static String blank(String s) { return s == null || s.trim().isEmpty() ? null : s.trim(); }

    static String q(String s) { return s == null ? "null" : "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    static String key(String s) {
        return s == null ? "" : UseCaseChunk.normalizeDashes(s).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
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
