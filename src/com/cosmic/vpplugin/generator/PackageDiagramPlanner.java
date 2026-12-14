package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.generator.DiagramPlanner.Box;
import com.cosmic.vpplugin.generator.DiagramPlanner.Kind;
import com.cosmic.vpplugin.generator.DiagramPlanner.PackageBox;
import com.cosmic.vpplugin.generator.DiagramPlanner.Plan;
import com.cosmic.vpplugin.generator.DiagramPlanner.Quality;
import com.cosmic.vpplugin.generator.DiagramPlanner.Structure;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * v9.0 - Pianificatore del package diagram d'insieme: la struttura dei package del modello, separata dai diagrammi degli use case.
 *
 * <h3>Che cosa mostra e perche'</h3>
 * Un package per sottosistema (titolo 1 del documento) con dentro, in forma compatta, i package delle sue aree (titolo 2). Notazione
 * [OMG UML 2.5.1, 12.2.4, p. 248]: "The members of the Package may be shown within the large rectangle"; con i membri dentro, il nome sta
 * nella linguetta; "A diagram showing a Package with members need not necessarily show all its members" (gli use case non sono mostrati:
 * stanno nei diagrammi di area). Tipo di diagramma: "Package Diagram - Packages" [Annex A, p. 685].
 * <p>Niente attori e niente subject: un attore puo' essere associato solo a UseCase, Component e Class [18.2.1.4, p. 647], mai a un
 * package. Fino alla v8.5 la "vista d'insieme" era un use case diagram con i package dentro il System e gli use case d'ingresso associati
 * agli attori, una ricostruzione dei disegni del documento (diario v9.0, P-9.0.7).</p>
 * <p>Puro Java e deterministico come {@link DiagramPlanner}: lo stesso modello da' lo stesso piano.</p>
 */
public final class PackageDiagramPlanner {

    /** Spazio orizzontale fra due package di sottosistema. */
    static final int SUBSYSTEM_GAP = 75;

    private PackageDiagramPlanner() { }

    /** Il piano del package diagram, o null se il modello non ha aree. Chiavi: "sub:NOME" per un sottosistema, l'id per un'area. */
    static Plan plan(CosmicJsonModel model, Structure s) {
        if (s.areasOf.isEmpty()) return null;
        String name = CosmicJsonModel.cleanSystemName(model.systemLabel());
        if (name == null || name.isBlank()) name = model.systemLabel();
        Plan plan = new Plan("overview", name == null || name.isBlank() ? "Packages" : name.trim(), Kind.OVERVIEW, "");
        int x = 0;
        for (Map.Entry<String, List<FunctionalArea>> e : s.areasOf.entrySet()) {
            String sub = e.getKey();
            List<PackageBox> areas = new ArrayList<>();
            for (FunctionalArea a : e.getValue()) {
                if (s.isInline(a.id)) continue;                  // il suo use case appartiene al sottosistema: nessun package
                PackageBox pb = new PackageBox(a.id, DiagramPlanner.areaName(a), true);
                int[] size = packageSize(pb.name);
                pb.w = size[0];
                pb.h = size[1];
                areas.add(pb);
            }
            if (sub.isEmpty()) {                                  // aree senza sottosistema: package di primo livello, in fila
                for (PackageBox pb : areas) {
                    pb.x = x;
                    pb.y = 0;
                    plan.packages.add(pb);
                    x += pb.w + SUBSYSTEM_GAP;
                }
                continue;
            }
            PackageBox subBox = new PackageBox("sub:" + sub, DiagramPlanner.subsystemDisplayName(sub), areas.isEmpty());
            int[] subSize = packageSize(subBox.name);
            int y = DiagramPlanner.PKG_HEADER + DiagramPlanner.PKG_PAD;
            int innerW = 0;
            for (PackageBox pb : areas) {
                pb.parentKey = subBox.areaId;
                pb.x = x + DiagramPlanner.PKG_PAD;
                pb.y = y;
                y += pb.h + DiagramPlanner.BOX_GAP;
                innerW = Math.max(innerW, pb.w);
            }
            subBox.x = x;
            subBox.y = 0;
            subBox.w = Math.max(subSize[0], innerW + 2 * DiagramPlanner.PKG_PAD);
            subBox.h = areas.isEmpty() ? subSize[1] : y - DiagramPlanner.BOX_GAP + DiagramPlanner.PKG_PAD;
            plan.packages.add(subBox);
            plan.packages.addAll(areas);
            x += subBox.w + SUBSYSTEM_GAP;
        }
        for (Box b : plan.packages) b.moveBy(DiagramPlanner.MARGIN, DiagramPlanner.MARGIN + DiagramPlanner.FRAME_HEADER);
        return plan;
    }

    /** Dimensioni di un package compatto: il nome (a capo a 22 caratteri) sotto la linguetta. */
    static int[] packageSize(String name) {
        int maxChars = 0;
        List<String> lines = DiagramPlanner.wrap(name, 22);
        for (String l : lines) maxChars = Math.max(maxChars, l.length());
        return new int[]{DiagramPlanner.round10(Math.max(160, maxChars * DiagramPlanner.CHAR_W + 50)),
                DiagramPlanner.round10(Math.max(90, DiagramPlanner.PKG_HEADER + lines.size() * DiagramPlanner.LINE_H + 30))};
    }

    /**
     * Controllo geometrico del package diagram: ogni package dentro il package che lo contiene, nessuna sovrapposizione fra package che non
     * si contengono, nessun package che mostra membri piu' grande del suo contenuto oltre il margine.
     */
    static Quality check(Plan plan) {
        Quality q = new Quality();
        for (PackageBox p : plan.packages) {
            if (p.parentKey == null) continue;
            PackageBox parent = plan.pkg(p.parentKey);
            if (parent == null || !DiagramPlanner.contains(parent, p)) {
                q.outsideContainer++;
                q.details.add(plan.name + ": package " + p.name + " fuori dal package che lo contiene");
            }
        }
        for (int i = 0; i < plan.packages.size(); i++) {
            for (int j = i + 1; j < plan.packages.size(); j++) {
                PackageBox a = plan.packages.get(i);
                PackageBox b = plan.packages.get(j);
                if (b.areaId.equals(a.parentKey) || a.areaId.equals(b.parentKey)) continue;
                if (DiagramPlanner.intersects(a, b, 0)) {
                    q.packageOverlaps++;
                    q.details.add(plan.name + ": package sovrapposti " + a.name + " / " + b.name);
                }
            }
        }
        for (PackageBox p : plan.packages) {
            if (p.collapsed) continue;
            List<Box> inside = new ArrayList<>();
            for (PackageBox c : plan.packages) if (p.areaId.equals(c.parentKey)) inside.add(c);
            if (inside.isEmpty()) continue;
            Box c = DiagramPlanner.union(inside);
            int emptyBottom = p.bottom() - c.bottom() - DiagramPlanner.PKG_PAD;
            int emptyRight = p.right() - c.right() - DiagramPlanner.PKG_PAD;
            if (emptyBottom > 0 || (emptyRight > 0 && p.w > packageSize(p.name)[0])) {
                q.oversizedPackages++;
                q.details.add(plan.name + ": package " + p.name + " piu' grande del contenuto");
            }
        }
        return q;
    }
}
