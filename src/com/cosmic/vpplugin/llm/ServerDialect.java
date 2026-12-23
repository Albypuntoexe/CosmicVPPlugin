package com.cosmic.vpplugin.llm;

import com.cosmic.vpplugin.json.MiniJsonParser;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Quali parametri accetta il server scelto dall'utente. L'API OpenAI e' lo standard di fatto, ma non tutti i server e i modelli accettano
 * gli stessi campi (alcuni vogliono "max_completion_tokens", altri solo la temperatura predefinita, altri non conoscono gli schemi JSON).
 * Si parte sempre con la richiesta completa; se il server la rifiuta nominando un campo, quel campo si toglie e la richiesta si ripete.
 * Cio' che si impara vale per la coppia indirizzo + modello finche' VP resta aperto. Con un server che accetta tutto la richiesta non
 * cambia di un byte.
 */
public final class ServerDialect {

    public enum Field {
        MAX_TOKENS("max_tokens"),
        /** Il nome nuovo di max_tokens; se e' rifiutato anche questo, il limite non si manda. */
        MAX_COMPLETION_TOKENS("max_completion_tokens"),
        TEMPERATURE("temperature"),
        REASONING("reasoning_effort"),
        JSON_SCHEMA("response_format");

        public final String json;

        Field(String json) {
            this.json = json;
        }
    }

    private static final Map<String, ServerDialect> KNOWN = new ConcurrentHashMap<>();

    private final Set<Field> refused = EnumSet.noneOf(Field.class);

    private ServerDialect() { }

    public static ServerDialect of(String endpoint, String model) {
        return KNOWN.computeIfAbsent(endpoint + " " + model, k -> new ServerDialect());
    }

    public synchronized boolean accepts(Field f) {
        return !refused.contains(f);
    }

    /** Il campo per il limite di token (senza valore), o null se non si puo' mandare. */
    public String tokenLimitField() {
        return accepts(Field.MAX_TOKENS) ? Field.MAX_TOKENS.json
                : accepts(Field.MAX_COMPLETION_TOKENS) ? Field.MAX_COMPLETION_TOKENS.json : null;
    }

    /**
     * Il server ha rifiutato {@code request}: per colpa di un campo che si puo' togliere?
     *
     * @param onNew avvisato la prima volta che un campo risulta rifiutato
     * @return true se la richiesta va ricostruita e ripetuta (anche quando il campo l'ha gia' scoperto un'altra richiesta in parallelo)
     */
    public synchronized boolean learn(int status, String errorBody, String request, Consumer<Field> onNew) {
        if (status != 400 && status != 422) return false;
        String text = errorBody == null ? "" : errorBody.toLowerCase(Locale.ROOT);
        String param = parameterOf(errorBody);
        for (Field f : Field.values()) {
            if (!request.contains("\"" + f.json + "\":") || !(param.isEmpty() ? blamed(f, text) : named(f, param))) continue;
            if (refused.add(f)) onNew.accept(f);
            return true;
        }
        return false;
    }

    private static boolean named(Field f, String param) {
        if (tokenLimit(f)) return param.equals(Field.MAX_TOKENS.json) || param.equals(Field.MAX_COMPLETION_TOKENS.json);
        if (f == Field.REASONING) return param.startsWith("reasoning");
        return param.startsWith(f.json);
    }

    private static boolean blamed(Field f, String text) {
        if (tokenLimit(f)) return text.contains(Field.MAX_TOKENS.json) || text.contains(Field.MAX_COMPLETION_TOKENS.json);
        boolean mentioned = f == Field.JSON_SCHEMA
                ? text.contains("response_format") || text.contains("json_schema") || text.contains("structured output")
                || text.contains("grammar")         // LM Studio traduce lo schema in una grammatica, che con alcuni modelli non parte (P-10.1.59)
                : f == Field.REASONING ? text.contains("reasoning") : text.contains(f.json);
        return mentioned && text.matches("(?s).*(unsupported|not support|unrecognized|unknown|unexpected|not permitted|not allowed|extra (inputs|fields)"
                + "|only the default|invalid).*");
    }

    private static boolean tokenLimit(Field f) {
        return f == Field.MAX_TOKENS || f == Field.MAX_COMPLETION_TOKENS;
    }

    /** {@code error.param} nel formato di OpenAI; "" se manca. */
    private static String parameterOf(String errorBody) {
        try {
            Object root = MiniJsonParser.parse(errorBody);
            Object error = root instanceof Map ? ((Map<?, ?>) root).get("error") : null;
            Object param = error instanceof Map ? ((Map<?, ?>) error).get("param") : null;
            return param == null ? "" : String.valueOf(param).toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Per i test. */
    public static void forgetAll() {
        KNOWN.clear();
    }
}
