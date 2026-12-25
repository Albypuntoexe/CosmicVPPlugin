package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.document.SentenceLocator;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.generator.DiagramPlanner.Box;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.StepAnalyzer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PIANIFICATORE del diagramma di attivita' di un processo funzionale misurato (SPECIFICA U11): dalle righe della misura e dal testo dello use
 * case alle forme, agli archi e alla geometria completa, prima di toccare Visual Paradigm. Puro Java, deterministico.
 *
 * <p>Ogni riga della misura e' una fascia orizzontale con un'azione e, se e' un movimento contato, il suo nodo oggetto accanto. Gli archi di
 * controllo passano solo negli spazi fra le fasce, le alternative saltate passano a sinistra di tutto e i ritorni a destra: per costruzione
 * nessun arco attraversa una forma. {@link #check} lo verifica, e riconta E, X, R e W sul piano con le regole R42-R47 di [UML20].</p>
 */
public final class ActivityPlanner {

    static final int MARGIN = 30, HEADER = 34, PAD = 20, COL = 250, SIDE = 200, SIDE_GAP = 56, NOTE = 170, TRACK = 12;
    static final int LINE = 14, CHAR = 6, DOT = 20, DIAMOND = 26, GAP = 30;

    private static final Pattern TIMER = Pattern.compile("(?i)\\b(?:timer|clock|scheduler|cron)\\b");
    private static final Pattern CHECK = Pattern.compile("(?i)\\b(?:checks?|verif(?:y|ies)|validates?)\\b");
    private static final Pattern INCLUDE = Pattern.compile("(?i)\\binclud(?:e|es|ing)\\b");
    private static final Pattern STEP_NO = Pattern.compile("(?i)\\bstep\\s*(?:no\\.?|number|n\\.|#)?\\s*(\\d+)");
    /** "5.a1"; "0.b1" e' l'etichetta che il plugin da' a una riga senza numero. */
    private static final Pattern LETTER = Pattern.compile("(?i)^[1-9]\\d*\\.([a-z]+)(\\d*)$");
    /** "The flow of events ends." / "The flow of events resumes at step no. 3 of the main scenario": dove va il flusso, non un'azione. */
    private static final Pattern GOES = Pattern.compile("(?is)(?:^|\\s)(?:the\\s+)?(?:flow(?:\\s+of\\s+events)?|use\\s+case)\\s+(?:then\\s+)?"
            + "(ends?|terminates?|stops?|resumes?|returns?|continues?|restarts?)\\b(.*)$");
    /** "In step 4, the system shows...": chi agisce e' il soggetto dopo la premessa. */
    private static final Pattern PREMISE = Pattern.compile("(?i)^(?:in|at|if|when|then)\\b[^,]{0,140},\\s*");
    private static final Pattern SECTION = Pattern.compile("(?i)^(?:alternative|exception|extension|optional|secondary)\\w*(?:\\s+(?:flow|scenario)s?)?(?:\\s+(?:no\\.?|number|n\\.)?\\s*\\d+)?");

    private ActivityPlanner() { }

    /** Il testo e il nome di uno use case del modello: quello del processo e quelli inclusi. */
    public interface Source {
        /** Le righe dello scenario; lista vuota se il testo non c'e'. */
        List<StepRow> rows(String useCaseId);
        /** Il nome; null se lo use case non e' nel modello. */
        String name(String useCaseId);
    }

    public enum Kind { INITIAL, TIME, ACTION, ENTRY, EXIT, OBJECT, DATASTORE, DECISION, MERGE, FINAL }

    public static final class Node extends Box {
        public final Kind kind;
        public final String name;
        /** Indice della corsia in {@link Plan#lanes}. */
        public final int lane;
        /** Numero della riga nella Struttura COSMIC; 0 per i nodi che non vengono da una riga. */
        public final int step;

        Node(Kind kind, String name, int lane, int step) {
            this.kind = kind;
            this.name = name;
            this.lane = lane;
            this.step = step;
        }

        boolean executable() { return kind == Kind.ACTION || kind == Kind.ENTRY || kind == Kind.EXIT || kind == Kind.TIME; }
        boolean object() { return kind == Kind.OBJECT || kind == Kind.DATASTORE; }
        @Override public String toString() { return kind + (step > 0 ? " " + step : "") + super.toString(); }
    }

    public static final class Flow {
        public final Node from;
        public final Node to;
        /** true = flusso di oggetti, false = flusso di controllo. */
        public final boolean object;
        /** Con le parentesi quadre; null se non c'e'. */
        public final String guard;
        public final List<double[]> points = new ArrayList<>();
        /** Dove va scritta la guardia; null se non c'e'. */
        public Box label;

        Flow(Node from, Node to, boolean object, String guard) {
            this.from = from;
            this.to = to;
            this.object = object;
            this.guard = guard;
        }
        @Override public String toString() { return from + " -> " + to; }
    }

    public static final class Lane extends Box {
        public final String name;
        public final boolean system;
        Lane(String name, boolean system) {
            this.name = name;
            this.system = system;
        }
    }

    /** Il commento accanto ai passi di uno use case incluso. */
    public static final class Group extends Box {
        public final String useCaseId;
        public String text;
        /** Quanti altri commenti ha dentro, uno nell'altro: quelli senza stanno accanto alle corsie. */
        int inside;
        int firstRow, lastRow;
        Group(String useCaseId) { this.useCaseId = useCaseId; }
    }

    public static final class Plan {
        public final String useCaseId;
        public final String fpId;
        public final String name;
        /** L'evento scatenante, scritto accanto al nodo iniziale. */
        public final String trigger;
        public final List<Lane> lanes = new ArrayList<>();
        public final List<Node> nodes = new ArrayList<>();
        public final List<Flow> flows = new ArrayList<>();
        public final List<Group> groups = new ArrayList<>();
        /** Dove va scritto l'evento scatenante: il nome del nodo iniziale, o la frase del nodo di tempo. */
        public Box triggerLabel;
        public int width;
        public int height;

        Plan(String useCaseId, String fpId, String name, String trigger) {
            this.useCaseId = useCaseId;
            this.fpId = fpId;
            this.name = name;
            this.trigger = trigger;
        }

        /** E, X, R, W contati sul diagramma: R42 e R43 (Entry), R45 (Exit), R47 (Read), R46 (Write) di [UML20], p. 183. */
        public int[] counts() {
            int[] c = new int[4];
            for (Node n : nodes) {
                if (n.kind == Kind.ENTRY || n.kind == Kind.TIME) c[0]++;
                if (n.kind == Kind.EXIT) c[1]++;
            }
            for (Flow f : flows) {
                if (f.from.kind == Kind.DATASTORE) c[2]++;
                if (f.to.kind == Kind.DATASTORE) c[3]++;
            }
            return c;
        }

        /** Tutto cio' che si vede: due piani con la stessa firma danno lo stesso diagramma. */
        public String signature() {
            StringBuilder s = new StringBuilder(name).append('\n').append(trigger);
            for (Lane l : lanes) s.append("\nL ").append(l.name).append(l);
            for (Node n : nodes) s.append("\nN ").append(n).append(n.name);
            for (Flow f : flows) {
                s.append("\nF ").append(f).append(f.guard);
                for (double[] p : f.points) s.append(' ').append(Math.round(p[0])).append(',').append(Math.round(p[1]));
            }
            for (Group g : groups) s.append("\nG ").append(g).append(g.text);
            return s.toString();
        }
    }

    // ------------------------------------------------------------------ dalle righe della misura al flusso

    private static final class Item {
        final SubProcess sp;
        final int step;
        final boolean counted;
        final char type;
        final String source;
        StepRow text;
        int mainStep = -1;
        boolean system;
        String user;
        /** La frase, senza la parte che dice dove va il flusso. */
        String name;
        boolean drawn = true;
        /** -1 = non lo dice, 0 = finisce, altrimenti il passo a cui riprende ({@link #HERE}: senza numero). */
        int goesTo = -1;
        Scope child;

        Item(SubProcess sp, int step, boolean counted, String source) {
            this.sp = sp;
            this.step = step;
            this.counted = counted;
            this.source = source;
            String t = sp.dataMovementType == null ? "" : sp.dataMovementType.trim().toUpperCase(Locale.ROOT);
            char c = t.isEmpty() ? '-' : t.startsWith("EX") ? 'X' : t.charAt(0);
            type = c == 'D' ? 'W' : c;
        }

        boolean main() { return text == null || text.main; }
    }

    private static final int HERE = Integer.MAX_VALUE;

    /** I passi di uno use case dentro il processo. */
    private static final class Scope {
        final String useCaseId;
        /** I casi astratti da cui eredita passi: stanno nel suo stesso flusso. */
        final Set<String> inherited = new LinkedHashSet<>();
        final List<Item> items = new ArrayList<>();
        Scope(String useCaseId) { this.useCaseId = useCaseId; }
        boolean owns(String id) { return useCaseId.equals(id) || inherited.contains(id); }
    }

    /** Un flusso alternativo o un'eccezione. */
    private static final class Path {
        final StepRow first;
        final List<Item> items = new ArrayList<>();
        Path(StepRow first) { this.first = first; }

        int goesTo() {
            int to = -1;
            for (Item i : items) if (i.goesTo >= 0) to = i.goesTo;
            return to;
        }

        String guard() {
            String section = first.section == null ? "" : first.section.trim();
            Matcher m = SECTION.matcher(section);
            String name = m.find() ? m.group().trim() : section;
            if (name.length() > 40) name = name.substring(0, 37).trim() + "...";
            String label = first.label == null || first.label.startsWith("0.") ? "" : first.label.trim();
            String s = name.isEmpty() ? label : label.isEmpty() ? name : name + ", " + label;
            int colon = section.indexOf(':');
            String title = colon < 0 ? "" : section.substring(colon + 1).trim();
            if (!title.isEmpty() && (s.length() + title.length() + 4) * CHAR <= COL / 2 + SIDE_GAP + SIDE - 10) s += ": " + title;
            return "[" + s + "]";
        }
    }

    private static Scope scopes(UseCase uc, FunctionalProcess fp, int[] cfp) {
        Scope root = new Scope(uc.id);
        Deque<Scope> open = new ArrayDeque<>();
        open.push(root);
        for (int i = 0; i < fp.subProcesses.size(); i++) {
            SubProcess sp = fp.subProcesses.get(i);
            String from = sp.inlinedFrom == null ? uc.id : sp.inlinedFrom;
            boolean known = false;
            for (Scope s : open) known |= s.owns(from);
            if (known) {
                while (!open.peek().owns(from)) open.pop();
            } else {
                List<Item> before = open.peek().items;
                Item opener = before.isEmpty() ? null : before.get(before.size() - 1);
                String said = opener == null || opener.sp.description == null ? "" : opener.sp.description;
                if (opener != null && opener.child == null && (INCLUDE.matcher(said).find() || said.contains(from))) {
                    opener.child = new Scope(from);
                    open.push(opener.child);
                } else {
                    open.peek().inherited.add(from);
                }
            }
            open.peek().items.add(new Item(sp, sp.step > 0 ? sp.step : i + 1, cfp[i] > 0, from));
        }
        return root;
    }

    /** La riga del documento da cui viene ogni passo, il suo numero, chi lo fa e dove manda il flusso. */
    private static void read(Scope scope, Source source) {
        List<String> ids = new ArrayList<>(scope.inherited);
        ids.add(0, scope.useCaseId);
        for (String id : ids) {
            List<StepRow> rows = source.rows(id);
            if (rows == null || rows.isEmpty()) continue;
            List<String> lines = new ArrayList<>();
            for (StepRow r : rows) lines.add(r.text);
            List<Item> own = new ArrayList<>();
            List<String> wanted = new ArrayList<>();
            for (Item i : scope.items) {
                if (!i.source.equals(id)) continue;
                own.add(i);
                wanted.add(i.sp.added ? null : i.sp.description);
            }
            int[] at = SentenceLocator.locate(lines, wanted);
            int[] number = new int[rows.size()];
            for (int j = 0, ordinal = 0; j < number.length; j++) {
                if (!rows.get(j).main) continue;
                ordinal++;
                number[j] = rows.get(j).baseStep() > 0 ? rows.get(j).baseStep() : ordinal;
            }
            for (int i = 0, last = -1; i < own.size(); i++) {
                if (at[i] >= 0) last = at[i];
                for (int j = i + 1; last < 0 && j < own.size(); j++) if (at[j] >= 0) last = at[j];      // prima di ogni frase trovata: come la prima
                if (last < 0) break;
                own.get(i).text = rows.get(last);
                own.get(i).mainStep = number[last];
            }
        }
        boolean anyMain = false;
        for (Item i : scope.items) anyMain |= i.main();
        for (Item i : scope.items) {
            if (!anyMain) i.text = null;
            String said = i.sp.description == null ? "" : i.sp.description.trim();
            i.name = said;
            i.system = i.type == 'X' || i.type == 'R' || i.type == 'W' || i.type != 'E'
                    && StepAnalyzer.isSystemStep(i.text == null ? null : i.text.actor, PREMISE.matcher(said).replaceFirst(""));
            Matcher m = GOES.matcher(said);
            if (m.find()) {
                boolean ends = m.group(1).toLowerCase(Locale.ROOT).matches("(?:end|terminate|stop)s?");
                String rest = said.substring(0, m.start()).trim();
                Matcher n = STEP_NO.matcher(m.group(2));
                if (!i.main() || ends) {
                    i.goesTo = ends ? 0 : n.find() ? Integer.parseInt(n.group(1)) : HERE;
                    if (!rest.isEmpty()) i.name = rest;
                    else if (!i.counted) i.drawn = false;
                }
            }
            if (i.child != null) read(i.child, source);
        }
    }

    private static List<Path> paths(Scope scope) {
        List<Path> out = new ArrayList<>();
        Map<StepRow, Path> of = new HashMap<>();
        Map<String, Path> open = new HashMap<>();
        for (Item i : scope.items) {
            if (i.main()) continue;
            Path p = of.get(i.text);
            if (p == null) {
                String section = i.text.section == null ? "" : i.text.section;
                Matcher m = LETTER.matcher(i.text.label == null ? "" : i.text.label.trim());
                boolean lettered = m.matches();
                String key = section + "|" + (lettered ? m.group(1).toLowerCase(Locale.ROOT) : "");
                // "Exceptions" e' un elenco: ogni riga e' un'eccezione a se', salvo quelle che la continuano ("6.a1", "7.a2") o dicono solo dove va il flusso
                boolean list = !section.matches(".*\\d.*") && section.matches("(?i).*\\b(?:exceptions|flows|scenarios|extensions)\\b.*");
                boolean continues = !list || !i.drawn || lettered && !m.group(2).isEmpty() && Integer.parseInt(m.group(2)) > 1;
                p = continues ? open.get(key) : null;
                if (p == null) out.add(p = new Path(i.text));
                open.put(key, p);
                of.put(i.text, p);
            }
            p.items.add(i);
        }
        return out;
    }

    // ------------------------------------------------------------------ il flusso, fascia per fascia

    /** Dove il flusso riprende: il nodo nasce quando la fascia si disegna. */
    private static final class Join {
        final List<Return> returns = new ArrayList<>();
        Node node;
    }

    private static final class Return {
        final Pending from;
        final int afterRow;
        Return(Pending from, int afterRow) {
            this.from = from;
            this.afterRow = afterRow;
        }
    }

    /** L'arco che aspetta il prossimo nodo. {@code depth} >= 0: passa a sinistra, saltando un'alternativa. */
    private static final class Pending {
        final Node from;
        final String guard;
        final int depth;
        Pending(Node from, String guard, int depth) {
            this.from = from;
            this.guard = guard;
            this.depth = depth;
        }
    }

    private static final class Row {
        final Node main;
        Node side;
        int y, h, enter;
        /** L'arco di controllo che entra dall'alto; null per la prima fascia. */
        Pending in;
        /** Sotto la fascia esce un ritorno verso destra. */
        boolean leaves;
        Row(Node main) { this.main = main; }
    }

    private static final class Builder {
        final Plan plan;
        final List<Row> rows = new ArrayList<>();
        final List<Join> joins = new ArrayList<>();
        final Map<String, Integer> lanes = new HashMap<>();
        final int system;
        Pending pending;
        int depth, levels;

        Builder(Plan plan) {
            this.plan = plan;
            system = plan.lanes.size() - 1;
            for (int i = 0; i < system; i++) lanes.put(key(plan.lanes.get(i).name), i);
        }

        Row row(Kind kind, String name, int lane, int step) {
            Row r = new Row(new Node(kind, name, lane, step));
            plan.nodes.add(r.main);
            r.in = pending;
            rows.add(r);
            pending = new Pending(r.main, null, -1);
            return r;
        }

        void scope(Scope scope) {
            List<Item> main = new ArrayList<>();
            for (Item i : scope.items) if (i.main() && i.drawn) main.add(i);
            int n = main.size();
            List<List<Path>> after = new ArrayList<>(), before = new ArrayList<>();
            Join[] far = new Join[n + 1], near = new Join[n + 1];
            for (int k = 0; k <= n; k++) {
                after.add(new ArrayList<>());
                before.add(new ArrayList<>());
            }
            int start = rows.isEmpty() && n > 0 ? 1 : 0;                         // nodo di tempo: niente prima di lui
            Map<Path, Join> to = new HashMap<>();
            for (Path p : paths(scope)) {
                int at = p.first.baseStep();
                for (String s : new String[]{p.items.get(0).sp.description, p.first.text, p.first.section}) {
                    Matcher m = STEP_NO.matcher(s == null || GOES.matcher(s).find() && !p.items.get(0).drawn ? "" : s);
                    if (at <= 0 && m.find()) at = Integer.parseInt(m.group(1));
                }
                if (at <= 0 && n > 0) at = main.get(n - 1).mainStep;
                int first = first(main, at), k = first;
                boolean stated = first < n && main.get(first).mainStep == at;
                Item head = p.items.get(0);
                boolean reaction = stated && head.system != main.get(first).system;
                while (stated && k < n && main.get(k).mainStep == at && (reaction || checks(main.get(k)))) k++;
                boolean past = stated && (k == n || main.get(k).mainStep != at);
                k = Math.max(k, start);
                (past || !stated ? after : before).get(k).add(p);              // un passo che la misura non ha: dopo quello prima
                int goes = p.goesTo();
                if (goes <= 0) continue;
                int target = goes == HERE ? k : Math.max(start, first(main, goes));
                Join[] where = target == k && before.get(k).contains(p) ? near : far;
                if (where[target] == null) where[target] = new Join();
                to.put(p, where[target]);
            }
            for (int k = 0; k <= n; k++) {
                for (Path p : after.get(k)) path(p, to.get(p));
                join(far[k], k < n ? main.get(k) : null);
                for (Path p : before.get(k)) path(p, to.get(p));
                join(near[k], k < n ? main.get(k) : null);
                if (k < n) item(main.get(k));
            }
        }

        /** Il primo passo con quel numero, altrimenti il primo dopo. */
        private static int first(List<Item> main, int step) {
            for (int i = 0; i < main.size(); i++) if (main.get(i).mainStep == step) return i;
            for (int i = 0; i < main.size(); i++) if (main.get(i).mainStep > step) return i;
            return main.size();
        }

        private static boolean checks(Item i) {
            return i.system && i.type != 'X' && i.type != 'W' && CHECK.matcher(i.name).find();
        }

        private void join(Join j, Item next) {
            if (j == null) return;
            j.node = row(Kind.MERGE, "", next == null ? system : laneOf(next), 0).main;
            joins.add(j);
        }

        private void path(Path p, Join to) {
            Node decision = row(Kind.DECISION, "", system, 0).main;
            int mine = depth++;
            pending = new Pending(decision, p.guard(), -1);
            for (Item i : p.items) if (i.drawn) item(i);
            depth--;
            boolean direct = pending.from == decision;
            if (to != null) {
                to.returns.add(new Return(pending, rows.size() - 1));
                if (!direct || pending.depth >= 0) rows.get(rows.size() - 1).leaves = true;
            } else {
                row(Kind.FINAL, "", pending.from.lane, 0);
                direct = false;
            }
            pending = new Pending(decision, "[else]", direct ? -1 : mine);
            if (!direct) levels = Math.max(levels, mine + 1);
        }

        private void item(Item i) {
            boolean time = rows.isEmpty();
            Kind kind = !i.counted ? Kind.ACTION : i.type == 'E' ? (time ? Kind.TIME : Kind.ENTRY) : i.type == 'X' ? Kind.EXIT : Kind.ACTION;
            Row r = row(kind, i.step + ". " + i.name, laneOf(i), i.step);
            if (i.counted) {
                boolean stored = i.type == 'R' || i.type == 'W';
                String group = text(i.sp.dataGroup), object = text(i.sp.objectOfInterest);
                String name = group.isEmpty() ? object : object.isEmpty() || key(object).equals(key(group)) ? group : group + " : " + object;
                int lane = i.type == 'X' ? lanes.getOrDefault(key(i.user), 0) : system;
                r.side = new Node(stored ? Kind.DATASTORE : Kind.OBJECT, name, lane, i.step);
                plan.nodes.add(r.side);
                plan.flows.add(i.type == 'R' ? new Flow(r.side, r.main, true, null) : new Flow(r.main, r.side, true, null));
            }
            if (i.child == null || i.child.items.isEmpty()) return;
            Group g = new Group(i.child.useCaseId);
            int others = plan.groups.size();
            g.firstRow = rows.size();
            scope(i.child);
            g.lastRow = rows.size() - 1;
            List<Item> own = i.child.items;
            g.text = own.get(0).step + "\n" + last(i.child);
            for (Group o : plan.groups.subList(others, plan.groups.size())) g.inside = Math.max(g.inside, o.inside + 1);
            if (g.lastRow >= g.firstRow) plan.groups.add(g);
        }

        private static int last(Scope s) {
            Item i = s.items.get(s.items.size() - 1);
            return i.child == null || i.child.items.isEmpty() ? i.step : last(i.child);
        }

        int laneOf(Item i) { return i.system ? system : lanes.getOrDefault(key(i.user), 0); }
    }

    // ------------------------------------------------------------------ piano

    /**
     * @param user chi avvia il processo se nessun movimento nomina un functional user (l'attore primario); null se non si sa
     * @param groupText il testo del commento di uno use case incluso, da: id, nome, primo e ultimo passo
     */
    public static Plan plan(UseCase uc, FunctionalProcess fp, String user, Source source, java.util.function.Function<String[], String> groupText) {
        Scope root = scopes(uc, fp, new CosmicCalculator().cfpPerSubProcess(fp));
        read(root, source);
        Plan plan = new Plan(uc.id, fp.fpId, uc.id + " " + text(fp.fpName == null ? uc.name : fp.fpName), text(fp.triggeringEvent));
        for (String l : users(root, user)) plan.lanes.add(new Lane(l, false));
        plan.lanes.add(new Lane("System", true));

        Builder b = new Builder(plan);
        Item head = root.items.isEmpty() ? null : root.items.get(0);
        boolean timer = head != null && head.main() && head.counted && head.type == 'E' && TIMER.matcher(text(head.sp.functionalUser)).find();
        if (!timer) b.row(Kind.INITIAL, plan.trigger, head == null || head.system ? 0 : b.laneOf(head), 0);
        b.scope(root);
        b.row(Kind.FINAL, "", b.pending.from.lane, 0);
        for (Group g : plan.groups) {
            String[] steps = g.text.split("\n");
            g.text = groupText.apply(new String[]{g.useCaseId, text(source.name(g.useCaseId)), steps[0], steps[1]});
        }
        layout(b);
        return plan;
    }

    /** I functional user dei movimenti, nell'ordine in cui compaiono, e a chi tocca ogni passo che non ne nomina uno. */
    private static List<String> users(Scope root, String primary) {
        Map<String, String> found = new LinkedHashMap<>();
        List<Item> all = new ArrayList<>();
        collect(root, all);
        for (Item i : all) {
            String fu = text(i.sp.functionalUser);
            if ((i.type == 'E' || i.type == 'X') && !fu.isEmpty() && !key(fu).equals("system")) {
                found.putIfAbsent(key(fu), fu);
                i.user = fu;
            }
        }
        if (found.isEmpty()) {
            String name = text(primary).isEmpty() ? "User" : text(primary);
            found.put(key(name), name);
        }
        String last = found.values().iterator().next();
        for (Item i : all) {
            // "System | The Hotel Manager browses the results": la colonna attore sbaglia, la frase dice chi agisce
            if (i.type == '-') for (String f : found.keySet()) if ((key(i.name) + " ").matches("(?:the )?" + Pattern.quote(f) + " .*")) i.system = false;
            if (i.user == null) {
                String who = key((i.text == null || i.text.actor == null ? "" : i.text.actor) + " " + i.name.split("\\b(?:clicks|selects|presses|fills|enters)\\b")[0]);
                boolean goesOn = (" " + who + " ").contains(" " + key(last) + " ");                      // "Hotel manager, Operator": quello che sta agendo
                for (Map.Entry<String, String> f : found.entrySet()) {
                    if (i.user == null && !i.system && !goesOn && (" " + who + " ").contains(" " + f.getKey() + " ")) i.user = f.getValue();
                }
                if (i.user == null) i.user = last;
            }
            if (!i.system) last = i.user;
        }
        return new ArrayList<>(found.values());
    }

    private static void collect(Scope s, List<Item> out) {
        for (Item i : s.items) {
            out.add(i);
            if (i.child != null) collect(i.child, out);
        }
    }

    private static String text(String s) { return s == null ? "" : s.trim(); }
    private static String key(String s) { return text(s).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim(); }

    // ------------------------------------------------------------------ geometria

    private static int lines(String text, int width) { return DiagramPlanner.wrap(text, (width - 16) / CHAR).size(); }

    private static void size(Node n) {
        switch (n.kind) {
            case INITIAL: case FINAL: n.w = n.h = DOT; return;
            case DECISION: case MERGE: n.w = n.h = DIAMOND; return;
            case OBJECT: case DATASTORE:
                n.w = SIDE;
                n.h = Math.max(36, (lines(n.name, SIDE) + (n.kind == Kind.DATASTORE ? 1 : 0)) * LINE + 14);
                return;
            case TIME:
                n.w = 40;
                n.h = 44;
                return;
            default:
                n.w = COL;
                n.h = Math.max(40, (lines(n.name, COL) + (n.kind == Kind.ACTION ? 0 : 1)) * LINE + 16);
        }
    }

    /** Quanto e' alto un testo largo {@code width}. */
    private static int labelHeight(String text, int width) { return DiagramPlanner.wrap(text, width / CHAR).size() * LINE; }

    private static void layout(Builder b) {
        Plan plan = b.plan;
        List<Row> rows = b.rows;
        for (Node n : plan.nodes) size(n);

        // in verticale
        int y = MARGIN + HEADER + 16;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i), up = i == 0 ? null : rows.get(i - 1);
            if (up != null) y += GAP + (up.main.kind == Kind.DECISION ? 6 : 0) + (r.in != null && r.in.depth >= 0 || up.leaves ? TRACK : 0);
            r.h = Math.max(r.main.h, r.side == null ? 0 : r.side.h);
            if (r.main.kind == Kind.INITIAL) r.h = Math.max(r.h, labelHeight(plan.trigger, COL - DOT - 16));
            if (r.main.kind == Kind.TIME) r.h = Math.max(r.h, labelHeight(r.main.name, COL - r.main.w - 10));
            for (Group g : plan.groups) {                                        // il commento ha bisogno del suo spazio
                if (g.lastRow != i || g.firstRow != i) continue;
                r.h = Math.max(r.h, lines(g.text, NOTE) * LINE + 12);
            }
            r.y = y;
            r.enter = y - 13;
            y += r.h;
        }
        int bottom = y + 20;

        // i ritorni a destra: quelli allo stesso punto insieme, i piu' corti piu' vicini alle forme
        Map<Join, int[]> spans = new LinkedHashMap<>();
        for (Join j : b.joins) {
            int at = rowOf(rows, j.node), min = at, max = at;
            for (Return r : j.returns) {
                min = Math.min(min, r.afterRow);
                max = Math.max(max, r.afterRow);
            }
            spans.put(j, new int[]{min, max, 0});
        }
        List<int[]> placed = new ArrayList<>(spans.values());
        placed.sort((p, q) -> (p[1] - p[0]) - (q[1] - q[0]));
        int channels = 0;
        for (int i = 0; i < placed.size(); i++) {
            int[] s = placed.get(i);
            for (int j = 0; j < i; j++) {
                int[] o = placed.get(j);
                if (o[0] <= s[1] && s[0] <= o[1]) s[2] = Math.max(s[2], o[2] + 1);
            }
            channels = Math.max(channels, s[2] + 1);
        }

        // in orizzontale
        int x = MARGIN;
        int left = PAD + (b.levels == 0 ? 0 : b.levels * TRACK + 4);
        for (int i = 0; i < plan.lanes.size(); i++) {
            Lane l = plan.lanes.get(i);
            l.x = x;
            l.y = MARGIN;
            l.w = (i == 0 ? left : PAD) + COL + PAD;
            if (l.system) l.w += SIDE_GAP + SIDE + (channels == 0 ? 0 : channels * TRACK + 4);
            l.h = bottom - MARGIN;
            x = l.right();
        }
        int right = x, deepest = 0;
        for (Group g : plan.groups) deepest = Math.max(deepest, g.inside + 1);
        Lane system = plan.lanes.get(plan.lanes.size() - 1);
        int returnX = system.x + (plan.lanes.size() == 1 ? left : PAD) + COL + SIDE_GAP + SIDE + TRACK;
        for (Row r : rows) {
            place(r, r.main, column(plan, left, r.main.lane));
            if (r.side != null) place(r, r.side, r.side.kind == Kind.DATASTORE ? column(plan, left, r.side.lane) + COL + SIDE_GAP : column(plan, left, r.side.lane) + (COL - SIDE) / 2);
        }
        Row top = rows.get(0);
        if (top.main.kind == Kind.INITIAL) {
            top.main.x = column(plan, left, top.main.lane);
            top.main.y = top.y;
            plan.triggerLabel = box(top.main.right() + 8, top.y, COL - DOT - 16, Math.max(LINE, labelHeight(plan.trigger, COL - DOT - 16)));
        } else if (top.main.kind == Kind.TIME) {
            int col = column(plan, left, top.main.lane), w = COL - top.main.w - 10;           // a sinistra: a destra esce il suo gruppo di dati
            top.main.x = col + COL - top.main.w;
            plan.triggerLabel = box(col, top.y, w, labelHeight(top.main.name, w));
        }
        for (Group g : plan.groups) {
            Row from = rows.get(g.firstRow), to = rows.get(g.lastRow);
            g.x = right + 16 + g.inside * (NOTE + 10);
            g.y = from.y;
            g.w = NOTE;
            g.h = to.y + to.h - from.y;
        }

        // gli archi di controllo
        for (int i = 1; i < rows.size(); i++) {
            Row r = rows.get(i);
            Flow f = new Flow(r.in.from, r.main, false, r.in.guard);
            start(f, r.in, r.enter, plan);
            double at = f.points.get(f.points.size() - 1)[0], cx = r.main.cx();
            if (r.in.depth < 0 && Math.abs(at - cx) >= 1) f.points.add(new double[]{at, r.enter});
            if (Math.abs(at - cx) >= 1) f.points.add(new double[]{cx, r.enter});
            f.points.add(new double[]{cx, r.main.y});
            plan.flows.add(f);
        }
        for (Join j : b.joins) {
            double lane = returnX + spans.get(j)[2] * TRACK;
            for (Return back : j.returns) {
                Flow f = new Flow(back.from.from, j.node, false, back.from.guard);
                Row after = rows.get(back.afterRow);
                double leave = after.y + after.h + 10;
                Node a = back.from.from;
                if (back.from.depth < 0 && a.kind == Kind.DECISION) {
                    f.points.add(new double[]{a.right(), a.cy()});
                    leave = a.cy();
                    if (f.guard != null) f.label = box(a.right() + 6, (int) a.cy() - 16, f.guard.length() * CHAR, LINE);
                } else {
                    start(f, back.from, leave, plan);
                    if (back.from.depth < 0) f.points.add(new double[]{a.cx(), leave});
                }
                f.points.add(new double[]{lane, leave});
                f.points.add(new double[]{lane, j.node.cy()});
                f.points.add(new double[]{j.node.right(), j.node.cy()});
                plan.flows.add(f);
            }
        }
        for (Flow f : plan.flows) {
            if (!f.object) continue;
            boolean toRight = f.from.x < f.to.x;
            f.points.add(new double[]{toRight ? f.from.right() : f.from.x, f.from.cy()});
            f.points.add(new double[]{toRight ? f.to.x : f.to.right(), f.from.cy()});
        }
        plan.width = right + MARGIN + (plan.groups.isEmpty() ? 0 : deepest * (NOTE + 10) + 6);
        plan.height = bottom + MARGIN;
    }

    /** I primi punti di un arco: dal fondo della forma, o a sinistra e giu' fino a {@code y} se salta un'alternativa. */
    private static void start(Flow f, Pending p, double y, Plan plan) {
        Node a = p.from;
        if (p.depth < 0) {
            f.points.add(new double[]{a.cx(), a.bottom()});
            if (f.guard != null) f.label = box((int) a.cx() + 8, a.bottom() + 1, f.guard.length() * CHAR, LINE);
            return;
        }
        double x = plan.lanes.get(0).x + TRACK + p.depth * TRACK;
        f.points.add(new double[]{a.x, a.cy()});
        f.points.add(new double[]{x, a.cy()});
        f.points.add(new double[]{x, y});
        if (f.guard != null) f.label = box(a.x - 6 - f.guard.length() * CHAR, (int) a.cy() - 16, f.guard.length() * CHAR, LINE);
    }

    private static int column(Plan plan, int left, int lane) { return plan.lanes.get(lane).x + (lane == 0 ? left : PAD); }

    private static void place(Row r, Node n, int x) {
        boolean column = n.kind == Kind.DATASTORE || n.kind == Kind.OBJECT;
        n.x = column ? x : x + (COL - n.w) / 2;
        n.y = r.y + (r.h - n.h) / 2;
    }

    private static int rowOf(List<Row> rows, Node n) {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).main == n) return i;
        return 0;
    }

    private static Box box(int x, int y, int w, int h) {
        Box b = new Box();
        b.x = x;
        b.y = y;
        b.w = w;
        b.h = h;
        return b;
    }

    // ------------------------------------------------------------------ controllo

    /** Che cosa non va nel piano; vuoto = il diagramma si puo' disegnare. {@code measured}: E, X, R, W del processo nel report. */
    public static List<String> check(Plan plan, int[] measured) {
        List<String> bad = new ArrayList<>();
        int[] c = plan.counts();
        if (!Arrays.equals(c, measured)) bad.add("conti sul diagramma E/X/R/W " + Arrays.toString(c) + ", misura " + Arrays.toString(measured));
        wellFormed(plan, bad);
        geometry(plan, bad);
        return bad;
    }

    private static void wellFormed(Plan plan, List<String> bad) {
        int starts = 0;
        for (Node n : plan.nodes) {
            int in = 0, out = 0, objects = 0;
            for (Flow f : plan.flows) {
                if (f.object) {
                    if (f.from == n || f.to == n) objects++;
                    if (f.from == n && !f.from.object() && !f.to.object()) bad.add("flusso di oggetti senza nodo oggetto: " + f);
                    continue;
                }
                if (f.to == n) in++;
                if (f.from == n) out++;
            }
            boolean start = n.kind == Kind.INITIAL || n.kind == Kind.TIME;
            if (start) starts++;
            boolean ok = n.object() ? in == 0 && out == 0 && objects == 1
                    : n.kind == Kind.FINAL ? in == 1 && out == 0
                    : n.kind == Kind.DECISION ? in == 1 && out == 2
                    : n.kind == Kind.MERGE ? in >= 2 && out == 1
                    : in == (start ? 0 : 1) && out == 1;
            if (!ok) bad.add("nodo mal formato: " + n + " entranti " + in + ", uscenti " + out + ", oggetti " + objects);
        }
        if (starts != 1) bad.add("inizi del processo: " + starts);
        for (Flow f : plan.flows) if (!plan.nodes.contains(f.from) || !plan.nodes.contains(f.to)) bad.add("arco senza un estremo: " + f);
    }

    private static void geometry(Plan plan, List<String> bad) {
        Map<Box, String> boxes = new LinkedHashMap<>();
        for (Node n : plan.nodes) boxes.put(n, n.toString());
        for (Group g : plan.groups) boxes.put(g, "commento " + g.useCaseId);
        for (Flow f : plan.flows) if (f.label != null) boxes.put(f.label, "guardia " + f.guard);
        if (plan.triggerLabel != null) boxes.put(plan.triggerLabel, "evento scatenante");
        List<Box> all = new ArrayList<>(boxes.keySet());
        for (int i = 0; i < all.size(); i++) {
            Box a = all.get(i);
            for (int j = i + 1; j < all.size(); j++) {
                Box q = all.get(j);
                if (a.x < q.right() && q.x < a.right() && a.y < q.bottom() && q.y < a.bottom()) bad.add("sovrapposti: " + boxes.get(a) + " e " + boxes.get(q));
            }
        }
        for (Node n : plan.nodes) {
            Lane l = plan.lanes.get(n.lane);
            if (n.x < l.x || n.right() > l.right() || n.y < l.y + HEADER || n.bottom() > l.bottom()) bad.add("fuori dalla sua corsia: " + n);
        }
        for (Flow f : plan.flows) {
            for (Box q : all) {
                if (q == f.from || q == f.to || q == f.label) continue;
                for (int i = 1; i < f.points.size(); i++) {
                    double[] p = f.points.get(i - 1), r = f.points.get(i);
                    if (Math.min(p[0], r[0]) < q.right() - 1 && Math.max(p[0], r[0]) > q.x + 1 && Math.min(p[1], r[1]) < q.bottom() - 1 && Math.max(p[1], r[1]) > q.y + 1) {
                        bad.add("l'arco " + f + " passa su " + boxes.get(q));
                        break;
                    }
                }
            }
        }
        if (crossings(plan) > 0) bad.add("incroci fra archi: " + crossings(plan));
    }

    /** Quante volte due archi si incrociano; i ritorni allo stesso punto condividono l'ultimo tratto e non contano. */
    static int crossings(Plan plan) {
        int n = 0;
        for (int i = 0; i < plan.flows.size(); i++) {
            for (int j = i + 1; j < plan.flows.size(); j++) {
                Flow a = plan.flows.get(i), b = plan.flows.get(j);
                if (a.to == b.to && a.to.kind == Kind.MERGE) continue;
                for (int p = 1; p < a.points.size(); p++) for (int q = 1; q < b.points.size(); q++) if (cross(a.points.get(p - 1), a.points.get(p), b.points.get(q - 1), b.points.get(q))) n++;
            }
        }
        return n;
    }

    /** Segmenti orizzontali e verticali: si incrociano, o si sovrappongono sulla stessa retta. */
    private static boolean cross(double[] a, double[] b, double[] c, double[] d) {
        double ax0 = Math.min(a[0], b[0]), ax1 = Math.max(a[0], b[0]), ay0 = Math.min(a[1], b[1]), ay1 = Math.max(a[1], b[1]);
        double cx0 = Math.min(c[0], d[0]), cx1 = Math.max(c[0], d[0]), cy0 = Math.min(c[1], d[1]), cy1 = Math.max(c[1], d[1]);
        boolean av = ax1 - ax0 < 1, cv = cx1 - cx0 < 1;
        if (av && cv) return Math.abs(ax0 - cx0) < 1 && Math.min(ay1, cy1) - Math.max(ay0, cy0) > 1;
        if (!av && !cv) return Math.abs(ay0 - cy0) < 1 && Math.min(ax1, cx1) - Math.max(ax0, cx0) > 1;
        return av ? cx0 < ax0 && ax0 < cx1 && ay0 < cy0 && cy0 < ay1 : ax0 < cx0 && cx0 < ax1 && cy0 < ay0 && ay0 < cy1;
    }

    /** Nessun testo a disposizione. */
    public static final Source NO_TEXT = new Source() {
        @Override public List<StepRow> rows(String useCaseId) { return Collections.emptyList(); }
        @Override public String name(String useCaseId) { return null; }
    };
}
