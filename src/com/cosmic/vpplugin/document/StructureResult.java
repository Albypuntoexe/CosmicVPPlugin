package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Fase 1 (2026-12-16) - Esito di {@link LlmStructureReader}: la struttura nel contratto di oggi ({@link DocumentStructure}) e,
 * accanto, cio' che il contratto non porta: le segnalazioni tipizzate per l'ingegnere, ogni relazione con la sua fonte e la sua prova (anche
 * quelle rimaste fuori dal modello, con il motivo), gli attori primari separati da quelli di supporto, i tempi.
 */
public final class StructureResult {

    /** Una segnalazione: codice, use case (id univoco, "" se del documento) e testo. */
    public static final class Finding {
        /** Come il plugin ha letto il documento, non che cosa c'e' da sistemare: solo nel file tecnico. */
        private static final java.util.Set<String> TECHNICAL = java.util.Set.of("PASSO1B_FALLITO", "ATTORI_RICHIESTI_DI_NUOVO",
                "INCLUDE_RICHIESTO_DI_NUOVO", "ID_RICHIESTO_DI_NUOVO", "RISOLTO_DAL_PUNTO", "PROVA_PARZIALE", "PROVA_NON_TROVATA",
                "ID_DI_UN_ALTRO", "GENERALIZZAZIONE_ESCLUSA", "RIGA_NON_TROVATA", "ETICHETTA_DAL_DOCUMENTO", "ANCORA_DALL_ID",
                "TITOLI_DAL_DOCUMENTO", "TITOLO_DIVERSO", "TITOLO_NON_TROVATO", "NOME_DAL_TITOLO", "USE_CASE_RECUPERATO",
                "RIGHE_RIPARATE", "RIGA_RIPARATA", "ORDINE", "RIGA_SENZA_ETICHETTA_NUMERICA", "ETICHETTA_O_ATTORE",
                "INTESTAZIONE_ADATTATA", "ID_DAL_DOCUMENTO", "VOCE_DOPPIA", "SEZIONE_NON_USE_CASE");

        public final String code;
        public final String useCase;
        public final String message;

        public Finding(String code, String useCase, String message) {
            this.code = code;
            this.useCase = useCase == null ? "" : useCase;
            this.message = message;
        }

        /** true se chi misura ha qualcosa da controllare o da decidere nel documento. */
        public boolean forUser() {
            return !TECHNICAL.contains(code);
        }

        /** Il titolo leggibile del tipo di segnalazione. */
        public String title() {
            return com.cosmic.vpplugin.i18n.Msg.get("finding." + code);
        }

        /** Che cosa puo' fare chi misura. */
        public String suggestion() {
            String key = "fix." + code, text = com.cosmic.vpplugin.i18n.Msg.get(key);
            return text.equals(key) ? "" : text;
        }

        @Override
        public String toString() {
            return code + (useCase.isEmpty() ? "" : " [" + useCase + "]") + ": " + message;
        }
    }

    /** Una relazione dichiarata nel testo, con la fonte; {@code inModel} false = rimasta fuori, {@code reason} dice perche'. */
    public static final class Relation {
        /** "include", "extend-A" (extension point del base), "extend-B" (Entry Condition dell'estensione), "extend-S2" (include condizionale
         *  convertito, SPECIFICA S2), "generalization", "actor-generalization". */
        public final String kind;
        /** Per include e generalizzazione: l'includente / il genitore. Per extend: l'ESTENSIONE. */
        public final String from;
        /** Per include: l'incluso; per extend: il BASE; per generalizzazione: il figlio. */
        public final String to;
        public final String point;
        public final String evidence;
        /** Use case dal cui testo viene la prova. */
        public final String statedIn;
        public boolean inModel;
        public String reason;

        public Relation(String kind, String from, String to, String point, String evidence, String statedIn) {
            this.kind = kind;
            this.from = from;
            this.to = to;
            this.point = point == null ? "" : point;
            this.evidence = evidence == null ? "" : evidence;
            this.statedIn = statedIn;
            this.inModel = true;
            this.reason = "";
        }

        /** Per chi legge: "[UC-1] include [UC-2]", "[UC-3] estende [UC-1]", "[UC-5] specializza [UC-4]". */
        public String sentence() {
            if (kind.startsWith("extend")) return com.cosmic.vpplugin.i18n.Msg.get("rel.extends", from, to);
            if (kind.endsWith("generalization")) return com.cosmic.vpplugin.i18n.Msg.get("rel.specializes", to, from);
            return com.cosmic.vpplugin.i18n.Msg.get("rel.includes", from, to);
        }

        @Override
        public String toString() {
            return kind + " " + from + " -> " + to + (point.isEmpty() ? "" : " @ " + point) + (inModel ? "" : " [fuori: " + reason + "]");
        }
    }

    /** Dettaglio di uno use case non portato dal contratto. */
    public static final class UseCaseDetail {
        public String uniqueId;
        public String writtenId;
        public String name;
        public String anchorVia;
        public int anchorStart = -1;
        public int segmentStart = -1;
        public int segmentEnd = -1;
        public boolean pass2Ok;
        public double pass2Seconds;
        public final List<String> primaryActors = new ArrayList<>();
        public final List<String> supportingActors = new ArrayList<>();
        public final List<String> groups = new ArrayList<>();
        public String ownHeading;
    }

    public final DocumentStructure chunking;
    public final List<Finding> findings;
    public final List<Relation> relations;
    public final List<UseCaseDetail> details;
    /** Durata della lettura, senza l'attesa sul dialogo dell'ambito (v10.1.1, P-10.1.3). */
    public final double seconds;
    /** Tempo passato dall'utente sul dialogo dell'ambito di misura (0 senza dialogo). */
    public final double scopeWaitSeconds;
    public final double pass1Seconds;
    public final int pass1PromptTokens;
    public final int pass1ReasoningTokens;
    public final int llmCalls;

    StructureResult(DocumentStructure chunking, List<Finding> findings, List<Relation> relations, List<UseCaseDetail> details,
                    double seconds, double scopeWaitSeconds, double pass1Seconds, int pass1PromptTokens, int pass1ReasoningTokens, int llmCalls) {
        this.chunking = chunking;
        this.findings = Collections.unmodifiableList(new ArrayList<>(findings));
        this.relations = Collections.unmodifiableList(new ArrayList<>(relations));
        this.details = Collections.unmodifiableList(new ArrayList<>(details));
        this.seconds = seconds;
        this.scopeWaitSeconds = scopeWaitSeconds;
        this.pass1Seconds = pass1Seconds;
        this.pass1PromptTokens = pass1PromptTokens;
        this.pass1ReasoningTokens = pass1ReasoningTokens;
        this.llmCalls = llmCalls;
    }

    /** Numero di segnalazioni con quel codice. */
    public int count(String code) {
        int n = 0;
        for (Finding f : findings) if (f.code.equals(code)) n++;
        return n;
    }
}
