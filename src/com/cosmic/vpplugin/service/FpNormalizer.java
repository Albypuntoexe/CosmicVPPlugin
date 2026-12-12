package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.util.Collections;
import java.util.Set;

/**
 * v7.0 - Controllo COSMIC sui processi funzionali. v8.0 (G-1): la fusione dei processi della segmentazione e' stata rimossa insieme alla
 * segmentazione (uno use case e' UN processo funzionale); restano i predicati di completezza e di messaggio.
 *
 * <p>(Descrizione storica v7.0) Controllo sui processi ottenuti dalla segmentazione, PRIMA di salvarli nel modello.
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

    /** Un Exit di messaggio: data group / oggetto "Messages"/"Message" (o error/warning/confirmation). */
    static boolean isMessage(SubProcess sp) {
        String dg = sp.dataGroup == null ? "" : sp.dataGroup.toLowerCase(java.util.Locale.ROOT);
        String ooi = sp.objectOfInterest == null ? "" : sp.objectOfInterest.toLowerCase(java.util.Locale.ROOT);
        return dg.matches(".*\\b(?:messages?|error|warning|confirmation|notification)\\b.*")
                || ooi.matches(".*\\b(?:messages?|error|warning|confirmation|notification)\\b.*");
    }
}
