package com.cosmic.vpplugin.document;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.llm.RetryPolicy;
import com.cosmic.vpplugin.llm.ServerDialect;
import com.cosmic.vpplugin.llm.ServerDialect.Field;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Fase 1 (2026-12-16) - Client dell'endpoint OpenAI-compatibile di LM Studio per la lettura della struttura. Configurazione scelta sui test della
 * pre-analisi (P-9.4.10, {@code PREANALISI_REFACTORING_2026-12-16.md} par. 6.1): {@code reasoning_effort} "medium" ("low" restituisce un elenco
 * vuoto sui documenti lunghi, "high" esaurisce i token), {@code temperature} 0 (a 1 gli ID diventano instabili), {@code response_format} con
 * {@code json_schema} strict (senza, il formato salta 5 volte su 14). Non e' il client della misura e non ne cambia i parametri.
 */
public final class LmStudioStructureClient implements StructureLlm {

    private final String endpoint;
    private final String model;
    private final String reasoning;
    private final Duration timeout;
    private final String apiKey;
    private final HttpClient http;

    public LmStudioStructureClient(String endpoint, String model, String reasoning, int timeoutSeconds) {
        this(endpoint, model, reasoning, timeoutSeconds, null);
    }

    /** v10.0 - Con la chiave API della tab Impostazioni (null o vuota = nessuna intestazione), come il client della misura. */
    public LmStudioStructureClient(String endpoint, String model, String reasoning, int timeoutSeconds, String apiKey) {
        this(endpoint, model, reasoning, timeoutSeconds, apiKey, null);
    }

    /** v10.1.4 - Con il proxy delle impostazioni (null = quello di Java, cioe' di sistema). */
    public LmStudioStructureClient(String endpoint, String model, String reasoning, int timeoutSeconds, String apiKey,
                                   java.net.ProxySelector proxy) {
        this.endpoint = endpoint;
        this.model = model;
        this.reasoning = reasoning;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.apiKey = apiKey == null || apiKey.trim().isEmpty() ? null : apiKey.trim();
        HttpClient.Builder b = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).version(HttpClient.Version.HTTP_1_1);
        if (proxy != null) b.proxy(proxy);
        this.http = b.build();
    }

    /** v10.1.4 - Errore di trasporto o del server (rete, timeout, 408, 429, 5xx): la stessa richiesta si puo' ritentare. */
    public static final class TransportException extends IOException {
        private static final long serialVersionUID = 1L;
        /** 0 = nessuna risposta HTTP. */
        public final int status;
        /** L'intestazione Retry-After della risposta, null se manca. */
        public final String retryAfter;

        public TransportException(String message, Throwable cause) {
            this(message, cause, 0, null);
        }

        public TransportException(String message, Throwable cause, int status, String retryAfter) {
            super(message, cause);
            this.status = status;
            this.retryAfter = retryAfter;
        }
    }

    /** Default del componente: LM Studio locale, gpt-oss-20b, ragionamento "medium", 30 minuti per chiamata. */
    public static LmStudioStructureClient defaults() {
        return new LmStudioStructureClient("http://127.0.0.1:1234/v1/chat/completions", "openai/gpt-oss-20b", "medium", 1800);
    }

    /** La richiesta per un server che accetta tutto e' sempre la stessa, byte per byte (le chiamate registrate dei test la cercano cosi'). */
    public String requestBody(String system, String user, String schemaJson, int maxTokens) {
        ServerDialect d = ServerDialect.of(endpoint, model);
        boolean schema = d.accepts(Field.JSON_SCHEMA);
        String limit = d.tokenLimitField();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"model\":").append(quote(model));
        if (d.accepts(Field.TEMPERATURE)) sb.append(",\"temperature\":0");
        sb.append(",\"stream\":false");
        if (limit != null) sb.append(",\"").append(limit).append("\":").append(maxTokens);
        if (d.accepts(Field.REASONING)) sb.append(",\"reasoning_effort\":").append(quote(reasoning));
        sb.append(",\"messages\":[{\"role\":\"system\",\"content\":").append(quote(schema ? system
                  : system + "\n\nAnswer with a single JSON object and nothing else. It must follow this JSON schema:\n" + schemaJson))
          .append("},{\"role\":\"user\",\"content\":").append(quote(user)).append("}]");
        if (schema) {
            sb.append(",\"response_format\":{\"type\":\"json_schema\",\"json_schema\":{\"name\":\"out\",\"strict\":true,\"schema\":")
              .append(schemaJson).append("}}");
        }
        return sb.append('}').toString();
    }

    @Override
    public Reply call(String system, String user, String schemaJson, int maxTokens, String tag) throws Exception {
        ServerDialect dialect = ServerDialect.of(endpoint, model);
        long t0 = System.nanoTime();
        while (true) {
            String body = requestBody(system, user, schemaJson, maxTokens);
            HttpRequest.Builder rb = HttpRequest.newBuilder().uri(URI.create(endpoint)).timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (apiKey != null) rb.header("Authorization", "Bearer " + apiKey);            // mai scritta nei log
            HttpResponse<String> resp;
            try {
                resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new TransportException(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()), e);
            }
            int status = resp.statusCode();
            if (status / 100 == 2) {
                Reply reply = parseReply(resp.body(), (System.nanoTime() - t0) / 1e9);
                return dialect.accepts(Field.JSON_SCHEMA) ? reply : new Reply(jsonOnly(reply.content), reply.finishReason, reply.promptTokens,
                        reply.completionTokens, reply.reasoningTokens, reply.seconds, reply.raw);
            }
            if (dialect.learn(status, resp.body(), body, onRefused)) continue;       // il server non accetta un campo: si ripete senza
            String b = resp.body() == null ? "" : resp.body();
            String m = "HTTP " + status + ": " + (b.length() > 500 ? b.substring(0, 500) : b);
            if (RetryPolicy.temporary(status, b)) {
                throw new TransportException(m, null, status, resp.headers().firstValue("Retry-After").orElse(null));
            }
            throw new IOException(m + RetryPolicy.hint(status, b));
        }
    }

    private volatile java.util.function.Consumer<Field> onRefused = f -> { };

    /** Avvisato quando il server rifiuta un campo e la richiesta si ripete senza. */
    public LmStudioStructureClient onRefused(java.util.function.Consumer<Field> listener) {
        onRefused = listener;
        return this;
    }

    /** Senza schema il modello puo' scrivere altro intorno al JSON (ragionamento, ```): si tiene l'oggetto. */
    static String jsonOnly(String content) {
        String t = content.replaceAll("(?s)<think>.*?</think>", "");
        int a = t.indexOf('{'), b = t.lastIndexOf('}');
        return a >= 0 && b > a ? t.substring(a, b + 1) : t;
    }

    /** Estrae contenuto, finish_reason e token da una risposta chat.completion (anche registrata su disco). */
    @SuppressWarnings("unchecked")
    public static Reply parseReply(String raw, double secs) throws IOException {
        Object parsed;
        try {
            parsed = MiniJsonParser.parse(raw);
        } catch (RuntimeException e) {
            throw new IOException(Msg.get("llm.notJson", abbreviate(raw)));
        }
        if (!(parsed instanceof Map)) throw new IOException(Msg.get("llm.unexpected", abbreviate(raw)));
        Map<String, Object> root = (Map<String, Object>) parsed;
        if (root.get("error") != null) throw new IOException(Msg.get("llm.serverError", abbreviate(String.valueOf(root.get("error")))));
        Object choices = root.get("choices");
        if (!(choices instanceof List) || ((List<Object>) choices).isEmpty()) throw new IOException(Msg.get("llm.noChoices"));
        Map<String, Object> first = (Map<String, Object>) ((List<Object>) choices).get(0);
        Map<String, Object> message = first.get("message") instanceof Map ? (Map<String, Object>) first.get("message") : null;
        String content = message == null || message.get("content") == null ? "" : String.valueOf(message.get("content"));
        String finish = first.get("finish_reason") == null ? null : String.valueOf(first.get("finish_reason"));
        int pt = 0, ct = 0, rt = 0;
        if (root.get("usage") instanceof Map) {
            Map<String, Object> u = (Map<String, Object>) root.get("usage");
            pt = num(u.get("prompt_tokens"));
            ct = num(u.get("completion_tokens"));
            if (u.get("completion_tokens_details") instanceof Map) {
                rt = num(((Map<String, Object>) u.get("completion_tokens_details")).get("reasoning_tokens"));
            }
        }
        return new Reply(content, finish, pt, ct, rt, secs, raw);
    }

    private static int num(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    private static String abbreviate(String s) {
        return s == null ? "null" : (s.length() > 300 ? s.substring(0, 300) + "..." : s);
    }

    /** Stringa JSON con le sequenze di escape obbligatorie. */
    public static String quote(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
