package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lo scenario di uno use case come UN processo funzionale e il suo triggering event.
 *
 * <h3>v8.0 (G-1) - Nessuna segmentazione in piu' processi funzionali</h3>
 * Dalla v7.0 alla v7.5 questa classe chiedeva all'LLM i "triggering event" di uno use case e lo divideva in piu' FP (con validazione Java e
 * fusione dei processi incompleti). L'assioma "uno use case puo' contenere 1, 2 o piu' FP" veniva dalla traduzione di Gemini degli appunti
 * del professore ed e' smentito dalla misura esperta: nel ground truth nessuno use case e' diviso (FP3 Edit room details, FP57 Add services to
 * current room, FP58 Telephone bill, FP60 Room change sono un FP ciascuno), mentre e' vero il contrario (piu' use case confluiscono in un FP
 * tramite gli include, vedi {@link IncludedMovements}). [CosMet] par. 4.3: "each use case (including any included or extended use cases) was
 * analyzed as a single unit". La segmentazione e il suo prompt sono stati rimossi: resta la scelta del triggering event.
 */
public final class FpSegmenter {

    private FpSegmenter() { }

    /** Un processo funzionale: le righe dello scenario che gli appartengono. */
    public static final class Segment {
        /** Righe (MAIN SCENARIO + flussi alternativi/eccezioni) in ordine di documento. */
        public final List<StepRow> rows;
        /** Testo del triggering event: la prima riga del MAIN SCENARIO che non sia un richiamo (senza punto finale). */
        public final String triggeringEvent;

        Segment(List<StepRow> rows, String triggeringEvent) {
            this.rows = Collections.unmodifiableList(rows);
            this.triggeringEvent = triggeringEvent;
        }

        /** Le righe nel formato dello scenario del documento, con le intestazioni di sezione al posto giusto. */
        public List<String> toScenarioLines() {
            return renderLines(rows);
        }
    }

    /** v8.0 - Tutto lo scenario come un solo processo funzionale. */
    public static Segment wholeUseCase(List<StepRow> rows) {
        int first = firstMainIndex(rows);
        return new Segment(new ArrayList<>(rows), first < 0 ? null : triggerText(triggerRow(rows, first, rows.size())));
    }

    private static int firstMainIndex(List<StepRow> rows) {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).main) return i;
        return -1;
    }

    /**
     * v7.4 - La riga del triggering event a partire da {@code from}: la prima riga del MAIN SCENARIO che non sia il richiamo di un altro use
     * case ("Include UC-...", "executes UC-..."): un richiamo non e' un evento. Se non c'e', la riga {@code from}.
     */
    static StepRow triggerRow(List<StepRow> rows, int from, int to) {
        for (int i = from; i < to && i < rows.size(); i++) {
            StepRow r = rows.get(i);
            if (r.main && UseCaseChunk.includeTargetOf(r.text) == null && ScenarioExpander.executesTargetOf(r.text) == null) return r;
        }
        return rows.get(from);
    }

    private static String triggerText(StepRow r) {
        String t = r.text == null ? "" : r.text.trim();
        while (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    /** Righe -> righe di testo nel formato del documento, con l'intestazione di sezione quando cambia. */
    static List<String> renderLines(List<StepRow> rows) {
        List<String> lines = new ArrayList<>();
        String lastSection = null;
        for (StepRow r : rows) {
            String section = r.section == null ? "" : r.section;
            if (!section.equals(lastSection)) {
                if (!section.isEmpty()) lines.add(section);
                lastSection = section;
            }
            lines.add(r.toLine());
        }
        return lines;
    }
}
