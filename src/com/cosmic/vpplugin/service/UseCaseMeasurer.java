package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Il MOTORE DI MISURA del plugin: dato l'insieme degli use case del documento decide, per ciascuno, COME va misurato.
 *
 * <h3>v8.0 - Riallineamento alla misura esperta (G-1, G-2, G-4)</h3>
 * <ol>
 *   <li><b>Uno use case e' UN processo funzionale</b> (G-1). Niente piu' segmentazione in piu' FP: nel ground truth nessuno use case e' diviso
 *       (FP3, FP57, FP58, FP60 sono un FP ciascuno) e [CosMet] par. 4.3 analizza ogni use case "as a single unit". Il triggering event e' il
 *       primo passo del flusso principale che non sia un richiamo ({@link FpSegmenter#triggerRow}).</li>
 *   <li><b>Riuso senza ricalcolo degli inclusi</b> (G-2). Ogni use case incluso si misura UNA volta (una sola misura LLM, in cache: il suo
 *       <i>corpo</i>); i suoi movimenti si INSERISCONO nel processo di ogni chiamante al punto di include ({@link IncludedMovements}).</li>
 *   <li><b>Chi ha un FP proprio</b> (v8.3). Uno use case non incluso da nessuno e' un FP (punto d'ingresso o estensione con il proprio evento).
 *       Uno use case incluso e' un frammento ({@link Role#FRAGMENT}: nessun FP, nessuno stereotipo; i suoi movimenti contano nei chiamanti)
 *       se e solo se lo include uno use case della sua stessa area funzionale; incluso solo da altre aree resta un FP. Lo stesso se l'Entry
 *       Condition dice che si esegue DENTRO chi lo include ("is executing the main scenario of UC-X"). Regola ricavata dal ground truth (8/8
 *       include di Albergate, vedi {@link #isPackageEntryPoint}); usa solo relazioni, aree e testo della tabella, mai i nomi. Le associazioni
 *       del diagramma SEGUONO questa decisione (regola R15 del paper UML del gruppo letta al contrario), non la precedono.</li>
 *   <li><b>Titolo che e' area e use case</b> (v8.3, sostituisce G-4). "F-PRE-00: Book a room" ha tabella e scenario propri: e' uno use case
 *       (FP23 del ground truth, id "UC-PRE-00" perche' la tabella ripete l'id UC-PRE-01) con gli inclusi espansi. Il chunker non produce piu'
 *       "scenari di sezione"; il codice che li ospitava su un altro use case resta solo per i modelli salvati dalle versioni precedenti.</li>
 *   <li><b>Generalizzazione</b>. Lo use case astratto non e' misurabile; i suoi passi sono ereditati dai figli concreti.</li>
 * </ol>
 *
 * <p>L'ordine e' garantito dalla visita in profondita' di {@link #measure(String)}: prima i corpi degli use case inclusi e i padri astratti,
 * poi lo use case stesso. Ogni corpo e' memorizzato: uno use case non viene mai misurato due volte. Classe pura Java.</p>
 */
public final class UseCaseMeasurer {

    /** Come e' stato trattato uno use case. */
    public enum Role {
        /** Misurato: e' un processo funzionale proprio. */
        CONCRETE,
        /** v8.0 - Raggiungibile solo dentro il flusso di un altro use case: nessun FP proprio, il suo corpo misurato e' inserito nei chiamanti. */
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
        /** Il processo funzionale dello use case (al piu' uno; vuota per frammenti e astratti). */
        public final List<FunctionalProcess> functionalProcesses = new ArrayList<>();
        /**
         * v8.0 - Il CORPO misurato: i passi propri dello use case (con i corpi dei suoi inclusi gia' inseriti), prima delle correzioni a livello
         * di processo. E' cio' che si inserisce nei chiamanti. null per gli astratti e se la misura e' fallita.
         */
        public FunctionalProcess body;
        /** v8.0 - Scenario di sezione ospitato (es. "F-PRE-00"), null se lo use case mostra il proprio processo. */
        public String hostedSectionId;
        /** Scenario effettivamente misurato (righe proprie, passi ereditati, richiami riscritti come righe di include). */
        public ScenarioExpander.Expanded expanded;
        /** Note per l'utente (inclusi riusati, Entry assorbite, motivo della classificazione...). */
        public final List<String> notes = new ArrayList<>();
        public String error;
        /** true se NESSUNA frase e' stata misurata (formato di risposta mai rispettato). */
        public boolean unusable;
        public int sentences;
        public int failedSentences;
        /** v10.0 (SPECIFICA C8) - Lo use case e' fuori dall'ambito di misura scelto dall'utente: nessuna misura propria. */
        public boolean outOfScope;
        /** Esito "seminato" dalla Rimisura da VP (ruolo noto, nessun corpo): il corpo si misura solo se un chiamante ne ha bisogno. */
        boolean seeded;

        Outcome(UseCaseChunk chunk) {
            this.chunk = chunk;
        }

        public boolean failed() {
            return error != null || unusable;
        }
    }

    private final List<UseCaseChunk> chunks;
    private final List<UseCaseChunk.SectionScenario> sections;
    private final CosmicMicroLoop.LlmCall llm;
    private final Splitter splitter;
    private final Hooks hooks;
    private final int maxChunkChars;

    private final Map<String, UseCaseChunk> byId = new LinkedHashMap<>();
    private final Map<String, UseCaseChunk> byNormalizedId = new HashMap<>();
    /** id dello use case incluso -> id degli use case che lo includono. */
    private final Map<String, List<String>> includersOf = new HashMap<>();
    /** id dello use case incluso -> scenari di sezione che lo includono. */
    private final Map<String, List<UseCaseChunk.SectionScenario>> sectionCallersOf = new HashMap<>();
    /** id del figlio -> id dei padri (use case che dichiarano "Generalization of" verso di lui). */
    private final Map<String, List<String>> parentsOf = new HashMap<>();
    /** id dello use case BASE -> {id dell'estensione, punto di estensione}. */
    private final Map<String, List<String[]>> extendersOf = new HashMap<>();
    /** id dello use case ospite -> scenario di sezione che vi si misura. */
    private final Map<String, UseCaseChunk.SectionScenario> hostedSection = new HashMap<>();
    private final Map<String, Outcome> outcomes = new HashMap<>();
    /** Corpi gia' misurati (anche prima che l'esito dello use case sia completo: serve allo scenario di sezione che include il proprio ospite). */
    private final Map<String, FunctionalProcess> bodies = new HashMap<>();
    private final Set<String> visiting = new HashSet<>();
    /** v8.0 (P-7.5.7) - Oggetti di interesse nominati dal documento (archivi), dagli stessi use case e scenari che si misurano. */
    private final com.cosmic.vpplugin.document.ObjectCatalog objectCatalog;

    public UseCaseMeasurer(List<UseCaseChunk> chunks, CosmicMicroLoop.LlmCall llm, Splitter splitter, Hooks hooks, int maxChunkChars) {
        this(chunks, Collections.<UseCaseChunk.SectionScenario>emptyList(), llm, splitter, hooks, maxChunkChars);
    }

    public UseCaseMeasurer(List<UseCaseChunk> chunks, List<UseCaseChunk.SectionScenario> sectionScenarios, CosmicMicroLoop.LlmCall llm,
                           Splitter splitter, Hooks hooks, int maxChunkChars) {
        this.chunks = new ArrayList<>(chunks);
        this.sections = sectionScenarios == null ? new ArrayList<UseCaseChunk.SectionScenario>() : new ArrayList<>(sectionScenarios);
        this.llm = llm;
        this.splitter = splitter;
        this.hooks = hooks;
        this.maxChunkChars = maxChunkChars;
        this.objectCatalog = com.cosmic.vpplugin.document.ObjectCatalog.fromChunks(chunks, this.sections);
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
        for (UseCaseChunk.SectionScenario s : sections) {
            for (String ref : s.chunk.includedIds) {
                UseCaseChunk target = resolve(ref);
                if (target == null) continue;
                List<UseCaseChunk.SectionScenario> l = sectionCallersOf.computeIfAbsent(target.id, k -> new ArrayList<>());
                if (!l.contains(s)) l.add(s);
            }
            UseCaseChunk host = hostOf(s);
            if (host != null && !hostedSection.containsKey(host.id)) hostedSection.put(host.id, s);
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

    /** v8.0 (P-7.5.7) - Il catalogo degli oggetti di interesse usato nella misura. */
    public com.cosmic.vpplugin.document.ObjectCatalog objectCatalog() {
        return objectCatalog;
    }

    /** v8.0 - Lo scenario di sezione misurato sullo use case {@code id}, o null. */
    public UseCaseChunk.SectionScenario hostedSectionOf(String id) {
        return hostedSection.get(id);
    }

    // ======================================================================
    // Criteri strutturali (relazioni del modello e testo della tabella, mai i nomi)
    // ======================================================================

    /** Stesso package: stessa area funzionale del documento. */
    private static boolean samePackage(UseCaseChunk a, UseCaseChunk b) {
        String x = a.functionalArea == null ? "" : a.functionalArea;
        String y = b.functionalArea == null ? "" : b.functionalArea;
        return x.equalsIgnoreCase(y);
    }

    /**
     * v8.3 - true se nessuno use case della STESSA area funzionale include lo use case (righe "Include UC-..." ed "executes the main scenario
     * of UC-..."). Un incluso richiamato solo da altre aree resta un processo funzionale proprio.
     * <p>Validato su tutti gli 8 use case inclusi di Albergate contro il ground truth: frammenti = Create a new customer (da Insert a new
     * customer), Search for available rooms e Reserve rooms (da Book a room), Select customer (da Reserve rooms), Add room guest (da Check-in);
     * FP propri = Search for services (FP5, incluso da Insert new room service), Search for customers (FP9, da Add room guest), View customer
     * details (FP10, da Reserve rooms). Fino alla v8.2 la regola escludeva anche gli use case che ESTENDONO uno use case della stessa area:
     * con l'include di View customer details (che estende Search for customers) avrebbe fatto sparire FP10. Gli extend non decidono chi e'
     * un FP: ogni estensione ha il proprio evento scatenante.</p>
     */
    boolean isPackageEntryPoint(UseCaseChunk c) {
        for (String inc : includersOf(c.id)) {
            UseCaseChunk caller = byId.get(inc);
            if (caller != null && samePackage(caller, c)) return false;
        }
        for (UseCaseChunk.SectionScenario s : sectionCallersOf.getOrDefault(c.id, Collections.<UseCaseChunk.SectionScenario>emptyList())) {
            if (samePackage(s.chunk, c)) return false;
        }
        return true;
    }

    /**
     * v8.3 - true se lo use case e' un processo funzionale proprio. Non incluso da nessuno: si' (punto d'ingresso o estensione con il proprio
     * evento scatenante). Incluso: solo se nessuno use case della sua area lo include ({@link #isPackageEntryPoint}) e l'Entry Condition non
     * dice che si esegue dentro chi lo include.
     */
    public boolean hasOwnFunctionalProcess(String id) {
        UseCaseChunk c = byId.get(id);
        if (c == null) return false;
        if (hostedSection.containsKey(id)) return true;
        List<String> includers = includersOf(id);
        boolean called = !includers.isEmpty() || sectionCallersOf.containsKey(id);
        if (!called) return true;
        if (!includers.isEmpty() && ScenarioExpander.isInlineCue(c.meta.entryCondition, includers)) return false;
        return isPackageEntryPoint(c);
    }

    /**
     * Use case che ospita lo scenario della sezione: quello del package con lo stesso id della tabella della sezione; altrimenti il primo use
     * case richiamato dallo scenario che e' punto d'ingresso del package (contando gli altri richiami ma non quelli dello scenario stesso).
     */
    private UseCaseChunk hostOf(UseCaseChunk.SectionScenario s) {
        if (s.declaredId != null) {
            for (UseCaseChunk c : chunks) {
                if (samePackage(c, s.chunk) && ScenarioExpander.normalizeId(c.id).equals(ScenarioExpander.normalizeId(s.declaredId))) return c;
            }
        }
        for (String ref : s.chunk.includedIds) {
            UseCaseChunk c = resolve(ref);
            if (c == null || !samePackage(c, s.chunk)) continue;
            boolean root = true;
            for (String inc : includersOf(c.id)) {
                UseCaseChunk caller = byId.get(inc);
                if (caller != null && samePackage(caller, c)) root = false;
            }
            for (UseCaseChunk.ExtendRef er : c.extendsRefs) {
                UseCaseChunk base = resolve(er.targetId);
                if (base != null && samePackage(base, c)) root = false;
            }
            if (root) return c;
        }
        return null;
    }

    /**
     * Registra l'esito di uno use case GIA' noto (non lo si misura): serve alla "Rimisura da VP", dove gli use case non modificati conservano
     * la loro misura ma il loro ruolo e i loro passi servono ancora ai chiamanti. Il corpo si rimisura solo se un chiamante ne ha bisogno.
     */
    public void seed(String id, Role role) {
        UseCaseChunk chunk = byId.get(id);
        if (chunk == null || outcomes.containsKey(id)) return;
        Outcome o = new Outcome(chunk);
        o.role = role;
        o.seeded = true;
        o.expanded = ScenarioExpander.of(chunk.stepRows());
        outcomes.put(id, o);
    }

    /**
     * v8.2 (P-8.1.5) - Il ruolo di uno use case SENZA misurarlo: astratto se il documento lo dichiara, altrimenti concreto se ha un processo
     * funzionale proprio (R15, {@link #hasOwnFunctionalProcess}), frammento se no. Usa solo relazioni e testo del documento, come la
     * classificazione strutturale di {@link #measure(String)}: serve a pianificare i diagrammi prima della prima chiamata all'LLM.
     *
     * @return il ruolo, o null se lo use case non esiste
     */
    public Role structuralRole(String id) {
        UseCaseChunk chunk = byId.get(id);
        if (chunk == null) return null;
        if (chunk.meta.abstractUc) return Role.ABSTRACT;
        return hasOwnFunctionalProcess(id) ? Role.CONCRETE : Role.FRAGMENT;
    }

    /** Dimentica l'esito (anche seminato) di {@code id}: la prossima {@link #measure(String)} lo rimisura. */
    public void forget(String id) {
        outcomes.remove(id);
        bodies.remove(id);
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
            // 1) scenario proprio, con i padri astratti ereditati
            ScenarioExpander.Expanded exp = ScenarioExpander.of(chunk.stepRows());
            for (String parentId : parentsOf(id)) {
                if (visiting.contains(parentId)) {
                    hooks.onLog(chunk, "generalizzazione ciclica con [" + parentId + "]: ignorata.");
                    continue;
                }
                Outcome po = measure(parentId);
                if (po != null && po.expanded != null) exp = ScenarioExpander.inheritFrom(po.expanded, parentId, exp);
            }
            for (String p : exp.inheritedFromIds) {
                UseCaseChunk pc = byId.get(p);
                o.notes.add("Generalizzazione: i passi del genitore astratto [" + p + "]" + (pc == null ? "" : " " + pc.name)
                        + " sono ereditati da questo use case concreto.");
            }
            // 2) i punti di include scritti dentro una frase diventano righe di include (vi si inseriranno i movimenti dell'incluso)
            o.notes.addAll(ScenarioExpander.rewriteExecuteReferences(exp));
            o.notes.addAll(ScenarioExpander.rewriteIncludedReferences(exp, includedNormalizedIds(chunk)));
            // v10.1.2 (P-10.1.12): le righe che avviano un'estensione di questo use case (ne scrivono l'id o il nome esatto) sono richiami
            o.notes.addAll(ScenarioExpander.rewriteExtensionCalls(exp, extensionsOf(id)));
            o.expanded = exp;

            // 3) classificazione strutturale
            if (chunk.meta.abstractUc) {
                o.role = Role.ABSTRACT;
                o.notes.add("Use case ASTRATTO: non e' misurabile (nessun CFP); i figli concreti ereditano passi e attori e sono misurati al suo posto.");
                hooks.onLog(chunk, "use case astratto: escluso dalla misura.");
                outcomes.put(id, o);
                return o;
            }
            o.role = hasOwnFunctionalProcess(id) ? Role.CONCRETE : Role.FRAGMENT;
            if (o.role == Role.FRAGMENT) {
                List<String> callers = includersOf(id);
                for (UseCaseChunk.SectionScenario s : sectionCallersOf.getOrDefault(id, Collections.<UseCaseChunk.SectionScenario>emptyList())) {
                    callers.add(s.chunk.id + " (" + s.chunk.name + ")");
                }
                o.notes.add("Raggiungibile solo dentro il flusso di " + callers + " (non e' associato a un attore come punto d'ingresso del suo package): "
                        + "nessun processo funzionale proprio. Misurato una sola volta; i suoi data movement sono inseriti e contati nei chiamanti.");
                hooks.onLog(chunk, "nessun FP proprio: misurato una volta e inserito in " + callers + ".");
            }
            for (String[] ext : extendersOf.getOrDefault(id, new ArrayList<String[]>())) {
                UseCaseChunk ec = byId.get(ext[0]);
                o.notes.add("Estensione <<extend>>: [" + ext[0] + "]" + (ec == null ? "" : " " + ec.name)
                        + (ext[1].isEmpty() ? "" : " (punto di estensione: " + ext[1] + ")")
                        + " e' un processo funzionale distinto, con il proprio evento scatenante: i suoi CFP non sono contati qui.");
            }

            // 4) corpo: prima i corpi degli inclusi (in profondita'), poi la misura LLM dei passi propri, poi l'inserimento dei corpi inclusi
            for (String ref : chunk.includedIds) {
                UseCaseChunk inc = resolve(ref);
                if (inc == null || inc.id.equals(id)) continue;
                if (visiting.contains(inc.id)) {
                    hooks.onLog(chunk, "include ciclico con [" + inc.id + "]: il legame non viene espanso.");
                    continue;
                }
                bodyOf(inc.id);
            }
            try {
                FunctionalProcess body = measureRows(o, chunk, exp);
                recordInserted(exp, insertIncluded(chunk, body, o.notes));
                o.body = body;
                bodies.put(id, body);
            } catch (IOException e) {
                o.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                hooks.onLog(chunk, "ERRORE: " + o.error);
            }

            // 5) il processo funzionale (solo se e' un FP proprio)
            if (o.role == Role.CONCRETE && !o.failed() && o.body != null) {
                UseCaseChunk.SectionScenario sec = hostedSection.get(id);
                FunctionalProcess fp;
                if (sec != null) {
                    fp = measureSection(o, sec);
                    o.hostedSectionId = sec.chunk.id;
                } else {
                    fp = IncludedMovements.copy(o.body);
                }
                if (fp != null) {
                    finishProcess(o, fp);
                    o.functionalProcesses.add(fp);
                }
            }
            outcomes.put(id, o);
            return o;
        } finally {
            visiting.remove(id);
        }
    }

    /** v10.1.2 (P-10.1.12): {id, nome} degli use case che estendono {@code id} (relazioni extend della struttura). */
    private List<String[]> extensionsOf(String id) {
        List<String[]> out = new ArrayList<>();
        for (String[] ext : extendersOf.getOrDefault(id, Collections.<String[]>emptyList())) {
            UseCaseChunk ec = byId.get(ext[0]);
            if (ec != null) out.add(new String[]{ec.id.replaceFirst("~\\d+$", ""), ec.name});
        }
        return out;
    }

    /** Il corpo misurato dello use case {@code id} (misurandolo se serve), o null. */
    private FunctionalProcess bodyOf(String id) throws InterruptedException {
        FunctionalProcess b = bodies.get(id);
        if (b != null) return b;
        Outcome o = outcomes.get(id);
        if (o != null && o.seeded && o.role != Role.ABSTRACT) {
            outcomes.remove(id);                     // seminato dalla Rimisura: il corpo serve a un chiamante, si misura ora
            o = null;
        }
        if (o == null && !visiting.contains(id)) o = measure(id);
        return o == null ? null : o.body;
    }

    /** Id (normalizzati) degli use case che {@code chunk} include. */
    private Set<String> includedNormalizedIds(UseCaseChunk chunk) {
        Set<String> out = new LinkedHashSet<>();
        for (String ref : chunk.includedIds) {
            out.add(ScenarioExpander.normalizeId(ref));
            UseCaseChunk c = resolve(ref);
            if (c != null) out.add(ScenarioExpander.normalizeId(c.id));
        }
        return out;
    }

    /** Inserisce nel corpo i corpi (gia' misurati) degli use case richiamati dalle sue righe di include. */
    private IncludedMovements.Report insertIncluded(final UseCaseChunk chunk, FunctionalProcess body, List<String> notes) throws InterruptedException {
        final Map<String, FunctionalProcess> resolved = new HashMap<>();
        final Map<String, String> idByTarget = new HashMap<>();
        for (SubProcess sp : body.subProcesses) {
            String target = UseCaseChunk.includeTargetOf(sp.description);
            if (target == null || resolved.containsKey(target)) continue;
            UseCaseChunk inc = includeTarget(chunk, target, notes);
            FunctionalProcess b = null;
            if (inc != null && !inc.id.equals(chunk.id) && !visiting.contains(inc.id)) b = bodyOf(inc.id);
            else if (inc != null) b = bodies.get(inc.id);     // ospite di uno scenario di sezione: il suo corpo e' gia' pronto
            resolved.put(target, b);
            if (inc != null) idByTarget.put(target, inc.id);
        }
        return IncludedMovements.insert(body, resolved::get, ref -> idByTarget.getOrDefault(ref, ref), notes);
    }

    /**
     * v10.0 (fase 2, passo 0.4; P-9.4.13) - Lo use case richiamato da una riga "Include X" si risolve attraverso le relazioni include della
     * struttura (quelle dello use case e dei suoi padri astratti), non solo con l'id scritto nella riga: con un id doppio (Albergate: UC-PRE-01 per
     * Book a room e Search for available rooms) il testo e' ambiguo, la relazione no. Una riga di include senza la relazione corrispondente
     * (per esempio un include condizionale convertito in extend, SPECIFICA S2) non si espande, e si annota.
     */
    private UseCaseChunk includeTarget(UseCaseChunk chunk, String written, List<String> notes) {
        String key = ScenarioExpander.normalizeId(written);
        List<UseCaseChunk> candidates = new ArrayList<>();
        List<String> refs = new ArrayList<>(chunk.includedIds);
        for (String p : parentsOf(chunk.id)) {
            UseCaseChunk parent = byId.get(p);
            if (parent != null) refs.addAll(parent.includedIds);
        }
        for (String ref : refs) {
            UseCaseChunk c = resolve(ref);
            if (c != null && baseIdKey(c.id).equals(key) && !candidates.contains(c)) candidates.add(c);
        }
        if (candidates.size() == 1) return candidates.get(0);
        if (candidates.size() > 1) {
            if (notes != null) notes.add("Riga di include di [" + written + "]: piu' use case inclusi con quell'id " + idsOf(candidates)
                    + "; si usa il primo.");
            return candidates.get(0);
        }
        UseCaseChunk byText = resolve(written);
        if (byText != null && notes != null) {
            notes.add("Riga di include di [" + written + "] senza la relazione <<include>> nella struttura del documento (convertita in extend o "
                    + "non dichiarata): non espansa (SPECIFICA S2, fase 2).");
        }
        return null;
    }

    /** Chiave dell'id senza il suffisso degli id doppi ("UC-PRE-01~2" -> "UC-PRE-01"). */
    private static String baseIdKey(String id) {
        return ScenarioExpander.normalizeId(id == null ? "" : id.replaceFirst("~\\d+$", ""));
    }

    private static String idsOf(List<UseCaseChunk> cs) {
        List<String> ids = new ArrayList<>();
        for (UseCaseChunk c : cs) ids.add(c.id);
        return ids.toString();
    }

    /** Registra nello scenario (e quindi nel modello, {@code UseCase.inlinedFragmentIds}) gli use case i cui movimenti sono stati inseriti. */
    private static void recordInserted(ScenarioExpander.Expanded exp, IncludedMovements.Report rep) {
        if (exp == null || rep == null) return;
        for (String id : rep.insertedIds) if (!exp.inlinedFragmentIds.contains(id)) exp.inlinedFragmentIds.add(id);
    }

    /** v8.0 (G-4) - Lo scenario della sezione come processo funzionale: passi propri misurati, corpi degli inclusi inseriti. */
    private FunctionalProcess measureSection(Outcome host, UseCaseChunk.SectionScenario sec) throws InterruptedException {
        UseCaseChunk sc = sec.chunk;
        ScenarioExpander.Expanded exp = ScenarioExpander.of(sc.stepRows());
        host.notes.addAll(ScenarioExpander.rewriteExecuteReferences(exp));
        host.notes.addAll(ScenarioExpander.rewriteIncludedReferences(exp, includedNormalizedIds(sc)));
        for (String ref : sc.includedIds) {
            UseCaseChunk inc = resolve(ref);
            if (inc != null && !visiting.contains(inc.id)) bodyOf(inc.id);
        }
        Outcome tmp = new Outcome(sc);
        tmp.expanded = exp;
        FunctionalProcess fp;
        try {
            fp = measureRows(tmp, sc, exp);
        } catch (IOException e) {
            host.notes.add("Scenario della sezione [" + sc.id + "] " + sc.name + " non misurato (" + e.getMessage() + "): resta il processo dei passi propri.");
            hooks.onLog(host.chunk, "scenario della sezione " + sc.id + " non misurato: " + e.getMessage());
            return IncludedMovements.copy(host.body);
        }
        host.sentences += tmp.sentences;
        host.failedSentences += tmp.failedSentences;
        host.notes.addAll(tmp.notes);
        recordInserted(host.expanded, insertIncluded(sc, fp, host.notes));
        fp.fpName = sc.name;
        host.notes.add("Processo funzionale \"" + sc.name + "\": e' lo scenario della sezione [" + sc.id + "]" + (sec.declaredId == null ? ""
                : " (la sua tabella porta l'id " + sec.declaredId + ")") + ", misurato come un'unica unita' con gli use case inclusi espansi ([CosMet] "
                + "par. 4.3). E' mostrato qui perche' questo e' lo use case del package associato all'attore da cui il flusso parte (R15). Agli altri "
                + "chiamanti di questo use case si inseriscono solo i movimenti dei suoi passi propri.");
        hooks.onLog(host.chunk, "ospita lo scenario della sezione " + sc.id + " (" + sc.name + "): un FP con gli inclusi espansi.");
        return fp;
    }

    /** Correzioni a livello di PROCESSO (dopo l'inserimento degli inclusi): triggering event, Entry mancante, Exit senza sorgente. */
    private void finishProcess(Outcome o, FunctionalProcess fp) {
        List<String> notes = new ArrayList<>();
        Set<String> own = new HashSet<>();              // i passi inseriti o ereditati sono passi di QUESTO processo (unita' unica)
        for (SubProcess sp : fp.subProcesses) if (sp.inlinedFrom != null) own.add(sp.inlinedFrom);
        fp.triggeringEvent = triggeringEventOf(fp);
        CosmicMicroLoop.repairMissingEntry(fp, own, notes);
        CosmicMicroLoop.dropUnsourcedExits(fp, notes);
        CosmicMicroLoop.dropExitsToClock(fp, o.chunk.meta.entryCondition, o.chunk.primaryActors, notes);
        for (String n : notes) {
            o.notes.add(n);
            hooks.onLog(o.chunk, n);
        }
    }

    /** Triggering event: il primo sotto-processo che non sia un richiamo di use case ne' una Read implicita (senza punto finale). */
    static String triggeringEventOf(FunctionalProcess fp) {
        for (SubProcess sp : fp.subProcesses) {
            String t = sp.description == null ? "" : sp.description.trim();
            if (t.isEmpty() || UseCaseChunk.callTargetOf(t) != null || t.startsWith(CosmicMicroLoop.IMPLICIT_READ_PREFIX)) continue;
            while (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
            return t;
        }
        return fp.triggeringEvent;
    }

    /** Righe dello scenario nel formato di {@link StepAnalyzer}. */
    static List<StepAnalyzer.Row> toRows(List<StepRow> rows) {
        List<StepAnalyzer.Row> out = new ArrayList<>(rows.size());
        for (final StepRow r : rows) {
            out.add(new StepAnalyzer.Row() {
                @Override public String actor() { return r.actor; }
                @Override public String text() { return r.text; }
                @Override public boolean main() { return r.main; }
                @Override public boolean include() { return UseCaseChunk.callTargetOf(r.text) != null; }
                @Override public String label() { return r.label; }
            });
        }
        return out;
    }

    // ======================================================================
    // Misura LLM dei passi di uno scenario: UN processo (Split -> micro-loop)
    // ======================================================================

    private FunctionalProcess measureRows(Outcome o, UseCaseChunk chunk, ScenarioExpander.Expanded exp) throws IOException, InterruptedException {
        List<StepRow> rows = exp.rows;
        List<String> lines = rows.isEmpty() ? new ArrayList<>(chunk.scenarioLines) : FpSegmenter.wholeUseCase(rows).toScenarioLines();
        if (rows.isEmpty() && !hasStepText(lines)) {
            // v10.1.2 (P-10.1.11): senza righe dello scenario lo Split riceveva un testo vuoto e rispondeva con un rifiuto, che il Micro-Loop
            // misurava come un'Exit (K01726, US1.003, fase 4: un FP da 1 CFP). Nessuna chiamata: la misura fallisce con il motivo, visibile
            throw new IOException("lo use case non ha righe dello scenario nel testo letto: non misurato (nessuna chiamata allo Split). "
                    + "Da controllare sul documento e sulle segnalazioni della lettura della struttura.");
        }
        hooks.checkCancelled();
        UseCaseChunk segChunk = chunk.withScenarioLines(lines);
        List<String> parts = segChunk.toParts(maxChunkChars);
        if (parts.size() > 1) hooks.onLog(chunk, "scenario lungo: diviso in " + parts.size() + " parti (stesso processo).");

        List<FunctionalProcess> partFps = new ArrayList<>();
        for (int p = 0; p < parts.size(); p++) {
            hooks.checkCancelled();
            String suffix = parts.size() > 1 ? " (parte " + (p + 1) + "/" + parts.size() + ")" : "";
            hooks.onStage(chunk, "Step 1/2: split" + suffix);
            String part = trimNewlines(parts.get(p));
            String[] split = splitter.split(part);
            if (split[0] == split[1]) hooks.onLog(chunk, "output dello Split vuoto: uso lo scenario originale per la misura.");
            hooks.onStage(chunk, "Step 2/2: misura" + suffix);
            CosmicMicroLoop loop = new CosmicMicroLoop(llm, observerFor(chunk, "Step 2/2: misura" + suffix)).withKnownActors(chunk.primaryActors)
                    .withObjectCatalog(objectCatalog);
            CosmicMicroLoop.Result r = loop.measure(chunk.name, split[0], split[1]);
            o.sentences += r.sentences;
            o.failedSentences += r.failed.size();
            o.notes.addAll(r.notes);
            attachOrigins(r, exp);
            partFps.add(r.functionalProcess);
        }
        FunctionalProcess fp = partFps.size() == 1 ? partFps.get(0) : mergeParts(partFps);
        o.unusable = o.sentences > 0 && o.failedSentences == o.sentences;
        if (o.failedSentences > 0) {
            hooks.onLog(chunk, o.failedSentences + "/" + o.sentences + " frasi non misurate (evidenziate nella tab Struttura: correggile a mano).");
        }
        return fp;
    }

    /** true se fra le righe c'e' almeno un passo (testo che non e' un'intestazione di sezione). */
    private static boolean hasStepText(List<String> lines) {
        for (String l : lines) {
            if (l == null || l.trim().isEmpty()) continue;
            if (UseCaseChunk.STEP_ROW.matcher(l).matches() || !UseCaseChunk.SECTION_HEADER.matcher(l.trim()).matches()) return true;
        }
        return false;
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
    // Origine dei passi (genitore astratto)
    // ======================================================================

    /**
     * Segna su ogni sotto-processo il genitore da cui proviene la frase. Prima per etichetta (lo Split di solito la conserva); se lo Split ha
     * rinumerato le righe e nessuna etichetta generata sopravvive, si ricade sul testo (solo frasi abbastanza lunghe da non confondersi).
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
