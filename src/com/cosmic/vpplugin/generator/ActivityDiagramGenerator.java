package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.generator.ActivityPlanner.Flow;
import com.cosmic.vpplugin.generator.ActivityPlanner.Group;
import com.cosmic.vpplugin.generator.ActivityPlanner.Kind;
import com.cosmic.vpplugin.generator.ActivityPlanner.Lane;
import com.cosmic.vpplugin.generator.ActivityPlanner.Node;
import com.cosmic.vpplugin.generator.ActivityPlanner.Plan;
import com.cosmic.vpplugin.generator.DiagramPlanner.Box;
import com.vp.plugin.DiagramManager;
import com.vp.plugin.diagram.IActivityDiagramUIModel;
import com.vp.plugin.diagram.ICaptionUIModel;
import com.vp.plugin.diagram.IConnectorUIModel;
import com.vp.plugin.diagram.IDiagramElement;
import com.vp.plugin.diagram.IDiagramUIModel;
import com.vp.plugin.diagram.IShapeTypeConstants;
import com.vp.plugin.diagram.IShapeUIModel;
import com.vp.plugin.diagram.shape.IActivityPartitionHeaderUIModel;
import com.vp.plugin.diagram.shape.IActivitySwimlane2CompartmentUIModel;
import com.vp.plugin.diagram.shape.IActivitySwimlane2NewUIModel;
import com.vp.plugin.model.IAcceptEventAction;
import com.vp.plugin.model.IActivity;
import com.vp.plugin.model.IActivityPartition;
import com.vp.plugin.model.IActivitySwimlane2;
import com.vp.plugin.model.IControlFlow;
import com.vp.plugin.model.IEvent;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.ISimpleRelationship;
import com.vp.plugin.model.IStereotype;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.awt.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Disegna in Visual Paradigm il piano di {@link ActivityPlanner}: l'Activity e' posseduta dallo use case e il diagramma e' un suo sotto-diagramma
 * (SPECIFICA U11). Le forme nascono nella posizione definitiva, poi gli archi con i punti del piano. Solo EDT.
 *
 * <p>Le corsie seguono l'esempio ufficiale di VP (knowhow.visual-paradigm.com/openapi/activity-diagram-swimlane): la forma della swimlane con
 * una testata per corsia e uno scomparto sotto ogni testata, e i nodi figli dello scomparto.</p>
 */
public final class ActivityDiagramGenerator {

    private static final String NOTE_NAME = "cosmic-included-steps";
    /** Gli elementi di questi diagrammi: chi ascolta le modifiche del progetto non se ne occupa. */
    private static final Set<String> TYPES = new HashSet<>(Arrays.asList(IModelElementFactory.MODEL_TYPE_ACTIVITY, IModelElementFactory.MODEL_TYPE_ACTIVITY_ACTION,
            IModelElementFactory.MODEL_TYPE_ACTIVITY_FINAL_NODE, IModelElementFactory.MODEL_TYPE_ACTIVITY_OBJECT_FLOW, IModelElementFactory.MODEL_TYPE_ACTIVITY_PARTITION,
            IModelElementFactory.MODEL_TYPE_ACTIVITY_SWIMLANE2, IModelElementFactory.MODEL_TYPE_ACCEPT_EVENT_ACTION, IModelElementFactory.MODEL_TYPE_CONTROL_FLOW,
            IModelElementFactory.MODEL_TYPE_DATA_STORE_NODE, IModelElementFactory.MODEL_TYPE_DECISION_NODE, IModelElementFactory.MODEL_TYPE_INITIAL_NODE,
            IModelElementFactory.MODEL_TYPE_MERGE_NODE, IModelElementFactory.MODEL_TYPE_OBJECT_NODE, IModelElementFactory.MODEL_TYPE_EVENT,
            IModelElementFactory.MODEL_TYPE_EVENT_TYPE_TIME));

    private final DiagramManager diagrams;
    private final Function<String, IModelElement> factory;
    private final Function<String, IStereotype> stereotypes;
    private final Consumer<String> log;

    public ActivityDiagramGenerator(DiagramManager diagrams, Consumer<String> log) {
        this(diagrams, IModelElementFactory.instance()::create, CosmicProfile::movement, log);
    }

    ActivityDiagramGenerator(DiagramManager diagrams, Function<String, IModelElement> factory, Function<String, IStereotype> stereotypes, Consumer<String> log) {
        this.diagrams = diagrams;
        this.factory = factory;
        this.stereotypes = stereotypes;
        this.log = log;
    }

    /** true se l'elemento e' di un tipo che esiste solo nei diagrammi di attivita'. */
    public static boolean draws(IModelElement element) {
        return element != null && TYPES.contains(element.getModelType());
    }

    /**
     * @param existing il diagramma gia' disegnato per lo stesso processo, da rifare; null = uno nuovo
     * @return il diagramma, o null se VP non lo ha accettato (il registro dice perche')
     */
    public IDiagramUIModel draw(Plan plan, IModelElement useCase, IDiagramUIModel existing) {
        IDiagramUIModel diagram = existing;
        IActivity activity = null;
        try {
            if (diagram == null) {
                diagram = diagrams.createDiagram(DiagramManager.DIAGRAM_TYPE_ACTIVITY_DIAGRAM);
                useCase.addSubDiagram(diagram);
            } else {
                clear(diagram);
            }
            diagram.setName(plan.name);
            if (diagram instanceof IActivityDiagramUIModel) ((IActivityDiagramUIModel) diagram).setShowDiagramFrame(false);
            activity = (IActivity) create(IModelElementFactory.MODEL_TYPE_ACTIVITY, plan.name, useCase);
            fill(plan, diagram, activity);
            return diagram;
        } catch (RuntimeException e) {
            log.accept("Diagramma di attivita' '" + plan.name + "' non disegnato: " + e);
            if (activity != null) quietly(activity::delete);
            if (diagram != null) quietly(diagram::delete);
            return null;
        }
    }

    private IModelElement create(String type, String name, IModelElement parent) {
        IModelElement e = factory.apply(type);
        e.setName(name);
        parent.addChild(e);
        return e;
    }

    private void fill(Plan plan, IDiagramUIModel diagram, IActivity activity) {
        IActivitySwimlane2 swimlane = (IActivitySwimlane2) create(IModelElementFactory.MODEL_TYPE_ACTIVITY_SWIMLANE2, "", activity);
        List<IActivityPartition> partitions = new ArrayList<>();
        for (Lane l : plan.lanes) {
            IActivityPartition p = (IActivityPartition) create(IModelElementFactory.MODEL_TYPE_ACTIVITY_PARTITION, l.name, swimlane);
            swimlane.addVerticalPartition(p);
            partitions.add(p);
        }
        List<IShapeUIModel> cells = lanes(plan, diagram, swimlane, partitions);

        Map<Node, IDiagramElement> views = new HashMap<>();
        Map<String, IModelElement> stores = new HashMap<>();
        for (Node n : plan.nodes) {
            IModelElement m = n.kind == Kind.DATASTORE ? stores.get(n.name) : null;
            IDiagramElement v = m == null ? null : view(diagram, m);
            if (v == null) {
                m = node(n, n.kind == Kind.INITIAL || n.kind == Kind.TIME ? plan.triggerText : n.name, swimlane, activity);
                partitions.get(n.lane).addContainedElement(m);
                if (n.kind == Kind.DATASTORE) stores.put(n.name, m);
                v = view(diagram, m);
            }
            if (v == null) throw new IllegalStateException("forma non creata: " + n);
            place(v, n, cells == null ? null : cells.get(n.lane));
            caption(v, n.kind == Kind.INITIAL || n.kind == Kind.TIME ? plan.triggerLabel : null);
            views.put(n, v);
        }
        for (Group g : plan.groups) {
            IModelElement note = create(IModelElementFactory.MODEL_TYPE_NOTE, NOTE_NAME, activity);
            note.setDescription(g.text);
            IDiagramElement v = view(diagram, note);
            if (v != null) place(v, g, null);
        }
        int failed = 0;
        for (Flow f : plan.flows) if (!connect(diagram, swimlane, f, views.get(f.from), views.get(f.to))) failed++;
        if (failed > 0) throw new IllegalStateException("archi rifiutati da VP: " + failed);
    }

    /** Le corsie; null se VP non le accetta: i nodi restano al loro posto, senza lo sfondo. */
    private List<IShapeUIModel> lanes(Plan plan, IDiagramUIModel diagram, IActivitySwimlane2 swimlane, List<IActivityPartition> partitions) {
        try {
            IActivitySwimlane2NewUIModel shape = (IActivitySwimlane2NewUIModel) diagrams.createDiagramElement(diagram, swimlane);
            Lane first = plan.lanes.get(0), last = plan.lanes.get(plan.lanes.size() - 1);
            shape.setBounds(first.x, first.y, last.right() - first.x, first.h);
            shape.setRequestResetCaption(true);
            List<IShapeUIModel> cells = new ArrayList<>();
            List<String> headerIds = new ArrayList<>(), cellIds = new ArrayList<>();
            for (int i = 0; i < partitions.size(); i++) {
                Lane l = plan.lanes.get(i);
                IActivityPartitionHeaderUIModel header = (IActivityPartitionHeaderUIModel) diagrams.createDiagramElement(diagram, partitions.get(i));
                header.setHorizontal(false);
                header.setSwimlane(shape);
                shape.addChild(header);
                header.setBounds(l.x, l.y, l.w, ActivityPlanner.HEADER);
                caption(header, null);
                IActivitySwimlane2CompartmentUIModel cell = (IActivitySwimlane2CompartmentUIModel) diagrams.createDiagramElement(diagram,
                        IShapeTypeConstants.SHAPE_TYPE_ACTIVITY_SWIMLANE2_COMPARTMENT);
                cell.setVerticalPartitionId(header.getId());
                cell.setBounds(l.x, l.y + ActivityPlanner.HEADER, l.w, l.h - ActivityPlanner.HEADER);
                shape.addChild(cell);
                headerIds.add(header.getId());
                cellIds.add(cell.getId());
                cells.add(cell);
            }
            shape.setVerticalPartitionIds(headerIds.toArray(new String[0]));
            shape.setHorizontalPartitionIds(new String[0]);
            shape.setCompartmentIds(cellIds.toArray(new String[0]));
            return cells;
        } catch (RuntimeException e) {
            log.accept("Corsie di '" + plan.name + "' non disegnate da VP: " + e);
            return null;
        }
    }

    private IModelElement node(Node n, String name, IModelElement parent, IModelElement activity) {
        switch (n.kind) {
            case INITIAL: return described(create(IModelElementFactory.MODEL_TYPE_INITIAL_NODE, name, parent), n.name);
            case FINAL: return create(IModelElementFactory.MODEL_TYPE_ACTIVITY_FINAL_NODE, "", parent);
            case DECISION: return create(IModelElementFactory.MODEL_TYPE_DECISION_NODE, "", parent);
            case MERGE: return create(IModelElementFactory.MODEL_TYPE_MERGE_NODE, "", parent);
            case OBJECT: return create(IModelElementFactory.MODEL_TYPE_OBJECT_NODE, n.name, parent);
            case DATASTORE: return create(IModelElementFactory.MODEL_TYPE_DATA_STORE_NODE, n.name, parent);
            case TIME: {
                IAcceptEventAction a = (IAcceptEventAction) described(create(IModelElementFactory.MODEL_TYPE_ACCEPT_EVENT_ACTION, name, parent), n.name);
                try {                                                            // con un evento di tempo VP disegna la clessidra
                    IEvent time = (IEvent) create(IModelElementFactory.MODEL_TYPE_EVENT, n.name, activity);
                    time.setEventType(factory.apply(IModelElementFactory.MODEL_TYPE_EVENT_TYPE_TIME));
                    a.setTrigger(time);
                } catch (RuntimeException e) {                                   // senza evento resta un'azione che aspetta: il diagramma si legge lo stesso
                    log.accept("Evento di tempo '" + n.name + "' non collegato: " + e);
                }
                return a;
            }
            default: {
                IModelElement a = create(IModelElementFactory.MODEL_TYPE_ACTIVITY_ACTION, n.name, parent);
                if (n.kind == Kind.ACTION) return a;
                String movement = n.kind == Kind.ENTRY ? "entry" : "exit";
                IStereotype st = stereotypes.apply(movement);
                if (st != null) a.addStereotype(st);
                else a.addStereotype(movement);
                return a;
            }
        }
    }

    /** La frase intera, quando il nome sulla forma e' accorciato. */
    private static IModelElement described(IModelElement m, String text) {
        if (!text.equals(m.getName())) m.setDescription(text);
        return m;
    }

    private IDiagramElement view(IDiagramUIModel diagram, IModelElement m) {
        try {
            return diagrams.createDiagramElement(diagram, m);
        } catch (RuntimeException e) {
            return null;                                                         // una seconda vista dello stesso datastore: si fa un altro elemento
        }
    }

    private static void place(IDiagramElement v, Box b, IShapeUIModel cell) {
        if (!(v instanceof IShapeUIModel)) return;
        IShapeUIModel s = (IShapeUIModel) v;
        if (cell != null) cell.addChild(s);
        s.setBounds(b.x, b.y, b.w, b.h);
    }

    /** Il testo della forma: subito e alla prima apertura del diagramma (alcune forme VP le aggiorna solo li'). */
    private static void caption(IDiagramElement v, Box at) {
        if (at == null) {
            UseCaseDiagramGenerator.refreshCaption(v);
            v.setRequestResetCaption(true);
            return;
        }
        setCaption(v, at);
    }

    private static void setCaption(IDiagramElement v, Box at) {
        ICaptionUIModel c = v instanceof IShapeUIModel ? captionOf((IShapeUIModel) v) : v instanceof IConnectorUIModel ? ((IConnectorUIModel) v).getCaptionUIModel() : null;
        if (c == null) return;
        c.setVisible(true);
        c.setBounds(at.x, at.y, at.w, at.h);
    }

    private static ICaptionUIModel captionOf(IShapeUIModel s) {
        Object c = UseCaseDiagramGenerator.invokeValue(s, "getCaptionUIModel");
        return c instanceof ICaptionUIModel ? (ICaptionUIModel) c : null;
    }

    private boolean connect(IDiagramUIModel diagram, IModelElement parent, Flow f, IDiagramElement from, IDiagramElement to) {
        IModelElement m = create(f.object ? IModelElementFactory.MODEL_TYPE_ACTIVITY_OBJECT_FLOW : IModelElementFactory.MODEL_TYPE_CONTROL_FLOW, "", parent);
        ISimpleRelationship r = (ISimpleRelationship) m;
        r.setFrom(from.getModelElement());
        r.setTo(to.getModelElement());
        if (f.guard != null && m instanceof IControlFlow) ((IControlFlow) m).setGuard(f.guard.substring(1, f.guard.length() - 1));      // le parentesi le scrive VP
        Point[] points = new Point[f.points.size()];
        for (int i = 0; i < points.length; i++) points[i] = new Point((int) Math.round(f.points.get(i)[0]), (int) Math.round(f.points.get(i)[1]));
        IDiagramElement c = null;
        try {
            c = diagrams.createConnector(diagram, m, from, to, points);
            if (c == null) c = diagrams.createConnector(diagram, m, from, to, null);
        } catch (RuntimeException e) {
            log.accept("Arco " + f + ": " + e);
        }
        if (c == null) return false;
        if (c instanceof IConnectorUIModel) {
            IConnectorUIModel cm = (IConnectorUIModel) c;
            cm.setConnectorStyle(IConnectorUIModel.CS_OBLIQUE);                  // con lo stile ad angoli VP rifarebbe il percorso
            try {
                UseCaseDiagramGenerator.pinEnds(cm, points);
            } catch (RuntimeException ignored) { /* restano i punti passati */ }
        }
        if (f.label != null) setCaption(c, f.label);
        return true;
    }

    // ------------------------------------------------------------------ rifare e togliere

    /** Toglie un diagramma e la sua Activity: il processo non c'e' piu'. */
    public void remove(IDiagramUIModel diagram) {
        clear(diagram);
        quietly(diagram::delete);
    }

    /** Toglie dal diagramma e dal modello l'Activity che ci sta dentro, con i suoi nodi e archi, e i commenti del plugin. */
    private static void clear(IDiagramUIModel diagram) {
        IDiagramElement[] all = diagram.toDiagramElementArray();
        if (all == null) return;
        Set<IModelElement> activities = new HashSet<>();
        for (IDiagramElement e : all) for (IModelElement m = e.getModelElement(); m != null; m = m.getParent()) if (m instanceof IActivity) activities.add(m);
        for (int connectors = 1; connectors >= 0; connectors--) {
            for (IDiagramElement e : all) {
                if (e instanceof IConnectorUIModel != (connectors == 1)) continue;
                IModelElement m = e.getModelElement();
                if (m == null || draws(m) || NOTE_NAME.equals(m.getName())) quietly(m == null ? e::deleteViewOnly : e::deleteModel);
            }
        }
        for (IModelElement a : activities) quietly(a::delete);
    }

    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException ignored) { /* gia' eliminato insieme a chi lo contiene */ }
    }
}
