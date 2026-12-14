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
 * v7.4 - PIANIFICATORE dei diagrammi use case: struttura (quali diagrammi, quali package, quali viste) e geometria COMPLETA di ogni
 * diagramma, calcolate PRIMA di toccare Visual Paradigm. Non usa alcuna API di VP: e' puro Java, deterministico (stesso modello = stesso
 * piano) e verificabile con i test.
 *
 * <h3>Perche' esiste (causa delle etichette "volanti" fino alla v7.3)</h3>
 * Il generatore disegnava in modo incrementale: forme su una griglia provvisoria, connettori creati SUBITO (VP fissava la posizione delle
 * etichette {@code <<include>>}/{@code <<extend>>} su quella geometria), poi un layout finale spostava le forme. Le etichette restavano dove
 * erano nate. Ora il piano fissa ogni coordinata in anticipo; il generatore crea le forme gia' nella posizione definitiva e SOLO DOPO i
 * connettori, cosi' VP colloca ogni etichetta sulla geometria finale e nessuno la sposta piu'.
 *
 * <h3>Regole di struttura (UML 2.x, decise sul documento, mai sui nomi)</h3>
 * <ul>
 *   <li><b>Un solo System</b> in ogni diagramma: e' sempre la stessa istanza {@code ISystem} (il nome del software).</li>
 *   <li><b>Diagramma di sottosistema</b> (intestazione di livello 1, es. "GES - Master data"): dentro il System le forme dei package delle
 *       aree; gli use case delle aree "inline" (intestazione di livello 2 che E' essa stessa uno use case: F-SOG-03 = UC-SOG-03) stanno
 *       direttamente nel sottosistema.</li>
 *   <li><b>Diagramma di area</b>: System &gt; package dell'area (eventualmente dentro il package padre, vedi annidamento) &gt; i suoi use
 *       case. Uno use case di un altro package compare come vista ausiliaria DENTRO la forma del SUO package, sempre dentro il System.</li>
 *   <li><b>Annidamento</b>: l'area A e' figlia dell'area B dello STESSO sottosistema se ogni use case radice di A (non incluso ne' estensione
 *       dentro A) ESTENDE uno use case di B, e B e' unica (Room services management dentro Room management). Un {@code <<include>>} non
 *       basta: dice che B usa un servizio di A, non che A appartiene a B.</li>
 *   <li><b>Associazioni</b>: attore - use case solo per i punti di ingresso del package (concreti, non frammenti, non inclusi ne' estensioni
 *       di uno use case dello STESSO package). Gli attori ereditano le associazioni (padre astratto, attore padre): mai ridondanze.</li>
 * </ul>
 *
 * <h3>Geometria</h3>
 * Layout "ad albero orizzontale": attori a sinistra, use case radice (associati) nella colonna 0 allineati a sinistra, inclusi/estensioni
 * nelle colonne successive. Ogni sotto-albero occupa una fascia orizzontale propria; i nodi ausiliari (altri package) stanno a destra, nella
 * fascia del nodo che li usa, con le linee orizzontali in una fascia che non contiene altri ovali. Gli ovali sono dimensionati per contenere
 * stereotipo, nome e compartimento degli extension point.
 */
public final class DiagramPlanner {

    // ------------------------------------------------------------------ costanti geometriche (pixel di VP)

    static final int MARGIN = 40;
    /** Spazio per il pentagono della cornice del diagramma. */
    static final int FRAME_HEADER = 40;
    static final int SYS_HEADER = 44;
    static final int SYS_PAD = 30;
    static final int PKG_HEADER = 36;
    static final int PKG_PAD = 24;
    static final int BOX_GAP = 34;
    /** Spazio orizzontale fra due colonne di ovali: ci sta l'etichetta {@code <<extend>>} (~70 px) con margine. */
    static final int GAP_X = 150;
    static final int GAP_Y = 44;
    /** Distanza fra il package proprio e i package ausiliari a destra. */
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

    // ------------------------------------------------------------------ piano

    public enum Kind { SUBSYSTEM, AREA }

    public enum LinkKind {
        /** attore -&gt; use case. */
        ASSOCIATION,
        /** attore -&gt; package (diagrammi di sottosistema e package figli). */
        PACKAGE_LINK,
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

    /** Forma di un package. {@code parentKey} null = direttamente nel System. */
    public static final class PackageBox extends Box {
        public final String areaId;
        public final String name;
        public String parentKey;
        /** true = forma compatta (solo il nome), senza contenuto. */
        public final boolean collapsed;
        /** true = vista ausiliaria (il package non e' quello del diagramma). */
        public final boolean auxiliary;

        PackageBox(String areaId, String name, boolean collapsed, boolean auxiliary) {
            this.areaId = areaId;
            this.name = name;
            this.collapsed = collapsed;
            this.auxiliary = auxiliary;
        }
    }

    /** Ovale di uno use case. {@code containerKey} = areaId del package che lo contiene, null = direttamente nel System. */
    public static final class UcBox extends Box {
        public final String ucId;
        public String containerKey;
        public final boolean auxiliary;
        /** Posizione della nota di condizione (se c'e'): sotto l'ovale invece che sopra. */
        boolean noteBelow;

        UcBox(String ucId, String containerKey, boolean auxiliary) {
            this.ucId = ucId;
            this.containerKey = containerKey;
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

    /** Un connettore del diagramma. Riferimenti: "uc:ID", "pkg:AREAID", "actor:KEY". */
    public static final class Link {
        public final LinkKind kind;
        public final String from;
        public final String to;
        /** Solo per EXTEND: condizione (es. "actor Operator"), null se non c'e'. */
        public String condition;
        /** Solo per EXTEND: nome dell'extension point del base usato da questa estensione (nome dell'estensione). */
        public String extensionPoint;
        /**
         * v8.4 (P-8.3.1) - Solo per ASSOCIATION: punti intermedi {x, y} del percorso che aggira ovali, note, etichette e attori; vuota = segmento
         * dritto. Calcolati da {@link #routeAssociations}, passati a VP come punti del connettore.
         */
        public final List<int[]> waypoints = new ArrayList<>();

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
            sb.append("|P").append(b.areaId).append('/').append(b.name).append('/').append(b.parentKey).append('/').append(b.collapsed)
              .append('/').append(b.auxiliary).append(b);
        }
        for (UcBox b : p.useCases) sb.append("|U").append(b.ucId).append('/').append(b.containerKey).append('/').append(b.auxiliary).append(b);
        for (ActorBox b : p.actors) sb.append("|A").append(b.key).append('/').append(b.name).append(b);
        for (Link l : p.links) {
            sb.append("|L").append(l).append('/').append(l.extensionPoint);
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

        /** Il rettangolo di un riferimento "uc:", "pkg:", "actor:" (null se non c'e'). */
        public Box boxOf(String ref) {
            if (ref.startsWith("uc:")) return useCase(ref.substring(3));
            if (ref.startsWith("pkg:")) return pkg(ref.substring(4));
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

    private static final Pattern STEP_PREFIX = Pattern.compile(
            "(?i)^step\\s*(?:no\\.?|n\\.?|nr\\.?|number|#)?\\s*\\d+[a-z]?(?:\\.\\w+)*\\s*[-\u2013\u2014:.]\\s*");

    /**
     * Come si legge un extension point dentro l'ovale: "Step No. 6 - View room details" -&gt; "View room details" (il numero del passo resta
     * nella descrizione; nel compartimento allungava ogni riga).
     */
    public static String extensionPointLabel(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        String stripped = STEP_PREFIX.matcher(trimmed).replaceFirst("").trim();
        return stripped.isEmpty() ? trimmed : stripped;
    }

    /** "F-SOG-03" / "UC-SOG-03" -&gt; "SOG-03". */
    static String codeOf(String id) {
        return id == null ? "" : AREA_CODE_PREFIX.matcher(id).replaceFirst("").trim().toUpperCase(Locale.ROOT);
    }

    /** Struttura derivata dal modello: sottosistemi, aree inline, annidamento, relazioni. */
    public static final class Structure {
        public final List<String> subsystems = new ArrayList<>();
        public final Map<String, List<FunctionalArea>> areasOf = new LinkedHashMap<>();
        public final Set<String> inlineAreas = new LinkedHashSet<>();
        /** areaId -&gt; areaId del package padre (annidamento). */
        public final Map<String, String> nestingParent = new LinkedHashMap<>();
        final Map<String, UseCase> useCases = new LinkedHashMap<>();
        final Map<String, FunctionalArea> areaById = new LinkedHashMap<>();
        final List<Rel> relations = new ArrayList<>();
        /** ucId base -&gt; etichette dei suoi extension point (nomi delle estensioni). */
        final Map<String, List<String>> extensionPoints = new HashMap<>();

        public boolean isInline(String areaId) {
            return inlineAreas.contains(areaId);
        }

        /** Le aree figlie (annidate) di {@code areaId}, in ordine di documento. */
        public List<String> childrenOf(String areaId) {
            List<String> out = new ArrayList<>();
            for (Map.Entry<String, String> e : nestingParent.entrySet()) if (e.getValue().equals(areaId)) out.add(e.getKey());
            return out;
        }

        /** Catena dei package padre (dal piu' vicino), mai l'area stessa. */
        public List<String> ancestorsOf(String areaId) {
            List<String> out = new ArrayList<>();
            String cur = nestingParent.get(areaId);
            while (cur != null && !out.contains(cur) && !cur.equals(areaId)) {
                out.add(cur);
                cur = nestingParent.get(cur);
            }
            return out;
        }

        /** Il "package" (area non inline) che possiede lo use case; per un'area inline: null (lo possiede il sottosistema). */
        public String packageOf(String ucId) {
            UseCase uc = useCases.get(ucId);
            if (uc == null || uc.areaId == null) return null;
            return inlineAreas.contains(uc.areaId) ? null : uc.areaId;
        }

        public FunctionalArea area(String areaId) {
            return areaById.get(areaId);
        }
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
                    String label = extensionPointLabel(uc.name);
                    if (!eps.contains(label)) eps.add(label);
                }
            }
            for (String child : uc.generalizesIds) {
                if (s.useCases.containsKey(child) && !child.equals(uc.id)) s.relations.add(new Rel(LinkKind.UC_GENERALIZATION, uc.id, child, uc.id));
            }
        }
        // aree inline: l'intestazione di livello 2 e' essa stessa lo (unico) use case (F-SOG-03 / UC-SOG-03)
        for (FunctionalArea area : s.areaById.values()) {
            if (area.subsystem == null || area.subsystem.isBlank() || area.useCases().size() != 1) continue;
            UseCase only = area.useCases().get(0);
            if (!codeOf(area.id).isEmpty() && codeOf(area.id).equals(codeOf(only.id))) s.inlineAreas.add(area.id);
        }
        computeNesting(s);
        // un sottosistema con un solo elemento di primo livello non ha un proprio diagramma: le sue aree "inline" tornano aree normali
        // (con package e diagramma propri), altrimenti il loro use case non comparirebbe in alcun diagramma
        boolean changed = false;
        for (String sub : s.subsystems) {
            if (topLevelCount(s, sub) >= 2) continue;
            for (FunctionalArea a : s.areasOf.get(sub)) changed |= s.inlineAreas.remove(a.id);
        }
        if (changed) {
            s.nestingParent.clear();
            computeNesting(s);
        }
        return s;
    }

    /** Annidamento dei package (vedi javadoc della classe): solo {@code <<extend>>} verso un'unica area dello stesso sottosistema. */
    private static void computeNesting(Structure s) {
        for (FunctionalArea a : s.areaById.values()) {
            if (s.isInline(a.id) || a.subsystem == null || a.subsystem.isBlank()) continue;
            Set<String> roots = new LinkedHashSet<>();
            for (UseCase uc : a.useCases()) if (isPackageRoot(s, uc.id)) roots.add(uc.id);
            if (roots.isEmpty()) continue;
            String candidate = null;
            boolean ok = true;
            for (String r : roots) {
                Set<String> hosts = new LinkedHashSet<>();
                for (Rel rel : s.relations) {
                    // solo l'ESTENSIONE rende un package "figlio": un <<include>> dice che B usa un servizio di A, non che A appartiene a B
                    if (!rel.downstream.equals(r) || rel.kind != LinkKind.EXTEND) continue;
                    UseCase up = s.useCases.get(rel.upstream);
                    if (up == null || up.areaId == null || up.areaId.equals(a.id) || s.isInline(up.areaId)) continue;
                    FunctionalArea host = s.areaById.get(up.areaId);
                    if (host != null && a.subsystem.trim().equals(host.subsystem == null ? "" : host.subsystem.trim())) hosts.add(host.id);
                }
                if (hosts.size() != 1) { ok = false; break; }
                String h = hosts.iterator().next();
                if (candidate == null) candidate = h;
                else if (!candidate.equals(h)) { ok = false; break; }
            }
            if (ok && candidate != null && !a.id.equals(s.nestingParent.get(candidate))) s.nestingParent.put(a.id, candidate);
        }
    }

    /**
     * Il "package" logico dello use case per le regole di associazione: l'area; per gli use case delle aree inline il sottosistema (sono
     * tutti figli diretti del package del sottosistema, come Calculate total bill e Print total bill in Hotel stay).
     */
    static String scopeOf(Structure s, String ucId) {
        UseCase uc = s.useCases.get(ucId);
        if (uc == null) return "";
        if (uc.areaId != null && s.isInline(uc.areaId)) {
            FunctionalArea a = s.area(uc.areaId);
            return "sub:" + (a == null || a.subsystem == null ? "" : a.subsystem.trim());
        }
        return uc.areaId == null ? "" : uc.areaId;
    }

    /** true se lo use case e' un punto di ingresso del suo package: non incluso e non estensione di uno use case dello STESSO package. */
    static boolean isPackageRoot(Structure s, String ucId) {
        String scope = scopeOf(s, ucId);
        for (Rel rel : s.relations) {
            if (!rel.downstream.equals(ucId) || rel.kind == LinkKind.UC_GENERALIZATION) continue;
            if (s.useCases.containsKey(rel.upstream) && scope.equals(scopeOf(s, rel.upstream))) return false;
        }
        return true;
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
    static int[] useCaseSize(UseCase uc, List<String> extensionPoints, boolean showStereotypes) {
        int maxChars = 0;
        int lines = 0;
        if (showStereotypes && uc.isMeasurable()) {
            // v8.1 (P-8.0.3): stereotipo di classificazione + UNA riga di tagged value, "{cfp = N}" (la sola visibile sulla master view;
            // VP scrive ogni tagged value su una riga, fra graffe: run v8.0)
            maxChars = Math.max(maxChars, ("<<" + MEASURE_STEREOTYPE + ">>").length());
            lines++;
            maxChars = Math.max(maxChars, VISIBLE_TAG_SAMPLE.length());
            lines++;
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

    static int[] packageSize(String name) {
        int maxChars = 0;
        List<String> lines = wrap(name, 22);
        for (String l : lines) maxChars = Math.max(maxChars, l.length());
        return new int[]{round10(Math.max(160, maxChars * CHAR_W + 50)), round10(Math.max(90, PKG_HEADER + lines.size() * LINE_H + 30))};
    }

    private static int round10(int v) {
        return ((v + 9) / 10) * 10;
    }

    // ------------------------------------------------------------------ pianificazione

    /** Tutti i diagrammi del progetto, in ordine di documento (sottosistema, poi le sue aree). */
    public static List<Plan> planAll(CosmicJsonModel model) {
        Structure s = analyze(model);
        List<Plan> out = new ArrayList<>();
        for (Map.Entry<String, List<FunctionalArea>> e : s.areasOf.entrySet()) {
            String sub = e.getKey();
            if (!sub.isEmpty() && topLevelCount(s, sub) >= 2) out.add(planSubsystem(model, s, sub));
            for (FunctionalArea area : e.getValue()) {
                if (s.isInline(area.id)) continue;
                out.add(planArea(model, s, area));
            }
        }
        return out;
    }

    /** Elementi di primo livello del sottosistema: aree non inline e non annidate + use case inline. */
    static int topLevelCount(Structure s, String sub) {
        int n = 0;
        for (FunctionalArea a : s.areasOf.getOrDefault(sub, Collections.emptyList())) {
            if (s.isInline(a.id)) n += a.useCases().size();
            else if (!s.nestingParent.containsKey(a.id)) n++;
        }
        return n;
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
        /** Larghezza della nota di condizione sotto l'ovale (0 = nessuna nota). */
        int noteW;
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

    /** Diagramma di un'area: System &gt; [package padre &gt;] package dell'area &gt; use case; ausiliari nei loro package a destra. */
    static Plan planArea(CosmicJsonModel model, Structure s, FunctionalArea area) {
        Plan plan = new Plan("area:" + area.id, area.name == null || area.name.isBlank() ? area.label() : area.name.trim(), Kind.AREA, area.id);
        LinkedHashMap<String, Node> nodes = new LinkedHashMap<>();
        Set<String> own = new LinkedHashSet<>();
        for (UseCase uc : area.useCases()) own.add(uc.id);

        PackageBox ownBox = new PackageBox(area.id, plan.name, false, false);
        plan.packages.add(ownBox);
        for (String ucId : own) {
            UseCase uc = s.useCases.get(ucId);
            UcBox b = new UcBox(ucId, area.id, false);
            int[] size = useCaseSize(uc, s.extensionPoints.get(ucId), true);
            b.w = size[0];
            b.h = size[1];
            plan.useCases.add(b);
            nodes.put("uc:" + ucId, new Node("uc:" + ucId, b, "own"));
        }
        // package figli (annidati): forma compatta dentro il package dell'area
        for (String childArea : s.childrenOf(area.id)) {
            FunctionalArea ca = s.area(childArea);
            PackageBox pb = new PackageBox(childArea, ca.name, true, false);
            pb.parentKey = area.id;
            int[] size = packageSize(ca.name);
            pb.w = size[0];
            pb.h = size[1];
            plan.packages.add(pb);
            nodes.put("pkg:" + childArea, new Node("pkg:" + childArea, pb, "own"));
        }
        addRelationsAndAuxiliaries(plan, s, nodes, own, area.id);
        // i package figli sono radici del layout (in fondo): l'attore li raggiunge senza attraversare ovali
        layoutAndBox(plan, s, nodes, area.id, s.ancestorsOf(area.id));
        addActors(plan, s, model, own, area);
        addNotes(plan);
        compactPackages(plan);
        routeNotesAndAssociations(plan);
        finish(plan);
        return plan;
    }

    /**
     * Diagramma di sottosistema: System &gt; package delle aree + use case delle aree inline.
     * <p>v8.4 (P-8.4.1) - Ogni package di primo livello mostra i suoi use case d'ingresso (FP che sono punti d'ingresso dell'area), viste
     * dello stesso elemento del modello, e gli attori vi sono associati come nel modello. Fino alla v8.3 i package erano forme compatte e,
     * tolto il collegamento attore - package (non ben formato [OMG 18.1.3]), i diagrammi Master data, Booking e Restaurant restavano senza
     * attori: una vista d'insieme che non diceva chi usa quale area. Un package senza use case d'ingresso resta compatto.</p>
     */
    static Plan planSubsystem(CosmicJsonModel model, Structure s, String sub) {
        Plan plan = new Plan("sub:" + sub, subsystemDisplayName(sub), Kind.SUBSYSTEM, sub);
        LinkedHashMap<String, Node> nodes = new LinkedHashMap<>();
        Set<String> own = new LinkedHashSet<>();
        Set<String> entryIds = new LinkedHashSet<>();
        for (FunctionalArea a : s.areasOf.get(sub)) {
            if (s.isInline(a.id)) {
                for (UseCase uc : a.useCases()) {
                    own.add(uc.id);
                    UcBox b = new UcBox(uc.id, null, false);
                    int[] size = useCaseSize(uc, s.extensionPoints.get(uc.id), true);
                    b.w = size[0];
                    b.h = size[1];
                    plan.useCases.add(b);
                    nodes.put("uc:" + uc.id, new Node("uc:" + uc.id, b, "own"));
                }
            } else if (!s.nestingParent.containsKey(a.id)) {
                List<UseCase> entries = new ArrayList<>();
                for (UseCase uc : a.useCases()) if (isAssociable(s, uc) && isPackageRoot(s, uc.id)) entries.add(uc);
                if (entries.isEmpty()) {
                    PackageBox pb = new PackageBox(a.id, a.name, true, false);
                    int[] size = packageSize(a.name);
                    pb.w = size[0];
                    pb.h = size[1];
                    plan.packages.add(pb);
                    nodes.put("pkg:" + a.id, new Node("pkg:" + a.id, pb, "own"));
                    continue;
                }
                for (UseCase uc : entries) {
                    UcBox b = new UcBox(uc.id, a.id, true);
                    int[] size = useCaseSize(uc, s.extensionPoints.get(uc.id), false);
                    b.w = size[0];
                    b.h = size[1];
                    plan.useCases.add(b);
                    nodes.put("uc:" + uc.id, new Node("uc:" + uc.id, b, a.id));
                    entryIds.add(uc.id);
                }
            }
        }
        addRelationsAndAuxiliaries(plan, s, nodes, own, null);
        layoutAndBox(plan, s, nodes, null, Collections.emptyList());
        addSubsystemActors(plan, s, model, sub, own, entryIds);
        addNotes(plan);
        compactPackages(plan);
        routeNotesAndAssociations(plan);
        finish(plan);
        return plan;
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
                String pkg = s.packageOf(end);
                String group = pkg == null ? "sub:" + (uc.subsystem == null ? "" : uc.subsystem) : pkg;
                UcBox b = new UcBox(end, pkg, true);
                int[] size = useCaseSize(uc, s.extensionPoints.get(end), false);
                b.w = size[0];
                b.h = size[1];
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
                if (link.condition != null && down.own()) {
                    down.noteSpace = NOTE_GAP + NOTE_H;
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
     * <p>Fino alla v8.2 la condizione era "{actor X}" quando gli attori dell'estensione erano un sottoinsieme di quelli del base, come nel
     * disegno di Reservation management del documento: non e' una condizione sullo stato del base.</p>
     */
    static String extendCondition(UseCase extension, UseCase base, Structure s) {
        return extension == null ? null : stateCondition(extension.entryCondition);
    }

    /** v8.3 - Clausole di stato di una Entry Condition (separate da "AND", maiuscolo come nel documento), senza riferimenti a use case. */
    static String stateCondition(String entryCondition) {
        if (entryCondition == null || entryCondition.isBlank() || entryCondition.contains(" OR ")) return null;
        List<String> kept = new ArrayList<>();
        for (String clause : entryCondition.replaceAll("[\\s\\u00a0]+", " ").trim().split("\\s+AND\\s+")) {
            String c = clause.trim().replaceAll("[\\s.;]+$", "");
            if (c.isEmpty() || UC_REFERENCE.matcher(c).find() || LOGGED_IN.matcher(c).find()) continue;
            kept.add(c);
        }
        return kept.isEmpty() ? null : String.join(" and ", kept);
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

    private static void layoutAndBox(Plan plan, Structure s, LinkedHashMap<String, Node> nodes, String ownArea, List<String> ancestors) {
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
            if (l.kind == LinkKind.EXTEND && a != null && b != null && pinned.contains(a) && pinned.contains(b)) {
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
        // diagramma di sottosistema: prima i package delle aree, poi gli use case inline; diagramma di area: prima gli use case, poi i package
        // figli (radici: l'attore li raggiunge con una linea libera)
        final boolean packagesFirst = ownArea == null;
        roots.sort(Comparator.comparingInt(n -> n.ref.startsWith("pkg:") == packagesFirst ? 0 : 1));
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
        Map<Link, Integer> brackets = bracketLevels(plan, pinned, nodes);
        int bracketRoom = bracketRoom(plan, brackets);
        int x = 0;
        int[] colX = new int[maxCol + 1];
        for (int c = 0; c <= maxCol; c++) {
            colX[c] = x;
            x += colW[c] + (c < maxCol ? GAP_X + (noteW[c + 1] > 0 ? Math.max(0, noteW[c + 1] - GAP_X / 2) : 0) : 0);
            if (c == 0) x += bracketRoom;
        }
        for (Node n : ownNodes) n.box.x = colX[n.col];
        for (Node n : nodes.values()) n.box.y = (int) Math.round(n.y);
        if (maxCol == 0) x += bracketRoom;
        setBracketWaypoints(plan, brackets, colW[0]);
        int ownRight = x;
        int ownLeft = 0;
        // contenuto proprio: per un'area va nel package; per un sottosistema direttamente nel System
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
                r.h = NOTE_GAP + NOTE_H;
                ownContent.add(r);
            }
        }
        Box bracketBox = bracketExtent(plan, brackets);
        if (bracketBox != null) ownContent.add(bracketBox);
        PackageBox ownBox = ownArea == null ? null : plan.pkg(ownArea);
        // gli antenati (package padre) racchiudono il package proprio e i loro use case ausiliari, subito a destra.
        // v8.2 (P-8.1.2) - si parte dal bordo destro REALE del contenuto proprio, che comprende lo spazio riservato alle note: dalla v8.0 una
        // nota puo' stare a destra dell'ovale (noteCandidates: oval.right() + 10), oltre ownRight, e il package proprio si allargava fin li'
        // mentre i package esterni partivano da ownRight (run v8.0 e v8.1, Reservation Management sopra Customers management e Book a room)
        int ownExtent = ownContent.isEmpty() ? ownRight : Math.max(ownRight, union(ownContent).right());
        int cursorX = ownExtent + (ownBox == null ? 0 : PKG_PAD);
        List<PackageBox> ancestorBoxes = new ArrayList<>();
        for (String anc : ancestors) {
            List<Node> members = auxGroups.remove(anc);
            if (members != null && !members.isEmpty()) {
                cursorX += GAP_X;
                int w = 0;
                for (Node n : members) w = Math.max(w, n.box.w);
                packVertically(members, true);
                for (Node n : members) n.box.x = cursorX;
                cursorX += w;
            }
            PackageBox pb = new PackageBox(anc, s.area(anc).name, false, true);
            ancestorBoxes.add(pb);
            plan.packages.add(pb);
            cursorX += PKG_PAD;
        }
        // altri package ausiliari: una colonna a destra, impilati
        int otherX = cursorX + (ownBox == null && ancestors.isEmpty() ? GAP_X : GROUP_GAP) + PKG_PAD;
        List<List<Node>> others = new ArrayList<>(auxGroups.values());
        others.sort(Comparator.comparingDouble(g -> minY(g)));
        double prevBottom = Double.NEGATIVE_INFINITY;
        int otherW = 0;
        for (List<Node> g : others) {
            g.sort(Comparator.comparingDouble(n -> n.y));
            double top = minY(g);
            double needTop = prevBottom + PKG_PAD + BOX_GAP + PKG_HEADER + PKG_PAD;
            if (top < needTop) shiftNodes(g, needTop - top);
            packVertically(g, false);
            for (Node n : g) {
                n.box.x = otherX;
                otherW = Math.max(otherW, n.box.w);
            }
            prevBottom = maxBottom(g);
        }
        for (Node n : nodes.values()) n.box.y = (int) Math.round(n.y);
        // ---- riquadri dei package ----
        Box ownRect = null;
        if (ownBox != null) {
            Box content = union(ownContent);
            ownBox.x = Math.min(ownLeft, content.x) - PKG_PAD;
            ownBox.y = content.y - PKG_PAD - PKG_HEADER;
            ownBox.w = Math.max(content.right(), ownRight) + PKG_PAD - ownBox.x;
            ownBox.h = content.bottom() + PKG_PAD - ownBox.y;
            ownBox.w = Math.max(ownBox.w, packageSize(ownBox.name)[0]);
            ownRect = ownBox;
        }
        String inner = ownArea;
        Box innerRect = ownRect;
        for (PackageBox pb : ancestorBoxes) {
            List<Box> content = new ArrayList<>();
            if (innerRect != null) content.add(innerRect);
            for (UcBox u : plan.useCases) if (pb.areaId.equals(u.containerKey)) content.add(u);
            Box c = union(content);
            pb.x = c.x - PKG_PAD;
            pb.y = c.y - PKG_PAD - PKG_HEADER;
            pb.w = c.w + 2 * PKG_PAD;
            pb.h = c.h + 2 * PKG_PAD + PKG_HEADER;
            pb.w = Math.max(pb.w, packageSize(pb.name)[0]);
            PackageBox innerBox = inner == null ? null : plan.pkg(inner);
            if (innerBox != null) innerBox.parentKey = pb.areaId;
            inner = pb.areaId;
            innerRect = pb;
        }
        for (List<Node> g : others) {
            String key = g.get(0).group;
            if (key.startsWith("sub:")) continue;                // use case inline di un altro sottosistema: direttamente nel System
            FunctionalArea a = s.area(key);
            PackageBox pb = new PackageBox(key, a == null ? key : a.name, false, true);
            List<Box> content = new ArrayList<>();
            for (Node n : g) content.add(n.box);
            Box c = union(content);
            pb.x = c.x - PKG_PAD;
            pb.y = c.y - PKG_PAD - PKG_HEADER;
            pb.w = Math.max(c.w + 2 * PKG_PAD, packageSize(pb.name)[0]);
            pb.h = c.h + 2 * PKG_PAD + PKG_HEADER;
            plan.packages.add(pb);
        }
        // il package compatto del sottosistema e' gia' un nodo; i package annidati compatti hanno parentKey = area propria
        // ---- System ----
        List<Box> all = new ArrayList<>();
        for (PackageBox pb : plan.packages) if (pb.parentKey == null) all.add(pb);
        for (UcBox u : plan.useCases) if (u.containerKey == null) all.add(u);
        for (NoteBox nb : plan.notes) all.add(nb);
        Box c = union(all);
        plan.system.x = c.x - SYS_PAD;
        plan.system.y = c.y - SYS_PAD - SYS_HEADER;
        plan.system.w = c.w + 2 * SYS_PAD;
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
            Node first = ownKids.get(0);                    // allineato al primo figlio: le linee vanno solo a destra / in basso
            centre = first.y + first.box.h / 2.0;
        } else {
            Node first = ownKids.get(0);
            Node last = ownKids.get(ownKids.size() - 1);
            centre = (first.y + first.box.h / 2.0 + last.y + last.box.h / 2.0) / 2.0;
        }
        n.y = centre - n.box.h / 2.0;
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
            for (Node k : nodes) if (!Double.isNaN(k.y) && k.y - k.above() >= cut - 0.5) k.y += need;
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
     * nell'area. v8.3: nessun collegamento attore - package. In UML 2.5.1 un Actor si associa solo a UseCase, Component e Class (par. 18.1.3)
     * e un Package non e' un Classifier: il collegamento dei disegni del documento non e' ben formato. Gli attori dei package annidati
     * compaiono nel diagramma del package annidato, con le loro associazioni vere.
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
                LinkKind k = ref.startsWith("pkg:") ? LinkKind.PACKAGE_LINK : LinkKind.ASSOCIATION;
                plan.links.add(new Link(k, "actor:" + e.getKey(), ref));
            }
        }
        for (Map.Entry<String, List<String>> e : parents.entrySet()) {
            for (String p : e.getValue()) plan.links.add(new Link(LinkKind.ACTOR_GENERALIZATION, "actor:" + e.getKey(), "actor:" + p));
        }
    }

    // ------------------------------------------------------------------ note e normalizzazione

    /**
     * Testo della nota di un {@code <<extend>>} condizionato, nella notazione UML 2.x (OMG UML 2.5, Fig. 18.3): prima riga la condizione,
     * seconda l'extension point a cui si riferisce. Come nei diagrammi di riferimento ("condition: {actor Operator}" + "Edit reservation").
     */
    public static String noteText(Link link) {
        String text = "condition: {" + link.condition + "}";
        if (link.extensionPoint != null && !link.extensionPoint.isBlank()) text += "\nextension point: " + link.extensionPoint;
        return text;
    }

    static int noteWidth(String text) {
        int longest = 0;
        for (String line : text.split("\n")) longest = Math.max(longest, line.length());
        return round10(Math.max(120, longest * 6 + 24));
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
            if (l.kind != LinkKind.EXTEND || l.condition == null || isBracket(plan, l)) continue;
            UcBox ext = plan.useCase(l.from.substring(3));
            if (ext == null || ext.auxiliary) continue;
            NoteBox nb = new NoteBox(noteText(l), l);
            nb.w = noteWidth(nb.text);
            nb.h = NOTE_H;
            nb.y = ext.noteBelow ? ext.bottom() + NOTE_GAP : ext.y - NOTE_GAP - NOTE_H;
            int[][] cands = noteCandidates(ext, nb.w);
            Box holder = ext.containerKey == null ? plan.system : plan.pkg(ext.containerKey);
            plan.notes.add(nb);
            // candidati: sopra/sotto l'ovale dell'estensione (lato riservato dal layout, poi l'opposto), a sinistra dell'ovale e, v8.1, vicino
            // al PUNTO MEDIO del connettore, dove VP aggancia l'ancora (run v8.0): li' l'ancora e' corta
            int reservedY = nb.y;
            List<int[]> pos = new ArrayList<>();
            int[] ys = {reservedY, ext.noteBelow ? ext.y - NOTE_GAP - NOTE_H : ext.bottom() + NOTE_GAP};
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
     * v8.2 (P-8.1.2, P-8.1.4) - Il layout riserva nel package proprio lo spazio per TUTTE le posizioni candidate delle note; scelte le note,
     * la parte di riserva rimasta vuota a destra si toglie: il bordo destro del package torna al contenuto (forme, package figli, note) piu' il
     * margine, e tutto cio' che sta a destra del vecchio bordo (package esterni, use case ausiliari) si sposta a sinistra dello stesso tratto.
     * Si applica solo se il controllo di qualita' ({@link #check}) non peggiora; altrimenti il piano resta com'era. Regola generale: nessun
     * vuoto oltre il margine del package, mai a costo di un difetto.
     */
    private static void compactPackages(Plan plan) {
        for (PackageBox own : new ArrayList<>(plan.packages)) {
            if (own.collapsed || own.auxiliary) continue;
            List<Box> inside = new ArrayList<>();
            for (UcBox u : plan.useCases) if (own.areaId.equals(u.containerKey)) inside.add(u);
            for (PackageBox c : plan.packages) if (own.areaId.equals(c.parentKey)) inside.add(c);
            for (NoteBox nb : plan.notes) if (contains(own, nb)) inside.add(nb);
            inside.addAll(ownWaypointBoxes(plan, own.areaId));
            if (inside.isEmpty()) continue;
            int oldRight = own.right();
            int newRight = Math.max(union(inside).right() + PKG_PAD, own.x + packageSize(own.name)[0]);
            int delta = oldRight - newRight;
            if (delta <= 0) continue;
            int before = check(plan).total();
            List<int[]> saved = new ArrayList<>();
            List<Box> boxes = allBoxes(plan);
            for (Box b : boxes) saved.add(new int[]{b.x, b.w});
            for (Box b : boxes) {
                if (b == own) b.w -= delta;
                else if (b.x >= oldRight) b.x -= delta;
                else if (b.right() >= oldRight && b != plan.system && b instanceof PackageBox) b.w -= delta;   // antenati che lo racchiudono
            }
            plan.system.w -= delta;
            if (check(plan).total() > before) {
                for (int i = 0; i < boxes.size(); i++) {
                    boxes.get(i).x = saved.get(i)[0];
                    boxes.get(i).w = saved.get(i)[1];
                }
            }
        }
    }

    /** Tutte le forme del piano (System compreso), per salvare e ripristinare la geometria. */
    private static List<Box> allBoxes(Plan plan) {
        List<Box> out = new ArrayList<>();
        out.add(plan.system);
        out.addAll(plan.packages);
        out.addAll(plan.useCases);
        out.addAll(plan.actors);
        out.addAll(plan.notes);
        return out;
    }

    /** v8.1 (P-7.5.3) - Rettangolo dell'etichetta {@code <<include>>}/{@code <<extend>>} di un collegamento (a meta' del connettore), o null. */
    static int[] labelRect(Plan plan, Link l) {
        if (l.kind != LinkKind.INCLUDE && l.kind != LinkKind.EXTEND) return null;
        double[] m = anchorPoint(plan, l);
        if (m == null) return null;
        return new int[]{(int) Math.round(m[0] - LABEL_W / 2.0), (int) Math.round(m[1] - LABEL_H / 2.0), LABEL_W, LABEL_H};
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

    /** Distanza della prima parentesi dal bordo destro della colonna 0 (px). */
    static final int BRACKET_GAP = 40;
    /** Distanza fra due parentesi annidate (px). */
    static final int BRACKET_STEP = 28;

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
        kids.sort(Comparator.comparingInt(size::get));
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
     * bordo destro dell'altro): un segmento dritto fra due ovali della stessa colonna passerebbe sopra quelli in mezzo. Livello = distanza
     * del canale dalla colonna: le parentesi piu' corte stanno piu' vicine, quelle che le racchiudono (o condividono un estremo) piu' lontane.
     */
    private static Map<Link, Integer> bracketLevels(Plan plan, Set<Node> pinned, Map<String, Node> nodes) {
        Map<Link, Integer> out = new LinkedHashMap<>();
        if (pinned.isEmpty()) return out;
        List<Link> list = new ArrayList<>();
        for (Link l : plan.links) {
            if (l.kind == LinkKind.ASSOCIATION || l.kind == LinkKind.ACTOR_GENERALIZATION) continue;
            Node a = nodes.get(l.from);
            Node b = nodes.get(l.to);
            if (a != null && b != null && a != b && pinned.contains(a) && pinned.contains(b)) list.add(l);
        }
        // le parentesi verso lo stesso use case (le estensioni di un base, gli inclusi di un includente) condividono UN canale: un tronco
        // con una derivazione per ciascuna, e la nota di ognuna a destra del tronco, all'altezza del suo punto medio
        Map<Node, List<Link>> groups = new LinkedHashMap<>();
        for (Link l : list) {
            Node hub = l.kind == LinkKind.INCLUDE ? nodes.get(l.from) : nodes.get(l.to);
            groups.computeIfAbsent(hub, k -> new ArrayList<>()).add(l);
        }
        List<double[]> spans = new ArrayList<>();
        List<Node> hubs = new ArrayList<>(groups.keySet());
        for (Node hub : hubs) {
            double lo = centreY(hub), hi = centreY(hub);
            for (Link l : groups.get(hub)) {
                lo = Math.min(lo, Math.min(centreY(nodes.get(l.from)), centreY(nodes.get(l.to))));
                hi = Math.max(hi, Math.max(centreY(nodes.get(l.from)), centreY(nodes.get(l.to))));
            }
            spans.add(new double[]{lo, hi});
        }
        Integer[] idx = new Integer[hubs.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble(i -> spans.get(i)[1] - spans.get(i)[0]));
        Map<Integer, Integer> levelOf = new HashMap<>();
        for (int i : idx) {
            int level = 0;
            for (Map.Entry<Integer, Integer> e : levelOf.entrySet()) {
                double[] a = spans.get(i), b = spans.get(e.getKey());
                if (a[0] <= b[1] && b[0] <= a[1]) level = Math.max(level, e.getValue() + 1);
            }
            levelOf.put(i, level);
            for (Link l : groups.get(hubs.get(i))) out.put(l, level);
        }
        return out;
    }

    private static double centreY(Node n) {
        return n.y + n.box.h / 2.0;
    }

    /** Spazio orizzontale fra la colonna 0 e la colonna 1: canali delle parentesi, etichette e note di condizione accanto. */
    private static int bracketRoom(Plan plan, Map<Link, Integer> brackets) {
        if (brackets.isEmpty()) return 0;
        int maxLevel = 0;
        int note = LABEL_W / 2 + 20;
        for (Map.Entry<Link, Integer> e : brackets.entrySet()) {
            maxLevel = Math.max(maxLevel, e.getValue());
            if (e.getKey().condition != null) note = Math.max(note, noteWidth(noteText(e.getKey())) + 40);
        }
        int channels = BRACKET_GAP + maxLevel * BRACKET_STEP;
        // un collegamento orizzontale dalla colonna 0 alla colonna 1 ha l'etichetta a meta': deve cadere oltre le etichette del tronco
        return Math.max(channels + note, 2 * (channels + LABEL_W / 2 + 10));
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
            String hubRef = l.kind == LinkKind.INCLUDE ? l.from : l.to;
            String otherRef = hubRef.equals(l.from) ? l.to : l.from;
            Box hub = plan.boxOf(hubRef);
            Box other = plan.boxOf(otherRef);
            int dHub = (int) Math.min(hub.h / 6.0, 14);
            int dOther = hubs.contains(otherRef) ? -(int) Math.min(other.h / 6.0, 14) : 0;
            int xc = column0Width + BRACKET_GAP + e.getValue() * BRACKET_STEP;
            int[] atOther = {xc, (int) Math.round(other.cy()) + dOther};
            int[] atHub = {xc, (int) Math.round(hub.cy()) + dHub};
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
        for (Link l : plan.links) if (l.kind == LinkKind.EXTEND && l.condition != null && isBracket(plan, l)) list.add(l);
        list.sort(Comparator.comparingDouble(l -> anchorPoint(plan, l)[1]));
        List<NoteBox> placed = new ArrayList<>();
        for (Link l : list) {
            double[] m = anchorPoint(plan, l);
            NoteBox nb = new NoteBox(noteText(l), l);
            nb.w = noteWidth(nb.text);
            nb.h = NOTE_H;
            int maxChannel = Integer.MIN_VALUE;
            for (Link o : plan.links) {
                if (!isBracket(plan, o)) continue;
                double top = Math.min(o.waypoints.get(0)[1], o.waypoints.get(o.waypoints.size() - 1)[1]);
                double bottom = Math.max(o.waypoints.get(0)[1], o.waypoints.get(o.waypoints.size() - 1)[1]);
                if (m[1] + NOTE_H >= top && m[1] - NOTE_H <= bottom) maxChannel = Math.max(maxChannel, o.waypoints.get(0)[0]);
            }
            nb.x = Math.max((int) Math.round(m[0]), maxChannel) + LABEL_W / 2 + 12;
            int base = (int) Math.round(m[1] - NOTE_H / 2.0);
            for (NoteBox other : placed) {
                if (nb.x < other.right() && other.x < nb.right() && base < other.bottom() + 6 && other.y < base + NOTE_H + 6) base = other.bottom() + 6;
            }
            // prima altezza (dal punto medio, poi sotto e sopra a passi di mezza nota) che nessun'altra linea attraversa e che non copre altre
            // note o forme; altrimenti la prima
            nb.y = base;
            plan.notes.add(nb);
            UcBox ext = plan.useCase(l.from.substring(3));
            Box holder = ext == null || ext.containerKey == null ? plan.system : plan.pkg(ext.containerKey);
            int firstX = nb.x;
            int[] steps = {0, 1, -1, 2, -2, 3, -3, 4, -4};
            boolean found = false;
            // seconda corsia piu' a destra se nella prima nessuna altezza e' libera
            for (int lane = 0; lane < 2 && !found; lane++) {
                for (int k : steps) {
                    nb.x = firstX + lane * (nb.w + 20);
                    nb.y = base + k * (NOTE_H / 2 + 4);
                    boolean overlap = false;
                    for (NoteBox other : placed) {
                        if (nb.x < other.right() && other.x < nb.right() && nb.y < other.bottom() + 6 && other.y < nb.bottom() + 6) overlap = true;
                    }
                    if (overlap || (holder != null && !contains(holder, nb))) continue;
                    if (!crossedByAnyLink(plan, nb) && anchorCrossings(plan, nb).isEmpty()) {
                        found = true;
                        break;
                    }
                }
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

    /** v8.4 - Rettangoli delle parentesi fra use case del package {@code areaId} (contenuto del package anche se non ci sono forme). */
    private static List<Box> ownWaypointBoxes(Plan plan, String areaId) {
        List<Box> out = new ArrayList<>();
        for (Link l : plan.links) {
            if (l.kind == LinkKind.ASSOCIATION || l.waypoints.isEmpty()) continue;
            Box a = plan.boxOf(l.from);
            Box b = plan.boxOf(l.to);
            if (a instanceof UcBox && b instanceof UcBox && areaId.equals(((UcBox) a).containerKey) && areaId.equals(((UcBox) b).containerKey)) {
                out.add(waypointBox(l));
            }
        }
        return out;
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
        if (l.waypoints.isEmpty()) {
            pts.add(border(a, b.cx() - a.cx(), b.cy() - a.cy()));
            pts.add(border(b, a.cx() - b.cx(), a.cy() - b.cy()));
            return pts;
        }
        int[] first = l.waypoints.get(0);
        int[] last = l.waypoints.get(l.waypoints.size() - 1);
        pts.add(border(a, first[0] - a.cx(), first[1] - a.cy()));
        for (int[] w : l.waypoints) pts.add(new double[]{w[0], w[1]});
        pts.add(border(b, last[0] - b.cx(), last[1] - b.cy()));
        return pts;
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
        for (Link l : plan.links) {
            if (l.kind != LinkKind.ASSOCIATION) continue;
            l.waypoints.clear();
            List<double[]> straight = path(plan, l);
            if (straight == null || !routeBlocked(plan, l, straight.get(0), straight.get(1))) continue;
            List<int[]> route = findRoute(plan, l);
            if (route != null) l.waypoints.addAll(route);
        }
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

    /** Ogni nota sta dentro il contenitore della sua estensione (package o System), anche dopo il ridimensionamento dei package. */
    private static boolean notesInsideHolders(Plan plan) {
        for (NoteBox nb : plan.notes) {
            UcBox ext = plan.useCase(nb.link.from.substring(3));
            Box holder = ext == null || ext.containerKey == null ? plan.system : plan.pkg(ext.containerKey);
            if (holder == null || !contains(holder, nb)) return false;
        }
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

    /** Ostacoli rettangolari di un'associazione: note, etichette di include/extend, altri attori, package compatti. */
    private static List<Box> routeRectObstacles(Plan plan, Box from, Box to) {
        List<Box> out = new ArrayList<>(plan.notes);
        for (ActorBox a : plan.actors) if (a != from && a != to) out.add(a);
        for (PackageBox pb : plan.packages) if (pb.collapsed && pb != to) out.add(pb);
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
    private static List<int[]> findRoute(Plan plan, Link l) {
        Box from = plan.boxOf(l.from);
        Box to = plan.boxOf(l.to);
        List<double[]> nodes = new ArrayList<>();
        nodes.add(new double[]{from.cx(), from.cy()});
        nodes.add(new double[]{to.cx(), to.cy()});
        List<Box> corners = new ArrayList<>();
        for (UcBox u : plan.useCases) if (u != to) corners.add(u);
        corners.addAll(routeRectObstacles(plan, from, to));
        Box sys = plan.system;
        for (Box b : corners) {
            int g = ROUTE_CORNER + (b instanceof UcBox ? ROUTE_CLEARANCE : RECT_CLEARANCE);
            double[][] cands = {{b.x - g, b.y - g}, {b.right() + g, b.y - g}, {b.x - g, b.bottom() + g}, {b.right() + g, b.bottom() + g},
                    {b.cx(), b.y - g}, {b.cx(), b.bottom() + g}};
            for (double[] c : cands) {
                if (c[0] <= sys.x + 4 || c[0] >= sys.right() - 4 || c[1] <= sys.y + SYS_HEADER || c[1] >= sys.bottom() - 4) continue;
                if (insideAnyObstacle(plan, c, from, to)) continue;
                nodes.add(c);
            }
        }
        int n = nodes.size();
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
                double w = Math.hypot(nodes.get(v)[0] - nodes.get(u)[0], nodes.get(v)[1] - nodes.get(u)[1]) + (v == 1 ? 0 : ROUTE_BEND_COST);
                if (dist[u] + w >= dist[v]) continue;
                double[] p = u == 0 ? border(from, nodes.get(v)[0] - from.cx(), nodes.get(v)[1] - from.cy()) : nodes.get(u);
                double[] q = v == 1 ? border(to, nodes.get(u)[0] - to.cx(), nodes.get(u)[1] - to.cy()) : nodes.get(v);
                if (u == 0 && v == 1) continue;                         // il segmento dritto e' gia' bloccato
                if (routeBlocked(plan, l, p, q)) continue;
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
        public final List<String> details = new ArrayList<>();

        public int total() {
            return ovalOverlaps + lineThroughOval + labelOnOval + labelOverlaps + outsideContainer + marginalOverlaps + anchorThroughShape
                    + packageOverlaps + oversizedPackages;
        }

        @Override
        public String toString() {
            return "sovrapposizioni ovali=" + ovalOverlaps + ", linee su ovali=" + lineThroughOval + ", etichette su ovali=" + labelOnOval
                    + ", etichette sovrapposte=" + labelOverlaps + ", fuori dal contenitore=" + outsideContainer
                    + ", sovrapposizioni marginali=" + marginalOverlaps + ", ancore su forme=" + anchorThroughShape
                    + ", package sovrapposti=" + packageOverlaps + ", package sovradimensionati=" + oversizedPackages;
        }
    }

    /**
     * Stima geometrica: ogni connettore e' il segmento fra i bordi dei due estremi lungo la congiungente dei centri (come lo traccia VP),
     * l'etichetta {@code <<include>>}/{@code <<extend>>} sta a meta' del segmento.
     */
    public static Quality check(Plan plan) {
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
            Box parent = u.containerKey == null ? plan.system : plan.pkg(u.containerKey);
            if (parent == null || !contains(parent, u)) {
                q.outsideContainer++;
                q.details.add(plan.name + ": " + u.ucId + " fuori dal contenitore");
            }
        }
        for (PackageBox p : plan.packages) {
            Box parent = p.parentKey == null ? plan.system : plan.pkg(p.parentKey);
            if (parent == null || !contains(parent, p)) {
                q.outsideContainer++;
                q.details.add(plan.name + ": package " + p.areaId + " fuori dal contenitore");
            }
        }
        // v8.2 (P-8.1.2) - due package si toccano solo se uno contiene l'altro (annidamento del modello)
        for (int i = 0; i < plan.packages.size(); i++) {
            for (int j = i + 1; j < plan.packages.size(); j++) {
                PackageBox p1 = plan.packages.get(i);
                PackageBox p2 = plan.packages.get(j);
                if (isAncestorPackage(plan, p1, p2) || isAncestorPackage(plan, p2, p1)) continue;
                if (intersects(p1, p2, 0)) {
                    q.packageOverlaps++;
                    q.details.add(plan.name + ": package sovrapposti " + p1.name + " / " + p2.name);
                }
            }
        }
        // v8.2 (P-8.1.3) - un package espanso non ha vuoto oltre il margine: il suo bordo segue il contenuto (forme e note dentro di lui)
        for (PackageBox p : plan.packages) {
            if (p.collapsed) continue;
            List<Box> inside = new ArrayList<>();
            for (UcBox u : plan.useCases) if (p.areaId.equals(u.containerKey)) inside.add(u);
            for (PackageBox c : plan.packages) if (p.areaId.equals(c.parentKey)) inside.add(c);
            for (NoteBox nb : plan.notes) if (p.areaId.equals(innermostContainerOf(plan, nb))) inside.add(nb);
            inside.addAll(ownWaypointBoxes(plan, p.areaId));
            if (inside.isEmpty()) continue;
            Box c = union(inside);
            int emptyBottom = p.bottom() - c.bottom() - PKG_PAD;
            int emptyRight = p.right() - c.right() - PKG_PAD;
            if (emptyBottom > OVERSIZE_TOLERANCE || (emptyRight > OVERSIZE_TOLERANCE && p.w > packageSize(p.name)[0])) {
                q.oversizedPackages++;
                q.details.add(plan.name + ": package " + p.name + " sovradimensionato (vuoto " + Math.max(0, emptyBottom) + " px in basso, "
                        + Math.max(0, emptyRight) + " px a destra)");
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
            double[] p0 = border(a, b.cx() - a.cx(), b.cy() - a.cy());
            double[] p1 = border(b, a.cx() - b.cx(), a.cy() - b.cy());
            List<double[]> pts = path(plan, l);                  // v8.4: l'associazione puo' avere punti intermedi
            for (UcBox u : ovals) {
                if (u == a || u == b) continue;
                if (polylineHitsEllipse(pts, u, 2)) {
                    q.lineThroughOval++;
                    q.details.add(plan.name + ": " + l + " attraversa " + u.ucId);
                }
            }
            List<Box> solids = new ArrayList<>(plan.notes);
            solids.addAll(plan.actors);
            for (PackageBox pb : plan.packages) if (pb.collapsed) solids.add(pb);
            for (Box o : solids) {
                if (o == a || o == b) continue;
                // v8.1: anche la nota del connettore stesso (una nota attraversata dalla propria linea e' un difetto)
                if (polylineHitsRect(pts, o, 2)) {
                    q.lineThroughOval++;
                    q.details.add(plan.name + ": " + l + " attraversa " + (o instanceof NoteBox ? "la nota " + ((NoteBox) o).text
                            : o instanceof ActorBox ? "l'attore " + ((ActorBox) o).name : "il package " + ((PackageBox) o).name));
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
                double[] mid = midpointOf(pts);
                int lx = (int) Math.round(mid[0] - LABEL_W / 2.0);
                int ly = (int) Math.round(mid[1] - LABEL_H / 2.0);
                int[] lab = {lx, ly, LABEL_W, LABEL_H};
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

    /** v8.2 - Vuoto ammesso in un package oltre il margine interno (posizioni candidate delle note, arrotondamenti). */
    static final int OVERSIZE_TOLERANCE = 2 * 60;

    /** true se {@code anc} racchiude {@code p} nella catena dei parentKey. */
    private static boolean isAncestorPackage(Plan plan, PackageBox anc, PackageBox p) {
        String k = p.parentKey;
        for (int guard = 0; k != null && guard < 20; guard++) {
            if (k.equals(anc.areaId)) return true;
            PackageBox up = plan.pkg(k);
            k = up == null ? null : up.parentKey;
        }
        return false;
    }

    private static boolean intersects(Box a, Box b, int pad) {
        return a.x < b.right() + pad && b.x < a.right() + pad && a.y < b.bottom() + pad && b.y < a.bottom() + pad;
    }

    /**
     * v7.5 - Il contenitore grafico piu' interno che racchiude per intero una forma libera (la nota di condizione): l'area del package
     * espanso piu' piccolo che la contiene, "" se la contiene solo il System, null se sta fuori dal System. Serve a creare la nota come FIGLIA
     * del contenitore: una forma di primo livello che cade dentro il rettangolo opaco del System viene coperta da esso in Visual Paradigm.
     */
    public static String innermostContainerOf(Plan plan, Box b) {
        PackageBox best = null;
        for (PackageBox p : plan.packages) {
            if (p.collapsed || !contains(p, b)) continue;
            if (best == null || (long) p.w * p.h < (long) best.w * best.h) best = p;
        }
        if (best != null) return best.areaId;
        return contains(plan.system, b) ? "" : null;
    }

    private static boolean contains(Box outer, Box inner) {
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
