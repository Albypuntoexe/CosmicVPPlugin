package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.ReviewList.Item;
import com.cosmic.vpplugin.service.ReviewList.Severity;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/** La scheda "Da rivedere": che cosa controllare, dal piu' grave, con "Vai" e "Risolto". */
final class ReviewPanel {

    interface Actions {
        /** Mostra nella Struttura COSMIC lo use case, o la riga, della voce. */
        void go(Item item);
        void resolve(List<String> keys, boolean on);
        /** Apre il testo del documento sul punto della voce. */
        void document(Item item);
        boolean hasDocument();
    }

    private static final String[] COLUMNS = {"review.col.severity", "review.col.what", "review.col.useCase", "review.col.detail"};
    private static final int[] WIDTHS = {80, 230, 110, 520};

    private final Actions actions;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JCheckBox showResolved = new JCheckBox(Msg.get("review.showResolved"));
    private final JLabel count = new JLabel(" ");
    private final JTextPane detail = UiKit.readOnlyText();
    private final JButton go = new JButton(Msg.get("review.go")), done = new JButton(Msg.get("review.resolve"));
    private final CardLayout cards = new CardLayout();
    private final JPanel body = new JPanel(cards), root = new JPanel(new BorderLayout(6, 6));
    private List<Item> all = new ArrayList<>(), shown = new ArrayList<>();
    private boolean measured;

    ReviewPanel(Actions actions) {
        this.actions = actions;
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        count.setFont(count.getFont().deriveFont(Font.BOLD));
        showResolved.addActionListener(e -> rebuild());
        go.addActionListener(e -> go());
        done.addActionListener(e -> resolve());
        done.setToolTipText(Msg.get("review.resolve.tip"));
        JPanel top = new JPanel(new WrapLayout(8, 2));
        top.add(count);
        top.add(showResolved);
        root.add(top, BorderLayout.NORTH);

        table.setRowHeight(UiKit.rowHeight(table));
        table.setFillsViewportHeight(true);
        table.setShowVerticalLines(false);
        table.setGridColor(Theme.line());
        table.getTableHeader().setReorderingAllowed(false);
        table.setDefaultRenderer(Object.class, new Cells());
        for (int i = 0; i < WIDTHS.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(WIDTHS[i]);
        table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) showDetail(); });
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { if (e.getClickCount() == 2) go(); }
        });
        table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "go");
        table.getActionMap().put("go", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(ActionEvent e) { go(); }
        });
        detail.setFont(new JLabel().getFont());
        JPanel buttons = new JPanel(new WrapLayout(6, 2));
        buttons.add(go);
        buttons.add(done);
        JPanel below = new JPanel(new BorderLayout(4, 4));
        below.add(new JScrollPane(detail), BorderLayout.CENTER);
        below.add(buttons, BorderLayout.SOUTH);
        below.setPreferredSize(new Dimension(400, 150));
        below.setMinimumSize(new Dimension(100, 90));
        JScrollPane list = new JScrollPane(table);
        list.setPreferredSize(new Dimension(400, 380));
        list.setMinimumSize(new Dimension(100, 100));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, list, below);
        split.setResizeWeight(0.75);
        split.setContinuousLayout(true);
        split.setBorder(null);
        body.add(split, "list");
        body.add(UiKit.emptyState(Msg.get("struct.empty"), Msg.get("review.empty.text")), "empty");
        body.add(UiKit.emptyState(Msg.get("review.clean"), Msg.get("review.clean.text")), "clean");
        root.add(body, BorderLayout.CENTER);
        show(all, false);
    }

    JComponent component() { return root; }

    /** @param hasModel false = non c'e' ancora una misura: diverso da "niente da rivedere" */
    void show(List<Item> items, boolean hasModel) {
        all = items;
        measured = hasModel;
        rebuild();
    }

    private void rebuild() {
        List<String> selected = keys(selected());
        shown = new ArrayList<>();
        int resolved = 0;
        for (Item i : all) {
            if (i.resolved) resolved++;
            if (!i.resolved || showResolved.isSelected()) shown.add(i);
        }
        int before = table.getSelectedRow();
        model.fireTableDataChanged();
        for (int r = 0; r < shown.size(); r++) if (selected.contains(shown.get(r).key)) table.addRowSelectionInterval(r, r);
        // la voce risolta sparisce: si passa alla successiva
        if (table.getSelectedRow() < 0 && !shown.isEmpty()) table.setRowSelectionInterval(Math.max(0, Math.min(before, shown.size() - 1)), Math.max(0, Math.min(before, shown.size() - 1)));
        int open = all.size() - resolved;
        count.setText(!measured ? " " : Msg.count("review.count", open) + (resolved == 0 ? "" : " " + Msg.count("review.count.resolved", resolved)));
        showResolved.setVisible(resolved > 0);
        cards.show(body, !measured ? "empty" : shown.isEmpty() ? "clean" : "list");
        showDetail();
    }

    private List<Item> selected() {
        List<Item> out = new ArrayList<>();
        for (int r : table.getSelectedRows()) if (r < shown.size()) out.add(shown.get(r));
        return out;
    }

    private static List<String> keys(List<Item> items) {
        List<String> out = new ArrayList<>();
        for (Item i : items) out.add(i.key);
        return out;
    }

    private void showDetail() {
        List<Item> now = selected();
        Item one = now.size() == 1 ? now.get(0) : null;
        boolean document = one != null && one.useCase.isEmpty();                  // la voce riguarda il documento, non uno use case
        go.setText(Msg.get(document ? "review.document" : "review.go"));
        go.setEnabled(one != null && (!document || actions.hasDocument()));
        go.setToolTipText(Msg.get(!document ? "review.go.tip" : actions.hasDocument() ? "review.document.tip" : "review.document.none"));
        done.setEnabled(!now.isEmpty());
        done.setText(!now.isEmpty() && now.get(0).resolved ? Msg.get("review.reopen") : one != null && one.confirm != null ? one.confirm : Msg.get("review.resolve"));
        detail.setText(one == null ? now.isEmpty() ? "" : Msg.get("review.selected", now.size())
                : one.title + (one.useCase.isEmpty() ? "" : " [" + one.useCase + "]") + "\n" + one.text
                + (one.advice.isEmpty() ? "" : "\n\n" + Msg.get("report.col.suggestion") + ": " + one.advice));
        detail.setCaretPosition(0);
    }

    private void go() {
        List<Item> now = selected();
        if (now.size() != 1) return;
        if (!now.get(0).useCase.isEmpty()) actions.go(now.get(0));
        else if (actions.hasDocument()) actions.document(now.get(0));
    }

    private void resolve() {
        List<Item> now = selected();
        if (!now.isEmpty()) actions.resolve(keys(now), !now.get(0).resolved);
    }

    private final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        @Override public int getRowCount() { return shown == null ? 0 : shown.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int c) { return Msg.get(COLUMNS[c]); }
        @Override public Object getValueAt(int r, int c) {
            Item i = shown.get(r);
            return c == 0 ? Msg.get("review.severity." + i.severity) : c == 1 ? i.title : c == 2 ? i.useCase : i.text;
        }
    }

    private final class Cells extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected, boolean hasFocus, int r, int c) {
            super.getTableCellRendererComponent(t, value, isSelected, hasFocus, r, c);
            Item i = shown.get(r);
            setIcon(c == 0 ? new Mark(i.severity) : null);
            if (!isSelected) setForeground(i.resolved ? Theme.hint() : t.getForeground());
            String text = String.valueOf(value);
            setToolTipText(text.isEmpty() ? null : text);
            return this;
        }
    }

    /** La gravita' anche come forma: triangolo, rombo, cerchio. */
    private static final class Mark implements Icon {
        private final Severity severity;
        Mark(Severity severity) { this.severity = severity; }
        @Override public int getIconWidth() { return 14; }
        @Override public int getIconHeight() { return 12; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = UiKit.smooth(g);
            Color ink = severity == Severity.HIGH ? Theme.errorText() : severity == Severity.MEDIUM ? Theme.warningText() : Theme.hint();
            g2.setColor(ink);
            if (severity == Severity.HIGH) g2.fillPolygon(new int[]{x + 1, x + 7, x + 13}, new int[]{y + 11, y, y + 11}, 3);
            else if (severity == Severity.MEDIUM) g2.fillPolygon(new int[]{x + 1, x + 7, x + 13, x + 7}, new int[]{y + 6, y, y + 6, y + 12}, 4);
            else g2.drawOval(x + 2, y + 1, 9, 9);
            g2.dispose();
        }
    }
}
