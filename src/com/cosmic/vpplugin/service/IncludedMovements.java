package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * v8.0 (G-2) - RIUSO SENZA RICALCOLO dei movimenti di uno use case incluso.
 *
 * <h3>Regola</h3>
 * Uno use case incluso si misura UNA volta (una sola misura LLM, risultato in cache nel {@link UseCaseMeasurer}); i suoi movimenti si
 * INSERISCONO nel processo funzionale di ogni chiamante, al punto della riga "Include UC-X", e li' contano. "Non misurarlo due volte"
 * significa non ricalcolarlo, non escluderlo dal conteggio del chiamante.
 *
 * <h3>Fondamento</h3>
 * <ul>
 *   <li>[CosMet] par. 4.3: "each use case (including any included or extended use cases) was analyzed as a single unit";</li>
 *   <li>COSMIC: i data movement si identificano PER processo funzionale; se due processi usano la stessa funzionalita', ciascuno conta i propri
 *       movimenti (il riuso non riduce la dimensione funzionale);</li>
 *   <li>ground truth: FP23 Book a room (27 CFP) e FP29 Edit reservation (23) contano entrambi la ricerca di disponibilita'; FP55 Check-in (16)
 *       riporta per esteso Add room guest; FP21 Insert new room service (6) riporta la ricerca dei servizi;</li>
 *   <li>appunto del professore: "prendi il testo dell'UC e sostituiscilo dove c'era l'include".</li>
 * </ul>
 *
 * <h3>Entry di avvio dell'incluso gia' acquisita dal chiamante</h3>
 * Se il primo movimento del corpo incluso e' un Entry e, nel chiamante, l'ultimo movimento prima della riga di include e' anch'esso un Entry
 * (nessun movimento del sistema in mezzo), i due sono lo STESSO scambio di dati: l'utente compila la form nel chiamante ("fills in the filters")
 * e l'incluso la invia ("clicks Search Availability"). Nel flusso del chiamante l'incluso non ha un proprio evento scatenante (un processo
 * funzionale ha un solo triggering event), quindi la sua Entry di avvio non si aggiunge. Verificato sul ground truth: FP23 e FP29 hanno un
 * solo Entry per filtri + ricerca; FP21 (l'incluso e' il primo passo, nessun Entry prima) conta l'Entry della ricerca.
 *
 * Classe pura Java (nessuna dipendenza da VP, Swing o HTTP).
 */
public final class IncludedMovements {

    private IncludedMovements() { }

    /** Esito dell'inserimento (per le note di tracciabilita'). */
    public static final class Report {
        /** Id degli use case i cui movimenti sono stati inseriti (in ordine, senza duplicati). */
        public final List<String> insertedIds = new ArrayList<>();
        /** Righe di include il cui use case non ha una misura (non trovato, ciclo, astratto). */
        public final List<String> missing = new ArrayList<>();
        public int insertedMovements;
        public int absorbedEntries;
    }

    /**
     * Inserisce dopo ogni riga "Include UC-X" del processo una COPIA dei sotto-processi del corpo di X ({@code bodyOf}), con
     * {@link SubProcess#inlinedFrom} = X (o l'origine gia' registrata nel corpo, per gli inclusi annidati). Il processo e' modificato sul
     * posto; i passi sono rinumerati.
     *
     * @param bodyOf id scritto nella riga di include -> corpo misurato (null se non disponibile)
     * @param idOf   id scritto nella riga di include -> id canonico dello use case (per {@code inlinedFrom}); null = quello della riga
     */
    public static Report insert(FunctionalProcess caller, Function<String, FunctionalProcess> bodyOf, Function<String, String> idOf,
                                List<String> notes) {
        return insert(caller, bodyOf, idOf, id -> java.util.Collections.<String>emptyList(), notes);
    }

    /**
     * @param foreignUsers id canonico dell'incluso -&gt; i suoi attori primari che il chiamante non ha. Il processo e' uno solo e lo avvia il
     *                     functional user del chiamante: nei passi inclusi quegli attori lasciano il posto a lui (P-10.1.104; [GT], FP23 Book a
     *                     room: tutti i movimenti sono di Operator, anche quelli di Insert a new customer, che da solo e' di Hotel manager)
     */
    public static Report insert(FunctionalProcess caller, Function<String, FunctionalProcess> bodyOf, Function<String, String> idOf,
                                Function<String, List<String>> foreignUsers, List<String> notes) {
        Report rep = new Report();
        List<SubProcess> out = new ArrayList<>();
        for (SubProcess sp : caller.subProcesses) {
            out.add(sp);
            String target = UseCaseChunk.includeTargetOf(sp.description);
            if (target == null) continue;
            FunctionalProcess body = bodyOf.apply(target);
            String id = idOf == null ? null : idOf.apply(target);
            if (id == null) id = target;
            if (body == null) {
                rep.missing.add(id);
                continue;
            }
            boolean callerEntryJustBefore = "E".equals(lastMovement(out));
            boolean firstMovementSeen = false;
            for (SubProcess b : body.subProcesses) {
                SubProcess c = copy(b);
                c.inlinedFrom = b.inlinedFrom != null ? b.inlinedFrom : id;
                String user = FunctionalUserResolver.cleanActor(c.functionalUser);
                // null = il functional user del processo, come per ogni movimento che non ne nomina uno (FunctionalUserResolver)
                for (String f : foreignUsers.apply(id)) if (user != null && user.equalsIgnoreCase(FunctionalUserResolver.cleanActor(f))) c.functionalUser = null;
                String dm = norm(b.dataMovementType);
                if (dm != null && !firstMovementSeen) {
                    firstMovementSeen = true;
                    if (callerEntryJustBefore && "E".equals(dm)) {
                        c.dataMovementType = null;
                        c.dataGroup = null;
                        c.objectOfInterest = null;
                        c.functionalUser = null;
                        rep.absorbedEntries++;
                        if (notes != null) {
                            notes.add(Msg.get("note.sameEntry", id, abbreviate(b.description, 60)));
                        }
                    }
                }
                if (c.dataMovementType != null) rep.insertedMovements++;
                out.add(c);
            }
            if (!rep.insertedIds.contains(id)) rep.insertedIds.add(id);
        }
        caller.subProcesses.clear();
        caller.subProcesses.addAll(out);
        int n = 1;
        for (SubProcess sp : caller.subProcesses) sp.step = n++;
        if (notes != null && !rep.insertedIds.isEmpty()) {
            notes.add(Msg.get("note.included", String.join(", ", rep.insertedIds), rep.insertedMovements));
        }
        for (String m : rep.missing) {
            if (notes != null) notes.add(Msg.get("note.includeNoMeasure", m));
        }
        return rep;
    }

    /** Ultimo tipo di movimento (E/X/R/W) gia' presente in {@code subs}, ignorando le righe senza movimento; null se nessuno. */
    static String lastMovement(List<SubProcess> subs) {
        for (int i = subs.size() - 1; i >= 0; i--) {
            String dm = norm(subs.get(i).dataMovementType);
            if (dm != null) return dm;
        }
        return null;
    }

    /** Copia profonda di un sotto-processo. */
    public static SubProcess copy(SubProcess b) {
        SubProcess c = new SubProcess();
        c.step = b.step;
        c.description = b.description;
        c.functionalUser = b.functionalUser;
        c.dataMovementType = b.dataMovementType;
        c.dataGroup = b.dataGroup;
        c.objectOfInterest = b.objectOfInterest;
        c.unmeasured = b.unmeasured;
        c.manuallyEdited = b.manuallyEdited;
        c.inlinedFrom = b.inlinedFrom;
        return c;
    }

    /** Copia profonda di un processo funzionale. */
    public static FunctionalProcess copy(FunctionalProcess fp) {
        FunctionalProcess c = new FunctionalProcess();
        c.fpId = fp.fpId;
        c.fpName = fp.fpName;
        c.triggeringEvent = fp.triggeringEvent;
        for (SubProcess sp : fp.subProcesses) c.subProcesses.add(copy(sp));
        return c;
    }

    static String norm(String dm) {
        if (dm == null || dm.trim().isEmpty()) return null;
        String u = dm.trim().toUpperCase(Locale.ROOT);
        switch (u) {
            case "E": case "ENTRY": return "E";
            case "X": case "EXIT": return "X";
            case "R": case "READ": return "R";
            case "W": case "WRITE": return "W";
            default: return u;
        }
    }

    private static String abbreviate(String s, int max) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }
}
