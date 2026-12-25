package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.generator.DiagramPlanner.Box;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.Arrow;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.ClassBox;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.ClassPlan;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.ContextPlan;
import com.cosmic.vpplugin.generator.MeasureDiagramPlanner.User;
import com.vp.plugin.DiagramManager;
import com.vp.plugin.diagram.ICaptionUIModel;
import com.vp.plugin.diagram.IConnectorUIModel;
import com.vp.plugin.diagram.IDiagramElement;
import com.vp.plugin.diagram.IDiagramUIModel;
import com.vp.plugin.diagram.IShapeUIModel;
import com.vp.plugin.diagram.format.LineStyle;
import com.vp.plugin.diagram.shape.IClassUIModel;
import com.vp.plugin.model.IClass;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IPackage;
import com.vp.plugin.model.ISimpleRelationship;
import com.vp.plugin.model.IStereotype;
import com.vp.plugin.model.ITaggedValue;
import com.vp.plugin.model.ITaggedValueContainer;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.awt.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Disegna in Visual Paradigm il contesto COSMIC e le classi del dominio (SPECIFICA U12 e U13), tutti e due su un diagramma delle classi: VP non
 * ha un tipo per il contesto (il data flow non c'e' in tutte le edizioni, il Basic Diagram e' in dismissione). Gli elementi stanno in un package
 * per diagramma, lontano da quelli degli use case. Solo EDT.
 */
public final class MeasureDiagramGenerator {

    static final String NOTE_NAME = "cosmic-measure-note", ENTITY = "entity", OBJECT = "object of interest";
    private static final String DATA_GROUP = MeasureDiagramPlanner.DATA_GROUP;
    /** Quale stile di VP e' tratteggiato non e' documentato: se questo non lo fosse, il confine si riconosce dal nome. */
    private static final LineStyle DASHED = LineStyle.Style2;

    /** I testi del disegno, nella lingua dell'interfaccia. */
    public static final class Texts {
        public String title, note, boundary, storage;
    }

    /** Una classe come si vede sul diagramma. */
    public static final class ClassView {
        public final String shapeId, classId;
        public final int x, y;

        public ClassView(String shapeId, String classId, int x, int y) {
            this.shapeId = shapeId;
            this.classId = classId;
            this.x = x;
            this.y = y;
        }
    }

    private final DiagramManager diagrams;
    private final Function<String, IModelElement> factory;
    private final Function<String, IStereotype> stereotypes;
    private final Consumer<String> log;

    public MeasureDiagramGenerator(DiagramManager diagrams, Consumer<String> log) {
        this(diagrams, IModelElementFactory.instance()::create, CosmicProfile::classifier, log);
    }

    MeasureDiagramGenerator(DiagramManager diagrams, Function<String, IModelElement> factory, Function<String, IStereotype> stereotypes, Consumer<String> log) {
        this.diagrams = diagrams;
        this.factory = factory;
        this.stereotypes = stereotypes;
        this.log = log;
    }

    // ------------------------------------------------------------------ contesto

    /**
     * @param existing    il diagramma da rifare, o null
     * @param numbersOnly sono cambiati solo i CFP: si riscrivono le frecce e le forme restano dove le ha messe chi misura
     * @return il diagramma, o null se VP non lo ha accettato
     */
    public IDiagramUIModel context(ContextPlan plan, Texts texts, IDiagramUIModel existing, boolean numbersOnly) {
        if (existing != null && numbersOnly && rewrite(plan, texts, existing)) return existing;
        IDiagramUIModel diagram = existing;
        IPackage home = null;
        try {
            if (diagram == null) diagram = diagrams.createDiagram(DiagramManager.DIAGRAM_TYPE_CLASS_DIAGRAM);
            else clear(diagram);
            diagram.setName(texts.title);
            home = home(texts.title);
            note(diagram, home, texts.note, plan.note);
            IModelElement boundary = create(IModelElementFactory.MODEL_TYPE_PACKAGE, texts.boundary, home);
            IShapeUIModel frame = (IShapeUIModel) shape(diagram, boundary, plan.boundary);
            style(() -> frame.getLineModel().setLineStyle(DASHED));
            style(() -> frame.getFillColor().setTransparency(com.vp.plugin.diagram.format.IFillColor.TRANSPARENT));

            IClassUIModel software = box(diagram, boundary, "software", plan.system, plan.software);
            style(() -> software.getLineModel().setWeight(3f));
            IClassUIModel storage = plan.storage == null ? null : box(diagram, boundary, "persistent storage", texts.storage, plan.storage);
            Map<User, IDiagramElement> users = new HashMap<>();
            for (User u : plan.users) users.put(u, box(diagram, home, "functional user", u.name, u));      // con gli angoli arrotondati VP non scrive il nome
            for (Arrow a : plan.arrows) {
                IDiagramElement other = a.user == null ? storage : users.get(a.user);
                boolean toSoftware = a.type == MeasureDiagramPlanner.E || a.type == MeasureDiagramPlanner.R;
                flow(diagram, home, a, toSoftware ? other : software, toSoftware ? software : other);
            }
            return diagram;
        } catch (RuntimeException e) {
            return failed(texts.title, e, home, diagram);
        }
    }

    /**
     * Una Dependency con uno stereotipo nostro («flow» e' una parola chiave riservata, allegato C). Un InformationFlow ([OMG] 20.1) direbbe meglio la
     * stessa cosa, ma VP 18.1 ne scrive solo «flow»: il numero di CFP non si leggerebbe (P-10.1.112).
     */
    private void flow(IDiagramUIModel diagram, IModelElement home, Arrow a, IDiagramElement from, IDiagramElement to) {
        Point[] points = {point(a.from), point(a.to)};
        IModelElement m = create(IModelElementFactory.MODEL_TYPE_DEPENDENCY, a.text(), home);
        m.addStereotype(MeasureDiagramPlanner.MOVEMENT);
        ((ISimpleRelationship) m).setFrom(from.getModelElement());
        ((ISimpleRelationship) m).setTo(to.getModelElement());
        IDiagramElement c = diagrams.createConnector(diagram, m, from, to, points);
        if (c == null) throw new IllegalStateException("freccia rifiutata da VP: " + a.text());
        if (!(c instanceof IConnectorUIModel)) return;
        IConnectorUIModel cm = (IConnectorUIModel) c;
        cm.setConnectorStyle(IConnectorUIModel.CS_OBLIQUE);
        style(() -> UseCaseDiagramGenerator.pinEnds(cm, points));
        style(() -> label(cm, a.label));
    }

    /** VP calcola quanto e' grande la scritta; il plugin sceglie solo dove sta il suo centro. */
    private static void label(IConnectorUIModel c, Box at) {
        UseCaseDiagramGenerator.computeCaption(c);
        ICaptionUIModel caption = c.getCaptionUIModel();
        int w = Math.max(caption.getWidth(), at.w), h = Math.max(caption.getHeight(), at.h);
        caption.setBounds((int) at.cx() - w / 2, (int) at.cy() - h / 2, w, h);
    }

    /** Riscrive i CFP sulle frecce; false se il disegno non ha piu' tutte le sue parti. */
    private static boolean rewrite(ContextPlan plan, Texts texts, IDiagramUIModel diagram) {
        List<IConnectorUIModel> found = new ArrayList<>();
        IModelElement note = null;
        for (IDiagramElement e : elements(diagram)) if (NOTE_NAME.equals(nameOf(e))) note = e.getModelElement();
        for (Arrow a : plan.arrows) {
            boolean toSoftware = a.type == MeasureDiagramPlanner.E || a.type == MeasureDiagramPlanner.R;
            IConnectorUIModel flow = null;
            for (IDiagramElement e : elements(diagram)) {
                if (!(e instanceof IConnectorUIModel) || !(e.getModelElement() instanceof ISimpleRelationship)) continue;
                ISimpleRelationship r = (ISimpleRelationship) e.getModelElement();
                IModelElement other = toSoftware ? r.getFrom() : r.getTo();
                String prefix = a.text().substring(0, a.text().indexOf(' '));
                if (other != null && String.valueOf(r.getName()).startsWith(prefix) && (a.user == null || a.user.name.equals(other.getName()))) flow = (IConnectorUIModel) e;
            }
            if (flow == null) return false;
            found.add(flow);
        }
        if (note == null) return false;
        for (int i = 0; i < found.size(); i++) found.get(i).getModelElement().setName(plan.arrows.get(i).text());
        note.setDescription(texts.note);
        return true;
    }

    // ------------------------------------------------------------------ classi del dominio

    /**
     * Allinea il diagramma alla misura senza rifarlo: le classi che ci sono restano dove sono, con le associazioni e gli attributi aggiunti a mano.
     *
     * @param known id della classe in VP -&gt; chiave dell'oggetto; esce aggiornata
     * @param was   le righe della misura di ogni classe all'ultimo disegno, per riconoscere un oggetto che ha cambiato nome
     * @param spots oggetto -&gt; dove stava la sua classe (x, y): se torna, torna li'
     */
    public IDiagramUIModel classes(ClassPlan plan, Texts texts, IDiagramUIModel existing, Map<String, String> known, Map<String, ? extends Set<?>> was, Map<String, int[]> spots) {
        IDiagramUIModel diagram = existing;
        IPackage home = null;
        Map<String, String> now = new LinkedHashMap<>();
        Map<String, IClassUIModel> views = new LinkedHashMap<>(), others = new LinkedHashMap<>();
        try {
            IDiagramElement note = null;
            int bottom = 0;
            if (diagram == null) {
                diagram = diagrams.createDiagram(DiagramManager.DIAGRAM_TYPE_CLASS_DIAGRAM);
            } else {
                for (IDiagramElement e : elements(diagram)) {
                    if (e instanceof IShapeUIModel) bottom = Math.max(bottom, e.getY() + e.getHeight());
                    if (NOTE_NAME.equals(nameOf(e))) note = e;
                    if (!(e instanceof IClassUIModel) || e.getModelElement() == null) continue;
                    Map<String, IClassUIModel> in = known.containsKey(e.getModelElement().getId()) ? views : others;
                    in.putIfAbsent(e.getModelElement().getId(), (IClassUIModel) e);
                }
                adopt(plan, known, views, others);
                if (views.isEmpty()) clear(diagram);
                else home = views.values().iterator().next().getModelElement().getParent() instanceof IPackage
                        ? (IPackage) views.values().iterator().next().getModelElement().getParent() : null;
            }
            diagram.setName(texts.title);
            if (home == null) home = home(texts.title);
            if (views.isEmpty() || note == null) note(diagram, home, texts.note, plan.note);
            else note.getModelElement().setDescription(texts.note);

            Map<ClassBox, IClassUIModel> matched = match(plan, known, views, was);
            boolean fresh = matched.isEmpty();
            for (Map.Entry<String, IClassUIModel> v : views.entrySet()) if (!matched.containsValue(v.getValue())) quietly(v.getValue().getModelElement()::delete);
            int x = MeasureDiagramPlanner.MARGIN, next = bottom + MeasureDiagramPlanner.GAP, below = next;
            for (ClassBox b : plan.classes) {
                IClassUIModel v = matched.get(b);
                IClass c = v == null ? (IClass) create(IModelElementFactory.MODEL_TYPE_CLASS, b.name, home) : (IClass) v.getModelElement();
                fill(c, b);
                if (v == null) {
                    Box at = b;
                    int[] spot = spots.get(b.key);
                    if (!fresh && spot != null && free(diagram, spot, b)) {      // un oggetto che era gia' nel diagramma: dov'era
                        at = new Box();
                        at.x = spot[0];
                        at.y = spot[1];
                        at.w = b.w;
                        at.h = b.h;
                    } else if (!fresh) {                                         // un oggetto nuovo: sotto a quello che c'e' gia'
                        if (x > MeasureDiagramPlanner.MARGIN && x + b.w > plan.width) {
                            x = MeasureDiagramPlanner.MARGIN;
                            next = below;
                        }
                        below = Math.max(below, next + b.h + MeasureDiagramPlanner.GAP);
                        at = new Box();
                        at.x = x;
                        at.y = next;
                        at.w = b.w;
                        at.h = b.h;
                        x += b.w + MeasureDiagramPlanner.GAP;
                    }
                    v = plain((IClassUIModel) shape(diagram, c, at));
                } else {                                                         // dov'e', al piu' piu' grande
                    int w = Math.max(v.getWidth(), MeasureDiagramPlanner.widthOf(b)), h = Math.max(v.getHeight(), MeasureDiagramPlanner.heightOf(b, w));
                    if (w != v.getWidth() || h != v.getHeight()) v.setBounds(v.getX(), v.getY(), w, h);
                }
                showGroups(v, c);
                caption(v);
                now.put(c.getId(), b.key);
            }
            known.clear();
            known.putAll(now);
            return diagram;
        } catch (RuntimeException e) {
            if (!views.isEmpty()) throw e;                                       // c'e' il lavoro di chi misura: il diagramma resta com'e'
            return failed(texts.title, e, home, diagram);
        }
    }

    /**
     * Le classi che il plugin non conosce ma che portano il nome di un oggetto rimasto senza classe: dopo un Ctrl+Z in VP, o in un progetto riaperto,
     * la classe di prima torna con un altro id, e farne una nuova la mostrerebbe due volte (P-10.1.114).
     */
    private static void adopt(ClassPlan plan, Map<String, String> known, Map<String, IClassUIModel> views, Map<String, IClassUIModel> others) {
        Set<String> drawn = new HashSet<>();
        for (String id : views.keySet()) drawn.add(known.get(id));
        for (ClassBox b : plan.classes) {
            if (drawn.contains(b.key)) continue;
            for (Map.Entry<String, IClassUIModel> o : others.entrySet()) {
                String name = nameOf(o.getValue());
                if (views.containsKey(o.getKey()) || name == null || !b.key.equals(MeasureDiagramPlanner.objectKey(name))) continue;
                known.put(o.getKey(), b.key);
                views.put(o.getKey(), o.getValue());
                break;
            }
        }
    }

    private static boolean free(IDiagramUIModel diagram, int[] at, Box size) {
        for (IDiagramElement e : elements(diagram)) {
            if (e instanceof IShapeUIModel && at[0] < e.getX() + e.getWidth() && e.getX() < at[0] + size.w && at[1] < e.getY() + e.getHeight() && e.getY() < at[1] + size.h) return false;
        }
        return true;
    }

    /** Le classi che si vedono sul diagramma; una classe con due forme compare due volte. */
    public static List<ClassView> classViews(IDiagramUIModel diagram) {
        List<ClassView> out = new ArrayList<>();
        for (IDiagramElement e : elements(diagram)) {
            if (e instanceof IClassUIModel && e.getModelElement() != null) out.add(new ClassView(e.getId(), e.getModelElement().getId(), e.getX(), e.getY()));
        }
        return out;
    }

    /** Toglie una forma dal diagramma e lascia la sua classe nel modello. */
    public static void removeView(IDiagramUIModel diagram, String shapeId) {
        for (IDiagramElement e : elements(diagram)) if (e.getId() != null && e.getId().equals(shapeId)) quietly(e::deleteViewOnly);
    }

    /** Ogni oggetto con la sua classe: per chiave, altrimenti quella che descriveva piu' righe in comune (l'oggetto ha cambiato nome). */
    private static Map<ClassBox, IClassUIModel> match(ClassPlan plan, Map<String, String> known, Map<String, IClassUIModel> views, Map<String, ? extends Set<?>> was) {
        Map<ClassBox, IClassUIModel> out = new LinkedHashMap<>();
        Set<String> free = new HashSet<>(views.keySet());
        for (ClassBox b : plan.classes) {
            for (String id : views.keySet()) {
                if (out.containsKey(b) || !free.contains(id) || !b.key.equals(known.get(id))) continue;
                out.put(b, views.get(id));
                free.remove(id);
            }
        }
        for (ClassBox b : plan.classes) {
            if (out.containsKey(b)) continue;
            String best = null;
            int most = 0;
            for (String id : views.keySet()) {
                if (!free.contains(id) || was.get(id) == null) continue;
                int shared = 0;
                for (Object row : b.rows) if (was.get(id).contains(row)) shared++;
                if (shared <= most) continue;
                most = shared;
                best = id;
            }
            if (best == null) continue;
            out.put(b, views.get(best));
            free.remove(best);
        }
        return out;
    }

    /**
     * Nome, stereotipo e gruppi di dati della classe. I gruppi sono i valori dello stereotipo, non attributi: quelli [UML20] R22 li legge come
     * attributi dei dati, e lo scomparto resta di chi misura.
     */
    private void fill(IClass c, ClassBox b) {
        if (!b.name.equals(c.getName())) c.setName(b.name);
        String kind = b.persistent() ? ENTITY : OBJECT, other = b.persistent() ? OBJECT : ENTITY;
        if (c.hasStereotype(other)) c.removeStereotype(other);
        if (!c.hasStereotype(kind)) stereotype(c, kind);
        ITaggedValueContainer values = c.getTaggedValues();
        if (values == null) {
            values = (ITaggedValueContainer) factory.apply(IModelElementFactory.MODEL_TYPE_TAGGED_VALUE_CONTAINER);
            c.setTaggedValues(values);
        }
        IStereotype st = stereotypes.apply(kind);
        ITaggedValue groups = null;
        for (ITaggedValue tv : valuesOf(c)) if (DATA_GROUP.equals(tv.getName())) groups = tv;
        if (b.groups.isEmpty()) {
            if (groups != null) values.removeTaggedValue(groups);
        } else {
            if (groups == null) {
                groups = values.createTaggedValue();
                groups.setName(DATA_GROUP);
                groups.setType(ITaggedValue.TYPE_MULTI_LINE_TEXT);
            }
            groups.setValue(String.join(MeasureDiagramPlanner.SEPARATOR, b.groups));
            CosmicProfile.bind(groups, st, DATA_GROUP);
        }
        c.setDescription(b.total() + " CFP: " + b.cfp[0] + " E, " + b.cfp[1] + " X, " + b.cfp[2] + " R, " + b.cfp[3] + " W. " + String.join(", ", b.useCases));
    }

    private static ITaggedValue[] valuesOf(IClass c) {
        ITaggedValue[] all = c.getTaggedValues() == null ? null : c.getTaggedValues().toTaggedValueArray();
        return all == null ? new ITaggedValue[0] : all;
    }

    /** Sulla forma solo i gruppi di dati, non gli altri valori che VP mette su ogni classe. */
    private void showGroups(IClassUIModel v, IClass c) {
        List<String> hidden = new ArrayList<>();
        for (ITaggedValue tv : valuesOf(c)) if (!DATA_GROUP.equals(tv.getName())) hidden.add(tv.getId());
        style(() -> {
            v.setShowTaggedValues(IShapeUIModel.SHOW_TAGGED_VALUES_CUSTOMIZED);
            v.setHiddenTaggedValueIds(hidden.toArray(new String[0]));
        });
    }

    // ------------------------------------------------------------------ pezzi in comune

    /** Toglie dal diagramma e dal modello cio' che ci ha messo il plugin: il package con tutto quello che contiene. */
    private static void clear(IDiagramUIModel diagram) {
        Set<IModelElement> homes = new HashSet<>();
        for (IDiagramElement e : elements(diagram)) {
            if (NOTE_NAME.equals(nameOf(e)) && e.getModelElement().getParent() instanceof IPackage) homes.add(e.getModelElement().getParent());
        }
        for (int connectors = 1; connectors >= 0; connectors--) {
            for (IDiagramElement e : elements(diagram)) if (e instanceof IConnectorUIModel == (connectors == 1) && inside(e.getModelElement(), homes)) quietly(e::deleteModel);
        }
        for (IModelElement h : homes) quietly(h::delete);
    }

    private static boolean inside(IModelElement m, Set<IModelElement> homes) {
        for (IModelElement p = m; p != null; p = p.getParent()) if (homes.contains(p)) return true;
        return false;
    }

    private IDiagramUIModel failed(String title, RuntimeException e, IPackage home, IDiagramUIModel diagram) {
        log.accept("Diagramma '" + title + "' non disegnato: " + e);
        if (home != null) quietly(home::delete);
        if (diagram != null) quietly(diagram::delete);
        return null;
    }

    private IPackage home(String name) {
        IPackage p = (IPackage) factory.apply(IModelElementFactory.MODEL_TYPE_PACKAGE);
        p.setName(name);
        return p;
    }

    private IModelElement create(String type, String name, IModelElement parent) {
        IModelElement e = factory.apply(type);
        e.setName(name);
        parent.addChild(e);
        return e;
    }

    private void note(IDiagramUIModel diagram, IModelElement home, String text, Box at) {
        IModelElement n = create(IModelElementFactory.MODEL_TYPE_NOTE, NOTE_NAME, home);
        n.setDescription(text);
        shape(diagram, n, at);
    }

    private IClassUIModel box(IDiagramUIModel diagram, IModelElement parent, String stereotype, String name, Box at) {
        IModelElement c = create(IModelElementFactory.MODEL_TYPE_CLASS, name, parent);
        stereotype(c, stereotype);
        IClassUIModel v = plain((IClassUIModel) shape(diagram, c, at));
        caption(v);
        return v;
    }

    /** Il testo della forma: subito, perche' su un diagramma aperto VP non esegue la richiesta differita (P-10.1.110), e di nuovo alla prossima apertura. */
    private static void caption(IDiagramElement v) {
        UseCaseDiagramGenerator.refreshCaption(v);
        v.setRequestResetCaption(true);
    }

    /** Il rettangolo della notazione UML: con «entity» VP disegnerebbe un cerchio senza nome. */
    private IClassUIModel plain(IClassUIModel v) {
        style(() -> v.setDisplayAsRobustnessAnalysisIcon(false));
        style(() -> v.setPresentationOption(IShapeUIModel.PRESENTATION_OPTION_STANDARD));
        return v;
    }

    private IDiagramElement shape(IDiagramUIModel diagram, IModelElement m, Box at) {
        IDiagramElement v = diagrams.createDiagramElement(diagram, m);
        if (!(v instanceof IShapeUIModel)) throw new IllegalStateException("forma non creata: " + m.getName());
        ((IShapeUIModel) v).setBounds(at.x, at.y, at.w, at.h);
        return v;
    }

    private void stereotype(IModelElement m, String name) {
        IStereotype st = stereotypes.apply(name);
        if (st != null) m.addStereotype(st);
        else m.addStereotype(name);
    }

    /** Un dettaglio dell'aspetto: se VP non lo accetta il diagramma resta valido. */
    private void style(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException | LinkageError e) {
            log.accept("Aspetto non applicato: " + e);
        }
    }

    private static IDiagramElement[] elements(IDiagramUIModel diagram) {
        IDiagramElement[] all = diagram == null ? null : diagram.toDiagramElementArray();
        return all == null ? new IDiagramElement[0] : all;
    }

    private static String nameOf(IDiagramElement e) { return e.getModelElement() == null ? null : e.getModelElement().getName(); }

    private static Point point(double[] p) { return new Point((int) Math.round(p[0]), (int) Math.round(p[1])); }

    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException ignored) { /* gia' eliminato insieme a chi lo contiene */ }
    }
}
