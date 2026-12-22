package com.cosmic.vpplugin.report;

import com.cosmic.vpplugin.document.LmStudioStructureClient;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v10.1.4 - Scheda di strategia della misura (COSMIC MM v5.0, Part 1 RULE 26 e Part 2 cap. 2): la compila il misuratore, si salva nel
 * progetto ed esce nel foglio "Strategia" dell'xlsx. Il plugin non inventa nulla: un campo vuoto resta vuoto.
 */
public final class Strategy {

    /** Chiavi salvate, nell'ordine della scheda; le etichette sono nel bundle ({@code strategy.<chiave>}). */
    public static final java.util.List<String> FIELDS = java.util.List.of("software", "purpose", "scope", "functionalUsers", "layer",
            "granularity", "assumptions", "measurer", "organization");

    /** Le voci che COSMIC MM Part 1, RULE 26 (a-c) vuole nella documentazione di una misura. */
    public static final java.util.List<String> MANDATORY = java.util.List.of("software", "purpose", "scope", "functionalUsers");

    public static String label(String key) {
        return Msg.get("strategy." + key);
    }

    private final Map<String, String> values = new LinkedHashMap<>();

    public String get(String key) {
        String v = values.get(key);
        return v == null ? "" : v;
    }

    public void set(String key, String value) {
        if (!FIELDS.contains(key)) throw new IllegalArgumentException("campo sconosciuto: " + key);
        if (value == null || value.trim().isEmpty()) values.remove(key); else values.put(key, value.trim());
    }

    public boolean isEmpty() { return values.isEmpty(); }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{");
        for (Map.Entry<String, String> e : values.entrySet()) {
            sb.append(sb.length() == 1 ? "" : ",").append(LmStudioStructureClient.quote(e.getKey())).append(':')
              .append(LmStudioStructureClient.quote(e.getValue()));
        }
        return sb.append('}').toString();
    }

    public static Strategy fromJson(String json) {
        Strategy s = new Strategy();
        if (json == null || json.isEmpty()) return s;
        Object o = MiniJsonParser.parse(json);
        if (o instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                if (FIELDS.contains(String.valueOf(e.getKey()))) s.set(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        return s;
    }
}
