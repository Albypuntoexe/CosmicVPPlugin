package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.document.ObjectCatalog;
import com.cosmic.vpplugin.generator.DiagramPlanner.Box;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.ConformityCheck;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * I due diagrammi di tutta la misura (SPECIFICA U12 e U13): il contesto COSMIC ([MM] Part 2, 2.8 e Fig. 2.5) e le classi del dominio
 * ([UML20] R18-R21). Vengono solo dai movimenti gia' misurati, e i loro conti devono tornare con la misura ({@link #check}). Java puro.
 */
public final class MeasureDiagramPlanner {

    /** Posizioni nei conti: Entry, Exit, Read, Write. */
    public static final int E = 0, X = 1, R = 2, W = 3;
    static final String[] MOVEMENTS = {"Entry", "Exit", "Read", "Write"};

    static final int MARGIN = 30, GAP = 26, LINE = 14, ROW = 15, CHAR = 6;
    private static final int USER_W = 190, USER_H = 62, USER_GAP = 40, FLOW = 150, SOFTWARE_W = 230, STORAGE_W = 190, STORAGE_H = 60, NOTE_W = 460;
    /** Sopra il software ci stanno la linguetta del package e il nome del confine, che VP scrive sotto la linguetta. */
    private static final int TAB = 52;
    private static final int CLASS_MIN = 210;
    /** Il valore dello stereotipo con i gruppi di dati: uno solo, separati da virgole ([OMG] 12.3.4). Lo manda a capo VP: un a capo nostro lo mostra come un segno. */
    static final String DATA_GROUP = "data group", SEPARATOR = ", ";
    /** Lo stereotipo delle frecce, che VP scrive sopra il loro testo. */
    static final String MOVEMENT = "data movement";

    private MeasureDiagramPlanner() { }

    // ------------------------------------------------------------------ i movimenti

    private static final class Row {
        final UseCase uc;
        final SubProcess sp;
        final int type, cfp;

        Row(UseCase uc, SubProcess sp, int type, int cfp) {
            this.uc = uc;
            this.sp = sp;
            this.type = type;
            this.cfp = cfp;
        }
    }

    private static List<Row> rows(CosmicJsonModel model) {
        List<Row> out = new ArrayList<>();
        CosmicCalculator calculator = new CosmicCalculator();
        for (UseCase uc : model.allUseCases()) {
            for (FunctionalProcess fp : uc.functionalProcesses) {
                int[] cfp = calculator.cfpPerSubProcess(fp);
                for (int i = 0; i < cfp.length; i++) {
                    SubProcess sp = fp.subProcesses.get(i);
                    String t = text(sp.dataMovementType).toUpperCase(Locale.ROOT);
                    int type = t.isEmpty() ? -1 : "EXRW".indexOf(t.charAt(0));
                    if (type >= 0) out.add(new Row(uc, sp, type, cfp[i]));
                }
            }
        }
        return out;
    }

    private static String text(String s) { return s == null ? "" : s.trim(); }

    /** Il nome piu' usato; a parita', il primo incontrato. */
    private static String mostUsed(Map<String, Integer> names) {
        String best = "";
        int n = 0;
        for (Map.Entry<String, Integer> e : names.entrySet()) {
            if (e.getValue() <= n) continue;
            best = e.getKey();
            n = e.getValue();
        }
        return best;
    }

    // ------------------------------------------------------------------ contesto

    public static final class User extends Box {
        public final String name;
        User(String name) { this.name = name; }
    }

    /** Tutti i movimenti di un tipo fra il software e un functional user, o fra il software e l'archivio. */
    public static final class Arrow {
        public final int type;
        public final int cfp;
        /** null = l'archivio persistente. */
        public final User user;
        public double[] from, to;
        public Box label;

        Arrow(int type, int cfp, User user) {
            this.type = type;
            this.cfp = cfp;
            this.user = user;
        }

        public String text() { return MOVEMENTS[type] + ": " + cfp + " CFP"; }
    }

    public static final class ContextPlan {
        public final String system;
        public final List<User> users = new ArrayList<>();
        public final List<Arrow> arrows = new ArrayList<>();
        public final Box software = new Box(), boundary = new Box(), note = new Box();
        /** null se nessun movimento legge o scrive. */
        public Box storage;
        /** Le Entry e le Exit senza functional user ne' attore primario: non hanno una freccia, e il commento lo dice ([MM] Part 1, regola 7). */
        public final int[] unnamed = new int[4];
        public int width, height;

        ContextPlan(String system) { this.system = system; }

        /** Il commento del disegno. @param msg i testi dell'interfaccia */
        public String note(BiFunction<String, Object[], String> msg) {
            int[] c = counts();
            int without = unnamed[E] + unnamed[X];
            return msg.apply("context.note", new Object[]{c[E] + c[X] + c[R] + c[W]}) + (without == 0 ? "" : " " + msg.apply("context.unnamed", new Object[]{without}));
        }

        public int[] counts() {
            int[] c = unnamed.clone();
            for (Arrow a : arrows) c[a.type] += a.cfp;
            return c;
        }

        /** Che cosa c'e' nel disegno, senza i numeri: se non cambia, basta riscrivere quelli. */
        public String shape() {
            StringBuilder s = new StringBuilder(system);
            for (User u : users) s.append("\nU ").append(u.name);
            for (Arrow a : arrows) s.append("\nA ").append(a.type).append(a.user == null ? "" : a.user.name);
            return s.toString();
        }

        public String signature() { return shape() + "\n" + Arrays.toString(unnamed) + arrows.stream().map(Arrow::text).reduce("", (a, b) -> a + "|" + b); }
    }

    public static ContextPlan context(CosmicJsonModel model) {
        ContextPlan p = new ContextPlan(text(model.systemName).isEmpty() ? text(model.projectName) : text(model.systemName));
        Map<String, Map<String, Integer>> names = new LinkedHashMap<>();
        Map<String, int[]> crossing = new LinkedHashMap<>();
        int[] stored = new int[4];
        for (Row r : rows(model)) {
            if (r.cfp == 0) continue;
            if (r.type == R || r.type == W) {
                stored[r.type] += r.cfp;
                continue;
            }
            String name = text(r.sp.functionalUser);
            if (name.isEmpty()) {
                Actor primary = r.uc.primaryActorId == null ? null : model.findActor(r.uc.primaryActorId);
                name = primary == null ? "" : text(primary.name);
            }
            if (name.isEmpty()) {
                p.unnamed[r.type] += r.cfp;
                continue;
            }
            names.computeIfAbsent(nameKey(name), k -> new LinkedHashMap<>()).merge(name, 1, Integer::sum);
            crossing.computeIfAbsent(nameKey(name), k -> new int[4])[r.type] += r.cfp;
        }
        for (Map.Entry<String, int[]> e : crossing.entrySet()) {
            User u = new User(mostUsed(names.get(e.getKey())));
            p.users.add(u);
            for (int type : new int[]{E, X}) if (e.getValue()[type] > 0) p.arrows.add(new Arrow(type, e.getValue()[type], u));
        }
        for (int type : new int[]{R, W}) if (stored[type] > 0) p.arrows.add(new Arrow(type, stored[type], null));
        layout(p, stored[R] + stored[W] > 0);
        return p;
    }

    /** I functional user a sinistra, il software a destra dentro il confine, l'archivio sotto il software: le frecce non si incrociano. */
    private static void layout(ContextPlan p, boolean storage) {
        put(p.note, MARGIN, MARGIN, NOTE_W, 5 * LINE + 14);
        int top = p.note.bottom() + GAP;
        put(p.boundary, MARGIN + USER_W + FLOW, top, 0, 0);
        int y = top + TAB;
        for (User u : p.users) {
            put(u, MARGIN, y, USER_W, USER_H);
            y += USER_H + USER_GAP;
        }
        int h = Math.max(110, y - USER_GAP - top - TAB);
        put(p.software, p.boundary.x + 60, top + TAB, SOFTWARE_W, h);
        int bottom = p.software.bottom();
        if (storage) {
            p.storage = new Box();
            put(p.storage, p.software.x + (SOFTWARE_W - STORAGE_W) / 2, bottom + 90, STORAGE_W, STORAGE_H);
            bottom = p.storage.bottom();
        }
        p.boundary.w = p.software.right() + 110 - p.boundary.x;
        p.boundary.h = bottom + GAP - top;
        for (Arrow a : p.arrows) {
            int w = Math.max(a.text().length(), MOVEMENT.length() + 4) * CHAR, high = 2 * LINE;
            a.label = new Box();
            if (a.user != null) {
                double at = a.user.cy() + (a.type == E ? -10 : 10);
                double[] left = {a.user.right(), at}, right = {p.software.x, at};
                a.from = a.type == E ? left : right;
                a.to = a.type == E ? right : left;
                put(a.label, a.user.right() + (FLOW - w) / 2, (int) at + (a.type == E ? -high - 3 : 3), w, high);
            } else {
                double at = p.storage.cx() + (a.type == R ? -40 : 40);
                double[] up = {at, p.software.bottom()}, down = {at, p.storage.y};
                a.from = a.type == R ? down : up;
                a.to = a.type == R ? up : down;
                put(a.label, (int) at + (a.type == R ? -w - 6 : 6), p.software.bottom() + 30, w, high);
            }
        }
        p.width = Math.max(p.boundary.right(), p.note.right()) + MARGIN;
        p.height = p.boundary.bottom() + MARGIN;
    }

    private static void put(Box b, int x, int y, int w, int h) {
        b.x = x;
        b.y = y;
        b.w = w;
        b.h = h;
    }

    // ------------------------------------------------------------------ classi del dominio

    public static final class ClassBox extends Box {
        /** La stessa per tutti i modi in cui la misura scrive questo oggetto. */
        public final String key;
        public String name;
        /** I gruppi di dati che lo descrivono. */
        public final List<String> groups = new ArrayList<>();
        /** Tutti i movimenti che lo citano, anche quelli che valgono 0 CFP. */
        public final List<SubProcess> rows = new ArrayList<>();
        public final Set<String> useCases = new LinkedHashSet<>();
        /** I CFP per tipo di movimento. */
        public final int[] cfp = new int[4];
        private boolean stored;

        ClassBox(String key) { this.key = key; }

        /** La misura lo legge o lo scrive: e' un oggetto persistente ([UML20] R21). */
        public boolean persistent() { return stored; }
        public int total() { return cfp[E] + cfp[X] + cfp[R] + cfp[W]; }
    }

    public static final class ClassPlan {
        public final String system;
        public final List<ClassBox> classes = new ArrayList<>();
        public final Box note = new Box();
        /** Le Exit dei messaggi di errore e di conferma, che non parlano di un oggetto. */
        public int messages;
        /** I movimenti senza oggetto ne' gruppo di dati, per tipo: non hanno una classe, e il commento lo dice. */
        public final int[] unnamed = new int[4];
        public int width, height;

        ClassPlan(String system) { this.system = system; }

        public int[] counts() {
            int[] c = unnamed.clone();
            c[X] += messages;
            for (ClassBox b : classes) for (int i = 0; i < 4; i++) c[i] += b.cfp[i];
            return c;
        }

        public String note(BiFunction<String, Object[], String> msg) {
            int without = unnamed[E] + unnamed[X] + unnamed[R] + unnamed[W];
            return msg.apply("classes.note", new Object[]{messages}) + (without == 0 ? "" : " " + msg.apply("classes.unnamed", new Object[]{without}));
        }

        public ClassBox find(String key) {
            for (ClassBox b : classes) if (b.key.equals(key)) return b;
            return null;
        }

        public String signature() {
            StringBuilder s = new StringBuilder(system).append(messages).append(Arrays.toString(unnamed));
            for (ClassBox b : classes) s.append("\nC ").append(b.name).append('|').append(b.persistent()).append('|').append(b.groups).append(Arrays.toString(b.cfp)).append(b.useCases);
            return s.toString();
        }
    }

    public static ClassPlan classes(CosmicJsonModel model) {
        ClassPlan p = new ClassPlan(text(model.systemName).isEmpty() ? text(model.projectName) : text(model.systemName));
        Map<String, ClassBox> byKey = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> names = new LinkedHashMap<>();
        Map<String, Map<String, Map<String, Integer>>> groups = new LinkedHashMap<>();
        for (Row r : rows(model)) {
            if (ConformityCheck.isMessage(r.sp)) {
                p.messages += r.cfp;
                continue;
            }
            String name = objectOf(r.sp), key = objectKey(name);
            if (key.isEmpty()) {
                p.unnamed[r.type] += r.cfp;
                continue;
            }
            ClassBox b = byKey.computeIfAbsent(key, ClassBox::new);
            b.rows.add(r.sp);
            b.useCases.add(r.uc.id);
            b.cfp[r.type] += r.cfp;
            b.stored |= r.type == R || r.type == W;
            names.computeIfAbsent(key, k -> new LinkedHashMap<>()).merge(name, 1, Integer::sum);
            String group = text(r.sp.dataGroup);
            if (!group.isEmpty()) groups.computeIfAbsent(key, k -> new LinkedHashMap<>()).computeIfAbsent(nameKey(group), k -> new LinkedHashMap<>()).merge(group, 1, Integer::sum);
        }
        for (ClassBox b : byKey.values()) {
            b.name = mostUsed(names.get(b.key));
            for (Map<String, Integer> g : groups.getOrDefault(b.key, new LinkedHashMap<>()).values()) b.groups.add(mostUsed(g));
            p.classes.add(b);
        }
        // prima quelli persistenti e piu' usati: sono quelli da guardare per primi
        p.classes.sort((a, b) -> a.persistent() != b.persistent() ? (a.persistent() ? -1 : 1) : b.rows.size() - a.rows.size());
        layout(p);
        return p;
    }

    /** L'oggetto di interesse di un movimento; se manca, il suo gruppo di dati. */
    static String objectOf(SubProcess sp) { return text(sp.objectOfInterest).isEmpty() ? text(sp.dataGroup) : text(sp.objectOfInterest); }

    /** Lo stesso oggetto scritto in modi diversi ("Guests", "the guest file") ha la stessa chiave: e' la regola del catalogo della misura. */
    public static String objectKey(String name) {
        String key = ObjectCatalog.key(name);
        return key.isEmpty() ? nameKey(name) : key;                              // "Details" da solo, o un nome non latino
    }

    /** Maiuscole, segni e plurali non distinguono due nomi. */
    private static String nameKey(String name) {
        StringBuilder s = new StringBuilder();
        for (String w : text(name).toLowerCase(Locale.ROOT).replaceAll("['’]", "").split("[^\\p{L}\\p{N}]+")) {
            if (w.isEmpty() || w.equals("the") || w.equals("a") || w.equals("an")) continue;
            s.append(s.length() == 0 ? "" : " ").append(w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w);
        }
        return s.length() == 0 ? text(name) : s.toString();
    }

    /** Il testo che VP scrive sotto il nome della classe. */
    public static String groupsText(ClassBox b) { return b.groups.isEmpty() ? "" : "{" + DATA_GROUP + " = \"" + String.join(SEPARATOR, b.groups) + "\"}"; }

    /** Stereotipo, nome, gruppi di dati a capo dove li manda VP, e sotto lo scomparto degli attributi di chi misura. */
    static int heightOf(ClassBox b, int width) {
        return (2 + (b.groups.isEmpty() ? 0 : DiagramPlanner.wrap(groupsText(b), (width - 12) / CHAR).size())) * ROW + 6 + 24;
    }

    static int widthOf(ClassBox b) {
        int longest = 0;
        for (String g : b.groups) longest = Math.max(longest, g.length());
        return Math.max(Math.max(CLASS_MIN, b.name.length() * (CHAR + 1) + 24), longest * CHAR + 24);
    }

    /** Ogni classe nella colonna piu' corta; il numero di colonne che avvicina il disegno a un foglio orizzontale. */
    private static void layout(ClassPlan p) {
        put(p.note, MARGIN, MARGIN, NOTE_W, 9 * LINE + 14);
        double best = Double.MAX_VALUE;
        int columns = 1;
        for (int c = 1; c <= Math.max(1, Math.min(8, p.classes.size())); c++) {
            place(p, c);
            double off = Math.abs(Math.log((double) p.width / p.height / 1.5));
            if (off < best) {
                best = off;
                columns = c;
            }
        }
        place(p, columns);
    }

    private static void place(ClassPlan p, int columns) {
        int[] y = new int[columns], w = new int[columns];
        Arrays.fill(y, p.note.bottom() + GAP);
        List<List<ClassBox>> column = new ArrayList<>();
        for (int i = 0; i < columns; i++) column.add(new ArrayList<>());
        int bottom = p.note.bottom();
        for (ClassBox b : p.classes) {
            int c = 0;
            for (int i = 1; i < columns; i++) if (y[i] < y[c]) c = i;
            put(b, 0, y[c], 0, heightOf(b, widthOf(b)));
            column.get(c).add(b);
            w[c] = Math.max(w[c], widthOf(b));
            bottom = Math.max(bottom, b.bottom());
            y[c] = b.bottom() + GAP;
        }
        int x = MARGIN;
        for (int i = 0; i < columns; i++) {
            for (ClassBox b : column.get(i)) {
                b.x = x;
                b.w = w[i];
            }
            x += w[i] + GAP;
        }
        p.width = Math.max(x - GAP, p.note.right()) + MARGIN;
        p.height = bottom + MARGIN;
    }

    // ------------------------------------------------------------------ controllo

    /** @param measured E, X, R, W della misura. @return i difetti; vuoto se il diagramma dice quello che dice la misura */
    public static List<String> check(ContextPlan p, int[] measured) {
        List<String> out = counts(p.counts(), measured);
        List<Box> boxes = new ArrayList<>(p.users);
        boxes.add(p.software);
        if (p.storage != null) boxes.add(p.storage);
        overlaps(boxes, out);
        for (User u : p.users) if (u.right() >= p.boundary.x) out.add("functional user dentro il confine: " + u.name);
        for (Box b : boxes) if (!(b instanceof User) && (b.x < p.boundary.x || b.right() > p.boundary.right() || b.bottom() > p.boundary.bottom())) out.add("fuori dal confine: " + b);
        for (Arrow a : p.arrows) for (Box b : boxes) if (cross(a.label, b)) out.add("scritta sopra una forma: " + a.text());
        for (Arrow a : p.arrows) if (a.user != null && a.label.right() > p.boundary.x) out.add("scritta sul confine: " + a.text());
        return out;
    }

    public static List<String> check(ClassPlan p, int[] measured) {
        List<String> out = counts(p.counts(), measured);
        overlaps(new ArrayList<>(p.classes), out);
        Set<String> seen = new LinkedHashSet<>();
        for (ClassBox b : p.classes) {
            if (b.name.isEmpty()) out.add("classe senza nome");
            if (!seen.add(b.name.toLowerCase(Locale.ROOT))) out.add("due classi con lo stesso nome: " + b.name);
            if (cross(b, p.note)) out.add("classe sopra il commento: " + b.name);
        }
        return out;
    }

    private static List<String> counts(int[] drawn, int[] measured) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 4; i++) if (drawn[i] != measured[i]) out.add(MOVEMENTS[i] + ": " + drawn[i] + " nel diagramma, " + measured[i] + " nella misura");
        return out;
    }

    private static void overlaps(List<? extends Box> boxes, List<String> out) {
        for (int i = 0; i < boxes.size(); i++) for (int j = i + 1; j < boxes.size(); j++) if (cross(boxes.get(i), boxes.get(j))) out.add("forme sovrapposte: " + boxes.get(i) + " e " + boxes.get(j));
    }

    private static boolean cross(Box a, Box b) { return a.x < b.right() && b.x < a.right() && a.y < b.bottom() && b.y < a.bottom(); }
}
