package com.cosmic.vpplugin.document;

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
 * v7.1 - Catalogo degli attori del documento: nomi CANONICI e gerarchia di specializzazione/generalizzazione.
 *
 * <h3>Perche' esiste</h3>
 * Nella v7.0 l'attore veniva letto solo dalla cella "Primary actor" di ogni use case, con le parentesi buttate via
 * ({@code "Operator (Hotel operator or Agency operator)"} diventava {@code Operator}) e senza alcun controllo sui nomi:
 * {@code Hotel operator}, {@code Hotel Operator} e {@code Operator} erano tre attori scollegati e nessuna
 * generalizzazione di attori arrivava mai a Visual Paradigm. Questo catalogo:
 * <ol>
 *   <li>legge la sezione/tabella degli attori ("Actors", "Functional users", ...) quando esiste;</li>
 *   <li>legge le celle "Primary actor" di tutti gli use case, comprese le parentesi;</li>
 *   <li>riconosce le specializzazioni dichiarate nel testo o nelle tabelle (vedi sotto) - nessun nome e' scritto nel codice,
 *       funziona su qualunque documento;</li>
 *   <li>unifica le varianti dello stesso nome (maiuscole, spazi, trattini, plurale semplice) e le riscrive sempre con la
 *       stessa grafia (Title Case), cosi' ogni attore ha UN nome e UN solo IActor in Visual Paradigm.</li>
 * </ol>
 *
 * <h3>Forme di specializzazione riconosciute (inglese e italiano)</h3>
 * <ul>
 *   <li>cella con parentesi: {@code Operator (Hotel operator or Agency operator)} -&gt; figli dell'attore davanti alla parentesi;
 *       {@code Hotel operator (specialization of Operator)} -&gt; figlio di Operator;</li>
 *   <li>tabella degli attori con una colonna "Specialization of / Parent / Inherits from / Is a" (il valore e' il genitore della
 *       riga) o "Generalization of / Specializations / Children" (il valore sono i figli della riga);</li>
 *   <li>frasi: "A and B are specializations of C", "A is a kind of C", "C is generalized into A and B", "C generalizes A and B",
 *       "A specializes C", "A is generalized by C", "C can be either A or B", "A e B sono specializzazioni di C", ...</li>
 *   <li>(DISATTIVATO dalla v7.2) nomi composti: "Hotel operator" e "Operator" compaiono entrambi come attori e il secondo e' la parte
 *       finale del primo. Non e' piu' una prova di specializzazione: serve una dichiarazione esplicita nel documento.</li>
 * </ul>
 * Le forme deboli ("is a", "can be", "extends") si accettano solo fra nomi GIA' noti come attori, cosi' una frase come
 * "The operator is a person who ..." non crea attori fasulli.
 */
public final class ActorCatalog {

    /**
     * v7.2 - Interruttore del ripiego sui nomi composti (vedi javadoc di classe). SPENTO: due attori che condividono solo l'ultima parola
     * del nome ("Hotel manager" e "Manager") non sono per questo in relazione {@code is-a}; dedurlo inventerebbe gerarchie UML che il
     * documento non dichiara e altererebbe i Functional User della misura COSMIC. Le generalizzazioni fra attori nascono SOLO da quelle
     * dichiarate esplicitamente nel documento dei requisiti. Il metodo {@link #inferFromNames()} resta per compatibilita' ma, a
     * interruttore spento, non fa nulla (e {@code UseCaseChunker} non lo chiama piu').
     */
    static boolean INFER_FROM_NAMES = false;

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
    private final Set<String> inferredEdges = new LinkedHashSet<>();                      // "figlio>genitore" dedotti dai nomi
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
            notes.add("Specializzazione ignorata perche' circolare: '" + child + "' e' gia' un antenato di '" + parent + "'.");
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

    public boolean hasHierarchy() {
        return !parents.isEmpty();
    }

    public boolean isInferred(String child, String parent) {
        return inferredEdges.contains(key(child) + ">" + key(parent));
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

    // ------------------------------------------------------------------ sezione "Actors" del documento

    private enum Role { NAME, PARENT, CHILD, DESC }

    private static final Pattern HEADER_FIRST = Pattern.compile(
            "(?i)^(?:functional\\s+)?(?:actor|user|role|stakeholder|name|attore|utente|ruolo|nome)s?(?:\\s+name)?$");
    private static final Pattern COL_PARENT = Pattern.compile(
            "(?i)(?:specializ\\w*|specialis\\w*)\\s*(?:of|from|di)\\b|\\bparent\\b|inherits?|\\bis\\s+an?\\b|\\bextends\\b|generali[sz]ed\\s+by|"
                    + "\\bsuper\\w*|eredita|genitore|specializza");
    private static final Pattern COL_CHILD = Pattern.compile(
            "(?i)generali[sz]ation\\s+of|generali[sz]a|\\bchild(?:ren)?\\b|specializations?\\b|specialized\\s+by|specialised\\s+by|"
                    + "\\bsub-?\\s?(?:actors?|types?|classes)|figli|specializzazioni");

    /**
     * Passo 0: legge le righe della sezione degli attori. Le righe con TAB sono tabelle (intestazione riconosciuta se presente), le
     * altre sono elenchi puntati o frasi. Una riga {@code "@@ACTOR Nome"} segnala un sotto-titolo dedicato a un attore (la descrizione
     * che segue e' riferita a lui).
     */
    public void scanActorsSection(List<String> lines) {
        List<String[]> rows = new ArrayList<>();
        List<String> text = new ArrayList<>();
        for (String l : lines) {
            if (l.indexOf('\t') >= 0) {
                rows.add(cells(l));
            } else if (!l.trim().isEmpty()) {
                text.add(l.trim());
            }
        }
        // prima i nomi (cosi' le forme deboli vedono tutti gli attori noti), poi le relazioni
        List<Role[]> rolesByRow = new ArrayList<>();
        Role[] roles = null;
        for (String[] row : rows) {
            if (isHeaderRow(row)) {
                roles = classify(row);
                rolesByRow.add(null);
                continue;
            }
            rolesByRow.add(roles);
            Piece p = row.length > 0 ? parsePiece(row[0]) : null;
            if (p != null && !isRowNoise(row[0])) {
                markKnown(p.name);
            }
        }
        for (String l : text) {
            String subject = subjectMarker(l);
            if (subject != null) {
                markKnown(subject);
                continue;
            }
            String bullet = stripBullet(l);
            if (bullet != null) {
                String name = bulletName(bullet);
                if (name != null) {
                    markKnown(name);
                }
            }
        }
        for (int i = 0; i < rows.size(); i++) {
            String[] row = rows.get(i);
            Role[] r = rolesByRow.get(i);
            if (r == null || row.length == 0 || isRowNoise(row[0])) {
                continue;
            }
            Piece p = parsePiece(row[0]);
            if (p == null) {
                continue;
            }
            apply(p);
            for (int j = 1; j < row.length; j++) {
                String cell = row[j];
                if (cell == null || cell.trim().isEmpty()) {
                    continue;
                }
                Role role = j < r.length ? r[j] : Role.DESC;
                if (role == Role.PARENT) {
                    for (String parent : splitNames(cell)) {
                        addSpecialization(p.name, parent);
                    }
                } else if (role == Role.CHILD) {
                    for (String child : splitNames(cell)) {
                        addSpecialization(child, p.name);
                    }
                } else {
                    scanImplicit(p.name, cell);
                }
            }
        }
        // righe di tabella senza intestazione riconosciuta: prima colonna = nome, colonne successive = descrizione
        for (int i = 0; i < rows.size(); i++) {
            if (rolesByRow.get(i) != null || isHeaderRow(rows.get(i))) {
                continue;
            }
            String[] row = rows.get(i);
            Piece p = row.length > 0 ? parsePiece(row[0]) : null;
            if (p == null || isRowNoise(row[0])) {
                continue;
            }
            apply(p);
            for (int j = 1; j < row.length; j++) {
                scanImplicit(p.name, row[j]);
            }
        }
        String subject = null;
        for (String l : text) {
            String marker = subjectMarker(l);
            if (marker != null) {
                subject = marker;
                continue;
            }
            String bullet = stripBullet(l);
            String body = bullet != null ? bullet : l;
            String name = bullet != null ? bulletName(bullet) : null;
            if (name != null) {
                subject = name;
                Piece p = parsePiece(bulletHead(bullet));
                if (p != null) {
                    apply(p);
                }
                String rest = bulletRest(bullet);
                if (rest != null) {
                    scanImplicit(name, rest);
                }
            } else if (subject != null) {
                scanImplicit(subject, body);
            }
            for (String sentence : sentences(body)) {
                scanSentence(sentence);
            }
        }
    }

    private static String subjectMarker(String line) {
        return line.startsWith("@@ACTOR ") ? line.substring(8).trim() : null;
    }

    private static boolean isRowNoise(String firstCell) {
        String t = firstCell == null ? "" : firstCell.trim();
        return t.isEmpty() || HEADER_FIRST.matcher(t).matches() || t.matches("^[-=_\\s|]+$");
    }

    private static boolean isHeaderRow(String[] row) {
        return row.length >= 1 && row[0] != null && HEADER_FIRST.matcher(row[0].trim()).matches();
    }

    private static Role[] classify(String[] header) {
        Role[] roles = new Role[header.length];
        for (int j = 0; j < header.length; j++) {
            String h = header[j] == null ? "" : header[j].trim();
            if (j == 0) {
                roles[j] = Role.NAME;
            } else if (COL_CHILD.matcher(h).find() && !COL_PARENT.matcher(h).find()) {
                roles[j] = Role.CHILD;
            } else if (COL_PARENT.matcher(h).find()) {
                roles[j] = Role.PARENT;
            } else {
                roles[j] = Role.DESC;
            }
        }
        return roles;
    }

    private static String[] cells(String line) {
        String[] raw = line.split("\\t", -1);
        List<String> out = new ArrayList<>();
        for (String c : raw) {
            out.add(c == null ? "" : c.replaceAll("[\\s\\u00a0]+", " ").trim());
        }
        while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) {
            out.remove(out.size() - 1);
        }
        return out.toArray(new String[0]);
    }

    private static final Pattern BULLET = Pattern.compile("^[-*\\u2022\\u25cf\\u25aa]\\s+(.+)$");

    private static String stripBullet(String line) {
        Matcher m = BULLET.matcher(line);
        return m.matches() ? m.group(1).trim() : null;
    }

    private static final Pattern BULLET_SPLIT = Pattern.compile("^(.{1,70}?)\\s*(?::|\\s[\\-\\u2013\\u2014]\\s)\\s*(.*)$");

    /** "- Hotel operator: staff of the hotel" -> "Hotel operator"; "- Operator (Hotel operator or Agency operator)" -> "Operator". */
    private String bulletName(String bullet) {
        Piece p = parsePiece(bulletHead(bullet));
        return p == null ? null : p.name;
    }

    private static String bulletHead(String bullet) {
        Matcher m = BULLET_SPLIT.matcher(bullet);
        String head = m.matches() ? m.group(1) : bullet;
        return head.length() > 90 ? "" : head;
    }

    private static String bulletRest(String bullet) {
        Matcher m = BULLET_SPLIT.matcher(bullet);
        return m.matches() && !m.group(2).trim().isEmpty() ? m.group(2).trim() : null;
    }

    private static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        for (String s : text.split("(?<=[.;])\\s+")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ frasi

    private static final String NAME_RX = "((?:the\\s+|an?\\s+|il\\s+|lo\\s+|la\\s+)?[^.;:,()]{1,60}?)";
    private static final String LIST_RX = "([^.;:()]{1,140}?)";
    private static final Pattern S_SPEC_OF = Pattern.compile(
            "(?i)^" + LIST_RX + "\\s+(?:is|are|e'|\u00e8|sono)\\s+(?:an?\\s+|una?\\s+)?" + SPEC_NOUN
                    + "\\s+(?:of|from|di|del|della|dello|dell')\\s*" + NAME_RX + "\\s*[.;]?$");
    private static final Pattern S_SPECIALIZES = Pattern.compile(
            "(?i)^" + LIST_RX + "\\s+(?:specializes?|specialises?|specializza(?:no)?|eredita(?:no)?\\s+da)\\s+" + NAME_RX + "\\s*[.;]?$");
    private static final Pattern S_GENERALIZED_BY = Pattern.compile(
            "(?i)^" + LIST_RX + "\\s+(?:is|are)\\s+generali[sz]ed\\s+by\\s+" + NAME_RX + "\\s*[.;]?$");
    private static final Pattern S_SPECIALIZED_INTO = Pattern.compile(
            "(?i)^" + NAME_RX + "\\s+(?:is|are|e'|\u00e8)\\s+(?:specializ\\w+|specialis\\w+|generali[sz]ed|generalizzat\\w+|specializzat\\w+)"
                    + "\\s+(?:into|as|in|in\\s+modo\\s+da\\s+essere)\\s+" + LIST_RX + "\\s*[.;]?$");
    private static final Pattern S_GENERALIZES = Pattern.compile(
            "(?i)^" + NAME_RX + "\\s+(?:generali[sz]es|generalizza|is\\s+the\\s+generali[sz]ation\\s+of|is\\s+the\\s+(?:parent|super\\w+)\\s+of)\\s+"
                    + LIST_RX + "\\s*[.;]?$");
    private static final Pattern S_HAS_SPECIALIZATIONS = Pattern.compile(
            "(?i)^" + NAME_RX + "\\s+(?:has|have|ha|ha\\s+le\\s+seguenti)\\s+(?:the\\s+following\\s+)?(?:specializations?|specializzazioni|sub-?types?|children)"
                    + "(?:\\s*[:\\-]\\s*|\\s+)" + LIST_RX + "\\s*[.;]?$");
    private static final Pattern S_CAN_BE = Pattern.compile(
            "(?i)^" + NAME_RX + "\\s+(?:can|may|could|puo'|pu\u00f2)\\s+be\\s+(?:either\\s+|both\\s+)?(?:an?\\s+)?" + LIST_RX + "\\s*[.;]?$");
    private static final Pattern S_IS_A = Pattern.compile(
            "(?i)^" + LIST_RX + "\\s+(?:is|are)\\s+(?:an?\\s+)?" + NAME_RX + "\\s*[.;]?$");
    private static final Pattern S_EXTENDS = Pattern.compile(
            "(?i)^" + LIST_RX + "\\s+(?:inherits?\\s+from|extends)\\s+" + NAME_RX + "\\s*[.;]?$");

    /** Frase con soggetti espliciti (vedi javadoc di classe). Le forme deboli richiedono nomi gia' noti come attori. */
    private void scanSentence(String sentence) {
        String s = sentence.replaceAll("[\\s\\u00a0]+", " ").trim();
        s = s.replaceAll("\\([^()]*\\)", " ").replaceAll("\\s+", " ").trim();
        Matcher m;
        if ((m = S_SPEC_OF.matcher(s)).matches()) {
            link(splitNames(m.group(1)), splitNames(m.group(2)), false);
        } else if ((m = S_SPECIALIZES.matcher(s)).matches()) {
            link(splitNames(m.group(1)), splitNames(m.group(2)), false);
        } else if ((m = S_GENERALIZED_BY.matcher(s)).matches()) {
            link(splitNames(m.group(1)), splitNames(m.group(2)), false);
        } else if ((m = S_SPECIALIZED_INTO.matcher(s)).matches()) {
            link(splitNames(m.group(2)), splitNames(m.group(1)), false);
        } else if ((m = S_GENERALIZES.matcher(s)).matches()) {
            link(splitNames(m.group(2)), splitNames(m.group(1)), false);
        } else if ((m = S_HAS_SPECIALIZATIONS.matcher(s)).matches()) {
            link(splitNames(m.group(2)), splitNames(m.group(1)), false);
        } else if ((m = S_CAN_BE.matcher(s)).matches()) {
            link(splitNames(m.group(2)), splitNames(m.group(1)), true);
        } else if ((m = S_EXTENDS.matcher(s)).matches()) {
            link(splitNames(m.group(1)), splitNames(m.group(2)), true);
        } else if ((m = S_IS_A.matcher(s)).matches()) {
            link(splitNames(m.group(1)), splitNames(m.group(2)), true);
        }
    }

    private static final Pattern I_PARENT = Pattern.compile(
            "(?i)^(?:(?:is|e'|\u00e8)\\s+)?(?:an?\\s+|una?\\s+)?" + SPEC_NOUN + "\\s+(?:of|from|di|del|della|dello|dell')\\s*" + LIST_RX
                    + "\\s*[.;]?$");
    private static final Pattern I_PARENT_STRONG = Pattern.compile(
            "(?i)^(?:specializes?|specialises?|specializza|inherits?\\s+from|eredita\\s+da|generali[sz]ed\\s+by)\\s+" + LIST_RX + "\\s*[.;]?$");
    private static final Pattern I_PARENT_WEAK = Pattern.compile(
            "(?i)^(?:(?:is|e'|\u00e8)\\s+)?(?:an?\\s+|una?\\s+|un[oa]?\\s+)?" + NAME_RX + "\\s*[.;]?$");
    private static final Pattern I_CHILDREN = Pattern.compile(
            "(?i)^(?:generali[sz]es|generalizza|generali[sz]ation\\s+of|is\\s+the\\s+generali[sz]ation\\s+of|specializations?|specializzazioni|"
                    + "specialized\\s+by|specialised\\s+by|specializzato\\s+da|sub-?types?|children)(?:\\s*[:\\-]\\s*|\\s+)" + LIST_RX + "\\s*[.;]?$");

    /**
     * Testo senza soggetto riferito a {@code subject} (cella descrizione della riga di tabella, riga sotto un sotto-titolo):
     * "Specialization of Operator", "Specializes Operator", "Generalization of Hotel operator, Agency operator".
     */
    private void scanImplicit(String subject, String text) {
        if (text == null) {
            return;
        }
        for (String sentence : sentences(text.replaceAll("[\\s\\u00a0]+", " ").trim())) {
            String s = sentence.replaceAll("\\([^()]*\\)", " ").replaceAll("\\s+", " ").trim();
            Matcher m;
            if ((m = I_PARENT.matcher(s)).matches() || (m = I_PARENT_STRONG.matcher(s)).matches()) {
                for (String parent : splitNames(m.group(1))) {
                    addSpecialization(subject, parent);
                }
            } else if ((m = I_CHILDREN.matcher(s)).matches()) {
                for (String child : splitNames(m.group(1))) {
                    addSpecialization(child, subject);
                }
            } else if ((m = I_PARENT_WEAK.matcher(s)).matches() && s.matches("(?i)^(?:is|e'|\u00e8)\\s+.*")) {
                for (String parent : splitNames(m.group(1))) {
                    if (isKnown(parent)) {
                        addSpecialization(subject, parent);
                    }
                }
            }
        }
    }

    private void link(List<String> children, List<String> parentsList, boolean requireKnown) {
        if (children.isEmpty() || parentsList.isEmpty()) {
            return;
        }
        if (requireKnown) {
            for (String n : children) {
                if (!isKnown(n)) {
                    return;
                }
            }
            for (String n : parentsList) {
                if (!isKnown(n)) {
                    return;
                }
            }
        }
        for (String child : children) {
            for (String parent : parentsList) {
                addSpecialization(child, parent);
            }
        }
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

    // ------------------------------------------------------------------ v7.3: dichiarazioni esplicite fuori dalla sezione "Actors"

    /**
     * v7.3 - Legge le generalizzazioni fra attori dichiarate ESPLICITAMENTE fuori da una sezione intitolata "Actors": nella descrizione
     * introduttiva del documento e delle sezioni (package), oppure in una tabella degli attori ovunque si trovi. Da chiamare DOPO che tutte le
     * celle "Primary actor" sono state registrate ({@link #noteCell}), perche' le frasi si accettano solo fra attori noti.
     *
     * <p>Regole (nessuna euristica sui nomi):</p>
     * <ul>
     *   <li><b>tabella</b>: si considera tabella degli attori solo quella con una riga di intestazione "Actor/Role/Name ..." che contiene una
     *       colonna di specializzazione ("Specialization of", "Parent", "Generalization of", "Children" ...); le righe successive sono lette
     *       come in {@link #scanActorsSection};</li>
     *   <li><b>frasi</b>: solo le forme FORTI ("A and B are specializations of C", "C generalizes A and B", "C is the generalization of A and
     *       B", "A specializes C", "C has the following specializations: A, B" ...), e solo se TUTTI i sottotipi sono attori gia' noti dal
     *       documento (il supertipo puo' essere nuovo: e' tipicamente un attore astratto come "Restaurant User" che non compare mai come attore
     *       primario). Le forme deboli ("A is a C", "A can be B") restano confinate alla sezione degli attori.</li>
     * </ul>
     *
     * @return numero di nuove generalizzazioni registrate
     */
    public int scanDeclarations(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return 0;
        }
        int before = edges().size();
        Role[] roles = null;
        for (String raw : lines) {
            if (raw == null) {
                continue;
            }
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (raw.indexOf('\t') >= 0) {
                String[] row = cells(raw);
                if (isHeaderRow(row)) {
                    Role[] candidate = classify(row);
                    roles = hasHierarchyColumn(candidate) ? candidate : null;
                    continue;
                }
                if (roles == null || row.length == 0 || isRowNoise(row[0])) {
                    continue;
                }
                Piece p = parsePiece(row[0]);
                if (p == null) {
                    continue;
                }
                markKnown(p.name);
                apply(p);
                for (int j = 1; j < row.length && j < roles.length; j++) {
                    String cell = row[j];
                    if (cell == null || cell.trim().isEmpty()) {
                        continue;
                    }
                    if (roles[j] == Role.PARENT) {
                        for (String parent : splitNames(cell)) {
                            addSpecialization(p.name, parent);
                        }
                    } else if (roles[j] == Role.CHILD) {
                        for (String child : splitNames(cell)) {
                            addSpecialization(child, p.name);
                        }
                    }
                }
                continue;
            }
            roles = null;                                             // una riga di testo chiude la tabella
            for (String sentence : sentences(line)) {
                scanStrongSentence(sentence);
            }
        }
        int added = edges().size() - before;
        if (added > 0) {
            notes.add("Generalizzazioni fra attori dichiarate nel testo introduttivo/tabella degli attori: " + added + ".");
        }
        return added;
    }

    private static boolean hasHierarchyColumn(Role[] roles) {
        for (Role r : roles) {
            if (r == Role.PARENT || r == Role.CHILD) {
                return true;
            }
        }
        return false;
    }

    /** Solo le forme forti di {@link #scanSentence}, con i sottotipi gia' noti come attori (vedi {@link #scanDeclarations}). */
    private void scanStrongSentence(String sentence) {
        String s = sentence.replaceAll("[\\s\\u00a0]+", " ").trim();
        s = s.replaceAll("\\([^()]*\\)", " ").replaceAll("\\s+", " ").trim();
        Matcher m;
        List<String> children = null;
        List<String> parentList = null;
        if ((m = S_SPEC_OF.matcher(s)).matches() || (m = S_SPECIALIZES.matcher(s)).matches() || (m = S_GENERALIZED_BY.matcher(s)).matches()) {
            children = splitNames(m.group(1));
            parentList = splitNames(m.group(2));
        } else if ((m = S_SPECIALIZED_INTO.matcher(s)).matches() || (m = S_GENERALIZES.matcher(s)).matches()
                || (m = S_HAS_SPECIALIZATIONS.matcher(s)).matches()) {
            children = splitNames(m.group(2));
            parentList = splitNames(m.group(1));
        }
        if (children == null || children.isEmpty() || parentList == null || parentList.isEmpty()) {
            return;
        }
        for (String c : children) {
            if (!isKnown(c)) {
                return;                                               // un sottotipo che non e' un attore del documento: non e' una gerarchia di attori
            }
        }
        for (String child : children) {
            for (String parent : parentList) {
                addSpecialization(child, parent);
            }
        }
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

    // ------------------------------------------------------------------ ripiego sui nomi composti

    /**
     * Ripiego (vedi javadoc di classe): "Hotel operator" + "Operator" -&gt; Hotel operator specializza Operator. Si applica solo a
     * attori NOTI senza genitore dichiarato, e ogni deduzione e' riportata nelle note (il chiamante la mette nei warning).
     */
    public void inferFromNames() {
        if (!INFER_FROM_NAMES) {
            return;
        }
        List<String> keys = new ArrayList<>(known);
        for (String child : keys) {
            if (parents.containsKey(child) && !parents.get(child).isEmpty()) {
                continue;
            }
            String[] ct = child.split(" ");
            for (String parent : keys) {
                if (parent.equals(child)) {
                    continue;
                }
                String[] pt = parent.split(" ");
                if (ct.length <= pt.length || ct.length > pt.length + 2) {
                    continue;
                }
                boolean suffix = true;
                for (int i = 0; i < pt.length; i++) {
                    if (!ct[ct.length - pt.length + i].equals(pt[i])) {
                        suffix = false;
                        break;
                    }
                }
                if (!suffix || isAncestorKey(child, parent)) {
                    continue;
                }
                if (parents.computeIfAbsent(child, x -> new LinkedHashSet<>()).add(parent)) {
                    inferredEdges.add(child + ">" + parent);
                    notes.add("Gerarchia attori DEDOTTA dal nome (non dichiarata nel documento): '" + display.get(child)
                            + "' specializza '" + display.get(parent) + "'.");
                }
                break;
            }
        }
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
