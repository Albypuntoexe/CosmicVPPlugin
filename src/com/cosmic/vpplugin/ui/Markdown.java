package com.cosmic.vpplugin.ui;

import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Il markdown che usano le risposte dell'Assistente: titoli, elenchi, grassetto, corsivo, codice, tabelle. Il resto resta com'e'. */
final class Markdown {

    private static final Pattern INLINE = Pattern.compile("\\*\\*(.+?)\\*\\*|__(.+?)__|`([^`]+)`|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?![\\w*])");
    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.*?)\\s*#*$");
    private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern TABLE_RULE = Pattern.compile("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$");
    /** Una tabella piu' larga non sta in una bolla: diventa un elenco. */
    private static final int MAX_TABLE_WIDTH = 60;

    private Markdown() { }

    static void render(String text, StyledDocument doc) {
        String[] lines = text.replace("\r", "").trim().split("\n", -1);
        boolean code = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.trim().startsWith("```")) {
                code = !code;
                continue;
            }
            if (doc.getLength() > 0) put(doc, "\n", null);
            if (code) {
                put(doc, line, mono());
                continue;
            }
            if (line.contains("|") && i + 1 < lines.length && TABLE_RULE.matcher(lines[i + 1]).matches()) {
                List<String[]> table = new ArrayList<>();
                table.add(cells(line));
                int j = i + 2;
                for (; j < lines.length && lines[j].contains("|"); j++) table.add(cells(lines[j]));
                table(table, doc);
                i = j - 1;
                continue;
            }
            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                inline(heading.group(1), doc, bold(null));
                continue;
            }
            Matcher bullet = BULLET.matcher(line);
            if (bullet.matches()) {
                put(doc, bullet.group(1) + "\u2022 ", null);
                inline(bullet.group(2), doc, null);
            } else {
                inline(line, doc, null);
            }
        }
    }

    private static String[] cells(String row) {
        String[] c = row.trim().replaceAll("^\\||\\|$", "").split("\\|", -1);
        for (int i = 0; i < c.length; i++) c[i] = c[i].replaceAll("\\*\\*|`", "").replaceAll("<br\\s*/?>", " ").trim();
        return c;
    }

    private static void table(List<String[]> rows, StyledDocument doc) {
        String[] head = rows.get(0);
        int[] width = new int[head.length];
        int total = 0;
        for (String[] r : rows) for (int i = 0; i < Math.min(r.length, width.length); i++) width[i] = Math.max(width[i], r[i].length());
        for (int w : width) total += w + 2;
        boolean first = true;
        if (total <= MAX_TABLE_WIDTH) {
            for (String[] r : rows) {
                StringBuilder sb = new StringBuilder(first ? "" : "\n");
                for (int i = 0; i < width.length; i++) sb.append(String.format("%-" + (width[i] + 2) + "s", i < r.length ? r[i] : ""));
                put(doc, sb.toString().replaceAll("\\s+$", ""), first ? bold(mono()) : mono());
                first = false;
            }
            return;
        }
        for (String[] r : rows.subList(1, rows.size())) {
            put(doc, (first ? "" : "\n") + "\u2022 ", null);
            first = false;
            for (int i = 0; i < Math.min(r.length, head.length); i++) {
                if (r[i].isEmpty()) continue;
                put(doc, (i == 0 ? "" : "; ") + head[i] + ": ", bold(null));
                put(doc, r[i], null);
            }
        }
    }

    private static void inline(String text, StyledDocument doc, AttributeSet base) {
        Matcher m = INLINE.matcher(text);
        int at = 0;
        while (m.find()) {
            put(doc, text.substring(at, m.start()), base);
            if (m.group(3) != null) {
                put(doc, m.group(3), mono());
            } else if (m.group(4) != null) {
                SimpleAttributeSet italic = base == null ? new SimpleAttributeSet() : new SimpleAttributeSet(base);
                StyleConstants.setItalic(italic, true);
                put(doc, m.group(4), italic);
            } else {
                put(doc, m.group(1) != null ? m.group(1) : m.group(2), bold(base));
            }
            at = m.end();
        }
        put(doc, text.substring(at), base);
    }

    private static AttributeSet bold(AttributeSet base) {
        SimpleAttributeSet a = base == null ? new SimpleAttributeSet() : new SimpleAttributeSet(base);
        StyleConstants.setBold(a, true);
        return a;
    }

    private static AttributeSet mono() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setFontFamily(a, Font.MONOSPACED);
        return a;
    }

    private static void put(StyledDocument doc, String text, AttributeSet a) {
        try {
            doc.insertString(doc.getLength(), text, a);
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
    }
}
