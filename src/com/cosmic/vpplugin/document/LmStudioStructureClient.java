package com.cosmic.vpplugin.document;

import com.cosmic.vpplugin.json.MiniJsonParser;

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
        public TransportException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Default del componente: LM Studio locale, gpt-oss-20b, ragionamento "medium", 30 minuti per chiamata. */
    public static LmStudioStructureClient defaults() {
        return new LmStudioStructureClient("http://127.0.0.1:1234/v1/chat/completions", "openai/gpt-oss-20b", "medium", 1800);
    }

    public String requestBody(String system, String user, String schemaJson, int maxTokens) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"model\":").append(quote(model))
          .append(",\"temperature\":0,\"stream\":false,\"max_tokens\":").append(maxTokens)
          .append(",\"reasoning_effort\":").append(quote(reasoning))
          .append(",\"messages\":[{\"role\":\"system\",\"content\":").append(quote(system))
          .append("},{\"role\":\"user\",\"content\":").append(quote(user)).append("}]")
          .append(",\"response_format\":{\"type\":\"json_schema\",\"json_schema\":{\"name\":\"out\",\"strict\":true,\"schema\":")
          .append(schemaJson).append("}}}");
        return sb.toString();
    }

    @Override
    public Reply call(String system, String user, String schemaJson, int maxTokens, String tag) throws Exception {
        String body = requestBody(system, user, schemaJson, maxTokens);
        HttpRequest.Builder rb = HttpRequest.newBuilder().uri(URI.create(endpoint)).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (apiKey != null) rb.header("Authorization", "Bearer " + apiKey);            // mai scritta nei log
        HttpRequest req = rb.build();
        long t0 = System.nanoTime();
        HttpResponse<String> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new TransportException(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()), e);
        }
        double secs = (System.nanoTime() - t0) / 1e9;
        if (resp.statusCode() / 100 != 2) {
            String b = resp.body() == null ? "" : resp.body();
            String m = "HTTP " + resp.statusCode() + ": " + (b.length() > 500 ? b.substring(0, 500) : b);
            if (resp.statusCode() >= 500 || resp.statusCode() == 408 || resp.statusCode() == 429) throw new TransportException(m, null);
            throw new IOException(m);
        }
        return parseReply(resp.body(), secs);
    }

    /** Estrae contenuto, finish_reason e token da una risposta chat.completion (anche registrata su disco). */
    @SuppressWarnings("unchecked")
    public static Reply parseReply(String raw, double secs) throws IOException {
        Object parsed;
        try {
            parsed = MiniJsonParser.parse(raw);
        } catch (RuntimeException e) {
            throw new IOException("risposta non JSON: " + abbreviate(raw));
        }
        if (!(parsed instanceof Map)) throw new IOException("risposta inattesa: " + abbreviate(raw));
        Map<String, Object> root = (Map<String, Object>) parsed;
        if (root.get("error") != null) throw new IOException("errore dal server: " + abbreviate(String.valueOf(root.get("error"))));
        Object choices = root.get("choices");
        if (!(choices instanceof List) || ((List<Object>) choices).isEmpty()) throw new IOException("risposta senza 'choices'");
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
