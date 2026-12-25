package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.ObjectCatalog;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.service.CosmicMicroLoop.Movement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Le frasi che descrivono piu' movimenti e che lo Split ha lasciato intere (P-8.0.2, SPECIFICA C6): quali frasi meritano una seconda domanda
 * all'LLM e quali parti della sua risposta si accettano. Il codice non aggiunge movimenti: accetta una parte solo se il verbo e il dato sono
 * scritti nella frase e se il tipo e' possibile per chi agisce. Classe pura Java.
 */
final class CompoundSentence {

    private CompoundSentence() { }

    private static final Pattern QUOTED = Pattern.compile("[\"\u201c][^\"\u201d]*[\"\u201d]");
    /** Subordinata o complemento iniziale: "If the data are valid, ...", "For each room, ...", "In step 4, ...". */
    private static final Pattern INTRO = Pattern.compile("(?i)^(?:if|when|once|after|for each|in step|in addition|otherwise|then)\\b[^,.]*,\\s*");
    /** Da qui in poi un messaggio spiega il suo contenuto ([CosMet], regola 5 dello Splitter). */
    private static final Pattern EXPLAINS = Pattern.compile("(?is)\\b(?:stating|that|saying|indicating|informing|asking|to confirm)\\b.*");
    private static final Pattern SEVERAL = Pattern.compile("(?i),|\\band\\b|\\bor\\b|\\.\\s+\\S");
    /** Il software riceve dati da un utente o da un altro sistema ([MM] Part 2, p. 13 e 15): l'unico caso in cui una sua azione e' una Entry. */
    private static final Pattern RECEIVES = Pattern.compile("(?i)receiv|acquir|obtain|collect|\\bget");

    private static final Pattern REQUESTS = Pattern.compile("\\b(?:requests|commands|instructs)\\b");
    /** Un elemento dell'interfaccia non e' un dato: "submits the form" e' un comando ([MM] Part 2, p. 15). */
    private static final Pattern UI_THING = Pattern.compile("(?:the |a |an )?(?:form|page|button|link|screen|window|interface)");

    /** true se la frase, gia' misurata con un movimento, puo' descriverne altri: elenca piu' cose o contiene piu' azioni. */
    static boolean isCandidate(String text, boolean message) {
        if (text == null) return false;
        String t = QUOTED.matcher(text.replaceAll("\\([^)]*\\)", " ")).replaceAll(" Q ").replaceAll(":[^.]*", " ");
        t = INTRO.matcher(t.replaceAll("\\s+", " ").trim()).replaceFirst("");
        if (message) t = EXPLAINS.matcher(t).replaceFirst("");
        return SEVERAL.matcher(t.replaceFirst("[\\s,.;]+$", "")).find();
    }

    /** true se la frase dice che cosa fa il software. Solo il software legge e scrive il suo archivio, quindi una Read o una Write lo provano. */
    static boolean softwareActs(String actorCell, String text, Collection<String> actors, String firstType) {
        if ("R".equals(firstType) || "W".equals(firstType) || StepAnalyzer.isSystemStep(null, text)) return true;
        return StepAnalyzer.isSystemStep(actorCell, text) && !StepAnalyzer.hasActorSubject(text, actors);
    }

    /**
     * Le parti accettate della risposta, nell'ordine della frase; vuota se la risposta non si legge o se nessuna parte ha il tipo della prima
     * misura: la seconda domanda aggiunge movimenti a quello trovato, non lo sostituisce.
     *
     * @param firstType il tipo della prima misura della frase
     */
    static List<Movement> parts(String raw, String text, boolean softwareActs, String firstType, ObjectCatalog catalog) {
        List<Part> kept = new ArrayList<>();
        String sentence = plain(text);
        for (Object o : movementsOf(raw)) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Part p = new Part(m);
            if (p.type == null || CosmicMicroLoop.INVALID.equals(p.type)) continue;
            if (p.verb.isEmpty() || p.data.isEmpty() || !sentence.contains(p.verb) || !sentence.contains(p.data)) continue;
            if (!possible(p, softwareActs, firstType) || UI_THING.matcher(p.data).matches()) continue;
            if ("E".equals(p.type) && StepAnalyzer.isControl(p.verb + " " + p.data)) continue;        // P-10.1.72: "fills in ... and executes the search" e' una Entry sola, la ricerca con i suoi criteri ([CosMet] p. 8)
            boolean same = false;
            for (Part k : kept) {
                same |= k.type.equals(p.type) && (k.data.equals(p.data) || k.verb.equals(p.verb) && (k.data.contains(p.data) || p.data.contains(k.data)));
            }
            if (!same && !joinsArchive(kept, p, sentence, catalog)) kept.add(p);
        }
        List<Movement> out = new ArrayList<>();
        boolean confirmed = false;
        for (Part p : kept) confirmed |= p.type.equals(firstType);
        if (!confirmed) return out;
        String component = softwareActs ? StepAnalyzer.requestedComponent(text) : null;
        for (Part p : kept) {
            boolean request = component != null && "X".equals(p.type) && REQUESTS.matcher(p.verb).find();
            out.add(new Movement(request ? component : null, p.type, named(p.dataGroup, p.data), p.object));
        }
        return out;
    }

    /** Nomi che non dicono di che dato si tratta. */
    private static final java.util.regex.Pattern NO_NAME = java.util.regex.Pattern.compile("(?i)(?:the )?(?:data|data groups?|details|info|information|items?)");

    /**
     * L'LLM a volte chiama tutti i dati "Data", pur avendo riportato le parole della frase ("the booked rooms"): il nome viene da quelle, senza
     * l'articolo e senza cio' che le precisa ("the requested services for every booked room" -> "Requested services"; P-10.1.71).
     */
    static String named(String dataGroup, String data) {
        if (dataGroup != null && !NO_NAME.matcher(dataGroup.trim()).matches()) return dataGroup;
        String d = data.replaceFirst("^(?:the|a|an|his|her|its|their|all|any)\\s+", "").replaceFirst("\\s+(?:with|for|that|which|who|whose)\\s.*$", "").trim();
        return d.length() < 3 || NO_NAME.matcher(d).matches() ? dataGroup : Character.toUpperCase(d.charAt(0)) + d.substring(1);
    }

    private static boolean possible(Part p, boolean softwareActs, String firstType) {
        if (softwareActs) return !"E".equals(p.type) || RECEIVES.matcher(p.verb).find();
        return "E".equals(p.type) || "X".equals(p.type) && "X".equals(firstType);
    }

    /** "rooms" e "services configuration" sono un archivio solo, se il documento nomina "Rooms and services configuration". */
    private static boolean joinsArchive(List<Part> kept, Part p, String sentence, ObjectCatalog catalog) {
        if (catalog == null || kept.isEmpty()) return false;
        Part last = kept.get(kept.size() - 1);
        if (!last.type.equals(p.type) || !last.verb.equals(p.verb)) return false;
        List<String> words = keyWords(sentence), a = keyWords(last.data), b = keyWords(p.data);
        if (a.isEmpty() || b.isEmpty()) return false;
        for (String name : catalog.names()) {
            List<String> n = keyWords(name);
            int at = Collections.indexOfSubList(words, n);
            if (!n.contains("and") || at < 0) continue;
            List<String> window = words.subList(at, at + n.size());
            if (window.contains(a.get(a.size() - 1)) && window.contains(b.get(0))) {
                last.object = name;
                last.dataGroup = name;
                return true;
            }
        }
        return false;
    }

    private static List<String> keyWords(String s) {
        String k = ObjectCatalog.key(s);
        return k.isEmpty() ? Collections.<String>emptyList() : Arrays.asList(k.split(" "));
    }

    private static List<?> movementsOf(String raw) {
        int a = raw == null ? -1 : raw.indexOf('{'), b = raw == null ? -1 : raw.lastIndexOf('}');
        if (a < 0 || b < a) return Collections.emptyList();
        try {
            Object list = MiniJsonParser.parseObject(raw.substring(a, b + 1)).get("movements");
            return list instanceof List ? (List<?>) list : Collections.emptyList();
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
    }

    private static String plain(Object o) {
        if (o == null) return "";
        return UseCaseChunk.normalizeDashes(String.valueOf(o)).replace('\u2019', '\'').replace('\u2018', '\'').replace('\u201c', '"').replace('\u201d', '"')
                .toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").replaceAll("^[ .,;:]+|[ .,;:]+$", "");
    }

    private static final class Part {
        final String type, verb, data;
        String dataGroup, object;

        Part(Map<?, ?> m) {
            Object t = m.get("dataMovementType");
            type = CosmicMicroLoop.canonicalMovement(t == null ? null : String.valueOf(t));
            verb = plain(m.get("verb"));
            data = plain(m.get("data"));
            dataGroup = name(m.get("dataGroup"));
            object = name(m.get("objectOfInterest"));
        }

        private static String name(Object o) {
            String s = o == null ? "" : String.valueOf(o).trim();
            return s.isEmpty() || s.equalsIgnoreCase("null") ? null : s;
        }
    }
}
