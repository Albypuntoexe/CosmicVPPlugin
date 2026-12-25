package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Trova nel testo dello use case la frase da cui viene ogni movimento. La misura divide e riscrive le frasi composte ("compila nome e
 * cognome" da' due passi), quindi non basta cercare lo stesso testo: si sceglie, fra tutti gli abbinamenti che seguono l'ordine del
 * documento, quello con piu' parole in comune.
 */
public final class SentenceLocator {

    /** Sotto questa parte di parole in comune e' meglio non indicare nessuna frase. */
    private static final double NONE = 0.5;
    /** AGAIN: due righe uguali di fila sono due frasi, non la stessa presa due volte. */
    private static final double EXACT = 1, BACK = -0.8, SKIP = -0.002, AGAIN = -0.001;

    private SentenceLocator() { }

    /** @return per ogni frase cercata l'indice della sua riga in {@code lines}, o -1 */
    public static int[] locate(List<String> lines, List<String> wanted) {
        int n = wanted.size(), m = lines.size();
        int[] found = new int[n];
        Arrays.fill(found, -1);
        if (n == 0 || m == 0) return found;
        String[] line = new String[m];
        List<Set<String>> sentences = new ArrayList<>();                       // "The user presses Close. The flow of events ends.": due frasi intere
        for (int j = 0; j < m; j++) {
            String text = lines.get(j).replaceFirst("^\\[[^\\]]*\\]\\s*", "");
            line[j] = key(text);
            sentences.add(new HashSet<>());
            for (String s : text.split("(?<=[.!?;])\\s+")) sentences.get(j).add(key(s));
        }

        // best[j] = il punteggio migliore con l'ultima frase abbinata alla riga j (m = ancora nessuna)
        double[] best = new double[m + 1];
        Arrays.fill(best, Double.NEGATIVE_INFINITY);
        best[m] = 0;
        int[][] from = new int[n][m + 1];
        boolean[][] matched = new boolean[n][m + 1];
        for (int i = 0; i < n; i++) {
            String w = wanted.get(i);
            boolean ofProgram = w == null || w.startsWith("[") || key(w).isEmpty();          // "[Read implicita]": non e' una frase del testo
            double[] next = new double[m + 1];
            for (int j = 0; j <= m; j++) {
                next[j] = best[j] + NONE;
                from[i][j] = j;
            }
            for (int k = 0; !ofProgram && k < m; k++) {
                double score = sentences.get(k).contains(key(w)) ? 1 + EXACT : score(key(w), line[k]);
                if (score < NONE) continue;
                for (int j = 0; j <= m; j++) {
                    double s = best[j] + score + (j == m ? k * SKIP : k < j ? BACK : k > j + 1 ? (k - j - 1) * SKIP : k == j && line[k].equals(key(w)) ? AGAIN : 0);
                    if (s <= next[k] && matched[i][k] || s < next[k]) continue;
                    next[k] = s;
                    from[i][k] = j;
                    matched[i][k] = true;
                }
            }
            best = next;
        }
        int at = 0;
        for (int j = 1; j <= m; j++) if (best[j] > best[at]) at = j;
        for (int i = n - 1; i >= 0; i--) {
            if (matched[i][at]) found[i] = at;
            at = from[i][at];
        }
        return found;
    }

    /** Quanta parte delle parole cercate sta nella riga (le parole corte contano poco), piu' un premio se la frase e' proprio quella. */
    private static double score(String wanted, String line) {
        if (wanted.equals(line)) return 1 + EXACT;
        String[] have = line.split(" ");
        double all = 0, hit = 0;
        for (String w : wanted.split(" ")) {
            double weight = w.length() > 3 ? 1 : 0.2;
            all += weight;
            for (String h : have) {
                if (!same(w, h)) continue;
                hit += weight;
                break;
            }
        }
        return hit / all;
    }

    /** "field" e "fields", "check" e "checks": una e' l'inizio dell'altra. */
    private static boolean same(String a, String b) {
        return a.equals(b) || (Math.min(a.length(), b.length()) >= 4 && Math.abs(a.length() - b.length()) <= 3 && (a.startsWith(b) || b.startsWith(a)));
    }

    private static String key(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }
}
