package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.ObjectCatalog;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.document.UseCaseChunker;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicModelSerializer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.cosmic.vpplugin.TestSupport.check;
import static com.cosmic.vpplugin.TestSupport.eq;

/**
 * v8.0 - Regole del riallineamento alla misura esperta: inclusi misurati una volta e inseriti (G-2), Entry di avvio assorbita, FP proprio
 * solo per i punti d'ingresso (R15), scenario di sezione (G-4), Exit verso l'orologio (P-7.5.8), attore incollato al testo (P-7.5.6),
 * catalogo degli oggetti di interesse (P-7.5.7), Read implicita disattivata (P-8.0.1), righe di include ripristinate dopo lo Split.
 */
public final class V80Tests {

    private V80Tests() { }

    static SubProcess sp(int step, String text, String type, String dg, String ooi) {
        return ServiceTests.sp(step, text, type, dg, ooi);
    }

    public static void run() {
        includedMovements();
        executeReference();
        restoreIncludeRows();
        actorCells();
        clock();
        objectCatalog();
        sectionScenario();
        check(!CosmicMicroLoop.IMPLICIT_READ_FOR_PRINT_OR_CALC, "P-8.0.1: Read implicita per stampa/calcolo disattivata (FP58, FP62)");
    }

    static void includedMovements() {
        System.out.println("V80Tests G-2: movimenti dell'incluso inseriti al punto di include");
        FunctionalProcess search = ServiceTests.fp("t",
                sp(1, "The user clicks the Search Availability button.", "E", "Room search criteria", "Room"),
                sp(2, "The system searches for all rooms.", "R", "Room details", "Room"),
                sp(3, "The system lists the available rooms.", "X", "Room details", "Room"));
        FunctionalProcess edit = ServiceTests.fp("t",
                sp(1, "The user fills in the filters.", "E", "Reservation filters", "Reservation"),
                sp(2, "Include UC-PRE-01 (Search for available rooms).", null, null, null),
                sp(3, "The system stores the reservation.", "W", "Reservation details", "Reservation"));
        List<String> notes = new ArrayList<>();
        Map<String, FunctionalProcess> bodies = new HashMap<>();
        bodies.put("UC-PRE-01", search);
        IncludedMovements.Report rep = IncludedMovements.insert(edit, bodies::get, null, notes);
        eq(6, edit.subProcesses.size(), "3 passi propri + 3 inseriti");
        eq("UC-PRE-01", edit.subProcesses.get(2).inlinedFrom, "origine dei passi inseriti");
        eq(1, rep.absorbedEntries, "Entry di avvio dell'incluso dopo l'Entry del chiamante: stesso scambio (FP29: un solo Entry filtri+ricerca)");
        check(edit.subProcesses.get(2).dataMovementType == null, "il click di ricerca non e' un nuovo Entry");
        eq("R", edit.subProcesses.get(3).dataMovementType, "Read dell'incluso contata nel chiamante");
        eq("X", search.subProcesses.get(2).dataMovementType, "il corpo dell'incluso non e' modificato (copia)");
        eq("E", search.subProcesses.get(0).dataMovementType, "il corpo resta con la sua Entry per gli altri chiamanti");
        eq(4, edit.subProcesses.get(3).step, "passi rinumerati");

        FunctionalProcess insertService = ServiceTests.fp("t",
                sp(1, "Include UC-GES-02.1 (The hotel manager searches for available services).", null, null, null),
                sp(2, "The hotel manager fills in the service.", "E", "Room service", "Room service"));
        FunctionalProcess searchServices = ServiceTests.fp("t",
                sp(1, "The user fills in the service code.", "E", "Service code", "Service"),
                sp(2, "The system searches for services.", "R", "Service details", "Service"));
        Map<String, FunctionalProcess> b2 = new HashMap<>();
        b2.put("UC-GES-02.1", searchServices);
        IncludedMovements.Report rep2 = IncludedMovements.insert(insertService, b2::get, null, new ArrayList<>());
        eq(0, rep2.absorbedEntries, "incluso come primo passo (FP21): la sua Entry conta");
        eq("E", insertService.subProcesses.get(1).dataMovementType, "Entry del codice servizio inserita");
    }

    static void executeReference() {
        System.out.println("V80Tests G-2: 'executes the main scenario of UC-X' e' un punto di include");
        ScenarioExpander.Expanded e = ScenarioExpander.of(new ArrayList<>(Collections.singletonList(
                new StepRow("6", "Operator", "The user fills in the fiscal code field and executes the main scenario of UC‑GES‑03.2.", "MAIN SCENARIO", true))));
        ScenarioExpander.rewriteExecuteReferences(e);
        eq(2, e.rows.size(), "la frase propria e la riga di include");
        eq("The user fills in the fiscal code field.", e.rows.get(0).text, "resta il passo proprio (Entry del codice fiscale, FP23)");
        eq("UC-GES-03.2", UseCaseChunk.includeTargetOf(e.rows.get(1).text), "riga di include subito dopo");
        eq("6.x1", e.rows.get(1).label, "etichetta derivata dal passo");
    }

    static void restoreIncludeRows() {
        System.out.println("V80Tests: riga di include riscritta in prosa dallo Split (run v7.5, UC-GES-03.4)");
        List<CosmicMicroLoop.Sentence> original = CosmicMicroLoop.parseSentences(
                "1\tHotel manager, Operator\tThe user clicks the \"New customer\" button\n"
                        + "2\tSystem\tThe system shows a form with the following editable fields: surname, name, date of birth.\n"
                        + "3\tHotel manager, Operator\tInclude UC-GES-03.4.1. (Insertion of the new customer details in the persistent storage)\n"
                        + "4\tSystem\tThe system shows a confirmation message.");
        List<CosmicMicroLoop.Sentence> split = CosmicMicroLoop.parseSentences(
                "1.\tThe user clicks the \"New customer\" button.\n"
                        + "2.\tThe system shows a form with the following editable fields: surname, name, date of birth.\n"
                        + "3.\tThe system inserts the new customer details in persistent storage.\n"
                        + "4.\tThe system shows a confirmation message.");
        List<String> notes = new ArrayList<>();
        List<CosmicMicroLoop.Sentence> out = CosmicMicroLoop.restoreIncludeRows(split, original, notes);
        eq(4, out.size(), "nessuna frase aggiunta: la riga riscritta torna riga di include");
        eq("UC-GES-03.4.1", UseCaseChunk.includeTargetOf(out.get(2).text), "passo 3 = riga di include");
        eq(1, notes.size(), "nota di tracciabilita'");
        List<CosmicMicroLoop.Sentence> lost = CosmicMicroLoop.parseSentences("1.\tThe user fills in the fiscal code field.\n2.\tThe system stores the reservation.");
        List<CosmicMicroLoop.Sentence> orig2 = CosmicMicroLoop.parseSentences("6\tOperator\tThe user fills in the fiscal code field.\n"
                + "6.x1\tOperator\tInclude UC-GES-03.2 (executes the main scenario of UC-GES-03.2)\n7\tSystem\tThe system stores the reservation.");
        List<CosmicMicroLoop.Sentence> out2 = CosmicMicroLoop.restoreIncludeRows(lost, orig2, new ArrayList<>());
        eq(3, out2.size(), "riga di include persa: reinserita");
        eq("UC-GES-03.2", UseCaseChunk.includeTargetOf(out2.get(1).text), "dopo la frase corrispondente del testo originale");
        eq("The user fills in the fiscal code field.", out2.get(0).text, "la frase propria non viene sostituita");
    }

    static void actorCells() {
        System.out.println("V80Tests P-7.5.6: attore separato da spazio nelle righe dello Split (righe reali del CSV v7.5)");
        List<String> known = Arrays.asList("System", "Hotel Manager, Operator", "Hotel Manager");
        List<CosmicMicroLoop.Sentence> s = CosmicMicroLoop.parseSentences(
                "9.\tSystem The system shows an error message stating that the provided data are not valid.\n"
                        + "3.\tHotel Manager, Operator The user optionally fills in the filter details and executes the search.\n"
                        + "4.\tSystem timer ticks and requests the system to check.\n"
                        + "5.\tThe system lists the reservations.", known);
        eq("System", s.get(0).actorHint, "UC-PRE-04.4: cella 'System' separata");
        eq("The system shows an error message stating that the provided data are not valid.", s.get(0).text, "testo del passo senza attore");
        eq("Hotel Manager, Operator", s.get(1).actorHint, "UC-PRE-08: cella multipla separata");
        eq("The user optionally fills in the filter details and executes the search.", s.get(1).text, "testo pulito");
        check(s.get(2).actorHint == null && s.get(2).text.startsWith("System timer"),
                "'System timer ticks': dopo la cella nota non inizia una frase con la maiuscola, nessuna separazione");
        check(s.get(3).actorHint == null, "frase normale invariata");
        check(CosmicMicroLoop.splitLeadingActor("Operator The user clicks.", Collections.singletonList("Hotel Manager")) == null,
                "attore non dichiarato: nessuna separazione (mai euristiche sui nomi)");
    }

    static void clock() {
        System.out.println("V80Tests P-7.5.8: nessun Exit verso un orologio (FP24)");
        check(CosmicMicroLoop.isTimeTriggered("At 00:00 every day"), "Entry Condition temporale");
        check(!CosmicMicroLoop.isTimeTriggered("The hotel manager is logged in"), "Entry Condition non temporale");
        FunctionalProcess check = ServiceTests.fp("t",
                sp(1, "The system timer ticks.", "E", "Clock tick", "Clock"),
                sp(2, "The system saves the reservations' IDs.", "W", "Blocked rooms warning", "Blocked rooms warning"),
                sp(3, "No reservations have been found for the search criteria.", "X", "Messages", "Message"));
        check.subProcesses.get(2).functionalUser = "System Timer";
        List<String> notes = new ArrayList<>();
        eq(1, CosmicMicroLoop.dropExitsToClock(check, "At 00:00 every day", Collections.singletonList("System timer"), notes),
                "UC-PRE-03.0: Exit verso System Timer declassato");
        check(check.subProcesses.get(2).dataMovementType == null, "passo senza data movement");
        eq("W", check.subProcesses.get(1).dataMovementType, "Write invariata");
        FunctionalProcess human = ServiceTests.fp("t", sp(1, "The system shows a message.", "X", "Messages", "Message"));
        human.subProcesses.get(0).functionalUser = "Hotel Manager";
        eq(0, CosmicMicroLoop.dropExitsToClock(human, "At 00:00 every day", Collections.singletonList("System timer"), new ArrayList<>()),
                "Exit verso un attore umano: invariato");
        eq(0, CosmicMicroLoop.dropExitsToClock(check, "The user is logged in", Collections.singletonList("Hotel Manager"), new ArrayList<>()),
                "processo non temporale: regola non applicata");
    }

    static void objectCatalog() {
        System.out.println("V80Tests P-7.5.7: catalogo degli oggetti di interesse dal documento");
        ObjectCatalog c = new ObjectCatalog();
        c.scan("For each room, the system searches for the unbooked dates in the Booked rooms file.");
        c.scan("The system looks up the Booked Room File.");
        c.scan("The system looks for the free tables in the Tables File.");
        c.scan("The system saves the changes to the Room Services file.");
        eq(Arrays.asList("Booked room", "Table", "Room service"), c.names(), "archivi nominati, una voce per oggetto (maiuscole e plurali ignorati)");
        eq("Booked room", c.canonical("Booked Rooms"), "grafia canonica");
        eq("Room service", c.canonical("room services details"), "supporto/generico ignorati");
        check(c.canonical("Reservation") == null, "oggetto non nominato come archivio: nessuna voce inventata");
        eq("Booked room", c.archiveIn("For each room, the system checks the unbooked dates in the Booked rooms file."), "archivio nominato nella frase");
    }

    static final Pattern TARGET = Pattern.compile("TARGET SENTENCE \\(line \\d+\\): ([^\\n]*)");

    /** LLM simulato: movimento dedotto dal testo della frase (deterministico). */
    static String stub(String system, String user) {
        Matcher m = TARGET.matcher(user);
        String t = m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
        if (t.contains("fills in the filters")) return CosmicRulesTests.mv("Operator", "E", "Room filters", "Room");
        if (t.contains("search availability")) return CosmicRulesTests.mv("Operator", "E", "Room search criteria", "Room");
        if (t.contains("searches for")) return CosmicRulesTests.mv(null, "R", "Room details", "Room");
        if (t.contains("lists")) return CosmicRulesTests.mv("Operator", "X", "Room details", "Room");
        if (t.contains("reserve rooms")) return CosmicRulesTests.mv("Operator", "E", "Room codes", "Room");
        if (t.contains("stores")) return CosmicRulesTests.mv(null, "W", "Reservation details", "Reservation");
        return CosmicRulesTests.mv(null, null, null, null);
    }

    static void sectionScenario() {
        System.out.println("V80Tests G-4: scenario della sezione 'Book a room' come UN FP sullo use case ospite");
        String doc = "# PRE - Booking\n"
                + "## F-PRE-00: Book a room\n"
                + "ID UC-PRE-01\tBook a room\n"
                + "Primary actor\tOperator\n"
                + "MAIN SCENARIO\n"
                + "1\tOperator\tThe user selects the \"Book a room\" Link\n"
                + "2\tOperator\tThe user fills in the filters.\n"
                + "3\tOperator\tInclude UC-PRE-01 (Search for available rooms)\n"
                + "4\tOperator\tInclude UC-PRE-02 (Reserve rooms)\n"
                + "### F-PRE-01: Search for available rooms\n"
                + "ID UC-PRE-01\tSearch for available rooms\n"
                + "Primary actor\tOperator\n"
                + "Entry Condition\tThe operator is logged in\n"
                + "Extension points\tStep no. 3 - Reserve rooms\n"
                + "MAIN SCENARIO\n"
                + "1\tOperator\tThe user clicks the \"Search Availability\" button.\n"
                + "2\tSystem\tThe system searches for all rooms.\n"
                + "3\tSystem\tThe system lists the available rooms.\n"
                + "### F-PRE-02: Reserve rooms\n"
                + "ID UC-PRE-02\tReserve rooms\n"
                + "Primary actor\tOperator\n"
                + "Entry Condition\tThe main scenario of UC-PRE-01 has been executed successfully\n"
                + "MAIN SCENARIO\n"
                + "1\tOperator\tThe actor clicks the \"Reserve rooms\" relating to the rooms of his interest.\n"
                + "2\tSystem\tThe system stores the reservation.\n"
                + "## F-PRE-07: Reservation management\n"
                + "### F-PRE-06.1: Edit reservation\n"
                + "ID UC-PRE-06.1\tEdit reservation\n"
                + "Primary actor\tOperator\n"
                + "MAIN SCENARIO\n"
                + "1\tOperator\tThe user fills in the filters.\n"
                + "2\tOperator\tInclude UC-PRE-01 (Search for available rooms)\n"
                + "3\tSystem\tThe system stores the reservation.\n";
        UseCaseChunker.ChunkingResult cr = UseCaseChunker.chunk(doc);
        eq(1, cr.sectionScenarios.size(), "uno scenario di sezione");
        if (cr.sectionScenarios.isEmpty()) return;
        eq("UC-PRE-01", cr.sectionScenarios.get(0).declaredId, "la tabella della sezione porta l'id UC-PRE-01");
        UseCaseMeasurer.Hooks hooks = new UseCaseMeasurer.Hooks() {
            @Override public void onStage(UseCaseChunk ch, String st) { }
            @Override public void onSentence(UseCaseChunk ch, int i, int t, String se, String st) { }
            @Override public void onLog(UseCaseChunk ch, String msg) { }
            @Override public void checkCancelled() { }
        };
        UseCaseMeasurer m = new UseCaseMeasurer(cr.chunks, cr.sectionScenarios, V80Tests::stub, part -> new String[]{part, part}, hooks, 1_000_000);
        try {
            UseCaseMeasurer.Outcome search = m.measure("UC-PRE-01");
            UseCaseMeasurer.Outcome reserve = m.measure("UC-PRE-02");
            UseCaseMeasurer.Outcome edit = m.measure("UC-PRE-06.1");
            eq(UseCaseMeasurer.Role.CONCRETE, search.role, "Search for available rooms ospita lo scenario (associato all'attore, R15)");
            eq("F-PRE-00", search.hostedSectionId, "scenario ospitato = sezione F-PRE-00");
            eq(UseCaseMeasurer.Role.FRAGMENT, reserve.role, "Reserve rooms: nessun FP proprio (non esiste nel ground truth)");
            eq(1, search.functionalProcesses.size(), "un solo FP");
            FunctionalProcess book = search.functionalProcesses.get(0);
            eq("Book a room", book.fpName, "nome del processo = nome della sezione");
            eq("The user selects the \"Book a room\" Link", book.triggeringEvent, "triggering event del flusso completo (FP23)");
            int e = 0, r = 0, x = 0, w = 0;
            for (SubProcess s : book.subProcesses) {
                if ("E".equals(s.dataMovementType)) e++;
                if ("R".equals(s.dataMovementType)) r++;
                if ("X".equals(s.dataMovementType)) x++;
                if ("W".equals(s.dataMovementType)) w++;
            }
            eq(2, e, "Entry: filtri (la ricerca e' lo stesso scambio) + scelta delle camere di Reserve rooms");
            eq(1, r, "Read della ricerca inserita");
            eq(1, x, "Exit della ricerca inserita");
            eq(1, w, "Write di Reserve rooms inserita");
            int editMovements = 0;
            for (SubProcess s : edit.functionalProcesses.get(0).subProcesses) if (s.dataMovementType != null) editMovements++;
            eq(4, editMovements, "Edit reservation riceve SOLO i passi propri di UC-PRE-01 (E filtri, R, X) + la sua Write: mai l'FP della sezione");
            String json = CosmicModelSerializer.toJson(new CosmicJsonModel(), cr.chunks, cr.sectionScenarios);
            List<UseCaseChunk.SectionScenario> back = CosmicModelSerializer.sectionScenariosFromJson(json);
            check(back.size() == 1 && "F-PRE-00".equals(back.get(0).chunk.id) && "UC-PRE-01".equals(back.get(0).declaredId),
                    "scenario della sezione salvato e riletto dal sidecar (Rimisura da VP)");
        } catch (Exception ex) {
            check(false, "scenario di sezione senza eccezioni: " + ex);
        }
    }
}
