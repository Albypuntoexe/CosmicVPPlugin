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
 * v7.0 - Trasformazioni PURE (senza LLM, senza VP) dello scenario di uno use case prima di misurarlo.
 *
 * <h3>1. Include "Caso A": il frammento non autonomo</h3>
 * Uno use case incluso come {@code Select customer} ("L'utente clicca Select. Il sistema mostra la schermata del cliente") non e'
 * una transazione COSMIC: da solo non ha un Entry significativo ne' un Write/Exit (violerebbe la regola <i>&lt;&lt;CFP:1&gt;&gt;</i>: un
 * processo funzionale vale almeno 2 CFP). I suoi passi appartengono al processo dello use case che lo include. Qui la riga
 * "Include UC-X" viene SOSTITUITA dai passi di X (etichettati {@code N.i1, N.i2...}), che si misurano cosi' nel contesto dello use
 * case chiamante e vengono contati UNA volta per ogni chiamante.
 *
 * <h3>2. Include "Caso B": lo use case autonomo</h3>
 * {@code Create a new customer} e' un processo funzionale completo e gia' misurato nel proprio use case: la riga di include resta nello
 * scenario del chiamante, ma non genera data movement (vedi {@link CosmicMicroLoop}): non si conta due volte.
 *
 * <h3>3. Generalizzazione</h3>
 * Un use case ASTRATTO non e' misurabile; i suoi passi (gia' espansi) sono ereditati dai figli concreti, che li ripetono prima dei propri.
 *
 * Tutte le righe generate hanno un'etichetta univoca (es. "7.i1") e una voce in {@link Expanded#origin}: la misura sa cosi' da quale
 * frammento/padre arriva ogni sotto-processo.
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
        String text = entryCondition.replaceAll("(?<=[-_])\\s+(?=[A-Za-z0-9])", "");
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
        return id == null ? "" : id.trim().toUpperCase(Locale.ROOT).replaceAll("[\\s.\\-_]+$", "");
    }

    // ======================================================================
    // Caso A: sostituzione del frammento al punto di include
    // ======================================================================

    /** Espansione di partenza: le righe del chunk senza modifiche. */
    public static Expanded of(List<StepRow> rows) {
        Expanded e = new Expanded();
        e.rows.addAll(rows);
        return e;
    }

    /**
     * Sostituisce ogni riga "Include {@code fragmentId}" con i passi del frammento.
     *
     * @param base           lo scenario di partenza (non modificato)
     * @param includeRef     id come e' scritto nelle righe "Include UC-..." (puo' differire dall'id del chunk, es. id duplicati nel documento)
     * @param fragmentId     id del chunk del frammento (e' l'origine registrata sulle righe generate)
     * @param fragmentRows   i passi del frammento (a loro volta gia' espansi)
     * @param fragmentOrigin origine delle sue righe generate (si conserva)
     * @param fragmentName   nome del frammento (solo per l'intestazione delle sezioni alternative)
     * @return lo scenario espanso; uguale a {@code base} se la riga di include non c'e'
     */
    public static Expanded inlineFragment(Expanded base, String includeRef, String fragmentId, List<StepRow> fragmentRows,
                                          Map<String, String> fragmentOrigin, String fragmentName) {
        Expanded out = new Expanded();
        out.origin.putAll(base.origin);
        out.inlinedFragmentIds.addAll(base.inlinedFragmentIds);
        out.inheritedFromIds.addAll(base.inheritedFromIds);
        Set<String> used = new HashSet<>();
        for (StepRow r : base.rows) used.add(r.label);
        for (Map.Entry<String, String> e : fragmentOrigin.entrySet()) used.add(e.getKey());

        boolean replacedAny = false;
        Map<Integer, Integer> counterMain = new HashMap<>();
        Map<Integer, Integer> counterAlt = new HashMap<>();
        Map<Integer, Integer> counterFragAlt = new HashMap<>();
        for (StepRow row : base.rows) {
            String target = UseCaseChunk.includeTargetOf(row.text);
            if (target == null || !normalizeId(target).equals(normalizeId(includeRef))) {
                out.rows.add(row);
                continue;
            }
            replacedAny = true;
            int baseStep = row.baseStep();
            for (StepRow f : fragmentRows) {
                // famiglia di lettere: i = passo del main scenario incluso da un passo main; j = incluso da un flusso alternativo;
                // k = flusso alternativo/eccezione del frammento stesso
                boolean fragmentAlt = !f.main;
                String letter = fragmentAlt ? "k" : (row.main ? "i" : "j");
                Map<Integer, Integer> counter = fragmentAlt ? counterFragAlt : (row.main ? counterMain : counterAlt);
                String label;
                do {
                    int n = counter.merge(baseStep, 1, Integer::sum);
                    label = baseStep + "." + letter + n;
                } while (!used.add(label));
                String section = row.main && !fragmentAlt ? row.section
                        : (fragmentAlt ? (f.section == null || f.section.isEmpty() ? "Exceptions" : f.section)
                                + (fragmentName == null || fragmentName.isEmpty() ? "" : " (" + fragmentName + ")")
                        : row.section);
                boolean main = row.main && !fragmentAlt;
                out.rows.add(new StepRow(label, f.actor, f.text, section, main));
                String origin = fragmentOrigin.get(f.label);
                out.origin.put(label, origin != null ? origin : fragmentId);
            }
        }
        if (replacedAny && !out.inlinedFragmentIds.contains(fragmentId)) out.inlinedFragmentIds.add(fragmentId);
        return replacedAny ? out : base;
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
