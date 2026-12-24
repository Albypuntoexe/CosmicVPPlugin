package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * P-10.1.61 (scelta di progetto). Le intestazioni e i pie' di pagina di un documento impaginato (un PDF, un testo esportato) cadono in mezzo alle
 * tabelle e finivano fra i passi degli use case. E' una riga di pagina quella che si ripete almeno tre volte identica, salvo i numeri, e porta un
 * numero di pagina che cresce ogni volta ("Specification  Page 4", "4 of 90"). Una riga ripetuta senza numero di pagina resta: puo' essere un passo,
 * a meno che sia attaccata, sempre dalla stessa parte, alle righe di pagina (la data e il titolo stampati accanto al numero).
 */
public final class RunningLines {

    private static final Pattern PAGE = Pattern.compile("(?i)(?<!\\p{L})(?:page|pagina|pag\\.?|p\\.) ?(\\d+)|(?<!\\p{N})(\\d+) ?(?:/|of|di) ?\\d+$");
    private static final int MIN = 3, MAX_LENGTH = 200;

    /** Il testo senza le righe di pagina. */
    public final String text;
    public final int removed;
    /** La prima riga tolta, "" se nessuna. */
    public final String example;

    private RunningLines(String text, int removed, String example) {
        this.text = text;
        this.removed = removed;
        this.example = example;
    }

    public static RunningLines of(String raw) {
        String[] lines = raw.split("\n", -1);
        Map<String, List<int[]>> same = new LinkedHashMap<>();             // riga senza numeri -> {indice, pagina}
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim().replaceAll("\\s+", " ");
            Matcher m = PAGE.matcher(l);
            if (l.length() > MAX_LENGTH || !m.find()) continue;
            String page = m.group(1) != null ? m.group(1) : m.group(2);
            if (page.length() < 6) same.computeIfAbsent(l.replaceAll("\\d+", "#"), k -> new ArrayList<>()).add(new int[]{i, Integer.parseInt(page)});
        }
        Set<Integer> drop = new HashSet<>();
        for (List<int[]> at : same.values()) {
            boolean grows = at.size() >= MIN;
            for (int k = 1; k < at.size() && grows; k++) grows = at.get(k)[1] > at.get(k - 1)[1];
            if (!grows) continue;
            for (int[] x : at) drop.add(x[0]);
            for (int side : new int[]{-1, 1}) while (dropNeighbours(lines, at, side, drop)) { }
        }
        if (drop.isEmpty()) return new RunningLines(raw, 0, "");
        StringBuilder b = new StringBuilder(raw.length());
        String example = "";
        for (int i = 0; i < lines.length; i++) {
            if (drop.contains(i)) {
                if (example.isEmpty()) example = lines[i].trim().replaceAll("\\s+", " ");
            } else {
                b.append(lines[i]).append(i < lines.length - 1 ? "\n" : "");
            }
        }
        return new RunningLines(b.toString(), drop.size(), example);
    }

    /** Toglie la riga che segue (o precede) le righe di pagina, se e' la stessa in tutte tranne al piu' una: la prima o l'ultima pagina puo' non averla. */
    private static boolean dropNeighbours(String[] lines, List<int[]> pages, int side, Set<Integer> drop) {
        Map<String, List<Integer>> near = new LinkedHashMap<>();
        for (int[] p : pages) {
            int i = p[0];
            while (i >= 0 && i < lines.length && drop.contains(i)) i += side;
            if (i < 0 || i >= lines.length || lines[i].trim().isEmpty()) continue;
            near.computeIfAbsent(lines[i].trim().replaceAll("\\s+", " "), k -> new ArrayList<>()).add(i);
        }
        for (List<Integer> same : near.values()) {
            if (same.size() >= MIN && same.size() >= pages.size() - 1) return drop.addAll(same);
        }
        return false;
    }
}
