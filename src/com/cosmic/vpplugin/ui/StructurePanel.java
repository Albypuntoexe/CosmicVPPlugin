package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.document.SentenceLocator;
import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.CosmicCalculator.AreaReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.CosmicAiService.Shown;
import com.cosmic.vpplugin.service.ConformityCheck;
import com.cosmic.vpplugin.service.ManualEdits;
import com.cosmic.vpplugin.service.ReviewStatus;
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
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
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
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** La scheda Struttura COSMIC: la tabella ad albero della misura, che si corregge sul posto, e sotto il testo da cui viene ogni riga. */
final class StructurePanel {

    interface Actions {
        /** La stessa correzione su piu' righe. @return false se non cambia niente */
        boolean edit(List<SubProcess> rows, ManualEdits.Field field, String value);

        /** @return false se non c'e' niente da annullare */
        boolean undo();
        boolean redo();
        boolean canUndo();
        boolean canRedo();
        Shown showInVp(String ucId);
        /** @param separate ripete un movimento del processo, e chi misura dichiara che i requisiti lo chiedono separato */
        boolean add(FunctionalProcess fp, SubProcess row, boolean separate);
        boolean review(List<FunctionalProcess> processes, boolean on);
        void remeasure(UseCase uc);
        /** Apre il diagramma di attivita' del processo; se non c'e' lo disegna. */
        Shown showActivity(UseCase uc, FunctionalProcess fp);
        /** false se nelle Impostazioni i diagrammi di attivita' sono spenti */
        boolean activityDiagrams();
    }

    static final int ITEM = 0, TYPE = 1, GROUP = 2, OBJECT = 3, USER = 4, EVENT = 5, CFP = 6, STATE = 7;
    private static final String[] COLUMNS = {"struct.col.item", "report.col.type", "struct.col.group", "struct.col.object", "struct.col.user",
            "struct.col.event", "struct.col.cfp", "struct.col.state"};
    private static final int[] WIDTHS = {350, 70, 125, 125, 110, 130, 45, 95};
    private static final String[] TYPES = {"E", "X", "R", "W"};
    /** Che cosa si manda al servizio per ogni tipo di {@link #TYPES}, e per "nessun movimento". */
    private static final String[] SENT = {"Entry", "Exit", "Read", "Write", "No data movement"};

    private final Actions actions;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextField search = new JTextField(16);
    private final JComboBox<String> type = new JComboBox<>(new String[]{Msg.get("struct.type.all"), word("E"), word("X"), word("R"), word("W"), word("")});
    private final JComboBox<String> state = new JComboBox<>(new String[]{Msg.get("struct.show.all"), Msg.get("struct.show.toCheck"), Msg.get("struct.show.edited"),
            Msg.get("struct.show.notReviewed")});
    private final JLabel totals = new JLabel(" "), message = UiKit.hint(" "), sourceTitle = new JLabel(" ");
    private final JTextPane source = UiKit.readOnlyText();
    private final JPanel root = new JPanel(new BorderLayout(6, 6));
    private final JButton undo = button("struct.undo", () -> history(true)), redo = button("struct.redo", () -> history(false));
    private final JButton add = button("struct.add", this::addMovement), reviewed = button("struct.review.on", this::review);
    private final JButton activity = button("struct.activity", this::showActivity);
    private final CardLayout cards = new CardLayout();
    private final JPanel body = new JPanel(cards);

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

        JPanel top = new JPanel(new WrapLayout(6, 2));
        for (JComponent t : tools) top.add(t);
        top.add(new JLabel(Msg.get("struct.search")));
        top.add(search);
        top.add(UiKit.wider(type));
        top.add(UiKit.wider(state));
        top.add(button("struct.openAll", () -> openAll(true)));
        top.add(button("struct.closeAll", () -> openAll(false)));
        undo.setToolTipText(Msg.get("struct.undo.tip"));
        redo.setToolTipText(Msg.get("struct.redo.tip"));
        top.add(undo);
        top.add(redo);
        add.setToolTipText(Msg.get("struct.add.tip"));
        reviewed.setToolTipText(Msg.get("struct.review.tip"));
        top.add(add);
        top.add(reviewed);
        top.add(activity);
        JButton copy = button("struct.copy", () -> copy(false));
        copy.setToolTipText(Msg.get("struct.copy.tip"));
        top.add(copy);
        TextUndo.install(search);
        root.add(top, BorderLayout.NORTH);

        configureTable();
        totals.setFont(totals.getFont().deriveFont(Font.BOLD));
        JPanel under = new JPanel(new BorderLayout(6, 2));
        under.add(totals, BorderLayout.CENTER);
        under.add(message, BorderLayout.SOUTH);
        JPanel upper = new JPanel(new BorderLayout(4, 4));
        upper.add(new JScrollPane(table), BorderLayout.CENTER);
        upper.add(under, BorderLayout.SOUTH);

        sourceTitle.setFont(sourceTitle.getFont().deriveFont(Font.BOLD));
        source.setFont(new JLabel().getFont().deriveFont(Font.PLAIN));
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
        body.add(split, "table");
        body.add(UiKit.emptyState(Msg.get("struct.empty"), Msg.get("struct.empty.text")), "empty");
        root.add(body, BorderLayout.CENTER);

        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { filterChanged(); }
            @Override public void removeUpdate(DocumentEvent e) { filterChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { filterChanged(); }
        });
        type.addActionListener(e -> filterChanged());
        state.addActionListener(e -> filterChanged());
        message.setText(Msg.get("struct.hint"));
        clear();
        updateHistory();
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
    void setEditable(boolean on) {
        editable = on;
        updateHistory();
    }

    private void updateHistory() {
        undo.setEnabled(editable && actions.canUndo());
        redo.setEnabled(editable && actions.canRedo());
        add.setEnabled(editable && processOf(selected()) != null);
        List<FunctionalProcess> processes = selectedProcesses();
        reviewed.setEnabled(editable && !processes.isEmpty());
        activity.setEnabled(canShowActivity(selected()));
        activity.setToolTipText(Msg.get(actions.activityDiagrams() ? "struct.activity.tip" : "struct.activity.off"));
        reviewed.setText(Msg.get(allReviewed(processes) ? "struct.review.off" : "struct.review.on"));
    }

    // ------------------------------------------------------------------ aggiungere un movimento, segnare come rivisto

    /** Il processo della riga; per uno use case, il suo, se ne ha uno solo. */
    private static FunctionalProcess processOf(Row r) {
        if (r == null || r.uc == null || !r.uc.isMeasurable()) return null;
        return r.fp != null ? r.fp : r.uc.functionalProcesses.size() == 1 ? r.uc.functionalProcesses.get(0) : null;
    }

    /** I processi delle righe selezionate; un'area o uno use case valgono per tutti i loro processi misurati. */
    private List<FunctionalProcess> selectedProcesses() {
        Set<FunctionalProcess> out = new java.util.LinkedHashSet<>();
        if (report == null) return new ArrayList<>();
        for (Row r : selectedRows()) {
            if (r.fp != null) out.add(r.fp);
            else for (AreaReport a : report.areas) {
                for (CosmicCalculator.UseCaseReport u : a.useCases) {
                    UseCase uc = useCases.get(u.id);
                    if (uc != null && uc.isMeasurable() && u.totalCfp > 0 && (r.uc == uc || r.kind == Kind.AREA && r.key.equals(StructureRows.areaKey(a.id)))) {
                        out.addAll(uc.functionalProcesses);
                    }
                }
            }
        }
        return new ArrayList<>(out);
    }

    private static boolean allReviewed(List<FunctionalProcess> processes) {
        for (FunctionalProcess fp : processes) if (fp.reviewed == null) return false;
        return !processes.isEmpty();
    }

    private void review() {
        commitEdit();
        List<FunctionalProcess> processes = selectedProcesses();
        boolean on = !allReviewed(processes);
        if (!editable || !actions.review(processes, on)) return;
        say(on ? "struct.reviewed.on" : "struct.reviewed.off", processes.size());
    }

    private void addMovement() {
        commitEdit();
        Row at = selected();
        FunctionalProcess fp = processOf(at);
        if (!editable || fp == null) return;
        SubProcess row = AddMovement.ask(root, useCases.values(), fp, at.sp);
        if (row == null || !editable) return;
        boolean separate = false;
        SubProcess twin = ConformityCheck.repeated(fp, row);
        if (twin != null && ConformityCheck.isMessage(row)) {
            JOptionPane.showMessageDialog(root, UiKit.wrapped(Msg.get("add.message")), Msg.get("struct.add").replace("...", ""), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (twin != null) {
            Object[] options = {Msg.get("add.separate"), Msg.get("add.cancel")};
            separate = JOptionPane.showOptionDialog(root, UiKit.wrapped(Msg.get("add.repeats", word(row.dataMovementType), row.objectOfInterest, twin.step)),
                    Msg.get("struct.add").replace("...", ""), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[1]) == 0;
            if (!separate) return;
        }
        open.add("FP|" + at.uc.id + "|" + fp.fpId);
        if (actions.add(fp, row, separate)) say("struct.added");
        for (int i = 0; i < shown.rows.size(); i++) if (shown.rows.get(i).sp == row) select(i);
        table.requestFocusInWindow();
    }

    /** Annulla o ripete l'ultima correzione confermata; quella che si sta scrivendo ha il suo Ctrl+Z nella cella. */
    private void history(boolean back) {
        commitEdit();
        if (!editable) return;
        say((back ? actions.undo() : actions.redo()) ? back ? "struct.undone" : "struct.redone" : back ? "struct.undo.none" : "struct.redo.none");
        updateHistory();
    }

    /** Mostra e seleziona uno use case, un suo processo ({@code fpId}) o un suo passo; toglie i filtri, che potrebbero nasconderlo. */
    boolean goTo(String ucId, String fpId, int step) {
        commitEdit();
        search.setText("");
        type.setSelectedIndex(0);
        state.setSelectedIndex(0);
        if (report == null) return false;
        for (AreaReport a : report.areas) {
            for (CosmicCalculator.UseCaseReport u : a.useCases) {
                if (!u.id.equals(ucId)) continue;
                open.add(StructureRows.areaKey(a.id));
                open.add("UC|" + ucId);
                if (fpId != null) open.add("FP|" + ucId + "|" + fpId);
                rebuild(false);
                for (int i = 0; i < shown.rows.size(); i++) {
                    Row r = shown.rows.get(i);
                    if (r.uc == null || !r.uc.id.equals(ucId)) continue;
                    boolean hit = step > 0 ? r.sp != null && r.sp.step == step && r.fp.fpId.equals(fpId) : fpId != null ? r.kind == Kind.PROCESS && r.fp.fpId.equals(fpId)
                            : r.kind == Kind.USE_CASE;
                    if (hit) return select(i);
                }
            }
        }
        return false;
    }

    /** Solo i movimenti di un tipo. */
    void showType(String letter) {
        goTo("", null, 0);
        type.setSelectedIndex(java.util.Arrays.asList(TYPES).indexOf(letter) + 1);
    }

    /** Apre un'area e la porta in alto. */
    boolean goToArea(String areaId) {
        goTo("", null, 0);
        open.add(StructureRows.areaKey(areaId));
        rebuild(false);
        for (int i = 0; i < shown.rows.size(); i++) if (shown.rows.get(i).key.equals(StructureRows.areaKey(areaId))) return select(i);
        return false;
    }

    private boolean select(int row) {
        table.setRowSelectionInterval(row, row);
        table.setColumnSelectionInterval(ITEM, ITEM);
        Rectangle r = table.getCellRect(row, ITEM, true);
        // la riga verso l'alto, con un po' di contesto sopra
        table.scrollRectToVisible(new Rectangle(0, Math.max(0, r.y + 12 * r.height), 1, r.height));
        table.scrollRectToVisible(new Rectangle(0, Math.max(0, r.y - 3 * r.height), 1, r.height * 4));
        table.requestFocusInWindow();
        return true;
    }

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
        List<Row> selected = selectedRows();
        Rectangle view = table.getVisibleRect();
        shown = new StructureRows(useCases, report, f, f.active() ? openFiltered : open, openAll);
        rebuilding = true;
        try {
            model.fireTableDataChanged();
            for (Row old : selected) {
                int at = indexOf(old);
                if (at >= 0) table.addRowSelectionInterval(at, at);
            }
        } finally {
            rebuilding = false;
        }
        table.scrollRectToVisible(view);
        cards.show(body, useCases.isEmpty() ? "empty" : "table");
        updateHistory();
        totals.setText(useCases.isEmpty() ? " " : Msg.get(f.active() ? "struct.totals.filtered" : "struct.totals",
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

    private List<Row> selectedRows() {
        List<Row> out = new ArrayList<>();
        for (int r : table.getSelectedRows()) if (r < shown.rows.size()) out.add(shown.rows.get(r));
        return out;
    }

    /** I movimenti selezionati: solo loro si correggono. */
    private List<SubProcess> selectedMovements() {
        List<SubProcess> out = new ArrayList<>();
        for (Row r : selectedRows()) if (r.kind == Kind.MOVEMENT) out.add(r.sp);
        return out;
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
        table.setRowHeight(UiKit.rowHeight(table));
        table.setFillsViewportHeight(true);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.setGridColor(Theme.line());
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setSurrendersFocusOnKeystroke(true);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.getTableHeader().setReorderingAllowed(false);
        for (int i = 0; i < WIDTHS.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(WIDTHS[i]);
        table.setDefaultRenderer(Object.class, new Cells());
        DefaultCellEditor types = new DefaultCellEditor(new JComboBox<>(new String[]{word(""), word("E"), word("X"), word("R"), word("W")}));
        types.setClickCountToStart(2);                 // un clic seleziona, anche piu' righe
        table.getColumnModel().getColumn(TYPE).setCellEditor(types);
        table.setDefaultEditor(Object.class, new TextCell());
        table.getSelectionModel().addListSelectionListener(e -> {
            if (rebuilding || e.getValueIsAdjusting()) return;
            showSource();
            updateHistory();
        });
        table.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (e.isPopupTrigger()) menu(e);
                else clicked(e);
            }
            @Override public void mouseReleased(MouseEvent e) { if (e.isPopupTrigger()) menu(e); }
        });
        table.setTransferHandler(new RowCopy());
        for (int i = 0; i < TYPES.length; i++) {
            final int t = i;
            key("type-" + TYPES[i], KeyStroke.getKeyStroke(TYPES[i].charAt(0), 0), this::typeKeys, () -> setType(t));
        }
        key("clear", KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), () -> canCorrect(), this::clearCells);
        // da tutta la scheda: dopo "Aggiungi movimento" il fuoco e' sul pulsante, non sulla tabella (P-10.1.100)
        key(root, "undo-edit", KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), () -> !table.isEditing(), () -> history(true));
        key(root, "redo-edit", KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK), () -> !table.isEditing(), () -> history(false));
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
            else if (!model.isCellEditable(r, c)) showInVp(row);
        }
    }

    private boolean canShowActivity(Row row) {
        FunctionalProcess fp = processOf(row);
        if (fp == null || !actions.activityDiagrams()) return false;
        for (SubProcess sp : fp.subProcesses) if (sp.dataMovementType != null && !sp.dataMovementType.trim().isEmpty()) return true;
        return false;
    }

    private void showActivity() {
        Row row = selected();
        if (!canShowActivity(row)) return;
        commitEdit();
        say("struct.activity." + actions.showActivity(row.uc, processOf(row)), row.uc.id);
    }

    private void showInVp(Row row) { say("struct.shown." + actions.showInVp(row.uc.id), row.uc.id); }

    // ------------------------------------------------------------------ correzioni su una o piu' righe

    private void key(String name, KeyStroke stroke, BooleanSupplier when, Runnable action) { key(table, name, stroke, when, action); }

    private static void key(JComponent on, String name, KeyStroke stroke, BooleanSupplier when, Runnable action) {
        on.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(stroke, name);
        on.getActionMap().put(name, new AbstractAction() {
            private static final long serialVersionUID = 1L;
            // spenta, il tasto fa quello che farebbe da solo: per esempio comincia a scrivere nella cella
            @Override public boolean isEnabled() { return when.getAsBoolean(); }
            @Override public void actionPerformed(ActionEvent e) { action.run(); }
        });
    }

    private boolean canCorrect() { return editable && !table.isEditing() && !selectedMovements().isEmpty(); }

    private boolean onTextColumn() { return table.getSelectedColumn() >= GROUP && table.getSelectedColumn() <= USER; }

    /** Le lettere cambiano il tipo, tranne nelle colonne di testo, dove cominciano a scrivere nella cella. */
    private boolean typeKeys() { return canCorrect() && !onTextColumn(); }

    /** @param type l'indice in {@link #SENT} */
    private void setType(int type) { correct(selectedMovements(), ManualEdits.Field.DATA_MOVEMENT, SENT[type]); }

    /** Canc: nessun movimento; in una colonna di testo svuota le celle. */
    private void clearCells() {
        if (onTextColumn()) correct(selectedMovements(), fieldOf(table.getSelectedColumn()), "");
        else setType(TYPES.length);
    }

    private static ManualEdits.Field fieldOf(int column) {
        return column == TYPE ? ManualEdits.Field.DATA_MOVEMENT : column == GROUP ? ManualEdits.Field.DATA_GROUP
                : column == OBJECT ? ManualEdits.Field.OBJECT_OF_INTEREST : ManualEdits.Field.FUNCTIONAL_USER;
    }

    private void correct(List<SubProcess> rows, ManualEdits.Field field, String value) {
        if (rows.isEmpty()) return;
        boolean done = actions.edit(rows, field, value);
        message.setText(done ? Msg.count("struct.edited", rows.size()) : Msg.get("struct.notEdited"));
        updateHistory();
    }

    private void menu(MouseEvent e) {
        int r = table.rowAtPoint(e.getPoint()), c = table.columnAtPoint(e.getPoint());
        if (r < 0) return;
        commitEdit();
        if (!table.isRowSelected(r)) table.setRowSelectionInterval(r, r);
        table.setColumnSelectionInterval(c, c);
        popup(shown.rows.get(r)).show(table, e.getX(), e.getY());
    }

    JPopupMenu popup(Row row) {
        JPopupMenu menu = new JPopupMenu();
        boolean can = canCorrect();
        JMenu types = new JMenu(Msg.count("struct.menu.type", selectedMovements().size()));
        for (int i = 0; i <= TYPES.length; i++) {
            final int t = i;
            types.add(item(word(i < TYPES.length ? TYPES[i] : ""), can, KeyStroke.getKeyStroke(i < TYPES.length ? TYPES[i].charAt(0) : KeyEvent.VK_DELETE, 0), () -> setType(t)));
        }
        types.setEnabled(can);
        menu.add(types);
        for (int c = GROUP; c <= USER; c++) {
            final int column = c;
            menu.add(item(Msg.get("struct.menu.write", Msg.get(COLUMNS[c])), can, null, () -> writeAll(column)));
        }
        menu.add(item(Msg.get("struct.remove"), can, KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), () -> setType(TYPES.length)));
        menu.add(item(Msg.get("struct.add"), editable && processOf(row) != null, null, this::addMovement));
        menu.addSeparator();
        List<FunctionalProcess> processes = selectedProcesses();
        menu.add(item(Msg.get(allReviewed(processes) ? "struct.review.off" : "struct.review.on"), editable && !processes.isEmpty(), null, this::review));
        menu.add(item(Msg.get("struct.remeasure"), editable && row.uc != null && !row.uc.outOfScope && !row.uc.abstractUc, null, () -> actions.remeasure(row.uc)));
        menu.addSeparator();
        menu.add(item(Msg.get("struct.undo"), editable && actions.canUndo(), KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), () -> history(true)));
        menu.add(item(Msg.get("struct.redo"), editable && actions.canRedo(), KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK), () -> history(false)));
        menu.addSeparator();
        menu.add(item(Msg.get("struct.menu.copy"), true, KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK), () -> copy(true)));
        menu.add(item(Msg.get("struct.menu.show"), row.uc != null, null, () -> showInVp(row)));
        menu.add(item(Msg.get("struct.activity"), canShowActivity(row), null, this::showActivity));
        return menu;
    }

    private static JMenuItem item(String text, boolean enabled, KeyStroke shortcut, Runnable action) {
        JMenuItem i = new JMenuItem(text);
        i.setEnabled(enabled);
        i.setAccelerator(shortcut);
        i.addActionListener(e -> action.run());
        return i;
    }

    /** Lo stesso testo in una colonna di tutte le righe selezionate. */
    private void writeAll(int column) {
        List<SubProcess> rows = selectedMovements();
        if (rows.isEmpty()) return;
        JTextField field = new JTextField(String.valueOf(model.getValueAt(table.getSelectionModel().getLeadSelectionIndex(), column)), 28);
        TextUndo.install(field);
        field.selectAll();
        String title = Msg.get("struct.menu.write", Msg.get(COLUMNS[column]));
        JPanel ask = new JPanel(new BorderLayout(0, 6));
        ask.add(new JLabel(Msg.count("struct.write.rows", rows.size())), BorderLayout.NORTH);
        ask.add(field, BorderLayout.CENTER);
        int ok = JOptionPane.showConfirmDialog(root, ask, title.replace("...", ""), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok == JOptionPane.OK_OPTION && editable) correct(rows, fieldOf(column), field.getText());
    }

    // ------------------------------------------------------------------ copia

    private void copy(boolean onlySelected) {
        commitEdit();
        List<Integer> rows = new ArrayList<>();
        for (int r = 0; r < shown.rows.size(); r++) if (!onlySelected || table.isRowSelected(r)) rows.add(r);
        try {
            root.getToolkit().getSystemClipboard().setContents(new StringSelection(text(rows)), null);
            message.setText(Msg.count("struct.copied", rows.size()));
        } catch (IllegalStateException e) {
            message.setText(Msg.get("struct.copy.busy"));          // un altro programma sta usando gli appunti
        }
    }

    /** Righe e colonne separate da tabulazioni, con le intestazioni: Excel le mette nelle sue celle. */
    String text(List<Integer> rows) {
        StringBuilder sb = new StringBuilder();
        for (int c = 0; c < COLUMNS.length; c++) sb.append(c == 0 ? "" : "\t").append(Msg.get(COLUMNS[c]));
        for (int r : rows) {
            sb.append('\n');
            for (int c = 0; c < COLUMNS.length; c++) {
                String v = String.valueOf(model.getValueAt(r, c)).replaceAll("\\s+", " ").trim();
                if (c == ITEM) v = "    ".repeat(shown.rows.get(r).depth()) + v;
                if (!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0) v = " " + v;             // per Excel sarebbe una formula
                if (v.startsWith("\"")) v = "\"" + v.replace("\"", "\"\"") + "\"";
                sb.append(c == 0 ? "" : "\t").append(v);
            }
        }
        return sb.append('\n').toString();
    }

    private final class RowCopy extends TransferHandler {
        private static final long serialVersionUID = 1L;
        @Override public int getSourceActions(JComponent c) { return COPY; }
        @Override protected Transferable createTransferable(JComponent c) {
            List<Integer> rows = new ArrayList<>();
            for (int r : table.getSelectedRows()) rows.add(r);
            return rows.isEmpty() ? null : new StringSelection(text(rows));
        }
    }

    /** La cella di testo: Ctrl+Z riporta quello che c'era, un passo alla volta, prima di confermare. */
    private static final class TextCell extends DefaultCellEditor {
        private static final long serialVersionUID = 1L;
        private final TextUndo undo;

        TextCell() {
            super(new JTextField());
            undo = TextUndo.install((JTextField) editorComponent);
            ((JTextField) editorComponent).setBorder(BorderFactory.createLineBorder(Theme.accent()));
        }

        @Override
        public Component getTableCellEditorComponent(JTable t, Object value, boolean isSelected, int r, int c) {
            Component e = super.getTableCellEditorComponent(t, value, isSelected, r, c);
            undo.forget();
            return e;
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
            if (c == TYPE) text = movementOf(text);
            editing = true;
            try {
                correct(Collections.singletonList(row.sp), fieldOf(c), text);
            } finally {
                editing = false;
            }
        }

        private String movementOf(String shownWord) {
            for (int i = 0; i < TYPES.length; i++) if (word(TYPES[i]).equals(shownWord)) return SENT[i];
            return SENT[TYPES.length];
        }
    }

    private final class Cells extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected, boolean hasFocus, int r, int c) {
            super.getTableCellRendererComponent(t, value, isSelected, hasFocus, r, c);
            Row row = shown.rows.get(r);
            boolean head = row.kind == Kind.AREA || row.kind == Kind.USE_CASE;
            setFont(t.getFont().deriveFont(row.kind == Kind.NOTE ? Font.ITALIC : head ? Font.BOLD : Font.PLAIN));
            boolean typed = c == TYPE && row.kind == Kind.MOVEMENT && !row.type.isEmpty();
            setIcon(c == ITEM ? new Arrow(row) : typed ? new UiKit.Badge(row.type, t.getFont()) : null);
            setHorizontalAlignment(c == CFP ? SwingConstants.RIGHT : SwingConstants.LEFT);
            if (c == CFP) setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 12));
            if (!isSelected) {
                setBackground(row.state.toCheck() ? Theme.warningBack() : row.state == State.EDITED || row.state == State.ADDED ? Theme.editedBack()
                        : row.kind == Kind.AREA ? Theme.areaBack() : t.getBackground());
                setForeground(c == STATE && row.state.toCheck() ? Theme.warningText()
                        : row.kind == Kind.NOTE || row.state == State.COUNTED || c == TYPE && !typed ? Theme.hint() : t.getForeground());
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
        if (sp != null && sp.added) write(Msg.get("struct.trace.added") + (sp.reason == null ? "" : " " + Msg.get("struct.trace.reason", sp.reason)) + "\n\n", titleStyle());
        else if (sp != null && sp.proposed != null) write(Msg.get("struct.trace.proposal", ReviewStatus.proposal(sp)) + "\n\n", titleStyle());
        if (row.kind == Kind.NOTE) write(row.text + "\n\n", null);
        if (uc != row.uc) write(Msg.get("struct.source.included", row.uc.id) + "\n", hintStyle());
        List<String> lines = new ArrayList<>(uc.mainScenario);
        lines.addAll(uc.exceptions);
        int found = sp == null ? -1 : lineOf(row, uc, lines);
        if (sp != null && found < 0 && sp.reason == null) write(Msg.get("struct.source.notInText", sp.description) + "\n", hintStyle());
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
        StyleConstants.setForeground(a, Theme.hint());
        StyleConstants.setItalic(a, true);
        return a;
    }

    private static SimpleAttributeSet foundStyle() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setBackground(a, Theme.foundBack());
        StyleConstants.setForeground(a, Theme.text());
        return a;
    }
}
