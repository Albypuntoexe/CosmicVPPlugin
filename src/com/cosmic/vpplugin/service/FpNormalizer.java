package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * v7.0 - Controllo COSMIC sui processi funzionali ottenuti dalla segmentazione, PRIMA di salvarli nel modello.
 *
 * <p>Una transazione e' un processo funzionale valido solo se e' avviata da un Entry e produce almeno un Write o un Exit (COSMIC:
 * un FP ha almeno 2 CFP e non puo' essere solo di ingresso o solo di lettura). La segmentazione propone i confini fra i processi, ma
 * e' una proposta: se un segmento, una volta misurato, e' incompleto, il confine era sbagliato e il segmento va fuso col vicino. Cosi'
 * non esistono FP "a meta'" generati dall'eccesso di zelo dell'LLM nel dividere (la violazione <i>Entry-only</i> resta riservata agli use
 * case che sono davvero incompleti nel documento).</p>
 *
 * <ul>
 *   <li>un processo incompleto NON ultimo viene fuso nel successivo (il processo fuso mantiene l'evento scatenante del primo);</li>
 *   <li>un ultimo processo incompleto viene fuso nel precedente, se esiste;</li>
 *   <li>un processo con frasi non misurate (errore LLM) non si giudica: resta com'e';</li>
 *   <li>i passi vengono rinumerati da 1 dentro ogni processo.</li>
 * </ul>
 * Classe pura Java, testabile fuori da Visual Paradigm.
 */
public final class FpNormalizer {

    private FpNormalizer() { }

    /** Entry + (Write o Exit): la struttura minima di un processo funzionale. Un processo con frasi non misurate conta come completo. */
    public static boolean isComplete(FunctionalProcess fp) {
        return isComplete(fp, Collections.<String>emptySet());
    }

    /**
     * v7.2 - Come {@link #isComplete(FunctionalProcess)}, ma l'Entry deve essere PROPRIO del processo: un Entry che arriva dai passi di un
     * frammento incluso non autonomo (Caso A, {@code inlinedFrom} valorizzato) non e' l'evento scatenante di questo processo. Senza questa
     * regola un processo fatto solo da "click Add guest" + passi del frammento "Select customer" risultava completo grazie all'Entry del
     * frammento e restava un falso FP separato. I passi ereditati da un genitore astratto ({@code inheritedFromIds}) invece sono a tutti gli
     * effetti passi del figlio concreto e contano come propri.
     */
    public static boolean isComplete(FunctionalProcess fp, Set<String> inheritedFromIds) {
        boolean entry = false;
        boolean writeOrExit = false;
        for (SubProcess sp : fp.subProcesses) {
            if (sp.unmeasured) return true;               // dato mancante: non si giudica
            if ("E".equals(sp.dataMovementType)) {
                if (sp.inlinedFrom == null || inheritedFromIds.contains(sp.inlinedFrom)) entry = true;
            } else if ("X".equals(sp.dataMovementType) || "W".equals(sp.dataMovementType)) {
                writeOrExit = true;
            }
        }
        return entry && writeOrExit;
    }

    /**
     * v7.3 - true se il processo e' SPURIO: ha un Entry proprio ma nessun accesso ai dati (nessuna Read, nessuna Write) e i suoi Exit sono
     * soltanto messaggi (errore/avviso/conferma). Formalmente E + X soddisfa il minimo COSMIC, ma un "processo" che riceve dati e risponde solo
     * con un messaggio, senza leggere ne' scrivere nulla, e' la parte iniziale (inserimento + validazione) della transazione successiva dello
     * stesso use case, separata da un confine sbagliato: nel run v7.1 erano i frammenti "Entry + Exit(Messages)" prima del submit principale.
     * Un processo con frasi non misurate non si giudica.
     */
    public static boolean isMessageOnly(FunctionalProcess fp) {
        boolean entry = false;
        boolean exit = false;
        for (SubProcess sp : fp.subProcesses) {
            if (sp.unmeasured) return false;
            String t = sp.dataMovementType;
            if (t == null) continue;
            if ("R".equals(t) || "W".equals(t)) return false;
            if ("E".equals(t)) entry = true;
            if ("X".equals(t)) {
                if (!isMessage(sp)) return false;
                exit = true;
            }
        }
        return entry && exit;
    }

    /** Un Exit di messaggio: data group / oggetto "Messages"/"Message" (o error/warning/confirmation). */
    static boolean isMessage(SubProcess sp) {
        String dg = sp.dataGroup == null ? "" : sp.dataGroup.toLowerCase(java.util.Locale.ROOT);
        String ooi = sp.objectOfInterest == null ? "" : sp.objectOfInterest.toLowerCase(java.util.Locale.ROOT);
        return dg.matches(".*\\b(?:messages?|error|warning|confirmation|notification)\\b.*")
                || ooi.matches(".*\\b(?:messages?|error|warning|confirmation|notification)\\b.*");
    }

    /**
     * Fonde i processi incompleti con il vicino (vedi la descrizione della classe).
     *
     * @param fps   i processi nell'ordine dello scenario (la lista in ingresso non viene modificata)
     * @param notes riceve una riga per ogni fusione eseguita
     * @return i processi finali, rinumerati; mai vuota se {@code fps} non e' vuota
     */
    public static List<FunctionalProcess> mergeIncomplete(List<FunctionalProcess> fps, List<String> notes) {
        return mergeIncomplete(fps, notes, Collections.<String>emptySet());
    }

    /** v7.2 - Come {@link #mergeIncomplete(List, List)} con l'elenco dei genitori astratti i cui passi contano come propri. */
    public static List<FunctionalProcess> mergeIncomplete(List<FunctionalProcess> fps, List<String> notes, Set<String> inheritedFromIds) {
        List<FunctionalProcess> merged = new ArrayList<>();
        FunctionalProcess carry = null;
        for (int i = 0; i < fps.size(); i++) {
            FunctionalProcess fp = fps.get(i);
            boolean last = i == fps.size() - 1;
            if (carry != null) {
                fp = concat(carry, fp);
                carry = null;
            }
            if (!isComplete(fp, inheritedFromIds) && !last) {
                notes.add("Il processo avviato da \"" + abbreviate(fp.triggeringEvent) + "\" e' incompleto (serve un Entry e almeno un "
                        + "Write o un Exit): lo fondo col processo successivo.");
                carry = fp;
                continue;
            }
            if (!last && isMessageOnly(fp)) {
                // v7.3 - Entry + Exit(Messages) senza Read/Write subito prima di un altro processo dello stesso use case: e' l'inserimento
                // dei dati della transazione successiva (il submit principale), non un processo autonomo
                notes.add("Il processo avviato da \"" + abbreviate(fp.triggeringEvent) + "\" ha solo Entry e messaggi (nessuna Read/Write): "
                        + "e' la parte iniziale della transazione successiva, lo fondo col processo successivo.");
                carry = fp;
                continue;
            }
            if (!isComplete(fp, inheritedFromIds) && last && !merged.isEmpty()) {
                FunctionalProcess previous = merged.remove(merged.size() - 1);
                notes.add("L'ultimo processo, avviato da \"" + abbreviate(fp.triggeringEvent) + "\", e' incompleto: lo fondo col precedente.");
                fp = concat(previous, fp);
            }
            merged.add(fp);
        }
        for (FunctionalProcess fp : merged) renumber(fp);
        return merged;
    }

    /** Processo = primo + secondo (evento scatenante del primo, passi in sequenza). */
    static FunctionalProcess concat(FunctionalProcess first, FunctionalProcess second) {
        FunctionalProcess out = new FunctionalProcess();
        out.fpId = first.fpId;
        out.fpName = first.fpName;
        out.triggeringEvent = first.triggeringEvent;
        out.subProcesses.addAll(first.subProcesses);
        out.subProcesses.addAll(second.subProcesses);
        return out;
    }

    static void renumber(FunctionalProcess fp) {
        int n = 1;
        for (SubProcess sp : fp.subProcesses) sp.step = n++;
    }

    private static String abbreviate(String s) {
        if (s == null) return "?";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= 70 ? t : t.substring(0, 70) + "...";
    }
}
