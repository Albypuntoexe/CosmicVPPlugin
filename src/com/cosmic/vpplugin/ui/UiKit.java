package com.cosmic.vpplugin.ui;

import java.awt.event.ComponentEvent;
import java.awt.event.ComponentAdapter;
import java.awt.Dimension;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextPane;
import javax.swing.text.AbstractDocument;
import javax.swing.text.LabelView;
import javax.swing.text.StyledEditorKit;
import javax.swing.text.View;
import javax.swing.text.ViewFactory;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.RenderingHints;

/** Pezzi comuni delle schede. */
final class UiKit {

    private UiKit() { }

    /** La lettera del movimento in un quadratino del suo colore. */
    static final class Badge implements Icon {
        private final String letter;
        private final int size;

        Badge(String letter, Font font) {
            this.letter = letter == null ? "" : letter;
            this.size = Math.max(14, Math.round(font.getSize2D() * 1.35f));
        }

        @Override public int getIconWidth() { return size; }
        @Override public int getIconHeight() { return size; }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            if (letter.isEmpty()) return;
            Graphics2D g2 = smooth(g);
            g2.setColor(Theme.movement(letter));
            g2.fillRoundRect(x, y, size, size, 6, 6);
            g2.setColor(Color.WHITE);
            g2.setFont(c.getFont().deriveFont(Font.BOLD, size * 0.72f));
            FontMetrics m = g2.getFontMetrics();
            g2.drawString(letter, x + (size - m.stringWidth(letter)) / 2f, y + (size + m.getAscent() - m.getDescent()) / 2f);
            g2.dispose();
        }
    }

    /** L'altezza di una riga di tabella: segue il carattere di VP, anche ingrandito. */
    static int rowHeight(Component c) { return Math.max(22, c.getFontMetrics(c.getFont()).getHeight() + 7); }

    /** Testo che va a capo dentro un'etichetta. */
    static String html(String s) {
        return "<html>" + s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>") + "</html>";
    }

    /** Con lo schermo ingrandito il testo puo' uscire di qualche pixel: un po' di margine, o l'ultima lettera si taglia. */
    static JLabel label(String s) {
        JLabel l = new JLabel(s);
        l.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 0, 0, 6));
        return l;
    }

    /** Un testo lungo in un messaggio: va a capo invece di allargare la finestra. */
    static JLabel wrapped(String s) { return new JLabel(html(s).replace("<html>", "<html><body style='width:330px'>").replace("</html>", "</body></html>")); }

    /** Una scheda ancora vuota: che cosa ci sara' e che cosa fare per averlo. */
    static JPanel emptyState(String title, String text, JButton... actions) {
        JLabel head = new JLabel(title);
        head.setFont(head.getFont().deriveFont(Font.BOLD, head.getFont().getSize2D() + 3));
        JLabel body = new JLabel("<html><div style='width:330px;text-align:center'>" + html(text).substring(6));
        body.setForeground(Theme.hint());
        JPanel column = new JPanel();
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[]{head, body}) {
            c.setAlignmentX(Component.CENTER_ALIGNMENT);
            c.setBorder(BorderFactory.createEmptyBorder(0, 12, 10, 12));      // con lo schermo ingrandito il testo si allarga un po'
            column.add(c);
        }
        JPanel row = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 0));
        for (JButton b : actions) row.add(b);
        row.setAlignmentX(Component.CENTER_ALIGNMENT);
        if (actions.length > 0) column.add(row);
        JPanel all = new JPanel(new GridBagLayout());
        all.add(column);
        return all;
    }

    /** {@code s} se sta in {@code width} pixel, altrimenti le sue prime lettere e i puntini. */
    static String shorten(String s, java.awt.FontMetrics m, int width) {
        if (m.stringWidth(s) <= width) return s;
        int n = s.length();
        while (n > 1 && m.stringWidth(s.substring(0, n) + "…") > width) n--;
        return s.substring(0, n).trim() + "…";
    }

    static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return g2;
    }

    /** Un elenco a discesa largo quanto la sua voce piu' lunga: in Windows da solo la taglia. */
    static <T> javax.swing.JComboBox<T> wider(javax.swing.JComboBox<T> box) {
        Dimension d = box.getPreferredSize();
        int longest = 0;
        for (int i = 0; i < box.getItemCount(); i++) longest = Math.max(longest, box.getFontMetrics(box.getFont()).stringWidth(String.valueOf(box.getItemAt(i))));
        box.setPreferredSize(new Dimension(Math.max(d.width, longest + 40), d.height));
        return box;
    }

    static JLabel hint(String text) {
        JLabel l = new JLabel(text);
        l.setForeground(Theme.hint());
        l.setFont(l.getFont().deriveFont(Font.PLAIN, Math.max(11f, l.getFont().getSize2D() - 1)));
        return l;
    }

    /** Un testo in sola lettura che va a capo sempre, anche dentro un percorso o un id senza spazi. */
    static JTextPane readOnlyText() { return configured(new JTextPane()); }

    /** Come sopra, alto quanto il suo testo nella larghezza di {@code box}: da solo, prima di comparire, direbbe un'altezza qualunque. */
    static JTextPane textIn(JComponent box, int margin) {
        JTextPane pane = configured(new JTextPane() {
            private static final long serialVersionUID = 1L;
            @Override
            public Dimension getPreferredSize() {
                int width = box.getWidth() <= margin ? 600 : box.getWidth() - margin;
                View all = getUI().getRootView(this);
                all.setSize(width, Integer.MAX_VALUE);
                return new Dimension(width, (int) Math.ceil(all.getPreferredSpan(View.Y_AXIS)) + getInsets().top + getInsets().bottom);
            }
        });
        box.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) { pane.revalidate(); }
        });
        return pane;
    }

    private static JTextPane configured(JTextPane pane) {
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
