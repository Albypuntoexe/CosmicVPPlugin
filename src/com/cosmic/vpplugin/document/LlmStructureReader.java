package com.cosmic.vpplugin.document;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fase 1 del refactoring "struttura all'LLM" (2026-12-16; {@code PROMPT_REFACTORING_2026-12-16.md}, piano in {@code out/fase1/PIANO_FASE1.md}).
 *
 * <p>Legge la struttura di un documento di use case con l'LLM e la restituisce nello stesso contratto che aveva {@code UseCaseChunker}
 * ({@link DocumentStructure}), con l'architettura B della pre-analisi (P-9.4.10):</p>
 * <ol>
 *   <li><b>passo 1</b>, documento intero: elenco degli use case con id, nome, riga del titolo, titolo proprio e titoli che lo contengono;</li>
 *   <li><b>taglio</b> fatto dal codice sulle ancore (titolo proprio, riga del titolo, id seguito dal nome, nome), nessuna regola sul modello di
 *       tabella; il segmento finisce all'ancora seguente o al primo titolo di sezione;</li>
 *   <li><b>passo 2</b>, una chiamata per use case con il catalogo (al piu' {@link Options#parallel} insieme): attori, relazioni, Entry
 *       Condition, righe dello scenario, ognuna con la frase del documento come prova;</li>
 *   <li><b>verifica deterministica</b>: ogni citazione deve esistere nel testo ({@link TextAnchor}); nel modello entra la sottostringa del
 *       documento (SPECIFICA S1). Id doppi, riferimenti ambigui o sconosciuti, cicli di include, conflitti include/extend e testo dello
 *       scenario non coperto si SEGNALANO ({@link StructureResult.Finding}), senza scegliere al posto dell'ingegnere.</li>
 * </ol>
 * Le regole del modello applicate nell'assemblaggio sono quelle gia' in vigore: aree e sottosistemi dalla gerarchia dei titoli (U2), attori
 * primari e di supporto (C2/U4), extend dalla Entry Condition solo per le estensioni che non sono frammenti e mai fra use case legati da
 * include (U6), id doppi (S3). Il ruolo FP/frammento resta di {@code UseCaseMeasurer} (C3).
 */
public final class LlmStructureReader {

    /** Parametri del componente (default dalla pre-analisi). */
    public static final class Options {
        /** Chiamate del passo 2 insieme. Una alla volta la lettura delle righe si ripete identica, con 3 no (P-10.1.27); oltre 3 il server ha dato HTTP 400. */
        public int parallel = 1;
        /** Passo 1: con 32000 il ragionamento esauriva i token su Albergate (2 run su 3, batteria del 2026-12-16); 44000 + ~20000 di prompt
         *  stanno nel contesto di 65536 con cui il modello e' caricato. */
        public int pass1MaxTokens = 44000;
        public int pass1bMaxTokens = 8000;
        public int pass2MaxTokens = 16000;
        /** Nuovi tentativi per chiamata su errore HTTP, JSON non valido o risposta troncata. */
        public int retries = 1;
        /** Caratteri minimi (non spazi) di un tratto dello scenario non coperto da righe perche' sia segnalato. */
        public int uncoveredMinChars = 25;
        /** Fase 2, passo 0.3 (P-9.4.13): un passo 1 sul solo testo di ogni titolo al livello degli use case che l'elenco non copre. */
        public boolean recoverUnlisted = true;
        /** Fase 2, passo 0.1 (P-9.4.13): una chiamata di riparazione per gli use case con righe dello scenario non riportate. */
        public boolean repairFlows = true;
    }

    /** Avanzamento per la UI: descrizione del passo, chiamate fatte e totale (total 0 = durata non nota, per esempio il passo 1). */
    public interface Progress {
        void stage(String description, int done, int total);
    }

    /** Uno use case dell'elenco, mostrato all'utente prima dei passi 2 (ambito di misura, fase 2). */
    public static final class ListedUseCase {
        /** Posizione nell'ordine del documento: e' anche la posizione del chunk nel risultato. */
        public final int position;
        public final String writtenId;
        public final String name;
        /** Titoli che lo contengono, dal piu' esterno (gerarchia del documento, S5). */
        public final List<String> groups;

        ListedUseCase(int position, String writtenId, String name, List<String> groups) {
            this.position = position;
            this.writtenId = writtenId;
            this.name = name;
            this.groups = Collections.unmodifiableList(new ArrayList<>(groups));
        }
    }

    /** Chiamata dopo l'elenco (passo 1 e recuperi), prima dei passi 2: la UI vi chiede l'ambito di misura. Un'eccezione interrompe la lettura. */
    public interface ListingHook {
        void listed(List<ListedUseCase> useCases) throws Exception;
    }

    private Progress progress = (d, i, n) -> { };
    private ListingHook listingHook;

    public void setProgress(Progress p) {
        this.progress = p == null ? (d, i, n) -> { } : p;
    }

    public void setListingHook(ListingHook hook) {
        this.listingHook = hook;
    }

    private static final Pattern LABEL = Pattern.compile("^\\d+(?:\\.\\d+)*(?:\\.?[A-Za-z]\\d*)?$");
    private static final Set<String> NA = new HashSet<>(java.util.Arrays.asList("n/a", "na", "none", "-", "tbd", "nessuno", ""));

    private final StructureLlm llm;
    private final Options opt;
    private final Consumer<String> log;

    public LlmStructureReader(StructureLlm llm, Options options, Consumer<String> log) {
        this.llm = llm;
        this.opt = options == null ? new Options() : options;
        this.log = log == null ? s -> { } : log;
    }

    // ------------------------------------------------------------------ stato di una lettura

    /** Un titolo dell'elenco del passo 1, ancorato al testo. */
    private static final class Heading {
        String line;          // riga del documento (sottostringa), senza i '#'
        String code;          // codice ancorato, "" se assente
        String name;          // nome ancorato
        int start = -1;
    }

    /** Uno use case dell'elenco del passo 1, con l'ancora e (dopo il passo 2) cio' che il testo dice. */
    private static final class Uc {
        int order;                        // ordine dell'elenco dell'LLM
        String llmId, llmName, titleLine;
        String ownLine = "";
        List<String> groupLines = new ArrayList<>();
        // ancoraggio
        TextAnchor.Match anchor;
        String anchorVia;
        int segStart = -1, segEnd = -1;
        Heading own;
        List<Heading> groups = new ArrayList<>();
        String writtenId;                 // id come scritto (sottostringa del documento)
        boolean idUnwritten;              // l'id dell'LLM non e' nel testo dello use case
        String name;
        String uniqueId;
        // passo 2: relazioni (2a) e righe dello scenario (2b)
        Map<String, Object> p2;
        Map<String, Object> p2b;
        /** Passo 2c: extend dalla Entry Condition (null se la condizione non nomina use case del catalogo). */
        Map<String, Object> p2c;
        double p2Seconds;
        // assemblaggio
        String subsystem, areaRef, areaName;
        boolean ownIsArea;
        /** Il titolo proprio e' anche il titolo di gruppo di altri use case (apre un'area: "F-PRE-00: Book a room"). */
        boolean opensArea;
        List<String> primary = new ArrayList<>(), supporting = new ArrayList<>();
        List<String> scenarioLines = new ArrayList<>();
        String description, entryCondition;
        boolean abstractDeclared;
        List<String> declaredExtensionPoints = new ArrayList<>();
        Set<String> generalizationChildren = new LinkedHashSet<>();
        /** Righe ancorate: {inizio, fine, 1 se nel flusso principale}; accanto, l'intestazione del flusso della riga. */
        List<int[]> rowSpans = new ArrayList<>();
        List<String> rowHeaders = new ArrayList<>();
        /** Lettura delle righe (passo 2b, eventualmente riparata), verificata ma non ancora applicata. */
        FlowRead flowRead;

        String areaKey() {
            return (areaRef == null ? "" : areaRef) + "|" + (areaName == null ? "" : areaName) + "|" + (subsystem == null ? "" : subsystem);
        }
    }

    private final List<StructureResult.Finding> findings = new ArrayList<>();
    private final List<StructureResult.Relation> relations = new ArrayList<>();
    private int calls;

    private void flag(String code, String uc, String message) {
        synchronized (findings) {
            for (StructureResult.Finding f : findings) {
                if (f.code.equals(code) && f.useCase.equals(uc == null ? "" : uc) && f.message.equals(message)) return;    // stessa segnalazione
            }
            findings.add(new StructureResult.Finding(code, uc, message));
        }
    }

    // ------------------------------------------------------------------ API

    public StructureResult read(String text) throws Exception {
        findings.clear();
        relations.clear();
        calls = 0;
        long t0 = System.nanoTime();
        TextAnchor anchor = new TextAnchor(text);
        Set<Integer> hs = new HashSet<>();
        for (int[] e : outline(anchor)) hs.add(e[0]);
        headingStarts = hs;

        // --- passo 1 ---
        log.accept("Passo 1: elenco degli use case sul documento intero (" + text.length() + " caratteri)...");
        progress.stage(Msg.get("ui.stage.list"), 0, 0);
        StructureLlm.Reply r1 = callJson(StructurePrompts.P1, StructurePrompts.pass1User(text), StructurePrompts.S1, opt.pass1MaxTokens, "pass1");
        double pass1Seconds = r1.seconds;
        List<Uc> ucs = parsePass1(MiniJsonParser.parseObject(r1.content));
        log.accept("Passo 1: " + ucs.size() + " use case in " + Math.round(r1.seconds) + " s.");

        // --- ancore, use case non elencati (passo 0.3 della fase 2), taglio ---
        List<Uc> anchored = anchorAll(anchor, ucs);
        dropSections(anchor, anchored);
        dropDoubles(anchor, anchored);
        recoverUnlisted(anchor, anchored, ucs.size());
        recoverSkipped(anchor, anchored);
        splitHeadings(anchor, anchored);
        segment(anchor, anchored);
        String catalogue = catalogue(anchored);
        double waitSeconds = 0;
        if (listingHook != null) {
            // v10.1.1 (P-10.1.2): uno use case il cui titolo e' anche il titolo di gruppo di altri use case (apre un'area: "F-PRE-00: Book a
            // room") si mostra nello stesso gruppo di quegli use case, come nel modello; prima stava nel gruppo superiore e "Solo le sezioni
            // selezionate" lo lasciava fuori
            Set<Integer> groupStarts = new HashSet<>();
            for (Uc u : anchored) for (Heading g : u.groups) groupStarts.add(g.start);
            List<ListedUseCase> listed = new ArrayList<>();
            for (int i = 0; i < anchored.size(); i++) {
                Uc u = anchored.get(i);
                List<String> gs = new ArrayList<>();
                for (Heading g : u.groups) gs.add(g.line);
                if (u.own != null && groupStarts.contains(u.own.start) && !gs.contains(u.own.line)) gs.add(u.own.line);
                listed.add(new ListedUseCase(i, u.writtenId, u.name, gs));
            }
            // v10.1.1 (P-10.1.3): il tempo passato dall'utente sul dialogo dell'ambito non e' tempo di lettura
            long tw = System.nanoTime();
            listingHook.listed(listed);
            waitSeconds = (System.nanoTime() - tw) / 1e9;
        }

        // --- passo 2 ---
        log.accept("Passo 2: " + anchored.size() + " use case, " + opt.parallel + " chiamate insieme...");
        runPass2(anchor, anchored, catalogue);
        runPass2c(anchor, anchored, catalogue);
        runActorRepair(anchor, anchored);
        runRepair(anchor, anchored);
        runIncludeRepair(anchor, anchored, catalogue);
        runExtensionPointRepair(anchor, anchored, catalogue);

        // --- verifica e assemblaggio ---
        DocumentStructure chunking = assemble(anchor, anchored);
        List<StructureResult.UseCaseDetail> details = new ArrayList<>();
        for (Uc u : anchored) {
            StructureResult.UseCaseDetail d = new StructureResult.UseCaseDetail();
            d.uniqueId = u.uniqueId;
            d.writtenId = u.writtenId;
            d.name = u.name;
            d.anchorVia = u.anchorVia;
            d.anchorStart = u.anchor.start;
            d.segmentStart = u.segStart;
            d.segmentEnd = u.segEnd;
            d.pass2Ok = u.p2 != null && u.p2b != null;
            d.pass2Seconds = u.p2Seconds;
            d.primaryActors.addAll(u.primary);
            d.supportingActors.addAll(u.supporting);
            for (Heading g : u.groups) d.groups.add(g.line);
            d.ownHeading = u.own == null ? null : u.own.line;
            details.add(d);
        }
        double secs = (System.nanoTime() - t0) / 1e9 - waitSeconds;
        log.accept("Struttura letta: " + chunking.chunks.size() + " use case, " + findings.size() + " segnalazioni, " + Math.round(secs) + " s"
                + (listingHook != null ? " (piu' " + Math.round(waitSeconds) + " s sul dialogo dell'ambito di misura)" : "") + ".");
        return new StructureResult(chunking, findings, relations, details, secs, waitSeconds, pass1Seconds, r1.promptTokens, r1.reasoningTokens, calls);
    }

    // ------------------------------------------------------------------ chiamate

    private StructureLlm.Reply callJson(String system, String user, String schema, int maxTokens, String tag) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt <= opt.retries; attempt++) {
            String t = attempt == 0 ? tag : tag + "_retry" + attempt;
            try {
                synchronized (this) {
                    calls++;
                }
                StructureLlm.Reply r = llm.call(system, user, schema, maxTokens, t);
                if ("length".equals(r.finishReason)) throw new IllegalStateException("risposta troncata (finish_reason=length, " + r.completionTokens + " token)");
                MiniJsonParser.parseObject(r.content);           // JSON valido?
                return r;
            } catch (Exception e) {
                // v10.0: un'interruzione (annullamento dell'utente) non si ritenta
                if (e instanceof InterruptedException || Thread.currentThread().isInterrupted()) throw e;
                last = e;
                log.accept("Chiamata " + t + " non riuscita: " + e.getMessage());
            }
        }
        throw last;
    }

    // ------------------------------------------------------------------ passo 1

    @SuppressWarnings("unchecked")
    private List<Uc> parsePass1(Map<String, Object> root) {
        List<Uc> out = new ArrayList<>();
        int k = 0;
        for (Object o : list(root.get("use_cases"))) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) o;
            Uc u = new Uc();
            u.order = k++;
            u.llmId = str(m.get("id"));
            u.llmName = str(m.get("name"));
            u.titleLine = str(m.get("title_line"));
            u.ownLine = str(m.get("own_heading"));
            for (Object g : list(m.get("groups"))) if (g != null && !str(g).trim().isEmpty()) u.groupLines.add(str(g));
            out.add(u);
        }
        return out;
    }

    /** Ancore nell'ordine dell'elenco (riga intera prima della sottostringa), poi in ordine di documento. */
    private List<Uc> anchorAll(TextAnchor a, List<Uc> ucs) {
        int len = a.text().length();
        int cursor = 0;
        Set<Integer> used = new HashSet<>();
        for (Uc u : ucs) {
            String label = label(u);
            TextAnchor.Match m = locate(a, u, cursor, len, used);
            if (m == null) {
                m = locate(a, u, 0, len, used);
                if (m != null) {
                    flag("ORDINE", label, "l'elenco del passo 1 lo mette in un punto diverso dal documento (trovato prima dello use case precedente).");
                }
            }
            if (m == null) {
                flag("ANCORA_NON_TROVATA", label, "il titolo non si ritrova nel testo del documento: lo use case è rimasto fuori dal modello.");
                continue;
            }
            u.anchor = m;
            used.add(a.lineStart(m.start));
            cursor = m.start + 1;
        }
        List<Uc> anchored = new ArrayList<>();
        for (Uc u : ucs) if (u.anchor != null) anchored.add(u);
        anchored.sort((x, y) -> Integer.compare(x.anchor.start, y.anchor.start));
        List<int[]> outline = outline(a);
        // titoli di sezione: l'ultima occorrenza prima dell'ancora
        for (Uc u : anchored) {
            if (!u.ownLine.trim().isEmpty() && "titolo".equals(u.anchorVia)) {
                u.own = heading(a, u.ownLine, u.anchor.start, u.anchor.end + 1, false);
            } else if (ID_HEADING.equals(u.anchorVia)) {
                ownFromIdHeading(a, u);
            }
            for (String g : u.groupLines) {
                if (TextAnchor.normalize(stripMarks(g)).equals(TextAnchor.normalize(stripMarks(u.ownLine)))) continue;   // il proprio titolo non lo contiene
                Heading h = heading(a, g, 0, u.anchor.start, true);
                if (h != null) u.groups.add(h);
            }
        }
        // SPECIFICA S5 (U2): se il testo ha i livelli dei titoli (stili di titolo del DOCX, '#' dell'estrattore), la gerarchia viene da li';
        // i titoli indicati dall'LLM restano per i testi senza livelli. Ogni disaccordo si segnala.
        if (!outline.isEmpty()) {
            int differ = 0;
            String example = null;
            for (Uc u : anchored) {
                List<Heading> doc = ancestors(a, outline, u);
                if (!sameLines(doc, u.groups)) {
                    differ++;
                    if (example == null) example = label(u) + ": LLM " + lines(u.groups) + ", documento " + lines(doc);
                }
                u.groups = doc;
            }
            if (differ > 0) {
                flag("TITOLI_DAL_DOCUMENTO", "", "per " + differ + " use case i titoli di sezione indicati dall'LLM non sono quelli che li contengono nel "
                        + "documento; si usa la gerarchia dei titoli del documento (SPECIFICA S5). Esempio: " + example + ".");
            }
        }
        return anchored;
    }

    /**
     * Fase 2, passo 0.3 (P-9.4.13). Un titolo con il livello dei titoli propri degli use case, che nessuno use case dell'elenco usa come titolo
     * proprio o di sezione, puo' essere uno use case omesso dal passo 1 (Albergate: UC-PRE-08 in tutti i run della fase 1). Per ognuno si
     * ripete il passo 1 sul solo testo sotto quel titolo; se l'LLM vi trova uno use case e la sua ancora si ritrova in quel tratto, lo use case
     * entra nell'elenco (prima del catalogo) e passa ai passi 2. Nei testi senza livelli dei titoli (PDF, testo semplice) il controllo non c'e':
     * limite dichiarato. Il codice non decide da solo che un titolo e' uno use case.
     */
    private void recoverUnlisted(TextAnchor a, List<Uc> anchored, int nextOrder) {
        List<int[]> outline = outline(a);
        if (outline.isEmpty()) return;
        Set<Integer> ownLevels = new HashSet<>(), known = new HashSet<>(), used = new HashSet<>();
        for (Uc u : anchored) {
            used.add(a.lineStart(u.anchor.start));
            if (u.own != null) {
                known.add(u.own.start);
                for (int[] e : outline) if (e[0] == u.own.start) ownLevels.add(e[1]);
            }
            for (Heading g : u.groups) known.add(g.start);
            // il titolo su cui lo use case e' ancorato e' suo, comunque lo si sia ritrovato: riletto, lo use case entrerebbe due volte (P-10.1.57)
            for (int[] e : outline) if (a.lineStart(e[0]) == a.lineStart(u.anchor.start)) known.add(e[0]);
        }
        int order = nextOrder, k = 0;
        boolean added = false;
        // v10.1.2 (P-10.1.9): i titoli senza use case si segnalano a fine recupero. Un titolo d'area riletto da solo non descrive uno use case
        // proprio, ma i suoi use case possono essere recuperati subito dopo dai loro titoli (Albergate, run v10.1.1: 'F-PRE-04: Commissioned rooms
        // management', poi UC-PRE-04.1..04.6): allora e' il loro titolo di gruppo, non un titolo senza use case
        Map<Integer, String> unlisted = new LinkedHashMap<>();
        for (int i = 0; i < outline.size(); i++) {
            int[] e = outline.get(i);
            if (!ownLevels.contains(e[1]) || known.contains(e[0])) continue;
            String title = abbreviate(a.substring(e[0], a.lineEnd(e[0])), 80);
            int from = a.lineStart(e[0]), to = a.text().length();
            for (int j = i + 1; j < outline.size(); j++) {
                if (outline.get(j)[1] <= e[1]) {
                    to = a.lineStart(outline.get(j)[0]);
                    break;
                }
            }
            if (!opt.recoverUnlisted) {
                unlisted.put(e[0], "il titolo '" + title + "' sembra quello di uno use case, ma nessuno use case letto ha quel titolo.");
                continue;
            }
            progress.stage(Msg.get("ui.stage.title", title), 0, 0);
            List<Uc> found;
            try {
                StructureLlm.Reply r = callJson(StructurePrompts.P1, StructurePrompts.pass1User(a.substring(from, to)), StructurePrompts.S1,
                        opt.pass2MaxTokens, "pass1r_" + (++k));
                found = parsePass1(MiniJsonParser.parseObject(r.content));
            } catch (Exception ex) {
                unlisted.put(e[0], "il titolo '" + title + "' sembra quello di uno use case, ma il suo testo non è stato letto (" + ex.getMessage() + ").");
                continue;
            }
            boolean here = false;
            for (Uc u : found) {
                u.order = order++;
                TextAnchor.Match m = locate(a, u, from, to, used);
                // si accetta solo lo use case ancorato SUL titolo riletto (la sua riga): la domanda e' "questo titolo e' uno use case?". Nella
                // prima batteria della fase 2 il passo 1 su "Case study" (Rice cooker) proponeva come use case 22 frasi di un elenco puntato
                if (m == null || here || a.lineStart(m.start) != a.lineStart(e[0])) continue;
                u.anchor = m;
                used.add(a.lineStart(m.start));
                if (!u.ownLine.trim().isEmpty() && "titolo".equals(u.anchorVia)) u.own = heading(a, u.ownLine, m.start, m.end + 1, false);
                else if (ID_HEADING.equals(u.anchorVia)) ownFromIdHeading(a, u);
                u.groups = ancestors(a, outline, u);
                anchored.add(u);
                here = true;
                added = true;
                flag("USE_CASE_RECUPERATO", u.llmId.isEmpty() ? u.llmName : u.llmId, "lo use case '" + u.llmName + "' non era nell'elenco del passo 1; "
                        + "il passo 1 ripetuto sul solo testo del titolo '" + title + "' lo descrive e la sua ancora si ritrova: aggiunto (fase 2, passo 0.3).");
            }
            if (!here) {
                unlisted.put(e[0], "il titolo '" + title + "' sembra quello di uno use case, ma il testo che segue non ne descrive uno.");
            }
        }
        if (added) anchored.sort((x, y) -> Integer.compare(x.anchor.start, y.anchor.start));
        Map<Integer, List<String>> grouped = new HashMap<>();
        for (Uc u : anchored) {
            for (Heading g : u.groups) grouped.computeIfAbsent(g.start, s -> new ArrayList<>()).add(label(u));
        }
        for (Map.Entry<Integer, String> e : unlisted.entrySet()) {
            List<String> members = grouped.get(e.getKey());
            if (members == null) {
                flag("TITOLO_SENZA_USE_CASE", "", e.getValue());
            } else {
                log.accept("Titolo senza use case proprio ma titolo di gruppo di " + members + ", non segnalato (P-10.1.9): "
                        + abbreviate(e.getValue(), 120));
            }
        }
    }

    /**
     * P-10.1.60. Il testo fra uno use case dell'elenco e il successivo contiene due volte le etichette della tabella ("Description", "Primary
     * actor", "MAIN SCENARIO"): c'e' uno use case che l'elenco non riporta. Batteria B1: "Book a room" preso per il titolo della sua sezione. Si
     * ripete il passo 1 su quel tratto, e uno use case entra se la sua ancora si ritrova li' e ha una tabella sua, dopo quella del precedente.
     * Non dipende dai livelli dei titoli. Se la rilettura non basta si segnala: non si perde uno use case in silenzio.
     */
    private void recoverSkipped(TextAnchor a, List<Uc> anchored) {
        if (!opt.recoverUnlisted) return;
        Set<String> labels = tableLabels(a, anchored);
        if (labels.size() < 3) return;
        List<int[]> outline = outline(a);
        Set<Integer> used = new HashSet<>();
        int order = 0, k = 0;
        for (Uc u : anchored) {
            used.add(a.lineStart(u.anchor.start));
            order = Math.max(order, u.order + 1);
        }
        List<Uc> listed = new ArrayList<>(anchored);
        for (int i = -1; i < listed.size(); i++) {
            Uc prev = i < 0 ? null : listed.get(i);
            int from = prev == null ? 0 : a.lineStart(prev.anchor.start);
            int to = i + 1 < listed.size() ? a.lineStart(listed.get(i + 1).anchor.start) : a.text().length();
            int missing = tables(a.substring(from, to), labels) - (prev == null ? 0 : 1);
            if (missing <= 0) continue;
            String after = prev == null ? "" : prev.llmName;
            progress.stage(Msg.get("ui.stage.title", abbreviate(after, 80)), 0, 0);
            List<Uc> found = new ArrayList<>();
            try {
                StructureLlm.Reply r = callJson(StructurePrompts.P1, StructurePrompts.pass1User(a.substring(from, to)), StructurePrompts.S1,
                        opt.pass1MaxTokens, "pass1s_" + (++k));
                for (Uc u : parsePass1(MiniJsonParser.parseObject(r.content))) {
                    u.anchor = locate(a, u, from, to, used);
                    if (u.anchor != null) found.add(u);
                }
            } catch (Exception ex) {
                log.accept("Rilettura del testo dopo '" + after + "' non riuscita: " + ex.getMessage());            // segue USE_CASE_NON_LETTO
            }
            found.sort((x, y) -> Integer.compare(x.anchor.start, y.anchor.start));
            int last = from;
            boolean first = prev == null;
            for (Uc u : found) {
                int start = a.lineStart(u.anchor.start);
                if (used.contains(start) || !first && tables(a.substring(last, start), labels) == 0 || tables(a.substring(start, to), labels) == 0) continue;
                u.order = order++;
                used.add(start);
                last = start;
                first = false;
                missing--;
                if (!u.ownLine.trim().isEmpty() && "titolo".equals(u.anchorVia)) u.own = heading(a, u.ownLine, u.anchor.start, u.anchor.end + 1, false);
                else if (ID_HEADING.equals(u.anchorVia)) ownFromIdHeading(a, u);
                if (!outline.isEmpty()) u.groups = ancestors(a, outline, u);
                else if (prev != null) u.groups = new ArrayList<>(prev.groups);
                anchored.add(u);
                flag("USE_CASE_RECUPERATO", label(u), "lo use case '" + u.llmName + "' non era nell'elenco del passo 1, ma il documento ha una tabella in piu': "
                        + "riletto quel tratto, la sua ancora si ritrova (P-10.1.60).");
            }
            if (missing > 0) {
                flag("USE_CASE_NON_LETTO", prev == null ? "" : label(prev), "il testo " + (prev == null ? "prima del primo use case" : "dopo '" + after + "'")
                        + " contiene " + (missing == 1 ? "un'altra tabella" : "altre " + missing + " tabelle") + " come quelle degli use case, che nessuno use case letto riporta.");
            }
        }
        anchored.sort((x, y) -> Integer.compare(x.anchor.start, y.anchor.start));
    }

    /**
     * P-10.1.65. Una voce dell'elenco che e' il titolo di sezione di altri use case e non ha nessuna delle etichette della tabella e' una sezione,
     * non uno use case (B1, M8: "F-GES-01: Room management", seguita da un paragrafo che la misura avrebbe preso per uno scenario).
     */
    private void dropSections(TextAnchor a, List<Uc> anchored) {
        Set<String> labels = tableLabels(a, anchored);
        if (labels.size() < 3) return;
        Set<Integer> sections = new HashSet<>();
        for (Uc u : anchored) for (Heading g : u.groups) sections.add(a.lineStart(g.start));
        for (int i = 0; i < anchored.size(); i++) {
            Uc u = anchored.get(i);
            int start = a.lineStart(u.anchor.start), end = i + 1 < anchored.size() ? a.lineStart(anchored.get(i + 1).anchor.start) : a.text().length();
            if (!sections.contains(start) || !Collections.disjoint(lineLabels(a.substring(start, end)).keySet(), labels)) continue;
            flag("SEZIONE_NON_USE_CASE", label(u), "l'elenco del passo 1 riporta come use case '" + u.llmName + "', che nel documento e' il titolo di sezione di altri "
                    + "use case e non ha nessuno dei campi che gli altri hanno: non entra nel modello.");
            anchored.remove(i--);
        }
    }

    /**
     * P-10.1.60. Due voci dell'elenco con lo stesso id e una tabella sola sono lo stesso use case, scritto due volte dall'LLM (B1, documento
     * doppio: "Telephone bill" e "Telephone bill (B)" sulla stessa tabella): resta la prima. Due use case diversi con lo stesso id hanno ognuno la
     * sua tabella (Albergate, UC-PRE-01).
     */
    private void dropDoubles(TextAnchor a, List<Uc> anchored) {
        Set<String> labels = tableLabels(a, anchored);
        if (labels.size() < 3) return;
        for (int i = 0; i < anchored.size(); i++) {
            Uc y = anchored.get(i), x = null;
            String id = idKey(y.llmId);
            if (id.isEmpty()) continue;
            int start = a.lineStart(y.anchor.start), end = i + 1 < anchored.size() ? a.lineStart(anchored.get(i + 1).anchor.start) : a.text().length();
            if (i > 0 && id.equals(idKey(anchored.get(i - 1).llmId))) {                      // vicine: in tutto una tabella sola
                if (tables(a.substring(a.lineStart(anchored.get(i - 1).anchor.start), end), labels) <= 1) x = anchored.get(i - 1);
            } else if (tables(a.substring(start, end), labels) == 0) {                       // lontane: questa e' caduta su un altro punto del testo
                for (int z = 0; z < anchored.size(); z++) if (Math.abs(z - i) > 1 && id.equals(idKey(anchored.get(z).llmId))) x = anchored.get(z);
            }
            if (x == null) continue;
            flag("VOCE_DOPPIA", label(x), "l'elenco del passo 1 riporta due volte lo use case '" + x.llmId + "' ('" + x.llmName + "' e '" + y.llmName
                    + "'), ma il documento ne ha una tabella sola: ne resta uno.");
            anchored.remove(i--);
        }
    }

    /** Le etichette della tabella degli use case: quelle scritte una volta sola in almeno meta' di loro. */
    private static Set<String> tableLabels(TextAnchor a, List<Uc> anchored) {
        Map<String, Integer> once = new HashMap<>();
        for (int i = 0; i < anchored.size(); i++) {
            int to = i + 1 < anchored.size() ? anchored.get(i + 1).anchor.start : a.text().length();
            for (Map.Entry<String, Integer> e : lineLabels(a.substring(anchored.get(i).anchor.start, to)).entrySet()) {
                if (e.getValue() == 1) once.merge(e.getKey(), 1, Integer::sum);
            }
        }
        Set<String> labels = new HashSet<>();
        for (Map.Entry<String, Integer> e : once.entrySet()) if (e.getValue() >= 3 && e.getValue() * 2 >= anchored.size()) labels.add(e.getKey());
        return labels;
    }

    /** Quante tabelle di use case ci sono nel testo: quante volte vi compaiono almeno due terzi delle etichette. */
    private static int tables(String text, Set<String> labels) {
        Map<String, Integer> here = lineLabels(text);
        List<Integer> counts = new ArrayList<>();
        for (String l : labels) counts.add(here.getOrDefault(l, 0));
        counts.sort(Collections.reverseOrder());
        return counts.get((labels.size() * 2 + 2) / 3 - 1);
    }

    /** L'inizio di ogni riga, fino alla tabulazione o ai due punti, con il numero di volte; le righe lunghe senza etichetta non contano. */
    private static Map<String, Integer> lineLabels(String text) {
        Map<String, Integer> out = new HashMap<>();
        for (String line : text.split("\n")) {
            String l = line.trim();
            int cut = l.indexOf('\t');
            if (cut < 0) cut = l.indexOf(':');
            String label = nameKey(cut < 0 ? l : l.substring(0, cut));
            if (label.length() <= 40 && label.replaceAll("[^\\p{L}]", "").length() >= 3) out.merge(label, 1, Integer::sum);
        }
        return out;
    }

    /** @param used inizi delle righe su cui e' gia' ancorato uno use case: una riga ne ancora uno solo (P-10.1.60) */
    private TextAnchor.Match locate(TextAnchor a, Uc u, int from, int to, Set<Integer> used) {
        String own = stripMarks(u.ownLine);
        TextAnchor.Match m = firstUnused(a, own, from, to, true, used);
        if (m != null) {
            u.anchorVia = "titolo";
            return m;
        }
        // P-10.1.57: l'LLM cita il titolo con uno spazio in piu' o in meno (K01719: "CPM:US1.004- Add" senza lo spazio), o lo da' solo come riga
        // del titolo: vale la riga del documento
        for (String quote : new String[]{own, stripMarks(u.titleLine)}) {
            m = headingLine(a, quote, from, to, used);
            if (m != null) {
                u.ownLine = m.text;
                u.anchorVia = "titolo";
                return m;
            }
        }
        m = firstUnused(a, u.titleLine, from, to, true, used);
        if (m != null) {
            u.anchorVia = "riga del titolo";
            return m;
        }
        if (!u.llmId.trim().isEmpty() && !u.llmName.trim().isEmpty()) {
            int pos = from;
            String nameKey = TextAnchor.lower(TextAnchor.normalize(u.llmName));
            while (true) {
                TextAnchor.Match im = a.find(u.llmId, pos, to, true, false);
                if (im == null) break;
                String after = TextAnchor.lower(TextAnchor.normalize(a.substring(im.end, im.end + u.llmName.length() + 200)));
                if (after.contains(nameKey) && !used.contains(a.lineStart(im.start))) {
                    u.anchorVia = "id e nome";
                    return im;
                }
                pos = im.start + 1;
            }
        }
        // v10.1.2 (P-10.1.10): un titolo del documento (livello dei titoli) che comincia con l'id. Prima del solo nome, che puo' cadere su una
        // didascalia o un riferimento quando l'elenco scrive il nome in modo diverso dal titolo (K01726: l'elenco "Remove a televist request",
        // il titolo "US1.003– Remove a televisit request"; l'ancora per nome cadeva su "Table 3- Remove a televist request", in fondo allo use case)
        if (!u.llmId.trim().isEmpty() && !headingStarts.isEmpty()) {
            int pos = from;
            while (true) {
                TextAnchor.Match im = a.find(u.llmId, pos, to, true, false);
                if (im == null) break;
                if (headingStarts.contains(im.start) && !used.contains(a.lineStart(im.start))) {
                    u.anchorVia = ID_HEADING;
                    return im;
                }
                pos = im.start + 1;
            }
        }
        m = firstUnused(a, u.llmName, from, to, true, used);
        if (m != null) {
            u.anchorVia = "nome";
            return m;
        }
        return null;
    }

    /** Il primo titolo del documento uguale alla citazione a meno di spazi e maiuscole; null se non c'e'. */
    private TextAnchor.Match headingLine(TextAnchor a, String quote, int from, int to, Set<Integer> used) {
        String key = nameKey(quote).replace(" ", "");
        if (key.isEmpty()) return null;
        for (int start : new java.util.TreeSet<>(headingStarts)) {
            if (start < from || start >= to || used.contains(a.lineStart(start))) continue;
            String line = a.substring(start, a.lineEnd(start)).trim();
            if (nameKey(line).replace(" ", "").equals(key)) return a.find(line, start, a.lineEnd(start), true, false);
        }
        return null;
    }

    /** Ancora sul titolo del documento che comincia con l'id dello use case (P-10.1.10). */
    private static final String ID_HEADING = "id nel titolo";

    /** Inizio del testo dei titoli con livello ({@link #outline}) del documento in lettura. */
    private Set<Integer> headingStarts = Collections.emptySet();

    /** Il titolo proprio di uno use case ancorato sul titolo che comincia con il suo id: la riga del documento, intera. */
    private void ownFromIdHeading(TextAnchor a, Uc u) {
        Heading h = new Heading();
        h.start = u.anchor.start;
        h.line = clean(a.substring(u.anchor.start, a.lineEnd(u.anchor.start)));
        h.code = "";
        h.name = h.line;
        u.own = h;
        flag("ANCORA_DALL_ID", label(u), "ne' il titolo ne' la riga del titolo dell'elenco ('" + abbreviate(u.titleLine, 80) + "') si ritrovano nel "
                + "testo: lo use case e' ancorato al titolo del documento che comincia con il suo id ('" + h.line + "').");
    }

    private static TextAnchor.Match firstUnused(TextAnchor a, String quote, int from, int to, boolean preferLine, Set<Integer> used) {
        if (quote == null || quote.trim().isEmpty()) return null;
        int pos = from;
        while (pos < to) {
            TextAnchor.Match m = a.find(quote, pos, to, true, preferLine);
            if (m == null) return null;
            if (!used.contains(a.lineStart(m.start))) return m;
            pos = m.start + 1;
        }
        return null;
    }

    private static final Pattern MARKED_HEADING = Pattern.compile("^(#{1,6})[ \\t]+(\\S.*?)\\s*$");

    /** Titoli con livello scritti dall'estrattore ("## Titolo"): {inizio del testo del titolo, livello}. Vuoto se il testo non ne ha. */
    static List<int[]> outline(TextAnchor a) {
        List<int[]> out = new ArrayList<>();
        String t = a.text();
        int pos = 0;
        while (pos < t.length()) {
            int end = a.lineEnd(pos);
            Matcher m = MARKED_HEADING.matcher(t.substring(pos, end));
            if (m.matches()) out.add(new int[]{pos + m.start(2), m.group(1).length()});
            pos = end + 1;
        }
        return out;
    }

    /** I titoli che contengono lo use case secondo i livelli del testo: la pila dei titoli prima del suo titolo proprio (o della sua ancora). */
    private static List<Heading> ancestors(TextAnchor a, List<int[]> outline, Uc u) {
        int at = u.own != null ? u.own.start : u.anchor.start;
        int ownLevel = 7;
        for (int[] e : outline) if (e[0] == at) ownLevel = e[1];
        int[][] stack = new int[8][];
        for (int[] e : outline) {
            if (e[0] >= at) break;
            stack[e[1]] = e;
            for (int k = e[1] + 1; k < stack.length; k++) stack[k] = null;
        }
        List<Heading> out = new ArrayList<>();
        for (int k = 1; k < Math.min(ownLevel, stack.length); k++) {
            if (stack[k] == null) continue;
            Heading h = new Heading();
            h.start = stack[k][0];
            h.line = clean(a.substring(stack[k][0], a.lineEnd(stack[k][0])));
            h.code = "";
            h.name = h.line;
            out.add(h);
        }
        return out;
    }

    private static boolean sameLines(List<Heading> x, List<Heading> y) {
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) if (!TextAnchor.normalize(x.get(i).line).equals(TextAnchor.normalize(y.get(i).line))) return false;
        return true;
    }

    private static String lines(List<Heading> hs) {
        List<String> l = new ArrayList<>();
        for (Heading h : hs) l.add(h.line);
        return l.toString();
    }

    /** Un titolo ancorato (riga intera preferita); codice e nome arrivano dal passo 1b ({@link #splitHeadings}). */
    private Heading heading(TextAnchor a, String rawLine, int from, int to, boolean last) {
        String line = stripMarks(rawLine);
        if (line.isEmpty()) return null;
        TextAnchor.Match m = last ? a.findLast(line, from, to, true, true) : a.find(line, from, to, true, true);
        if (m == null) {
            // l'LLM ha aggiunto una numerazione (es. presa dall'indice): si riprova senza la prima parola, se contiene una cifra
            String[] w = line.split("\\s+", 2);
            if (w.length == 2 && w[0].matches(".*\\d.*")) {
                TextAnchor.Match m2 = last ? a.findLast(w[1], from, to, true, true) : a.find(w[1], from, to, true, true);
                if (m2 != null && a.isWholeLine(m2)) {
                    m = m2;
                    flag("TITOLO_DIVERSO", "", "titolo di sezione '" + abbreviate(line, 80) + "' scritto nel documento come '" + clean(m.text) + "'.");
                }
            }
        }
        if (m == null) {
            flag("TITOLO_NON_TROVATO", "", "il titolo di sezione '" + abbreviate(line, 80) + "' non si ritrova nel testo: non usato per l'area.");
            return null;
        }
        Heading h = new Heading();
        h.start = m.start;
        h.line = clean(stripMarks(m.text));
        h.code = "";
        h.name = h.line;
        return h;
    }

    /** Passo 1b: codice e nome dei titoli distinti (richiesta piccola), ritrovati dentro la riga del titolo. */
    private void splitHeadings(TextAnchor a, List<Uc> ucs) {
        List<Heading> all = new ArrayList<>();
        for (Uc u : ucs) {
            if (u.own != null) all.add(u.own);
            all.addAll(u.groups);
        }
        List<String> lines = new ArrayList<>();
        for (Heading h : all) if (!lines.contains(h.line)) lines.add(h.line);
        if (lines.isEmpty()) return;
        Map<String, String[]> split = new HashMap<>();
        try {
            StructureLlm.Reply r = callJson(StructurePrompts.P1B, StructurePrompts.pass1bUser(lines), StructurePrompts.S1B, opt.pass1bMaxTokens, "pass1b");
            for (Map<String, Object> m : maps(MiniJsonParser.parseObject(r.content).get("headings"))) {
                split.put(TextAnchor.normalize(stripMarks(str(m.get("line")))), new String[]{str(m.get("code")).trim(), str(m.get("name")).trim()});
            }
        } catch (Exception e) {
            flag("PASSO1B_FALLITO", "", "codice e nome dei titoli non letti (" + e.getMessage() + "): i titoli restano interi.");
        }
        for (Heading h : all) {
            String[] cn = split.get(TextAnchor.normalize(h.line));
            if (cn == null) continue;
            TextAnchor line = new TextAnchor(h.line);
            TextAnchor.Match cm = cn[0].isEmpty() ? null : line.find(cn[0], 0, h.line.length(), true, false);
            TextAnchor.Match nm = cn[1].isEmpty() ? null : line.find(cn[1], 0, h.line.length(), true, false);
            if (!cn[0].isEmpty() && (cm == null || cm.start > 0)) {
                flag("TITOLO_NON_TROVATO", "", "codice '" + cn[0] + "' non scritto all'inizio del titolo '" + h.line + "': titolo senza codice.");
                cm = null;
            }
            h.code = cm == null ? "" : clean(cm.text);
            if (nm != null) {
                h.name = clean(nm.text);
            } else {
                String rest = cm == null ? h.line : h.line.substring(cm.end);
                h.name = clean(rest.replaceFirst("^[\\s:\\-\u2013\u2014.]+", ""));
            }
        }
    }

    /** Segmenti: dall'ancora al primo confine successivo (ancora seguente o titolo di sezione ancorato). */
    private void segment(TextAnchor a, List<Uc> ucs) {
        java.util.TreeSet<Integer> bounds = new java.util.TreeSet<>();
        for (Uc u : ucs) {
            bounds.add(u.anchor.start);
            for (Heading g : u.groups) bounds.add(g.start);
        }
        int len = a.text().length();
        List<int[]> outline = outline(a);
        Set<Integer> ownLevels = new HashSet<>();
        Set<Integer> known = new HashSet<>();
        for (Uc u : ucs) {
            if (u.own != null) known.add(u.own.start);
            for (Heading g : u.groups) known.add(g.start);
        }
        for (Uc u : ucs) {
            Integer next = bounds.higher(u.anchor.start);
            u.segStart = u.anchor.start;
            u.segEnd = next == null ? len : next;
            if (u.own != null) {
                int level = 0;
                for (int[] e : outline) if (e[0] == u.own.start) level = e[1];
                if (level > 0) {
                    ownLevels.add(level);
                    for (int[] e : outline) {
                        if (e[0] > u.own.start && e[1] <= level) {           // il titolo seguente di pari livello chiude lo use case
                            if (e[0] < u.segEnd) u.segEnd = a.lineStart(e[0]);
                            break;
                        }
                    }
                }
            }
            // id e nome come scritti nel segmento
            String label = label(u);
            int head = Math.min(u.segEnd, a.lineEnd(u.anchor.end) + 1);
            int titleEnd = head;
            TextAnchor.Match tl = u.titleLine.trim().isEmpty() ? null : a.find(u.titleLine, u.segStart, u.segEnd, true, true);
            if (tl != null) titleEnd = Math.max(titleEnd, Math.min(u.segEnd, a.lineEnd(tl.end) + 1));
            TextAnchor.Match nm = u.llmName.trim().isEmpty() ? null : a.find(u.llmName, u.segStart, titleEnd, true, false);
            boolean fromHeading = nm == null && ID_HEADING.equals(u.anchorVia) && u.own != null && !u.own.name.isEmpty()
                    && !u.own.name.equals(u.own.line);
            if (nm == null && !fromHeading && !u.llmName.trim().isEmpty()) nm = a.find(u.llmName, u.segStart, u.segEnd, true, false);
            if (fromHeading) {
                // v10.1.2 (P-10.1.10): ancorato al titolo che comincia con l'id, e il nome dell'elenco non e' scritto nel titolo: il nome e' quello
                // del titolo (passo 1b), non un'altra occorrenza del nome dell'elenco nel testo (una didascalia, un riferimento)
                u.name = u.own.name;
                flag("NOME_DAL_TITOLO", label, "il nome '" + u.llmName + "' dell'elenco non e' scritto nel titolo dello use case: si usa il nome "
                        + "del titolo, '" + u.name + "'.");
            } else if (nm != null) {
                u.name = clean(nm.text);
            } else {
                u.name = clean(u.llmName);
                flag("NOME_NON_TROVATO", label, "il nome '" + u.llmName + "' non è scritto nel testo dello use case.");
            }
            TextAnchor.Match im = u.llmId.trim().isEmpty() ? null : a.find(u.llmId, u.segStart, u.segEnd, true, false);
            if (im != null) {
                u.writtenId = im.text.trim();
            } else if (!u.llmId.trim().isEmpty()) {
                u.writtenId = idVariant(a.substring(u.segStart, u.segEnd), u.llmId);
                if (u.writtenId == null) {
                    u.writtenId = u.llmId.trim();
                    u.idUnwritten = true;
                }
            } else {
                u.writtenId = "";
            }
        }
        askMissingIds(a, ucs);
        idsFromTable(a, ucs);
        namesFromTable(a, ucs);
        int n = 0;
        for (Uc u : ucs) {
            n++;
            if (u.writtenId.isEmpty()) {
                u.writtenId = String.format("UC-%03d", n);
                flag("ID_ASSENTE", u.writtenId, "id non trovato per lo use case '" + u.name + "': nel modello è " + u.writtenId + ".");
            }
        }
    }

    /**
     * L'id come lo scrive il documento, quando l'LLM ha cambiato solo un separatore o uno spazio (P-10.1.20: "UC-PRE-04-4" per "UC-PRE-04.4").
     *
     * @return null se il testo non lo scrive, o se ne scrive piu' d'uno che si distingue solo per il separatore
     */
    static String idVariant(String text, String id) {
        StringBuilder p = new StringBuilder("(?<![\\p{L}\\p{N}])");
        int parts = 0;
        for (String part : TextAnchor.normalize(id).split("[^\\p{L}\\p{N}]+")) {
            if (part.isEmpty()) continue;
            if (parts++ > 0) p.append(" ?[-._/:] ?");
            p.append(Pattern.quote(part));
        }
        if (parts < 2) return null;
        java.util.regex.Matcher m = Pattern.compile(p + "(?!\\p{L}|\\p{N}|[-._/]\\p{N})", Pattern.CASE_INSENSITIVE).matcher(TextAnchor.normalize(text));
        String found = null;
        while (m.find()) {
            String written = m.group().replace(" ", "");
            if (found != null && !found.equalsIgnoreCase(written)) return null;
            if (found == null) found = written;
        }
        return found;
    }

    /**
     * P-10.1.58 (scelta di progetto): se il documento da' due id allo stesso use case e uno e' anche di un altro, vale quello che e' solo suo,
     * scritto nel suo testo davanti al suo nome. U-CURE: titolo "UC.AI008 - Patient classification", tabella "UC.AI0010 - Patient
     * classification", e UC.AI008 e' SVC model training. P-10.1.62: lo stesso se l'id dell'LLM non e' scritto nel testo dello use case (Albergate con
     * refusi: "UC-PRE-00", dal titolo F-PRE-00, per "ID UC-PRE-01 Book a room"); allora vale anche un id che ha pure un altro use case.
     */
    private void idsFromTable(TextAnchor a, List<Uc> ucs) {
        Map<String, Integer> count = new HashMap<>();
        for (Uc u : ucs) if (!u.writtenId.isEmpty()) count.merge(idKey(u.writtenId), 1, Integer::sum);
        for (Uc u : ucs) {
            if (u.name.isEmpty() || !u.idUnwritten && count.getOrDefault(idKey(u.writtenId), 0) < 2) continue;
            Set<String> own = idsBeforeName(a, u);
            own.removeIf(id -> !u.idUnwritten && count.containsKey(idKey(id)) || !idLetters(id).equals(idLetters(u.writtenId)));
            if (own.size() != 1) continue;
            String id = own.iterator().next();
            if (u.idUnwritten) {
                flag("ID_DAL_DOCUMENTO", id, "l'LLM indicava l'id '" + u.writtenId + "', che nel suo testo non c'è: si usa '" + id + "', scritto davanti al nome.");
                u.idUnwritten = false;
            } else {
                flag("ID_DIVERSO", id, "il documento gli dà due id: '" + id + "' e '" + u.writtenId + "', che è anche di un altro use case. Si usa il primo.");
            }
            count.merge(idKey(u.writtenId), -1, Integer::sum);
            count.merge(idKey(id), 1, Integer::sum);
            u.writtenId = id;
        }
        for (Uc u : ucs) if (u.idUnwritten) flag("ID_NON_TROVATO", label(u), "l'id '" + u.llmId + "' non è scritto nel testo dello use case.");
    }

    /** Gli id che il testo dello use case scrive subito davanti al suo nome. */
    private static Set<String> idsBeforeName(TextAnchor a, Uc u) {
        java.util.regex.Matcher m = Pattern.compile("(?<![\\p{L}\\p{N}])(\\p{L}[\\p{L}\\p{N}:._/-]*\\p{N}) ?[-:]? ?" + Pattern.quote(TextAnchor.normalize(u.name)) + "(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE).matcher(TextAnchor.normalize(a.substring(u.segStart, u.segEnd)));
        Set<String> ids = new LinkedHashSet<>();
        while (m.find()) ids.add(m.group(1));
        return ids;
    }

    private static String idLetters(String id) {
        return idKey(id).replaceAll("[^\\p{L}]", "");
    }

    /**
     * P-10.1.21 (scelta di progetto): se il documento da' due nomi allo stesso use case, vale quello della sua tabella, nella cella dopo l'id, e
     * la differenza si segnala. Che quella cella contenga il nome lo dice il documento stesso: deve essere cosi' per almeno 4 use case su 5.
     * Albergate, UC-PRE-03.0: "Blocked rooms management" nella tabella, "Blocked rooms check" nel titolo; l'LLM sceglieva ora l'uno ora l'altro.
     */
    private void namesFromTable(TextAnchor a, List<Uc> ucs) {
        Map<Uc, String> cells = new LinkedHashMap<>();
        int same = 0;
        for (Uc u : ucs) {
            String cell = cellAfterId(a, u);
            if (cell == null) continue;
            cells.put(u, cell);
            if (nameKey(cell).equals(nameKey(u.name))) same++;
        }
        boolean nameField = cells.size() >= 3 && same * 5 >= cells.size() * 4;
        for (Uc u : ucs) {
            String cell = nameField ? cells.get(u) : null;
            if (cell != null && !nameKey(cell).equals(nameKey(u.name)) && !isLabel(a, ucs, cell)) {
                flag("NOME_DIVERSO", label(u), "il documento gli dà due nomi: '" + cell + "' nella tabella e '" + u.name + "' altrove. Si usa quello della tabella.");
                u.name = cell;
            } else if (cell != null && u.own != null && !u.own.line.isEmpty() && !writesName(u.own.line, u.name)) {
                flag("NOME_DIVERSO", label(u), "il documento gli dà due nomi: '" + u.name + "' nella tabella e '" + clean(u.own.line) + "' nel titolo. Si usa quello della tabella.");
            }
        }
    }

    /** Il testo della cella che segue quella dell'id; null se l'id non chiude una cella, da solo o dopo una parola ("ID UC-1"). */
    private static String cellAfterId(TextAnchor a, Uc u) {
        if (u.writtenId.isEmpty()) return null;
        String text = a.text();
        for (int pos = u.segStart; pos < u.segEnd; ) {
            TextAnchor.Match m = a.find(u.writtenId, pos, u.segEnd, true, false);
            if (m == null) return null;
            pos = m.start + 1;
            int cellStart = m.start, after = m.end;
            while (cellStart > u.segStart && "\t\n\r".indexOf(text.charAt(cellStart - 1)) < 0) cellStart--;
            while (after < u.segEnd && text.charAt(after) == ' ') after++;
            if (!text.substring(cellStart, m.start).trim().matches("\\p{L}*[:.]?") || after >= u.segEnd || "\t\n\r".indexOf(text.charAt(after)) < 0) continue;
            while (after < u.segEnd && Character.isWhitespace(text.charAt(after))) after++;
            int end = after;
            while (end < u.segEnd && "\t\n\r".indexOf(text.charAt(end)) < 0) end++;
            String cell = clean(text.substring(after, end));
            return cell.isEmpty() ? null : cell;
        }
        return null;
    }

    /** true se la cella e' un'etichetta della tabella ("Description"): sta da sola su una riga o in una cella di piu' use case. */
    private static boolean isLabel(TextAnchor a, List<Uc> ucs, String cell) {
        Pattern whole = Pattern.compile("(?m)(?:^|\\t)\\s*" + Pattern.quote(cell) + "\\s*(?:\\t|$)");
        int in = 0;
        for (Uc u : ucs) if (whole.matcher(a.substring(u.segStart, u.segEnd)).find()) in++;
        return in > 2;
    }

    /**
     * v10.1.2 (P-10.1.7). Per uno use case a cui il passo 1 non da' un id, una chiamata piccola sul solo testo dello use case chiede l'id come vi
     * e' scritto. Run v10.1.1, Albergate: il passo 1 non riportava l'id di Telephone bill, scritto "UC-SOG-03" nella sua tabella; il codice generava
     * "UC-063" e segnalava che lo use case non aveva un id nel documento, senza averlo verificato. L'id proposto entra solo se e' scritto nel testo
     * dello use case (S1) e non e' l'id di un altro use case dell'elenco (una Entry Condition o un riferimento ne citano altri). Altrimenti l'id
     * resta generato, e la segnalazione dice solo cio' che e' verificato.
     */
    private void askMissingIds(TextAnchor a, List<Uc> ucs) {
        Set<String> taken = new HashSet<>();
        for (Uc u : ucs) if (!u.writtenId.isEmpty()) taken.add(idKey(u.writtenId));
        for (Uc u : ucs) {
            if (!u.writtenId.isEmpty()) continue;
            String tag = String.format("pass1id_%03d", u.order + 1);
            String proposed;
            try {
                progress.stage(Msg.get("ui.stage.id", abbreviate(u.name, 60)), 0, 0);
                StructureLlm.Reply r = callJson(StructurePrompts.P1ID, StructurePrompts.pass1idUser(u.name, a.substring(u.segStart, u.segEnd)),
                        StructurePrompts.S1ID, opt.pass1bMaxTokens, tag);
                proposed = str(MiniJsonParser.parseObject(r.content).get("id")).trim();
            } catch (Exception e) {
                log.accept("Richiesta dell'id di '" + u.name + "' non riuscita: " + e.getMessage());     // segue ID_ASSENTE
                continue;
            }
            if (proposed.isEmpty()) continue;
            TextAnchor.Match m = a.find(proposed, u.segStart, u.segEnd, true, false);
            if (m == null) {
                flag("PROVA_NON_TROVATA", label(u), "id '" + proposed + "' proposto per lo use case '" + u.name + "' non scritto nel suo testo: escluso.");
                continue;
            }
            String id = m.text.trim();
            if (taken.contains(idKey(id)) && !idsBeforeName(a, u).contains(id)) {          // davanti al suo nome e' il suo, anche se doppio (S3)
                flag("ID_DI_UN_ALTRO", label(u), "id '" + id + "' proposto per lo use case '" + u.name + "': e' l'id di un altro use case dell'elenco, "
                        + "escluso.");
                continue;
            }
            u.writtenId = id;
            taken.add(idKey(id));
            flag("ID_RICHIESTO_DI_NUOVO", id, "il passo 1 non riporta l'id dello use case '" + u.name + "': richiesto con una chiamata a parte, "
                    + "l'id e' scritto nel suo testo.");
        }
    }

    private static String catalogue(List<Uc> ucs) {
        StringBuilder sb = new StringBuilder();
        for (Uc u : ucs) sb.append(u.writtenId).append(" | ").append(u.name).append('\n');
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ passo 2

    /** Passo 2: per ogni use case due chiamate indipendenti, 2a (relazioni, con il catalogo) e 2b (righe), al piu' {@link Options#parallel} insieme. */
    private void runPass2(TextAnchor a, List<Uc> ucs, String catalogue) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, opt.parallel));
        try {
            List<Future<?>> fs = new ArrayList<>();
            int[] done = {0};
            int total = ucs.size() * 2;
            for (Uc u : ucs) {
                for (int part = 0; part < 2; part++) {
                    final boolean relations = part == 0;
                    fs.add(pool.submit(() -> {
                        String seg = a.substring(u.segStart, u.segEnd);
                        String tag = String.format("pass2%s_%03d_%s", relations ? "a" : "b", u.order + 1, u.writtenId.replaceAll("[^A-Za-z0-9._-]+", "_"));
                        try {
                            StructureLlm.Reply r = relations
                                    ? callJson(StructurePrompts.P2A, StructurePrompts.pass2User(catalogue, u.writtenId, u.name, seg), StructurePrompts.S2A,
                                    opt.pass2MaxTokens, tag)
                                    : callJson(StructurePrompts.P2B, StructurePrompts.pass2bUser(u.writtenId, u.name, seg), StructurePrompts.S2B,
                                    opt.pass2MaxTokens, tag);
                            Map<String, Object> m = MiniJsonParser.parseObject(r.content);
                            synchronized (u) {
                                if (relations) u.p2 = m;
                                else u.p2b = m;
                                u.p2Seconds += r.seconds;
                            }
                        } catch (Exception e) {
                            flag("PASSO2_FALLITO", label(u), "risposta dell'LLM non valida: " + (relations ? "attori e relazioni non letti" : "passi dello scenario non letti")
                                    + " (" + e.getMessage() + ").");
                        }
                        synchronized (done) {
                            done[0]++;
                            log.accept("Passo 2: " + done[0] + "/" + total + " (" + u.writtenId + (relations ? ", relazioni" : ", righe") + ")");
                            progress.stage(Msg.get("ui.stage.useCases"), done[0], total);
                        }
                        return null;
                    }));
                }
            }
            for (Future<?> f : fs) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Passo 2c: per ogni use case la cui Entry Condition (ritrovata nel testo) nomina un id o un nome esatto del catalogo, una chiamata piccola che
     * chiede quali use case devono essere gia' stati eseguiti. Nella batteria 4 il passo 2a copiava la condizione senza trarne l'extend
     * (P-9.4.12): un compito piccolo e separato riesce meglio, come per le righe (2b).
     */
    private void runPass2c(TextAnchor a, List<Uc> ucs, String catalogue) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, opt.parallel));
        progress.stage(Msg.get("ui.stage.extends"), 0, 0);
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (Uc u : ucs) {
                if (u.p2 == null) continue;
                String ec = str(u.p2.get("entry_condition")).trim();
                if (ec.isEmpty()) continue;
                TextAnchor.Match m = a.find(ec, u.segStart, u.segEnd, true, false);
                if (m == null || !namesCatalogue(m.text, ucs, u)) continue;
                final String cond = m.text.replaceAll("\\s*\\R\\s*", " ").trim();
                fs.add(pool.submit(() -> {
                    String tag = String.format("pass2c_%03d_%s", u.order + 1, u.writtenId.replaceAll("[^A-Za-z0-9._-]+", "_"));
                    try {
                        StructureLlm.Reply r = callJson(StructurePrompts.P2C, StructurePrompts.pass2cUser(catalogue, u.writtenId, u.name, cond),
                                StructurePrompts.S2C, opt.pass2MaxTokens, tag);
                        Map<String, Object> mm = MiniJsonParser.parseObject(r.content);
                        synchronized (u) {
                            u.p2c = mm;
                            u.p2Seconds += r.seconds;
                        }
                    } catch (Exception e) {
                        flag("PASSO2_FALLITO", label(u), "risposta dell'LLM non valida: Entry Condition non letta (" + e.getMessage() + ").");
                    }
                    return null;
                }));
            }
            for (Future<?> f : fs) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Fase 2, passo 0.1 (P-9.4.13). Le righe del passo 2b si verificano subito ({@link #readFlowsFrom}); per ogni use case con tratti dello
     * scenario non riportati (testo non coperto, righe numerate omesse in coda) una chiamata di riparazione riceve il testo dello use case e i
     * tratti mancanti e restituisce i flussi completi. La risposta passa dalla stessa verifica e si tiene solo se copre di piu' (meno caratteri
     * non coperti) senza righe non ritrovate in piu'. Il residuo resta segnalato: il codice non aggiunge righe da solo (S1).
     */
    private void runRepair(TextAnchor a, List<Uc> ucs) throws InterruptedException {
        List<Uc> todo = new ArrayList<>();
        for (Uc u : ucs) {
            if (u.p2b == null) continue;
            u.flowRead = readFlowsFrom(a, u, u.p2b);
            if (opt.repairFlows && !u.flowRead.gaps.isEmpty()) todo.add(u);
        }
        if (todo.isEmpty()) return;
        log.accept("Riparazione delle righe: " + todo.size() + " use case con tratti dello scenario non riportati...");
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, opt.parallel));
        int[] done = {0};
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (Uc u : todo) {
                fs.add(pool.submit(() -> {
                    String tag = String.format("pass2r_%03d_%s", u.order + 1, u.writtenId.replaceAll("[^A-Za-z0-9._-]+", "_"));
                    FlowRead before = u.flowRead;
                    try {
                        StructureLlm.Reply r = callJson(StructurePrompts.P2R, StructurePrompts.pass2rUser(u.writtenId, u.name,
                                a.substring(u.segStart, u.segEnd), before.gaps), StructurePrompts.S2B, opt.pass2MaxTokens, tag);
                        Map<String, Object> m = MiniJsonParser.parseObject(r.content);
                        FlowRead after = readFlowsFrom(a, u, m);
                        synchronized (u) {
                            u.p2Seconds += r.seconds;
                            if (after.gapChars < before.gapChars && after.notFound <= before.notFound) {
                                u.p2b = m;
                                u.flowRead = after;
                                flag("RIGHE_RIPARATE", label(u), "la chiamata di riparazione riporta righe omesse dal passo 2b: tratti non coperti da "
                                        + before.gaps.size() + " a " + after.gaps.size() + " (fase 2, passo 0.1).");
                            }
                        }
                    } catch (Exception e) {
                        flag("PASSO2_FALLITO", label(u), "risposta dell'LLM non valida: alcuni passi dello scenario possono mancare (" + e.getMessage() + ").");
                    }
                    if (!u.flowRead.gaps.isEmpty()) repairRows(a, u);
                    if (!u.flowRead.gaps.isEmpty()) {
                        flag("RIGHE_NON_RECUPERATE", label(u), u.flowRead.gaps.size() + " tratti dello scenario restano senza righe dopo la riparazione "
                                + "(segnalati sotto come testo non coperto o righe numerate non riportate): da decidere sul documento.");
                    }
                    synchronized (done) {
                        done[0]++;
                        progress.stage(Msg.get("ui.stage.repair"), done[0], todo.size());
                    }
                    return null;
                }));
            }
            for (Future<?> f : fs) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Al piu' tante righe residue per use case chieste una alla volta (P-10.1.16). */
    static final int MAX_ROW_ASKS = 3;

    /**
     * v10.1.3 (P-10.1.16). Dopo la riparazione, ogni tratto dello scenario che resta senza righe (riga numerata non riportata, testo non
     * coperto) riceve una domanda piccola sul solo tratto: a quale flusso appartiene, con etichetta, attore e testo. La riga si aggiunge alla
     * lettura dell'LLM e si tiene solo se la stessa verifica (S1, {@link #readFlowsFrom}) copre di piu' senza righe non ritrovate in piu': il
     * codice non aggiunge righe da solo. Run v10.1.2, Search for services: la riga d'eccezione "5.a1 ... error message" restava fuori dopo la
     * riparazione e la misura perdeva l'Exit del messaggio (3 CFP invece di 4).
     */
    private void repairRows(TextAnchor a, Uc u) {
        int asked = 0;
        for (String gap : new ArrayList<>(u.flowRead.gaps)) {
            if (asked++ >= MAX_ROW_ASKS) break;
            String tag = String.format("pass2row_%03d_%d_%s", u.order + 1, asked, u.writtenId.replaceAll("[^A-Za-z0-9._-]+", "_"));
            try {
                StructureLlm.Reply r = callJson(StructurePrompts.P2ROW, StructurePrompts.pass2rowUser(u.writtenId, u.name,
                        a.substring(u.segStart, u.segEnd), gap), StructurePrompts.S2ROW, opt.pass2MaxTokens, tag);
                Map<String, Object> row = MiniJsonParser.parseObject(r.content);
                Map<String, Object> merged = withRow(u.p2b, row);
                FlowRead after = readFlowsFrom(a, u, merged);
                synchronized (u) {
                    u.p2Seconds += r.seconds;
                    if (after.gapChars < u.flowRead.gapChars && after.notFound <= u.flowRead.notFound) {
                        u.p2b = merged;
                        u.flowRead = after;
                        flag("RIGA_RIPARATA", label(u), "riga '" + abbreviate(gap, 80) + "' rimasta fuori dopo la riparazione: chiesta da sola, "
                                + "l'LLM la mette nel flusso " + str(row.get("kind")) + " '" + str(row.get("title")) + "', verificata sul testo (P-10.1.16).");
                    }
                }
            } catch (Exception e) {
                flag("PASSO2_FALLITO", label(u), "risposta dell'LLM non valida: passo '" + abbreviate(gap, 60) + "' non letto (" + e.getMessage() + ").");
            }
            if (u.flowRead.gaps.isEmpty()) break;
        }
    }

    /** Copia della lettura delle righe con una riga in piu': nel flusso dello stesso tipo e titolo, altrimenti in un flusso nuovo in coda. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> withRow(Map<String, Object> p2b, Map<String, Object> answer) {
        String kind = str(answer.get("kind")), title = str(answer.get("title")).trim();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("label", str(answer.get("label")));
        row.put("actor", str(answer.get("actor")));
        row.put("text", str(answer.get("text")));
        List<Object> flows = new ArrayList<>();
        boolean placed = false;
        for (Map<String, Object> f : maps(p2b.get("flows"))) {
            Map<String, Object> copy = new LinkedHashMap<>(f);
            List<Object> rows = new ArrayList<>(list(f.get("rows")));
            if (!placed && kind.equals(str(f.get("kind"))) && nameKey(title).equals(nameKey(str(f.get("title"))))) {
                rows.add(row);
                placed = true;
            }
            copy.put("rows", rows);
            flows.add(copy);
        }
        if (!placed) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("kind", kind);
            f.put("title", title);
            List<Object> rows = new ArrayList<>();
            rows.add(row);
            f.put("rows", rows);
            flows.add(f);
        }
        Map<String, Object> out = new LinkedHashMap<>(p2b);
        out.put("flows", flows);
        return out;
    }

    /**
     * v10.1.3 (P-10.1.8). Una voce degli extension point a cui il passo 2a non attribuisce nessuno use case, e che non ne scrive il nome
     * esatto, riceve una domanda sola su quella voce, con il catalogo. La risposta e' segnata come seconda domanda: nell'assemblaggio entra
     * solo se lo use case indicato estende gia' questo base per un'altra via (la sua Entry Condition, passi 2a e 2c), cioe' completa il punto
     * di un extend che il documento dichiara e non ne crea mai uno nuovo. Run v10.1.2: 'Step No. 6 – Delete menu category' e 'Step No. 3 -
     * Insert new room' restavano senza use case e i loro extension point perdevano il passo; 'Step No. 6 – Select service' non nomina nessuno
     * use case del documento e deve restare senza extend.
     */
    private void runExtensionPointRepair(TextAnchor a, List<Uc> ucs, String catalogue) throws InterruptedException {
        List<Object[]> todo = new ArrayList<>();
        for (Uc u : ucs) {
            if (u.p2 == null) continue;
            for (Map<String, Object> m : maps(u.p2.get("extension_points"))) {
                String point = str(m.get("point")).trim(), ev = str(m.get("evidence"));
                if (!str(m.get("extending_id")).trim().isEmpty() || !str(m.get("extending_name")).trim().isEmpty()) continue;
                // RISOLTO_DAL_PUNTO nell'assemblaggio
                if (entryUseCase(point.isEmpty() ? ev : point, ucs, u) != null || nameInside(point.isEmpty() ? ev : point, ucs) != null) continue;
                if ((point.isEmpty() ? ev : point).trim().isEmpty()) continue;
                todo.add(new Object[]{u, m});
            }
        }
        if (todo.isEmpty()) return;
        int k = 0;
        for (Object[] t : todo) {
            Uc u = (Uc) t[0];
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) t[1];
            String entry = str(m.get("point")).trim().isEmpty() ? str(m.get("evidence")) : str(m.get("point"));
            String tag = String.format("pass2ep_%03d_%d_%s", u.order + 1, ++k, u.writtenId.replaceAll("[^A-Za-z0-9._-]+", "_"));
            try {
                StructureLlm.Reply r = callJson(StructurePrompts.P2EP, StructurePrompts.pass2epUser(catalogue, u.writtenId, u.name, entry),
                        StructurePrompts.S2EP, opt.pass1bMaxTokens, tag);
                Map<String, Object> ans = MiniJsonParser.parseObject(r.content);
                synchronized (u) {
                    u.p2Seconds += r.seconds;
                    m.put("extending_id", str(ans.get("extending_id")).trim());
                    m.put("extending_name", str(ans.get("extending_name")).trim());
                    m.put("second_ask", Boolean.TRUE);
                }
            } catch (Exception e) {
                flag("PASSO2_FALLITO", label(u), "risposta dell'LLM non valida: extension point '" + abbreviate(entry, 60) + "' senza use case (" + e.getMessage() + ").");
            }
        }
    }

    /**
     * v10.0 (fase 2): per gli use case a cui il passo 2a non attribuisce nessun attore, una chiamata piccola che chiede solo gli attori (Albergate,
     * batteria della fase 2: Remove menu category, il cui testo scrive "Primary actor Hotel manager", restava senza attori). La risposta passa
     * dalla stessa verifica degli attori (S1: entra solo un nome scritto nel testo dello use case); se anche questa non ne trova, lo use case
     * resta senza attori e si segnala.
     */
    private void runActorRepair(TextAnchor a, List<Uc> ucs) throws InterruptedException {
        List<Uc> todo = new ArrayList<>();
        for (Uc u : ucs) {
            if (u.p2 == null) continue;
            boolean any = false;
            for (String k : new String[]{"primary_actors", "supporting_actors"}) {
                for (Object o : list(u.p2.get(k))) if (!NA.contains(str(o).trim().toLowerCase(Locale.ROOT))) any = true;
            }
            if (!any) todo.add(u);
        }
        if (todo.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, opt.parallel));
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (Uc u : todo) {
                fs.add(pool.submit(() -> {
                    String tag = String.format("pass2act_%03d_%s", u.order + 1, u.writtenId.replaceAll("[^A-Za-z0-9._-]+", "_"));
                    try {
                        StructureLlm.Reply r = callJson(StructurePrompts.P2ACT, StructurePrompts.pass2bUser(u.writtenId, u.name, a.substring(u.segStart, u.segEnd))
                                .replace("Return its flows of events as JSON.", "Return its actors as JSON."), StructurePrompts.S2ACT, opt.pass2MaxTokens, tag);
                        Map<String, Object> m = MiniJsonParser.parseObject(r.content);
                        synchronized (u) {
                            u.p2Seconds += r.seconds;
                            u.p2.put("primary_actors", list(m.get("primary_actors")));
                            u.p2.put("supporting_actors", list(m.get("supporting_actors")));
                        }
                        flag("ATTORI_RICHIESTI_DI_NUOVO", label(u), "il passo 2a non attribuisce attori: richiesti con una chiamata a parte ("
                                + list(m.get("primary_actors")) + ", di supporto " + list(m.get("supporting_actors")) + "), verificati sul testo.");
                    } catch (Exception e) {
                        flag("PASSO2_FALLITO", label(u), "risposta dell'LLM non valida: attori non letti (" + e.getMessage() + ").");
                    }
                    return null;
                }));
            }
            for (Future<?> f : fs) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * v10.0 (fase 2): coerenza fra righe e relazioni. Una riga dello scenario che la misura riconosce come riga di include ("Include UC-x",
     * {@link UseCaseChunk#includeTargetOf}) senza un include del passo 2a verso quell'id (o solo verso lo use case stesso, che ha lo stesso id
     * scritto) produce una chiamata piccola che chiede all'LLM quale use case del catalogo la riga includa. La risposta si aggiunge agli include
     * del passo 2a e passa dalla stessa verifica (S1, S2, S3). Senza la relazione la misura non espanderebbe la riga (C4, passo 0.4). Batteria
     * della fase 2, Albergate run 2: mancavano Book a room -> Search for available rooms e Reserve rooms -> Create a new customer.
     * <p>P-10.1.66: lo stesso per una riga che scrive l'id di un altro use case con parole sue ("... executes the main scenario of UC-GES-03.2",
     * U5) quando nessuna relazione li lega ({@link #calledWithoutRelation}); la domanda dice anche che un semplice rimando non e' un include.
     */
    private void runIncludeRepair(TextAnchor a, List<Uc> ucs, String catalogue) throws InterruptedException {
        List<Object[]> todo = new ArrayList<>();
        for (Uc u : ucs) {
            if (u.p2 == null || u.flowRead == null) continue;
            Set<String> asked = new HashSet<>();
            for (String line : u.flowRead.lines) {
                String text = line.contains("\t") ? line.substring(line.lastIndexOf('\t') + 1) : line;
                String target = UseCaseChunk.includeTargetOf(text);
                if (target == null) {
                    for (String id : calledWithoutRelation(text, ucs, u)) if (asked.add(idKey(id))) todo.add(new Object[]{u, text, StructurePrompts.P2CALL});
                    continue;
                }
                if (!asked.add(idKey(target))) continue;
                boolean related = false;
                for (Map<String, Object> m : maps(u.p2.get("includes"))) {
                    if (idKey(str(m.get("target_id"))).equals(idKey(target)) && !nameKey(str(m.get("target_name"))).equals(nameKey(u.name))) related = true;
                }
                if (!related) todo.add(new Object[]{u, text, StructurePrompts.P2INC});
            }
        }
        if (todo.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, opt.parallel));
        try {
            List<Future<?>> fs = new ArrayList<>();
            int k = 0;
            for (Object[] t : todo) {
                Uc u = (Uc) t[0];
                String row = (String) t[1];
                int n = ++k;
                fs.add(pool.submit(() -> {
                    String tag = String.format("pass2inc_%03d_%d_%s", u.order + 1, n, u.writtenId.replaceAll("[^A-Za-z0-9._-]+", "_"));
                    try {
                        StructureLlm.Reply r = callJson((String) t[2], StructurePrompts.pass2incUser(catalogue, u.writtenId, u.name, row),
                                StructurePrompts.S2INC, opt.pass2MaxTokens, tag);
                        Map<String, Object> m = MiniJsonParser.parseObject(r.content);
                        List<Map<String, Object>> found = maps(m.get("includes"));
                        synchronized (u) {
                            u.p2Seconds += r.seconds;
                            List<Object> inc = new ArrayList<>(list(u.p2.get("includes")));
                            inc.addAll(found);
                            u.p2.put("includes", inc);
                        }
                        flag("INCLUDE_RICHIESTO_DI_NUOVO", label(u), "riga di include o di richiamo '" + abbreviate(row, 80) + "' senza un include del passo 2a: richiesto "
                                + "di nuovo, l'LLM indica " + (found.isEmpty() ? "nessuno use case" : found.get(0).get("target_id") + " " + found.get(0).get("target_name"))
                                + " (verificato come gli altri).");
                    } catch (Exception e) {
                        flag("PASSO2_FALLITO", label(u), "risposta dell'LLM non valida: include '" + abbreviate(row, 60) + "' non letto (" + e.getMessage() + ").");
                    }
                    return null;
                }));
            }
            for (Future<?> f : fs) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * P-10.1.66: gli id di altri use case che la riga scrive per intero ("UC-1.2" non vale dentro "UC-1.2.1") e che nessuna relazione letta lega a
     * questo use case, ne' include ne' extend, in nessuno dei due versi. Un id senza lettere o senza cifre non si cerca: sarebbe un numero qualsiasi.
     */
    private static List<String> calledWithoutRelation(String text, List<Uc> ucs, Uc u) {
        List<String> out = new ArrayList<>();
        String row = TextAnchor.normalize(text), own = idKey(u.writtenId);
        for (Uc c : ucs) {
            String key = idKey(c.writtenId);
            if (c == u || key.equals(own) || !key.matches("(?s).*\\p{L}.*") || !key.matches("(?s).*\\d.*") || out.contains(c.writtenId)) continue;
            StringBuilder id = new StringBuilder("(?<![\\p{L}\\p{N}])");
            for (char ch : key.toCharArray()) id.append(Pattern.quote(String.valueOf(ch))).append("\\s*");
            id.setLength(id.length() - 3);
            if (!Pattern.compile(id + "(?![\\p{L}\\p{N}]|[-._/]\\p{N})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(row).find()) continue;
            if (refersTo(u, "includes", "target_id", key) || refersTo(u, "extends", "base_id", key) || refersTo(c, "extends", "base_id", own)
                    || refersTo(u, "extension_points", "extending_id", key) || refersTo(c, "extension_points", "extending_id", own)) continue;
            out.add(c.writtenId);
        }
        return out;
    }

    private static boolean refersTo(Uc u, String relation, String field, String idKey) {
        if (u.p2 == null) return false;
        for (Map<String, Object> m : maps(u.p2.get(relation))) if (idKey(str(m.get(field))).equals(idKey)) return true;
        return false;
    }

    /**
     * true se il testo contiene l'id (forma normalizzata, senza spazi) o il nome esatto di un altro use case del catalogo. v10.1.1 (P-10.1.1):
     * l'id vale anche scritto senza gli zeri iniziali, con la stessa equivalenza della verifica ({@link #namesUseCase}); prima il passo 2c non
     * partiva sulla Entry Condition di Checkout ("UC-SOG-4" per UC-SOG-04) e l'extend si perdeva quando il passo 2a non lo dava.
     */
    private static boolean namesCatalogue(String text, List<Uc> ucs, Uc self) {
        String compact = idKey(text);
        for (Uc c : ucs) {
            if (c == self) continue;
            String k = idKey(c.writtenId);
            if (!k.isEmpty() && (compact.contains(k) || writesIdWithoutZeros(compact, k))) return true;
        }
        Uc n = nameInside(text, ucs);
        return n != null && n != self;
    }

    // ------------------------------------------------------------------ verifica e assemblaggio

    /** Riferimento grezzo del passo 2 verso un altro use case. */
    private static final class RawRef {
        final Uc statedIn;
        final String kind;      // include | ext-point | extends | gen-child
        final String id, name, point, evidence;
        int evidenceStart = -1, evidenceEnd = -1;
        Uc target;
        /** v10.1.3 (P-10.1.8): extension point attribuito dalla seconda domanda. */
        boolean secondAsk;

        RawRef(Uc statedIn, String kind, String id, String name, String point, String evidence) {
            this.statedIn = statedIn;
            this.kind = kind;
            this.id = id;
            this.name = name;
            this.point = point;
            this.evidence = evidence;
        }
    }

    private DocumentStructure assemble(TextAnchor a, List<Uc> ucs) {
        // 1. riferimenti con prova ritrovata
        List<RawRef> refs = new ArrayList<>();
        for (Uc u : ucs) {
            if (u.p2 == null) continue;
            for (Map<String, Object> m : maps(u.p2.get("includes"))) {
                addRef(a, refs, u, "include", str(m.get("target_id")), str(m.get("target_name")), "", str(m.get("evidence")));
            }
            for (Map<String, Object> m : maps(u.p2.get("extension_points"))) {
                String point = str(m.get("point")).trim();
                String ev = str(m.get("evidence"));
                String eid = str(m.get("extending_id")).trim(), ename = str(m.get("extending_name")).trim();
                // P-10.1.8: la voce e' il nome di un solo use case. Decide il documento, non l'LLM, che la attribuiva ora all'uno ora all'altro;
                // ma se lo use case scelto dall'LLM nomina questo base nella sua Entry Condition, il documento sta dalla parte dell'LLM (Albergate:
                // "Print bill" di Calculate total bill e' Print total bill, non il Print bill del ristorante)
                Uc named = entryUseCase(point.isEmpty() ? ev : point, ucs, u);
                if (named != null && !idKey(eid).equals(idKey(named.writtenId)) && (eid.isEmpty() || !idKey(point + " " + ev).contains(idKey(eid)))
                        && !startsAfter(eid, ename, u, ucs)) {
                    flag("RISOLTO_DAL_PUNTO", label(u), "extension point '" + abbreviate(point.isEmpty() ? ev : point, 80) + "': la voce è il nome di '" + named.name
                            + "'" + (eid.isEmpty() && ename.isEmpty() ? "" : ", l'LLM indicava '" + (eid + " " + ename).trim() + "'") + ".");
                    eid = named.writtenId;
                    ename = named.name;
                }
                if (eid.isEmpty() && ename.isEmpty()) {
                    // l'LLM non ha indicato lo use case: lo si cerca nella voce, solo per nome ESATTO del catalogo (il piu' lungo, se unico)
                    Uc byPoint = nameInside(point.isEmpty() ? ev : point, ucs);
                    if (byPoint != null) {
                        eid = byPoint.writtenId;
                        ename = byPoint.name;
                        flag("RISOLTO_DAL_PUNTO", label(u), "extension point '" + abbreviate(point.isEmpty() ? ev : point, 80) + "': l'LLM non indica lo use case, "
                                + "la voce ne scrive il nome esatto ('" + byPoint.name + "').");
                    }
                }
                if (eid.isEmpty() && ename.isEmpty()) {
                    flag("RIFERIMENTO_SCONOSCIUTO", label(u), "l'extension point '" + abbreviate(point.isEmpty() ? ev : point, 80)
                            + "' non nomina nessuno use case: nessun extend.");
                    continue;
                }
                TextAnchor.Match em = a.find(ev, u.segStart, u.segEnd, true, false);
                TextAnchor.Match pm = point.isEmpty() ? null : a.find(point, u.segStart, u.segEnd, true, false);
                if (pm == null) {
                    // punto non dato o non scritto cosi': si cerca il nome (o l'id) dello use case che estende, nella prova o nel testo del base
                    int fs = em != null ? em.start : u.segStart, fe = em != null ? em.end : u.segEnd;
                    TextAnchor.Match nm = ename.isEmpty() ? null : a.find(ename, fs, fe, true, false);
                    if (nm == null && !eid.isEmpty()) nm = a.find(eid, fs, fe, true, false);
                    pm = nm != null ? nm : em;
                    if (pm != null && em == null) {
                        flag("PROVA_PARZIALE", label(u), "extension point verso '" + eid + " " + ename + "': la prova '" + abbreviate(ev, 60)
                                + "' non e' scritta cosi' nel testo, che pero' nomina lo use case ('" + clean(pm.text) + "').");
                    }
                }
                if (pm == null) {
                    flag("PROVA_NON_TROVATA", label(u), "extension point verso '" + eid + " " + ename + "' senza prova nel testo: escluso.");
                    continue;
                }
                String pointText = clean(pm.text);
                if (!u.declaredExtensionPoints.contains(pointText)) u.declaredExtensionPoints.add(pointText);
                RawRef epRef = new RawRef(u, "ext-point", eid, ename, pointText, em != null ? em.text : pm.text);
                epRef.secondAsk = Boolean.TRUE.equals(m.get("second_ask"));
                refs.add(epRef);
            }
            for (Map<String, Object> m : maps(u.p2.get("extends"))) {
                addRef(a, refs, u, "extends", str(m.get("base_id")), str(m.get("base_name")), str(m.get("point")), str(m.get("evidence")));
            }
            if (u.p2c != null) {
                for (Map<String, Object> m : maps(u.p2c.get("after"))) {
                    String bid = str(m.get("base_id")), bname = str(m.get("base_name"));
                    boolean dup = false;
                    for (Map<String, Object> e : maps(u.p2.get("extends"))) {
                        if (idKey(str(e.get("base_id"))).equals(idKey(bid)) && nameKey(str(e.get("base_name"))).equals(nameKey(bname))) dup = true;
                    }
                    if (!dup) addRef(a, refs, u, "extends", bid, bname, "", str(m.get("evidence")));
                }
            }
            for (Map<String, Object> m : maps(u.p2.get("generalization_of"))) {
                addRef(a, refs, u, "gen-child", str(m.get("child_id")), str(m.get("child_name")), "", str(m.get("evidence")));
            }
        }
        // 2. risoluzione dei bersagli (id, poi nome; nessun confronto lessicale)
        Map<String, List<Uc>> byIdKey = new LinkedHashMap<>();
        for (Uc u : ucs) byIdKey.computeIfAbsent(idKey(u.writtenId), k -> new ArrayList<>()).add(u);
        for (RawRef r : refs) r.target = resolve(r, ucs, byIdKey);
        // 3. id univoci (S3)
        assignUniqueIds(ucs, byIdKey, refs);
        // 4. aree e sottosistemi (U2)
        assignAreas(ucs);
        // 5. attori, descrizione, condizione, righe
        ActorCatalog catalog = new ActorCatalog();
        for (Uc u : ucs) if (u.p2 != null) readActors(a, u, catalog);
        for (Uc u : ucs) if (u.p2 != null) readActorGeneralizations(a, u, catalog);
        for (Uc u : ucs) {
            if (u.p2 != null && u.primary.isEmpty() && u.supporting.isEmpty()) {
                flag("USE_CASE_SENZA_ATTORI", label(u), "nessun attore riconosciuto nel testo dello use case: nel diagramma non ha associazioni dal "
                        + "documento, e la misura usa il functional user del primo Entry.");
            }
        }
        for (Uc u : ucs) if (u.p2 != null) readMeta(a, u);
        for (Uc u : ucs) {
            if (u.p2b == null) continue;
            FlowRead fr = u.flowRead != null ? u.flowRead : readFlowsFrom(a, u, u.p2b);
            u.scenarioLines.addAll(fr.lines);
            u.rowSpans.addAll(fr.spans);
            u.rowHeaders.addAll(fr.headers);
            for (String[] n : fr.notes) flag(n[0], label(u), n[1]);
        }
        // 6. relazioni nel modello
        Map<Uc, LinkedHashSet<Uc>> includes = new LinkedHashMap<>();
        // per coppia (includente > incluso): la relazione, se TUTTE le sue prove stanno in un flusso alternativo o in un'eccezione, e dove
        Map<String, StructureResult.Relation> includeRel = new LinkedHashMap<>();
        Map<String, Uc[]> includePair = new LinkedHashMap<>();
        Map<String, Boolean> onlyConditional = new LinkedHashMap<>();
        Map<String, String[]> conditionalAt = new LinkedHashMap<>();
        for (RawRef r : refs) {
            if (!r.kind.equals("include") || r.target == null) continue;
            StructureResult.Relation rel = new StructureResult.Relation("include", r.statedIn.uniqueId, r.target.uniqueId, "", r.evidence, r.statedIn.uniqueId);
            relations.add(rel);
            if (r.target == r.statedIn) {
                exclude(rel, "AUTORIFERIMENTO", "lo use case include sé stesso");
                continue;
            }
            includes.computeIfAbsent(r.statedIn, k -> new LinkedHashSet<>()).add(r.target);
            String pair = r.statedIn.uniqueId + ">" + r.target.uniqueId;
            if (includeRel.containsKey(pair)) {
                rel.inModel = false;
                rel.reason = "doppione";
            } else {
                includeRel.put(pair, rel);
                includePair.put(pair, new Uc[]{r.statedIn, r.target});
            }
            String header = conditionalHeader(r);
            onlyConditional.merge(pair, header != null, Boolean::logicalAnd);
            if (header != null) conditionalAt.putIfAbsent(pair, new String[]{header, r.evidence});
        }
        // Fase 2, passo 0.2 (SPECIFICA S2, P-9.4.13): un include dichiarato SOLO in un flusso alternativo o in un'eccezione di A verso B resta
        // un include se B e' una parte comune, cioe' e' incluso fuori da un flusso alternativo da almeno un altro use case ([OMG] 18.1.3.3: "common
        // parts of the behavior of two or more UseCases"); altrimenti B estende A, con l'extension point nel flusso alternativo di A. Segnalato.
        List<Object[]> converted = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : onlyConditional.entrySet()) {
            if (!e.getValue()) continue;
            Uc caller = includePair.get(e.getKey())[0], target = includePair.get(e.getKey())[1];
            String[] at = conditionalAt.get(e.getKey());
            Uc common = null;
            for (RawRef r : refs) {
                if (r.kind.equals("include") && r.target == target && r.statedIn != caller && r.statedIn != target && conditionalHeader(r) == null) {
                    common = r.statedIn;
                    break;
                }
            }
            if (common != null) {
                flag("INCLUDE_CONDIZIONALE", caller.uniqueId, "include [" + target.uniqueId + "] solo in un flusso alternativo o in un'eccezione ('"
                        + abbreviate(at[1], 80) + "'): nel modello resta un include, perché lo include anche [" + common.uniqueId
                        + "] nel flusso principale.");
                continue;
            }
            includes.get(caller).remove(target);
            StructureResult.Relation rel = includeRel.get(e.getKey());
            rel.inModel = false;
            rel.reason = "scritto solo in un flusso alternativo o in un'eccezione: nel modello è un extend";
            String point = at[0].isEmpty() ? target.name : at[0];
            converted.add(new Object[]{target, caller, point, at[1]});
            flag("INCLUDE_CONVERTITO", caller.uniqueId, "include [" + target.uniqueId + "] solo in un flusso alternativo o in un'eccezione ('"
                    + abbreviate(at[1], 80) + "') e nessun altro use case lo include nel flusso principale: nel modello [" + target.uniqueId
                    + "] estende [" + caller.uniqueId + "], con extension point '" + point + "'.");
        }
        Map<Uc, List<UseCaseChunk.ExtendRef>> extendsOf = new LinkedHashMap<>();
        Set<String> extPairs = new HashSet<>();
        for (Object[] cv : converted) {                                                   // S2: include condizionale convertito
            Uc ext = (Uc) cv[0], base = (Uc) cv[1];
            String point = (String) cv[2];
            StructureResult.Relation rel = new StructureResult.Relation("extend-S2", ext.uniqueId, base.uniqueId, point, (String) cv[3], base.uniqueId);
            relations.add(rel);
            if (!extPairs.add(ext.uniqueId + ">" + base.uniqueId)) {
                rel.inModel = false;
                rel.reason = "doppione";
                continue;
            }
            extendsOf.computeIfAbsent(ext, k -> new ArrayList<>()).add(new UseCaseChunk.ExtendRef(base.uniqueId, point));
        }
        for (RawRef r : refs) {                                                           // (A) extension point del base
            if (!r.kind.equals("ext-point") || r.target == null) continue;
            Uc base = r.statedIn, ext = r.target;
            if (r.secondAsk && (!declaredExtend(refs, ext, base) || hasPoint(refs, ext, base))) {
                // v10.1.3 (P-10.1.8): la seconda domanda completa il punto di un extend gia' dichiarato e ancora senza punto, non ne crea uno nuovo
                flag("EXTENSION_POINT_NON_ATTRIBUITO", base.uniqueId, "non è certo quale use case corrisponda all'extension point '" + abbreviate(r.point, 80)
                        + "' (il più vicino è [" + ext.uniqueId + "] '" + ext.name + "'" + (hasPoint(refs, ext, base) ? ", che ne ha già un altro"
                        : "") + "): nessun extend.");
                boolean usedElsewhere = false;
                for (RawRef x : refs) if (x != r && x.kind.equals("ext-point") && x.statedIn == base && x.point.equals(r.point) && !x.secondAsk) usedElsewhere = true;
                if (!usedElsewhere) base.declaredExtensionPoints.remove(r.point);
                continue;
            }
            StructureResult.Relation rel = new StructureResult.Relation("extend-A", ext.uniqueId, base.uniqueId, r.point, r.evidence, base.uniqueId);
            relations.add(rel);
            if (ext == base) {
                exclude(rel, "AUTORIFERIMENTO", "l'extension point nomina lo use case stesso");
                continue;
            }
            if (!extPairs.add(ext.uniqueId + ">" + base.uniqueId)) {
                rel.inModel = false;
                rel.reason = "doppione";
                continue;
            }
            extendsOf.computeIfAbsent(ext, k -> new ArrayList<>()).add(new UseCaseChunk.ExtendRef(base.uniqueId, r.point));
            if (!writesId(r.point + " " + r.evidence, ext) && !entryKey(r.point).equals(entryKey(ext.name))) {
                // P-10.1.8, P-10.1.53: la voce non scrive l'id dello use case e non e' il suo nome, a meno degli articoli (Albergate: 'Delete food'
                // per Remove food, 'Cancel reservation services' per Cancel reservation). La scelta e' dell'LLM, non del documento: si segnala
                flag("EXTENSION_POINT_ATTRIBUITO", base.uniqueId, "l'extension point '" + abbreviate(r.point, 80) + "' è attribuito a [" + ext.uniqueId
                        + "] '" + ext.name + "', ma non ne scrive l'id e non coincide con il suo nome.");
            }
            if (linked(includes, ext, base)) {
                flag("INCLUDE_ED_EXTEND", ext.uniqueId, "estende [" + base.uniqueId + "] e i due sono legati anche da un include: il documento dichiara entrambe le relazioni.");
            }
            if (isFragment(ext, ucs, includes)) {
                flag("INCLUDE_ED_EXTEND", ext.uniqueId, "è incluso da un altro use case ed è dichiarato anche estensione di ["
                        + base.uniqueId + "] (extension point '" + abbreviate(r.point, 60) + "').");
            }
        }
        for (RawRef r : refs) {                                                           // (B) Entry Condition dell'estensione
            if (!r.kind.equals("extends") || r.target == null) continue;
            Uc ext = r.statedIn, base = r.target;
            StructureResult.Relation rel = new StructureResult.Relation("extend-B", ext.uniqueId, base.uniqueId, r.point, r.evidence, ext.uniqueId);
            relations.add(rel);
            if (ext == base) {
                exclude(rel, "AUTORIFERIMENTO", "lo use case estende sé stesso");
                continue;
            }
            if (extPairs.contains(ext.uniqueId + ">" + base.uniqueId)) {
                rel.inModel = false;
                rel.reason = "gia' dichiarato dall'extension point del base";
                continue;
            }
            if (!namesUseCase(r.evidence, base)) {
                // U6 (B): la Entry Condition nomina lo use case base ("The main scenario of UC-X has been executed"); una condizione di stato non
                // basta. Batteria della fase 2: "The reservation status is 'Checked-in'" diventava un extend verso Check-in (Albergate run 3)
                exclude(rel, "EXTEND_SENZA_BASE_NOMINATO", "la condizione non scrive né l'id né il nome dello use case esteso");
                continue;
            }
            if (isFragment(ext, ucs, includes)) {
                exclude(rel, "ESCLUSA_U6", "lo use case è incluso da altri, quindi la sua condizione descrive il contesto di chi lo include e non "
                        + "un'estensione");
                continue;
            }
            if (linked(includes, ext, base)) {
                exclude(rel, "ESCLUSA_U6", "i due use case sono già legati da un include");
                continue;
            }
            extPairs.add(ext.uniqueId + ">" + base.uniqueId);
            extendsOf.computeIfAbsent(ext, k -> new ArrayList<>()).add(new UseCaseChunk.ExtendRef(base.uniqueId, ext.name));
        }
        for (RawRef r : refs) {
            if (!r.kind.equals("gen-child") || r.target == null) continue;
            StructureResult.Relation rel = new StructureResult.Relation("generalization", r.statedIn.uniqueId, r.target.uniqueId, "", r.evidence, r.statedIn.uniqueId);
            relations.add(rel);
            if (r.target == r.statedIn) {
                exclude(rel, "AUTORIFERIMENTO", "lo use case è figlio di sé stesso");
                continue;
            }
            r.statedIn.generalizationChildren.add(r.target.uniqueId);
        }
        // 7. cicli di include
        reportCycles(ucs, includes);
        // 8. scope degli attori per gli use case che sono anche area (U2, v7.3)
        for (Uc u : ucs) {
            if (!u.opensArea) continue;
            List<String> names = new ArrayList<>(u.primary);
            names.addAll(u.supporting);
            for (String[] e : catalog.edges()) {
                if (names.contains(e[1]) && !names.contains(e[0])) names.add(e[0]);
            }
            if (!names.isEmpty()) catalog.declareScopeActors(u.areaRef, u.areaName, String.join(", ", names));
        }
        // 9. chunk
        List<UseCaseChunk> chunks = new ArrayList<>();
        int index = 0;
        for (Uc u : ucs) {
            List<String> actors = new ArrayList<>();
            for (String s : u.primary) if (!actors.contains(s)) actors.add(s);
            for (String s : u.supporting) if (!actors.contains(s)) actors.add(s);
            List<String> inc = new ArrayList<>();
            for (Uc t : includes.getOrDefault(u, new LinkedHashSet<>())) inc.add(t.uniqueId);
            List<String> gen = new ArrayList<>(u.generalizationChildren);
            UseCaseChunk.Meta meta = new UseCaseChunk.Meta(u.description, u.entryCondition, gen, u.abstractDeclared || !gen.isEmpty());
            String reference = u.own != null && !u.own.code.isEmpty() && !idKey(u.own.code).equals(idKey(u.writtenId)) ? u.own.code : null;
            chunks.add(new UseCaseChunk(++index, u.uniqueId, u.name, reference, u.subsystem, u.areaRef, u.areaName, actors, inc,
                    u.declaredExtensionPoints, extendsOf.getOrDefault(u, Collections.<UseCaseChunk.ExtendRef>emptyList()), u.scenarioLines, meta));
            if (u.areaName != null && nameKey(u.areaName).equals(nameKey(u.name)) && !u.ownIsArea) {
                flag("NOME_COME_AREA", u.uniqueId, "lo use case ha lo stesso nome della sezione che lo contiene ('" + u.areaName + "').");
            }
        }
        List<String> warnings = new ArrayList<>();
        for (StructureResult.Finding f : findings) warnings.add(f.toString());
        warnings.addAll(catalog.notes());
        return new DocumentStructure(chunks, "llm-structure", warnings, catalog,
                Collections.<UseCaseChunk.SectionScenario>emptyList());
    }

    /** true se l'estensione ha gia' un extension point nel base dato dal passo 2a (non dalla seconda domanda). */
    private static boolean hasPoint(List<RawRef> refs, Uc ext, Uc base) {
        for (RawRef x : refs) if (x.kind.equals("ext-point") && !x.secondAsk && x.statedIn == base && x.target == ext) return true;
        return false;
    }

    /** true se fra i riferimenti c'e' un extend dichiarato dall'estensione verso il base (Entry Condition, passi 2a e 2c). */
    private static boolean declaredExtend(List<RawRef> refs, Uc ext, Uc base) {
        for (RawRef x : refs) if (x.kind.equals("extends") && x.statedIn == ext && x.target == base) return true;
        return false;
    }

    /** Lo use case del catalogo il cui nome esatto (forma normalizzata, senza maiuscole) e' scritto nel testo; il piu' lungo; null se nessuno o pari merito. */
    private static Uc nameInside(String text, List<Uc> ucs) {
        String t = " " + nameKey(text).replaceAll("[^\\p{L}\\p{N}]+", " ") + " ";
        Uc best = null;
        int bestLen = 0;
        boolean tie = false;
        for (Uc c : ucs) {
            String n = nameKey(c.name).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
            if (n.isEmpty() || !t.contains(" " + n + " ")) continue;
            if (n.length() > bestLen) {
                best = c;
                bestLen = n.length();
                tie = false;
            } else if (n.length() == bestLen && !nameKey(c.name).equals(nameKey(best.name))) {
                tie = true;
            }
        }
        return tie ? null : best;
    }

    private void addRef(TextAnchor a, List<RawRef> refs, Uc u, String kind, String id, String name, String point, String evidence) {
        if (id.trim().isEmpty() && name.trim().isEmpty()) return;
        TextAnchor.Match em = a.find(evidence, u.segStart, u.segEnd, true, false);
        if (em == null) {
            // v10.1.1 (P-10.1.6): la prova racchiusa dall'LLM fra virgolette che il testo non ha ("\"The main scenario of UC-SOG-4 ...\"",
            // Albergate, passo 2c): si cerca il contenuto fra le virgolette esterne; resta una sottostringa del documento (S1)
            String q = TextAnchor.normalize(evidence).trim();
            if (q.length() > 2 && q.charAt(0) == '"' && q.charAt(q.length() - 1) == '"') {
                em = a.find(q.substring(1, q.length() - 1), u.segStart, u.segEnd, true, false);
            }
        }
        if (em == null) em = a.findIgnoringSpaces(evidence, u.segStart, u.segEnd);
        if (em == null && kind.equals("include") && !id.trim().isEmpty() && u.flowRead != null) {
            // P-10.1.63: l'LLM cambia una parola della riga ("Operator executes the main scenario of UC-GES-03.2" per "The user ... executes"): vale
            // la riga dello scenario che scrive quell'id, se e' una sola
            int rows = 0;
            for (int[] span : u.flowRead.spans) {
                TextAnchor.Match im = a.find(id, span[0], span[1], true, false);
                boolean longer = im != null && a.substring(im.end, im.end + 2).matches("(?s)[\\p{L}\\p{N}].*|[-._/]\\p{N}");          // UC-1.2 in "UC-1.2.1"
                if (im != null && !longer && rows++ == 0) em = a.find(a.substring(span[0], span[1]).trim(), span[0], span[1], true, false);
            }
            if (rows != 1) em = null;
            if (em != null) flag("PROVA_PARZIALE", label(u), "include verso '" + (id + " " + name).trim() + "': la prova '" + abbreviate(evidence, 80)
                    + "' non è scritta così, ma una riga dello scenario scrive quell'id ('" + abbreviate(clean(em.text), 80) + "').");
        }
        if (em == null) {
            flag("PROVA_NON_TROVATA", label(u), kindName(kind) + " verso '" + id + " " + name + "': la prova '" + abbreviate(evidence, 80)
                    + "' non e' scritta nel testo dello use case: esclusa.");
            return;
        }
        String p = point;
        if (!p.trim().isEmpty()) {
            TextAnchor.Match pm = a.find(p, u.segStart, u.segEnd, true, false);
            p = pm == null ? "" : clean(pm.text);
        }
        RawRef rr = new RawRef(u, kind, id, name, p, em.text);
        rr.evidenceStart = em.start;
        rr.evidenceEnd = em.end;
        refs.add(rr);
    }

    private Uc resolve(RawRef r, List<Uc> ucs, Map<String, List<Uc>> byIdKey) {
        String where = label(r.statedIn);
        List<Uc> byId = r.id.trim().isEmpty() ? Collections.<Uc>emptyList() : byIdKey.getOrDefault(idKey(r.id), Collections.<Uc>emptyList());
        if (byId.size() == 1) return byId.get(0);
        String nk = nameKey(r.name);
        if (byId.size() > 1) {
            List<Uc> hit = new ArrayList<>();
            for (Uc c : byId) if (!nk.isEmpty() && nameKey(c.name).equals(nk)) hit.add(c);
            if (hit.size() == 1) {
                flag("RIFERIMENTO_AMBIGUO", where, "l'id '" + r.id + "' è di più use case: questo riferimento (" + kindName(r.kind) + ") va a '" + hit.get(0).name
                        + "', il nome che lo accompagna ('" + abbreviate(r.evidence, 80) + "').");
                return hit.get(0);
            }
            flag("RIFERIMENTO_AMBIGUO", where, "l'id '" + r.id + "' è di più use case e il nome '" + r.name + "' non dice quale: riferimento (" + kindName(r.kind)
                    + ") non usato.");
            return null;
        }
        List<Uc> hit = new ArrayList<>();
        for (Uc c : ucs) if (!nk.isEmpty() && nameKey(c.name).equals(nk)) hit.add(c);
        if (hit.size() == 1) return hit.get(0);
        flag("RIFERIMENTO_SCONOSCIUTO", where, kindName(r.kind) + " verso '" + (r.id + " " + r.name).trim() + "': nel documento non c'è uno use case con "
                + "quell'id o quel nome ('" + abbreviate(r.evidence, 80) + "').");
        return null;
    }

    /**
     * S3, precisato il 2026-12-16 (P-9.4.13; fase 2, passo 0.4): l'id nudo va allo use case indicato dai riferimenti la cui prova scrive anche il
     * NOME ESATTO dello use case ("Include UC-PRE-01 (Search for available rooms)"); a parita', o senza riferimenti di questo tipo, al primo
     * nell'ordine del documento. Gli altri ricevono id~2, id~3. Sempre segnalato. Un id nudo (per esempio in una Entry Condition) non vota: l'LLM
     * lo risolve in modo diverso da un run all'altro.
     */
    private void assignUniqueIds(List<Uc> ucs, Map<String, List<Uc>> byIdKey, List<RawRef> refs) {
        for (Uc u : ucs) u.uniqueId = u.writtenId;
        for (Map.Entry<String, List<Uc>> e : byIdKey.entrySet()) {
            List<Uc> same = e.getValue();
            if (same.size() < 2) continue;
            Map<Uc, Integer> votes = new HashMap<>();
            for (RawRef r : refs) {
                if (r.target != null && same.contains(r.target) && idKey(r.id).equals(e.getKey()) && writesName(r.evidence, r.target.name)) {
                    votes.merge(r.target, 1, Integer::sum);
                }
            }
            Uc keeper = same.get(0);
            for (Uc c : same) if (votes.getOrDefault(c, 0) > votes.getOrDefault(keeper, 0)) keeper = c;
            int n = 2;
            StringBuilder names = new StringBuilder();
            for (Uc c : same) {
                if (c != keeper) c.uniqueId = c.writtenId + "~" + n++;
                names.append(names.length() == 0 ? "" : "; ").append(c.uniqueId).append(" = '").append(c.name).append("'");
            }
            flag("ID_DOPPIO", keeper.writtenId, "l'id '" + keeper.writtenId + "' è scritto per " + same.size() + " use case diversi. Nel modello: " + names + ".");
        }
    }

    /**
     * true se il testo scrive l'id (senza spazi) o il nome esatto dello use case. L'id vale anche scritto senza gli zeri iniziali dei numeri
     * (Albergate: "UC-SOG-4" per UC-SOG-04 nella Entry Condition di Checkout), come equiparava il chunker fino alla v9.4; in quel caso si segnala.
     */
    private boolean namesUseCase(String text, Uc u) {
        String k = idKey(u.writtenId);
        if ((!k.isEmpty() && idKey(text).contains(k)) || writesName(text, u.name)) return true;
        boolean loose = writesIdWithoutZeros(idKey(text), k);
        if (loose) {
            flag("ID_SCRITTO_DIVERSAMENTE", u.writtenId, "il documento scrive l'id '" + u.writtenId + "' anche senza gli zeri iniziali ('" + abbreviate(text, 80) + "').");
        }
        return loose;
    }

    /**
     * true se il testo compatto ({@link #idKey}) scrive l'id {@code idKey} a meno degli zeri iniziali dei numeri ("UC-SOG-4" per UC-SOG-04), senza
     * cifre o un livello numerico in piu' subito dopo ("UC-SOG-41", "UC-SOG-4.1" non valgono). Comune alla verifica e all'avvio del passo 2c.
     */
    static boolean writesIdWithoutZeros(String compactText, String idKey) {
        String lk = noLeadingZeros(idKey);
        if (lk.isEmpty()) return false;
        return Pattern.compile(Pattern.quote(lk) + "(?![0-9]|\\.[0-9])").matcher(noLeadingZeros(compactText)).find();
    }

    /** Toglie gli zeri iniziali dei numeri che seguono un carattere non numerico ("UC-SOG-04" -> "UC-SOG-4"). */
    private static String noLeadingZeros(String k) {
        return k.replaceAll("(?<![0-9])0+(?=[0-9])", "");
    }

    /** true se il testo scrive l'id dello use case, anche senza gli zeri iniziali; nessuna segnalazione. */
    private static boolean writesId(String text, Uc u) {
        String k = idKey(u.writtenId);
        String t = idKey(text);
        return !k.isEmpty() && (t.contains(k) || writesIdWithoutZeros(t, k));
    }

    /**
     * Lo use case di cui la voce e' il nome, a meno del passo ("Step No. 3 -") e degli articoli: "Insert new customer" = "Insert a new
     * customer". null se nessuno o piu' d'uno. Scelta di progetto: gli articoli non distinguono due use case, ogni altra parola si'.
     */
    private static Uc entryUseCase(String entry, List<Uc> ucs, Uc base) {
        String t = entryKey(entry);
        Uc hit = null;
        for (Uc c : ucs) {
            if (c == base || t.isEmpty() || !t.equals(entryKey(c.name))) continue;
            if (hit != null) return null;
            hit = c;
        }
        return hit;
    }

    /** true se la Entry Condition dello use case indicato dall'LLM scrive l'id o il nome di {@code base}. */
    private static boolean startsAfter(String id, String name, Uc base, List<Uc> ucs) {
        for (Uc c : ucs) {
            if (c == base || c.p2 == null || !(id.isEmpty() ? nameKey(c.name).equals(nameKey(name)) : idKey(c.writtenId).equals(idKey(id)))) continue;
            String entry = str(c.p2.get("entry_condition"));
            if (writesId(entry, base) || writesName(entry, base.name)) return true;
        }
        return false;
    }

    /** Il nome in una voce: senza passo ("Step No. 3 -", "4."), maiuscole, punteggiatura e articoli. */
    private static String entryKey(String s) {
        return (" " + nameKey(StepLabel.withoutStep(s).replaceFirst("^\\d+(?:\\.\\d+)*[.)]\\s+", "")).replaceAll("[^\\p{L}\\p{N}]+", " ") + " ").replaceAll(" (?:a|an|the)(?= )", "").trim();
    }

    /** true se il testo scrive il nome esatto (forma normalizzata, senza maiuscole e punteggiatura) dello use case. */
    private static boolean writesName(String text, String name) {
        String t = " " + nameKey(text).replaceAll("[^\\p{L}\\p{N}]+", " ") + " ";
        String n = nameKey(name).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return !n.isEmpty() && t.contains(" " + n + " ");
    }

    /** U2 sulla gerarchia dei titoli dell'LLM, con la regola che {@code UseCaseChunker.assignFunctionalAreas} applicava fino alla v9.4. */
    private void assignAreas(List<Uc> ucs) {
        int maxDepth = 0;
        for (Uc u : ucs) maxDepth = Math.max(maxDepth, u.groups.size());
        boolean hasSubsystemLevel = maxDepth >= 2;
        for (Uc u : ucs) {
            Heading area = null;
            if (u.groups.isEmpty()) {
                area = null;
            } else if (!hasSubsystemLevel) {
                area = u.groups.get(0);
            } else {
                u.subsystem = u.groups.get(0).line;
                if (u.groups.size() >= 2) {
                    area = u.groups.get(1);
                } else if (u.own != null) {
                    area = u.own;
                    u.ownIsArea = true;
                }
            }
            if (area != null) {
                u.areaRef = area.code.isEmpty() ? null : area.code;
                u.areaName = area.name.isEmpty() ? area.line : area.name;
            }
            // uno use case con titolo proprio che e' anche il titolo di gruppo di altri use case apre un'area (Book a room)
            if (u.own != null) {
                for (Uc o : ucs) {
                    for (Heading g : o.groups) if (o != u && g.start == u.own.start) u.opensArea = true;
                }
            }
            // P-10.1.33: l'LLM da' quel titolo ora allo use case, ora solo alle sezioni; il nome uguale a quello della sezione dice la stessa cosa
            if (u.areaName != null && nameKey(u.areaName).equals(nameKey(u.name))) u.opensArea = true;
        }
    }

    private void readActors(TextAnchor a, Uc u, ActorCatalog catalog) {
        for (String kind : new String[]{"primary_actors", "supporting_actors"}) {
            for (Object o : list(u.p2.get(kind))) {
                // il nome senza le spiegazioni fra parentesi, come chiede il prompt (P2A, punto 3): la parentesi la legge la cella (U4).
                // Batteria della fase 2, Albergate run 2: "Operator (hotel Operator or Agency Operator)" diventava un attore
                String name = str(o).replaceFirst("\\s*\\(.*$", "").trim();
                if (NA.contains(name.toLowerCase(Locale.ROOT))) continue;
                TextAnchor.Match m = findCellStart(a, name, u.segStart, u.segEnd);
                if (m == null) {
                    flag("PROVA_NON_TROVATA", label(u), "attore '" + name + "' non scritto nel testo dello use case: escluso.");
                    continue;
                }
                // U4 (forme sintattiche forti): se nel documento il nome e' seguito da una parentesi nella stessa cella ("Operator (Hotel operator or
                // Agency operator)"), la cella intera si legge con le forme di ActorCatalog, come faceva il chunker fino alla v9.4; l'LLM riporta
                // il nome senza le spiegazioni fra parentesi (P2A, punto 3)
                catalog.noteCell(actorCell(a, m));
                String c = catalog.canonical(m.text);
                if (c == null) continue;
                List<String> target = kind.startsWith("primary") ? u.primary : u.supporting;
                if (!target.contains(c)) target.add(c);
            }
        }
    }

    /** Prima occorrenza che apre una cella (dopo un TAB o a inizio riga), altrimenti la prima occorrenza: il nome nella riga degli attori, non nella descrizione. */
    private static TextAnchor.Match findCellStart(TextAnchor a, String name, int from, int to) {
        TextAnchor.Match first = null;
        int pos = from;
        while (pos < to) {
            TextAnchor.Match m = a.find(name, pos, to, true, false);
            if (m == null) break;
            if (first == null) first = m;
            String before = a.substring(a.lineStart(m.start), m.start);
            int tab = before.lastIndexOf('\t');
            if (before.substring(tab + 1).trim().isEmpty()) return m;
            pos = m.start + 1;
        }
        return first;
    }

    /** La cella del documento che contiene il nome dell'attore: dal nome alla fine della cella (TAB o fine riga), se continua con una parentesi. */
    private static String actorCell(TextAnchor a, TextAnchor.Match m) {
        int end = a.lineEnd(m.start);
        int tab = a.text().indexOf('\t', m.end);
        if (tab >= 0 && tab < end) end = tab;
        String rest = a.substring(m.end, end);
        return rest.trim().startsWith("(") ? a.substring(m.start, end).trim() : m.text;
    }

    /**
     * Generalizzazioni fra attori proposte dall'LLM (dopo che TUTTE le celle degli attori sono state lette): entrano se la prova nomina entrambi,
     * se ciascuno e' un solo attore (non "A or B") e se il verso non contraddice quello che le forme sintattiche di U4 leggono nel documento.
     * Batteria della fase 2 (Albergate, run 1): dalla cella "Operator (Hotel operator or Agency operator)" l'LLM proponeva Operator figlio di
     * Hotel operator, e "Hotel operator or Agency operator" come genitore.
     */
    private void readActorGeneralizations(TextAnchor a, Uc u, ActorCatalog catalog) {
        for (Map<String, Object> g : maps(u.p2.get("actor_generalizations"))) {
            String child = str(g.get("child")).trim(), parent = str(g.get("parent")).trim(), ev = str(g.get("evidence"));
            TextAnchor.Match em = a.find(ev, u.segStart, u.segEnd, true, false);
            String evN = TextAnchor.lower(TextAnchor.normalize(em == null ? "" : em.text));
            if (em == null || child.isEmpty() || parent.isEmpty() || !evN.contains(TextAnchor.lower(TextAnchor.normalize(child)))
                    || !evN.contains(TextAnchor.lower(TextAnchor.normalize(parent)))) {
                flag("PROVA_NON_TROVATA", label(u), "generalizzazione fra attori '" + child + "' -> '" + parent + "' senza prova che nomini entrambi: esclusa.");
                continue;
            }
            TextAnchor.Match cm = a.find(child, em.start, em.end, true, false);
            TextAnchor.Match pm = a.find(parent, em.start, em.end, true, false);
            if (catalog.resolveCell(cm.text).size() > 1 || catalog.resolveCell(pm.text).size() > 1) {
                flag("GENERALIZZAZIONE_ESCLUSA", label(u), "generalizzazione '" + child + "' -> '" + parent + "': uno dei due e' un elenco di attori, "
                        + "non un attore: esclusa.");
                continue;
            }
            if (catalog.isAncestor(cm.text, pm.text)) {
                flag("GENERALIZZAZIONE_ESCLUSA", label(u), "generalizzazione '" + child + "' -> '" + parent + "' in verso opposto a quello che il "
                        + "documento dichiara ('" + abbreviate(em.text, 80) + "', forme di U4): esclusa.");
                continue;
            }
            if (catalog.addSpecialization(cm.text, pm.text)) {
                relations.add(new StructureResult.Relation("actor-generalization", catalog.canonical(cm.text), catalog.canonical(pm.text), "", em.text, label(u)));
            }
        }
    }

    private void readMeta(TextAnchor a, Uc u) {
        u.description = quoted(a, u, str(u.p2.get("description")), "descrizione");
        u.entryCondition = quoted(a, u, str(u.p2.get("entry_condition")), "Entry Condition");
        if (Boolean.TRUE.equals(u.p2.get("abstract"))) {
            String ev = str(u.p2.get("abstract_evidence"));
            if (a.find(ev, u.segStart, u.segEnd, true, false) != null) u.abstractDeclared = true;
            else flag("PROVA_NON_TROVATA", label(u), "dichiarato astratto senza prova nel testo ('" + abbreviate(ev, 60) + "'): non astratto.");
        }
    }

    private String quoted(TextAnchor a, Uc u, String q, String what) {
        if (q == null || q.trim().isEmpty() || NA.contains(q.trim().toLowerCase(Locale.ROOT))) return null;
        TextAnchor.Match m = a.find(q, u.segStart, u.segEnd, true, false);
        if (m == null) {
            flag("PROVA_NON_TROVATA", label(u), what + " '" + abbreviate(q, 80) + "' non scritta nel testo: esclusa.");
            return null;
        }
        return m.text.replaceAll("\\s*\\R\\s*", " ").trim();
    }

    /** Lettura verificata delle righe di uno use case (S4), non ancora applicata: righe, posizioni, segnalazioni e tratti non coperti. */
    static final class FlowRead {
        final List<String> lines = new ArrayList<>();
        /** {inizio, fine, 1 se nel flusso principale}. */
        final List<int[]> spans = new ArrayList<>();
        /** Intestazione del flusso di ogni riga di {@link #spans}. */
        final List<String> headers = new ArrayList<>();
        final List<String[]> notes = new ArrayList<>();
        /** Tratti del documento che nessuna riga riporta (testo non coperto, righe numerate omesse in coda). */
        final List<String> gaps = new ArrayList<>();
        int gapChars;
        int notFound;

        void note(String code, String message) {
            for (String[] n : notes) if (n[0].equals(code) && n[1].equals(message)) return;
            notes.add(new String[]{code, message});
        }
    }

    /** Righe dello scenario (S4): ogni riga ancorata al testo; intestazioni e righe nel formato che {@link UseCaseChunk#parseRows} legge. */
    private FlowRead readFlowsFrom(TextAnchor a, Uc u, Map<String, Object> p2b) {
        FlowRead fr = new FlowRead();
        int cursor = u.segStart;
        List<int[]> covered = new ArrayList<>();
        Set<String> badLabels = new LinkedHashSet<>(), badActors = new LinkedHashSet<>();
        String prevHeader = null, prevKind = null;
        for (Map<String, Object> f : maps(p2b.get("flows"))) {
            int flowFrom = cursor;
            String kind = str(f.get("kind"));
            String title = str(f.get("title")).trim();
            TextAnchor.Match tm = title.isEmpty() ? null : findAtLineStart(a, title, cursor, u.segEnd);
            if (tm == null && !title.isEmpty()) tm = findAtLineStart(a, title, u.segStart, u.segEnd);
            String docTitle = tm == null ? title : clean(tm.text);
            if (tm != null) {
                covered.add(new int[]{tm.start, tm.end});
                if (tm.start >= cursor) cursor = tm.end;
            } else if (!title.isEmpty()) {
                fr.note("PROVA_NON_TROVATA", "titolo del flusso '" + abbreviate(title, 60) + "' non scritto nel testo.");
            }
            List<Map<String, Object>> rowsRaw = maps(f.get("rows"));
            boolean anyRow = false;
            for (Map<String, Object> row : rowsRaw) if (!str(row.get("text")).trim().isEmpty()) anyRow = true;
            if (!anyRow) continue;
            int headerIdx = fr.lines.size();
            fr.lines.add(null);
            int firstRowStart = -1;
            int flowSpans = fr.spans.size();
            for (Map<String, Object> row : rowsRaw) {
                String text = str(row.get("text"));
                if (text.trim().isEmpty()) continue;
                TextAnchor.Match m = a.find(text, cursor, u.segEnd, false, false);
                if (m == null) m = a.find(text, cursor, u.segEnd, true, false);
                if (m == null) {
                    m = a.find(text, u.segStart, u.segEnd, true, false);
                    if (m != null) fr.note("ORDINE", "riga '" + abbreviate(text, 60) + "' fuori dall'ordine del documento.");
                }
                if (m == null) {
                    fr.note("RIGA_NON_TROVATA", "riga '" + abbreviate(text, 80) + "' non scritta nel testo: esclusa.");
                    fr.notFound++;
                    continue;
                }
                m = a.extendToLineEndIfPunctuation(m);
                if (firstRowStart < 0) firstRowStart = m.start;
                if (m.end > cursor) cursor = m.end;
                int ls = a.lineStart(m.start);
                String prefix = a.substring(ls, m.start);
                // celle della riga prima del testo (separate da TAB): la prima puo' essere l'etichetta, un'altra l'attore
                List<String> cells = new ArrayList<>();
                for (String c : prefix.split("\t")) if (!c.trim().isEmpty()) cells.add(c.trim());
                String lbl = str(row.get("label")).trim().replaceAll("[.)]+$", "");
                String actor = str(row.get("actor")).trim();
                boolean labelOk = !lbl.isEmpty() && !cells.isEmpty() && nameKey(cells.get(0).replaceAll("[.)]+$", "")).equals(nameKey(lbl));
                if (lbl.isEmpty() && !cells.isEmpty() && LABEL.matcher(cells.get(0).replaceAll("[.)]+$", "")).matches()) {
                    // v10.0 (fase 2): l'LLM ha ritrovato la riga ma non ne ha dato l'etichetta (per esempio l'ha scritta come titolo del flusso,
                    // Albergate: "5.a1"); l'etichetta e' la prima cella della STESSA riga del documento, nella forma di un'etichetta di passo
                    lbl = cells.get(0).replaceAll("[.)]+$", "");
                    labelOk = true;
                    fr.note("ETICHETTA_DAL_DOCUMENTO", "etichetta '" + lbl + "' presa dalla cella della riga del documento (l'LLM non la riporta).");
                }
                String docActor = null;
                if (!actor.isEmpty()) {
                    for (int ci = labelOk ? 1 : 0; ci < cells.size(); ci++) {
                        if (nameKey(cells.get(ci)).equals(nameKey(actor))) docActor = cells.get(ci);
                    }
                }
                boolean actorOk = docActor != null;
                if (!lbl.isEmpty() && !labelOk) {
                    badLabels.add(lbl);
                    lbl = "";
                }
                if (!actor.isEmpty() && !actorOk) badActors.add(actor);
                covered.add(new int[]{labelOk || actorOk ? ls : m.start, m.end});
                fr.spans.add(new int[]{m.start, m.end, "main".equals(kind) ? 1 : 0});
                String rowText = m.text.replaceAll("\\s*\\R\\s*", " ").replace('\t', ' ').trim();
                if (!lbl.isEmpty() && LABEL.matcher(lbl).matches()) {
                    fr.lines.add(docActor == null ? lbl + ". " + rowText : lbl + "\t" + docActor.replace('\t', ' ') + "\t" + rowText);
                } else {
                    if (!lbl.isEmpty()) fr.note("RIGA_SENZA_ETICHETTA_NUMERICA", "etichetta '" + lbl + "' fuori dal formato numerico: riga senza etichetta.");
                    if (docActor != null) fr.note("ETICHETTA_O_ATTORE", "attore '" + docActor + "' della riga '" + abbreviate(rowText, 40) + "' perso: la riga non ha etichetta numerica.");
                    fr.lines.add("- " + rowText);
                }
            }
            if (firstRowStart < 0) {
                fr.lines.remove(headerIdx);
                continue;
            }
            String h = headerFromDocument(a, docTitle, kind, Math.min(flowFrom, firstRowStart), firstRowStart);
            boolean recognized = !h.isEmpty() && UseCaseChunk.SECTION_HEADER.matcher(h).matches();
            // un flusso dello stesso tipo senza intestazione propria nel documento (l'LLM ha diviso le eccezioni riga per riga) continua la sezione precedente
            if (!recognized && prevHeader != null && kind.equals(prevKind)) h = prevHeader;
            String header = sectionHeader(h, kind, fr);
            fr.lines.set(headerIdx, header);
            for (int s = flowSpans; s < fr.spans.size(); s++) fr.headers.add(header);
            prevHeader = header;
            prevKind = kind;
        }
        if (!badLabels.isEmpty()) fr.note("ETICHETTA_O_ATTORE", badLabels.size() + " etichette non scritte come cella della riga, tolte: " + badLabels + ".");
        if (!badActors.isEmpty()) fr.note("ETICHETTA_O_ATTORE", "attori non scritti in una colonna della riga, tolti dalle righe: " + badActors + ".");
        reportUncovered(a, u, covered, fr);
        return fr;
    }

    /** Titolo di un flusso: prima un'occorrenza su riga intera o a inizio riga, poi qualunque. */
    private static TextAnchor.Match findAtLineStart(TextAnchor a, String title, int from, int to) {
        int pos = from;
        TextAnchor.Match first = null;
        while (pos < to) {
            TextAnchor.Match m = a.find(title, pos, to, true, true);
            if (m == null) break;
            if (first == null) first = m;
            if (a.isWholeLine(m) || a.substring(a.lineStart(m.start), m.start).replace("#", "").trim().isEmpty()) return m;
            pos = m.start + 1;
        }
        return first;
    }

    /**
     * Titolo del flusso da usare: quello dell'LLM se la misura lo riconosce come intestazione del tipo giusto; altrimenti l'ultima riga del documento
     * prima della prima riga del flusso che {@link UseCaseChunk#SECTION_HEADER} riconosce con lo stesso tipo (es. "Exceptions" quando l'LLM ha
     * intitolato il flusso con l'etichetta "5.a1"); altrimenti quello dell'LLM.
     */
    private static String headerFromDocument(TextAnchor a, String title, String kind, int from, int firstRow) {
        boolean wantMain = "main".equals(kind);
        if (!title.isEmpty() && UseCaseChunk.SECTION_HEADER.matcher(title).matches()
                && title.toLowerCase(Locale.ROOT).matches("^(?:main|basic|normal).*") == wantMain) return title;
        String found = null;
        int pos = a.lineStart(Math.max(0, from));
        while (pos < firstRow) {
            int end = a.lineEnd(pos);
            String line = a.substring(pos, end).trim();
            if (!line.isEmpty() && UseCaseChunk.SECTION_HEADER.matcher(line).matches()
                    && line.toLowerCase(Locale.ROOT).matches("^(?:main|basic|normal).*") == wantMain) found = clean(line);
            pos = end + 1;
        }
        return found != null ? found : title;
    }

    /** Intestazione di sezione: quella del documento se {@code UseCaseChunk} la riconosce con lo stesso tipo, altrimenti la forma canonica. */
    private static String sectionHeader(String title, String kind, FlowRead fr) {
        boolean wantMain = "main".equals(kind);
        if (!title.isEmpty() && UseCaseChunk.SECTION_HEADER.matcher(title).matches()) {
            boolean isMain = title.toLowerCase(Locale.ROOT).matches("^(?:main|basic|normal).*");
            if (isMain == wantMain) return title;
        }
        String canonical = wantMain ? "MAIN SCENARIO"
                : ("exception".equals(kind) ? (title.isEmpty() ? "Exceptions" : "Exceptions: " + title)
                : (title.isEmpty() ? "Alternative flow" : "Alternative flow: " + title));
        if (!wantMain || !title.isEmpty()) {
            fr.note("INTESTAZIONE_ADATTATA", "titolo del flusso '" + title + "' (" + kind + ") scritto come '" + canonical + "' per la misura.");
        }
        return canonical;
    }

    private void reportUncovered(TextAnchor a, Uc u, List<int[]> covered, FlowRead fr) {
        if (covered.isEmpty()) return;
        covered.sort((x, y) -> Integer.compare(x[0], y[0]));
        int from = a.lineStart(covered.get(0)[0]);
        int to = 0;
        for (int[] c : covered) to = Math.max(to, c[1]);
        to = Math.min(u.segEnd, a.lineEnd(to));            // fino a fine riga: una frase persa in coda a un paragrafo in prosa si vede
        boolean[] cov = new boolean[Math.max(0, to - from)];
        for (int[] c : covered) for (int i = Math.max(c[0], from); i < Math.min(c[1], to); i++) cov[i - from] = true;
        StringBuilder gap = new StringBuilder();
        for (int i = 0; i <= cov.length; i++) {
            char ch = i < cov.length ? a.text().charAt(from + i) : '\n';
            boolean end = i == cov.length || cov[i] || ch == '\n' || ch == '\r';
            if (!end) {
                gap.append(ch);
                continue;
            }
            String g = gap.toString().trim();
            int chars = g.replaceAll("\\s", "").length();
            if (chars >= opt.uncoveredMinChars) {
                fr.note("TESTO_NON_COPERTO", "testo dello scenario che nessun passo riporta: '" + abbreviate(g, 100) + "'.");
                fr.gaps.add(g);
                fr.gapChars += chars;
            }
            gap.setLength(0);
        }
        // dopo l'ultima riga trovata: righe numerate del documento (forma che la misura riconosce, UseCaseChunk.STEP_ROW) che nessuna riga riporta
        int pos = to;
        while (pos < u.segEnd) {
            int end = Math.min(u.segEnd, a.lineEnd(pos));
            String line = a.substring(pos, end);
            if (UseCaseChunk.STEP_ROW.matcher(line).matches() && !line.trim().startsWith("#")) {
                fr.note("RIGA_NUMERATA_NON_RIPORTATA", "riga numerata dello scenario che nessun passo riporta: '" + abbreviate(line, 100) + "'.");
                fr.gaps.add(line.trim());
                fr.gapChars += line.replaceAll("\\s", "").length();
            }
            pos = end + 1;
        }
    }

    /** Intestazione del flusso alternativo o dell'eccezione in cui sta la prova del riferimento; null se la prova sta nel flusso principale o fuori dalle righe. */
    private static String conditionalHeader(RawRef r) {
        if (r.evidenceStart < 0) return null;
        String header = null;
        List<int[]> spans = r.statedIn.rowSpans;
        for (int s = 0; s < spans.size(); s++) {
            int[] sp = spans.get(s);
            if (r.evidenceStart >= sp[1] || r.evidenceEnd <= sp[0]) continue;
            if (sp[2] == 1) return null;
            if (header == null) header = s < r.statedIn.rowHeaders.size() ? r.statedIn.rowHeaders.get(s) : "";
        }
        return header;
    }

    private boolean isFragment(Uc c, List<Uc> ucs, Map<Uc, LinkedHashSet<Uc>> includes) {
        for (Uc caller : ucs) {
            if (caller == c || !Objects.equals(caller.areaKey(), c.areaKey())) continue;
            if (includes.getOrDefault(caller, new LinkedHashSet<>()).contains(c)) return true;
        }
        return false;
    }

    private static boolean linked(Map<Uc, LinkedHashSet<Uc>> includes, Uc x, Uc y) {
        return includes.getOrDefault(x, new LinkedHashSet<>()).contains(y) || includes.getOrDefault(y, new LinkedHashSet<>()).contains(x);
    }

    private void reportCycles(List<Uc> ucs, Map<Uc, LinkedHashSet<Uc>> includes) {
        Set<String> reported = new HashSet<>();
        for (Uc start : ucs) {
            List<Uc> path = new ArrayList<>();
            findCycle(start, start, includes, path, new HashSet<>(), reported);
        }
    }

    private void findCycle(Uc start, Uc cur, Map<Uc, LinkedHashSet<Uc>> includes, List<Uc> path, Set<Uc> seen, Set<String> reported) {
        path.add(cur);
        seen.add(cur);
        for (Uc next : includes.getOrDefault(cur, new LinkedHashSet<>())) {
            if (next == start) {
                List<String> ids = new ArrayList<>();
                for (Uc p : path) ids.add(p.uniqueId);
                List<String> key = new ArrayList<>(ids);
                Collections.sort(key);
                if (reported.add(String.join(",", key))) {
                    flag("CICLO_INCLUDE", start.uniqueId, "inclusione circolare: " + String.join(" -> ", ids) + " -> " + start.uniqueId + ".");
                }
            } else if (!seen.contains(next)) {
                findCycle(start, next, includes, path, seen, reported);
            }
        }
        path.remove(path.size() - 1);
    }

    private void exclude(StructureResult.Relation rel, String code, String why) {
        rel.inModel = false;
        rel.reason = why;
        flag(code, rel.from, rel.sentence() + ", non nel modello: " + why + " ('" + abbreviate(rel.evidence, 80) + "').");
    }

    // ------------------------------------------------------------------ utilita'

    private static String label(Uc u) {
        return u.uniqueId != null ? u.uniqueId : (u.writtenId != null ? u.writtenId : (u.llmId.isEmpty() ? u.llmName : u.llmId));
    }

    private static String kindName(String kind) {
        switch (kind) {
            case "include": return "include";
            case "ext-point": return "extension point";
            case "extends": return "extend";
            default: return "generalizzazione";
        }
    }

    /** Chiave degli id: forma normalizzata, maiuscole, senza spazi. */
    static String idKey(String id) {
        return TextAnchor.normalize(id).toUpperCase(Locale.ROOT).replace(" ", "");
    }

    /** Chiave dei nomi: forma normalizzata, minuscole, senza punteggiatura finale. Nessun sinonimo, plurale o articolo (P-9.4.8). */
    static String nameKey(String s) {
        return TextAnchor.lower(TextAnchor.normalize(s)).replaceAll("[.:;,]+$", "").trim();
    }

    private static String stripMarks(String s) {
        return s == null ? "" : s.replaceFirst("^\\s*#{1,6}\\s+", "").trim();
    }

    private static String clean(String s) {
        return s == null ? null : s.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim().replaceAll("[.:]+$", "").trim();
    }

    static String abbreviate(String s, int n) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > n ? t.substring(0, n) + "..." : t;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return o instanceof List ? (List<Object>) o : Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object x : list(o)) if (x instanceof Map) out.add((Map<String, Object>) x);
        return out;
    }
}
