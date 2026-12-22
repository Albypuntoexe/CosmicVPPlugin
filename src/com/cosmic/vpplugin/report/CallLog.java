package com.cosmic.vpplugin.report;

import com.cosmic.vpplugin.json.MiniJsonParser;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * v10.1.4 (P-10.1.22) - Le chiamate all'LLM dell'ultima analisi, in memoria: richiesta e risposta grezze (per il pacchetto di diagnosi),
 * token sommati dal campo "usage" e impronte dei prompt di sistema per il manifest. La chiave API sta nelle intestazioni, non qui.
 * Con la registrazione disattivata restano i conteggi, non i testi.
 */
public final class CallLog {

    public static final class Call {
        public final String kind;
        /** Percorso della richiesta (es. /v1/chat/completions): con il corpo forma la chiave di {@code proxy.py}. */
        public final String path;
        public final String request;
        public final int status;
        public final String response;
        public final long millis;
        public final long promptTokens;
        public final long completionTokens;

        Call(String kind, String path, String request, int status, String response, long millis, long promptTokens, long completionTokens) {
            this.kind = kind;
            this.path = path;
            this.request = request;
            this.status = status;
            this.response = response;
            this.millis = millis;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
        }
    }

    private final List<Call> calls = new ArrayList<>();
    private final Map<String, Integer> kinds = new LinkedHashMap<>();
    private final Set<String> promptHashes = new TreeSet<>();
    private boolean recording = true;
    private int count;
    private long promptTokens;
    private long completionTokens;

    /** Nuova analisi: si riparte da zero, con o senza la registrazione dei testi. */
    public synchronized void clear(boolean keepBodies) {
        calls.clear();
        kinds.clear();
        promptHashes.clear();
        recording = keepBodies;
        count = 0;
        promptTokens = 0;
        completionTokens = 0;
    }

    /** @return la chiamata con i suoi token (per il log dettagliato), registrata o no */
    public synchronized Call add(String kind, String path, String request, int status, String response, long millis) {
        long in = 0, out = 0;
        try {
            Object rq = MiniJsonParser.parse(request);
            Object messages = rq instanceof Map ? ((Map<?, ?>) rq).get("messages") : null;
            if (messages instanceof List && !((List<?>) messages).isEmpty() && ((List<?>) messages).get(0) instanceof Map) {
                Object system = ((Map<?, ?>) ((List<?>) messages).get(0)).get("content");
                if (system != null) promptHashes.add(sha(String.valueOf(system)));
            }
            Object rs = response == null ? null : MiniJsonParser.parse(response);
            Object usage = rs instanceof Map ? ((Map<?, ?>) rs).get("usage") : null;
            if (usage instanceof Map) {
                in = number(((Map<?, ?>) usage).get("prompt_tokens"));
                out = number(((Map<?, ?>) usage).get("completion_tokens"));
            }
        } catch (RuntimeException ignored) { /* corpo non JSON: la chiamata si conta, senza token */ }
        promptTokens += in;
        completionTokens += out;
        count++;
        kinds.merge(kind, 1, Integer::sum);
        Call call = new Call(kind, path, request, status, response, millis, in, out);
        if (recording) calls.add(call);
        return call;
    }

    private static long number(Object o) { return o instanceof Number ? ((Number) o).longValue() : 0; }

    /** Le chiamate registrate (vuoto con la registrazione disattivata). */
    public synchronized List<Call> calls() { return new ArrayList<>(calls); }
    public synchronized int size() { return count; }
    public synchronized long promptTokens() { return promptTokens; }
    public synchronized long completionTokens() { return completionTokens; }

    /** Un'impronta sola per l'insieme dei prompt di sistema usati: cambia se cambia un prompt. */
    public synchronized String promptsFingerprint() {
        return promptHashes.isEmpty() ? "" : sha(String.join(",", promptHashes));
    }

    public static String sha(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 8; i++) b.append(String.format("%02x", d[i]));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Per il manifest: chiamate per tipo. */
    public synchronized Map<String, Integer> byKind() {
        return new LinkedHashMap<>(kinds);
    }
}
