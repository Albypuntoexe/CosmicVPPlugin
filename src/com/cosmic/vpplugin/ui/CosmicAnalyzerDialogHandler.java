package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.document.DocumentCheck;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.report.ChangeSize;
import com.cosmic.vpplugin.report.ReportWorkbook;
import com.cosmic.vpplugin.report.RunRecord;
import com.cosmic.vpplugin.service.ActivityDiagrams;
import com.cosmic.vpplugin.service.AnalysisState;
import com.cosmic.vpplugin.service.ChatStore;
import com.cosmic.vpplugin.service.CosmicAiService;
import com.cosmic.vpplugin.service.MeasureDiagrams;
import com.cosmic.vpplugin.service.CosmicAnalysisListener;
import com.cosmic.vpplugin.service.ManualEdits;
import com.cosmic.vpplugin.service.MeasurementScope;
import com.cosmic.vpplugin.service.Pace;
import com.cosmic.vpplugin.service.ReviewList;
import com.cosmic.vpplugin.service.RunClock;
import com.cosmic.vpplugin.service.RunEnd;
import com.cosmic.vpplugin.service.TechLog;
import com.cosmic.vpplugin.settings.CosmicSettings;

import com.vp.plugin.ApplicationManager;
import com.vp.plugin.view.IDialog;
import com.vp.plugin.view.IDialogHandler;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;

/**
 * Il pannello "COSMIC AI Analyzer": in testa il percorso (documento, ambito, misura, revisione, esportazione), sotto le schede: analisi con il
 * log, riepilogo, struttura della misura, da rivedere, assistente, impostazioni. Il servizio chiama tutti i metodi di
 * {@link CosmicAnalysisListener} sull'Event Dispatch Thread. Ridotto, il pannello si chiude e resta {@link MiniDot}.
 */
public final class CosmicAnalyzerDialogHandler implements IDialogHandler, CosmicAnalysisListener {

    private static volatile boolean OPEN = false;

    public static void openOrNotify() {
        if (OPEN) {
            ApplicationManager.instance().getViewManager().showMessage(Msg.get("ui.alreadyOpen"));
            return;
        }
        CosmicAiService.getInstance().applyLanguage();
        ApplicationManager.instance().getViewManager().showDialog(new CosmicAnalyzerDialogHandler());
    }

    /** Le schede, nell'ordine in cui si vedono. */
    enum Tab { ANALYSIS, SUMMARY, STRUCTURE, REVIEW, ASSISTANT, SETTINGS }

    /** La scheda con cui si apre il prossimo pannello, e il documento gia' scelto: il pannello si chiude e si riapre senza perderli. */
    private static Tab startTab = Tab.ANALYSIS;
    private static File lastDocument;

    { Theme.refresh(); }                       // prima dei componenti qui sotto, che prendono i colori quando nascono

    private IDialog dialog;
    private File pendingRequirementsFile;
    private boolean busy;
    private boolean chatBusy;
    private boolean released;
    /** v6.0 - true se nella run corrente e' arrivato almeno un onProgress (la barra mostra "n / totale"). */
    private boolean progressReported;
    /** Come e' finita l'ultima analisi vista da questo pannello; null mentre lavora. */
    private AnalysisState.Outcome ended;
    private boolean choosingScope, exported, hasModel, logEmpty = true;
    private RunEnd runEnd;
    /** La misura mostrata; null se il pannello e' vuoto. */
    private CosmicReport shownReport;
    private int documentChecks;
    private List<ReviewList.Item> toReview = new java.util.ArrayList<>();
    /** Che cosa resta da rivedere: dal servizio, o dai test. */
    Supplier<List<ReviewList.Item>> reviewSource = () -> CosmicAiService.getInstance().review();

    private final LogView log = new LogView();
    private final JTabbedPane tabs = new JTabbedPane();
    private final GuideBar guide = new GuideBar(this::goTo);
    private final EndCard endCard = new EndCard(this::goTo);
    private final CardLayout logCards = new CardLayout();
    private final JPanel logArea = new JPanel(logCards);
    private final JButton chooseFileButton = new JButton(Msg.get("ui.document.choose"));
    private final JButton recentButton = new JButton(Msg.get("ui.document.recent"));
    private final JButton analyzeButton = new JButton(Msg.get("ui.analyze"));
    private final JButton cancelButton = new JButton(Msg.get("ui.cancel"));
    private final JButton exportCsvButton = new JButton(Msg.get("ui.export.button"));

    private final JLabel statusLabel = new JLabel(Msg.get("ui.document.none"));
    private final JLabel cfpLabel = new JLabel(" ");
    private final JLabel scopeLabel = new JLabel(" ");

    private final JProgressBar progressBar = new JProgressBar();
    private final JLabel progressLabel = new JLabel(" ");
    /** Tempo passato, stima di quello che manca, attesa di una risposta: una riga sua, che un testo lungo non taglia. */
    private final JLabel timeLabel = new JLabel(" ");

    private String treeProjectName = "";
    private boolean incrementalRun;

    // --- v4.0: rimisura da VP (stesso comando, due punti di accesso)
    private final JButton remeasureButton = new JButton(Msg.get("ui.remeasure"));
    private final JButton remeasureButton2 = new JButton(Msg.get("ui.remeasure"));

    // --- v4.0: impostazioni LLM
    private final SettingsPanel settingsPanel = new SettingsPanel(this::onRemoveDataClicked, this::reopen,
            () -> ApplicationManager.instance().getViewManager().getRootFrame(), () -> pendingRequirementsFile);

    private final StructurePanel structure = new StructurePanel(new StructurePanel.Actions() {
        @Override
        public boolean edit(List<SubProcess> rows, ManualEdits.Field field, String value) {
            return CosmicAiService.getInstance().applyManualEdits(rows, field, value);
        }

        @Override public boolean undo() { return CosmicAiService.getInstance().undoManualEdit(); }
        @Override public boolean redo() { return CosmicAiService.getInstance().redoManualEdit(); }
        @Override public boolean canUndo() { return CosmicAiService.getInstance().canUndoManualEdit(); }
        @Override public boolean canRedo() { return CosmicAiService.getInstance().canRedoManualEdit(); }
        @Override public CosmicAiService.Shown showInVp(String ucId) { return CosmicAiService.getInstance().showInVp(ucId); }
        @Override public boolean add(FunctionalProcess fp, SubProcess row, boolean separate) { return CosmicAiService.getInstance().addMovement(fp, row, separate); }
        @Override public boolean review(List<FunctionalProcess> processes, boolean on) { return CosmicAiService.getInstance().setReviewed(processes, on); }
        @Override public void remeasure(UseCase uc) { onRemeasureOne(uc); }
        @Override public CosmicAiService.Shown showActivity(UseCase uc, FunctionalProcess fp) { return CosmicAiService.getInstance().showActivity(uc, fp); }
        @Override public boolean activityDiagrams() { return !ActivityDiagrams.NONE.equals(CosmicSettings.load().get(CosmicSettings.ACTIVITY_DIAGRAMS)); }
    }, remeasureButton2);

    private final SummaryPanel summary = new SummaryPanel(new SummaryPanel.Go() {
        @Override public void area(String areaId) { inStructure(() -> structure.goToArea(areaId)); }
        @Override public void process(String ucId, String fpId) { inStructure(() -> structure.goTo(ucId, fpId, 0)); }
        @Override public void type(String movement) { inStructure(() -> structure.showType(movement)); }
        @Override public void review() { select(Tab.REVIEW); }
    }, new SummaryPanel.Compare() {
        private final CosmicAiService service = CosmicAiService.getInstance();
        @Override public List<String> earlier() {
            List<String> out = new java.util.ArrayList<>();
            for (RunRecord r : service.earlierMeasures()) out.add(ReportWorkbook.describe(r));
            return out;
        }
        @Override public int chosen() {
            ChangeSize c = service.changes();
            return c == null ? -1 : service.earlierMeasures().indexOf(c.before);
        }
        @Override public void choose(int i) { service.compareWith(i < 0 ? null : service.earlierMeasures().get(i)); }
        @Override public String result() {
            ChangeSize c = service.changes();
            return c == null ? "" : Msg.get("sum.compare.result", c.size(), c.added, c.changed, c.deleted, c.toCheck, c.before.totalCfp, c.now.totalCfp);
        }
    }, new SummaryPanel.Diagrams() {
        @Override public String context() { return Msg.get("sum.diagram." + CosmicAiService.getInstance().showOverview(MeasureDiagrams.Kind.CONTEXT)); }
        @Override public String classes() { return Msg.get("sum.diagram." + CosmicAiService.getInstance().showOverview(MeasureDiagrams.Kind.CLASSES)); }
    });

    private final ReviewPanel review = new ReviewPanel(new ReviewPanel.Actions() {
        @Override public void go(ReviewList.Item i) { inStructure(() -> structure.goTo(i.useCase, i.process, i.step)); }
        @Override public void resolve(List<String> keys, boolean on) {
            for (String k : keys) CosmicAiService.getInstance().setResolved(k, on);
            refreshReview();
        }
        @Override public void document(ReviewList.Item i) { DocumentView.open(tabs, CosmicAiService.getInstance().documentText(), i.text); }
        @Override public boolean hasDocument() { return CosmicAiService.getInstance().documentText() != null; }
    });

    private final ChatView chat = new ChatView();
    private boolean chatEmpty = true;
    private final JTextArea chatInput = new JTextArea(3, 20);
    private final JButton chatSendButton = new JButton(Msg.get("chat.send"));
    private final JButton newChatButton = new JButton(Msg.get("chat.new"));
    private final JTextPane validation = UiKit.readOnlyText();
    private final JButton validateButton = new JButton(Msg.get("ui.validate"));

    // ------------------------------------------------------------------ IDialogHandler

    @Override
    public Component getComponent() {
        tabs.addTab(Msg.get("ui.tab.analysis"), buildAnalyzerTab());
        tabs.addTab(Msg.get("ui.tab.summary"), summary.component());
        tabs.addTab(Msg.get("ui.tab.structure"), structure.component());
        tabs.addTab(Msg.get("ui.tab.review"), review.component());
        tabs.addTab(Msg.get("ui.tab.assistant"), buildChatTab());
        tabs.addTab(Msg.get("ui.tab.settings"), settingsPanel.component());
        tabs.addChangeListener(e -> structure.commitEdit());
        JPanel root = new JPanel(new BorderLayout());
        guide.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        root.add(guide, BorderLayout.NORTH);
        root.add(tabs, BorderLayout.CENTER);
        root.add(buildStrip(), BorderLayout.SOUTH);
        FileDrop.on(this::onDropped, root, log.pane(), logArea);
        updateButtons();
        return root;
    }

    void select(Tab tab) { if (tabs.getTabCount() > tab.ordinal()) tabs.setSelectedIndex(tab.ordinal()); }

    /** La riga si porta in vista quando la scheda ha gia' le sue misure. */
    private void inStructure(Runnable show) {
        select(Tab.STRUCTURE);
        SwingUtilities.invokeLater(show);
    }

    private void goTo(GuideBar.Step step) {
        if (step == GuideBar.Step.REVIEW) select(Tab.REVIEW);
        else if (step == GuideBar.Step.EXPORT) onExportCsvClicked();
        else select(Tab.ANALYSIS);
        if (step == GuideBar.Step.DOCUMENT && !busy) chooseFileButton.requestFocusInWindow();
    }

    private void goTo(EndCard.Go where) {
        switch (where) {
            case REVIEW: select(Tab.REVIEW); break;
            case SUMMARY: select(Tab.SUMMARY); break;
            case SETTINGS: select(Tab.SETTINGS); break;
            case EXPORT: onExportCsvClicked(); break;
            case DOCUMENT: onChooseFileClicked(); break;
            case RETRY: if (!busy) CosmicAiService.getInstance().retry(); break;
            case RESUME: if (!busy) CosmicAiService.getInstance().resume(); break;
            case RESUME_READING: if (!busy) CosmicAiService.getInstance().resumeReading(); break;
            default:
                if (runEnd != null && runEnd.reading && !busy) CosmicAiService.getInstance().forgetReading();
                runEnd = null;
                endCard.hide();
        }
    }

    /** Sotto tutte le schede: il totale, il diagramma aperto e "Riduci". */
    private Component buildStrip() {
        JPanel labels = new JPanel(new GridLayout(2, 1));
        cfpLabel.setFont(cfpLabel.getFont().deriveFont(Font.BOLD, cfpLabel.getFont().getSize2D() + 1));
        scopeLabel.setFont(scopeLabel.getFont().deriveFont(Font.PLAIN));
        scopeLabel.setForeground(Theme.hint());
        labels.add(cfpLabel);
        labels.add(scopeLabel);
        JButton reduce = new JButton(Msg.get("dot.reduce"));
        reduce.setToolTipText(Msg.get("dot.reduce.tip"));
        reduce.addActionListener(e -> reduce());
        JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 4));
        east.add(reduce);
        JPanel strip = new JPanel(new BorderLayout(8, 0));
        strip.setBorder(BorderFactory.createEmptyBorder(4, 12, 6, 12));
        strip.add(labels, BorderLayout.CENTER);
        strip.add(east, BorderLayout.EAST);
        return strip;
    }

    /** Chiude il pannello e lascia il pallino; se il pallino non si puo' mostrare il pannello resta aperto. */
    private void reduce() {
        structure.commitEdit();
        try {
            MiniDot.show(ApplicationManager.instance().getViewManager().getRootFrame(), CosmicAnalyzerDialogHandler::openOrNotify);
        } catch (RuntimeException e) {
            TechLog.error("Pannello non ridotto", e);
            MiniDot.close();
            onLog(Msg.get("dot.failed"));
            return;
        }
        release();
        dialog.close();
    }

    /** Le schede si costruiscono nella lingua del momento: con una lingua nuova il pannello si riapre, sulle Impostazioni. */
    private void reopen() {
        startTab = Tab.SETTINGS;
        release();
        dialog.close();
        SwingUtilities.invokeLater(CosmicAnalyzerDialogHandler::openOrNotify);
    }

    /** Il plugin si spegne: il pallino non resta sullo schermo. */
    public static void closeDot() { MiniDot.close(); }

    /** Una volta sola: dopo {@code dialog.close()} VP puo' chiamare anche {@link #canClosed()}, quando magari un pannello nuovo e' gia' aperto. */
    private void release() {
        if (released) return;
        released = true;
        OPEN = false;
        CosmicAiService.getInstance().detach(this);
    }

    @Override
    public void prepare(IDialog dialog) {
        this.dialog = dialog;
        dialog.setTitle("COSMIC AI Analyzer");
        dialog.setModal(false);
        dialog.setResizable(true);
        // con lo schermo ingrandito al 150% lo spazio e' poco: il pannello non esce mai dallo schermo
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        dialog.setSize(Math.min(1080, screen.width - 20), Math.min(790, screen.height - 20));
        OPEN = true;
    }

    @Override
    public void shown() {
        MiniDot.close();
        settingsPanel.load();
        CosmicAiService.getInstance().attach(this);   // stato, log, chat e modello veri, in qualunque momento
        if (lastDocument != null) loadDocument(lastDocument);
        select(startTab);
        startTab = Tab.ANALYSIS;
    }

    @Override
    public boolean canClosed() {
        structure.commitEdit();
        release();                       // la X durante un'analisi non la ferma
        return true;
    }

    // ------------------------------------------------------------------ costruzione UI

    private Component buildAnalyzerTab() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel north = new JPanel(new BorderLayout(6, 6));
        chooseFileButton.addActionListener(e -> onChooseFileClicked());
        chooseFileButton.setToolTipText(Msg.get("ui.document.choose.tip"));
        recentButton.setToolTipText(Msg.get("ui.document.recent.tip"));
        recentButton.addActionListener(e -> recentMenu().show(recentButton, 0, recentButton.getHeight()));
        statusLabel.setForeground(Theme.hint());
        JPanel fileButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        fileButtons.add(chooseFileButton);
        fileButtons.add(recentButton);
        JPanel fileRow = new JPanel(new BorderLayout(6, 0));
        fileRow.add(fileButtons, BorderLayout.WEST);
        fileRow.add(statusLabel, BorderLayout.CENTER);
        north.add(fileRow, BorderLayout.NORTH);

        analyzeButton.setEnabled(false);
        analyzeButton.addActionListener(e -> onAnalyzeClicked());
        analyzeButton.setToolTipText(Msg.get("ui.analyze.tip"));
        cancelButton.setEnabled(false);
        cancelButton.addActionListener(e -> onCancelClicked());
        exportCsvButton.setEnabled(false);
        exportCsvButton.addActionListener(e -> onExportCsvClicked());

        JPanel buttons = new JPanel(new WrapLayout(6, 0));
        buttons.add(analyzeButton);
        buttons.add(remeasureButton);
        buttons.add(cancelButton);
        buttons.add(exportCsvButton);
        remeasureButton.setToolTipText(Msg.get("ui.remeasure.tip"));
        remeasureButton.addActionListener(e -> onRemeasureClicked());

        progressBar.setStringPainted(true);
        progressBar.setString(" ");
        progressBar.setPreferredSize(new Dimension(220, UiKit.rowHeight(progressBar)));
        progressLabel.setFont(progressLabel.getFont().deriveFont(Font.PLAIN));
        progressLabel.setForeground(Theme.hint());

        JPanel progressPanel = new JPanel(new BorderLayout(0, 2));
        progressPanel.add(progressBar, BorderLayout.NORTH);
        progressPanel.add(progressLabel, BorderLayout.CENTER);
        progressPanel.add(timeLabel, BorderLayout.SOUTH);
        timeLabel.setFont(progressLabel.getFont());
        timeLabel.setForeground(progressLabel.getForeground());

        JPanel actionsRow = new JPanel(new BorderLayout(6, 4));
        actionsRow.add(buttons, BorderLayout.NORTH);
        actionsRow.add(progressPanel, BorderLayout.SOUTH);
        north.add(actionsRow, BorderLayout.SOUTH);
        root.add(north, BorderLayout.NORTH);

        JButton choose = new JButton(Msg.get("ui.document.choose"));
        choose.addActionListener(e -> onChooseFileClicked());
        logArea.add(UiKit.emptyState(Msg.get("ui.start.title"), Msg.get("ui.start.text"), choose), "start");
        JButton start = new JButton(Msg.get("ui.analyze"));
        start.addActionListener(e -> onAnalyzeClicked());
        logArea.add(UiKit.emptyState(Msg.get("ui.ready.title"), Msg.get("ui.ready.text"), start), "ready");
        logArea.add(log.component(), "log");
        JPanel center = new JPanel(new BorderLayout(0, 8));
        center.add(endCard.component(), BorderLayout.NORTH);
        center.add(logArea, BorderLayout.CENTER);
        root.add(center, BorderLayout.CENTER);
        remeasureButton2.setToolTipText(remeasureButton.getToolTipText());
        remeasureButton2.addActionListener(e -> onRemeasureClicked());
        return root;
    }

    private void onRemoveDataClicked() {
        int choice = JOptionPane.showConfirmDialog(ApplicationManager.instance().getViewManager().getRootFrame(),
                Msg.get("ui.data.removeText"), Msg.get("ui.data.removeTitle"), JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) return;
        if (!CosmicAiService.getInstance().removeProjectData()) {
            onLog(Msg.get("ui.data.removeRefused"));
        }
    }

    /** A sinistra la conversazione, a destra il confronto fra modello e documento, che non e' un messaggio. */
    private Component buildChatTab() {
        newChatButton.addActionListener(e -> onNewChatClicked());
        chatSendButton.addActionListener(e -> onSendChatClicked());
        validateButton.addActionListener(e -> onValidateClicked());

        chatInput.setLineWrap(true);
        chatInput.setWrapStyleWord(true);
        chatInput.setFont(new JLabel().getFont().deriveFont(Font.PLAIN));
        TextUndo.install(chatInput);
        chatInput.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), "send");
        chatInput.getActionMap().put("send", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(ActionEvent e) { onSendChatClicked(); }
        });
        JPanel inputRow = new JPanel(new BorderLayout(6, 2));
        inputRow.add(new JScrollPane(chatInput), BorderLayout.CENTER);
        inputRow.add(chatSendButton, BorderLayout.EAST);
        inputRow.add(UiKit.hint(Msg.get("chat.send.hint")), BorderLayout.SOUTH);

        validation.setFont(new JLabel().getFont().deriveFont(Font.PLAIN));
        showValidation(null);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                titled(Msg.get("chat.title"), newChatButton, chat.component(), inputRow),
                titled(Msg.get("valid.title"), validateButton, new JScrollPane(validation), null));
        split.setResizeWeight(0.55);
        split.setContinuousLayout(true);
        split.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        return split;
    }

    private static Component titled(String title, JButton button, Component body, Component below) {
        JLabel label = new JLabel(title);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        JPanel head = new JPanel(new BorderLayout(6, 0));
        head.add(label, BorderLayout.CENTER);
        head.add(button, BorderLayout.EAST);
        JPanel p = new JPanel(new BorderLayout(6, 6));
        p.add(head, BorderLayout.NORTH);
        p.add(body, BorderLayout.CENTER);
        if (below != null) p.add(below, BorderLayout.SOUTH);
        p.setMinimumSize(new Dimension(220, 100));
        p.setPreferredSize(new Dimension(420, 300));
        return p;
    }

    private void showValidation(ChatStore.Entry e) {
        validation.setText(e == null ? Msg.get("valid.empty") : "[" + e.time + "]\n" + e.text);
        validation.setCaretPosition(0);
    }

    // ------------------------------------------------------------------ azioni utente

    private void onChooseFileClicked() {
        JFileChooser chooser = documentChooser();
        if (chooser.showOpenDialog(ApplicationManager.instance().getViewManager().getRootFrame()) == JFileChooser.APPROVE_OPTION) {
            loadDocument(chooser.getSelectedFile());
        }
    }

    private static JFileChooser documentChooser() {
        JFileChooser chooser = ApplicationManager.instance().getViewManager().createJFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter(Msg.get("ui.document.filter"), "docx", "pdf", "txt"));
        List<File> recent = CosmicSettings.recentDocuments();
        if (!recent.isEmpty()) chooser.setCurrentDirectory(recent.get(0).getParentFile());
        return chooser;
    }

    private JPopupMenu recentMenu() {
        JPopupMenu menu = new JPopupMenu();
        for (File f : CosmicSettings.recentDocuments()) {
            JMenuItem i = new JMenuItem(f.getName());
            i.setToolTipText(f.getAbsolutePath());
            i.addActionListener(e -> loadDocument(f));
            menu.add(i);
        }
        if (menu.getComponentCount() == 0) {
            JMenuItem none = new JMenuItem(Msg.get("ui.document.recent.none"));
            none.setEnabled(false);
            menu.add(none);
        }
        return menu;
    }

    private void onDropped(File f) {
        select(Tab.ANALYSIS);
        if (busy) statusLabel.setText(Msg.get("ui.document.busy"));
        else loadDocument(f);
    }

    /** Il documento si apre subito, fuori dal thread grafico: un file che non va bene si scopre prima di chiamare l'LLM. */
    void loadDocument(File f) {
        final int check = ++documentChecks;
        pendingRequirementsFile = null;
        statusLabel.setForeground(Theme.hint());
        statusLabel.setText(Msg.get("ui.document.checking", f.getName()));
        updateButtons();
        Thread t = new Thread(() -> {
            DocumentCheck c = DocumentCheck.of(f);
            SwingUtilities.invokeLater(() -> { if (check == documentChecks) documentChecked(c); });
        }, "cosmic-ai-document");
        t.setDaemon(true);
        t.start();
    }

    private void documentChecked(DocumentCheck c) {
        statusLabel.setForeground(!c.ok ? Theme.errorText() : c.warning ? Theme.warningText() : Theme.goodText());
        statusLabel.setText(c.message);
        statusLabel.setToolTipText(c.message);
        if (c.ok) {
            pendingRequirementsFile = c.file;
            lastDocument = c.file;
            CosmicSettings.addRecentDocument(c.file);
        }
        updateButtons();
    }

    private void onAnalyzeClicked() {
        structure.commitEdit();
        if (pendingRequirementsFile == null || !mayReplace(null, Msg.get("analyze.lost"), Msg.get("ui.analyze"))) return;
        CosmicAiService.getInstance().analyzeDocument(pendingRequirementsFile);
    }

    /** Il lavoro di chi misura non si perde senza dirlo: si chiede solo se ci sono processi corretti o rivisti. */
    private boolean mayReplace(String ucId, String what, String go) {
        int lost = CosmicAiService.getInstance().handWork(ucId);
        if (lost == 0) return true;
        Object[] options = {go, Msg.get("remeasure.cancel")};
        return JOptionPane.showOptionDialog(ApplicationManager.instance().getViewManager().getRootFrame(), what + "\n" + Msg.get("remeasure.lost", lost), go,
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1]) == 0;
    }

    private void onRemeasureOne(UseCase uc) {
        structure.commitEdit();
        if (busy || !mayReplace(uc.id, Msg.get("remeasure.one", "[" + uc.id + "] " + uc.name), Msg.get("remeasure.go"))) return;
        CosmicAiService.getInstance().remeasureOne(uc.id);
    }

    /** v4.0 - "Rimisura Progetto da VP": chiede conferma e la modalita', poi delega al Service. */
    private void onRemeasureClicked() {
        structure.commitEdit();                         // v6.4: la modifica in corso entra nel modello PRIMA di rimisurare
        if (busy) return;
        Object[] options = {Msg.get("remeasure.changed"), Msg.get("remeasure.all"), Msg.get("remeasure.cancel")};
        int choice = JOptionPane.showOptionDialog(ApplicationManager.instance().getViewManager().getRootFrame(), Msg.get("remeasure.text"),
                Msg.get("ui.remeasure"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (choice != 0 && choice != 1) return;
        if (choice == 1 && !mayReplace(null, Msg.get("remeasure.all"), Msg.get("remeasure.go"))) return;
        CosmicAiService.getInstance().remeasureFromVp(choice == 0);
    }

    private void onCancelClicked() {
        cancelButton.setEnabled(false);
        progressLabel.setText(Msg.get("ui.cancelling"));
        CosmicAiService.getInstance().cancelAnalysis();
    }

    private void onExportCsvClicked() {
        structure.commitEdit();                         // v6.4: l'export deve contenere anche la cella appena digitata
        JFileChooser chooser = ApplicationManager.instance().getViewManager().createJFileChooser();
        chooser.setDialogTitle(Msg.get("ui.export.title"));
        CosmicSettings.Snapshot cfg = CosmicSettings.load();
        String project = treeProjectName;
        if (project.isEmpty() && pendingRequirementsFile != null) project = stripExtension(pendingRequirementsFile.getName());
        if (project.isEmpty() && ApplicationManager.instance().getProjectManager().getProject() != null) {
            project = ApplicationManager.instance().getProjectManager().getProject().getName();
        }
        String name = CosmicSettings.exportFileName(project, new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
        String folder = cfg.get(CosmicSettings.EXPORT_DIR);
        FileNameExtensionFilter xlsx = new FileNameExtensionFilter(Msg.get("ui.export.xlsx"), "xlsx");
        FileNameExtensionFilter csv = new FileNameExtensionFilter(Msg.get("ui.export.csv"), "csv");
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.addChoosableFileFilter(xlsx);
        chooser.addChoosableFileFilter(csv);
        chooser.setFileFilter(xlsx);
        chooser.setSelectedFile(folder.isEmpty() ? new File(name) : new File(folder, name));
        if (chooser.showSaveDialog(ApplicationManager.instance().getViewManager().getRootFrame()) == JFileChooser.APPROVE_OPTION) {
            File f = chooser.getSelectedFile();
            String lower = f.getName().toLowerCase();
            if (!lower.endsWith(".xlsx") && !lower.endsWith(".csv")) {
                f = new File(f.getAbsolutePath() + (chooser.getFileFilter() == csv ? ".csv" : ".xlsx"));
            } else if (lower.endsWith(".xlsx") && chooser.getFileFilter() == csv) {
                f = new File(f.getAbsolutePath().substring(0, f.getAbsolutePath().length() - 5) + ".csv");
            }
            CosmicAiService.getInstance().exportReport(f, () -> {
                exported = true;
                updateButtons();
            });
        }
    }

    private void onSendChatClicked() {
        final String text = chatInput.getText().trim();
        if (text.isEmpty() || !chatSendButton.isEnabled()) return;
        chatInput.setText("");
        CosmicAiService.getInstance().sendChatMessage(text);
    }

    private void onNewChatClicked() {
        int choice = JOptionPane.showConfirmDialog(ApplicationManager.instance().getViewManager().getRootFrame(),
                Msg.get("chat.new.text"), Msg.get("chat.new"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (choice == JOptionPane.OK_OPTION) CosmicAiService.getInstance().clearChat();
    }

    private void onValidateClicked() {
        structure.commitEdit();
        CosmicAiService.getInstance().validateModelAgainstRequirements();
    }

    /**
     * Il modello (es. salvato con una versione precedente, o rimisurato da VP) non ha requisiti associati: invece di
     * un errore senza uscita si chiede il documento. Si usa quello gia' caricato nella tab Analisi, se c'e', altrimenti
     * si apre il selettore file. Nessuna nuova misura: solo estrazione del testo + salvataggio nel progetto.
     */
    @Override
    public void onRequirementsMissing(String reason) {
        File doc = pendingRequirementsFile;
        if (doc == null) {
            JFileChooser chooser = documentChooser();
            chooser.setDialogTitle(Msg.get("ui.document.relink"));
            if (chooser.showOpenDialog(ApplicationManager.instance().getViewManager().getRootFrame()) != JFileChooser.APPROVE_OPTION) {
                onLog(reason);
                return;
            }
            doc = chooser.getSelectedFile();
        }
        CosmicAiService.getInstance().attachRequirementsDocument(doc);
    }

    @Override
    public void onChat(ChatStore.Entry e) {
        if (ChatStore.VALIDATION.equals(e.who)) {
            showValidation(e);
        } else {
            chatEmpty = false;
            chat.add(e);
        }
        updateButtons();
    }

    @Override
    public void onChatReplay(List<ChatStore.Entry> entries) {
        chat.show(entries);
        chatEmpty = true;
        ChatStore.Entry last = null;
        for (ChatStore.Entry e : entries) {
            if (ChatStore.VALIDATION.equals(e.who)) last = e;
            else chatEmpty = false;
        }
        showValidation(last);
        updateButtons();
    }

    @Override
    public void onChatBusy(boolean b) {
        chatBusy = b;
        updateButtons();
    }

    // ------------------------------------------------------------------ CosmicAnalysisListener (tutti sull'EDT)

    @Override
    public void onLog(String message) {
        log.add(message);
        logEmpty = false;
        showLogCard();
    }

    @Override
    public void onLogReplay(List<String> lines) {
        log.show(lines);
        logEmpty = lines.isEmpty();
        showLogCard();
    }

    /** Senza un log, al suo posto c'e' che cosa fare adesso. */
    private void showLogCard() { logCards.show(logArea, !logEmpty ? "log" : pendingRequirementsFile == null ? "start" : "ready"); }

    /** Come e' finita: il riquadro sopra il log, con i passi successivi. */
    @Override
    public void onRunSummary(RunEnd end) {
        runEnd = end;
        if (end == null) {
            endCard.hide();
            showBar();
            return;
        }
        endCard.show(end, ReviewList.open(toReview), CosmicAiService.getInstance().canRetry());
        if (end.outcome == AnalysisState.Outcome.INTERRUPTED) return;      // la barra dice a che punto si era
        progressLabel.setText(" ");                                        // il resto lo dice il riquadro
        showBar();
    }

    @Override
    public void onTime(RunClock.Reading time) { if (busy) timeLabel.setText(TimeText.line(time)); }

    @Override
    public void onRunStarted(boolean incremental) {
        incrementalRun = incremental;
    }

    @Override
    public void onBusyStateChanged(boolean isBusy) {
        setBusy(isBusy);
        if (isBusy) {
            ended = null;
            exported = false;
            onRunSummary(null);
            progressBar.setIndeterminate(true);
            if (incrementalRun) {
                // rimisura da VP: l'albero resta visibile e viene aggiornato use case per use case
                cfpLabel.setText(Msg.get("ui.total.remeasuring"));
                progressBar.setString(Msg.get("ui.readingVp"));
                progressLabel.setText(Msg.get("ui.readingVp.text"));
            } else {
                // nuova analisi del documento: azzera albero, tabella, totale e barra
                treeProjectName = pendingRequirementsFile == null ? "" : stripExtension(pendingRequirementsFile.getName());
                clearModel();
                cfpLabel.setText(Msg.get("ui.total.running"));
                progressBar.setString(Msg.get("ui.preparing"));
                progressLabel.setText(Msg.get("ui.reading.start"));
            }
        } else {
            progressBar.setIndeterminate(false);
        }
    }

    /** Un'analisi fallita o interrotta lo dice nella barra e nel totale: mai "analisi in corso" ne' "Completato". */
    @Override
    public void onRunEnded(AnalysisState.Outcome outcome) {
        ended = outcome;
        if (outcome != AnalysisState.Outcome.FAILED && outcome != AnalysisState.Outcome.INTERRUPTED) return;
        boolean failed = outcome == AnalysisState.Outcome.FAILED;
        if (!failed) progressLabel.setText(Msg.get("ui.end.interrupted"));
        if (progressReported) return;                  // la barra dice gia' quanti use case sono stati misurati
        progressBar.setIndeterminate(false);
        progressBar.setMaximum(1);
        progressBar.setValue(0);
        progressBar.setString(Msg.get(failed ? "ui.end.failed" : "ui.end.interrupted"));
        showBar();
        if (structure.isEmpty()) cfpLabel.setText(" ");
    }

    private void setBusy(boolean isBusy) {
        busy = isBusy;
        if (isBusy) progressReported = false;
        cancelButton.setEnabled(isBusy);
        updateButtons();
        timeLabel.setText(" ");
    }

    /** L'analisi e l'Assistente si escludono: leggono e cambiano lo stesso modello. */
    private void updateButtons() {
        boolean free = !busy && !chatBusy;
        analyzeButton.setEnabled(free && pendingRequirementsFile != null);
        remeasureButton.setEnabled(free);
        remeasureButton2.setEnabled(free);
        chooseFileButton.setEnabled(!busy);
        chatSendButton.setEnabled(free);
        validateButton.setEnabled(free);
        newChatButton.setEnabled(!chatBusy && !chatEmpty);
        recentButton.setEnabled(!busy);
        exportCsvButton.setEnabled(!busy && hasModel);
        // non mentre la pipeline scrive sul modello; anche un pannello appena riaperto passa di qui (P-10.1.92)
        structure.setEditable(!busy);
        showLogCard();
        updateGuide();
        showBar();
        chat.setWaiting(chatBusy && chat.endsWithQuestion());
        String why = busy ? Msg.get("ui.assistant.busy") : null;
        chatSendButton.setToolTipText(why);
        validateButton.setToolTipText(why);
    }

    private void updateGuide() {
        GuideBar.Where w = new GuideBar.Where();
        w.document = pendingRequirementsFile != null;
        w.busy = busy;
        w.choosingScope = choosingScope;
        w.measuring = busy && !choosingScope && (progressReported || incrementalRun);
        w.model = hasModel;
        w.toReview = ReviewList.open(toReview);
        w.exported = exported;
        guide.show(w);
    }

    /** L'elenco "Da rivedere" segue la misura: dopo un'analisi, una correzione, una voce risolta. */
    private void refreshReview() {
        toReview = reviewSource.get();
        int open = ReviewList.open(toReview);
        review.show(toReview, hasModel);
        // con l'ultima voce risolta la misura puo' avere l'etichetta ISO
        if (!busy && shownReport != null) cfpLabel.setText(Msg.get("ui.total", shownReport.projectName, CosmicAiService.getInstance().reviewStatus().size(shownReport.totalCfp)));
        if (tabs.getTabCount() > Tab.REVIEW.ordinal()) {
            tabs.setTitleAt(Tab.REVIEW.ordinal(), Msg.get("ui.tab.review") + (open == 0 ? "" : " (" + open + ")"));
        }
        if (runEnd != null) onRunSummary(runEnd);
        updateGuide();
    }

    /** Una barra vuota non dice niente, e a fine analisi c'e' il riquadro: si vede solo quando ha qualcosa da dire. */
    private void showBar() {
        String text = progressBar.getString();
        boolean said = runEnd != null && runEnd.outcome != AnalysisState.Outcome.INTERRUPTED;
        progressBar.setVisible(busy || !said && text != null && !text.trim().isEmpty());
    }

    private void clearModel() {
        structure.clear();
        summary.clear();
        shownReport = null;
        hasModel = false;
        toReview = new java.util.ArrayList<>();
        review.show(toReview, false);
        if (tabs.getTabCount() > Tab.REVIEW.ordinal()) tabs.setTitleAt(Tab.REVIEW.ordinal(), Msg.get("ui.tab.review"));
        updateButtons();
    }

    /** v10.0 - Lettura della struttura con l'LLM: passo 1 a durata non nota (barra indeterminata), passi 2 con il conteggio delle chiamate. */
    @Override
    public void onStructureProgress(String stage, int done, int total, long stageSeconds, long totalSeconds) {
        if (!busy) return;
        if (total <= 0) {
            progressBar.setIndeterminate(true);
            progressBar.setString(Msg.get("ui.reading", formatSeconds(totalSeconds)));
        } else {
            progressBar.setIndeterminate(false);
            progressBar.setMaximum(total);
            progressBar.setValue(Math.min(done, total));
            progressBar.setString(Msg.get("ui.reading", done + " / " + total));
        }
        progressLabel.setText(stage + " (" + formatSeconds(stageSeconds) + ")");
    }

    private static String formatSeconds(long s) {
        return RunClock.text(s * 1000);
    }

    /** Ambito della misura: dialogo modale con gli use case letti; null = annulla l'analisi. */
    @Override
    public MeasurementScope chooseMeasurementScope(List<com.cosmic.vpplugin.document.LlmStructureReader.ListedUseCase> useCases,
                                                   MeasurementScope proposed) {
        CosmicSettings.Snapshot settings = CosmicSettings.load();
        choosingScope = true;
        updateGuide();
        try {
            return MeasurementScopeDialog.choose(ApplicationManager.instance().getViewManager().getRootFrame(), useCases, proposed,
                    chosen -> Pace.estimate(settings, CosmicAiService.getInstance().analyzedLength(), useCases.size(), chosen));
        } finally {
            choosingScope = false;
            updateGuide();
        }
    }

    @Override
    public void onProgress(int current, int total, String stepDescription) {
        boolean first = !progressReported;
        progressReported = true;
        if (first) updateGuide();
        progressBar.setIndeterminate(false);
        progressBar.setMaximum(Math.max(1, total));
        progressBar.setValue(Math.min(current, total));
        progressBar.setString(Msg.get("ui.bar.useCases", current, total));
        progressLabel.setText(stepDescription);
    }

    /** Uno use case misurato: entra nella tabella e nel totale. */
    @Override
    public void onUseCaseProcessed(UseCase useCase, UseCaseReport useCaseReport, CosmicReport projectReport,
                                   int processed, int total) {
        structure.update(useCase, projectReport);
        cfpLabel.setText(Msg.get("ui.total.partial", projectReport.projectName, projectReport.totalCfp, processed, total));
    }

    /** Fine analisi (anche parziale), ripristino dal .vpp, correzione a mano, sincronizzazione con VP. */
    @Override
    public void onAnalysisCompleted(CosmicJsonModel model, CosmicReport report) {
        shownReport = report;
        hasModel = model.hasUseCases();
        if (hasModel && treeProjectName.isEmpty()) treeProjectName = model.projectName;      // progetto riaperto: il nome del report
        structure.show(model.allUseCases(), report);
        refreshReview();
        summary.show(model.allUseCases(), report, ReviewList.open(toReview));
        updateButtons();
        if (!busy) finishProgressBar();
    }

    /**
     * v6.0 - A operazione finita la barra NON resta mai nello stato indeterminato ne' su "Lettura del progetto da VP...":
     * con "Rimisura Progetto da VP" che trova 0 use case da rimisurare non arriva nessun onProgress e prima restava
     * bloccata. Una run interrotta a meta' conserva invece il suo "n / totale".
     */
    private void finishProgressBar() {
        progressBar.setIndeterminate(false);
        if (ended == AnalysisState.Outcome.FAILED || ended == AnalysisState.Outcome.INTERRUPTED) return;       // lo dice onRunEnded
        String text = progressBar.getString();
        boolean idle = text == null || " ".equals(text);
        boolean complete = progressReported && progressBar.getMaximum() > 0 && progressBar.getValue() >= progressBar.getMaximum();
        if (!progressReported && !idle) {
            progressBar.setMaximum(1);                 // nessun avanzamento in questa run ("Lettura del progetto da VP...", "Preparazione...")
            progressBar.setValue(1);
            progressBar.setString(Msg.get("ui.bar.done"));
            progressLabel.setText(Msg.get("ui.done.operation"));
        } else if (complete) {
            progressLabel.setText(Msg.get("dot.done"));
        }
        showBar();
    }

    /**
     * Il progetto attivo e' cambiato/chiuso o non ha un modello COSMIC salvato: svuota albero, tabella dell'editor,
     * totale, scope del diagramma e barra di avanzamento (mai mostrare dati di un altro progetto).
     */
    @Override
    public void onModelCleared() {
        clearModel();
        treeProjectName = "";
        cfpLabel.setText(" ");
        scopeLabel.setText(" ");                       // v6.0: restava il "Diagramma attivo ... CFP" del progetto precedente
        progressReported = false;
        progressBar.setIndeterminate(false);
        progressBar.setMaximum(100);
        progressBar.setValue(0);
        progressBar.setString(" ");
        showBar();
        progressLabel.setText(" ");
    }

    @Override
    public void onModelSynchronized(CosmicJsonModel model, CosmicReport report, String reason) {
        exported = false;                              // il report gia' esportato non ha questa correzione
        onAnalysisCompleted(model, report);
    }

    @Override
    public void onAnalysisFailed(Throwable error) {
        String msg = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        progressBar.setIndeterminate(false);
        progressLabel.setText(Msg.get("ui.error", msg));
    }

    @Override
    public void onScopeChanged(String diagramName, CosmicReport scopedReport, CosmicReport projectTotalReport) {
        if (diagramName == null) {
            scopeLabel.setText(Msg.get("ui.diagram.none"));
        } else {
            scopeLabel.setText(Msg.get("ui.diagram", diagramName, scopedReport.totalCfp, projectTotalReport.totalCfp));
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
