package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.document.LlmStructureReader;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.MeasurementScope;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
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
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Scelta dell'ambito di misura dopo il passo 1 della lettura della struttura. L'elenco degli use case letti dal
 * documento, nell'ordine del documento, con la sezione che li contiene (i titoli del documento); una casella per use case, tutte spuntate. La
 * fase di strategia di COSMIC lascia lo scope a chi misura ([UML20] p. 172: "The Scope of a measurement selects the set of FURs"; p. 196:
 * "the measurement scope must be manually identified"): il plugin non lo deduce. Gli use case lasciati fuori restano nel modello e nei
 * diagrammi senza misura; gli inclusi di uno use case in ambito si misurano comunque nel chiamante (C4). Lo scopo della misura non si chiede:
 * e' scritto qui e nel report (SPECIFICA C9). La versione del software (RULE 26 a) e' gia' compilata e si puo' cambiare. Solo EDT.
 */
final class MeasurementScopeDialog {

    private MeasurementScopeDialog() { }

    /** Mostra il dialogo modale; null se l'utente annulla l'analisi. {@code proposed}: la versione di partenza. */
    static MeasurementScope choose(Component parent, List<LlmStructureReader.ListedUseCase> useCases, MeasurementScope proposed) {
        Window owner = parent == null ? null : (parent instanceof Window ? (Window) parent : javax.swing.SwingUtilities.getWindowAncestor(parent));
        JDialog d = new JDialog(owner, Msg.get("scope.title"), java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        final MeasurementScope[] result = {null};
        JButton ok = new JButton(Msg.get("scope.ok"));
        d.setContentPane(content(useCases, proposed, ok, scope -> {
            result[0] = scope;
            d.dispose();
        }));
        d.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        d.setPreferredSize(new Dimension(880, 560));
        d.pack();
        d.setLocationRelativeTo(owner);
        d.getRootPane().setDefaultButton(ok);
        d.setVisible(true);          // modale: ritorna alla chiusura
        return result[0];
    }

    /** Il contenuto, senza finestra; {@code done} riceve la scelta, o null se si annulla. */
    static JPanel content(List<LlmStructureReader.ListedUseCase> useCases, MeasurementScope proposed, JButton ok, Consumer<MeasurementScope> done) {
        Model model = new Model(useCases);
        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.getColumnModel().getColumn(0).setMaxWidth(70);
        table.getColumnModel().getColumn(1).setPreferredWidth(260);
        table.getColumnModel().getColumn(2).setPreferredWidth(110);
        table.getColumnModel().getColumn(3).setPreferredWidth(300);
        JLabel info = new JLabel("<html><body style='width:620px'>" + Msg.get("scope.info", useCases.size(), Msg.get("report.purpose.value")) + "</body></html>");
        info.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JLabel count = new JLabel();
        JTextField version = new JTextField(proposed.softwareVersion);
        Supplier<MeasurementScope> choice = () -> new MeasurementScope(model.selected(), version.getText());
        Runnable refresh = () -> {
            MeasurementScope now = choice.get();
            count.setText(Msg.get("scope.count", model.selectedCount(), useCases.size())
                    + (now.softwareVersion.isEmpty() ? ". " + Msg.get("scope.needVersion") : ""));
            ok.setEnabled(now.complete());
        };
        model.addTableModelListener(e -> refresh.run());
        version.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refresh.run(); }
            @Override public void removeUpdate(DocumentEvent e) { refresh.run(); }
            @Override public void changedUpdate(DocumentEvent e) { refresh.run(); }
        });
        refresh.run();
        JButton all = new JButton(Msg.get("scope.all")), none = new JButton(Msg.get("scope.none")), section = new JButton(Msg.get("scope.section")),
                cancel = new JButton(Msg.get("scope.cancel"));
        all.addActionListener(e -> model.setAll(true));
        none.addActionListener(e -> model.setAll(false));
        section.addActionListener(e -> {
            Set<String> groups = new LinkedHashSet<>();
            for (int r : table.getSelectedRows()) groups.add(model.group(table.convertRowIndexToModel(r)));
            if (!groups.isEmpty()) model.keepGroups(groups);
        });
        ok.addActionListener(e -> {
            if (choice.get().complete()) done.accept(choice.get());
        });
        cancel.addActionListener(e -> done.accept(null));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT));
        left.add(all);
        left.add(none);
        left.add(section);
        left.add(count);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        right.add(cancel);
        right.add(ok);
        JPanel software = new JPanel(new BorderLayout(6, 0));
        software.setBorder(BorderFactory.createEmptyBorder(4, 8, 0, 8));
        software.add(new JLabel(Msg.get("scope.version")), BorderLayout.WEST);
        software.add(version, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.add(software, BorderLayout.NORTH);
        south.add(left, BorderLayout.WEST);
        south.add(right, BorderLayout.EAST);
        JPanel root = new JPanel(new BorderLayout(4, 4));
        root.add(info, BorderLayout.NORTH);
        root.add(new JScrollPane(table), BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        return root;
    }

    /** Righe: [misura, sezione, id, nome]. */
    private static final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final List<LlmStructureReader.ListedUseCase> rows;
        private final boolean[] on;

        Model(List<LlmStructureReader.ListedUseCase> rows) {
            this.rows = new ArrayList<>(rows);
            this.on = new boolean[rows.size()];
            java.util.Arrays.fill(on, true);
        }

        String group(int r) {
            List<String> g = rows.get(r).groups;
            return g.isEmpty() ? "" : String.join(" / ", g);
        }

        void setAll(boolean v) {
            java.util.Arrays.fill(on, v);
            fireTableDataChanged();
        }

        void keepGroups(Set<String> groups) {
            for (int r = 0; r < rows.size(); r++) on[r] = groups.contains(group(r));
            fireTableDataChanged();
        }

        int selectedCount() {
            int n = 0;
            for (boolean b : on) if (b) n++;
            return n;
        }

        Set<Integer> selected() {
            Set<Integer> s = new LinkedHashSet<>();
            for (int r = 0; r < rows.size(); r++) if (on[r]) s.add(rows.get(r).position);
            return s;
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return 4; }

        @Override
        public String getColumnName(int c) {
            switch (c) {
                case 0: return Msg.get("scope.col.measure");
                case 1: return Msg.get("scope.col.section");
                case 2: return "ID";
                default: return "Use case";
            }
        }

        @Override
        public Class<?> getColumnClass(int c) {
            return c == 0 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int r, int c) {
            return c == 0;
        }

        @Override
        public Object getValueAt(int r, int c) {
            LlmStructureReader.ListedUseCase u = rows.get(r);
            switch (c) {
                case 0: return on[r];
                case 1: return group(r);
                case 2: return u.writtenId;
                default: return u.name;
            }
        }

        @Override
        public void setValueAt(Object v, int r, int c) {
            if (c == 0) {
                on[r] = Boolean.TRUE.equals(v);
                fireTableRowsUpdated(r, r);
            }
        }
    }
}
