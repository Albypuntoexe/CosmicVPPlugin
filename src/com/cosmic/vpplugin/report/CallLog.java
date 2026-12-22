package com.cosmic.vpplugin.report;

import com.cosmic.vpplugin.json.MiniJsonParser;

import java.util.Map;

/** Quante richieste ha fatto l'analisi e quanti token ha usato (campo "usage" delle risposte): chi paga a consumo lo vuole sapere. */
public final class CallLog {

    private int count;
    private long promptTokens;
    private long completionTokens;

    public synchronized void clear() {
        count = 0;
        promptTokens = 0;
        completionTokens = 0;
    }

    /** Una richiesta andata al server; {@code response} e' il corpo della risposta. */
    public synchronized void add(String response) {
        count++;
        try {
            Object root = response == null ? null : MiniJsonParser.parse(response);
            Object usage = root instanceof Map ? ((Map<?, ?>) root).get("usage") : null;
            if (usage instanceof Map) {
                promptTokens += number(((Map<?, ?>) usage).get("prompt_tokens"));
                completionTokens += number(((Map<?, ?>) usage).get("completion_tokens"));
            }
        } catch (RuntimeException e) {
            // corpo non JSON: la richiesta si conta, senza token
        }
    }

    private static long number(Object o) { return o instanceof Number ? ((Number) o).longValue() : 0; }

    public synchronized int size() { return count; }
    public synchronized long promptTokens() { return promptTokens; }
    public synchronized long completionTokens() { return completionTokens; }
}
