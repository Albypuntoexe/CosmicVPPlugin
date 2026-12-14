package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.IStereotype;
import com.vp.plugin.model.ITaggedValue;
import com.vp.plugin.model.ITaggedValueContainer;
import com.vp.plugin.model.IUseCase;
import com.vp.plugin.model.factory.IModelElementFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feedback visivo della misura sugli use case di Visual Paradigm.
 *
 * <h3>v9.0 - Stereotipi definiti in un Profile, tagged value come proprieta' dello stereotipo</h3>
 * [OMG UML 2.5.1, 12.3.3.4, p. 260]: "Just like a Class, a Stereotype may have Properties … When a Stereotype is applied to a model element,
 * the values of the Properties have traditionally been referred to as tagged values". Fino alla v8.5 lo stereotipo si applicava per nome
 * ({@code addStereotype(String)}, stereotipo "libero" di VP) e cfp/E/X/R/W erano tagged value liberi sullo use case, non legati allo
 * stereotipo. Ora il plugin definisce il Profile "COSMIC" con lo stereotipo {@value #CLASSIFIER_STEREOTYPE} (metaclasse estesa: UseCase) e
 * le sue definizioni di tag cfp, E, X, R, W (interi), e {@code Violation}; ogni tagged value misurato e' legato alla sua definizione.
 * Se l'API di VP rifiuta il Profile, si torna allo stereotipo per nome e lo si scrive nel log.
 * <p>Notazione: lo stereotipo sopra il nome e {@code {cfp = N}} sono scelti da VP: VP scrive {@code <<COSMIC FP>>} e mette i tagged value sotto
 * il nome (limite dello strumento dichiarato, OMG 12.3.4, pp. 262-263; diario v9.0, P-9.0.4).</p>
 *
 * <h3>v8.0 (P-7.5.12, opzione B)</h3>
 * In UML uno stereotipo CLASSIFICA un elemento, mentre i valori misurati vanno nei TAGGED VALUE. Fino alla v7.5 il plugin scriveva lo stereotipo
 * {@code <<CFP:N>>}: uno stereotipo diverso per ogni valore (CFP:2 ... CFP:18), nato nel luglio 2026 da una confusione fra stereotipo e tagged
 * value e mai chiesto dal professore. I paper del gruppo del professore usano gli stereotipi solo per classificare ({@code <<entry>>},
 * {@code <<datastore>>}...). Ora:
 * <ul>
 *   <li>un solo stereotipo di classificazione {@value #CLASSIFIER_STEREOTYPE} sugli use case misurati;</li>
 *   <li>i tagged value {@code cfp}, {@code E}, {@code X}, {@code R}, {@code W} con i valori della misura nel MODELLO; v8.1 (P-8.0.3): sulla forma
 *       si vede solo {@code {cfp = N}}, solo sulla master view di uno use case misurato; tutti gli altri tagged value (E/X/R/W e quelli
 *       predefiniti di VP) sono nascosti, nessun interruttore a livello di diagramma;</li>
 *   <li>{@code <<Violation>>} resta uno stereotipo (classifica lo use case come non conforme);</li>
 *   <li>nessun valore sugli elementi non misurabili (astratti, raggiungibili solo tramite include).</li>
 * </ul>
 */
public final class VisualFeedbackApplier {

    /** Stereotipo di classificazione degli use case misurati (v8.0). */
    public static final String CLASSIFIER_STEREOTYPE = DiagramPlanner.MEASURE_STEREOTYPE;
    /** Tagged value della misura, nell'ordine in cui compaiono sulla forma. */
    public static final String[] MEASURE_TAGS = DiagramPlanner.MEASURE_TAGS;
    private static final String VIOLATION_STEREOTYPE_PREFIX = "Violation";
    /** v9.0 - Nome del Profile che definisce gli stereotipi della misura. */
    public static final String PROFILE_NAME = "COSMIC";

    private VisualFeedbackApplier() { }

    /** v8.1 - Destinazione delle righe di diagnostica nel log del plugin (EDT). */
    private static volatile java.util.function.Consumer<String> logSink = m -> System.out.println("[COSMIC AI][visual] " + m);
    private static volatile boolean tagDiagnosticDone;

    /** v8.1 - Collega il log del plugin e riattiva la diagnostica dei tagged value per la nuova esecuzione. */
    public static void setLogSink(java.util.function.Consumer<String> sink) {
        logSink = sink != null ? sink : (m -> System.out.println("[COSMIC AI][visual] " + m));
        tagDiagnosticDone = false;
        CosmicProfile.reset(sink);
    }

    private static void log(String m) {
        try {
            logSink.accept(m);
        } catch (RuntimeException ignored) { }
    }

    /** Applica CFP + violazioni a TUTTI gli use case del modello (uso: ricalcoli globali). */
    public static void applyAll(CosmicJsonModel model, CosmicReport report) {
        Map<String, UseCaseReport> cfpById = new LinkedHashMap<>();
        for (UseCaseReport r : report.allUseCases()) {
            cfpById.put(r.id, r);
        }
        for (UseCase ucDto : model.allUseCases()) {
            applyToUseCase(ucDto, cfpById.get(ucDto.id));
        }
    }

    /**
     * v3.0 - Applica stereotipo {@code <<CFP:N>>} (v7.0: solo se N &gt; 0 e lo use case e' misurabile) e, se {@code ucDto.violation} e' valorizzato, {@code <<Violation>>}
     * a UN solo use case. E' la variante usata dal rendering incrementale: dopo ogni use case misurato si tocca
     * solo la sua shape, invece di rifare tutti gli use case del diagramma (O(n^2) chiamate all'Open API).
     * Va invocato sul thread grafico (EDT).
     *
     * v4.0 - Usata anche dopo una correzione manuale di un data movement: oltre a stereotipi e nota di violazione
     * riallinea il blocco "--- COSMIC Functional Processes" della descrizione (senza toccare la specifica) e, quando
     * la violazione e' stata risolta, RIMUOVE la nota "[COSMIC AI - VIOLAZIONE]" (prima restava nel testo).
     */
    public static void applyToUseCase(UseCase ucDto, UseCaseReport cfpReport) {
        if (ucDto == null || ucDto.vpElementId == null) {
            return;
        }
        IProject project = ApplicationManager.instance().getProjectManager().getProject();
        if (project == null) {
            return;
        }
        IModelElement element = project.getModelElementById(ucDto.vpElementId);
        if (!(element instanceof IUseCase)) {
            return;
        }
        IUseCase ucModel = (IUseCase) element;
        // v7.0 - l'etichetta <<CFP:N>> e' SOLO per gli elementi misurabili con almeno un CFP. Use case astratti e frammenti inclusi non
        // hanno una misura (non e' "0 CFP": non c'e' misura) e uno use case senza data movement propri non ha nulla da mostrare:
        // in tutti questi casi si RIMUOVE qualsiasi <<CFP:..>> presente (anche un vecchio <<CFP:0>> dei file creati dalle versioni
        // precedenti) e non se ne aggiunge uno nuovo.
        boolean measurable = ucDto.isMeasurable() && (cfpReport == null || cfpReport.measurable);
        if (!measurable) {
            // v7.1 - astratto, frammento incluso o non misurabile: NESSUNA etichetta di misura, di nessun tipo. Si ripulisce sempre (anche
            // quando non c'e' un report), cosi' un vecchio <<CFP:0>> / <<Violation>> lasciato da una versione precedente sparisce.
            clearMeasurementStereotypes(ucModel);
        } else {
            applyMeasure(ucModel, cfpReport);                       // v8.0: <<COSMIC FP>> + tagged value solo se cfp > 0
            applyViolationStereotype(ucModel, ucDto.violation);
        }
        syncDescription(ucModel, ucDto);
        hideMeasurementOnAuxiliaryViews(ucModel);
    }

    /**
     * v7.4 - Le etichette di misura ({@code <<CFP:N>>}, {@code <<Violation>>}) si leggono SOLO sulla master view dello use case (il diagramma
     * del suo package). Sulle viste ausiliarie (lo stesso use case richiamato da un altro diagramma con include/extend) sono nascoste con
     * {@code IShapeUIModel.setHiddenStereotypeIds}: lo stesso processo funzionale non deve sembrare contato due volte. Lo stereotipo resta nel
     * MODEL (uno solo); cambia solo la presentazione della vista. Sulla master view nessuno stereotipo e' nascosto.
     */
    public static void hideMeasurementOnAuxiliaryViews(IUseCase ucModel) {
        if (ucModel == null) {
            return;
        }
        try {
            java.util.List<String> ids = new java.util.ArrayList<>();
            IStereotype[] stereotypes = ucModel.toStereotypeModelArray();
            if (stereotypes != null) {
                for (IStereotype st : stereotypes) {
                    String n = st == null ? null : st.getName();
                    if (n != null && (n.equals(CLASSIFIER_STEREOTYPE) || n.startsWith(VIOLATION_STEREOTYPE_PREFIX)) && st.getId() != null) {
                        ids.add(st.getId());
                    }
                }
            }
            // v8.1 (P-8.0.3) - sulla forma si vede UNA sola riga, {cfp = N}, e solo sulla master view di uno use case misurato. Tutti gli altri
            // tagged value del contenitore (E, X, R, W e quelli predefiniti di VP: Level, Complexity, Author...) sono nascosti per id.
            ITaggedValueContainer tags = ucModel.getTaggedValues();
            java.util.List<String> allIds = new java.util.ArrayList<>();
            java.util.List<String> names = new java.util.ArrayList<>();
            String cfpId = null;
            if (tags != null) {
                ITaggedValue[] arr = tags.toTaggedValueArray();
                if (arr != null) {
                    for (ITaggedValue tv : arr) {
                        if (tv == null || tv.getId() == null) continue;
                        allIds.add(tv.getId());
                        names.add(tv.getName());
                        if (MEASURE_TAGS[0].equals(tv.getName())) cfpId = tv.getId();
                    }
                }
            }
            com.vp.plugin.diagram.IDiagramElement[] views = ucModel.getDiagramElements();
            if (views == null) {
                return;
            }
            for (com.vp.plugin.diagram.IDiagramElement view : views) {
                if (!(view instanceof com.vp.plugin.diagram.IShapeUIModel)) {
                    continue;
                }
                com.vp.plugin.diagram.IShapeUIModel shape = (com.vp.plugin.diagram.IShapeUIModel) view;
                shape.setHiddenStereotypeIds(view.isMasterView() ? new String[0] : ids.toArray(new String[0]));
                try {
                    // nessun interruttore a livello di diagramma: quello acceso dalla v8.0 (salvato nel progetto) torna spento, il default di VP
                    com.vp.plugin.diagram.IDiagramUIModel d = view.getDiagramUIModel();
                    if (d != null && d.isShowTaggedValues()) d.setShowTaggedValues(false);
                    boolean showCfp = view.isMasterView() && cfpId != null;
                    if (showCfp) {
                        java.util.List<String> hidden = new java.util.ArrayList<>(allIds);
                        hidden.remove(cfpId);
                        shape.setShowTaggedValues(com.vp.plugin.diagram.IShapeUIModel.SHOW_TAGGED_VALUES_CUSTOMIZED);
                        shape.setHiddenTaggedValueIds(hidden.toArray(new String[0]));
                        if (!tagDiagnosticDone) {
                            tagDiagnosticDone = true;
                            String[] back = shape.getHiddenTaggedValueIds();
                            log("Diagnostica tagged value (" + ucModel.getName() + "): nel contenitore " + names + "; forma "
                                    + (shape.getShowTaggedValues() == com.vp.plugin.diagram.IShapeUIModel.SHOW_TAGGED_VALUES_CUSTOMIZED ? "personalizzata" : "segue il diagramma")
                                    + ", nascosti " + (back == null ? 0 : back.length) + "/" + allIds.size() + " (visibile solo cfp).");
                        }
                    } else {
                        // vista ausiliaria o use case non misurato: segue il diagramma, che non mostra tagged value (default di VP, come fino alla v7.5)
                        shape.setShowTaggedValues(com.vp.plugin.diagram.IShapeUIModel.SHOW_TAGGED_VALUES_FOLLOW_DIAGRAM);
                        shape.setHiddenTaggedValueIds(allIds.toArray(new String[0]));
                    }
                } catch (Exception tvEx) {
                    System.out.println("[COSMIC AI][visual] Impossibile impostare la visibilita' dei tagged value: " + tvEx);
                }
            }
        } catch (Exception ex) {
            System.out.println("[COSMIC AI][visual] Impossibile nascondere le etichette di misura sulle viste ausiliarie: " + ex);
        }
    }

    /**
     * v7.1 - Toglie da uno use case TUTTE le etichette di misura ({@code <<CFP:..>>}, {@code <<Violation>>}). Si usa per gli elementi non
     * misurabili (astratti, frammenti inclusi non autonomi) e dal generatore dei diagrammi quando (ri)disegna uno use case di quel tipo.
     * Non scrive mai nulla: il rimedio all'etichetta {@code <<CFP:0>>} e' che quell'etichetta non venga MAI creata.
     */
    public static void clearMeasurementStereotypes(IUseCase ucModel) {
        if (ucModel == null) {
            return;
        }
        try {
            removeStereotypesWithPrefix(ucModel, CLASSIFIER_STEREOTYPE);
            removeStereotypesWithPrefix(ucModel, VIOLATION_STEREOTYPE_PREFIX);
            removeMeasureTags(ucModel);
        } catch (Exception ex) {
            System.out.println("[COSMIC AI][visual] Impossibile ripulire le etichette di misura: " + ex);
        }
    }

    /** I valori dei tagged value per un report: {cfp, E, X, R, W} sommati sui processi funzionali dello use case. */
    public static int[] measureValues(UseCaseReport r) {
        int[] v = new int[5];
        if (r == null) return v;
        v[0] = r.totalCfp;
        for (CosmicCalculator.FunctionalProcessReport f : r.functionalProcesses) {
            v[1] += f.entryCount;
            v[2] += f.exitCount;
            v[3] += f.readCount;
            v[4] += f.writeCount;
        }
        return v;
    }

    /**
     * v8.0 - {@code <<COSMIC FP>>} + tagged value cfp/E/X/R/W se cfp &gt; 0; altrimenti nessuna etichetta e nessun valore. v9.0: lo stereotipo e'
     * quello del Profile "COSMIC" e ogni tagged value e' legato alla definizione omonima dello stereotipo.
     */
    private static void applyMeasure(IUseCase ucModel, UseCaseReport report) {
        try {
            int[] v = measureValues(report);
            if (v[0] <= 0) {                                         // mai "0 CFP": senza CFP non si scrive nulla
                removeStereotypesWithPrefix(ucModel, CLASSIFIER_STEREOTYPE);
                removeMeasureTags(ucModel);
                return;
            }
            IStereotype st = CosmicProfile.stereotype(CLASSIFIER_STEREOTYPE, MEASURE_TAGS);
            if (!hasStereotype(ucModel, CLASSIFIER_STEREOTYPE)) {
                if (st != null) ucModel.addStereotype(st);
                else ucModel.addStereotype(CLASSIFIER_STEREOTYPE);
            }
            ITaggedValueContainer tags = ucModel.getTaggedValues();
            if (tags == null) {
                tags = IModelElementFactory.instance().createTaggedValueContainer();
                ucModel.setTaggedValues(tags);
            }
            for (int i = 0; i < MEASURE_TAGS.length; i++) {
                ITaggedValue tv = tags.getTaggedValueByName(MEASURE_TAGS[i]);
                if (tv == null) {
                    tv = tags.createTaggedValue();
                    tv.setName(MEASURE_TAGS[i]);
                    tv.setType(ITaggedValue.TYPE_INTEGER);
                }
                CosmicProfile.bind(tv, st, MEASURE_TAGS[i]);
                tv.setValue(v[i]);
            }
        } catch (Exception ex) {
            System.out.println("[COSMIC AI][visual] Impossibile applicare la misura (stereotipo/tagged value): " + ex);
        }
    }

    private static void removeMeasureTags(IModelElement element) {
        ITaggedValueContainer tags = element.getTaggedValues();
        if (tags == null) return;
        for (String name : MEASURE_TAGS) {
            ITaggedValue tv = tags.getTaggedValueByName(name);
            if (tv != null) tags.removeTaggedValue(tv);
        }
    }

    private static boolean hasStereotype(IModelElement element, String name) {
        IStereotype[] existing = element.toStereotypeModelArray();
        if (existing == null) return false;
        for (IStereotype st : existing) if (st != null && name.equals(st.getName())) return true;
        return false;
    }

    private static void applyViolationStereotype(IUseCase ucModel, String violationMessage) {
        boolean hasViolation = violationMessage != null && !violationMessage.isBlank();
        try {
            removeStereotypesWithPrefix(ucModel, VIOLATION_STEREOTYPE_PREFIX);
            if (hasViolation) {
                IStereotype st = CosmicProfile.stereotype(VIOLATION_STEREOTYPE_PREFIX, new String[0]);
                if (st != null) ucModel.addStereotype(st);
                else ucModel.addStereotype(VIOLATION_STEREOTYPE_PREFIX);
            }
        } catch (Exception ex) {
            System.out.println("[COSMIC AI][visual] Impossibile applicare lo stereotipo di violazione: " + ex);
        }
    }

    /**
     * Riscrive la descrizione solo se cambia davvero (evita eventi inutili): specifica invariata + blocco COSMIC
     * aggiornato + nota di violazione se presente (se la violazione e' stata risolta la nota sparisce).
     */
    private static void syncDescription(IUseCase ucModel, UseCase ucDto) {
        try {
            String current = ucModel.getDescription();
            String updated = UseCaseDescription.withCosmicBlock(current, ucDto);
            if (ucDto.violation != null && !ucDto.violation.isBlank()) {
                updated = UseCaseDescription.withViolationNote(updated, ucDto.violation);
            }
            if (!updated.strip().equals(current == null ? "" : current.strip())) {
                ucModel.setDescription(updated);
            }
        } catch (Exception ex) {
            System.out.println("[COSMIC AI][visual] Impossibile aggiornare la descrizione: " + ex);
        }
    }

    private static void removeStereotypesWithPrefix(IModelElement element, String prefix) {
        // Fix per VP 17.3: usa toStereotypeModelArray() invece di toStereotypeArray()
        IStereotype[] existing = element.toStereotypeModelArray();
        if (existing == null) {
            return;
        }
        for (IStereotype stereotype : existing) {
            if (stereotype != null && stereotype.getName() != null && stereotype.getName().startsWith(prefix)) {
                element.removeStereotype(stereotype.getName());
            }
        }
    }
}
