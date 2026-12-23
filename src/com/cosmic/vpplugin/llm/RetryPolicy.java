package com.cosmic.vpplugin.llm;

import com.cosmic.vpplugin.i18n.Msg;

/** Quando e dopo quanto si ripete una richiesta fallita. Vale per la lettura del documento e per la misura. */
public final class RetryPolicy {

    public static final int ATTEMPTS = 3;
    /** Limite di richieste al minuto dei servizi a consumo (HTTP 429): l'attesa e' lunga ma il server risponde. */
    private static final int BUSY_ATTEMPTS = 5;
    private static final long MAX_BUSY_WAIT_MS = 120_000;

    /** Le attese di base; i test le accorciano. */
    public static volatile long waitMs = 5_000;
    public static volatile long busyWaitMs = 20_000;

    private RetryPolicy() { }

    /** Errori del server che possono passare da soli. Il credito esaurito e' un 429 che non passa. */
    public static boolean temporary(int status, String body) {
        return status >= 500 || status == 408 || status == 429 && !noCredit(status, body);
    }

    public static boolean noCredit(int status, String body) {
        return status == 402 || status == 429 && body != null && body.contains("insufficient_quota");
    }

    /** Che cosa puo' fare l'utente per un errore che non passa da solo (con uno spazio davanti); "" se non si sa. */
    public static String hint(int status, String body) {
        if (noCredit(status, body)) return " " + Msg.get("llm.hint.credit");
        switch (status) {
            case 400: case 422: return " " + Msg.get("llm.hint.request");
            case 401: case 403: return " " + Msg.get("llm.hint.key");
            case 404: return " " + Msg.get("llm.hint.address");
            default: return "";
        }
    }

    /**
     * Quanto aspettare la prima risposta di una richiesta della misura, in secondi (P-10.1.74: una richiesta persa costava 15 minuti di
     * silenzio). Viste almeno {@value #KNOWN_ANSWERS} risposte, venti volte la piu' lenta, mai meno di due minuti ne' piu' dell'attesa
     * scelta nelle impostazioni. Vale solo per il primo tentativo: dal secondo si aspetta quanto dicono le impostazioni.
     */
    public static int firstWaitSec(int answersSeen, long slowestMs, int settingSec) {
        if (answersSeen < KNOWN_ANSWERS) return settingSec;
        return (int) Math.min(settingSec, Math.max(120, slowestMs * 20 / 1000));
    }

    private static final int KNOWN_ANSWERS = 20;

    /** @param status 0 = nessuna risposta HTTP */
    public static int attempts(int status) {
        return status == 429 ? BUSY_ATTEMPTS : ATTEMPTS;
    }

    /** L'attesa dopo il tentativo {@code attempt} (da 1): raddoppia, oppure quella chiesta dal server con Retry-After. */
    public static long waitAfter(int status, String retryAfter, int attempt) {
        if (status != 429) return waitMs << (attempt - 1);
        long asked = 0;
        try {
            if (retryAfter != null) asked = (long) (Double.parseDouble(retryAfter.trim()) * 1000);
        } catch (NumberFormatException e) {
            // Retry-After puo' essere una data: si usa l'attesa di base
        }
        return Math.min(MAX_BUSY_WAIT_MS, asked > 0 ? asked : busyWaitMs << (attempt - 1));
    }
}
