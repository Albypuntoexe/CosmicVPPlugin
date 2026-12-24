package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.document.StructureRecord;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Quanto della misura e' passato da chi misura, e con quale etichetta si scrive (SPECIFICA C10). L'etichetta ISO/IEC 19761 (RULE 25) spetta
 * a un processo rivisto, che rispetta il minimo COSMIC e il cui use case non ha punti aperti; al totale, se vale per tutti i processi e
 * nessuno use case dell'ambito e' senza misura. Java puro.
 */
public final class ReviewStatus {

    public int processes, reviewed, corrected, added, removed;
    private int labelled, missing;
    private final Set<FunctionalProcess> iso = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<SubProcess, String> confirmed = new IdentityHashMap<>();

    public static ReviewStatus of(CosmicJsonModel model, CosmicReport report, StructureRecord structure, Set<String> resolved) {
        ReviewStatus s = new ReviewStatus();
        if (model == null || report == null) return s;
        Set<String> open = new HashSet<>();
        for (ReviewList.Item i : ReviewList.build(model, report, structure, resolved)) if (!i.resolved) open.add(i.useCase);
        for (UseCase uc : model.allUseCases()) {
            UseCaseReport r = report.findUseCase(uc.id);
            if (r == null || !uc.isMeasurable() || !r.measurable) continue;
            if (r.totalCfp == 0) s.missing++;
            for (FunctionalProcess fp : uc.functionalProcesses) {
                for (SubProcess sp : fp.subProcesses) {
                    if (sp.added) s.added++;
                    else if (removed(sp)) s.removed++;
                    else if (sp.manuallyEdited) s.corrected++;
                }
                for (ConformityCheck.Repeat rep : ConformityCheck.repeats(fp)) {
                    if (resolved.contains(ReviewList.keyOf(rep.key(uc.id, fp)))) {
                        for (SubProcess sp : rep.rows) s.confirmed.put(sp, Msg.get("review.repeat.confirmed"));
                    }
                }
                FunctionalProcessReport f = null;
                for (FunctionalProcessReport x : r.functionalProcesses) if (x.fpId != null && x.fpId.equals(fp.fpId)) f = x;
                if (f == null || f.totalCfp == 0) continue;
                s.processes++;
                if (fp.reviewed == null) continue;
                s.reviewed++;
                if (f.warning == null && f.unknownMovementTypes.isEmpty() && !open.contains(uc.id)) s.iso.add(fp);
            }
        }
        s.labelled = s.iso.size();
        return s;
    }

    /** Un movimento dell'LLM che chi misura ha tolto: resta la frase. */
    public static boolean removed(SubProcess sp) {
        return sp.proposed != null && !sp.proposed[0].isEmpty() && (sp.dataMovementType == null || sp.dataMovementType.trim().isEmpty());
    }

    /** Tutta la misura e' rivista e conforme. */
    public boolean complete() { return processes > 0 && labelled == processes && missing == 0; }

    /** La dimensione con la sua etichetta: "359 CFP (v5.0)", oppure con quella ISO. */
    public String size(int cfp) { return Msg.get(complete() ? "size.iso" : "size.version", cfp); }

    public String size(FunctionalProcess fp, int cfp) {
        return iso.contains(fp) ? Msg.get("size.iso", cfp) : Msg.get("size.version", cfp) + ", " + Msg.get(fp.reviewed == null ? "size.estimate" : "size.open");
    }

    /** La riga del report: la dimensione e quanto e' stata rivista. */
    public String described(int cfp) {
        String s = size(cfp) + ", " + Msg.get(complete() ? "size.reviewed" : reviewed == 0 ? "size.notReviewed" : "size.partly", reviewed, processes);
        return corrected + added + removed == 0 ? s : s + "; " + Msg.get("size.changes", corrected, added, removed);
    }

    /** Che cosa ha fatto chi misura su questa riga; "" se niente. */
    public static String action(SubProcess sp) {
        return sp.added ? Msg.get("trace.added") : removed(sp) ? Msg.get("trace.removed") : sp.manuallyEdited ? Msg.get("trace.corrected") : "";
    }

    /** "Entry, Customer data, Customer, Clerk" come li aveva dati l'LLM; "" se la riga non e' stata corretta. */
    public static String proposal(SubProcess sp) {
        if (sp.proposed == null) return "";
        StringBuilder sb = new StringBuilder(CosmicCsvExporter.movementWord(sp.proposed[0]));
        for (int i = 1; i < sp.proposed.length; i++) if (!sp.proposed[i].isEmpty()) sb.append(", ").append(sp.proposed[i]);
        return sb.toString();
    }

    /** Il motivo scritto per un movimento aggiunto, o la conferma di uno ripetuto; "" se non c'e'. */
    public String reason(SubProcess sp) {
        String c = confirmed.get(sp);
        return sp.reason != null && !sp.reason.isEmpty() ? sp.reason + (c == null ? "" : ". " + c) : c == null ? "" : c;
    }
}
