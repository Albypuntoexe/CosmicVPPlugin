package com.cosmic.vpplugin.i18n;

import java.util.ListResourceBundle;

/**
 * v10.1.4 (R13) - Accesso ai testi dell'interfaccia: {@code Msg.get("chiave", argomenti...)}, con i segnaposto {@code {0}}, {@code {1}}.
 * Sostituzione semplice, non {@code MessageFormat}: gli apostrofi dell'italiano restano tali. La lingua e' l'italiano finche' la S7 non
 * completa la traduzione e aggiunge il selettore. Le classi dei testi si istanziano direttamente (niente ricerca per nome, che dipende
 * dal class loader con cui VP carica il plugin).
 */
public final class Msg {

    private static volatile ListResourceBundle bundle = new Messages_it();

    private Msg() { }

    /** "en" = inglese, altro = italiano. */
    public static void setLanguage(String language) {
        bundle = "en".equalsIgnoreCase(language) ? new Messages_en() : new Messages_it();
    }

    /** Il testo della chiave; una chiave sconosciuta torna com'e' (si vede subito, e un test la cerca). */
    public static String get(String key, Object... args) {
        String text = bundle.containsKey(key) ? bundle.getString(key) : key;
        for (int i = 0; i < args.length; i++) text = text.replace("{" + i + "}", String.valueOf(args[i]));
        return text;
    }

    /** Il testo di una chiave in ogni lingua, con i segnaposto: per riconoscere un messaggio gia' scritto (il log salvato nel progetto). */
    public static String[] inAllLanguages(String key) {
        return new String[]{new Messages_it().getString(key), new Messages_en().getString(key)};
    }
}
