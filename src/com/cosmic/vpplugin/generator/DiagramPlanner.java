package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.ExtendRelation;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PIANIFICATORE dei diagrammi: quali diagrammi, quali forme e la geometria COMPLETA di ognuno, calcolati PRIMA di toccare Visual Paradigm.
 * Puro Java, deterministico (stesso modello = stesso piano), verificabile con i test e disegnabile in immagine (harness PlanRender).
 *
 * <h3>Perche' prima il piano (v7.4)</h3>
 * Disegnando in modo incrementale, VP fissava le etichette {@code <<include>>}/{@code <<extend>>} sulla geometria provvisoria e un layout
 * finale le lasciava "volanti". Il generatore crea le forme gia' nella posizione definitiva e SOLO DOPO i connettori.
 *
 * <h3>v9.0 - Struttura (OMG UML 2.5.1; vedi CLAUDE.md §4)</h3>
 * <ul>
 *   <li><b>Use case diagram di area</b> ({@link Kind#AREA}), uno per package d'area: il subject con dentro SOLO ellissi di use case
 *       [18.1.4, pp. 641-642]; gli use case di altre aree richiamati da include/extend sono viste dello stesso elemento, a destra; attori
 *       fuori, associati agli FP.</li>
 *   <li><b>Use case diagram di sottosistema</b> ({@link Kind#SUBSYSTEM}): solo se il sottosistema possiede use case (aree "inline").</li>
 *   <li><b>Package diagram</b> ({@link Kind#OVERVIEW}): la struttura dei package, pianificata da {@link PackageDiagramPlanner}.</li>
 *   <li>Nessun package negli use case diagram e nessun annidamento fra aree: la proprieta' segue i titoli del documento.</li>
 * </ul>
 *
 * <h3>Geometria degli use case diagram (scelte di presentazione, CLAUDE.md §4 U10)</h3>
 * Gli FP stanno in una colonna allineata a sinistra vicino agli attori; extend/include fra use case della colonna sono "parentesi" a destra
 * della colonna (le estensioni dello stesso base condividono un tronco), con le note di condizione accanto; frammenti e use case di altre
 * aree in colonne a destra, nella fascia del nodo che li usa; le associazioni che sfiorerebbero un ostacolo lo aggirano; il subject si
 * stringe sul contenuto. Gli ovali sono dimensionati per stereotipo, nome e compartimento "extension points".
 */
public final class DiagramPlanner {

    // ------------------------------------------------------------------ costanti geometriche (pixel di VP)

    static final int MARGIN = 40;
    /** Spazio per il pentagono della cornice del diagramma. */
    static final int FRAME_HEADER = 40;
    static final int SYS_HEADER = 44;
    static final int SYS_PAD = 30;
    /** Altezza della linguetta e margine interno di un package (solo package diagram, {@link PackageDiagramPlanner}). */
    static final int PKG_HEADER = 36;
    static final int PKG_PAD = 24;
    /**
     * v9.0 - Margine fra il bordo sinistro del subject e la colonna degli FP, oltre a {@link #SYS_PAD}: le associazioni arrivano agli ovali da
     * sinistra con pendenze diverse e, con meno spazio, quelle verso gli ovali piu' lontani dall'attore sfiorano gli ovali vicini (misurato
     * su Albergate: con 0 px, 4 associazioni su ovali nel ristorante e in Menu management).
     */
    static final int SUBJECT_LEFT_PAD = 24;
    static final int BOX_GAP = 34;
    /** Spazio orizzontale fra due colonne di ovali: ci sta l'etichetta {@code <<extend>>} (~70 px) con margine. */
    static final int GAP_X = 150;
    static final int GAP_Y = 44;
    /** Distanza fra il contenuto proprio (colonna, parentesi, note) e la colonna degli use case di altre aree. */
    static final int GROUP_GAP = 150;
    static final int ACTOR_W = 50;
    static final int ACTOR_H = 85;
    /** Distanza minima centro-centro fra due attori della stessa colonna (figura + nome sotto). */
    static final int ACTOR_SLOT = 150;
    /** Distanza fra la colonna degli attori piu' vicina e il System. */
    static final int ACTOR_GAP = 200;
    /** v8.0 (P-7.5.12) - Stereotipo di classificazione degli use case misurati e tagged value della misura (classe pura: niente API di VP). */
    public static final String MEASURE_STEREOTYPE = "COSMIC FP";
    public static final String[] MEASURE_TAGS = {"cfp", "E", "X", "R", "W"};
    /** v8.1 - La sola riga di tagged value visibile sull'ovale misurato (larghezza massima attesa). */
    static final String VISIBLE_TAG_SAMPLE = "{cfp = 99}";

    static final int CHAR_W = 7;
    static final int LINE_H = 15;
    /** Nota di condizione su due righe ("condition: {...}" + "extension point: ..."), notazione UML 2.x. */
    static final int NOTE_H = 50;
    static final int NOTE_GAP = 14;
    static final int LABEL_W = 80;
    static final int LABEL_H = 16;
    /**
     * Dove VP scrive davvero {@code <<Include>>}/{@code <<Extend>>}: il centro sta 20 px a destra e 20 px sotto il punto medio del connettore,
     * misurato su otto etichette di quattro diagrammi (run v10.1.6). Il testo e' largo 60 px e alto 12, qui con 2 px di margine (P-10.1.18).
     */
    static final int LABEL_DX = 20;
    static final int LABEL_DY = 20;
    static final int LABEL_TEXT_W = 64;

    // ------------------------------------------------------------------ piano

    /**
     * v9.0 - Tipi di diagramma.
     * <ul>
     *   <li>{@link #AREA}: use case diagram di un package d'area (titolo 2 del documento): il subject "Albergate" con dentro gli use case
     *       dell'area e quelli di altre aree richiamati da include/extend [OMG 18.1.4, p. 641: "The same modeled UseCase may be visually
     *       depicted as separate ellipses within multiple subject rectangles"]; attori fuori dal subject.</li>
     *   <li>{@link #SUBSYSTEM}: use case diagram degli use case posseduti DIRETTAMENTE dal package del sottosistema (titolo 2 che e' esso
     *       stesso uno use case, es. Hotel stay): stessa notazione di {@link #AREA}. Esiste solo se il sottosistema possiede use case.</li>
     *   <li>{@link #OVERVIEW}: package diagram della struttura dei package (sottosistemi con dentro le aree) [OMG 12.2.4, p. 248], senza
     *       attori e senza subject: un attore non puo' essere associato a un package [OMG 18.2.1.4, p. 647].</li>
     * </ul>
     */
    public enum Kind { SUBSYSTEM, AREA, OVERVIEW }

    public enum LinkKind {
        /** attore -&gt; use case. */
        ASSOCIATION,
        /** base -&gt; incluso. */
        INCLUDE,
        /** estensione -&gt; base (la freccia punta al base). */
        EXTEND,
        /** figlio -&gt; padre. */
        UC_GENERALIZATION,
        /** figlio -&gt; padre. */
        ACTOR_GENERALIZATION
    }

    /** Rettangolo in coordinate assolute del diagramma. */
    public static class Box {
        public int x;
        public int y;
        public int w;
        public int h;

        public int right() { return x + w; }
        public int bottom() { return y + h; }
        public double cx() { return x + w / 2.0; }
        public double cy() { return y + h / 2.0; }

        void moveBy(int dx, int dy) {
            x += dx;
            y += dy;
        }

        @Override
        public String toString() {
            return "[" + x + "," + y + " " + w + "x" + h + "]";
        }
    }

    /**
     * Forma di un package: solo nel package diagram ({@link Kind#OVERVIEW}). {@code areaId}: id dell'area, oppure "sub:NOME" per il package
     * di un sottosistema; {@code parentKey}: chiave del package che lo contiene (null = primo livello).
     */
    public static final class PackageBox extends Box {
        public final String areaId;
        public final String name;
        public String parentKey;
        /** true = forma compatta: il package non mostra membri (nome al centro); false = mostra i package che contiene (nome nella linguetta). */
        public final boolean collapsed;

        PackageBox(String areaId, String name, boolean collapsed) {
            this.areaId = areaId;
            this.name = name;
            this.collapsed = collapsed;
        }
    }

    /**
     * Ovale di uno use case, sempre direttamente nel subject (v9.0). {@code auxiliary}: vista di uno use case di un'altra area (o del
     * sottosistema), richiamato da include/extend.
     */
    public static final class UcBox extends Box {
        public final String ucId;
        public final boolean auxiliary;
        /** Posizione della nota di condizione (se c'e'): sotto l'ovale invece che sopra. */
        boolean noteBelow;
        /** v9.0 (P-9.0.14) - L'ovale ha il compartimento "extension points" (VP lo separa con una linea orizzontale). */
        boolean compartment;
        /**
         * v9.2 (P-9.1.17) - Il testo dell'ovale come lo dispone VP, per il controllo {@link #textOutsideOval}: lunghezza in caratteri delle
         * righe sopra la linea del compartimento (stereotipi, nome, tagged value) e righe del compartimento (intestazione compresa). null =
         * ovale senza compartimento, dimensionato con la regola del rettangolo inscritto.
         */
        int[] upperChars;
        List<String> compartmentLines;
        /** Altezza, rispetto a {@link #axis}, da cui parte la parentesi di questo ovale; null = la solita ({@link #setBracketWaypoints}). */
        Integer stub;

        UcBox(String ucId, boolean auxiliary) {
            this.ucId = ucId;
            this.auxiliary = auxiliary;
        }
    }

    /** Omino di un attore (fuori dal System). */
    public static final class ActorBox extends Box {
        public final String key;
        public final String name;
        public final Actor actor;

        ActorBox(String key, String name, Actor actor) {
            this.key = key;
            this.name = name;
            this.actor = actor;
        }
    }

    /** Un connettore del diagramma. Riferimenti: "uc:ID", "actor:KEY". */
    public static final class Link {
        public final LinkKind kind;
        public final String from;
        public final String to;
        /** Solo per EXTEND: condizione (es. "actor Operator"), null se non c'e'. */
        public String condition;
        /** P-9.1.7 - Testo dell'incoerenza del documento che riguarda questa estensione, null se non ce n'e'. */
        public String conflict;

        /** Una nota sulla freccia: la condizione, l'incoerenza del documento, o tutte e due. */
        boolean hasNote() { return condition != null || conflict != null; }
        /** Solo per EXTEND: nome dell'extension point del base usato da questa estensione (nome dell'estensione). */
        public String extensionPoint;
        /**
         * v8.4 (P-8.3.1) - Solo per ASSOCIATION: punti intermedi {x, y} del percorso che aggira ovali, note, etichette e attori; vuota = segmento
         * dritto. Calcolati da {@link #routeAssociations}, passati a VP come punti del connettore.
         */
        public final List<int[]> waypoints = new ArrayList<>();
        /** P-10.1.18 - Di quanto un collegamento dritto fra due use case scorre in verticale, parallelo a se stesso, per lasciare libera un'etichetta. */
        int lane;

        Link(LinkKind kind, String from, String to) {
            this.kind = kind;
            this.from = from;
            this.to = to;
        }

        @Override
        public String toString() {
            return kind + " " + from + " -> " + to + (condition == null ? "" : " [" + condition + "]");
        }
    }

    /** Nota di condizione di un {@code <<extend>>}, ancorata al connettore. */
    public static final class NoteBox extends Box {
        public final String text;
        public final Link link;

        NoteBox(String text, Link link) {
            this.text = text;
            this.link = link;
        }
    }

    /**
     * v8.2 (P-8.1.5) - Impronta di un piano: tutte le forme (con il loro contenitore e la geometria), i connettori e le note, in ordine.
     * Due piani con la stessa impronta producono su VP lo stesso disegno. Serve al disegno progressivo: i diagrammi si disegnano dal
     * documento all'inizio dell'analisi e, a fine analisi, si ridisegnano SOLO quelli il cui piano e' cambiato (riga {@code <<Violation>>},
     * attore ricavato dalla misura).
     */
    public static String signature(Plan p) {
        StringBuilder sb = new StringBuilder();
        sb.append(p.kind).append('|').append(p.name).append('|').append(p.owner).append("|S").append(p.system);
        for (PackageBox b : p.packages) {
            sb.append("|P").append(b.areaId).append('/').append(b.name).append('/').append(b.parentKey).append('/').append(b.collapsed).append(b);
        }
        for (UcBox b : p.useCases) sb.append("|U").append(b.ucId).append('/').append(b.auxiliary).append(b);
        for (ActorBox b : p.actors) sb.append("|A").append(b.key).append('/').append(b.name).append(b);
        for (Link l : p.links) {
            sb.append("|L").append(l).append('/').append(l.extensionPoint);
            if (l.lane != 0) sb.append('^').append(l.lane);
            for (int[] w : l.waypoints) sb.append('(').append(w[0]).append(',').append(w[1]).append(')');
        }
        for (NoteBox n : p.notes) sb.append("|N").append(n.text).append(n);
        return sb.toString();
    }

    /**
     * v8.2 (P-8.1.5) - I piani di {@code now} da (ri)disegnare rispetto a quelli gia' disegnati: impronta diversa o diagramma non ancora
     * disegnato. {@code drawn}: nome del diagramma -&gt; impronta del piano disegnato.
     */
    public static List<Plan> changedPlans(Map<String, String> drawn, List<Plan> now) {
        List<Plan> out = new ArrayList<>();
        for (Plan p : now) {
            String before = drawn.get(p.name);
            if (before == null || !before.equals(signature(p))) out.add(p);
        }
        return out;
    }

    /** Il piano completo di UN diagramma. */
    public static final class Plan {
        public final String key;
        public final String name;
        public final Kind kind;
        /** AREA: id dell'area proprietaria; SUBSYSTEM: nome (grezzo) del sottosistema. */
        public final String owner;
        public final Box system = new Box();
        public final List<PackageBox> packages = new ArrayList<>();
        public final List<UcBox> useCases = new ArrayList<>();
        public final List<ActorBox> actors = new ArrayList<>();
        public final List<Link> links = new ArrayList<>();
        public final List<NoteBox> notes = new ArrayList<>();

        Plan(String key, String name, Kind kind, String owner) {
            this.key = key;
            this.name = name;
            this.kind = kind;
            this.owner = owner;
        }

        public UcBox useCase(String ucId) {
            for (UcBox b : useCases) if (b.ucId.equals(ucId)) return b;
            return null;
        }

        public PackageBox pkg(String areaId) {
            for (PackageBox b : packages) if (b.areaId.equals(areaId)) return b;
            return null;
        }

        public ActorBox actor(String key) {
            for (ActorBox a : actors) if (a.key.equals(key)) return a;
            return null;
        }

        /** Il rettangolo di un riferimento "uc:", "actor:" (null se non c'e'). */
        public Box boxOf(String ref) {
            if (ref.startsWith("uc:")) return useCase(ref.substring(3));
            if (ref.startsWith("actor:")) return actor(ref.substring(6));
            return null;
        }

        public int count(LinkKind kind) {
            int n = 0;
            for (Link l : links) if (l.kind == kind) n++;
            return n;
        }
    }

    // ------------------------------------------------------------------ struttura del documento

    private static final Pattern SUBSYSTEM_CODE = Pattern.compile("^\\s*[A-Za-z]{2,6}\\s*[-–—:]\\s*");
    private static final Pattern AREA_CODE_PREFIX = Pattern.compile("(?i)^\\s*(?:F|UC)\\s*-\\s*");

    /** Nome di un sottosistema senza codice: "PRE – Booking" -&gt; "Booking". */
    public static String subsystemDisplayName(String raw) {
        if (raw == null) return null;
        String s = SUBSYSTEM_CODE.matcher(raw).replaceFirst("").trim();
        return s.isEmpty() ? raw.trim() : s;
    }

    /**
     * Come si legge un extension point dentro l'ovale: "Step No. 6 - View room details" -&gt; "View room details" (il numero del passo resta
     * nella descrizione; nel compartimento allungava ogni riga).
     */
    public static String extensionPointLabel(String raw) {
        return com.cosmic.vpplugin.document.StepLabel.withoutStep(raw);
    }

    private static final Pattern STEP_NUMBER = Pattern.compile(
            "(?i)^step\\s*(?:no\\.?|n\\.?|nr\\.?|number|#)?\\s*(\\d+[a-z]?(?:\\.\\w+)*)");
    private static final Pattern STEP_EXPLANATION = Pattern.compile("(?i)\\s*:\\s*step\\s+\\S+\\s*$");

    /**
     * v9.1 (P-9.1.8) - Il testo di un extension point nel compartimento, con la sintassi dello standard {@code <name> [: <explanation>]}
     * (OMG UML 2.5.1, 18.1.4, p. 642): la spiegazione e' "a more precise definition of the location in the behavior of the UseCase where
     * the extension point occurs". Il nome resta quello dell'estensione (unico nel base, 18.1.3.2, p. 641); la spiegazione e' il passo
     * dichiarato dal documento ("Step no. 7 - Reserve rooms" -&gt; "Reserve rooms: step 7"). Senza passo nel documento (extend dichiarati
     * dalla sola Entry Condition) resta il nome.
     */
    public static String extensionPointText(String extensionName, String documentLabel) {
        String name = extensionPointLabel(extensionName);
        if (documentLabel == null) return name;
        java.util.regex.Matcher m = STEP_NUMBER.matcher(documentLabel.trim());
        return m.find() ? name + ": step " + m.group(1) : name;
    }

    /** v9.1 (P-9.1.8) - La chiave di un extension point: il nome, senza il passo del documento e senza la spiegazione ": step N". */
    public static String extensionPointKey(String text) {
        if (text == null) return "";
        return extensionPointLabel(STEP_EXPLANATION.matcher(text.trim()).replaceFirst(""));
    }

    /** "F-SOG-03" / "UC-SOG-03" -&gt; "SOG-03". */
    static String codeOf(String id) {
        return id == null ? "" : AREA_CODE_PREFIX.matcher(id).replaceFirst("").trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Struttura derivata dal modello: sottosistemi e loro aree nell'ordine del documento, aree "inline", relazioni fra use case. v9.0: la
     * proprieta' dei package segue solo i titoli del documento (titolo 1 = sottosistema, titolo 2 = area); nessun annidamento fra aree.
     */
    public static final class Structure {
        public final List<String> subsystems = new ArrayList<>();
        public final Map<String, List<FunctionalArea>> areasOf = new LinkedHashMap<>();
        public final Set<String> inlineAreas = new LinkedHashSet<>();
        final Map<String, UseCase> useCases = new LinkedHashMap<>();
        final Map<String, FunctionalArea> areaById = new LinkedHashMap<>();
        final List<Rel> relations = new ArrayList<>();
        /**
         * v9.1 - Estensioni in parentesi la cui nota di condizione non ha trovato un posto libero al primo tentativo: al secondo il layout
         * riserva sopra (o sotto) il loro ovale lo spazio di una nota, come per le estensioni fuori dalla colonna.
         */
        final Set<String> roomForBracketNote = new HashSet<>();
        /** Spazio in piu' fra gli use case propri e quelli di altre aree, quando le note non trovano posto ({@link #roomiest}). */
        int extraGap;
        /** ucId base -&gt; etichette dei suoi extension point (nomi delle estensioni). */
        final Map<String, List<String>> extensionPoints = new HashMap<>();

        public boolean isInline(String areaId) {
            return inlineAreas.contains(areaId);
        }

        /** Gruppo di layout di uno use case di un'altra area: l'area, oppure "sub:NOME" per uno use case posseduto dal sottosistema. */
        String groupOf(String ucId) {
            UseCase uc = useCases.get(ucId);
            if (uc == null || uc.areaId == null) return "";
            if (!inlineAreas.contains(uc.areaId)) return uc.areaId;
            FunctionalArea a = areaById.get(uc.areaId);
            return "sub:" + (a == null || a.subsystem == null ? "" : a.subsystem.trim());
        }

        public FunctionalArea area(String areaId) {
            return areaById.get(areaId);
        }
    }

    /**
     * v9.0 - Un'area e' "inline" se il suo titolo (livello 2) e' esso stesso lo use case: e' l'unico use case dell'area, con lo stesso codice
     * (F-SOG-03 / UC-SOG-03), dentro un sottosistema. Lo use case allora appartiene direttamente al package del sottosistema (nessun package
     * per un solo use case, scelta di progetto). Regola sulla sola area, valida appena l'area ha tutti i suoi use case: il generatore la usa
     * gia' quando registra lo scheletro, cosi' non crea un package per poi ritirarlo (P-8.3.6).
     */
    public static boolean isInlineArea(FunctionalArea area) {
        if (area == null || area.subsystem == null || area.subsystem.isBlank() || area.useCases().size() != 1) return false;
        UseCase only = area.useCases().get(0);
        return !codeOf(area.id).isEmpty() && codeOf(area.id).equals(codeOf(only.id));
    }

    /** Relazione fra use case con la direzione di LAYOUT (upstream -&gt; downstream) e lo use case "di casa" (su cui diagramma si disegna). */
    static final class Rel {
        final LinkKind kind;
        /** include: base; extend: base; generalizzazione: padre. */
        final String upstream;
        /** include: incluso; extend: estensione; generalizzazione: figlio. */
        final String downstream;
        /** Lo use case nel cui diagramma la relazione e' disegnata (chi include, chi estende, il padre). */
        final String home;

        Rel(LinkKind kind, String upstream, String downstream, String home) {
            this.kind = kind;
            this.upstream = upstream;
            this.downstream = downstream;
            this.home = home;
        }
    }

    /** Analizza la struttura (deterministica, solo dal modello). */
    public static Structure analyze(CosmicJsonModel model) {
        Structure s = new Structure();
        for (FunctionalArea area : model.functionalAreas()) {
            if (area.useCases().isEmpty()) continue;
            s.areaById.put(area.id, area);
            String sub = area.subsystem == null || area.subsystem.isBlank() ? "" : area.subsystem.trim();
            if (!s.areasOf.containsKey(sub)) {
                s.areasOf.put(sub, new ArrayList<>());
                if (!sub.isEmpty()) s.subsystems.add(sub);
            }
            s.areasOf.get(sub).add(area);
            for (UseCase uc : area.useCases()) s.useCases.put(uc.id, uc);
        }
        // relazioni (solo fra use case presenti)
        for (UseCase uc : s.useCases.values()) {
            for (String inc : uc.includesIds) {
                if (s.useCases.containsKey(inc) && !inc.equals(uc.id)) s.relations.add(new Rel(LinkKind.INCLUDE, uc.id, inc, uc.id));
            }
            for (ExtendRelation e : uc.extendsList) {
                if (e.targetId != null && s.useCases.containsKey(e.targetId) && !e.targetId.equals(uc.id)) {
                    s.relations.add(new Rel(LinkKind.EXTEND, e.targetId, uc.id, uc.id));
                    List<String> eps = s.extensionPoints.computeIfAbsent(e.targetId, k -> new ArrayList<>());
                    String label = extensionPointText(uc.name, e.extensionPoint);      // v9.1 (P-9.1.8): con il passo del documento
                    boolean known = false;
                    for (String ep : eps) known |= extensionPointKey(ep).equalsIgnoreCase(extensionPointKey(label));
                    if (!known) eps.add(label);
                }
            }
            for (String child : uc.generalizesIds) {
                if (s.useCases.containsKey(child) && !child.equals(uc.id)) s.relations.add(new Rel(LinkKind.UC_GENERALIZATION, uc.id, child, uc.id));
            }
        }
        for (FunctionalArea area : s.areaById.values()) if (isInlineArea(area)) s.inlineAreas.add(area.id);
        // v9.0 - tolte due regole nate per imitare i disegni del documento: l'annidamento di un'area in un'altra dedotto dagli <<extend>>
        // (computeNesting, v7.4) e la riclassificazione delle aree inline di un sottosistema con un solo elemento (topLevelCount): ora il
        // diagramma di sottosistema esiste se e solo se il sottosistema possiede use case, quindi uno use case inline ha sempre un diagramma.
        return s;
    }

    /**
     * v8.3 - Regola delle associazioni: ogni use case che e' un processo funzionale COSMIC e' associato ai suoi functional user (i Primary
     * actor del documento); i frammenti e gli use case astratti no (le associazioni dell'astratto passano ai figli concreti).
     * <p>Fondamento: [UML-paper] R7 (functional user = attore associato), R12 (ogni associazione attore - use case e' un triggering event
     * candidato), R15 (ogni use case associato al functional user e' un FP candidato). Rileggendo il diagramma con queste regole si devono
     * ritrovare esattamente gli FP misurati, ne' uno di piu' ne' uno di meno. Fino alla v8.2 erano associati solo i "punti d'ingresso del
     * package", come nei disegni del documento: le estensioni con il proprio pulsante (View room details, Edit room details, Cancel
     * reservation...) portavano {@code <<COSMIC FP>>} senza alcun functional user, e il diagramma contraddiceva la propria misura.</p>
     */
    public static boolean isAssociable(Structure s, UseCase uc) {
        return uc != null && !uc.abstractUc && !uc.fragment;
    }

    // ------------------------------------------------------------------ dimensioni degli ovali

    /** Righe di testo spezzate a {@code max} caratteri (a parola). */
    static List<String> wrap(String text, int max) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            out.add("");
            return out;
        }
        StringBuilder line = new StringBuilder();
        for (String w : text.trim().split("\\s+")) {
            if (line.length() > 0 && line.length() + 1 + w.length() > max) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(w);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    /**
     * Dimensioni dell'ovale: il rettangolo del testo (stereotipi + nome + compartimento "extension points") deve stare DENTRO l'ellisse.
     * L'ellisse di area minima che contiene un rettangolo tw x th ha assi tw*sqrt(2) e th*sqrt(2).
     *
     * @param showStereotypes false per le viste ausiliarie (gli stereotipi di misura vi sono nascosti)
     */
    static int[] useCaseSize(UseCase uc, List<String> extensionPoints, boolean master) {
        if (extensionPoints != null && !extensionPoints.isEmpty()) {
            int[] wh = compartmentSize(upperLineChars(uc, master), compartmentLines(extensionPoints));
            if (wh != null) return wh;
        }
        int maxChars = 0;
        int lines = 0;
        if (uc.isMeasurable()) {
            // v8.1 (P-8.0.3): stereotipo di classificazione + UNA riga di tagged value, "{cfp = N}" (la sola visibile sulla master view;
            // VP scrive ogni tagged value su una riga, fra graffe: run v8.0). v9.1 (P-9.1.6): lo stereotipo si vede anche sulle viste
            // ausiliarie, che cosi' distinguono un processo funzionale di un'altra area da un frammento; il valore solo sulla master view
            maxChars = Math.max(maxChars, ("<<" + MEASURE_STEREOTYPE + ">>").length());
            lines++;
            if (master) {
                maxChars = Math.max(maxChars, VISIBLE_TAG_SAMPLE.length());
                lines++;
            }
            if (uc.violation != null && !uc.violation.isBlank()) {
                maxChars = Math.max(maxChars, "<<Violation>>".length());
                lines++;
            }
        }
        for (String l : wrap(uc.name, 24)) {
            maxChars = Math.max(maxChars, l.length());
            lines++;
        }
        int separator = 0;
        if (extensionPoints != null && !extensionPoints.isEmpty()) {
            maxChars = Math.max(maxChars, "extension points".length());
            lines++;
            separator = 10;
            for (String ep : extensionPoints) {
                for (String l : wrap(ep, 30)) {
                    maxChars = Math.max(maxChars, l.length());
                    lines++;
                }
            }
        }
        double tw = maxChars * CHAR_W + 16;
        double th = lines * LINE_H + 10 + separator;
        int w = (int) Math.ceil(Math.max(170, tw * 1.42));
        int h = (int) Math.ceil(Math.max(70, th * 1.42));
        return new int[]{round10(w), round10(h)};
    }

    static int round10(int v) {
        return ((v + 9) / 10) * 10;
    }

    // ------------------------------------------------------------------ v9.2 (P-9.1.17) - ovali con il compartimento "extension points"

    /**
     * Larghezza media di un carattere del testo di VP dentro l'ovale (px). Misurata sullo screenshot del run v9.1 di System configuration,
     * in scala 1:1 con il piano: "View season configuration details: step 4" (41 caratteri) 199 px, "Remove season configuration: step 4"
     * (36) 180 px, l'intestazione in grassetto "extension points" (16) 87 px. Si arrotonda per eccesso.
     */
    static final double OVAL_CHAR_W = 5.5;
    /** Margine orizzontale complessivo fra il testo di una riga e l'ellisse (px, meta' per lato). */
    static final int OVAL_TEXT_PAD = 20;
    /** Meta' dell'altezza dei caratteri di una riga, attorno al suo centro (px): il punto della riga piu' lontano dal centro dell'ovale. */
    static final int GLYPH_HALF = 5;
    /**
     * Disposizione del compartimento su VP, misurata sul run v9.1 (System configuration, Customers management): la linea di separazione sta
     * a {@code (1 + n) * LINE_H + COMPARTMENT_BOTTOM} px dal fondo dell'ovale (n extension point, piu' la riga d'intestazione), la prima
     * riga comincia {@link #COMPARTMENT_TOP} px sotto la linea. Il compartimento e' quindi sempre a filo del fondo, dove l'ellisse e'
     * stretta: l'ultima riga e' quella che esce per prima (P-9.1.17). Le righe sopra la linea sono centrate fra il bordo alto e la linea.
     */
    static final int COMPARTMENT_BOTTOM = 13;
    static final int COMPARTMENT_TOP = 6;
    /** Rapporto massimo larghezza/altezza di un ovale con il compartimento: oltre, l'ovale diventa una striscia. */
    static final double MAX_OVAL_ASPECT = 4.0;
    /**
     * Distanza minima fra la linea del compartimento e l'altezza a cui parte la maggior parte dei collegamenti verso destra ({@link #axis}).
     * Le parentesi arrivano entro 14 px da li' ({@link #setBracketWaypoints}): piu' vicini, sembrerebbero continuare la linea (P-9.0.14).
     */
    static final int SEPARATOR_BELOW_AXIS = 30;
    /** Rapporto minimo larghezza/altezza di un ovale con il compartimento: sotto, l'ovale sembra un cerchio o sta in piedi (P-9.2.3). */
    static final double MIN_OVAL_ASPECT = 1.4;
    /** Fin dove, in frazioni dell'altezza sopra il centro, puo' salire una parentesi: piu' su partirebbe dalla cima dell'ovale. */
    static final double AXIS_TOP = 0.36;

    /**
     * P-9.2.3 - L'altezza, rispetto al centro, a cui un ovale si collega verso destra: il centro, oppure piu' su se gli extension point sono
     * tanti e la loro linea sale fin li'. Prima la linea doveva stare sempre sotto il centro, e con sette extension point l'ovale diventava alto
     * quanto largo (View customer details 360x300, View reservation details 250x330).
     */
    static double axis(Box b) {
        if (!(b instanceof UcBox) || ((UcBox) b).compartmentLines == null) return 0;
        return axis(((UcBox) b).compartmentLines.size(), b.h);
    }

    private static double axis(int compartmentLines, int h) { return Math.min(0, separatorOffset(compartmentLines, h) - SEPARATOR_BELOW_AXIS); }

    /** Lunghezza in caratteri delle righe sopra la linea del compartimento: stereotipi, nome (a capo a 24 caratteri), tagged value. */
    static int[] upperLineChars(UseCase uc, boolean master) {
        List<Integer> out = new ArrayList<>();
        if (uc.isMeasurable()) {
            out.add(("<<" + MEASURE_STEREOTYPE + ">>").length());
            if (master) out.add(VISIBLE_TAG_SAMPLE.length());
            if (uc.violation != null && !uc.violation.isBlank()) out.add("<<Violation>>".length());
        }
        for (String l : wrap(uc.name, 24)) out.add(l.length());
        int[] a = new int[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    /** Le righe del compartimento come le scrive VP: l'intestazione e un extension point per riga, senza a capo (run v9.1). */
    static List<String> compartmentLines(List<String> extensionPoints) {
        List<String> out = new ArrayList<>();
        out.add("extension points");
        for (String ep : extensionPoints) out.add(ep == null ? "" : ep.trim());
        return out;
    }

    /**
     * Le righe di testo di un ovale con il compartimento, nella disposizione di VP: per ogni riga {centro verticale rispetto al centro
     * dell'ovale, larghezza in px}. Prima le righe sopra la linea di separazione, poi quelle del compartimento.
     */
    static List<double[]> compartmentTextLines(int[] upperChars, List<String> compartment, int h) {
        List<double[]> out = new ArrayList<>();
        double half = h / 2.0;
        double sep = half - (compartment.size() * LINE_H + COMPARTMENT_BOTTOM);
        double top = (-half + sep) / 2.0 - upperChars.length * LINE_H / 2.0;
        for (int i = 0; i < upperChars.length; i++) out.add(new double[]{top + i * LINE_H + LINE_H / 2.0, upperChars[i] * OVAL_CHAR_W});
        for (int i = 0; i < compartment.size(); i++) {
            out.add(new double[]{sep + COMPARTMENT_TOP + i * LINE_H + LINE_H / 2.0, compartment.get(i).length() * OVAL_CHAR_W});
        }
        return out;
    }

    /** La posizione della linea del compartimento rispetto al centro dell'ovale (px, positiva sotto il centro). */
    static double separatorOffset(int compartmentLines, int h) {
        return h / 2.0 - (compartmentLines * LINE_H + COMPARTMENT_BOTTOM);
    }

    /** Larghezza minima dell'ovale perche' una riga stia dentro l'ellisse alta {@code h}; infinito se la riga esce in verticale. */
    static double widthForLine(double centre, double textW, int h) {
        double half = h / 2.0;
        double worst = Math.abs(centre) + GLYPH_HALF;
        if (worst >= half - 2) return Double.POSITIVE_INFINITY;
        return (textW + OVAL_TEXT_PAD) / Math.sqrt(1 - (worst / half) * (worst / half));
    }

    /**
     * v9.2 (P-9.1.17) - Dimensioni di un ovale con il compartimento "extension points". Fino alla v9.1 l'ovale circoscriveva il rettangolo del
     * testo centrato (assi x sqrt(2)) con gli extension point a capo a 30 caratteri, ma VP non li manda a capo e scrive il compartimento a
     * filo del fondo: al run v9.1 le righe "nome: step N" uscivano dall'ovale in sette diagrammi. Ora ogni riga, nella posizione in cui VP la
     * scrive, deve stare nella corda dell'ellisse a quell'altezza. Fra le dimensioni ammesse si sceglie l'area minima, con tre vincoli: sopra la
     * linea del compartimento c'e' posto per i collegamenti verso destra ({@link #axis}) e per le righe del nome; il rapporto
     * larghezza/altezza sta fra {@link #MIN_OVAL_ASPECT} e {@link #MAX_OVAL_ASPECT}. null se nessuna dimensione fino a 900 px soddisfa i vincoli (il chiamante torna alla regola del rettangolo).
     */
    static int[] compartmentSize(int[] upperChars, List<String> compartment) {
        int[] best = null;
        double bestArea = Double.MAX_VALUE;
        for (int h = 70; h <= 900; h += 10) {
            double sep = separatorOffset(compartment.size(), h);
            if (axis(compartment.size(), h) - 14 < -AXIS_TOP * h || upperChars.length * LINE_H + 4 > sep + h / 2.0) continue;
            double need = Math.max(170, MIN_OVAL_ASPECT * h);
            for (double[] line : compartmentTextLines(upperChars, compartment, h)) need = Math.max(need, widthForLine(line[0], line[1], h));
            if (Double.isInfinite(need)) continue;
            int w = round10((int) Math.ceil(need));
            if (w > MAX_OVAL_ASPECT * h) continue;
            if ((double) w * h < bestArea) {
                bestArea = (double) w * h;
                best = new int[]{w, h};
            }
        }
        return best;
    }

    /** v9.2 (P-9.1.17) - Righe del testo di un ovale con il compartimento che escono dall'ellisse nella disposizione di VP (0 = nessuna). */
    static int textOutsideOval(UcBox b) {
        if (b.compartmentLines == null || b.upperChars == null) return 0;
        int n = 0;
        for (double[] line : compartmentTextLines(b.upperChars, b.compartmentLines, b.h)) if (widthForLine(line[0], line[1], b.h) > b.w) n++;
        return n;
    }

    /** Dimensiona l'ovale di uno use case e, se ha il compartimento, ne registra il testo per {@link #textOutsideOval}. */
    static void size(UcBox b, UseCase uc, List<String> extensionPoints, boolean master) {
        int[] size = useCaseSize(uc, extensionPoints, master);
        b.w = size[0];
        b.h = size[1];
        if (extensionPoints != null && !extensionPoints.isEmpty()) {
            b.upperChars = upperLineChars(uc, master);
            b.compartmentLines = compartmentLines(extensionPoints);
        }
    }

    /** Per l'harness {@code PlanRender}: le righe del compartimento di un ovale (null se non ne ha) e la posizione della linea. */
    public static List<String> compartmentLinesOf(UcBox b) {
        return b.compartmentLines;
    }

    /** Per l'harness {@code PlanRender}: le righe di testo dell'ovale nella disposizione di VP, {centro rispetto al centro, larghezza}. */
    public static List<double[]> textLinesOf(UcBox b) {
        return b.compartmentLines == null ? null : compartmentTextLines(b.upperChars, b.compartmentLines, b.h);
    }

    public static double separatorOffsetOf(UcBox b) {
        return b.compartmentLines == null ? Double.NaN : separatorOffset(b.compartmentLines.size(), b.h);
    }

    // ------------------------------------------------------------------ pianificazione

    /**
     * Tutti i diagrammi del progetto, in ordine di documento. v9.0: prima il package diagram d'insieme, poi per ogni sottosistema il
     * diagramma dei suoi use case diretti (se ne ha) e i diagrammi delle sue aree.
     */
    public static List<Plan> planAll(CosmicJsonModel model) {
        Structure s = analyze(model);
        List<Plan> out = new ArrayList<>();
        Plan overview = planOverview(model, s);
        if (overview != null) out.add(overview);
        for (Map.Entry<String, List<FunctionalArea>> e : s.areasOf.entrySet()) {
            String sub = e.getKey();
            if (!sub.isEmpty() && hasInlineUseCases(s, sub)) out.add(planSubsystem(model, s, sub));
            for (FunctionalArea area : e.getValue()) {
                if (s.isInline(area.id)) continue;
                out.add(planArea(model, s, area));
            }
        }
        return out;
    }

    /** v9.0 - true se il package del sottosistema possiede direttamente use case (aree "inline"). */
    static boolean hasInlineUseCases(Structure s, String sub) {
        for (FunctionalArea a : s.areasOf.getOrDefault(sub, Collections.emptyList())) if (s.isInline(a.id) && !a.useCases().isEmpty()) return true;
        return false;
    }

    /** Nodo del layout (use case o package compatto). */
    private static final class Node {
        final String ref;
        final Box box;
        /** "own" (contenuto proprio), oppure l'areaId del package ausiliario che lo contiene. */
        final String group;
        int col;
        double y = Double.NaN;
        boolean placed;
        /** Spazio per la nota di condizione (0 = nessuna nota): sopra l'ovale, oppure sotto se {@code noteBelow}. */
        int noteSpace;
        /** La nota va sotto l'ovale (deciso nel layout: dal lato opposto a quello dei figli). */
        boolean noteBelow;
        /** Larghezza e altezza della nota di condizione (0 = nessuna nota). */
        int noteW, noteH;
        /** La condizione della sua estensione ({@link #conditionKey}), "" se non ne ha. */
        String condition = "";
        final List<Node> succ = new ArrayList<>();
        /** Nodi ausiliari "a monte" (es. il base, di un altro package, di cui questo nodo e' un'estensione). */
        final List<Node> auxPreds = new ArrayList<>();
        final List<Node> treeKids = new ArrayList<>();

        Node(String ref, Box box, String group) {
            this.ref = ref;
            this.box = box;
            this.group = group;
        }

        boolean own() { return "own".equals(group); }
        int above() { return noteBelow ? 0 : noteSpace; }
        int below() { return noteBelow ? noteSpace : 0; }
        int slotH() { return box.h + noteSpace; }
    }

    /**
     * Diagramma di un'area. v9.0: subject &gt; use case dell'area, e a destra (sempre nel subject) gli use case di altre aree richiamati da
     * include/extend; attori fuori. Nessuna forma di package: il rettangolo del subject "has no header or compartments" e "does not imply
     * that the subject classifier owns the contained UseCases" [OMG 18.1.4, p. 642]; la proprieta' (package dell'area) e' nel modello e nel
     * nome del diagramma, che il package possiede [OMG Annex A, p. 683]. Fino alla v8.5 il package dell'area era disegnato dentro il System,
     * mescolando le due notazioni che 18.1.4 chiede di non confondere.
     */
    static Plan planArea(CosmicJsonModel model, Structure s, FunctionalArea area) {
        Plan plan = new Plan("area:" + area.id, area.name == null || area.name.isBlank() ? area.label() : area.name.trim(), Kind.AREA, area.id);
        LinkedHashMap<String, Node> nodes = new LinkedHashMap<>();
        Set<String> own = new LinkedHashSet<>();
        for (UseCase uc : area.useCases()) own.add(uc.id);

        for (String ucId : own) {
            UseCase uc = s.useCases.get(ucId);
            UcBox b = new UcBox(ucId, false);
            size(b, uc, s.extensionPoints.get(ucId), true);
            b.compartment = hasCompartment(s, ucId);
            plan.useCases.add(b);
            nodes.put("uc:" + ucId, new Node("uc:" + ucId, b, "own"));
        }
        addRelationsAndAuxiliaries(plan, s, nodes, own, area.id);
        layoutAndBox(plan, s, nodes);
        addActors(plan, s, model, own, area);
        addNotes(plan);
        routeNotesAndAssociations(plan);
        fitSubject(plan);
        finish(plan);
        if (s.roomForBracketNote.addAll(crampedBracketNotes(plan))) return planArea(model, s, area);
        return roomiest(plan, s, () -> planArea(model, s, area));
    }

    /** Quanto si allarga al massimo un diagramma per far posto alle note (px). */
    private static final int MAX_EXTRA_GAP = 600;

    /** Un piano con dei difetti si rifa' con piu' spazio a destra, a passi, finche' non ne ha: resta il primo dei migliori. */
    private static Plan roomiest(Plan plan, Structure s, java.util.function.Supplier<Plan> again) {
        if (s.extraGap > 0) return plan;                         // e' uno dei tentativi
        Plan best = plan;
        int defects = check(plan).total();
        try {
            for (int gap = 150; gap <= MAX_EXTRA_GAP && defects > 0; gap += 150) {
                s.extraGap = gap;
                Plan p = again.get();
                int d = check(p).total();
                if (d < defects) {
                    best = p;
                    defects = d;
                }
            }
        } finally {
            s.extraGap = 0;
        }
        return best;
    }

    /**
     * v9.1 - Le estensioni la cui nota di parentesi e' attraversata da una linea o ha l'ancora che incrocia qualcosa: al secondo tentativo il
     * layout lascia loro lo spazio di una nota (Hotel stay: la nota di Checkout, fra la parentesi verso Calculate total bill e la linea verso
     * View reservation details, non aveva posto). L'insieme cresce soltanto, quindi i tentativi sono finiti.
     */
    private static Set<String> crampedBracketNotes(Plan plan) {
        Set<String> out = new LinkedHashSet<>();
        for (NoteBox nb : plan.notes) {
            if (nb.link == null || !isBracket(plan, nb.link)) continue;
            if (crossedByAnyLink(plan, nb) || coversLabel(plan, nb) || !anchorCrossings(plan, nb).isEmpty()) out.add(nb.link.from);
        }
        return out;
    }

    /**
     * Diagramma di sottosistema. v9.0: solo gli use case posseduti direttamente dal package del sottosistema (aree "inline": titolo 2 che e'
     * esso stesso uno use case, es. Telephone bill, Checkout in Hotel stay), con la stessa notazione dei diagrammi di area.
     * <p>Fino alla v8.5 il diagramma di sottosistema mostrava anche i package delle aree DENTRO il System, con i loro use case d'ingresso
     * associati agli attori (v8.4, P-8.4.1): era la "vista d'insieme" nata per sostituire il collegamento attore - package dei disegni del
     * documento. Lo standard non definisce un package dentro il rettangolo del subject [OMG 18.1.4, p. 641-642]; la struttura dei package
     * e' ora nel package diagram d'insieme ({@link #planOverview}) e chi usa quale area si vede nei diagrammi di area.</p>
     */
    static Plan planSubsystem(CosmicJsonModel model, Structure s, String sub) {
        Plan plan = new Plan("sub:" + sub, subsystemDisplayName(sub), Kind.SUBSYSTEM, sub);
        LinkedHashMap<String, Node> nodes = new LinkedHashMap<>();
        Set<String> own = new LinkedHashSet<>();
        for (FunctionalArea a : s.areasOf.get(sub)) {
            if (!s.isInline(a.id)) continue;
            for (UseCase uc : a.useCases()) {
                own.add(uc.id);
                UcBox b = new UcBox(uc.id, false);
                size(b, uc, s.extensionPoints.get(uc.id), true);
                b.compartment = hasCompartment(s, uc.id);
                plan.useCases.add(b);
                nodes.put("uc:" + uc.id, new Node("uc:" + uc.id, b, "own"));
            }
        }
        addRelationsAndAuxiliaries(plan, s, nodes, own, null);
        layoutAndBox(plan, s, nodes);
        addSubsystemActors(plan, s, model, sub, own, Collections.emptySet());
        addNotes(plan);
        routeNotesAndAssociations(plan);
        fitSubject(plan);
        finish(plan);
        if (s.roomForBracketNote.addAll(crampedBracketNotes(plan))) return planSubsystem(model, s, sub);
        return roomiest(plan, s, () -> planSubsystem(model, s, sub));
    }

    /** v9.0 - Package diagram d'insieme: vedi {@link PackageDiagramPlanner}. */
    static Plan planOverview(CosmicJsonModel model, Structure s) {
        return PackageDiagramPlanner.plan(model, s);
    }

    static String areaName(FunctionalArea a) {
        return a.name == null || a.name.isBlank() ? a.label() : a.name.trim();
    }

    /**
     * Relazioni da disegnare: quelle "di casa" in questo diagramma (chi include / chi estende / il padre e' proprio) e quelle fra due use case
     * propri. L'altro estremo, se di un altro package, diventa una vista ausiliaria dentro la forma del SUO package.
     */
    private static void addRelationsAndAuxiliaries(Plan plan, Structure s, Map<String, Node> nodes, Set<String> own, String areaId) {
        for (Rel rel : s.relations) {
            boolean upOwn = own.contains(rel.upstream);
            boolean downOwn = own.contains(rel.downstream);
            if (!(own.contains(rel.home) || (upOwn && downOwn))) continue;
            for (String end : new String[]{rel.upstream, rel.downstream}) {
                if (own.contains(end) || nodes.containsKey("uc:" + end)) continue;
                UseCase uc = s.useCases.get(end);
                String group = s.groupOf(end);
                UcBox b = new UcBox(end, true);                    // v9.0: nel subject, senza la forma del suo package
                // v9.1 (P-9.1.8) - vista ausiliaria senza il compartimento "extension points", che e' facoltativo ("ExtensionPoints may be
                // listed in a compartment", OMG 18.1.4, p. 642): al run v9.0 "View customer details" mostrava i suoi sei extension point
                // anche in Book a room, Hotel stay e Charge for services, dove nessuno di essi riguarda il diagramma
                int[] size = useCaseSize(uc, null, false);
                b.w = size[0];
                b.h = size[1];
                b.compartment = false;
                plan.useCases.add(b);
                nodes.put("uc:" + end, new Node("uc:" + end, b, group));
            }
            Node up = nodes.get("uc:" + rel.upstream);
            Node down = nodes.get("uc:" + rel.downstream);
            if (!up.succ.contains(down)) up.succ.add(down);
            if (!up.own() && down.own() && !down.auxPreds.contains(up)) down.auxPreds.add(up);
            Link link;
            switch (rel.kind) {
                case INCLUDE: link = new Link(LinkKind.INCLUDE, "uc:" + rel.upstream, "uc:" + rel.downstream); break;
                case EXTEND: link = new Link(LinkKind.EXTEND, "uc:" + rel.downstream, "uc:" + rel.upstream); break;
                default: link = new Link(LinkKind.UC_GENERALIZATION, "uc:" + rel.downstream, "uc:" + rel.upstream); break;
            }
            if (rel.kind == LinkKind.EXTEND) {
                link.condition = extendCondition(s.useCases.get(rel.downstream), s.useCases.get(rel.upstream), s);
                link.extensionPoint = extensionPointLabel(s.useCases.get(rel.downstream).name);
                link.conflict = conflictText(s, rel);
                down.condition = conditionKey(link);
                if (link.condition != null && down.own()) {          // per la sola nota di incoerenza basta il posto che c'e' (P-9.1.7)
                    down.noteH = noteHeight(noteText(link));
                    down.noteSpace = NOTE_GAP + down.noteH;
                    down.noteW = noteWidth(noteText(link));
                }
            }
            plan.links.add(link);
        }
    }

    /**
     * v8.3 - Condizione di un {@code <<extend>>}: il vincolo di STATO che la Entry Condition dell'estensione aggiunge alla clausola sul flusso
     * del base, riportato con le parole del documento (es. "The given reservation status must be "Reserved""). In UML 2.5.1 (par. 18.1.3)
     * {@code Extend.condition} e' il vincolo valutato quando il base raggiunge l'extension point; chi avvia l'estensione lo dice invece
     * l'associazione. Si scartano le clausole che citano un altro use case (sono relazioni, non stato). null se non resta nulla.
     * <p>v9.0 - Fonte verificata sul PDF: "condition … References the condition that must hold when the first ExtensionPoint is reached for
     * the extension to take place" [OMG 18.2.2.4, p. 647]; il testo e' quello della Entry Condition del [Doc].</p>
     * <p>Fino alla v8.2 la condizione era "{actor X}" quando gli attori dell'estensione erano un sottoinsieme di quelli del base, come nel
     * disegno di Reservation management del documento: non e' una condizione sullo stato del base.</p>
     */
    static String extendCondition(UseCase extension, UseCase base, Structure s) {
        boolean loginKnown = base != null && base.entryCondition != null && LOGGED_IN.matcher(base.entryCondition).find();
        return extension == null ? null : stateCondition(extension.entryCondition, s == null ? Collections.emptySet() : s.useCases.keySet(), loginKnown);
    }

    static String stateCondition(String entryCondition, Collection<String> ids) { return stateCondition(entryCondition, ids, false); }

    /**
     * v8.3 - Clausole di stato di una Entry Condition (separate da "AND", maiuscolo come nel documento), senza riferimenti a use case.
     * <p>v10.1.8 - Un'alternativa ("OR") non si puo' accorciare: senza una delle sue parti direbbe un'altra cosa, e tolta del tutto renderebbe
     * l'extend incondizionato [OMG 18.2.2.4, p. 647]. Cade solo se ogni parte cita uno use case, altrimenti resta intera.</p>
     *
     * @param ids gli id degli use case del documento: "TCT: US2.001" cita uno use case quanto "UC-PRE-07" (P-10.0.5, K01720 e K01726). Una
     *            clausola che ne cita uno perde solo la frase, o la parte prima o dopo "and", che lo cita
     * @param loginKnown il caso base chiede gia' che l'attore sia collegato: ripeterlo sull'estensione non aggiunge niente
     */
    static String stateCondition(String entryCondition, Collection<String> ids, boolean loginKnown) {
        if (entryCondition == null || entryCondition.isBlank()) return null;
        java.util.function.Predicate<String> cites = t -> UC_REFERENCE.matcher(t).find() || ids.stream().anyMatch(id -> citesId(t, id));
        java.util.function.Predicate<String> said = t -> cites.test(t) || loginKnown && LOGGED_IN.matcher(t).find();
        String text = entryCondition.replaceAll("[\\s\\u00a0]+", " ").trim();
        List<String> kept = new ArrayList<>();
        if (text.contains(" OR ")) {
            if (!Arrays.stream(text.split("\\s+(?:AND|OR)\\s+")).allMatch(said)) keepState(text, kept);
            return kept.isEmpty() ? null : kept.get(0);
        }
        for (String clause : text.split("\\s+AND\\s+")) {
            if (!said.test(clause)) {
                keepState(clause, kept);
                continue;
            }
            for (String sentence : clause.split("(?<=[.;])\\s+(?=\\p{Lu})")) {
                if (!said.test(sentence)) keepState(sentence, kept);
                else for (String part : sentence.split(",?\\s+and\\s+")) if (!Arrays.stream(part.split(",?\\s+or\\s+")).allMatch(said)) keepState(part, kept);
            }
        }
        return kept.isEmpty() ? null : String.join(" and ", kept);
    }

    private static void keepState(String clause, List<String> kept) {
        String c = clause.trim().replaceAll("[\\s.;]+$", "");
        if (!c.isEmpty()) kept.add(c);
    }

    /** L'id scritto nel testo, da solo: "US2.001" non e' dentro "US2.0011". Un id senza cifre potrebbe essere una parola qualunque. */
    private static boolean citesId(String text, String id) {
        if (id == null || !id.matches(".*\\d.*")) return false;
        return java.util.regex.Pattern.compile("(?i)(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(id.trim()) + "(?![\\p{L}\\p{N}]|\\.\\d)").matcher(text).find();
    }

    private static final java.util.regex.Pattern UC_REFERENCE = java.util.regex.Pattern.compile("(?i)\\bUC\\s*[-_]?\\s*[A-Za-z]+");
    private static final java.util.regex.Pattern LOGGED_IN = java.util.regex.Pattern.compile("(?i)\\bis\\s+logged\\s+in\\b");

    /** Nomi degli attori dichiarati dello use case (primario + co-attori). */
    static List<String> actorNames(UseCase uc, Structure s) {
        List<String> out = new ArrayList<>();
        if (uc == null) return out;
        FunctionalArea area = uc.areaId == null ? null : s.area(uc.areaId);
        List<String> ids = new ArrayList<>();
        if (uc.primaryActorId != null) ids.add(uc.primaryActorId);
        ids.addAll(uc.coActorIds);
        for (String id : ids) {
            Actor a = area == null ? null : area.findActor(id);
            if (a != null && a.name != null && !out.contains(a.name)) out.add(a.name);
        }
        return out;
    }

    // ------------------------------------------------------------------ layout ad albero orizzontale

    private static final class Cursor {
        double y;
        Collection<Node> all = Collections.emptyList();
        final Map<Integer, Double> colBottom = new HashMap<>();
    }

    private static void layoutAndBox(Plan plan, Structure s, LinkedHashMap<String, Node> nodes) {
        // ---- colonne dei nodi propri: cammino piu' lungo fra nodi propri ----
        List<Node> ownNodes = new ArrayList<>();
        for (Node n : nodes.values()) if (n.own()) ownNodes.add(n);
        Map<Node, Integer> indeg = new HashMap<>();
        for (Node n : ownNodes) indeg.put(n, 0);
        for (Node n : ownNodes) for (Node m : n.succ) if (m.own()) indeg.merge(m, 1, Integer::sum);
        for (Node n : ownNodes) n.col = 0;
        // v8.4 (P-8.3.1) - gli use case propri associati a un attore (gli FP) stanno TUTTI nella colonna 0, allineati a sinistra: ogni
        // associazione e' un segmento dall'attore al bordo sinistro dell'ovale e non puo' attraversarne un altro, qualunque sia la pendenza
        Set<Node> pinned = pinnedNodes(s, ownNodes);
        for (Link l : plan.links) {
            Node a = nodes.get(l.from);
            Node b = nodes.get(l.to);
            if (l.kind == LinkKind.EXTEND && a != null && b != null && pinned.contains(a) && pinned.contains(b)
                    && !s.roomForBracketNote.contains(a.ref)) {
                a.noteSpace = 0;
                a.noteW = 0;
            }
        }
        // rilassamento (grafo piccolo; i cicli sono limitati dal numero di nodi)
        for (int iter = 0; iter < ownNodes.size(); iter++) {
            boolean changed = false;
            for (Node n : ownNodes) {
                for (Node m : n.succ) {
                    if (m.own() && !pinned.contains(m) && m.col < n.col + 1 && n.col + 1 < ownNodes.size()) {
                        m.col = n.col + 1;
                        changed = true;
                    }
                }
            }
            if (!changed) break;
        }
        // ---- righe: albero orizzontale, i nodi ausiliari nella fascia del nodo che li usa ----
        Cursor cur = new Cursor();
        cur.all = nodes.values();
        List<Node> roots = new ArrayList<>();
        for (Node n : ownNodes) if (indeg.get(n) == 0) roots.add(n);
        if (!pinned.isEmpty()) {
            // v8.4 - ogni nodo della colonna 0 ha la SUA fascia (frammenti e ausiliari a destra, nella fascia), in ordine di visita in profondita'
            // delle relazioni fra nodi della colonna: l'estensione segue il suo base e la parentesi che li unisce resta corta
            for (Node p : pinned) p.placed = true;
            for (Node p : pinnedOrder(pinned, ownNodes)) {
                p.placed = false;
                placeSubtree(p, cur);
            }
        }
        for (Node r : clusterByAuxiliary(roots)) if (!r.placed) placeSubtree(r, cur);
        if (!pinned.isEmpty()) centreSharedAuxiliaries(nodes.values(), pinned);
        for (Node n : ownNodes) if (!n.placed) placeSubtree(n, cur);
        for (Node n : nodes.values()) {
            if (!n.placed) {                                    // ausiliario non raggiunto (non dovrebbe accadere): in coda
                n.placed = true;
                n.y = cur.y;
                cur.y += n.slotH() + GAP_Y;
            }
        }
        separateMarginalOverlaps(nodes.values());
        // ---- gruppi ausiliari: un riquadro per package, impilati senza sovrapposizioni ----
        Map<String, List<Node>> auxGroups = new LinkedHashMap<>();
        for (Node n : nodes.values()) if (!n.own()) auxGroups.computeIfAbsent(n.group, k -> new ArrayList<>()).add(n);
        // ---- coordinate x ----
        int maxCol = 0;
        for (Node n : ownNodes) maxCol = Math.max(maxCol, n.col);
        int[] colW = new int[maxCol + 1];
        for (Node n : ownNodes) colW[n.col] = Math.max(colW[n.col], n.box.w);
        // v8.1 (P-7.5.3) - fra la colonna c e la c+1, se la c+1 ha estensioni con una nota di condizione, lo spazio si allarga perche' la nota
        // possa stare vicino al punto medio del connettore (dove si aggancia l'ancora, run v8.0).
        // v8.2 (P-8.1.4) - non dell'intera nota: il punto medio sta gia' a GAP_X / 2 da ciascuna colonna, quindi basta la parte di nota che
        // eccede meta' dello spazio. Misurato sui 17 piani di Albergate: 0 difetti come prima, ristorante largo 1433 px invece di 1856
        // (allargando di 0 l'ancora di Remove food from meal torna ad attraversare UC-RIS-01.5).
        int[] noteW = new int[maxCol + 1];
        for (Node n : ownNodes) noteW[n.col] = Math.max(noteW[n.col], n.noteW);
        Set<Link> wide = new HashSet<>();
        Map<Link, Integer> brackets = bracketChannels(plan, pinned, nodes, wide);
        // un'etichetta tagliata dal canale di un'altra parentesi: quel canale si allontana (l'insieme cresce soltanto)
        for (boolean grew = true; grew; ) {
            grew = false;
            for (Node n : nodes.values()) n.box.y = (int) Math.round(n.y);
            setBracketWaypoints(plan, brackets, colW[0]);
            for (Link l : brackets.keySet()) for (Link o : linesOnLabel(plan, l)) if (brackets.containsKey(o)) grew |= wide.add(l);
            if (grew) brackets = bracketChannels(plan, pinned, nodes, wide);
        }
        int bracketRoom = bracketRoom(plan, brackets);
        int x = 0;
        int[] colX = new int[maxCol + 1];
        for (int c = 0; c <= maxCol; c++) {
            colX[c] = x;
            x += colW[c] + (c < maxCol ? GAP_X + (noteW[c + 1] > 0 ? Math.max(0, noteW[c + 1] - GAP_X / 2) : 0) : 0);
            if (c == 0) x += bracketRoom;
            if (c == 0 && maxCol > 0) x = Math.max(x, labelClearX(plan, nodes, brackets, colW[0], 1));
        }
        for (Node n : ownNodes) n.box.x = colX[n.col];
        for (Node n : nodes.values()) n.box.y = (int) Math.round(n.y);
        setBracketWaypoints(plan, brackets, colW[0]);
        separateBracketLabels(plan, nodes.values(), brackets, colW[0]);
        int ownRight = x;
        int ownLeft = 0;
        // contenuto proprio: colonne, spazio delle note e delle parentesi; il subject lo avvolge
        List<Box> ownContent = new ArrayList<>();
        for (Node n : ownNodes) {
            ownContent.add(n.box);
            if (n.noteW > 0) {                                  // spazio riservato alla nota (tutte le posizioni candidate)
                Box r = new Box();
                int[][] cands = noteCandidates(n.box, n.noteW);
                r.x = Integer.MAX_VALUE;
                int right = Integer.MIN_VALUE;
                for (int[] c : cands) {
                    r.x = Math.min(r.x, c[0]);
                    right = Math.max(right, c[0] + n.noteW);
                }
                r.y = n.noteBelow ? n.box.bottom() : n.box.y - n.noteSpace;
                if (n.box instanceof UcBox) ((UcBox) n.box).noteBelow = n.noteBelow;
                r.w = right - r.x;
                r.h = NOTE_GAP + n.noteH;
                ownContent.add(r);
            }
        }
        Box bracketBox = bracketExtent(plan, brackets);
        if (bracketBox != null) ownContent.add(bracketBox);
        // v8.2 (P-8.1.2) - si parte dal bordo destro REALE del contenuto proprio, che comprende lo spazio riservato alle note (una nota puo'
        // stare a destra dell'ovale, oltre ownRight)
        int ownExtent = ownContent.isEmpty() ? ownRight : Math.max(ownRight, union(ownContent).right());
        // v9.0 - gli use case di altre aree: una colonna a destra, raggruppati per area (gruppi distanziati), senza la forma del loro package
        int otherX = ownExtent + GROUP_GAP + s.extraGap;
        // v9.2 - un collegamento dritto da un ovale della colonna 0 a uno di destra ha l'etichetta a meta': deve cadere oltre le etichette
        // delle parentesi anche se parte da un ovale piu' stretto della colonna (bracketRoom conta dal bordo dell'ovale piu' largo). Con gli
        // ovali del compartimento piu' larghi, in Customers management l'include di Insert a new customer (240 px, colonna larga 410) finiva
        // sull'etichetta della sua parentesi
        otherX = Math.max(otherX, labelClearX(plan, nodes, brackets, colW[0], -1));
        List<List<Node>> others = new ArrayList<>(auxGroups.values());
        others.sort(Comparator.comparingDouble(g -> minY(g)));
        double prevBottom = Double.NEGATIVE_INFINITY;
        for (List<Node> g : others) {
            g.sort(Comparator.comparingDouble(n -> n.y));
            double top = minY(g);
            double needTop = prevBottom + 2 * BOX_GAP;
            if (top < needTop) shiftNodes(g, needTop - top);
            packVertically(g, false);
            for (Node n : g) n.box.x = otherX;
            prevBottom = maxBottom(g);
        }
        for (Node n : nodes.values()) n.box.y = (int) Math.round(n.y);
        separateLanes(plan, brackets, colW[0]);
        // ---- subject (System): tutti gli use case, lo spazio delle note e delle parentesi ----
        List<Box> all = new ArrayList<>(ownContent);
        for (UcBox u : plan.useCases) all.add(u);
        for (NoteBox nb : plan.notes) all.add(nb);
        Box c = union(all);
        plan.system.x = Math.min(c.x, ownLeft) - SYS_PAD - SUBJECT_LEFT_PAD;
        plan.system.y = c.y - SYS_PAD - SYS_HEADER;
        plan.system.w = Math.max(c.right(), ownRight) + SYS_PAD - plan.system.x;   // ownRight comprende lo spazio delle note delle parentesi
        plan.system.h = c.h + 2 * SYS_PAD + SYS_HEADER;
    }

    /**
     * Ordine delle radici: quello del documento, ma le radici che usano lo STESSO use case ausiliario sono messe una dopo l'altra (le loro
     * linee verso l'ausiliario restano vicine e non incrociano quelle delle altre radici).
     */
    private static List<Node> clusterByAuxiliary(List<Node> roots) {
        List<Node> out = new ArrayList<>();
        Set<Node> done = new HashSet<>();
        for (Node r : roots) {
            if (!done.add(r)) continue;
            out.add(r);
            Set<Node> mine = auxNeighbours(r);
            if (mine.isEmpty()) continue;
            for (Node other : roots) {
                if (done.contains(other)) continue;
                Set<Node> theirs = auxNeighbours(other);
                theirs.retainAll(mine);
                if (!theirs.isEmpty()) {
                    done.add(other);
                    out.add(other);
                }
            }
        }
        return out;
    }

    private static Set<Node> auxNeighbours(Node n) {
        Set<Node> out = new LinkedHashSet<>();
        for (Node m : n.succ) if (!m.own()) out.add(m);
        out.addAll(n.auxPreds);
        return out;
    }

    /** true se l'ausiliario e' usato anche da un altro nodo proprio non ancora collocato. */
    private static boolean sharedLater(Node aux, Node user, Collection<Node> all) {
        for (Node o : all) {
            if (o == user || !o.own() || o.placed) continue;
            if (o.succ.contains(aux) || o.auxPreds.contains(aux)) return true;
        }
        return false;
    }

    private static boolean usedBy(Node aux, List<Node> kids) {
        for (Node k : kids) if (k.succ.contains(aux) || k.auxPreds.contains(aux)) return true;
        return false;
    }

    /** Colloca il sotto-albero di {@code n}: foglie una sotto l'altra, il padre centrato sui figli (o sulla fascia dei suoi ausiliari). */
    private static void placeSubtree(Node n, Cursor cur) {
        n.placed = true;
        List<Node> ownKids = new ArrayList<>();
        List<Node> auxKids = new ArrayList<>();
        for (Node m : n.succ) {
            if (m.placed) continue;
            m.placed = true;
            if (m.own()) ownKids.add(m);
            else auxKids.add(m);
        }
        for (Node m : n.auxPreds) {                       // il base di un altro package sta nella fascia dell'estensione che lo usa
            if (m.placed) continue;
            m.placed = true;
            auxKids.add(m);
        }
        n.treeKids.addAll(ownKids);
        n.treeKids.addAll(auxKids);
        if (ownKids.isEmpty() && auxKids.isEmpty()) {
            n.y = cur.y + n.above();
            cur.y = n.y + n.box.h + n.below() + GAP_Y;
            bump(cur, n);
            return;
        }
        // figli propri: meta' sopra, la fascia degli ausiliari al centro, meta' sotto. Le linee verso gli ausiliari (a destra) corrono cosi'
        // in una fascia che non contiene altri ovali propri.
        // se un ausiliario serve anche a un nodo proprio collocato DOPO, la sua fascia va in fondo (nessun ovale fra la fascia e quel nodo)
        boolean shared = false;
        for (Node a : auxKids) if (sharedLater(a, n, cur.all)) shared = true;
        int upper = auxKids.isEmpty() || shared ? ownKids.size() : ownKids.size() / 2;
        if (n.noteSpace > 0) {
            // la nota sta dal lato OPPOSTO ai figli, cosi' nessuna linea la attraversa: figli tutti sotto e nota sopra, oppure (ausiliario
            // condiviso con un nodo successivo: la sua fascia va in fondo) figli tutti sopra e nota sotto
            if (!auxKids.isEmpty() && shared) {
                upper = ownKids.size();
                n.noteBelow = true;
            } else {
                upper = 0;
                n.noteBelow = false;
            }
        }
        for (int i = 0; i < upper; i++) placeSubtree(ownKids.get(i), cur);
        // P-10.1.18 - l'ausiliario che serve anche a un figlio sta dalla parte di quel figlio, cosi' la sua linea non attraversa le altre
        final List<Node> above = ownKids.subList(0, upper), below = ownKids.subList(upper, ownKids.size());
        auxKids.sort(Comparator.comparingInt(x -> (usedBy(x, below) ? 1 : 0) - (usedBy(x, above) ? 1 : 0)));
        double bandTop = Double.NaN;
        double bandBottom = Double.NaN;
        if (n.above() > 0 && !auxKids.isEmpty()) cur.y += n.above();   // la nota sta sopra la fascia degli ausiliari
        for (Node a : auxKids) {
            a.y = cur.y;
            if (Double.isNaN(bandTop)) bandTop = a.y + a.box.h / 2.0;
            bandBottom = a.y + a.box.h / 2.0;
            cur.y += a.slotH() + GAP_Y;
        }
        for (int i = upper; i < ownKids.size(); i++) placeSubtree(ownKids.get(i), cur);
        double centre;
        if (!auxKids.isEmpty()) {
            centre = (bandTop + bandBottom) / 2.0;
        } else if (n.noteSpace > 0) {
            centre = centreY(ownKids.get(0));               // allineato al primo figlio: le linee vanno solo a destra / in basso
        } else {
            Node first = ownKids.get(0);
            Node last = ownKids.get(ownKids.size() - 1);
            centre = (centreY(first) + centreY(last)) / 2.0;
        }
        n.y = centre - n.box.h / 2.0 - axis(n.box);
        double minTop = cur.colBottom.containsKey(n.col) ? cur.colBottom.get(n.col) + GAP_Y : Double.NEGATIVE_INFINITY;
        if (n.y - n.above() < minTop) {
            double d = minTop - (n.y - n.above());
            n.y += d;
            for (Node k : n.treeKids) shiftSubtree(k, d, cur);
            cur.y += d;
        }
        if (n.y + n.box.h + n.below() + GAP_Y > cur.y) cur.y = n.y + n.box.h + n.below() + GAP_Y;
        bump(cur, n);
    }

    /** v8.0 (P-7.5.2) - Sovrapposizione verticale minima, in frazione dell'altezza minore, fra due ovali collegati che non sono disgiunti. */
    static final double MIN_LINKED_OVERLAP = 0.5;
    /** v8.0 (P-7.5.2) - Distanza verticale con cui si separano due ovali collegati che si sovrapponevano solo marginalmente. */
    static final int MARGINAL_SEPARATION = 20;

    /**
     * v8.0 (P-7.5.2) - Due ovali collegati da un connettore, in colonne diverse, devono sovrapporsi in verticale per almeno meta' dell'altezza
     * minore oppure essere disgiunti. Nel run v7.5 ("Commissioned rooms management") Edit Agency details (y 214-284) e Remove commissioned
     * room (y 442-512) toccavano View Agency details (y 283-443) per 1 px: VP ha tracciato le frecce orizzontali in quella fascia, dove la
     * retta incontra il rettangolo della forma ma non l'ellisse, e le punte finivano nel vuoto (gia' nella v7.4). Regola generale: se la
     * sovrapposizione e' marginale, tutto cio' che sta sotto (dall'inizio dell'ovale piu' basso in giu') scende quanto basta a rendere i due
     * ovali disgiunti. Uno spostamento rigido di tutto cio' che sta sotto non crea sovrapposizioni nuove.
     */
    private static void separateMarginalOverlaps(Collection<Node> nodes) {
        for (int iter = 0; iter < 12; iter++) {
            Node upper = null;
            Node lower = null;
            double need = 0;
            for (Node n : nodes) {
                if (!(n.box instanceof UcBox) || Double.isNaN(n.y)) continue;
                List<Node> linked = new ArrayList<>(n.succ);
                linked.addAll(n.auxPreds);
                for (Node m : linked) {
                    if (!(m.box instanceof UcBox) || Double.isNaN(m.y) || (m.own() && n.own() && m.col == n.col)) continue;
                    double top = Math.max(n.y, m.y);
                    double bottom = Math.min(n.y + n.box.h, m.y + m.box.h);
                    double ov = bottom - top;
                    double min = Math.min(n.box.h, m.box.h);
                    if (ov > 0 && ov < MIN_LINKED_OVERLAP * min) {
                        upper = n.y <= m.y ? n : m;
                        lower = upper == n ? m : n;
                        need = ov + MARGINAL_SEPARATION;
                        break;
                    }
                }
                if (lower != null) break;
            }
            if (lower == null) return;
            double cut = lower.y - lower.above();
            // lo spazio della nota sopra l'ovale basso puo' arrivare piu' su di quello alto: si taglia allora all'ovale, o scenderebbero tutti e due
            boolean both = upper.y - upper.above() >= cut - 0.5;
            for (Node k : nodes) if (!Double.isNaN(k.y) && (both ? k.y >= lower.y - 0.5 : k.y - k.above() >= cut - 0.5)) k.y += need;
        }
    }

    private static void bump(Cursor cur, Node n) {
        if (!n.own()) return;
        double bottom = n.y + n.box.h + n.below();
        cur.colBottom.merge(n.col, bottom, Math::max);
    }

    private static void shiftSubtree(Node n, double d, Cursor cur) {
        n.y += d;
        bump(cur, n);
        for (Node k : n.treeKids) shiftSubtree(k, d, cur);
    }

    /** Nessuna sovrapposizione verticale fra i nodi (gia' ordinati per y). */
    private static void packVertically(List<Node> g, boolean sort) {
        if (sort) g.sort(Comparator.comparingDouble(n -> n.y));
        double prev = Double.NEGATIVE_INFINITY;
        for (Node n : g) {
            if (n.y < prev + GAP_Y) n.y = prev + GAP_Y;
            prev = n.y + n.slotH();
        }
    }

    private static void shiftNodes(List<Node> g, double d) {
        for (Node n : g) n.y += d;
    }

    private static double minY(List<Node> g) {
        double m = Double.POSITIVE_INFINITY;
        for (Node n : g) m = Math.min(m, n.y);
        return m;
    }

    private static double maxBottom(List<Node> g) {
        double m = Double.NEGATIVE_INFINITY;
        for (Node n : g) m = Math.max(m, n.y + n.slotH());
        return m;
    }

    static Box union(List<? extends Box> boxes) {
        Box u = new Box();
        if (boxes.isEmpty()) {
            u.w = 200;
            u.h = 100;
            return u;
        }
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE;
        for (Box b : boxes) {
            x0 = Math.min(x0, b.x);
            y0 = Math.min(y0, b.y);
            x1 = Math.max(x1, b.right());
            y1 = Math.max(y1, b.bottom());
        }
        u.x = x0;
        u.y = y0;
        u.w = x1 - x0;
        u.h = y1 - y0;
        return u;
    }

    // ------------------------------------------------------------------ attori

    /**
     * Attori di un diagramma di area: associati agli use case propri che sono FP ({@link #isAssociable}), i loro antenati e i figli coinvolti
     * nell'area. Nessun collegamento attore - package: "An Actor can only have Associations to UseCases, Components, and Classes"
     * [OMG 18.2.1.4, p. 647] e un Package non e' nessuno dei tre [OMG 12.2.3.1, p. 241].
     */
    private static void addActors(Plan plan, Structure s, CosmicJsonModel model, Set<String> own, FunctionalArea area) {
        Map<String, Actor> shown = new LinkedHashMap<>();
        Map<String, List<String>> targets = new LinkedHashMap<>();
        for (String ucId : own) {
            UseCase uc = s.useCases.get(ucId);
            if (!isAssociable(s, uc)) continue;
            for (Actor a : declaredActors(uc, area)) {
                String key = CosmicJsonModel.actorNameKey(a.name);
                shown.putIfAbsent(key, a);
                targets.computeIfAbsent(key, k -> new ArrayList<>()).add("uc:" + ucId);
            }
        }
        Map<String, Actor> linked = new LinkedHashMap<>(shown);
        // antenati (sempre) e figli coinvolti nell'area
        for (Actor a : new ArrayList<>(linked.values())) {
            Actor inArea = area.findActorByName(a.name);
            if (inArea == null) continue;
            for (Actor anc : area.ancestorsOf(inArea)) shown.putIfAbsent(CosmicJsonModel.actorNameKey(anc.name), anc);
        }
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Actor a : new ArrayList<>(shown.values())) {
                Actor inArea = area.findActorByName(a.name);
                if (inArea == null) continue;
                for (Actor child : area.childrenOf(inArea)) {
                    if (shown.putIfAbsent(CosmicJsonModel.actorNameKey(child.name), child) == null) grew = true;
                }
            }
        }
        Map<String, List<String>> parents = new LinkedHashMap<>();
        for (Actor a : shown.values()) {
            Actor inArea = area.findActorByName(a.name);
            List<String> ps = new ArrayList<>();
            if (inArea != null) {
                for (Actor p : area.parentsOf(inArea)) {
                    String pk = CosmicJsonModel.actorNameKey(p.name);
                    if (shown.containsKey(pk)) ps.add(pk);
                }
            }
            parents.put(CosmicJsonModel.actorNameKey(a.name), ps);
        }
        placeActors(plan, shown, targets, parents);
    }

    /**
     * Attori di un diagramma di sottosistema: quelli associati agli use case che stanno direttamente nel sottosistema e, v8.4, agli use case
     * d'ingresso mostrati dentro i package delle aree (sempre FP). Nessun collegamento attore - package (vedi {@link #addActors}).
     */
    private static void addSubsystemActors(Plan plan, Structure s, CosmicJsonModel model, String sub, Set<String> own, Set<String> entries) {
        Map<String, Actor> shown = new LinkedHashMap<>();
        Map<String, List<String>> targets = new LinkedHashMap<>();
        Map<String, FunctionalArea> homeOf = new HashMap<>();
        List<String> associated = new ArrayList<>(own);
        associated.addAll(entries);
        for (String ucId : associated) {
            UseCase uc = s.useCases.get(ucId);
            if (!isAssociable(s, uc)) continue;
            FunctionalArea a = s.area(uc.areaId);
            for (Actor actor : declaredActors(uc, a)) {
                String key = CosmicJsonModel.actorNameKey(actor.name);
                shown.putIfAbsent(key, actor);
                homeOf.putIfAbsent(key, a);
                targets.computeIfAbsent(key, k -> new ArrayList<>()).add("uc:" + ucId);
            }
        }
        // solo gli antenati (la vista d'insieme non mostra le specializzazioni)
        Map<String, List<String>> parents = new LinkedHashMap<>();
        for (Actor a : new ArrayList<>(shown.values())) {
            FunctionalArea area = homeOf.get(CosmicJsonModel.actorNameKey(a.name));
            Actor inArea = area == null ? null : area.findActorByName(a.name);
            if (inArea == null) continue;
            for (Actor anc : area.ancestorsOf(inArea)) {
                String k = CosmicJsonModel.actorNameKey(anc.name);
                shown.putIfAbsent(k, anc);
                homeOf.putIfAbsent(k, area);
            }
        }
        for (Actor a : shown.values()) {
            String key = CosmicJsonModel.actorNameKey(a.name);
            FunctionalArea area = homeOf.get(key);
            Actor inArea = area == null ? null : area.findActorByName(a.name);
            List<String> ps = new ArrayList<>();
            if (inArea != null) {
                for (Actor p : area.parentsOf(inArea)) {
                    String pk = CosmicJsonModel.actorNameKey(p.name);
                    if (shown.containsKey(pk)) ps.add(pk);
                }
            }
            parents.put(key, ps);
        }
        placeActors(plan, shown, targets, parents);
    }

    /** Attori dichiarati dello use case, risolti nell'area dello use case. */
    private static List<Actor> declaredActors(UseCase uc, FunctionalArea area) {
        List<Actor> out = new ArrayList<>();
        if (area == null) return out;
        List<String> ids = new ArrayList<>();
        if (uc.primaryActorId != null) ids.add(uc.primaryActorId);
        ids.addAll(uc.coActorIds);
        for (String id : ids) {
            Actor a = area.findActor(id);
            if (a != null && a.name != null && !out.contains(a)) out.add(a);
        }
        return out;
    }

    /**
     * Colonne di attori a sinistra del System: profondita' 0 (nessun padre mostrato) vicino al System, i figli a sinistra del padre. Ogni attore
     * all'altezza media dei suoi bersagli (i figli all'altezza del padre), poi senza sovrapposizioni nella colonna.
     */
    private static void placeActors(Plan plan, Map<String, Actor> shown, Map<String, List<String>> targets, Map<String, List<String>> parents) {
        // colonna 0 (vicino al System) = attori con associazioni: le loro linee non attraversano altri attori. Gli attori senza associazioni
        // (padri o figli mostrati solo per la generalizzazione) stanno a sinistra, alla distanza (in passi di gerarchia) da un attore associato.
        Map<String, Integer> depth = new HashMap<>();
        for (String key : shown.keySet()) if (targets.containsKey(key) && !targets.get(key).isEmpty()) depth.put(key, 0);
        if (depth.isEmpty() && !shown.isEmpty()) depth.put(shown.keySet().iterator().next(), 0);
        boolean grow = true;
        while (grow) {
            grow = false;
            for (String key : shown.keySet()) {
                if (depth.containsKey(key)) continue;
                int best = Integer.MAX_VALUE;
                for (String p : parents.getOrDefault(key, Collections.emptyList())) if (depth.containsKey(p)) best = Math.min(best, depth.get(p) + 1);
                for (Map.Entry<String, List<String>> e : parents.entrySet()) {
                    if (e.getValue().contains(key) && depth.containsKey(e.getKey())) best = Math.min(best, depth.get(e.getKey()) + 1);
                }
                if (best != Integer.MAX_VALUE) {
                    depth.put(key, best);
                    grow = true;
                }
            }
        }
        for (String key : shown.keySet()) depth.putIfAbsent(key, 1);
        int maxDepth = 0;
        for (int d : depth.values()) maxDepth = Math.max(maxDepth, d);
        int[] colW = new int[maxDepth + 1];
        for (Map.Entry<String, Actor> e : shown.entrySet()) {
            int d = depth.get(e.getKey());
            colW[d] = Math.max(colW[d], Math.max(ACTOR_W, (e.getValue().name == null ? 5 : e.getValue().name.length()) * CHAR_W));
        }
        Map<String, ActorBox> boxes = new LinkedHashMap<>();
        Map<String, Double> desired = new HashMap<>();
        for (Map.Entry<String, Actor> e : shown.entrySet()) {
            ActorBox ab = new ActorBox(e.getKey(), e.getValue().name, e.getValue());
            ab.w = ACTOR_W;
            ab.h = ACTOR_H;
            boxes.put(e.getKey(), ab);
            List<String> t = targets.get(e.getKey());
            if (t != null && !t.isEmpty()) {
                double sum = 0;
                for (String ref : t) sum += plan.boxOf(ref).cy();
                desired.put(e.getKey(), sum / t.size());
            }
        }
        spreadStackedActors(plan, depth, desired, targets);
        // senza bersagli: i padri al centro dei figli, i figli all'altezza del padre (iterazione breve)
        for (int iter = 0; iter < 4; iter++) {
            for (String key : shown.keySet()) {
                if (desired.containsKey(key)) continue;
                double sum = 0;
                int n = 0;
                for (String p : parents.getOrDefault(key, Collections.emptyList())) {
                    if (desired.containsKey(p)) { sum += desired.get(p); n++; }
                }
                for (Map.Entry<String, List<String>> e : parents.entrySet()) {
                    if (e.getValue().contains(key) && desired.containsKey(e.getKey())) { sum += desired.get(e.getKey()); n++; }
                }
                if (n > 0) desired.put(key, sum / n);
            }
        }
        double fallback = plan.system.cy();
        // x: colonna 0 a ACTOR_GAP dal System, le altre a sinistra
        int captionRight = plan.system.x - ACTOR_GAP;           // bordo destro del nome sotto l'omino
        int[] colX = new int[maxDepth + 1];
        for (int d = 0; d <= maxDepth; d++) {
            int centre = captionRight - colW[d] / 2;
            colX[d] = centre - ACTOR_W / 2;
            captionRight = centre - colW[d] / 2 - 60;
        }
        for (int d = 0; d <= maxDepth; d++) {
            List<ActorBox> col = new ArrayList<>();
            for (Map.Entry<String, ActorBox> e : boxes.entrySet()) if (depth.get(e.getKey()) == d) col.add(e.getValue());
            col.sort(Comparator.comparingDouble(a -> desired.getOrDefault(a.key, fallback)));
            double prevCentre = Double.NEGATIVE_INFINITY;
            for (ActorBox ab : col) {
                double c = Math.max(desired.getOrDefault(ab.key, fallback), prevCentre + ACTOR_SLOT);
                ab.x = colX[d];
                ab.y = (int) Math.round(c - ACTOR_H / 2.0);
                prevCentre = c;
            }
        }
        plan.actors.addAll(boxes.values());
        for (Map.Entry<String, List<String>> e : targets.entrySet()) {
            for (String ref : e.getValue()) {
                // un attore si associa solo a use case (mai a package) [OMG 18.2.1.4, p. 647]
                if (ref.startsWith("uc:")) plan.links.add(new Link(LinkKind.ASSOCIATION, "actor:" + e.getKey(), ref));
            }
        }
        for (Map.Entry<String, List<String>> e : parents.entrySet()) {
            for (String p : e.getValue()) plan.links.add(new Link(LinkKind.ACTOR_GENERALIZATION, "actor:" + e.getKey(), "actor:" + p));
        }
    }

    /**
     * v9.1 (P-9.1.5) - Gli attori associati (colonna vicina al subject) che finirebbero impilati, cioe' con altezze desiderate piu' vicine di
     * {@link #ACTOR_SLOT}, si distribuiscono uniformemente sull'altezza occupata dai loro use case, nell'ordine delle altezze desiderate.
     * Due attori associati agli stessi use case hanno la stessa altezza media: al run v9.0 (ristorante: Hotel Manager e Waiter; Reservation
     * Management e Customers management: Hotel Manager e Operator) stavano uno sopra l'altro al centro, e le linee dell'uno passavano sopra
     * l'altro, cosi' il percorso le deviava e le faceva piegare tutte negli stessi punti. Distribuiti, ognuno serve la sua parte della colonna
     * con linee dritte. Gli attori con altezze gia' distanti non si spostano.
     */
    private static void spreadStackedActors(Plan plan, Map<String, Integer> depth, Map<String, Double> desired, Map<String, List<String>> targets) {
        List<String> col = new ArrayList<>();
        for (Map.Entry<String, Integer> e : depth.entrySet()) if (e.getValue() == 0 && desired.containsKey(e.getKey())) col.add(e.getKey());
        if (col.size() < 2) return;
        col.sort(Comparator.comparingDouble(desired::get));
        // v9.2 (P-9.1.19) - l'ordine dall'alto in basso che incrocia meno associazioni (esatto fino a 7 attori), a parita' quello delle altezze
        // medie; le altezze desiderate si riassegnano in quell'ordine
        List<String> best = fewestCrossingsOrder(plan, col, targets);
        if (!best.equals(col)) {
            List<Double> heights = new ArrayList<>();
            for (String k : col) heights.add(desired.get(k));
            for (int i = 0; i < best.size(); i++) desired.put(best.get(i), heights.get(i));
            col = best;
        }
        boolean stacked = false;
        for (int i = 0; i + 1 < col.size(); i++) if (desired.get(col.get(i + 1)) - desired.get(col.get(i)) < ACTOR_SLOT) stacked = true;
        if (!stacked) return;
        double top = Double.POSITIVE_INFINITY, bottom = Double.NEGATIVE_INFINITY;
        for (String key : col) {
            for (String ref : targets.get(key)) {
                Box b = plan.boxOf(ref);
                if (b == null) continue;
                top = Math.min(top, b.cy());
                bottom = Math.max(bottom, b.cy());
            }
        }
        if (!(bottom - top >= ACTOR_SLOT * (col.size() - 1))) return;     // colonna troppo bassa: restano impilati come prima
        for (int i = 0; i < col.size(); i++) desired.put(col.get(i), top + (bottom - top) * (i + 0.5) / col.size());
    }

    /**
     * v9.2 (P-9.1.19) - Incroci fra le associazioni di due attori della stessa colonna, con gli attori nell'ordine dato dall'alto in basso:
     * l'attore piu' in alto verso uno use case piu' in basso incrocia l'attore piu' in basso verso uno use case piu' in alto. Due attori
     * associati agli stessi n use case si incrociano n(n-1)/2 volte in qualunque ordine (Customers management: Hotel Manager e Operator,
     * 4 use case, 6 incroci): l'ordine decide solo quando gli insiemi sono diversi.
     */
    static int associationCrossings(Plan plan, List<String> order, Map<String, List<String>> targets) {
        int n = 0;
        for (int i = 0; i < order.size(); i++) {
            for (int j = i + 1; j < order.size(); j++) {
                for (String t : targets.getOrDefault(order.get(i), Collections.emptyList())) {
                    Box bt = plan.boxOf(t);
                    if (bt == null) continue;
                    for (String u : targets.getOrDefault(order.get(j), Collections.emptyList())) {
                        Box bu = plan.boxOf(u);
                        if (bu != null && bt.cy() > bu.cy()) n++;
                    }
                }
            }
        }
        return n;
    }

    /** v9.2 (P-9.1.19) - L'ordine con meno incroci (permutazioni, fino a 7 attori); a parita', il primo trovato partendo da {@code start}. */
    static List<String> fewestCrossingsOrder(Plan plan, List<String> start, Map<String, List<String>> targets) {
        if (start.size() < 2 || start.size() > 7) return start;
        List<String> best = new ArrayList<>(start);
        int[] bestCount = {associationCrossings(plan, start, targets)};
        permute(new ArrayList<>(start), 0, perm -> {
            int c = associationCrossings(plan, perm, targets);
            if (c < bestCount[0]) {
                bestCount[0] = c;
                best.clear();
                best.addAll(perm);
            }
        });
        return best;
    }

    private static void permute(List<String> a, int k, java.util.function.Consumer<List<String>> sink) {
        if (k == a.size()) {
            sink.accept(a);
            return;
        }
        for (int i = k; i < a.size(); i++) {
            Collections.swap(a, k, i);
            permute(a, k + 1, sink);
            Collections.swap(a, k, i);
        }
    }

    /** v9.2 (P-9.1.19) - Incroci fra associazioni nel piano, con gli attori della colonna vicina al subject nell'ordine in cui stanno. */
    public static int associationCrossings(Plan plan) {
        Map<String, List<String>> targets = new LinkedHashMap<>();
        for (Link l : plan.links) {
            if (l.kind == LinkKind.ASSOCIATION) targets.computeIfAbsent(l.from.substring(6), k -> new ArrayList<>()).add(l.to);
        }
        List<String> order = new ArrayList<>(targets.keySet());
        order.sort(Comparator.comparingDouble(k -> plan.actor(k).cy()));
        return associationCrossings(plan, order, targets);
    }

    // ------------------------------------------------------------------ note e normalizzazione

    /**
     * Testo della nota di un {@code <<extend>>} condizionato. [OMG 18.1.4, p. 642]: "The condition of the Extend as well as references to the
     * ExtensionPoints are optionally shown in a note symbol (see 7.2.4) attached to the corresponding arrow, as illustrated by the example in
     * Figure 18.3". Il formato "condition: {...}" / "extension point: ..." e' quello dell'esempio di Figure 18.3 (p. 643); la condizione e' un
     * Constraint, quindi fra graffe, in linguaggio naturale [OMG 7.6.4, p. 36].
     */
    public static String noteText(Link link) {
        if (link.condition == null) return link.conflict == null ? "" : link.conflict;
        String text = "condition: {" + link.condition + "}";
        if (link.extensionPoint != null && !link.extensionPoint.isBlank()) text += "\nextension point: " + link.extensionPoint;
        return link.conflict == null ? text : text + "\n" + link.conflict;
    }

    private static volatile boolean showConflictNotes = true;

    /** Impostazione "Segnala nei diagrammi le incoerenze del documento". */
    public static void setShowConflictNotes(boolean show) { showConflictNotes = show; }

    /**
     * P-9.1.7 - Il documento dichiara lo stesso use case parte di un altro (incluso, eseguito dentro di lui) ed estensione di un terzo: le due
     * relazioni si disegnano come sono scritte e una nota sulla freccia «extend» lo dice a chi legge. Un Comment non cambia il modello
     * [OMG 7.2.4, p. 22]; che sia un'incoerenza e' una scelta di progetto (SPECIFICA U6).
     */
    private static String conflictText(Structure s, Rel extend) {
        List<String> includers = showConflictNotes ? conflictingIncluders(s, extend) : Collections.emptyList();
        return includers.isEmpty() ? null : com.cosmic.vpplugin.i18n.Msg.get("diagram.conflict", s.useCases.get(extend.downstream).name, String.join(", ", includers));
    }

    /** I nomi degli use case che includono il frammento che qui estende; vuoto se non e' un frammento. */
    static List<String> conflictingIncluders(Structure s, Rel extend) {
        List<String> out = new ArrayList<>();
        UseCase ext = s.useCases.get(extend.downstream);
        if (extend.kind != LinkKind.EXTEND || ext == null || !ext.fragment) return out;
        for (Rel r : s.relations) if (r.kind == LinkKind.INCLUDE && r.downstream.equals(ext.id) && s.useCases.containsKey(r.upstream)) out.add(s.useCases.get(r.upstream).name);
        return out;
    }

    /** Oltre questa lunghezza una riga della nota va a capo (caratteri): la condizione piu' lunga di Albergate ne ha 62. */
    static final int NOTE_LINE = 66;

    static int noteWidth(String text) {
        int longest = 0;
        for (String line : text.split("\n")) for (String row : wrap(line, NOTE_LINE)) longest = Math.max(longest, row.length());
        return round10(Math.max(120, longest * 6 + 24));
    }

    /** VP manda a capo da solo il testo nella larghezza della nota, 16 px per riga. */
    static int noteHeight(String text) {
        int rows = 0;
        for (String line : text.split("\n")) rows += wrap(line, NOTE_LINE).size();
        return Math.max(NOTE_H, round10(14 + 16 * rows));
    }

    /**
     * Posizioni candidate (x) della nota sopra/sotto l'ovale: meta' destra, allineata a sinistra, allineata a destra, centrata; v8.0 (P-7.5.3):
     * anche interamente a destra dell'ovale, da dove l'ancora raggiunge il connettore senza attraversare l'ovale stesso quando il base sta a
     * sinistra (lo spazio e' riservato nel layout come per le altre posizioni).
     */
    private static int[][] noteCandidates(Box oval, int w) {
        return new int[][]{
                {(int) Math.round(oval.cx() - 10)},
                {oval.x - 10},
                {oval.right() - w + 10},
                {(int) Math.round(oval.cx() - w / 2.0)},
                {oval.right() + 10}};
    }

    /**
     * Note di condizione SOPRA l'ovale dell'estensione (lo spazio e' riservato nel layout: {@code slotTop}; i figli del nodo stanno tutti
     * sotto). Si sceglie, fra le posizioni candidate, la prima che nessun connettore attraversa e che non copre altre forme.
     */
    private static void addNotes(Plan plan) {
        addBracketNotes(plan);
        for (Link l : plan.links) {
            if (l.kind != LinkKind.EXTEND || !l.hasNote() || isBracket(plan, l)) continue;
            UcBox ext = plan.useCase(l.from.substring(3));
            if (ext == null || ext.auxiliary) continue;
            NoteBox nb = new NoteBox(noteText(l), l);
            nb.w = noteWidth(nb.text);
            nb.h = noteHeight(nb.text);
            nb.y = ext.noteBelow ? ext.bottom() + NOTE_GAP : ext.y - NOTE_GAP - nb.h;
            int[][] cands = noteCandidates(ext, nb.w);
            Box holder = plan.system;
            plan.notes.add(nb);
            // candidati: sopra/sotto l'ovale dell'estensione (lato riservato dal layout, poi l'opposto), a sinistra dell'ovale e, v8.1, vicino
            // al PUNTO MEDIO del connettore, dove VP aggancia l'ancora (run v8.0): li' l'ancora e' corta
            int reservedY = nb.y;
            List<int[]> pos = new ArrayList<>();
            int[] ys = {reservedY, ext.noteBelow ? ext.y - NOTE_GAP - nb.h : ext.bottom() + NOTE_GAP};
            for (int yi = 0; yi < ys.length; yi++) {
                for (int[] c : cands) pos.add(new int[]{c[0], ys[yi], yi == 0 ? 0 : 1});
                pos.add(new int[]{ext.x - nb.w - 10, ys[yi], 1});
            }
            double[] mid = anchorPoint(plan, l);
            if (mid != null) {
                int mx = (int) Math.round(mid[0]);
                int my = (int) Math.round(mid[1]);
                int g = 24;
                int[][] near = {{mx + LABEL_W / 2 + 12, my - nb.h / 2}, {mx + g, my - nb.h - g}, {mx - nb.w - g, my - nb.h - g}, {mx + g, my + g},
                        {mx - nb.w - g, my + g}, {mx - nb.w / 2, my - nb.h - 2 * g}, {mx - nb.w / 2, my + 2 * g}};
                for (int[] c : near) pos.add(new int[]{c[0], c[1], 1});
            }
            int[] best = null;
            double bestLen = Double.MAX_VALUE;
            int[] fallback = null;
            for (int[] c : pos) {
                nb.x = c[0];
                nb.y = c[1];
                boolean extra = c[2] == 1;
                if (extra && (holder == null || !contains(holder, nb))) continue;
                if (crossedByAnyLink(plan, nb) || coversLabel(plan, nb)) continue;
                if (fallback == null) fallback = new int[]{nb.x, nb.y};
                if (!anchorCrossings(plan, nb).isEmpty()) continue;
                double[][] sg = anchorSegment(plan, nb);
                double len = sg == null ? 0 : Math.hypot(sg[1][0] - sg[0][0], sg[1][1] - sg[0][1]);
                if (len < bestLen) { bestLen = len; best = new int[]{nb.x, nb.y}; }       // v8.1: l'ancora pulita piu' corta
            }
            int[] pick = best != null ? best : fallback != null ? fallback : new int[]{cands[0][0], reservedY};
            nb.x = pick[0];
            nb.y = pick[1];
        }
    }

    /**
     * v8.2 (P-8.1.2, P-8.1.4) - Il layout riserva nel subject lo spazio per TUTTE le posizioni candidate delle note; scelte le note,
     * la parte di riserva rimasta vuota a destra si toglie: il bordo destro del package torna al contenuto (forme, package figli, note) piu' il
     * margine, e tutto cio' che sta a destra del vecchio bordo (package esterni, use case ausiliari) si sposta a sinistra dello stesso tratto.
     * Si applica solo se il controllo di qualita' ({@link #check}) non peggiora; altrimenti il piano resta com'era. Regola generale: nessun
     * vuoto oltre il margine del package, mai a costo di un difetto.
     */
    /** Rettangolo dell'etichetta {@code <<include>>}/{@code <<extend>>} di un collegamento, dove la scrive VP ({@link #LABEL_DX}), o null. */
    static int[] labelRect(Plan plan, Link l) {
        if (l.kind != LinkKind.INCLUDE && l.kind != LinkKind.EXTEND) return null;
        double[] m = anchorPoint(plan, l);
        if (m == null) return null;
        return new int[]{(int) Math.round(m[0]) + LABEL_DX - LABEL_TEXT_W / 2, (int) Math.round(m[1]) + LABEL_DY - LABEL_H / 2, LABEL_TEXT_W, LABEL_H};
    }

    /**
     * P-10.1.18 - I collegamenti la cui linea passa sull'etichetta di {@code l}: a chi legge l'etichetta sembra la loro. Una linea che li'
     * corre insieme a quella di {@code l} (tronco comune, stesso arrivo) non conta.
     */
    static List<Link> linesOnLabel(Plan plan, Link l) {
        List<Link> out = new ArrayList<>();
        int[] r = labelRect(plan, l);
        if (r == null) return out;
        List<double[]> own = path(plan, l);
        for (Link o : plan.links) {
            boolean sameTrunk = isBracket(plan, l) && isBracket(plan, o) && o.kind == l.kind && hubOf(o).equals(hubOf(l)) && conditionKey(o).equals(conditionKey(l));
            List<double[]> pts = o == l || sameTrunk ? null : path(plan, o);
            if (pts == null) continue;
            boolean hit = false;
            for (int i = 0; i + 1 < pts.size() && !hit; i++) {
                double[] p = pts.get(i), q = pts.get(i + 1);
                int steps = (int) Math.max(1, Math.hypot(q[0] - p[0], q[1] - p[1]) / 2);
                for (int k = 0; k <= steps && !hit; k++) {
                    double x = p[0] + (q[0] - p[0]) * k / steps, y = p[1] + (q[1] - p[1]) * k / steps;
                    hit = x > r[0] && x < r[0] + r[2] && y > r[1] && y < r[1] + r[3] && distance(own, x, y) > 3;
                }
            }
            if (hit) out.add(o);
        }
        return out;
    }

    /** Distanza di un punto da una spezzata. */
    static double distance(List<double[]> pts, double x, double y) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i + 1 < pts.size(); i++) {
            double[] p = pts.get(i), q = pts.get(i + 1);
            double dx = q[0] - p[0], dy = q[1] - p[1], len = dx * dx + dy * dy;
            double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((x - p[0]) * dx + (y - p[1]) * dy) / len));
            best = Math.min(best, Math.hypot(x - p[0] - t * dx, y - p[1] - t * dy));
        }
        return best;
    }

    /** v8.1 - true se la nota copre l'etichetta di un connettore. */
    static boolean coversLabel(Plan plan, NoteBox nb) {
        for (Link l : plan.links) {
            int[] r = labelRect(plan, l);
            if (r != null && nb.x < r[0] + r[2] && r[0] < nb.right() && nb.y < r[1] + r[3] && r[1] < nb.bottom()) return true;
        }
        return false;
    }


    /**
     * v8.1 (P-7.5.3) - Punto del connettore annotato in cui VP aggancia l'ancora della nota: il PUNTO MEDIO del connettore (dove sta anche
     * l'etichetta). Osservato al run v8.0 (media_wrongV8.0, ristorante): VP ha ignorato i punti passati dal generatore (al 25% del tratto)
     * e ha agganciato tutte e tre le ancore al punto medio.
     */
    public static double[] anchorPoint(Plan plan, Link l) {
        return midpointOf(path(plan, l));                   // v8.4: anche per le parentesi (linee spezzate)
    }

    /**
     * v8.1 (P-7.5.3) - L'ancora come la traccia VP (run v8.0): dal punto del rettangolo della nota PIU' VICINO al punto di aggancio, fino al
     * punto di aggancio. Al run: nota sopra il punto -&gt; segmento verticale dal bordo inferiore (Add food to meal); nota a destra alla stessa
     * altezza -&gt; segmento orizzontale dal bordo sinistro (Remove food from meal); nota in basso a destra -&gt; dallo spigolo (Print bill).
     */
    public static double[][] anchorSegment(Plan plan, NoteBox nb) {
        double[] m = anchorPoint(plan, nb.link);
        if (m == null) return null;
        double sx = Math.max(nb.x, Math.min(nb.right(), m[0]));
        double sy = Math.max(nb.y, Math.min(nb.bottom(), m[1]));
        return new double[][]{{sx, sy}, m};
    }

    /**
     * v8.0/v8.1 (P-7.5.3) - Cosa attraversa l'ancora della nota ({@link #anchorSegment}): ovali (anche quelli dei due estremi del connettore),
     * altre note, attori e, dalla v8.1, le LINEE degli altri connettori (al run v8.0 l'ancora di Add food to meal incrociava gli extend).
     */
    static List<String> anchorCrossings(Plan plan, NoteBox nb) {
        List<String> out = new ArrayList<>();
        double[][] seg = anchorSegment(plan, nb);
        if (seg == null) return out;
        double[] p = seg[0];
        double[] m = seg[1];
        for (UcBox u : plan.useCases) {
            if (segmentHitsEllipse(p[0], p[1], m[0], m[1], u, 2)) out.add(u.ucId);
        }
        List<Box> solids = new ArrayList<>(plan.notes);
        solids.addAll(plan.actors);
        for (Box o : solids) {
            if (o == nb) continue;
            if (segmentHitsRect(p[0], p[1], m[0], m[1], o, 2)) out.add(o instanceof NoteBox ? "nota " + ((NoteBox) o).text : "attore " + ((ActorBox) o).name);
        }
        for (Link l : plan.links) {
            if (l == nb.link) continue;
            List<double[]> pts = path(plan, l);
            if (pts == null) continue;
            for (int i = 0; i + 1 < pts.size(); i++) {
                if (segmentsCross(p, m, pts.get(i), pts.get(i + 1))) {
                    out.add("linea " + l);
                    break;
                }
            }
            int[] r = labelRect(plan, l);
            if (r != null) {
                Box rb = new Box();
                rb.x = r[0]; rb.y = r[1]; rb.w = r[2]; rb.h = r[3];
                if (segmentHitsRect(p[0], p[1], m[0], m[1], rb, 0)) out.add("etichetta di " + l);
            }
        }
        return out;
    }

    /** true se i due segmenti si incrociano in un punto interno (gli estremi in comune non contano). */
    static boolean segmentsCross(double[] a, double[] b, double[] c, double[] d) {
        double d1 = orient(c, d, a), d2 = orient(c, d, b), d3 = orient(a, b, c), d4 = orient(a, b, d);
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
    }

    private static double orient(double[] p, double[] q, double[] r) {
        return (q[0] - p[0]) * (r[1] - p[1]) - (q[1] - p[1]) * (r[0] - p[0]);
    }

    private static boolean crossedByAnyLink(Plan plan, NoteBox nb) {
        for (Link l : plan.links) {
            // v8.1: anche il connettore annotato (run v8.0 / piano: la nota di Add food to meal stava sulla propria linea)
            List<double[]> pts = path(plan, l);
            if (pts != null && polylineHitsRect(pts, nb, l == nb.link ? 4 : RECT_CLEARANCE)) return true;
        }
        List<Box> others = new ArrayList<>(plan.notes);
        others.addAll(plan.useCases);
        for (Box other : others) {
            if (other == nb) continue;
            if (nb.x < other.right() && other.x < nb.right() && nb.y < other.bottom() && other.y < nb.bottom()) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ v8.4 (P-8.3.1): colonna degli FP e parentesi

    /** v9.1 - Margine fra una nota spostata sotto il contenuto e il fondo del subject, che si allunga per contenerla (px). */
    static final int SUBJECT_BOTTOM_PAD = 20;
    /** Distanza della prima parentesi dal bordo destro della colonna 0 (px). */
    static final int BRACKET_GAP = 40;
    /** Distanza fra due parentesi annidate (px). */
    static final int BRACKET_STEP = 28;
    /** Dal tronco di una parentesi alla sua nota: ci sta l'etichetta, che VP scrive da 12 px prima a 52 px dopo il tronco. */
    static final int NOTE_FROM_TRUNK = 52;

    /**
     * v8.4 - Un use case di un altro package usato da piu' nodi della colonna 0 sta all'altezza media di chi lo usa, non nella fascia del
     * primo: le linee verso di lui convergono da sopra e da sotto invece di attraversare il diagramma in diagonale (Hotel stay: Checkout e
     * Calculate total bill verso View reservation details). Le sovrapposizioni si risolvono dopo, impilando i gruppi ausiliari.
     */
    private static void centreSharedAuxiliaries(Collection<Node> all, Set<Node> pinned) {
        for (Node aux : all) {
            if (aux.own()) continue;
            double sum = 0;
            int users = 0;
            for (Node p : pinned) {
                if (p.succ.contains(aux) || p.auxPreds.contains(aux)) {
                    sum += centreY(p);
                    users++;
                }
            }
            if (users >= 2) aux.y = sum / users - aux.box.h / 2.0;
        }
    }

    /** I nodi propri che sono use case associati a un attore (FP): vanno nella colonna 0. */
    private static Set<Node> pinnedNodes(Structure s, List<Node> ownNodes) {
        Set<Node> out = new LinkedHashSet<>();
        for (Node n : ownNodes) {
            if (n.ref.startsWith("uc:") && isAssociable(s, s.useCases.get(n.ref.substring(3)))) out.add(n);
        }
        return out;
    }

    /** Visita in profondita' dei nodi della colonna 0 lungo le loro relazioni (base prima delle estensioni), radici in ordine di documento. */
    private static List<Node> pinnedOrder(Set<Node> pinned, List<Node> ownNodes) {
        Set<Node> hasPinnedPred = new HashSet<>();
        for (Node n : pinned) for (Node m : n.succ) if (pinned.contains(m) && m != n) hasPinnedPred.add(m);
        List<Node> out = new ArrayList<>();
        Set<Node> seen = new HashSet<>();
        List<Node> roots = new ArrayList<>();
        for (Node n : ownNodes) if (pinned.contains(n) && !hasPinnedPred.contains(n)) roots.add(n);
        // le radici che usano lo stesso use case di un altro package stanno una dopo l'altra (come nel layout ad albero): le loro linee verso
        // quell'use case restano corte e non attraversano il diagramma
        for (Node n : clusterByAuxiliary(roots)) visitPinned(n, pinned, seen, out);
        for (Node n : ownNodes) if (pinned.contains(n)) visitPinned(n, pinned, seen, out);          // cicli: in coda
        return out;
    }

    private static void visitPinned(Node n, Set<Node> pinned, Set<Node> seen, List<Node> out) {
        if (!seen.add(n)) return;
        out.add(n);
        // prima i figli senza discendenti nella colonna: le parentesi dei figli con sotto-albero non scavalcano le foglie
        List<Node> kids = new ArrayList<>();
        for (Node m : n.succ) if (pinned.contains(m) && !seen.contains(m)) kids.add(m);
        Map<Node, Integer> size = new HashMap<>();
        for (Node k : kids) size.put(k, pinnedSubtreeSize(k, pinned, new HashSet<Node>(seen)));
        // P-9.1.18 - a pari dimensione le estensioni con la stessa condizione stanno vicine, dopo quelle senza: ogni condizione ha il suo tronco
        kids.sort(Comparator.<Node>comparingInt(size::get).thenComparing(k -> k.condition));
        for (Node m : kids) visitPinned(m, pinned, seen, out);
    }

    private static int pinnedSubtreeSize(Node n, Set<Node> pinned, Set<Node> seen) {
        if (!seen.add(n)) return 0;
        int size = 1;
        for (Node m : n.succ) if (pinned.contains(m)) size += pinnedSubtreeSize(m, pinned, seen);
        return size;
    }

    /**
     * Le relazioni fra due nodi della colonna 0 si disegnano come parentesi a destra della colonna (bordo destro dell'uno, canale verticale,
     * bordo destro dell'altro): un segmento dritto fra due ovali della stessa colonna passerebbe sopra quelli in mezzo. Il valore e' la distanza
     * del canale dalla colonna: le parentesi piu' corte stanno piu' vicine, quelle che le racchiudono (o condividono un estremo) piu' lontane.
     *
     * @param wide le parentesi la cui etichetta sarebbe tagliata dal canale successivo
     */
    private static Map<Link, Integer> bracketChannels(Plan plan, Set<Node> pinned, Map<String, Node> nodes, Set<Link> wide) {
        Map<Link, Integer> out = new LinkedHashMap<>();
        if (pinned.isEmpty()) return out;
        List<Link> list = new ArrayList<>();
        for (Link l : plan.links) {
            if (l.kind == LinkKind.ASSOCIATION || l.kind == LinkKind.ACTOR_GENERALIZATION) continue;
            Node a = nodes.get(l.from);
            Node b = nodes.get(l.to);
            if (a != null && b != null && a != b && pinned.contains(a) && pinned.contains(b)) list.add(l);
        }
        // le parentesi verso lo stesso use case (gli inclusi di un includente, le estensioni di un base con la stessa condizione) condividono UN
        // canale: un tronco con una derivazione per ciascuna. Condizioni diverse, tronchi diversi: la nota sul tronco vale per tutte le
        // estensioni che ci passano (P-9.1.18)
        Map<String, List<Link>> groups = new LinkedHashMap<>();
        for (Link l : list) groups.computeIfAbsent(hubOf(l) + "|" + l.kind + "|" + conditionKey(l), k -> new ArrayList<>()).add(l);
        List<List<Link>> all = new ArrayList<>(groups.values());
        Map<List<Link>, double[]> spans = new java.util.IdentityHashMap<>();
        for (List<Link> g : all) {
            double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
            for (Link l : g) {
                for (Node n : new Node[]{nodes.get(l.from), nodes.get(l.to)}) {
                    lo = Math.min(lo, centreY(n));
                    hi = Math.max(hi, centreY(n));
                }
            }
            spans.put(g, new double[]{lo, hi});
        }
        all.sort(Comparator.comparingDouble(g -> spans.get(g)[1] - spans.get(g)[0]));
        for (int i = 0; i < all.size(); i++) {
            int offset = BRACKET_GAP;
            double[] a = spans.get(all.get(i));
            for (int j = 0; j < i; j++) {
                double[] b = spans.get(all.get(j));
                if (a[0] <= b[1] && b[0] <= a[1]) offset = Math.max(offset, out.get(all.get(j).get(0)) + channelWidth(all.get(j), wide));
            }
            for (Link l : all.get(i)) out.put(l, offset);
        }
        return out;
    }

    /** Lo use case comune di un gruppo di parentesi: il base di un'estensione, chi include. */
    private static String hubOf(Link l) { return l.kind == LinkKind.INCLUDE ? l.from : l.to; }

    /** Quanto spazio serve a destra di un tronco prima del prossimo: le note delle condizioni, oppure l'etichetta se il prossimo la taglierebbe. */
    private static int channelWidth(List<Link> group, Set<Link> wide) {
        int w = BRACKET_STEP;
        for (Link l : group) {
            if (l.hasNote()) w = Math.max(w, NOTE_FROM_TRUNK + noteWidth(noteText(l)) + 20);
            else if (wide.contains(l)) w = Math.max(w, NOTE_FROM_TRUNK + 14);
        }
        return w;
    }

    /** La condizione di un'estensione ridotta all'essenziale, per confrontarla con le altre: "Order status" e "The order status" sono la stessa. */
    static String conditionKey(Link l) {
        return l.condition == null ? "" : l.condition.toLowerCase(java.util.Locale.ROOT).replaceAll("\\b(the|a|an)\\b|[^\\p{L}\\p{N}]+", " ").trim().replaceAll("\\s+", " ");
    }

    /** L'altezza a cui il nodo si collega verso destra. */
    private static double centreY(Node n) {
        return n.y + n.box.h / 2.0 + axis(n.box);
    }

    /**
     * v9.2 - Ascissa minima del bordo sinistro degli ovali a destra della colonna 0 ({@code col} = 1: la colonna propria successiva; -1: gli
     * use case di altre aree) perche' l'etichetta di un collegamento dritto da un ovale della colonna 0 cada oltre le etichette delle
     * parentesi. {@link #bracketRoom} la garantisce solo per l'ovale piu' largo della colonna: con gli ovali del compartimento piu' larghi
     * (P-9.1.17), in Customers management l'include di Insert a new customer (240 px, colonna larga 410) finiva sull'etichetta della sua
     * parentesi. 0 se non ci sono parentesi.
     */
    private static int labelClearX(Plan plan, Map<String, Node> nodes, Map<Link, Integer> brackets, int column0Width, int col) {
        if (brackets.isEmpty()) return 0;
        int trunk = column0Width + Collections.max(brackets.values());
        int out = 0;
        for (Link l : plan.links) {
            if (l.kind == LinkKind.ASSOCIATION || brackets.containsKey(l)) continue;
            Node a = nodes.get(l.from);
            Node b = nodes.get(l.to);
            if (a == null || b == null) continue;
            for (Node[] pair : new Node[][]{{a, b}, {b, a}}) {
                Node first = pair[0];
                Node other = pair[1];
                if (!first.own() || first.col != 0) continue;
                boolean target = col < 0 ? !other.own() : other.own() && other.col == col;
                // l'etichetta di una parentesi sta sul tronco o a sinistra, quindi finisce entro mezza etichetta oltre il tronco
                if (target) out = Math.max(out, 2 * (trunk + LABEL_W + 10) - first.box.w);
            }
        }
        return out;
    }

    /** Spazio orizzontale fra la colonna 0 e la colonna 1: canali delle parentesi, etichette e note di condizione accanto. */
    private static int bracketRoom(Plan plan, Map<Link, Integer> brackets) {
        if (brackets.isEmpty()) return 0;
        int channels = Collections.max(brackets.values());
        int room = channels + NOTE_FROM_TRUNK + 8;
        for (Map.Entry<Link, Integer> e : brackets.entrySet()) {
            if (e.getKey().hasNote()) room = Math.max(room, e.getValue() + NOTE_FROM_TRUNK + noteWidth(noteText(e.getKey())) + 20);
        }
        // un collegamento orizzontale dalla colonna 0 alla colonna 1 ha l'etichetta a meta': deve cadere oltre le etichette del tronco
        return Math.max(room, 2 * (channels + LABEL_W / 2 + 10));
    }

    /**
     * I punti delle parentesi. Il tronco arriva un po' SOTTO il centro dell'use case comune (base o includente) e una parentesi parte un po'
     * SOPRA il centro di un use case che ne riceve altre o da cui partono linee verso destra: tratti orizzontali distinti, mai sovrapposti.
     */
    private static void setBracketWaypoints(Plan plan, Map<Link, Integer> brackets, int column0Width) {
        Set<String> hubs = new HashSet<>();
        for (Link l : brackets.keySet()) hubs.add(l.kind == LinkKind.INCLUDE ? l.from : l.to);
        for (Link l : plan.links) if (!brackets.containsKey(l) && l.kind != LinkKind.ASSOCIATION) hubs.add(l.from);
        for (Map.Entry<Link, Integer> e : brackets.entrySet()) {
            Link l = e.getKey();
            String hubRef = hubOf(l);
            String otherRef = hubRef.equals(l.from) ? l.to : l.from;
            Box hub = plan.boxOf(hubRef);
            Box other = plan.boxOf(otherRef);
            int dHub = (int) Math.min(hub.h / 6.0, 14);
            int dOther = hubs.contains(otherRef) ? -(int) Math.min(other.h / 6.0, 14) : 0;
            if (other instanceof UcBox && ((UcBox) other).stub != null) dOther = ((UcBox) other).stub;
            int xc = column0Width + e.getValue();
            int[] atOther = {xc, (int) Math.round(other.cy() + axis(other)) + dOther};
            int[] atHub = {xc, (int) Math.round(hub.cy() + axis(hub)) + dHub};
            l.waypoints.clear();
            if (hubRef.equals(l.to)) {
                l.waypoints.add(atOther);
                l.waypoints.add(atHub);
            } else {
                l.waypoints.add(atHub);
                l.waypoints.add(atOther);
            }
        }
    }

    /**
     * v9.1 - Etichette {@code <<extend>>}/{@code <<include>>} di due parentesi che cadrebbero una sull'altra. Su una parentesi VP mette
     * l'etichetta a meta' della spezzata, e quel punto dipende solo dalla posizione e dalla larghezza dei due ovali, non dal tronco: con gli
     * extension point piu' lunghi (passo del documento) in Commissioned rooms management le etichette di Insert agency e di View Agency details
     * verso Search for agencies distavano 7 px. Si abbassa l'ovale piu' basso coinvolto, con tutto cio' che gli sta sotto, del doppio di
     * quanto manca (l'etichetta scende della meta' dello spostamento), e si ricalcolano le parentesi.
     */
    private static void separateBracketLabels(Plan plan, Collection<Node> all, Map<Link, Integer> brackets, int column0Width) {
        for (int iter = 0; iter < 8; iter++) {
            Link[] pair = null;
            int need = 0;
            List<Link> ls = new ArrayList<>(brackets.keySet());
            for (int i = 0; i < ls.size() && pair == null; i++) {
                int[] a = labelRect(plan, ls.get(i));
                if (a == null) continue;
                for (int j = i + 1; j < ls.size(); j++) {
                    int[] b = labelRect(plan, ls.get(j));
                    if (b == null) continue;
                    if (a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && Math.abs(a[1] - b[1]) < LABEL_H + 4) {
                        pair = new Link[]{ls.get(i), ls.get(j)};
                        need = LABEL_H + 4 - Math.abs(a[1] - b[1]);
                        break;
                    }
                }
            }
            if (pair == null) return;
            Box lowest = null;
            for (Link l : pair) {
                for (String ref : new String[]{l.from, l.to}) {
                    Box bx = plan.boxOf(ref);
                    if (bx != null && (lowest == null || bx.y > lowest.y)) lowest = bx;
                }
            }
            if (lowest == null) return;
            int threshold = lowest.y;
            int delta = 2 * need + 2;
            for (Node n : all) {
                if (n.box.y >= threshold) {
                    n.box.y += delta;
                    n.y += delta;
                }
            }
            setBracketWaypoints(plan, brackets, column0Width);
        }
    }

    /** Distanza minima fra due collegamenti diversi che toccano lo stesso ovale (px): piu' vicini, non si capisce quale arriva e quale parte. */
    static final int ENDS_APART = 10;

    /**
     * P-10.1.18 - Un ovale con una parentesi e un collegamento dritto. Una parentesi corta ha l'etichetta sul suo primo tratto, e VP la scrive
     * 20 px piu' sotto: addosso al collegamento dritto (Customers management, Insert a new customer: "Extend" sulla linea dell'include). E un
     * collegamento dritto in pendenza puo' toccare l'ovale accanto alla parentesi (Hotel stay, Calculate total bill). Si cercano le altezze
     * di partenza, le piu' vicine alle solite, che liberano le etichette e separano gli estremi.
     */
    private static void separateLanes(Plan plan, Map<Link, Integer> brackets, int column0Width) {
        for (UcBox oval : plan.useCases) {
            String ref = "uc:" + oval.ucId;
            List<Link> straight = new ArrayList<>();
            boolean bracket = false;
            for (Link l : plan.links) {
                if (l.kind == LinkKind.ASSOCIATION || !l.from.equals(ref) && !l.to.equals(ref)) continue;
                if (brackets.containsKey(l)) bracket = true;
                else straight.add(l);
            }
            if (!bracket || straight.isEmpty()) continue;
            double fit = Math.min(1, oval.h / 80.0), best = laneCost(plan, oval);
            int[] pick = null;
            for (int stub = -14; stub >= -30 && best > 0; stub -= 4) {
                for (int lane = -16; lane <= 16; lane += 4) {
                    setLanes(plan, brackets, column0Width, oval, straight, (int) Math.round(stub * fit), (int) Math.round(lane * fit));
                    double cost = laneCost(plan, oval) + (Math.abs(lane) - stub) / 100.0;
                    if (cost < best) {
                        best = cost;
                        pick = new int[]{(int) Math.round(stub * fit), (int) Math.round(lane * fit)};
                    }
                }
            }
            setLanes(plan, brackets, column0Width, oval, straight, pick == null ? null : pick[0], pick == null ? 0 : pick[1]);
        }
    }

    private static void setLanes(Plan plan, Map<Link, Integer> brackets, int column0Width, UcBox oval, List<Link> straight, Integer stub, int lane) {
        oval.stub = stub;
        for (Link o : straight) o.lane = lane;
        setBracketWaypoints(plan, brackets, column0Width);
    }

    private static double laneCost(Plan plan, UcBox oval) {
        double cost = 100 * labelsOnLines(plan);
        List<Link> mine = new ArrayList<>();
        for (Link l : plan.links) if (l.kind != LinkKind.ASSOCIATION && (l.from.equals("uc:" + oval.ucId) || l.to.equals("uc:" + oval.ucId))) mine.add(l);
        for (int i = 0; i < mine.size(); i++) {
            for (int j = i + 1; j < mine.size(); j++) {
                Link a = mine.get(i), b = mine.get(j);
                if (isBracket(plan, a) && isBracket(plan, b) && hubOf(a).equals(hubOf(b))) continue;         // arrivano insieme
                double[] p = endOn(plan, a, oval), q = endOn(plan, b, oval);
                cost += Math.max(0, ENDS_APART - Math.hypot(p[0] - q[0], p[1] - q[1]));
            }
        }
        return cost;
    }

    private static double[] endOn(Plan plan, Link l, UcBox oval) {
        List<double[]> pts = path(plan, l);
        return pts.get(l.from.equals("uc:" + oval.ucId) ? 0 : pts.size() - 1);
    }

    private static int labelsOnLines(Plan plan) {
        int n = 0;
        for (Link l : plan.links) n += linesOnLabel(plan, l).size();
        return n;
    }

    /** v8.4 - Un collegamento fra due use case disegnato come parentesi (ha punti intermedi e non e' un'associazione). */
    static boolean isBracket(Plan plan, Link l) {
        return l.kind != LinkKind.ASSOCIATION && !l.waypoints.isEmpty();
    }

    /**
     * v8.4 - Note di condizione delle parentesi: a destra del canale, oltre l'etichetta, centrate sul punto medio del connettore (dove VP
     * aggancia l'ancora); dall'alto in basso, ognuna spostata sotto la precedente se si sovrapporrebbero. Lo spazio e' riservato dal layout
     * ({@link #bracketRoom}).
     */
    private static void addBracketNotes(Plan plan) {
        List<Link> list = new ArrayList<>();
        for (Link l : plan.links) if (l.kind == LinkKind.EXTEND && l.hasNote() && isBracket(plan, l)) list.add(l);
        list.sort(Comparator.comparingDouble(l -> anchorPoint(plan, l)[1]));
        List<NoteBox> placed = new ArrayList<>();
        for (Link l : list) {
            double[] m = anchorPoint(plan, l);
            NoteBox nb = new NoteBox(noteText(l), l);
            nb.w = noteWidth(nb.text);
            nb.h = noteHeight(nb.text);
            nb.x = Math.max((int) Math.round(m[0]), l.waypoints.get(0)[0]) + NOTE_FROM_TRUNK;
            int base = (int) Math.round(m[1] - nb.h / 2.0);
            for (NoteBox other : placed) {
                if (nb.x < other.right() && other.x < nb.right() && base < other.bottom() + 6 && other.y < base + nb.h + 6) base = other.bottom() + 6;
            }
            // prima altezza (dal punto medio, poi sotto e sopra a passi di mezza nota) che nessun'altra linea attraversa e che non copre altre
            // note o forme; altrimenti la prima
            nb.y = base;
            plan.notes.add(nb);
            UcBox ext = plan.useCase(l.from.substring(3));
            Box holder = plan.system;
            int firstX = nb.x;
            int[] steps = {0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6, 7, -7, 8, -8, 9, -9, 10, -10};
            boolean found = false;
            int[] lineOnly = null;      // v9.1: prima posizione in cui solo l'ancora incrocia una linea (mai forme, note o etichette)
            // seconda e terza corsia piu' a destra se nella prima nessuna altezza e' libera (v9.1: tre corsie e dieci passi; con gli ovali
            // ausiliari senza compartimento Hotel stay si e' accorciato e la nota di Checkout non trovava piu' posto fuori dalle linee)
            for (int lane = 0; lane < 3 && !found; lane++) {
                for (int k : steps) {
                    nb.x = firstX + lane * (nb.w + 20);
                    nb.y = base + k * (NOTE_H / 2 + 4);
                    boolean overlap = false;
                    for (NoteBox other : placed) {
                        if (nb.x < other.right() && other.x < nb.right() && nb.y < other.bottom() + 6 && other.y < nb.bottom() + 6) overlap = true;
                    }
                    if (overlap || (holder != null && !contains(holder, nb))) continue;
                    if (crossedByAnyLink(plan, nb) || coversLabel(plan, nb)) continue;
                    List<String> hits = anchorCrossings(plan, nb);
                    if (hits.isEmpty()) {
                        found = true;
                        break;
                    }
                    boolean onlyLines = true;
                    for (String h : hits) onlyLines &= h.startsWith("linea ");
                    if (onlyLines && lineOnly == null) lineOnly = new int[]{nb.x, nb.y};
                }
            }
            // v9.1 - nessuna altezza libera dentro il subject: la nota scende sotto, e il subject si allunga per contenerla (Hotel stay: dal
            // fondo di Checkout partono la parentesi verso Calculate total bill e la linea verso View reservation details, e sopra ogni
            // ancora incrociava l'una o l'altra)
            for (int lane = 0; lane < 3 && !found && holder != null; lane++) {
                for (int k = 1; k <= 12; k++) {
                    nb.x = firstX + lane * (nb.w + 20);
                    nb.y = base + k * (NOTE_H / 2 + 4);
                    if (nb.x < holder.x || nb.right() > holder.right() || nb.y < holder.y) continue;
                    boolean overlap = false;
                    for (NoteBox other : placed) {
                        if (nb.x < other.right() && other.x < nb.right() && nb.y < other.bottom() + 6 && other.y < nb.bottom() + 6) overlap = true;
                    }
                    if (overlap || crossedByAnyLink(plan, nb) || !anchorCrossings(plan, nb).isEmpty()) continue;
                    found = true;
                    if (nb.bottom() + SUBJECT_BOTTOM_PAD > holder.bottom()) holder.h = nb.bottom() + SUBJECT_BOTTOM_PAD - holder.y;
                    break;
                }
            }
            if (!found && lineOnly != null) {
                nb.x = lineOnly[0];
                nb.y = lineOnly[1];
                found = true;
            }
            if (!found) {
                nb.x = firstX;
                nb.y = base;
            }
            placed.add(nb);
        }
    }

    /** Rettangolo occupato dalle parentesi (canali ed etichette), da tenere dentro il package proprio; null se non ce ne sono. */
    private static Box bracketExtent(Plan plan, Map<Link, Integer> brackets) {
        List<Box> parts = new ArrayList<>();
        for (Link l : brackets.keySet()) parts.add(waypointBox(l));
        return parts.isEmpty() ? null : union(parts);
    }

    /** Rettangolo dei punti intermedi di un collegamento, allargato di mezza etichetta. */
    private static Box waypointBox(Link l) {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE;
        for (int[] w : l.waypoints) {
            x0 = Math.min(x0, w[0]);
            y0 = Math.min(y0, w[1]);
            x1 = Math.max(x1, w[0]);
            y1 = Math.max(y1, w[1]);
        }
        Box b = new Box();
        b.x = x0 - LABEL_W / 2;
        b.y = y0;
        b.w = x1 - x0 + LABEL_W;
        b.h = Math.max(1, y1 - y0);
        return b;
    }

    /** Punto medio (per lunghezza) di una linea spezzata: VP vi mette l'etichetta e vi aggancia l'ancora della nota. */
    static double[] midpointOf(List<double[]> pts) {
        if (pts == null || pts.isEmpty()) return null;
        double total = 0;
        for (int i = 0; i + 1 < pts.size(); i++) total += Math.hypot(pts.get(i + 1)[0] - pts.get(i)[0], pts.get(i + 1)[1] - pts.get(i)[1]);
        double half = total / 2;
        for (int i = 0; i + 1 < pts.size(); i++) {
            double len = Math.hypot(pts.get(i + 1)[0] - pts.get(i)[0], pts.get(i + 1)[1] - pts.get(i)[1]);
            if (half <= len && len > 0) {
                double t = half / len;
                return new double[]{pts.get(i)[0] + (pts.get(i + 1)[0] - pts.get(i)[0]) * t, pts.get(i)[1] + (pts.get(i + 1)[1] - pts.get(i)[1]) * t};
            }
            half -= len;
        }
        return pts.get(pts.size() - 1);
    }

    // ------------------------------------------------------------------ v8.4 (P-8.3.1): percorsi delle associazioni

    /**
     * Il percorso di un collegamento come lo traccia VP: dal bordo della prima forma al bordo della seconda lungo la congiungente dei centri
     * oppure, se ha punti intermedi, verso il primo punto, attraverso i punti, fino al bordo della seconda forma. null se manca un estremo.
     */
    public static List<double[]> path(Plan plan, Link l) {
        Box a = plan.boxOf(l.from);
        Box b = plan.boxOf(l.to);
        if (a == null || b == null) return null;
        List<double[]> pts = new ArrayList<>();
        if (l.kind == LinkKind.ASSOCIATION) {                    // v9.0 (P-9.0.14): estremo sull'arco alto dell'ovale con compartimento
            if (l.waypoints.isEmpty()) {
                pts.add(hand(a));
                pts.add(attachPoint(b, hand(a)));
                return pts;
            }
            int[] last = l.waypoints.get(l.waypoints.size() - 1);
            pts.add(hand(a));
            for (int[] w : l.waypoints) pts.add(new double[]{w[0], w[1]});
            pts.add(attachPoint(b, new double[]{last[0], last[1]}));
            return pts;
        }
        if (l.waypoints.isEmpty()) {
            double[] p = {a.cx(), a.cy() + axis(a) + l.lane}, q = {b.cx(), b.cy() + axis(b) + l.lane};
            pts.add(exit(a, p, q));
            pts.add(exit(b, q, p));
            return pts;
        }
        int[] first = l.waypoints.get(0);
        int[] last = l.waypoints.get(l.waypoints.size() - 1);
        pts.add(exit(a, new double[]{a.cx(), first[1]}, new double[]{first[0], first[1]}));          // i tratti di una parentesi sono orizzontali
        for (int[] w : l.waypoints) pts.add(new double[]{w[0], w[1]});
        pts.add(exit(b, new double[]{b.cx(), last[1]}, new double[]{last[0], last[1]}));
        return pts;
    }

    /**
     * La mano destra dell'omino di VP (bordo destro, al 40% dell'altezza): da qui partono tutte le associazioni. Dal bordo verso il centro
     * dell'ovale, quelle ripide verso il basso passavano sul nome dell'attore (Menu management, run v10.1.6).
     */
    static double[] hand(Box actor) { return new double[]{actor.right(), actor.y + 0.4 * actor.h}; }

    /** Dove la semiretta che parte da {@code p}, dentro la forma, verso {@code q} ne attraversa il bordo. */
    static double[] exit(Box b, double[] p, double[] q) {
        double dx = q[0] - p[0], dy = q[1] - p[1];
        if (!(b instanceof UcBox)) return border(b, dx, dy);
        double a = b.w / 2.0, c = b.h / 2.0;
        double ox = (p[0] - b.cx()) / a, oy = (p[1] - b.cy()) / c, ux = dx / a, uy = dy / c;
        double A = ux * ux + uy * uy, B = ox * ux + oy * uy, C = ox * ox + oy * oy - 1;
        if (A == 0 || C >= 0) return border(b, dx, dy);
        double t = (-B + Math.sqrt(B * B - A * C)) / A;
        return new double[]{p[0] + dx * t, p[1] + dy * t};
    }

    /**
     * v9.0 (P-9.0.14) - Frazione dell'altezza, sopra il centro, a cui mira un'associazione verso un ovale con il compartimento "extension
     * points". VP separa il compartimento con una linea orizzontale: misurata sugli screenshot del run v8.5 (10 ovali) fra -0,17 e +0,25
     * volte l'altezza dal centro. Un'associazione quasi orizzontale che arriva a quell'altezza sembra continuare nella linea di separazione e
     * attraversare l'ovale (Commissioned rooms management, View Agency details; Menu management, View menu category details). L'estremo si
     * fissa sull'arco alto, a -0,32 volte l'altezza, nella parte di stereotipo e nome ({@link #attachPoint}).
     */
    static final double ASSOCIATION_AIM = 0.32;
    /** v9.1 - Frazione dell'altezza, sotto il centro, per le associazioni che arrivano da sotto: oltre la fascia (fino a +0,25). */
    static final double ASSOCIATION_AIM_LOW = 0.36;
    /** Fascia della linea del compartimento "extension points" misurata su VP (frazioni dell'altezza sopra e sotto il centro). */
    static final double SEPARATOR_BAND_UP = 0.17;
    static final double SEPARATOR_BAND_DOWN = 0.25;
    /** Pendenza sotto la quale una linea che arriva nella fascia si confonde con la linea di separazione (circa 25 gradi). */
    static final double SEPARATOR_SLOPE = 0.47;
    /**
     * v9.2 - Mezza altezza della fascia attorno alla linea del compartimento quando la sua posizione e' nota dal modello di VP
     * ({@link #separatorOffset}): lo scarto fra piano e disegno degli estremi (5-30 px, P-7.5.3) resta, ma la linea non e' piu' stimata.
     */
    static final int SEPARATOR_TOLERANCE = 12;

    /**
     * v9.2 - La fascia della linea del compartimento di un ovale, {sopra, sotto} rispetto al centro (px). Se il piano conosce il testo
     * dell'ovale ({@link #size}) la linea e' quella del modello di VP misurato al run v9.1, piu' o meno {@link #SEPARATOR_TOLERANCE};
     * altrimenti la fascia empirica della v9.0, fra -0,17 e +0,25 volte l'altezza (con 6 px di margine). Con il dimensionamento della v9.2 la
     * linea puo' stare sotto +0,25 (compartimento di una o due righe in un ovale basso), e la fascia fissa non la vedrebbe.
     */
    static double[] separatorBand(UcBox b) {
        if (b.compartmentLines != null) {
            double sep = separatorOffset(b.compartmentLines.size(), b.h);
            return new double[]{sep - SEPARATOR_TOLERANCE, sep + SEPARATOR_TOLERANCE};
        }
        return new double[]{-SEPARATOR_BAND_UP * b.h - 6, SEPARATOR_BAND_DOWN * b.h + 6};
    }

    /** true se lo use case mostra il compartimento "extension points" (e' il base di almeno un extend). */
    static boolean hasCompartment(Structure s, String ucId) {
        List<String> eps = s.extensionPoints.get(ucId);
        return eps != null && !eps.isEmpty();
    }

    /**
     * v9.0 (P-9.0.14) - L'estremo di un'associazione che arriva su {@code b} dal punto {@code from}. Per un ovale con il compartimento
     * "extension points": il punto dell'arco alto, a {@link #ASSOCIATION_AIM} volte l'altezza sopra il centro, sul lato rivolto a {@code from},
     * purche' la linea vi arrivi da fuori (la direzione d'arrivo entra nell'ellisse in quel punto: per la convessita' il resto del segmento
     * resta fuori dall'ovale). Altrimenti, e per ogni altra forma, il bordo verso il centro ({@link #border}).
     */
    static double[] attachPoint(Box b, double[] from) {
        double[] plain = border(b, from[0] - b.cx(), from[1] - b.cy());
        if (!(b instanceof UcBox) || !((UcBox) b).compartment) return plain;
        double a = b.w / 2.0;
        double c = b.h / 2.0;
        double[] band = separatorBand((UcBox) b);
        double dy = Math.min(-ASSOCIATION_AIM * b.h, band[0] - 6);
        // v9.1 - chi arriva da sotto il centro tocca l'arco basso, oltre la fascia della linea del compartimento (Customers management: con
        // gli attori distribuiti l'Hotel Manager sta sotto Search for customers e la linea, dal basso, arrivava nella fascia). v9.2: sotto la
        // linea del modello di VP, se e' piu' in basso di +0,36
        if (from[1] > b.cy()) dy = Math.max(ASSOCIATION_AIM_LOW * b.h, band[1] + 6);
        double k = dy / c;
        if (Math.abs(k) >= 1) return plain;
        double side = from[0] < b.cx() ? -1 : 1;
        double px = b.cx() + side * a * Math.sqrt(1 - k * k);
        double py = b.cy() + dy;
        double nx = (px - b.cx()) / (a * a);
        double ny = (py - b.cy()) / (c * c);
        double ddx = px - from[0];
        double ddy = py - from[1];
        return ddx * nx + ddy * ny < 0 ? new double[]{px, py} : plain;
    }

    /** Margine fra una linea instradata e gli ovali che aggira (px). */
    static final int ROUTE_CLEARANCE = 16;
    /**
     * v8.5 - Margine fra una linea (instradata o dritta) e le forme rettangolari che evita: note, etichette, attori (px). Al run v8.4 VP ha
     * tracciato gli estremi dei connettori a 5-30 px dal piano: con 4 px la linea Hotel Manager - Check-in finiva sul bordo di una nota.
     */
    static final int RECT_CLEARANCE = 14;
    /** Distanza dei punti di svolta dagli angoli degli ostacoli (px). */
    static final int ROUTE_CORNER = 18;
    /** Costo di una svolta, in px di lunghezza: a parita' si preferisce il percorso con meno svolte. */
    static final double ROUTE_BEND_COST = 80;

    /**
     * v8.4 (P-8.3.1) - Ogni associazione attore - use case che, dritta, passerebbe sopra un ovale, una nota, un'etichetta
     * {@code <<include>>}/{@code <<extend>>}, un altro attore, un package compatto o l'ancora di una nota, aggira gli ostacoli: percorso piu'
     * breve (con un costo per ogni svolta) sul grafo di visibilita' degli angoli degli ostacoli, dentro il System. Regola generale, nessuna
     * posizione cablata: l'associazione resta un segmento dritto quando non incontra nulla. Se nessun percorso esiste resta dritta e il
     * controllo di qualita' la segnala.
     * <p>Sostituisce l'allontanamento degli attori (fino a 480 px) della v7.x-v8.3: con un'associazione per ogni FP (v8.3) la pendenza non
     * bastava piu' e gli attori finivano lontanissimi dal System senza che le linee smettessero di attraversare gli ovali (run v8.3).</p>
     */
    static void routeAssociations(Plan plan) {
        List<Link> blocked = new ArrayList<>(), drawn = new ArrayList<>();
        for (Link l : plan.links) {
            if (l.kind != LinkKind.ASSOCIATION) continue;
            l.waypoints.clear();
            List<double[]> straight = path(plan, l);
            if (straight != null) (routeBlocked(plan, l, straight.get(0), straight.get(1)) ? blocked : drawn).add(l);
        }
        for (Link l : blocked) {
            List<int[]> route = findRoute(plan, l, drawn);
            if (route != null) l.waypoints.addAll(route);
            drawn.add(l);
        }
    }

    /**
     * v9.1 (P-9.1.5) - Distanza sotto la quale due punti di piega di associazioni diverse si confondono (px). Al run v9.0 (ristorante) le linee
     * dell'Hotel Manager e del Waiter piegavano nello stesso punto e da li' non si capiva piu' quale attore andasse a quale use case.
     */
    static final int SHARED_BEND = 10;
    /** v9.1 (P-9.1.5) - Costo, in px di lunghezza, di una piega gia' usata da un'altra associazione: meno di un giro intorno a un ovale (P-10.0.5). */
    static final double SHARED_BEND_COST = 250;
    /** v9.1 (P-9.1.5) - Passo con cui un angolo candidato si allontana dall'ostacolo, per offrire pieghe distinte a linee diverse (px). */
    static final int BEND_STEP = 16;

    /** Una piega che cade sulla linea di un'altra associazione, o su una sua piega: da li' non si capisce piu' quale linea prosegue. */
    private static boolean bendOnLine(Plan plan, double[] bend, List<Link> others) {
        for (Link o : others) {
            List<double[]> pts = path(plan, o);
            if (pts != null && distance(pts, bend[0], bend[1]) < SHARED_BEND) return true;
        }
        return false;
    }

    /**
     * v8.4 - Le note di condizione si scelgono quando le associazioni sono ancora dritte e occupano spazio che, instradate, lasciano libero:
     * si instrada, si ripiazzano le note sulle linee instradate (tenendo il nuovo piazzamento solo se il controllo di qualita' non peggiora)
     * e si instrada di nuovo attorno alle note.
     */
    static void routeNotesAndAssociations(Plan plan) {
        routeAssociations(plan);
        int before = check(plan).total();
        List<int[]> saved = new ArrayList<>();
        for (NoteBox nb : plan.notes) saved.add(new int[]{nb.x, nb.y});
        List<NoteBox> notes = new ArrayList<>(plan.notes);
        plan.notes.clear();
        addNotes(plan);
        routeAssociations(plan);
        if (check(plan).total() > before || !notesInsideHolders(plan)) {
            plan.notes.clear();
            for (int i = 0; i < notes.size(); i++) {
                notes.get(i).x = saved.get(i)[0];
                notes.get(i).y = saved.get(i)[1];
                plan.notes.add(notes.get(i));
            }
            routeAssociations(plan);
        }
    }

    /**
     * v9.0 - Il subject si stringe sul suo contenuto (ovali, note, parentesi, etichette), come faceva {@link #compactPackages} con il package
     * dell'area fino alla v8.5: a destra sempre; a sinistra solo se nessuna associazione ha punti intermedi, spostando gli attori dello
     * stesso tratto. Ogni passo si annulla se il controllo geometrico peggiora.
     */
    static void fitSubject(Plan plan) {
        if (plan.system.w <= 0 || plan.useCases.isEmpty()) return;
        List<Box> content = new ArrayList<>(plan.useCases);
        content.addAll(plan.notes);
        boolean routedAssociations = false;
        for (Link l : plan.links) {
            if (l.kind == LinkKind.ASSOCIATION) {
                routedAssociations |= !l.waypoints.isEmpty();
                continue;
            }
            if (l.kind == LinkKind.ACTOR_GENERALIZATION) continue;
            Box w = waypointBox(l);
            if (w != null) content.add(w);
            if (l.kind == LinkKind.INCLUDE || l.kind == LinkKind.EXTEND) {
                int[] r = labelRect(plan, l);
                if (r != null) {
                    Box lb = new Box();
                    lb.x = r[0];
                    lb.y = r[1];
                    lb.w = r[2];
                    lb.h = r[3];
                    content.add(lb);
                }
            }
        }
        Box c = union(content);
        int before = check(plan).total();
        int savedW = plan.system.w;
        int right = c.right() + SYS_PAD;
        if (right < plan.system.right()) {
            plan.system.w = right - plan.system.x;
            if (check(plan).total() > before) plan.system.w = savedW;
        }
        int left = c.x - SYS_PAD - SUBJECT_LEFT_PAD;
        if (left > plan.system.x && !routedAssociations) {
            int dx = left - plan.system.x;
            plan.system.x += dx;
            plan.system.w -= dx;
            for (ActorBox a : plan.actors) a.moveBy(dx, 0);
            if (check(plan).total() > before) {
                plan.system.x -= dx;
                plan.system.w += dx;
                for (ActorBox a : plan.actors) a.moveBy(-dx, 0);
            }
        }
    }

    /** Ogni nota sta dentro il subject. */
    private static boolean notesInsideHolders(Plan plan) {
        for (NoteBox nb : plan.notes) if (!contains(plan.system, nb)) return false;
        return true;
    }

    /** true se il segmento p-q dell'associazione {@code l} incontra un ostacolo (gli estremi della stessa associazione esclusi). */
    private static boolean routeBlocked(Plan plan, Link l, double[] p, double[] q) {
        Box from = plan.boxOf(l.from);
        Box to = plan.boxOf(l.to);
        for (UcBox u : plan.useCases) {
            if (u == to || u == from) continue;
            if (segmentHitsEllipseExact(p, q, u, ROUTE_CLEARANCE)) return true;
        }
        for (Box r : routeRectObstacles(plan, from, to)) {
            if (segmentHitsRectExact(p, q, r, RECT_CLEARANCE)) return true;
        }
        for (NoteBox nb : plan.notes) {
            double[][] seg = anchorSegment(plan, nb);
            if (seg != null && segmentsCross(p, q, seg[0], seg[1])) return true;
        }
        return false;
    }

    /** Ostacoli rettangolari di un'associazione: note, etichette di include/extend, altri attori. */
    private static List<Box> routeRectObstacles(Plan plan, Box from, Box to) {
        List<Box> out = new ArrayList<>(plan.notes);
        for (ActorBox a : plan.actors) if (a != from && a != to) out.add(a);
        for (Link o : plan.links) {
            int[] r = labelRect(plan, o);
            if (r == null) continue;
            Box rb = new Box();
            rb.x = r[0];
            rb.y = r[1];
            rb.w = r[2];
            rb.h = r[3];
            out.add(rb);
        }
        return out;
    }

    /**
     * Percorso minimo dal centro dell'attore al centro dello use case sul grafo di visibilita' degli angoli (allargati di
     * {@link #ROUTE_CORNER}) di ovali e ostacoli rettangolari, con i punti dentro il System. I segmenti si controllano per intero, dagli
     * estremi ai bordi delle forme: il primo e l'ultimo sono tagliati dal bordo della forma come in {@link #path}.
     */
    private static List<int[]> findRoute(Plan plan, Link l, List<Link> drawn) {
        Box from = plan.boxOf(l.from);
        Box to = plan.boxOf(l.to);
        List<double[]> nodes = new ArrayList<>();
        nodes.add(new double[]{from.cx(), from.cy()});
        nodes.add(attachPoint(to, hand(from)));   // v9.0 (P-9.0.14)
        List<Box> corners = new ArrayList<>();
        for (UcBox u : plan.useCases) if (u != to) corners.add(u);
        corners.addAll(routeRectObstacles(plan, from, to));
        Box sys = plan.system;
        for (Box b : corners) {
            int g = ROUTE_CORNER + (b instanceof UcBox ? ROUTE_CLEARANCE : RECT_CLEARANCE);
            double[][] base = {{b.x - g, b.y - g}, {b.right() + g, b.y - g}, {b.x - g, b.bottom() + g}, {b.right() + g, b.bottom() + g},
                    {b.cx(), b.y - g}, {b.cx(), b.bottom() + g}};
            // v9.1 (P-9.1.5) - ogni angolo anche allontanato dall'ostacolo di uno e due passi: linee diverse possono piegare in punti diversi.
            // Accanto al bordo del subject in diagonale non c'e' posto: li' la piega si sposta in verticale o verso l'ostacolo (P-10.0.5)
            List<double[]> cands = new ArrayList<>();
            for (double[] c : base) {
                double sx = Math.signum(c[0] - b.cx());
                double sy = Math.signum(c[1] - b.cy());
                for (int k = 0; k <= 2; k++) cands.add(new double[]{c[0] + sx * k * BEND_STEP, c[1] + sy * k * BEND_STEP});
                for (int dy : new int[]{-24, -12, 0, 12, 24}) for (int dx : new int[]{0, 24}) cands.add(new double[]{c[0] - sx * dx, c[1] + dy});
            }
            for (double[] c : cands) {
                if (c[0] <= sys.x + 4 || c[0] >= sys.right() - 4 || c[1] <= sys.y + SYS_HEADER || c[1] >= sys.bottom() - 4) continue;
                if (insideAnyObstacle(plan, c, from, to)) continue;
                nodes.add(c);
            }
        }
        int n = nodes.size();
        boolean[] onLine = new boolean[n];
        for (int i = 2; i < n; i++) onLine[i] = bendOnLine(plan, nodes.get(i), drawn);
        double[] dist = new double[n];
        int[] prev = new int[n];
        boolean[] done = new boolean[n];
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        Arrays.fill(prev, -1);
        dist[0] = 0;
        for (int iter = 0; iter < n; iter++) {
            int u = -1;
            for (int i = 0; i < n; i++) if (!done[i] && (u < 0 || dist[i] < dist[u])) u = i;
            if (u < 0 || dist[u] == Double.POSITIVE_INFINITY) break;
            if (u == 1) break;
            done[u] = true;
            for (int v = 1; v < n; v++) {
                if (done[v] || v == u) continue;
                double w = Math.hypot(nodes.get(v)[0] - nodes.get(u)[0], nodes.get(v)[1] - nodes.get(u)[1]) + (v == 1 ? 0 : ROUTE_BEND_COST)
                        + (onLine[v] ? SHARED_BEND_COST : 0);
                if (dist[u] + w >= dist[v]) continue;
                double[] p = u == 0 ? hand(from) : nodes.get(u);
                double[] q = v == 1 ? attachPoint(to, nodes.get(u)) : nodes.get(v);
                if (u == 0 && v == 1) continue;                         // il segmento dritto e' gia' bloccato
                if (routeBlocked(plan, l, p, q)) continue;
                for (Link o : drawn) for (int[] bend : o.waypoints) if (distance(Arrays.asList(p, q), bend[0], bend[1]) < SHARED_BEND) w += SHARED_BEND_COST;
                if (dist[u] + w >= dist[v]) continue;
                dist[v] = dist[u] + w;
                prev[v] = u;
            }
        }
        if (prev[1] < 0) return null;
        List<int[]> out = new ArrayList<>();
        for (int v = prev[1]; v > 0; v = prev[v]) out.add(0, new int[]{(int) Math.round(nodes.get(v)[0]), (int) Math.round(nodes.get(v)[1])});
        return out;
    }

    private static boolean insideAnyObstacle(Plan plan, double[] c, Box from, Box to) {
        for (UcBox u : plan.useCases) {
            double a = u.w / 2.0 + ROUTE_CLEARANCE;
            double b = u.h / 2.0 + ROUTE_CLEARANCE;
            double x = c[0] - u.cx();
            double y = c[1] - u.cy();
            if ((x * x) / (a * a) + (y * y) / (b * b) < 1.0) return true;
        }
        for (Box r : routeRectObstacles(plan, from, to)) {
            if (c[0] > r.x - RECT_CLEARANCE && c[0] < r.right() + RECT_CLEARANCE && c[1] > r.y - RECT_CLEARANCE && c[1] < r.bottom() + RECT_CLEARANCE) {
                return true;
            }
        }
        return false;
    }

    /** Intersezione esatta segmento - ellisse (allargata di {@code pad}): distanza minima dal centro nello spazio dell'ellisse unitaria. */
    static boolean segmentHitsEllipseExact(double[] p, double[] q, Box e, double pad) {
        double a = e.w / 2.0 + pad;
        double b = e.h / 2.0 + pad;
        double x0 = (p[0] - e.cx()) / a, y0 = (p[1] - e.cy()) / b;
        double dx = (q[0] - p[0]) / a, dy = (q[1] - p[1]) / b;
        double dd = dx * dx + dy * dy;
        double t = dd == 0 ? 0 : Math.max(0, Math.min(1, -(x0 * dx + y0 * dy) / dd));
        double cx = x0 + t * dx, cy = y0 + t * dy;
        return cx * cx + cy * cy < 1.0;
    }

    /** Intersezione esatta segmento - rettangolo allargato di {@code pad} (ritaglio di Liang-Barsky). */
    static boolean segmentHitsRectExact(double[] p, double[] q, Box r, double pad) {
        double x0 = r.x - pad, y0 = r.y - pad, x1 = r.right() + pad, y1 = r.bottom() + pad;
        double dx = q[0] - p[0], dy = q[1] - p[1];
        double t0 = 0, t1 = 1;
        double[] pp = {-dx, dx, -dy, dy};
        double[] qq = {p[0] - x0, x1 - p[0], p[1] - y0, y1 - p[1]};
        for (int i = 0; i < 4; i++) {
            if (pp[i] == 0) {
                if (qq[i] < 0) return false;
            } else {
                double t = qq[i] / pp[i];
                if (pp[i] < 0) t0 = Math.max(t0, t);
                else t1 = Math.min(t1, t);
                if (t0 > t1) return false;
            }
        }
        return true;
    }

    /** Tutto nel quadrante positivo, con i margini della cornice del diagramma. */
    private static void finish(Plan plan) {
        int minX = plan.system.x;
        int minY = plan.system.y;
        for (ActorBox a : plan.actors) {
            minX = Math.min(minX, a.x - Math.max(0, (a.name == null ? 0 : a.name.length() * CHAR_W - ACTOR_W) / 2));
            minY = Math.min(minY, a.y);
        }
        int dx = MARGIN - minX;
        int dy = MARGIN + FRAME_HEADER - minY;
        plan.system.moveBy(dx, dy);
        for (Box b : plan.packages) b.moveBy(dx, dy);
        for (Box b : plan.useCases) b.moveBy(dx, dy);
        for (Box b : plan.actors) b.moveBy(dx, dy);
        for (Box b : plan.notes) b.moveBy(dx, dy);
        for (Link l : plan.links) {
            for (int[] w : l.waypoints) {
                w[0] += dx;
                w[1] += dy;
            }
        }
    }

    // ------------------------------------------------------------------ controllo di qualita' (test e harness)

    /** Conteggi dei difetti grafici stimati sul piano (0 = diagramma pulito). */
    public static final class Quality {
        public int ovalOverlaps;
        public int lineThroughOval;
        public int labelOnOval;
        public int labelOverlaps;
        public int outsideContainer;
        /** v8.0 (P-7.5.2) - Ovali collegati che si sovrappongono in verticale solo marginalmente (VP traccia la freccia sul rettangolo). */
        public int marginalOverlaps;
        /** v8.0 (P-7.5.3) - Ancore di nota che attraversano un ovale o un'altra nota. */
        public int anchorThroughShape;
        /** v8.2 (P-8.1.2) - Package che si sovrappongono senza che uno contenga l'altro (nel piano e nel modello). */
        public int packageOverlaps;
        /** v8.2 (P-8.1.3) - Package piu' grandi del loro contenuto (vuoto oltre il margine in basso o a destra). */
        public int oversizedPackages;
        /**
         * v9.0 (P-9.0.14) - Associazioni che arrivano quasi orizzontali (pendenza sotto {@link #SEPARATOR_SLOPE}) nella fascia della linea che
         * separa il compartimento "extension points": su VP sembrano attraversare l'ovale.
         */
        public int separatorTouches;
        /** v9.1 (P-9.1.5) - Associazioni che piegano sulla linea di un'altra (entro {@link #SHARED_BEND} px). */
        public int sharedBends;
        /** v9.2 (P-9.1.17) - Righe di testo che escono da un ovale con il compartimento, nella disposizione di VP ({@link #textOutsideOval}). */
        public int textOutsideOval;
        /** P-10.1.18 - Etichette {@code <<include>>}/{@code <<extend>>} attraversate dalla linea di un altro collegamento. */
        public int labelOnLine;
        public final List<String> details = new ArrayList<>();

        public int total() {
            return ovalOverlaps + lineThroughOval + labelOnOval + labelOverlaps + outsideContainer + marginalOverlaps + anchorThroughShape
                    + packageOverlaps + oversizedPackages + separatorTouches + sharedBends + textOutsideOval + labelOnLine;
        }

        @Override
        public String toString() {
            return "sovrapposizioni ovali=" + ovalOverlaps + ", linee su ovali=" + lineThroughOval + ", etichette su ovali=" + labelOnOval
                    + ", etichette sovrapposte=" + labelOverlaps + ", fuori dal contenitore=" + outsideContainer
                    + ", sovrapposizioni marginali=" + marginalOverlaps + ", ancore su forme=" + anchorThroughShape
                    + ", package sovrapposti=" + packageOverlaps + ", package sovradimensionati=" + oversizedPackages
                    + ", associazioni sulla linea degli extension point=" + separatorTouches + ", pieghe condivise=" + sharedBends
                    + ", testo fuori dall'ovale=" + textOutsideOval + ", etichette sulla linea di un altro=" + labelOnLine;
        }
    }

    /**
     * Stima geometrica: ogni connettore e' il segmento fra i bordi dei due estremi lungo la congiungente dei centri (come lo traccia VP),
     * l'etichetta {@code <<include>>}/{@code <<extend>>} sta a meta' del segmento.
     */
    public static Quality check(Plan plan) {
        if (plan.kind == Kind.OVERVIEW) return PackageDiagramPlanner.check(plan);
        Quality q = new Quality();
        List<UcBox> ovals = plan.useCases;
        for (int i = 0; i < ovals.size(); i++) {
            for (int j = i + 1; j < ovals.size(); j++) {
                if (intersects(ovals.get(i), ovals.get(j), 4)) {
                    q.ovalOverlaps++;
                    q.details.add(plan.name + ": ovali sovrapposti " + ovals.get(i).ucId + " / " + ovals.get(j).ucId);
                }
            }
        }
        for (NoteBox nb : plan.notes) {
            if (coversLabel(plan, nb)) {
                q.labelOnOval++;
                q.details.add(plan.name + ": la nota '" + nb.text + "' copre un'etichetta <<include>>/<<extend>>");
            }
            for (UcBox u : ovals) {
                if (intersects(nb, u, 0)) {
                    q.ovalOverlaps++;
                    q.details.add(plan.name + ": la nota '" + nb.text + "' copre " + u.ucId);
                }
            }
        }
        for (UcBox u : ovals) {
            int out = textOutsideOval(u);
            if (out > 0) {
                q.textOutsideOval += out;
                q.details.add(plan.name + ": " + out + " righe del testo di " + u.ucId + " escono dall'ovale");
            }
        }
        for (UcBox u : ovals) {
            if (!contains(plan.system, u)) {
                q.outsideContainer++;
                q.details.add(plan.name + ": " + u.ucId + " fuori dal subject");
            }
        }
        for (NoteBox nb : plan.notes) {
            if (!contains(plan.system, nb)) {
                q.outsideContainer++;
                q.details.add(plan.name + ": la nota '" + nb.text.replace("\n", " / ") + "' fuori dal subject");
            }
        }
        List<Link> associations = new ArrayList<>();
        for (Link l : plan.links) if (l.kind == LinkKind.ASSOCIATION) associations.add(l);
        for (Link l : associations) {
            for (Link o : associations) {
                boolean shared = false;
                if (o != l) for (int[] p : l.waypoints) shared |= bendOnLine(plan, new double[]{p[0], p[1]}, Collections.singletonList(o));
                if (shared) {
                    q.sharedBends++;
                    q.details.add(plan.name + ": " + l + " piega sulla linea di " + o);
                }
            }
        }
        List<int[]> labels = new ArrayList<>();
        for (Link l : plan.links) {
            Box a = plan.boxOf(l.from);
            Box b = plan.boxOf(l.to);
            if (a == null || b == null) continue;
            if (a instanceof UcBox && b instanceof UcBox && a.x != b.x) {
                int ov = Math.min(a.bottom(), b.bottom()) - Math.max(a.y, b.y);
                if (ov > 0 && ov < MIN_LINKED_OVERLAP * Math.min(a.h, b.h)) {
                    q.marginalOverlaps++;
                    q.details.add(plan.name + ": " + l + " collega ovali sovrapposti in verticale per soli " + ov + " px");
                }
            }
            List<double[]> pts = path(plan, l);                  // v8.4: l'associazione puo' avere punti intermedi
            // v9.2 - le associazioni (linee continue, come la linea del compartimento) e le parentesi, a entrambi gli estremi: le parentesi
            // arrivano orizzontali entro 14 px dal centro. I collegamenti dritti tratteggiati non si contano: i loro estremi li sceglie VP
            // (P-7.5.3; Book a room, run v9.1: l'include verso Search for available rooms arriva 30 px piu' in basso del piano)
            boolean counted = l.kind == LinkKind.ASSOCIATION || isBracket(plan, l);
            for (int end = 0; end < 2 && pts.size() >= 2 && counted; end++) {
                Box eb = end == 0 ? a : b;
                if (!(eb instanceof UcBox) || !((UcBox) eb).compartment) continue;
                double[] e = end == 0 ? pts.get(0) : pts.get(pts.size() - 1);
                double[] next = end == 0 ? pts.get(1) : pts.get(pts.size() - 2);
                double slope = Math.abs(e[1] - next[1]) / Math.max(1, Math.abs(e[0] - next[0]));
                double rel = e[1] - eb.cy();
                double[] band = separatorBand((UcBox) eb);
                if (slope < SEPARATOR_SLOPE && rel > band[0] && rel < band[1]) {
                    q.separatorTouches++;
                    q.details.add(plan.name + ": " + l + " tocca quasi orizzontale la linea degli extension point di " + ((UcBox) eb).ucId);
                }
            }
            for (UcBox u : ovals) {
                if (u == a || u == b) continue;
                if (polylineHitsEllipse(pts, u, 2)) {
                    q.lineThroughOval++;
                    q.details.add(plan.name + ": " + l + " attraversa " + u.ucId);
                }
            }
            List<Box> solids = new ArrayList<>(plan.notes);
            solids.addAll(plan.actors);
            for (Box o : solids) {
                if (o == a || o == b) continue;
                // v8.1: anche la nota del connettore stesso (una nota attraversata dalla propria linea e' un difetto)
                if (polylineHitsRect(pts, o, 2)) {
                    q.lineThroughOval++;
                    q.details.add(plan.name + ": " + l + " attraversa " + (o instanceof NoteBox ? "la nota " + ((NoteBox) o).text
                            : "l'attore " + ((ActorBox) o).name));
                }
            }
            if (l.kind == LinkKind.INCLUDE || l.kind == LinkKind.EXTEND) {
                for (NoteBox nb : plan.notes) {
                    if (nb.link != l) continue;
                    for (String hit : anchorCrossings(plan, nb)) {
                        q.anchorThroughShape++;
                        q.details.add(plan.name + ": l'ancora della nota '" + nb.text.replace("\n", " / ") + "' attraversa " + hit);
                    }
                }
                int[] lab = labelRect(plan, l);
                for (Link o : linesOnLabel(plan, l)) {
                    q.labelOnLine++;
                    q.details.add(plan.name + ": l'etichetta di " + l + " sta sulla linea di " + o);
                }
                for (UcBox u : ovals) {
                    if (rectHitsEllipse(lab, u)) {
                        q.labelOnOval++;
                        q.details.add(plan.name + ": etichetta di " + l + " su " + u.ucId);
                    }
                }
                for (int[] o : labels) {
                    if (lab[0] < o[0] + o[2] && o[0] < lab[0] + lab[2] && lab[1] < o[1] + o[3] && o[1] < lab[1] + lab[3]) {
                        q.labelOverlaps++;
                        q.details.add(plan.name + ": etichette sovrapposte (" + l + ")");
                    }
                }
                labels.add(lab);
            }
        }
        return q;
    }

    static boolean intersects(Box a, Box b, int pad) {
        return a.x < b.right() + pad && b.x < a.right() + pad && a.y < b.bottom() + pad && b.y < a.bottom() + pad;
    }

    static boolean contains(Box outer, Box inner) {
        return inner.x >= outer.x && inner.y >= outer.y && inner.right() <= outer.right() && inner.bottom() <= outer.bottom();
    }

    /** Punto del bordo (ellisse per gli use case, rettangolo per il resto) nella direzione (dx, dy) dal centro. */
    static double[] border(Box b, double dx, double dy) {
        double cx = b.cx();
        double cy = b.cy();
        if (dx == 0 && dy == 0) return new double[]{cx, cy};
        double a = b.w / 2.0;
        double c = b.h / 2.0;
        double t;
        if (b instanceof UcBox) {
            t = 1.0 / Math.sqrt((dx * dx) / (a * a) + (dy * dy) / (c * c));
        } else {
            double tx = dx == 0 ? Double.POSITIVE_INFINITY : a / Math.abs(dx);
            double ty = dy == 0 ? Double.POSITIVE_INFINITY : c / Math.abs(dy);
            t = Math.min(tx, ty);
        }
        return new double[]{cx + dx * t, cy + dy * t};
    }

    static boolean segmentHitsEllipse(double x0, double y0, double x1, double y1, Box e, double pad) {
        double a = e.w / 2.0 + pad;
        double b = e.h / 2.0 + pad;
        double cx = e.cx();
        double cy = e.cy();
        int steps = 64;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            double x = x0 + (x1 - x0) * t - cx;
            double y = y0 + (y1 - y0) * t - cy;
            if ((x * x) / (a * a) + (y * y) / (b * b) < 1.0) return true;
        }
        return false;
    }

    /** v8.4 - Una linea spezzata (punti consecutivi) incontra l'ellisse? */
    static boolean polylineHitsEllipse(List<double[]> pts, Box e, double pad) {
        if (pts == null) return false;
        for (int i = 0; i + 1 < pts.size(); i++) {
            if (segmentHitsEllipse(pts.get(i)[0], pts.get(i)[1], pts.get(i + 1)[0], pts.get(i + 1)[1], e, pad)) return true;
        }
        return false;
    }

    /** v8.4 - Una linea spezzata (punti consecutivi) incontra il rettangolo? */
    static boolean polylineHitsRect(List<double[]> pts, Box r, double pad) {
        if (pts == null) return false;
        for (int i = 0; i + 1 < pts.size(); i++) {
            if (segmentHitsRect(pts.get(i)[0], pts.get(i)[1], pts.get(i + 1)[0], pts.get(i + 1)[1], r, pad)) return true;
        }
        return false;
    }

    static boolean segmentHitsRect(double x0, double y0, double x1, double y1, Box r, double pad) {
        int steps = 64;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            double x = x0 + (x1 - x0) * t;
            double y = y0 + (y1 - y0) * t;
            if (x > r.x - pad && x < r.right() + pad && y > r.y - pad && y < r.bottom() + pad) return true;
        }
        return false;
    }

    static boolean rectHitsEllipse(int[] r, Box e) {
        double a = e.w / 2.0;
        double b = e.h / 2.0;
        double cx = e.cx();
        double cy = e.cy();
        double nx = Math.max(r[0], Math.min(cx, r[0] + r[2]));
        double ny = Math.max(r[1], Math.min(cy, r[1] + r[3]));
        double x = nx - cx;
        double y = ny - cy;
        return (x * x) / (a * a) + (y * y) / (b * b) < 1.0;
    }
}
