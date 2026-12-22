package com.cosmic.vpplugin.service;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Il log grezzo: cosmic.log nella cartella del plugin, con tutto cio' che succede da quando si apre Visual Paradigm. Riparte da zero a ogni
 * apertura; quello della volta prima resta in cosmic-previous.log, perche' dopo un blocco la prima cosa che si fa e' riaprire. Il pannello
 * mostra solo le frasi per chi misura. Mai la chiave API ne' il testo del documento per intero.
 */
public final class TechLog {

    static final String NAME = "cosmic.log";
    static final String PREVIOUS = "cosmic-previous.log";

    private static File file;
    private static Writer out;

    private TechLog() { }

    /** All'avvio: la cartella del plugin. Prima di questa chiamata (e nei test) non si scrive niente. */
    public static synchronized void open(File dir, String title) {
        close();
        if (dir == null || !dir.isDirectory()) return;
        File f = new File(dir, NAME);
        try {
            if (f.isFile()) Files.move(f.toPath(), new File(dir, PREVIOUS).toPath(), StandardCopyOption.REPLACE_EXISTING);
            out = Files.newBufferedWriter(f.toPath(), StandardCharsets.UTF_8);
            file = f;
        } catch (IOException | RuntimeException e) {
            close();                                       // cartella non scrivibile: si rinuncia, il plugin non ne risente
            return;
        }
        add(title);
    }

    public static synchronized void close() {
        try {
            if (out != null) out.close();
        } catch (IOException e) {
            // niente da salvare: ogni riga e' gia' su disco
        }
        out = null;
        file = null;
    }

    /** Dove sta il file; "" se non si scrive. */
    public static synchronized String path() {
        return file == null ? "" : file.getPath();
    }

    public static synchronized void add(String line) {
        if (out == null) return;
        try {
            // un'intestazione HTTP non valida finisce per intero nel messaggio dell'eccezione, chiave compresa
            String safe = String.valueOf(line).replaceAll("Bearer\\s+[^\\s\"]+", "Bearer ***").replaceAll("\\bsk-[A-Za-z0-9_-]{8,}", "sk-***");
            out.write(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date()) + " [" + Thread.currentThread().getName() + "] " + safe
                    + System.lineSeparator());
            out.flush();                                   // se Visual Paradigm si blocca, le ultime righe ci sono
        } catch (IOException e) {
            // disco pieno o file occupato: si perde la riga, non l'analisi
        }
    }

    /** Un errore con tutta la traccia. */
    public static void error(String what, Throwable e) {
        StringWriter trace = new StringWriter();
        e.printStackTrace(new PrintWriter(trace));
        add(what + ": " + trace.toString().trim());
    }
}
