package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.LlmStructureReader.ListedUseCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * L'ultima scelta dell'ambito di misura: per lo stesso documento si ripropone, anche se l'analisi di prima si e' fermata. Si ricordano gli
 * use case esclusi, per id e nome: uno use case che prima non c'era si propone da misurare. Java puro.
 */
final class ScopeMemory {

    private String document = "";
    private final Set<String> excluded = new LinkedHashSet<>();

    void remember(String documentHash, List<ListedUseCase> listed, Set<Integer> chosen) {
        document = documentHash;
        excluded.clear();
        for (ListedUseCase u : listed) if (!chosen.contains(u.position)) excluded.add(name(u));
    }

    /** Le posizioni da proporre: tutte, meno quelle escluse l'ultima volta nello stesso documento. */
    Set<Integer> propose(String documentHash, List<ListedUseCase> listed) {
        Set<Integer> all = new LinkedHashSet<>(), kept = new LinkedHashSet<>();
        for (ListedUseCase u : listed) {
            all.add(u.position);
            if (!excluded.contains(name(u))) kept.add(u.position);
        }
        return document.isEmpty() || !document.equals(documentHash) || kept.isEmpty() ? all : kept;
    }

    private static String name(ListedUseCase u) { return (u.writtenId + "|" + u.name).replaceAll("\\s+", " ").trim(); }

    /** La forma salvata nel progetto: la prima riga e' l'impronta del documento. */
    String text() {
        if (document.isEmpty()) return null;
        List<String> lines = new ArrayList<>();
        lines.add(document);
        lines.addAll(excluded);
        return String.join("\n", lines);
    }

    void restore(String text) {
        document = "";
        excluded.clear();
        if (text == null || text.isEmpty()) return;
        List<String> lines = Arrays.asList(text.split("\n"));
        document = lines.get(0);
        excluded.addAll(lines.subList(1, lines.size()));
    }
}
