package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.settings.CosmicSettings;

/**
 * Quanto e' durata l'ultima analisi finita, per use case: serve a stimare la prossima quando si sceglie l'ambito. Vale solo per lo stesso
 * server, modello e modo di misura.
 */
public final class Pace {

    private Pace() { }

    private static String key(CosmicSettings.Snapshot s) {
        return s.endpointUrl + " " + s.modelName + " " + s.get(CosmicSettings.MEASURE_MODE) + " " + s.get(CosmicSettings.PARALLEL);
    }

    static void remember(CosmicSettings.Snapshot s, long readMs, int read, long measureMs, int measured) {
        if (read <= 0 || measured <= 0 || readMs < 0 || measureMs <= 0) return;
        CosmicSettings.saveMemo("pace", key(s) + "\n" + readMs / read + "\n" + measureMs / measured);
    }

    /**
     * Quanto manca, scelto l'ambito: la lettura riguarda tutti gli use case dell'elenco, la misura solo quelli scelti.
     * @return -1 se con queste impostazioni non si e' ancora misurato
     */
    public static long estimateMs(CosmicSettings.Snapshot s, int listed, int chosen) {
        String[] saved = CosmicSettings.memo("pace").split("\n");
        if (saved.length != 3 || !saved[0].equals(key(s))) return -1;
        try {
            return Long.parseLong(saved[1]) * listed + Long.parseLong(saved[2]) * chosen;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
