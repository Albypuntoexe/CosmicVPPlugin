package com.cosmic.vpplugin.i18n;

import java.util.ListResourceBundle;
import java.util.Locale;

/**
 * I testi dell'interfaccia: {@code Msg.get("chiave", argomenti...)}, con i segnaposto {@code {0}}, {@code {1}}. Sostituzione semplice, non
 * {@code MessageFormat}: gli apostrofi dell'italiano restano tali. Senza {@link #setLanguage} la lingua e' l'italiano: cosi' i test e gli
 * strumenti danno sempre gli stessi testi. Le classi dei testi si istanziano direttamente (niente ricerca per nome, che dipende dal class
 * loader con cui VP carica il plugin).
 */
public final class Msg {

    private static final ListResourceBundle ITALIAN = new Messages_it(), ENGLISH = new Messages_en();
    private static volatile ListResourceBundle bundle = ITALIAN;

    private Msg() { }

    /** "en" = inglese, "auto" = la lingua del sistema (inglese se non e' l'italiano), altro = italiano. */
    public static void setLanguage(String language) {
        String l = "auto".equalsIgnoreCase(language) ? Locale.getDefault(Locale.Category.DISPLAY).getLanguage() : language;
        boolean english = "auto".equalsIgnoreCase(language) ? !"it".equals(l) : "en".equalsIgnoreCase(l);
        bundle = english ? ENGLISH : ITALIAN;
    }

    /** "it" o "en". */
    public static String language() { return bundle == ENGLISH ? "en" : "it"; }

    /** Un numero grande con i separatori della lingua: 2.600.000. */
    public static String number(long n) {
        return java.text.NumberFormat.getIntegerInstance(bundle == ENGLISH ? java.util.Locale.ENGLISH : java.util.Locale.ITALY).format(n);
    }

    /** Il testo della chiave; una chiave sconosciuta torna com'e' (si vede subito, e un test la cerca). */
    public static String get(String key, Object... args) {
        String text = bundle.containsKey(key) ? bundle.getString(key) : key;
        return args.length == 0 ? text : fill(text, args);
    }

    /** Un messaggio con un numero, che e' anche il segnaposto {0}: per 1 vale la chiave con ".one", se c'e'. */
    public static String count(String key, long n, Object... more) {
        Object[] args = new Object[more.length + 1];
        args[0] = n;
        System.arraycopy(more, 0, args, 1, more.length);
        return get(n == 1 && bundle.containsKey(key + ".one") ? key + ".one" : key, args);
    }

    /** Una passata sola: un "{1}" scritto nel documento e finito in un argomento non e' un segnaposto. */
    private static String fill(String text, Object[] args) {
        StringBuilder sb = new StringBuilder(text.length() + 32);
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '{' && i + 2 < text.length() && text.charAt(i + 2) == '}' && Character.isDigit(text.charAt(i + 1))
                    && text.charAt(i + 1) - '0' < args.length) {
                sb.append(args[text.charAt(i + 1) - '0']);
                i += 3;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** Il testo di una chiave in ogni lingua, con i segnaposto: per riconoscere un messaggio gia' scritto (il log salvato nel progetto). */
    public static String[] inAllLanguages(String key) {
        return new String[]{ITALIAN.getString(key), ENGLISH.getString(key)};
    }
}
