package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IProject;
import com.vp.plugin.model.IStereotype;
import com.vp.plugin.model.IUseCase;

import java.util.LinkedHashMap;
import java.util.Map;

public final class VisualFeedbackApplier {

    private static final String CFP_STEREOTYPE_PREFIX = "CFP:";
    private static final String VIOLATION_STEREOTYPE_PREFIX = "Violation";

    private VisualFeedbackApplier() { }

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
            int cfp = (cfpReport != null) ? cfpReport.totalCfp : 0;
            applyCfpStereotype(ucModel, cfp);                       // scrive solo cfp > 0; altrimenti toglie ogni <<CFP:..>>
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
                    if (n != null && (n.startsWith(CFP_STEREOTYPE_PREFIX) || n.startsWith(VIOLATION_STEREOTYPE_PREFIX)) && st.getId() != null) {
                        ids.add(st.getId());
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
                ((com.vp.plugin.diagram.IShapeUIModel) view).setHiddenStereotypeIds(
                        view.isMasterView() ? new String[0] : ids.toArray(new String[0]));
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
            removeStereotypesWithPrefix(ucModel, CFP_STEREOTYPE_PREFIX);
            removeStereotypesWithPrefix(ucModel, VIOLATION_STEREOTYPE_PREFIX);
        } catch (Exception ex) {
            System.out.println("[COSMIC AI][visual] Impossibile ripulire le etichette di misura: " + ex);
        }
    }

    private static void applyCfpStereotype(IUseCase ucModel, int cfp) {
        try {
            removeStereotypesWithPrefix(ucModel, CFP_STEREOTYPE_PREFIX);
            if (cfp > 0) {                                           // mai <<CFP:0>>: senza CFP non si scrive alcuna etichetta
                ucModel.addStereotype(CFP_STEREOTYPE_PREFIX + cfp);
            }
        } catch (Exception ex) {
            System.out.println("[COSMIC AI][visual] Impossibile applicare l'etichetta CFP: " + ex);
        }
    }

    private static void applyViolationStereotype(IUseCase ucModel, String violationMessage) {
        boolean hasViolation = violationMessage != null && !violationMessage.isBlank();
        try {
            removeStereotypesWithPrefix(ucModel, VIOLATION_STEREOTYPE_PREFIX);
            if (hasViolation) {
                ucModel.addStereotype(VIOLATION_STEREOTYPE_PREFIX);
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
