package com.cosmic.vpplugin;

/** Mini framework di asserzioni per i test v7.3 (nessuna libreria esterna: vincolo del progetto). */
public final class TestSupport {
    public static int passed;
    public static int failed;

    private TestSupport() { }

    public static void check(boolean condition, String what) {
        if (condition) {
            passed++;
            System.out.println("  ok   " + what);
        } else {
            failed++;
            System.out.println("  FAIL " + what);
        }
    }

    public static void eq(Object expected, Object actual, String what) {
        check(expected == null ? actual == null : expected.equals(actual), what + "  (atteso: " + expected + ", ottenuto: " + actual + ")");
    }
}
