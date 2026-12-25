package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.document.LlmStructureReader.ListedUseCase;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.MeasurementScope;
import com.cosmic.vpplugin.service.Pace;
import com.cosmic.vpplugin.service.RunClock;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Scelta dell'ambito di misura dopo il passo 1 della lettura della struttura. A destra gli use case letti dal documento, nell'ordine del
 * documento, con una casella ciascuno; a sinistra le sezioni che li contengono (i titoli del documento), con quanti ne sono scelti: la casella
 * di una sezione vale per tutti i suoi. La fase di strategia di COSMIC lascia lo scope a chi misura ([UML20] p. 172: "The Scope of a
 * measurement selects the set of FURs"; p. 196: "the measurement scope must be manually identified"): il plugin non lo deduce, ripropone solo
 * l'ultima scelta fatta sullo stesso documento. Gli use case lasciati fuori restano nel modello e nei diagrammi senza misura; gli inclusi di
 * uno use case in ambito si misurano comunque nel chiamante (C4). Lo scopo della misura non si chiede: e' scritto qui e nel report
 * (SPECIFICA C9). La versione del software (RULE 26 a) e' gia' compilata e si puo' cambiare. Solo EDT.
 */
final class MeasurementScopeDialog {

    private MeasurementScopeDialog() { }

    /**
     * Mostra il dialogo modale; null se l'utente annulla l'analisi.
     *
     * @param proposed le caselle e la versione di partenza
     * @param estimate quanto dura e quanto costa misurare N use case
     */
    static MeasurementScope choose(Component parent, List<ListedUseCase> useCases, MeasurementScope proposed, IntFunction<Pace.Estimate> estimate) {
        Window owner = parent == null ? null : (parent instanceof Window ? (Window) parent : javax.swing.SwingUtilities.getWindowAncestor(parent));
        JDialog d = new JDialog(owner, Msg.get("scope.title"), java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        final MeasurementScope[] result = {null};
        JButton ok = new JButton(Msg.get("scope.ok"));
        d.setContentPane(content(useCases, proposed, estimate, ok, scope -> {
            result[0] = scope;
            d.dispose();
        }));
        d.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        d.setPreferredSize(new Dimension(960, 620));
        d.pack();
        d.setLocationRelativeTo(owner);
        d.getRootPane().setDefaultButton(ok);
        d.setVisible(true);          // modale: ritorna alla chiusura
        return result[0];
    }

    private static String timeText(Pace.Estimate e) {
        return e.ms < 0 ? Msg.get("scope.time.unknown") : Msg.get("scope.time", RunClock.about(e.ms));
    }

    private static String costText(Pace.Estimate e) {
        return e.cost == null ? " " : Msg.get(e.own ? "scope.cost" : "scope.cost.typical", round(e.cost[0]), round(e.cost[1]), round(e.cost[2]));
    }

    /** Due cifre bastano: e' una stima. */
    private static String round(long n) {
        long unit = 1;
        while (n / unit >= 100) unit *= 10;
        return Msg.number((n + unit / 2) / unit * unit);
    }

    /** Il contenuto, senza finestra; {@code done} riceve la scelta, o null se si annulla. */
    static JPanel content(List<ListedUseCase> useCases, MeasurementScope proposed, IntFunction<Pace.Estimate> estimate, JButton ok, Consumer<MeasurementScope> done) {
        Choice choice = new Choice(useCases, proposed.positions);
        UseCases rows = new UseCases(choice);
        Sections sections = new Sections(choice);
        JTable table = table(rows, 60, 120, 420), side = table(sections, 40, 230, 70);
        side.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) rows.section(side.getSelectedRow());
        });
        JLabel info = new JLabel("<html><body style='width:640px'>" + Msg.get("scope.info", useCases.size(), Msg.get("report.purpose.value"))
                + (proposed.positions.size() < useCases.size() ? "<br><br>" + Msg.get("scope.last") : "") + "</body></html>");
        info.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JLabel count = new JLabel(), time = UiKit.hint(" "), cost = UiKit.hint(" ");     // due righe: su una sola il costo usciva dalla finestra
        count.setFont(count.getFont().deriveFont(Font.BOLD));
        JTextField version = new JTextField(proposed.softwareVersion), search = new JTextField(20);
        TextUndo.install(version);
        TextUndo.install(search);
        Supplier<MeasurementScope> now = () -> new MeasurementScope(choice.selected(), version.getText());
        Runnable refresh = () -> {
            MeasurementScope s = now.get();
            int n = choice.selectedCount();
            count.setText(Msg.get("scope.count", n, useCases.size()) + (s.softwareVersion.isEmpty() ? ". " + Msg.get("scope.needVersion") : ""));
            Pace.Estimate e = n == 0 ? null : estimate.apply(n);
            time.setText(e == null ? " " : timeText(e));
            cost.setText(e == null ? " " : costText(e));
            ok.setEnabled(s.complete());
        };
        choice.changed = () -> {
            rows.refresh(table);
            sections.refresh(side);
            refresh.run();
        };
        onChange(version, refresh);
        onChange(search, () -> rows.search(search.getText()));
        refresh.run();
        JButton all = new JButton(Msg.get("scope.all")), none = new JButton(Msg.get("scope.none")), cancel = new JButton(Msg.get("scope.cancel"));
        all.addActionListener(e -> choice.set(rows.positions(), true));
        none.addActionListener(e -> choice.set(rows.positions(), false));
        all.setToolTipText(Msg.get("scope.all.tip"));
        none.setToolTipText(Msg.get("scope.none.tip"));
        ok.addActionListener(e -> {
            if (now.get().complete()) done.accept(now.get());
        });
        cancel.addActionListener(e -> done.accept(null));

        JPanel tools = new JPanel(new WrapLayout(6, 4));
        tools.add(new JLabel(Msg.get("struct.search")));
        tools.add(search);
        tools.add(all);
        tools.add(none);
        JPanel list = new JPanel(new BorderLayout());
        list.add(tools, BorderLayout.NORTH);
        list.add(new JScrollPane(table), BorderLayout.CENTER);
        Component middle = list;
        if (choice.sections.size() > 1) {
            JScrollPane left = new JScrollPane(side);
            left.setPreferredSize(new Dimension(300, 200));
            left.setMinimumSize(new Dimension(140, 80));
            list.setMinimumSize(new Dimension(260, 80));
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, list);
            split.setContinuousLayout(true);
            split.setBorder(null);
            middle = split;
        }
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        right.add(cancel);
        right.add(ok);
        JPanel software = new JPanel(new BorderLayout(6, 0));
        software.setBorder(BorderFactory.createEmptyBorder(4, 8, 0, 8));
        software.add(new JLabel(Msg.get("scope.version")), BorderLayout.WEST);
        software.add(version, BorderLayout.CENTER);
        JPanel numbers = new JPanel(new BorderLayout());
        numbers.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        numbers.add(count, BorderLayout.NORTH);
        numbers.add(time, BorderLayout.CENTER);
        numbers.add(cost, BorderLayout.SOUTH);
        JPanel south = new JPanel(new BorderLayout());
        south.add(software, BorderLayout.NORTH);
        south.add(numbers, BorderLayout.CENTER);
        south.add(right, BorderLayout.EAST);
        JPanel root = new JPanel(new BorderLayout(4, 4));
        root.add(info, BorderLayout.NORTH);
        root.add(middle, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        return root;
    }

    private static void onChange(JTextField field, Runnable action) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { action.run(); }
            @Override public void removeUpdate(DocumentEvent e) { action.run(); }
            @Override public void changedUpdate(DocumentEvent e) { action.run(); }
        });
    }

    private static JTable table(AbstractTableModel model, int... widths) {
        JTable t = new JTable(model);
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        t.setRowHeight(UiKit.rowHeight(t));
        t.setFillsViewportHeight(true);
        t.setShowVerticalLines(false);
        t.setGridColor(Theme.line());
        t.getTableHeader().setReorderingAllowed(false);
        for (int i = 0; i < widths.length; i++) t.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        t.getColumnModel().getColumn(0).setMaxWidth(widths[0] * 2);
        t.setDefaultRenderer(String.class, new javax.swing.table.DefaultTableCellRenderer() {
            private static final long serialVersionUID = 1L;
            @Override
            public Component getTableCellRendererComponent(JTable all, Object value, boolean isSelected, boolean hasFocus, int r, int c) {
                super.getTableCellRendererComponent(all, value, isSelected, hasFocus, r, c);
                setToolTipText(String.valueOf(value));
                return this;
            }
        });
        return t;
    }

    /** Quali use case si misurano, e le sezioni del documento nell'ordine in cui compaiono. */
    static final class Choice {
        final List<ListedUseCase> rows;
        final List<String> sections = new ArrayList<>();
        private final boolean[] on;
        private Runnable changed = () -> { };

        Choice(List<ListedUseCase> rows, Set<Integer> positions) {
            this.rows = new ArrayList<>(rows);
            this.on = new boolean[rows.size()];
            for (int i = 0; i < on.length; i++) {
                on[i] = positions.contains(rows.get(i).position);
                if (!sections.contains(section(i))) sections.add(section(i));
            }
        }

        String section(int r) { return String.join(" / ", rows.get(r).groups); }

        List<Integer> of(String section) {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < on.length; i++) if (section(i).equals(section)) out.add(i);
            return out;
        }

        int chosen(List<Integer> among) {
            int n = 0;
            for (int i : among) if (on[i]) n++;
            return n;
        }

        void set(List<Integer> which, boolean value) {
            for (int i : which) on[i] = value;
            changed.run();
        }

        int selectedCount() {
            int n = 0;
            for (boolean b : on) if (b) n++;
            return n;
        }

        Set<Integer> selected() {
            Set<Integer> s = new LinkedHashSet<>();
            for (int i = 0; i < on.length; i++) if (on[i]) s.add(rows.get(i).position);
            return s;
        }
    }

    /** Righe: [misura, id, nome], della sezione scelta e con il testo cercato. */
    static final class UseCases extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final transient Choice choice;
        private List<Integer> shown = new ArrayList<>();
        private String text = "", section;

        UseCases(Choice choice) {
            this.choice = choice;
            filter();
        }

        void search(String t) {
            text = t.trim().toLowerCase(Locale.ROOT);
            filter();
        }

        /** @param row la riga delle sezioni: 0 = tutto il documento */
        void section(int row) {
            section = row <= 0 ? null : choice.sections.get(row - 1);
            filter();
        }

        private void filter() {
            shown = new ArrayList<>();
            for (int i = 0; i < choice.rows.size(); i++) {
                ListedUseCase u = choice.rows.get(i);
                if (section != null && !section.equals(choice.section(i))) continue;
                if ((u.writtenId + "\n" + u.name).toLowerCase(Locale.ROOT).contains(text)) shown.add(i);
            }
            fireTableDataChanged();
        }

        List<Integer> positions() { return shown; }

        void refresh(JTable t) { if (!shown.isEmpty()) fireTableRowsUpdated(0, shown.size() - 1); }

        @Override public int getRowCount() { return shown.size(); }
        @Override public int getColumnCount() { return 3; }
        @Override public String getColumnName(int c) { return Msg.get(c == 0 ? "scope.col.measure" : c == 1 ? "scope.col.id" : "scope.col.name"); }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int r, int c) { return c == 0; }
        @Override public Object getValueAt(int r, int c) {
            int i = shown.get(r);
            return c == 0 ? (Object) choice.on[i] : c == 1 ? choice.rows.get(i).writtenId : choice.rows.get(i).name;
        }
        @Override public void setValueAt(Object v, int r, int c) { if (c == 0) choice.set(java.util.Collections.singletonList(shown.get(r)), Boolean.TRUE.equals(v)); }
    }

    /** Righe: tutto il documento, poi una per sezione: [misura, titolo, scelti su totale]. */
    static final class Sections extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final transient Choice choice;
        private final transient List<List<Integer>> members = new ArrayList<>();

        Sections(Choice choice) {
            this.choice = choice;
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < choice.rows.size(); i++) all.add(i);
            members.add(all);
            for (String s : choice.sections) members.add(choice.of(s));
        }

        void refresh(JTable t) { fireTableRowsUpdated(0, members.size() - 1); }

        @Override public int getRowCount() { return members.size(); }
        @Override public int getColumnCount() { return 3; }
        @Override public String getColumnName(int c) { return c == 0 ? "" : Msg.get(c == 1 ? "scope.col.section" : "scope.col.count"); }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int r, int c) { return c == 0; }
        @Override public Object getValueAt(int r, int c) {
            int total = members.get(r).size(), n = choice.chosen(members.get(r));
            if (c == 0) return n == total;
            if (c == 2) return Msg.get("sum.of", n, total);
            String title = r == 0 ? Msg.get("scope.wholeDocument") : choice.sections.get(r - 1);
            return title.isEmpty() ? Msg.get("scope.noSection") : title;
        }
        @Override public void setValueAt(Object v, int r, int c) { if (c == 0) choice.set(members.get(r), Boolean.TRUE.equals(v)); }
    }
}
