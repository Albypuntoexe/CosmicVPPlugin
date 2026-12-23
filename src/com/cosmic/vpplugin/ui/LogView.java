package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;

import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.Font;
import java.util.List;
import java.util.regex.Pattern;

/** Il log dell'analisi: errori e avvisi hanno testo e fondo colorati, il risultato e' in grassetto. */
final class LogView {

    enum Level { NORMAL, WARNING, ERROR, RESULT }

    private static final int MAX_CHARS = 200_000;
    static final String[] ERRORS = {"log.error", "log.ucFailed", "log.notMeasured", "log.exportFailed", "log.persistFailed", "log.dataUnreadable",
            "log.modelUnusable", "log.modelUnreadable"};
    static final String[] WARNINGS = {"llm.retry", "llm.slow", "llm.busy", "llm.refused", "log.toCheck", "log.unmeasured", "log.violations", "log.notReached",
            "log.interrupted", "log.cancelled", "log.noSpecification", "log.keptMeasure", "log.drawFailed", "log.runDiscarded", "log.replyDiscarded",
            "log.openFailed", "log.noFile", "log.nothingToExport", "log.waitChat", "log.waitRun", "log.state.busy", "log.state.scopeWaits",
            "health.context", "health.notListed", "ui.data.removeRefused"};
    static final String[] RESULTS = {"log.done"};

    private static final Pattern ERROR = anyOf(ERRORS), WARNING = anyOf(WARNINGS), RESULT = anyOf(RESULTS);

    private final JTextPane pane = UiKit.readOnlyText();
    private final JScrollPane scroll = new JScrollPane(pane);

    LogView() {
        pane.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
    }

    JComponent component() { return scroll; }
    JComponent pane() { return pane; }

    void add(String line) {
        StyledDocument doc = pane.getStyledDocument();
        try {
            if (doc.getLength() > MAX_CHARS) doc.remove(0, doc.getLength() - MAX_CHARS / 2);
            doc.insertString(doc.getLength(), line, style(levelOf(line)));
            doc.insertString(doc.getLength(), "\n", null);
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
        pane.setCaretPosition(doc.getLength());
    }

    void show(List<String> lines) {
        pane.setText("");
        for (String l : lines) add(l);
    }

    /** Il tipo di una riga "[ora] messaggio", riconosciuto dal testo del messaggio in tutte le lingue: vale anche per i log salvati. */
    static Level levelOf(String line) {
        String message = line.replaceFirst("^\\[\\d\\d:\\d\\d:\\d\\d\\] ", "");
        if (ERROR.matcher(message).matches()) return Level.ERROR;
        if (WARNING.matcher(message).matches()) return Level.WARNING;
        return RESULT.matcher(message).matches() ? Level.RESULT : Level.NORMAL;
    }

    private static Pattern anyOf(String[] keys) {
        StringBuilder sb = new StringBuilder();
        for (String key : keys) {
            for (String text : Msg.inAllLanguages(key)) {
                sb.append(sb.length() == 0 ? "" : "|").append("\\Q").append(text.replaceAll("\\{\\d\\}", "\\\\E.*\\\\Q")).append("\\E");
            }
        }
        return Pattern.compile(sb.toString(), Pattern.DOTALL);
    }

    private static SimpleAttributeSet style(Level level) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        if (level == Level.ERROR) {
            StyleConstants.setForeground(a, Theme.errorText());
            StyleConstants.setBackground(a, Theme.errorBack());
        } else if (level == Level.WARNING) {
            StyleConstants.setForeground(a, Theme.warningText());
            StyleConstants.setBackground(a, Theme.warningBack());
        } else if (level == Level.RESULT) {
            StyleConstants.setBold(a, true);
        }
        return a;
    }
}
