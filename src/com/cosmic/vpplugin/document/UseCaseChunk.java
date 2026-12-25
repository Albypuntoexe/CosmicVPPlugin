package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Un singolo Use Case isolato dal documento dei requisiti, con la sua IDENTITA' ORIGINALE.
 *
 * E' l'unita' di lavoro del loop del {@code CosmicAiService}: l'LLM riceve solo {@link #scenarioText()}
 * (MAIN SCENARIO + Alternative flow + Exceptions, come negli esempi del professore), mentre
 * {@link #id}, {@link #name}, {@link #subsystem}, gli attori e le relazioni di include restano in Java:
 * l'identita' non passa MAI dall'LLM, quindi non puo' essere persa o rimappata su "UC1".
 */
public final class UseCaseChunk {

    /** Riga "numerata" di uno scenario: "1<TAB>Actor<TAB>frase", "5.a1 ..." oppure "3. frase". */
    public static final Pattern STEP_ROW = Pattern.compile("^\\s*(\\d+(?:\\.\\d+)*(?:\\.?[A-Za-z]\\d*)?)[.)]?[\\t ]+(.+)$");

    /** Intestazioni di sezione dello scenario (non sono frasi da misurare). */
    public static final Pattern SECTION_HEADER = Pattern.compile(
            "(?i)^\\s*(?:main\\s+(?:success\\s+)?scenario|basic\\s+flow|main\\s+flow|normal\\s+(?:flow|scenario)"
                    + "|alternat(?:ive|e)\\s+(?:flows?|scenarios?)\\b.*|exceptions?\\b.*|extensions?\\b.*)\\s*:?\\s*$");

    /** 1-based, ordine di apparizione nel documento. */
    public final int index;
    /** ID originale, es. "UC-GES-01.1". */
    public final String id;
    /** Nome originale, es. "Search for rooms". */
    public final String name;
    /** Riferimento del titolo nel documento (es. "F-GES-01.1"), null se assente o uguale all'id. */
    public final String reference;
    /** Modulo / sottosistema (titolo di livello piu' alto che contiene lo use case), null se non disponibile. */
    public final String subsystem;
    /**
     * v5.0 - AREA FUNZIONALE (raggruppamento genitore dello use case nel documento), es. "F-PRE-04: Commissioned rooms
     * management"; null se il documento non ne ha. Dipende SOLO dalla struttura dei titoli: l'LLM non la vede.
     */
    public final String functionalArea;
    /** Codice dell'area ("F-PRE-04", "F-PRE-07, 05, 06"), null se il titolo non ne ha. */
    public final String functionalAreaRef;
    /** Nome dell'area senza codice ("Commissioned rooms management"), null se il titolo non ne ha. */
    public final String functionalAreaName;
    /** Attori primari dichiarati nel documento (riga "Primary actor"), in ordine; vuota se non dichiarati. */
    public final List<String> primaryActors;
    /** ID degli use case citati con "Include UC-..." (non ancora validati contro l'elenco dei chunk). */
    public final List<String> includedIds;
    /**
     * v6.0 - Punti di estensione DICHIARATI da questo use case (riga "Extension points" della tabella, es.
     * "Step No. 3 - Insert new room"): testo grezzo, uno per voce. In UML l'extension point appartiene allo use case
     * BASE; la parte dopo "Step No. N -" e' il nome dello use case che lo estende.
     */
    public final List<String> declaredExtensionPoints;
    /**
     * v6.0 - Relazioni &lt;&lt;extend&gt;&gt; in cui QUESTO use case e' l'ESTENSIONE, gia' risolte contro gli use case del
     * documento (vedi {@code UseCaseChunker}): la freccia UML va da questo use case ({@code from}) allo use case base
     * ({@code to} = {@link ExtendRef#targetId}), con il nome dell'extension point. E' la stessa direzione di
     * {@code CosmicJsonModel.UseCase.extendsList} / {@code UseCaseDiagramGenerator.drawExtend}.
     */
    public final List<ExtendRef> extendsRefs;
    /** Righe del blocco da "MAIN SCENARIO" in poi: e' l'input dello Step 1 (Split). */
    public final List<String> scenarioLines;
    /**
     * v7.0 - Metadati della tabella del documento che prima andavano persi: descrizione, Entry Condition, "Generalization of" e
     * flag "abstract". {@link Meta#EMPTY} per i file di persistenza precedenti alla v7.0.
     */
    public final Meta meta;

    /** v7.0 - Metadati dichiarati nella tabella dello use case (immutabili). */
    public static final class Meta {
        public static final Meta EMPTY = new Meta(null, null, Collections.<String>emptyList(), false);

        /** Riga "Description" della tabella (null se assente). */
        public final String description;
        /** Riga "Entry Condition" della tabella (null se assente). */
        public final String entryCondition;
        /** Id citati dalla riga "Generalization of" (gli use case figli che SPECIALIZZANO questo); vuota se "N/A". */
        public final List<String> generalizesRefs;
        /** true se lo use case e' dichiarato astratto ("abstract" nel nome/descrizione oppure ha figli di generalizzazione). */
        public final boolean abstractUc;

        public Meta(String description, String entryCondition, List<String> generalizesRefs, boolean abstractUc) {
            this.description = blankToNull(description);
            this.entryCondition = blankToNull(entryCondition);
            this.generalizesRefs = Collections.unmodifiableList(new ArrayList<>(generalizesRefs == null
                    ? Collections.<String>emptyList() : generalizesRefs));
            this.abstractUc = abstractUc;
        }
    }

    /**
     * v8.0 (G-4) - Scenario PROPRIO di una sezione/package del documento (es. "F-PRE-00: Book a room"): la sezione non e' uno use case (in UML
     * resta un package), ma la sua tabella descrive un flusso completo che richiama altri use case ("Include UC-PRE-01", "Include UC-PRE-02").
     * Si misura come UN processo funzionale con gli use case inclusi espansi ([CosMet] par. 4.3: "each use case (including any included or
     * extended use cases) was analyzed as a single unit"; ground truth FP23, 27 CFP). Il processo e' mostrato sullo use case del package che lo
     * ospita (vedi {@code UseCaseMeasurer}): quello con lo stesso id della tabella della sezione, altrimenti il primo incluso associato
     * all'attore (regola R15 del paper UML del gruppo: lo use case associato al functional user e' il candidato processo funzionale).
     */
    public static final class SectionScenario {
        /** Lo scenario come chunk: id = codice della sezione ("F-PRE-00"), nome = nome della sezione, area = la sezione stessa. */
        public final UseCaseChunk chunk;
        /** Id scritto nella tabella della sezione ("UC-PRE-01"), null se assente. */
        public final String declaredId;

        public SectionScenario(UseCaseChunk chunk, String declaredId) {
            this.chunk = chunk;
            this.declaredId = declaredId == null || declaredId.trim().isEmpty() ? null : declaredId.trim();
        }

        @Override
        public String toString() {
            return "sectionScenario[" + chunk.id + " " + chunk.name + (declaredId == null ? "" : ", tabella " + declaredId) + "]";
        }
    }

    /** v6.0 - Una relazione &lt;&lt;extend&gt;&gt; verso lo use case base {@code targetId}, con il nome del punto di estensione. */
    public static final class ExtendRef {
        public final String targetId;
        public final String extensionPoint;

        public ExtendRef(String targetId, String extensionPoint) {
            this.targetId = targetId;
            this.extensionPoint = extensionPoint == null ? "" : extensionPoint;
        }

        @Override
        public String toString() {
            return "extend -> " + targetId + (extensionPoint.isEmpty() ? "" : " @ " + extensionPoint);
        }
    }
    /** Frasi del MAIN SCENARIO (solo testo della frase), per la descrizione dello use case in VP. */
    public final List<String> mainSentences;
    /** Frasi di Alternative flow / Exceptions, ognuna con prefisso "[sezione]". */
    public final List<String> otherSentences;
    /** Numero di righe-frase dello scenario (atteso minimo di sotto-processi: lo Split puo' solo aumentarle). */
    public final int sentenceCount;

    /**
     * v4.1 - Ricostruisce un chunk salvato nel sidecar (requisiti originali persistiti). Passa dal costruttore normale,
     * quindi {@link #mainSentences}, {@link #otherSentences} e {@link #sentenceCount} sono ricalcolati come all'import
     * del documento: nessun parsing viene duplicato o modificato.
     */
    public static UseCaseChunk restore(int index, String id, String name, String reference, String subsystem,
                                       List<String> primaryActors, List<String> includedIds, List<String> scenarioLines) {
        return restore(index, id, name, reference, subsystem, null, null, primaryActors, includedIds, scenarioLines);
    }

    /** v5.0 - Come sopra, con l'area funzionale (i file di persistenza precedenti non l'hanno: arriva null). */
    public static UseCaseChunk restore(int index, String id, String name, String reference, String subsystem,
                                       String functionalAreaRef, String functionalAreaName,
                                       List<String> primaryActors, List<String> includedIds, List<String> scenarioLines) {
        return new UseCaseChunk(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName,
                primaryActors, includedIds, scenarioLines);
    }

    /**
     * v6.0 - Come sopra, con gli extension point dichiarati e le relazioni &lt;&lt;extend&gt;&gt; risolte (i file precedenti
     * alla v6.0 non li hanno: arrivano liste vuote).
     */
    public static UseCaseChunk restore(int index, String id, String name, String reference, String subsystem,
                                       String functionalAreaRef, String functionalAreaName,
                                       List<String> primaryActors, List<String> includedIds,
                                       List<String> declaredExtensionPoints, List<ExtendRef> extendsRefs,
                                       List<String> scenarioLines) {
        return new UseCaseChunk(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName,
                primaryActors, includedIds, declaredExtensionPoints, extendsRefs, scenarioLines);
    }

    UseCaseChunk(int index, String id, String name, String reference, String subsystem,
                 String functionalAreaRef, String functionalAreaName,
                 List<String> primaryActors, List<String> includedIds, List<String> scenarioLines) {
        this(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName,
                primaryActors, includedIds, Collections.<String>emptyList(), Collections.<ExtendRef>emptyList(), scenarioLines);
    }

    /** v7.0 - Come sopra, con i metadati della tabella (i file precedenti alla v7.0 non li hanno: arriva {@link Meta#EMPTY}). */
    public static UseCaseChunk restore(int index, String id, String name, String reference, String subsystem,
                                       String functionalAreaRef, String functionalAreaName,
                                       List<String> primaryActors, List<String> includedIds,
                                       List<String> declaredExtensionPoints, List<ExtendRef> extendsRefs,
                                       List<String> scenarioLines, Meta meta) {
        return new UseCaseChunk(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName,
                primaryActors, includedIds, declaredExtensionPoints, extendsRefs, scenarioLines, meta);
    }

    UseCaseChunk(int index, String id, String name, String reference, String subsystem,
                 String functionalAreaRef, String functionalAreaName,
                 List<String> primaryActors, List<String> includedIds,
                 List<String> declaredExtensionPoints, List<ExtendRef> extendsRefs, List<String> scenarioLines) {
        this(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName, primaryActors, includedIds,
                declaredExtensionPoints, extendsRefs, scenarioLines, Meta.EMPTY);
    }

    UseCaseChunk(int index, String id, String name, String reference, String subsystem,
                 String functionalAreaRef, String functionalAreaName,
                 List<String> primaryActors, List<String> includedIds,
                 List<String> declaredExtensionPoints, List<ExtendRef> extendsRefs, List<String> scenarioLines, Meta meta) {
        this.meta = meta == null ? Meta.EMPTY : meta;
        this.index = index;
        this.id = id;
        this.name = name;
        this.reference = reference;
        this.subsystem = subsystem;
        this.functionalAreaRef = blankToNull(functionalAreaRef);
        this.functionalAreaName = blankToNull(functionalAreaName);
        this.functionalArea = this.functionalAreaRef == null ? this.functionalAreaName
                : (this.functionalAreaName == null ? this.functionalAreaRef : this.functionalAreaRef + ": " + this.functionalAreaName);
        this.primaryActors = Collections.unmodifiableList(new ArrayList<>(primaryActors));
        this.includedIds = Collections.unmodifiableList(new ArrayList<>(includedIds));
        this.declaredExtensionPoints = Collections.unmodifiableList(new ArrayList<>(declaredExtensionPoints));
        this.extendsRefs = Collections.unmodifiableList(new ArrayList<>(extendsRefs));
        this.scenarioLines = Collections.unmodifiableList(new ArrayList<>(scenarioLines));

        List<String> main = new ArrayList<>();
        List<String> other = new ArrayList<>();
        boolean inMain = true;
        String sectionLabel = "";
        int count = 0;
        for (String line : scenarioLines) {
            Matcher row = STEP_ROW.matcher(line);
            if (!row.matches() && SECTION_HEADER.matcher(line).matches()) {
                String h = line.trim().replaceAll("\\s+", " ");
                inMain = h.toLowerCase().matches("^(?:main|basic|normal).*");
                sectionLabel = h.length() > 70 ? h.substring(0, 70) + "..." : h;
                continue;
            }
            if (row.matches()) {
                count++;
                String sentence = lastCell(row.group(2));
                if (inMain) {
                    main.add(sentence);
                } else {
                    other.add("[" + sectionLabel + "] " + sentence);
                }
            }
        }
        this.mainSentences = Collections.unmodifiableList(main);
        this.otherSentences = Collections.unmodifiableList(other);
        this.sentenceCount = count;
    }

    /** v6.0 - Copia di questo chunk con le relazioni &lt;&lt;extend&gt;&gt; risolte (i chunk sono immutabili). */
    public UseCaseChunk withExtendsRefs(List<ExtendRef> refs) {
        return new UseCaseChunk(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName,
                primaryActors, includedIds, declaredExtensionPoints, refs, scenarioLines, meta);
    }

    /** v7.0 - Copia di questo chunk con i metadati della tabella (descrizione, entry condition, generalizzazione). */
    public UseCaseChunk withMeta(Meta newMeta) {
        return new UseCaseChunk(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName,
                primaryActors, includedIds, declaredExtensionPoints, extendsRefs, scenarioLines, newMeta);
    }

    /**
     * v7.0 - Copia di questo chunk con uno scenario diverso (stessa identita'). Serve a misurare lo scenario ESPANSO (frammenti inclusi
     * sostituiti al punto di include, requisiti ereditati dal genitore astratto) senza toccare il chunk originale, che resta quello
     * salvato nel sidecar come requisito.
     */
    public UseCaseChunk withScenarioLines(List<String> newLines) {
        return new UseCaseChunk(index, id, name, reference, subsystem, functionalAreaRef, functionalAreaName,
                primaryActors, includedIds, declaredExtensionPoints, extendsRefs, newLines, meta);
    }

    // ------------------------------------------------------------------ v7.0: righe-step strutturate

    /** Una riga numerata dello scenario, scomposta (etichetta, colonna attore, testo, sezione). */
    public static final class StepRow {
        /** Etichetta originale ("1", "5.a1", "7.i2"). */
        public final String label;
        /** Colonna "attore" della riga tabellare (puo' contenere piu' attori: "Hotel manager, Operator"); null se assente. */
        public final String actor;
        public final String text;
        /** Intestazione di sezione corrente ("MAIN SCENARIO", "Alternative flow no. 1", "Exceptions"...), "" se nessuna. */
        public final String section;
        /** true se la riga e' nel MAIN SCENARIO. */
        public final boolean main;

        public StepRow(String label, String actor, String text, String section, boolean main) {
            this.label = label;
            this.actor = actor;
            this.text = text;
            this.section = section;
            this.main = main;
        }

        /** Numero del passo del main scenario a cui la riga si riferisce ("5.a1" -> 5), -1 se non ricavabile. */
        public int baseStep() {
            Matcher m = Pattern.compile("^(\\d+)").matcher(label == null ? "" : label.trim());
            return m.find() ? Integer.parseInt(m.group(1)) : -1;
        }

        /** Riga nello stesso formato dello scenario del documento ("label&lt;TAB&gt;attore&lt;TAB&gt;testo"). */
        public String toLine() {
            return actor == null || actor.trim().isEmpty() ? label + ". " + text : label + "\t" + actor + "\t" + text;
        }
    }

    /**
     * Il testo da mostrare e da scrivere in VP: ogni riga dello scenario, anche quelle senza numero ("- The user selects..."), che
     * {@link #mainSentences} e {@link #otherSentences} non contengono (P-10.1.101).
     * @param main true = scenario principale; false = le altre sezioni, con "[sezione]" davanti
     */
    public List<String> sentences(boolean main) {
        List<String> out = new ArrayList<>();
        for (StepRow r : stepRows()) {
            if (r.main != main) continue;
            String section = r.section.length() > 70 ? r.section.substring(0, 70) + "..." : r.section;
            out.add(main || section.isEmpty() ? r.text : "[" + section + "] " + r.text);
        }
        return out;
    }

    /** Le righe-step dello scenario con intestazioni di sezione (le intestazioni stesse non sono righe). */
    public List<StepRow> stepRows() {
        return parseRows(scenarioLines);
    }

    /**
     * Scompone righe di scenario ("1\tAttore\ttesto", "5.a1. testo", intestazioni di sezione) in {@link StepRow}. Statico perche' lo
     * usa anche la ri-misura da Visual Paradigm, che parte dal testo della descrizione e non da un chunk.
     */
    public static List<StepRow> parseRows(List<String> lines) {
        List<StepRow> out = new ArrayList<>();
        boolean inMain = true;
        String section = "";
        boolean sawNumbered = false;
        int freeCounter = 0;
        for (String raw : lines) {
            String line = raw == null ? "" : raw.replace('\u00A0', ' ');
            if (line.trim().isEmpty() || line.trim().equals("###")) continue;
            Matcher row = STEP_ROW.matcher(line);
            if (!row.matches() && SECTION_HEADER.matcher(line).matches()) {
                String h = line.trim().replaceAll("\\s+", " ");
                inMain = h.toLowerCase().matches("^(?:main|basic|normal).*");
                section = h;
                continue;
            }
            if (row.matches()) {
                sawNumbered = true;
                String rest = row.group(2);
                int tab = rest.lastIndexOf('\t');
                String actor = tab >= 0 ? rest.substring(0, tab).trim() : null;
                out.add(new StepRow(row.group(1), actor == null || actor.isEmpty() ? null : actor, lastCell(rest), section, inMain));
                continue;
            }
            Matcher bullet = BULLET_ROW.matcher(line);
            if (bullet.matches()) {
                // elenco puntato (descrizione scritta a mano su VP, o "- [Alternative flow] frase" generato dal plugin): l'etichetta
                // "0.bN" ha base 0, quindi il flusso si attacca all'ultimo processo (nessun passo del main scenario con base 0)
                String text = bullet.group(1).trim();
                String rowSection = section;
                boolean rowMain = inMain;
                Matcher tag = SECTION_TAG.matcher(text);
                if (tag.matches()) {
                    rowSection = tag.group(1).trim();
                    text = tag.group(2).trim();
                    rowMain = rowSection.toLowerCase().matches("^(?:main|basic|normal).*");
                }
                if (!text.isEmpty()) out.add(new StepRow("0.b" + (++freeCounter), null, text, rowSection, rowMain));
                continue;
            }
            if (sawNumbered && !out.isEmpty()) {
                // riga di continuazione di una frase andata a capo
                StepRow last = out.remove(out.size() - 1);
                out.add(new StepRow(last.label, last.actor, last.text + " " + line.trim(), last.section, last.main));
            } else {
                out.add(new StepRow("0.t" + (++freeCounter), null, line.trim(), section, inMain));    // testo non numerato: una frase per riga
            }
        }
        return out;
    }

    private static final Pattern BULLET_ROW = Pattern.compile("^\\s*[-*\u2022]\\s+(.+)$");
    /** "[Alternative flow no. 1] frase": prefisso di sezione scritto dal plugin nelle frasi dei flussi alternativi. */
    private static final Pattern SECTION_TAG = Pattern.compile("^\\[([^\\]]{1,120})\\]\\s*(.*)$");

    /** Sentenza "Include UC-XXX (...)" a inizio frase (case-insensitive): l'id citato, altrimenti null. */
    private static final Pattern INCLUDE_STEP = Pattern.compile(
            "(?i)^\\s*include[sd]?\\s+(?:the\\s+)?(?:use\\s+case\\s+)?(UC[-_]?[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*)");

    /**
     * v7.4 - Trattini tipografici (U+2010-U+2015, meno U+2212, varianti a larghezza piena) -&gt; "-". CAUSA REALE di piu' errori del run v7.3:
     * il documento Albergate scrive gli id con il trattino NON separabile U+2011 ("UC‑GES‑03.4.1"), che le espressioni regolari degli id
     * ({@code UC[-_]?...}) non riconoscevano. Le righe "Include UC‑..." arrivavano quindi all'LLM come passi misurabili (UC-PRE-02: Entry su
     * una riga di include; UC-GES-05.2: triggering event = richiamo di UC-GES-02.1).
     */
    public static String normalizeDashes(String s) {
        return s == null ? null : s.replaceAll("[\u2010\u2011\u2012\u2013\u2014\u2015\u2212\uFE58\uFE63\uFF0D]", "-");
    }

    /** Id dello use case incluso se {@code sentence} e' una riga di include ("Include UC-PRE-02.1 (Select customer)"), altrimenti null. */
    public static String includeTargetOf(String sentence) {
        if (sentence == null) return null;
        Matcher m = INCLUDE_STEP.matcher(normalizeDashes(sentence));
        if (!m.find()) return null;
        return m.group(1).replaceAll("[.\\-_]+$", "");
    }

    /** v10.1.2 (P-10.1.12): riga di richiamo di un'estensione scritta dalla misura, "Extend [id] (testo del documento)". */
    private static final Pattern EXTEND_CALL = Pattern.compile("^\\s*Extend\\s+\\[([^\\]]+)\\]\\s*\\(");

    /** La riga di richiamo dell'estensione {@code id}: il testo del documento resta fra parentesi. */
    public static String extendCallRow(String id, String text) {
        return "Extend [" + id + "] (" + (text == null ? "" : text.trim()) + ")";
    }

    /** Id dell'estensione richiamata se {@code sentence} e' una riga {@link #extendCallRow}, altrimenti null. */
    public static String extendCallTargetOf(String sentence) {
        if (sentence == null) return null;
        Matcher m = EXTEND_CALL.matcher(sentence);
        return m.find() ? m.group(1).trim() : null;
    }

    /**
     * v10.1.2 (P-10.1.12): id dello use case richiamato se {@code sentence} e' una riga di include o di richiamo di un'estensione, altrimenti null.
     * Le due righe non hanno movimenti propri e non sono l'evento scatenante; solo quelle di include si espandono (C4).
     */
    public static String callTargetOf(String sentence) {
        String t = includeTargetOf(sentence);
        return t != null ? t : extendCallTargetOf(sentence);
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static String lastCell(String rest) {
        int tab = rest.lastIndexOf('\t');
        return (tab >= 0 ? rest.substring(tab + 1) : rest).trim();
    }

    /** Testo inviato allo Step 1 (Split): lo scenario completo, una riga per frase/intestazione. */
    public String scenarioText() {
        return String.join("\n", scenarioLines);
    }

    /**
     * Rete di sicurezza contro il "Context Window Exceeded": se lo scenario supera {@code maxChars}
     * viene diviso in parti, preferibilmente ai confini di sezione (Alternative flow / Exceptions) e
     * altrimenti riga per riga, RIPETENDO in testa a ogni parte l'intestazione di sezione corrente.
     * Tutte le parti appartengono allo stesso use case (stessa identita'): il service ne fonde le misure.
     * Per i documenti reali (Albergate: max ~2.700 caratteri per use case) restituisce un'unica parte.
     */
    public List<String> toParts(int maxChars) {
        String full = scenarioText();
        if (full.length() <= maxChars) {
            return Collections.singletonList(full);
        }
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        String section = null;
        for (String line : scenarioLines) {
            boolean header = !STEP_ROW.matcher(line).matches() && SECTION_HEADER.matcher(line).matches();
            if (header) {
                section = line;
                if (cur.length() > maxChars * 0.6) {      // meglio spezzare qui che in mezzo a una sezione
                    parts.add(cur.toString().trim());
                    cur.setLength(0);
                }
            }
            for (String piece : wrapLine(line, maxChars / 2)) {
                if (cur.length() > 0 && cur.length() + piece.length() + 1 > maxChars) {
                    parts.add(cur.toString().trim());
                    cur.setLength(0);
                    if (section != null && !header) {
                        cur.append(section).append('\n');
                    }
                }
                cur.append(piece).append('\n');
            }
        }
        if (cur.toString().trim().length() > 0) {
            parts.add(cur.toString().trim());
        }
        return parts;
    }

    /** Spezza una riga enorme ai confini di frase; come ultima risorsa taglia a dimensione fissa. */
    private static List<String> wrapLine(String line, int max) {
        if (line.length() <= max) {
            return Collections.singletonList(line);
        }
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String sentence : line.split("(?<=[.!?])\\s+")) {
            while (sentence.length() > max) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                out.add(sentence.substring(0, max));
                sentence = sentence.substring(max);
            }
            if (cur.length() > 0 && cur.length() + sentence.length() + 1 > max) {
                out.add(cur.toString());
                cur.setLength(0);
            }
            if (cur.length() > 0) {
                cur.append(' ');
            }
            cur.append(sentence);
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    @Override
    public String toString() {
        return "[" + id + "] " + name + (functionalArea != null ? " (" + functionalArea + ")"
                : subsystem != null ? " (" + subsystem + ")" : "");
    }
}
