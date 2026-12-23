package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;
import com.cosmic.vpplugin.service.AnalysisState;
import com.cosmic.vpplugin.service.ChatStore;
import com.cosmic.vpplugin.service.CosmicAiService;
import com.cosmic.vpplugin.service.CosmicAiService.ManualField;
import com.cosmic.vpplugin.service.CosmicAnalysisListener;
import com.cosmic.vpplugin.service.MeasurementScope;
import com.cosmic.vpplugin.service.RunClock;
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
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * Il pannello "COSMIC AI Analyzer": analisi con il log, struttura della misura, assistente, impostazioni. Il servizio chiama tutti i metodi di
 * {@link CosmicAnalysisListener} sull'Event Dispatch Thread. Ridotto, il pannello si chiude e resta {@link MiniDot}.
 */
public final class CosmicAnalyzerDialogHandler implements IDialogHandler, CosmicAnalysisListener {

    private static volatile boolean OPEN = false;

    public static void openOrNotify() {
        if (OPEN) {
            ApplicationManager.instance().getViewManager().showMessage(Msg.get("ui.alreadyOpen"));
            return;
        }
        ApplicationManager.instance().getViewManager().showDialog(new CosmicAnalyzerDialogHandler());
    }

    private IDialog dialog;
    private File pendingRequirementsFile;
    private boolean busy;
    private boolean chatBusy;
    private boolean released;
    /** v6.0 - true se nella run corrente e' arrivato almeno un onProgress (la barra mostra "n / totale"). */
    private boolean progressReported;
    /** Come e' finita l'ultima analisi vista da questo pannello; null mentre lavora. */
    private AnalysisState.Outcome ended;

    private final LogView log = new LogView();
    private final JButton chooseFileButton = new JButton("Seleziona documento (.docx / .pdf / .txt)...");
    private final JButton analyzeButton = new JButton("Analizza (invia all'LLM)");
    private final JButton cancelButton = new JButton("Interrompi");
    private final JButton exportCsvButton = new JButton(Msg.get("ui.export.button"));

    private final JLabel statusLabel = new JLabel("Nessun file caricato.");
    private final JLabel cfpLabel = new JLabel(" ");
    private final JLabel scopeLabel = new JLabel(" ");

    private final JProgressBar progressBar = new JProgressBar();
    private final JLabel progressLabel = new JLabel(" ");
    /** Tempo passato, stima di quello che manca, attesa di una risposta: una riga sua, che un testo lungo non taglia. */
    private final JLabel timeLabel = new JLabel(" ");

    private String treeProjectName = "";
    private boolean incrementalRun;

    // --- v4.0: rimisura da VP (stesso comando, due punti di accesso)
    private final JButton remeasureButton = new JButton("Rimisura Progetto da VP");
    private final JButton remeasureButton2 = new JButton("Rimisura Progetto da VP");

    // --- v4.0: impostazioni LLM
    private final SettingsPanel settingsPanel = new SettingsPanel(this::onRemoveDataClicked,
            () -> ApplicationManager.instance().getViewManager().getRootFrame());

    private final StructurePanel structure = new StructurePanel(new StructurePanel.Actions() {
        @Override
        public boolean edit(String ucId, String fpId, int step, ManualField field, String value) {
            return CosmicAiService.getInstance().applyManualEdit(ucId, fpId, step, field, value);
        }

        @Override
        public boolean showInVp(String ucId) { return CosmicAiService.getInstance().showInVp(ucId); }
    }, remeasureButton2);

    private final ChatView chat = new ChatView();
    private boolean chatEmpty = true;
    private final JTextArea chatInput = new JTextArea(3, 20);
    private final JButton chatSendButton = new JButton("Invia");
    private final JButton newChatButton = new JButton(Msg.get("chat.new"));
    private final JTextPane validation = UiKit.readOnlyText();
    private final JButton validateButton = new JButton("Valida Modello vs Requisiti");

    // ------------------------------------------------------------------ IDialogHandler

    @Override
    public Component getComponent() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Analisi Use Case", buildAnalyzerTab());
        tabs.addTab("Struttura COSMIC", structure.component());
        tabs.addTab("Assistente", buildChatTab());
        tabs.addTab(Msg.get("ui.tab.settings"), settingsPanel.component());
        JPanel root = new JPanel(new BorderLayout());
        root.add(tabs, BorderLayout.CENTER);
        root.add(buildStrip(), BorderLayout.SOUTH);
        return root;
    }

    /** Sotto tutte le schede: il totale, il diagramma aperto e "Riduci". */
    private Component buildStrip() {
        JPanel labels = new JPanel(new GridLayout(2, 1));
        cfpLabel.setFont(cfpLabel.getFont().deriveFont(Font.BOLD, 13f));
        scopeLabel.setFont(scopeLabel.getFont().deriveFont(Font.PLAIN, 12f));
        scopeLabel.setForeground(new Color(70, 70, 70));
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
        dialog.setSize(1020, 740);
        OPEN = true;
    }

    @Override
    public void shown() {
        MiniDot.close();
        settingsPanel.load();
        CosmicAiService.getInstance().attach(this);   // stato, log, chat e modello veri, in qualunque momento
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
        statusLabel.setForeground(new Color(90, 90, 90));
        JPanel fileRow = new JPanel(new BorderLayout(6, 0));
        fileRow.add(chooseFileButton, BorderLayout.WEST);
        fileRow.add(statusLabel, BorderLayout.CENTER);
        north.add(fileRow, BorderLayout.NORTH);

        analyzeButton.setEnabled(false);
        analyzeButton.addActionListener(e -> onAnalyzeClicked());
        cancelButton.setEnabled(false);
        cancelButton.addActionListener(e -> onCancelClicked());
        exportCsvButton.setEnabled(false);
        exportCsvButton.addActionListener(e -> onExportCsvClicked());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.add(analyzeButton);
        buttons.add(remeasureButton);
        buttons.add(cancelButton);
        buttons.add(exportCsvButton);
        remeasureButton.setToolTipText("Rilegge nome e Specification di ogni use case dal canvas di Visual Paradigm e li rimisura");
        remeasureButton.addActionListener(e -> onRemeasureClicked());

        progressBar.setStringPainted(true);
        progressBar.setString(" ");
        progressBar.setPreferredSize(new Dimension(220, 20));
        progressLabel.setFont(progressLabel.getFont().deriveFont(Font.PLAIN, 11f));
        progressLabel.setForeground(new Color(70, 70, 70));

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

        root.add(log.component(), BorderLayout.CENTER);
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
        chatInput.setFont(new Font(Font.DIALOG, Font.PLAIN, 12));
        chatInput.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), "send");
        chatInput.getActionMap().put("send", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(ActionEvent e) { onSendChatClicked(); }
        });
        JPanel inputRow = new JPanel(new BorderLayout(6, 2));
        inputRow.add(new JScrollPane(chatInput), BorderLayout.CENTER);
        inputRow.add(chatSendButton, BorderLayout.EAST);
        inputRow.add(UiKit.hint(Msg.get("chat.send.hint")), BorderLayout.SOUTH);

        validation.setFont(new Font(Font.DIALOG, Font.PLAIN, 12));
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
        label.setFont(label.getFont().deriveFont(Font.BOLD, 12f));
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
        JFileChooser chooser = ApplicationManager.instance().getViewManager().createJFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Requisiti (*.docx, *.pdf, *.txt)", "docx", "pdf", "txt"));
        if (chooser.showOpenDialog(ApplicationManager.instance().getViewManager().getRootFrame()) == JFileChooser.APPROVE_OPTION) {
            pendingRequirementsFile = chooser.getSelectedFile();
            statusLabel.setText("Caricato: " + pendingRequirementsFile.getName());
            updateButtons();
        }
    }

    private void onAnalyzeClicked() {
        if (pendingRequirementsFile != null) {
            CosmicAiService.getInstance().analyzeDocument(pendingRequirementsFile);
        }
    }

    /** v4.0 - "Rimisura Progetto da VP": chiede conferma e la modalita', poi delega al Service. */
    private void onRemeasureClicked() {
        structure.commitEdit();                         // v6.4: la modifica in corso entra nel modello PRIMA di rimisurare
        if (busy) return;
        Object[] options = {"Solo nuovi/modificati", "Tutti gli use case", "Annulla"};
        String msg = "Verranno letti dal canvas di Visual Paradigm il NOME e il testo del campo Specification di ogni use case,\n"
                + "e ogni frase sara' rimisurata con una chiamata all'LLM (puo' richiedere molto tempo).\n\n"
                + "\u2022 Solo nuovi/modificati: rimisura gli use case nuovi o il cui testo e' cambiato; gli altri\n"
                + "   conservano misura e correzioni manuali.\n"
                + "\u2022 Tutti gli use case: rimisura tutto (le correzioni manuali vengono SOVRASCRITTE).\n\n"
                + "Relazioni <<include>>/<<extend>>, attori e use case cancellati vengono riallineati con VP.";
        int choice = JOptionPane.showOptionDialog(ApplicationManager.instance().getViewManager().getRootFrame(), msg,
                "Rimisura Progetto da VP", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (choice != 0 && choice != 1) return;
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
            CosmicAiService.getInstance().exportReport(f);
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
            JFileChooser chooser = ApplicationManager.instance().getViewManager().createJFileChooser();
            chooser.setDialogTitle("Seleziona il documento dei requisiti da ricollegare al modello");
            chooser.setFileFilter(new FileNameExtensionFilter("Requisiti (*.docx, *.pdf, *.txt)", "docx", "pdf", "txt"));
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
    public void onLog(String message) { log.add(message); }

    @Override
    public void onLogReplay(List<String> lines) { log.show(lines); }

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
            progressBar.setIndeterminate(true);
            if (incrementalRun) {
                // rimisura da VP: l'albero resta visibile e viene aggiornato use case per use case
                cfpLabel.setText("TOTALE PROGETTO: rimisura in corso...");
                progressBar.setString("Lettura del progetto da VP...");
                progressLabel.setText("Lettura di use case e specification da Visual Paradigm...");
            } else {
                // nuova analisi del documento: azzera albero, tabella, totale e barra
                treeProjectName = pendingRequirementsFile == null ? "" : stripExtension(pendingRequirementsFile.getName());
                structure.clear();
                cfpLabel.setText("TOTALE PROGETTO: 0 CFP (analisi in corso...)");
                progressBar.setString("Preparazione...");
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
        if (structure.isEmpty()) cfpLabel.setText(" ");
    }

    private void setBusy(boolean isBusy) {
        busy = isBusy;
        if (isBusy) progressReported = false;
        cancelButton.setEnabled(isBusy);
        updateButtons();
        if (isBusy) exportCsvButton.setEnabled(false);
        timeLabel.setText(" ");
        structure.setEditable(!isBusy);             // niente correzioni manuali mentre la pipeline scrive sul modello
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
        chat.setWaiting(chatBusy && chat.endsWithQuestion());
        String why = busy ? Msg.get("ui.assistant.busy") : null;
        chatSendButton.setToolTipText(why);
        validateButton.setToolTipText(why);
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
        return s >= 60 ? (s / 60) + " min " + (s % 60) + " s" : s + " s";
    }

    /** Ambito della misura: dialogo modale con gli use case letti; null = annulla l'analisi. */
    @Override
    public MeasurementScope chooseMeasurementScope(List<com.cosmic.vpplugin.document.LlmStructureReader.ListedUseCase> useCases,
                                                   MeasurementScope proposed) {
        return MeasurementScopeDialog.choose(ApplicationManager.instance().getViewManager().getRootFrame(), useCases, proposed);
    }

    @Override
    public void onProgress(int current, int total, String stepDescription) {
        progressReported = true;
        progressBar.setIndeterminate(false);
        progressBar.setMaximum(Math.max(1, total));
        progressBar.setValue(Math.min(current, total));
        progressBar.setString(current + " / " + total + " use case");
        progressLabel.setText(stepDescription);
    }

    /** Uno use case misurato: entra nella tabella e nel totale. */
    @Override
    public void onUseCaseProcessed(UseCase useCase, UseCaseReport useCaseReport, CosmicReport projectReport,
                                   int processed, int total) {
        structure.update(useCase, projectReport);
        cfpLabel.setText("TOTALE PROGETTO \"" + projectReport.projectName + "\": " + projectReport.totalCfp
                + " CFP  (" + processed + "/" + total + " use case)");
        exportCsvButton.setEnabled(false);
    }

    /** Fine analisi (anche parziale), ripristino dal .vpp, correzione a mano, sincronizzazione con VP. */
    @Override
    public void onAnalysisCompleted(CosmicJsonModel model, CosmicReport report) {
        cfpLabel.setText("TOTALE PROGETTO \"" + report.projectName + "\": " + report.totalCfp + " CFP");
        structure.show(model.allUseCases(), report);
        if (!busy) {
            exportCsvButton.setEnabled(model.hasUseCases());
            finishProgressBar();
        }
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
            progressBar.setString("Completato");
            progressLabel.setText("Operazione completata.");
        } else if (complete) {
            progressLabel.setText("Analisi terminata.");
        }
    }

    /**
     * Il progetto attivo e' cambiato/chiuso o non ha un modello COSMIC salvato: svuota albero, tabella dell'editor,
     * totale, scope del diagramma e barra di avanzamento (mai mostrare dati di un altro progetto).
     */
    @Override
    public void onModelCleared() {
        structure.clear();
        treeProjectName = "";
        cfpLabel.setText(" ");
        scopeLabel.setText(" ");                       // v6.0: restava il "Diagramma attivo ... CFP" del progetto precedente
        progressReported = false;
        progressBar.setIndeterminate(false);
        progressBar.setMaximum(100);
        progressBar.setValue(0);
        progressBar.setString(" ");
        progressLabel.setText(" ");
        exportCsvButton.setEnabled(false);
    }

    @Override
    public void onModelSynchronized(CosmicJsonModel model, CosmicReport report, String reason) {
        onAnalysisCompleted(model, report);
    }

    @Override
    public void onAnalysisFailed(Throwable error) {
        String msg = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        progressBar.setIndeterminate(false);
        progressLabel.setText("Errore: " + msg);
    }

    @Override
    public void onScopeChanged(String diagramName, CosmicReport scopedReport, CosmicReport projectTotalReport) {
        if (diagramName == null) {
            scopeLabel.setText("Nessun diagramma attivo a fuoco.");
        } else {
            scopeLabel.setText("Diagramma attivo \"" + diagramName + "\": " + scopedReport.totalCfp
                    + " CFP (Totale: " + projectTotalReport.totalCfp + " CFP)");
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
