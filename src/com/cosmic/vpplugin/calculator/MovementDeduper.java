package com.cosmic.vpplugin.calculator;

import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * v8.0 (G-6) - La deduplicazione per (tipo, data group, oggetto) descritta qui sotto ({@link Mode#FULL}) NON e' piu' quella in uso: [CosMet]
 * prevede una sola regola di "conta una volta per processo", per i messaggi di errore/conferma, e il ground truth conta movimenti ripetuti dello
 * stesso tipo sullo stesso oggetto in passi diversi (FP29: Write di cancellazione e di memorizzazione; FP23: Exit Room due volte). Resta solo
 * la regola C (Entry consecutive sullo stesso oggetto = una form), scelta contro il ground truth: vedi {@link #mode}.
 *
 * <p>(Descrizione v7.2) Deduplicazione RIGOROSA dei data movement dentro UN processo funzionale.
 *
 * <h3>La regola COSMIC</h3>
 * In un processo funzionale lo stesso data movement (stesso TIPO, stesso DATA GROUP, stesso OGGETTO DI INTERESSE) vale UN solo CFP,
 * comunque lo scenario lo ripeta con frasi diverse ("The system updates the room" ... "The system saves the room"). Fino alla v7.1 la
 * regola era applicata solo con corrispondenza esatta del testo minuscolo: "Room details" e "Room detail", "Customer" e "Customers file" erano
 * movimenti diversi, e il processo "Room change - FP2" arrivava a E=2 X=4 R=3 W=6.
 *
 * <h3>Cosa fa questa classe</h3>
 * <ol>
 *   <li><b>Nome canonico</b> ({@link #canonical}): minuscolo, senza punteggiatura, senza articoli/preposizioni, plurali ridotti al singolare,
 *       senza parole "generiche" in coda (details, data, information, record, file, table, list...). Cosi' "Requested Services",
 *       "requested service details" e "Requested service" coincidono; "Reservation header" e "Reservation" restano distinti (header e'
 *       significativo).</li>
 *   <li><b>Chiave</b> ({@link #key}) = tipo | data group | oggetto. Se UNO dei due nomi manca si usa l'altro (prima il movimento senza oggetto non
 *       veniva mai deduplicato e gonfiava il totale); se mancano entrambi la chiave non esiste e il movimento si conta (non si decide "a occhio").</li>
 *   <li><b>Entry consecutive</b> (regola C): piu' Entry sullo stesso oggetto senza nessun altro movimento (Read/Write/Exit) in mezzo sono lo stesso
 *       scambio di dati dell'utente verso il sistema (una form compilata campo per campo, un attributo per frase): valgono UN Entry. Un
 *       data group e' l'insieme degli attributi di UN oggetto di interesse: i campi dello stesso oggetto non sono data group diversi.</li>
 * </ol>
 * Il messaggio di errore/conferma (X "Message") e' trattato a parte dal calcolatore: conta una volta per processo.
 * Classe pura Java, stateful per processo: se ne crea una per ogni processo funzionale ({@link #isDuplicate}).
 */
public final class MovementDeduper {

    /**
     * v8.0 (G-6) - Quale deduplicazione applicare oltre ai messaggi (che il calcolatore conta sempre una sola volta per processo).
     * <ul>
     *   <li>{@link #FULL}: la regola v7.2-v7.5 (stesso tipo + data group + oggetto, piu' le Entry consecutive sullo stesso oggetto);</li>
     *   <li>{@link #MESSAGES_ONLY}: nessuna deduplica dei movimenti di dominio (solo i messaggi, nel calcolatore);</li>
     *   <li>{@link #MESSAGES_AND_FORM_ENTRIES}: i messaggi piu' le Entry CONSECUTIVE sullo stesso oggetto (nessun altro movimento in mezzo):
     *       sono i campi della stessa form compilati in frasi diverse.</li>
     * </ul>
     */
    public enum Mode { FULL, MESSAGES_ONLY, MESSAGES_AND_FORM_ENTRIES }

    /** Modalita' in uso (scelta della v8.0, motivata nel DIARIO_TESI, sezione G-6). Modificabile solo dai test/harness di confronto. */
    public static volatile Mode mode = Mode.MESSAGES_AND_FORM_ENTRIES;

    private static final Set<String> STOP_WORDS = new HashSet<>(java.util.Arrays.asList(
            "the", "a", "an", "of", "for", "to", "and", "or", "in", "on", "by", "with", "his", "her", "their", "its", "given", "selected", "new"));
    /** Parole che descrivono "un insieme di attributi" senza dire di quale oggetto: non distinguono due movimenti. */
    private static final Set<String> GENERIC_TAIL = new HashSet<>(java.util.Arrays.asList(
            "detail", "data", "information", "info", "record", "file", "table", "list", "field", "attribute", "value", "set", "group"));

    private final Set<String> seen = new HashSet<>();
    /** Oggetti (canonici) per cui c'e' gia' stata un'Entry dopo l'ultimo movimento di altro tipo. */
    private final Set<String> entryObjectsSinceOtherMovement = new HashSet<>();

    /**
     * true se il movimento e' un duplicato di uno gia' contato in questo processo e NON va contato. Va chiamato per ogni sotto-processo
     * con un tipo di movimento valido, nell'ordine dello scenario.
     *
     * @param dm tipo normalizzato: "E", "X", "R" o "W"
     */
    public boolean isDuplicate(String dm, SubProcess sp) {
        String ooi = canonical(sp.objectOfInterest);
        String dg = canonical(sp.dataGroup);
        boolean entry = "E".equals(dm);
        if (!entry) entryObjectsSinceOtherMovement.clear();          // il sistema ha agito: una nuova Entry e' un altro scambio

        if (mode == Mode.MESSAGES_ONLY) return false;
        if (mode == Mode.FULL) {
            String key = key(dm, dg, ooi);
            if (key != null && !seen.add(key)) return true;
        }
        if (entry && !ooi.isEmpty()) {
            if (!entryObjectsSinceOtherMovement.add(ooi)) return true;      // regola C: stessa form, stesso oggetto
        }
        return false;
    }

    /** Chiave di confronto, oppure null se non ci sono ne' data group ne' oggetto. */
    static String key(String dm, String dg, String ooi) {
        if (dg.isEmpty() && ooi.isEmpty()) return null;
        return dm + "|" + (dg.isEmpty() ? ooi : dg) + "|" + (ooi.isEmpty() ? dg : ooi);
    }

    /** Nome canonico (vedi la descrizione della classe); stringa vuota se non resta nessuna parola significativa. */
    public static String canonical(String s) {
        if (s == null) return "";
        String t = s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (t.isEmpty()) return "";
        java.util.List<String> words = new java.util.ArrayList<>();
        for (String w : t.split(" ")) {
            if (w.isEmpty() || STOP_WORDS.contains(w)) continue;
            words.add(singular(w));
        }
        // via le parole generiche IN CODA ("customer details" -> "customer"), ma mai tutte ("details" da solo resta nome vuoto)
        while (!words.isEmpty() && GENERIC_TAIL.contains(words.get(words.size() - 1))) words.remove(words.size() - 1);
        return String.join(" ", words);
    }

    private static String singular(String w) {
        if (w.length() > 4 && w.endsWith("ies")) return w.substring(0, w.length() - 3) + "y";
        if (w.length() > 4 && (w.endsWith("sses") || w.endsWith("xes") || w.endsWith("ches") || w.endsWith("shes"))) return w.substring(0, w.length() - 2);
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is")) return w.substring(0, w.length() - 1);
        return w;
    }
}
