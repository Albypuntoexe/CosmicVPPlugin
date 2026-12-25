package com.cosmic.vpplugin.model;

import com.cosmic.vpplugin.document.StructureRecord;
import com.cosmic.vpplugin.document.StructureResult;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.json.MiniJsonParser;
import com.cosmic.vpplugin.model.CosmicJsonModel.Actor;
import com.cosmic.vpplugin.model.CosmicJsonModel.ExtendRelation;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Serializzazione COMPLETA (round-trip senza perdite) di {@link CosmicJsonModel}, usata per salvare il modello
 * COSMIC nel progetto VP, compresi i campi che servono a ripopolare l'albero e a riagganciare ogni use case al suo
 * elemento su Visual Paradigm (vpElementId, diagramId, coActorIds, violation, flag di misura...).
 *
 * Scritto a mano (come {@link MiniJsonParser}) per non dipendere da librerie JSON assenti nel classpath di VP.
 * La lettura e' tollerante: campi mancanti = valore di default, versioni future con campi in piu' = ignorati.
 *
 * <h3>Schema: gerarchia Project -> FunctionalArea -> UseCase/Actor</h3>
 * <pre>
 * {
 *   "schemaVersion": 6,
 *   "projectName": "...",
 *   "functionalAreas": [
 *     { "id": "F-PRE-04", "name": "...", "subsystem": "...", "vpPackageId": "...", "vpSystemId": "...", "diagramId": "...",
 *       "actors":   [ { "id", "name", "description", "vpElementId" } ],
 *       "useCases": [ { ...use case completo con functionalProcesses... } ] }
 *   ],
 *   "requirements": [ { ...chunk originale, con functionalAreaRef/functionalAreaName... } ]
 * }
 * </pre>
 * {@code toJson} itera sulle aree e scrive, DENTRO ciascuna, i suoi attori e i suoi use case; {@code fromJson}
 * ricostruisce la stessa gerarchia (le liste dell'area si riempiono solo tramite {@code addActor}/{@code addUseCase}, che
 * rimettono a posto {@code areaId}).
 */
public final class CosmicModelSerializer {

    /** Versione dello schema (da incrementare se un campo cambia significato). */
    public static final int SCHEMA_VERSION = 6;

    private CosmicModelSerializer() { }

    // ======================================================================
    // Scrittura
    // ======================================================================

    public static String toJson(CosmicJsonModel m) {
        return toJson(m, Collections.<UseCaseChunk>emptyList());
    }

    /**
     * Serializza modello E requisiti originali (i chunk estratti dal documento). I requisiti si salvano a parte e non
     * dentro {@link CosmicJsonModel}: il modello resta un contenitore di sola misura e il parsing del documento
     * ({@code UseCaseChunk}) non viene toccato.
     */
    public static String toJson(CosmicJsonModel m, List<UseCaseChunk> requirements) {
        return toJson(m, requirements, Collections.<UseCaseChunk.SectionScenario>emptyList());
    }

    /** v8.0 (G-4) - Come sopra, con gli scenari propri delle sezioni (package) misurati come processo funzionale sullo use case ospite. */
    public static String toJson(CosmicJsonModel m, List<UseCaseChunk> requirements, List<UseCaseChunk.SectionScenario> sections) {
        return toJson(m, requirements, sections, null);
    }

    /**
     * v10.0 (fase 2) - Come sopra, con la registrazione della lettura della struttura ({@link StructureRecord}): testo del documento, use case
     * ancorati, relazioni con la prova, segnalazioni e ambito di misura. Serve alla validazione basata sulle prove (P-8.2.5).
     */
    public static String toJson(CosmicJsonModel m, List<UseCaseChunk> requirements, List<UseCaseChunk.SectionScenario> sections,
                                StructureRecord structure) {
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append("{\n");
        field(sb, 1, "schemaVersion", SCHEMA_VERSION).append(",\n");
        field(sb, 1, "projectName", m.projectName).append(",\n");
        field(sb, 1, "systemName", m.systemName).append(",\n");
        field(sb, 1, "vpSystemId", m.vpSystemId).append(",\n");
        if (m.contextDiagramId != null) field(sb, 1, "contextDiagramId", m.contextDiagramId).append(",\n");
        if (m.classDiagramId != null) field(sb, 1, "classDiagramId", m.classDiagramId).append(",\n");
        if (!m.objectClasses.isEmpty()) {
            List<String> flat = new ArrayList<>();
            for (Map.Entry<String, String> e : m.objectClasses.entrySet()) Collections.addAll(flat, e.getKey(), e.getValue());
            field(sb, 1, "objectClasses", String.join("\n", flat)).append(",\n");
        }

        // --- Project -> FunctionalArea[] ---
        List<FunctionalArea> areas = m.functionalAreas();
        indent(sb, 1).append("\"functionalAreas\": [");
        for (int i = 0; i < areas.size(); i++) {
            sb.append(i == 0 ? "\n" : ",\n");
            writeArea(sb, areas.get(i));
        }
        sb.append(areas.isEmpty() ? "],\n" : "\n  ],\n");

        // --- requisiti originali ---
        indent(sb, 1).append("\"requirements\": [");
        List<UseCaseChunk> reqs = requirements == null ? Collections.<UseCaseChunk>emptyList() : requirements;
        for (int i = 0; i < reqs.size(); i++) {
            sb.append(i == 0 ? "\n" : ",\n");
            writeChunk(sb, reqs.get(i));
        }
        sb.append(reqs.isEmpty() ? "],\n" : "\n  ],\n");

        // --- v8.0: scenari delle sezioni ---
        indent(sb, 1).append("\"sectionScenarios\": [");
        List<UseCaseChunk.SectionScenario> secs = sections == null ? Collections.<UseCaseChunk.SectionScenario>emptyList() : sections;
        for (int i = 0; i < secs.size(); i++) {
            sb.append(i == 0 ? "\n" : ",\n");
            indent(sb, 2).append("{\n");
            field(sb, 3, "declaredId", secs.get(i).declaredId).append(",\n");
            indent(sb, 3).append("\"scenario\":\n");
            writeChunk(sb, secs.get(i).chunk);
            sb.append("\n");
            indent(sb, 2).append("}");
        }
        sb.append(secs.isEmpty() ? "]" : "\n  ]");
        if (structure != null) {
            sb.append(",\n");
            writeStructure(sb, structure);
        }
        sb.append("\n}\n");
        return sb.toString();
    }

    private static void writeStructure(StringBuilder sb, StructureRecord st) {
        indent(sb, 1).append("\"structure\": {\n");
        field(sb, 2, "documentText", st.documentText).append(",\n");
        stringArray(sb, 2, "outOfScope", new ArrayList<>(st.outOfScope)).append(",\n");
        indent(sb, 2).append("\"useCases\": [");
        for (int i = 0; i < st.useCases.size(); i++) {
            StructureRecord.UseCaseEntry u = st.useCases.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            indent(sb, 3).append("{");
            inline(sb, "id", u.id).append(", ");
            inline(sb, "name", u.name).append(", ");
            inline(sb, "anchor", u.anchor).append("}");
        }
        sb.append(st.useCases.isEmpty() ? "],\n" : "\n    ],\n");
        indent(sb, 2).append("\"relations\": [");
        for (int i = 0; i < st.relations.size(); i++) {
            StructureResult.Relation r = st.relations.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            indent(sb, 3).append("{");
            inline(sb, "kind", r.kind).append(", ");
            inline(sb, "from", r.from).append(", ");
            inline(sb, "to", r.to).append(", ");
            inline(sb, "point", r.point).append(", ");
            inline(sb, "evidence", r.evidence).append(", ");
            inline(sb, "statedIn", r.statedIn).append(", ");
            inline(sb, "inModel", r.inModel).append(", ");
            inline(sb, "reason", r.reason).append("}");
        }
        sb.append(st.relations.isEmpty() ? "],\n" : "\n    ],\n");
        indent(sb, 2).append("\"findings\": [");
        for (int i = 0; i < st.findings.size(); i++) {
            StructureResult.Finding f = st.findings.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            indent(sb, 3).append("{");
            inline(sb, "code", f.code).append(", ");
            inline(sb, "useCase", f.useCase).append(", ");
            inline(sb, "message", f.message).append("}");
        }
        sb.append(st.findings.isEmpty() ? "]\n" : "\n    ]\n");
        indent(sb, 1).append("}");
    }

    /** v10.0 - La registrazione della lettura della struttura; null se il file e' di una versione precedente alla 10.0. */
    public static StructureRecord structureFromJson(String json) {
        Map<String, Object> root = MiniJsonParser.parseObject(json);
        Map<String, Object> st = map(root.get("structure"));
        if (st == null) return null;
        List<String> out = new ArrayList<>();
        strings(st.get("outOfScope"), out);
        List<StructureRecord.UseCaseEntry> ucs = new ArrayList<>();
        for (Object o : list(st.get("useCases"))) {
            Map<String, Object> u = map(o);
            if (u != null) ucs.add(new StructureRecord.UseCaseEntry(str(u.get("id"), ""), str(u.get("name"), ""), str(u.get("anchor"), "")));
        }
        List<StructureResult.Relation> rels = new ArrayList<>();
        for (Object o : list(st.get("relations"))) {
            Map<String, Object> r = map(o);
            if (r == null) continue;
            StructureResult.Relation rel = new StructureResult.Relation(str(r.get("kind"), ""), str(r.get("from"), ""), str(r.get("to"), ""),
                    str(r.get("point"), ""), str(r.get("evidence"), ""), str(r.get("statedIn"), ""));
            rel.inModel = bool(r.get("inModel"));
            rel.reason = str(r.get("reason"), "");
            rels.add(rel);
        }
        List<StructureResult.Finding> fs = new ArrayList<>();
        for (Object o : list(st.get("findings"))) {
            Map<String, Object> f = map(o);
            if (f != null) fs.add(new StructureResult.Finding(str(f.get("code"), ""), str(f.get("useCase"), ""), str(f.get("message"), "")));
        }
        return new StructureRecord(str(st.get("documentText"), ""), ucs, rels, fs, new java.util.LinkedHashSet<>(out));
    }

    /** Un'area con i SUOI attori e i SUOI use case (livello 2 = apertura dell'oggetto area). */
    private static void writeArea(StringBuilder sb, FunctionalArea area) {
        indent(sb, 2).append("{\n");
        field(sb, 3, "id", area.id).append(",\n");
        field(sb, 3, "name", area.name).append(",\n");
        field(sb, 3, "subsystem", area.subsystem).append(",\n");
        field(sb, 3, "vpPackageId", area.vpPackageId).append(",\n");
        field(sb, 3, "vpSystemId", area.vpSystemId).append(",\n");
        field(sb, 3, "diagramId", area.diagramId).append(",\n");

        List<Actor> actors = area.actors();
        indent(sb, 3).append("\"actors\": [");
        for (int i = 0; i < actors.size(); i++) {
            Actor a = actors.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            indent(sb, 4).append("{");
            inline(sb, "id", a.id).append(", ");
            inline(sb, "name", a.name).append(", ");
            inline(sb, "description", a.description).append(", ");
            inline(sb, "vpElementId", a.vpElementId);
            if (!a.parentActorIds.isEmpty() || !a.childActorIds.isEmpty()) {          // v6: gerarchia di attori (assente = nessuna)
                sb.append(", ");
                inlineArray(sb, "parentActorIds", a.parentActorIds).append(", ");
                inlineArray(sb, "childActorIds", a.childActorIds);
            }
            sb.append("}");
        }
        sb.append(actors.isEmpty() ? "],\n" : "\n").append(actors.isEmpty() ? "" : "      ],\n");

        List<UseCase> useCases = area.useCases();
        indent(sb, 3).append("\"useCases\": [");
        for (int i = 0; i < useCases.size(); i++) {
            sb.append(i == 0 ? "\n" : ",\n");
            writeUseCase(sb, useCases.get(i));
        }
        sb.append(useCases.isEmpty() ? "]\n" : "\n      ]\n");
        indent(sb, 2).append("}");
    }

    private static void writeChunk(StringBuilder sb, UseCaseChunk c) {
        indent(sb, 2).append("{\n");
        field(sb, 3, "index", c.index).append(",\n");
        field(sb, 3, "id", c.id).append(",\n");
        field(sb, 3, "name", c.name).append(",\n");
        field(sb, 3, "reference", c.reference).append(",\n");
        field(sb, 3, "subsystem", c.subsystem).append(",\n");
        field(sb, 3, "functionalAreaRef", c.functionalAreaRef).append(",\n");
        field(sb, 3, "functionalAreaName", c.functionalAreaName).append(",\n");
        stringArray(sb, 3, "primaryActors", c.primaryActors).append(",\n");
        stringArray(sb, 3, "includedIds", c.includedIds).append(",\n");
        stringArray(sb, 3, "extensionPoints", c.declaredExtensionPoints).append(",\n");
        indent(sb, 3).append("\"extendsRefs\": [");
        for (int i = 0; i < c.extendsRefs.size(); i++) {
            UseCaseChunk.ExtendRef r = c.extendsRefs.get(i);
            sb.append(i == 0 ? "" : ", ").append("{");
            inline(sb, "targetId", r.targetId).append(", ");
            inline(sb, "extensionPoint", r.extensionPoint).append("}");
        }
        sb.append("],\n");
        field(sb, 3, "description", c.meta.description).append(",\n");
        field(sb, 3, "entryCondition", c.meta.entryCondition).append(",\n");
        stringArray(sb, 3, "generalizesRefs", c.meta.generalizesRefs).append(",\n");
        indent(sb, 3).append("\"abstractUc\": ").append(c.meta.abstractUc).append(",\n");
        stringArray(sb, 3, "scenarioLines", c.scenarioLines).append("\n");
        indent(sb, 2).append("}");
    }

    /** Uno use case (livello 4 = apertura dell'oggetto, 5 = campi). */
    private static void writeUseCase(StringBuilder sb, UseCase uc) {
        indent(sb, 4).append("{\n");
        field(sb, 5, "id", uc.id).append(",\n");
        field(sb, 5, "name", uc.name).append(",\n");
        field(sb, 5, "subsystem", uc.subsystem).append(",\n");
        field(sb, 5, "primaryActorId", uc.primaryActorId).append(",\n");
        stringArray(sb, 5, "coActorIds", uc.coActorIds).append(",\n");
        field(sb, 5, "specification", uc.specification).append(",\n");
        stringArray(sb, 5, "mainScenario", uc.mainScenario).append(",\n");
        stringArray(sb, 5, "exceptions", uc.exceptions).append(",\n");
        stringArray(sb, 5, "includesIds", uc.includesIds).append(",\n");

        indent(sb, 5).append("\"extendsList\": [");
        for (int i = 0; i < uc.extendsList.size(); i++) {
            ExtendRelation e = uc.extendsList.get(i);
            sb.append(i == 0 ? "" : ", ").append("{");
            inline(sb, "targetId", e.targetId).append(", ");
            inline(sb, "extensionPoint", e.extensionPoint).append("}");
        }
        sb.append("],\n");

        field(sb, 5, "vpElementId", uc.vpElementId).append(",\n");
        field(sb, 5, "diagramId", uc.diagramId).append(",\n");
        field(sb, 5, "violation", uc.violation).append(",\n");
        field(sb, 5, "specFingerprint", uc.specFingerprint).append(",\n");
        indent(sb, 5).append("\"abstractUc\": ").append(uc.abstractUc).append(",\n");
        indent(sb, 5).append("\"fragment\": ").append(uc.fragment).append(",\n");
        if (uc.outOfScope) indent(sb, 5).append("\"outOfScope\": true,\n");
        stringArray(sb, 5, "generalizesIds", uc.generalizesIds).append(",\n");
        stringArray(sb, 5, "inlinedFragmentIds", uc.inlinedFragmentIds).append(",\n");
        field(sb, 5, "entryCondition", uc.entryCondition).append(",\n");
        stringArray(sb, 5, "notes", uc.notes).append(",\n");

        indent(sb, 5).append("\"functionalProcesses\": [");
        for (int i = 0; i < uc.functionalProcesses.size(); i++) {
            FunctionalProcess fp = uc.functionalProcesses.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            indent(sb, 6).append("{\n");
            field(sb, 7, "fpId", fp.fpId).append(",\n");
            field(sb, 7, "fpName", fp.fpName).append(",\n");
            field(sb, 7, "triggeringEvent", fp.triggeringEvent).append(",\n");
            if (fp.reviewed != null) field(sb, 7, "reviewed", fp.reviewed).append(",\n");
            if (fp.activityDiagramId != null) field(sb, 7, "activityDiagramId", fp.activityDiagramId).append(",\n");
            indent(sb, 7).append("\"subProcesses\": [");
            for (int j = 0; j < fp.subProcesses.size(); j++) {
                SubProcess sp = fp.subProcesses.get(j);
                sb.append(j == 0 ? "\n" : ",\n");
                indent(sb, 8).append("{");
                inline(sb, "step", sp.step).append(", ");
                inline(sb, "description", sp.description).append(", ");
                inline(sb, "functionalUser", sp.functionalUser).append(", ");
                inline(sb, "dataMovementType", sp.dataMovementType).append(", ");
                inline(sb, "dataGroup", sp.dataGroup).append(", ");
                inline(sb, "objectOfInterest", sp.objectOfInterest).append(", ");
                inline(sb, "unmeasured", sp.unmeasured).append(", ");
                inline(sb, "manuallyEdited", sp.manuallyEdited).append(", ");
                if (sp.added) inline(sb, "added", true).append(", ");
                if (sp.reason != null) inline(sb, "reason", sp.reason).append(", ");
                if (sp.proposed != null) {
                    String[] names = {"proposedType", "proposedGroup", "proposedObject", "proposedUser"};
                    for (int k = 0; k < names.length; k++) inline(sb, names[k], sp.proposed[k]).append(", ");
                }
                inline(sb, "inlinedFrom", sp.inlinedFrom).append("}");
            }
            sb.append(fp.subProcesses.isEmpty() ? "]\n" : "\n").append(fp.subProcesses.isEmpty() ? "" : "        ]\n");
            indent(sb, 6).append("}");
        }
        sb.append(uc.functionalProcesses.isEmpty() ? "]\n" : "\n").append(uc.functionalProcesses.isEmpty() ? "" : "      ]\n");
        indent(sb, 4).append("}");
    }

    // ======================================================================
    // Lettura
    // ======================================================================

    /** @throws IllegalArgumentException se il testo non e' un JSON valido o non e' un oggetto radice */
    public static CosmicJsonModel fromJson(String json) {
        Map<String, Object> root = MiniJsonParser.parseObject(json);
        CosmicJsonModel m = new CosmicJsonModel();
        m.projectName = str(root.get("projectName"), "COSMIC AI");
        m.systemName = str(root.get("systemName"), null);          // v5: assente nei file precedenti
        m.vpSystemId = str(root.get("vpSystemId"), null);
        m.contextDiagramId = str(root.get("contextDiagramId"), null);
        m.classDiagramId = str(root.get("classDiagramId"), null);
        String[] flat = str(root.get("objectClasses"), "").split("\n");
        for (int i = 0; i + 1 < flat.length; i += 2) m.objectClasses.put(flat[i], flat[i + 1]);

        readAreas(root, m);
        return m;
    }

    /** Schema v3: ricostruisce Project -> FunctionalArea -> (Actor, UseCase). */
    private static void readAreas(Map<String, Object> root, CosmicJsonModel m) {
        for (Object ao : list(root.get("functionalAreas"))) {
            Map<String, Object> am = map(ao);
            if (am == null) continue;
            String id = str(am.get("id"), null);
            if (id == null || id.trim().isEmpty()) continue;            // area non riagganciabile: scartata
            FunctionalArea area = m.findOrCreateArea(id, str(am.get("name"), null), str(am.get("subsystem"), null));
            area.vpPackageId = str(am.get("vpPackageId"), null);
            area.vpSystemId = str(am.get("vpSystemId"), null);
            area.diagramId = str(am.get("diagramId"), null);

            for (Object o : list(am.get("actors"))) {
                Actor actor = readActor(map(o));
                if (actor == null || m.findActor(actor.id) != null) continue;   // id attore: univoco nel progetto
                area.addActor(actor);
            }
            for (Object o : list(am.get("useCases"))) {
                UseCase uc = readUseCase(map(o));
                if (uc == null || m.findUseCase(uc.id) != null) continue;       // id use case: univoco nel progetto
                area.addUseCase(uc);
            }
        }
    }

    private static Actor readActor(Map<String, Object> a) {
        if (a == null) return null;
        Actor actor = new Actor();
        actor.id = str(a.get("id"), null);
        if (actor.id == null) return null;
        actor.name = str(a.get("name"), "Attore");
        actor.description = str(a.get("description"), "");
        actor.vpElementId = str(a.get("vpElementId"), null);
        strings(a.get("parentActorIds"), actor.parentActorIds);     // v6 (assenti nei file precedenti: liste vuote)
        strings(a.get("childActorIds"), actor.childActorIds);
        return actor;
    }

    /** @return lo use case, oppure null se non ha id (senza id non e' riagganciabile: scartato) */
    private static UseCase readUseCase(Map<String, Object> u) {
        if (u == null) return null;
        UseCase uc = new UseCase();
        uc.id = str(u.get("id"), null);
        if (uc.id == null) return null;
        uc.name = str(u.get("name"), "Use Case");
        uc.subsystem = str(u.get("subsystem"), null);
        uc.primaryActorId = str(u.get("primaryActorId"), null);
        strings(u.get("coActorIds"), uc.coActorIds);
        uc.specification = str(u.get("specification"), null);
        strings(u.get("mainScenario"), uc.mainScenario);
        strings(u.get("exceptions"), uc.exceptions);
        strings(u.get("includesIds"), uc.includesIds);
        for (Object eo : list(u.get("extendsList"))) {
            Map<String, Object> e = map(eo);
            if (e == null) continue;
            ExtendRelation rel = new ExtendRelation();
            rel.targetId = str(e.get("targetId"), null);
            rel.extensionPoint = str(e.get("extensionPoint"), "");
            uc.extendsList.add(rel);
        }
        uc.vpElementId = str(u.get("vpElementId"), null);
        uc.diagramId = str(u.get("diagramId"), null);
        uc.violation = str(u.get("violation"), null);
        uc.specFingerprint = str(u.get("specFingerprint"), null);
        uc.abstractUc = bool(u.get("abstractUc"));                  // v5: assenti nei file precedenti (false / liste vuote)
        uc.fragment = bool(u.get("fragment"));
        uc.outOfScope = bool(u.get("outOfScope"));
        strings(u.get("generalizesIds"), uc.generalizesIds);
        strings(u.get("inlinedFragmentIds"), uc.inlinedFragmentIds);
        uc.entryCondition = str(u.get("entryCondition"), null);
        strings(u.get("notes"), uc.notes);

        for (Object fo : list(u.get("functionalProcesses"))) {
            Map<String, Object> f = map(fo);
            if (f == null) continue;
            FunctionalProcess fp = new FunctionalProcess();
            fp.fpId = str(f.get("fpId"), null);
            fp.fpName = str(f.get("fpName"), "");
            fp.triggeringEvent = str(f.get("triggeringEvent"), "");
            fp.reviewed = str(f.get("reviewed"), null);
            fp.activityDiagramId = str(f.get("activityDiagramId"), null);
            for (Object so : list(f.get("subProcesses"))) {
                Map<String, Object> s = map(so);
                if (s == null) continue;
                SubProcess sp = new SubProcess();
                sp.step = (int) num(s.get("step"), 0);
                sp.description = str(s.get("description"), "");
                sp.functionalUser = str(s.get("functionalUser"), null);
                sp.dataMovementType = str(s.get("dataMovementType"), null);
                sp.dataGroup = str(s.get("dataGroup"), null);
                sp.objectOfInterest = str(s.get("objectOfInterest"), null);
                sp.unmeasured = bool(s.get("unmeasured"));
                sp.manuallyEdited = bool(s.get("manuallyEdited"));
                sp.added = bool(s.get("added"));
                sp.reason = str(s.get("reason"), null);
                if (s.containsKey("proposedType")) {
                    sp.proposed = new String[]{str(s.get("proposedType"), ""), str(s.get("proposedGroup"), ""), str(s.get("proposedObject"), ""),
                            str(s.get("proposedUser"), "")};
                }
                sp.inlinedFrom = str(s.get("inlinedFrom"), null);
                fp.subProcesses.add(sp);
            }
            uc.functionalProcesses.add(fp);
        }
        return uc;
    }

    /**
     * Requisiti originali salvati insieme al modello; lista vuota se il file e' di una versione precedente o l'analisi
     * non e' mai partita da un documento. Un chunk non ricostruibile viene scartato, non fa fallire il ripristino.
     * I file precedenti alla v5.0 non hanno l'area: arriva null.
     */
    public static List<UseCaseChunk> chunksFromJson(String json) {
        Map<String, Object> root = MiniJsonParser.parseObject(json);
        return chunksFrom(list(root.get("requirements")));
    }

    /** v8.0 (G-4) - Scenari delle sezioni salvati con il modello; lista vuota per i file precedenti alla v8.0. */
    public static List<UseCaseChunk.SectionScenario> sectionScenariosFromJson(String json) {
        Map<String, Object> root = MiniJsonParser.parseObject(json);
        List<UseCaseChunk.SectionScenario> out = new ArrayList<>();
        for (Object o : list(root.get("sectionScenarios"))) {
            Map<String, Object> e = map(o);
            if (e == null) continue;
            List<UseCaseChunk> one = chunksFrom(java.util.Collections.singletonList(e.get("scenario")));
            if (!one.isEmpty()) out.add(new UseCaseChunk.SectionScenario(one.get(0), str(e.get("declaredId"), null)));
        }
        return out;
    }

    private static List<UseCaseChunk> chunksFrom(List<Object> items) {
        List<UseCaseChunk> out = new ArrayList<>();
        for (Object o : items) {
            Map<String, Object> c = map(o);
            if (c == null) continue;
            String id = str(c.get("id"), null);
            if (id == null) continue;
            List<String> actors = new ArrayList<>(), includes = new ArrayList<>(), lines = new ArrayList<>();
            strings(c.get("primaryActors"), actors);
            strings(c.get("includedIds"), includes);
            strings(c.get("scenarioLines"), lines);
            List<String> declared = new ArrayList<>();                       // v6.0 (assenti nei file v1-v3: liste vuote)
            strings(c.get("extensionPoints"), declared);
            List<UseCaseChunk.ExtendRef> refs = new ArrayList<>();
            for (Object ro : list(c.get("extendsRefs"))) {
                Map<String, Object> r = map(ro);
                String target = r == null ? null : str(r.get("targetId"), null);
                if (target != null) refs.add(new UseCaseChunk.ExtendRef(target, str(r.get("extensionPoint"), "")));
            }
            List<String> generalizes = new ArrayList<>();                    // v7.0 (assenti nei file precedenti)
            strings(c.get("generalizesRefs"), generalizes);
            UseCaseChunk.Meta meta = new UseCaseChunk.Meta(str(c.get("description"), null), str(c.get("entryCondition"), null),
                    generalizes, bool(c.get("abstractUc")));
            try {
                out.add(UseCaseChunk.restore((int) num(c.get("index"), out.size() + 1), id, str(c.get("name"), ""),
                        str(c.get("reference"), null), str(c.get("subsystem"), null),
                        str(c.get("functionalAreaRef"), null), str(c.get("functionalAreaName"), null),
                        actors, includes, declared, refs, lines, meta));
            } catch (RuntimeException ignored) { /* chunk malformato: scartato */ }
        }
        return out;
    }

    // ======================================================================
    // Helper di scrittura
    // ======================================================================

    private static StringBuilder indent(StringBuilder sb, int level) {
        for (int i = 0; i < level * 2; i++) sb.append(' ');
        return sb;
    }

    private static StringBuilder field(StringBuilder sb, int level, String key, String value) {
        indent(sb, level).append('"').append(key).append("\": ");
        return value == null ? sb.append("null") : quote(sb, value);
    }

    private static StringBuilder field(StringBuilder sb, int level, String key, int value) {
        return indent(sb, level).append('"').append(key).append("\": ").append(value);
    }

    private static StringBuilder inline(StringBuilder sb, String key, String value) {
        sb.append('"').append(key).append("\": ");
        return value == null ? sb.append("null") : quote(sb, value);
    }

    private static StringBuilder inline(StringBuilder sb, String key, int value) {
        return sb.append('"').append(key).append("\": ").append(value);
    }

    private static StringBuilder inline(StringBuilder sb, String key, boolean value) {
        return sb.append('"').append(key).append("\": ").append(value);
    }

    private static StringBuilder inlineArray(StringBuilder sb, String key, List<String> values) {
        sb.append('"').append(key).append("\": [");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append(", ");
            String v = values.get(i);
            if (v == null) sb.append("null"); else quote(sb, v);
        }
        return sb.append(']');
    }

    private static StringBuilder stringArray(StringBuilder sb, int level, String key, List<String> values) {
        indent(sb, level).append('"').append(key).append("\": [");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append(", ");
            String v = values.get(i);
            if (v == null) sb.append("null"); else quote(sb, v);
        }
        return sb.append(']');
    }

    private static StringBuilder quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20 || c == ' ' || c == ' ') sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"');
    }

    // ======================================================================
    // Helper di lettura
    // ======================================================================

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (o instanceof Map) ? (Map<String, Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return (o instanceof List) ? (List<Object>) o : Collections.emptyList();
    }

    private static void strings(Object o, List<String> into) {
        for (Object v : list(o)) if (v != null) into.add(String.valueOf(v));
    }

    private static String str(Object o, String fallback) {
        return o == null ? fallback : String.valueOf(o);
    }

    private static double num(Object o, double fallback) {
        return (o instanceof Double) ? (Double) o : fallback;
    }

    private static boolean bool(Object o) {
        return Boolean.TRUE.equals(o);
    }
}
