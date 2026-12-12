import com.cosmic.vpplugin.document.DocxDocumentParser;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunker;
import com.cosmic.vpplugin.generator.DiagramPlanner;
import com.cosmic.vpplugin.generator.DiagramPlanner.Link;
import com.cosmic.vpplugin.generator.DiagramPlanner.LinkKind;
import com.cosmic.vpplugin.generator.DiagramPlanner.PackageBox;
import com.cosmic.vpplugin.generator.DiagramPlanner.Plan;
import com.cosmic.vpplugin.generator.DiagramPlanner.UcBox;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.ModelAssembler;
import com.cosmic.vpplugin.service.UseCaseMeasurer;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Harness dei diagrammi: costruisce il modello COMPLETO del documento con lo stesso codice del plugin ({@link ModelAssembler}, misura con
 * l'LLM simulato di {@link Harness}) e stampa, per ogni diagramma pianificato da {@link DiagramPlanner}, struttura (package, use case propri
 * e ausiliari, attori, associazioni, relazioni, note) e controllo geometrico (sovrapposizioni, linee che attraversano ovali, etichette).
 */
public class DiagramHarness {

    public static CosmicJsonModel buildModel(String docx) throws Exception {
        String text = new DocxDocumentParser().extractText(new File(docx));
        UseCaseChunker.ChunkingResult cr = UseCaseChunker.chunk(text);
        UseCaseMeasurer.Hooks hooks = new UseCaseMeasurer.Hooks() {
            @Override public void onStage(UseCaseChunk c, String s) { }
            @Override public void onSentence(UseCaseChunk c, int i, int t, String s, String st) { }
            @Override public void onLog(UseCaseChunk c, String m) { }
            @Override public void checkCancelled() { }
        };
        UseCaseMeasurer measurer = new UseCaseMeasurer(cr.chunks, cr.sectionScenarios, Harness::sloppyLlm, part -> new String[]{part, part}, hooks, 1_000_000);
        CosmicJsonModel model = new CosmicJsonModel();
        model.projectName = "ALBERGATE-UC";
        model.systemName = CosmicJsonModel.cleanSystemName(model.projectName);
        Set<String> known = new HashSet<>();
        for (UseCaseChunk c : cr.chunks) known.add(c.id);
        for (UseCaseChunk c : cr.chunks) {
            UseCaseMeasurer.Outcome o = measurer.measure(c.id);
            FunctionalArea area = model.findOrCreateArea(c.functionalAreaRef, c.functionalAreaName, c.subsystem);
            UseCase uc = ModelAssembler.buildUseCase(model, c, o, area, cr.chunks, known, cr.actors);
            area.addUseCase(uc);
        }
        return model;
    }

    /** Esporta il piano (una riga per forma/connettore) per il rendering di controllo in PNG. */
    static void dump(List<Plan> plans, CosmicJsonModel model, String file) throws Exception {
        try (java.io.PrintWriter w = new java.io.PrintWriter(file, "UTF-8")) {
            int i = 0;
            for (Plan p : plans) {
                w.println("PLAN\t" + (i++) + "\t" + p.name);
                w.println("SYS\t" + p.system.x + "\t" + p.system.y + "\t" + p.system.w + "\t" + p.system.h + "\t" + model.systemName);
                for (PackageBox b : p.packages) w.println("PKG\t" + b.x + "\t" + b.y + "\t" + b.w + "\t" + b.h + "\t" + b.name + (b.auxiliary ? " (a)" : ""));
                for (UcBox u : p.useCases) {
                    UseCase uc = model.findUseCase(u.ucId);
                    String eps = "";
                    w.println("UC\t" + u.x + "\t" + u.y + "\t" + u.w + "\t" + u.h + "\t" + (uc == null ? u.ucId : uc.name) + (u.auxiliary ? " (a)" : "")
                            + "\t" + (u.auxiliary || uc == null || !uc.isMeasurable() ? "" : "<<CFP:n>>"));
                }
                for (DiagramPlanner.ActorBox a : p.actors) w.println("ACT\t" + a.x + "\t" + a.y + "\t" + a.w + "\t" + a.h + "\t" + a.name);
                for (DiagramPlanner.NoteBox n : p.notes) w.println("NOTE\t" + n.x + "\t" + n.y + "\t" + n.w + "\t" + n.h + "\t" + n.text.replace("\n", " / "));
                for (Link l : p.links) {
                    DiagramPlanner.Box a = p.boxOf(l.from), b = p.boxOf(l.to);
                    w.println("LINK\t" + l.kind + "\t" + a.x + "\t" + a.y + "\t" + a.w + "\t" + a.h + "\t" + b.x + "\t" + b.y + "\t" + b.w + "\t" + b.h
                            + "\t" + (a instanceof UcBox ? 1 : 0) + "\t" + (b instanceof UcBox ? 1 : 0));
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        CosmicJsonModel model = buildModel(args[0]);
        List<Plan> plans = DiagramPlanner.planAll(model);
        DiagramPlanner.Structure st = DiagramPlanner.analyze(model);
        System.out.println("System unico: " + model.systemName);
        System.out.println("Aree inline (use case direttamente nel sottosistema): " + st.inlineAreas);
        System.out.println("Annidamento (figlio -> padre): " + st.nestingParent);
        System.out.println("Diagrammi pianificati: " + plans.size());
        int totalDefects = 0;
        for (Plan p : plans) {
            System.out.println();
            System.out.println("=== [" + p.kind + "] " + p.name + "  (System " + p.system + ")");
            for (PackageBox b : p.packages) {
                System.out.println("  package " + b.name + (b.collapsed ? " (compatto)" : "") + (b.auxiliary ? " (ausiliario)" : "")
                        + " dentro " + (b.parentKey == null ? "System" : b.parentKey) + " " + b);
            }
            for (UcBox u : p.useCases) {
                UseCase uc = model.findUseCase(u.ucId);
                System.out.println("  uc " + u.ucId + " " + (uc == null ? "?" : uc.name) + (u.auxiliary ? " (ausiliario)" : "")
                        + (uc != null && uc.fragment ? " (frammento)" : "") + (uc != null && uc.abstractUc ? " (astratto)" : "")
                        + " in " + (u.containerKey == null ? "System" : u.containerKey) + " " + u);
            }
            for (DiagramPlanner.ActorBox a : p.actors) System.out.println("  attore " + a.name + " " + a);
            for (Link l : p.links) System.out.println("  " + l);
            for (DiagramPlanner.NoteBox n : p.notes) System.out.println("  nota '" + n.text.replace("\n", " / ") + "' " + n);
            DiagramPlanner.Quality q = DiagramPlanner.check(p);
            System.out.println("  QUALITA': " + q);
            for (String d : q.details) System.out.println("    ! " + d);
            totalDefects += q.total();
        }
        int assoc = 0, incl = 0, ext = 0;
        for (Plan p : plans) {
            assoc += p.count(LinkKind.ASSOCIATION);
            incl += p.count(LinkKind.INCLUDE);
            ext += p.count(LinkKind.EXTEND);
        }
        if (args.length > 1) dump(plans, model, args[1]);
        System.out.println();
        System.out.println("TOTALE: " + plans.size() + " diagrammi, " + assoc + " associazioni, " + incl + " include, " + ext + " extend, difetti geometrici = " + totalDefects);
    }
}
