package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.document.UseCaseChunk.StepRow;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import static com.cosmic.vpplugin.TestSupport.check;
import static com.cosmic.vpplugin.TestSupport.eq;

/** v7.3 - StepAnalyzer, FpSegmenter, FpNormalizer, CosmicMicroLoop, FunctionalUserResolver. */
public final class ServiceTests {

    static SubProcess sp(int step, String text, String type, String dg, String ooi) {
        SubProcess s = new SubProcess();
        s.step = step;
        s.description = text;
        s.dataMovementType = type;
        s.dataGroup = dg;
        s.objectOfInterest = ooi;
        return s;
    }

    static FunctionalProcess fp(String trigger, SubProcess... subs) {
        FunctionalProcess f = new FunctionalProcess();
        f.triggeringEvent = trigger;
        f.subProcesses = new ArrayList<>(Arrays.asList(subs));
        return f;
    }

    static StepRow row(String label, String actor, String text) {
        return new StepRow(label, actor, text, "MAIN SCENARIO", true);
    }

    public static void run() {
        System.out.println("StepAnalyzerTest");
        check(StepAnalyzer.isControlButton("The hotel manager clicks the \"Continue\" button."), "\"Continue\" button = controllo");
        check(StepAnalyzer.isControlButton("The user presses Back"), "presses Back = controllo");
        check(StepAnalyzer.isControl("The hotel manager clicks the 'Continue' button."), "isControl include i pulsanti di controllo");
        check(!StepAnalyzer.isControlButton("The user clicks the \"Cancel\" button for the given reservation ID"),
                "\"Cancel\" PER UNA PRENOTAZIONE identifica l'elemento: non e' controllo");
        check(!StepAnalyzer.isControlButton("The actor clicks the \"Reserve rooms\" relating to the rooms of his interest."),
                "click di dominio: non e' controllo");
        check(StepAnalyzer.isSelection("The user selects a new room code for the customer and clicks the \"search services\" button."),
                "scelta di un codice dall'elenco");
        check(StepAnalyzer.isSelection("The user presses \"Reservation\" relating to the reservation details of his interest."),
                "press 'relating to' = scelta di un elemento");
        check(!StepAnalyzer.isSelection("The user optionally enters the requestable services for the new room"),
                "inserimento di un nuovo insieme di dati: non e' una scelta");

        System.out.println("FpSegmenterTest (Room change)");
        List<StepRow> rc = Arrays.asList(
                row("1", "Hotel manager", "The user clicks the \"Change room\" link for the given customer"),
                row("2", "System", "The system searches for all rooms of the given type to accommodate the number of guests."),
                row("3", "System", "For each room, the system checks if it is in the Commission file or in the Booked Room file."),
                row("4", "System", "The system lists the available rooms."),
                row("5", "Hotel manager", "The user selects a new room code for the customer and clicks the \"search services\" button."),
                row("6", "System", "The system searches for the assigned services of the new room."),
                row("7", "System", "The system shows the selected room details and lists the requested services for the old customer's room."),
                row("8", "Hotel manager", "The user optionally enters the requestable services for the new room"),
                row("9", "System", "The system changes the currently occupied room code and updates the booked rooms."),
                row("10", "System", "The system shows a confirmation message."));
        check(FpSegmenter.selectsFromJustShownList(rc, 0, 4), "passo 5 (scelta dall'elenco del passo 4) NON avvia un nuovo FP");
        check(!FpSegmenter.selectsFromJustShownList(rc, 0, 7), "passo 8 (nuovi dati) puo' avviare un nuovo FP");
        FpSegmenter seg = new FpSegmenter((s, u) -> "{\"processes\": [{\"triggeringStep\": \"1\"}, {\"triggeringStep\": \"5\"}, {\"triggeringStep\": \"8\"}]}",
                new CosmicMicroLoop.Observer() {
                    @Override public void onSentence(int i, int t, String s) { }
                    @Override public void onLog(String m) { }
                    @Override public void checkCancelled() { }
                });
        try {
            List<FpSegmenter.Segment> segs = seg.segment("Room change", rc);
            eq(2, segs.size(), "LLM propone 1,5,8 -> Java tiene 2 FP (1, 8)");
        } catch (InterruptedException e) {
            check(false, "segment interrotto");
        }

        System.out.println("FpNormalizerTest");
        FunctionalProcess spurious = fp("The user fills in the customer details",
                sp(1, "The user fills in the customer details", "E", "Customer details", "Customer"),
                sp(2, "The system shows an error message stating that the data are not valid", "X", "Messages", "Message"));
        FunctionalProcess main = fp("The user presses Save",
                sp(3, "The user presses Save", null, null, null),
                sp(4, "The system stores the customer", "W", "Customer details", "Customer"),
                sp(5, "The system shows a confirmation message", "X", "Messages", "Message"));
        check(FpNormalizer.isMessageOnly(spurious), "E + X(Messages) senza R/W = spurio");
        check(!FpNormalizer.isMessageOnly(main), "processo con Write non e' spurio");
        List<String> notes = new ArrayList<>();
        List<FunctionalProcess> merged = FpNormalizer.mergeIncomplete(new ArrayList<>(Arrays.asList(spurious, main)), notes, new HashSet<>());
        eq(1, merged.size(), "lo spurio si fonde col submit principale");
        eq(5, merged.get(0).subProcesses.size(), "tutte le righe conservate");
        FunctionalProcess alone = fp("t", sp(1, "The user enters the code", "E", "Room code", "Room"),
                sp(2, "The system shows an error message", "X", "Messages", "Message"));
        eq(1, FpNormalizer.mergeIncomplete(new ArrayList<>(Collections.singletonList(alone)), new ArrayList<>(), new HashSet<>()).size(),
                "uno spurio senza successore resta (niente da fondere)");

        System.out.println("CosmicMicroLoopTest");
        check(CosmicMicroLoop.isUiName("Search Availability button"), "\"Search Availability button\" e' un widget");
        check(CosmicMicroLoop.isUiName("Cancel"), "\"Cancel\" e' un'etichetta di controllo");
        check(!CosmicMicroLoop.isUiName("Room details"), "\"Room details\" e' un data group del dominio");
        check(!CosmicMicroLoop.isUiName("Menu category details"), "\"Menu category\" (ristorante) e' dominio, non un menu dell'interfaccia");
        check(!CosmicMicroLoop.isUiName("Room key"), "\"Room key\" e' dominio");
        check(CosmicMicroLoop.isUiName("Reservations menu item"), "\"menu item\" e' interfaccia");
        eq("Room", CosmicMicroLoop.ooiFromDataGroup("Room details"), "OOI da 'Room details'");
        eq("Booked Room", CosmicMicroLoop.ooiFromDataGroup("Booked Rooms"), "OOI da 'Booked Rooms'");
        eq("Reservation", CosmicMicroLoop.identifiedObject("The user clicks the \"Cancel\" button for the given reservation ID"),
                "oggetto identificato dal complemento");
        eq("Room", CosmicMicroLoop.identifiedObject("The actor clicks the \"Reserve rooms\" relating to the rooms of his interest."),
                "'relating to the rooms of his interest' -> Room");

        FunctionalProcess noEntry = fp("The user fills in the room code",
                sp(1, "The user optionally fills in the room code to filter the results and executes the search", null, null, null),
                sp(2, "The system searches for rooms that meet the search criteria", "R", "Room details", "Room"),
                sp(3, "The system displays the list of rooms", "X", "Room details", "Room"));
        List<String> n2 = new ArrayList<>();
        check(CosmicMicroLoop.repairMissingEntry(noEntry, new HashSet<>(), n2), "Entry ricostruito: dati inseriti + Read di dominio dopo");
        eq("E", noEntry.subProcesses.get(0).dataMovementType, "passo 1 promosso a Entry");
        eq("Room", noEntry.subProcesses.get(0).objectOfInterest, "OOI preso dal movimento di dominio");

        FunctionalProcess control = fp("t",
                sp(1, "The hotel manager clicks the \"Continue\" button.", null, null, null),
                sp(2, "The system searches for rooms", "R", "Room details", "Room"));
        check(!CosmicMicroLoop.repairMissingEntry(control, new HashSet<>(), new ArrayList<>()), "Continue non diventa mai Entry");

        FunctionalProcess opener = fp("t",
                sp(1, "The user clicks the \"New customer\" button", null, null, null),
                sp(2, "The system shows a blank form with editable fields", null, null, null),
                sp(3, "The system shows a confirmation message", "X", "Messages", "Message"));
        check(!CosmicMicroLoop.repairMissingEntry(opener, new HashSet<>(), new ArrayList<>()),
                "apertura di una form vuota + solo messaggi: nessun Entry inventato");

        System.out.println("FunctionalUserResolverTest");
        FunctionalUserResolver fur = new FunctionalUserResolver(Arrays.asList("Hotel manager", "Operator"));
        eq("Hotel Manager", fur.resolve("the user", null, true), "'the user' sull'Entry -> attore primario in Title Case");
        eq("Hotel Manager", fur.resolve(null, null, FunctionalUserResolver.crossesBoundary("X")), "Exit senza FU -> attore primario");
        eq("Operator", fur.resolve("operator", null, true), "grafia dell'attore noto");
        eq("System Timer", fur.resolve("system timer", null, true), "nome non noto -> Title Case");
        eq(null, fur.resolve("the actor", null, false), "Read/Write: nessun FU");
    }
}
