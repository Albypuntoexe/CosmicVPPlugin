package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trasformazioni PURE (senza LLM, senza VP) dello scenario di uno use case prima di misurarlo.
 *
 * <h3>v8.0 - Punti di include</h3>
 * Dalla v8.0 i passi di uno use case incluso NON si sostituiscono piu' come testo nello scenario del chiamante (che li faceva rimisurare
 * all'LLM in ogni chiamante): lo use case incluso si misura una volta e i suoi movimenti si inseriscono al punto di include
 * ({@link IncludedMovements}). Qui si rendono espliciti i punti di include scritti dentro una frase, trasformandoli in righe
 * "Include UC-X (...)":
 * <ul>
 *   <li>"... and executes the main scenario of UC-X" ({@link #rewriteExecuteReferences});</li>
 *   <li>"... searches for available services (UC-X)" con X incluso ({@link #rewriteIncludedReferences}).</li>
 * </ul>
 *
 * <h3>Generalizzazione</h3>
 * Un use case ASTRATTO non e' misurabile; i suoi passi sono ereditati dai figli concreti, che li ripetono prima dei propri.
 */
public final class ScenarioExpander {

    private ScenarioExpander() { }

    /** Scenario espanso: le righe da misurare e, per le righe generate, lo use case da cui provengono. */
    public static final class Expanded {
        public final List<StepRow> rows = new ArrayList<>();
        /** etichetta della riga generata -> id dello use case di origine (frammento incluso o padre astratto). */
        public final Map<String, String> origin = new LinkedHashMap<>();
        /** Frammenti effettivamente sostituiti al punto di include (id, in ordine, senza duplicati). */
        public final List<String> inlinedFragmentIds = new ArrayList<>();
        /** Padri astratti da cui sono state ereditate righe (id, in ordine). */
        public final List<String> inheritedFromIds = new ArrayList<>();

        public Expanded copy() {
            Expanded e = new Expanded();
            e.rows.addAll(rows);
            e.origin.putAll(origin);
            e.inlinedFragmentIds.addAll(inlinedFragmentIds);
            e.inheritedFromIds.addAll(inheritedFromIds);
            return e;
        }
    }

    // ======================================================================
    // Riconoscimento del frammento dal documento (Entry Condition)
    // ======================================================================

    /** "... the user is executing the main scenario of UC-PRE-02": lo use case si esegue DENTRO un altro. */
    private static final Pattern EXECUTING_CUE = Pattern.compile(
            "(?i)\\b(?:is|are|being)\\s+(?:currently\\s+)?(?:executing|performing|running)\\b|\\bduring\\s+the\\s+execution\\b");
    private static final Pattern UC_REF = Pattern.compile(
            "(?i)\\bUC[-_]?[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*");

    /**
     * Id citati dopo un'espressione di "esecuzione in corso" nell'Entry Condition. Non cita le clausole di successo ("has been executed
     * successfully": lo use case parte DOPO quell'altro, non dentro): quello e' un ordine di esecuzione, non un frammento.
     */
    public static Set<String> executingReferences(String entryCondition) {
        Set<String> out = new LinkedHashSet<>();
        if (entryCondition == null) return out;
        // il documento ha refusi come "UC-PRE- 01": si ricompatta lo spazio dopo il trattino
        String text = UseCaseChunk.normalizeDashes(entryCondition).replaceAll("(?<=[-_])\\s+(?=[A-Za-z0-9])", "");
        Matcher cue = EXECUTING_CUE.matcher(text);
        while (cue.find()) {
            int clauseEnd = clauseEnd(text, cue.end());
            Matcher ref = UC_REF.matcher(text.substring(cue.end(), clauseEnd));
            while (ref.find()) out.add(normalizeId(ref.group()));
        }
        return out;
    }

    /** Fine della clausola: prossimo " AND "/" OR " (o fine testo). */
    private static int clauseEnd(String text, int from) {
        Matcher m = Pattern.compile("(?i)\\s(?:and|or)\\s").matcher(text);
        return m.find(from) ? m.start() : text.length();
    }

    /**
     * true se l'Entry Condition dice che lo use case viene eseguito DENTRO uno degli use case in {@code includerIds} (cioe' di quelli
     * che lo includono davvero): e' il segnale esplicito di un frammento (Caso A). Un use case citato ma che non lo include non conta.
     */
    public static boolean isInlineCue(String entryCondition, Collection<String> includerIds) {
        Set<String> refs = executingReferences(entryCondition);
        if (refs.isEmpty()) return false;
        for (String includer : includerIds) {
            if (refs.contains(normalizeId(includer))) return true;
        }
        return false;
    }

    static String normalizeId(String id) {
        return id == null ? "" : UseCaseChunk.normalizeDashes(id).trim().toUpperCase(Locale.ROOT).replaceAll("[\\s.\\-_]+$", "");
    }

    /** Espansione di partenza: le righe del chunk senza modifiche. */
    public static Expanded of(List<StepRow> rows) {
        Expanded e = new Expanded();
        e.rows.addAll(rows);
        return e;
    }

    // ======================================================================
    // v7.2 - Riferimenti "executes the main scenario of UC-X" dentro una frase
    // ======================================================================

    /** "... and executes the main scenario of UC-GES-03.2": richiamo di un altro use case dentro la frase di un passo. */
    private static final Pattern EXEC_REF = Pattern.compile(
            "(?i)\\b(?:executes?|executing|performs?|performing|runs?|running)\\s+(?:the\\s+)?(?:main\\s+scenario\\s+of\\s+)?(?:use\\s+case\\s+)?"
                    + "(UC[-_]?[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*)");
    private static final Pattern EXEC_CLAUSE = Pattern.compile(
            "(?i)\\s*(?:[,;]\\s*|\\band\\s+(?:then\\s+)?)?\\b(?:executes?|executing|performs?|performing|runs?|running)\\s+(?:the\\s+)?"
                    + "(?:main\\s+scenario\\s+of\\s+)?(?:use\\s+case\\s+)?UC[-_]?[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*(?:\\s*\\([^)]*\\))?");

    /** Id dello use case richiamato con "executes (the main scenario of) UC-X", altrimenti null. Le righe "Include UC-..." non contano. */
    public static String executesTargetOf(String sentence) {
        if (sentence == null || UseCaseChunk.callTargetOf(sentence) != null) return null;
        Matcher m = EXEC_REF.matcher(UseCaseChunk.normalizeDashes(sentence));
        if (!m.find()) return null;
        return m.group(1).replaceAll("[.\\-_]+$", "");
    }

    /**
     * Una frase come "The user fills in the fiscal code field and executes the main scenario of UC-GES-03.2" (UC-PRE-02, passo 6) contiene DUE
     * cose: l'inserimento dei dati (passo di questo use case) e il richiamo di un altro use case, cioe' un punto di include.
     * v8.0 (G-2): la clausola del richiamo viene tolta dal testo da misurare e, SUBITO DOPO, si aggiunge una riga "Include UC-X (...)" con
     * etichetta "N.x1": li' si inseriscono i movimenti di UC-X, misurato una sola volta (ground truth FP23: Entry del codice fiscale, poi Read e
     * Exit del cliente di View customer details). Se senza la clausola non resta una frase di senso compiuto, la riga diventa essa stessa la
     * riga di include.
     *
     * @param e scenario da modificare sul posto (le righe mantengono attore e sezione)
     * @return una nota per ogni riga riscritta
     */
    public static List<String> rewriteExecuteReferences(Expanded e) {
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < e.rows.size(); i++) {
            StepRow r = e.rows.get(i);
            String target = executesTargetOf(r.text);
            if (target == null) continue;
            String stripped = EXEC_CLAUSE.matcher(UseCaseChunk.normalizeDashes(r.text)).replaceFirst("").replaceAll("\\s+", " ").trim();
            boolean hadDot = r.text.trim().endsWith(".");
            stripped = stripped.replaceAll("[\\s,;.]+$", "").replaceAll("(?i)\\s+(?:and|then)$", "").trim();
            if (stripped.split("\\s+").length >= 4) {
                // la riga di include descrive SOLO il richiamo: la parte che precede e' un passo proprio, gia' nella riga riscritta
                String include = "Include " + target + " (executes the main scenario of " + target + ")";
                e.rows.set(i, new StepRow(r.label, r.actor, stripped + (hadDot ? "." : ""), r.section, r.main));
                e.rows.add(i + 1, new StepRow(r.label + ".x1", r.actor, include, r.section, r.main));
                i++;
                notes.add("Passo " + r.label + ": il richiamo di [" + target + "] (\"" + abbreviateText(r.text, 70) + "\") e' un punto di include: "
                        + "si misura la parte che lo precede e, subito dopo, si inseriscono i movimenti di [" + target + "].");
            } else {
                String include = "Include " + target + " (" + r.text.trim().replaceAll("[.]+$", "") + ")";
                e.rows.set(i, new StepRow(r.label, r.actor, include, r.section, r.main));
                notes.add("Passo " + r.label + ": richiamo di [" + target + "] trattato come riga di include (vi si inseriscono i suoi movimenti).");
            }
        }
        return notes;
    }

    /**
     * v10.1.2 (P-10.1.12) - Una riga dello use case base che scrive l'id (o il nome esatto) di uno use case che lo estende e' il punto in cui il
     * base avvia l'estensione: un richiamo, non un passo del base. Diventa una riga {@link UseCaseChunk#extendCallRow} (il testo del documento
     * resta fra parentesi): nessun data movement, mai l'evento scatenante, nessuna espansione (C4: l'estensione e' un processo a se').
     * K01726: "In step 3, the user executes the use case MTC: US1.003- Remove a televist request." nel flusso alternativo di US1.001 era misurata
     * come movimento del base, che il [GT] di [CosMet] non conta (FP1 = 1/1/1/0). Si applica dopo le riscritture degli include, solo alle righe
     * che non sono gia' richiami. Scelta di progetto (revisione delle fonti: NON COPERTO), retta dal [GT].
     *
     * @param extensions {id, nome} degli use case che estendono quello misurato
     */
    public static List<String> rewriteExtensionCalls(Expanded e, List<String[]> extensions) {
        List<String> notes = new ArrayList<>();
        if (extensions == null || extensions.isEmpty()) return notes;
        for (int i = 0; i < e.rows.size(); i++) {
            StepRow r = e.rows.get(i);
            if (r.text == null || UseCaseChunk.callTargetOf(r.text) != null) continue;
            for (String[] ext : extensions) {
                if (!writesId(r.text, ext[0]) && !writesName(r.text, ext[1])) continue;
                e.rows.set(i, new StepRow(r.label, r.actor, UseCaseChunk.extendCallRow(ext[0], r.text), r.section, r.main));
                notes.add("Passo " + (r.label == null ? "" : r.label) + ": avvia l'estensione [" + ext[0] + "] " + ext[1] + " (\""
                        + abbreviateText(r.text, 70) + "\"): richiamo, nessun data movement in questo processo (l'estensione e' un processo a se').");
                break;
            }
        }
        return notes;
    }

    /**
     * true se il testo scrive l'id (trattini normalizzati, maiuscole indifferenti, spazi dell'id facoltativi), non preceduto da lettere o cifre e
     * non seguito da cifre o da ".cifra" ("UC.1" non vale dentro "UC.10" o "UC.1.2").
     */
    static boolean writesId(String text, String id) {
        String k = id == null ? "" : UseCaseChunk.normalizeDashes(id).trim();
        if (k.isEmpty() || text == null) return false;
        StringBuilder re = new StringBuilder("(?<![\\p{L}\\p{N}])");
        boolean first = true;
        for (String part : k.split("\\s+")) {
            if (!first) re.append("\\s*");
            re.append(Pattern.quote(part));
            first = false;
        }
        re.append("(?![0-9]|\\.[0-9])");
        return Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE).matcher(UseCaseChunk.normalizeDashes(text)).find();
    }

    /** true se il testo scrive il nome esatto (minuscole, punteggiatura come spazi). */
    static boolean writesName(String text, String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (n.isEmpty()) return false;
        String t = " " + UseCaseChunk.normalizeDashes(text).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ") + " ";
        return t.contains(" " + n + " ");
    }

    /** Riferimento a uno use case citato fra parentesi dentro una frase: "... searches for available services (UC-GES-02.1)". */
    private static final Pattern PAREN_UC_REF = Pattern.compile("(?i)\\(\\s*(UC[-_]?[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*)\\s*\\)");

    /**
     * v7.4 - Il documento segna il PUNTO di un {@code <<include>>} anche dentro una frase, citando l'id fra parentesi: "The hotel manager searches
     * for available services (UC-GES-02.1)" (UC-GES-05.2), "The system inserts the new customer details into persistent storage
     * (UC-GES-03.4.1)" (UC-GES-03.4). Se l'id citato e' uno use case INCLUSO, quella frase e' l'esecuzione dell'incluso: diventa una riga
     * "Include UC-X (...)", nessun data movement proprio e mai un triggering event. v8.0: vi si inseriscono i movimenti dell'incluso.
     *
     * @param e           scenario da modificare sul posto
     * @param includedIds id (normalizzati) degli use case inclusi da questo use case
     * @return una nota per ogni riga riscritta
     */
    public static List<String> rewriteIncludedReferences(Expanded e, Collection<String> caseBIds) {
        List<String> notes = new ArrayList<>();
        if (caseBIds == null || caseBIds.isEmpty()) return notes;
        for (int i = 0; i < e.rows.size(); i++) {
            StepRow r = e.rows.get(i);
            if (r.text == null || UseCaseChunk.callTargetOf(r.text) != null) continue;
            Matcher m = PAREN_UC_REF.matcher(UseCaseChunk.normalizeDashes(r.text));
            String target = null;
            while (m.find()) {
                String id = m.group(1).replaceAll("[.\\-_]+$", "");
                if (caseBIds.contains(normalizeId(id))) {
                    target = id;
                    break;
                }
            }
            if (target == null) continue;
            e.rows.set(i, new StepRow(r.label, r.actor, "Include " + target + " (" + r.text.trim().replaceAll("[.]+$", "") + ")", r.section, r.main));
            notes.add("Passo " + r.label + ": la frase richiama [" + target + "] (\"" + abbreviateText(r.text, 70) + "\"), use case incluso: "
                    + "e' il punto di include, vi si inseriscono i suoi movimenti (misurato una sola volta).");
        }
        return notes;
    }

    private static String abbreviateText(String s, int max) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }

    // ======================================================================
    // Generalizzazione: i figli ereditano i passi del padre astratto
    // ======================================================================

    /**
     * Scenario di un figlio concreto = passi del padre astratto (gia' espansi) + passi propri. Le etichette del figlio sono spostate in
     * avanti del numero di passi del padre, cosi' restano univoche e i flussi alternativi ("5.a1") continuano a riferirsi al loro passo.
     */
    public static Expanded inheritFrom(Expanded parent, String parentId, Expanded own) {
        int shift = 0;
        for (StepRow r : parent.rows) {
            if (r.main) shift = Math.max(shift, r.baseStep());
        }
        Expanded out = new Expanded();
        out.rows.addAll(parent.rows);
        for (StepRow r : parent.rows) {
            if (!parent.origin.containsKey(r.label)) out.origin.put(r.label, parentId);
        }
        out.origin.putAll(parent.origin);
        for (StepRow r : own.rows) {
            String shifted = shiftLabel(r.label, shift);
            out.rows.add(new StepRow(shifted, r.actor, r.text, r.section, r.main));
            String origin = own.origin.get(r.label);
            if (origin != null) out.origin.put(shifted, origin);
        }
        out.inlinedFragmentIds.addAll(parent.inlinedFragmentIds);
        for (String id : own.inlinedFragmentIds) if (!out.inlinedFragmentIds.contains(id)) out.inlinedFragmentIds.add(id);
        out.inheritedFromIds.addAll(parent.inheritedFromIds);
        if (!out.inheritedFromIds.contains(parentId)) out.inheritedFromIds.add(parentId);
        return out;
    }

    /** "3" con spostamento 11 -> "14"; "5.a1" -> "16.a1"; etichetta non numerica: invariata. */
    static String shiftLabel(String label, int shift) {
        if (shift == 0 || label == null) return label;
        Matcher m = Pattern.compile("^(\\d+)(.*)$").matcher(label.trim());
        if (!m.matches()) return label;
        return (Integer.parseInt(m.group(1)) + shift) + m.group(2);
    }
}
