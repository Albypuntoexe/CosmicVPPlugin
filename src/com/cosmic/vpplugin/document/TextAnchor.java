package com.cosmic.vpplugin.document;


/**
 * Fase 1 (2026-12-16, SPECIFICA S1) - Ritrova nel testo del documento una citazione copiata dall'LLM e restituisce la SOTTOSTRINGA DEL
 * DOCUMENTO, non la copia dell'LLM: e' il controllo deterministico che lega ogni elemento del modello a una prova scritta.
 *
 * <p>Il confronto avviene su una forma normalizzata, uguale per testo e citazione: spazi, TAB, a capo e spazi non separabili ridotti a uno
 * spazio; virgolette tipografiche ridotte a quelle dritte; trattini tipografici ridotti a "-". Non si confrontano parole simili, sinonimi o
 * parafrasi: una citazione che differisce per una parola non si ritrova. A parita', si preferisce un'occorrenza che occupa una riga intera
 * (cosi' un titolo si ritrova sulla sua riga e non nell'indice o dentro una frase).</p>
 */
public final class TextAnchor {

    /** Un'occorrenza nel testo originale: [start, end). */
    public static final class Match {
        public final int start;
        public final int end;
        public final String text;

        Match(int start, int end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }

        @Override
        public String toString() {
            return "[" + start + "," + end + ") " + text;
        }
    }

    private final String original;
    private final String norm;
    private final String normLower;
    /** map[i] = indice nel testo originale del carattere i della forma normalizzata. */
    private final int[] map;

    public TextAnchor(String text) {
        this.original = text == null ? "" : text;
        StringBuilder sb = new StringBuilder(original.length());
        int[] m = new int[original.length() + 1];
        boolean pendingSpace = false;
        int n = 0;
        int pendingAt = -1;
        for (int i = 0; i < original.length(); i++) {
            char c = normalizeChar(original.charAt(i));
            if (c == ' ') {
                if (!pendingSpace) pendingAt = i;
                pendingSpace = true;
                continue;
            }
            if (pendingSpace && n > 0) {
                sb.append(' ');
                m[n++] = pendingAt;
            }
            pendingSpace = false;
            sb.append(c);
            m[n++] = i;
        }
        this.norm = sb.toString();
        this.normLower = lower(norm);
        this.map = m;
    }

    /** Minuscole carattere per carattere: la lunghezza resta uguale, quindi gli indici restano allineati alla mappa. */
    static String lower(String s) {
        char[] cs = s.toCharArray();
        for (int i = 0; i < cs.length; i++) cs[i] = Character.toLowerCase(cs[i]);
        return new String(cs);
    }

    public String text() {
        return original;
    }

    /** Forma normalizzata di una stringa qualunque (per confronti fra citazioni). */
    public static String normalize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length(); i++) {
            char c = normalizeChar(s.charAt(i));
            if (c == ' ') {
                space = true;
                continue;
            }
            if (space && sb.length() > 0) sb.append(' ');
            space = false;
            sb.append(c);
        }
        return sb.toString();
    }

    static char normalizeChar(char c) {
        if (Character.isWhitespace(c) || c == ' ' || c == ' ' || c == ' ' || c == '﻿') return ' ';
        switch (c) {
            // v10.0 (P-10.0.6): virgolette singole e doppie equivalenti; l'LLM cambia stile ("Settings" copiato come 'Settings', K01720)
            case '‘': case '’': case '‚': case '‛': case '′': case '`': case '´': case '\'':
            case '“': case '”': case '„': case '‟': case '″': case '«': case '»':
                return '"';
            case '‐': case '‑': case '‒': case '–': case '—': case '―': case '−':
            case '﹘': case '﹣': case '－':
                return '-';
            default:
                return c;
        }
    }

    /**
     * Prima occorrenza della citazione nell'intervallo [from, to) del testo originale; null se assente o vuota.
     *
     * @param ignoreCase   confronto senza maiuscole (attori, titoli)
     * @param preferLine   a parita', un'occorrenza che occupa una riga intera vince sulle altre
     */
    public Match find(String quote, int from, int to, boolean ignoreCase, boolean preferLine) {
        String q = normalize(quote);
        if (q.isEmpty()) return null;
        if (ignoreCase) q = lower(q);
        String hay = ignoreCase ? normLower : norm;
        int nFrom = normIndexAtOrAfter(Math.max(0, from));
        int nTo = normIndexAtOrAfter(Math.min(original.length(), to));
        Match first = null;
        int idx = hay.indexOf(q, nFrom);
        while (idx >= 0 && idx + q.length() <= nTo) {
            Match m = toMatch(idx, idx + q.length());
            if (!preferLine || isWholeLine(m)) return m;
            if (first == null) first = m;
            idx = hay.indexOf(q, idx + 1);
        }
        return first;
    }

    /**
     * Come {@link #find} senza maiuscole, ma senza contare gli spazi: il documento scrive "UC-PRE- 01" e l'LLM cita "UC-PRE-01" (P-10.1.54).
     * Le lettere e la punteggiatura devono essere le stesse.
     */
    public Match findIgnoringSpaces(String quote, int from, int to) {
        String q = lower(normalize(quote)).replace(" ", "");
        if (q.isEmpty()) return null;
        int nFrom = normIndexAtOrAfter(Math.max(0, from)), nTo = normIndexAtOrAfter(Math.min(original.length(), to));
        StringBuilder hay = new StringBuilder();
        int[] at = new int[Math.max(0, nTo - nFrom)];
        for (int i = nFrom; i < nTo; i++) {
            if (normLower.charAt(i) == ' ') continue;
            at[hay.length()] = i;
            hay.append(normLower.charAt(i));
        }
        int idx = hay.indexOf(q);
        return idx < 0 ? null : toMatch(at[idx], at[idx + q.length() - 1] + 1);
    }

    /** Ultima occorrenza nell'intervallo [from, to): serve per i titoli di sezione che precedono uno use case. */
    public Match findLast(String quote, int from, int to, boolean ignoreCase, boolean preferLine) {
        String q = normalize(quote);
        if (q.isEmpty()) return null;
        if (ignoreCase) q = lower(q);
        String hay = ignoreCase ? normLower : norm;
        int nFrom = normIndexAtOrAfter(Math.max(0, from));
        int nTo = normIndexAtOrAfter(Math.min(original.length(), to));
        Match last = null;
        Match lastLine = null;
        int idx = hay.indexOf(q, nFrom);
        while (idx >= 0 && idx + q.length() <= nTo) {
            Match m = toMatch(idx, idx + q.length());
            last = m;
            if (isWholeLine(m)) lastLine = m;
            idx = hay.indexOf(q, idx + 1);
        }
        return preferLine && lastLine != null ? lastLine : last;
    }

    private Match toMatch(int ns, int ne) {
        int s = map[ns];
        int e = map[ne - 1] + 1;
        return new Match(s, e, original.substring(s, e));
    }

    /** Primo indice della forma normalizzata il cui carattere originale sta in posizione &gt;= pos. */
    private int normIndexAtOrAfter(int pos) {
        int lo = 0, hi = norm.length();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (map[mid] < pos) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    /** true se prima e dopo l'occorrenza, sulla stessa riga, ci sono solo spazi (e i '#' dei titoli dell'estrattore DOCX prima). */
    public boolean isWholeLine(Match m) {
        int i = m.start - 1;
        while (i >= 0 && (original.charAt(i) == ' ' || original.charAt(i) == '\t' || original.charAt(i) == '#')) i--;
        if (i >= 0 && original.charAt(i) != '\n' && original.charAt(i) != '\r') return false;
        int j = m.end;
        while (j < original.length() && (original.charAt(j) == ' ' || original.charAt(j) == '\t')) j++;
        return j >= original.length() || original.charAt(j) == '\n' || original.charAt(j) == '\r';
    }

    /** Inizio della riga che contiene la posizione. */
    public int lineStart(int pos) {
        int i = Math.min(pos, original.length());
        while (i > 0 && original.charAt(i - 1) != '\n' && original.charAt(i - 1) != '\r') i--;
        return i;
    }

    /** Fine della riga che contiene la posizione (indice del primo a capo, o fine del testo). */
    public int lineEnd(int pos) {
        int i = Math.max(0, pos);
        while (i < original.length() && original.charAt(i) != '\n' && original.charAt(i) != '\r') i++;
        return i;
    }

    /**
     * Estende l'occorrenza fino a fine riga se dopo di essa restano solo punteggiatura finale e spazi (es. il punto finale che l'LLM ha
     * omesso): la riga dello scenario resta quella del documento, cella intera.
     */
    public Match extendToLineEndIfPunctuation(Match m) {
        int end = lineEnd(m.end);
        String rest = original.substring(m.end, end);
        if (rest.isEmpty() || !rest.matches("[\\s.;:,!?\"'’”)\\]]+")) return m;
        int e = end;
        while (e > m.end && Character.isWhitespace(original.charAt(e - 1))) e--;
        return new Match(m.start, e, original.substring(m.start, e));
    }

    /** Sottostringa del testo originale. */
    public String substring(int start, int end) {
        return original.substring(Math.max(0, start), Math.min(original.length(), end));
    }
}
