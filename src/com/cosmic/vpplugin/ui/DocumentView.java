package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;

import javax.swing.JDialog;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import java.awt.Component;
import java.awt.Rectangle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Il testo letto dal documento, aperto sul punto di una segnalazione. */
final class DocumentView {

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
                Matcher alone = Pattern.compile("(?m)^[ \\t]*" + Pattern.quote(quoted) + "[ \\t]*$").matcher(document);
                if (alone.find()) at = document.indexOf(quoted, alone.start());
                best = new int[]{at, at + quoted.length()};
            }
        }
        return best;
    }

    static void open(Component parent, String document, String message) {
        JDialog d = new JDialog(SwingUtilities.getWindowAncestor(parent), Msg.get("review.document.title"));
        JTextPane text = content(document, message);
        d.add(new JScrollPane(text));
        d.setSize(720, 520);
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
        String shown = document.replace("\r\n", "\n").replace('\r', '\n');
        JTextPane text = UiKit.readOnlyText();
        text.setText(shown);
        int[] at = passage(shown, message);
        text.setCaretPosition(at == null ? 0 : at[0]);
        if (at != null) {
            try {
                text.getHighlighter().addHighlight(at[0], at[1], new DefaultHighlighter.DefaultHighlightPainter(Theme.foundBack()));
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
        }
        return text;
    }
}
