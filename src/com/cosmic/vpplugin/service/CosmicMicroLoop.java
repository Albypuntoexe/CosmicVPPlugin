package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v4.0 - MICRO-LOOP: il motore di misura dello Step 2 (Measure).
 *
 * <h3>Perche' esiste</h3>
 * Prima l'intero output dello Step 1 (lo use case diviso in decine di frasi) veniva dato all'LLM in UNA chiamata
 * che doveva restituire un grosso JSON. Un modello locale da 20B tende ad "impigrirsi": riassume, salta frasi,
 * lascia "No data movement" dove c'e' un movimento. Qui l'LLM non misura MAI uno use case intero:
 * <ol>
 *   <li>l'output testuale dello Step 1 viene parsato in Java in una lista di frasi ({@link #parseSentences});</li>
 *   <li>per OGNI frase si fa una chiamata LLM indipendente che deve rispondere solo su quella frase (lo scenario
 *       intero e' presente solo come contesto, con la riga target marcata);</li>
 *   <li>i micro-risultati vengono uniti in Java in un unico {@link FunctionalProcess} (una riga per frase, nello
 *       stesso ordine: il numero di sotto-processi e' per costruzione uguale al numero di frasi).</li>
 * </ol>
 *
 * <h3>Gestione degli errori</h3>
 * Per ogni frase: un tentativo normale + UN retry con un promemoria di formato piu' severo (a temperature 0 lo stesso
 * identico prompt darebbe la stessa risposta). Se anche il retry fallisce la frase viene registrata come
 * {@link SubProcess#unmeasured} (nessun data movement, evidenziata in UI per la correzione manuale) e si passa
 * alla successiva. Se N frasi CONSECUTIVE falliscono per errore di rete/HTTP (LM Studio spento?) la misura dello
 * use case viene interrotta con {@link IOException}, invece di aspettare i backoff di centinaia di frasi.
 *
 * <h3>Rete di sicurezza sullo Step 1</h3>
 * Lo Split puo' solo AUMENTARE il numero di frasi. Se restituisce meno righe di quante ne aveva lo scenario
 * originale ha troncato: si usano le righe originali (meno granulari, ma nessuna frase persa).
 *
 * La classe e' pura Java: nessuna dipendenza da Swing, dall'Open API di VP o dall'HTTP (il trasporto e' iniettato
 * con {@link LlmCall}), quindi e' testabile fuori da Visual Paradigm.
 */
public final class CosmicMicroLoop {

    /** Trasporto verso l'LLM (nel plugin: {@code CosmicAiService::callLlmWithRetry}). */
    @FunctionalInterface
    public interface LlmCall {
        String call(String systemPrompt, String userPrompt) throws IOException, InterruptedException;

        /**
         * v10.1 (fase 3) - Come {@link #call(String, String)} con lo schema JSON della risposta attesa (null per le risposte testuali). Il
         * trasporto lo usa solo se {@link MeasureConfig#jsonSchema} lo chiede; per default lo ignora.
         */
        default String call(String systemPrompt, String userPrompt, String jsonSchema) throws IOException, InterruptedException {
            return call(systemPrompt, userPrompt);
        }
    }

    /** Callback di avanzamento/annullamento. Tutte le implementazioni vengono chiamate sul thread di lavoro. */
    public interface Observer {
        /** Prima di misurare la frase {@code index} (1-based) di {@code total}. */
        void onSentence(int index, int total, String sentence);

        void onLog(String message);

        /** Deve lanciare un'eccezione unchecked se l'utente ha annullato l'analisi. */
        void checkCancelled();
    }

    /** Una frase atomica estratta dall'output dello Step 1. */
    public static final class Sentence {
        /** 1-based, ordine di apparizione. */
        public final int index;
        /** Testo della frase (senza numero, senza colonna attore, senza intestazioni). */
        public final String text;
        /** Colonna "attore" delle righe tabellari ("1\tDoctor\tfrase"), null se assente. */
        public final String actorHint;
        /** Ultima intestazione di sezione incontrata (MAIN SCENARIO, Alternative flow no. 1, Exceptions...), "" se nessuna. */
        public final String section;
        /** v7.0 - Etichetta originale della riga ("3", "5.a1"), null se la riga non era numerata. */
        public final String label;

        Sentence(int index, String text, String actorHint, String section, String label) {
            this.index = index;
            this.text = text;
            this.actorHint = actorHint;
            this.section = section;
            this.label = label;
        }

        /**
         * v7.2 - true se la frase appartiene al flusso principale: sezione vuota o "Main/Basic/Normal scenario/flow" (e nessuna etichetta
         * di flusso alternativo "5.a1"). Le sezioni "Alternative flow..." ed "Exceptions" non sono flusso principale.
         */
        public boolean isMainFlow() {
            if (section != null && !section.trim().isEmpty()) {
                return MAIN_SECTION.matcher(section.trim()).find();
            }
            return label == null || !ALT_LABEL.matcher(label.trim()).matches();
        }

        /**
         * v7.0 - true se la frase e' un "Include UC-..." (use case incluso: si misura per conto suo, qui nessun data movement). v10.1.2
         * (P-10.1.12): anche una riga di richiamo di un'estensione ("Extend [id] (...)"), che non ha movimenti propri.
         */
        public boolean isInclude() {
            return com.cosmic.vpplugin.document.UseCaseChunk.callTargetOf(text) != null;
        }
    }

    /** Esito della misura di UN functional process. */
    public static final class Result {
        public final FunctionalProcess functionalProcess = new FunctionalProcess();
        public int sentences;
        /** Frasi per cui e' servito il retry (riuscito o meno). */
        public int retried;
        /** Frasi non misurate neanche dopo il retry. */
        public final List<String> failed = new ArrayList<>();
        /** true se lo Split ha troncato e si sono usate le righe originali. */
        public boolean splitFallback;
        /** v7.0 - Note di normalizzazione (es. Entry scartata perche' il click apre solo una form, Read implicita) da mostrare nel log e nella descrizione dello use case. */
        public final List<String> notes = new ArrayList<>();
        /** v7.0 - Etichetta originale (o null) di ogni sotto-processo, nello stesso ordine di {@code functionalProcess.subProcesses}. */
        public final List<String> labels = new ArrayList<>();
    }

    /** Micro-risultato di una frase. */
    static final class Movement {
        final String functionalUser;
        /** "E" | "X" | "R" | "W" | null (= nessun data movement). */
        final String type;
        final String dataGroup;
        final String objectOfInterest;

        Movement(String functionalUser, String type, String dataGroup, String objectOfInterest) {
            this.functionalUser = functionalUser;
            this.type = type;
            this.dataGroup = dataGroup;
            this.objectOfInterest = objectOfInterest;
        }
    }

    private static final Pattern MAIN_SECTION = Pattern.compile("(?i)^(?:main|basic|normal)\\b");
    private static final Pattern ALT_LABEL = Pattern.compile("(?i)^\\d+(?:\\.\\d+)*\\.?[a-h]\\d*$");

    /** Frasi consecutive con errore di trasporto dopo le quali si abbandona lo use case. */
    static final int MAX_CONSECUTIVE_TRANSPORT_FAILURES = 3;
    /** Tentativi per frase: normale + retry con promemoria severo. */
    static final int ATTEMPTS_PER_SENTENCE = 2;

    private final LlmCall llm;
    private final Observer observer;
    private final String systemPrompt = CosmicPrompts.systemMicroMeasure();
    /** v10.1 (fase 3) - Come si chiede la misura all'LLM: per frase (default) o per processo ({@link MeasureConfig.Mode}). */
    private MeasureConfig.Mode mode = MeasureConfig.current().mode;

    /** v8.0 (P-7.5.6) - Celle "attore" note (attori dichiarati dello use case): servono a separarle dal testo del passo. */
    private final java.util.Set<String> knownActorCells = new java.util.LinkedHashSet<>();
    /** I componenti esterni a cui questo processo chiede qualcosa (P-10.1.68): le loro risposte sono Entry. */
    private final java.util.Set<String> requestedComponents = new java.util.LinkedHashSet<>();

    public CosmicMicroLoop(LlmCall llm, Observer observer) {
        this.llm = llm;
        this.observer = observer;
    }

    /** v8.0 (P-7.5.7) - Catalogo degli oggetti di interesse del documento (archivi nominati): coerenza dei nomi. */
    private com.cosmic.vpplugin.document.ObjectCatalog objectCatalog;

    /** v10.1 (fase 3) - Granularita' della chiamata di misura (per default quella di {@link MeasureConfig#current()}). */
    public CosmicMicroLoop withMode(MeasureConfig.Mode mode) {
        if (mode != null) this.mode = mode;
        return this;
    }

    /** v8.0 (P-7.5.7) - Oggetti di interesse del documento: i nomi degli OOI vengono ricondotti al catalogo (nessuna deduplica). */
    public CosmicMicroLoop withObjectCatalog(com.cosmic.vpplugin.document.ObjectCatalog catalog) {
        this.objectCatalog = catalog;
        return this;
    }

    /** v8.0 - Attori dichiarati dello use case (nomi del catalogo), da riconoscere come cella iniziale di una riga dello Split. */
    public CosmicMicroLoop withKnownActors(java.util.Collection<String> actors) {
        if (actors != null) for (String a : actors) if (a != null && !a.trim().isEmpty()) knownActorCells.add(a.trim());
        return this;
    }

    // ======================================================================
    // Loop principale
    // ======================================================================

    /**
     * Misura un functional process frase per frase.
     *
     * @param fpName       nome (es. nome dello use case), usato nei prompt
     * @param splitText    output testuale dello Step 1 (Split)
     * @param originalText scenario originale inviato allo Step 1: serve alla rete di sicurezza e come ripiego
     *                     se lo Split e' vuoto o non interpretabile
     * @throws IOException se l'LLM e' irraggiungibile ({@link #MAX_CONSECUTIVE_TRANSPORT_FAILURES} frasi di fila)
     *                     o se non si individua nessuna frase
     */
    public Result measure(String fpName, String splitText, String originalText) throws IOException, InterruptedException {
        Result result = new Result();

        List<Sentence> original = parseSentences(originalText);
        // v8.0 (P-7.5.6) - le celle "attore" della tabella del documento: se lo Split le incolla al testo con uno spazio, si separano
        java.util.Set<String> knownCells = new java.util.LinkedHashSet<>();
        for (Sentence o : original) if (o.actorHint != null) knownCells.add(o.actorHint);
        knownCells.addAll(knownActorCells);
        original = parseSentences(originalText, knownCells);
        List<Sentence> sentences = parseSentences(splitText, knownCells);
        if (!sentences.isEmpty() && !original.isEmpty() && splitText != originalText && !sharesWords(sentences, original)) {
            // v10.1.2 (P-10.1.11): una risposta dello Split che non ha nessuna parola significativa del testo ricevuto non ne e' una divisione
            // (un rifiuto, "I'm sorry, but I can't complete that request."): si misurano le righe originali
            observer.onLog("Split non affidabile (nessuna parola in comune con lo scenario ricevuto: \"" + abbreviate(splitText, 60)
                    + "\"): uso le righe originali.");
            result.splitFallback = true;
            sentences = original;
        }
        if (sentences.isEmpty() || sentences.size() < original.size()) {
            if (!original.isEmpty()) {
                result.splitFallback = true;
                observer.onLog("Split non affidabile (" + sentences.size() + " frasi contro " + original.size()
                        + " righe originali): uso le righe originali.");
                sentences = original;
            }
        }
        if (sentences.isEmpty()) {
            throw new IOException(Msg.get("note.noSentence"));
        }
        // v8.0 (G-2) - le righe "Include UC-X" sono i punti in cui si inseriscono i movimenti degli inclusi: se lo Split le ha riscritte in prosa
        // (run v7.5, UC-GES-03.4: "Include UC-GES-03.4.1 (Insertion of the new customer details ...)" -> "The system inserts the new customer
        // details ..."), si ripristinano dal testo originale, cosi' non vengono misurate due volte e il punto di include non si perde
        sentences = restoreIncludeRows(sentences, original, result.notes);
        sentences = restoreLostText(sentences, original, result.notes);

        requestedComponents.clear();
        for (Sentence s : sentences) {
            String c = StepAnalyzer.requestedComponent(s.text);
            if (c != null) requestedComponents.add(c);
        }

        final int total = sentences.size();
        result.sentences = total;
        final String[] contextLines = renderContextLines(sentences);
        final List<StepAnalyzer.Row> rows = toRows(sentences);

        int consecutiveTransportFailures = 0;
        IOException lastTransportError = null;
        final List<Hint> hints = new ArrayList<>(total);       // v7.3: suggerimento di ogni frase (serve alla verifica dei nomi del dominio)

        if (mode != MeasureConfig.Mode.MICRO) {
            // v10.1 (fase 3) - una chiamata per processo; poi le stesse correzioni deterministiche del Micro-Loop
            measureWholeProcess(fpName, sentences, contextLines, rows, hints, result);
            result.functionalProcess.triggeringEvent = triggeringEventOf(sentences.get(0));
            sanitizeDomainNames(result, hints, sentences, objectCatalog);
            if (IMPLICIT_READ_FOR_PRINT_OR_CALC) addImplicitReads(result, sentences);
            return result;
        }

        for (Sentence s : sentences) {
            observer.checkCancelled();
            observer.onSentence(s.index, total, s.text);

            if (s.isInclude()) {
                // v8.0 - riga di include: nessuna chiamata LLM e nessun data movement PROPRIO. Lo use case incluso e' misurato una sola volta
                // e i suoi movimenti vengono inseriti dopo questa riga ({@link IncludedMovements}).
                SubProcess inc = new SubProcess();
                inc.step = result.functionalProcess.subProcesses.size() + 1;
                inc.description = s.text;
                result.functionalProcess.subProcesses.add(inc);
                result.labels.add(s.label);
                hints.add(Hint.NONE);
                continue;
            }

            // v7.2 - Suggerimento deterministico (StepAnalyzer) per questa frase, in base alle frasi che la circondano.
            final Hint hint = hintFor(rows, s.index - 1);
            final String user = CosmicPrompts.userMeasureSentence(fpName, contextFor(contextLines, s.index), s.index, s.text, hint.text);

            Movement movement = null;
            boolean transportFailure = false;

            for (int attempt = 1; attempt <= ATTEMPTS_PER_SENTENCE && movement == null; attempt++) {
                observer.checkCancelled();
                if (attempt > 1) result.retried++;
                String prompt = attempt == 1 ? user : user + CosmicPrompts.USER_MICRO_STRICT_SUFFIX;
                try {
                    String raw = llm.call(systemPrompt, prompt, CosmicPrompts.SCHEMA_MOVEMENT);
                    movement = parseMovement(raw);
                    transportFailure = false;
                    if (movement == null) {
                        observer.onLog("Frase " + s.index + "/" + total + ": risposta non interpretabile"
                                + (attempt < ATTEMPTS_PER_SENTENCE ? ", retry con promemoria di formato." : "."));
                    }
                } catch (IOException e) {
                    transportFailure = true;
                    lastTransportError = e;
                    observer.onLog("Frase " + s.index + "/" + total + ": errore LLM (" + e.getMessage() + ")"
                            + (attempt < ATTEMPTS_PER_SENTENCE ? ", retry." : "."));
                }
            }

            if (movement != null) {
                movement = enforceRules(s, hint, movement, user, total, result);
            }

            if (movement != null) {
                consecutiveTransportFailures = 0;
                for (Movement m : movementsOf(s, hint, movement, total, result)) addMeasured(s, hint, m, hints, result);
            } else {
                SubProcess sp = new SubProcess();
                sp.step = result.functionalProcess.subProcesses.size() + 1;
                sp.description = s.text;
                sp.unmeasured = true;
                result.failed.add(s.index + ". " + s.text);
                observer.onLog("Frase " + s.index + "/" + total + " NON misurata (registrata senza data movement): " + abbreviate(s.text, 90));
                if (transportFailure) {
                    if (++consecutiveTransportFailures >= MAX_CONSECUTIVE_TRANSPORT_FAILURES) {
                        throw new IOException(Msg.get("note.noAnswers", MAX_CONSECUTIVE_TRANSPORT_FAILURES,
                                lastTransportError == null ? "" : lastTransportError.getMessage()), lastTransportError);
                    }
                } else {
                    consecutiveTransportFailures = 0;     // l'LLM risponde, solo non nel formato atteso
                }
                result.functionalProcess.subProcesses.add(sp);
                result.labels.add(s.label);
                hints.add(hint);
            }
        }

        result.functionalProcess.triggeringEvent = triggeringEventOf(sentences.get(0));
        sanitizeDomainNames(result, hints, sentences, objectCatalog);
        if (IMPLICIT_READ_FOR_PRINT_OR_CALC) addImplicitReads(result, sentences);
        return result;
    }

    /** Aggiunge al processo un movimento della frase (o la frase senza movimento). */
    private static void addMeasured(Sentence s, Hint hint, Movement m, List<Hint> hints, Result result) {
        SubProcess sp = new SubProcess();
        sp.step = result.functionalProcess.subProcesses.size() + 1;
        sp.description = s.text;
        sp.dataMovementType = m.type;
        sp.dataGroup = m.dataGroup;
        sp.objectOfInterest = m.objectOfInterest;
        sp.functionalUser = m.functionalUser;
        if (sp.functionalUser == null && "E".equals(m.type)) sp.functionalUser = firstActor(s.actorHint);     // l'Entry arriva dall'attore della riga
        result.functionalProcess.subProcesses.add(sp);
        result.labels.add(s.label);
        hints.add(hint);
    }

    /**
     * I movimenti di una frase misurata: di solito quello trovato. Se la frase elenca piu' cose o contiene piu' azioni, una seconda domanda
     * chiede quali ({@link CompoundSentence}, SPECIFICA C6). Con meno di due parti valide, o senza risposta, resta quello trovato.
     */
    private List<Movement> movementsOf(Sentence s, Hint hint, Movement first, int total, Result result) throws InterruptedException {
        List<Movement> one = Collections.singletonList(first);
        if (first.type == null) return one;
        boolean message = CosmicMicroLoop.isMessageName(first);
        if (!CompoundSentence.isCandidate(s.text, message)) return one;
        boolean software = CompoundSentence.softwareActs(s.actorHint, s.text, knownActorCells, first.type);
        observer.checkCancelled();
        List<Movement> parts = new ArrayList<>();
        try {
            String raw = llm.call(CosmicPrompts.SYSTEM_COMPOUND, CosmicPrompts.userCompound(s.text, software));
            for (Movement p : CompoundSentence.parts(raw, s.text, software, first.type, objectCatalog)) {
                String user = p.functionalUser != null ? p.functionalUser : p.type.equals(first.type) ? first.functionalUser : null;
                Movement named = new Movement(user, p.type, p.dataGroup, p.objectOfInterest);
                Movement m = enforceRules(s, hint, named, null, total, result, false);
                if (m.type != null) parts.add(m);
            }
        } catch (IOException e) {
            observer.onLog("Frase " + s.index + "/" + total + ": domanda sulla frase composta non riuscita (" + e.getMessage() + "), tengo la prima misura.");
        }
        if (parts.size() < 2) return one;
        StringBuilder list = new StringBuilder();
        for (Movement m : parts) list.append(list.length() == 0 ? "" : ", ").append(m.type).append(' ').append(m.dataGroup);
        result.notes.add(Msg.get("note.compound", abbreviate(s.text, 60), list));
        observer.onLog("Frase " + s.index + "/" + total + ": " + parts.size() + " movimenti (" + list + ").");
        return parts;
    }

    private static boolean isMessageName(Movement m) {
        SubProcess sp = new SubProcess();
        sp.dataMovementType = m.type;
        sp.dataGroup = m.dataGroup;
        sp.objectOfInterest = m.objectOfInterest;
        return isMessageMovement(sp);
    }

    // ======================================================================
    // v7.2 - Regole deterministiche (da prompt.py) applicate alla risposta dell'LLM
    // ======================================================================

    /**
     * v7.2 - Per le frasi che STAMPANO o CALCOLANO (UC "Print total bill") la sorgente dei dati e' l'archivio: se nel processo non c'e'
     * gia' una Read dello stesso oggetto, si inserisce una Read IMPLICITA prima dell'Exit. Disattivabile: e' una scelta di misura
     * (la frase dice "usando le informazioni gia' presenti sullo schermo"), dichiarata nel sotto-processo e nelle note del risultato.
     *
     * <p>v8.0 (P-8.0.1) - DISATTIVATA: il ground truth la smentisce in tutti i casi in cui scattava. FP62 "Print total bill" (3 CFP: Entry,
     * Exit del conto, messaggio) non conta alcuna Read per "displays the bill using the information already present on the screen"; FP58
     * "Telephone bill" (8 CFP) conta solo la Read esplicita "looks up the telephone bill". I dati gia' mostrati dal processo non vengono riletti:
     * la sorgente e' l'Entry/la Read esplicita del processo stesso.</p>
     */
    public static final boolean IMPLICIT_READ_FOR_PRINT_OR_CALC = false;
    /** Prefisso della descrizione dei sotto-processi creati dal programma e non da una frase dello scenario. */
    public static final String IMPLICIT_READ_PREFIX = "[Read implicita] ";

    /** Il sotto-processo creato per una Read implicita, in qualunque lingua sia stato scritto. */
    public static boolean isImplicitRead(String description) {
        if (description == null) return false;
        for (String t : Msg.inAllLanguages("note.implicitRead")) if (description.startsWith(t.substring(0, t.indexOf(']') + 1))) return true;
        return false;
    }

    /** Che cosa il programma ha riconosciuto in una frase (vedi {@link StepAnalyzer}). */
    private enum SystemKind { NONE, BLANK_FORM, ASKS_CONFIRMATION, FORMAT_VALIDATION }

    private static final class Hint {
        static final Hint NONE = new Hint(null, SystemKind.NONE, null);
        final StepAnalyzer.UserStep user;      // null per i passi del sistema
        final SystemKind system;
        final String text;                     // suggerimento per il prompt, null se nessuno

        Hint(StepAnalyzer.UserStep user, SystemKind system, String text) {
            this.user = user;
            this.system = system;
            this.text = text;
        }
    }

    /** Adattatore {@link Sentence} -> {@link StepAnalyzer.Row}. */
    private static final class SentenceRow implements StepAnalyzer.Row {
        private final Sentence s;

        SentenceRow(Sentence s) { this.s = s; }

        @Override public String actor() { return s.actorHint; }
        @Override public String text() { return s.text; }
        @Override public boolean include() { return s.isInclude(); }
        @Override public String label() { return s.label; }
        @Override public boolean main() { return s.isMainFlow(); }
    }

    private static List<StepAnalyzer.Row> toRows(List<Sentence> sentences) {
        List<StepAnalyzer.Row> rows = new ArrayList<>(sentences.size());
        for (Sentence s : sentences) rows.add(new SentenceRow(s));
        return rows;
    }

    private static Hint hintFor(List<StepAnalyzer.Row> rows, int index) {
        StepAnalyzer.Row r = rows.get(index);
        String recipient = StepAnalyzer.systemSendsTo(r.actor(), r.text());
        if (recipient != null) {
            // v10.1.2 (P-10.1.13): la frase del sistema arrivava senza suggerimento (la colonna attore non e' "System") e l'LLM dava Entry o Exit da
            // un run all'altro; [Prompt] misura questa forma come Exit verso l'attore della colonna
            return new Hint(null, SystemKind.NONE, "the system sends a request or data to " + recipient + ", the functional user named in the actor "
                    + "column of this step: Exit (X), functional user = " + recipient + ".");
        }
        if (StepAnalyzer.isSystemStep(r.actor(), r.text())) {
            if (StepAnalyzer.isBlankForm(r.text())) {
                return new Hint(null, SystemKind.BLANK_FORM,
                        "this step shows an EMPTY form or screen (fields to fill in, filters, static lists) with no data from storage: no data movement (null).");
            }
            if (StepAnalyzer.asksConfirmation(r.text())) {
                return new Hint(null, SystemKind.ASKS_CONFIRMATION, "the system only asks the user to confirm: no data movement (null).");
            }
            if (StepAnalyzer.isFormatValidationOnly(r.text())) {
                return new Hint(null, SystemKind.FORMAT_VALIDATION,
                        "the system only validates the format of data already entered, without looking anything up in storage: no data movement (null).");
            }
            return Hint.NONE;
        }
        StepAnalyzer.UserStep u = StepAnalyzer.classifyInContext(rows, index);
        if (u == null) return Hint.NONE;
        switch (u) {
            case DATA_ENTRY:
                return new Hint(u, SystemKind.NONE, "the user SUPPLIES data values in this step: Entry (E).");
            case CLICK_IDENTIFIES:
                return new Hint(u, SystemKind.NONE,
                        "this click says WHICH item the process works on: Entry (E), data group = the identifier of the item, object of interest = the item.");
            case CLICK_REQUESTS:
                return new Hint(u, SystemKind.NONE,
                        "this click asks the system to retrieve or process something and no form is shown first: Entry (E), data group = what is requested.");
            case CLICK_OPENS:
                return new Hint(u, SystemKind.NONE,
                        "this click only opens a screen, menu or form where data is entered in a later step: no data movement (null).");
            case CONTROL:
                return new Hint(u, SystemKind.NONE,
                        "this step only confirms, cancels, closes, browses, or presses a button after the data was already entered: no data movement (null).");
            default:
                return Hint.NONE;
        }
    }

    private static Movement noMovement() {
        return new Movement(null, null, null, null);
    }

    /**
     * Verifica la risposta dell'LLM con le regole deterministiche. Principio: l'LLM propone, Java decide, ma Java non inventa mai un
     * data movement. Due soli interventi:
     * <ol>
     *   <li><b>declassa</b> a "nessun data movement" un movimento che la regola esclude con certezza (Entry su un click che apre solo una form
     *       o su un passo di controllo; Exit/Read/Write su una form vuota; una richiesta di conferma; una verifica solo di formato);</li>
     *   <li><b>richiede UNA volta</b> all'LLM, con una domanda mirata, un Entry che la regola prevede (l'utente fornisce dati; il click che
     *       identifica l'elemento o chiede un elenco) quando la risposta e' "nessun data movement". Se la seconda risposta non e' un Entry
     *       si tiene la prima: nessuna Entry viene mai forzata.</li>
     * </ol>
     */
    private Movement enforceRules(Sentence s, Hint hint, Movement m, String firstPrompt, int total, Result result)
            throws InterruptedException {
        return enforceRules(s, hint, m, firstPrompt, total, result, true);
    }

    /** @param allowReask false = solo i declassamenti (misura per processo: la domanda mirata e' una chiamata per processo) */
    private Movement enforceRules(Sentence s, Hint hint, Movement m, String firstPrompt, int total, Result result, boolean allowReask)
            throws InterruptedException {
        // 1) declassamenti
        if (m.type != null) {
            String why = null;
            if (hint.system == SystemKind.BLANK_FORM && !"E".equals(m.type)) why = Msg.get("note.why.blankForm");
            else if (hint.system == SystemKind.ASKS_CONFIRMATION) why = Msg.get("note.why.confirmation");
            else if (hint.system == SystemKind.FORMAT_VALIDATION && !"E".equals(m.type)) why = Msg.get("note.why.format");
            else if (hint.user != null && hint.user.forbidsEntry()
                    && ("E".equals(m.type) || hint.user == StepAnalyzer.UserStep.CONTROL && StepAnalyzer.isOnlyControl(s.text))) {
                why = hint.user == StepAnalyzer.UserStep.CLICK_OPENS
                        ? Msg.get("note.why.opens") : Msg.get("note.why.control");
            } else if (StepAnalyzer.onlyReturnsTo(s.text)) {
                why = Msg.get("note.why.returns");
            } else if (!"E".equals(m.type) && StepAnalyzer.onlyConsults(s.text) && StepAnalyzer.hasActorSubject(s.text, knownActorCells)) {
                why = Msg.get("note.why.consults");
            } else if (hint.user == null && StepAnalyzer.isOnlyControl(s.text) && StepAnalyzer.hasActorSubject(s.text, knownActorCells)) {
                why = Msg.get("note.why.controlOf", s.actorHint);
            } else if (("E".equals(m.type) || "X".equals(m.type)) && !StepAnalyzer.isSystemStep(s.actorHint, s.text)
                    && (StepAnalyzer.isControlButton(s.text) || isControlLabel(m.dataGroup) || isControlLabel(m.objectOfInterest))) {
                // v7.3 - "clicks the 'Continue'/'Cancel' button": il data group proposto e' il nome del pulsante, non un dato del dominio
                why = Msg.get("note.why.button");
            }
            if (why != null) {
                result.notes.add(Msg.get("note.dropped", s.index, abbreviate(s.text, 60), why, m.type));
                observer.onLog("Frase " + s.index + "/" + total + ": " + m.type + " scartato, " + why + ".");
                return noMovement();
            }
            // la richiesta a un componente esterno e' una Exit verso quel componente (P-10.1.68, SPECIFICA C6)
            String component = StepAnalyzer.opensWithRequest(s.text) ? StepAnalyzer.requestedComponent(s.text) : null;
            if (component != null && ("E".equals(m.type) || "X".equals(m.type))) {
                if ("E".equals(m.type)) observer.onLog("Frase " + s.index + "/" + total + ": richiesta a " + component + ", da Entry a Exit.");
                return new Movement(component, "X", m.dataGroup, m.objectOfInterest);
            }
            String replying = StepAnalyzer.replyingComponent(s.text, requestedComponents);
            if (replying != null) return new Movement(replying, "E", m.dataGroup, m.objectOfInterest);
            String answering = "X".equals(m.type) ? StepAnalyzer.whoReplies(s.text) : null;
            if (answering != null) return new Movement(answering, "E", m.dataGroup, m.objectOfInterest);
            return m;
        }

        // 2) Entry attesa e non restituita: una sola domanda mirata
        if (!allowReask || !expectsEntryButNone(hint, m)) return m;
        String reason = reaskReason(hint);
        observer.checkCancelled();
        try {
            String raw = llm.call(systemPrompt, CosmicPrompts.userReaskExpectedEntry(firstPrompt, reason), CosmicPrompts.SCHEMA_MOVEMENT);
            Movement second = parseMovement(raw);
            if (second != null && "E".equals(second.type)) {
                observer.onLog("Frase " + s.index + "/" + total + ": Entry confermata alla seconda domanda mirata.");
                return second;
            }
        } catch (IOException e) {
            observer.onLog("Frase " + s.index + "/" + total + ": seconda domanda non riuscita (" + e.getMessage() + "), tengo la prima risposta.");
        }
        return m;      // l'LLM insiste: nessuna Entry forzata
    }

    private static boolean expectsEntryButNone(Hint hint, Movement m) {
        return hint.user != null && hint.user.expectsEntry() && m.type == null;
    }

    private static String reaskReason(Hint hint) {
        switch (hint.user) {
            case DATA_ENTRY:
                return "In this sentence the functional user SUPPLIES data values (rule 7): that is an Entry (E). Give the data group that holds the values entered and the object of interest.";
            case CLICK_IDENTIFIES:
                return "This click names the item the process works on (\"relating to ...\", \"for the given ...\"): by rule 8 it is an Entry (E) whose data group is the identifier of the item (e.g. \"Reservation ID\") and whose object of interest is the item.";
            default:
                return "This click asks the system to retrieve or process something and no form is shown first for entering data: by rule 8 the click is the Entry (E) of the process; its data group is what is requested.";
        }
    }

    // ======================================================================
    // v10.1 (fase 3) - Misura con UNA chiamata per processo (bracci B e C di out/fase3/PIANO_FASE3.md)
    // ======================================================================

    /**
     * Misura tutte le frasi del processo con una chiamata (piu' un secondo tentativo se la risposta non si legge o salta righe):
     * <ul>
     *   <li>{@link MeasureConfig.Mode#PROCESS}: prompt V7 per processo ({@link CosmicPrompts#systemProcessMeasure()}), suggerimenti del
     *       programma per riga, risposta JSON con un oggetto per passo; la domanda mirata sull'Entry attesa e' UNA chiamata per processo sulle
     *       righe interessate;</li>
     *   <li>{@link MeasureConfig.Mode#COSMET}: [CosMet] alla lettera ({@code SYSTEM_COSMIC_MEASURE} + {@code USER_COSMIC_MEASURE}), risposta
     *       testuale letta come {@code print_analysis} di functions.py; un passo puo' avere piu' movimenti; nessun suggerimento, nessuna
     *       domanda mirata.</li>
     * </ul>
     * Le righe di include non hanno movimento (come nel Micro-Loop). Poi, per ogni movimento, gli stessi declassamenti deterministici del
     * Micro-Loop. Una riga senza risposta resta "non misurata". Un errore di trasporto fa fallire lo use case (come tre frasi di fila nel
     * Micro-Loop).
     */
    private void measureWholeProcess(String fpName, List<Sentence> sentences, String[] contextLines, List<StepAnalyzer.Row> rows,
                                     List<Hint> hints, Result result) throws IOException, InterruptedException {
        final int total = sentences.size();
        List<Hint> sentenceHints = new ArrayList<>(total);
        java.util.Map<Integer, String> hintTexts = new java.util.LinkedHashMap<>();
        for (Sentence s : sentences) {
            Hint h = s.isInclude() ? Hint.NONE : hintFor(rows, s.index - 1);
            sentenceHints.add(h);
            if (h.text != null) hintTexts.put(s.index, h.text);
        }
        String context = String.join("\n", contextLines);
        boolean cosmetText = mode == MeasureConfig.Mode.COSMET;
        boolean cosmetJson = mode == MeasureConfig.Mode.COSMET_JSON;
        boolean cosmet = cosmetText || cosmetJson;
        String system = cosmetText ? CosmicPrompts.SYSTEM_COSMIC_MEASURE : cosmetJson ? CosmicPrompts.systemCosmetJson() : CosmicPrompts.systemProcessMeasure();
        String user = cosmetText ? CosmicPrompts.userMeasure(fpName, context) : cosmetJson ? CosmicPrompts.userCosmetJson(fpName, context)
                : CosmicPrompts.userMeasureProcess(fpName, context, hintTexts, total);
        String schema = cosmetText ? null : cosmetJson ? CosmicPrompts.SCHEMA_COSMET : CosmicPrompts.SCHEMA_PROCESS;
        observer.onSentence(1, total, "(processo intero, una chiamata)");

        java.util.Map<Integer, List<Movement>> answers = null;
        IOException transport = null;
        for (int attempt = 1; attempt <= ATTEMPTS_PER_SENTENCE; attempt++) {
            observer.checkCancelled();
            if (attempt > 1) result.retried++;
            String prompt = attempt == 1 ? user : user + (cosmetText ? CosmicPrompts.USER_COSMET_STRICT_SUFFIX
                    : cosmetJson ? CosmicPrompts.USER_COSMET_JSON_STRICT_SUFFIX : CosmicPrompts.USER_PROCESS_STRICT_SUFFIX);
            try {
                String raw = llm.call(system, prompt, schema);
                java.util.Map<Integer, List<Movement>> parsed = cosmetText ? parseCosmetReport(raw, total)
                        : cosmetJson ? parseCosmetJson(raw, total) : parseProcessAnswer(raw);
                transport = null;
                if (answers == null || parsed.size() > answers.size()) answers = parsed;
                int expected = 0;
                for (Sentence s : sentences) if (!s.isInclude()) expected++;
                int got = 0;
                for (Sentence s : sentences) if (!s.isInclude() && parsed.containsKey(s.index)) got++;
                if (got >= expected) break;
                observer.onLog("Processo: risposta con " + got + "/" + expected + " passi misurati"
                        + (attempt < ATTEMPTS_PER_SENTENCE ? ", secondo tentativo con promemoria di formato." : "."));
            } catch (IOException e) {
                transport = e;
                observer.onLog("Processo: errore LLM (" + e.getMessage() + ")" + (attempt < ATTEMPTS_PER_SENTENCE ? ", retry." : "."));
            }
        }
        if (answers == null) {
            throw transport != null ? transport : new IOException(Msg.get("run.badAnswer"));
        }

        // domanda mirata (solo PROCESS): una chiamata per le righe in cui l'Entry attesa manca
        if (!cosmet) {
            java.util.Map<Integer, String> reasons = new java.util.LinkedHashMap<>();
            for (int i = 0; i < total; i++) {
                Sentence s = sentences.get(i);
                List<Movement> ms = answers.get(s.index);
                if (s.isInclude() || ms == null || ms.isEmpty()) continue;
                Hint h = sentenceHints.get(i);
                Movement m = ms.get(0);
                if (expectsEntryButNone(h, m)) reasons.put(s.index, reaskReason(h));
            }
            if (!reasons.isEmpty()) {
                observer.checkCancelled();
                try {
                    String raw = llm.call(system, CosmicPrompts.userReaskProcess(user, reasons), CosmicPrompts.SCHEMA_PROCESS);
                    java.util.Map<Integer, List<Movement>> second = parseProcessAnswer(raw);
                    for (Integer idx : reasons.keySet()) {
                        List<Movement> ms = second.get(idx);
                        if (ms != null && !ms.isEmpty() && "E".equals(ms.get(0).type)) {
                            answers.put(idx, ms);
                            observer.onLog("Passo " + idx + "/" + total + ": Entry confermata alla seconda domanda mirata.");
                        }
                    }
                } catch (IOException e) {
                    observer.onLog("Seconda domanda per processo non riuscita (" + e.getMessage() + "), tengo la prima risposta.");
                }
            }
        }

        for (int i = 0; i < total; i++) {
            Sentence s = sentences.get(i);
            Hint h = sentenceHints.get(i);
            if (s.isInclude()) {
                SubProcess inc = new SubProcess();
                inc.step = result.functionalProcess.subProcesses.size() + 1;
                inc.description = s.text;
                result.functionalProcess.subProcesses.add(inc);
                result.labels.add(s.label);
                hints.add(Hint.NONE);
                continue;
            }
            List<Movement> ms = answers.get(s.index);
            if (ms == null || ms.isEmpty()) {
                SubProcess sp = new SubProcess();
                sp.step = result.functionalProcess.subProcesses.size() + 1;
                sp.description = s.text;
                sp.unmeasured = true;
                result.failed.add(s.index + ". " + s.text);
                observer.onLog("Frase " + s.index + "/" + total + " NON misurata (assente nella risposta per processo): " + abbreviate(s.text, 90));
                result.functionalProcess.subProcesses.add(sp);
                result.labels.add(s.label);
                hints.add(h);
                continue;
            }
            for (Movement raw : ms) {
                Movement first = enforceRules(s, h, raw, user, total, result, false);
                List<Movement> found = cosmet ? Collections.singletonList(first) : movementsOf(s, h, first, total, result);
                for (Movement m : found) addMeasured(s, h, m, hints, result);
            }
        }
    }

    /** Risposta JSON della misura per processo: numero del passo -&gt; movimento (al piu' uno). Passi illeggibili assenti. */
    @SuppressWarnings("unchecked")
    static java.util.Map<Integer, List<Movement>> parseProcessAnswer(String raw) {
        java.util.Map<Integer, List<Movement>> out = new java.util.LinkedHashMap<>();
        if (raw == null) return out;
        String content = stripFences(raw).trim();
        for (String candidate : balancedObjects(content)) {
            Map<String, Object> root;
            try {
                root = MiniJsonParser.parseObject(candidate.replaceAll(",\\s*([}\\]])", "$1"));
            } catch (RuntimeException e) {
                continue;
            }
            Object steps = root.get("steps");
            if (!(steps instanceof List)) continue;
            for (Object o : (List<Object>) steps) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) o;
                Integer idx = stepNumber(m.get("step"));
                if (idx == null) continue;
                Object dmRaw = firstPresent(m, "dataMovementType", "dataMovement", "movement", "dm", "type");
                String type = canonicalMovement(dmRaw == null ? null : String.valueOf(dmRaw));
                if (INVALID.equals(type)) continue;
                List<Movement> one = new ArrayList<>(1);
                one.add(new Movement(nullIfBlank(asText(firstPresent(m, "functionalUser", "fu"))), type,
                        nullIfBlank(asText(firstPresent(m, "dataGroup", "dg"))), nullIfBlank(asText(firstPresent(m, "objectOfInterest", "ooi")))));
                out.put(idx, one);
            }
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    /** Risposta JSON del braccio C2: passo -&gt; movimenti (piu' di uno ammesso); "countedOnlyOnce" su un Exit = messaggio. */
    @SuppressWarnings("unchecked")
    static java.util.Map<Integer, List<Movement>> parseCosmetJson(String raw, int total) {
        java.util.Map<Integer, List<Movement>> out = new java.util.LinkedHashMap<>();
        if (raw == null) return out;
        for (String candidate : balancedObjects(stripFences(raw).trim())) {
            Map<String, Object> root;
            try {
                root = MiniJsonParser.parseObject(candidate.replaceAll(",\\s*([}\\]])", "$1"));
            } catch (RuntimeException e) {
                continue;
            }
            Object list = root.get("movements");
            if (!(list instanceof List)) continue;
            for (Object o : (List<Object>) list) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) o;
                Integer idx = stepNumber(m.get("step"));
                if (idx == null || idx < 1 || idx > total) continue;
                Object dmRaw = firstPresent(m, "dataMovementType", "dataMovement", "movement", "dm", "type");
                String type = canonicalMovement(dmRaw == null ? null : String.valueOf(dmRaw));
                if (INVALID.equals(type)) continue;
                String dg = nullIfBlank(asText(firstPresent(m, "dataGroup", "dg")));
                String ooi = nullIfBlank(asText(firstPresent(m, "objectOfInterest", "ooi")));
                if ("X".equals(type) && Boolean.TRUE.equals(m.get("countedOnlyOnce"))) {
                    dg = "Messages";
                    ooi = "Message";
                }
                List<Movement> ms = out.computeIfAbsent(idx, k -> new ArrayList<>());
                if (type == null) {
                    if (ms.isEmpty()) ms.add(new Movement(null, null, null, null));
                    continue;
                }
                ms.removeIf(x -> x.type == null);
                ms.add(new Movement(nullIfBlank(asText(firstPresent(m, "functionalUser", "fu"))), type, dg, ooi));
            }
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    private static Integer stepNumber(Object o) {
        if (o == null) return null;
        if (o instanceof Number) return ((Number) o).intValue();
        Matcher m = Pattern.compile("^\\s*(\\d+)").matcher(String.valueOf(o));
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    /** Movimento di [CosMet] in un punto qualunque della riga: "[FU (..) - ]DG (..) - OOI (..) - Entry". */
    private static final Pattern COSMET_MOVEMENT = Pattern.compile(
            "(?i)(?:FU\\s*\\(([^)]*)\\)\\s*[-\u2013\u2014]\\s*)?DG\\s*\\(([^)]*)\\)\\s*[-\u2013\u2014]\\s*OOI\\s*\\(([^)]*)\\)\\s*[-\u2013\u2014]\\s*(?:\\*\\*)?\\s*(Entry|Exit|Read|Write|Delete)\\b");
    /** Numero del passo all'inizio della riga (dopo aver tolto le barre di tabella e il grassetto): "3. ...", "3 ...", "| 3 | ...". */
    private static final Pattern COSMET_STEP_START = Pattern.compile("^(\\d+)(?:[.)]|\\s|$)");

    /**
     * Report di [CosMet] (Fig. 12, p. 8; few-shot di prompt.py): righe "N. frase" seguite da una o piu' righe "FU (..) - DG (..) - OOI (..) -
     * Entry." oppure "No data movement.". Come {@code print_analysis} di functions.py la lettura si ferma a "### Explanation of Data
     * Movements" e un passo puo' avere piu' movimenti.
     *
     * <p><b>Lettura tollerante</b> (fase 3, scelta di progetto): con gpt-oss-20b il prompt di [CosMet] produce spesso il movimento sulla
     * stessa riga del passo ("1. Hotel manager - DG (Room ID) - OOI (Room) - Entry.") o una tabella markdown ("| 3 | frase | DG (..) - OOI
     * (..) - Read | ..."). {@code print_analysis} perde quelle righe (riconosce un movimento solo se la riga comincia con "FU (" o "DG (");
     * qui si leggono: il numero del passo e' la prima cella o l'inizio della riga, i movimenti si cercano in tutta la riga. Cosi' il confronto
     * misura il prompt, non il formato. Esito della lettura alla lettera nella batteria del 2026-12-18 ({@code out/fase3/granularita}).</p>
     */
    static java.util.Map<Integer, List<Movement>> parseCosmetReport(String raw, int total) {
        java.util.Map<Integer, List<Movement>> out = new java.util.LinkedHashMap<>();
        if (raw == null) return out;
        Integer current = null;
        for (String rawLine : stripFences(raw).split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.startsWith("### Explanation of Data Movements")) break;
            String body = line.replace("**", "").replaceAll("^[|\\s]+", "").replaceFirst("^[-*]\\s+", "").trim();
            if (body.isEmpty()) continue;
            Matcher st = COSMET_STEP_START.matcher(body);
            if (st.find()) {
                int n = Integer.parseInt(st.group(1));
                current = n >= 1 && n <= total ? n : null;
            }
            if (current == null) continue;
            Matcher mv = COSMET_MOVEMENT.matcher(body);
            boolean any = false;
            while (mv.find()) {
                String type = canonicalMovement(mv.group(4));
                if (INVALID.equals(type) || type == null) continue;
                String dg = nullIfBlank(mv.group(2));
                String ooi = nullIfBlank(mv.group(3));
                String tail = body.substring(mv.end()).toLowerCase(java.util.Locale.ROOT);
                if ("X".equals(type) && tail.contains("counted only once")) {
                    dg = "Messages";
                    ooi = "Message";
                }
                if (!any) out.computeIfAbsent(current, k -> new ArrayList<>()).removeIf(m -> m.type == null);
                any = true;
                out.get(current).add(new Movement(nullIfBlank(mv.group(1)), type, dg, ooi));
            }
            if (!any && NO_DM_TEXT.matcher(body).matches() && !out.containsKey(current)) {
                List<Movement> none = new ArrayList<>(1);
                none.add(new Movement(null, null, null, null));
                out.put(current, none);
            }
        }
        return out;
    }

    // ======================================================================
    // v7.3 - Data group e oggetti di interesse del DOMINIO (mai widget dell'interfaccia)
    // ======================================================================

    /**
     * Elementi dell'interfaccia: non sono mai un data group ne' un oggetto di interesse COSMIC. Solo termini NON ambigui: "menu", "tab" e
     * "key" restano fuori perche' in molti domini sono oggetti di interesse veri (nel caso di studio "Menu category" del ristorante, la
     * chiave di una camera); un menu dell'interfaccia e' riconosciuto solo come "menu item/option/entry".
     */
    private static final Pattern UI_WORD = Pattern.compile(
            "(?i)\\b(?:buttons?|links?|sub-?options?|menu\\s+(?:items?|options?|entr(?:y|ies))|icons?|check-?\\s?box(?:es)?|"
                    + "radio\\s+buttons?|drop-?\\s?down(?:\\s+lists?)?s?|combo-?\\s?box(?:es)?|toolbars?|hyperlinks?)\\b");
    /** Etichette di pulsanti di controllo/invio usate da sole come nome ("Continue", "Cancel", "Save"). */
    private static final Pattern CONTROL_LABEL = Pattern.compile(
            "(?i)^\\s*[\"'\u201c\u201d\u2018\u2019]?\\s*(?:continue|back|go\\s+back|close|cancel|ok|okay|yes|no|done|exit|return|abort|"
                    + "confirm|save|submit|send|apply|proceed)\\s*[\"'\u201c\u201d\u2018\u2019]?\\s*(?:button|link|key)?\\s*$");
    private static final Pattern GENERIC_TAIL = Pattern.compile(
            "(?i)\\s+(?:details?|data|information|info|records?|files?|lists?|ids?|identifiers?|codes?|headers?|requests?|"
                    + "search\\s+criteria|criteria|filters?|entries|entry)$");
    private static final Pattern SEARCH_CUE = Pattern.compile("(?i)\\b(?:search\\w*|find\\w*|filter\\w*|availab\\w*|look\\s+up|query)\\b");

    /** true se il nome designa un elemento dell'interfaccia ("Search Availability button", "Cancel", "Rooms sub-option"). */
    static boolean isUiName(String name) {
        return name != null && (UI_WORD.matcher(name).find() || CONTROL_LABEL.matcher(name).matches());
    }

    static boolean isControlLabel(String name) {
        return name != null && CONTROL_LABEL.matcher(name).matches();
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty() || s.trim().equalsIgnoreCase("null");
    }

    private static boolean isMessageMovement(SubProcess sp) {
        return FpNormalizer.isMessage(sp);
    }

    /** "Room details" -&gt; "Room"; "Booked Room File" -&gt; "Booked Room"; null se non resta nulla di utilizzabile. */
    static String ooiFromDataGroup(String dg) {
        if (blank(dg)) return null;
        String t = UI_WORD.matcher(dg).replaceAll(" ").replaceAll("[\"'\u201c\u201d\u2018\u2019]", " ").replaceAll("\\s+", " ").trim();
        String prev;
        do {
            prev = t;
            t = GENERIC_TAIL.matcher(t).replaceFirst("").trim();
        } while (!t.equals(prev) && !t.isEmpty());
        if (t.isEmpty() || isControlLabel(t)) return null;
        if (t.toLowerCase(java.util.Locale.ROOT).endsWith("ies") && t.length() > 4) t = t.substring(0, t.length() - 3) + "y";
        else if (t.endsWith("s") && !t.endsWith("ss") && t.length() > 3) t = t.substring(0, t.length() - 1);
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    /** v7.5 - Nome del supporto di memorizzazione in coda a un data group / oggetto di interesse ("Blocked Rooms Warnings file"). */
    private static final Pattern STORAGE_TAIL = Pattern.compile("(?i)\\s+(?:files?|archives?|databases?|db|repositor(?:y|ies))\\s*$");
    /** v7.5 - Il data group nomina gia' dei criteri/parametri di ricerca (o un identificativo): resta com'e'. */
    private static final Pattern CRITERIA_LIKE = Pattern.compile(
            "(?i)\\b(?:criteria|criterion|filters?|parameters?|keys?|keywords?|codes?|ids?|identifiers?|numbers?|dates?|periods?|intervals?"
                    + "|names?|descriptions?|requests?|query|queries)\\b");
    /** v7.5 - La frase lavora sui RISULTATI di una ricerca gia' fatta ("selects ... from the search results"): non e' la richiesta. */
    private static final Pattern RESULT_CUE = Pattern.compile("(?i)\\b(?:results?|found)\\b");

    /**
     * v7.5 - "Blocked Rooms Warnings file" -&gt; "Blocked Rooms Warnings" (data group) / "Blocked Rooms Warning" (oggetto di interesse).
     * In COSMIC l'oggetto di interesse e' una "cosa" del mondo del Functional User; il file, l'archivio o il database che lo memorizza e' un
     * dettaglio di implementazione e non deve dare il nome al data group. "Table" NON e' un supporto (nel ristorante e' un oggetto del dominio).
     *
     * @return il nome ripulito, oppure null se il nome non termina con un supporto o non resterebbe nulla
     */
    static String withoutStorageMedium(String name, boolean asObject) {
        if (blank(name) || !STORAGE_TAIL.matcher(name.trim()).find()) return null;
        String t = STORAGE_TAIL.matcher(name.trim()).replaceFirst("").trim();
        if (t.isEmpty()) return null;
        return asObject ? ooiFromDataGroup(t) : t;
    }

    /**
     * v7.5 - Regola SEARCH CRITERIA del prompt resa deterministica. Un Entry sul passo che CHIEDE una ricerca ("clicks the 'Search Availability'
     * button") trasporta i criteri della ricerca; se l'LLM lo ha chiamato come il risultato ("Available rooms") il data group diventa
     * "&lt;oggetto&gt; search criteria". Non si applica: ai passi di inserimento di un campo-filtro ("fills in the room code to filter ..."), che
     * hanno gia' il loro data group; ai passi che lavorano sui risultati; ai data group che nominano gia' criteri, codici o identificativi.
     * Il numero di CFP non cambia: cambia solo il nome del data group.
     */
    static boolean isSearchRequestWithoutCriteria(String sentence, String dg) {
        if (blank(sentence) || blank(dg)) return false;
        return SEARCH_CUE.matcher(sentence).find() && !RESULT_CUE.matcher(sentence).find() && !StepAnalyzer.isDataEntry(sentence)
                && !CRITERIA_LIKE.matcher(dg).find();
    }

    /**
     * v7.5 - Un Exit (non messaggio) che in un processo funzionale viene PRIMA del primo Entry e non e' preceduto da alcuna Read non ha
     * sorgente nel processo: per ISO/IEC 19761 il processo inizia con l'Entry dell'evento scatenante, e i dati che escono devono essere stati
     * ricevuti (Entry) o letti (Read) dal processo stesso. Sono dati gia' mostrati da un altro processo (UC-SOG-01.1 "displays a form
     * containing the reservation details": i dettagli li mostra lo use case base View reservation details, gia' misurato) e contarli qui
     * sarebbe un doppio conteggio. Limiti voluti della regola:
     * <ul>
     *   <li>serve un Entry SUCCESSIVO nel processo (altrimenti manca il triggering Entry ed e' {@link #repairMissingEntry} a decidere);</li>
     *   <li>un Exit preceduto da una Read resta (UC-RIS-01.3: "looks for the free tables" + "displays the list of the free tables" sono veri
     *       movimenti, anche se vengono prima dell'Entry del tavolo scelto);</li>
     *   <li>messaggi, passi corretti a mano e passi non misurati non si toccano.</li>
     * </ul>
     *
     * @return il numero di Exit declassati
     */
    public static int dropUnsourcedExits(FunctionalProcess fp, List<String> notes) {
        List<SubProcess> subs = fp.subProcesses;
        int firstEntry = -1;
        for (int i = 0; i < subs.size(); i++) {
            if ("E".equals(subs.get(i).dataMovementType)) { firstEntry = i; break; }
        }
        if (firstEntry <= 0) return 0;
        int dropped = 0;
        for (int i = 0; i < firstEntry; i++) {
            SubProcess sp = subs.get(i);
            if ("R".equals(sp.dataMovementType)) return dropped;          // da qui in poi i dati hanno una sorgente nel processo
            if (!"X".equals(sp.dataMovementType) || sp.unmeasured || sp.manuallyEdited || isMessageMovement(sp)) continue;
            notes.add(Msg.get("note.exitUnsourced", sp.step, abbreviate(sp.description == null ? "" : sp.description, 60),
                    sp.dataGroup));
            sp.dataMovementType = null;
            sp.dataGroup = null;
            sp.objectOfInterest = null;
            sp.functionalUser = null;
            dropped++;
        }
        return dropped;
    }

    /** "The system timer ticks and ...": chi scatta, e il fatto che scatta. */
    private static final Pattern TICK = Pattern.compile("(?i)^(?:the\\s+|a\\s+)?((?:[a-z]+\\s+){0,2}?(?:timer|clock))\\s+ticks?\\b");

    /**
     * P-10.1.79 - Lo scatto di un orologio che avvia il processo e' una Entry dell'orologio, anche se la risposta del modello non ne ha una: "For
     * clock-ticks that are triggering events identify an Entry from a functional user, in this case the Clock." ([MM] Part 2, guida alla RULE 16;
     * [UML20] R36 e R43). Dice solo che e' ora, quindi il suo data group e' lo scatto ("Clock tick" / "Clock", come negli esperti) e non si confonde
     * con un dato che l'orologio manda dopo.
     */
    static void clockTick(FunctionalProcess fp, List<String> notes) {
        for (SubProcess sp : fp.subProcesses) {
            if (sp.description == null || sp.description.trim().isEmpty() || com.cosmic.vpplugin.document.UseCaseChunk.callTargetOf(sp.description) != null) continue;
            Matcher m = TICK.matcher(sp.description.trim());
            if (sp.unmeasured || sp.manuallyEdited || !m.find() || sp.dataMovementType != null && !"E".equals(sp.dataMovementType)) return;
            if (sp.dataMovementType == null) notes.add(Msg.get("note.clockTick", sp.step, abbreviate(sp.description, 60)));
            sp.dataMovementType = "E";
            sp.dataGroup = "Clock tick";
            sp.objectOfInterest = "Clock";
            if (blank(sp.functionalUser)) sp.functionalUser = com.cosmic.vpplugin.document.ActorCatalog.displayName(m.group(1));
            return;                                                          // solo il primo passo: l'evento scatenante
        }
    }

    /** v8.0 (P-7.5.8) - Entry Condition temporale: il processo e' avviato da un orologio ("At 00:00 every day", "every month", "daily"...). */
    private static final Pattern TIME_TRIGGER = Pattern.compile(
            "(?i)\\bat\\s+\\d{1,2}[:.]\\d{2}\\b|\\bat\\s+midnight\\b|\\bevery\\s+(?:\\d+\\s+)?(?:minutes?|hours?|days?|nights?|weeks?|months?|years?"
                    + "|morning|evening|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b|\\b(?:daily|nightly|hourly|weekly|monthly|yearly)\\b");

    /** v8.0 (P-7.5.8) - true se l'Entry Condition esprime un istante o una periodicita' (evento temporale). */
    public static boolean isTimeTriggered(String entryCondition) {
        return entryCondition != null && TIME_TRIGGER.matcher(entryCondition).find();
    }

    /**
     * v8.0 (P-7.5.8) - Un Functional User OROLOGIO genera solo l'evento scatenante e non riceve dati: nessun Exit verso di lui. L'orologio si
     * riconosce dalla struttura del documento, non dal nome: lo use case e' avviato da un evento temporale (Entry Condition "At 00:00 every
     * day") e l'orologio e' il suo attore primario. Un Exit verso quell'attore (o senza destinatario, se l'orologio e' l'unico attore) non e'
     * un data movement. Verificato sul ground truth: FP24 (Blocked rooms check) ha come Entry "Clock tick / Clock" e il passo "No reservations
     * have been found ... The flow of events ends" senza movimento.
     *
     * @return il numero di Exit declassati
     */
    public static int dropExitsToClock(FunctionalProcess fp, String entryCondition, List<String> primaryActors, List<String> notes) {
        if (!isTimeTriggered(entryCondition) || primaryActors == null || primaryActors.isEmpty()) return 0;
        java.util.Set<String> clocks = new java.util.HashSet<>();
        for (String a : primaryActors) if (a != null) clocks.add(a.trim().toLowerCase(java.util.Locale.ROOT));
        int dropped = 0;
        for (SubProcess sp : fp.subProcesses) {
            if (!"X".equals(sp.dataMovementType) || sp.unmeasured || sp.manuallyEdited) continue;
            String clean = FunctionalUserResolver.cleanActor(sp.functionalUser);       // "user", "the actor", "System": nessun destinatario
            String fu = clean == null ? "" : clean.trim().toLowerCase(java.util.Locale.ROOT);
            if (!fu.isEmpty() && !clocks.contains(fu)) continue;
            notes.add(Msg.get("note.exitToClock", sp.step, abbreviate(sp.description == null ? "" : sp.description, 60),
                    String.join(", ", primaryActors)));
            sp.dataMovementType = null;
            sp.dataGroup = null;
            sp.objectOfInterest = null;
            sp.functionalUser = null;
            dropped++;
        }
        return dropped;
    }

    /** Complemento che IDENTIFICA l'elemento su cui il click lavora: "for the given reservation ID", "regarding the given reservation". */
    private static final Pattern ITEM_COMPLEMENT = Pattern.compile(
            "(?i)\\b(?:for|regarding|relating\\s+to|related\\s+to|concerning|about)\\s+(?:the\\s+|a\\s+|an\\s+)?"
                    + "(?:given\\s+|selected\\s+|chosen\\s+|current\\s+|desired\\s+)?([a-z][a-z'\u2019-]*(?:\\s+[a-z][a-z'\u2019-]*)?)");
    private static final java.util.Set<String> COMPLEMENT_STOP = new java.util.HashSet<>(java.util.Arrays.asList(
            "of", "his", "her", "their", "its", "interest", "and", "or", "to", "in", "on", "with", "the", "button", "link"));

    /**
     * v7.3 - Oggetto di interesse nominato dal complemento che identifica l'elemento ("clicks 'Cancel' for the given reservation ID" -&gt;
     * "Reservation"); null se la frase non ne ha uno. Ha la precedenza sul contesto: e' la frase stessa a dire su QUALE oggetto si lavora.
     */
    static String identifiedObject(String sentence) {
        if (sentence == null) return null;
        String unquoted = sentence.replaceAll("[\"\u201c\u201d][^\"\u201c\u201d]*[\"\u201c\u201d]", " ");
        Matcher m = ITEM_COMPLEMENT.matcher(unquoted);
        if (!m.find()) return null;
        StringBuilder sb = new StringBuilder();
        for (String w : m.group(1).split("\\s+")) {
            if (COMPLEMENT_STOP.contains(w.toLowerCase(java.util.Locale.ROOT))) break;
            sb.append(sb.length() == 0 ? "" : " ").append(w);
        }
        return sb.length() == 0 ? null : ooiFromDataGroup(sb.toString());
    }

    /** OOI del dominio piu' vicino nel processo: prima i movimenti di sistema SUCCESSIVI (R/W/X non messaggi), poi quelli precedenti. */
    static String contextObject(List<SubProcess> subs, int index) {
        for (int pass = 0; pass < 2; pass++) {
            int from = pass == 0 ? index + 1 : index - 1;
            int step = pass == 0 ? 1 : -1;
            for (int j = from; j >= 0 && j < subs.size(); j += step) {
                SubProcess o = subs.get(j);
                if (o.unmeasured || o.dataMovementType == null || isMessageMovement(o)) continue;
                if (pass == 0 && "E".equals(o.dataMovementType)) continue;
                String c = !blank(o.objectOfInterest) && !isUiName(o.objectOfInterest) ? o.objectOfInterest.trim()
                        : ooiFromDataGroup(isUiName(o.dataGroup) ? null : o.dataGroup);
                if (c != null) return c;
            }
        }
        return null;
    }

    /** Il data group di dominio di un movimento a partire dal suo oggetto di interesse e dal tipo di passo. */
    static String domainDataGroup(String type, StepAnalyzer.UserStep kind, String sentence, String ooi) {
        if ("E".equals(type)) {
            if (kind == StepAnalyzer.UserStep.CLICK_IDENTIFIES) return ooi + " ID";
            if (kind == StepAnalyzer.UserStep.CLICK_REQUESTS || SEARCH_CUE.matcher(sentence == null ? "" : sentence).find()) {
                return SEARCH_CUE.matcher(sentence == null ? "" : sentence).find() ? ooi + " search criteria" : ooi + " request";
            }
        }
        return ooi + " details";
    }

    /**
     * v7.3 - Verifica che ogni data movement abbia un data group e un oggetto di interesse del DOMINIO.
     * <ul>
     *   <li>un Entry/Exit su un pulsante di controllo il cui nome e' l'unico "dato" ("Cancel button", "Continue") viene declassato;</li>
     *   <li>un data group che e' il nome di un widget ("Search Availability button") viene sostituito da un nome di dominio costruito
     *       sull'oggetto di interesse ("Room search criteria"), preso dal movimento stesso o, se manca o e' anch'esso un widget, dal movimento
     *       di sistema piu' vicino (la Read/Write/Exit che il click innesca);</li>
     *   <li>un oggetto di interesse mancante si ricava dal data group ("Room details" -&gt; "Room") o dal contesto; un data group mancante
     *       dall'oggetto ("Room" -&gt; "Room details"); i messaggi diventano sempre "Messages"/"Message".</li>
     * </ul>
     * Ogni correzione e' annotata nelle note del risultato.
     */
    static void sanitizeDomainNames(Result result, List<Hint> hints, List<Sentence> sentences) {
        sanitizeDomainNames(result, hints, sentences, null);
    }

    static void sanitizeDomainNames(Result result, List<Hint> hints, List<Sentence> sentences, com.cosmic.vpplugin.document.ObjectCatalog catalog) {
        List<SubProcess> subs = result.functionalProcess.subProcesses;
        for (int i = 0; i < subs.size(); i++) {
            SubProcess sp = subs.get(i);
            if (sp.unmeasured || sp.dataMovementType == null || sp.manuallyEdited) continue;
            String type = sp.dataMovementType;
            Hint h = i < hints.size() ? hints.get(i) : Hint.NONE;
            String text = sp.description == null ? "" : sp.description;
            if ("X".equals(type) && isMessageMovement(sp)) {
                if (blank(sp.dataGroup) || blank(sp.objectOfInterest)) {
                    sp.dataGroup = "Messages";
                    sp.objectOfInterest = "Message";
                }
                continue;
            }
            boolean uiDg = isUiName(sp.dataGroup);
            boolean uiOoi = isUiName(sp.objectOfInterest);
            if (("E".equals(type) || "X".equals(type)) && (uiDg || uiOoi)
                    && (isControlLabel(sp.dataGroup) || isControlLabel(sp.objectOfInterest) || StepAnalyzer.isControlButton(text)
                        || (h.user != null && h.user.forbidsEntry()))) {
                result.notes.add(Msg.get("note.uiElement", sp.step, abbreviate(text, 60), sp.dataGroup));
                sp.dataMovementType = null;
                sp.dataGroup = null;
                sp.objectOfInterest = null;
                sp.functionalUser = null;
                continue;
            }
            String before = sp.dataGroup + " / " + sp.objectOfInterest;
            String ooi = !blank(sp.objectOfInterest) && !uiOoi ? sp.objectOfInterest.trim() : null;
            if (ooi == null && "E".equals(type) && uiDg) ooi = identifiedObject(text);
            if (ooi == null && !uiDg) ooi = ooiFromDataGroup(sp.dataGroup);
            if (ooi == null) ooi = contextObject(subs, i);
            if (ooi == null && uiDg) ooi = ooiFromDataGroup(sp.dataGroup);
            String dg = sp.dataGroup;
            if ((uiDg || blank(dg)) && ooi != null) {
                StepAnalyzer.UserStep kind = h.user;
                if ("E".equals(type) && identifiedObject(text) != null && kind != StepAnalyzer.UserStep.DATA_ENTRY) {
                    kind = StepAnalyzer.UserStep.CLICK_IDENTIFIES;          // "... for the given reservation ID": dato = identificativo
                }
                dg = domainDataGroup(type, kind, text, ooi);
            }
            // v7.5 - l'oggetto di interesse e il data group sono "cose" del dominio, non il supporto che le memorizza
            if (ooi != null) {
                String o2 = withoutStorageMedium(ooi, true);
                if (o2 != null) ooi = o2;
            }
            if (!blank(dg)) {
                String d2 = withoutStorageMedium(dg, false);
                if (d2 != null) dg = d2;
            }
            // v8.0 (P-7.5.7) - oggetto di interesse dal catalogo del documento: una Read/Write su un archivio nominato nella frase ("in the
            // Booked rooms file") riguarda quell'oggetto; ogni altro nome che coincide con un oggetto del catalogo (maiuscole, plurali, "file"
            // a parte) prende la sua grafia canonica. Solo coerenza dei nomi: nessuna deduplica per oggetto (G-5).
            if (catalog != null && !catalog.isEmpty()) {
                String named = ("R".equals(type) || "W".equals(type)) ? catalog.archiveIn(text) : null;
                String canon = named != null ? named : catalog.canonical(ooi);
                if (canon != null) ooi = canon;
            }
            // v7.5 - SEARCH CRITERIA: l'Entry di una richiesta di ricerca trasporta i criteri, mai i risultati
            if ("E".equals(type) && ooi != null && isSearchRequestWithoutCriteria(text, dg)) {
                dg = ooi + " search criteria";
            }
            if (ooi != null) sp.objectOfInterest = ooi;
            if (!blank(dg)) sp.dataGroup = dg.trim();
            String after = sp.dataGroup + " / " + sp.objectOfInterest;
            if (!after.equals(before)) {
                result.notes.add(Msg.get("note.renamed", sp.step, abbreviate(text, 60), before, after));
            }
        }
    }

    // ======================================================================
    // v7.3 - Entry mancante: promozione SOLO con prove (dopo la fusione dei processi)
    // ======================================================================

    /**
     * v7.3 - Ultima rete di sicurezza per un processo funzionale che, DOPO la segmentazione e la fusione dei processi incompleti
     * ({@link FpNormalizer#mergeIncomplete}), non ha ancora un Entry proprio. ISO/IEC 19761 richiede che ogni processo funzionale abbia almeno
     * l'Entry che trasporta l'evento scatenante; qui un passo dell'utente diventa Entry solo se TUTTE queste condizioni sono vere:
     * <ol>
     *   <li>il passo e' dell'utente, non e' un pulsante di controllo (Cancel, Continue, Back, Close, OK...), non e' un passo di sola conferma
     *       o chiusura e non apre soltanto una form vuota senza parametri ({@link StepAnalyzer.UserStep#expectsEntry()}: inserisce dati,
     *       identifica l'elemento su cui lavorare o chiede dati al sistema);</li>
     *   <li>DOPO di esso, nello stesso processo, c'e' almeno un movimento di DOMINIO (Read, Write o Exit che non sia un messaggio statico di
     *       errore/conferma): il passo innesca davvero un trattamento di dati.</li>
     * </ol>
     * Il data group e l'oggetto di interesse sono presi da quel movimento di dominio (mai dal nome del pulsante); il Functional User e'
     * risolto dopo ({@link FunctionalUserResolver}). Senza un candidato con queste prove il processo resta senza Entry (violazione visibile).
     *
     * @return true se un passo e' stato promosso a Entry
     */
    public static boolean repairMissingEntry(FunctionalProcess fp, java.util.Set<String> inheritedFromIds, List<String> notes) {
        List<SubProcess> subs = fp.subProcesses;
        for (SubProcess sp : subs) {
            if (sp.unmeasured) return false;                              // misura incompleta: non si giudica
            if ("E".equals(sp.dataMovementType) && (sp.inlinedFrom == null || inheritedFromIds.contains(sp.inlinedFrom))) return false;
        }
        List<StepAnalyzer.Row> rows = new ArrayList<>(subs.size());
        for (final SubProcess sp : subs) {
            final String text = sp.description == null ? "" : sp.description;
            final boolean implicit = isImplicitRead(text);
            rows.add(new StepAnalyzer.Row() {
                @Override public String actor() { return implicit ? "System" : null; }
                @Override public String text() { return text; }
                @Override public boolean main() { return true; }
                @Override public boolean include() { return com.cosmic.vpplugin.document.UseCaseChunk.callTargetOf(text) != null; }
            });
        }
        for (int i = 0; i < subs.size(); i++) {
            SubProcess sp = subs.get(i);
            String text = sp.description == null ? "" : sp.description;
            if (sp.manuallyEdited || sp.dataMovementType != null || text.isEmpty()) continue;
            if (sp.inlinedFrom != null && !inheritedFromIds.contains(sp.inlinedFrom)) continue;   // passo di un frammento incluso
            if (rows.get(i).include() || StepAnalyzer.isSystemStep(rows.get(i).actor(), text)) continue;
            if (StepAnalyzer.isControlButton(text) || StepAnalyzer.isControlStep(text)) continue;
            StepAnalyzer.UserStep kind = StepAnalyzer.classifyInContext(rows, i);
            if (kind == null || !kind.expectsEntry()) continue;
            SubProcess domain = null;
            for (int j = i + 1; j < subs.size() && domain == null; j++) {
                SubProcess o = subs.get(j);
                String t = o.dataMovementType;
                if (!o.unmeasured && ("R".equals(t) || "W".equals(t) || ("X".equals(t) && !isMessageMovement(o)))) domain = o;
            }
            if (domain == null) return false;                             // nessun trattamento di dati dopo: niente Entry
            String ooi = identifiedObject(text);
            if (ooi == null) {
                ooi = !blank(domain.objectOfInterest) && !isUiName(domain.objectOfInterest) ? domain.objectOfInterest.trim()
                        : ooiFromDataGroup(domain.dataGroup);
            }
            if (ooi == null) return false;
            sp.dataMovementType = "E";
            sp.objectOfInterest = ooi;
            sp.dataGroup = domainDataGroup("E", kind, text, ooi);
            sp.functionalUser = null;                                     // risolto dal FunctionalUserResolver (attore dello use case)
            notes.add(Msg.get("note.entryAdded", sp.step, abbreviate(text, 60), sp.dataGroup, ooi, domain.step,
                    domain.dataMovementType));
            return true;
        }
        return false;
    }

    /**
     * Inserisce la Read implicita prima di un Exit che stampa/calcola quando il processo non ha gia' letto lo stesso oggetto.
     * I sotto-processi creati portano il prefisso {@link #IMPLICIT_READ_PREFIX} e la stessa etichetta della frase da cui derivano.
     */
    static void addImplicitReads(Result result, List<Sentence> sentences) {
        List<SubProcess> subs = result.functionalProcess.subProcesses;
        List<SubProcess> out = new ArrayList<>(subs.size() + 1);
        List<String> outLabels = new ArrayList<>(subs.size() + 1);
        boolean inserted = false;
        for (int i = 0; i < subs.size(); i++) {
            SubProcess sp = subs.get(i);
            Sentence s = i < sentences.size() ? sentences.get(i) : null;
            String label = i < result.labels.size() ? result.labels.get(i) : null;
            if (s != null && !sp.unmeasured && "X".equals(sp.dataMovementType) && !s.isInclude()
                    && StepAnalyzer.isSystemStep(s.actorHint, s.text) && StepAnalyzer.isPrintOrCalc(s.text)
                    && sp.objectOfInterest != null && !"Message".equalsIgnoreCase(sp.objectOfInterest.trim())
                    && !alreadyRead(out, sp.objectOfInterest)) {
                SubProcess read = new SubProcess();
                read.description = Msg.get("note.implicitRead", abbreviate(s.text, 70));
                read.dataMovementType = "R";
                read.dataGroup = sp.dataGroup;
                read.objectOfInterest = sp.objectOfInterest;
                out.add(read);
                outLabels.add(label);
                inserted = true;
                result.notes.add(Msg.get("note.readAdded", s.index, abbreviate(s.text, 60), sp.objectOfInterest));
            }
            out.add(sp);
            outLabels.add(label);
        }
        if (!inserted) return;
        subs.clear();
        subs.addAll(out);
        result.labels.clear();
        result.labels.addAll(outLabels);
        int n = 1;
        for (SubProcess sp : subs) sp.step = n++;
    }

    private static boolean alreadyRead(List<SubProcess> before, String ooi) {
        String key = canonicalName(ooi);
        for (SubProcess sp : before) {
            if (!sp.unmeasured && "R".equals(sp.dataMovementType) && key.equals(canonicalName(sp.objectOfInterest))) return true;
        }
        return false;
    }

    /** Minuscolo, solo lettere/cifre, plurale semplice rimosso: "Rooms" e "room" coincidono. */
    static String canonicalName(String s) {
        if (s == null) return "";
        String t = s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (t.endsWith("ies") && t.length() > 4) t = t.substring(0, t.length() - 3) + "y";
        else if (t.endsWith("s") && !t.endsWith("ss") && t.length() > 3) t = t.substring(0, t.length() - 1);
        return t;
    }

    /** "Hotel manager, Operator" -> "Hotel manager". */
    private static String firstActor(String cell) {
        if (cell == null) return null;
        String first = cell.split("[,/;]|\\bor\\b")[0].trim();
        return first.isEmpty() ? null : first;
    }

    /** L'evento scatenante e' la prima frase dello scenario (convenzione della ground truth: foglio "Triggering event"). */
    static String triggeringEventOf(Sentence first) {
        String t = first.text.trim();
        while (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    // ======================================================================
    // Contesto per il prompt
    // ======================================================================

    /** Una riga per frase (+ intestazioni di sezione), numerazione sequenziale non ambigua: "3. frase" o "3<TAB>Attore<TAB>frase". */
    private static String[] renderContextLines(List<Sentence> sentences) {
        List<String> lines = new ArrayList<>();
        String lastSection = "";
        for (Sentence s : sentences) {
            if (!s.section.equals(lastSection)) {
                if (!s.section.isEmpty()) lines.add(s.section);
                lastSection = s.section;
            }
            lines.add(s.actorHint != null ? s.index + "\t" + s.actorHint + "\t" + s.text : s.index + ". " + s.text);
        }
        return lines.toArray(new String[0]);
    }

    /** Il contesto e' sempre l'intero scenario; cambia solo la riga marcata con '>>> '. */
    private static String contextFor(String[] lines, int targetIndex) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (sb.length() > 0) sb.append('\n');
            if (isNumberedLineFor(line, targetIndex)) sb.append(">>> ");
            sb.append(line);
        }
        return sb.toString();
    }

    private static boolean isNumberedLineFor(String line, int idx) {
        String prefix = Integer.toString(idx);
        if (!line.startsWith(prefix) || line.length() <= prefix.length()) return false;
        char c = line.charAt(prefix.length());
        return c == '.' || c == '\t';
    }

    // ======================================================================
    // Parsing dell'output dello Step 1
    // ======================================================================

    /** Riga numerata: "1. frase", "2.a1. frase", "5.1 frase", "3)", "1<TAB>Doctor<TAB>frase". v7.2: accetta anche le etichette puntate "5.1". */
    /**
     * Riga numerata. v7.5 - il numero puo' essere INCOLLATO alla cella dell'attore ("5.System\tThe system checks ..."): l'output dello Split
     * del run v7.4 conteneva righe cosi'; senza spazio dopo il numero la riga non era riconosciuta e veniva accodata alla frase precedente
     * come "continuazione" (UC-PRE-04.4: la Write "records the new agency details" fusa con "calculates the new ID").
     */
    private static final Pattern STEP_ROW = Pattern.compile(
            "^\\s*(\\d+(?:\\.\\d+)*(?:\\.?[A-Za-z]\\d*)?)[.)]?(?:[\\t ]+|(?=[A-Z][^\\t\\n]{0,40}\\t\\S))(.+)$");
    /**
     * v7.5 - Inizio di un NUOVO passo numerato a meta' riga: numero, cella breve dell'attore e TAB (il separatore di colonna delle righe
     * tabellari). Il TAB rende la regola strutturale: una frase normale che contiene un numero ("for 3 nights") non viene mai spezzata.
     */
    private static final Pattern INLINE_STEP = Pattern.compile(
            "(?<=\\S)[ \\t]+(?=\\d{1,3}(?:\\.\\d+)*[.)][ \\t]*[A-Z][^\\t\\n]{0,40}\\t\\S)");
    private static final Pattern BULLET_ROW = Pattern.compile("^\\s*[-*•]\\s+(.+)$");
    private static final Pattern SECTION_HEADER = Pattern.compile(
            "(?i)^\\s*(?:main\\s+(?:success\\s+)?scenario|basic\\s+flow|main\\s+flow|normal\\s+(?:flow|scenario)"
                    + "|alternat(?:ive|e)\\s+(?:flows?|scenarios?)\\b.*|exceptions?\\b.*|extensions?\\b.*)\\s*:?\\s*$");

    /**
     * Trasforma il testo (output dello Split oppure scenario originale) in frasi atomiche. Tollera: fence markdown,
     * "Split:" iniziale, righe numerate (anche "2.a1."), righe tabellari con colonna attore, elenchi puntati, righe
     * di continuazione (frase spezzata su piu' righe), "###", intestazioni di sezione.
     */
    static List<Sentence> parseSentences(String text) {
        return parseSentences(text, Collections.<String>emptySet());
    }

    /**
     * v8.0 (P-7.5.6) - Come {@link #parseSentences(String)}, ma se una riga non ha la colonna dell'attore separata da TAB e il testo INIZIA con
     * una cella attore nota (una cella del documento come "System" o "Hotel Manager, Operator", o una lista di attori noti separati da
     * virgole), seguita da spazio e da una nuova frase con l'iniziale maiuscola, la cella diventa l'attore della riga. Lo Split del run v7.5
     * restituiva "9.\tSystem The system shows ..." e "Hotel Manager, Operator The user optionally fills ...": l'attore finiva nel testo del
     * passo (31 righe del CSV) e il suggerimento utente/sistema di {@link StepAnalyzer} si basava solo sul testo. Il riconoscimento usa
     * solo gli attori dichiarati, mai la forma delle parole.
     */
    static List<Sentence> parseSentences(String text, java.util.Collection<String> knownCells) {
        if (text == null) return Collections.emptyList();
        String cleaned = stripFences(text).replaceFirst("(?is)^\\s*split\\s*:\\s*", "");

        List<String[]> rows = new ArrayList<>();           // {sezione, attore|null, testo, etichetta|null}
        String section = "";
        boolean sawNumbered = false;
        List<String> physical = new ArrayList<>();
        for (String raw : cleaned.split("\\R")) {
            physical.addAll(java.util.Arrays.asList(INLINE_STEP.split(raw)));   // v7.5: due passi numerati sulla stessa riga -> due righe
        }
        for (String raw : physical) {
            String line = raw.replace(' ', ' ');
            if (line.trim().isEmpty() || line.trim().equals("###")) continue;
            if (line.trim().equalsIgnoreCase("split:")) continue;

            Matcher row = STEP_ROW.matcher(line);
            if (row.matches()) {
                sawNumbered = true;
                String rest = row.group(2).trim();
                String actor = null;
                String sentence = rest;
                int lastTab = rest.lastIndexOf('\t');
                if (lastTab >= 0) {
                    sentence = rest.substring(lastTab + 1).trim();
                    String actorCell = rest.substring(0, lastTab).trim();
                    actor = actorCell.isEmpty() ? null : actorCell;
                }
                if (actor == null) {
                    String[] split = splitLeadingActor(sentence, knownCells);
                    if (split != null) {
                        actor = split[0];
                        sentence = split[1];
                    }
                }
                if (!sentence.isEmpty()) rows.add(new String[]{section, actor, sentence, row.group(1)});
                continue;
            }
            if (SECTION_HEADER.matcher(line).matches()) {
                section = line.trim().replaceAll("\\s+", " ");
                continue;
            }
            Matcher bullet = BULLET_ROW.matcher(line);
            if (bullet.matches()) {
                rows.add(new String[]{section, null, bullet.group(1).trim(), null});
                continue;
            }
            if (sawNumbered && !rows.isEmpty()) {
                // riga di continuazione di una frase andata a capo
                String[] last = rows.get(rows.size() - 1);
                last[2] = last[2] + " " + line.trim();
            } else {
                rows.add(new String[]{section, null, line.trim(), null});   // testo senza numerazione: una frase per riga
            }
        }

        List<Sentence> out = new ArrayList<>();
        int i = 1;
        for (String[] r : rows) out.add(new Sentence(i++, r[2], r[1], r[0], r[3]));
        return out;
    }

    /**
     * v8.0 (G-2) - Ripristina nelle frasi dello Split le righe "Include UC-X" dello scenario originale che lo Split ha perso o riscritto. Per ogni
     * riga di include originale senza una riga di include con lo stesso id nello Split: se una frase dello Split ha lo stesso contenuto (Dice
     * sulle parole significative &gt;= {@value #INCLUDE_MATCH}) e' la riga riscritta e torna riga di include; altrimenti la riga di include si
     * inserisce dopo la frase dello Split piu' simile alla riga originale che la precede (in testa se e' la prima). E' la riconciliazione di una
     * trasformazione dell'LLM con il suo testo di partenza, non una regola sul dominio.
     */
    static List<Sentence> restoreIncludeRows(List<Sentence> split, List<Sentence> original, List<String> notes) {
        if (split == original) return split;
        List<Sentence> out = new ArrayList<>(split);
        boolean changed = false;
        for (int oi = 0; oi < original.size(); oi++) {
            Sentence inc = original.get(oi);
            String target = com.cosmic.vpplugin.document.UseCaseChunk.callTargetOf(inc.text);
            if (target == null) continue;
            boolean present = false;
            for (Sentence x : out) {
                String t = com.cosmic.vpplugin.document.UseCaseChunk.callTargetOf(x.text);
                if (t != null && ScenarioExpander.normalizeId(t).equals(ScenarioExpander.normalizeId(target))) present = true;
            }
            if (present) continue;
            int best = -1;
            double bestScore = 0;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).isInclude()) continue;
                double d = dice(words(includeDescription(inc.text)), words(out.get(i).text));
                // la frase deve somigliare alla riga di include PIU' che a qualunque riga propria dell'originale (altrimenti e' un passo proprio)
                boolean ownBetter = false;
                for (Sentence o : original) {
                    if (o.isInclude()) continue;
                    if (dice(words(o.text), words(out.get(i).text)) >= d) { ownBetter = true; break; }
                }
                if (!ownBetter && d > bestScore) { bestScore = d; best = i; }
            }
            Sentence restored;
            if (best >= 0 && bestScore >= INCLUDE_MATCH) {
                Sentence old = out.get(best);
                restored = new Sentence(old.index, inc.text, inc.actorHint != null ? inc.actorHint : old.actorHint, old.section, old.label);
                out.set(best, restored);
                notes.add(Msg.get("note.includeRestored", target, abbreviate(old.text, 60)));
            } else {
                int after = -1;
                if (oi > 0) {
                    double s2 = 0;
                    for (int i = 0; i < out.size(); i++) {
                        double d = dice(words(original.get(oi - 1).text), words(out.get(i).text));
                        if (d > s2) { s2 = d; after = i; }
                    }
                }
                restored = new Sentence(0, inc.text, inc.actorHint, inc.section, inc.label);
                out.add(after + 1, restored);
                notes.add(Msg.get("note.includeLost", target));
            }
            changed = true;
        }
        if (!changed) return split;
        List<Sentence> renumbered = new ArrayList<>(out.size());
        int i = 1;
        for (Sentence x : out) renumbered.add(new Sentence(i++, x.text, x.actorHint, x.section, x.label));
        return renumbered;
    }

    /** true se almeno una parola significativa delle frasi dello Split compare nelle righe originali (P-10.1.11). */
    /**
     * Lo Split divide le frasi, non le accorcia (P-10.1.69). Se da una riga del documento esce una frase sola e le mancano parole della riga
     * ("searches for foods and the associated categories" -> "searches for foods"), vale il testo del documento. Nel dubbio non si tocca nulla:
     * righe con piu' periodi, frasi che possono venire anche da un'altra riga, parole che si ritrovano nella frase accanto (riga divisa).
     */
    static List<Sentence> restoreLostText(List<Sentence> split, List<Sentence> original, List<String> notes) {
        if (split == original) return split;
        List<Sentence> out = new ArrayList<>(split);
        for (Sentence row : original) {
            if (row.isInclude() || row.text.trim().matches("(?s).*[.;]\\s+\\S.*")) continue;
            java.util.Set<String> all = new java.util.HashSet<>(words(row.text));
            int only = -1, derived = 0;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).isInclude()) continue;
                java.util.Set<String> mine = new java.util.HashSet<>(words(out.get(i).text));
                java.util.Set<String> shared = new java.util.HashSet<>(mine);
                shared.retainAll(all);
                if (mine.size() < 2 || shared.size() < DERIVED_FROM_ROW * mine.size()) continue;
                derived++;
                only = i;
            }
            if (derived != 1) continue;
            double d = dice(words(row.text), words(out.get(only).text));
            boolean elsewhere = false;
            for (Sentence other : original) elsewhere |= other != row && dice(words(other.text), words(out.get(only).text)) >= d;
            if (elsewhere) continue;
            all.removeAll(words(out.get(only).text));
            java.util.Set<String> gone = new java.util.HashSet<>(all);
            gone.removeAll(NO_CONTENT);
            if (only > 0) gone.removeAll(words(out.get(only - 1).text));
            if (only + 1 < out.size()) gone.removeAll(words(out.get(only + 1).text));
            if (gone.isEmpty()) continue;
            Sentence s = out.get(only);
            out.set(only, new Sentence(s.index, row.text, s.actorHint, s.section, s.label));
            notes.add(Msg.get("note.wordsLost", String.join(", ", new java.util.TreeSet<>(all)), abbreviate(row.text, 100)));
        }
        return out;
    }

    /** Quota delle parole di una frase dello Split che devono stare nella riga da cui la si fa derivare. */
    private static final double DERIVED_FROM_ROW = 0.8;
    /** Parole che lo Split puo' togliere senza perdere nessun dato. */
    private static final java.util.Set<String> NO_CONTENT = new java.util.HashSet<>(java.util.Arrays.asList(
            "each", "every", "all", "any", "then", "also", "finally", "having", "following"));

    private static boolean sharesWords(List<Sentence> split, List<Sentence> original) {
        java.util.Set<String> o = new java.util.HashSet<>();
        for (Sentence s : original) o.addAll(words(s.text));
        for (Sentence s : split) for (String w : words(s.text)) if (o.contains(w)) return true;
        return false;
    }

    /** Soglia di somiglianza fra una riga di include e la sua riscrittura nello Split. */
    static final double INCLUDE_MATCH = 0.5;

    /** Il contenuto di una riga di include: il testo fra parentesi (o quello dopo l'id). */
    private static String includeDescription(String includeRow) {
        String t = com.cosmic.vpplugin.document.UseCaseChunk.normalizeDashes(includeRow);
        int open = t.indexOf('(');
        int close = t.lastIndexOf(')');
        if (open >= 0 && close > open) return t.substring(open + 1, close);
        return t.replaceFirst("(?i)^\\s*include[sd]?\\s+(?:the\\s+)?(?:use\\s+case\\s+)?UC[-_]?[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)*[.]?", "");
    }

    private static final java.util.Set<String> DICE_STOP = new java.util.HashSet<>(java.util.Arrays.asList(
            "the", "a", "an", "of", "to", "in", "on", "for", "and", "or", "by", "with", "his", "her", "its", "their", "is", "are", "be",
            "system", "user", "actor", "that", "this", "from", "into", "at", "as"));

    private static java.util.Set<String> words(String s) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (s == null) return out;
        for (String w : s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim().split(" ")) {
            if (w.length() < 2 || DICE_STOP.contains(w)) continue;
            String st = w.length() > 4 && w.endsWith("ion") ? w.substring(0, w.length() - 3)
                    : w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w;
            if (st.length() > 5 && st.endsWith("e")) st = st.substring(0, st.length() - 1);
            out.add(st);
        }
        return out;
    }

    private static double dice(java.util.Set<String> a, java.util.Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int inter = 0;
        for (String x : a) if (b.contains(x)) inter++;
        return 2.0 * inter / (a.size() + b.size());
    }

    /**
     * v8.0 (P-7.5.6) - {cella attore, frase} se {@code sentence} inizia con una cella attore nota seguita da spazio e da una frase che comincia
     * con la maiuscola; null altrimenti. Una cella e' nota se coincide (maiuscole a parte) con una cella del documento, oppure se e' una lista
     * di nomi noti separati da virgola / "and" / "or".
     */
    static String[] splitLeadingActor(String sentence, java.util.Collection<String> knownCells) {
        if (sentence == null || knownCells == null || knownCells.isEmpty()) return null;
        java.util.Set<String> names = new java.util.HashSet<>();
        for (String c : knownCells) {
            if (c == null) continue;
            names.add(c.trim().toLowerCase(java.util.Locale.ROOT));
            for (String part : c.split("\\s*(?:,|\\band\\b|\\bor\\b)\\s*")) {
                if (!part.trim().isEmpty()) names.add(part.trim().toLowerCase(java.util.Locale.ROOT));
            }
        }
        String best = null;
        String[] words = sentence.trim().split(" ");
        StringBuilder prefix = new StringBuilder();
        for (int k = 0; k < words.length - 1 && k < 8; k++) {
            prefix.append(k == 0 ? "" : " ").append(words[k]);
            String cell = prefix.toString().replaceAll("[,]+$", "").trim();
            String next = words[k + 1];
            if (next.isEmpty() || !Character.isUpperCase(next.charAt(0))) continue;
            if (isKnownCell(cell, names)) best = cell;
        }
        if (best == null) return null;
        String rest = sentence.trim().substring(best.length()).replaceFirst("^[,\\s]+", "").trim();
        return rest.isEmpty() ? null : new String[]{best, rest};
    }

    private static boolean isKnownCell(String cell, java.util.Set<String> names) {
        String low = cell.toLowerCase(java.util.Locale.ROOT);
        if (names.contains(low)) return true;
        String[] parts = low.split("\\s*(?:,|\\band\\b|\\bor\\b)\\s*");
        if (parts.length < 2) return false;
        for (String p : parts) if (p.isEmpty() || !names.contains(p)) return false;
        return true;
    }

    // ======================================================================
    // Parsing della risposta (micro-JSON)
    // ======================================================================

    private static final Pattern DM_TEXT_LINE = Pattern.compile(
            "(?is).*?(?:FU\\s*\\((.*?)\\)\\s*[-–—]\\s*)?DG\\s*\\((.*?)\\)\\s*[-–—]\\s*OOI\\s*\\((.*?)\\)\\s*[-–—]\\s*(Entry|Exit|Read|Write|Delete)\\b.*");
    private static final Pattern NO_DM_TEXT = Pattern.compile("(?is).*\\bno data movement\\b.*");

    /**
     * Interpreta la risposta a una singola frase.
     *
     * @return il micro-risultato; {@code null} se la risposta non e' interpretabile (-> retry).
     *         Un risultato con {@code type == null} significa "nessun data movement" ESPLICITO: e' una risposta valida.
     */
    static Movement parseMovement(String raw) {
        if (raw == null) return null;
        String content = stripFences(raw).trim();
        if (content.isEmpty()) return null;

        // 1) JSON (formato richiesto)
        for (String candidate : balancedObjects(content)) {
            for (String text : new String[]{candidate, candidate.replaceAll(",\\s*([}\\]])", "$1")}) {
                try {
                    Map<String, Object> m = MiniJsonParser.parseObject(text);
                    Object dmRaw = firstPresent(m, "dataMovementType", "dataMovement", "movement", "dm", "type");
                    if (dmRaw == null && !containsAnyKey(m, "dataMovementType", "dataMovement", "movement", "dm", "type")) continue;
                    String type = canonicalMovement(dmRaw == null ? null : String.valueOf(dmRaw));
                    if (INVALID.equals(type)) return null;
                    return new Movement(
                            nullIfBlank(asText(firstPresent(m, "functionalUser", "fu"))),
                            type,
                            nullIfBlank(asText(firstPresent(m, "dataGroup", "dg"))),
                            nullIfBlank(asText(firstPresent(m, "objectOfInterest", "ooi"))));
                } catch (RuntimeException ignored) { /* prova la variante successiva */ }
            }
        }

        // 2) Ripiego: report testuale CosMet ("DG (..) - OOI (..) - Entry" / "No data movement")
        Matcher dm = DM_TEXT_LINE.matcher(content);
        if (dm.matches()) {
            String type = canonicalMovement(dm.group(4));
            if (INVALID.equals(type)) return null;
            return new Movement(nullIfBlank(dm.group(1)), type, nullIfBlank(dm.group(2)), nullIfBlank(dm.group(3)));
        }
        if (NO_DM_TEXT.matcher(content).matches()) {
            return new Movement(null, null, null, null);
        }
        return null;
    }

    /** Sentinella di "valore presente ma non valido" (confrontata con equals: nessun tipo valido ha questo testo). */
    static final String INVALID = "?INVALID?";

    /**
     * Normalizza il tipo di movimento in "E"/"X"/"R"/"W"/null. {@link #INVALID} se il valore e' ambiguo (due movimenti
     * diversi nello stesso campo, es. "Read, Exit") o non e' un tipo noto.
     */
    static String canonicalMovement(String v) {
        if (v == null) return null;
        String t = v.trim();
        if (t.isEmpty()) return null;
        String lower = t.toLowerCase();
        if (lower.equals("null") || lower.equals("none") || lower.equals("no") || lower.equals("n/a") || lower.equals("-")
                || lower.startsWith("no data")) {
            return null;
        }
        if (t.length() == 1) {
            switch (Character.toUpperCase(t.charAt(0))) {
                case 'E': return "E";
                case 'X': return "X";
                case 'R': return "R";
                case 'W': case 'D': return "W";
                default: return INVALID;
            }
        }
        Set<String> found = new LinkedHashSet<>();
        for (String word : lower.replaceAll("[^a-z]+", " ").trim().split(" ")) {
            switch (word) {
                case "entry": found.add("E"); break;
                case "exit": found.add("X"); break;
                case "read": found.add("R"); break;
                case "write": case "delete": found.add("W"); break;
                default: break;
            }
        }
        return found.size() == 1 ? found.iterator().next() : INVALID;
    }

    private static Object firstPresent(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            Object v = m.get(k);
            if (v != null) return v;
        }
        return null;
    }

    private static boolean containsAnyKey(Map<String, Object> m, String... keys) {
        for (String k : keys) if (m.containsKey(k)) return true;
        return false;
    }

    private static String asText(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /** Oggetti JSON bilanciati nel testo (rispetta le stringhe), dal piu' esterno al piu' interno, al massimo 5. */
    private static List<String> balancedObjects(String s) {
        List<String> out = new ArrayList<>();
        for (int start = s.indexOf('{'); start >= 0 && out.size() < 5; start = s.indexOf('{', start + 1)) {
            int depth = 0;
            boolean inString = false;
            for (int i = start; i < s.length(); i++) {
                char c = s.charAt(i);
                if (inString) {
                    if (c == '\\') i++;
                    else if (c == '"') inString = false;
                } else if (c == '"') inString = true;
                else if (c == '{') depth++;
                else if (c == '}' && --depth == 0) {
                    out.add(s.substring(start, i + 1));
                    break;
                }
            }
        }
        return out;
    }

    // ======================================================================
    // Utilita'
    // ======================================================================

    private static String stripFences(String content) {
        String trimmed = content.trim();
        if (!trimmed.startsWith("```")) return trimmed;
        int firstNewline = trimmed.indexOf('\n');
        String body = firstNewline >= 0 ? trimmed.substring(firstNewline + 1) : trimmed;
        int closing = body.lastIndexOf("```");
        return (closing >= 0 ? body.substring(0, closing) : body).trim();
    }

    private static String nullIfBlank(String s) {
        if (s == null) return null;
        String t = s.trim();
        return (t.isEmpty() || t.equalsIgnoreCase("null") || t.equalsIgnoreCase("n/a") || t.equals("-")) ? null : t;
    }

    private static String abbreviate(String s, int max) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }
}
