package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.io.IOException;
import java.net.ConnectException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * v10.1.4 (PROMPT_MEGA §5.1 C, P-10.1.25) - Il modello e' pronto? Prima di ogni analisi si legge {@code /api/v1/models} di LM Studio: dopo
 * un eject il caricamento automatico puo' ripartire con un contesto di 8192 token, e le risposte si troncano senza un messaggio chiaro.
 * Sotto {@link #MIN_CONTEXT} l'analisi non parte. Un modello non caricato (normale dopo un'ora di inattivita') si carica prima di
 * cominciare; durante l'analisi invece non si ricarica mai: ci si ferma. Con un server che non e' LM Studio il contesto non si legge: si
 * avvisa e si parte. Java puro: il trasporto e' un'interfaccia, i test la simulano.
 */
public final class LlmHealth {

    public static final int MIN_CONTEXT = 65536;

    /** Le due richieste che servono; l'implementazione mette proxy e intestazioni. */
    public interface Http {
        Reply get(String url) throws IOException, InterruptedException;
        Reply post(String url, String body) throws IOException, InterruptedException;
    }

    public static final class Reply {
        public final int status;
        public final String body;

        public Reply(int status, String body) {
            this.status = status;
            this.body = body == null ? "" : body;
        }
    }

    /** L'analisi non puo' partire: il messaggio dice che cosa correggere. */
    public static final class Unhealthy extends IOException {
        private static final long serialVersionUID = 1L;

        Unhealthy(String message) {
            super(message);
        }
    }

    /** Il modello come lo descrive LM Studio. */
    public static final class Model {
        public String key = "";
        public String quantization = "";
        public int maxContext;
        public boolean loaded;
        public int loadedContext;
    }

    /** Che cosa dice il server. */
    public static final class Status {
        /** true se ha risposto l'API nativa di LM Studio (solo li' si conosce il contesto caricato). */
        public boolean lmStudio;
        public final List<String> ids = new ArrayList<>();
        /** null se il modello non e' nell'elenco, o se il server non e' LM Studio. */
        public Model model;
    }

    private LlmHealth() { }

    /** {@code .../v1/chat/completions} -&gt; {@code .../v1/models}. */
    public static String openAiModelsUrl(String endpoint) {
        String e = endpoint.replaceFirst("[?#].*$", "");
        return e.endsWith("/chat/completions") ? e.substring(0, e.length() - "/chat/completions".length()) + "/models" : e;
    }

    /** {@code .../v1/chat/completions} -&gt; {@code .../api/v1/models}; null se l'indirizzo non ha la forma OpenAI. */
    public static String nativeModelsUrl(String endpoint) {
        String e = endpoint.replaceFirst("[?#].*$", "");
        int i = e.lastIndexOf("/v1/chat/completions");
        return i < 0 ? null : e.substring(0, i) + "/api/v1/models";
    }

    /**
     * Legge lo stato del server, senza caricare niente.
     *
     * @throws Unhealthy  se il server rifiuta la connessione o le credenziali
     * @throws IOException per gli altri errori di rete (lenti o incerti: il chiamante decide)
     */
    public static Status read(Http http, String endpoint, String model) throws IOException, InterruptedException {
        Status s = new Status();
        String nativeUrl = nativeModelsUrl(endpoint);
        if (nativeUrl != null) {
            Reply r = get(http, nativeUrl);
            Object models = r.status == 200 ? field(r.body, "models") : null;
            if (models instanceof List) {
                s.lmStudio = true;
                for (Object o : (List<?>) models) {
                    if (!(o instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) o;
                    String key = text(m.get("key"));
                    s.ids.add(key);
                    Model found = parse(m, model);
                    if (found != null && (s.model == null || (found.loaded && !s.model.loaded))) s.model = found;
                }
                return s;
            }
        }
        Reply r = get(http, openAiModelsUrl(endpoint));
        // P-10.1.40: le credenziali si giudicano sull'indirizzo standard; un server che non e' LM Studio puo' rifiutare quello nativo
        if (r.status == 401 || r.status == 403) throw new Unhealthy(Msg.get("health.denied", r.status));
        Object data = r.status == 200 ? field(r.body, "data") : null;
        if (data instanceof List) {
            for (Object o : (List<?>) data) if (o instanceof Map) s.ids.add(text(((Map<?, ?>) o).get("id")));
        }
        return s;
    }

    private static Reply get(Http http, String url) throws IOException, InterruptedException {
        Reply r;
        try {
            r = http.get(url);
        } catch (ConnectException e) {
            throw new Unhealthy(Msg.get("health.unreachable", url));
        }
        return r;
    }

    /** Il modello cercato (per chiave o per id di un'istanza caricata), o null. */
    private static Model parse(Map<?, ?> m, String wanted) {
        List<?> instances = m.get("loaded_instances") instanceof List ? (List<?>) m.get("loaded_instances") : new ArrayList<>();
        Map<?, ?> chosen = null;
        boolean byInstance = false;
        for (Object o : instances) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> i = (Map<?, ?>) o;
            if (wanted.equals(text(i.get("id")))) {
                chosen = i;
                byInstance = true;
            } else if (chosen == null) {
                chosen = i;
            }
        }
        if (!wanted.equals(text(m.get("key"))) && !byInstance) return null;
        Model out = new Model();
        out.key = text(m.get("key"));
        if (m.get("quantization") instanceof Map) out.quantization = text(((Map<?, ?>) m.get("quantization")).get("name"));
        out.maxContext = number(m.get("max_context_length"));
        if (chosen != null) {
            out.loaded = true;
            if (chosen.get("config") instanceof Map) out.loadedContext = number(((Map<?, ?>) chosen.get("config")).get("context_length"));
        }
        return out;
    }

    /**
     * Il controllo prima di un'analisi: se serve carica il modello.
     *
     * @return lo stato con cui si parte (model null = contesto non verificabile)
     * @throws Unhealthy se l'analisi non deve partire
     */
    public static Status preflight(Http http, String endpoint, String model, boolean validated, Consumer<String> log)
            throws IOException, InterruptedException {
        Status s;
        try {
            s = read(http, endpoint, model);
        } catch (Unhealthy e) {
            throw e;
        } catch (IOException e) {
            log.accept(Msg.get("health.unverifiable"));       // timeout o DNS lenti: non e' una prova di niente
            return new Status();
        }
        if (!s.lmStudio) {
            log.accept(Msg.get("health.unverifiable"));
            if (!s.ids.isEmpty() && !s.ids.contains(model)) log.accept(Msg.get("health.notListed", model));
            return s;
        }
        if (s.model == null) throw new Unhealthy(Msg.get("health.modelMissing", model, String.join(", ", s.ids)));
        if (!s.model.loaded) {
            log.accept(Msg.get("health.loading", model));
            Reply r = http.post(endpoint, "{\"model\":" + com.cosmic.vpplugin.document.LmStudioStructureClient.quote(model)
                    + ",\"temperature\":0,\"max_tokens\":1,\"stream\":false,\"messages\":[{\"role\":\"user\",\"content\":\"ok\"}]}");
            if (r.status / 100 != 2) throw new Unhealthy(Msg.get("health.loadFailed", model, "HTTP " + r.status + " " + shorten(r.body)));
            s = read(http, endpoint, model);
            if (!s.lmStudio || s.model == null || !s.model.loaded) {
                log.accept(Msg.get("health.unverifiable"));
                return s;
            }
        }
        Model m = s.model;
        if (m.loadedContext > 0 && m.loadedContext < MIN_CONTEXT) {
            // nel profilo sperimentale un modello che non arriva a 65536 resta provabile, se e' caricato al suo massimo
            if (!validated && m.maxContext > 0 && m.maxContext < MIN_CONTEXT && m.loadedContext >= m.maxContext) {
                log.accept(Msg.get("health.contextSmallModel", model, m.maxContext, MIN_CONTEXT));
                return s;
            }
            throw new Unhealthy(Msg.get("health.context", model, m.loadedContext, MIN_CONTEXT));
        }
        log.accept(Msg.get("health.ok", model, m.loadedContext > 0 ? String.valueOf(m.loadedContext) : "?",
                m.quantization.isEmpty() ? "" : ", " + m.quantization));
        return s;
    }

    /**
     * Il controllo durante l'analisi: null se si puo' continuare, altrimenti perche' fermarsi. Se il server non risponde si continua: se
     * ne occupano i ritentativi della richiesta. Non carica mai niente.
     */
    public static String gate(Http http, String endpoint, String model, int contextAtStart) throws InterruptedException {
        if (contextAtStart <= 0) return null;                 // all'avvio non era verificabile
        Status s;
        try {
            s = read(http, endpoint, model);
        } catch (IOException e) {
            return null;
        }
        if (!s.lmStudio || s.model == null) return null;
        if (!s.model.loaded) return Msg.get("health.gone", model);
        if (s.model.loadedContext > 0 && s.model.loadedContext < contextAtStart) {
            return Msg.get("health.shrunk", model, s.model.loadedContext, contextAtStart);
        }
        return null;
    }

    private static Object field(String json, String name) {
        try {
            Object o = MiniJsonParser.parse(json);
            return o instanceof Map ? ((Map<?, ?>) o).get(name) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int number(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    private static String shorten(String s) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 200 ? t.substring(0, 200) + "..." : t;
    }
}
