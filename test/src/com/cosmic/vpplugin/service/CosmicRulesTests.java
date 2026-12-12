package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.MovementDeduper;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.model.CosmicJsonModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.cosmic.vpplugin.TestSupport.check;
import static com.cosmic.vpplugin.TestSupport.eq;

/**
 * v7.4 - Regole COSMIC della Fase 3: id con trattini tipografici, richiami Caso B citati fra parentesi, use case contenitore, triggering event
 * mai su un richiamo, deduplica per data group, regola di formato in testa ai prompt.
 */
public final class CosmicRulesTests {

    private CosmicRulesTests() { }

    static StepRow main(String label, String actor, String text) {
        return new StepRow(label, actor, text, "MAIN SCENARIO", true);
    }

    static SubProcess sp(int step, String text, String type, String dg, String ooi) {
        return ServiceTests.sp(step, text, type, dg, ooi);
    }

    public static void run() {
        System.out.println("CosmicRulesTests: richiami di use case inclusi (Caso B)");
        // il documento Albergate usa il trattino non separabile U+2011 negli id
        String nb = "Include UC‑GES‑03.4.1 (Since no customers have been found, the user inserts the new customer details).";
        eq("UC-GES-03.4.1", UseCaseChunk.includeTargetOf(nb), "riga di include con trattini U+2011 riconosciuta");
        eq("UC-GES-02.1", UseCaseChunk.includeTargetOf("Include UC–GES–02.1 (Search services)"), "trattino en-dash riconosciuto");
        check(UseCaseChunk.includeTargetOf("The system includes the totals in the bill.") == null, "frase normale non e' un include");
        eq("UC-GES-03.2", ScenarioExpander.executesTargetOf("The user fills in the fiscal code and executes the main scenario of UC‑GES‑03.2."),
                "richiamo 'executes UC' con trattini U+2011 riconosciuto");

        ScenarioExpander.Expanded e = ScenarioExpander.of(Arrays.asList(
                main("1", "Hotel manager", "The hotel manager searches for available services (UC‑GES‑02.1)."),
                main("2", "Hotel manager", "The hotel manager fills in the service of his interest (see UC-GES-09)."),
                main("3", "System", "The system saves the room service.")));
        Set<String> caseB = new HashSet<>(Collections.singletonList(ScenarioExpander.normalizeId("UC-GES-02.1")));
        List<String> notes = ScenarioExpander.rewriteIncludedReferences(e, caseB);
        eq("UC-GES-02.1", UseCaseChunk.includeTargetOf(e.rows.get(0).text), "frase che cita (UC-GES-02.1) incluso autonomo -> riga di include");
        check(UseCaseChunk.includeTargetOf(e.rows.get(1).text) == null, "id fra parentesi NON incluso: la frase resta da misurare");
        eq(1, notes.size(), "una nota di tracciabilita' per la riga riscritta");
        eq("1", e.rows.get(0).label, "etichetta del passo conservata");

        System.out.println("CosmicRulesTests: triggering event mai su un richiamo");
        List<StepRow> rows = Arrays.asList(
                main("1", "Hotel manager", "Include UC-GES-02.1 (The hotel manager searches for available services)."),
                main("2", "Hotel manager", "The hotel manager fills in the service of his or her interest."),
                main("3", "System", "The system saves the changes."));
        eq("2", FpSegmenter.triggerRow(rows, 0, rows.size()).label, "UC-GES-05.2: l'evento e' il primo passo che non e' un include");
        eq("1", FpSegmenter.triggerRow(rows.subList(0, 1), 0, 1).label, "senza alternative resta la riga del confine");

        System.out.println("CosmicRulesTests v8.0 (G-6): deduplica solo dei messaggi e delle Entry consecutive della stessa form");
        MovementDeduper.Mode saved = MovementDeduper.mode;
        try {
            MovementDeduper.mode = MovementDeduper.Mode.MESSAGES_AND_FORM_ENTRIES;
            MovementDeduper d = new MovementDeduper();
            check(!d.isDuplicate("E", sp(1, "id", "E", "Room ID", "Room")), "Entry dell'identificativo contato");
            check(!d.isDuplicate("X", sp(3, "show", "X", "Room details", "Room")), "Exit dei dettagli");
            check(!d.isDuplicate("W", sp(4, "remove", "W", "Booked rooms", "Booked room")), "Write di cancellazione");
            check(!d.isDuplicate("W", sp(5, "store", "W", "Booked rooms", "Booked room")),
                    "seconda Write sullo stesso oggetto (memorizzazione dopo la cancellazione, FP29): CONTATA");
            check(!d.isDuplicate("X", sp(6, "again", "X", "Room detail", "Room")), "Exit ripetuto in un altro passo: contato (FP23 conta due Exit Room)");
            check(!d.isDuplicate("E", sp(7, "filters", "E", "Reservation filters", "Reservation")), "Entry dei filtri");
            check(d.isDuplicate("E", sp(8, "children", "E", "Number of children", "Reservation")),
                    "Entry consecutive sullo stesso oggetto (stessa form, nessun movimento in mezzo) = un solo Entry");
            MovementDeduper.mode = MovementDeduper.Mode.FULL;
            MovementDeduper full = new MovementDeduper();
            full.isDuplicate("W", sp(1, "remove", "W", "Booked rooms", "Booked room"));
            check(full.isDuplicate("W", sp(2, "store", "W", "Booked rooms", "Booked room")), "variante v7.5 (FULL): la seconda Write era azzerata");
        } finally {
            MovementDeduper.mode = saved;
        }
        eq(MovementDeduper.Mode.MESSAGES_AND_FORM_ENTRIES, MovementDeduper.mode, "modalita' adottata dalla v8.0: messaggi + Entry consecutive della form");

        endToEnd();

        System.out.println("CosmicRulesTests: regola di formato in testa ai prompt di sistema");
        String split = CosmicPrompts.withFormatRule(CosmicPrompts.SYSTEM_SPLIT_UC);
        check(split.startsWith("OUTPUT FORMAT"), "Split: regola di formato in testa");
        check(split.endsWith(CosmicPrompts.SYSTEM_SPLIT_UC), "Split: prompt di CosMet identico dopo la regola");
        eq(split, CosmicPrompts.withFormatRule(split), "regola non duplicata se gia' presente");
        check(CosmicPrompts.systemMicroMeasure().contains("SEARCH CRITERIA"), "prompt di misura: regola dei criteri di ricerca (data group multi-campo)");

        v75();
    }

    /** v7.5 - casi emersi dal run reale v7.4 (riferimenti/ALBERGATE-UC-cosmic_dettaglio.csv). */
    static void v75() {
        System.out.println("CosmicRulesTests v7.5: righe dello Split con il numero del passo incollato all'attore");
        // UC-PRE-04.4 (CSV righe 340/345): "5.System\t..." e "11.System\t..." non erano riconosciute e finivano accodate al passo prima
        String split = "4.\tThe hotel manager submits the form.\n"
                + "5.System\tThe system checks that all the field values are not null.\n"
                + "10.\tThe system calculates the new ID.\n"
                + "11.System\tThe system records the new agency details.\n"
                + "12.\tThe system shows a confirmation message.";
        List<CosmicMicroLoop.Sentence> s = CosmicMicroLoop.parseSentences(split);
        eq(5, s.size(), "UC-PRE-04.4: 5 righe numerate = 5 frasi (nessuna fusione)");
        eq("The system records the new agency details.", s.get(3).text, "la Write 'records the new agency details' e' una frase propria");
        eq("System", s.get(3).actorHint, "attore incollato al numero riconosciuto");
        eq("11", s.get(3).label, "etichetta del passo conservata");
        // stessa fusione sulla STESSA riga fisica (UC-SOG-07, CSV riga 629)
        List<CosmicMicroLoop.Sentence> s2 = CosmicMicroLoop.parseSentences(
                "4.\tThe system shows a confirmation message 5.System\tThe system shows an error message.");
        eq(2, s2.size(), "UC-SOG-07: due passi sulla stessa riga -> due frasi");
        eq("The system shows a confirmation message", s2.get(0).text, "prima frase senza il passo successivo");
        eq("The system shows an error message.", s2.get(1).text, "secondo passo separato");
        // nessuna divisione spuria: numeri dentro una frase normale (senza TAB di colonna)
        eq(1, CosmicMicroLoop.parseSentences("3.\tThe user books 2. Single rooms for 3 nights.").size(), "numero nella frase: nessuna divisione");
        eq(2, CosmicMicroLoop.parseSentences("1.\tUser\tThe user clicks.\n2.\tSystem\tThe system reads the room.").size(),
                "righe tabellari standard invariate");

        System.out.println("CosmicRulesTests v7.5: nomi del dominio, non del supporto di memorizzazione");
        eq("Blocked Rooms Warning", CosmicMicroLoop.withoutStorageMedium("Blocked Rooms Warnings file", true), "UC-PRE-03.0: OOI senza 'file'");
        eq("Blocked Rooms Warnings", CosmicMicroLoop.withoutStorageMedium("Blocked Rooms Warnings file", false), "UC-PRE-03.0: data group senza 'file'");
        eq("Room Services", CosmicMicroLoop.withoutStorageMedium("Room Services file", false), "UC-GES-05.2: data group senza 'file'");
        check(CosmicMicroLoop.withoutStorageMedium("Table details", true) == null, "'Table' (ristorante) e' dominio: invariato");
        check(CosmicMicroLoop.withoutStorageMedium("File", true) == null, "nome fatto solo dal supporto: nessuna correzione");

        System.out.println("CosmicRulesTests v7.5: SEARCH CRITERIA deterministica");
        check(CosmicMicroLoop.isSearchRequestWithoutCriteria("The user clicks the “Search Availability” button.", "Available rooms"),
                "UC-PRE-01: Entry 'Available rooms' sul click di ricerca -> criteri di ricerca");
        check(!CosmicMicroLoop.isSearchRequestWithoutCriteria("The user optionally fills in the room code to filter the results.", "Room code"),
                "ground truth (Search for rooms): il campo-filtro compilato resta 'Room code'");
        check(!CosmicMicroLoop.isSearchRequestWithoutCriteria(
                        "The user optionally fills in the menu category description to filter the results and executes the search.", "Menu category description"),
                "UC-RIS-02.1: inserimento del filtro, invariato");
        check(!CosmicMicroLoop.isSearchRequestWithoutCriteria("The user selects the room of his interest and executes the search.", "Room code"),
                "UC-SOG-01.1: data group che e' gia' un codice, invariato");
        check(!CosmicMicroLoop.isSearchRequestWithoutCriteria("The user selects the customer from the search results.", "Customer details"),
                "scelta fra i risultati: non e' la richiesta di ricerca");

        System.out.println("CosmicRulesTests v7.5: Exit senza sorgente prima dell'Entry che avvia il processo");
        FunctionalProcess checkIn = ServiceTests.fp("The user selects the sub-option check-in",
                sp(1, "The user selects the sub-option “check-in”.", null, null, null),
                sp(2, "The system displays a form containing the reservation details.", "X", "Reservation details", "Reservation"),
                sp(3, "The user selects the room of his interest and executes the search.", "E", "Room code", "Room"),
                sp(4, "The system searches for the room guests.", "R", "Guest details", "Guest"),
                sp(5, "The system lists the guests in the selected room.", "X", "Guest details", "Guest"),
                sp(6, "The system shows an error message", "X", "Messages", "Message"));
        List<String> n = new ArrayList<>();
        eq(1, CosmicMicroLoop.dropUnsourcedExits(checkIn, n), "UC-SOG-01.1: un Exit declassato");
        check(checkIn.subProcesses.get(1).dataMovementType == null, "passo 2 (form con i dettagli gia' mostrati dal base) senza movimento");
        eq("X", checkIn.subProcesses.get(4).dataMovementType, "Exit dopo l'Entry invariato");
        eq(1, n.size(), "nota di tracciabilita'");
        int cfp = 0;
        for (int c : new CosmicCalculator().cfpPerSubProcess(checkIn)) cfp += c;
        eq(4, cfp, "UC-SOG-01.1: 5 -> 4 CFP (E, R, X, X messaggio)");

        FunctionalProcess placeOrder = ServiceTests.fp("The waiter clicks the New order button",
                sp(1, "The waiter clicks the \"New order\" button", null, null, null),
                sp(2, "The system looks for the free tables in the Tables file.", "R", "Table details", "Table"),
                sp(3, "The system displays the list of the free tables.", "X", "Table details", "Table"),
                sp(4, "The waiter selects the table of his interest from the list.", "E", "Table number", "Table"));
        eq(0, CosmicMicroLoop.dropUnsourcedExits(placeOrder, new ArrayList<String>()), "UC-RIS-01.3: Exit preceduto da una Read, invariato");
        FunctionalProcess noEntry = ServiceTests.fp("t",
                sp(1, "The user clicks the View button for the given order", null, null, null),
                sp(2, "The system displays the order details.", "X", "Order details", "Order"));
        eq(0, CosmicMicroLoop.dropUnsourcedExits(noEntry, new ArrayList<String>()), "processo senza Entry: decide repairMissingEntry, invariato");
    }

    // ------------------------------------------------------------------ misura end-to-end con LLM simulato

    private static final Pattern TARGET = Pattern.compile("TARGET SENTENCE \\(line \\d+\\): ([^\\n]*)");

    /** LLM simulato e deterministico: un solo processo per use case; un movimento dedotto dal verbo della frase. */
    static String stubLlm(String system, String user) {
        if (system.contains("TRIGGERING EVENTS")) return "{\"processes\": [{\"triggeringStep\": \"1\", \"triggeringEvent\": \"start\"}]}";
        Matcher m = TARGET.matcher(user);
        String t = m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
        if (t.startsWith("include")) return mv(null, null, null, null);
        if (t.contains("message")) return mv("Operator", "X", "Messages", "Message");
        if (t.contains("fills in the fiscal code")) return mv("Operator", "E", "Fiscal code", "Customer");
        if (t.contains("fills in the customer")) return mv("Operator", "E", "Customer details", "Customer");
        if (t.contains("fills in the room")) return mv("Operator", "E", "Room search criteria", "Room");
        if (t.contains("reads the customer")) return mv(null, "R", "Customer details", "Customer");
        if (t.contains("inserts the new customer") || t.contains("stores the customer")) return mv(null, "W", "Customer details", "Customer");
        if (t.contains("stores the reservation")) return mv(null, "W", "Reservation details", "Reservation");
        if (t.contains("lists the available rooms")) return mv("Operator", "X", "Room details", "Room");
        return mv(null, null, null, null);
    }

    static String mv(String fu, String t, String dg, String ooi) {
        return "{\"functionalUser\": " + q(fu) + ", \"dataMovementType\": " + q(t) + ", \"dataGroup\": " + q(dg) + ", \"objectOfInterest\": " + q(ooi) + "}";
    }

    static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    static UseCaseChunk uc(int i, String id, String name, List<String> includes, UseCaseChunk.Meta meta, String... rows) {
        List<String> lines = new ArrayList<>();
        lines.add("MAIN SCENARIO");
        lines.addAll(Arrays.asList(rows));
        return UseCaseChunk.restore(i, id, name, null, "Test", "F-T-01", "Test area", Collections.singletonList("Operator"), includes,
                Collections.<String>emptyList(), Collections.<UseCaseChunk.ExtendRef>emptyList(), lines, meta);
    }

    static void endToEnd() {
        System.out.println("CosmicRulesTests: misura end-to-end v8.0 (inclusi riusati e inseriti, frammento, astratto, nessun CFP:0)");
        String nb = "\u2011";   // trattino non separabile del documento Albergate
        List<UseCaseChunk> chunks = Arrays.asList(
                uc(1, "UC-T-01", "Insert a new customer", Collections.singletonList("UC-T-01.1"), UseCaseChunk.Meta.EMPTY,
                        "1\tOperator\tThe user clicks the \"New customer\" button.",
                        "2\tSystem\tThe system shows a form with the editable fields.",
                        "3\tSystem\tThe system inserts the new customer details into persistent storage (UC" + nb + "T" + nb + "01.1).",
                        "4\tSystem\tThe system shows a confirmation message."),
                uc(2, "UC-T-01.1", "Create a new customer", Collections.<String>emptyList(), UseCaseChunk.Meta.EMPTY,
                        "1\tOperator\tThe user fills in the customer details.",
                        "2\tSystem\tThe system stores the customer details.",
                        "3\tSystem\tThe system shows a confirmation message."),
                uc(3, "UC-T-02", "Book a room", Arrays.asList("UC-T-02.1", "UC-T-01.1"), UseCaseChunk.Meta.EMPTY,
                        "1\tOperator\tInclude UC" + nb + "T" + nb + "01.1 (the user first registers the customer).",
                        "2\tOperator\tThe user fills in the room filters.",
                        "3\tSystem\tThe system lists the available rooms.",
                        "4\tOperator\tInclude UC" + nb + "T" + nb + "02.1 (Select customer).",
                        "5\tSystem\tThe system stores the reservation.",
                        "6\tSystem\tThe system shows a confirmation message."),
                uc(4, "UC-T-02.1", "Select customer", Collections.<String>emptyList(),
                        new UseCaseChunk.Meta(null, "The user is executing the main scenario of UC-T-02.", Collections.<String>emptyList(), false),
                        "1\tOperator\tThe user fills in the fiscal code.",
                        "2\tSystem\tThe system reads the customer details."),
                uc(5, "UC-T-03", "Manage customers (abstract)", Collections.<String>emptyList(),
                        new UseCaseChunk.Meta(null, null, Collections.<String>emptyList(), true),
                        "1\tOperator\tThe user fills in the customer details.",
                        "2\tSystem\tThe system stores the customer details."));
        UseCaseMeasurer.Hooks hooks = new UseCaseMeasurer.Hooks() {
            @Override public void onStage(UseCaseChunk c, String st) { }
            @Override public void onSentence(UseCaseChunk c, int i, int t, String se, String st) { }
            @Override public void onLog(UseCaseChunk c, String msg) { }
            @Override public void checkCancelled() { }
        };
        UseCaseMeasurer m = new UseCaseMeasurer(chunks, CosmicRulesTests::stubLlm, part -> new String[]{part, part}, hooks, 1_000_000);
        try {
            UseCaseMeasurer.Outcome frag = m.measure("UC-T-02.1");
            UseCaseMeasurer.Outcome book = m.measure("UC-T-02");
            UseCaseMeasurer.Outcome insert = m.measure("UC-T-01");
            UseCaseMeasurer.Outcome create = m.measure("UC-T-01.1");
            UseCaseMeasurer.Outcome abs = m.measure("UC-T-03");

            eq(UseCaseMeasurer.Role.FRAGMENT, frag.role, "frammento riconosciuto dall'Entry Condition (si esegue dentro UC-T-02)");
            eq(UseCaseMeasurer.Role.FRAGMENT, create.role,
                    "v8.0: Create a new customer, incluso da use case dello stesso package e non punto d'ingresso: nessun FP proprio");
            check(create.body != null && create.functionalProcesses.isEmpty(), "v8.0: misurato una volta (corpo in cache), nessun FP proprio");
            eq(UseCaseMeasurer.Role.ABSTRACT, abs.role, "use case astratto non misurato");
            check(abs.functionalProcesses.isEmpty(), "astratto: nessun processo funzionale");
            eq(1, book.functionalProcesses.size(), "v8.0 (G-1): uno use case = un processo funzionale");

            int fiscal = 0, customerWrites = 0, includeMovements = 0;
            for (FunctionalProcess fp : book.functionalProcesses) {
                check(fp.triggeringEvent == null || UseCaseChunk.includeTargetOf(fp.triggeringEvent) == null,
                        "Book a room: triggering event non e' un richiamo (" + fp.triggeringEvent + ")");
                for (SubProcess s : fp.subProcesses) {
                    if ("Fiscal code".equals(s.dataGroup) && "E".equals(s.dataMovementType)) fiscal++;
                    if ("Customer details".equals(s.dataGroup) && "W".equals(s.dataMovementType)) customerWrites++;
                    if (UseCaseChunk.includeTargetOf(s.description) != null && s.dataMovementType != null) includeMovements++;
                }
            }
            eq(1, fiscal, "v8.0: l'Entry del frammento incluso e' inserito nel chiamante");
            eq(1, customerWrites, "v8.0 (G-2): la Write dell'incluso Create a new customer CONTA nel chiamante");
            eq(0, includeMovements, "nessuna riga di include riceve un data movement proprio");

            // calcolatore: ogni FP con il minimo COSMIC, nessun CFP:0, inclusi contati nei chiamanti
            CosmicJsonModel model = new CosmicJsonModel();
            CosmicJsonModel.FunctionalArea area = model.findOrCreateArea("F-T-01", "Test area", "Test");
            for (UseCaseMeasurer.Outcome o : Arrays.asList(insert, create, book, frag, abs)) {
                CosmicJsonModel.UseCase u = new CosmicJsonModel.UseCase();
                u.id = o.chunk.id;
                u.name = o.chunk.name;
                u.includesIds = new ArrayList<>(o.chunk.includedIds);
                u.abstractUc = o.role == UseCaseMeasurer.Role.ABSTRACT;
                u.fragment = o.role == UseCaseMeasurer.Role.FRAGMENT;
                if (o.role == UseCaseMeasurer.Role.CONCRETE) u.functionalProcesses = new ArrayList<>(o.functionalProcesses);
                area.addUseCase(u);
            }
            CosmicCalculator calc = new CosmicCalculator();
            CosmicCalculator.CosmicReport rep = calc.compute(model);
            calc.applyViolationFlags(model, rep);
            eq(3, rep.findUseCase("UC-T-01").totalCfp, "v8.0: Insert a new customer = passi propri + Create a new customer inserito (E + W + X)");
            check(area.useCases().get(0).violation == null, "Insert a new customer: nessuna <<Violation>> (non e' piu' un contenitore)");
            check(!rep.findUseCase("UC-T-01.1").measurable, "Create a new customer: nessun CFP proprio (raggiungibile solo tramite include)");
            String json = String.valueOf(rep.toMap());
            check(!json.contains("totalCfp=0"), "nessun totalCfp 0 nel report serializzato");
            for (CosmicCalculator.UseCaseReport r : rep.allUseCases()) {
                if (r.measurable) {
                    for (CosmicCalculator.FunctionalProcessReport f : r.functionalProcesses) {
                        check(f.entryCount >= 1 && (f.exitCount + f.writeCount) >= 1, r.id + " FP" + (r.functionalProcesses.indexOf(f) + 1) + ": minimo E + (X|W)");
                    }
                }
            }
        } catch (Exception ex) {
            check(false, "misura end-to-end senza eccezioni: " + ex);
        }
    }
}
