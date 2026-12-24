package com.cosmic.vpplugin.persistence;

import com.cosmic.vpplugin.i18n.Msg;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.IProjectProperties;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * I dati del plugin dentro il .vpp, nelle proprieta' del progetto: compressi (gzip + base64), scritti solo se cambiati.
 * La sonda in VP 18.1 ({@code out/mega/sonda/ESITO.md}) ha mostrato che le proprieta' tornano identiche e si leggono subito, anche
 * scritte in {@code projectPreSave}; i tagged value no (43 s al primo accesso dopo la riapertura).
 */
public final class ProjectData {

    public static final String MODEL = "cosmic.model";
    public static final String LOG = "cosmic.log";
    public static final String CHAT = "cosmic.chat";
    public static final String HISTORY = "cosmic.history";
    /** L'ultima scelta dell'ambito di misura. */
    public static final String SCOPE = "cosmic.scope";
    /** Le voci da rivedere segnate come risolte. */
    public static final String REVIEW = "cosmic.review";
    /** Una lettura del documento interrotta: le risposte gia' avute. */
    public static final String READING = "cosmic.reading";
    public static final String[] ALL = {MODEL, LOG, CHAT, HISTORY, SCOPE, REVIEW, READING};

    private static final String PREFIX = "gz1:";

    /** Il deposito di chiavi e testi: le proprieta' di un progetto VP, o una mappa nei test. */
    public interface Store {
        String get(String key);
        void set(String key, String value);
    }

    private ProjectData() { }

    public static Store of(IProject project) {
        final IProjectProperties p = project.getProjectProperties();
        return new Store() {
            @Override public String get(String key) { return p.getProperty(key); }
            @Override public void set(String key, String value) { p.setProperty(key, value); }
        };
    }

    /** null se la chiave non c'e' o e' vuota. */
    public static String read(Store store, String key) {
        String raw = store.get(key);
        if (raw == null || raw.isEmpty()) return null;
        return decode(raw);
    }

    /** Scrive il testo (null = cancella). @return true se qualcosa e' cambiato: solo allora il progetto risulta modificato. */
    public static boolean write(Store store, String key, String text) {
        String encoded = text == null || text.isEmpty() ? "" : encode(text);
        String old = store.get(key);
        if (encoded.equals(old == null ? "" : old)) return false;
        store.set(key, encoded);
        return true;
    }

    /** IProjectProperties non ha un "rimuovi": le chiavi restano vuote. */
    public static int removeAll(Store store) {
        int n = 0;
        for (String key : ALL) if (write(store, key, null)) n++;
        return n;
    }

    public static String encode(String text) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(bytes)) {
                gz.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return PREFIX + Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @throws IllegalArgumentException se il contenuto non e' stato scritto dal plugin o e' rovinato */
    public static String decode(String raw) {
        if (!raw.startsWith(PREFIX)) throw new IllegalArgumentException(Msg.get("log.data.unknown"));
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(raw.substring(PREFIX.length()))))) {
            return new String(gz.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException(Msg.get("log.data.broken", e.getMessage()), e);
        }
    }
}
