package com.cosmic.vpplugin.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Modello di dominio del plugin: la radice e' il PROGETTO (questa classe), che contiene le
 * {@link FunctionalArea}; ogni area contiene i propri {@link UseCase} e i propri {@link Actor}.
 *
 * <pre>
 *   CosmicJsonModel (Project)
 *    └─ FunctionalArea  "F-PRE-04: Commissioned rooms management"   (sottosistema "PRE - Booking")
 *        ├─ Actor        "Hotel manager"                            (attori propri dell'area)
 *        └─ UseCase      "UC-PRE-04.5 Add commissioned room"
 *            └─ FunctionalProcess -> SubProcess (data movement E/X/R/W)
 * </pre>
 *
 * <h3>v5.0 - Gerarchia rigida (rifattorizzazione richiesta dalla revisione del professore)</h3>
 * Prima il modello era piatto: {@code List<Actor> actors} e {@code List<UseCase> useCases} direttamente sulla
 * radice, e il raggruppamento era solo una stringa opzionale ({@code UseCase.subsystem}). Ora l'appartenenza e'
 * STRUTTURALE: uno use case esiste soltanto dentro la {@code FunctionalArea} che lo contiene, e la stessa cosa vale
 * per gli attori (un attore che opera in due aree e' due {@link Actor} distinti, uno per area, ciascuno con id
 * univoco nel progetto). Le liste interne sono private: si modificano solo tramite i metodi di
 * {@link FunctionalArea} / {@link CosmicJsonModel}, che mantengono coerente il riferimento {@code areaId}.
 *
 * <h3>Navigazione</h3>
 * Gli id degli use case e degli attori sono univoci in TUTTO il progetto (non solo nell'area): le relazioni
 * ({@code includesIds}, {@code extendsList}, {@code primaryActorId}) restano semplici id e possono attraversare le
 * aree (es. {@code UC-SOG-01.2} include {@code UC-GES-03.4.1}). {@link #findUseCase}, {@link #allUseCases()} e
 * {@link #allActors()} sono VISTE derivate dalla gerarchia, non liste memorizzate.
 *
 * <h3>Punti di design ereditati dalle versioni precedenti</h3>
 * <ul>
 *   <li>Uno {@link UseCase} NON coincide 1:1 con un Processo Funzionale COSMIC (paper CosMet): contiene una lista
 *       di {@link FunctionalProcess}.</li>
 *   <li>{@link UseCase#id} e' la chiave LOGICA (dal documento); {@link UseCase#vpElementId} e' l'id dell'elemento
 *       {@code IUseCase} su Visual Paradigm (uno solo nel DB, anche se lo use case e' mostrato su piu' diagrammi).</li>
 *   <li>{@link UseCase#diagramId} e' il diagramma "master" dello use case (quello della sua area): le viste ausiliarie
 *       create per gli {@code <<include>>} cross-area NON lo modificano, cosi' i CFP "nello scope del diagramma" non
 *       vengono contati due volte.</li>
 * </ul>
 */
public final class CosmicJsonModel {

    /** Id/nome dell'area che accoglie gli use case senza area funzionale (documenti piatti, use case creati a mano). */
    public static final String DEFAULT_AREA_ID = "GENERAL";
    public static final String DEFAULT_AREA_NAME = "General (no functional area)";

    public String projectName;

    /**
     * v7.0 - Nome dell'INTERO software (es. "Albergate"): e' il nome dell'UNICO {@code ISystem} del progetto VP. Se il documento
     * non lo dichiara coincide con {@link #projectName}. Le aree funzionali NON sono mai sistemi: sono solo {@code IPackage}.
     */
    public String systemName;

    /**
     * v7.0 - IModelElement.getId() dell'UNICO {@code ISystem} (System Boundary) del progetto, creato al root del modello e
     * riusato dal rettangolo blu di OGNI diagramma di package (null finche' non generato). Sostituisce i vecchi
     * {@code FunctionalArea.vpSystemId} (un sistema per area, errore concettuale: il software e' uno solo).
     */
    public String vpSystemId;

    /** I diagrammi di tutta la misura in Visual Paradigm, contesto COSMIC e classi del dominio; null se non sono disegnati. */
    public String contextDiagramId, classDiagramId;
    /** Id della classe in Visual Paradigm -&gt; l'oggetto di interesse che rappresenta. */
    public final Map<String, String> objectClasses = new LinkedHashMap<>();

    private final List<FunctionalArea> areas = new ArrayList<>();

    // ======================================================================
    // Aree
    // ======================================================================

    /** Le aree funzionali del progetto, nell'ordine di apparizione nel documento (vista non modificabile). */
    public List<FunctionalArea> functionalAreas() {
        return Collections.unmodifiableList(areas);
    }

    public FunctionalArea findArea(String areaId) {
        if (areaId == null) return null;
        for (FunctionalArea a : areas) if (areaId.equals(a.id)) return a;
        return null;
    }

    /** L'area il cui diagramma su VP ha questo id (null se nessuna). */
    public FunctionalArea findAreaByDiagramId(String diagramId) {
        if (diagramId == null) return null;
        for (FunctionalArea a : areas) if (diagramId.equals(a.diagramId)) return a;
        return null;
    }

    /** L'area il cui package su VP ha questo id (null se nessuna). */
    public FunctionalArea findAreaByPackageId(String vpPackageId) {
        if (vpPackageId == null) return null;
        for (FunctionalArea a : areas) if (vpPackageId.equals(a.vpPackageId)) return a;
        return null;
    }

    /**
     * v5.1 - L'area il cui CONTENITORE su VP ha questo id: il package dell'area oppure il suo System Boundary
     * ({@code ISystem}), che dalla v5.1 e' il genitore diretto degli {@code IUseCase} dell'area.
     */
    public FunctionalArea findAreaByContainerId(String vpContainerId) {
        if (vpContainerId == null) return null;
        for (FunctionalArea a : areas) {
            if (vpContainerId.equals(a.vpSystemId) || vpContainerId.equals(a.vpPackageId)) return a;
        }
        return null;
    }

    /** v7.0 - Nome dell'unico System Boundary: nome del software, altrimenti nome del progetto, altrimenti "System". */
    public String systemLabel() {
        if (!blank(systemName)) return systemName.trim();
        if (!blank(projectName)) return projectName.trim();
        return "System";
    }

    /**
     * v7.1 - Nome pulito del SISTEMA a partire dal nome del progetto/file: toglie l'estensione e i suffissi/prefissi "da file"
     * (UC, use cases, requirements, specification, versione, bozza...) e la maiuscolo-totale: {@code "ALBERGATE-UC"} -&gt; {@code "Albergate"},
     * {@code "hotel_booking_use_cases_v2"} -&gt; {@code "Hotel Booking"}. Se dopo la pulizia non resta nulla si usa il nome originale.
     */
    public static String cleanSystemName(String raw) {
        if (raw == null) return null;
        String original = raw.trim();
        if (original.isEmpty()) return original;
        String s = original.replaceAll("(?i)\\.(docx?|pdf|txt|odt|rtf|md|json)$", "");
        String[] tokens = s.split("[\\s_\\-.]+");
        java.util.LinkedList<String> parts = new java.util.LinkedList<>();
        for (String t : tokens) if (!t.isEmpty()) parts.add(t);
        java.util.regex.Pattern noise = java.util.regex.Pattern.compile(
                "(?i)^(?:uc|ucs|usecase|usecases|use|case|cases|requirement|requirements|requisiti|requisito|req|reqs|spec|specs|specification|"
                        + "specifications|specifica|specifiche|srs|doc|document|documento|final|draft|bozza|rev\\d*|v\\d+|\\d+|diagram|diagrams|diagrammi)$");
        while (parts.size() > 1 && noise.matcher(parts.getLast()).matches()) parts.removeLast();
        while (parts.size() > 1 && noise.matcher(parts.getFirst()).matches()) parts.removeFirst();
        if (parts.isEmpty()) return original;
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(' ');
            boolean hasLower = false, hasUpper = false;
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (Character.isLowerCase(c)) hasLower = true;
                if (Character.isUpperCase(c)) hasUpper = true;
            }
            // TUTTO MAIUSCOLO o tutto minuscolo -> "Albergate"; la grafia mista ("iPad", "PostgreSQL") non si tocca
            if (hasUpper != hasLower || (!hasUpper && !hasLower)) {
                sb.append(p.isEmpty() ? p : Character.toUpperCase(p.charAt(0)) + p.substring(1).toLowerCase());
            } else {
                sb.append(p);
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? original : out;
    }

    /** v7.0 - I "genitori" di generalizzazione di {@code uc}: gli use case che lo elencano in {@code generalizesIds} (di cui {@code uc} e' figlio). */
    public List<UseCase> generalizationParentsOf(UseCase uc) {
        List<UseCase> out = new ArrayList<>();
        if (uc == null) return out;
        for (UseCase other : allUseCases()) {
            if (other != uc && other.generalizesIds.contains(uc.id)) out.add(other);
        }
        return out;
    }

    /**
     * v6.0 - L'area che ha lo stesso NOME di un contenitore VP (System Boundary o package): confronta etichetta
     * ("F-PRE-04: Commissioned rooms management"), nome e codice senza distinguere maiuscole/minuscole e spazi multipli.
     * Serve a riconoscere le aree di un progetto VP disegnato a mano. Null se nessuna area coincide.
     */
    public FunctionalArea findAreaByVpName(String vpName) {
        String key = actorKey(vpName);
        if (key.isEmpty()) return null;
        for (FunctionalArea a : areas) {
            if (key.equals(actorKey(a.label())) || key.equals(actorKey(a.name)) || key.equals(actorKey(a.id))) return a;
        }
        return null;
    }

    /**
     * Restituisce l'area identificata da {@code ref} (es. "F-PRE-04"), oppure da {@code subsystem + nome} se il
     * documento non da' un codice; la crea se non esiste. Con ref e nome entrambi vuoti: l'area di default.
     */
    public FunctionalArea findOrCreateArea(String ref, String name, String subsystem) {
        String id = FunctionalArea.keyOf(ref, name, subsystem);
        FunctionalArea existing = findArea(id);
        if (existing != null) return existing;
        FunctionalArea a = new FunctionalArea();
        a.id = id;
        boolean unclassified = DEFAULT_AREA_ID.equals(id);
        a.name = unclassified ? DEFAULT_AREA_NAME : (blank(name) ? id : name.trim());
        a.subsystem = unclassified || blank(subsystem) ? null : subsystem.trim();
        areas.add(a);
        return a;
    }

    public FunctionalArea defaultArea() {
        return findOrCreateArea(null, null, null);
    }

    /** Area che contiene {@code uc} (null se lo use case non e' nel modello). */
    public FunctionalArea areaOf(UseCase uc) {
        if (uc == null) return null;
        for (FunctionalArea a : areas) if (a.useCases.contains(uc)) return a;
        return null;
    }

    /** Area che contiene {@code actor} (null se l'attore non e' nel modello). */
    public FunctionalArea areaOf(Actor actor) {
        if (actor == null) return null;
        for (FunctionalArea a : areas) if (a.actors.contains(actor)) return a;
        return null;
    }

    // ======================================================================
    // Viste piatte DERIVATE (nessuna lista piatta e' memorizzata)
    // ======================================================================

    /** Tutti gli use case, area per area (copia: si puo' iterare mentre si modifica il modello). */
    public List<UseCase> allUseCases() {
        List<UseCase> out = new ArrayList<>();
        for (FunctionalArea a : areas) out.addAll(a.useCases);
        return out;
    }

    public List<Actor> allActors() {
        List<Actor> out = new ArrayList<>();
        for (FunctionalArea a : areas) out.addAll(a.actors);
        return out;
    }

    public int useCaseCount() {
        int n = 0;
        for (FunctionalArea a : areas) n += a.useCases.size();
        return n;
    }

    public boolean hasUseCases() {
        for (FunctionalArea a : areas) if (!a.useCases.isEmpty()) return true;
        return false;
    }

    public UseCase findUseCase(String id) {
        if (id == null) return null;
        for (FunctionalArea a : areas) for (UseCase uc : a.useCases) if (id.equals(uc.id)) return uc;
        return null;
    }

    public UseCase findUseCaseByVpId(String vpElementId) {
        if (vpElementId == null) return null;
        for (FunctionalArea a : areas) for (UseCase uc : a.useCases) if (vpElementId.equals(uc.vpElementId)) return uc;
        return null;
    }

    public Actor findActor(String id) {
        if (id == null) return null;
        for (FunctionalArea a : areas) for (Actor x : a.actors) if (id.equals(x.id)) return x;
        return null;
    }

    public Actor findActorByVpId(String vpElementId) {
        if (vpElementId == null) return null;
        for (FunctionalArea a : areas) for (Actor x : a.actors) if (vpElementId.equals(x.vpElementId)) return x;
        return null;
    }

    /**
     * v5.1 - TUTTI gli {@link Actor} (uno per area) che puntano allo stesso {@code IActor} su VP: lo stesso attore
     * del database puo' comparire in piu' aree, ognuna con la sua vista e il suo elenco di ruoli.
     */
    public List<Actor> findActorsByVpId(String vpElementId) {
        List<Actor> out = new ArrayList<>();
        if (vpElementId == null) return out;
        for (FunctionalArea a : areas) for (Actor x : a.actors) if (vpElementId.equals(x.vpElementId)) out.add(x);
        return out;
    }

    /** Chiave di confronto dei nomi di attore (senza maiuscole, spazi multipli ridotti): "Hotel  Manager" == "hotel manager". */
    public static String actorKey(String name) {
        return name == null ? "" : name.trim().replaceAll("\\s+", " ").toLowerCase();
    }

    /**
     * v7.1 - Chiave dei NOMI DI ATTORE: la stessa del catalogo attori del documento, quindi maiuscole, punteggiatura/trattini e plurale
     * semplice non distinguono due varianti ("Hotel operator" == "Hotel-Operators"). Usata per riconoscere lo stesso attore fra aree e su VP.
     */
    public static String actorNameKey(String name) {
        return com.cosmic.vpplugin.document.ActorCatalog.key(name);
    }

    /**
     * v5.1 - Id dell'{@code IActor} (unico nel database) gia' assegnato a un attore con questo nome in QUALSIASI
     * area; null se nessuna area ne ha ancora uno. Serve a far condividere lo stesso elemento VP a tutte le aree.
     */
    public String sharedActorVpId(String name) {
        String key = actorNameKey(name);
        if (key.isEmpty()) return null;
        for (FunctionalArea a : areas) {
            for (Actor x : a.actors) if (x.vpElementId != null && key.equals(actorNameKey(x.name))) return x.vpElementId;
        }
        return null;
    }

    // ======================================================================
    // Modifiche strutturali con pulizia delle relazioni
    // ======================================================================

    /** Id attore libero, univoco in tutto il progetto ("A1", "A2", ...). */
    public String nextActorId() {
        int max = 0;
        for (Actor a : allActors()) {
            if (a.id != null && a.id.matches("A\\d+")) max = Math.max(max, Integer.parseInt(a.id.substring(1)));
        }
        return "A" + (max + 1);
    }

    /**
     * Rimuove lo use case dalla sua area e ripulisce da ogni altro use case (di QUALSIASI area) gli
     * {@code <<include>>}/{@code <<extend>>} che lo puntavano.
     */
    public boolean removeUseCase(UseCase uc) {
        FunctionalArea owner = areaOf(uc);
        if (owner == null || !owner.useCases.remove(uc)) return false;
        uc.areaId = null;
        for (UseCase other : allUseCases()) {
            other.includesIds.remove(uc.id);
            other.generalizesIds.remove(uc.id);
            other.extendsList.removeIf(e -> uc.id.equals(e.targetId));
        }
        return true;
    }

    /**
     * v6.4 - Sposta lo use case nell'area {@code target} (l'utente l'ha trascinato su VP in un altro contenitore). A differenza di
     * {@link #removeUseCase} NON tocca le relazioni include/extend: lo use case resta lo stesso, cambia solo l'area che lo contiene.
     *
     * @return true se lo spostamento e' avvenuto (false se era gia' nell'area, non e' nel modello o {@code target} e' null)
     */
    public boolean moveUseCase(UseCase uc, FunctionalArea target) {
        FunctionalArea owner = areaOf(uc);
        if (uc == null || target == null || owner == null || owner == target || !owner.useCases.remove(uc)) return false;
        target.addUseCase(uc);
        return true;
    }

    /** Rimuove da tutte le aree gli attori che soddisfano il predicato; ritorna true se ne ha tolto almeno uno. */
    public boolean removeActorsIf(java.util.function.Predicate<Actor> filter) {
        boolean changed = false;
        for (FunctionalArea a : areas) changed |= a.actors.removeIf(filter);
        return changed;
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    // ======================================================================
    // FunctionalArea
    // ======================================================================

    /**
     * Un'area funzionale del documento (es. "F-PRE-04: Commissioned rooms management"): e' l'unita' di
     * raggruppamento per package VP, diagramma, attori e totali CFP.
     */
    public static final class FunctionalArea {
        /** Codice dell'area nel documento ("F-PRE-04", "F-PRE-07, 05, 06"); se manca, "sottosistema/nome". Univoco nel progetto. */
        public String id;
        /** Nome senza codice ("Commissioned rooms management"). */
        public String name;
        /** Sottosistema che contiene l'area ("PRE - Booking"); null se il documento non ne ha. */
        public String subsystem;
        /** IModelElement.getId() dell'{@code IPackage} creato su VP per quest'area (null finche' non generato). */
        public String vpPackageId;
        /**
         * v5.1 (LEGACY dalla v7.0) - IModelElement.getId() dell'{@code ISystem} PER-AREA che le versioni precedenti creavano dentro ogni
         * package. Dalla v7.0 il sistema e' UNO SOLO ({@link CosmicJsonModel#vpSystemId}): questo campo viene solo LETTO dai file di
         * persistenza vecchi, per poter ripulire i System Boundary superflui, e non viene piu' scritto con nuovi valori.
         */
        public String vpSystemId;
        /** IDiagramUIModel.getId() del diagramma use case dell'area (null finche' non generato). */
        public String diagramId;

        private final List<Actor> actors = new ArrayList<>();
        private final List<UseCase> useCases = new ArrayList<>();

        /** Chiave stabile dell'area: il codice del documento, altrimenti "sottosistema/nome", altrimenti l'area di default. */
        public static String keyOf(String ref, String name, String subsystem) {
            if (!blank(ref)) return ref.trim();
            if (blank(name)) return DEFAULT_AREA_ID;
            return (blank(subsystem) ? "" : subsystem.trim() + "/") + name.trim();
        }

        /** Etichetta per package, diagramma, albero e CSV: "F-PRE-04: Commissioned rooms management". */
        public String label() {
            if (DEFAULT_AREA_ID.equals(id)) return name;
            if (name == null || name.isEmpty() || name.equals(id)) return id;
            return id.contains("/") ? name : id + ": " + name;
        }

        public List<UseCase> useCases() { return Collections.unmodifiableList(useCases); }
        public List<Actor> actors() { return Collections.unmodifiableList(actors); }

        /** Aggiunge lo use case all'area e ne imposta {@code areaId}. */
        public void addUseCase(UseCase uc) {
            uc.areaId = id;
            useCases.add(uc);
        }

        /**
         * v8.2 - Sostituisce lo use case con lo stesso id (stessa posizione nell'area), o lo aggiunge se manca. Serve al disegno progressivo:
         * lo scheletro dal documento viene sostituito dallo use case misurato.
         *
         * @return lo use case sostituito, o null se e' stato aggiunto
         */
        public UseCase replaceUseCase(UseCase uc) {
            uc.areaId = id;
            for (int i = 0; i < useCases.size(); i++) {
                if (useCases.get(i).id != null && useCases.get(i).id.equals(uc.id)) return useCases.set(i, uc);
            }
            useCases.add(uc);
            return null;
        }

        /** Aggiunge l'attore all'area e ne imposta {@code areaId}. */
        public void addActor(Actor a) {
            a.areaId = id;
            actors.add(a);
        }

        public Actor findActor(String actorId) {
            if (actorId == null) return null;
            for (Actor a : actors) if (actorId.equals(a.id)) return a;
            return null;
        }

        /** Attore dell'area con questo nome (confronto senza maiuscole/minuscole e spazi multipli), null se non c'e'. */
        public Actor findActorByName(String name) {
            if (name == null) return null;
            String key = actorNameKey(name);
            for (Actor a : actors) if (a.name != null && actorNameKey(a.name).equals(key)) return a;
            return null;
        }

        /** Attore DI QUESTA AREA che punta all'{@code IActor} VP con questo id (piu' aree possono condividerlo). */
        public Actor findActorByVpId(String vpElementId) {
            if (vpElementId == null) return null;
            for (Actor a : actors) if (vpElementId.equals(a.vpElementId)) return a;
            return null;
        }

        // ------------------------------------------------------------------ v7.1: gerarchia di attori

        /**
         * v7.1 - Registra "{@code child} specializza {@code parent}" aggiornando entrambi i lati ({@code parentActorIds} /
         * {@code childActorIds}). Rifiuta self-loop e cicli (un antenato non puo' diventare figlio del proprio discendente).
         *
         * @return true se il legame e' stato aggiunto (false se gia' presente o non valido)
         */
        public boolean linkSpecialization(Actor child, Actor parent) {
            if (child == null || parent == null || child == parent || child.id == null || parent.id == null) return false;
            if (child.id.equals(parent.id) || isAncestor(child, parent)) return false;
            boolean added = false;
            if (!child.parentActorIds.contains(parent.id)) { child.parentActorIds.add(parent.id); added = true; }
            if (!parent.childActorIds.contains(child.id)) { parent.childActorIds.add(child.id); added = true; }
            return added;
        }

        /** Genitori diretti dell'attore (della stessa area), nell'ordine di dichiarazione. */
        public List<Actor> parentsOf(Actor actor) {
            List<Actor> out = new ArrayList<>();
            if (actor == null) return out;
            for (String id : actor.parentActorIds) {
                Actor p = findActor(id);
                if (p != null && !out.contains(p)) out.add(p);
            }
            return out;
        }

        /** Figli diretti dell'attore (della stessa area), nell'ordine di dichiarazione. */
        public List<Actor> childrenOf(Actor actor) {
            List<Actor> out = new ArrayList<>();
            if (actor == null) return out;
            for (String id : actor.childActorIds) {
                Actor c = findActor(id);
                if (c != null && !out.contains(c)) out.add(c);
            }
            return out;
        }

        /** Tutti gli antenati (genitori, nonni, ...) dell'attore, dal piu' vicino al piu' lontano; mai l'attore stesso. */
        public List<Actor> ancestorsOf(Actor actor) {
            List<Actor> out = new ArrayList<>();
            List<Actor> todo = new ArrayList<>(parentsOf(actor));
            while (!todo.isEmpty()) {
                Actor cur = todo.remove(0);
                if (cur == actor || out.contains(cur)) continue;
                out.add(cur);
                todo.addAll(parentsOf(cur));
            }
            return out;
        }

        /** true se {@code ancestor} e' un antenato (diretto o no) di {@code actor}. */
        public boolean isAncestor(Actor ancestor, Actor actor) {
            return ancestor != null && actor != null && ancestorsOf(actor).contains(ancestor);
        }
    }

    // ======================================================================
    // Elementi dell'area
    // ======================================================================

    public static final class Actor {
        /** Univoco in tutto il progetto (non solo nell'area). */
        public String id;
        public String name;
        public String description;
        /** IModelElement.getId() dell'IActor creato su VP nel package dell'area (null finche' non disegnato). */
        public String vpElementId;
        /** Area che contiene l'attore (mantenuto da {@link FunctionalArea#addActor}); non serializzato. */
        public String areaId;
        /**
         * v7.1 - GENERALIZZAZIONE DI ATTORI: id degli attori (della STESSA area) di cui QUESTO e' una specializzazione, cioe' i genitori
         * UML. La freccia (triangolo vuoto) va da questo attore (figlio) a ciascun genitore. Compatibile all'indietro: i file di
         * persistenza precedenti non hanno il campo (lista vuota).
         */
        public List<String> parentActorIds = new ArrayList<>();
        /** v7.1 - Id degli attori (della stessa area) che SPECIALIZZANO questo (figli); e' il lato inverso di {@link #parentActorIds}. */
        public List<String> childActorIds = new ArrayList<>();
    }

    public static final class ExtendRelation {
        public String targetId;        // id dello Use Case "base" esteso (puo' stare in un'altra area)
        public String extensionPoint;  // punto di estensione (facoltativo)
    }

    public static final class UseCase {
        /** Univoco in tutto il progetto. */
        public String id;
        public String name;
        /** Id di un attore della STESSA area dello use case. */
        public String primaryActorId;
        /** Ulteriori attori (stessa area): es. "Primary actor: Hotel manager, Operator". */
        public List<String> coActorIds = new ArrayList<>();
        public String specification;         // descrizione libera / Documentation
        public List<String> mainScenario = new ArrayList<>();
        public List<String> exceptions = new ArrayList<>();

        // Relazioni strutturali (id di use case di QUALSIASI area)
        public List<String> includesIds = new ArrayList<>();     // UC che QUESTO UC include
        /** Relazioni <<extend>> in cui QUESTO UC e' l'estensione: la freccia va da questo UC a {@code targetId} (UC base). */
        public List<ExtendRelation> extendsList = new ArrayList<>();

        /**
         * v7.0 - GENERALIZZAZIONE ("Generalization of" del documento): id degli use case che SPECIALIZZANO questo (i figli). Se non e'
         * vuota lo use case e' implicitamente astratto. La freccia UML va dal figlio al genitore.
         */
        public List<String> generalizesIds = new ArrayList<>();

        /**
         * v7.0 - true se lo use case e' ASTRATTO (non istanziabile): non e' un processo funzionale, quindi NON ha CFP, NON ha Functional
         * Process e NON riceve stereotipi {@code <<CFP:N>>}; i suoi requisiti (attori, include, extend, scenario) si propagano ai figli
         * concreti, che sono gli unici a essere misurati.
         */
        public boolean abstractUc;

        /**
         * v7.0 - true se lo use case e' un FRAMMENTO incluso NON autonomo (caso A: es. "Select customer", che esiste solo dentro lo scenario
         * del chiamante). Non e' un processo funzionale a se': i suoi passi vengono SOSTITUITI nello scenario di ogni use case che lo
         * include e misurati li', quindi non ha CFP propri ne' stereotipo {@code <<CFP:N>>}.
         */
        public boolean fragment;

        /**
         * v10.0 (fase 2, SPECIFICA C8) - true se l'utente ha lasciato lo use case fuori dall'ambito di misura: resta nel modello e nei diagrammi
         * come il documento lo dichiara (attori, relazioni), ma non ha misura ne' stereotipo di misura.
         */
        public boolean outOfScope;

        /** v7.0 - Id dei frammenti (caso A) i cui passi sono stati sostituiti nello scenario di QUESTO use case al punto di include. */
        public List<String> inlinedFragmentIds = new ArrayList<>();

        /** v7.0 - Entry Condition dichiarata dal documento (serve a riconoscere i frammenti non autonomi). */
        public String entryCondition;
        /** v7.0 - Note di misura generate dal plugin (Read implicita, processi fusi, frammento incluso, passi ereditati...). */
        public List<String> notes = new ArrayList<>();

        // Mappatura verso i Processi Funzionali COSMIC (1..N per UseCase)
        public List<FunctionalProcess> functionalProcesses = new ArrayList<>();

        /** Sottosistema del documento (informativo: il raggruppamento vero e' l'area che contiene lo use case). */
        public String subsystem;

        /** IModelElement.getId() dell'UNICO IUseCase su VP; null finche' non generato. */
        public String vpElementId;
        /** Id del diagramma "master" (quello dell'area); le viste ausiliarie cross-area non lo cambiano. */
        public String diagramId;

        /** Messaggio di violazione corrente (regola COSMIC minima o requisito originario), null se nessuna. */
        public String violation;

        /**
         * Impronta (nome + specifica) calcolata all'ultima misura LLM: "Rimisura da VP" la confronta con quella
         * corrente per capire se lo use case e' stato toccato.
         */
        public String specFingerprint;

        /** Area che contiene lo use case (mantenuto da {@link FunctionalArea#addUseCase}); non serializzato. */
        public String areaId;

        /**
         * v7.0 - true se lo use case e' un vero processo funzionale COSMIC misurabile: non e' astratto e non e' un frammento incluso.
         * E' l'UNICA condizione che abilita CFP, violazioni e stereotipi {@code <<CFP:N>>} (mai piu' {@code <<CFP:0>>} sugli altri).
         */
        public boolean isMeasurable() {
            return !abstractUc && !fragment && !outOfScope;
        }

        /** true se ha figli di generalizzazione (quindi e' un genitore, astratto o no). */
        public boolean isGeneralizationParent() {
            return generalizesIds != null && !generalizesIds.isEmpty();
        }
    }

    public static final class FunctionalProcess {
        public String fpId;
        public String fpName;
        public String triggeringEvent;
        /** Quando, e da chi se si e' presentato, chi misura ha rivisto il processo; null = mai. Una nuova misura lo toglie. */
        public String reviewed;
        /** Il suo diagramma di attivita' in Visual Paradigm; null se non e' disegnato. */
        public String activityDiagramId;
        public List<SubProcess> subProcesses = new ArrayList<>();
    }

    /**
     * Sotto-processo / step atomico con il suo data movement COSMIC (Entry/Exit/Read/Write).
     */
    public static final class SubProcess {
        public int step;
        public String description;
        public String functionalUser;
        public String dataMovementType; // Entry (E) | Exit (X) | Read (R) | Write (W) | null
        public String dataGroup;
        public String objectOfInterest;

        /** true se la misura LLM di QUESTA frase e' fallita (anche dopo il retry). */
        public boolean unmeasured;
        /** true se l'utente ha modificato o aggiunto a mano questa riga (human-in-the-loop). */
        public boolean manuallyEdited;
        /** Tipo, data group, oggetto e functional user come li ha dati l'LLM ("" se mancano); null se la riga non e' mai stata corretta. */
        public String[] proposed;
        /** Riga aggiunta da chi misura: la sua frase sta in {@link #description}, o al suo posto il motivo. */
        public boolean added;
        /** Perche' e' stata aggiunta, se non viene da una frase; altrimenti null. */
        public String reason;

        /**
         * v7.0 - Id dello use case di origine se il passo e' stato SOSTITUITO qui da un frammento incluso non autonomo (caso A) o
         * EREDITATO da un use case astratto; null per i passi propri dello use case.
         */
        public String inlinedFrom;
    }
}
