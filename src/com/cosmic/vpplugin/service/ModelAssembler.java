package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.ActorCatalog;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.generator.UseCaseDescription;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v7.4 - Costruzione DETERMINISTICA dell'elemento {@link UseCase} del modello a partire dal chunk del documento e dall'esito della misura:
 * identita', relazioni (include / extend / generalizzazione), ruolo (astratto, frammento), processi funzionali, attori canonici e gerarchia
 * degli attori. Era un metodo privato di {@code CosmicAiService} (che dipende da Visual Paradigm): estratto qui, senza alcuna API di VP, per
 * poterlo usare identico nel plugin, nei test e nell'harness di regressione (stesso modello = stessi diagrammi pianificati).
 */
public final class ModelAssembler {

    private ModelAssembler() { }

    public static UseCase buildUseCase(CosmicJsonModel model, UseCaseChunk chunk, UseCaseMeasurer.Outcome measured, FunctionalArea area,
                                       List<UseCaseChunk> allChunks, Set<String> knownUseCaseIds, ActorCatalog catalog) {
        UseCase uc = new UseCase();
        uc.id = chunk.id;                       // identita' ORIGINALE dal documento, mai dall'LLM
        uc.name = chunk.name;
        uc.subsystem = chunk.subsystem;
        uc.specification = chunk.reference == null ? "" : "Riferimento nel documento: " + chunk.reference;
        uc.mainScenario.addAll(chunk.mainSentences);
        uc.exceptions.addAll(chunk.otherSentences);
        uc.entryCondition = chunk.meta.entryCondition;

        for (String inc : chunk.includedIds) {
            if (knownUseCaseIds.contains(inc) && !inc.equals(uc.id) && !uc.includesIds.contains(inc)) uc.includesIds.add(inc);
        }
        // v6.0 - <<extend>> dagli Extension points del documento: da QUESTO use case (estensione) verso quello base,
        // con il nome dell'extension point (stessa direzione usata da UseCaseDiagramGenerator.drawExtend).
        for (UseCaseChunk.ExtendRef ref : chunk.extendsRefs) {
            if (ref.targetId == null || ref.targetId.equals(uc.id) || !knownUseCaseIds.contains(ref.targetId)) continue;
            boolean exists = false;
            for (CosmicJsonModel.ExtendRelation e : uc.extendsList) if (ref.targetId.equals(e.targetId)) exists = true;
            if (exists) continue;
            CosmicJsonModel.ExtendRelation rel = new CosmicJsonModel.ExtendRelation();
            rel.targetId = ref.targetId;
            rel.extensionPoint = ref.extensionPoint;
            uc.extendsList.add(rel);
        }

        // v7.0 - ruolo nella misura: astratto / frammento incluso (nessun processo funzionale proprio) o concreto
        uc.abstractUc = measured.role == UseCaseMeasurer.Role.ABSTRACT;
        uc.fragment = measured.role == UseCaseMeasurer.Role.FRAGMENT;
        uc.outOfScope = measured.outOfScope && measured.role == UseCaseMeasurer.Role.CONCRETE;   // v10.0 (C8): solo un FP puo' restare fuori
        for (String child : chunk.meta.generalizesRefs) {
            if (knownUseCaseIds.contains(child) && !child.equals(uc.id) && !uc.generalizesIds.contains(child)) uc.generalizesIds.add(child);
        }
        if (measured.expanded != null) uc.inlinedFragmentIds.addAll(measured.expanded.inlinedFragmentIds);
        uc.notes.addAll(measured.notes);

        if (uc.isMeasurable()) {
            if (measured.functionalProcesses.isEmpty()) {
                FunctionalProcess empty = new FunctionalProcess();
                empty.triggeringEvent = measured.error == null ? "" : "(misura non riuscita: " + measured.error + ")";
                measured.functionalProcesses.add(empty);
            }
            int n = 1;
            for (FunctionalProcess fp : measured.functionalProcesses) {
                fp.fpId = "FP" + n;
                if (fp.fpName == null || fp.fpName.trim().isEmpty()) {             // v8.0: lo scenario di sezione ha il suo nome ("Book a room")
                    fp.fpName = measured.functionalProcesses.size() == 1 ? uc.name : uc.name + " - FP" + n;
                }
                uc.functionalProcesses.add(fp);
                n++;
            }
        }

        // Attori: quelli dichiarati nel documento; in assenza, il Functional User del primo Entry misurato. I figli di uno use case
        // astratto ereditano anche gli attori del padre (UML: l'associazione dell'astratto vale per i suoi figli concreti).
        List<String> actorNames = new ArrayList<>(chunk.primaryActors);
        for (UseCaseChunk parent : parentChunksOf(allChunks, chunk.id)) {
            for (String a : parent.primaryActors) {
                boolean dup = false;
                for (String have : actorNames) if (have.equalsIgnoreCase(a)) dup = true;
                if (!dup) actorNames.add(a);
            }
        }
        if (actorNames.isEmpty() && !uc.functionalProcesses.isEmpty()) {
            String fu = firstEntryUser(uc.functionalProcesses.get(0));       // v7.2: gia' ripulito (mai "5.1 User", mai "user")
            if (fu != null) actorNames.add(fu);
        }
        // v7.1 - nomi canonici (stessa grafia ovunque) e niente associazioni RIDONDANTI: se fra gli attori dello use case c'e' un antenato
        // (es. "Restaurant User") i suoi discendenti ("Waiter") non vengono associati di nuovo, perche' ereditano l'associazione; un attore
        // figlio resta associato solo dove e' l'UNICO della sua linea di discendenza (associazione specifica del figlio).
        List<String> canonicalNames = new ArrayList<>();
        for (String raw : actorNames) {
            String c = catalog != null ? catalog.canonical(raw) : raw;
            if (c != null && !containsIgnoreCase(canonicalNames, c)) canonicalNames.add(c);
        }
        List<String> associated = new ArrayList<>();
        for (String name : canonicalNames) {
            boolean redundant = false;
            for (String other : canonicalNames) {
                if (other != name && isActorAncestor(catalog, area, other, name)) redundant = true;
            }
            if (!redundant) associated.add(name);
        }
        for (String name : associated) {
            Actor actor = findOrCreateActorByName(model, area, name);   // attore PROPRIO dell'area
            if (uc.primaryActorId == null) uc.primaryActorId = actor.id;
            else if (!uc.coActorIds.contains(actor.id)) uc.coActorIds.add(actor.id);
        }
        // gerarchia: per ogni attore dello use case (anche quelli non associati perche' ridondanti) si garantiscono nell'area i genitori
        // e i figli dichiarati, collegati da parentActorIds/childActorIds; il generatore li disegna con le IGeneralization
        // v7.3 - ...ma SOLO fra attori COINVOLTI nell'area (associati a un suo use case o dichiarati dalla sua sezione): niente sovra-propagazione
        for (String name : canonicalNames) {
            ensureActorHierarchy(model, area, catalog, name, new HashSet<>(), chunk.functionalAreaRef, chunk.functionalAreaName);
        }
        // v7.2 - Functional User ripulito e risolto sugli attori REALI dello use case (mai "5.1 User", mai celle vuote su un Entry, mai "user")
        int fuFixed = FunctionalUserResolver.normalizeUseCase(model, uc);
        if (fuFixed > 0) uc.notes.add("Functional User normalizzato su " + fuFixed + " data movement (attori dello use case al posto di valori generici o sporchi).");
        return uc;
    }

    /** v8.2 - Testo del processo funzionale di uno use case misurabile non ancora misurato (scheletro dal documento). */
    public static final String NOT_YET_MEASURED = "(non ancora misurato)";

    /**
     * v8.2 (P-8.1.5) - Lo use case come lo descrive il DOCUMENTO, prima di qualunque misura: identita', relazioni (include, extend,
     * generalizzazione), attori dichiarati e ruolo strutturale ({@link UseCaseMeasurer#structuralRole}). Nessun data movement: uno use case
     * misurabile ha un solo processo funzionale vuoto, "{@value #NOT_YET_MEASURED}", come uno use case la cui misura e' fallita. E' la base
     * da cui si pianificano e disegnano i diagrammi all'inizio dell'analisi; la misura sostituira' l'elemento quando arriva.
     *
     * <p>Unica differenza strutturale possibile rispetto allo use case misurato: se il documento non dichiara alcun attore, l'attore viene
     * dal Functional User del primo Entry misurato ({@link #buildUseCase}); lo scheletro non ne ha. Il generatore lo rileva a fine analisi
     * (piano diverso) e ridisegna quel diagramma.</p>
     */
    public static UseCase buildSkeleton(CosmicJsonModel model, UseCaseChunk chunk, UseCaseMeasurer.Role role, FunctionalArea area,
                                        List<UseCaseChunk> allChunks, Set<String> knownUseCaseIds, ActorCatalog catalog) {
        return buildSkeleton(model, chunk, role, false, area, allChunks, knownUseCaseIds, catalog);
    }

    /** v10.0 (C8) - Come sopra, per uno use case che l'utente ha lasciato fuori dall'ambito di misura ({@code outOfScope}). */
    public static UseCase buildSkeleton(CosmicJsonModel model, UseCaseChunk chunk, UseCaseMeasurer.Role role, boolean outOfScope, FunctionalArea area,
                                        List<UseCaseChunk> allChunks, Set<String> knownUseCaseIds, ActorCatalog catalog) {
        UseCaseMeasurer.Outcome o = new UseCaseMeasurer.Outcome(chunk);
        o.role = role == null ? UseCaseMeasurer.Role.CONCRETE : role;
        o.outOfScope = outOfScope;
        UseCase uc = buildUseCase(model, chunk, o, area, allChunks, knownUseCaseIds, catalog);
        for (FunctionalProcess fp : uc.functionalProcesses) fp.triggeringEvent = NOT_YET_MEASURED;
        return uc;
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String s : list) if (s.equalsIgnoreCase(value)) return true;
        return false;
    }

    /** true se {@code ancestor} e' un antenato di {@code descendant}: dal catalogo del documento, altrimenti dalla gerarchia gia' nel modello. */
    private static boolean isActorAncestor(ActorCatalog catalog, FunctionalArea area, String ancestor, String descendant) {
        if (catalog != null && catalog.isAncestor(ancestor, descendant)) return true;
        Actor d = area.findActorByName(descendant);
        Actor a = area.findActorByName(ancestor);
        return d != null && a != null && area.isAncestor(a, d);
    }

    /**
     * v7.1 - Crea nell'area (se mancano) i genitori e i figli di {@code name} secondo il catalogo del documento e li collega
     * ({@link FunctionalArea#linkSpecialization}). Senza catalogo (modello caricato da file) si propaga la gerarchia che lo stesso attore ha
     * gia' in un'altra area: lo stesso nome = lo stesso attore (e lo stesso IActor su VP).
     *
     * <p>v7.3 - NIENTE SOVRA-PROPAGAZIONE. Prima ogni attore portava nel diagramma dell'area TUTTA la sua famiglia: in "Reservation Management"
     * l'Operator trascinava Hotel Operator e Agency Operator anche se nessuno use case dell'area li coinvolge (il riferimento
     * diagrams_correct mostra solo Operator e Hotel Manager). Ora un parente si aggiunge all'area, e la generalizzazione si disegna, solo se
     * l'attore e' COINVOLTO nell'area: e' gia' attore di un suo use case, oppure la SEZIONE dell'area lo dichiara esplicitamente nella propria
     * specifica (F-PRE-00 "Book a room": "Operator (Hotel operator or Agency operator)"). La restrizione vale per i SOTTOTIPI (verso il
     * basso); i supertipi di un attore coinvolto restano sempre, perche' la generalizzazione spiega da chi l'attore eredita le
     * associazioni. La gerarchia resta un fatto del catalogo; cambia
     * solo DOVE viene mostrata: in ogni package compaiono gli attori che vi partecipano. L'ordine di elaborazione non conta: quando il
     * sottotipo diventa attore di un use case dell'area, il legame con il supertipo gia' presente si crea dal lato del sottotipo.</p>
     */
    private static void ensureActorHierarchy(CosmicJsonModel model, FunctionalArea area, ActorCatalog catalog, String name, Set<String> visited,
                                             String areaRef, String areaName) {
        String key = ActorCatalog.key(name);
        if (!visited.add(key)) return;
        Actor actor = findOrCreateActorByName(model, area, name);
        List<String> parentNames = new ArrayList<>();
        List<String> childNames = new ArrayList<>();
        if (catalog != null) {
            parentNames.addAll(catalog.parentsOf(name));
            childNames.addAll(catalog.childrenOf(name));
        }
        for (FunctionalArea other : model.functionalAreas()) {                // gerarchia gia' presente altrove nel modello
            if (other == area) continue;
            Actor twin = other.findActorByName(name);
            if (twin == null) continue;
            for (Actor p : other.parentsOf(twin)) if (!containsIgnoreCase(parentNames, p.name)) parentNames.add(p.name);
            for (Actor c : other.childrenOf(twin)) if (!containsIgnoreCase(childNames, c.name)) childNames.add(c.name);
        }
        for (String pn : parentNames) {                 // i supertipi di un attore coinvolto si mostrano sempre (come prima)
            Actor parent = findOrCreateActorByName(model, area, pn);
            area.linkSpecialization(actor, parent);
            ensureActorHierarchy(model, area, catalog, pn, visited, areaRef, areaName);
        }
        for (String cn : childNames) {                  // v7.3: i sottotipi solo se coinvolti nell'area
            if (!involvedInArea(area, catalog, cn, areaRef, areaName)) continue;
            Actor child = findOrCreateActorByName(model, area, cn);
            area.linkSpecialization(child, actor);
            ensureActorHierarchy(model, area, catalog, cn, visited, areaRef, areaName);
        }
    }

    /** v7.3 - L'attore partecipa all'area: e' gia' fra i suoi attori (associato a un use case) o la sezione dell'area lo dichiara. */
    static boolean involvedInArea(FunctionalArea area, ActorCatalog catalog, String actorName, String areaRef, String areaName) {
        if (area.findActorByName(actorName) != null) return true;
        return catalog != null && catalog.scopeInvolves(areaRef, areaName, actorName);
    }

    /** v7.0 - Use case che dichiarano "Generalization of" verso {@code childId} (i suoi padri astratti), dal documento. */
    static List<UseCaseChunk> parentChunksOf(List<UseCaseChunk> allChunks, String childId) {
        List<UseCaseChunk> out = new ArrayList<>();
        for (UseCaseChunk c : allChunks) {
            if (!c.id.equals(childId) && c.meta.generalizesRefs.contains(childId)) out.add(c);
        }
        return out;
    }

    public static String firstEntryUser(FunctionalProcess fp) {
        String fallback = null;
        for (SubProcess sp : fp.subProcesses) {
            String u = FunctionalUserResolver.cleanActor(sp.functionalUser);       // v7.2: via numerazione, articoli, "user" generico e "System"
            if (u == null) continue;
            if ("E".equals(sp.dataMovementType)) return u;
            if (fallback == null) fallback = u;
        }
        return fallback;
    }

    /**
     * v5.0 - Gli attori sono per AREA: lo stesso nome in due aree funzionali da' due {@link Actor} distinti (ognuno
     * nel package della propria area su VP), con id univoco nel progetto.
     */
    public static Actor findOrCreateActorByName(CosmicJsonModel model, FunctionalArea area, String name) {
        Actor existing = area.findActorByName(name);
        if (existing != null) return existing;
        Actor actor = new Actor();
        actor.id = model.nextActorId();
        actor.name = name.trim();
        actor.description = "";
        // v5.1 - stesso nome in un'altra area: stesso IActor nel database (qui nasce solo il ruolo dell'area).
        actor.vpElementId = model.sharedActorVpId(name);
        area.addActor(actor);
        return actor;
    }
}
