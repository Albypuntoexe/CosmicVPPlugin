package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.ChatStore;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.util.List;

/** La conversazione con l'Assistente a bolle: a destra chi scrive, a sinistra le risposte. Il testo si seleziona e si copia. */
final class ChatView {

    private static final Color MINE = new Color(214, 230, 250), THEIRS = new Color(238, 238, 238);

    private final Column column = new Column();
    private final JScrollPane scroll = new JScrollPane(column);
    private final JLabel empty = UiKit.hint(Msg.get("chat.empty"));
    private Waiting waiting;
    private String lastWho;

    ChatView() {
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        column.add(empty);
    }

    JComponent component() { return scroll; }

    /** L'ultima parola e' di chi usa il plugin: una risposta in attesa e' quella dell'Assistente. */
    boolean endsWithQuestion() { return ChatStore.USER.equals(lastWho); }

    void show(List<ChatStore.Entry> entries) {
        waiting = null;
        lastWho = null;
        column.removeAll();
        column.add(empty);
        for (ChatStore.Entry e : entries) add(e);
        refresh();
    }

    void add(ChatStore.Entry e) {
        if (ChatStore.VALIDATION.equals(e.who)) return;
        column.remove(empty);
        lastWho = e.who;
        column.add(new Bubble(e), waiting == null ? column.getComponentCount() : column.getComponentCount() - 1);
        refresh();
    }

    void setWaiting(boolean on) {
        if (on == (waiting != null)) return;
        if (on) {
            waiting = new Waiting();
            column.add(waiting);
        } else {
            column.remove(waiting);
            waiting = null;
        }
        refresh();
    }

    private void refresh() {
        column.revalidate();
        column.repaint();
        SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(scroll.getVerticalScrollBar().getMaximum()));
    }

    /** Le bolle una sotto l'altra, larghe quanto serve fino a quattro quinti della finestra. */
    private static final class Column extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;
        private static final int GAP = 8;

        Column() {
            super(null);
            setBackground(Color.WHITE);
        }

        private int arrange(int width, boolean place) {
            int y = GAP;
            for (Component c : getComponents()) {
                Dimension d = c instanceof Bubble ? ((Bubble) c).sizeFor(Math.max(120, Math.min(width * 4 / 5, 760))) : c.getPreferredSize();
                boolean right = c instanceof Bubble && ((Bubble) c).mine;
                if (place) c.setBounds(right ? width - d.width - GAP : GAP, y, Math.min(d.width, width - 2 * GAP), d.height);
                y += d.height + GAP;
            }
            return y;
        }

        @Override public void doLayout() { arrange(getWidth(), true); }
        @Override public Dimension getPreferredSize() {
            int width = getParent() == null || getParent().getWidth() == 0 ? 400 : getParent().getWidth();
            return new Dimension(width, arrange(width, false));
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return new Dimension(400, 300); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) { return Math.max(16, r.height - 32); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return getParent() != null && getParent().getHeight() > getPreferredSize().height; }
    }

    private static final class Bubble extends JPanel {
        private static final long serialVersionUID = 1L;
        final boolean mine;
        private final Color fill;
        private final JLabel head;
        private final JTextPane text = UiKit.readOnlyText();

        Bubble(ChatStore.Entry e) {
            super(new BorderLayout(0, 2));
            mine = ChatStore.USER.equals(e.who);
            boolean error = ChatStore.ERROR.equals(e.who);
            fill = mine ? MINE : error ? UiKit.ERROR_BACK : THEIRS;
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(6, 11, 8, 11));
            head = UiKit.hint(Msg.get(mine ? "chat.you" : error ? "chat.error" : "chat.assistant") + ", " + e.time);
            text.setOpaque(false);
            text.setMargin(new Insets(0, 0, 0, 0));
            text.setBorder(null);
            text.setFont(new Font(Font.DIALOG, Font.PLAIN, 12));
            if (error) text.setForeground(UiKit.ERROR_TEXT);
            else text.setForeground(new Color(25, 25, 25));
            if (mine || error) text.setText(e.text);
            else Markdown.render(e.text, text.getStyledDocument());
            add(head, BorderLayout.NORTH);
            add(text, BorderLayout.CENTER);
        }

        /** Quanto e' grande la bolla se puo' essere larga al massimo {@code max}. */
        Dimension sizeFor(int max) {
            Insets in = getInsets();
            int inner = max - in.left - in.right;
            text.setSize(new Dimension(inner, Short.MAX_VALUE));
            Dimension t = text.getPreferredSize(), h = head.getPreferredSize();
            return new Dimension(Math.min(inner, Math.max(t.width + 2, h.width)) + in.left + in.right, t.height + h.height + 2 + in.top + in.bottom);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = UiKit.smooth(g);
            g2.setColor(fill);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16);
            g2.dispose();
        }
    }

    /** "Sto scrivendo" con i secondi: si vede che la richiesta e' viva. L'orologio si ferma quando la riga sparisce. */
    private static final class Waiting extends JLabel {
        private static final long serialVersionUID = 1L;
        private final long since = System.currentTimeMillis();
        private final Timer timer = new Timer(500, e -> tick());

        Waiting() {
            setForeground(UiKit.HINT);
            setFont(getFont().deriveFont(Font.ITALIC, 12f));
            tick();
            setPreferredSize(new Dimension(320, getPreferredSize().height));
        }

        private void tick() {
            long s = (System.currentTimeMillis() - since) / 1000;
            setText(Msg.get("chat.waiting", s) + "...".substring(0, (int) ((System.currentTimeMillis() - since) / 500 % 4)));
        }

        @Override public void addNotify() { super.addNotify(); timer.start(); }
        @Override public void removeNotify() { timer.stop(); super.removeNotify(); }
    }
}
