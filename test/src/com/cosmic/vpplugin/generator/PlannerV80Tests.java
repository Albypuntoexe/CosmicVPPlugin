package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.document.DocxDocumentParser;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunker;
import com.cosmic.vpplugin.generator.DiagramPlanner.Kind;
import com.cosmic.vpplugin.generator.DiagramPlanner.Link;
import com.cosmic.vpplugin.generator.DiagramPlanner.LinkKind;
import com.cosmic.vpplugin.generator.DiagramPlanner.NoteBox;
import com.cosmic.vpplugin.generator.DiagramPlanner.Plan;
import com.cosmic.vpplugin.generator.DiagramPlanner.UcBox;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.service.ModelAssembler;
import com.cosmic.vpplugin.service.UseCaseMeasurer;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.cosmic.vpplugin.TestSupport.check;
import static com.cosmic.vpplugin.TestSupport.eq;

/** v8.0 - Pianificatore: sovrapposizioni marginali (P-7.5.2), ancore delle note (P-7.5.3), notazione della misura (P-7.5.12). */
public final class PlannerV80Tests {

    private PlannerV80Tests() { }

    static UcBox box(String id, int x, int y, int w, int h) {
        UcBox b = new UcBox(id, "A", false);
        b.x = x;
        b.y = y;
        b.w = w;
        b.h = h;
        return b;
    }

    public static void run() {
        System.out.println("PlannerV80Tests: P-7.5.2 ovali collegati sovrapposti in verticale per 1 px (Commissioned rooms, run v7.5)");
        Plan p = new Plan("t", "Commissioned rooms management", Kind.AREA, "A");
        p.useCases.add(box("UC-PRE-04.2", 754, 283, 270, 160));          // View Agency details (geometria del piano v7.5)
        p.useCases.add(box("UC-PRE-04.3", 1174, 214, 220, 70));          // Edit Agency details
        p.links.add(new Link(LinkKind.EXTEND, "uc:UC-PRE-04.3", "uc:UC-PRE-04.2"));
        eq(1, DiagramPlanner.check(p).marginalOverlaps, "y 214-284 contro 283-443: sovrapposizione marginale rilevata");
        p.useCase("UC-PRE-04.3").y = 100;
        eq(0, DiagramPlanner.check(p).marginalOverlaps, "ovali disgiunti: nessun difetto");
        p.useCase("UC-PRE-04.3").y = 300;
        eq(0, DiagramPlanner.check(p).marginalOverlaps, "sovrapposizione ampia (la retta attraversa entrambe le ellissi): nessun difetto");

        System.out.println("PlannerV80Tests: P-7.5.3 ancora della nota che attraversa l'ovale dell'estensione");
        Plan r = new Plan("r", "Restaurant", Kind.AREA, "A");
        r.useCases.add(box("BASE", 100, 400, 240, 200));
        r.useCases.add(box("EXT", 500, 100, 240, 120));
        Link ext = new Link(LinkKind.EXTEND, "uc:EXT", "uc:BASE");
        ext.condition = "actor Waiter";
        r.links.add(ext);
        NoteBox nb = new NoteBox("condition: {actor Waiter}", ext);
        nb.w = 200;
        nb.h = 50;
        nb.x = 640;                                                        // sopra la meta' destra dell'ovale: l'ancora scende a sinistra
        nb.y = 36;
        r.notes.add(nb);
        check(!DiagramPlanner.anchorCrossings(r, nb).isEmpty(), "nota sopra la meta' destra: l'ancora verso il connettore attraversa EXT");
        check(DiagramPlanner.check(r).anchorThroughShape > 0, "check() conta le ancore che attraversano un ovale");
        nb.x = 280;                                                        // a sinistra dell'ovale, verso il base
        check(DiagramPlanner.anchorCrossings(r, nb).isEmpty(), "nota a sinistra: l'ancora non attraversa nulla");
        double[] ap = DiagramPlanner.anchorPoint(r, ext);
        check(ap != null && ap[0] > 340 && ap[0] < 500, "punto di aggancio sul connettore, fra i due ovali");

        System.out.println("PlannerV80Tests: P-7.5.12 notazione della misura");
        eq("COSMIC FP", DiagramPlanner.MEASURE_STEREOTYPE, "un solo stereotipo di classificazione");
        eq(5, DiagramPlanner.MEASURE_TAGS.length, "tagged value cfp, E, X, R, W");
        CosmicJsonModel.UseCase u = new CosmicJsonModel.UseCase();
        u.id = "U";
        u.name = "Edit Agency details";
        int[] measured = DiagramPlanner.useCaseSize(u, null, true);
        u.fragment = true;
        int[] notMeasured = DiagramPlanner.useCaseSize(u, null, true);
        check(measured[1] > notMeasured[1], "l'ovale misurato riserva le righe dello stereotipo e dei tagged value; il frammento no");

        albergateGeometry();
    }

    /** Tutti i diagrammi del documento Albergate: nessun difetto geometrico (sovrapposizioni marginali e ancore incluse). */
    static void albergateGeometry() {
        File docx = new File(System.getProperty("cosmic.docx", "riferimenti/ALBERGATE-UC.docx"));
        if (!docx.isFile()) {
            System.out.println("  (documento Albergate non trovato: controllo geometrico completo saltato)");
            return;
        }
        System.out.println("PlannerV80Tests: geometria dei 17 diagrammi di Albergate (struttura reale, misura irrilevante)");
        try {
            String text = new DocxDocumentParser().extractText(docx);
            UseCaseChunker.ChunkingResult cr = UseCaseChunker.chunk(text);
            UseCaseMeasurer.Hooks hooks = new UseCaseMeasurer.Hooks() {
                @Override public void onStage(UseCaseChunk c, String s) { }
                @Override public void onSentence(UseCaseChunk c, int i, int t, String s, String st) { }
                @Override public void onLog(UseCaseChunk c, String m) { }
                @Override public void checkCancelled() { }
            };
            UseCaseMeasurer m = new UseCaseMeasurer(cr.chunks, cr.sectionScenarios,
                    (sys, user) -> "{\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}",
                    part -> new String[]{part, part}, hooks, 1_000_000);
            CosmicJsonModel model = new CosmicJsonModel();
            model.projectName = "ALBERGATE-UC";
            model.systemName = CosmicJsonModel.cleanSystemName(model.projectName);
            Set<String> known = new HashSet<>();
            for (UseCaseChunk c : cr.chunks) known.add(c.id);
            for (UseCaseChunk c : cr.chunks) {
                UseCaseMeasurer.Outcome o = m.measure(c.id);
                FunctionalArea area = model.findOrCreateArea(c.functionalAreaRef, c.functionalAreaName, c.subsystem);
                area.addUseCase(ModelAssembler.buildUseCase(model, c, o, area, cr.chunks, known, cr.actors));
            }
            List<Plan> plans = DiagramPlanner.planAll(model);
            eq(17, plans.size(), "17 diagrammi");
            int defects = 0;
            for (Plan pl : plans) {
                DiagramPlanner.Quality q = DiagramPlanner.check(pl);
                defects += q.total();
                if (q.total() > 0) for (String d : q.details) System.out.println("    ! " + d);
            }
            eq(0, defects, "nessun difetto geometrico (sovrapposizioni, linee, etichette, contenitori, sovrapposizioni marginali, ancore)");
        } catch (Exception e) {
            check(false, "geometria di Albergate senza eccezioni: " + e);
        }
    }
}
