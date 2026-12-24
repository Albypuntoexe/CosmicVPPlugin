package com.cosmic.vpplugin.report;

import com.cosmic.vpplugin.calculator.MovementDeduper;
import com.cosmic.vpplugin.i18n.Msg;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * La misura delle modifiche fra due misure dello stesso software (SPECIFICA C11; COSMIC MM Part 1, RULE 24): movimenti aggiunti, modificati
 * ed eliminati, un CFP ciascuno. Un processo eliminato vale 1 CFP, la sua Entry di avvio (Part 2, guida alla RULE 24, b). Una frase cambiata
 * con gli stessi dati, o un data group con un altro nome nella stessa frase, non si conta: si elenca, e decide chi misura. Java puro.
 */
public final class ChangeSize {

    public enum Kind { ADDED, CHANGED, DELETED, TO_CHECK }

    public static final class Line {
        public final Kind kind;
        /** "idUC|idFP" nella misura in cui il processo c'e' (in quella nuova, se c'e' in tutte e due). */
        public final String process, name, type, object, before, now, note;
        public final int cfp;

        private Line(Kind kind, String process, String name, String type, String object, String before, String now, int cfp, String note) {
            this.kind = kind;
            this.process = process;
            this.name = name;
            this.type = type;
            this.object = object;
            this.before = before;
            this.now = now;
            this.cfp = cfp;
            this.note = note;
        }
    }

    /** "tipo|gruppo|oggetto|impronta della frase", come lo scrive {@link RunRecord}. */
    private static final class Move {
        final String type, group, object, sentence;

        Move(String s) {
            int a = s.indexOf('|'), c = s.lastIndexOf('|'), b = s.lastIndexOf('|', c - 1);
            type = s.substring(0, a);
            group = s.substring(a + 1, b);
            object = s.substring(b + 1, c);
            sentence = s.substring(c + 1);
        }

        boolean sameObject(Move o) { return type.equals(o.type) && subject().equals(o.subject()); }
        boolean sameData(Move o) { return sameObject(o) && MovementDeduper.canonical(group).equals(MovementDeduper.canonical(o.group)); }
        private String subject() {
            String c = MovementDeduper.canonical(object);
            return c.isEmpty() ? MovementDeduper.canonical(group) : c;
        }
    }

    public final List<Line> lines = new ArrayList<>();
    public int added, changed, deleted, toCheck;
    public final RunRecord before, now;

    private ChangeSize(RunRecord before, RunRecord now) {
        this.before = before;
        this.now = now;
    }

    public int size() { return added + changed + deleted; }

    /** Le due misure sono riviste per intero: le differenze vengono dai requisiti e non dall'LLM. */
    public boolean reviewed() { return before.reviewed() && now.reviewed(); }

    /** La misura con cui confrontare l'ultima se nessuno sceglie: la piu' recente di un altro documento o di un'altra versione; -1 = nessuna. */
    public static int baseline(List<RunRecord> history) {
        if (history.isEmpty()) return -1;
        RunRecord last = history.get(history.size() - 1);
        for (int i = history.size() - 2; i >= 0; i--) {
            RunRecord r = history.get(i);
            if (!r.get(RunRecord.DOCUMENT_HASH).equals(last.get(RunRecord.DOCUMENT_HASH))
                    || !r.get(RunRecord.SOFTWARE_VERSION).equals(last.get(RunRecord.SOFTWARE_VERSION))) return i;
        }
        return -1;
    }

    public static ChangeSize between(RunRecord before, RunRecord now) {
        ChangeSize c = new ChangeSize(before, now);
        Map<String, String> pairs = new LinkedHashMap<>();                  // processo nuovo -> processo vecchio
        BiPredicate<String, String> sameId = String::equals, sameName = (a, b) -> !plain(now.names.get(a)).isEmpty() && plain(now.names.get(a)).equals(plain(before.names.get(b)));
        for (BiPredicate<String, String> rule : java.util.Arrays.asList(sameId.and(sameName), sameName, sameId)) {
            for (String n : now.measures.keySet()) {
                if (pairs.containsKey(n)) continue;
                for (String b : before.measures.keySet()) {
                    if (pairs.containsValue(b) || !rule.test(n, b)) continue;
                    pairs.put(n, b);
                    break;
                }
            }
        }
        for (String n : now.measures.keySet()) {
            List<Move> fresh = moves(now, n);
            if (pairs.containsKey(n)) c.compare(n, moves(before, pairs.get(n)), fresh);
            else if (unmeasured(before, n, now.names.get(n))) c.add(Kind.TO_CHECK, n, null, null, Msg.get("change.notMeasuredBefore", fresh.size()));
            else for (Move m : fresh) c.add(Kind.ADDED, n, null, m, Msg.get("change.newProcess"));
        }
        for (String b : before.measures.keySet()) {
            if (pairs.containsValue(b)) continue;
            int had = before.measures.get(b).size();
            boolean outside = unmeasured(now, b, before.names.get(b));
            c.add(outside ? Kind.TO_CHECK : Kind.DELETED, b, null, null, Msg.get(outside ? "change.notMeasuredNow" : "change.deletedProcess", had));
        }
        return c;
    }

    private void compare(String process, List<Move> old, List<Move> fresh) {
        List<Move[]> matched = new ArrayList<>();
        BiPredicate<Move, Move> same = Move::sameData, text = (a, b) -> a.sentence.equals(b.sentence);
        for (BiPredicate<Move, Move> rule : java.util.Arrays.asList(same.and(text), same, text.and(Move::sameObject), Move::sameObject)) {
            for (Move f : new ArrayList<>(fresh)) {
                for (Move o : old) {
                    if (!rule.test(f, o)) continue;
                    matched.add(new Move[]{o, f});
                    old.remove(o);
                    fresh.remove(f);
                    break;
                }
            }
        }
        for (Move[] m : matched) {
            boolean unchanged = text.test(m[0], m[1]);
            // un data group cambia se cambiano i suoi attributi, che qui non si vedono: con la stessa frase e' cambiato solo il nome
            if (!m[0].sameData(m[1])) add(unchanged ? Kind.TO_CHECK : Kind.CHANGED, process, m[0], m[1], unchanged ? Msg.get("change.renamed") : "");
            else if (!unchanged) add(Kind.TO_CHECK, process, m[0], m[1], Msg.get("change.sentence"));
        }
        for (Move f : fresh) add(Kind.ADDED, process, null, f, "");
        for (Move o : old) add(Kind.DELETED, process, o, null, "");
    }

    private void add(Kind kind, String process, Move old, Move fresh, String note) {
        Move any = fresh != null ? fresh : old;
        String name = (now.names.containsKey(process) && kind != Kind.DELETED || !before.names.containsKey(process) ? now : before).names.get(process);
        lines.add(new Line(kind, process, name == null ? "" : name, any == null ? "" : any.type, any == null ? "" : any.object,
                old == null ? "" : old.group, fresh == null ? "" : fresh.group, kind == Kind.TO_CHECK ? 0 : 1, note));
        if (kind == Kind.ADDED) added++;
        else if (kind == Kind.CHANGED) changed++;
        else if (kind == Kind.DELETED) deleted++;
        else toCheck++;
    }

    private static List<Move> moves(RunRecord r, String process) {
        List<Move> out = new ArrayList<>();
        for (String s : r.measures.get(process)) out.add(new Move(s));
        return out;
    }

    /** Lo use case c'e' nell'altra misura, ma senza movimenti: fuori ambito, o non misurato. */
    private static boolean unmeasured(RunRecord r, String process, String name) {
        String useCase = process.substring(0, process.lastIndexOf('|') + 1);
        for (Map.Entry<String, String> e : r.names.entrySet()) {
            if (e.getKey().endsWith("|") && (e.getKey().equals(useCase) || !plain(name).isEmpty() && plain(name).equals(plain(e.getValue())))) return true;
        }
        return false;
    }

    private static String plain(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim(); }
}
