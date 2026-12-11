package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.ActorCatalog;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * v7.2 - Ripulisce e risolve il FUNCTIONAL USER (FU) dei data movement.
 *
 * <h3>I difetti che corregge (dal CSV prodotto dalla v7.1)</h3>
 * <ul>
 *   <li>valori sporchi: {@code "5.1 User"} (il numero del passo finiva dentro il nome dell'attore);</li>
 *   <li>celle vuote: un Entry senza FU (l'LLM aveva risposto {@code null} e non c'era un attore sulla riga);</li>
 *   <li>valori generici: {@code "user"}, {@code "The actor"}, {@code "The user"}: non sono attori del documento.</li>
 * </ul>
 *
 * <h3>La regola</h3>
 * Un functional user e' un attore REALE dello use case (o un utente non umano esplicito come "BG Process", "OS Process", "System timer").
 * Il candidato dell'LLM viene (1) ripulito da numerazione, virgolette e articoli; (2) scartato se e' un termine generico; (3) confrontato con gli
 * attori noti dello use case (primo = attore primario) e riportato alla loro grafia; se non e' generico e non coincide con nessun attore
 * noto si conserva (puo' essere un sistema esterno). Se dopo questi passi non resta nulla, un Entry riceve l'attore della riga del documento
 * ({@code rowActorCell}, gia' presa dal micro-loop) oppure l'attore primario dello use case. Un data movement che non e' un Entry non
 * ha un FU se il candidato era generico o "System" (il sistema non e' un functional user di se' stesso). Le modifiche manuali
 * dell'utente non vengono mai sostituite: si ripulisce al piu' la forma.
 */
public final class FunctionalUserResolver {

    /** Termini che non designano un attore ("user", "the actor"...). Confronto sul testo ripulito, minuscolo. */
    private static final Set<String> GENERIC = new HashSet<>(Arrays.asList(
            "user", "users", "actor", "actors", "primary actor", "secondary actor", "supporting actor", "functional user", "fu",
            "person", "someone", "somebody", "n/a", "na", "none", "null", "unknown", "-", "?", "end user", "the user", "the actor"));
    /** Il sistema non e' un functional user del proprio software. */
    private static final Set<String> SYSTEM = new HashSet<>(Arrays.asList("system", "the system", "software", "application", "the application"));

    private final List<String> knownActors = new ArrayList<>();

    /** @param knownActors attori noti dello use case, il primo e' l'attore primario (puo' essere vuota) */
    public FunctionalUserResolver(List<String> knownActors) {
        if (knownActors != null) {
            for (String a : knownActors) {
                String c = clean(a);
                if (c != null && !isGeneric(c) && !isSystem(c)) this.knownActors.add(ActorCatalog.displayName(c));
            }
        }
    }

    /** Attori noti di uno use case dal modello: attore primario e co-attori. */
    public static List<String> actorNamesOf(CosmicJsonModel model, UseCase uc) {
        List<String> out = new ArrayList<>();
        if (model == null || uc == null) return out;
        if (uc.primaryActorId != null) {
            Actor a = model.findActor(uc.primaryActorId);
            if (a != null && a.name != null) out.add(a.name);
        }
        for (String id : uc.coActorIds) {
            Actor a = model.findActor(id);
            if (a != null && a.name != null) out.add(a.name);
        }
        return out;
    }

    // ======================================================================
    // Pulizia
    // ======================================================================

    private static final java.util.regex.Pattern NUMBER_PREFIX =
            java.util.regex.Pattern.compile("^\\d+(?:\\.\\w+)*[.)]?\\s+(?=\\p{L})");
    private static final java.util.regex.Pattern ARTICLE = java.util.regex.Pattern.compile("(?i)^(?:the|a|an)\\s+");

    /** Ripulisce numerazione ("5.1 User"), virgolette, punteggiatura e articoli iniziali; null se non resta nulla. */
    public static String clean(String raw) {
        if (raw == null) return null;
        String t = raw.replace('\u00A0', ' ').trim();
        t = t.replaceAll("^[\\s\"'`“”‘’*\\-•]+", "").replaceAll("[\\s\"'`“”‘’*.,;:]+$", "");
        t = NUMBER_PREFIX.matcher(t).replaceFirst("");
        t = ARTICLE.matcher(t).replaceFirst("");
        t = t.replaceAll("\\s+", " ").trim();
        return t.isEmpty() ? null : t;
    }

    /** Come {@link #clean} ma restituisce null anche per i termini generici ("user", "the actor") e per "System": solo un nome utilizzabile come attore. */
    public static String cleanActor(String raw) {
        String c = clean(raw);
        return c == null || isGeneric(c) || isSystem(c) ? null : c;
    }

    static boolean isGeneric(String cleaned) {
        return cleaned == null || GENERIC.contains(cleaned.toLowerCase(Locale.ROOT));
    }

    static boolean isSystem(String cleaned) {
        return cleaned != null && SYSTEM.contains(cleaned.toLowerCase(Locale.ROOT));
    }

    /** Primo elemento utile di una cella "Hotel manager, Operator" / "Hotel manager or Operator". */
    static String firstOfCell(String cell) {
        if (cell == null) return null;
        for (String part : cell.split("[,/;]|\\bor\\b|\\band\\b")) {
            String c = clean(part);
            if (c != null && !isGeneric(c) && !isSystem(c)) return c;
        }
        return null;
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    /** Riporta {@code name} alla grafia di un attore noto (uguale, oppure uno contiene l'altro: "Manager" -> "Hotel manager"); altrimenti null. */
    private String matchKnown(String name) {
        String k = key(name);
        if (k.isEmpty()) return null;
        for (String known : knownActors) if (key(known).equals(k)) return known;
        for (String known : knownActors) {
            String kk = key(known);
            if (Math.min(kk.length(), k.length()) >= 4 && (kk.contains(k) || k.contains(kk))) return known;
        }
        return null;
    }

    private String primary() {
        return knownActors.isEmpty() ? null : knownActors.get(0);
    }

    // ======================================================================
    // Risoluzione
    // ======================================================================

    /**
     * FU finale di un data movement.
     *
     * @param candidate    il FU restituito dall'LLM (puo' essere sporco, generico o null)
     * @param rowActorCell la colonna attore della riga del documento, o null
     * @param isEntry      true per un Entry o un Exit (v7.3): movimenti che attraversano il confine verso/da un functional user; in quel caso
     *                     il risultato non e' mai null se lo use case ha almeno un attore noto
     *
     * <p>v7.3 - (1) anche un EXIT con FU generico ("the user", null) riceve l'attore primario: in COSMIC un Exit attraversa il confine verso un
     * functional user, che e' un attore del modello; (2) un nome non riconducibile a un attore noto e' restituito nella grafia canonica del
     * catalogo (Title Case, {@link ActorCatalog#displayName}): "hotel manager" e "Hotel manager" diventano entrambi "Hotel Manager".</p>
     */
    public String resolve(String candidate, String rowActorCell, boolean isEntry) {
        String c = clean(candidate);
        if (c != null && !isGeneric(c) && !isSystem(c)) {
            String known = matchKnown(c);
            return known != null ? known : ActorCatalog.displayName(c);
        }
        if (!isEntry) return null;
        String fromRow = firstOfCell(rowActorCell);
        if (fromRow != null) {
            String known = matchKnown(fromRow);
            return known != null ? known : ActorCatalog.displayName(fromRow);
        }
        // "The user" o cella vuota: l'attore primario e' l'unico che il documento autorizza
        return primary();
    }

    /** v7.3 - Movimenti che attraversano il confine con un functional user (Entry ed Exit): hanno sempre un FU. */
    public static boolean crossesBoundary(String type) {
        return "E".equalsIgnoreCase(type) || "X".equalsIgnoreCase(type);
    }

    /**
     * Ripulisce il FU di tutti i sotto-processi di {@code fp} sul posto. Le righe modificate a mano si ripuliscono soltanto nella forma.
     *
     * @return numero di FU cambiati (per il log)
     */
    public int normalize(FunctionalProcess fp) {
        int changed = 0;
        for (SubProcess sp : fp.subProcesses) {
            if (sp.dataMovementType == null) {
                if (sp.functionalUser != null) { sp.functionalUser = null; changed++; }      // nessun movimento: nessun FU
                continue;
            }
            String before = sp.functionalUser;
            String after;
            if (sp.manuallyEdited) {
                String c = clean(before);
                after = c == null || isGeneric(c) ? before : c;
            } else {
                after = resolve(before, null, crossesBoundary(sp.dataMovementType));
            }
            if (after == null ? before != null : !after.equals(before)) {
                sp.functionalUser = after;
                changed++;
            }
        }
        return changed;
    }

    /** Normalizza tutti i processi di uno use case con i suoi attori noti. */
    public static int normalizeUseCase(CosmicJsonModel model, UseCase uc) {
        FunctionalUserResolver r = new FunctionalUserResolver(actorNamesOf(model, uc));
        int n = 0;
        for (FunctionalProcess fp : uc.functionalProcesses) n += r.normalize(fp);
        return n;
    }

    /**
     * FU del processo funzionale (colonna "Functional User" del CSV): quello dell'Entry che lo avvia; in mancanza il primo FU valido;
     * in mancanza l'attore primario dello use case. Stringa vuota solo se non c'e' alcun attore noto.
     */
    public String processUser(FunctionalProcess fp) {
        String fallback = null;
        for (SubProcess sp : fp.subProcesses) {
            if (sp.dataMovementType == null) continue;
            String c = clean(sp.functionalUser);
            if (c == null || isGeneric(c) || isSystem(c)) continue;
            String known = matchKnown(c);
            String v = known != null ? known : c;
            if ("E".equals(sp.dataMovementType)) return v;
            if (fallback == null) fallback = v;
        }
        if (fallback != null) return fallback;
        String p = primary();
        return p == null ? "" : p;
    }
}
