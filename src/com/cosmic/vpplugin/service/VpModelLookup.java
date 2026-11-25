package com.cosmic.vpplugin.service;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * v5.1 - Ricerca nel database del progetto VP gli elementi MODEL di un certo tipo, a qualunque livello di package.
 *
 * Serve al generatore per riusare un elemento che esiste gia' (es. l'{@code IActor} "Hotel manager" creato in una
 * generazione precedente o a mano) invece di duplicarlo. Come in {@code VpProjectReader} l'enumerazione passa da
 * reflection ({@code allLevelModelElementIterator} con ripiego su {@code modelElementIterator}): la firma esatta
 * varia tra le edizioni di VP, e se nessuna e' disponibile la lista e' semplicemente vuota (il chiamante allora
 * crea l'elemento: comportamento sicuro, al peggio un duplicato come nella v5.0).
 *
 * <h3>v6.0 - Riconciliazione (idempotenza della generazione UML)</h3>
 * Per riusare package, System Boundary, diagrammi e use case gia' presenti la classe espone, SEMPRE per reflection
 * (nessuna nuova dipendenza compile-time dall'Open API): {@link #diagramsOf}, {@link #diagramElementsOf},
 * {@link #modelElementOf}, {@link #diagramOf}, {@link #elementById}, {@link #endOf} e {@link #systemModelType}.
 * Se una firma non esiste nell'edizione di VP in uso il metodo restituisce una lista vuota / null e il generatore
 * ripiega sulla creazione (come prima della v6.0).
 */
public final class VpModelLookup {

    private VpModelLookup() { }

    /** Tutti gli elementi del tipo dato ({@code IModelElementFactory.MODEL_TYPE_*}); lista vuota se l'API non risponde. */
    public static List<Object> elementsOfType(String modelType) {
        IProject project;
        try {
            project = ApplicationManager.instance().getProjectManager().getProject();
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
        return elementsOfType(project, modelType);
    }

    /** Come {@link #elementsOfType(String)} ma sul progetto indicato (v6.0: serve a chi ha gia' il riferimento). */
    public static List<Object> elementsOfType(IProject project, String modelType) {
        List<Object> out = new ArrayList<>();
        if (project == null || modelType == null) {
            return out;
        }
        for (String method : new String[]{"allLevelModelElementIterator", "modelElementIterator"}) {
            try {
                Method m = VpProjectReader.findPublicMethod(project.getClass(), method, String.class);   // risale alle interfacce pubbliche
                if (m == null) {
                    continue;
                }
                Object it = m.invoke(project, modelType);
                if (it instanceof Iterator) {
                    Iterator<?> iterator = (Iterator<?>) it;
                    while (iterator.hasNext()) {
                        out.add(iterator.next());
                    }
                    return out;
                }
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException e) {
                System.out.println("[COSMIC AI] " + method + "(" + modelType + ") non riuscito: " + e);
            }
        }
        return out;
    }

    /**
     * v6.0 - Tipo VP dell'{@code ISystem} (System Boundary): la costante {@code MODEL_TYPE_SYSTEM} letta per reflection
     * (se l'edizione non la espone, "System").
     */
    public static String systemModelType() {
        try {
            Object v = IModelElementFactory.class.getField("MODEL_TYPE_SYSTEM").get(null);
            if (v instanceof String) {
                return (String) v;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { /* costante assente: valore standard */ }
        return "System";
    }

    /** Estremo ({@code getFrom}/{@code getTo}) di una relazione VP, senza dipendere dalla firma dell'interfaccia. */
    public static Object endOf(Object relationship, String getter) {
        return VpProjectReader.endOf(relationship, getter);
    }

    /** Id dell'elemento (model, diagramma o forma) per reflection; null se non disponibile. */
    public static String idOf(Object element) {
        Object o = VpProjectReader.endOf(element, "getId");
        return o == null ? null : String.valueOf(o);
    }

    /** {@code project.getModelElementById(id)} per reflection (null se non esiste o l'API non risponde). */
    public static Object elementById(IProject project, String id) {
        if (project == null || id == null) {
            return null;
        }
        try {
            Method m = VpProjectReader.findPublicMethod(project.getClass(), "getModelElementById", String.class);
            return m == null ? null : m.invoke(project, id);
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException e) {
            return null;
        }
    }

    /** Tutti i diagrammi del progetto ({@code diagramIterator()} o {@code toDiagramArray()}); lista vuota se l'API non risponde. */
    public static List<Object> diagramsOf(IProject project) {
        List<Object> out = new ArrayList<>();
        collect(project, "diagramIterator", out);
        if (out.isEmpty()) {
            collect(project, "toDiagramArray", out);
        }
        return out;
    }

    /** Il diagramma con questo id ({@code getDiagramById}), null se non esiste o l'API non risponde. */
    public static Object diagramOf(IProject project, String diagramId) {
        if (project == null || diagramId == null) {
            return null;
        }
        try {
            Method m = VpProjectReader.findPublicMethod(project.getClass(), "getDiagramById", String.class);
            if (m != null) {
                return m.invoke(project, diagramId);
            }
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException ignored) { /* ripiego sotto */ }
        for (Object d : diagramsOf(project)) {
            if (diagramId.equals(idOf(d))) {
                return d;
            }
        }
        return null;
    }

    /** Le forme (viste) di un diagramma ({@code toDiagramElementArray()} o {@code diagramElementIterator()}); vuota se l'API non risponde. */
    public static List<Object> diagramElementsOf(Object diagram) {
        List<Object> out = new ArrayList<>();
        collect(diagram, "toDiagramElementArray", out);
        if (out.isEmpty()) {
            collect(diagram, "diagramElementIterator", out);
        }
        return out;
    }

    /** L'elemento MODEL a cui punta una forma ({@code getModelElement()}), null se non disponibile. */
    public static Object modelElementOf(Object diagramElement) {
        return VpProjectReader.endOf(diagramElement, "getModelElement");
    }

    /** Figli diretti di un elemento ({@code toChildArray()} o {@code childIterator()}); vuota se l'API non risponde. */
    public static List<Object> childrenOf(Object element) {
        List<Object> out = new ArrayList<>();
        collect(element, "toChildArray", out);
        if (out.isEmpty()) {
            collect(element, "childIterator", out);
        }
        return out;
    }

    private static void collect(Object target, String noArgMethod, List<Object> into) {
        if (target == null) {
            return;
        }
        try {
            Method m = VpProjectReader.findPublicMethod(target.getClass(), noArgMethod);
            if (m == null) {
                return;
            }
            Object r = m.invoke(target);
            if (r instanceof Iterator) {
                Iterator<?> it = (Iterator<?>) r;
                while (it.hasNext()) {
                    into.add(it.next());
                }
            } else if (r instanceof Object[]) {
                for (Object o : (Object[]) r) {
                    into.add(o);
                }
            }
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException e) {
            System.out.println("[COSMIC AI] " + noArgMethod + " non riuscito: " + e);
        }
    }
}
