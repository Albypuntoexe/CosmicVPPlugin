package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v8.0 (P-7.5.7, rivisto da G-5) - Catalogo unico degli OGGETTI DI INTERESSE del documento: le "classi del dominio" (regole R18-R21 del paper
 * UML del gruppo del professore: oggetti di interesse e data group si ricavano dalle classi persistenti del dominio).
 *
 * <h3>Da dove viene</h3>
 * SOLO dal documento: gli archivi che il testo nomina esplicitamente ("the Booked rooms file", "in the Commission file", "the Tables File",
 * "the guest archive"). Il nome dell'archivio e' la parola o il gruppo di parole che precede "file"/"archive", fino al primo articolo,
 * preposizione o verbo. Nessun nome viene inventato o dedotto dalla forma delle parole.
 *
 * <h3>A cosa serve</h3>
 * Alla COERENZA dei nomi: lo stesso oggetto si chiama sempre allo stesso modo in tutta la misura (prima l'LLM decideva frase per frase:
 * "Room Service"/"Room service", "Booked Rooms"/"Booked rooms", oppure "Room" per una Read sul "Booked rooms file"). La chiave di confronto
 * ignora maiuscole, plurali e il suffisso del supporto ("file", "archive", "details"); il nome mostrato e' quello del documento con l'ultima
 * parola al singolare ("Booked rooms file" -&gt; "Booked room").
 *
 * <h3>Cosa NON fa</h3>
 * Nessuna deduplica per oggetto (G-5): l'esperto conta due Write sullo stesso oggetto nello stesso processo (FP24, FP29). Classe pura Java.
 */
public final class ObjectCatalog {

    private static final Pattern ARCHIVE = Pattern.compile("(?i)\\b([A-Za-z][A-Za-z'’]*(?:\\s+[A-Za-z][A-Za-z'’]*){0,4})\\s+(?:files?|archives?)\\b");
    /** Parole che chiudono il nome dell'archivio verso sinistra: articoli, preposizioni, verbi e pronomi. */
    private static final Set<String> STOP = new HashSet<>(java.util.Arrays.asList(
            "the", "a", "an", "in", "into", "to", "from", "of", "for", "with", "on", "at", "by", "up", "is", "are", "it", "its", "this", "that",
            "queries", "query", "updates", "update", "stores", "store", "saves", "save", "reads", "read", "searches", "search", "looks", "look",
            "checks", "check", "inserts", "insert", "removes", "remove", "deletes", "delete", "empties", "empty", "writes", "write", "system",
            "user", "his", "her", "their", "and/or", "each", "every", "all", "same", "given", "new", "persistent", "storage"));
    private static final Set<String> GENERIC = new HashSet<>(java.util.Arrays.asList(
            "file", "files", "archive", "archives", "detail", "details", "data", "information", "record", "records", "list"));

    /** chiave normalizzata -&gt; nome canonico. */
    private final Map<String, String> byKey = new LinkedHashMap<>();

    public ObjectCatalog() { }

    /** Catalogo dagli use case del documento: scenari, descrizioni e scenari delle sezioni (stessa fonte all'analisi e alla rimisura). */
    public static ObjectCatalog fromChunks(Collection<UseCaseChunk> chunks, Collection<UseCaseChunk.SectionScenario> sections) {
        ObjectCatalog c = new ObjectCatalog();
        List<UseCaseChunk> all = new ArrayList<>(chunks == null ? Collections.<UseCaseChunk>emptyList() : chunks);
        if (sections != null) for (UseCaseChunk.SectionScenario s : sections) all.add(s.chunk);
        for (UseCaseChunk ch : all) {
            if (ch.meta.description != null) c.scan(ch.meta.description);
            for (String l : ch.scenarioLines) c.scan(l);
        }
        return c;
    }

    /** Aggiunge gli archivi nominati in {@code text}. */
    public void scan(String text) {
        if (text == null) return;
        Matcher m = ARCHIVE.matcher(UseCaseChunk.normalizeDashes(text));
        while (m.find()) {
            String[] words = m.group(1).trim().split("\\s+");
            int start = words.length;
            while (start > 0 && !STOP.contains(words[start - 1].toLowerCase(Locale.ROOT))) start--;
            if (start == words.length) continue;
            StringBuilder name = new StringBuilder();
            for (int i = start; i < words.length; i++) name.append(name.length() == 0 ? "" : " ").append(words[i]);
            add(name.toString());
        }
    }

    /** Registra un archivio (la prima grafia incontrata diventa il nome canonico). */
    public void add(String archiveName) {
        String k = key(archiveName);
        if (k.isEmpty() || byKey.containsKey(k)) return;
        byKey.put(k, display(archiveName));
    }

    public boolean isEmpty() {
        return byKey.isEmpty();
    }

    /** Nomi canonici, nell'ordine in cui il documento li nomina. */
    public List<String> names() {
        return new ArrayList<>(byKey.values());
    }

    /** Il nome canonico dell'oggetto {@code name} se e' nel catalogo (maiuscole, plurali e supporto ignorati), altrimenti null. */
    public String canonical(String name) {
        String k = key(name);
        return k.isEmpty() ? null : byKey.get(k);
    }

    /**
     * L'archivio nominato in una frase ("... in the Booked rooms file"), come nome canonico; null se la frase non nomina un archivio del
     * catalogo. Se ne nomina piu' d'uno vale il primo.
     */
    public String archiveIn(String sentence) {
        if (sentence == null) return null;
        Matcher m = ARCHIVE.matcher(UseCaseChunk.normalizeDashes(sentence));
        while (m.find()) {
            String[] words = m.group(1).trim().split("\\s+");
            int start = words.length;
            while (start > 0 && !STOP.contains(words[start - 1].toLowerCase(Locale.ROOT))) start--;
            if (start == words.length) continue;
            StringBuilder name = new StringBuilder();
            for (int i = start; i < words.length; i++) name.append(name.length() == 0 ? "" : " ").append(words[i]);
            String c = canonical(name.toString());
            if (c != null) return c;
        }
        return null;
    }

    /** Chiave: minuscolo, parole al singolare, senza articoli e senza parole del supporto/generiche in coda. */
    public static String key(String s) {
        if (s == null) return "";
        String t = UseCaseChunk.normalizeDashes(s).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9' ]+", " ").replace("'", "").trim();
        List<String> w = new ArrayList<>();
        for (String x : t.split("\\s+")) {
            if (x.isEmpty() || x.equals("the") || x.equals("a") || x.equals("an")) continue;
            w.add(singular(x));
        }
        while (!w.isEmpty() && GENERIC.contains(w.get(w.size() - 1))) w.remove(w.size() - 1);
        return String.join(" ", w);
    }

    /** Nome mostrato: le parole del documento senza il supporto, iniziale maiuscola, ultima parola al singolare. */
    static String display(String s) {
        List<String> w = new ArrayList<>(java.util.Arrays.asList(s.trim().split("\\s+")));
        while (!w.isEmpty() && GENERIC.contains(w.get(w.size() - 1).toLowerCase(Locale.ROOT))) w.remove(w.size() - 1);
        if (w.isEmpty()) return s.trim();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < w.size(); i++) {
            String x = i == w.size() - 1 ? singularKeepCase(w.get(i)) : w.get(i);
            x = i == 0 ? Character.toUpperCase(x.charAt(0)) + x.substring(1).toLowerCase(Locale.ROOT) : x.toLowerCase(Locale.ROOT);
            b.append(i == 0 ? "" : " ").append(x);
        }
        return b.toString();
    }

    static String singular(String w) {
        if (w.length() > 4 && w.endsWith("ies")) return w.substring(0, w.length() - 3) + "y";
        if (w.length() > 4 && (w.endsWith("sses") || w.endsWith("xes") || w.endsWith("ches") || w.endsWith("shes"))) return w.substring(0, w.length() - 2);
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is")) return w.substring(0, w.length() - 1);
        return w;
    }

    private static String singularKeepCase(String w) {
        String s = singular(w.toLowerCase(Locale.ROOT));
        return w.substring(0, Math.min(s.length(), w.length())).length() == s.length() ? w.substring(0, s.length()) : s;
    }

    @Override
    public String toString() {
        return "ObjectCatalog" + names();
    }
}
