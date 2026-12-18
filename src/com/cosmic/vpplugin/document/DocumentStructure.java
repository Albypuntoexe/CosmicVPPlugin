package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * v10.0 (fase 2 del refactoring "struttura all'LLM") - La struttura del documento che il resto del plugin usa: use case con attori,
 * relazioni, aree e righe dello scenario ({@link UseCaseChunk}), catalogo degli attori, avvisi. La produce {@link LlmStructureReader}; fino
 * alla v9.4 la produceva {@code UseCaseChunker} (regole deterministiche sul modello di tabella di Albergate, P-9.4.2, P-9.4.5, P-9.4.8), con
 * lo stesso contratto ({@code UseCaseChunker.ChunkingResult}): i consumatori (misura, modello, pianificatore) non cambiano.
 */
public final class DocumentStructure {

    public final List<UseCaseChunk> chunks;
    /** Chi ha letto la struttura ("llm-structure"). */
    public final String strategy;
    public final List<String> warnings;
    /** Attori del documento: nomi canonici e gerarchia di specializzazione (mai null). */
    public final ActorCatalog actors;
    /**
     * v8.0 (G-4) - Scenari propri delle sezioni. Dalla v8.3 il chunker non li produceva piu' e il lettore con l'LLM non li produce: restano per i
     * modelli salvati dalle versioni precedenti (sidecar), che il motore di misura sa ancora leggere.
     */
    public final List<UseCaseChunk.SectionScenario> sectionScenarios;

    public DocumentStructure(List<UseCaseChunk> chunks, String strategy, List<String> warnings, ActorCatalog actors,
                             List<UseCaseChunk.SectionScenario> sectionScenarios) {
        this.chunks = Collections.unmodifiableList(new ArrayList<>(chunks));
        this.strategy = strategy;
        this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
        this.actors = actors == null ? new ActorCatalog() : actors;
        this.sectionScenarios = Collections.unmodifiableList(new ArrayList<>(sectionScenarios == null
                ? Collections.<UseCaseChunk.SectionScenario>emptyList() : sectionScenarios));
    }
}
