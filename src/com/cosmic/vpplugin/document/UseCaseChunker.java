package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Smart Chunking: trasforma il testo estratto da un documento di requisiti in una lista di
 * {@link UseCaseChunk}, uno per Use Case, ciascuno con il suo ID/nome ORIGINALE.
 *
 * Sostituisce il vecchio taglio "brutale" ogni 5000 caratteri (che spezzava gli use case a meta' e
 * faceva perdere gli ID). Strategia a cascata, dalla piu' precisa alla piu' generica:
 *
 *  1. TITOLI + TABELLE (output di {@link DocxDocumentParser}): ogni titolo ('#', '##', '###') il cui
 *     contenuto include "MAIN SCENARIO" e' uno use case. ID e nome dalla riga "ID UC-XXX-NN&lt;TAB&gt;Nome"
 *     della tabella (altrimenti dal titolo "F-XXX-NN: Nome"); attori dalla riga "Primary actor";
 *     sottosistema = titolo di livello piu' alto che lo contiene.
 *  2. REGEX SUI TITOLI (testo piatto, es. PDF/TXT): righe come "ID UC-..", "UC-GES-01.1: Nome",
 *     "Use Case 3: Nome", "F-GES-01.1: Nome" aprono un blocco; il blocco e' uno use case se contiene
 *     "MAIN SCENARIO".
 *  3. SPLIT SU "MAIN SCENARIO": ogni intestazione di scenario apre un use case; nome = riga precedente.
 *  4. ULTIMA RISORSA, SEGNALATA: blocchi per dimensione (ID "BLOCK-001"): si usa solo se il documento
 *     non contiene alcuna struttura riconoscibile, e viene riportato nei warning.
 *
 * Gli ID duplicati vengono resi univoci ("UC-1", "UC-1~2"), cosi' nessuno use case ne sovrascrive un altro.
 *
 * <h3>v5.0 - Gerarchia del documento: sottosistema -> area funzionale -> use case</h3>
 * Un documento ben strutturato (ALBERGATE) ha tre livelli di titolo:
 * <pre>
 *   # PRE - Booking                              sottosistema   (UseCaseChunk.subsystem)
 *   ## F-PRE-04: Commissioned rooms management   AREA FUNZIONALE (UseCaseChunk.functionalArea*)
 *   ### F-PRE-04.5: Add commissioned room        use case
 * </pre>
 * L'area e' il raggruppamento GENITORE dello use case. Regole (strategia 1, titoli + tabelle):
 * <ul>
 *   <li>se i titoli degli use case hanno almeno DUE livelli di raggruppamento sopra di loro, il piu' alto e' il
 *       sottosistema e il successivo e' l'area;</li>
 *   <li>uno use case che e' esso stesso al livello dell'area (es. {@code F-SOG-03: Telephone bill} sotto il solo
 *       sottosistema) e' l'unico use case della propria area; lo stesso vale per un titolo che e' use case E
 *       contenitore di altri ({@code F-PRE-00: Book a room} con i suoi F-PRE-01/02): l'area e' quel titolo;</li>
 *   <li>se esiste UN SOLO livello di raggruppamento, quello e' l'area e non c'e' sottosistema;</li>
 *   <li>nessun raggruppamento (testo piatto, strategie 2-4): area null; il modello usa l'area di default.</li>
 * </ul>
 * Un titolo d'area puo' avere piu' codici ("F-PRE-07, 05, 06: Reservation Management") e una numerazione
 * letterale davanti ("2.4 F-PRE-04: ..."): entrambi sono gestiti da {@link #parseAreaTitle}.
 */
public final class UseCaseChunker {

    private UseCaseChunker() { }

    // ------------------------------------------------------------------ regex
    private static final String UC_ID = "UC[-_]?[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*";
    private static final String REF_ID = "F[-_][A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*";

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*$");
    private static final Pattern SCENARIO_HEADER = Pattern.compile(
            "(?i)^\\s*(?:main\\s+(?:success\\s+)?scenario|basic\\s+flow|main\\s+flow|normal\\s+(?:flow|scenario))\\b[\\s:.]*$");
    /** "ID UC-GES-01.1<TAB>Search for rooms" oppure "ID<TAB>UC-GES-01.1<TAB>Search for rooms". */
    private static final Pattern ID_ROW = Pattern.compile("(?i)^\\s*ID\\b[\\s:|]*(" + UC_ID + ")(?:\\t+(.+?))?\\s*$");
    private static final Pattern PRIMARY_ACTOR = Pattern.compile("(?i)^\\s*(?:primary\\s+actors?|attore(?:\\s+principale)?|attori)\\b[\\s:|]+([^\\t]+).*$");
    private static final Pattern TITLE_WITH_REF = Pattern.compile("^\\s*(" + REF_ID + "|" + UC_ID + ")\\s*[:\\-–—]\\s*(.+?)\\s*$");
    private static final Pattern TITLE_UC_NUMBER = Pattern.compile(
            "(?i)^\\s*use\\s*case\\s*#?\\s*(\\d+[A-Za-z]?(?:\\.\\d+)*)\\s*[:\\-–—.)]\\s*(.+?)\\s*$");
    private static final Pattern TITLE_UC_ID = Pattern.compile(
            "(?i)^\\s*(?:use\\s*case\\s+)?(" + UC_ID + ")(?:\\s*[:\\-–—.)]\\s+|\\s+)(.+?)\\s*$");
    private static final Pattern INCLUDE_REF = Pattern.compile("(?i)\\binclude[sd]?\\s+(?:the\\s+)?(?:use\\s+case\\s+)?(" + UC_ID + ")");
    /**
     * v8.3 - Richiamo esplicito del comportamento di un altro use case dentro un passo: "... and executes the main scenario of UC-GES-03.2"
     * (UC-PRE-02, passo 6). E' un {@code <<include>>} [OMG UML 2.5.1 par. 18.1.3: il comportamento dell'incluso si inserisce in quello
     * dell'includente]; il ground truth (FP23) ne conta i movimenti al punto del richiamo. Solo nelle righe dello scenario, mai nella Entry
     * Condition ("is executing the main scenario of ..." descrive il contesto, non un richiamo).
     */
    private static final Pattern EXECUTES_REF = Pattern.compile(
            "(?i)\\bexecutes?\\s+the\\s+main\\s+scenario\\s+of\\s+(?:use\\s+case\\s+)?(" + UC_ID + ")");
    /**
     * v8.3 - Entry Condition nella forma conclusa: "The main scenario of UC-X has been (successfully) executed". Dichiara che lo use case si
     * avvia dopo il flusso principale di UC-X, cioe' da un extension point di UC-X: e' la seconda dichiarazione di {@code <<extend>>} del
     * documento, per ID (la prima e' la voce "Extension points" del base, per nome).
     */
    private static final Pattern COMPLETED_PREDECESSOR = Pattern.compile(
            "(?i)\\bmain\\s+scenario\\s+of\\s+(" + UC_ID + ")\\s+has\\s+been\\s+(?:[a-z]+\\s+)?executed\\b");
    /** Titolo d'area: uno o piu' codici ("F-PRE-07, 05, 06") + separatore + nome. */
    private static final Pattern AREA_TITLE = Pattern.compile(
            "^\\s*(" + REF_ID + "(?:\\s*,\\s*[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*)*)\\s*[:\\-\\u2013\\u2014]\\s*(.+?)\\s*$");
    /** Numerazione letterale davanti al titolo ("2.4 F-PRE-04: ..."): solo la forma a piu' livelli, o un numero seguito da un codice F-. */
    private static final Pattern HEADING_NUMBERING = Pattern.compile("^(?:\\d+(?:\\.\\d+)+[.)]?\\s+|\\d+[.)]?\\s+(?=F[-_]))");
    /** v6.0 - Riga della tabella "Extension points<TAB>Step No. 3 - Insert new room Step No. 6 - View room details". */
    private static final Pattern EXTENSION_ROW = Pattern.compile("(?i)^\\s*extension\\s+points?\\b[\\s:|]*(.*)$");
    /** Separa le voci attaccate sulla stessa riga: ogni "Step No. N" ne apre una nuova. */
    private static final Pattern EXTENSION_SPLIT = Pattern.compile("(?i)(?=\\bstep\\s+no\\.?\\s*\\d)");
    /** "Step No. 3 - Insert new room" -> gruppo 1 = "3", gruppo 2 = nome dello use case che estende. */
    private static final Pattern EXTENSION_ENTRY = Pattern.compile(
            "(?i)^step\\s+no\\.?\\s*(\\d+[a-z]?)\\s*[:\\-\\u2013\\u2014]\\s*(.+?)\\s*$");
    private static final Pattern TOC_LINE = Pattern.compile(".*(?:\\.{3,}|\\t)\\s*\\d+\\s*$");
    /** v7.0 - Righe della tabella dello use case che prima venivano ignorate: descrizione, Entry Condition, Generalization of. */
    private static final Pattern DESCRIPTION_ROW = Pattern.compile("(?i)^\\s*description\\b[\\s:|]+([^\\t|].*)$");
    private static final Pattern ENTRY_CONDITION_ROW = Pattern.compile("(?i)^\\s*entry\\s+conditions?\\b[\\s:|]+([^\\t|].*)$");
    private static final Pattern GENERALIZATION_ROW = Pattern.compile("(?i)^\\s*generali[sz]ation(?:\\s+of)?\\b[\\s:|]*(.*)$");
    private static final Pattern ABSTRACT_WORD = Pattern.compile("(?i)(?:\\babstract\\b|\\{\\s*abstract\\s*\\})");

    /**
     * v7.1 - Titolo della sezione degli attori ("Actors", "Functional users", "2.1 System actors", "Attori", ...). Un titolo con un codice
     * F-/UC- non e' mai la sezione degli attori; un titolo che raggruppa use case ("User management") nemmeno (vedi byHeadings).
     */
    private static final Pattern ACTORS_TITLE = Pattern.compile(
            "(?i)^(?:\\d+(?:\\.\\d+)*[.)]?\\s+)?(?:(?:the\\s+)?(?:list\\s+of\\s+(?:the\\s+)?)?"
                    + "(?:system\\s+|functional\\s+|user\\s+|primary\\s+|external\\s+|human\\s+)?(?:actors?|users?|roles?|stakeholders?)"
                    + "(?:\\s+(?:and|&)\\s+(?:actors?|users?|roles?|stakeholders?|permissions?|responsibilit(?:y|ies)))?"
                    + "(?:\\s+(?:list|description|catalog(?:ue)?|specification|classes|hierarchy|model|definition|overview|table))?"
                    + "|(?:attori|utenti|ruoli)(?:\\s+(?:del\\s+sistema|funzionali|e\\s+ruoli))?"
                    + "|actors?\\s+(?:of|in)\\s+the\\s+system)\\s*[:.]?$");
    /** v7.1 - Riga di testo piatto (non titolo '#') che da sola e' il titolo della sezione degli attori. */
    private static final int ACTORS_FLAT_MAX_LINES = 80;

    private static final int SIZE_FALLBACK_CHARS = 3500;

    // ------------------------------------------------------------------ API

    public static final class ChunkingResult {
        public final List<UseCaseChunk> chunks;
        /** Strategia usata: "heading+table", "title-regex", "scenario-header" o "size-fallback". */
        public final String strategy;
        public final List<String> warnings;
        /**
         * v7.1 - Titoli che il documento usa come SEZIONE/package (hanno altri use case sotto di se' e non dichiarano di essere astratti):
         * NON sono use case e non compaiono in {@link #chunks}.
         */
        public final List<SectionInfo> sections;
        /** v7.1 - Attori del documento: nomi canonici e gerarchia di specializzazione (mai null). */
        public final ActorCatalog actors;
        /**
         * v8.0 (G-4) - Scenari PROPRI delle sezioni (package) che hanno una tabella con uno scenario ("F-PRE-00: Book a room"): non sono use
         * case (non compaiono in {@link #chunks} e non diventano ovali), ma si misurano come processo funzionale con gli inclusi espansi.
         */
        public final List<UseCaseChunk.SectionScenario> sectionScenarios;

        ChunkingResult(List<UseCaseChunk> chunks, String strategy, List<String> warnings) {
            this(chunks, strategy, warnings, Collections.<SectionInfo>emptyList(), new ActorCatalog(),
                    Collections.<UseCaseChunk.SectionScenario>emptyList());
        }

        ChunkingResult(List<UseCaseChunk> chunks, String strategy, List<String> warnings,
                       List<SectionInfo> sections, ActorCatalog actors, List<UseCaseChunk.SectionScenario> sectionScenarios) {
            this.chunks = Collections.unmodifiableList(chunks);
            this.strategy = strategy;
            this.warnings = Collections.unmodifiableList(warnings);
            this.sections = Collections.unmodifiableList(sections);
            this.actors = actors == null ? new ActorCatalog() : actors;
            this.sectionScenarios = Collections.unmodifiableList(new ArrayList<>(sectionScenarios == null
                    ? Collections.<UseCaseChunk.SectionScenario>emptyList() : sectionScenarios));
        }
    }

    /** v7.1 - Un titolo del documento riconosciuto come sezione/package e non come use case (es. "F-PRE-00: Book a room"). */
    public static final class SectionInfo {
        public final String title;
        public final String ref;
        public final String name;
        public final String subsystem;
        public final int level;
        /** true se sotto il titolo c'era una tabella/scenario "da use case" (copiato dal documento): e' stato ignorato come use case. */
        public final boolean hadOwnScenario;

        SectionInfo(String title, String ref, String name, String subsystem, int level, boolean hadOwnScenario) {
            this.title = title;
            this.ref = ref;
            this.name = name;
            this.subsystem = subsystem;
            this.level = level;
            this.hadOwnScenario = hadOwnScenario;
        }

        @Override
        public String toString() {
            return "section[" + title + (hadOwnScenario ? ", con scenario proprio ignorato" : "") + "]";
        }
    }

    /** Raccolta, durante il parsing a titoli, di cio' che non e' use case: sezioni (package) e righe della sezione attori. */
    private static final class Structure {
        /** Dalla v8.3 resta sempre vuota: un titolo con scenario proprio e' uno use case (vedi byHeadings). */
        final List<RawBlock> sectionBlocks = new ArrayList<>();
        /**
         * v8.3 - Titoli che aprono un'area (hanno use case sotto) E sono essi stessi uno use case con tabella e scenario propri
         * ("F-PRE-00: Book a room", FP23 del ground truth). La loro cella "Primary actor" decide anche quali sottotipi di attore mostrare
         * nel diagramma dell'area.
         */
        final List<RawBlock> areaHeadingUseCases = new ArrayList<>();
        final List<SectionInfo> sections = new ArrayList<>();
        final List<String> actorLines = new ArrayList<>();
        /**
         * v7.3 - Testo "introduttivo" in cui possono comparire dichiarazioni esplicite di generalizzazione fra attori: il preambolo del
         * documento, i blocchi senza scenario (descrizioni di sottosistemi/aree) e la parte prima dello scenario delle sezioni (package).
         */
        final List<String> introLines = new ArrayList<>();
    }

    public static ChunkingResult chunk(String text) {
        List<String> lines = new ArrayList<>();
        for (String raw : text.split("\\R")) {
            String t = rtrim(raw);
            if (!t.trim().isEmpty()) {
                lines.add(t);
            }
        }
        List<String> warnings = new ArrayList<>();

        Structure structure = new Structure();
        List<RawBlock> blocks = byHeadings(lines, structure, warnings);
        String strategy = "heading+table";
        if (blocks.isEmpty()) {
            structure = new Structure();
            blocks = byTitleRegex(lines);
            strategy = "title-regex";
            structure.actorLines.addAll(extractActorsFlat(lines));
            structure.introLines.addAll(lines);       // v7.3: senza titoli non si distingue l'introduzione (forme forti + attori noti)
        }
        if (blocks.isEmpty()) {
            blocks = byScenarioHeader(lines);
            strategy = "scenario-header";
            structure.actorLines.addAll(extractActorsFlat(lines));
            structure.introLines.addAll(lines);
            if (!blocks.isEmpty()) {
                warnings.add("Titoli degli use case non riconosciuti: nome ricavato dalla riga che precede 'MAIN SCENARIO' "
                        + "e ID generati (UC-001, UC-002, ...).");
            }
        }
        if (blocks.isEmpty()) {
            blocks = bySize(lines);
            strategy = "size-fallback";
            warnings.add("ATTENZIONE: nessuna struttura di use case riconoscibile (ne' titoli ne' 'MAIN SCENARIO'). "
                    + "Il testo e' stato suddiviso per dimensione (BLOCK-001, ...): gli ID originali non sono recuperabili.");
        }
        ActorCatalog catalog = buildActorCatalog(blocks, structure, warnings);
        List<UseCaseChunk> chunks = finalizeBlocks(blocks, strategy, warnings, catalog);
        int withoutArea = 0;
        for (UseCaseChunk c : chunks) {
            if (c.functionalArea == null) {
                withoutArea++;
            }
        }
        if (withoutArea == chunks.size()) {
            warnings.add("Nessuna area funzionale riconosciuta (servono titoli a piu' livelli: sottosistema > area > use case): "
                    + "tutti gli use case finiscono nell'area '" + com.cosmic.vpplugin.model.CosmicJsonModel.DEFAULT_AREA_NAME + "'.");
        } else if (withoutArea > 0) {
            warnings.add(withoutArea + " use case senza area funzionale riconosciuta: finiscono nell'area '"
                    + com.cosmic.vpplugin.model.CosmicJsonModel.DEFAULT_AREA_NAME + "'.");
        }
        return new ChunkingResult(chunks, strategy, warnings, structure.sections, catalog, sectionScenarios(structure, catalog, chunks));
    }

    /**
     * v8.0 (G-4) - Gli scenari propri delle sezioni: per ogni blocco-sezione con "MAIN SCENARIO" si costruisce un chunk con lo stesso parsing
     * degli use case (tabella, include, attori), identificato dal codice della sezione ("F-PRE-00") e appartenente all'area che la sezione
     * stessa definisce. Solo se lo scenario richiama almeno uno use case del documento (altrimenti e' testo descrittivo copiato).
     */
    private static List<UseCaseChunk.SectionScenario> sectionScenarios(Structure structure, ActorCatalog catalog, List<UseCaseChunk> chunks) {
        List<UseCaseChunk.SectionScenario> out = new ArrayList<>();
        Set<String> known = new HashSet<>();
        for (UseCaseChunk c : chunks) known.add(c.id.toUpperCase());
        for (RawBlock b : structure.sectionBlocks) {
            if (b.scenarioStart < 0) continue;
            String[] parsed = parseAreaTitle(b.headingTitle);
            RawBlock copy = new RawBlock();
            copy.headingTitle = b.headingTitle;
            copy.idFromTitle = b.idFromTitle;
            copy.nameFromTitle = b.nameFromTitle;
            copy.subsystem = b.subsystem;
            copy.level = b.level;
            copy.chain = b.chain;
            copy.areaRef = parsed[0];
            copy.areaName = parsed[1];
            copy.lines.addAll(b.lines);
            copy.scenarioStart = b.scenarioStart;
            List<UseCaseChunk> one = finalizeBlocks(Collections.singletonList(copy), "heading+table", new ArrayList<String>(), catalog);
            if (one.isEmpty()) continue;
            UseCaseChunk c = one.get(0);
            boolean callsKnown = false;
            for (String inc : c.includedIds) if (known.contains(UseCaseChunk.normalizeDashes(inc).toUpperCase())) callsKnown = true;
            if (!callsKnown) continue;
            String declared = rowIdOf(b);
            String id = parsed[0] != null ? parsed[0] : (b.idFromTitle != null ? b.idFromTitle : c.id);
            String name = parsed[1] != null ? parsed[1] : c.name;
            UseCaseChunk sc = new UseCaseChunk(0, id, name, declared, b.subsystem, parsed[0], parsed[1], c.primaryActors, c.includedIds,
                    Collections.<String>emptyList(), Collections.<UseCaseChunk.ExtendRef>emptyList(), c.scenarioLines, c.meta);
            out.add(new UseCaseChunk.SectionScenario(sc, declared));
        }
        return out;
    }

    // ------------------------------------------------------------------ v7.1: catalogo attori

    /**
     * v7.1 - Costruisce il catalogo degli attori: prima la sezione/tabella degli attori (se c'e'), poi le celle "Primary actor" di
     * tutti gli use case E delle sezioni (una sezione come "Book a room" non e' uno use case, ma la sua cella attore e' pur sempre una
     * dichiarazione valida), (dalla v7.2 senza il ripiego sui nomi composti). Le note del catalogo finiscono nei warning del risultato.
     */
    private static ActorCatalog buildActorCatalog(List<RawBlock> blocks, Structure structure, List<String> warnings) {
        ActorCatalog catalog = new ActorCatalog();
        catalog.scanActorsSection(structure.actorLines);
        List<RawBlock> scopeBlocks = new ArrayList<>(structure.sectionBlocks);
        scopeBlocks.addAll(structure.areaHeadingUseCases);
        for (RawBlock b : scopeBlocks) {
            String raw = actorRawOf(b);
            if (raw != null) {
                catalog.noteCell(raw);
                // v7.3 - gli attori dichiarati dalla SEZIONE (package) stessa: decidono quali sottotipi mostrare nel suo diagramma
                // (registrata sia con il codice/nome del TITOLO, "F-PRE-00" / "Book a room", che e' quello delle aree, sia con quelli
                // eventualmente letti dalla tabella della sezione, che puo' riportare un id da use case)
                String[] parsed = parseAreaTitle(b.headingTitle);
                catalog.declareScopeActors(parsed[0], parsed[1], raw);
                catalog.declareScopeActors(b.idFromTitle, b.nameFromTitle, raw);
            }
        }
        for (RawBlock b : blocks) {
            String raw = actorRawOf(b);
            if (raw != null) {
                catalog.noteCell(raw);
            }
        }
        // v7.3 - generalizzazioni ESPLICITE nel testo introduttivo o in una tabella degli attori fuori dalla sezione "Actors" (dopo le celle
        // "Primary actor": le frasi si accettano solo se i sottotipi sono attori gia' noti)
        catalog.scanDeclarations(structure.introLines);
        // v7.2 - NIENTE deduzione dai suffissi dei nomi: una generalizzazione fra attori esiste solo se il documento la dichiara
        // (colonne/frasi di specializzazione, parentesi). Dedurre "is-a" da due nomi che finiscono con la stessa parola inventava
        // gerarchie UML false e alterava i Functional User della misura COSMIC.
        warnings.addAll(catalog.notes());
        return catalog;
    }

    /** Cella "Primary actor" della tabella del blocco (grezza, con le parentesi); null se assente. */
    private static String actorRawOf(RawBlock b) {
        int limit = b.scenarioStart >= 0 ? b.scenarioStart : b.lines.size();
        for (int i = 0; i < limit; i++) {
            Matcher am = PRIMARY_ACTOR.matcher(b.lines.get(i));
            if (am.matches()) {
                return am.group(1);
            }
        }
        return null;
    }

    /** Titolo di sezione degli attori? (nessun codice F-/UC- nel titolo). */
    static boolean isActorsTitle(String title) {
        if (title == null) {
            return false;
        }
        String t = clean(title);
        if (t == null || t.isEmpty() || TITLE_WITH_REF.matcher(t).matches() || AREA_TITLE.matcher(t).matches()) {
            return false;
        }
        return ACTORS_TITLE.matcher(t).matches();
    }

    /**
     * Testo piatto: le righe sotto una riga che da sola e' "Actors" / "Functional users" / ..., fino al primo use case riconoscibile
     * (riga "ID UC-..", titolo "F-XXX-NN: Nome", "MAIN SCENARIO") o al massimo {@value #ACTORS_FLAT_MAX_LINES} righe.
     */
    private static List<String> extractActorsFlat(List<String> lines) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i).trim();
            if (l.indexOf('\t') >= 0 || l.length() > 60 || !isActorsTitle(l.replaceFirst("^#{1,6}\\s+", ""))) {
                continue;
            }
            for (int k = i + 1; k < lines.size() && out.size() < ACTORS_FLAT_MAX_LINES; k++) {
                String n = lines.get(k);
                if (ID_ROW.matcher(n).matches() || TITLE_WITH_REF.matcher(n.trim()).matches()
                        || SCENARIO_HEADER.matcher(n).matches() || HEADING.matcher(n).matches()) {
                    break;
                }
                out.add(n);
            }
            if (!out.isEmpty()) {
                break;
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ blocchi grezzi

    private static final class RawBlock {
        String headingTitle;          // titolo del blocco (strategia 1) o riga-titolo (strategia 2)
        String idFromTitle;           // id ricavato dal titolo ("UC-...", "F-..."), puo' essere null
        String nameFromTitle;         // nome ricavato dal titolo
        String subsystem;
        int level;                    // livello del titolo (1..6); 0 se il blocco non viene da un titolo
        String[] chain;               // titoli antenati per livello (indice = livello), compreso il titolo stesso
        String areaRef;               // v5.0: codice dell'area funzionale ("F-PRE-04")
        String areaName;              // v5.0: nome dell'area funzionale ("Commissioned rooms management")
        final List<String> lines = new ArrayList<>();
        int scenarioStart = -1;       // indice in lines della riga "MAIN SCENARIO"; -1 = nessuno
    }

    // 1) titoli (#) + tabelle -------------------------------------------------

    private static List<RawBlock> byHeadings(List<String> lines, Structure structure, List<String> warnings) {
        boolean any = false;
        for (String l : lines) {
            if (HEADING.matcher(l).matches()) {
                any = true;
                break;
            }
        }
        if (!any) {
            return Collections.emptyList();
        }
        String[] stack = new String[7];
        List<RawBlock> all = new ArrayList<>();
        List<String> preamble = new ArrayList<>();
        RawBlock cur = null;
        for (String line : lines) {
            Matcher m = HEADING.matcher(line);
            if (m.matches()) {
                int level = m.group(1).length();
                String title = clean(m.group(2));
                stack[level] = title;
                for (int k = level + 1; k < stack.length; k++) {
                    stack[k] = null;
                }
                cur = new RawBlock();
                cur.headingTitle = title;
                cur.level = level;
                cur.chain = stack.clone();
                for (int k = 1; k < level; k++) {          // antenato di livello piu' alto = sottosistema
                    if (stack[k] != null) {
                        cur.subsystem = stack[k];
                        break;
                    }
                }
                parseTitle(title, cur);
                all.add(cur);
            } else if (cur != null) {
                cur.lines.add(line);
            } else {
                preamble.add(line);                         // testo prima del primo titolo (v7.1: puo' contenere la tabella degli attori)
            }
        }
        for (RawBlock b : all) {
            b.scenarioStart = indexOfScenario(b.lines);
        }

        // v7.1 - quali blocchi hanno use case SOTTO di se' (titoli piu' profondi fino al prossimo titolo di pari livello o superiore)?
        int n = all.size();
        boolean[] hasUcBelow = new boolean[n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n && all.get(j).level > all.get(i).level; j++) {
                if (all.get(j).scenarioStart >= 0) {
                    hasUcBelow[i] = true;
                    break;
                }
            }
        }

        // v7.1 - sezione degli attori: titolo "Actors"/"Functional users"/... senza use case sotto; i suoi sotto-titoli sono attori
        structure.actorLines.addAll(extractActorsFlat(preamble));
        // v7.3 - testo introduttivo (preambolo + blocchi senza scenario): qui possono comparire generalizzazioni esplicite fra attori
        structure.introLines.addAll(preamble);
        for (RawBlock b : all) {
            if (b.scenarioStart < 0) {
                structure.introLines.addAll(b.lines);
            }
        }
        for (int i = 0; i < n; i++) {
            RawBlock b = all.get(i);
            if (b.scenarioStart < 0 && !hasUcBelow[i] && isActorsTitle(b.headingTitle)) {
                structure.actorLines.addAll(b.lines);
                for (int j = i + 1; j < n && all.get(j).level > b.level; j++) {
                    RawBlock d = all.get(j);
                    if (d.scenarioStart < 0 && ActorCatalog.plausibleName(ActorCatalog.cleanName(d.headingTitle))) {
                        structure.actorLines.add("@@ACTOR " + d.headingTitle);
                    }
                    structure.actorLines.addAll(d.lines);
                }
            } else if (b.scenarioStart < 0 && !hasUcBelow[i]) {
                // tabella degli attori introdotta da una riga "Actors" NON in stile titolo, finita dentro il blocco precedente
                structure.actorLines.addAll(extractActorsFlat(b.lines));
            }
        }

        List<RawBlock> ucs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            RawBlock b = all.get(i);
            if (b.scenarioStart < 0) {
                continue;
            }
            if (hasUcBelow[i] && !declaresGeneralizationOrAbstract(b)) {
                // v8.3 - "F-PRE-00: Book a room" ha use case sotto di se' E una tabella con scenario proprio: apre un'area (package) ED e'
                // uno use case di quell'area. Il ground truth lo conferma: FP23 "Book a room" (27 CFP) ha il proprio evento scatenante
                // ("The user selects the 'Book a room' Link") e il proprio functional user. Fino alla v8.2 il blocco diventava una
                // "sezione" e la sua misura finiva su Search for available rooms, uno use case che nel ground truth non e' un FP.
                structure.areaHeadingUseCases.add(b);
                structure.introLines.addAll(b.lines.subList(0, b.scenarioStart));   // v7.3: descrizione dell'area
                warnings.add("'" + b.headingTitle + "' apre un'area (contiene altri use case) ed e' anche uno use case di quell'area: "
                        + "ha tabella e scenario propri.");
            }
            ucs.add(b);
        }
        assignFunctionalAreas(ucs);
        return ucs;
    }

    /**
     * v7.1 - Un titolo con use case sotto di se' resta uno use case solo se e' un GENITORE ASTRATTO: la sua tabella ha "Generalization of"
     * con almeno un riferimento, oppure il nome/la descrizione dichiarano "abstract". Altrimenti e' una sezione.
     */
    private static boolean declaresGeneralizationOrAbstract(RawBlock b) {
        String descriptionRaw = null;
        String generalizationRaw = null;
        int limit = b.scenarioStart >= 0 ? b.scenarioStart : b.lines.size();
        for (int i = 0; i < limit; i++) {
            String l = b.lines.get(i);
            Matcher dsm = DESCRIPTION_ROW.matcher(l);
            if (descriptionRaw == null && dsm.matches()) {
                descriptionRaw = firstCell(dsm.group(1));
                continue;
            }
            Matcher gm = GENERALIZATION_ROW.matcher(l);
            if (generalizationRaw == null && gm.matches()) {
                generalizationRaw = firstCell(gm.group(1));
            }
        }
        if (!parseGeneralizationRefs(generalizationRaw).isEmpty()) {
            return true;
        }
        return (b.nameFromTitle != null && ABSTRACT_WORD.matcher(b.nameFromTitle).find())
                || (descriptionRaw != null && ABSTRACT_WORD.matcher(descriptionRaw).find());
    }

    /**
     * v5.0 - Ricava l'area funzionale di ogni use case dalla gerarchia dei titoli (vedi javadoc di classe). La
     * decisione "c'e' un livello di sottosistema?" e' presa sull'INTERO documento, non use case per use case: in un
     * documento a due livelli (gruppo > use case) il gruppo e' l'area, mentre in ALBERGATE (sottosistema > area >
     * use case) il primo livello e' il sottosistema anche per gli use case senza figli (F-SOG-03).
     */
    private static void assignFunctionalAreas(List<RawBlock> ucs) {
        Set<Integer> groupLevels = new TreeSet<>();
        for (RawBlock b : ucs) {
            for (int k = 1; k < b.level; k++) {
                if (b.chain[k] != null) {
                    groupLevels.add(k);
                }
            }
        }
        boolean hasSubsystemLevel = groupLevels.size() >= 2;
        for (RawBlock b : ucs) {
            int first = 0;                                   // livello del primo antenato (0 = nessuno)
            for (int k = 1; k < b.level; k++) {
                if (b.chain[k] != null) {
                    first = k;
                    break;
                }
            }
            if (first == 0) {
                continue;                                    // use case al livello piu' alto: nessun raggruppamento
            }
            String areaTitle;
            if (!hasSubsystemLevel) {
                areaTitle = b.chain[first];                  // un solo livello di raggruppamento: e' l'area
                b.subsystem = null;
            } else {
                int next = first + 1;                        // primo titolo dopo il sottosistema (al piu' il titolo stesso)
                while (next < b.level && b.chain[next] == null) {
                    next++;
                }
                areaTitle = b.chain[next];
            }
            String[] parsed = parseAreaTitle(areaTitle);
            b.areaRef = parsed[0];
            b.areaName = parsed[1];
        }
    }

    /**
     * "F-PRE-04: Commissioned rooms management" -> {"F-PRE-04", "Commissioned rooms management"};
     * "F-PRE-07, 05, 06: Reservation Management" -> {"F-PRE-07, 05, 06", "Reservation Management"};
     * "2.4 F-PRE-04: ..." -> numerazione letterale scartata; senza codice -> {null, titolo intero}.
     */
    static String[] parseAreaTitle(String title) {
        if (title == null) {
            return new String[]{null, null};
        }
        String t = clean(HEADING_NUMBERING.matcher(clean(title)).replaceFirst(""));
        Matcher m = AREA_TITLE.matcher(t);
        if (m.matches()) {
            return new String[]{m.group(1).replaceAll("\\s*,\\s*", ", "), clean(m.group(2))};
        }
        return new String[]{null, t.isEmpty() ? null : t};
    }

    // 2) regex sui titoli (testo piatto) ----------------------------------------

    private static List<RawBlock> byTitleRegex(List<String> lines) {
        List<Integer> starts = new ArrayList<>();
        List<RawBlock> heads = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (TOC_LINE.matcher(line).matches() || UseCaseChunk.STEP_ROW.matcher(line).matches()) {
                continue;
            }
            RawBlock b = new RawBlock();
            Matcher idRow = ID_ROW.matcher(line);
            int start = i;
            if (idRow.matches()) {
                b.idFromTitle = idRow.group(1);
                b.nameFromTitle = idRow.group(2) == null ? null : clean(idRow.group(2));
                b.headingTitle = line.trim();
                if (b.nameFromTitle == null && i > 0 && isPlainTitleCandidate(lines.get(i - 1))) {
                    b.nameFromTitle = clean(lines.get(i - 1));
                    start = i - 1;
                }
            } else {
                Matcher a = TITLE_UC_NUMBER.matcher(line);
                Matcher c = TITLE_UC_ID.matcher(line);
                Matcher d = TITLE_WITH_REF.matcher(line);
                if (a.matches()) {
                    b.idFromTitle = "UC" + a.group(1);
                    b.nameFromTitle = clean(a.group(2));
                } else if (c.matches()) {
                    b.idFromTitle = c.group(1);
                    b.nameFromTitle = clean(c.group(2));
                } else if (d.matches()) {
                    b.idFromTitle = d.group(1);
                    b.nameFromTitle = clean(d.group(2));
                } else {
                    continue;
                }
                b.headingTitle = line.trim();
            }
            starts.add(start);
            heads.add(b);
        }
        List<RawBlock> ucs = new ArrayList<>();
        for (int h = 0; h < heads.size(); h++) {
            int from = starts.get(h);
            int to = (h + 1 < heads.size()) ? starts.get(h + 1) : lines.size();
            RawBlock b = heads.get(h);
            b.lines.addAll(lines.subList(from, to));
            b.scenarioStart = indexOfScenario(b.lines);
            if (b.scenarioStart >= 0) {
                ucs.add(b);
            }
        }
        return ucs;
    }

    // 3) split su "MAIN SCENARIO" -----------------------------------------------

    private static List<RawBlock> byScenarioHeader(List<String> lines) {
        List<Integer> hdr = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (SCENARIO_HEADER.matcher(lines.get(i)).matches()) {
                hdr.add(i);
            }
        }
        List<RawBlock> out = new ArrayList<>();
        int prevEnd = 0;
        for (int h = 0; h < hdr.size(); h++) {
            int hi = hdr.get(h);
            // nome = riga piu' vicina sopra l'intestazione (entro 8 righe, non una riga-frase/intestazione)
            int nameIdx = -1;
            for (int k = hi - 1; k >= Math.max(prevEnd, hi - 8); k--) {
                if (isPlainTitleCandidate(lines.get(k))) {
                    nameIdx = k;
                    break;
                }
            }
            int blockStart = (nameIdx >= 0) ? nameIdx : hi;
            int blockEnd = lines.size();
            if (h + 1 < hdr.size()) {
                int nh = hdr.get(h + 1);
                blockEnd = nh;
                for (int k = nh - 1; k > hi; k--) {            // lascia la riga-titolo al blocco successivo
                    if (isPlainTitleCandidate(lines.get(k))) {
                        blockEnd = k;
                        break;
                    }
                }
            }
            RawBlock b = new RawBlock();
            b.headingTitle = nameIdx >= 0 ? clean(lines.get(nameIdx)) : null;
            b.nameFromTitle = b.headingTitle;
            b.lines.addAll(lines.subList(Math.max(prevEnd, Math.min(blockStart, hi)), blockEnd));
            b.scenarioStart = indexOfScenario(b.lines);
            out.add(b);
            prevEnd = blockEnd;
        }
        return out;
    }

    // 4) ultima risorsa: blocchi per dimensione ------------------------------------

    private static List<RawBlock> bySize(List<String> lines) {
        List<RawBlock> out = new ArrayList<>();
        RawBlock cur = new RawBlock();
        int size = 0;
        for (String line : lines) {
            if (size > 0 && size + line.length() > SIZE_FALLBACK_CHARS) {
                out.add(cur);
                cur = new RawBlock();
                size = 0;
            }
            cur.lines.add(line);
            size += line.length() + 1;
        }
        if (!cur.lines.isEmpty()) {
            out.add(cur);
        }
        return out;
    }

    // ------------------------------------------------------------------ da blocco grezzo a chunk

    private static List<UseCaseChunk> finalizeBlocks(List<RawBlock> blocks, String strategy, List<String> warnings,
                                                     ActorCatalog catalog) {
        List<UseCaseChunk> chunks = new ArrayList<>();
        Set<String> usedIds = new HashSet<>();

        // pre-passo: ID duplicati nelle tabelle (refuso del documento sorgente)
        java.util.Map<String, Integer> rowIdCount = new java.util.HashMap<>();
        for (RawBlock b : blocks) {
            String rid = rowIdOf(b);
            if (rid != null) {
                rowIdCount.merge(rid.toLowerCase(), 1, Integer::sum);
            }
        }
        int n = 0;
        for (RawBlock b : blocks) {
            n++;
            String idFromRow = null;
            String nameFromRow = null;
            String actorRaw = null;
            String descriptionRaw = null;
            String entryConditionRaw = null;
            String generalizationRaw = null;
            List<String> declaredExtensions = new ArrayList<>();
            int headLimit = b.scenarioStart >= 0 ? b.scenarioStart : b.lines.size();
            for (int i = 0; i < headLimit; i++) {
                String l = b.lines.get(i);
                Matcher em = EXTENSION_ROW.matcher(l);
                if (declaredExtensions.isEmpty() && em.matches()) {
                    declaredExtensions.addAll(parseExtensionPoints(em.group(1)));
                    continue;
                }
                Matcher idm = ID_ROW.matcher(l);
                if (idRowNotYet(idFromRow) && idm.matches()) {
                    idFromRow = idm.group(1);
                    nameFromRow = idm.group(2) == null ? null : clean(idm.group(2));
                    continue;
                }
                Matcher am = PRIMARY_ACTOR.matcher(l);
                if (actorRaw == null && am.matches()) {
                    actorRaw = am.group(1);
                    continue;
                }
                Matcher dsm = DESCRIPTION_ROW.matcher(l);
                if (descriptionRaw == null && dsm.matches()) {
                    descriptionRaw = firstCell(dsm.group(1));
                    continue;
                }
                Matcher ecm = ENTRY_CONDITION_ROW.matcher(l);
                if (entryConditionRaw == null && ecm.matches()) {
                    entryConditionRaw = firstCell(ecm.group(1));
                    continue;
                }
                Matcher gm = GENERALIZATION_ROW.matcher(l);
                if (generalizationRaw == null && gm.matches()) {
                    generalizationRaw = firstCell(gm.group(1));
                }
            }

            String id;
            String reference = null;
            if (idFromRow != null) {
                id = idFromRow;
                if (b.idFromTitle != null && !b.idFromTitle.equalsIgnoreCase(idFromRow)) {
                    reference = b.idFromTitle;
                    // Stesso ID dichiarato da piu' use case: se il titolo ("F-PRE-00") ne indica uno diverso
                    // ("UC-PRE-00") e' l'ID del titolo quello coerente; l'altro use case tiene l'ID della tabella,
                    // cosi' i riferimenti "Include UC-PRE-01 (Search ...)" restano corretti.
                    String converted = b.idFromTitle.matches("(?i)^F[-_].*") ? "UC" + b.idFromTitle.substring(1) : null;
                    if (converted != null && !converted.equalsIgnoreCase(idFromRow)
                            && rowIdCount.getOrDefault(idFromRow.toLowerCase(), 0) > 1) {
                        warnings.add("ID duplicato nel documento: '" + idFromRow + "' e' dichiarato da piu' use case; per '"
                                + firstNonBlank(nameFromRow, b.nameFromTitle) + "' (titolo " + b.idFromTitle + ") si usa '" + converted + "'.");
                        reference = idFromRow;
                        id = converted;
                    }
                }
            } else if (b.idFromTitle != null) {
                id = b.idFromTitle;
            } else if ("size-fallback".equals(strategy)) {
                id = String.format("BLOCK-%03d", n);
            } else {
                id = String.format("UC-%03d", n);
            }

            String name = chooseName(nameFromRow, b.nameFromTitle, b.headingTitle, b.areaName, b.subsystem, id, warnings);
            if (name == null) {
                name = "size-fallback".equals(strategy) ? "Blocco " + n + " (nessun use case riconosciuto)" : "Use Case " + n;
            }

            // unicita' degli id
            String unique = id;
            int dup = 2;
            while (!usedIds.add(unique)) {
                unique = id + "~" + dup++;
            }

            List<String> scenario = (b.scenarioStart >= 0)
                    ? new ArrayList<>(b.lines.subList(b.scenarioStart, b.lines.size()))
                    : new ArrayList<>(b.lines);

            LinkedHashSet<String> includes = new LinkedHashSet<>();
            for (String l : scenario) {
                Matcher im = INCLUDE_REF.matcher(l);
                while (im.find()) {
                    includes.add(im.group(1));
                }
                Matcher xm = EXECUTES_REF.matcher(UseCaseChunk.normalizeDashes(l));
                while (xm.find()) {
                    includes.add(xm.group(1));
                }
            }
            includes.remove(unique);
            includes.remove(id);

            List<String> generalizes = parseGeneralizationRefs(generalizationRaw);
            boolean declaredAbstract = ABSTRACT_WORD.matcher(name).find()
                    || (descriptionRaw != null && ABSTRACT_WORD.matcher(descriptionRaw).find());
            UseCaseChunk.Meta meta = new UseCaseChunk.Meta(descriptionRaw, entryConditionRaw, generalizes, declaredAbstract);

            chunks.add(new UseCaseChunk(chunks.size() + 1, unique, name, reference, b.subsystem,
                    b.areaRef, b.areaName,
                    catalog.resolveCell(actorRaw), new ArrayList<>(includes),
                    declaredExtensions, Collections.<UseCaseChunk.ExtendRef>emptyList(), scenario, meta));
        }
        return resolveExtensions(resolveGeneralizations(chunks, warnings), warnings);
    }

    // ------------------------------------------------------------------ v7.0: nome dello use case, generalizzazione

    /**
     * v7.0 - Nome dello use case. Si usa il nome della tabella ("ID UC-... | Nome"), tranne quando COINCIDE con il nome dell'area o del
     * sottosistema che lo contiene (refuso di copia-incolla del documento: "UC-PRE-03.0 | Blocked rooms management" sotto l'area
     * "F-PRE-03: Blocked rooms management"): uno use case non puo' chiamarsi come il package che lo raggruppa, e il titolo
     * ("F-PRE-03.0: Blocked rooms check") dice quale funzione e'. In quel caso vince il nome del titolo.
     */
    static String chooseName(String nameFromRow, String nameFromTitle, String headingTitle, String areaName, String subsystem,
                             String id, List<String> warnings) {
        String fromTitle = firstNonBlank(nameFromTitle, headingTitle);
        if (nameFromRow != null && !nameFromRow.trim().isEmpty() && fromTitle != null
                && !nameKey(nameFromRow).equals(nameKey(fromTitle))) {
            String rowKey = nameKey(nameFromRow);
            boolean collidesWithContainer = rowKey.equals(nameKey(areaName)) || rowKey.equals(nameKey(subsystem));
            if (collidesWithContainer) {
                warnings.add("[" + id + "] il nome nella tabella ('" + nameFromRow + "') coincide con quello dell'area che lo contiene: "
                        + "uso il nome del titolo ('" + fromTitle + "').");
                return fromTitle;
            }
        }
        return firstNonBlank(nameFromRow, nameFromTitle, headingTitle);
    }

    /** Primo "campo" di una riga tabellare (fino al primo TAB o '|'): le celle successive sono colonne vuote/ripetute della tabella. */
    private static String firstCell(String raw) {
        if (raw == null) return null;
        String t = raw;
        int tab = t.indexOf('\t');
        if (tab >= 0) t = t.substring(0, tab);
        t = t.replaceAll("[\\s\\u00a0]+", " ").trim();
        return t.isEmpty() ? null : t;
    }

    /** "UC-A, UC-B" / "Pay by card; Pay by cash" / "N/A" -> riferimenti grezzi (id o nomi); N/A e vuoto -> nessuno. */
    static List<String> parseGeneralizationRefs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        String value = raw.trim();
        if (value.isEmpty() || Arrays.asList("n/a", "na", "none", "-", "tbd").contains(value.toLowerCase())) return out;
        for (String part : value.split("[,;]|\\band\\b")) {
            String ref = clean(part);
            if (ref == null || ref.isEmpty() || Arrays.asList("n/a", "na", "none", "-", "tbd").contains(ref.toLowerCase())) continue;
            if (!out.contains(ref)) out.add(ref);
        }
        return out;
    }

    /**
     * v7.0 - Risolve "Generalization of" contro gli use case del documento (per id, poi per nome) e marca come ASTRATTO chi ha almeno un
     * figlio risolto o lo dichiara ("abstract"). I riferimenti non risolti finiscono nei warning: nessuna generalizzazione inventata.
     */
    private static List<UseCaseChunk> resolveGeneralizations(List<UseCaseChunk> chunks, List<String> warnings) {
        java.util.Map<String, UseCaseChunk> byId = new java.util.HashMap<>();
        java.util.Map<String, UseCaseChunk> byName = new java.util.HashMap<>();
        for (UseCaseChunk c : chunks) {
            byId.put(c.id.toLowerCase(), c);
            byName.putIfAbsent(nameKey(c.name), c);
        }
        List<UseCaseChunk> out = new ArrayList<>(chunks.size());
        for (UseCaseChunk c : chunks) {
            if (c.meta.generalizesRefs.isEmpty() && !c.meta.abstractUc) {
                out.add(c);
                continue;
            }
            List<String> resolved = new ArrayList<>();
            for (String ref : c.meta.generalizesRefs) {
                UseCaseChunk child = byId.get(ref.toLowerCase());
                if (child == null) child = byName.get(nameKey(ref));
                if (child == null || child == c) {
                    warnings.add("[" + c.id + "] 'Generalization of' cita '" + ref + "', che non e' uno use case del documento: ignorato.");
                    continue;
                }
                if (!resolved.contains(child.id)) resolved.add(child.id);
            }
            out.add(c.withMeta(new UseCaseChunk.Meta(c.meta.description, c.meta.entryCondition, resolved,
                    c.meta.abstractUc || !resolved.isEmpty())));
        }
        return out;
    }

    // ------------------------------------------------------------------ v6.0: Extension points -> <<extend>>

    /**
     * "Step No. 3 - Insert new room Step No. 6 - View room details" -> due voci; "N/A" / vuoto -> nessuna. Ogni voce e'
     * normalizzata in "Step No. N - Nome" (trattini lunghi e spazi irregolari ridotti). Una riga senza il prefisso
     * "Step No." resta una voce unica (o piu' voci separate da ';').
     */
    static List<String> parseExtensionPoints(String raw) {
        List<String> out = new ArrayList<>();
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || Arrays.asList("n/a", "na", "none", "-", "tbd").contains(value.toLowerCase())) {
            return out;
        }
        for (String part : EXTENSION_SPLIT.split(value)) {
            for (String piece : part.split(";")) {
                String entry = clean(piece);
                if (entry == null || entry.isEmpty() || Arrays.asList("n/a", "na", "none", "-", "tbd").contains(entry.toLowerCase())) {
                    continue;
                }
                Matcher m = EXTENSION_ENTRY.matcher(entry);
                out.add(m.matches() ? "Step No. " + m.group(1) + " - " + clean(m.group(2)) : entry);
            }
        }
        return out;
    }

    /** Nome dello use case estensione contenuto in una voce ("Step No. 3 - Insert new room" -> "Insert new room"). */
    static String extensionTargetName(String entry) {
        Matcher m = EXTENSION_ENTRY.matcher(entry);
        return m.matches() ? clean(m.group(2)) : clean(entry);
    }

    /** Chiave di confronto dei nomi: minuscole, apostrofi/virgolette e punteggiatura ridotti a spazi singoli. */
    static String nameKey(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase().replaceAll("[\\u2018\\u2019'`\"\\u201c\\u201d]", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /**
     * v6.3/v6.4 - Chiave "morbida" dei nomi: senza articoli (a/an/the), con "delete" ridotto a "remove" (v6.3) e, dalla
     * v6.4, con il plurale semplice ridotto al singolare ("services" ~ "service") e i soli sinonimi stretti del VERBO
     * D'AZIONE iniziale: add ~ insert, choose ~ select. Si usa SOLO dentro la stessa area funzionale (vedi pickExtension).
     */
    public static String softNameKey(String s) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String t : nameKey(s).split(" ")) {
            if (t.isEmpty() || t.equals("a") || t.equals("an") || t.equals("the")) {
                continue;
            }
            if (t.equals("delete")) {
                t = "remove";
            }
            if (first) {                        // sinonimi solo sul verbo iniziale: "Add food" ~ "Insert food", non "Food add"
                if (t.equals("add")) {
                    t = "insert";
                } else if (t.equals("choose")) {
                    t = "select";
                }
                first = false;
            }
            t = singular(t);
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(t);
        }
        return sb.toString();
    }

    /** v6.4 - Plurale inglese semplice -> singolare (services -> service, categories -> category, addresses -> address; status/address restano). */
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

    /**
     * Risolve le voci "Extension points" contro gli use case del documento. In UML l'extension point e' dello use case
     * BASE (quello che dichiara la riga) e il nome dopo "Step No. N -" e' lo use case che lo ESTENDE: la relazione viene
     * quindi registrata sul chunk dell'estensione, con la freccia estensione -> base (come {@code UseCaseDiagramGenerator.drawExtend}).
     * Il nome si cerca prima per uguaglianza esatta (ignorando maiuscole e punteggiatura), poi per inclusione se
     * univoca; tra piu' omonimi si preferisce la stessa area funzionale, poi lo stesso sottosistema, poi il piu' vicino
     * nel documento. Le voci senza use case corrispondente (es. un'operazione che nel documento non e' un use case)
     * finiscono nei warning: non diventano relazioni inventate.
     */
    private static List<UseCaseChunk> resolveExtensions(List<UseCaseChunk> chunks, List<String> warnings) {
        java.util.Map<String, List<UseCaseChunk>> byName = new java.util.HashMap<>();
        for (UseCaseChunk c : chunks) {
            byName.computeIfAbsent(nameKey(c.name), k -> new ArrayList<>()).add(c);
        }
        java.util.Map<String, List<UseCaseChunk.ExtendRef>> refsByExtension = new java.util.LinkedHashMap<>();
        List<String> unresolved = new ArrayList<>();
        for (UseCaseChunk base : chunks) {
            for (String entry : base.declaredExtensionPoints) {
                String key = nameKey(extensionTargetName(entry));
                UseCaseChunk ext = pickExtension(base, key, byName, chunks);
                if (ext == null) {
                    unresolved.add("[" + base.id + "] " + entry);
                    continue;
                }
                List<UseCaseChunk.ExtendRef> refs = refsByExtension.computeIfAbsent(ext.id, k -> new ArrayList<>());
                boolean dup = false;
                for (UseCaseChunk.ExtendRef r : refs) {
                    if (r.targetId.equals(base.id)) {
                        dup = true;
                    }
                }
                if (!dup) {
                    refs.add(new UseCaseChunk.ExtendRef(base.id, entry));
                }
            }
        }
        // v8.3 - (B) Entry Condition per ID: "The main scenario of UC-X has been (successfully) executed". Vale solo per uno use case che ha un
        // proprio evento scatenante, cioe' che non e' un frammento incluso da uno use case della sua stessa area: la Entry Condition di un
        // frammento descrive il contesto di chi lo include (Create a new customer cita UC-GES-03.1, Select customer cita per refuso
        // UC-GES-02.2), non un'estensione. Mai un extend fra due use case gia' legati da include.
        java.util.Map<String, UseCaseChunk> byKey = new java.util.HashMap<>();
        for (UseCaseChunk c : chunks) byKey.putIfAbsent(idKey(c.id), c);
        List<String> fromEntryCondition = new ArrayList<>();
        for (UseCaseChunk ext : chunks) {
            if (isIncludedWithinOwnArea(ext, chunks, byKey)) continue;
            for (String ref : completedPredecessors(ext.meta.entryCondition)) {
                UseCaseChunk base = byKey.get(idKey(ref));
                if (base == null || base == ext || includes(base, ext, byKey) || includes(ext, base, byKey)) continue;
                List<UseCaseChunk.ExtendRef> refs = refsByExtension.computeIfAbsent(ext.id, k -> new ArrayList<>());
                boolean dup = false;
                for (UseCaseChunk.ExtendRef r : refs) {
                    if (r.targetId.equals(base.id)) dup = true;
                }
                if (dup) continue;
                refs.add(new UseCaseChunk.ExtendRef(base.id, ext.name));
                fromEntryCondition.add("[" + ext.id + "] " + ext.name + " -> [" + base.id + "] " + base.name);
            }
        }
        if (!fromEntryCondition.isEmpty()) {
            warnings.add(fromEntryCondition.size() + " <<extend>> dichiarati solo dalla Entry Condition dell'estensione (la voce 'Extension points' "
                    + "del base non li nomina): " + String.join("; ", fromEntryCondition));
        }
        if (!unresolved.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append(unresolved.size()).append(" extension point senza use case corrispondente nel documento (nessuna relazione <<extend>> creata): ");
            for (int i = 0; i < unresolved.size() && i < 6; i++) {
                sb.append(i == 0 ? "" : "; ").append(unresolved.get(i));
            }
            if (unresolved.size() > 6) {
                sb.append("; ...");
            }
            warnings.add(sb.toString());
        }
        if (refsByExtension.isEmpty()) {
            return chunks;
        }
        List<UseCaseChunk> out = new ArrayList<>(chunks.size());
        for (UseCaseChunk c : chunks) {
            List<UseCaseChunk.ExtendRef> refs = refsByExtension.get(c.id);
            out.add(refs == null ? c : c.withExtendsRefs(refs));
        }
        return out;
    }

    /**
     * v8.3 - Chiave di confronto degli ID come li scrive il documento: maiuscole, spazi dopo i trattini tolti ("UC-PRE- 01"), zeri iniziali
     * dei segmenti numerici tolti ("UC-PRE-7" = "UC-PRE-07", "UC-SOG-4" = "UC-SOG-04").
     */
    static String idKey(String id) {
        if (id == null) return "";
        String t = UseCaseChunk.normalizeDashes(id).replaceAll("(?<=[-_])\\s+", "").trim().toUpperCase(java.util.Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (String seg : t.split("[-_.\\s]+")) {
            if (seg.isEmpty()) continue;
            String s = seg.matches("\\d+") ? seg.replaceFirst("^0+(?=\\d)", "") : seg;
            if (sb.length() > 0) sb.append('-');
            sb.append(s);
        }
        return sb.toString();
    }

    /** v8.3 - Gli ID citati da una Entry Condition nella forma conclusa ("The main scenario of UC-X has been executed successfully"). */
    static List<String> completedPredecessors(String entryCondition) {
        List<String> out = new ArrayList<>();
        if (entryCondition == null) return out;
        String text = UseCaseChunk.normalizeDashes(entryCondition).replaceAll("(?<=[-_])\\s+(?=[A-Za-z0-9])", "");
        Matcher m = COMPLETED_PREDECESSOR.matcher(text);
        while (m.find()) {
            String ref = m.group(1).replaceAll("[.\\-_]+$", "");
            if (!out.contains(ref)) out.add(ref);
        }
        return out;
    }

    /** v8.3 - true se {@code caller} include {@code target} (righe "Include UC-..." ed "executes the main scenario of UC-..."). */
    private static boolean includes(UseCaseChunk caller, UseCaseChunk target, java.util.Map<String, UseCaseChunk> byKey) {
        for (String inc : caller.includedIds) {
            if (byKey.get(idKey(inc)) == target) return true;
        }
        return false;
    }

    /**
     * v8.3 - true se uno use case della STESSA area funzionale include {@code c}: allora {@code c} e' un frammento del flusso di chi lo include
     * (ground truth: Create a new customer, Search for available rooms, Reserve rooms, Select customer, Add room guest non hanno un FP).
     */
    static boolean isIncludedWithinOwnArea(UseCaseChunk c, List<UseCaseChunk> all, java.util.Map<String, UseCaseChunk> byKey) {
        for (UseCaseChunk caller : all) {
            if (caller == c || !java.util.Objects.equals(caller.functionalArea, c.functionalArea)) continue;
            if (includes(caller, c, byKey)) return true;
        }
        return false;
    }

    /**
     * v7.0 - Sceglie lo use case che ESTENDE il base nella voce "Step No. N - Nome". La ricerca procede per ambito, dal piu' vicino:
     * <ol>
     *   <li>stessa area funzionale: nome uguale, "morbido" (articoli, delete~remove, add~insert, plurali) o contenuto nell'altro
     *       (almeno 8 caratteri, solo se unico);</li>
     *   <li>stesso sottosistema: nome uguale, "morbido" o ABBREVIATO (le parole della voce compaiono, nell'ordine, nel nome dello use case:
     *       "Print bill" ~ "Print total bill"; solo se unico);</li>
     *   <li>in tutto il documento: solo nome uguale o "morbido" (gli use case condivisi fra sottosistemi, es. "Select customer").</li>
     * </ol>
     * Il primo ambito che da' un risultato vince: un omonimo esatto in un altro sottosistema NON batte piu' l'abbreviazione corretta nello
     * stesso sottosistema (prima "Print bill" del Restaurant sostituiva "Print total bill" di Hotel stay e creava un extend fra aree
     * senza alcun legame). Tra piu' omonimi nello stesso ambito vince il piu' vicino nel documento.
     */
    private static UseCaseChunk pickExtension(UseCaseChunk base, String key, java.util.Map<String, List<UseCaseChunk>> byName,
                                              List<UseCaseChunk> all) {
        if (key.isEmpty()) {
            return null;
        }
        String soft = softNameKey(key);
        for (int tier = 1; tier <= 3; tier++) {
            List<UseCaseChunk> scope = new ArrayList<>();
            for (UseCaseChunk c : all) {
                if (c != base && inTier(base, c, tier)) {
                    scope.add(c);
                }
            }
            List<UseCaseChunk> hit = new ArrayList<>();
            for (UseCaseChunk c : scope) {                                   // 1) nome uguale
                if (nameKey(c.name).equals(key)) hit.add(c);
            }
            if (hit.isEmpty() && !soft.isEmpty()) {                          // 2) nome "morbido"
                for (UseCaseChunk c : scope) {
                    if (soft.equals(softNameKey(c.name))) hit.add(c);
                }
            }
            if (hit.isEmpty() && tier == 1 && key.length() >= 8) {           // 3) contenimento (stessa area, unico)
                for (UseCaseChunk c : scope) {
                    String ck = nameKey(c.name);
                    if (ck.length() >= 8 && (ck.contains(key) || key.contains(ck))) hit.add(c);
                }
                if (hit.size() != 1) hit.clear();
            }
            if (hit.isEmpty() && tier == 2) {                                // 4) abbreviazione (stesso sottosistema, unico)
                for (UseCaseChunk c : scope) {
                    if (isAbbreviationOf(soft, softNameKey(c.name))) hit.add(c);
                }
                if (hit.size() != 1) hit.clear();
            }
            if (!hit.isEmpty()) {
                UseCaseChunk best = hit.get(0);
                for (UseCaseChunk c : hit) {
                    if (Math.abs(c.index - base.index) < Math.abs(best.index - base.index)) best = c;
                }
                return best;
            }
        }
        return null;
    }

    /** Ambito di ricerca: 1 = stessa area funzionale, 2 = stesso sottosistema, 3 = tutto il documento (cumulativi). */
    private static boolean inTier(UseCaseChunk base, UseCaseChunk c, int tier) {
        if (tier >= 3) return true;
        if (tier == 2) {
            return base.subsystem != null ? base.subsystem.equals(c.subsystem)
                    : (c.subsystem == null && java.util.Objects.equals(base.functionalArea, c.functionalArea));
        }
        return java.util.Objects.equals(base.functionalArea, c.functionalArea);
    }

    /** true se le parole di {@code shortKey} (almeno 2) compaiono nell'ordine in {@code fullKey}, che ne ha di piu'. */
    static boolean isAbbreviationOf(String shortKey, String fullKey) {
        if (shortKey.isEmpty() || fullKey.isEmpty()) return false;
        String[] a = shortKey.split(" ");
        String[] b = fullKey.split(" ");
        if (a.length < 2 || b.length <= a.length) return false;
        int j = 0;
        for (String w : b) {
            if (j < a.length && w.equals(a[j])) j++;
        }
        return j == a.length;
    }

    private static boolean idRowNotYet(String idFromRow) {
        return idFromRow == null;
    }

    /** ID dichiarato nella riga "ID UC-..." della tabella del blocco (null se assente). */
    private static String rowIdOf(RawBlock b) {
        int limit = b.scenarioStart >= 0 ? b.scenarioStart : b.lines.size();
        for (int i = 0; i < limit; i++) {
            Matcher m = ID_ROW.matcher(b.lines.get(i));
            if (m.matches()) {
                return m.group(1);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ utilita'

    /** "F-GES-01.1: Search for rooms" -> id=F-GES-01.1, nome="Search for rooms"; altrimenti nome = intero titolo. */
    private static void parseTitle(String title, RawBlock b) {
        Matcher m = TITLE_WITH_REF.matcher(title);
        if (m.matches()) {
            b.idFromTitle = m.group(1);
            b.nameFromTitle = clean(m.group(2));
        } else {
            b.nameFromTitle = title;
        }
    }

    private static int indexOfScenario(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            if (SCENARIO_HEADER.matcher(lines.get(i)).matches()) {
                return i;
            }
        }
        return -1;
    }

    /** Riga adatta a fare da titolo: niente riga-frase numerata, niente tabella a piu' celle, niente intestazione di sezione. */
    private static boolean isPlainTitleCandidate(String line) {
        String t = line.trim();
        return !t.isEmpty() && t.length() <= 120 && t.indexOf('\t') < 0
                && !UseCaseChunk.STEP_ROW.matcher(t).matches()
                && !SCENARIO_HEADER.matcher(t).matches()
                && !UseCaseChunk.SECTION_HEADER.matcher(t).matches()
                && !TOC_LINE.matcher(t).matches();
    }

    /**
     * "Hotel manager, Operator" -> [Hotel manager, Operator];
     * "Operator (Hotel operator or Agency operator)" -> [Operator]; "N/A" -> [].
     */
    static List<String> parseActors(String raw) {
        if (raw == null) {
            return Collections.emptyList();
        }
        String s = raw.replaceAll("\\([^)]*\\)", " ");
        LinkedHashSet<String> seenKeys = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (String part : s.split("[,;]")) {
            String name = clean(part);
            if (name.isEmpty() || Arrays.asList("n/a", "na", "none", "-", "tbd").contains(name.toLowerCase())) {
                continue;
            }
            if (seenKeys.add(name.toLowerCase())) {
                out.add(name);
            }
        }
        return out;
    }

    private static String clean(String s) {
        return s == null ? null : s.replaceAll("[\\s\\u00a0]+", " ").trim().replaceAll("[.:]+$", "").trim();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v;
            }
        }
        return null;
    }

    private static String rtrim(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }
}
