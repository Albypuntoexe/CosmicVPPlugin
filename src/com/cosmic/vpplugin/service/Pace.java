package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.settings.CosmicSettings;

import java.util.ArrayList;
import java.util.List;

/**
 * Quanto sono durate le ultime analisi finite: serve a stimare la prossima, prima ancora di conoscere gli use case (l'elenco e' una richiesta
 * sola) e quando si sceglie l'ambito. Vale solo per lo stesso server, modello e modo di misura; fra i documenti gia' misurati conta quello di
 * lunghezza piu' vicina, perche' uno use case di un documento grande costa di piu' (run v10.1.8: 16 minuti stimati da un documento di tre use
 * case, 27 veri).
 */
public final class Pace {

    /** Documenti ricordati. */
    private static final int KEPT = 8;
    /** Il costo fisso dell'elenco, in caratteri di documento: il ragionamento del modello non cresce in proporzione al testo. */
    private static final double FIXED_CHARS = 20_000;

    /** Quanto costa di solito uno use case: richieste, token inviati, token generati. Media dei sette documenti di prova con gpt-oss-20b (da 22 a 45 mila token). */
    private static final double[] TYPICAL = {10, 30_000, 5_000};

    private static final class Entry {
        String key;
        long chars, listMs, readMs, measureMs;       // lettura e misura per use case
        double[] read = new double[3], measure = new double[3];      // per use case: richieste, token inviati, token generati
    }

    /** Quanto dura e quanto costa cio' che resta da fare. */
    public static final class Estimate {
        /** -1 se con queste impostazioni non si e' ancora misurato. */
        public final long ms;
        /** Richieste, token inviati, token generati; null se non se ne sa niente. */
        public final long[] cost;
        /** true se il costo viene dalle analisi fatte con queste impostazioni, false se e' quello di solito. */
        public final boolean own;

        public Estimate(long ms, long[] cost, boolean own) {
            this.ms = ms;
            this.cost = cost;
            this.own = own;
        }
    }

    private Pace() { }

    private static String key(CosmicSettings.Snapshot s) {
        return s.endpointUrl + " " + s.modelName + " " + s.get(CosmicSettings.MEASURE_MODE) + " " + s.get(CosmicSettings.PARALLEL);
    }

    /** @param used richieste, token inviati e token generati: i primi tre fino a che la misura comincia, gli altri tre dopo */
    static void remember(CosmicSettings.Snapshot s, long chars, long listMs, long readMs, int read, long measureMs, int measured, long... used) {
        if (chars <= 0 || read <= 0 || measured <= 0 || listMs < 0 || readMs < 0 || measureMs <= 0) return;
        List<Entry> all = load();
        String key = key(s);
        all.removeIf(e -> e.key.equals(key) && e.chars == chars);
        Entry now = new Entry();
        now.key = key;
        now.chars = chars;
        now.listMs = listMs;
        now.readMs = readMs / read;
        now.measureMs = measureMs / measured;
        for (int i = 0; i < 3 && used.length == 6; i++) {
            now.read[i] = used[i] / (double) read;
            now.measure[i] = used[i + 3] / (double) measured;
        }
        all.add(now);
        StringBuilder sb = new StringBuilder();
        for (Entry e : all.subList(Math.max(0, all.size() - KEPT), all.size())) {
            sb.append(e.key).append('\t').append(e.chars).append('\t').append(e.listMs).append('\t').append(e.readMs).append('\t').append(e.measureMs);
            for (double[] part : new double[][]{e.read, e.measure}) for (double d : part) sb.append('\t').append(d);
            sb.append('\n');
        }
        CosmicSettings.saveMemo("pace", sb.toString());
    }

    /**
     * Quanto dura leggere l'elenco degli use case di un documento lungo {@code chars} caratteri.
     * @return -1 se con queste impostazioni non si e' ancora misurato
     */
    static long listMs(CosmicSettings.Snapshot s, long chars) {
        Entry e = closest(s, chars);
        return e == null ? -1 : Math.round(e.listMs * (FIXED_CHARS + chars) / (FIXED_CHARS + e.chars));
    }

    /**
     * Quanto manca, scelto l'ambito: la lettura riguarda tutti gli use case dell'elenco, la misura solo quelli scelti.
     * @return -1 se con queste impostazioni non si e' ancora misurato
     */
    public static long estimateMs(CosmicSettings.Snapshot s, long chars, int listed, int chosen) {
        Entry e = closest(s, chars);
        return e == null ? -1 : e.readMs * listed + e.measureMs * chosen;
    }

    /** Tempo e costo, scelto l'ambito: del costo si dice qualcosa anche la prima volta, perche' chi paga a consumo decide li'. */
    public static Estimate estimate(CosmicSettings.Snapshot s, long chars, int listed, int chosen) {
        Entry e = closest(s, chars);
        if (e != null && e.measure[0] > 0) {
            long[] cost = new long[3];
            for (int i = 0; i < 3; i++) cost[i] = Math.round(e.read[i] * listed + e.measure[i] * chosen);
            return new Estimate(estimateMs(s, chars, listed, chosen), cost, true);
        }
        if (!"accurate".equals(s.get(CosmicSettings.MEASURE_MODE))) return new Estimate(estimateMs(s, chars, listed, chosen), null, false);
        long[] cost = new long[3];
        for (int i = 0; i < 3; i++) cost[i] = Math.round(TYPICAL[i] * chosen);
        return new Estimate(estimateMs(s, chars, listed, chosen), cost, false);
    }

    private static Entry closest(CosmicSettings.Snapshot s, long chars) {
        Entry best = null;
        double distance = Double.MAX_VALUE;
        String key = key(s);
        for (Entry e : load()) {
            if (!e.key.equals(key)) continue;
            double d = Math.abs(Math.log((double) Math.max(1, chars) / e.chars));
            if (d <= distance) {                         // a pari distanza il piu' recente
                best = e;
                distance = d;
            }
        }
        return best;
    }

    private static List<Entry> load() {
        List<Entry> out = new ArrayList<>();
        for (String line : CosmicSettings.memo("pace").split("\n")) {
            String[] f = line.split("\t");
            if (f.length != 11) continue;
            try {
                Entry e = new Entry();
                e.key = f[0];
                e.chars = Math.max(1, Long.parseLong(f[1]));
                e.listMs = Long.parseLong(f[2]);
                e.readMs = Long.parseLong(f[3]);
                e.measureMs = Long.parseLong(f[4]);
                for (int i = 0; i < 3; i++) {
                    e.read[i] = Double.parseDouble(f[5 + i]);
                    e.measure[i] = Double.parseDouble(f[8 + i]);
                }
                out.add(e);
            } catch (NumberFormatException ignored) { /* riga illeggibile: come se non ci fosse */ }
        }
        return out;
    }
}
