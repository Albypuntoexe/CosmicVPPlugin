package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * v7.0 - Il MOTORE DI MISURA del plugin: dato l'insieme degli use case del documento decide, per ciascuno, COME va misurato.
 *
 * <p>Prima della v7.0 ogni use case produceva sempre UN processo funzionale (FP), contato in modo indipendente dagli altri. Questo
 * violava il COSMIC in quattro modi, tutti risolti qui:</p>
 * <ol>
 *   <li><b>1:1 use case &harr; FP.</b> Un FP e' una transazione avviata da UN evento scatenante. Ogni use case viene diviso in uno o piu'
 *       processi funzionali da {@link FpSegmenter} (proposta dell'LLM + validazione deterministica in Java) e corretto da
 *       {@link FpNormalizer} dopo la misura.</li>
 *   <li><b>&lt;&lt;include&gt;&gt; Caso A (frammento non autonomo).</b> Se lo use case incluso non e' una transazione completa (esplicito
 *       nell'Entry Condition "l'utente sta eseguendo UC-X", oppure misurato da solo non e' valido ed e' incluso da altri), NON e' un FP:
 *       i suoi passi sostituiscono la riga di include e si misurano dentro lo use case chiamante ({@link ScenarioExpander}).</li>
 *   <li><b>&lt;&lt;include&gt;&gt; Caso B (use case autonomo).</b> Se e' un FP completo gia' misurato nel proprio use case, la riga di include
 *       resta senza data movement nel chiamante: non si conta due volte.</li>
 *   <li><b>Generalizzazione.</b> Lo use case astratto non e' misurabile; i suoi passi sono ereditati dai figli concreti, che sono gli unici a
 *       essere misurati.</li>
 * </ol>
 *
 * <p>L'ordine e' garantito dalla visita in profondita' di {@link #measure(String)}: prima si risolvono gli use case inclusi e i padri
 * astratti (la loro classificazione serve per espandere lo scenario del chiamante), poi lo use case stesso. Ogni esito e' memorizzato: uno
 * use case non viene mai misurato due volte. Classe pura Java (nessuna dipendenza da Swing/VP/HTTP).</p>
 */
public final class UseCaseMeasurer {

    /** Come e' stato trattato uno use case. */
    public enum Role {
        /** Misurato: produce uno o piu' processi funzionali. */
        CONCRETE,
        /** Frammento incluso non autonomo (Caso A): nessun FP, i suoi passi sono contati dai chiamanti. */
        FRAGMENT,
        /** Use case astratto: nessun FP, i suoi passi sono ereditati dai figli. */
        ABSTRACT
    }

    /** Step 1 (Split): restituisce {testo diviso, scenario originale ripulito}; con un Split vuoto i due coincidono. */
    @FunctionalInterface
    public interface Splitter {
        String[] split(String scenarioPart) throws IOException, InterruptedException;
    }

    /** Avanzamento/log/annullamento (thread di lavoro). */
    public interface Hooks {
        void onStage(UseCaseChunk chunk, String stage);

        void onSentence(UseCaseChunk chunk, int index, int total, String sentence, String stage);

        void onLog(UseCaseChunk chunk, String message);

        /** Lancia un'eccezione unchecked se l'utente ha annullato. */
        void checkCancelled();
    }

    /** Esito della misura di UN use case. */
    public static final class Outcome {
        public final UseCaseChunk chunk;
        public Role role = Role.CONCRETE;
        public final List<FunctionalProcess> functionalProcesses = new ArrayList<>();
        /** Scenario effettivamente misurato (frammenti sostituiti, passi ereditati). */
        public ScenarioExpander.Expanded expanded;
        /** Note per l'utente (Read implicita, processi fusi, motivo della classificazione...). */
        public final List<String> notes = new ArrayList<>();
        public String error;
        /** true se NESSUNA frase e' stata misurata (formato di risposta mai rispettato). */
        public boolean unusable;
        public int sentences;
        public int failedSentences;

        Outcome(UseCaseChunk chunk) {
            this.chunk = chunk;
        }

        public boolean failed() {
            return error != null || unusable;
        }
    }

    private final List<UseCaseChunk> chunks;
    private final CosmicMicroLoop.LlmCall llm;
    private final Splitter splitter;
    private final Hooks hooks;
    private final int maxChunkChars;

    private final Map<String, UseCaseChunk> byId = new LinkedHashMap<>();
    private final Map<String, UseCaseChunk> byNormalizedId = new HashMap<>();
    /** id dello use case incluso -> id di chi lo include. */
    private final Map<String, List<String>> includersOf = new HashMap<>();
    /** id del figlio -> id dei padri (use case che dichiarano "Generalization of" verso di lui). */
    private final Map<String, List<String>> parentsOf = new HashMap<>();
    /** v7.2 - id dello use case BASE -> {id dell'estensione, punto di estensione} (<<extend>>: ogni estensione e' un FP distinto). */
    private final Map<String, List<String[]>> extendersOf = new HashMap<>();
    private final Map<String, Outcome> outcomes = new HashMap<>();
    private final Set<String> visiting = new HashSet<>();

    public UseCaseMeasurer(List<UseCaseChunk> chunks, CosmicMicroLoop.LlmCall llm, Splitter splitter, Hooks hooks, int maxChunkChars) {
        this.chunks = new ArrayList<>(chunks);
        this.llm = llm;
        this.splitter = splitter;
        this.hooks = hooks;
        this.maxChunkChars = maxChunkChars;
        for (UseCaseChunk c : chunks) {
            byId.put(c.id, c);
            byNormalizedId.putIfAbsent(ScenarioExpander.normalizeId(c.id), c);
        }
        for (UseCaseChunk c : chunks) {
            for (String ref : c.includedIds) {
                UseCaseChunk target = resolve(ref);
                if (target != null && !target.id.equals(c.id)) addOnce(includersOf, target.id, c.id);
            }
            for (UseCaseChunk.ExtendRef er : c.extendsRefs) {
                UseCaseChunk base = resolve(er.targetId);
                if (base != null && !base.id.equals(c.id)) {
                    List<String[]> list = extendersOf.computeIfAbsent(base.id, k -> new ArrayList<>());
                    boolean dup = false;
                    for (String[] x : list) if (x[0].equals(c.id)) dup = true;
                    if (!dup) list.add(new String[]{c.id, er.extensionPoint});
                }
            }
            for (String childRef : c.meta.generalizesRefs) {
                UseCaseChunk child = resolve(childRef);
                if (child != null && !child.id.equals(c.id)) addOnce(parentsOf, child.id, c.id);
            }
        }
    }

    private static void addOnce(Map<String, List<String>> map, String key, String value) {
        List<String> list = map.computeIfAbsent(key, k -> new ArrayList<>());
        if (!list.contains(value)) list.add(value);
    }

    private UseCaseChunk resolve(String ref) {
        if (ref == null) return null;
        UseCaseChunk exact = byId.get(ref);
        return exact != null ? exact : byNormalizedId.get(ScenarioExpander.normalizeId(ref));
    }

    /** Id degli use case che includono {@code id} (vuota se nessuno). */
    public List<String> includersOf(String id) {
        List<String> l = includersOf.get(id);
        return l == null ? new ArrayList<String>() : new ArrayList<>(l);
    }

    /** Id dei padri astratti/generali di {@code id} (vuota se nessuno). */
    public List<String> parentsOf(String id) {
        List<String> l = parentsOf.get(id);
        return l == null ? new ArrayList<String>() : new ArrayList<>(l);
    }

    /**
     * Registra l'esito di uno use case GIA' noto (non lo si misura): serve alla "Rimisura da VP", dove gli use case non modificati
     * conservano la loro misura ma il loro ruolo (frammento/astratto) e i loro passi servono ancora a espandere quelli modificati.
     */
    public void seed(String id, Role role) {
        UseCaseChunk chunk = byId.get(id);
        if (chunk == null || outcomes.containsKey(id)) return;
        Outcome o = new Outcome(chunk);
        o.role = role;
        o.expanded = ScenarioExpander.of(chunk.stepRows());
        outcomes.put(id, o);
    }

    /** Dimentica l'esito (anche seminato) di {@code id}: la prossima {@link #measure(String)} lo rimisura. */
    public void forget(String id) {
        outcomes.remove(id);
    }

    /** L'esito gia' calcolato, o null. */
    public Outcome outcomeOf(String id) {
        return outcomes.get(id);
    }

    // ======================================================================
    // Visita in profondita'
    // ======================================================================

    /**
     * Misura (se non gia' fatto) lo use case {@code id} e, prima, quelli da cui dipende. Gli errori di rete ({@link IOException}) vengono
     * registrati nell'esito; l'annullamento dell'utente (eccezione unchecked di {@link Hooks#checkCancelled}) si propaga.
     */
    public Outcome measure(String id) throws InterruptedException {
        Outcome cached = outcomes.get(id);
        if (cached != null) return cached;
        UseCaseChunk chunk = byId.get(id);
        if (chunk == null) return null;

        visiting.add(id);
        Outcome o = new Outcome(chunk);
        try {
            ScenarioExpander.Expanded exp = ScenarioExpander.of(chunk.stepRows());

            // 1) gli use case inclusi: serve sapere se sono frammenti (Caso A) prima di misurare il chiamante
            Set<String> caseB = new HashSet<>();
            for (String ref : chunk.includedIds) {
                UseCaseChunk inc = resolve(ref);
                if (inc == null || inc.id.equals(id)) continue;
                if (visiting.contains(inc.id)) {
                    hooks.onLog(chunk, "include ciclico con [" + inc.id + "]: il legame non viene espanso.");
                    continue;
                }
                Outcome io = measure(inc.id);
                if (io != null && io.role == Role.FRAGMENT && io.expanded != null) {
                    exp = ScenarioExpander.inlineFragment(exp, ref, inc.id, io.expanded.rows, io.expanded.origin, inc.name);
                } else {
                    caseB.add(ScenarioExpander.normalizeId(inc.id));
                    caseB.add(ScenarioExpander.normalizeId(ref));
                }
            }
            // 1b) v7.4 - frasi che citano fra parentesi uno use case incluso autonomo (Caso B): sono il punto di include, non un passo da misurare
            o.notes.addAll(ScenarioExpander.rewriteIncludedReferences(exp, caseB));

            // 2) i padri astratti: i figli concreti ne ereditano i passi
            for (String parentId : parentsOf(id)) {
                if (visiting.contains(parentId)) {
                    hooks.onLog(chunk, "generalizzazione ciclica con [" + parentId + "]: ignorata.");
                    continue;
                }
                Outcome po = measure(parentId);
                if (po != null && po.expanded != null) {
                    exp = ScenarioExpander.inheritFrom(po.expanded, parentId, exp);
                }
            }
            // 2b) v7.2 - "executes the main scenario of UC-X" dentro una frase: richiamo di un processo autonomo, non si misura qui
            o.notes.addAll(ScenarioExpander.rewriteExecuteReferences(exp));
            o.expanded = exp;
            for (String f : exp.inlinedFragmentIds) {
                UseCaseChunk fc = byId.get(f);
                o.notes.add("Include di frammento (Caso A): i passi di [" + f + "]" + (fc == null ? "" : " " + fc.name)
                        + " sono misurati qui, al punto di include, perche' da solo non e' un processo funzionale completo.");
            }
            for (String p : exp.inheritedFromIds) {
                UseCaseChunk pc = byId.get(p);
                o.notes.add("Generalizzazione: i passi del genitore astratto [" + p + "]" + (pc == null ? "" : " " + pc.name)
                        + " sono ereditati da questo use case concreto.");
            }

            // 3) classificazione
            List<String> includers = includersOf(id);
            if (chunk.meta.abstractUc) {
                o.role = Role.ABSTRACT;
                o.notes.add("Use case ASTRATTO: non e' misurabile (nessun CFP); i figli concreti ereditano passi e attori e sono misurati al suo posto.");
                hooks.onLog(chunk, "use case astratto: escluso dalla misura.");
                outcomes.put(id, o);
                return o;
            }
            if (!includers.isEmpty() && ScenarioExpander.isInlineCue(chunk.meta.entryCondition, includers)) {
                o.role = Role.FRAGMENT;
                o.notes.add("Frammento incluso (Caso A): l'Entry Condition dice che viene eseguito DENTRO " + includers
                        + ". Non e' un processo funzionale autonomo: nessun CFP qui, i suoi passi sono contati negli use case che lo includono.");
                hooks.onLog(chunk, "frammento incluso (Entry Condition): misurato dentro " + includers + ".");
                outcomes.put(id, o);
                return o;
            }

            // 3b) v7.2 - <<extend>>: ogni estensione (con il suo punto di estensione) e' un processo funzionale DISTINTO, misurato nel proprio
            //     use case e mai sommato a quello base. Le note rendono esplicita questa scelta nelle due direzioni.
            for (String[] ext : extendersOf.getOrDefault(id, new ArrayList<String[]>())) {
                UseCaseChunk ec = byId.get(ext[0]);
                o.notes.add("Estensione <<extend>>: [" + ext[0] + "]" + (ec == null ? "" : " " + ec.name)
                        + (ext[1].isEmpty() ? "" : " (punto di estensione: " + ext[1] + ")")
                        + " e' un processo funzionale distinto, misurato a parte: i suoi CFP non sono contati in questo use case.");
            }
            for (UseCaseChunk.ExtendRef er : chunk.extendsRefs) {
                UseCaseChunk base = resolve(er.targetId);
                o.notes.add("Estensione <<extend>> di [" + er.targetId + "]" + (base == null ? "" : " " + base.name)
                        + (er.extensionPoint.isEmpty() ? "" : " al punto di estensione '" + er.extensionPoint + "'")
                        + ": e' un processo funzionale distinto, misurato qui e non nello use case base.");
            }

            // 4) misura
            try {
                measureConcrete(o);
            } catch (IOException e) {
                o.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                hooks.onLog(chunk, "ERRORE: " + o.error);
            }

            // 4b) v7.4 - CONTENITORE: tolti i richiami agli use case inclusi autonomi, nessun processo ha un Entry (l'utente apre solo una
            //     schermata e poi esegue l'altro use case, es. UC-GES-03.4 "Insert a new customer" -> UC-GES-03.4.1). Non c'e' un triggering
            //     event proprio: non e' un processo funzionale e i suoi movimenti residui (il messaggio finale) non si contano qui.
            if (!o.failed() && isContainer(o)) {
                for (FunctionalProcess fp : o.functionalProcesses) {
                    for (SubProcess sp : fp.subProcesses) {
                        sp.dataMovementType = null;
                        sp.dataGroup = null;
                        sp.objectOfInterest = null;
                        sp.functionalUser = null;
                    }
                }
                o.notes.add("Contenitore: senza i richiami agli use case inclusi autonomi " + includedCaseB(o) + " non resta alcun Entry, quindi nessun "
                        + "triggering event proprio. Non e' un processo funzionale: il processo e' quello dello use case incluso, misurato una sola volta "
                        + "nel proprio use case (nessun CFP e nessuna violazione qui).");
                hooks.onLog(chunk, "contenitore di " + includedCaseB(o) + ": nessun CFP proprio.");
            }

            // 5) Caso A "per misura": incluso da altri e, misurato da solo, non e' una transazione valida
            boolean incompleteAlone = !includers.isEmpty() && chunk.extendsRefs.isEmpty() && !o.failed() && !o.functionalProcesses.isEmpty()
                    && !allComplete(o.functionalProcesses, new HashSet<>(o.expanded.inheritedFromIds));
            if (incompleteAlone && StepAnalyzer.looksLikeTransaction(toRows(o.expanded.rows))) {
                // v7.2 - il TESTO descrive una transazione (l'utente fornisce dati / chiede qualcosa, il sistema consegna o memorizza un risultato): e' uno use
                // case AUTONOMO (caso B, misurato nel proprio package e non ricontato negli use case che lo includono). Che la misura sia incompleta e' un
                // errore di misura da correggere (violazione visibile), non un motivo per farlo sparire dal conteggio.
                o.notes.add("Use case autonomo (caso B): il testo contiene un passo dell'utente con dati e un risultato del sistema, ma la misura e' incompleta "
                        + "(serve un Entry e almeno un Write o un Exit): resta misurato qui e va verificato a mano.");
                hooks.onLog(chunk, "misura incompleta ma il testo e' una transazione: resta autonomo (caso B), verificare.");
                incompleteAlone = false;
            }
            if (incompleteAlone) {
                o.role = Role.FRAGMENT;
                o.functionalProcesses.clear();
                o.notes.add("Frammento incluso (Caso A): misurato da solo non e' un processo funzionale valido (serve un Entry e almeno un Write o "
                        + "un Exit), ed e' incluso da " + includers + ". I suoi passi sono quindi contati negli use case che lo includono.");
                hooks.onLog(chunk, "non autonomo: diventa frammento di " + includers + ".");
            }
            outcomes.put(id, o);
            return o;
        } finally {
            visiting.remove(id);
        }
    }

    /** Righe dello scenario nel formato di {@link StepAnalyzer}. */
    static List<StepAnalyzer.Row> toRows(List<StepRow> rows) {
        List<StepAnalyzer.Row> out = new ArrayList<>(rows.size());
        for (final StepRow r : rows) {
            out.add(new StepAnalyzer.Row() {
                @Override public String actor() { return r.actor; }
                @Override public String text() { return r.text; }
                @Override public boolean main() { return r.main; }
                @Override public boolean include() { return com.cosmic.vpplugin.document.UseCaseChunk.includeTargetOf(r.text) != null; }
                @Override public String label() { return r.label; }
            });
        }
        return out;
    }

    /** Id degli use case inclusi autonomi richiamati dallo scenario espanso (righe "Include UC-..."). */
    private static List<String> includedCaseB(Outcome o) {
        List<String> out = new ArrayList<>();
        if (o.expanded == null) return out;
        for (StepRow r : o.expanded.rows) {
            String t = com.cosmic.vpplugin.document.UseCaseChunk.includeTargetOf(r.text);
            if (t != null && !out.contains(t)) out.add(t);
        }
        return out;
    }

    /** v7.4 - true se lo use case richiama use case inclusi autonomi e nessuno dei suoi processi ha un Entry. */
    static boolean isContainer(Outcome o) {
        if (includedCaseB(o).isEmpty() || o.functionalProcesses.isEmpty()) return false;
        for (FunctionalProcess fp : o.functionalProcesses) {
            for (SubProcess sp : fp.subProcesses) {
                String dm = sp.dataMovementType == null ? "" : sp.dataMovementType.trim().toUpperCase(Locale.ROOT);
                if (dm.equals("E") || dm.equals("ENTRY")) return false;
            }
        }
        return true;
    }

    private static boolean allComplete(List<FunctionalProcess> fps, Set<String> inheritedFromIds) {
        for (FunctionalProcess fp : fps) if (!FpNormalizer.isComplete(fp, inheritedFromIds)) return false;
        return true;
    }

    // ======================================================================
    // Misura di uno use case concreto: segmentazione -> Split -> micro-loop -> normalizzazione
    // ======================================================================

    private void measureConcrete(Outcome o) throws IOException, InterruptedException {
        final UseCaseChunk chunk = o.chunk;
        final List<StepRow> rows = o.expanded.rows;
        final List<List<String>> segmentLines = new ArrayList<>();
        final List<String> segmentTriggers = new ArrayList<>();
        if (rows.isEmpty()) {
            // nessuna riga riconoscibile (testo libero): un solo processo, come prima della v7.0
            segmentLines.add(new ArrayList<>(chunk.scenarioLines));
            segmentTriggers.add(null);
        } else {
            hooks.onStage(chunk, "Step 1/3: triggering event");
            FpSegmenter segmenter = new FpSegmenter(llm, observerFor(chunk, ""));
            for (FpSegmenter.Segment seg : segmenter.segment(chunk.name, rows)) {
                segmentLines.add(seg.toScenarioLines());
                segmentTriggers.add(seg.triggeringEvent);
            }
        }
        final int segCount = segmentLines.size();
        if (segCount > 1) {
            hooks.onLog(chunk, segCount + " triggering event individuati: " + segCount + " processi funzionali.");
        }

        List<FunctionalProcess> fps = new ArrayList<>();
        for (int k = 0; k < segCount; k++) {
            hooks.checkCancelled();
            String segSuffix = segCount > 1 ? " [processo " + (k + 1) + "/" + segCount + "]" : "";
            UseCaseChunk segChunk = chunk.withScenarioLines(segmentLines.get(k));
            List<String> parts = segChunk.toParts(maxChunkChars);
            if (parts.size() > 1) hooks.onLog(chunk, "scenario lungo: diviso in " + parts.size() + " parti (stesso processo)" + segSuffix + ".");

            List<FunctionalProcess> partFps = new ArrayList<>();
            for (int p = 0; p < parts.size(); p++) {
                hooks.checkCancelled();
                String suffix = segSuffix + (parts.size() > 1 ? " (parte " + (p + 1) + "/" + parts.size() + ")" : "");
                hooks.onStage(chunk, "Step 2/3: split" + suffix);
                String part = trimNewlines(parts.get(p));
                String[] split = splitter.split(part);
                if (split[0] == split[1]) hooks.onLog(chunk, "output dello Split vuoto: uso lo scenario originale per lo Step 3.");
                hooks.onStage(chunk, "Step 3/3: misura" + suffix);
                CosmicMicroLoop loop = new CosmicMicroLoop(llm, observerFor(chunk, "Step 3/3: misura" + suffix));
                CosmicMicroLoop.Result r = loop.measure(chunk.name, split[0], split[1]);
                o.sentences += r.sentences;
                o.failedSentences += r.failed.size();
                o.notes.addAll(r.notes);
                attachOrigins(r, o.expanded);
                partFps.add(r.functionalProcess);
            }
            FunctionalProcess fp = partFps.size() == 1 ? partFps.get(0) : mergeParts(partFps);
            String trigger = segmentTriggers.get(k);
            if (trigger != null && !trigger.trim().isEmpty()) fp.triggeringEvent = trigger;
            fps.add(fp);
        }

        List<String> mergeNotes = new ArrayList<>();
        Set<String> inherited = new HashSet<>(o.expanded.inheritedFromIds);
        List<FunctionalProcess> normalized = FpNormalizer.mergeIncomplete(fps, mergeNotes, inherited);
        // v7.3 - ultima rete di sicurezza, DOPO la fusione: un processo ancora senza Entry riceve l'Entry solo da un passo dell'utente che
        // innesca un trattamento di dati di dominio (mai da Cancel/Continue o dall'apertura di una form vuota)
        for (FunctionalProcess fp : normalized) CosmicMicroLoop.repairMissingEntry(fp, inherited, mergeNotes);
        // v7.5 - un Exit prima dell'Entry che avvia il processo, senza Read che ne sia la sorgente, mostra dati di un altro processo
        for (FunctionalProcess fp : normalized) CosmicMicroLoop.dropUnsourcedExits(fp, mergeNotes);
        for (String n : mergeNotes) {
            o.notes.add(n);
            hooks.onLog(chunk, n);
        }
        o.functionalProcesses.addAll(normalized);
        o.unusable = o.sentences > 0 && o.failedSentences == o.sentences;
        if (o.failedSentences > 0) {
            hooks.onLog(chunk, o.failedSentences + "/" + o.sentences + " frasi non misurate (evidenziate nella tab Struttura: correggile a mano).");
        }
    }

    private CosmicMicroLoop.Observer observerFor(final UseCaseChunk chunk, final String stage) {
        return new CosmicMicroLoop.Observer() {
            @Override public void onSentence(int index, int total, String sentence) { hooks.onSentence(chunk, index, total, sentence, stage); }
            @Override public void onLog(String message) { hooks.onLog(chunk, message); }
            @Override public void checkCancelled() { hooks.checkCancelled(); }
        };
    }

    /** Parti dello stesso processo (scenario lungo): stesso evento scatenante, passi in sequenza. */
    private static FunctionalProcess mergeParts(List<FunctionalProcess> parts) {
        FunctionalProcess merged = new FunctionalProcess();
        merged.triggeringEvent = parts.get(0).triggeringEvent;
        for (FunctionalProcess fp : parts) merged.subProcesses.addAll(fp.subProcesses);
        int n = 1;
        for (SubProcess sp : merged.subProcesses) sp.step = n++;
        return merged;
    }

    // ======================================================================
    // Origine dei passi (frammento incluso / genitore astratto)
    // ======================================================================

    /**
     * Segna su ogni sotto-processo il frammento o il genitore da cui proviene la frase. Prima per etichetta (le righe generate hanno
     * etichette univoche come "7.i1" che lo Split di solito conserva); se lo Split ha rinumerato le righe e nessuna etichetta generata
     * sopravvive, si ricade sul testo (solo frasi abbastanza lunghe da non confondersi con altre).
     */
    static void attachOrigins(CosmicMicroLoop.Result r, ScenarioExpander.Expanded expanded) {
        if (expanded.origin.isEmpty()) return;
        List<SubProcess> subs = r.functionalProcess.subProcesses;
        boolean labelsSurvive = false;
        for (String l : r.labels) if (l != null && expanded.origin.containsKey(l)) labelsSurvive = true;
        if (labelsSurvive) {
            for (int i = 0; i < subs.size() && i < r.labels.size(); i++) {
                String l = r.labels.get(i);
                if (l != null && expanded.origin.containsKey(l)) subs.get(i).inlinedFrom = expanded.origin.get(l);
            }
            return;
        }
        Map<String, String> textOrigin = new LinkedHashMap<>();
        for (StepRow row : expanded.rows) {
            String origin = expanded.origin.get(row.label);
            if (origin != null) textOrigin.put(normalizeText(row.text), origin);
        }
        for (SubProcess sp : subs) {
            String d = normalizeText(sp.description);
            if (d.length() < 20) continue;
            for (Map.Entry<String, String> e : textOrigin.entrySet()) {
                if (e.getKey().contains(d) || d.contains(e.getKey())) {
                    sp.inlinedFrom = e.getValue();
                    break;
                }
            }
        }
    }

    private static String normalizeText(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static String trimNewlines(String s) {
        int a = 0, b = s.length();
        while (a < b && (s.charAt(a) == '\n' || s.charAt(a) == '\r')) a++;
        while (b > a && (s.charAt(b - 1) == '\n' || s.charAt(b - 1) == '\r')) b--;
        return s.substring(a, b);
    }

    /** Tutti gli use case, nell'ordine del documento (per il chiamante che li commette in quell'ordine). */
    public List<UseCaseChunk> chunks() {
        return new ArrayList<>(chunks);
    }
}
