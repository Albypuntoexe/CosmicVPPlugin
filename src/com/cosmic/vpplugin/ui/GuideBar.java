package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;

import javax.swing.JComponent;
import javax.swing.ToolTipManager;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Consumer;

/** Il percorso in testa al pannello: Documento, Ambito, Misura, Revisione, Esportazione. Il passo in corso e' evidenziato; si va solo dove ha senso. */
final class GuideBar extends JComponent {

    private static final long serialVersionUID = 1L;

    enum Step { DOCUMENT, SCOPE, MEASURE, REVIEW, EXPORT }

    /** Dove si e': dipende solo da questi fatti. */
    static final class Where {
        boolean document, busy, choosingScope, measuring, model, exported;
        int toReview;

        Step current() {
            if (busy) return choosingScope ? Step.SCOPE : measuring ? Step.MEASURE : Step.DOCUMENT;
            if (document && !model) return Step.SCOPE;
            if (!model) return Step.DOCUMENT;
            return toReview > 0 ? Step.REVIEW : Step.EXPORT;
        }

        boolean done(Step s) {
            switch (s) {
                case DOCUMENT: return busy ? choosingScope || measuring : model || document;
                case SCOPE: return busy ? measuring : model;
                case MEASURE: return !busy && model;
                case REVIEW: return !busy && model && toReview == 0;
                default: return !busy && model && exported;
            }
        }

        /** I passi su cui un clic porta da qualche parte. */
        Set<Step> open() {
            Set<Step> s = EnumSet.of(Step.DOCUMENT);
            if (busy || document) s.add(Step.MEASURE);
            if (model && !busy) s.addAll(EnumSet.of(Step.MEASURE, Step.REVIEW, Step.EXPORT));
            return s;
        }
    }

    private Where where = new Where();
    private Step hover;

    GuideBar(Consumer<Step> go) {
        setFont(new javax.swing.JLabel().getFont());
        ToolTipManager.sharedInstance().registerComponent(this);
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) { hover(at(e.getX())); }
            @Override public void mouseExited(MouseEvent e) { hover(null); }
            @Override public void mouseClicked(MouseEvent e) {
                Step s = at(e.getX());
                if (s != null && where.open().contains(s)) go.accept(s);
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void show(Where w) {
        where = w;
        repaint();
    }

    Where where() { return where; }

    private void hover(Step s) {
        if (s == hover) return;
        hover = s;
        setCursor(Cursor.getPredefinedCursor(s != null && where.open().contains(s) ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
        repaint();
    }

    private Step at(int x) {
        int i = x * Step.values().length / Math.max(1, getWidth());
        return i < 0 || i >= Step.values().length ? null : Step.values()[i];
    }

    @Override public String getToolTipText(MouseEvent e) {
        Step s = at(e.getX());
        return s == null ? null : Msg.get("guide." + s + ".tip");
    }

    @Override public Dimension getPreferredSize() { return new Dimension(500, getFontMetrics(getFont()).getHeight() + 20); }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = UiKit.smooth(g);
        Step[] all = Step.values();
        Step current = where.current();
        int h = getHeight(), d = getFontMetrics(getFont()).getHeight() + 6;
        for (int i = 0; i < all.length; i++) {
            Step s = all[i];
            int x = getWidth() * i / all.length, w = getWidth() * (i + 1) / all.length - x;
            boolean now = s == current, done = where.done(s), can = where.open().contains(s);
            if (now || s == hover && can) {
                g2.setColor(now ? Theme.accentSoft() : Theme.areaBack());
                g2.fillRoundRect(x + 2, 3, w - 4, h - 6, 10, 10);
            }
            g2.setFont(getFont().deriveFont(now ? Font.BOLD : Font.PLAIN));
            FontMetrics m = g2.getFontMetrics();
            String text = Msg.get("guide." + s) + (s == Step.REVIEW && where.model && where.toReview > 0 ? " (" + where.toReview + ")" : "");
            text = UiKit.shorten(text, m, w - d - 20);                           // un pannello stretto: finisce con i puntini, non sotto il cerchio dopo
            int left = x + Math.max(8, (w - d - 8 - m.stringWidth(text)) / 2), top = (h - d) / 2;
            Color ring = now || done ? Theme.accent() : Theme.hint();
            g2.setColor(ring);
            if (now || done) g2.fillOval(left, top, d, d);
            else g2.drawOval(left, top, d - 1, d - 1);
            g2.setColor(now || done ? Color.WHITE : ring);
            if (done && !now) {
                g2.setStroke(new java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                g2.drawPolyline(new int[]{left + d * 3 / 10, left + d * 45 / 100, left + d * 7 / 10}, new int[]{top + d / 2, top + d * 66 / 100, top + d * 35 / 100}, 3);
                g2.setStroke(new java.awt.BasicStroke(1f));
            } else {
                String n = String.valueOf(i + 1);
                g2.drawString(n, left + (d - m.stringWidth(n)) / 2f, top + (d + m.getAscent() - m.getDescent()) / 2f);
            }
            g2.setColor(now || can ? Theme.text() : Theme.hint());
            g2.drawString(text, left + d + 8, (h + m.getAscent() - m.getDescent()) / 2f);
        }
        g2.dispose();
    }
}
