package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.service.AnalysisState;
import com.cosmic.vpplugin.service.CosmicAiService;
import com.cosmic.vpplugin.service.CosmicAnalysisListener;
import com.cosmic.vpplugin.service.RunClock;
import com.cosmic.vpplugin.service.TechLog;
import com.cosmic.vpplugin.settings.CosmicSettings;

import javax.swing.JComponent;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;

/**
 * Il pannello ridotto a un pallino dentro la finestra di VP: si trascina, mostra l'andamento dell'analisi e con un clic riapre il pannello. Non
 * esce dalla finestra, dove coprirebbe le altre applicazioni, e la segue quando si sposta o cambia misura.
 * Riceve lo stato come osservatore, non come pannello: un'analisi che aspetta una scelta continua ad aspettare il pannello vero. Solo EDT.
 */
final class MiniDot implements CosmicAnalysisListener {

    enum Look { IDLE, RUNNING, NEEDED, DONE, FAILED, INTERRUPTED }

    static final int SIZE = 50;
    private static final int DRAG_THRESHOLD = 4;
    private static final Color DISC = new Color(28, 95, 168), RING = new Color(205, 213, 222);
    private static MiniDot current;

    /** Quanto sta dal bordo destro e da quello basso della finestra, se nessuno l'ha spostato. */
    static final Point CORNER = new Point(SIZE + 32, SIZE + 64);

    private final Window frame;
    private final JWindow window;
    private final Face face = new Face();
    /** Quanto dista il suo angolo in alto a sinistra dal bordo destro e da quello basso della finestra di VP. */
    private Point fromCorner = CosmicSettings.dotPosition() == null ? CORNER : CosmicSettings.dotPosition();
    private final ComponentAdapter follow = new ComponentAdapter() {
        @Override public void componentMoved(ComponentEvent e) { window.setLocation(place(fromCorner, home())); }
        @Override public void componentResized(ComponentEvent e) { window.setLocation(place(fromCorner, home())); }
    };
    private final Timer spin = new Timer(80, e -> { face.angle = (face.angle + 12) % 360; face.repaint(); });
    private String step = "";
    private long remainingMs = -1;
    private boolean remainingOfStep;

    /** @param owner la finestra di VP @param reopen riapre il pannello */
    static void show(Component owner, Runnable reopen) {
        close();
        current = new MiniDot(owner, reopen);
        CosmicAiService.getInstance().watch(current);
    }

    /** Il pannello e' di nuovo aperto, o il plugin si spegne. */
    static void close() {
        if (current == null) return;
        CosmicAiService.getInstance().watch(null);
        current.spin.stop();
        if (current.frame != null) current.frame.removeComponentListener(current.follow);
        current.window.dispose();
        current = null;
    }

    private MiniDot(Component owner, Runnable reopen) {
        frame = owner instanceof Window ? (Window) owner : owner == null ? null : SwingUtilities.getWindowAncestor(owner);
        window = new JWindow(frame);
        window.setSize(SIZE, SIZE);
        window.setContentPane(face);
        try {
            window.setShape(new Ellipse2D.Double(0, 0, SIZE, SIZE));
        } catch (UnsupportedOperationException e) {
            face.square = true;                       // il sistema non ha finestre sagomate: resta un quadrato
        }
        window.setLocation(place(fromCorner, home()));
        if (frame != null) frame.addComponentListener(follow);
        Mouse mouse = new Mouse(reopen);
        face.addMouseListener(mouse);
        face.addMouseMotionListener(mouse);
        describe();
        window.setVisible(true);
    }

    /** Dove mettere il pallino: sempre tutto dentro {@code home}. */
    static Point place(Point fromCorner, Rectangle home) {
        int x = home.x + home.width - fromCorner.x, y = home.y + home.height - fromCorner.y;
        return new Point(Math.max(home.x, Math.min(x, home.x + home.width - SIZE)), Math.max(home.y, Math.min(y, home.y + home.height - SIZE)));
    }

    /** La finestra di VP senza la cornice; se non si vede, lo schermo. */
    private Rectangle home() {
        if (frame == null || !frame.isShowing()) return GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        Rectangle b = frame.getBounds();
        Insets i = frame.getInsets();
        return new Rectangle(b.x + i.left, b.y + i.top, b.width - i.left - i.right, b.height - i.top - i.bottom);
    }

    // ------------------------------------------------------------------ andamento

    @Override public void onLog(String message) { }

    @Override
    public void onBusyStateChanged(boolean busy) {
        if (!busy) return;
        remainingMs = -1;
        step = Msg.get("dot.running");
        look(Look.RUNNING, -1);
    }

    @Override
    public void onProgress(int done, int total, String description) {
        step = Msg.get("dot.useCases", done, total);
        look(Look.RUNNING, total <= 0 ? -1 : Math.min(1, done / (double) total));
    }

    @Override
    public void onStructureProgress(String stage, int done, int total, long stageSeconds, long totalSeconds) {
        step = total <= 0 ? Msg.get("dot.reading") : Msg.get("dot.readingStep", done, total);
        look(Look.RUNNING, total <= 0 ? -1 : Math.min(1, done / (double) total));
    }

    @Override
    public void onTime(RunClock.Reading time) {
        remainingMs = time.remainingMs;
        remainingOfStep = time.stepOnly;
        describe();
    }

    @Override
    public void onPanelNeeded(boolean needed) {
        if (needed) look(Look.NEEDED, 1);
        else if (face.look == Look.NEEDED) look(Look.RUNNING, -1);
    }

    @Override public void onAnalysisFailed(Throwable error) { }

    @Override public void onAnalysisCompleted(CosmicJsonModel model, CosmicReport report) { describe(); }

    @Override
    public void onRunEnded(AnalysisState.Outcome outcome) {
        look(outcome == AnalysisState.Outcome.FAILED ? Look.FAILED : outcome == AnalysisState.Outcome.INTERRUPTED ? Look.INTERRUPTED
                : outcome == AnalysisState.Outcome.COMPLETED ? Look.DONE : Look.IDLE, 1);
    }

    private void look(Look look, double progress) {
        face.look = look;
        face.progress = progress;
        if (look == Look.RUNNING && progress < 0) spin.start();
        else spin.stop();
        describe();
        face.repaint();
    }

    private void describe() {
        String text;
        switch (face.look) {
            case RUNNING: text = step + (remainingMs < 0 ? "" : ". " + TimeText.left(remainingMs, remainingOfStep)); break;
            case NEEDED: text = Msg.get("dot.needed"); break;
            case FAILED: text = Msg.get("ui.end.failed"); break;
            case INTERRUPTED: text = Msg.get("ui.end.interrupted"); break;
            default:
                Integer cfp = CosmicAiService.getInstance().currentCfp();
                text = (face.look == Look.DONE ? Msg.get("dot.done") + " " : "") + (cfp == null ? Msg.get("dot.noModel") : Msg.get("dot.cfp", cfp));
        }
        face.setToolTipText(text + (text.endsWith(".") ? " " : ". ") + Msg.get("dot.click"));
    }

    // ------------------------------------------------------------------ mouse

    private final class Mouse extends MouseAdapter {
        private final Runnable reopen;
        private Point pressed, origin;
        private boolean dragged;

        Mouse(Runnable reopen) { this.reopen = reopen; }

        @Override
        public void mousePressed(MouseEvent e) {
            pressed = e.getLocationOnScreen();
            origin = window.getLocation();
            dragged = false;
        }

        @Override
        public void mouseDragged(MouseEvent e) {
            if (pressed == null) return;
            Point now = e.getLocationOnScreen();
            if (!dragged && pressed.distance(now) < DRAG_THRESHOLD) return;
            dragged = true;
            Rectangle home = home();
            Point to = new Point(origin.x + now.x - pressed.x, origin.y + now.y - pressed.y);
            window.setLocation(place(new Point(home.x + home.width - to.x, home.y + home.height - to.y), home));
        }

        @Override
        public void mouseReleased(MouseEvent e) {
            if (pressed == null) return;
            pressed = null;
            if (dragged) {
                Rectangle home = home();
                fromCorner = new Point(home.x + home.width - window.getX(), home.y + home.height - window.getY());
                CosmicSettings.saveDotPosition(fromCorner);
            } else if (SwingUtilities.isLeftMouseButton(e)) {
                try {
                    reopen.run();
                } catch (RuntimeException x) {
                    TechLog.error("Pannello non riaperto dal pallino", x);
                }
            }
        }
    }

    // ------------------------------------------------------------------ disegno

    static final class Face extends JComponent {
        private static final long serialVersionUID = 1L;
        Look look = Look.IDLE;
        /** Da 0 a 1; negativo = durata non nota, l'anello gira. */
        double progress = 1;
        int angle;
        boolean square;

        Face() {
            setPreferredSize(new Dimension(SIZE, SIZE));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = UiKit.smooth(g);
            g2.setColor(Color.WHITE);
            if (square) g2.fillRect(0, 0, getWidth(), getHeight());
            else g2.fillOval(0, 0, SIZE, SIZE);
            g2.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
            g2.setColor(RING);
            g2.draw(new Ellipse2D.Double(3.5, 3.5, SIZE - 7, SIZE - 7));
            if (look != Look.IDLE) {
                g2.setColor(ringColor());
                double from = progress < 0 ? 90 - angle : 90, extent = progress < 0 ? -90 : -360 * progress;
                g2.draw(new Arc2D.Double(3.5, 3.5, SIZE - 7, SIZE - 7, from, extent, Arc2D.OPEN));
            }
            g2.setColor(DISC);
            g2.fill(new Ellipse2D.Double(7.5, 7.5, SIZE - 15, SIZE - 15));
            // un use case UML con dentro l'unita' di misura
            g2.setColor(Color.WHITE);
            g2.fill(new Ellipse2D.Double(10.5, 16, SIZE - 21, SIZE - 32));
            g2.setColor(DISC);
            String text = look == Look.NEEDED ? "?" : "CFP";
            g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, look == Look.NEEDED ? 14 : 11));
            FontMetrics m = g2.getFontMetrics();
            g2.drawString(text, (SIZE - m.stringWidth(text)) / 2f, SIZE / 2f + (m.getAscent() - m.getDescent()) / 2f);
            g2.dispose();
        }

        private Color ringColor() {
            switch (look) {
                case FAILED: return new Color(200, 30, 30);
                case NEEDED: case INTERRUPTED: return new Color(226, 146, 0);
                default: return new Color(38, 150, 80);
            }
        }
    }
}
