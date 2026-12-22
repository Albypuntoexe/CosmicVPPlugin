package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.LmStudioStructureClient;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** I log delle ultime analisi (P-10.1.23): una sessione per analisi o rimisura, salvati nel progetto. */
public final class LogStore {

    /** Scelta di progetto: il .vpp non cresce senza limite (da 1 a 20 nelle impostazioni). */
    public static final int MAX_SESSIONS = 5;
    static final int MAX_LINES = 5000;

    public static final class Session {
        public final String title;
        public final List<String> lines = new ArrayList<>();
        Session(String title) { this.title = title == null ? "" : title; }
    }

    private final List<Session> sessions = new ArrayList<>();
    private int revision;
    private int maxSessions = MAX_SESSIONS;

    /** Quante analisi tenere (vale dalla prossima). */
    public synchronized void setMaxSessions(int max) {
        maxSessions = Math.max(1, max);
    }

    public synchronized void newSession(String title) {
        sessions.add(new Session(title));
        while (sessions.size() > maxSessions) sessions.remove(0);
        revision++;
    }

    public synchronized void add(String line) {
        if (sessions.isEmpty()) sessions.add(new Session("fuori analisi"));
        List<String> lines = sessions.get(sessions.size() - 1).lines;
        lines.add(line);
        if (lines.size() > MAX_LINES) lines.subList(0, MAX_LINES / 10).clear();
        revision++;
    }

    /** Le righe dell'ultima sessione (copia). */
    public synchronized List<String> current() {
        return sessions.isEmpty() ? new ArrayList<>() : new ArrayList<>(sessions.get(sessions.size() - 1).lines);
    }

    public synchronized List<Session> sessions() {
        return new ArrayList<>(sessions);
    }

    public synchronized boolean isEmpty() {
        return sessions.isEmpty();
    }

    public synchronized int revision() {
        return revision;
    }

    public synchronized void clear() {
        sessions.clear();
        revision++;
    }

    /** Tutto il log come testo, per "Salva log...". */
    public synchronized String asText() {
        StringBuilder sb = new StringBuilder();
        for (Session s : sessions) {
            sb.append("=== ").append(s.title).append('\n');
            for (String l : s.lines) sb.append(l).append('\n');
        }
        return sb.toString();
    }

    public synchronized String toJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < sessions.size(); i++) {
            Session s = sessions.get(i);
            sb.append(i == 0 ? "" : ",").append("{\"title\":").append(LmStudioStructureClient.quote(s.title)).append(",\"lines\":[");
            for (int k = 0; k < s.lines.size(); k++) sb.append(k == 0 ? "" : ",").append(LmStudioStructureClient.quote(s.lines.get(k)));
            sb.append("]}");
        }
        return sb.append(']').toString();
    }

    /** Sostituisce il contenuto con quello salvato; le sessioni gia' in memoria (righe scritte prima del caricamento) restano dopo. */
    public synchronized void restore(String json) {
        if (json == null || json.isEmpty()) return;
        Object o = MiniJsonParser.parse(json);
        if (!(o instanceof List)) return;
        List<Session> loaded = new ArrayList<>();
        for (Object e : (List<?>) o) {
            if (!(e instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) e;
            Session s = new Session(String.valueOf(m.get("title")));
            Object lines = m.get("lines");
            if (lines instanceof List) for (Object l : (List<?>) lines) s.lines.add(String.valueOf(l));
            loaded.add(s);
        }
        loaded.addAll(sessions);
        sessions.clear();
        sessions.addAll(loaded);
        while (sessions.size() > maxSessions) sessions.remove(0);
    }
}
