package com.cosmic.vpplugin.ui;

import javax.swing.JLabel;
import javax.swing.JTextPane;
import javax.swing.text.AbstractDocument;
import javax.swing.text.LabelView;
import javax.swing.text.StyledEditorKit;
import javax.swing.text.View;
import javax.swing.text.ViewFactory;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Colori e pezzi comuni delle schede. */
final class UiKit {

    static final Color HINT = new Color(90, 90, 90);
    static final Color ERROR_TEXT = new Color(160, 0, 0), ERROR_BACK = new Color(255, 228, 226);
    static final Color WARNING_TEXT = new Color(122, 72, 0), WARNING_BACK = new Color(255, 242, 204);

    private UiKit() { }

    /** Il colore di un movimento: accompagna sempre la lettera, non la sostituisce. */
    static Color movementColor(String type) {
        switch (type == null ? "" : type) {
            case "E": return new Color(27, 122, 61);
            case "X": return new Color(186, 84, 0);
            case "R": return new Color(28, 95, 168);
            case "W": return new Color(122, 50, 148);
            default: return new Color(120, 120, 120);
        }
    }

    static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return g2;
    }

    static JLabel hint(String text) {
        JLabel l = new JLabel(text);
        l.setForeground(HINT);
        l.setFont(l.getFont().deriveFont(Font.PLAIN, 11f));
        return l;
    }

    /** Un testo in sola lettura che va a capo sempre, anche dentro un percorso o un id senza spazi. */
    static JTextPane readOnlyText() {
        JTextPane pane = new JTextPane();
        pane.setEditorKit(new WrapKit());
        pane.setEditable(false);
        return pane;
    }

    private static final class WrapKit extends StyledEditorKit {
        private static final long serialVersionUID = 1L;
        private final ViewFactory standard = new StyledEditorKit().getViewFactory();

        @Override
        public ViewFactory getViewFactory() {
            return element -> AbstractDocument.ContentElementName.equals(element.getName()) ? new LabelView(element) {
                @Override public float getMinimumSpan(int axis) { return axis == View.X_AXIS ? 0 : super.getMinimumSpan(axis); }
            } : standard.create(element);
        }
    }
}
