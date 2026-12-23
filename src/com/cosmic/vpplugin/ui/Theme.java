package com.cosmic.vpplugin.ui;

import javax.swing.UIManager;
import java.awt.Color;

/**
 * I colori delle schede, presi dal tema di VP: sfondo e testo sono quelli della finestra, gli altri hanno una versione per il tema chiaro e
 * una per lo scuro. Il plugin non cambia mai il look-and-feel. {@link #refresh} si chiama quando si costruisce un pannello.
 */
final class Theme {

    private static volatile boolean dark = isDark();

    private Theme() { }

    static void refresh() { dark = isDark(); }

    static boolean dark() { return dark; }

    private static boolean isDark() {
        Color c = UIManager.getColor("Panel.background");
        return c != null && luminance(c) < 0.5;
    }

    static double luminance(Color c) { return (0.299 * c.getRed() + 0.587 * c.getGreen() + 0.114 * c.getBlue()) / 255; }

    private static Color pick(int light, int darkColor) { return new Color(dark ? darkColor : light); }

    private static Color ui(String key, int light, int darkColor) {
        Color c = UIManager.getColor(key);
        // un colore del look-and-feel che non va d'accordo con il tema (chiaro su chiaro) non si usa
        return c != null && (luminance(c) < 0.5) == (key.endsWith("oreground") != dark) ? new Color(c.getRGB()) : pick(light, darkColor);
    }

    /** Lo sfondo di testi, tabelle e grafici. */
    static Color surface() { return ui("Table.background", 0xffffff, 0x2b2d30); }
    static Color text() { return ui("Label.foreground", 0x191919, 0xe4e4e4); }
    static Color hint() { return pick(0x5a5a5a, 0xa9adb3); }
    static Color line() { return pick(0xdcdcdc, 0x45484d); }

    static Color errorText() { return pick(0xa00000, 0xff9d97); }
    static Color errorBack() { return pick(0xffe4e2, 0x4e2b2b); }
    static Color warningText() { return pick(0x7a4800, 0xf2c46d); }
    static Color warningBack() { return pick(0xfff2cc, 0x4a3d20); }
    static Color goodText() { return pick(0x006c10, 0x6fcf7f); }
    static Color goodBack() { return pick(0xe3f4e6, 0x24402b); }

    static Color areaBack() { return pick(0xe8eef6, 0x353b45); }
    static Color editedBack() { return pick(0xdeecff, 0x2a3c55); }
    static Color foundBack() { return pick(0xffea8c, 0x6b5a14); }
    static Color mineBubble() { return pick(0xd6e6fa, 0x2c4566); }
    static Color theirBubble() { return pick(0xeeeeee, 0x3a3d42); }

    /** Le barre dei grafici e il passo in corso. */
    static Color accent() { return pick(0x2370cd, 0x4a90e8); }
    static Color accentSoft() { return pick(0xdbe8f8, 0x2f4259); }

    /**
     * Il colore di un movimento. Accompagna sempre la lettera, non la sostituisce. Le due quaterne sono controllate per chi confonde i
     * colori: distanza minima fra due qualsiasi 8,2 sul chiaro e 7,6 sullo scuro (deuteranopia), contrasto con lo sfondo almeno 3:1.
     */
    static Color movement(String type) {
        switch (type == null ? "" : type) {
            case "E": return pick(0x0a8f5b, 0x1fa97a);
            case "X": return pick(0xc9540a, 0xd9661a);
            case "R": return pick(0x2370cd, 0x4a90e8);
            case "W": return pick(0xb0257d, 0xc9489a);
            default: return pick(0x787878, 0x8a8f96);
        }
    }
}
