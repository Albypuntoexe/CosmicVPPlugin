package com.cosmic.vpplugin.settings;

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
 *   <li>v10.1.4 - Una tabella sola chiave -&gt; default ({@link #DEFAULTS}); validazione, esporta e importa sono funzioni pure su una
 *       mappa, cosi' i test non toccano le preferenze dell'utente.</li>
 *   <li>v10.1.4 - Un'analisi usa la fotografia ({@link Snapshot}) presa quando parte: le impostazioni salvate durante l'analisi valgono
 *       dalla successiva.</li>
 *   <li>Profilo "validato": modello e parametri della misura sono quelli verificati sul ground truth (P-9.4.7), qualunque cosa sia
 *       salvata; "sperimentale" li rende modificabili.</li>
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
    public static final String ATTEMPTS = "llm.attempts";
    public static final String RETRY_WAIT = "llm.retryWaitSec";
    public static final String PARALLEL = "llm.parallel";
    public static final String PROXY_MODE = "proxy.mode";
    public static final String PROXY_HOST = "proxy.host";
    public static final String PROXY_PORT = "proxy.port";
    public static final String PROFILE = "measure.profile";
    public static final String TEMPERATURE = "measure.temperature";
    public static final String REASONING = "measure.reasoning";
    public static final String SCHEMA = "measure.schema";
    public static final String MEASURER = "report.measurer";
    public static final String ORGANIZATION = "report.organization";
    public static final String DRAW_DIAGRAMS = "diagrams.generate";
    public static final String CFP_LABELS = "diagrams.cfpLabels";
    public static final String EXPORT_DIR = "export.folder";
    public static final String EXPORT_NAME = "export.namePattern";
    public static final String EXPORT_OPEN = "export.openAfter";
    public static final String SHEET_MATRIX = "export.sheet.matrix";
    public static final String SHEET_QUALITY = "export.sheet.quality";
    public static final String SHEET_LOG = "export.sheet.log";
    public static final String EXPORT_CSV = "export.csv";
    public static final String DETAILED_LOG = "diag.detailedLog";
    public static final String KEPT_RUNS = "diag.keptRuns";
    public static final String RECORD_CALLS = "diag.recordCalls";

    public static final String VALIDATED = "validated";
    public static final String EXPERIMENTAL = "experimental";

    /** Chiave -&gt; default. Il profilo vuoto si ricava dal modello salvato ({@link #resolveProfile}). */
    public static final Map<String, String> DEFAULTS;

    static {
        Map<String, String> d = new LinkedHashMap<>();
        d.put(ENDPOINT, DEFAULT_ENDPOINT);
        d.put(MODEL, DEFAULT_MODEL);
        d.put(API_KEY, "");
        d.put(TIMEOUT, String.valueOf(DEFAULT_TIMEOUT_SEC));
        d.put(ATTEMPTS, "3");
        d.put(RETRY_WAIT, "5");
        d.put(PARALLEL, "3");
        d.put(PROXY_MODE, "system");
        d.put(PROXY_HOST, "");
        d.put(PROXY_PORT, "8080");
        d.put(PROFILE, "");
        d.put(TEMPERATURE, "0");
        d.put(REASONING, "");
        d.put(SCHEMA, "false");
        d.put(MEASURER, "");
        d.put(ORGANIZATION, "");
        d.put(DRAW_DIAGRAMS, "true");
        d.put(CFP_LABELS, "true");
        d.put(EXPORT_DIR, "");
        d.put(EXPORT_NAME, "{project}_{date}");
        d.put(EXPORT_OPEN, "false");
        d.put(SHEET_MATRIX, "true");
        d.put(SHEET_QUALITY, "true");
        d.put(SHEET_LOG, "true");
        d.put(EXPORT_CSV, "false");
        d.put(DETAILED_LOG, "false");
        d.put(KEPT_RUNS, "5");
        d.put(RECORD_CALLS, "true");
        DEFAULTS = Collections.unmodifiableMap(d);
    }

    private static final String NODE_PATH = "com/cosmic/vpplugin/llm";

    private CosmicSettings() { }

    /** Fotografia immutabile delle impostazioni. */
    public static final class Snapshot {
        public final String endpointUrl;
        /** Il modello che si usa davvero (profilo validato = {@link #DEFAULT_MODEL}; un override degli harness vince). */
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

        public boolean validated() {
            return VALIDATED.equals(values.get(PROFILE));
        }

        /** Tutte le voci, per la scheda, l'esportazione e il pacchetto di diagnosi (copia). */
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

        /** Temperatura, ragionamento, schema e parallelismo come vanno usati: nel profilo validato sono sempre i default. */
        public String effective(String key) {
            return validated() ? DEFAULTS.get(key) : values.get(key);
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
            System.out.println("[COSMIC AI] Preferences non leggibili, uso i default: " + e);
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
        v.put(PROFILE, resolveProfile(v.get(PROFILE), v.get(MODEL)));
        if ("manual".equals(v.get(PROXY_MODE)) && v.get(PROXY_HOST).isEmpty()) v.put(PROXY_MODE, "system");
        String endpoint = endpointOverride != null ? endpointOverride : v.get(ENDPOINT);
        String model = modelOverride != null ? modelOverride : VALIDATED.equals(v.get(PROFILE)) ? DEFAULT_MODEL : v.get(MODEL);
        return new Snapshot(endpoint, model, v);
    }

    /** Un profilo mai scelto: chi ha gia' salvato un altro modello resta libero di usarlo ("sperimentale"). */
    private static String resolveProfile(String stored, String model) {
        if (!stored.isEmpty()) return stored;
        return DEFAULT_MODEL.equals(model) ? VALIDATED : EXPERIMENTAL;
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

    private static final List<String> BOOLEANS = Arrays.asList(SCHEMA, DRAW_DIAGRAMS, CFP_LABELS, EXPORT_OPEN, SHEET_MATRIX,
            SHEET_QUALITY, SHEET_LOG, EXPORT_CSV, DETAILED_LOG, RECORD_CALLS);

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
            case ATTEMPTS:
                return range("set.attempts", t, 1, 10);
            case RETRY_WAIT:
                return range("set.retryWait", t, 1, 120);
            case PARALLEL:
                return range("set.parallel", t, 1, 8);
            case PROXY_PORT:
                return range("set.proxyPort", t, 1, 65535);
            case KEPT_RUNS:
                return range("set.keptRuns", t, 1, 20);
            case PROXY_MODE:
                return choice(key, t, "system", "none", "manual");
            case PROFILE:
                return choice(key, t, "", VALIDATED, EXPERIMENTAL);
            case REASONING:
                return choice(key, t, "", "low", "medium", "high");
            case TEMPERATURE: {
                double d;
                try {
                    d = Double.parseDouble(t.replace(',', '.'));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(Msg.get("set.error.range", Msg.get("set.temperature"), 0, 2));
                }
                if (!(d >= 0 && d <= 2)) throw new IllegalArgumentException(Msg.get("set.error.range", Msg.get("set.temperature"), 0, 2));
                return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
            }
            case EXPORT_NAME:
                if (t.isEmpty() || t.matches(".*[\\\\/:*?\"<>|].*")) throw new IllegalArgumentException(Msg.get("set.error.name", ""));
                return t;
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
            for (String key : DEFAULTS.keySet()) p.remove(key);
            p.flush();
        } catch (BackingStoreException | RuntimeException e) {
            System.out.println("[COSMIC AI] Reset preferenze non riuscito: " + e);
        }
    }

    /** Le impostazioni come JSON, senza la API key: per condividerle e per il pacchetto di diagnosi. */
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
     * Controlla che l'URL sia http(s) con host. Se il percorso e' vuoto, "/" o "/v1" completa con
     * {@code /v1/chat/completions} (es. "http://127.0.0.1:1234" -> endpoint OpenAI-compatibile di LM Studio).
     */
    public static String normalizeEndpoint(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) {
            throw new IllegalArgumentException(Msg.get("set.error.endpoint.empty"));
        }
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
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        String stripped = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        if (stripped.isEmpty() || stripped.equals("/v1")) {
            String base = t.replaceFirst("[?#].*$", "");
            base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
            if (stripped.equals("/v1")) base = base.substring(0, base.length() - 3);
            return base + "/v1/chat/completions";
        }
        return t;
    }

    /** Nome del file di export dallo schema: {@code {project}} e {@code {date}}, senza caratteri vietati, con ".xlsx". */
    public static String exportFileName(String pattern, String project, String date) {
        String name = pattern.replace("{project}", project == null || project.isEmpty() ? "cosmic" : project).replace("{date}", date)
                .replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return (name.isEmpty() ? "cosmic-report" : name) + ".xlsx";
    }
}
