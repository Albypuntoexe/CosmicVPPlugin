package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator.AreaReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.Locale;

/**
 * Che cosa l'Assistente sa prima della domanda: che plugin e', che cosa c'e' nelle schede, i dati del progetto. Niente regole di tono ne'
 * divieti: con quelli il modello rifiutava i saluti o non rispondeva affatto (P-10.1.95). Java puro.
 */
public final class AssistantPrompt {

    /** Limiti (caratteri) dei dati del progetto: la sezione delle aree e il totale con l'elenco degli use case. */
    private static final int AREAS_MAX_CHARS = 3500, MAX_CHARS = 9000, MAX_DETAILS = 3;

    private AssistantPrompt() { }

    /** @param model null se non c'e' ancora una misura */
    public static String system(CosmicJsonModel model, CosmicReport report, String question) {
        return Msg.get("assistant.system", context(model, report, question));
    }

    private static String context(CosmicJsonModel m, CosmicReport r, String question) {
        if (m == null || r == null || !m.hasUseCases()) return Msg.get("assistant.noModel");
        StringBuilder sb = new StringBuilder(Msg.get("assistant.project", m.projectName, r.areas.size(), m.useCaseCount(), r.totalCfp));
        sb.append("\n\n").append(Msg.get("assistant.areas")).append('\n');
        for (AreaReport a : r.areas) {
            if (sb.length() > AREAS_MAX_CHARS) { sb.append(Msg.get("assistant.cut")).append('\n'); break; }
            sb.append("- ").append(a.id).append(" | ").append(a.name == null || a.name.isEmpty() ? a.label : a.name)
              .append(" | ").append(a.useCases.size()).append(" | ").append(a.totalCfp).append(" CFP\n");
        }
        sb.append('\n').append(Msg.get("assistant.useCases")).append('\n');
        for (UseCase uc : m.allUseCases()) {
            if (sb.length() > MAX_CHARS) { sb.append(Msg.get("assistant.cut")).append('\n'); break; }
            sb.append("- [").append(uc.id).append("] ").append(uc.name).append(" | ").append(measure(r.findUseCase(uc.id)));
            if (uc.areaId != null) sb.append(" | ").append(uc.areaId);
            if (uc.violation != null) sb.append(" | ").append(Msg.get("struct.state.violation"));
            for (CosmicJsonModel.ExtendRelation e : uc.extendsList) sb.append(" | extend ").append(e.targetId);
            sb.append('\n');
        }
        String asked = question.toLowerCase(Locale.ROOT);
        int shown = 0;
        for (UseCase uc : m.allUseCases()) {
            boolean named = asked.contains(uc.id.toLowerCase(Locale.ROOT)) || uc.name.length() > 4 && asked.contains(uc.name.toLowerCase(Locale.ROOT));
            if (!named) continue;
            sb.append('\n').append(Msg.get("assistant.detail", uc.id, uc.name)).append('\n');
            for (FunctionalProcess fp : uc.functionalProcesses) {
                sb.append("  ").append(Msg.get("struct.col.event")).append(": ").append(fp.triggeringEvent).append('\n');
                for (SubProcess sp : fp.subProcesses) {
                    sb.append("  ").append(sp.step).append(". ").append(sp.description).append(" [").append(sp.dataMovementType == null ? "-" : sp.dataMovementType)
                      .append(" | ").append(sp.dataGroup).append(" | ").append(sp.objectOfInterest).append("]\n");
                }
            }
            if (uc.violation != null) sb.append("  ").append(uc.violation).append('\n');
            if (++shown >= MAX_DETAILS) break;
        }
        return sb.toString();
    }

    /** gpt-oss a volte scrive in testa alla risposta, in inglese e attaccata al resto, la nota che fa a se stesso (P-10.1.86). */
    private static final java.util.regex.Pattern NOTE = java.util.regex.Pattern.compile(
            "^(?:(?:We|User|The user) \\w+|I (?:must|should|need|can|could|will|have)|Need|Explain|Provide|Answer|Respond|Reply|Give)\\b[^\\n]{0,300}?[.!?:](?=[\\p{Lu}\\p{So}*])");

    static String withoutNotes(String reply) {
        java.util.regex.Matcher m = NOTE.matcher(reply == null ? "" : reply);
        return m.find() ? reply.substring(m.end()).trim() : reply;
    }

    /** "N CFP" solo per cio' che e' stato misurato; mai "0 CFP" per astratti, frammenti, contenitori o misure fallite. */
    static String measure(UseCaseReport r) {
        if (r == null) return Msg.get("struct.state.unmeasured");
        if (!r.measurable) return Msg.get("abstract".equals(r.role) ? "struct.state.abstract" : "out-of-scope".equals(r.role) ? "struct.state.outOfScope"
                : "struct.state.fragment");
        if (r.composite) return Msg.get("struct.state.container");
        return r.totalCfp > 0 ? r.totalCfp + " CFP" : Msg.get("struct.state.unmeasured");
    }
}
