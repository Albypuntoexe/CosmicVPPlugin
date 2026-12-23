package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.LmStudioStructureClient;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** La conversazione con l'Assistente e l'ultimo esito della validazione: li tiene il servizio e si salvano nel progetto. */
public final class ChatStore {

    public static final String USER = "Tu";
    public static final String ASSISTANT = "Assistente";
    /** L'esito della validazione: sta nel suo riquadro, non nella conversazione. */
    public static final String VALIDATION = "Validazione";
    public static final String ERROR = "Errore";
    static final int MAX_ENTRIES = 200;

    public static final class Entry {
        public final String time;
        public final String who;
        public final String text;
        Entry(String time, String who, String text) {
            this.time = time;
            this.who = who;
            this.text = text == null ? "" : text;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private int revision;

    public synchronized Entry add(String time, String who, String text) {
        if (VALIDATION.equals(who)) entries.removeIf(old -> VALIDATION.equals(old.who));       // vale l'ultima
        Entry e = new Entry(time, who, text);
        entries.add(e);
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
        revision++;
        return e;
    }

    public synchronized List<Entry> entries() {
        return new ArrayList<>(entries);
    }

    public synchronized int revision() {
        return revision;
    }

    /** Toglie la conversazione; l'ultimo esito della validazione resta. */
    public synchronized void clearConversation() {
        entries.removeIf(e -> !VALIDATION.equals(e.who));
        revision++;
    }

    public synchronized void clear() {
        entries.clear();
        revision++;
    }

    /** Gli ultimi {@code max} messaggi andati a buon fine (domanda seguita dalla risposta), come {ruolo, testo} per l'LLM. */
    public synchronized List<String[]> llmHistory(int max) {
        List<String[]> out = new ArrayList<>();
        Entry question = null;
        for (Entry e : entries) {
            if (USER.equals(e.who)) {
                question = e;
            } else if (ASSISTANT.equals(e.who) && question != null) {
                out.add(new String[]{"user", question.text});
                out.add(new String[]{"assistant", e.text});
                question = null;
            }
        }
        while (out.size() > max) out.remove(0);
        return out;
    }

    public synchronized String toJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            sb.append(i == 0 ? "" : ",").append("{\"time\":").append(LmStudioStructureClient.quote(e.time))
              .append(",\"who\":").append(LmStudioStructureClient.quote(e.who))
              .append(",\"text\":").append(LmStudioStructureClient.quote(e.text)).append('}');
        }
        return sb.append(']').toString();
    }

    public synchronized void restore(String json) {
        if (json == null || json.isEmpty()) return;
        Object o = MiniJsonParser.parse(json);
        if (!(o instanceof List)) return;
        List<Entry> loaded = new ArrayList<>();
        for (Object x : (List<?>) o) {
            if (!(x instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) x;
            loaded.add(new Entry(String.valueOf(m.get("time")), String.valueOf(m.get("who")), String.valueOf(m.get("text"))));
        }
        loaded.addAll(entries);
        entries.clear();
        entries.addAll(loaded);
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
    }
}
