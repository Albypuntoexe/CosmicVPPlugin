package com.cosmic.vpplugin.report;

import com.cosmic.vpplugin.document.LmStudioStructureClient;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * v10.1.4 (PROMPT_MEGA §5.2, 2.6, gruppo 5; P-10.1.22) - Il pacchetto di diagnosi: report, log, impostazioni senza API key e le chiamate
 * all'LLM nel formato di {@code test/battery/proxy.py}, cosi' un run fatto su VP si rigioca senza il modello.
 */
public final class DiagnosticPackage {

    private static final String README = "Pacchetto di diagnosi del plugin Cosmic AI.\n"
            + "\n"
            + "report.xlsx        la misura\n"
            + "log.txt            il log delle analisi tenute nel progetto\n"
            + "impostazioni.json  le impostazioni (senza API key)\n"
            + "calls.jsonl        le chiamate all'LLM dell'ultima analisi\n"
            + "\n"
            + "Per rigiocare le chiamate senza il modello: estrarre calls.jsonl in una cartella e lanciare\n"
            + "  python -I proxy.py rigioca --dir <cartella> --port 1235\n"
            + "poi puntare il plugin (o StructureHarness / MeasureHarness, opzione --endpoint) a http://127.0.0.1:1235 .\n";

    private DiagnosticPackage() { }

    public static void write(OutputStream out, byte[] xlsx, String log, String settingsJson, List<CallLog.Call> calls) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            entry(zip, "LEGGIMI.txt", README.getBytes(StandardCharsets.UTF_8));
            if (xlsx != null) entry(zip, "report.xlsx", xlsx);
            entry(zip, "log.txt", log.getBytes(StandardCharsets.UTF_8));
            entry(zip, "impostazioni.json", settingsJson.getBytes(StandardCharsets.UTF_8));
            StringBuilder jsonl = new StringBuilder();
            int seq = 0;
            for (CallLog.Call c : calls) jsonl.append(line(++seq, c)).append('\n');
            entry(zip, "calls.jsonl", jsonl.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Una riga come quelle scritte da proxy.py. */
    public static String line(int seq, CallLog.Call c) {
        return "{\"seq\":" + seq + ",\"key\":\"" + key("POST", c.path, c.request) + "\",\"method\":\"POST\",\"path\":"
                + LmStudioStructureClient.quote(c.path) + ",\"status\":" + c.status + ",\"ms\":" + c.millis
                + ",\"request\":" + LmStudioStructureClient.quote(c.request)
                + ",\"response\":" + LmStudioStructureClient.quote(c.response) + "}";
    }

    /** La chiave di proxy.py ({@code key_of}): sha256 di "METODO percorso\n" + corpo, primi 24 caratteri. */
    public static String key(String method, String path, String body) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            d.update((method + " " + path + "\n").getBytes(StandardCharsets.UTF_8));
            byte[] h = d.digest(body.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i++) b.append(String.format("%02x", h[i]));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void entry(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }
}
