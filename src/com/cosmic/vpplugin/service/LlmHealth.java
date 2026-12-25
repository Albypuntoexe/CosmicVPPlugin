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
 * Il server dell'LLM e' pronto? Sola lettura: il plugin non carica, non scarica e non riconfigura mai un modello, perche' il server e la
 * scheda grafica sono dell'utente. Con qualunque server compatibile con l'API OpenAI si controllano l'indirizzo e la chiave. LM Studio dice
 * anche quali modelli sono caricati: se quello scelto non lo e' ci si ferma e lo si dice, perche' una richiesta lo farebbe caricare.
 * Java puro: il trasporto e' un'interfaccia, i test la simulano.
 */
public final class LlmHealth {

    /** Contesto consigliato: il documento intero sta in una richiesta sola. Sotto si avvisa, non ci si ferma (dipende dal documento). */
    public static final int RECOMMENDED_CONTEXT = 65536;

    /** Una lettura; l'implementazione mette proxy e intestazioni. */
    public interface Http {
        Reply get(String url) throws IOException, InterruptedException;
    }

    public static final class Reply {
        public final int status;
        public final String body;

        public Reply(int status, String body) {
            this.status = status;
            this.body = body == null ? "" : body;
        }
    }

    /** L'analisi non puo' partire: il messaggio dice che cosa fare. */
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
        public boolean loaded;
        public int loadedContext;
    }

    /** Che cosa dice il server. */
    public static final class Status {
        /** true se ha risposto l'API nativa di LM Studio (solo li' si sa che cosa e' caricato). */
        public boolean lmStudio;
        /** I modelli di linguaggio del server (con LM Studio senza quelli di embedding). */
        public final List<String> ids = new ArrayList<>();
        /** Solo LM Studio: quelli caricati adesso. */
        public final List<String> loaded = new ArrayList<>();
        /** null se il modello non e' nell'elenco, o se il server non e' LM Studio. */
        public Model model;
    }

    private LlmHealth() { }

    /** {@code .../chat/completions} -&gt; {@code .../models}. */
    public static String openAiModelsUrl(String endpoint) {
        String e = endpoint.replaceFirst("[?#].*$", "");
        return e.endsWith("/chat/completions") ? e.substring(0, e.length() - "/chat/completions".length()) + "/models" : e;
    }

    /** {@code http://host:porta/v1/chat/completions} -&gt; {@code http://host:porta/api/v1/models}; null se non puo' essere LM Studio. */
    public static String nativeModelsUrl(String endpoint) {
        String e = endpoint.replaceFirst("[?#].*$", "");
        return e.matches("(?i)https?://[^/]+/v1/chat/completions")
                ? e.substring(0, e.length() - "/v1/chat/completions".length()) + "/api/v1/models" : null;
    }

    /**
     * Legge lo stato del server.
     *
     * @throws Unhealthy   se il server rifiuta la connessione o le credenziali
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
                for (Object o : (List<?>) models) if (o instanceof Map) readNative((Map<?, ?>) o, model, s);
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
        try {
            return http.get(url);
        } catch (ConnectException e) {
            throw new Unhealthy(Msg.get("health.unreachable", url.replaceFirst("(?<=[^/:])/.*$", "")));
        }
    }

    /** Una voce dell'elenco di LM Studio: il modello cercato si riconosce dalla chiave o dall'id di un'istanza caricata. */
    private static void readNative(Map<?, ?> m, String wanted, Status s) {
        if ("embedding".equals(text(m.get("type")))) return;
        String key = text(m.get("key"));
        s.ids.add(key);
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
        if (chosen != null) s.loaded.add(key);
        if (!wanted.equals(key) && !byInstance || s.model != null && s.model.loaded) return;
        Model out = new Model();
        out.key = key;
        if (m.get("quantization") instanceof Map) out.quantization = text(((Map<?, ?>) m.get("quantization")).get("name"));
        if (chosen != null) {
            out.loaded = true;
            if (chosen.get("config") instanceof Map) out.loadedContext = number(((Map<?, ?>) chosen.get("config")).get("context_length"));
        }
        s.model = out;
    }

    /**
     * Prima di un'analisi, o di un messaggio in chat.
     *
     * @param log gli avvisi per l'utente
     * @return lo stato con cui si parte
     * @throws Unhealthy se la richiesta non deve partire
     */
    public static Status preflight(Http http, String endpoint, String model, Consumer<String> log) throws IOException, InterruptedException {
        Status s;
        try {
            s = read(http, endpoint, model);
        } catch (Unhealthy e) {
            throw e;
        } catch (IOException e) {
            return new Status();                              // timeout o DNS lenti: non e' una prova di niente
        }
        if (!s.lmStudio) {
            if (!s.ids.isEmpty() && !s.ids.contains(model)) log.accept(Msg.get("health.notListed", model));
            return s;
        }
        if (s.model == null) throw new Unhealthy(Msg.get("health.modelMissing", model, String.join(", ", s.ids)));
        if (!s.model.loaded) {
            throw new Unhealthy(s.loaded.isEmpty() ? Msg.get("health.nothingLoaded", model)
                    : Msg.get("health.notLoaded", model, String.join(", ", s.loaded)));
        }
        if (s.model.loadedContext > 0 && s.model.loadedContext < RECOMMENDED_CONTEXT) {
            log.accept(Msg.get("health.context", s.model.loadedContext, RECOMMENDED_CONTEXT));
        }
        return s;
    }

    /**
     * Durante l'analisi: null se si puo' continuare, altrimenti perche' fermarsi. Se il server non risponde si continua: se ne occupano i
     * ritentativi della richiesta.
     *
     * @param loadedAtStart all'avvio il modello risultava caricato in LM Studio
     */
    public static String gate(Http http, String endpoint, String model, boolean loadedAtStart) throws InterruptedException {
        if (!loadedAtStart) return null;
        Status s;
        try {
            s = read(http, endpoint, model);
        } catch (IOException e) {
            return null;
        }
        if (!s.lmStudio || s.model != null && s.model.loaded) return null;
        // P-10.1.128: un modello che gira su un altro computer (LM Link) sparisce dall'elenco quando cade il collegamento
        return Msg.get(s.model == null ? "health.vanished" : "health.gone", model);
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
}
