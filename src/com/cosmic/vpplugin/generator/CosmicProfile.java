package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.service.TechLog;
import com.vp.plugin.ApplicationManager;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IProfile;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.IStereotype;
import com.vp.plugin.model.ITaggedValue;
import com.vp.plugin.model.ITaggedValueDefinition;
import com.vp.plugin.model.ITaggedValueDefinitionContainer;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * v9.0 - Il Profile "COSMIC" del progetto Visual Paradigm: gli stereotipi della misura e le loro definizioni di tag.
 *
 * <p>[OMG UML 2.5.1, 12.3.3.4, p. 260] uno stereotipo estende una metaclasse e le sue proprieta' sono i "tagged values" dell'elemento a cui e'
 * applicato; [12.3.4, p. 262] gli stereotipi si definiscono in un Profile. Qui: Profile {@value VisualFeedbackApplier#PROFILE_NAME} con
 * {@code COSMIC FP} (metaclasse estesa: UseCase; tag interi cfp, E, X, R, W) e {@code Violation} (UseCase, nessun tag).</p>
 * <p>Si riusa cio' che c'e' gia' nel progetto (Profile e stereotipo con lo stesso nome); se l'API di VP non permette di creare il Profile o le
 * definizioni, {@link #stereotype} restituisce null e il chiamante applica lo stereotipo per nome come fino alla v8.5. L'esito si scrive
 * UNA volta nel log, cosi' al run si vede quale strada e' stata presa.</p>
 */
final class CosmicProfile {

    private static final Map<String, IStereotype> cache = new HashMap<>();
    private static volatile String projectId;
    private static volatile boolean reported;
    private static volatile Consumer<String> log = m -> TechLog.add("[profile] " + m);

    private CosmicProfile() { }

    /** Collega il log del plugin e azzera la cache per una nuova esecuzione. */
    static void reset(Consumer<String> sink) {
        log = sink != null ? sink : (m -> TechLog.add("[profile] " + m));
        cache.clear();
        reported = false;
        projectId = null;
    }

    /** Lo stereotipo {@code name} del Profile COSMIC, con le definizioni di tag {@code tags} (interi); null se VP non lo consente. */
    static IStereotype stereotype(String name, String[] tags) { return stereotype(name, IModelElementFactory.MODEL_TYPE_USE_CASE, tags); }

    /** "entry" ed "exit" dei diagrammi di attivita' ([UML20] R42 e R45, p. 183): estendono la metaclasse dell'azione, senza tag. */
    static IStereotype movement(String name) { return stereotype(name, IModelElementFactory.MODEL_TYPE_ACTIVITY_ACTION, new String[0]); }

    /** Gli stereotipi dei diagrammi di contesto e delle classi: estendono Class; quelli degli oggetti elencano i loro gruppi di dati. */
    static IStereotype classifier(String name) {
        boolean object = MeasureDiagramGenerator.ENTITY.equals(name) || MeasureDiagramGenerator.OBJECT.equals(name);
        return stereotype(name, IModelElementFactory.MODEL_TYPE_CLASS, object ? new String[]{MeasureDiagramPlanner.DATA_GROUP} : new String[0]);
    }

    private static synchronized IStereotype stereotype(String name, String metaclass, String[] tags) {
        IProject project;
        try {
            project = ApplicationManager.instance().getProjectManager().getProject();
        } catch (RuntimeException e) {
            return null;
        }
        if (project == null) return null;
        if (projectId == null || !projectId.equals(project.getId())) {
            cache.clear();
            projectId = project.getId();
        }
        IStereotype known = cache.get(name);
        if (known != null) return known;
        try {
            IProfile profile = findProfile(project);
            if (profile == null) {
                profile = IModelElementFactory.instance().createProfile();
                profile.setName(VisualFeedbackApplier.PROFILE_NAME);
            }
            IStereotype st = profile.getStereotypeByName(name);
            if (st == null) {
                st = profile.createStereotype();
                st.setName(name);
            }
            st.setBaseType(metaclass);
            if (tags.length > 0) {
                ITaggedValueDefinitionContainer defs = st.getTaggedValueDefinitions();
                if (defs == null) {
                    defs = IModelElementFactory.instance().createTaggedValueDefinitionContainer();
                    st.setTaggedValueDefinitions(defs);
                }
                for (String tag : tags) {
                    ITaggedValueDefinition d = defs.getTaggedValueDefinitionByName(tag);
                    if (d == null) {
                        d = defs.createTaggedValueDefinition();
                        d.setName(tag);
                    }
                    d.setType(MeasureDiagramPlanner.DATA_GROUP.equals(tag) ? ITaggedValueDefinition.TYPE_MULTI_LINE_TEXT : ITaggedValueDefinition.TYPE_INTEGER);
                }
            }
            cache.put(name, st);
            if (!reported) {
                reported = true;
                log.accept("Profile '" + VisualFeedbackApplier.PROFILE_NAME + "': stereotipi della misura definiti nel profilo (" + name
                        + ", metaclasse " + metaclass + (tags.length > 0 ? ", tag " + String.join("/", tags) : "") + ").");
            }
            return st;
        } catch (RuntimeException | LinkageError e) {
            if (!reported) {
                reported = true;
                log.accept("Profile '" + VisualFeedbackApplier.PROFILE_NAME + "' non creato (" + e + "): lo stereotipo si applica per nome, come fino alla v8.5.");
            }
            return null;
        }
    }

    /** Lega il tagged value {@code tv} alla definizione {@code tag} dello stereotipo {@code st} (se c'e'). */
    static void bind(ITaggedValue tv, IStereotype st, String tag) {
        if (tv == null || st == null) return;
        try {
            ITaggedValueDefinitionContainer defs = st.getTaggedValueDefinitions();
            ITaggedValueDefinition d = defs == null ? null : defs.getTaggedValueDefinitionByName(tag);
            if (d == null) return;
            if (tv.getTagDefinition() == null || !d.getId().equals(tv.getTagDefinition().getId())) tv.setTagDefinition(d);
            if (tv.getTagDefinitionStereotype() == null || !st.getId().equals(tv.getTagDefinitionStereotype().getId())) {
                tv.setTagDefinitionStereotype(st);
            }
        } catch (RuntimeException | LinkageError ignored) { /* resta il tagged value per nome */ }
    }

    private static IProfile findProfile(IProject project) {
        IModelElement[] all = project.toAllLevelModelElementArray(IModelElementFactory.MODEL_TYPE_PROFILE);
        if (all == null) return null;
        for (IModelElement e : all) {
            if (e instanceof IProfile && VisualFeedbackApplier.PROFILE_NAME.equals(e.getName())) return (IProfile) e;
        }
        return null;
    }
}
