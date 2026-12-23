package com.cosmic.vpplugin.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;

/** Una fila di pulsanti che va a capo quando la finestra e' stretta: {@link FlowLayout} da solo li taglia. */
final class WrapLayout extends FlowLayout {

    private static final long serialVersionUID = 1L;

    WrapLayout(int hgap, int vgap) { super(LEFT, hgap, vgap); }

    @Override
    public Dimension preferredLayoutSize(Container target) {
        int width = target.getWidth() == 0 ? Integer.MAX_VALUE : target.getWidth();
        Insets in = target.getInsets();
        int max = width - in.left - in.right - getHgap() * 2, x = 0, rowHeight = 0, height = 0, widest = 0;
        for (Component c : target.getComponents()) {
            if (!c.isVisible()) continue;
            Dimension d = c.getPreferredSize();
            if (x > 0 && x + getHgap() + d.width > max) {
                height += rowHeight + getVgap();
                x = 0;
                rowHeight = 0;
            }
            x += (x == 0 ? 0 : getHgap()) + d.width;
            rowHeight = Math.max(rowHeight, d.height);
            widest = Math.max(widest, x);
        }
        return new Dimension(widest + in.left + in.right + getHgap() * 2, height + rowHeight + in.top + in.bottom + getVgap() * 2);
    }

    @Override public Dimension minimumLayoutSize(Container target) { return new Dimension(60, preferredLayoutSize(target).height); }
}
