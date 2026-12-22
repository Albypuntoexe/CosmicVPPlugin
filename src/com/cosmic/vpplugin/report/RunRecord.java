package com.cosmic.vpplugin.report;

import com.cosmic.vpplugin.document.LmStudioStructureClient;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v10.1.4 - Una misura eseguita: il manifest (versione, modello, parametri, impronte, durata, token) e i movimenti di ogni processo,
 * SENZA il testo del documento (solo tipo, gruppo di dati e oggetto). Nel progetto restano le ultime {@link #KEPT}: la misura delle
 * modifiche (S8) le confronta.
 */
public final class RunRecord {

    public static final int KEPT = 5;

    /** Manifest: etichetta -> valore, nell'ordine in cui va scritto. */
    public final Map<String, String> manifest = new LinkedHashMap<>();
    /** "idUC|idFP" -> movimenti "tipo|gruppo di dati|oggetto di interesse" (i duplicati restano: contano le righe). */
    public final Map<String, List<String>> measures = new LinkedHashMap<>();
    public int totalCfp;

    public void takeMeasures(CosmicJsonModel model, int cfp) {
        measures.clear();
        totalCfp = cfp;
        for (UseCase uc : model.allUseCases()) {
            if (!uc.isMeasurable()) continue;
            for (FunctionalProcess fp : uc.functionalProcesses) {
                List<String> mv = new ArrayList<>();
                for (SubProcess sp : fp.subProcesses) {
                    if (sp.dataMovementType == null || sp.dataMovementType.trim().isEmpty()) continue;
                    mv.add(sp.dataMovementType + "|" + nz(sp.dataGroup) + "|" + nz(sp.objectOfInterest));
                }
                measures.put(uc.id + "|" + fp.fpId, mv);
            }
        }
    }

    private static String nz(String s) { return s == null ? "" : s; }

    public static String toJson(List<RunRecord> runs) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < runs.size(); i++) {
            RunRecord r = runs.get(i);
            sb.append(i == 0 ? "" : ",").append("{\"totalCfp\":").append(r.totalCfp).append(",\"manifest\":{");
            int k = 0;
            for (Map.Entry<String, String> e : r.manifest.entrySet()) {
                sb.append(k++ == 0 ? "" : ",").append(q(e.getKey())).append(':').append(q(e.getValue()));
            }
            sb.append("},\"measures\":{");
            k = 0;
            for (Map.Entry<String, List<String>> e : r.measures.entrySet()) {
                sb.append(k++ == 0 ? "" : ",").append(q(e.getKey())).append(":[");
                for (int j = 0; j < e.getValue().size(); j++) sb.append(j == 0 ? "" : ",").append(q(e.getValue().get(j)));
                sb.append(']');
            }
            sb.append("}}");
        }
        return sb.append(']').toString();
    }

    public static List<RunRecord> fromJson(String json) {
        List<RunRecord> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        Object o = MiniJsonParser.parse(json);
        if (!(o instanceof List)) return out;
        for (Object x : (List<?>) o) {
            if (!(x instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) x;
            RunRecord r = new RunRecord();
            if (m.get("totalCfp") instanceof Number) r.totalCfp = ((Number) m.get("totalCfp")).intValue();
            if (m.get("manifest") instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) m.get("manifest")).entrySet()) {
                    r.manifest.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                }
            }
            if (m.get("measures") instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) m.get("measures")).entrySet()) {
                    List<String> mv = new ArrayList<>();
                    if (e.getValue() instanceof List) for (Object v : (List<?>) e.getValue()) mv.add(String.valueOf(v));
                    r.measures.put(String.valueOf(e.getKey()), mv);
                }
            }
            out.add(r);
        }
        return out;
    }

    private static String q(String s) { return LmStudioStructureClient.quote(s); }
}
