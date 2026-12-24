package com.cosmic.vpplugin.document;

import com.cosmic.vpplugin.i18n.Msg;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Estrazione per file di testo semplice (.txt) o JSON di requisiti gia'
 * strutturato (.json). E' la stessa logica che prima viveva direttamente in
 * {@code CosmicAnalyzerDialogHandler.readFileOrNull}: qui e' stata estratta
 * cosi' da essere selezionabile dalla {@link DocumentParserFactory} insieme
 * ai nuovi formati (Epic 1) senza duplicare codice nella UI.
 */
public final class PlainTextDocumentParser implements DocumentParser {

    @Override
    public boolean supports(File file) {
        String name = file.getName().toLowerCase();
        return name.endsWith(".txt") || name.endsWith(".json");
    }

    @Override
    public String extractText(File file) throws IOException {
        String content = decode(Files.readAllBytes(file.toPath())).trim();
        if (content.isEmpty()) {
            throw new IOException(Msg.get("file.empty", file.getName()));
        }
        return content;
    }

    /** UTF-8 (o UTF-16 con il suo segno iniziale); se i byte non lo sono, la codifica "ANSI" di Windows. Il segno iniziale non e' testo. */
    static String decode(byte[] bytes) {
        boolean little = bytes.length > 1 && bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xFE;
        boolean big = bytes.length > 1 && bytes[0] == (byte) 0xFE && bytes[1] == (byte) 0xFF;
        String text;
        try {
            text = (little || big ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8).newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            text = new String(bytes, Charset.forName("windows-1252"));
        }
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }
}
