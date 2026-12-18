package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.document.LlmStructureReader;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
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

/**
 * v10.0 (fase 2, SPECIFICA C8) - Scelta dell'ambito di misura dopo il passo 1 della lettura della struttura. L'elenco degli use case letti dal
 * documento, nell'ordine del documento, con la sezione che li contiene (i titoli del documento); una casella per use case, tutte spuntate. La
 * fase di strategia di COSMIC lascia lo scope a chi misura ([UML20] p. 172: "The Scope of a measurement selects the set of FURs"; p. 196:
 * "the measurement scope must be manually identified"): il plugin non lo deduce. Gli use case lasciati fuori restano nel modello e nei
 * diagrammi senza misura; gli inclusi di uno use case in ambito si misurano comunque nel chiamante (C4). Solo EDT.
 */
final class MeasurementScopeDialog {

    private MeasurementScopeDialog() { }

    /** Mostra il dialogo modale; restituisce le posizioni scelte, null se l'utente annulla l'analisi. */
    static Set<Integer> choose(Component parent, List<LlmStructureReader.ListedUseCase> useCases) {
        Window owner = parent == null ? null : (parent instanceof Window ? (Window) parent : javax.swing.SwingUtilities.getWindowAncestor(parent));
        JDialog d = new JDialog(owner, "Ambito di misura", java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        Model model = new Model(useCases);
        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.getColumnModel().getColumn(0).setMaxWidth(70);
        table.getColumnModel().getColumn(1).setPreferredWidth(260);
        table.getColumnModel().getColumn(2).setPreferredWidth(110);
        table.getColumnModel().getColumn(3).setPreferredWidth(300);
        JLabel info = new JLabel("<html>L'LLM ha letto " + useCases.size() + " use case. Scegli quali misurare (fase di strategia COSMIC: lo scope "
                + "lo decide chi misura). Quelli esclusi restano nel modello e nei diagrammi, senza misura; gli use case inclusi da uno use case "
                + "misurato si misurano comunque dentro di esso. La lettura delle relazioni continua su tutto il documento.</html>");
        info.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JLabel count = new JLabel();
        Runnable refresh = () -> count.setText(model.selectedCount() + " su " + useCases.size() + " da misurare");
        model.addTableModelListener(e -> refresh.run());
        refresh.run();
        JButton all = new JButton("Tutti"), none = new JButton("Nessuno"), section = new JButton("Solo le sezioni selezionate"),
                ok = new JButton("Misura"), cancel = new JButton("Annulla l'analisi");
        all.addActionListener(e -> model.setAll(true));
        none.addActionListener(e -> model.setAll(false));
        section.addActionListener(e -> {
            Set<String> groups = new LinkedHashSet<>();
            for (int r : table.getSelectedRows()) groups.add(model.group(table.convertRowIndexToModel(r)));
            if (!groups.isEmpty()) model.keepGroups(groups);
        });
        final Set<Integer>[] result = newResult();
        ok.addActionListener(e -> {
            result[0] = model.selected();
            d.dispose();
        });
        cancel.addActionListener(e -> {
            result[0] = null;
            d.dispose();
        });
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT));
        left.add(all);
        left.add(none);
        left.add(section);
        left.add(count);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        right.add(cancel);
        right.add(ok);
        JPanel south = new JPanel(new BorderLayout());
        south.add(left, BorderLayout.WEST);
        south.add(right, BorderLayout.EAST);
        JPanel root = new JPanel(new BorderLayout(4, 4));
        root.add(info, BorderLayout.NORTH);
        root.add(new JScrollPane(table), BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        d.setContentPane(root);
        d.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        d.setPreferredSize(new Dimension(880, 560));
        d.pack();
        d.setLocationRelativeTo(owner);
        d.getRootPane().setDefaultButton(ok);
        d.setVisible(true);          // modale: ritorna alla chiusura
        return result[0];
    }

    @SuppressWarnings("unchecked")
    private static Set<Integer>[] newResult() {
        return (Set<Integer>[]) new Set[1];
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
                case 0: return "Misura";
                case 1: return "Sezione del documento";
                case 2: return "Id";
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
