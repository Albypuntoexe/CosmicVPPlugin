package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.StructureResult;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.i18n.Msg;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * "Prova il modello" (P-10.1.88): il modello scelto legge e misura un esempio breve di cui si conosce la risposta. Il giudizio confronta solo le
 * risposte con quelle attese e il tempo misurato: niente nomi di modelli, parametri o memoria, che invecchiano. Consiglia, non blocca niente.
 * Java puro: le richieste le fa l'{@link Engine}.
 */
public final class ModelTrial {

    /** L'esempio. Un dominio inventato, con i casi che contano: comandi dell'interfaccia, controlli, due dati in una frase, messaggi ripetuti, un dispositivo. */
    static final String EXAMPLE = String.join("\n",
            "# Parking garage",
            "This document describes the use cases of the software that manages the subscribers of a parking garage.",
            "## UC-01 Register a subscriber",
            "Use case ID: UC-01",
            "Name: Register a subscriber",
            "Primary actor: Clerk",
            "Entry condition: The clerk is logged in.",
            "Main scenario:",
            "1. The clerk chooses \"New subscriber\".",
            "2. The system shows an empty form.",
            "3. The clerk enters the name, the licence plate and the telephone number of the subscriber and submits the form.",
            "4. The system checks that the licence plate has seven characters.",
            "5. The system stores the details of the subscriber.",
            "6. The system shows a confirmation message.",
            "Exceptions:",
            "4.a The licence plate is not valid.",
            "4.a1 The system shows an error message.",
            "## UC-02 Assign a parking space",
            "Use case ID: UC-02",
            "Name: Assign a parking space",
            "Primary actor: Manager",
            "Entry condition: The manager is logged in.",
            "Main scenario:",
            "1. The manager enters the licence plate of a subscriber.",
            "2. The system reads the details of the subscriber from the persistent storage.",
            "3. The system reads the free parking spaces from the persistent storage.",
            "4. The system shows the details of the subscriber and the list of the free parking spaces.",
            "5. The manager selects a parking space.",
            "6. The system records the assignment of the parking space.",
            "7. The system sends the licence plate to the gate controller.",
            "8. The system shows a confirmation message.",
            "Exceptions:",
            "2.a The subscriber does not exist.",
            "2.a1 The system shows an error message.");

    /** Uno use case dell'esempio e la risposta giusta. */
    private static final class Expected {
        final String id, actor;
        final int steps;
        /** Entry, Exit, Read, Write. */
        final int[] cfp;

        Expected(String id, String actor, int steps, int... cfp) {
            this.id = id;
            this.actor = actor;
            this.steps = steps;
            this.cfp = cfp;
        }
    }

    private static final Expected[] ANSWER = {new Expected("UC-01", "Clerk", 6, 1, 1, 0, 1), new Expected("UC-02", "Manager", 8, 2, 4, 2, 1)};

    /**
     * Le soglie, scritte il 2026-12-25 prima di provare un modello. Errori: movimenti mancanti piu' inventati, al piu' uno su sei; sui documenti di
     * prova i modelli buoni ne sbagliano uno su venti, quello scartato quasi uno su due. Lento: oltre un minuto per use case, cioe' piu' di un'ora per
     * un documento di sessanta. Oltre il limite di tempo la prova si ferma.
     */
    static final int MAX_ERRORS = 2;
    static final long SLOW_MS = 60_000, LIMIT_MS = 20 * 60_000L;

    /** Chi fa le richieste. */
    interface Engine {
        /** null se dalle risposte non si ricava nessuna struttura. */
        StructureResult read(String text) throws Exception;
        /** Entry, Exit, Read e Write misurate, per id dello use case. */
        Map<String, int[]> measure(StructureResult read, MeasureConfig mode) throws Exception;
    }

    /** La prova ha superato {@link #LIMIT_MS}. */
    static final class TooLong extends RuntimeException {
        private static final long serialVersionUID = 1L;
        TooLong() { super("prova troppo lunga", null, false, false); }
    }

    public enum Verdict { GOOD, SLOW, BAD }

    /** Come ha misurato in una modalita'. */
    static final class Score {
        int right, missing, extra;
        long ms;

        int errors() { return missing + extra; }
        boolean ok() { return errors() <= MAX_ERRORS; }
    }

    static final class Result {
        /** Gli use case dell'esempio letti male; vuoto se la lettura e' giusta. */
        final List<String> unread = new ArrayList<>();
        boolean tooLong;
        long readMs;
        /** null = modalita' non provata. */
        Score accurate, fast;

        /** La modalita' con meno errori; a parita', la piu' veloce. */
        boolean fastIsBetter() {
            return fast != null && (accurate == null || fast.errors() < accurate.errors() || fast.errors() == accurate.errors() && fast.ms < accurate.ms);
        }

        Score best() { return fastIsBetter() ? fast : accurate; }
        long perUseCaseMs() { return (readMs + best().ms) / ANSWER.length; }

        Verdict verdict() {
            if (tooLong || !unread.isEmpty() || !best().ok()) return Verdict.BAD;
            return perUseCaseMs() > SLOW_MS ? Verdict.SLOW : Verdict.GOOD;
        }

        /** Quanto durerebbe un documento lungo {@code chars} caratteri: lo stesso passo dell'esempio. */
        long estimateMs(long chars) { return Math.round((readMs + best().ms) * (double) chars / EXAMPLE.length()); }
    }

    private ModelTrial() { }

    /** @param stage che cosa sta facendo, per chi guarda */
    static Result run(Engine engine, Consumer<String> stage, LongSupplier clock) throws Exception {
        Result r = new Result();
        try {
            stage.accept(Msg.get("trial.reading", LIMIT_MS / 60_000));
            long t = clock.getAsLong();
            StructureResult read = engine.read(EXAMPLE);
            r.readMs = clock.getAsLong() - t;
            for (Expected e : ANSWER) if (read == null || !well(read.chunking.chunks, e)) r.unread.add(e.id);
            if (!r.unread.isEmpty()) return r;
            r.accurate = measure(engine, read, MeasureConfig.DEFAULT, "set.measureMode.accurate", stage, clock);
            // la modalita' che costa meno richieste si prova solo se serve: l'altra sbaglia, o e' lenta
            if (!r.accurate.ok() || r.perUseCaseMs() > SLOW_MS) r.fast = measure(engine, read, MeasureConfig.FAST, "set.measureMode.fast", stage, clock);
        } catch (TooLong e) {
            r.tooLong = r.accurate == null;                                      // con una modalita' gia' provata il giudizio c'e'
        }
        return r;
    }

    private static Score measure(Engine engine, StructureResult read, MeasureConfig mode, String name, Consumer<String> stage, LongSupplier clock) throws Exception {
        stage.accept(Msg.get("trial.measuring", Msg.get(name)));
        long t = clock.getAsLong();
        Map<String, int[]> got = engine.measure(read, mode);
        return score(got, clock.getAsLong() - t);
    }

    static Score score(Map<String, int[]> got, long ms) {
        Map<String, int[]> byId = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> e : got.entrySet()) byId.put(key(e.getKey()), e.getValue());
        Score s = new Score();
        s.ms = ms;
        for (Expected e : ANSWER) {
            int[] mine = byId.getOrDefault(key(e.id), new int[4]);
            for (int i = 0; i < 4; i++) {
                s.right += Math.min(mine[i], e.cfp[i]);
                s.missing += Math.max(0, e.cfp[i] - mine[i]);
                s.extra += Math.max(0, mine[i] - e.cfp[i]);
            }
        }
        return s;
    }

    /** Trovato, con il suo attore e tutti i passi numerati. */
    private static boolean well(List<UseCaseChunk> chunks, Expected e) {
        for (UseCaseChunk c : chunks) {
            if (!key(c.id).equals(key(e.id))) continue;
            boolean actor = false;
            for (String a : c.primaryActors) actor |= a.trim().equalsIgnoreCase(e.actor);
            return actor && c.sentences(true).size() >= e.steps;
        }
        return false;
    }

    private static String key(String id) { return id == null ? "" : id.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""); }

    static int expected() {
        int n = 0;
        for (Expected e : ANSWER) for (int c : e.cfp) n += c;
        return n;
    }

    /**
     * L'esito, in frasi per chi misura.
     *
     * @param mode     la modalita' scelta nelle Impostazioni
     * @param document il documento scelto, o null
     * @param requests quante richieste ha fatto la prova, e {@code tokens} quanti token
     */
    static String text(Result r, String mode, String document, long documentChars, long requests, long tokens, boolean schemaRefused) {
        List<String> out = new ArrayList<>();
        Verdict v = r.verdict();
        if (r.tooLong) {
            out.add(Msg.get("trial.tooLong", LIMIT_MS / 60_000));
        } else if (!r.unread.isEmpty()) {
            out.add(Msg.get("trial.unread", String.join(", ", r.unread)));
        } else {
            Score s = r.best();
            out.add(Msg.get(v == Verdict.GOOD ? "trial.good" : v == Verdict.SLOW ? "trial.slow" : "trial.bad", s.right, expected(), s.extra));
        }
        if (v != Verdict.BAD) {
            String advised = r.fastIsBetter() ? "fast" : "accurate";
            out.add(Msg.get(advised.equals(mode) ? "trial.mode.same" : "trial.mode", Msg.get("set.measureMode." + advised)));
            if (v == Verdict.SLOW) out.add(Msg.get("trial.pace", RunClock.text(r.perUseCaseMs())));
            if (document != null && documentChars > 0) out.add(Msg.get("trial.document", document, RunClock.about(r.estimateMs(documentChars))));
        }
        if (schemaRefused) out.add(Msg.get(v == Verdict.BAD ? "trial.noSchema.bad" : "trial.noSchema"));
        out.add(Msg.get("trial.used", requests, Msg.number(tokens)));
        return String.join(" ", out);
    }
}
