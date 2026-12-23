package com.cosmic.vpplugin.service;

/**
 * v10.1 (fase 3 del refactoring, P-9.4.3, P-9.4.7) - Configurazione della MISURA: come si chiede all'LLM di misurare un processo e con quali
 * parametri. I valori di default sono quelli di sempre (Micro-Loop, temperatura 0, nessuno sforzo di ragionamento inviato, nessuno schema),
 * quindi il plugin misura come prima finche' la configurazione non cambia. Le varianti servono al confronto della fase 3
 * ({@code out/fase3/PIANO_FASE3.md}) e si impostano dall'harness con {@link #set(MeasureConfig)}.
 *
 * <p>Non riguarda la lettura della struttura, che ha il suo client e i suoi parametri ({@code LmStudioStructureClient}).</p>
 */
public final class MeasureConfig {

    /** Come si chiede la misura di un processo all'LLM (lo Split di [CosMet] viene prima in tutti i casi). */
    public enum Mode {
        /** Una chiamata per frase, con lo scenario come contesto (Micro-Loop, {@link CosmicPrompts#SYSTEM_MICRO_MEASURE_V7}). */
        MICRO,
        /** Una chiamata per processo con le stesse regole e gli stessi esempi del Micro-Loop ({@link CosmicPrompts#systemProcessMeasure()}). */
        PROCESS,
        /** Una chiamata per processo con i prompt di [CosMet] alla lettera ({@code SYSTEM_COSMIC_MEASURE}, risposta testuale). */
        COSMET,
        /**
         * Una chiamata per processo con i few-shot di [CosMet] alla lettera e la risposta in JSON (un oggetto per movimento, piu' movimenti
         * per passo ammessi): {@link CosmicPrompts#systemCosmetJson()}. Nato dalla batteria del 2026-12-18, in cui il formato testuale di
         * [CosMet] con gpt-oss-20b non si leggeva in un processo su tre.
         */
        COSMET_JSON
    }

    public final Mode mode;
    /** Temperatura inviata in ogni richiesta della misura. */
    public final double temperature;
    /** top_p; null = non inviato (default del server). */
    public final Double topP;
    /** "low" | "medium" | "high"; null = non inviato. Di default "low" esplicito (P-10.1.26): senza, la misura cambiava con le impostazioni del server. */
    public final String reasoningEffort;
    /** true = uscita vincolata con {@code response_format}/{@code json_schema} sulle risposte JSON della misura (non sullo Split). */
    public final boolean jsonSchema;

    public static final MeasureConfig DEFAULT = new MeasureConfig(Mode.MICRO, 0.0, null, "low", false);

    /** La modalita' veloce delle impostazioni: una richiesta per processo funzionale, con le stesse regole e gli stessi parametri. */
    public static final MeasureConfig FAST = new MeasureConfig(Mode.PROCESS, 0.0, null, "low", false);

    private static volatile MeasureConfig current = DEFAULT;

    public MeasureConfig(Mode mode, double temperature, Double topP, String reasoningEffort, boolean jsonSchema) {
        this.mode = mode == null ? Mode.MICRO : mode;
        this.temperature = temperature;
        this.topP = topP;
        this.reasoningEffort = reasoningEffort == null || reasoningEffort.trim().isEmpty() ? null : reasoningEffort.trim();
        this.jsonSchema = jsonSchema;
    }

    /** La configurazione per il valore di {@code CosmicSettings.MEASURE_MODE}. */
    public static MeasureConfig forSetting(String mode) {
        return "fast".equals(mode) ? FAST : DEFAULT;
    }

    public static MeasureConfig current() {
        return current;
    }

    public static void set(MeasureConfig config) {
        current = config == null ? DEFAULT : config;
    }

    /** Etichetta breve per log e nomi di cartella, es. "MICRO_t0_low_noschema". */
    public String tag() {
        String t = temperature == Math.rint(temperature) ? String.valueOf((long) temperature) : String.valueOf(temperature);
        return mode + "_t" + t + (topP == null ? "" : "_p" + topP) + "_" + (reasoningEffort == null ? "default" : reasoningEffort)
                + (jsonSchema ? "_schema" : "");
    }

    @Override
    public String toString() {
        return tag();
    }
}
