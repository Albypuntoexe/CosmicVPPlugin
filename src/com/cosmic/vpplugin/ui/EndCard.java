package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.AnalysisState.Outcome;
import com.cosmic.vpplugin.service.RunClock;
import com.cosmic.vpplugin.service.RunEnd;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextPane;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Il riquadro sopra il log quando un'analisi finisce: che cosa e' successo, che cosa fare, i pulsanti che ci portano. */
final class EndCard {

    enum Go { REVIEW, SUMMARY, EXPORT, RESUME, RESUME_READING, RETRY, SETTINGS, DOCUMENT, CLOSE }

    private final Consumer<Go> go;
    private final JPanel root = new JPanel(new BorderLayout(8, 4));
    private final JLabel title = new JLabel();
    private final JTextPane text = UiKit.textIn(root, 30);
    private final JPanel buttons = new JPanel(new WrapLayout(6, 0));

    EndCard(Consumer<Go> go) {
        this.go = go;
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 1));
        text.setOpaque(false);
        text.setBorder(null);
        text.setFont(new JLabel().getFont());
        buttons.setOpaque(false);
        JButton close = new JButton(Msg.get("end.close"));
        close.addActionListener(e -> go.accept(Go.CLOSE));
        JPanel corner = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        corner.setOpaque(false);
        corner.add(close);
        JPanel head = new JPanel(new BorderLayout(6, 0));
        head.setOpaque(false);
        head.add(title, BorderLayout.CENTER);
        head.add(corner, BorderLayout.EAST);
        root.add(head, BorderLayout.NORTH);
        root.add(text, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        root.setVisible(false);
    }

    JComponent component() { return root; }

    void hide() { root.setVisible(false); }

    void show(RunEnd end, int toReview, boolean canRetry) {
        boolean failed = end.outcome == Outcome.FAILED, done = end.outcome == Outcome.COMPLETED;
        Color ink = failed ? Theme.errorText() : done ? Theme.goodText() : Theme.warningText();
        root.setBackground(failed ? Theme.errorBack() : done ? Theme.goodBack() : Theme.warningBack());
        root.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 4, 0, 0, ink), BorderFactory.createEmptyBorder(8, 10, 8, 8)));
        title.setForeground(ink);
        text.setForeground(Theme.text());
        title.setText(title(end));
        text.setText(text(end, toReview));
        buttons.removeAll();
        for (Go g : actions(end, toReview, canRetry)) {
            JButton b = new JButton(Msg.get("end.go." + g));
            b.setOpaque(false);
            b.addActionListener(e -> go.accept(g));
            buttons.add(b);
        }
        root.setVisible(true);
        root.revalidate();
        root.repaint();
    }

    static String title(RunEnd end) {
        if (end.outcome == Outcome.FAILED) return Msg.get("ui.end.failed");
        if (!end.hasMeasure()) return Msg.get("ui.end.interrupted");
        if (end.millis == 0) return Msg.get("end.incomplete", end.cfp);
        return Msg.get(end.outcome == Outcome.COMPLETED ? "end.done" : "end.partial", end.cfp, RunClock.text(end.millis));
    }

    static String text(RunEnd end, int toReview) {
        String kept = end.reading ? Msg.get("end.reading") : "";
        if (end.outcome == Outcome.FAILED) return (end.reason + " " + kept).trim();
        if (!end.hasMeasure()) return end.reading ? kept : Msg.get("health.noChange");
        List<String> parts = new ArrayList<>();
        if (!end.reason.isEmpty()) parts.add(Character.toUpperCase(end.reason.charAt(0)) + end.reason.substring(1) + (end.reason.endsWith(".") ? "" : "."));
        parts.add(Msg.get("end.numbers", end.processes, end.useCases));
        if (end.missing > 0) parts.add(Msg.count("end.missing", end.missing));
        parts.add(toReview == 0 ? Msg.get("end.nothingToReview") : Msg.count("end.toReview", toReview));
        return String.join(" ", parts);
    }

    /** I passi che hanno senso adesso, il piu' utile per primo. */
    static List<Go> actions(RunEnd end, int toReview, boolean canRetry) {
        List<Go> out = new ArrayList<>();
        if (end.fix == RunEnd.Fix.SETTINGS) out.add(Go.SETTINGS);
        if (end.fix == RunEnd.Fix.DOCUMENT) out.add(Go.DOCUMENT);
        if (!end.hasMeasure()) {
            if (end.reading) out.add(Go.RESUME_READING);
            else if (canRetry && end.fix != RunEnd.Fix.DOCUMENT) out.add(Go.RETRY);
            return out;
        }
        if (end.missing > 0) out.add(Go.RESUME);
        if (toReview > 0) out.add(Go.REVIEW);
        out.add(Go.SUMMARY);
        out.add(Go.EXPORT);
        return out;
    }
}
