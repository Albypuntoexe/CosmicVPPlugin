package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.MovementDeduper;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Le regole COSMIC che la misura non applica da sola (SPECIFICA C10): segnala, non cambia niente. RULE 10 b: un'Entry avvia il processo.
 * RULE 13-14: un solo movimento per tipo e oggetto di interesse, salvo che i requisiti ne chiedano di separati; Entry ed Exit con functional
 * user e gruppi di dati diversi sono ammesse (Part 2, guida alle RULE 13-14, b). Il minimo della RULE 10 c lo controlla il calcolatore. Java puro.
 */
public final class ConformityCheck {

    /** Lo stesso tipo di movimento contato piu' volte sullo stesso oggetto di interesse. */
    public static final class Repeat {
        public final String type, object;
        public final List<SubProcess> rows = new ArrayList<>();

        private Repeat(String type, String object) {
            this.type = type;
            this.object = object;
        }

        /** Cambia se cambia quante volte si ripete: allora la conferma di prima non vale piu'. */
        public String key(String useCase, FunctionalProcess fp) {
            return "conf|" + useCase + "|" + fp.fpId + "|" + type + "|" + name(rows.get(0)) + "|" + rows.size();
        }

        public String steps() {
            StringBuilder sb = new StringBuilder();
            for (SubProcess sp : rows) sb.append(sb.length() == 0 ? "" : ", ").append(sp.step);
            return sb.toString();
        }
    }

    private ConformityCheck() { }

    public static boolean startsWithoutEntry(FunctionalProcess fp) {
        for (SubProcess sp : counted(fp)) return !"E".equals(type(sp));
        return false;
    }

    public static List<Repeat> repeats(FunctionalProcess fp) {
        Map<String, List<SubProcess>> groups = new LinkedHashMap<>();
        for (SubProcess sp : counted(fp)) {
            if (!name(sp).isEmpty() && !isMessage(sp)) groups.computeIfAbsent(type(sp) + "|" + name(sp), k -> new ArrayList<>()).add(sp);
        }
        List<Repeat> out = new ArrayList<>();
        for (List<SubProcess> group : groups.values()) {
            Repeat r = new Repeat(type(group.get(0)), shown(group.get(0)));
            for (SubProcess sp : group) {
                for (SubProcess other : group) {
                    if (other != sp && same(sp, other)) {
                        r.rows.add(sp);
                        break;
                    }
                }
            }
            if (!r.rows.isEmpty()) out.add(r);
        }
        return out;
    }

    /** La ripetizione che {@code row}, aggiunta al processo, farebbe nascere o crescere; null se non ripete niente. */
    public static SubProcess repeated(FunctionalProcess fp, SubProcess row) {
        if (name(row).isEmpty()) return null;
        for (SubProcess sp : counted(fp)) if (type(sp).equals(type(row)) && name(sp).equals(name(row)) && same(sp, row)) return sp;
        return null;
    }

    /** Un messaggio di errore o di conferma: tutti insieme valgono un'Exit per processo (Part 2, guida alle RULE 16-19, a). */
    public static boolean isMessage(SubProcess sp) { return "X".equals(type(sp)) && (message(sp.objectOfInterest) || message(sp.dataGroup)); }

    private static boolean message(String s) { return s != null && s.trim().toLowerCase(Locale.ROOT).matches("messages?"); }

    private static boolean same(SubProcess a, SubProcess b) {
        boolean crosses = "E".equals(type(a)) || "X".equals(type(a));
        return !(crosses && !canonical(a.functionalUser).equals(canonical(b.functionalUser)) && !canonical(a.dataGroup).equals(canonical(b.dataGroup)));
    }

    private static List<SubProcess> counted(FunctionalProcess fp) {
        int[] cfp = new CosmicCalculator().cfpPerSubProcess(fp);
        List<SubProcess> out = new ArrayList<>();
        for (int i = 0; i < cfp.length; i++) if (cfp[i] > 0) out.add(fp.subProcesses.get(i));
        return out;
    }

    private static String type(SubProcess sp) { return sp.dataMovementType == null ? "" : sp.dataMovementType.trim().toUpperCase(Locale.ROOT); }

    private static String name(SubProcess sp) {
        String object = canonical(sp.objectOfInterest);
        return object.isEmpty() ? canonical(sp.dataGroup) : object;
    }

    private static String shown(SubProcess sp) { return canonical(sp.objectOfInterest).isEmpty() ? sp.dataGroup : sp.objectOfInterest; }

    private static String canonical(String s) { return MovementDeduper.canonical(s); }
}
