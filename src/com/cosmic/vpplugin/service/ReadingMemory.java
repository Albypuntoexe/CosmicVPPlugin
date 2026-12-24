package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.LmStudioStructureClient;
import com.cosmic.vpplugin.document.StructureLlm;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.report.RunRecord;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Le risposte gia' avute durante la lettura di un documento, finche' non diventa la struttura del progetto. Una lettura interrotta riparte da
 * qui: le stesse richieste trovano la loro risposta e all'LLM si chiede solo il resto (P-10.1.94). Vale per un documento e un modello. Java puro.
 */
final class ReadingMemory {

    private String document = "", text = "", model = "", version = "";
    private boolean scopeChosen;
    private int reused;
    private final Map<String, StructureLlm.Reply> answers = new LinkedHashMap<>();

    /** Comincia la lettura di {@code text}: cio' che si sapeva di un altro documento, o da un altro modello, non serve piu'. */
    synchronized void start(String document, String text, String model, String version) {
        if (!holds(text) || !this.model.equals(model)) {
            clear();
            this.text = text;
            this.model = model;
        }
        reused = 0;
        this.document = document;
        this.version = version;
    }

    /** L'ambito e la versione del software confermati da chi misura: alla ripresa non si richiedono. */
    synchronized void scopeChosen(String version) {
        this.version = version;
        scopeChosen = true;
    }

    synchronized StructureLlm.Reply get(String system, String user, String schema, int maxTokens, String tag) {
        StructureLlm.Reply r = answers.get(key(system, user, schema, maxTokens, tag));
        if (r != null) reused++;
        return r;
    }

    /** Solo le risposte intere: una tagliata o vuota si richiede. */
    synchronized void put(String system, String user, String schema, int maxTokens, String tag, StructureLlm.Reply r) {
        if (!"stop".equals(r.finishReason) || r.content.trim().isEmpty()) return;
        answers.put(key(system, user, schema, maxTokens, tag), new StructureLlm.Reply(r.content, r.finishReason, 0, 0, 0, 0, null));
    }

    private static String key(String system, String user, String schema, int maxTokens, String tag) {
        return tag + " " + RunRecord.hash(system + '\u0000' + user + '\u0000' + schema + '\u0000' + maxTokens);
    }

    synchronized void clear() {
        document = text = model = version = "";
        scopeChosen = false;
        answers.clear();
    }

    /** C'e' una lettura a meta' da riprendere. */
    synchronized boolean isOpen() { return !answers.isEmpty(); }
    synchronized boolean holds(String text) { return !this.text.isEmpty() && this.text.equals(text); }
    synchronized String document() { return document; }
    synchronized String text() { return text; }
    synchronized String version() { return version; }
    /** Quante richieste di questa lettura avevano gia' la risposta. */
    synchronized int reused() { return reused; }
    synchronized boolean isScopeChosen() { return scopeChosen; }

    // ------------------------------------------------------------------ nel progetto

    /** null se non c'e' niente da riprendere. */
    synchronized String toJson() {
        if (answers.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("{\"document\":").append(q(document)).append(",\"model\":").append(q(model)).append(",\"version\":").append(q(version))
                .append(",\"scope\":").append(scopeChosen).append(",\"text\":").append(q(text)).append(",\"answers\":[");
        String comma = "";
        for (Map.Entry<String, StructureLlm.Reply> a : answers.entrySet()) {
            sb.append(comma).append("{\"key\":").append(q(a.getKey())).append(",\"content\":").append(q(a.getValue().content)).append('}');
            comma = ",";
        }
        return sb.append("]}").toString();
    }

    private static String q(String s) { return LmStudioStructureClient.quote(s); }

    @SuppressWarnings("unchecked")
    synchronized void restore(String json) {
        clear();
        if (json == null || json.isEmpty()) return;
        Map<String, Object> m = MiniJsonParser.parseObject(json);
        document = String.valueOf(m.get("document"));
        model = String.valueOf(m.get("model"));
        version = String.valueOf(m.get("version"));
        text = String.valueOf(m.get("text"));
        scopeChosen = Boolean.TRUE.equals(m.get("scope"));
        for (Object o : (List<Object>) m.get("answers")) {
            Map<String, Object> a = (Map<String, Object>) o;
            answers.put(String.valueOf(a.get("key")), new StructureLlm.Reply(String.valueOf(a.get("content")), "stop", 0, 0, 0, 0, null));
        }
    }
}
