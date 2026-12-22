package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.CosmicAiService;
import com.cosmic.vpplugin.settings.CosmicSettings;
import com.vp.plugin.ApplicationManager;
import com.vp.plugin.VPProductInfo;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.Scrollable;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * v10.1.4 (PROMPT_MEGA §5.2, 2.6) - La scheda Impostazioni, a gruppi. Ogni voce ha un default e un tooltip. I parametri che cambiano la
 * misura sono modificabili solo nel profilo sperimentale. Si salva tutto insieme con "Salva"; un campo non valido non scrive niente.
 * La costruzione non tocca VP (la si disegna in immagine con {@code test/harness/UiRender.java}).
 */
final class SettingsPanel {

    private static final Color OK = new Color(0, 120, 0);
    private static final Color BAD = new Color(180, 0, 0);

    /** Chiave dell'impostazione -> componente che la mostra. */
    private final Map<String, JComponent> fields = new LinkedHashMap<>();
    private final JComboBox<String> modelBox = new JComboBox<>();
    private final JCheckBox showKey = new JCheckBox(Msg.get("set.show"));
    private final JLabel connectionStatus = wrapped();
    private final JLabel profileWarning = wrapped();
    private final JLabel status = wrapped();
    private final JButton diagnosticButton = new JButton(Msg.get("set.diagnostic"));
    private final JButton sidecarButton = new JButton(Msg.get("set.sidecar"));
    private final Runnable onSaved;
    private final Runnable onRemoveData;
    private final Supplier<Component> dialogParent;
    private JComponent root;
    private boolean loading;
    /** I parametri che cambiano la misura: modificabili solo nel profilo sperimentale. */
    private static final String[] MEASUREMENT_KEYS = {CosmicSettings.MODEL, CosmicSettings.TEMPERATURE, CosmicSettings.REASONING,
            CosmicSettings.SCHEMA, CosmicSettings.PARALLEL};
    /** Profilo validato: i campi mostrano i predefiniti, cioe' quelli usati; i valori sperimentali aspettano qui. */
    private final Map<String, String> experimentalValues = new LinkedHashMap<>();
    private boolean showingDefaults;

    SettingsPanel(Runnable onSaved, Runnable onRemoveData, Supplier<Component> dialogParent) {
        this.onSaved = onSaved;
        this.onRemoveData = onRemoveData;
        this.dialogParent = dialogParent;
    }

    JComponent component() {
        if (root != null) return root;
        Column column = new Column();
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        column.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        column.add(connectionGroup());
        column.add(measureGroup());
        column.add(diagramsGroup());
        column.add(exportGroup());
        column.add(diagnosticsGroup());
        column.add(dataGroup());
        column.add(generalGroup());
        column.add(Box.createVerticalGlue());

        JScrollPane scroll = new JScrollPane(column);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

        JPanel south = new JPanel(new BorderLayout(6, 2));
        south.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        JPanel buttons = row(button("set.save", null, this::save), button("set.restore", null, this::restore));
        south.add(buttons, BorderLayout.WEST);
        south.add(status, BorderLayout.CENTER);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(south, BorderLayout.SOUTH);
        root = panel;
        return root;
    }

    /** Durante un'analisi non si importa un modello e non si esporta un pacchetto a meta'. */
    void setBusy(boolean busy) {
        diagnosticButton.setEnabled(!busy);
        sidecarButton.setEnabled(!busy);
    }

    // ------------------------------------------------------------------ gruppi

    private JPanel connectionGroup() {
        Group g = new Group("set.group.connection");
        g.field("set.endpoint", CosmicSettings.ENDPOINT, new JTextField(), null);
        JPasswordField key = new JPasswordField();
        showKey.addActionListener(e -> key.setEchoChar(showKey.isSelected() ? (char) 0 : '\u2022'));
        g.field("set.apiKey", CosmicSettings.API_KEY, key, showKey);
        modelBox.setEditable(true);
        g.field("set.model", CosmicSettings.MODEL, modelBox, button("set.refresh", "set.refresh.tip", this::refreshModels));
        g.wide(row(button("set.test", "set.test.tip", this::testConnection)));
        g.wide(connectionStatus);
        g.field("set.timeout", CosmicSettings.TIMEOUT, new JTextField(), null);
        g.field("set.attempts", CosmicSettings.ATTEMPTS, new JTextField(), null);
        g.field("set.retryWait", CosmicSettings.RETRY_WAIT, new JTextField(), null);
        Choice proxy = new Choice(new String[]{"system", "none", "manual"},
                new String[]{"set.proxy.system", "set.proxy.none", "set.proxy.manual"});
        proxy.addActionListener(e -> updateEnabled());
        g.field("set.proxy", CosmicSettings.PROXY_MODE, proxy, null);
        g.field("set.proxyHost", CosmicSettings.PROXY_HOST, new JTextField(), null);
        g.field("set.proxyPort", CosmicSettings.PROXY_PORT, new JTextField(), null);
        return g.panel;
    }

    private JPanel measureGroup() {
        Group g = new Group("set.group.measure");
        Choice profile = new Choice(new String[]{CosmicSettings.VALIDATED, CosmicSettings.EXPERIMENTAL},
                new String[]{"set.profile.validated", "set.profile.experimental"});
        profile.addActionListener(e -> updateEnabled());
        g.field("set.profile", CosmicSettings.PROFILE, profile, null);
        profileWarning.setForeground(BAD);
        g.wide(profileWarning);
        g.field("set.temperature", CosmicSettings.TEMPERATURE, new JTextField(), null);
        g.field("set.reasoning", CosmicSettings.REASONING, new Choice(new String[]{"", "low", "medium", "high"},
                new String[]{"set.reasoning.default", null, null, null}), null);
        g.check("set.schema", CosmicSettings.SCHEMA);
        g.field("set.parallel", CosmicSettings.PARALLEL, new JTextField(), null);
        g.field("set.measurer", CosmicSettings.MEASURER, new JTextField(), null);
        g.field("set.organization", CosmicSettings.ORGANIZATION, new JTextField(), null);
        return g.panel;
    }

    private JPanel diagramsGroup() {
        Group g = new Group("set.group.diagrams");
        g.check("set.draw", CosmicSettings.DRAW_DIAGRAMS);
        g.check("set.cfpLabels", CosmicSettings.CFP_LABELS);
        return g.panel;
    }

    private JPanel exportGroup() {
        Group g = new Group("set.group.export");
        JTextField folder = new JTextField();
        JButton browse = new JButton("...");
        browse.addActionListener(e -> chooseFolder(folder));
        g.field("set.exportDir", CosmicSettings.EXPORT_DIR, folder, browse);
        g.field("set.exportName", CosmicSettings.EXPORT_NAME, new JTextField(), null);
        g.check("set.openAfter", CosmicSettings.EXPORT_OPEN);
        g.check("set.sheetMatrix", CosmicSettings.SHEET_MATRIX, "set.sheet.tip");
        g.check("set.sheetQuality", CosmicSettings.SHEET_QUALITY, "set.sheet.tip");
        g.check("set.sheetLog", CosmicSettings.SHEET_LOG, "set.sheet.tip");
        g.check("set.csv", CosmicSettings.EXPORT_CSV);
        return g.panel;
    }

    private JPanel diagnosticsGroup() {
        Group g = new Group("set.group.diagnostics");
        g.check("set.detailedLog", CosmicSettings.DETAILED_LOG);
        g.field("set.keptRuns", CosmicSettings.KEPT_RUNS, new JTextField(), null);
        g.check("set.record", CosmicSettings.RECORD_CALLS);
        diagnosticButton.setToolTipText(Msg.get("set.diagnostic.tip"));
        diagnosticButton.addActionListener(e -> exportDiagnostic());
        g.wide(row(diagnosticButton));
        return g.panel;
    }

    private JPanel dataGroup() {
        Group g = new Group("set.group.data");
        sidecarButton.setToolTipText(Msg.get("set.sidecar.tip"));
        sidecarButton.addActionListener(e -> importSidecar());
        JButton remove = new JButton(Msg.get("ui.data.remove"));
        remove.addActionListener(e -> onRemoveData.run());
        g.wide(row(sidecarButton, remove));
        return g.panel;
    }

    private JPanel generalGroup() {
        Group g = new Group("set.group.general");
        g.wide(row(button("set.exportSettings", "set.exportSettings.tip", this::exportSettings),
                button("set.importSettings", null, this::importSettings), button("set.about", null, this::about)));
        return g.panel;
    }

    // ------------------------------------------------------------------ modulo <-> impostazioni

    void load() {
        CosmicSettings.Snapshot cfg = CosmicSettings.load();
        show(cfg.values());
        status.setText(" ");
        connectionStatus.setText(" ");
    }

    private void show(Map<String, String> values) {
        loading = true;
        for (Map.Entry<String, JComponent> f : fields.entrySet()) set(f.getValue(), values.get(f.getKey()));
        showingDefaults = false;
        loading = false;
        updateEnabled();
    }

    private void set(JComponent c, String v) {
        if (c instanceof Choice) ((Choice) c).select(v);
        else if (c instanceof JCheckBox) ((JCheckBox) c).setSelected("true".equals(v));
        else if (c == modelBox) modelBox.getEditor().setItem(v);
        else ((JTextField) c).setText(v);
    }

    private String value(JComponent c) {
        if (c instanceof Choice) return ((Choice) c).value();
        if (c instanceof JCheckBox) return String.valueOf(((JCheckBox) c).isSelected());
        if (c == modelBox) return String.valueOf(modelBox.getEditor().getItem()).trim();
        if (c instanceof JPasswordField) return new String(((JPasswordField) c).getPassword());
        return ((JTextField) c).getText();
    }

    /**
     * I valori del modulo, come li vuole {@link CosmicSettings#validate}. Nel profilo validato i parametri della misura mancano: cosi'
     * "Salva" non cancella quelli sperimentali gia' salvati.
     */
    Map<String, String> form() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, JComponent> f : fields.entrySet()) out.put(f.getKey(), value(f.getValue()));
        if (showingDefaults) for (String key : MEASUREMENT_KEYS) out.remove(key);
        return out;
    }

    private void updateEnabled() {
        if (loading) return;
        boolean experimental = fields.containsKey(CosmicSettings.PROFILE)
                && CosmicSettings.EXPERIMENTAL.equals(((Choice) fields.get(CosmicSettings.PROFILE)).value());
        if (experimental == showingDefaults) {                 // il profilo mostrato cambia: si scambiano i valori
            CosmicSettings.Snapshot defaults = CosmicSettings.of(new LinkedHashMap<>());
            for (String key : MEASUREMENT_KEYS) {
                JComponent c = fields.get(key);
                if (experimental) {
                    set(c, experimentalValues.get(key));
                } else {
                    experimentalValues.put(key, value(c));
                    set(c, CosmicSettings.MODEL.equals(key) ? CosmicSettings.DEFAULT_MODEL : defaults.get(key));
                }
            }
            showingDefaults = !experimental;
        }
        for (String key : MEASUREMENT_KEYS) {
            JComponent c = fields.get(key);
            if (c != null) c.setEnabled(experimental);
        }
        profileWarning.setText(experimental ? Msg.get("set.profile.warning") : " ");
        boolean manual = fields.containsKey(CosmicSettings.PROXY_MODE)
                && "manual".equals(((Choice) fields.get(CosmicSettings.PROXY_MODE)).value());
        for (String key : new String[]{CosmicSettings.PROXY_HOST, CosmicSettings.PROXY_PORT}) {
            JComponent c = fields.get(key);
            if (c != null) c.setEnabled(manual);
        }
    }

    // ------------------------------------------------------------------ azioni

    private void save() {
        try {
            CosmicSettings.save(form());
            load();
            boolean running = CosmicAiService.getInstance().settingsSaved();
            say(OK, Msg.get(running ? "set.saved.running" : "set.saved", now()));
            onSaved.run();
        } catch (IllegalArgumentException e) {
            say(BAD, e.getMessage());
        }
    }

    private void restore() {
        CosmicSettings.resetToDefaults();
        load();
        CosmicAiService.getInstance().settingsSaved();
        say(OK, Msg.get("set.restored"));
        onSaved.run();
    }

    private void testConnection() {
        CosmicSettings.Snapshot s = fromForm(connectionStatus);
        if (s == null) return;
        connectionStatus.setForeground(Color.DARK_GRAY);
        connectionStatus.setText(Msg.get("set.testing"));
        CosmicAiService.getInstance().testConnection(s, text -> {
            connectionStatus.setForeground(Color.DARK_GRAY);
            connectionStatus.setText(html(text));
        });
    }

    private void refreshModels() {
        CosmicSettings.Snapshot s = fromForm(connectionStatus);
        if (s == null) return;
        CosmicAiService.getInstance().listModels(s, models -> {
            Object chosen = modelBox.getEditor().getItem();
            modelBox.removeAllItems();
            for (String m : models) modelBox.addItem(m);
            modelBox.getEditor().setItem(chosen);
            connectionStatus.setForeground(OK);
            connectionStatus.setText(Msg.get("set.models.read", models.size()));
        }, error -> {
            connectionStatus.setForeground(BAD);
            connectionStatus.setText(html(error));
        });
    }

    private CosmicSettings.Snapshot fromForm(JLabel errorLabel) {
        try {
            return CosmicSettings.of(CosmicSettings.validate(form()));
        } catch (IllegalArgumentException e) {
            errorLabel.setForeground(BAD);
            errorLabel.setText(html(e.getMessage()));
            return null;
        }
    }

    private void exportDiagnostic() {
        if (JOptionPane.showConfirmDialog(dialogParent.get(), Msg.get("set.diagnostic.confirm"), Msg.get("set.diagnostic"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        File f = save("cosmic-diagnosi-" + new SimpleDateFormat("yyyyMMdd-HHmm").format(new Date()) + ".zip", ".zip");
        if (f != null) CosmicAiService.getInstance().exportDiagnostic(f);
    }

    private void importSidecar() {
        File f = open();
        if (f == null) return;
        if (JOptionPane.showConfirmDialog(dialogParent.get(), Msg.get("set.sidecar.confirm"), Msg.get("set.sidecar"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        CosmicAiService.getInstance().importModelFile(f);
    }

    private void exportSettings() {
        File f = save("cosmic-impostazioni.json", ".json");
        if (f == null) return;
        try {
            Files.write(f.toPath(), CosmicSettings.exportJson(CosmicSettings.load().values()).getBytes(StandardCharsets.UTF_8));
            say(OK, Msg.get("set.exported", f.getName()));
        } catch (IOException e) {
            say(BAD, e.getMessage());
        }
    }

    private void importSettings() {
        File f = open();
        if (f == null) return;
        try {
            CosmicSettings.save(CosmicSettings.importJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)));
            load();
            CosmicAiService.getInstance().settingsSaved();
            say(OK, Msg.get("set.imported", f.getName()));
            onSaved.run();
        } catch (IOException | IllegalArgumentException e) {
            say(BAD, e.getMessage());
        }
    }

    private void about() {
        String vp = "?";
        try {
            VPProductInfo info = ApplicationManager.instance().getProductInfo();
            vp = info.getName() + " " + info.getVersion() + " (build " + info.getBuildNumber() + ")";
        } catch (RuntimeException | LinkageError e) {
            // fuori da VP (test): resta "?"
        }
        JTextArea text = new JTextArea(Msg.get("set.about.text", CosmicAiService.PLUGIN_VERSION, CosmicAiService.BUILD_FEATURES, vp), 10, 50);
        text.setEditable(false);
        text.setOpaque(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        JOptionPane.showMessageDialog(dialogParent.get(), text, Msg.get("set.about"), JOptionPane.INFORMATION_MESSAGE);
    }

    private void chooseFolder(JTextField target) {
        JFileChooser chooser = ApplicationManager.instance().getViewManager().createJFileChooser();
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (!target.getText().isEmpty()) chooser.setCurrentDirectory(new File(target.getText()));
        if (chooser.showOpenDialog(dialogParent.get()) == JFileChooser.APPROVE_OPTION) {
            target.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private File save(String name, String extension) {
        JFileChooser chooser = ApplicationManager.instance().getViewManager().createJFileChooser();
        chooser.setSelectedFile(new File(name));
        if (chooser.showSaveDialog(dialogParent.get()) != JFileChooser.APPROVE_OPTION) return null;
        File f = chooser.getSelectedFile();
        return f.getName().toLowerCase().endsWith(extension) ? f : new File(f.getAbsolutePath() + extension);
    }

    private File open() {
        JFileChooser chooser = ApplicationManager.instance().getViewManager().createJFileChooser();
        return chooser.showOpenDialog(dialogParent.get()) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile() : null;
    }

    private void say(Color color, String text) {
        status.setForeground(color);
        status.setText(html(text));
    }

    private static String now() {
        return new SimpleDateFormat("HH:mm:ss").format(new Date());
    }

    // ------------------------------------------------------------------ costruzione

    /** Testo che va a capo dentro un'etichetta. */
    private static String html(String s) {
        return "<html>" + s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</html>";
    }

    private static JLabel wrapped() {
        return new JLabel(" ");
    }

    private static JPanel row(JComponent... components) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        for (JComponent c : components) p.add(c);
        return p;
    }

    private JButton button(String key, String tipKey, Runnable action) {
        JButton b = new JButton(Msg.get(key));
        if (tipKey != null) b.setToolTipText(Msg.get(tipKey));
        b.addActionListener(e -> action.run());
        return b;
    }

    /** Un riquadro con il titolo e righe etichetta / campo / extra. */
    private final class Group {
        final JPanel panel = new JPanel(new GridBagLayout()) {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        private int row;

        Group(String titleKey) {
            panel.setBorder(BorderFactory.createTitledBorder(Msg.get(titleKey)));
            panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        void field(String labelKey, String key, JComponent field, JComponent extra) {
            fields.put(key, field);
            JLabel label = new JLabel(Msg.get(labelKey));
            label.setLabelFor(field);
            String tip = Msg.get(labelKey + ".tip");
            if (!tip.equals(labelKey + ".tip")) {
                label.setToolTipText(tip);
                field.setToolTipText(tip);
            }
            GridBagConstraints c = constraints();
            c.gridx = 0;
            panel.add(label, c);
            c.gridx = 1;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            panel.add(field, c);
            c.gridx = 2;
            c.weightx = 0;
            c.fill = GridBagConstraints.NONE;
            panel.add(extra != null ? extra : new JLabel(), c);
            row++;
        }

        void check(String labelKey, String key) {
            check(labelKey, key, labelKey + ".tip");
        }

        void check(String labelKey, String key, String tipKey) {
            JCheckBox box = new JCheckBox(Msg.get(labelKey));
            box.setToolTipText(Msg.get(tipKey));
            fields.put(key, box);
            GridBagConstraints c = constraints();
            c.gridx = 1;
            c.gridwidth = 2;
            c.weightx = 1;                          // altrimenti un gruppo di sole caselle le mette al centro
            c.fill = GridBagConstraints.HORIZONTAL;
            panel.add(box, c);
            row++;
        }

        void wide(JComponent component) {
            GridBagConstraints c = constraints();
            c.gridx = 0;
            c.gridwidth = 3;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            panel.add(component, c);
            row++;
        }

        private GridBagConstraints constraints() {
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(2, 6, 2, 6);
            c.anchor = GridBagConstraints.WEST;
            c.gridy = row;
            return c;
        }
    }

    /** La colonna dei gruppi: larga quanto la finestra, scorre solo in verticale. */
    private static final class Column extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) { return r.height; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** Una tendina con valori fissi ed etichette tradotte (etichetta null = il valore stesso). */
    private static final class Choice extends JComboBox<String> {
        private static final long serialVersionUID = 1L;
        private final String[] values;

        Choice(String[] values, String[] labelKeys) {
            this.values = values;
            for (int i = 0; i < values.length; i++) addItem(labelKeys[i] == null ? values[i] : Msg.get(labelKeys[i]));
        }

        String value() {
            return values[Math.max(0, getSelectedIndex())];
        }

        void select(String value) {
            for (int i = 0; i < values.length; i++) if (values[i].equals(value)) setSelectedIndex(i);
        }
    }
}
