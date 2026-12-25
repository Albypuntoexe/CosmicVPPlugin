package com.cosmic.vpplugin.document;

import com.cosmic.vpplugin.i18n.Msg;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gli attori del documento: un nome solo per ognuno e la gerarchia dichiarata. Le varianti dello stesso nome (maiuscole, spazi, trattini,
 * plurale semplice) si riconducono a uno, cosi' ogni attore e' un solo IActor in Visual Paradigm. Le specializzazioni vengono dalla struttura
 * letta dall'LLM e dalle parentesi della cella "Primary actor" ({@code Operator (Hotel operator or Agency operator)}: figli dell'attore davanti
 * alla parentesi); non si deducono mai dai nomi.
 */
public final class ActorCatalog {

    private static final List<String> NA = Arrays.asList("n/a", "na", "none", "-", "tbd", "nessuno", "nessun attore");
    private static final Set<String> STOP_WORDS = new LinkedHashSet<>(Arrays.asList(
            "only", "optional", "optionally", "if", "when", "for", "can", "may", "also", "not", "with", "without", "that", "which",
            "who", "the", "via", "by", "at", "during", "after", "before", "while", "e.g", "i.e", "etc", "is", "are", "be", "has",
            "have", "will", "shall", "must", "should", "solo", "se", "quando", "per", "puo", "pu\u00f2", "puo'", "che", "con"));
    private static final Set<String> LOWER_WORDS = new LinkedHashSet<>(Arrays.asList(
            "of", "and", "the", "for", "to", "in", "on", "a", "an", "or", "at", "by", "de", "di", "del", "della", "dei", "e", "il", "la", "lo"));

    // ------------------------------------------------------------------ stato

    private final Map<String, String> display = new LinkedHashMap<>();                    // chiave -> nome canonico
    private final Map<String, LinkedHashSet<String>> parents = new LinkedHashMap<>();    // chiave figlio -> chiavi genitore
    private final Set<String> known = new LinkedHashSet<>();                              // chiavi viste in un contesto "sicuro"
    private final List<String> notes = new ArrayList<>();

    // ------------------------------------------------------------------ nomi canonici

    /** Chiave di confronto: minuscole, punteggiatura -> spazio, ultimo token al singolare. */
    public static String key(String name) {
        if (name == null) {
            return "";
        }
        String[] tokens = name.toLowerCase(Locale.ROOT).replaceAll("[\\u2018\\u2019'`\"\\u201c\\u201d]", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim().split(" ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.length; i++) {
            String t = tokens[i];
            if (t.isEmpty()) {
                continue;
            }
            if (i == tokens.length - 1) {
                t = singular(t);
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(t);
        }
        return sb.toString();
    }

    /** Grafia unica degli attori: Title Case, sigle in maiuscolo mantenute, congiunzioni in minuscolo ("Hotel Manager"). */
    public static String displayName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replaceAll("[\\s\\u00a0]+", " ").trim();
        StringBuilder sb = new StringBuilder();
        String[] words = s.split(" ");
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            if (i > 0 && LOWER_WORDS.contains(w.toLowerCase(Locale.ROOT))) {
                sb.append(w.toLowerCase(Locale.ROOT));
            } else {
                sb.append(capitalizeWord(w));
            }
        }
        return sb.toString();
    }

    private static String capitalizeWord(String w) {
        boolean hasLetter = false;
        boolean allUpper = true;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (Character.isLetter(c)) {
                hasLetter = true;
                if (!Character.isUpperCase(c)) {
                    allUpper = false;
                }
            }
        }
        if (hasLetter && allUpper && w.length() > 1) {
            return w;                                                  // sigla (POS, VIP): resta com'e'
        }
        StringBuilder sb = new StringBuilder();
        boolean startOfPart = true;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (Character.isLetter(c)) {
                sb.append(startOfPart ? Character.toUpperCase(c) : Character.toLowerCase(c));
                startOfPart = false;
            } else {
                sb.append(c);
                startOfPart = c == '-' || c == '/';
            }
        }
        return sb.toString();
    }

    /** Registra il nome (se nuovo) e ne restituisce la forma canonica. */
    public String canonical(String rawName) {
        String k = key(rawName);
        if (k.isEmpty()) {
            return null;
        }
        String d = display.get(k);
        if (d == null) {
            d = displayName(cleanName(rawName));
            display.put(k, d);
        }
        return d;
    }

    private void markKnown(String rawName) {
        String c = canonical(rawName);
        if (c != null) {
            known.add(key(c));
        }
    }

    /** true se il nome e' gia' stato visto come attore in un contesto sicuro (sezione attori, cella Primary actor). */
    public boolean isKnown(String rawName) {
        return known.contains(key(rawName));
    }

    // ------------------------------------------------------------------ gerarchia

    /**
     * Registra "child specializza parent" (child --|> parent). Self-loop e cicli vengono scartati con una nota: una
     * gerarchia circolare non e' un modello UML valido e farebbe ciclare il rendering.
     */
    public boolean addSpecialization(String childRaw, String parentRaw) {
        String child = canonical(childRaw);
        String parent = canonical(parentRaw);
        if (child == null || parent == null) {
            return false;
        }
        String ck = key(child);
        String pk = key(parent);
        if (ck.equals(pk)) {
            return false;
        }
        if (isAncestorKey(ck, pk)) {
            notes.add(Msg.get("valid.actor.circular", child, parent));
            return false;
        }
        known.add(ck);
        known.add(pk);
        return parents.computeIfAbsent(ck, x -> new LinkedHashSet<>()).add(pk);
    }

    /** true se {@code ancestorKey} e' antenato (diretto o no) di {@code descendantKey}. */
    private boolean isAncestorKey(String ancestorKey, String descendantKey) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> todo = new ArrayList<>();
        todo.add(descendantKey);
        while (!todo.isEmpty()) {
            String cur = todo.remove(todo.size() - 1);
            if (!seen.add(cur)) {
                continue;
            }
            Set<String> ps = parents.get(cur);
            if (ps == null) {
                continue;
            }
            for (String p : ps) {
                if (p.equals(ancestorKey)) {
                    return true;
                }
                todo.add(p);
            }
        }
        return false;
    }

    /** true se {@code ancestor} e' un antenato (diretto o no) di {@code descendant} (confronto sui nomi, vedi {@link #key}). */
    public boolean isAncestor(String ancestor, String descendant) {
        return isAncestorKey(key(ancestor), key(descendant));
    }

    /** Genitori diretti (nomi canonici) dell'attore. */
    public List<String> parentsOf(String name) {
        List<String> out = new ArrayList<>();
        Set<String> ps = parents.get(key(name));
        if (ps != null) {
            for (String p : ps) {
                out.add(display.get(p));
            }
        }
        return out;
    }

    /** Figli diretti (nomi canonici) dell'attore, nell'ordine di dichiarazione. */
    public List<String> childrenOf(String name) {
        String pk = key(name);
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, LinkedHashSet<String>> e : parents.entrySet()) {
            if (e.getValue().contains(pk)) {
                out.add(display.get(e.getKey()));
            }
        }
        return out;
    }

    /** Tutte le coppie {figlio, genitore} (nomi canonici). */
    public List<String[]> edges() {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, LinkedHashSet<String>> e : parents.entrySet()) {
            for (String p : e.getValue()) {
                out.add(new String[]{display.get(e.getKey()), display.get(p)});
            }
        }
        return out;
    }

    public List<String> names() {
        return Collections.unmodifiableList(new ArrayList<>(display.values()));
    }

    public List<String> notes() {
        return Collections.unmodifiableList(notes);
    }

    // ------------------------------------------------------------------ celle "Primary actor" degli use case

    /** Passo 1: registra i nomi e le specializzazioni dichiarate in una cella "Primary actor" (parentesi comprese). */
    public void noteCell(String rawCell) {
        for (String piece : splitTopLevel(rawCell)) {
            Piece p = parsePiece(piece);
            if (p != null) {
                markKnown(p.name);
                apply(p);
            }
        }
    }

    /**
     * Passo 2 (dopo che TUTTE le celle sono state registrate): nomi canonici degli attori primari della cella, senza
     * duplicati. Una voce "A or B" / "A and B" si divide solo se A e B sono entrambi attori noti ("Food and beverage manager"
     * resta un nome unico).
     */
    public List<String> resolveCell(String rawCell) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String piece : splitTopLevel(rawCell)) {
            Piece p = parsePiece(piece);
            if (p == null) {
                continue;
            }
            List<String> parts = splitIfAllKnown(p.name);
            for (String part : parts) {
                String c = canonical(part);
                if (c != null) {
                    out.add(c);
                }
            }
        }
        return new ArrayList<>(out);
    }

    private List<String> splitIfAllKnown(String name) {
        String[] parts = name.split("(?i)\\s+(?:or|and|e|o|oppure|/|&)\\s+|\\s*/\\s*");
        if (parts.length > 1) {
            boolean all = true;
            for (String part : parts) {
                if (!isKnown(cleanName(part))) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return Arrays.asList(parts);
            }
        }
        return Collections.singletonList(name);
    }

    private static final class Piece {
        String name;
        final List<String> parentNames = new ArrayList<>();
        final List<String> childNames = new ArrayList<>();
    }

    private void apply(Piece p) {
        for (String parent : p.parentNames) {
            addSpecialization(p.name, parent);
        }
        for (String child : p.childNames) {
            addSpecialization(child, p.name);
        }
    }

    /** "Operator (Hotel operator or Agency operator)" -> nome + figli; "Hotel operator (specialization of Operator)" -> nome + genitore. */
    private Piece parsePiece(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.replaceAll("[\\s\\u00a0]+", " ").trim();
        if (s.isEmpty() || NA.contains(s.toLowerCase(Locale.ROOT))) {
            return null;
        }
        Piece p = new Piece();
        Matcher m = PAREN.matcher(s);
        List<String> groups = new ArrayList<>();
        while (m.find()) {
            groups.add(m.group(1));
        }
        String name = cleanName(PAREN.matcher(s).replaceAll(" "));
        if (name.isEmpty() || NA.contains(name.toLowerCase(Locale.ROOT)) || !plausibleName(name)) {
            return null;
        }
        p.name = name;
        for (String g : groups) {
            interpretParenthetical(g, p);
        }
        return p;
    }

    private static final Pattern PAREN = Pattern.compile("\\(([^()]*)\\)");
    private static final String SPEC_NOUN = "(?:specializ\\w*|specialis\\w*|special\\s+cases?|kinds?|types?|subtypes?|sub-types?|variants?|"
            + "specializzazion\\w*|sottotip\\w*|caso\\s+particolare)";
    private static final Pattern PAREN_PARENT = Pattern.compile(
            "(?i)^(?:(?:is|e'|\u00e8)\\s+)?(?:an?\\s+|una?\\s+)?" + SPEC_NOUN + "\\s+(?:of|from|di|del|della|dello|dell')\\s*(.+)$");
    private static final Pattern PAREN_PARENT2 = Pattern.compile(
            "(?i)^(?:inherits?\\s+from|extends|specializes|specialises|eredita\\s+da|specializza|is\\s+an?|is\\s+the|e'\\s+un[oa]?|\u00e8\\s+un[oa]?)\\s+(.+)$");
    private static final Pattern PAREN_CHILDREN = Pattern.compile(
            "(?i)^(?:generali[sz]ation\\s+of|generali[sz]es|generalizza|specializations?|specializzazioni|specialized\\s+by|specialised\\s+by|"
                    + "specializzato\\s+da|including|such\\s+as|comprende|come|i\\.e\\.|e\\.g\\.)(?:\\s*[:\\-]\\s*|\\s+)(.+)$");

    /** Interpreta il contenuto di una parentesi che segue il nome di un attore (vedi javadoc di classe). */
    private void interpretParenthetical(String content, Piece p) {
        String c = content == null ? "" : content.replaceAll("[\\s\\u00a0]+", " ").trim();
        if (c.isEmpty()) {
            return;
        }
        Matcher mp = PAREN_PARENT.matcher(c);
        if (mp.matches()) {
            p.parentNames.addAll(splitNames(mp.group(1)));
            return;
        }
        Matcher mc = PAREN_CHILDREN.matcher(c);
        if (mc.matches()) {
            p.childNames.addAll(splitNames(mc.group(1)));
            return;
        }
        Matcher mp2 = PAREN_PARENT2.matcher(c);
        if (mp2.matches()) {
            p.parentNames.addAll(splitNames(mp2.group(1)));
            return;
        }
        // elenco di soli nomi: "Hotel operator or Agency operator", "Hotel manager, Waiter"
        List<String> names = splitNames(c);
        if (names.isEmpty()) {
            return;
        }
        for (String n : names) {
            String[] w = n.split(" ");
            boolean acronym = w.length == 1 && n.length() <= 4 && n.equals(n.toUpperCase(Locale.ROOT));
            if (acronym || !plausibleName(n) || n.matches(".*\\d.*")) {
                return;                                                // sigla, descrizione o nota: non e' un elenco di attori
            }
        }
        p.childNames.addAll(names);
    }

    // ------------------------------------------------------------------ utilita' sui nomi

    private static final Pattern LEADING_ARTICLE = Pattern.compile("(?i)^(?:the|an?|il|lo|la|i|gli|le|un|uno|una)\\s+");
    private static final Pattern TRAILING_NOUN = Pattern.compile("(?i)\\s+(?:actors?|roles?|users?\\s+class|attori|attore|ruolo)$");

    /** "the Hotel operator actor." -> "Hotel operator". */
    static String cleanName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replaceAll("[\\s\\u00a0]+", " ").trim().replaceAll("[.:;,]+$", "").trim();
        s = LEADING_ARTICLE.matcher(s).replaceFirst("");
        String stripped = TRAILING_NOUN.matcher(s).replaceFirst("");
        if (!stripped.isEmpty() && !stripped.equalsIgnoreCase(s) && stripped.split(" ").length >= 1) {
            s = stripped;
        }
        return s.trim();
    }

    /** Elenco di nomi separati da virgola, ';', '/', '&', "and", "or", "e", "o": nomi puliti e plausibili, senza duplicati. */
    static List<String> splitNames(String list) {
        List<String> out = new ArrayList<>();
        if (list == null) {
            return out;
        }
        for (String part : list.split("\\s*[,;/&]\\s*|\\s+(?:and|or|and/or|e|o|ed|oppure|ovvero)\\s+")) {
            String n = cleanName(part);
            if (n.isEmpty() || NA.contains(n.toLowerCase(Locale.ROOT)) || !plausibleName(n)) {
                continue;
            }
            if (!out.contains(n)) {
                out.add(n);
            }
        }
        return out;
    }

    /** Un nome di attore e' breve (1-5 parole), inizia con una lettera e non contiene parole da frase. */
    static boolean plausibleName(String name) {
        if (name == null) {
            return false;
        }
        String n = name.trim();
        if (n.isEmpty() || n.length() > 60 || !Character.isLetter(n.charAt(0))) {
            return false;
        }
        String[] words = n.split(" ");
        if (words.length > 5) {
            return false;
        }
        for (String w : words) {
            if (STOP_WORDS.contains(w.toLowerCase(Locale.ROOT).replaceAll("[.,]+$", ""))) {
                return false;
            }
        }
        return true;
    }

    /** Divide su virgole e punti e virgola FUORI dalle parentesi: "Hotel manager, Operator (Hotel operator, Agency operator)". */
    static List<String> splitTopLevel(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            }
            if (depth == 0 && (c == ',' || c == ';' || c == '\n')) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    // ------------------------------------------------------------------ v7.3: attori dichiarati da una sezione (package)

    /** chiave di sezione ("ref:F-PRE-00" / "name:book a room") -> chiavi degli attori che la sezione dichiara (con i figli in parentesi). */
    private final Map<String, LinkedHashSet<String>> scopeActors = new LinkedHashMap<>();

    private static List<String> scopeKeys(String ref, String name) {
        List<String> out = new ArrayList<>();
        if (ref != null && !ref.trim().isEmpty()) {
            out.add("ref:" + ref.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", ""));
        }
        if (name != null && !name.trim().isEmpty()) {
            out.add("name:" + key(name));
        }
        return out;
    }

    /**
     * v7.3 - Registra gli attori che una SEZIONE del documento (un package come "F-PRE-00: Book a room", con la sua tabella) dichiara nella
     * propria cella "Primary actor", compresi i sottotipi elencati fra parentesi ("Operator (Hotel operator or Agency operator)"). Serve a
     * decidere se una gerarchia di attori va mostrata nel diagramma di quell'area (vedi {@link #scopeInvolves}).
     */
    public void declareScopeActors(String ref, String name, String rawCell) {
        if (rawCell == null) {
            return;
        }
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String piece : splitTopLevel(rawCell)) {
            Piece p = parsePiece(piece);
            if (p == null) {
                continue;
            }
            keys.add(key(canonical(p.name)));
            for (String c : p.childNames) {
                keys.add(key(canonical(c)));
            }
            for (String par : p.parentNames) {
                keys.add(key(canonical(par)));
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        for (String k : scopeKeys(ref, name)) {
            scopeActors.computeIfAbsent(k, x -> new LinkedHashSet<>()).addAll(keys);
        }
    }

    /** v7.3 - true se la sezione (per codice o per nome) dichiara esplicitamente l'attore {@code actorName}. */
    public boolean scopeInvolves(String ref, String name, String actorName) {
        String k = key(actorName);
        for (String sk : scopeKeys(ref, name)) {
            Set<String> s = scopeActors.get(sk);
            if (s != null && s.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** Plurale inglese semplice -> singolare (services -> service, categories -> category, addresses -> address; status/address restano). */
    static String singular(String t) {
        int n = t.length();
        if (n <= 3) {
            return t;
        }
        if (t.endsWith("ies") && n > 4) {
            return t.substring(0, n - 3) + "y";
        }
        if (t.endsWith("sses") || t.endsWith("ches") || t.endsWith("shes") || t.endsWith("xes")) {
            return t.substring(0, n - 2);
        }
        if (t.endsWith("ss") || t.endsWith("us") || t.endsWith("is")) {
            return t;
        }
        return t.endsWith("s") ? t.substring(0, n - 1) : t;
    }
}
