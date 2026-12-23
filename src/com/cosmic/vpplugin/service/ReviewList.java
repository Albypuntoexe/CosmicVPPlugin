package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.document.StructureRecord;
import com.cosmic.vpplugin.document.StructureResult;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Che cosa resta da rivedere a chi misura: use case e frasi senza misura, processi fuori regola, segnalazioni sul documento. L'ordine e' la
 * gravita' (scelta di progetto): prima cio' che puo' cambiare i CFP, poi le relazioni, poi come e' scritto il documento. Java puro.
 */
public final class ReviewList {

    public enum Severity { HIGH, MEDIUM, LOW }

    /** Segnalazioni che possono togliere righe alla misura. */
    private static final Set<String> AFFECT_MEASURE = new HashSet<>(Arrays.asList("PASSO2_FALLITO", "USE_CASE_NON_LETTO", "RIGHE_NON_RECUPERATE",
            "TESTO_NON_COPERTO", "RIGA_NUMERATA_NON_RIPORTATA", "TITOLO_SENZA_USE_CASE"));
    /** Segnalazioni su come sono scritti id e nomi. */
    private static final Set<String> WRITING = new HashSet<>(Arrays.asList("ID_SCRITTO_DIVERSAMENTE", "ID_DIVERSO", "NOME_DIVERSO", "ID_ASSENTE",
            "NOME_COME_AREA", "ESCLUSA_U6", "ID_NON_TROVATO", "NOME_NON_TROVATO"));

    public static final class Item {
        /** Riconosce la voce fra un'apertura e l'altra: senza a capo. */
        public final String key;
        public final Severity severity;
        public final String title, text, advice;
        /** Lo use case a cui si riferisce; "" se riguarda tutto il documento. */
        public final String useCase;
        /** Il processo e il passo, se la voce e' una riga della misura; altrimenti null e 0. */
        public final String process;
        public final int step;
        public final boolean resolved;

        private Item(String key, Severity severity, String title, String useCase, String text, String advice, String process, int step,
                     Set<String> resolved) {
            this.key = key.replaceAll("\\s+", " ").trim();
            this.severity = severity;
            this.title = title;
            this.useCase = useCase == null ? "" : useCase;
            this.text = text == null ? "" : text;
            this.advice = advice;
            this.process = process;
            this.step = step;
            this.resolved = resolved.contains(this.key);
        }
    }

    private ReviewList() { }

    /**
     * @param structure la lettura del documento; null se il modello non viene da un documento
     * @param resolved  le chiavi delle voci che l'utente ha segnato come risolte
     */
    public static List<Item> build(CosmicJsonModel model, CosmicReport report, StructureRecord structure, Set<String> resolved) {
        List<Item> out = new ArrayList<>();
        if (model == null || report == null) return out;
        Map<String, UseCaseReport> reports = new LinkedHashMap<>();
        for (UseCaseReport r : report.allUseCases()) reports.put(r.id, r);
        for (UseCase uc : model.allUseCases()) {
            UseCaseReport r = reports.get(uc.id);
            if (r == null || !r.measurable || !uc.isMeasurable() || r.composite) continue;
            if (r.totalCfp == 0) {
                out.add(new Item("uc|" + uc.id, Severity.HIGH, Msg.get("review.useCase"), uc.id, uc.name, Msg.get("review.useCase.fix"), null, 0, resolved));
                continue;
            }
            for (FunctionalProcess fp : uc.functionalProcesses) {
                for (SubProcess sp : fp.subProcesses) {
                    if (sp.unmeasured) out.add(new Item("row|" + uc.id + "|" + fp.fpId + "|" + sp.step + "|" + sp.description, Severity.HIGH,
                            Msg.get("review.sentence"), uc.id, sp.description, Msg.get("review.sentence.fix"), fp.fpId, sp.step, resolved));
                }
            }
            if (uc.violation != null && !uc.violation.trim().isEmpty()) {
                out.add(new Item("rule|" + uc.id, Severity.HIGH, Msg.get("review.rule"), uc.id, uc.violation, Msg.get("review.rule.fix"), null, 0, resolved));
            }
        }
        if (structure != null) {
            for (StructureResult.Finding f : structure.findings) {
                if (!f.forUser()) continue;
                Severity s = AFFECT_MEASURE.contains(f.code) ? Severity.HIGH : WRITING.contains(f.code) ? Severity.LOW : Severity.MEDIUM;
                String prefix = "[" + f.useCase + "] ";
                out.add(new Item("doc|" + f.code + "|" + f.useCase + "|" + f.message, s, f.title(), f.useCase,
                        f.message.startsWith(prefix) ? f.message.substring(prefix.length()) : f.message, f.suggestion(), null, 0, resolved));
            }
        }
        out.sort(Comparator.comparing((Item i) -> i.severity));          // stabile: dentro la stessa gravita' resta l'ordine del documento
        return out;
    }

    public static int open(List<Item> items) {
        int n = 0;
        for (Item i : items) if (!i.resolved) n++;
        return n;
    }
}
