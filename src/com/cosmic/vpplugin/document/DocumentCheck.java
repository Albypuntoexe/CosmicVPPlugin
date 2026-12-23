package com.cosmic.vpplugin.document;

import com.cosmic.vpplugin.i18n.Msg;

import java.io.File;
import java.io.IOException;

/** Il controllo di un documento appena scelto, prima di chiamare l'LLM: formato, dimensione, testo leggibile. */
public final class DocumentCheck {

    /** Un file di requisiti non ci arriva: oltre c'e' quasi sempre un file sbagliato, e la lettura riempirebbe la memoria di VP. */
    static final long MAX_BYTES = 100L * 1024 * 1024;
    /** Meno di cosi' non e' una specifica di use case. */
    static final int MIN_CHARS = 200;
    /** Oltre, il documento e le istruzioni non stanno nel contesto consigliato (65536 token, circa 4 caratteri l'uno, risposta compresa). */
    static final int LONG_CHARS = 160_000;

    public final File file;
    /** false = l'analisi non puo' partire con questo file. */
    public final boolean ok;
    /** Che cosa dire a chi lo ha scelto. */
    public final String message;
    /** true se si puo' partire, ma con un avviso. */
    public final boolean warning;

    private DocumentCheck(File file, boolean ok, boolean warning, String message) {
        this.file = file;
        this.ok = ok;
        this.warning = warning;
        this.message = message;
    }

    /** Legge il file: da chiamare fuori dal thread grafico. Non lancia eccezioni. */
    public static DocumentCheck of(File file) {
        String name = file.getName();
        if (!file.isFile()) return bad(file, Msg.get("check.missing", name));
        if (!DocumentParserFactory.isSupported(file)) return bad(file, Msg.get("check.format", name));
        if (file.length() == 0) return bad(file, Msg.get("check.empty", name));
        if (file.length() > MAX_BYTES) return bad(file, Msg.get("check.big", name, file.length() / (1024 * 1024)));
        try {
            int chars = DocumentParserFactory.extractText(file).trim().length();
            if (chars < MIN_CHARS) return bad(file, Msg.get("check.noText", name));
            String size = String.format(java.util.Locale.ROOT, "%,d", chars).replace(',', "en".equals(Msg.language()) ? ',' : '.');
            return new DocumentCheck(file, true, chars > LONG_CHARS, Msg.get(chars > LONG_CHARS ? "check.long" : "check.ok", name, size));
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return bad(file, Msg.get("check.unreadable", name, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private static DocumentCheck bad(File file, String message) { return new DocumentCheck(file, false, false, message); }
}
