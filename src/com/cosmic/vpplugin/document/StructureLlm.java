package com.cosmic.vpplugin.document;

/**
 * Fase 1 del refactoring "struttura all'LLM" (2026-12-16) - una chiamata all'LLM che legge la struttura del documento. E' separata dal client
 * della misura ({@code CosmicAiService}): parametri propri (ragionamento "medium", temperatura 0, uscita vincolata da uno schema JSON), decisi
 * sui test della pre-analisi (P-9.4.10), mentre la configurazione della misura resta quella di oggi fino alla fase 3.
 */
public interface StructureLlm {

    /** Esito di una chiamata: contenuto (JSON prodotto dal modello) e diagnostica. */
    final class Reply {
        public final String content;
        public final String finishReason;
        public final int promptTokens;
        public final int completionTokens;
        public final int reasoningTokens;
        public final double seconds;
        /** Corpo grezzo della risposta HTTP, per la registrazione su disco (puo' essere null). */
        public final String raw;

        public Reply(String content, String finishReason, int promptTokens, int completionTokens, int reasoningTokens, double seconds, String raw) {
            this.content = content;
            this.finishReason = finishReason;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.reasoningTokens = reasoningTokens;
            this.seconds = seconds;
            this.raw = raw;
        }
    }

    /**
     * @param system      messaggio di sistema (le regole del passo)
     * @param user        messaggio dell'utente (documento, o catalogo + testo di uno use case)
     * @param schemaJson  schema JSON dell'uscita, vincolata con {@code response_format}
     * @param maxTokens   tetto dei token generati (ragionamento compreso)
     * @param tag         nome della chiamata, per la registrazione ("pass1", "pass2-UC-GES-01.1")
     */
    Reply call(String system, String user, String schemaJson, int maxTokens, String tag) throws Exception;
}
