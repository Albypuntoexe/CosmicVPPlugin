package com.cosmic.vpplugin.document;

import java.util.Arrays;
import java.util.Collections;

import static com.cosmic.vpplugin.TestSupport.check;

/** v7.3 - Generalizzazioni fra attori solo da dichiarazioni ESPLICITE; attori dichiarati per sezione. */
public final class ActorCatalogTest {

    private static boolean hasEdge(ActorCatalog c, String child, String parent) {
        for (String[] e : c.edges()) {
            if (e[0].equalsIgnoreCase(child) && e[1].equalsIgnoreCase(parent)) return true;
        }
        return false;
    }

    private static ActorCatalog albergate() {
        ActorCatalog c = new ActorCatalog();
        c.noteCell("Operator (Hotel operator or Agency operator)");
        c.noteCell("Hotel manager, Waiter");
        c.noteCell("System timer");
        return c;
    }

    public static void run() {
        System.out.println("ActorCatalogTest");
        check(!ActorCatalog.INFER_FROM_NAMES, "INFER_FROM_NAMES = false");

        ActorCatalog c = albergate();
        check(hasEdge(c, "Hotel Operator", "Operator") && hasEdge(c, "Agency Operator", "Operator"),
                "parentesi esplicita nella cella: Hotel/Agency Operator -> Operator");
        check(!hasEdge(c, "Hotel Manager", "Operator"), "nessuna gerarchia dedotta dai nomi");

        c = albergate();
        int n = c.scanDeclarations(Collections.singletonList("Restaurant User generalizes Hotel Manager and Waiter."));
        check(n == 2 && hasEdge(c, "Hotel Manager", "Restaurant User") && hasEdge(c, "Waiter", "Restaurant User"),
                "frase introduttiva 'X generalizes A and B' -> 2 generalizzazioni");

        c = albergate();
        c.scanDeclarations(Collections.singletonList("Hotel manager and Waiter are specializations of Restaurant user."));
        check(hasEdge(c, "Waiter", "Restaurant User"), "frase 'A and B are specializations of X'");

        c = albergate();
        c.scanDeclarations(Collections.singletonList("The Cook is a specialization of Waiter."));
        check(!hasEdge(c, "Cook", "Waiter"), "sottotipo non noto come attore: frase ignorata");

        c = albergate();
        c.scanDeclarations(Collections.singletonList("A waiter is a hotel manager on duty in the restaurant."));
        check(c.edges().size() == 2, "forma debole 'A is a B' fuori dalla sezione Actors: ignorata");

        c = albergate();
        c.scanDeclarations(Arrays.asList("Actor\tSpecialization of", "Waiter\tRestaurant User", "Hotel manager\tRestaurant User"));
        check(hasEdge(c, "Waiter", "Restaurant User") && hasEdge(c, "Hotel Manager", "Restaurant User"),
                "tabella attori con colonna 'Specialization of'");

        c = albergate();
        c.scanDeclarations(Arrays.asList("Field\tValue", "Waiter\tRestaurant User"));
        check(!hasEdge(c, "Waiter", "Restaurant User"), "tabella qualsiasi (senza colonna di gerarchia): ignorata");

        c = albergate();
        c.declareScopeActors("F-PRE-00", "Book a room", "Operator (Hotel operator or Agency operator)");
        check(c.scopeInvolves("F-PRE-00", null, "Hotel Operator"), "la sezione F-PRE-00 dichiara Hotel Operator");
        check(c.scopeInvolves(null, "Book a room", "agency operator"), "ricerca per nome della sezione, case-insensitive");
        check(!c.scopeInvolves("F-PRE-06", "Reservation management", "Hotel Operator"), "un'altra area non coinvolge i sottotipi");
    }
}
