package com.cosmic.vpplugin.generator;

import com.cosmic.vpplugin.generator.DiagramPlanner.Kind;
import com.cosmic.vpplugin.generator.DiagramPlanner.Link;
import com.cosmic.vpplugin.generator.DiagramPlanner.LinkKind;
import com.cosmic.vpplugin.generator.DiagramPlanner.PackageBox;
import com.cosmic.vpplugin.generator.DiagramPlanner.Plan;
import com.cosmic.vpplugin.generator.DiagramPlanner.Structure;
import com.cosmic.vpplugin.generator.DiagramPlanner.UcBox;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.ExtendRelation;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.List;

import static com.cosmic.vpplugin.TestSupport.check;
import static com.cosmic.vpplugin.TestSupport.eq;

/**
 * v7.4 - Test del pianificatore dei diagrammi ({@link DiagramPlanner}) su un modello sintetico con la stessa forma del caso Albergate:
 * sottosistemi, package annidato via {@code <<extend>>}, aree "inline", frammento incluso (Caso A), use case di un altro package
 * (vista ausiliaria), condizione di un extend ricavata dagli attori, gerarchia di attori.
 */
public final class PlannerTests {

    static Actor actor(FunctionalArea area, String name) {
        Actor existing = area.findActorByName(name);
        if (existing != null) return existing;
        Actor a = new Actor();
        a.id = area.id + ":" + name;
        a.name = name;
        area.addActor(a);
        return a;
    }

    static UseCase uc(FunctionalArea area, String id, String name, String... actors) {
        UseCase u = new UseCase();
        u.id = id;
        u.name = name;
        u.subsystem = area.subsystem;
        for (int i = 0; i < actors.length; i++) {
            Actor a = actor(area, actors[i]);
            if (i == 0) u.primaryActorId = a.id;
            else u.coActorIds.add(a.id);
        }
        area.addUseCase(u);
        return u;
    }

    static void extend(UseCase extension, UseCase base) {
        ExtendRelation r = new ExtendRelation();
        r.targetId = base.id;
        r.extensionPoint = extension.name;
        extension.extendsList.add(r);
    }

    static CosmicJsonModel sample() {
        CosmicJsonModel m = new CosmicJsonModel();
        m.projectName = "Albergate";
        FunctionalArea rooms = m.findOrCreateArea("F-GES-01", "Room management", "GES - Master data");
        FunctionalArea customers = m.findOrCreateArea("F-GES-03", "Customers management", "GES - Master data");
        FunctionalArea services = m.findOrCreateArea("F-GES-05", "Room services management", "GES - Master data");
        FunctionalArea checkin = m.findOrCreateArea("F-SOG-01", "Check-in management", "SOG - Hotel stay");
        FunctionalArea phone = m.findOrCreateArea("F-SOG-03", "Telephone bill", "SOG - Hotel stay");
        FunctionalArea total = m.findOrCreateArea("F-SOG-04", "Calculate total bill", "SOG - Hotel stay");

        UseCase search = uc(rooms, "UC-GES-01.1", "Search rooms", "Operator", "Hotel Manager");
        UseCase details = uc(rooms, "UC-GES-01.2", "View room details", "Hotel Manager");
        extend(details, search);
        Actor op = actor(rooms, "Operator");
        Actor hop = actor(rooms, "Hotel Operator");
        rooms.linkSpecialization(hop, op);

        UseCase svc = uc(services, "UC-GES-05.1", "Add room service", "Hotel Manager");
        extend(svc, details);

        UseCase searchCustomers = uc(customers, "UC-GES-03.1", "Search for customers", "Operator");

        UseCase doCheckin = uc(checkin, "UC-SOG-01.1", "Check-in", "Hotel Manager");
        UseCase addGuest = uc(checkin, "UC-SOG-01.2", "Add room guest", "Hotel Manager");
        addGuest.fragment = true;
        doCheckin.includesIds.add(addGuest.id);
        addGuest.includesIds.add(searchCustomers.id);

        uc(phone, "UC-SOG-03", "Telephone bill", "Hotel Manager");
        uc(total, "UC-SOG-04", "Calculate total bill", "Hotel Manager");
        return m;
    }

    static Plan plan(List<Plan> plans, String name) {
        for (Plan p : plans) if (p.name.equals(name)) return p;
        return null;
    }

    static boolean hasLink(Plan p, LinkKind kind, String from, String to) {
        for (Link l : p.links) if (l.kind == kind && l.from.equals(from) && l.to.equals(to)) return true;
        return false;
    }

    static boolean associated(Plan p, String ucId) {
        for (Link l : p.links) if (l.kind == LinkKind.ASSOCIATION && l.to.equals("uc:" + ucId)) return true;
        return false;
    }

    public static void run() {
        System.out.println("PlannerTests: struttura dei diagrammi (UML 2.x)");
        CosmicJsonModel m = sample();
        Structure s = DiagramPlanner.analyze(m);
        eq("F-GES-01", s.nestingParent.get("F-GES-05"), "Room services management annidato in Room management (solo via <<extend>>)");
        check(!s.nestingParent.containsKey("F-GES-03"), "un <<include>> non annida il package (Customers management resta di primo livello)");
        check(s.isInline("F-SOG-03") && s.isInline("F-SOG-04"), "aree inline: l'intestazione E' lo use case (F-SOG-03 = UC-SOG-03)");
        check(!s.isInline("F-SOG-01"), "un'area con piu' use case non e' inline");

        List<Plan> plans = DiagramPlanner.planAll(m);
        int areaPlans = 0;
        for (Plan p : plans) {
            if (p.kind == Kind.AREA) areaPlans++;
            check(p.system.w > 0 && p.system.h > 0, p.name + ": un solo System, con dimensioni");
            check(!p.name.matches("(?i)^(F|UC)-.*") && !p.name.startsWith("UCD"), p.name + ": nome del diagramma senza codice");
        }
        eq(4, areaPlans, "un diagramma per ogni area non inline (Room, Customers, Room services, Check-in)");
        check(plan(plans, "Telephone bill") == null, "nessun diagramma per un'area inline");

        Plan stay = plan(plans, "Hotel stay");
        check(stay != null && stay.kind == Kind.SUBSYSTEM, "diagramma di sottosistema 'Hotel stay' (nome senza codice SOG)");
        UcBox phone = stay.useCase("UC-SOG-03");
        check(phone != null && phone.containerKey == null && !phone.auxiliary, "use case inline direttamente nel System del sottosistema");
        PackageBox chk = stay.pkg("F-SOG-01");
        check(chk != null && chk.collapsed, "le aree del sottosistema sono package compatti dentro il System");

        Plan roomsPlan = plan(plans, "Room management");
        PackageBox nested = roomsPlan.pkg("F-GES-05");
        check(nested != null && nested.collapsed && "F-GES-01".equals(nested.parentKey), "package annidato compatto DENTRO il package padre");
        check(associated(roomsPlan, "UC-GES-01.1"), "associazione all'use case avviato direttamente (Search rooms)");
        check(!associated(roomsPlan, "UC-GES-01.2"), "nessuna associazione all'estensione dello stesso package");
        check(hasLink(roomsPlan, LinkKind.EXTEND, "uc:UC-GES-01.2", "uc:UC-GES-01.1"), "<<extend>> dall'estensione verso il base");
        check(hasLink(roomsPlan, LinkKind.ACTOR_GENERALIZATION, "actor:" + CosmicJsonModel.actorNameKey("Hotel Operator"),
                "actor:" + CosmicJsonModel.actorNameKey("Operator")), "generalizzazione di attori dal figlio al padre (dichiarata, non dedotta)");
        boolean note = false;
        for (DiagramPlanner.NoteBox nb : roomsPlan.notes) note |= nb.text.startsWith("condition: {actor Hotel Manager}");
        check(note, "condizione dell'extend ricavata dagli attori dichiarati (sottoinsieme proprio)");
        // v7.5 - la nota va creata come FIGLIA del contenitore che la racchiude (come forma di primo livello finiva sotto il System opaco)
        for (Plan p : plans) {
            for (DiagramPlanner.NoteBox nb : p.notes) {
                String holder = DiagramPlanner.innermostContainerOf(p, nb);
                check(holder != null, p.name + ": la nota '" + nb.text.replace("\n", " ") + "' sta dentro il System (o un suo package)");
                if (holder != null && !holder.isEmpty()) {
                    PackageBox hp = p.pkg(holder);
                    check(hp != null && !hp.collapsed, p.name + ": il contenitore della nota e' un package espanso");
                }
            }
        }

        Plan checkin = plan(plans, "Check-in management");
        check(!associated(checkin, "UC-SOG-01.2"), "nessuna associazione a un frammento incluso (Caso A)");
        UcBox aux = checkin.useCase("UC-GES-03.1");
        check(aux != null && aux.auxiliary && "F-GES-03".equals(aux.containerKey), "use case di un altro package: vista ausiliaria nel SUO package");
        PackageBox auxPkg = checkin.pkg("F-GES-03");
        check(auxPkg != null && auxPkg.auxiliary && auxPkg.parentKey == null, "il package ausiliario sta dentro il System");
        check(!associated(checkin, "UC-GES-03.1"), "nessuna associazione verso una vista ausiliaria");
        for (Link l : checkin.links) {
            if (l.kind == LinkKind.ASSOCIATION || l.kind == LinkKind.PACKAGE_LINK) {
                check(checkin.boxOf(l.from) != null && l.from.startsWith("actor:"), "associazioni solo da attori fuori dal System");
            }
        }

        System.out.println("PlannerTests: geometria (prima il piano, poi il disegno)");
        for (Plan p : plans) {
            DiagramPlanner.Quality q = DiagramPlanner.check(p);
            eq(0, q.total(), p.name + ": nessuna sovrapposizione, linea su forme o etichetta su ovali " + q.details);
            for (DiagramPlanner.ActorBox a : p.actors) check(a.right() < p.system.x, p.name + ": l'attore " + a.name + " sta fuori dal System, a sinistra");
        }
        List<Plan> again = DiagramPlanner.planAll(m);
        boolean same = again.size() == plans.size();
        for (int i = 0; same && i < plans.size(); i++) {
            Plan a = plans.get(i);
            Plan b = again.get(i);
            same = a.system.toString().equals(b.system.toString()) && a.useCases.size() == b.useCases.size();
            for (int j = 0; same && j < a.useCases.size(); j++) same = a.useCases.get(j).toString().equals(b.useCases.get(j).toString());
        }
        check(same, "piano deterministico: stesso modello = stesse coordinate (rilanci idempotenti)");
    }
}
