package com.cosmic.vpplugin.ui;

import javax.swing.JComponent;
import javax.swing.Scrollable;
import javax.swing.ToolTipManager;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;

/** Barre orizzontali con il nome a sinistra e il valore in fondo alla barra. Un clic porta alla voce. */
final class BarChart extends JComponent implements Scrollable {

    private static final long serialVersionUID = 1L;

    static final class Bar {
        final String label, value, tip;
        final int size;
        /** null = il colore dei grafici; altrimenti il tipo di movimento, con la sua lettera. */
        final String movement;
        final transient Runnable click;

        Bar(String label, int size, String value, String tip, String movement, Runnable click) {
            this.label = label;
            this.size = size;
            this.value = value;
            this.tip = tip;
            this.movement = movement;
            this.click = click;
        }
    }

    private final transient List<Bar> bars = new ArrayList<>();
    private int hover = -1;

    BarChart() {
        setFont(new javax.swing.JLabel().getFont().deriveFont(Font.PLAIN));
        ToolTipManager.sharedInstance().registerComponent(this);
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) { hover(at(e.getY())); }
            @Override public void mouseExited(MouseEvent e) { hover(-1); }
            @Override public void mouseClicked(MouseEvent e) {
                int i = at(e.getY());
                if (i >= 0 && bars.get(i).click != null) bars.get(i).click.run();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void show(List<Bar> now) {
        bars.clear();
        bars.addAll(now);
        hover = -1;
        revalidate();
        repaint();
    }

    private int row() { return getFontMetrics(getFont()).getHeight() + 9; }

    private int at(int y) {
        int i = y / row();
        return i >= 0 && i < bars.size() ? i : -1;
    }

    private void hover(int i) {
        if (i == hover) return;
        hover = i;
        setCursor(Cursor.getPredefinedCursor(i >= 0 && bars.get(i).click != null ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
        repaint();
    }

    @Override public String getToolTipText(MouseEvent e) {
        int i = at(e.getY());
        return i < 0 ? null : bars.get(i).tip;
    }

    @Override public Dimension getPreferredSize() { return new Dimension(300, Math.max(1, bars.size()) * row() + 2); }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = UiKit.smooth(g);
        g2.setColor(Theme.surface());
        g2.fillRect(0, 0, getWidth(), getHeight());
        FontMetrics m = g2.getFontMetrics(getFont());
        int row = row(), max = 1, names = 0, values = 0;
        for (Bar b : bars) {
            max = Math.max(max, b.size);
            names = Math.max(names, m.stringWidth(b.label) + (b.movement == null ? 0 : row));
            values = Math.max(values, m.stringWidth(b.value));
        }
        int left = 8 + Math.min(names, getWidth() * 45 / 100) + 8, room = Math.max(20, getWidth() - left - values - 16);
        g2.setFont(getFont());
        for (int i = 0; i < bars.size(); i++) {
            Bar b = bars.get(i);
            int y = i * row, thick = Math.min(24, row - 8), top = y + (row - thick) / 2;
            float base = y + (row + m.getAscent() - m.getDescent()) / 2f;
            if (i == hover) {
                g2.setColor(Theme.areaBack());
                g2.fillRect(0, y, getWidth(), row);
            }
            int x = 8;
            if (b.movement != null) {
                UiKit.Badge badge = new UiKit.Badge(b.movement, getFont());
                badge.paintIcon(this, g2, x, y + (row - badge.getIconHeight()) / 2);
                x += badge.getIconWidth() + 6;
            }
            g2.setColor(Theme.text());
            g2.drawString(fit(b.label, m, left - 8 - x), x, base);
            int length = b.size == 0 ? 0 : Math.max(3, Math.round(room * (b.size / (float) max)));
            Color fill = b.movement == null ? Theme.accent() : Theme.movement(b.movement);
            g2.setColor(fill);
            g2.fill(bar(left, top, length, thick));
            g2.setColor(Theme.text());
            g2.drawString(b.value, left + length + 6, base);
        }
        g2.setColor(Theme.line());
        if (!bars.isEmpty()) g2.drawLine(left - 1, 0, left - 1, bars.size() * row);
        g2.dispose();
    }

    /** Dritta dove comincia, arrotondata dove finisce il valore. */
    private static Path2D bar(int x, int y, int w, int h) {
        double r = Math.min(4, w / 2.0);
        Path2D p = new Path2D.Double();
        p.moveTo(x, y);
        p.lineTo(x + w - r, y);
        p.quadTo(x + w, y, x + w, y + r);
        p.lineTo(x + w, y + h - r);
        p.quadTo(x + w, y + h, x + w - r, y + h);
        p.lineTo(x, y + h);
        p.closePath();
        return p;
    }

    private static String fit(String s, FontMetrics m, int width) {
        if (m.stringWidth(s) <= width) return s;
        int n = s.length();
        while (n > 1 && m.stringWidth(s.substring(0, n) + "...") > width) n--;
        return s.substring(0, n).trim() + "...";
    }

    @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
    @Override public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) { return row(); }
    @Override public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) { return Math.max(row(), r.height - row()); }
    @Override public boolean getScrollableTracksViewportWidth() { return true; }
    @Override public boolean getScrollableTracksViewportHeight() { return getParent() != null && getParent().getHeight() > getPreferredSize().height; }
}
