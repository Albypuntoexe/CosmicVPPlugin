package com.cosmic.vpplugin.settings;

import com.cosmic.vpplugin.service.TechLog;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * Impostazioni del plugin, salvate con {@link java.util.prefs.Preferences} (per utente del sistema operativo).
 *
 * <ul>
 *   <li>Una tabella sola chiave -&gt; default ({@link #DEFAULTS}); validazione, esporta e importa sono funzioni pure su una mappa, cosi' i
 *       test non toccano le preferenze dell'utente.</li>
 *   <li>Un'analisi usa la fotografia ({@link Snapshot}) presa quando parte: cio' che si salva durante l'analisi vale dalla successiva.</li>
 *   <li>Il nodo e' indicato con un percorso esplicito e non con {@code userNodeForPackage}: non dipende dal class loader con cui VP
 *       carica il plugin.</li>
 *   <li><b>Sicurezza:</b> la API key e' salvata in chiaro nelle preferenze utente del sistema operativo; non entra nei file esportati.</li>
 * </ul>
 *
 * La classe non dipende da Swing ne' dall'Open API di VP.
 */
public final class CosmicSettings {

    public static final String DEFAULT_ENDPOINT = "http://127.0.0.1:1234/v1/chat/completions";
    public static final String DEFAULT_MODEL = "openai/gpt-oss-20b";
    /** Un modello locale da 20B con prompt few-shot da ~3k token + ragionamento puo' impiegare minuti per chiamata. */
    public static final int DEFAULT_TIMEOUT_SEC = 900;
    public static final int MIN_TIMEOUT_SEC = 5;
    public static final int MAX_TIMEOUT_SEC = 7200;

    public static final String ENDPOINT = "endpointUrl";
    public static final String MODEL = "modelName";
    public static final String API_KEY = "apiKey";
    public static final String TIMEOUT = "timeoutSec";
    public static final String PARALLEL = "llm.parallel";
    /** "accurate" (una richiesta per frase) o "fast" (una per processo funzionale). */
    public static final String MEASURE_MODE = "measure.mode";
    public static final String PROXY_MODE = "proxy.mode";
    public static final String PROXY_HOST = "proxy.host";
    public static final String PROXY_PORT = "proxy.port";
    public static final String MEASURER = "report.measurer";
    public static final String ORGANIZATION = "report.organization";
    public static final String DRAW_DIAGRAMS = "diagrams.generate";
    /** Quando nascono i diagrammi di attivita': "all", "demand" o "none" ({@code ActivityDiagrams}). */
    public static final String ACTIVITY_DIAGRAMS = "diagrams.activity";
    /** I diagrammi di tutta la misura, a misura finita. */
    public static final String CONTEXT_DIAGRAM = "diagrams.context", CLASS_DIAGRAM = "diagrams.classes";
    public static final String CFP_LABELS = "diagrams.cfpLabels";
    public static final String CONFLICT_NOTES = "diagrams.conflictNotes";
    public static final String EXPORT_DIR = "export.folder";
    public static final String EXPORT_OPEN = "export.openAfter";
    /** "auto" (la lingua del sistema), "it" o "en": interfaccia, log e report. */
    public static final String LANGUAGE = "ui.language";

    /** Chiave -&gt; default. */
    public static final Map<String, String> DEFAULTS;

    static {
        Map<String, String> d = new LinkedHashMap<>();
        d.put(ENDPOINT, DEFAULT_ENDPOINT);
        d.put(MODEL, DEFAULT_MODEL);
        d.put(API_KEY, "");
        d.put(TIMEOUT, String.valueOf(DEFAULT_TIMEOUT_SEC));
        d.put(PARALLEL, "1");      // P-10.1.27: con piu' richieste insieme il server da' risposte diverse a ogni lettura
        d.put(MEASURE_MODE, "accurate");
        d.put(PROXY_MODE, "system");
        d.put(PROXY_HOST, "");
        d.put(PROXY_PORT, "8080");
        d.put(MEASURER, "");
        d.put(ORGANIZATION, "");
        d.put(DRAW_DIAGRAMS, "true");
        d.put(ACTIVITY_DIAGRAMS, "all");
        d.put(CONTEXT_DIAGRAM, "true");
        d.put(CLASS_DIAGRAM, "true");
        d.put(CFP_LABELS, "true");
        d.put(CONFLICT_NOTES, "true");
        d.put(EXPORT_DIR, "");
        d.put(EXPORT_OPEN, "false");
        d.put(LANGUAGE, "auto");
        DEFAULTS = Collections.unmodifiableMap(d);
    }

    private static final String NODE_PATH = "com/cosmic/vpplugin/llm";

    private CosmicSettings() { }

    /** Fotografia immutabile delle impostazioni. */
    public static final class Snapshot {
        public final String endpointUrl;
        public final String modelName;
        /** Mai null; stringa vuota = nessuna autenticazione. */
        public final String apiKey;
        public final int timeoutSec;
        private final Map<String, String> values;

        private Snapshot(String endpointUrl, String modelName, Map<String, String> values) {
            this.endpointUrl = endpointUrl;
            this.modelName = modelName;
            this.apiKey = values.get(API_KEY);
            this.timeoutSec = Integer.parseInt(values.get(TIMEOUT));
            this.values = values;
        }

        public boolean hasApiKey() {
            return !apiKey.trim().isEmpty();
        }

        public String get(String key) {
            return values.get(key);
        }

        public int getInt(String key) {
            return Integer.parseInt(values.get(key));
        }

        public boolean is(String key) {
            return "true".equals(values.get(key));
        }

        /** Tutte le voci, per la scheda e l'esportazione (copia). */
        public Map<String, String> values() {
            return new LinkedHashMap<>(values);
        }

        /** Il proxy da dare al client HTTP; null = non impostarlo (il default di Java, cioe' quello di sistema). */
        public ProxySelector proxySelector() {
            switch (values.get(PROXY_MODE)) {
                case "none":
                    return java.net.http.HttpClient.Builder.NO_PROXY;
                case "manual":
                    return ProxySelector.of(InetSocketAddress.createUnresolved(values.get(PROXY_HOST), getInt(PROXY_PORT)));
                default:
                    return null;
            }
        }
    }

    private static Preferences node() {
        return Preferences.userRoot().node(NODE_PATH);
    }

    private static volatile String endpointOverride;
    private static volatile String modelOverride;

    /**
     * Mega change S1 - Endpoint e modello solo in memoria, per gli harness delle batterie: le preferenze dell'utente non si toccano.
     * Null = il valore salvato. Il plugin non lo chiama.
     */
    public static void override(String endpointUrl, String modelName) {
        endpointOverride = endpointUrl == null ? null : normalizeEndpoint(endpointUrl);
        modelOverride = modelName == null || modelName.trim().isEmpty() ? null : modelName.trim();
    }

    private static volatile Map<String, String> storedOverride;

    /**
     * Valori al posto di quelli salvati, solo in memoria: per i test (non leggono ne' scrivono le preferenze dell'utente). Null = le
     * preferenze. Il plugin non lo chiama.
     */
    public static void overrideStored(Map<String, String> values) {
        storedOverride = values == null ? null : new LinkedHashMap<>(values);
    }

    /** Legge le impostazioni; per ogni valore mancante o non valido usa il default. Non lancia mai eccezioni. */
    public static Snapshot load() {
        if (storedOverride != null) return of(storedOverride);
        Map<String, String> stored = new LinkedHashMap<>();
        try {
            Preferences p = node();
            for (String key : DEFAULTS.keySet()) {
                String v = p.get(key, null);
                if (v != null) stored.put(key, v);
            }
        } catch (RuntimeException e) {
            // Preferences non disponibile (ambiente ristretto): si lavora con i default.
            TechLog.add("Preferences non leggibili, uso i default: " + e);
        }
        return of(stored);
    }

    /** La fotografia di una mappa di valori salvati: cio' che manca o non e' valido diventa il default. Pura (a parte l'override). */
    public static Snapshot of(Map<String, String> stored) {
        Map<String, String> v = new LinkedHashMap<>(DEFAULTS);
        for (String key : DEFAULTS.keySet()) {
            String raw = stored.get(key);
            if (raw == null) continue;
            try {
                v.put(key, check(key, raw));
            } catch (IllegalArgumentException e) {
                // valore salvato non valido: resta il default
            }
        }
        if ("manual".equals(v.get(PROXY_MODE)) && v.get(PROXY_HOST).isEmpty()) v.put(PROXY_MODE, "system");
        String endpoint = endpointOverride != null ? endpointOverride : v.get(ENDPOINT);
        String model = modelOverride != null ? modelOverride : v.get(MODEL);
        return new Snapshot(endpoint, model, v);
    }

    /** Controlla e normalizza tutte le voci note di {@code input}; una sola non valida = eccezione con un messaggio per l'utente. */
    public static Map<String, String> validate(Map<String, String> input) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : input.entrySet()) {
            if (DEFAULTS.containsKey(e.getKey())) out.put(e.getKey(), check(e.getKey(), e.getValue()));
        }
        if ("manual".equals(out.get(PROXY_MODE)) && out.getOrDefault(PROXY_HOST, "").isEmpty()) {
            throw new IllegalArgumentException(Msg.get("set.error.proxyHost"));
        }
        return out;
    }

    private static final List<String> BOOLEANS = Arrays.asList(DRAW_DIAGRAMS, CFP_LABELS, CONFLICT_NOTES, EXPORT_OPEN);

    private static String check(String key, String raw) {
        String t = raw == null ? "" : raw.trim();
        if (BOOLEANS.contains(key)) return choice(key, t.toLowerCase(), "true", "false");
        switch (key) {
            case ENDPOINT:
                return normalizeEndpoint(t);
            case MODEL:
                if (t.isEmpty()) throw new IllegalArgumentException(Msg.get("set.error.model"));
                return t;
            case TIMEOUT:
                return range("set.timeout", t, MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC);
            case PARALLEL:
                return range("set.parallel", t, 1, 8);
            case PROXY_PORT:
                return range("set.proxyPort", t, 1, 65535);
            case MEASURE_MODE:
                return choice(key, t, "accurate", "fast");
            case ACTIVITY_DIAGRAMS:
                return choice(key, t, "all", "demand", "none");
            case PROXY_MODE:
                return choice(key, t, "system", "none", "manual");
            case LANGUAGE:
                return choice(key, t, "auto", "it", "en");
            default:
                return t;
        }
    }

    private static String range(String labelKey, String t, int min, int max) {
        try {
            int n = Integer.parseInt(t);
            if (n >= min && n <= max) return String.valueOf(n);
        } catch (NumberFormatException e) {
            // stesso messaggio del valore fuori intervallo
        }
        throw new IllegalArgumentException(Msg.get("set.error.range", Msg.get(labelKey), min, max));
    }

    private static String choice(String key, String t, String... allowed) {
        for (String a : allowed) if (a.equals(t)) return t;
        throw new IllegalArgumentException(Msg.get("set.error.choice", key, t));
    }

    /**
     * Valida e salva le voci indicate (le altre restano). Un valore uguale al default si toglie dalle preferenze.
     *
     * @return le voci come sono state salvate (l'URL puo' differire da quello digitato)
     * @throws IllegalArgumentException con un messaggio per l'utente se un campo non e' valido (niente viene scritto)
     */
    public static Map<String, String> save(Map<String, String> input) {
        Map<String, String> ok = validate(input);
        try {
            Preferences p = node();
            for (String old : p.keys()) if (!DEFAULTS.containsKey(old)) p.remove(old);          // voci di versioni precedenti
            for (Map.Entry<String, String> e : ok.entrySet()) {
                if (e.getValue().equals(DEFAULTS.get(e.getKey()))) p.remove(e.getKey());
                else p.put(e.getKey(), e.getValue());
            }
            p.flush();
        } catch (BackingStoreException | RuntimeException e) {
            throw new IllegalArgumentException(Msg.get("set.error.save", e.getMessage()), e);
        }
        return ok;
    }

    /** Ripristina i valori di default (la API key viene cancellata). */
    public static void resetToDefaults() {
        try {
            Preferences p = node();
            p.clear();
            p.flush();
        } catch (BackingStoreException | RuntimeException e) {
            TechLog.add("Reset preferenze non riuscito: " + e);
        }
    }

    /** Dove l'utente ha lasciato il pannello ridotto; null = mai spostato. */
    public static java.awt.Point dotPosition() {
        try {
            String[] xy = memo("dotFromCorner").split(",");
            return xy.length == 2 ? new java.awt.Point(Integer.parseInt(xy[0]), Integer.parseInt(xy[1])) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static void saveDotPosition(java.awt.Point p) { saveMemo("dotFromCorner", p.x + "," + p.y); }

    private static final int RECENT = 5;

    /** Gli ultimi documenti usati, dal piu' recente; quelli che non ci sono piu' non compaiono. */
    public static List<java.io.File> recentDocuments() {
        List<java.io.File> out = new java.util.ArrayList<>();
        for (String path : memo("recent").split("\n")) {
            java.io.File f = new java.io.File(path);
            if (!path.isEmpty() && f.isFile()) out.add(f);
        }
        return out;
    }

    public static void addRecentDocument(java.io.File file) {
        java.util.LinkedHashSet<String> paths = new java.util.LinkedHashSet<>();
        paths.add(file.getAbsolutePath());
        for (String path : memo("recent").split("\n")) if (!path.isEmpty()) paths.add(path);
        List<String> kept = new java.util.ArrayList<>(paths);
        saveMemo("recent", String.join("\n", kept.subList(0, Math.min(RECENT, kept.size()))));
    }

    /** Cio' che il plugin ricorda da solo; sta in un nodo suo: non sono voci del modulo ne' dei file esportati. "" se non c'e'. */
    public static String memo(String key) {
        Map<String, String> test = storedOverride;
        if (test != null) return test.getOrDefault("memo." + key, "");
        try {
            return node().node("window").get(key, "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    public static void saveMemo(String key, String value) {
        Map<String, String> test = storedOverride;
        if (test != null) {
            test.put("memo." + key, value);
            return;
        }
        try {
            node().node("window").put(key, value);
        } catch (RuntimeException e) {
            TechLog.add("\"" + key + "\" non salvato: " + e);          // per esempio oltre gli 8 KB di una preferenza
        }
    }

    /** Le impostazioni come JSON, senza la API key: per condividerle o portarle su un altro computer. */
    public static String exportJson(Map<String, String> values) {
        StringBuilder sb = new StringBuilder("{");
        for (String key : DEFAULTS.keySet()) {
            String v = values.get(key);
            if (v == null || API_KEY.equals(key)) continue;
            sb.append(sb.length() == 1 ? "\n" : ",\n").append("  ").append(quote(key)).append(": ").append(quote(v));
        }
        return sb.append("\n}\n").toString();
    }

    /** Le voci di un file esportato, controllate; chiavi sconosciute e API key si ignorano. */
    public static Map<String, String> importJson(String json) {
        Map<String, String> raw = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, Object> e : MiniJsonParser.parseObject(json == null ? "" : json.replace("\uFEFF", "")).entrySet()) {
                if (DEFAULTS.containsKey(e.getKey()) && !API_KEY.equals(e.getKey())) raw.put(e.getKey(), String.valueOf(e.getValue()));
            }
            if (raw.isEmpty()) throw new IllegalArgumentException("{}");
            return validate(raw);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(Msg.get("set.error.import", e.getMessage()), e);
        }
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    /**
     * Controlla che l'URL sia http(s) con host e lo completa: si puo' scrivere l'indirizzo base cosi' come lo danno i fornitori
     * ("http://127.0.0.1:1234", "https://api.openai.com/v1", "https://openrouter.ai/api/v1").
     */
    public static String normalizeEndpoint(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) throw new IllegalArgumentException(Msg.get("set.error.endpoint.empty"));
        URI uri;
        try {
            uri = URI.create(t);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(Msg.get("set.error.endpoint.bad", t));
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https")) || uri.getHost() == null) {
            throw new IllegalArgumentException(Msg.get("set.error.endpoint.scheme", DEFAULT_ENDPOINT));
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceFirst("/+$", "");
        if (path.endsWith("/chat/completions")) return t;
        String base = t.replaceFirst("[?#].*$", "").replaceFirst("/+$", "");
        return base + (path.isEmpty() ? "/v1/chat/completions" : "/chat/completions");
    }

    /** Il nome proposto per il report: progetto e data, senza caratteri vietati. */
    public static String exportFileName(String project, String date) {
        return ((project == null || project.isEmpty() ? "cosmic" : project) + "_" + date).replaceAll("[\\\\/:*?\"<>|]", "_").trim() + ".xlsx";
    }
}
