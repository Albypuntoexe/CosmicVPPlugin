package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.text.TabSet;
import javax.swing.text.TabStop;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Il testo letto dal documento, aperto sul punto di una segnalazione. Titoli, elenchi e tabelle si vedono come tali: l'estrazione li segna con
 * {@code #}, {@code -} e tabulazioni ({@link com.cosmic.vpplugin.document.DocxDocumentParser}); un .txt senza questi segni resta com'e'.
 */
final class DocumentView {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})[ \\t]+");
    private static final String BULLET = "\u2022  ";
    /** Una colonna di tabella, tranne l'ultima, non e' piu' larga di cosi': la frase ha bisogno di spazio. */
    private static final int MAX_COLUMN = 170;

    private DocumentView() { }

    /**
     * Il punto di cui parla la segnalazione: il testo piu' lungo che cita fra apici e che c'e' nel documento; meglio se sta da solo sulla sua
     * riga, come un titolo. @return {inizio, fine}, o null
     */
    static int[] passage(String document, String message) {
        int[] best = null;
        for (int a = message.indexOf('\''); a >= 0; a = message.indexOf('\'', a + 1)) {
            for (int b = message.indexOf('\'', a + 1); b >= 0; b = message.indexOf('\'', b + 1)) {
                String quoted = message.substring(a + 1, b).trim();
                if (quoted.length() < 3 || best != null && quoted.length() <= best[1] - best[0]) continue;
                int at = document.indexOf(quoted);
                if (at < 0) continue;
                Matcher alone = Pattern.compile("(?m)^(?:#{1,6})?[ \\t]*(" + Pattern.quote(quoted) + ")[ \\t]*$").matcher(document);
                if (alone.find()) at = alone.start(1);
                best = new int[]{at, at + quoted.length()};
            }
        }
        return best;
    }

    static void open(Component parent, String document, String message) {
        JDialog d = new JDialog(SwingUtilities.getWindowAncestor(parent), Msg.get("review.document.title"));
        JTextPane text = content(document, message);
        d.add(new JScrollPane(text));
        d.getRootPane().registerKeyboardAction(e -> d.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        d.setSize(820, 620);
        d.setLocationRelativeTo(parent);
        d.setVisible(true);
        SwingUtilities.invokeLater(() -> {
            try {
                Rectangle r = text.modelToView2D(text.getCaretPosition()).getBounds();
                text.scrollRectToVisible(new Rectangle(0, Math.max(0, r.y - 80), 1, 400));
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** Il testo con il punto evidenziato; il cursore sta li'. */
    static JTextPane content(String document, String message) {
        String source = document.replace("\r\n", "\n").replace('\r', '\n');
        JTextPane text = UiKit.readOnlyText();
        text.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
        int[] at = passage(source, message);
        int[] shown = render(source, text, at);
        text.setCaretPosition(shown == null ? 0 : shown[0]);
        if (shown != null) {
            try {
                text.getHighlighter().addHighlight(shown[0], shown[1], new DefaultHighlighter.DefaultHighlightPainter(Theme.foundBack()));
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
        }
        return text;
    }

    /** @param at un punto di {@code source}, o null. @return lo stesso punto nel testo mostrato */
    private static int[] render(String source, JTextPane pane, int[] at) {
        StyledDocument doc = pane.getStyledDocument();
        float size = pane.getFont().getSize2D();
        String[] lines = source.split("\n", -1);
        int[] shown = at == null ? null : new int[2];
        int[] columns = null;                          // le tabulazioni della tabella in corso
        int from = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher heading = HEADING.matcher(line);
            boolean title = heading.find(), item = !title && line.startsWith("- "), row = !title && !item && line.indexOf('\t') >= 0;
            int cut = title ? heading.end() : item ? 2 : 0;
            String mark = item ? BULLET : "";
            SimpleAttributeSet paragraph = new SimpleAttributeSet(), ink = new SimpleAttributeSet();
            StyleConstants.setSpaceBelow(paragraph, row ? 2 : 5);
            if (title) {
                int level = heading.group(1).length();
                StyleConstants.setBold(ink, true);
                StyleConstants.setFontSize(ink, Math.round(size + Math.max(0, 7 - 2 * level)));
                StyleConstants.setSpaceAbove(paragraph, level <= 2 ? 14 : 9);
            } else if (item) {
                hang(paragraph, pane.getFontMetrics(pane.getFont()).stringWidth(BULLET));
            }
            int tabs = line.split("\t", -1).length - 1;
            if (!row) columns = null;
            else if (columns == null || columns.length != tabs) columns = columns(lines, i, pane.getFontMetrics(pane.getFont()));
            if (row) {
                TabStop[] stops = new TabStop[columns.length];
                int last = columns[columns.length - 1];                      // Swing conta le tabulazioni dal rientro
                for (int c = 0; c < stops.length; c++) stops[c] = new TabStop(columns[c] - last);
                StyleConstants.setTabSet(paragraph, new TabSet(stops));
                hang(paragraph, last);
            }
            int start = doc.getLength();
            try {
                doc.insertString(start, mark + line.substring(cut) + (i < lines.length - 1 ? "\n" : ""), ink);
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
            doc.setParagraphAttributes(start, Math.max(1, doc.getLength() - start), paragraph, false);
            for (int k = 0; at != null && k < 2; k++) {
                if (at[k] >= from && at[k] <= from + line.length()) shown[k] = start + mark.length() + Math.max(0, at[k] - from - cut);
            }
            from += line.length() + 1;
        }
        return shown;
    }

    /** Dove cominciano le colonne dopo la prima, sulla cella piu' larga delle righe da {@code first} in giu' con lo stesso numero di celle. */
    private static int[] columns(String[] lines, int first, FontMetrics m) {
        int[] width = new int[lines[first].split("\t", -1).length - 1];
        for (int i = first; i < lines.length && !HEADING.matcher(lines[i]).find(); i++) {
            String[] cells = lines[i].split("\t", -1);
            if (cells.length - 1 != width.length) break;
            for (int c = 0; c < width.length; c++) width[c] = Math.max(width[c], Math.min(MAX_COLUMN, m.stringWidth(cells[c])));
        }
        int x = 0;
        for (int c = 0; c < width.length; c++) width[c] = x += width[c] + 16;
        return width;
    }

    /** La prima riga sporge a sinistra: quando il testo va a capo resta incolonnato. */
    private static void hang(SimpleAttributeSet paragraph, int by) {
        StyleConstants.setLeftIndent(paragraph, by);
        StyleConstants.setFirstLineIndent(paragraph, -by);
    }
}
