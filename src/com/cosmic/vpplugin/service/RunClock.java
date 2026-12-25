package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.i18n.Msg;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * L'orologio di un'analisi: quanto e' passato, quanto manca circa, da quanto si aspetta una risposta dell'LLM.
 * La stima viene dal lavoro gia' fatto (le frasi misurate, o le chiamate del passo di lettura) e non conta il tempo perso in richieste senza
 * risposta: un server fermo per un quarto d'ora non fa crescere la stima di ore. Java puro, usabile da piu' thread.
 */
public final class RunClock {

    /** Sotto questa soglia un'attesa e' normale e non si mostra. */
    static final long QUIET_WAIT_MS = 30_000;
    private static final double MIN_UNITS = 3;
    /** Al posto del tempo che manca: il passo in corso e' una richiesta sola, e quanto dura non si puo' dire. */
    public static final long ONE_REQUEST = -2;

    /** Una lettura dell'orologio. */
    public static final class Reading {
        public final long elapsedMs;
        /** -1 = non si sa ancora; {@link RunClock#ONE_REQUEST}. */
        public final long remainingMs;
        /** true se la stima vale solo per il passo in corso (lettura del documento), non per tutta l'analisi. */
        public final boolean stepOnly;
        /** 0 = nessuna attesa insolita. */
        public final long waitingMs;

        public Reading(long elapsedMs, long remainingMs, boolean stepOnly, long waitingMs) {
            this.elapsedMs = elapsedMs;
            this.remainingMs = remainingMs;
            this.stepOnly = stepOnly;
            this.waitingMs = waitingMs;
        }
    }

    private final LongSupplier now;
    private long started = -1, pausedAt = -1, paused;
    private long workStart, lastDone;
    private double units, done;
    private long lost;
    private boolean stepOnly;
    /** Lettura dell'elenco: quanto dovrebbe durare (0 = non si sa) e da quando; -1 = non e' in corso. */
    private long expected = -1, expectedFrom;
    private final Map<Thread, Long> requests = new ConcurrentHashMap<>();

    public RunClock() { this(System::currentTimeMillis); }

    RunClock(LongSupplier now) { this.now = now; }

    public synchronized void start() {
        started = now.getAsLong();
        pausedAt = -1;
        paused = 0;
        requests.clear();
        expected = -1;
        beginWork(0, true);
    }

    /** L'analisi aspetta una scelta dell'utente: il tempo non corre. */
    public synchronized void pause() { if (pausedAt < 0) pausedAt = now.getAsLong(); }

    public synchronized void resume() {
        if (pausedAt < 0) return;
        paused += now.getAsLong() - pausedAt;
        expectedFrom += now.getAsLong() - pausedAt;
        pausedAt = -1;
    }

    /**
     * Comincia la lettura dell'elenco degli use case: poche richieste lunghe, senza un conteggio da cui stimare. Vale fino al primo lavoro
     * contato ({@link #beginWork}).
     * @param ms quanto dovrebbe durare, dalle analisi passate; 0 o meno = non si sa
     */
    public synchronized void expect(long ms) {
        beginWork(0, true);
        expected = Math.max(0, ms);
        expectedFrom = now.getAsLong();
    }

    /** Comincia un lavoro di {@code units} unita'; 0 = durata non prevedibile. */
    public synchronized void beginWork(double units, boolean stepOnly) {
        if (units > 0) expected = -1;
        this.units = units;
        this.stepOnly = stepOnly;
        done = 0;
        lost = 0;
        workStart = now.getAsLong();
        lastDone = workStart;
    }

    public synchronized void addWork(double more) { units += more; }

    /** Quante unita' sono finite; non torna mai indietro. */
    public synchronized void progress(double doneUnits) {
        if (doneUnits <= done) return;
        done = Math.min(units, doneUnits);
        lastDone = now.getAsLong();
    }

    public void requestSent() { requests.put(Thread.currentThread(), now.getAsLong()); }

    /** @param answered false = nessuna risposta: quel tempo non dice quanto dura il lavoro */
    public synchronized void requestEnded(boolean answered) {
        Long sent = requests.remove(Thread.currentThread());
        if (sent != null && !answered) lost += now.getAsLong() - sent;
    }

    public synchronized Reading read() {
        long t = pausedAt >= 0 ? pausedAt : now.getAsLong();
        long waiting = 0;
        for (long sent : requests.values()) waiting = Math.max(waiting, t - sent);
        long remaining = -1;
        if (units > 0 && done >= Math.min(MIN_UNITS, units / 2)) {
            double perUnit = Math.max(0, lastDone - workStart - lost) / done;
            double left = units - done;
            // fra un passo e l'altro la stima scende con il tempo, ma non sotto il lavoro che manca dopo quello in corso
            remaining = Math.round(Math.max(perUnit * Math.max(0, left - 1), perUnit * left - (t - lastDone)));
        }
        if (units <= 0 && expected >= 0) {
            long left = expected - (t - expectedFrom);
            remaining = left > 0 ? left : ONE_REQUEST;               // finito il tempo previsto si dice perche' non si sa
        }
        return new Reading(started < 0 ? 0 : t - started - paused, remaining, stepOnly, waiting >= QUIET_WAIT_MS ? waiting : 0);
    }

    /** "45 s", "3 min 20 s", "1 h 5 min". */
    public static String text(long ms) {
        long s = Math.max(0, ms) / 1000;
        if (s >= 3600) return (s / 3600) + " h " + (s % 3600) / 60 + " min";
        return s >= 60 ? (s / 60) + " min " + (s % 60) + " s" : s + " s";
    }

    /** Una stima non ha i secondi: "meno di un minuto" lo dice chi scrive (0), poi minuti interi arrotondati. */
    public static long minutes(long ms) { return ms < 60_000 ? 0 : Math.round(ms / 60_000.0); }

    /** Una durata stimata: "circa 40 minuti". */
    public static String about(long ms) {
        long minutes = minutes(ms);
        if (minutes == 0) return Msg.get("time.about.less");
        if (minutes == 1) return Msg.get("time.about.one");
        return minutes < 60 ? Msg.get("time.about.minutes", minutes) : Msg.get("time.about.hours", minutes / 60, minutes % 60);
    }
}
