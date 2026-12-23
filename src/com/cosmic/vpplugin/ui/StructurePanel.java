package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.calculator.CosmicCalculator.AreaReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.CosmicAiService.ManualField;
import com.cosmic.vpplugin.ui.StructureRows.Filter;
import com.cosmic.vpplugin.ui.StructureRows.Kind;
import com.cosmic.vpplugin.ui.StructureRows.Row;
import com.cosmic.vpplugin.ui.StructureRows.State;
import com.cosmic.vpplugin.ui.StructureRows.StateFilter;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellEditor;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** La scheda Struttura COSMIC: la tabella ad albero della misura, che si corregge sul posto, e sotto il testo da cui viene ogni riga. */
final class StructurePanel {

    interface Actions {
        /** @return false se il valore e' uguale o non valido */
        boolean edit(String ucId, String fpId, int step, ManualField field, String value);

        /** @return false se lo use case non c'e' nel progetto aperto */
        boolean showInVp(String ucId);
    }

    static final int ITEM = 0, TYPE = 1, GROUP = 2, OBJECT = 3, USER = 4, EVENT = 5, CFP = 6, STATE = 7;
    private static final String[] COLUMNS = {"struct.col.item", "report.col.type", "struct.col.group", "struct.col.object", "struct.col.user",
            "struct.col.event", "struct.col.cfp", "struct.col.state"};
    private static final int[] WIDTHS = {350, 70, 125, 125, 110, 130, 45, 95};
    private static final String[] TYPES = {"E", "X", "R", "W"};
    private static final Color AREA_BACK = new Color(232, 238, 246), EDITED_BACK = new Color(222, 236, 255), FOUND_BACK = new Color(255, 234, 140);

    private final Actions actions;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextField search = new JTextField(16);
    private final JComboBox<String> type = new JComboBox<>(new String[]{Msg.get("struct.type.all"), word("E"), word("X"), word("R"), word("W"), word("")});
    private final JComboBox<String> state = new JComboBox<>(new String[]{Msg.get("struct.show.all"), Msg.get("struct.show.toCheck"), Msg.get("struct.show.edited")});
    private final JLabel totals = new JLabel(" "), message = UiKit.hint(" "), sourceTitle = new JLabel(" ");
    private final JTextPane source = UiKit.readOnlyText();
    private final JPanel root = new JPanel(new BorderLayout(6, 6));

    private final Map<String, UseCase> useCases = new LinkedHashMap<>();
    private CosmicReport report;
    /** Righe aperte: quelle scelte senza filtri e quelle del filtro in corso, che si buttano quando il filtro si toglie. */
    private final Set<String> open = new HashSet<>(), knownAreas = new HashSet<>();
    private Set<String> openFiltered = new HashSet<>();
    private StructureRows shown = new StructureRows(useCases, null, filter(), open, false);
    private boolean editable, editing, rebuilding, refreshPending;

    StructurePanel(Actions actions, JComponent... tools) {
        this.actions = actions;
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        for (JComponent t : tools) top.add(t);
        top.add(new JLabel(Msg.get("struct.search")));
        top.add(search);
        top.add(type);
        top.add(state);
        top.add(button("struct.openAll", () -> openAll(true)));
        top.add(button("struct.closeAll", () -> openAll(false)));
        root.add(top, BorderLayout.NORTH);

        configureTable();
        totals.setFont(totals.getFont().deriveFont(Font.BOLD, 12f));
        JPanel under = new JPanel(new BorderLayout(6, 2));
        under.add(totals, BorderLayout.CENTER);
        under.add(message, BorderLayout.SOUTH);
        JPanel upper = new JPanel(new BorderLayout(4, 4));
        upper.add(new JScrollPane(table), BorderLayout.CENTER);
        upper.add(under, BorderLayout.SOUTH);

        sourceTitle.setFont(sourceTitle.getFont().deriveFont(Font.BOLD, 12f));
        source.setFont(new Font(Font.DIALOG, Font.PLAIN, 12));
        JPanel lower = new JPanel(new BorderLayout(4, 4));
        lower.add(sourceTitle, BorderLayout.NORTH);
        lower.add(new JScrollPane(source), BorderLayout.CENTER);
        lower.setPreferredSize(new Dimension(400, 180));
        lower.setMinimumSize(new Dimension(100, 90));
        upper.setPreferredSize(new Dimension(400, 380));
        upper.setMinimumSize(new Dimension(100, 120));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, upper, lower);
        split.setResizeWeight(0.7);
        split.setContinuousLayout(true);
        split.setBorder(null);
        root.add(split, BorderLayout.CENTER);

        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { filterChanged(); }
            @Override public void removeUpdate(DocumentEvent e) { filterChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { filterChanged(); }
        });
        type.addActionListener(e -> filterChanged());
        state.addActionListener(e -> filterChanged());
        message.setText(Msg.get("struct.hint"));
        showSource();
    }

    JComponent component() { return root; }

    // ------------------------------------------------------------------ dati

    void clear() {
        useCases.clear();
        report = null;
        open.clear();
        knownAreas.clear();
        openFiltered.clear();
        refresh();
    }

    /** Uno use case appena misurato: gli altri restano come sono. */
    void update(UseCase uc, CosmicReport project) {
        useCases.put(uc.id, uc);
        report = project;
        refresh();
    }

    void show(List<UseCase> all, CosmicReport project) {
        useCases.clear();
        for (UseCase uc : all) useCases.put(uc.id, uc);
        report = project;
        refresh();
    }

    boolean isEmpty() { return useCases.isEmpty(); }

    /** Niente correzioni a mano mentre un'analisi scrive sul modello. */
    void setEditable(boolean on) { editable = on; }

    /** Conferma la cella che si sta scrivendo: senza Invio il valore non deve andare perso. */
    void commitEdit() {
        if (editing || !table.isEditing()) return;
        TableCellEditor e = table.getCellEditor();
        if (e != null && !e.stopCellEditing()) e.cancelCellEditing();
    }

    /** Le righe si rifanno quando nessuna cella e' in scrittura: la modifica appena confermata ripassa di qui dal modello. */
    private void refresh() {
        if (!editing && !table.isEditing()) {
            rebuild(false);
        } else if (!refreshPending) {
            refreshPending = true;
            SwingUtilities.invokeLater(() -> {
                refreshPending = false;
                commitEdit();
                rebuild(false);
            });
        }
    }

    private Filter filter() {
        int t = type.getSelectedIndex();
        return new Filter(search.getText(), t <= 0 ? null : t > TYPES.length ? "" : TYPES[t - 1], StateFilter.values()[Math.max(0, state.getSelectedIndex())]);
    }

    private void filterChanged() {
        commitEdit();
        openFiltered = new HashSet<>();
        rebuild(filter().active());
    }

    private void openAll(boolean on) {
        commitEdit();
        Set<String> keys = filter().active() ? openFiltered : open;
        keys.clear();
        rebuild(on);
    }

    private void rebuild(boolean openAll) {
        if (report != null) for (AreaReport a : report.areas) if (knownAreas.add(a.id)) open.add(StructureRows.areaKey(a.id));
        Filter f = filter();
        Row selected = selected();
        Rectangle view = table.getVisibleRect();
        shown = new StructureRows(useCases, report, f, f.active() ? openFiltered : open, openAll);
        rebuilding = true;
        try {
            model.fireTableDataChanged();
            int at = indexOf(selected);
            if (at >= 0) table.setRowSelectionInterval(at, at);
        } finally {
            rebuilding = false;
        }
        table.scrollRectToVisible(view);
        totals.setText(useCases.isEmpty() ? Msg.get("struct.empty") : Msg.get(f.active() ? "struct.totals.filtered" : "struct.totals",
                shown.useCases, shown.processes, shown.cfp, shown.entries, shown.exits, shown.reads, shown.writes, shown.repeated));
        showSource();
    }

    /** La riga di prima, o quella che la conteneva se ora e' chiusa o nascosta. */
    private int indexOf(Row old) {
        if (old == null) return -1;
        String[] keys = {old.key, old.fp == null ? null : "FP|" + old.uc.id + "|" + old.fp.fpId, old.uc == null ? null : "UC|" + old.uc.id};
        for (String k : keys) for (int i = 0; i < shown.rows.size(); i++) if (shown.rows.get(i).key.equals(k)) return i;
        return -1;
    }

    private Row selected() {
        int r = table.getSelectedRow();
        return r < 0 || r >= shown.rows.size() ? null : shown.rows.get(r);
    }

    private void toggle(Row r) {
        if (!r.expandable) return;
        commitEdit();
        Set<String> keys = filter().active() ? openFiltered : open;
        if (!keys.remove(r.key)) keys.add(r.key);
        rebuild(false);
    }

    // ------------------------------------------------------------------ tabella

    private void configureTable() {
        table.setRowHeight(22);
        table.setFillsViewportHeight(true);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.setGridColor(new Color(225, 225, 225));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setSurrendersFocusOnKeystroke(true);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.getTableHeader().setReorderingAllowed(false);
        for (int i = 0; i < WIDTHS.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(WIDTHS[i]);
        table.setDefaultRenderer(Object.class, new Cells());
        table.getColumnModel().getColumn(TYPE).setCellEditor(new DefaultCellEditor(
                new JComboBox<>(new String[]{word(""), word("E"), word("X"), word("R"), word("W")})));
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!rebuilding && !e.getValueIsAdjusting()) showSource();
        });
        table.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { clicked(e); }
        });
        arrowKey("selectPreviousColumn", false);
        arrowKey("selectNextColumn", true);
    }

    private void clicked(MouseEvent e) {
        int r = table.rowAtPoint(e.getPoint()), c = table.columnAtPoint(e.getPoint());
        if (r < 0 || !SwingUtilities.isLeftMouseButton(e)) return;
        Row row = shown.rows.get(r);
        int arrow = c == ITEM ? e.getX() - table.getCellRect(r, c, false).x - Arrow.left(row) : -1;
        if (row.expandable && arrow >= 0 && arrow <= Arrow.SIZE + 4) {
            if (e.getClickCount() == 1) toggle(row);
        } else if (e.getClickCount() == 2) {
            if (row.uc == null) toggle(row);
            else if (!model.isCellEditable(r, c)) say(actions.showInVp(row.uc.id) ? "struct.shown" : "struct.notShown", row.uc.id);
        }
    }

    /** Freccia a destra e a sinistra sulla prima colonna: aprono e chiudono la riga. */
    private void arrowKey(String name, boolean opens) {
        Action standard = table.getActionMap().get(name);
        table.getActionMap().put(name, new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(ActionEvent e) {
                Row r = selected();
                if (r != null && r.expandable && r.open != opens && table.getSelectedColumn() == ITEM) toggle(r);
                else if (standard != null) standard.actionPerformed(e);
            }
        });
    }

    private JButton button(String key, Runnable action) {
        JButton b = new JButton(Msg.get(key));
        b.addActionListener(e -> action.run());
        return b;
    }

    private void say(String key, Object... args) { message.setText(Msg.get(key, args)); }

    private static String word(String type) { return Msg.get("struct.type." + (type.isEmpty() ? "none" : type)); }

    private final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;

        @Override public int getRowCount() { return shown == null ? 0 : shown.rows.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int c) { return Msg.get(COLUMNS[c]); }

        @Override
        public boolean isCellEditable(int r, int c) {
            return editable && c >= TYPE && c <= USER && shown.rows.get(r).kind == Kind.MOVEMENT;
        }

        @Override
        public Object getValueAt(int r, int c) {
            Row row = shown.rows.get(r);
            switch (c) {
                case ITEM: return row.text;
                case TYPE: return row.kind == Kind.MOVEMENT ? word(row.type) : "";
                case GROUP: return row.dataGroup;
                case OBJECT: return row.object;
                case USER: return row.user;
                case EVENT: return row.event;
                case CFP: return row.cfp == null ? "" : row.cfp;
                default: return row.state.text();
            }
        }

        /** Il servizio ricalcola i CFP, aggiorna gli stereotipi in VP, salva nel progetto e ripubblica il modello. */
        @Override
        public void setValueAt(Object value, int r, int c) {
            if (!isCellEditable(r, c) || r >= shown.rows.size()) return;
            Row row = shown.rows.get(r);
            String text = value == null ? "" : value.toString().trim();
            if (text.equals(getValueAt(r, c)) && !(c == TYPE && row.sp.unmeasured)) return;
            ManualField field = c == TYPE ? ManualField.DATA_MOVEMENT : c == GROUP ? ManualField.DATA_GROUP
                    : c == OBJECT ? ManualField.OBJECT_OF_INTEREST : ManualField.FUNCTIONAL_USER;
            if (c == TYPE) text = movementOf(text);
            editing = true;
            try {
                say(actions.edit(row.uc.id, row.fp.fpId, row.sp.step, field, text) ? "struct.edited" : "struct.notEdited", row.uc.id, row.sp.step);
            } finally {
                editing = false;
            }
        }

        private String movementOf(String shownWord) {
            String[] sent = {"Entry", "Exit", "Read", "Write"};
            for (int i = 0; i < TYPES.length; i++) if (word(TYPES[i]).equals(shownWord)) return sent[i];
            return "No data movement";
        }
    }

    private final class Cells extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected, boolean hasFocus, int r, int c) {
            super.getTableCellRendererComponent(t, value, isSelected, hasFocus, r, c);
            Row row = shown.rows.get(r);
            boolean head = row.kind == Kind.AREA || row.kind == Kind.USE_CASE;
            setFont(t.getFont().deriveFont(row.kind == Kind.NOTE ? Font.ITALIC : head || c == TYPE ? Font.BOLD : Font.PLAIN));
            setIcon(c == ITEM ? new Arrow(row) : null);
            setHorizontalAlignment(c == CFP ? SwingConstants.RIGHT : SwingConstants.LEFT);
            if (!isSelected) {
                setBackground(row.state.toCheck() ? UiKit.WARNING_BACK : row.state == State.EDITED ? EDITED_BACK
                        : row.kind == Kind.AREA ? AREA_BACK : t.getBackground());
                setForeground(c == TYPE ? UiKit.movementColor(row.type) : c == STATE && row.state.toCheck() ? UiKit.WARNING_TEXT
                        : row.kind == Kind.NOTE || row.state == State.COUNTED ? UiKit.HINT : t.getForeground());
            }
            String text = String.valueOf(value);
            setToolTipText(c == STATE && row.tip != null ? row.tip : text.isEmpty() ? null : text);
            return this;
        }
    }

    /** Il rientro della riga e il triangolo che la apre, disegnato: i font di VP non hanno tutti i simboli. */
    private static final class Arrow implements Icon {
        static final int SIZE = 10;
        private final Row row;

        Arrow(Row row) { this.row = row; }

        static int left(Row row) { return 4 + row.depth() * 16; }

        @Override public int getIconWidth() { return left(row) + SIZE; }
        @Override public int getIconHeight() { return SIZE; }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            if (!row.expandable) return;
            Graphics2D g2 = UiKit.smooth(g);
            g2.setColor(c.getForeground());
            int l = x + left(row);
            if (row.open) g2.fillPolygon(new int[]{l, l + 9, l + 4}, new int[]{y + 3, y + 3, y + 8}, 3);
            else g2.fillPolygon(new int[]{l + 2, l + 7, l + 2}, new int[]{y, y + 5, y + 10}, 3);
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------ il testo da cui viene la riga

    private void showSource() {
        Row row = selected();
        source.setText("");
        if (row == null || row.uc == null) {
            sourceTitle.setText(Msg.get("struct.source"));
            write(Msg.get(useCases.isEmpty() ? "struct.source.none" : "struct.source.select"), hintStyle());
            source.setCaretPosition(0);
            return;
        }
        UseCase uc = row.uc;
        SubProcess sp = row.sp;
        if (sp != null && sp.inlinedFrom != null && useCases.containsKey(sp.inlinedFrom)) uc = useCases.get(sp.inlinedFrom);
        sourceTitle.setText(Msg.get("struct.source") + ": [" + uc.id + "] " + uc.name);
        if (row.kind == Kind.NOTE) write(row.text + "\n\n", null);
        if (uc != row.uc) write(Msg.get("struct.source.included", row.uc.id) + "\n", hintStyle());
        List<String> lines = new ArrayList<>(uc.mainScenario);
        lines.addAll(uc.exceptions);
        int found = sp == null ? -1 : lineOf(row, uc, lines);
        if (sp != null && found < 0) write(Msg.get("struct.source.notInText", sp.description) + "\n", hintStyle());
        if (lines.isEmpty()) write(Msg.get("struct.source.noText"), hintStyle());
        int at = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (i == uc.mainScenario.size()) write((i == 0 ? "" : "\n") + Msg.get("struct.source.other") + "\n", titleStyle());
            else if (i == 0) write(Msg.get("struct.source.main") + "\n", titleStyle());
            if (i == found) at = source.getDocument().getLength();
            write((i < uc.mainScenario.size() ? (i + 1) + ". " : "") + lines.get(i), i == found ? foundStyle() : null);
            write("\n", null);
        }
        source.setCaretPosition(at);
    }

    /** La riga del testo da cui viene il movimento: si allineano tutti i movimenti dello use case che vengono da quel testo. */
    static int lineOf(Row row, UseCase textOf, List<String> lines) {
        List<String> wanted = new ArrayList<>();
        int index = -1;
        for (FunctionalProcess fp : row.uc.functionalProcesses) {
            for (SubProcess sp : fp.subProcesses) {
                String from = sp.inlinedFrom == null ? row.uc.id : sp.inlinedFrom;
                if (!from.equals(textOf.id)) continue;
                if (sp == row.sp) index = wanted.size();
                wanted.add(sp.description);
            }
        }
        return index < 0 ? -1 : SentenceLocator.locate(lines, wanted)[index];
    }

    private void write(String text, SimpleAttributeSet style) {
        StyledDocument d = source.getStyledDocument();
        try {
            d.insertString(d.getLength(), text, style);
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SimpleAttributeSet titleStyle() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setBold(a, true);
        return a;
    }

    private static SimpleAttributeSet hintStyle() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, UiKit.HINT);
        StyleConstants.setItalic(a, true);
        return a;
    }

    private static SimpleAttributeSet foundStyle() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setBackground(a, FOUND_BACK);
        StyleConstants.setForeground(a, Color.BLACK);
        return a;
    }
}
