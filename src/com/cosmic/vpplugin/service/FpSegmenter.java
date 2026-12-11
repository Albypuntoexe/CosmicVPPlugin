package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.json.MiniJsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * v7.0 - STEP 1b: individua i TRIGGERING EVENT di uno use case e lo divide in uno o piu' PROCESSI FUNZIONALI.
 *
 * <h3>Perche' esiste</h3>
 * Fino alla v6 ogni use case produceva SEMPRE un solo Functional Process (relazione 1:1 imposta dal codice: l'evento scatenante era
 * "la prima frase" e tutte le altre frasi finivano nello stesso processo). In COSMIC pero' un processo funzionale e' una transazione
 * completa avviata da UN evento scatenante: se, dopo che il sistema ha gia' consegnato un risultato, l'utente compie una nuova azione
 * (es. "Reserve rooms": seleziona le camere -> il sistema le elenca; preme "Reservation" -> il sistema mostra la prenotazione; inserisce
 * i dati del cliente -> il sistema memorizza), si tratta di piu' processi funzionali.
 *
 * <h3>Principio di progetto: l'LLM propone, il codice decide</h3>
 * Un modello da 20B non e' affidabile nel dire "dove finisce un processo" da solo. Per questo:
 * <ol>
 *   <li>l'LLM riceve i passi numerati dello use case con una definizione rigorosa di triggering event ({@link CosmicPrompts#SYSTEM_SEGMENT_FP})
 *       e propone le etichette dei passi che iniziano un nuovo FP;</li>
 *   <li>il codice Java SCARTA le proposte non ammissibili ({@link #isTriggerCandidate}: il confine puo' stare solo su un passo del
 *       MAIN SCENARIO eseguito da un attore, mai da "System", mai su una riga "Include UC-...", mai in un flusso alternativo/eccezione);</li>
 *   <li>i flussi alternativi e le eccezioni vengono attaccati al processo del passo a cui si riferiscono ("5.a1" -> passo 5);</li>
 *   <li>dopo la misura, {@link FpNormalizer} FONDE i processi che non sono completi (senza Entry o senza Write/Exit): una transazione
 *       incompleta non e' un FP valido, quindi il confine proposto era sbagliato.</li>
 * </ol>
 * Se la chiamata LLM fallisce o la risposta non e' valida si ricade sul comportamento sicuro: UN solo processo (il default del COSMIC
 * quando non si riconosce un nuovo evento).
 *
 * La classe e' pura Java (nessuna dipendenza da Swing/VP/HTTP): il trasporto e' iniettato con {@link CosmicMicroLoop.LlmCall}.
 */
public final class FpSegmenter {

    /** Un processo funzionale candidato: le righe dello scenario che gli appartengono. */
    public static final class Segment {
        /** Righe (MAIN SCENARIO + flussi alternativi/eccezioni collegati) in ordine di documento. */
        public final List<StepRow> rows;
        /** Testo del triggering event: la riga del MAIN SCENARIO che avvia il processo (senza punto finale). */
        public final String triggeringEvent;

        Segment(List<StepRow> rows, String triggeringEvent) {
            this.rows = Collections.unmodifiableList(rows);
            this.triggeringEvent = triggeringEvent;
        }

        /** Le righe nel formato dello scenario del documento, con le intestazioni di sezione al posto giusto. */
        public List<String> toScenarioLines() {
            return renderLines(rows);
        }
    }

    /** Massimo di processi per use case: oltre, la proposta dell'LLM e' considerata inaffidabile (si tiene un solo processo). */
    static final int MAX_PROCESSES_PER_USE_CASE = 8;

    private final CosmicMicroLoop.LlmCall llm;
    private final CosmicMicroLoop.Observer observer;

    public FpSegmenter(CosmicMicroLoop.LlmCall llm, CosmicMicroLoop.Observer observer) {
        this.llm = llm;
        this.observer = observer;
    }

    // ======================================================================
    // API
    // ======================================================================

    /**
     * Divide lo scenario in processi funzionali.
     *
     * @param ucName nome dello use case (solo per il prompt)
     * @param rows   righe dello scenario GIA' ESPANSO (frammenti inclusi sostituiti, requisiti ereditati)
     * @return almeno un segmento; mai null
     */
    public List<Segment> segment(String ucName, List<StepRow> rows) throws InterruptedException {
        List<Integer> candidates = new ArrayList<>();
        int firstMain = firstMainIndex(rows);
        for (int i = firstMain + 1; i < rows.size() && firstMain >= 0; i++) {
            // v7.2 - un candidato deve anche (a) non essere un passo di solo controllo e (b) seguire un risultato gia' consegnato;
            // v7.3 - (c) non essere la scelta di un elemento dall'elenco appena mostrato (continua la stessa transazione)
            if (isTriggerCandidate(rows.get(i)) && !isControlOnly(rows.get(i)) && deliveredBetween(rows, firstMain, i)
                    && !selectsFromJustShownList(rows, firstMain, i)) candidates.add(i);
        }
        if (firstMain < 0 || candidates.isEmpty()) {
            return single(rows);                       // nessun passo puo' essere un secondo evento scatenante: niente chiamata LLM
        }

        List<String> proposed;
        try {
            proposed = askLlm(ucName, rows);
        } catch (IOException e) {
            observer.onLog("Segmentazione dei triggering event non disponibile (" + e.getMessage() + "): un solo processo funzionale.");
            return single(rows);
        }
        List<Integer> boundaries = validBoundaries(rows, proposed);
        if (boundaries.size() > MAX_PROCESSES_PER_USE_CASE) {
            observer.onLog("Segmentazione: " + boundaries.size() + " processi proposti (oltre il massimo " + MAX_PROCESSES_PER_USE_CASE
                    + "): proposta scartata, un solo processo funzionale.");
            return single(rows);
        }
        return buildSegments(rows, boundaries);
    }

    // ======================================================================
    // Chiamata LLM
    // ======================================================================

    private List<String> askLlm(String ucName, List<StepRow> rows) throws IOException, InterruptedException {
        String user = CosmicPrompts.userSegment(ucName, String.join("\n", renderLines(rows)));
        for (int attempt = 1; attempt <= 2; attempt++) {
            observer.checkCancelled();
            String raw = llm.call(CosmicPrompts.SYSTEM_SEGMENT_FP, attempt == 1 ? user : user + CosmicPrompts.USER_SEGMENT_STRICT_SUFFIX);
            List<String> labels = parseProposal(raw);
            if (labels != null) return labels;
            observer.onLog("Segmentazione: risposta non interpretabile" + (attempt == 1 ? ", retry con promemoria di formato." : "."));
        }
        return Collections.emptyList();
    }

    /**
     * Estrae le etichette dei passi proposti come triggering event. {@code null} se la risposta non e' interpretabile; lista vuota se
     * e' interpretabile ma senza processi.
     */
    static List<String> parseProposal(String raw) {
        if (raw == null) return null;
        String text = raw.trim();
        if (text.startsWith("```")) {
            int nl = text.indexOf('\n');
            text = nl >= 0 ? text.substring(nl + 1) : text;
            int close = text.lastIndexOf("```");
            if (close >= 0) text = text.substring(0, close);
            text = text.trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        String json = text.substring(start, end + 1);
        for (String candidate : new String[]{json, json.replaceAll(",\\s*([}\\]])", "$1")}) {
            try {
                Map<String, Object> m = MiniJsonParser.parseObject(candidate);
                Object processes = m.get("processes");
                if (!(processes instanceof List)) continue;
                List<String> out = new ArrayList<>();
                for (Object o : (List<?>) processes) {
                    if (!(o instanceof Map)) continue;
                    Object step = ((Map<?, ?>) o).get("triggeringStep");
                    String label = labelOf(step);
                    if (label != null) out.add(label);
                }
                return out;
            } catch (RuntimeException ignored) { /* prova la variante successiva */ }
        }
        return null;
    }

    private static String labelOf(Object step) {
        if (step == null) return null;
        if (step instanceof Number) {
            double d = ((Number) step).doubleValue();
            return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
        }
        String s = String.valueOf(step).trim().replaceAll("[.):]+$", "");
        return s.isEmpty() ? null : s;
    }

    // ======================================================================
    // Validazione deterministica (e' qui che si decide, non nell'LLM)
    // ======================================================================

    /**
     * Converte le etichette proposte in indici di riga validi, in ordine crescente, sempre con il primo passo del MAIN SCENARIO come
     * primo confine. Una proposta e' scartata se: l'etichetta non esiste fra le righe del main scenario, la riga non e' un candidato
     * (attore "System", riga di include, flusso alternativo) o non segue il confine precedente.
     */
    static List<Integer> validBoundaries(List<StepRow> rows, List<String> proposedLabels) {
        int firstMain = firstMainIndex(rows);
        List<Integer> out = new ArrayList<>();
        if (firstMain < 0) return out;
        out.add(firstMain);
        if (proposedLabels == null) return out;
        for (String label : proposedLabels) {
            int idx = findMainRow(rows, label);
            if (idx <= out.get(out.size() - 1)) continue;          // non trovata, duplicata o fuori ordine
            if (!isTriggerCandidate(rows.get(idx))) continue;      // attore System, include, flusso alternativo
            // v7.2 - regole del triggering event (prompt.py / regole 2-4 del prompt di segmentazione) verificate in Java:
            if (isControlOnly(rows.get(idx))) continue;            // conferma, chiusura, sfoglia i risultati: mai un nuovo evento
            if (!deliveredBetween(rows, out.get(out.size() - 1), idx)) continue;   // il processo precedente non ha ancora consegnato un risultato
            if (selectsFromJustShownList(rows, out.get(out.size() - 1), idx)) continue;   // v7.3: scelta dall'elenco appena mostrato
            out.add(idx);
        }
        return out;
    }

    /** true se il passo e' solo di controllo del flusso (conferma, annullamento, chiusura, scorrimento): non porta una nuova richiesta. */
    static boolean isControlOnly(StepRow r) {
        return StepAnalyzer.isControlStep(r.text);
    }

    /**
     * v7.2 - true se, fra la riga {@code from} (inizio del processo corrente, esclusa) e la riga {@code to} (candidato, esclusa), il sistema ha
     * GIA' CONSEGNATO un risultato: ha mostrato/elencato dati o un messaggio, ha memorizzato dati, oppure e' stato eseguito un processo
     * autonomo (use case incluso caso B o "executes the main scenario of UC-..."). Una form vuota, una richiesta di conferma, una verifica di
     * formato e i passi di un frammento incluso non autonomo (righe "N.iK", caso A) NON sono risultati: dopo di essi il sistema attende ancora
     * l'utente e il passo successivo dell'utente continua lo stesso processo (esempio "Search for rooms": mostra la form, l'utente la compila).
     */
    static boolean deliveredBetween(List<StepRow> rows, int from, int to) {
        for (int i = from + 1; i < to && i < rows.size(); i++) {
            StepRow r = rows.get(i);
            if (!r.main || StepAnalyzer.isInlinedLabel(r.label)) continue;
            if (UseCaseChunk.includeTargetOf(r.text) != null || ScenarioExpander.executesTargetOf(r.text) != null) return true;
            if (StepAnalyzer.deliversResult(r.actor, r.text)) return true;
        }
        return false;
    }

    /**
     * v7.3 - true se il passo {@code to} SCEGLIE un elemento ("selects a new room code", "presses 'Reservation' relating to ...") dalla
     * risposta che il sistema ha appena dato: l'ultimo risultato consegnato fra {@code from} e {@code to} e' un ELENCO/una visualizzazione di
     * dati archiviati (o il risultato di un processo incluso/richiamato), senza altri passi dell'utente in mezzo.
     *
     * <p>Definizione rigorosa di Triggering Event (ISO/IEC 19761, regole di prompt.py e FP1(2).xlsx): un nuovo processo funzionale inizia
     * solo quando l'utente funzionale invia al software un NUOVO insieme di dati o una NUOVA richiesta indipendente. Scegliere un elemento
     * dalla lista appena ricevuta dipende da quella risposta e prosegue la stessa transazione: nella v7.2 gli esempi del prompt insegnavano
     * il contrario ("Reserve rooms" e "Room change" in tre FP ciascuno) e il run v7.1 ha prodotto 77 FP su 66 use case.</p>
     */
    static boolean selectsFromJustShownList(List<StepRow> rows, int from, int to) {
        if (to <= 0 || to >= rows.size() || !StepAnalyzer.isSelection(rows.get(to).text)) return false;
        for (int i = to - 1; i > from && i >= 0; i--) {
            StepRow p = rows.get(i);
            if (!p.main || StepAnalyzer.isInlinedLabel(p.label)) continue;
            if (UseCaseChunk.includeTargetOf(p.text) != null || ScenarioExpander.executesTargetOf(p.text) != null) return true;
            if (StepAnalyzer.isSystemStep(p.actor, p.text)) {
                if (StepAnalyzer.deliversList(p.actor, p.text)) return true;
                if (StepAnalyzer.deliversResult(p.actor, p.text)) return false;      // ha memorizzato / mostrato un messaggio: transazione chiusa
                continue;
            }
            return false;                                                         // un altro passo dell'utente in mezzo
        }
        return false;
    }

    /** Un passo puo' avviare un nuovo FP solo se e' del MAIN SCENARIO, non e' un "Include UC-..." e non lo esegue il sistema. */
    static boolean isTriggerCandidate(StepRow r) {
        if (!r.main) return false;
        if (UseCaseChunk.includeTargetOf(r.text) != null) return false;
        return !isSystemStep(r);
    }

    /** true se il passo e' eseguito dal sistema ("System", "The system ..."). */
    static boolean isSystemStep(StepRow r) {
        if (r.actor != null) {
            String a = r.actor.trim().toLowerCase();
            return a.equals("system") || a.equals("the system") || a.startsWith("system ");
        }
        String t = r.text == null ? "" : r.text.trim().toLowerCase();
        return t.startsWith("the system") || t.startsWith("system ");
    }

    private static int firstMainIndex(List<StepRow> rows) {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).main) return i;
        return -1;
    }

    /** Indice della riga del MAIN SCENARIO con quell'etichetta (esatta, altrimenti solo numero se unico); -1 se assente. */
    private static int findMainRow(List<StepRow> rows, String label) {
        String wanted = label.trim();
        for (int i = 0; i < rows.size(); i++) {
            StepRow r = rows.get(i);
            if (r.main && r.label != null && r.label.trim().equalsIgnoreCase(wanted)) return i;
        }
        return -1;
    }

    // ======================================================================
    // Costruzione dei segmenti
    // ======================================================================

    private static List<Segment> single(List<StepRow> rows) {
        int first = firstMainIndex(rows);
        return Collections.singletonList(new Segment(new ArrayList<>(rows), first < 0 ? null : triggerText(triggerRow(rows, first, rows.size()))));
    }

    /**
     * Distribuisce le righe nei segmenti. Le righe del MAIN SCENARIO vanno al segmento del confine che le precede; le righe dei flussi
     * alternativi e delle eccezioni al segmento della riga del main scenario con lo stesso numero ("5.a1" -> passo 5); se non c'e',
     * al segmento dell'ultima riga del main scenario.
     */
    static List<Segment> buildSegments(List<StepRow> rows, List<Integer> boundaries) {
        if (boundaries.size() <= 1) return single(rows);
        int n = rows.size();
        int[] segOf = new int[n];
        int lastMainSeg = 0;
        for (int i = 0; i < n; i++) {
            if (!rows.get(i).main) continue;
            int seg = 0;
            for (int b = 0; b < boundaries.size(); b++) if (boundaries.get(b) <= i) seg = b;
            segOf[i] = seg;
            lastMainSeg = seg;
        }
        for (int i = 0; i < n; i++) {
            StepRow r = rows.get(i);
            if (r.main) continue;
            int target = -1;
            int base = r.baseStep();
            if (base >= 0) {
                for (int j = 0; j < n; j++) {
                    if (rows.get(j).main && rows.get(j).baseStep() == base) { target = j; break; }
                }
            }
            segOf[i] = target >= 0 ? segOf[target] : lastMainSeg;
        }
        List<Segment> out = new ArrayList<>();
        for (int k = 0; k < boundaries.size(); k++) {
            List<StepRow> part = new ArrayList<>();
            for (int i = 0; i < n; i++) if (segOf[i] == k) part.add(rows.get(i));
            out.add(new Segment(part, triggerText(triggerRow(rows, boundaries.get(k), k + 1 < boundaries.size() ? boundaries.get(k + 1) : rows.size()))));
        }
        return out;
    }

    /**
     * v7.4 - La riga del triggering event a partire dal confine {@code from}: la prima riga del MAIN SCENARIO del segmento che non sia il
     * richiamo di un altro use case ("Include UC-...", "executes UC-..."): un richiamo non e' un evento (UC-GES-05.2 iniziava con il richiamo
     * di UC-GES-02.1 e quella frase diventava il triggering event). Se non c'e', la riga del confine.
     */
    static StepRow triggerRow(List<StepRow> rows, int from, int to) {
        for (int i = from; i < to && i < rows.size(); i++) {
            StepRow r = rows.get(i);
            if (r.main && UseCaseChunk.includeTargetOf(r.text) == null && ScenarioExpander.executesTargetOf(r.text) == null) return r;
        }
        return rows.get(from);
    }

    private static String triggerText(StepRow r) {
        String t = r.text == null ? "" : r.text.trim();
        while (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    /** Righe -> righe di testo nel formato del documento, con l'intestazione di sezione quando cambia. */
    static List<String> renderLines(List<StepRow> rows) {
        List<String> lines = new ArrayList<>();
        String lastSection = null;
        for (StepRow r : rows) {
            String section = r.section == null ? "" : r.section;
            if (!section.equals(lastSection)) {
                if (!section.isEmpty()) lines.add(section);
                lastSection = section;
            }
            lines.add(r.toLine());
        }
        return lines;
    }

    /** Solo per i test: etichette dei passi del main scenario che avviano ciascun processo. */
    static List<String> boundaryLabels(List<StepRow> rows, List<Integer> boundaries) {
        List<String> out = new ArrayList<>();
        for (int idx : boundaries) out.add(rows.get(idx).label);
        return out;
    }
}
