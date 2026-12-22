package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.LmStudioStructureClient;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.util.ArrayList;
import java.util.List;

/** Il log dell'ultima analisi, come si vede nel pannello: lo tiene il servizio e si salva nel progetto. */
public final class LogStore {

    static final int MAX_LINES = 5000;

    private final List<String> lines = new ArrayList<>();
    private int revision;

    /** Una nuova analisi: si riparte da un log vuoto. */
    public synchronized void start() {
        clear();
    }

    public synchronized void add(String line) {
        lines.add(line);
        if (lines.size() > MAX_LINES) lines.subList(0, MAX_LINES / 10).clear();
        revision++;
    }

    /** Le righe (copia). */
    public synchronized List<String> current() {
        return new ArrayList<>(lines);
    }

    public synchronized boolean isEmpty() {
        return lines.isEmpty();
    }

    public synchronized int revision() {
        return revision;
    }

    public synchronized void clear() {
        lines.clear();
        revision++;
    }

    public synchronized String toJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int k = 0; k < lines.size(); k++) sb.append(k == 0 ? "" : ",").append(LmStudioStructureClient.quote(lines.get(k)));
        return sb.append(']').toString();
    }

    /** Il log salvato nel progetto; le righe gia' in memoria (scritte prima del caricamento) restano dopo. */
    public synchronized void restore(String json) {
        if (json == null || json.isEmpty()) return;
        Object o = MiniJsonParser.parse(json);
        if (!(o instanceof List)) return;
        List<String> saved = new ArrayList<>();
        for (Object l : (List<?>) o) if (l instanceof String) saved.add((String) l);
        lines.addAll(0, saved);
    }
}
