package com.cosmic.vpplugin.listener;

import com.cosmic.vpplugin.generator.ActivityDiagramGenerator;
import com.cosmic.vpplugin.service.TechLog;
import com.vp.plugin.diagram.IDiagramUIModel;
import com.vp.plugin.model.IAssociation;
import com.vp.plugin.model.IExtend;
import com.vp.plugin.model.IInclude;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.IProjectDiagramListener;
import com.vp.plugin.model.IProjectListener;
import com.vp.plugin.model.IProjectModelListener;

import com.cosmic.vpplugin.service.VpModelLookup;

import com.vp.plugin.model.IActor;
import com.vp.plugin.model.IUseCase;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Infrastruttura di ascolto per il ricalcolo COSMIC in tempo reale.
 *
 * AGGIORNAMENTO v2.0 (Epic 4 - Real-Time Sync Assoluto):
 *
 * 1) Rename/Description in tempo reale: {@code modelAdded} ora, oltre a
 *    loggare e invocare {@link #onModelAdded}, AGGANCIA un
 *    {@link PropertyChangeListener} sull'elemento appena aggiunto (se
 *    l'SDK di VP lo supporta: {@code IModelElement} nella maggior parte
 *    delle build implementa il pattern JavaBeans standard di property
 *    change, si veda la guida VP "Model Element Property Change Event").
 *    Il listener viene tenuto in una {@link WeakHashMap} per evitare
 *    doppie registrazioni sullo stesso elemento e per non trattenerne un
 *    riferimento forte dopo la sua eventuale rimozione dal progetto (che
 *    gia' oggi passa da {@code modelRemoved}, dove il listener viene
 *    rimosso esplicitamente).
 *
 * 2) Associazioni complesse: {@code modelAdded}/{@code modelRemoved} ora
 *    riconoscono ANCHE {@code IInclude} e {@code IExtend} (prima solo
 *    {@code IAssociation} veniva gestita, a livello di
 *    {@code CosmicAiService}): questa classe si limita a smistare
 *    l'evento al callback giusto ({@link #onIncludeChanged}/
 *    {@link #onExtendChanged}), lasciando la logica di business al
 *    Service, in linea con la separazione dei ruoli gia' in uso per
 *    {@link #onModelAdded}/{@link #onModelRemoved}.
 *
 * Se nessuno imposta i nuovi callback, il comportamento e' identico a
 * prima (solo logging), grazie ai no-op di default: nessuna funzionalita'
 * pre-esistente viene rimossa da questa revisione.
 */
public class CosmicModelChangeListener implements IProjectListener, IProjectDiagramListener, IProjectModelListener {

    private static final String TODO_PROPERTY_CHANGE_NOTE =
            "IModelElement.addPropertyChangeListener(...) per eventi sul singolo elemento";

    /** Invocato quando un elemento di modello viene aggiunto al progetto. No-op di default. */
    private Consumer<IModelElement> onModelAdded = element -> { };

    /** Invocato quando un elemento di modello viene rimosso dal progetto. No-op di default. */
    private Consumer<IModelElement> onModelRemoved = element -> { };

    /** Epic 4: invocato quando un elemento viene rinominato o la sua descrizione cambia (element, nomeProprieta'). */
    private BiConsumer<IModelElement, String> onElementPropertyChanged = (element, propertyName) -> { };

    /** Epic 4: invocato su aggiunta/rimozione manuale di una freccia <<include>> (elemento, added). */
    private BiConsumer<IInclude, Boolean> onIncludeChanged = (include, added) -> { };

    /** Epic 4: invocato su aggiunta/rimozione manuale di una freccia <<extend>> (elemento, added). */
    private BiConsumer<IExtend, Boolean> onExtendChanged = (extend, added) -> { };

    /** v6.0: nuovo progetto creato (File > New Project): lo stato COSMIC del progetto precedente va azzerato. */
    private Consumer<IProject> onProjectNewed = project -> { };

    /** v4.0: progetto appena aperto (ricaricare il modello COSMIC salvato nel .vpp). */
    private Consumer<IProject> onProjectAfterOpened = project -> { };

    /** v4.0: subito prima del salvataggio del .vpp (scrivere il modello COSMIC aggiornato nei tagged value). */
    private Consumer<IProject> onProjectPreSave = project -> { };

    /** v4.1: dopo il salvataggio del .vpp (il file esiste: si puo' scrivere il sidecar anche per un progetto nuovo). */
    private Consumer<IProject> onProjectSaved = project -> { };

    /** Proprieta' che ci interessano davvero: evitiamo di reagire a ogni micro-evento grafico (bounds, colore, ecc.). */
    private static final Set<String> WATCHED_PROPERTIES = Collections.unmodifiableSet(
            Set.of("name", "Name"));

    /** Un solo listener per elemento, per evitare doppie notifiche se modelAdded viene chiamato più volte sullo stesso oggetto. */
    private final WeakHashMap<IModelElement, PropertyChangeListener> attachedPropertyListeners = new WeakHashMap<>();

    /**
     * v6.4 - Proprieta' (in minuscolo) con cui VP valorizza gli estremi di un connettore disegnato a mano. {@code modelAdded} scatta
     * PRIMA che {@code from}/{@code to} siano popolati: la relazione va (ri)esaminata quando arrivano.
     */
    private static final Set<String> RELATION_END_PROPERTIES = Set.of("from", "to", "frommodel", "tomodel");

    /** v6.4 - relazione -> "idFrom|idTo" gia' notificato al Service: ogni coppia si notifica una volta sola (poi il Service e' idempotente). */
    private final WeakHashMap<IModelElement, String> dispatchedRelations = new WeakHashMap<>();
    /** v6.4 - relazioni rimosse dal progetto: i tentativi differiti si fermano. */
    private final Set<IModelElement> removedRelations = Collections.newSetFromMap(new WeakHashMap<>());
    private volatile int relationRetryDelayMs = 150;
    private volatile int relationRetryMaxAttempts = 20;

    public void setOnModelAdded(Consumer<IModelElement> onModelAdded) {
        this.onModelAdded = (onModelAdded != null) ? onModelAdded : (element -> { });
    }

    public void setOnModelRemoved(Consumer<IModelElement> onModelRemoved) {
        this.onModelRemoved = (onModelRemoved != null) ? onModelRemoved : (element -> { });
    }

    public void setOnElementPropertyChanged(BiConsumer<IModelElement, String> callback) {
        this.onElementPropertyChanged = (callback != null) ? callback : (element, propertyName) -> { };
    }

    public void setOnIncludeChanged(BiConsumer<IInclude, Boolean> callback) {
        this.onIncludeChanged = (callback != null) ? callback : (include, added) -> { };
    }

    public void setOnProjectNewed(Consumer<IProject> callback) {
        this.onProjectNewed = (callback != null) ? callback : (project -> { });
    }

    public void setOnProjectAfterOpened(Consumer<IProject> callback) {
        this.onProjectAfterOpened = (callback != null) ? callback : (project -> { });
    }

    public void setOnProjectSaved(Consumer<IProject> callback) {
        this.onProjectSaved = (callback != null) ? callback : (project -> { });
    }

    public void setOnProjectPreSave(Consumer<IProject> callback) {
        this.onProjectPreSave = (callback != null) ? callback : (project -> { });
    }

    public void setOnExtendChanged(BiConsumer<IExtend, Boolean> callback) {
        this.onExtendChanged = (callback != null) ? callback : (extend, added) -> { };
    }

    /**
     * v6.4 - Retry differito (EDT) per i connettori <<include>>/<<extend>>/associazione i cui estremi {@code from}/{@code to} non sono
     * ancora valorizzati quando scatta {@code modelAdded}: ogni {@code delayMs} si riprova, al piu' {@code maxAttempts} volte.
     */
    public void setRelationRetryPolicy(int delayMs, int maxAttempts) {
        this.relationRetryDelayMs = Math.max(1, delayMs);
        this.relationRetryMaxAttempts = Math.max(0, maxAttempts);
    }

    // ==================================================================
    // IProjectListener - eventi sul progetto
    // ==================================================================

    @Override
    public void projectNewed(IProject project) {
        log("Progetto creato: " + safeName(project));
        try { onProjectNewed.accept(project); } catch (RuntimeException e) { log("onProjectNewed: " + e); }
    }

    @Override
    public void projectOpened(IProject project) {
        log("Progetto aperto: " + safeName(project));
    }

    @Override
    public void projectAfterOpened(IProject project) {
        log("Progetto post-apertura completata: " + safeName(project));
        try { onProjectAfterOpened.accept(project); } catch (RuntimeException e) { log("onProjectAfterOpened: " + e); }
    }

    @Override
    public void projectRenamed(IProject project) {
        log("Progetto rinominato: " + safeName(project));
    }

    @Override
    public void projectPreSave(IProject project) {
        // v4.0: scrive il modello COSMIC nel progetto PRIMA del salvataggio. Un errore qui non deve mai bloccare il salvataggio.
        try { onProjectPreSave.accept(project); } catch (RuntimeException e) { log("onProjectPreSave: " + e); }
    }

    @Override
    public void projectSaved(IProject project) {
        try { onProjectSaved.accept(project); } catch (RuntimeException e) { log("onProjectSaved: " + e); }
    }

    // ==================================================================
    // IProjectDiagramListener - diagrammi aggiunti/rimossi dal progetto
    // ==================================================================

    @Override
    public void diagramAdded(IProject project, IDiagramUIModel diagram) {
        log("Diagramma aggiunto al progetto: " + safeName(diagram));
    }

    @Override
    public void diagramRemoved(IProject project, IDiagramUIModel diagram) {
        log("Diagramma rimosso dal progetto: " + safeName(diagram));
    }

    // ==================================================================
    // IProjectModelListener - modelli (UML) aggiunti/rimossi dal progetto
    // ==================================================================

    @Override
    public void modelAdded(IProject project, IModelElement model) {
        if (ActivityDiagramGenerator.draws(model)) return;                      // decine per diagramma, e la misura non li legge
        log("Modello aggiunto al progetto: " + safeName(model) + " (tipo: " + safeType(model) + ")");
        onModelAdded.accept(model);

        attachPropertyChangeListener(model);

        if (isRelation(model)) {
            // v6.4 - se VP non ha ancora popolato from/to (connettore disegnato a mano) l'evento NON va perso: lo si riprende dal
            // PropertyChangeListener ("from"/"to") o dal retry differito sull'EDT.
            synchronized (removedRelations) { removedRelations.remove(model); }
            if (relationReady(model)) {
                dispatchRelation(model, false);      // IAssociation: gia' notificata sopra da onModelAdded
            } else {
                log("Relazione " + safeType(model) + " aggiunta con estremi non ancora valorizzati: li aspetto (property change + retry).");
                scheduleRelationRetry(model, 1);
            }
        }
    }

    @Override
    public void modelRemoved(IProject project, IModelElement model) {
        if (ActivityDiagramGenerator.draws(model)) return;
        log("Modello rimosso dal progetto: " + safeName(model) + " (tipo: " + safeType(model) + ")");
        onModelRemoved.accept(model);

        detachPropertyChangeListener(model);

        if (isRelation(model)) {
            synchronized (removedRelations) { removedRelations.add(model); }
            synchronized (dispatchedRelations) { dispatchedRelations.remove(model); }
        }
        if (model instanceof IInclude) {
            onIncludeChanged.accept((IInclude) model, false);
        } else if (model instanceof IExtend) {
            onExtendChanged.accept((IExtend) model, false);
        }
    }

    // ==================================================================
    // Epic 4: Property Change (rename / description) in tempo reale
    // ==================================================================

    /**
     * Aggancia un {@link PropertyChangeListener} sull'elemento, se l'SDK
     * lo supporta. NOTA SULLA COMPATIBILITA': non tutte le implementazioni
     * di {@code IModelElement} espongono
     * {@code addPropertyChangeListener(PropertyChangeListener)} con la
     * stessa firma in ogni versione dell'Open API; qui il fallimento e'
     * catturato e loggato invece di far crashare il listener di progetto
     * (che gestisce anche gli altri eventi, ben piu' critici).
     */
    private void attachPropertyChangeListener(IModelElement model) {
        if (attachedPropertyListeners.containsKey(model)) {
            return;
        }
        try {
            PropertyChangeListener listener = this::handlePropertyChange;
            model.addPropertyChangeListener(listener);
            attachedPropertyListeners.put(model, listener);
        } catch (Exception ex) {
            TechLog.add("[listener] Property change non disponibile per "
                    + safeName(model) + " (" + ex.getClass().getSimpleName() + "): rename/description "
                    + "non verranno sincronizzati in tempo reale per questo elemento.");
        }
    }

    /**
     * v6.0 - Aggancia il {@link PropertyChangeListener} a TUTTI gli {@code IUseCase} e {@code IActor} gia' presenti nel
     * progetto. {@code modelAdded} scatta solo per gli elementi creati a progetto aperto: dopo la riapertura di un .vpp
     * salvato i rename sul canvas non sarebbero piu' intercettati. L'operazione e' idempotente (la
     * {@link WeakHashMap} impedisce doppie registrazioni): si puo' richiamare a ogni (ri)caricamento del progetto.
     *
     * @return il numero di elementi NUOVI agganciati in questa chiamata
     */
    public int attachToExistingElements(IProject project) {
        if (project == null) {
            return 0;
        }
        int attached = 0;
        for (String type : new String[]{IModelElementFactory.MODEL_TYPE_USE_CASE, IModelElementFactory.MODEL_TYPE_ACTOR}) {
            for (Object o : VpModelLookup.elementsOfType(project, type)) {
                if ((o instanceof IUseCase || o instanceof IActor) && !attachedPropertyListeners.containsKey((IModelElement) o)) {
                    attachPropertyChangeListener((IModelElement) o);
                    if (attachedPropertyListeners.containsKey((IModelElement) o)) {
                        attached++;
                    }
                }
            }
        }
        if (attached > 0) {
            log("PropertyChangeListener agganciato a " + attached + " elementi gia' presenti (use case/attori).");
        }
        return attached;
    }

    /** Segue il nome di un elemento che c'era gia' prima di aprire il progetto. */
    public void follow(IModelElement element) { if (element != null) attachPropertyChangeListener(element); }

    /** v6.0 - Stacca i listener di proprieta' da tutti gli elementi (cambio/chiusura del progetto). */
    public void detachAllPropertyListeners() {
        List<IModelElement> elements = new ArrayList<>(attachedPropertyListeners.keySet());
        for (IModelElement e : elements) {
            if (e != null) {
                detachPropertyChangeListener(e);
            }
        }
    }

    /** Quanti elementi hanno un PropertyChangeListener agganciato (diagnostica e test). */
    public int attachedElementCount() {
        return attachedPropertyListeners.size();
    }

    private void detachPropertyChangeListener(IModelElement model) {
        PropertyChangeListener listener = attachedPropertyListeners.remove(model);
        if (listener != null) {
            try {
                model.removePropertyChangeListener(listener);
            } catch (Exception ignored) {
                // elemento gia' distrutto/scollegato: nulla da fare
            }
        }
    }

    private void handlePropertyChange(PropertyChangeEvent evt) {
        String propertyName = evt.getPropertyName();
        Object relationSource = evt.getSource();
        if (propertyName != null && relationSource instanceof IModelElement && isRelation((IModelElement) relationSource)
                && RELATION_END_PROPERTIES.contains(propertyName.toLowerCase(Locale.ROOT))) {
            // v6.4 - VP ha valorizzato (o cambiato) un estremo del connettore: se ora ci sono entrambi lo si notifica al Service
            if (dispatchRelation((IModelElement) relationSource, true)) {
                log("Estremo '" + propertyName + "' valorizzato su " + safeType((IModelElement) relationSource) + ": relazione sincronizzata.");
            }
            return;
        }
        if (propertyName == null || !WATCHED_PROPERTIES.contains(propertyName)) {
            return; // ignora bounds/colore/altri eventi grafici non rilevanti per COSMIC
        }
        Object source = evt.getSource();
        if (!(source instanceof IModelElement)) {
            return;
        }
        log("Proprieta' '" + propertyName + "' modificata su " + safeName((IModelElement) source));
        onElementPropertyChanged.accept((IModelElement) source, propertyName);
    }

    // ==================================================================
    // v6.4 - Connettori disegnati a mano: estremi valorizzati in ritardo
    // ==================================================================

    private static boolean isRelation(IModelElement m) {
        return m instanceof IInclude || m instanceof IExtend || m instanceof IAssociation;
    }

    private static boolean relationReady(IModelElement relation) {
        return VpModelLookup.endOf(relation, "getFrom") != null && VpModelLookup.endOf(relation, "getTo") != null;
    }

    private static String endId(Object end) {
        return end instanceof IModelElement ? String.valueOf(((IModelElement) end).getId()) : String.valueOf(end);
    }

    /**
     * Notifica al Service la relazione, ma solo se ENTRAMBI gli estremi sono valorizzati e la coppia (from|to) non e' gia' stata
     * notificata. I callback del Service sono idempotenti, quindi una notifica ripetuta non duplica nulla.
     *
     * @param notifyAssociation se true anche le {@code IAssociation} vengono (ri)notificate tramite {@code onModelAdded}
     * @return true se la relazione e' completa (notificata ora o in precedenza) o rimossa: i tentativi possono fermarsi
     */
    private boolean dispatchRelation(IModelElement relation, boolean notifyAssociation) {
        synchronized (removedRelations) {
            if (removedRelations.contains(relation)) {
                return true;
            }
        }
        Object from = VpModelLookup.endOf(relation, "getFrom");
        Object to = VpModelLookup.endOf(relation, "getTo");
        if (from == null || to == null) {
            return false;
        }
        String pair = endId(from) + "|" + endId(to);
        synchronized (dispatchedRelations) {
            if (pair.equals(dispatchedRelations.get(relation))) {
                return true;
            }
            dispatchedRelations.put(relation, pair);
        }
        if (relation instanceof IInclude) {
            onIncludeChanged.accept((IInclude) relation, true);
        } else if (relation instanceof IExtend) {
            onExtendChanged.accept((IExtend) relation, true);
        } else if (notifyAssociation) {
            onModelAdded.accept(relation);
        }
        return true;
    }

    /** Riprova ogni {@code relationRetryDelayMs} (sull'EDT, con {@code javax.swing.Timer}) finche' gli estremi non ci sono. */
    private void scheduleRelationRetry(IModelElement relation, int attempt) {
        if (attempt > relationRetryMaxAttempts) {
            log("Relazione " + safeType(relation) + ": estremi mai valorizzati dopo " + relationRetryMaxAttempts + " tentativi, la ignoro.");
            return;
        }
        javax.swing.Timer timer = new javax.swing.Timer(relationRetryDelayMs, e -> {
            try {
                if (!dispatchRelation(relation, true)) {
                    scheduleRelationRetry(relation, attempt + 1);
                } else {
                    log("Relazione " + safeType(relation) + ": estremi disponibili al tentativo " + attempt + ", sincronizzata.");
                }
            } catch (RuntimeException ex) {
                log("Retry relazione: " + ex);
            }
        });
        timer.setRepeats(false);
        timer.start();
    }

    // ==================================================================
    // Utility interne (solo per il logging diagnostico di questa fase)
    // ==================================================================

    private void log(String message) {
        TechLog.add("[listener] " + message);
    }

    private String safeName(IProject project) {
        return project == null ? "<null>" : String.valueOf(project.getName());
    }

    private String safeName(IDiagramUIModel diagram) {
        return diagram == null ? "<null>" : String.valueOf(diagram.getName());
    }

    private String safeName(IModelElement model) {
        return model == null ? "<null>" : String.valueOf(model.getName());
    }

    private String safeType(IModelElement model) {
        return model == null ? "<null>" : String.valueOf(model.getModelType());
    }
}
