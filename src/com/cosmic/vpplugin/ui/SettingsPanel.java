package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.CosmicAiService;
import com.cosmic.vpplugin.service.ModelTrial;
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
 * La scheda Impostazioni. In alto cio' che serve per cominciare (server, chiave, modello, "Prova connessione"), in fondo cio' che si tocca
 * di rado. Ogni voce ha un default e un tooltip. Si salva tutto insieme con "Salva"; un campo non valido non scrive niente. La costruzione
 * non tocca VP (la si disegna in immagine con {@code test/harness/UiRender.java}).
 */
final class SettingsPanel {

    /** Chiave dell'impostazione -> componente che la mostra. */
    private final Map<String, JComponent> fields = new LinkedHashMap<>();
    private final JComboBox<String> modelBox = new JComboBox<>();
    private final JCheckBox showKey = new JCheckBox(Msg.get("set.show"));
    private final JLabel connectionStatus = wrapped();
    private final JLabel status = wrapped();
    private final Runnable onRemoveData;
    private final Supplier<Component> dialogParent;
    private final Runnable onLanguageChanged;
    private JComponent root;
    private final Supplier<File> document;
    private final JButton trialButton = button("trial.start", "trial.start.tip", this::tryModel);
    private boolean trying;

    /**
     * @param onLanguageChanged riapre il pannello nella lingua nuova
     * @param document          il documento scelto, o null: la prova del modello dice quanto durerebbe
     */
    SettingsPanel(Runnable onRemoveData, Runnable onLanguageChanged, Supplier<Component> dialogParent, Supplier<File> document) {
        this.onRemoveData = onRemoveData;
        this.onLanguageChanged = onLanguageChanged;
        this.dialogParent = dialogParent;
        this.document = document;
    }

    JComponent component() {
        if (root != null) return root;
        Column column = new Column();
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        column.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        column.add(connectionGroup());
        column.add(measureGroup());
        column.add(diagramsGroup());
        column.add(reportGroup());
        column.add(interfaceGroup());
        column.add(dataGroup());
        column.add(advancedGroup());
        column.add(Box.createVerticalGlue());

        JScrollPane scroll = new JScrollPane(column);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

        JPanel south = new JPanel(new BorderLayout(6, 2));
        south.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        JPanel buttons = row(button("set.save", null, this::save), button("set.restore", null, this::restore),
                button("set.exportSettings", "set.exportSettings.tip", this::exportSettings),
                button("set.importSettings", null, this::importSettings), button("set.about", null, this::about));
        south.add(buttons, BorderLayout.NORTH);
        south.add(status, BorderLayout.CENTER);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(south, BorderLayout.SOUTH);
        root = panel;
        return root;
    }

    // ------------------------------------------------------------------ gruppi

    private JPanel connectionGroup() {
        Group g = new Group("set.group.connection");
        g.field("set.endpoint", CosmicSettings.ENDPOINT, new JTextField(), null);
        JPasswordField key = new JPasswordField();
        showKey.addActionListener(e -> key.setEchoChar(showKey.isSelected() ? (char) 0 : '\u2022'));
        g.field("set.apiKey", CosmicSettings.API_KEY, key, showKey);
        modelBox.setEditable(true);
        g.field("set.model", CosmicSettings.MODEL, modelBox, button("set.test", "set.test.tip", this::testConnection));
        g.wide(row(trialButton));
        g.wide(connectionStatus);
        return g.panel;
    }

    private JPanel measureGroup() {
        Group g = new Group("set.group.measure");
        g.field("set.measureMode", CosmicSettings.MEASURE_MODE,
                new Choice(new String[]{"accurate", "fast"}, new String[]{"set.measureMode.accurate", "set.measureMode.fast"}), null);
        return g.panel;
    }

    private JPanel diagramsGroup() {
        Group g = new Group("set.group.diagrams");
        g.check("set.draw", CosmicSettings.DRAW_DIAGRAMS);
        g.check("set.cfpLabels", CosmicSettings.CFP_LABELS);
        g.check("set.conflictNotes", CosmicSettings.CONFLICT_NOTES);
        g.check("set.context", CosmicSettings.CONTEXT_DIAGRAM);
        g.check("set.classes", CosmicSettings.CLASS_DIAGRAM);
        g.field("set.activity", CosmicSettings.ACTIVITY_DIAGRAMS, new Choice(new String[]{"all", "demand", "none"},
                new String[]{"set.activity.all", "set.activity.demand", "set.activity.none"}), null);
        g.wide(UiKit.hint(Msg.get("set.diagrams.free")));
        return g.panel;
    }

    private JPanel reportGroup() {
        Group g = new Group("set.group.report");
        g.field("set.measurer", CosmicSettings.MEASURER, new JTextField(), null);
        g.field("set.organization", CosmicSettings.ORGANIZATION, new JTextField(), null);
        JTextField folder = new JTextField();
        JButton browse = new JButton("...");
        browse.addActionListener(e -> chooseFolder(folder));
        g.field("set.exportDir", CosmicSettings.EXPORT_DIR, folder, browse);
        g.check("set.openAfter", CosmicSettings.EXPORT_OPEN);
        return g.panel;
    }

    private JPanel interfaceGroup() {
        Group g = new Group("set.group.interface");
        g.field("set.language", CosmicSettings.LANGUAGE, new Choice(new String[]{"auto", "it", "en"},
                new String[]{"set.language.auto", "set.language.it", "set.language.en"}), null);
        return g.panel;
    }

    private JPanel dataGroup() {
        Group g = new Group("set.group.data");
        JButton remove = new JButton(Msg.get("ui.data.remove"));
        remove.addActionListener(e -> onRemoveData.run());
        g.wide(row(remove));
        return g.panel;
    }

    private JPanel advancedGroup() {
        Group g = new Group("set.group.advanced");
        g.field("set.timeout", CosmicSettings.TIMEOUT, new JTextField(), null);
        g.field("set.parallel", CosmicSettings.PARALLEL, new JTextField(), null);
        Choice proxy = new Choice(new String[]{"system", "none", "manual"},
                new String[]{"set.proxy.system", "set.proxy.none", "set.proxy.manual"});
        proxy.addActionListener(e -> updateEnabled());
        g.field("set.proxy", CosmicSettings.PROXY_MODE, proxy, null);
        g.field("set.proxyHost", CosmicSettings.PROXY_HOST, new JTextField(), null);
        g.field("set.proxyPort", CosmicSettings.PROXY_PORT, new JTextField(), null);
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
        for (Map.Entry<String, JComponent> f : fields.entrySet()) set(f.getValue(), values.get(f.getKey()));
        updateEnabled();
    }

    private void set(JComponent c, String v) {
        if (c instanceof Choice) ((Choice) c).select(v);
        else if (c instanceof JCheckBox) ((JCheckBox) c).setSelected("true".equals(v));
        else if (c == modelBox) modelBox.getEditor().setItem(v);
        else if (!((JTextField) c).getText().equals(v)) ((JTextField) c).setText(v);
    }

    private String value(JComponent c) {
        if (c instanceof Choice) return ((Choice) c).value();
        if (c instanceof JCheckBox) return String.valueOf(((JCheckBox) c).isSelected());
        if (c == modelBox) return String.valueOf(modelBox.getEditor().getItem()).trim();
        if (c instanceof JPasswordField) return new String(((JPasswordField) c).getPassword());
        return ((JTextField) c).getText();
    }

    /** I valori del modulo, come li vuole {@link CosmicSettings#validate}. */
    Map<String, String> form() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, JComponent> f : fields.entrySet()) out.put(f.getKey(), value(f.getValue()));
        return out;
    }

    private void updateEnabled() {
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
            applied(running -> Msg.get(running ? "set.saved.running" : "set.saved", now()));
        } catch (IllegalArgumentException e) {
            say(Theme.errorText(), e.getMessage());
        }
    }

    private void restore() {
        CosmicSettings.resetToDefaults();
        load();
        applied(running -> Msg.get("set.restored"));
    }

    /** Le impostazioni sono cambiate: vale subito cio' che puo' valere, e un'altra lingua riapre il pannello. */
    private void applied(java.util.function.Function<Boolean, String> message) {
        String before = Msg.language();
        boolean running = CosmicAiService.getInstance().settingsSaved();
        say(Theme.goodText(), message.apply(running));
        if (!Msg.language().equals(before)) onLanguageChanged.run();
    }

    private void testConnection() {
        CosmicSettings.Snapshot s = fromForm(connectionStatus);
        if (s == null) return;
        connectionStatus.setForeground(Theme.text());
        connectionStatus.setText(Msg.get("set.testing"));
        CosmicAiService.getInstance().testConnection(s, (models, text) -> {
            Object chosen = modelBox.getEditor().getItem();
            modelBox.removeAllItems();
            for (String m : models) modelBox.addItem(m);
            modelBox.getEditor().setItem(chosen);
            connectionStatus.setForeground(Theme.text());
            connectionStatus.setText(UiKit.html(text));
        }, error -> {
            connectionStatus.setForeground(Theme.errorText());
            connectionStatus.setText(UiKit.html(error));
        });
    }

    /** Prova il modello scelto; durante la prova lo stesso pulsante la interrompe. */
    private void tryModel() {
        if (trying) {
            CosmicAiService.getInstance().stopTrial();
            return;
        }
        CosmicSettings.Snapshot s = fromForm(connectionStatus);
        if (s == null) return;
        if (s.hasApiKey() && JOptionPane.showConfirmDialog(dialogParent.get(), Msg.get("trial.cost"), Msg.get("trial.start"), JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        trying(true);
        CosmicAiService.getInstance().tryModel(s, document.get(), text -> trialSays(Theme.text(), text), (text, verdict) -> {
            trying(false);
            trialSays(verdict == ModelTrial.Verdict.GOOD ? Theme.goodText() : verdict == ModelTrial.Verdict.SLOW ? Theme.text() : Theme.errorText(), text);
        }, error -> {
            trying(false);
            trialSays(error == null ? Theme.text() : Theme.errorText(), error == null ? Msg.get("trial.stopped") : error);
        });
    }

    private void trying(boolean on) {
        trying = on;
        trialButton.setText(Msg.get(on ? "trial.stop" : "trial.start"));
    }

    void trialSays(Color color, String text) {
        connectionStatus.setForeground(color);
        connectionStatus.setText(UiKit.html(text));
    }

    private CosmicSettings.Snapshot fromForm(JLabel errorLabel) {
        try {
            return CosmicSettings.of(CosmicSettings.validate(form()));
        } catch (IllegalArgumentException e) {
            errorLabel.setForeground(Theme.errorText());
            errorLabel.setText(UiKit.html(e.getMessage()));
            return null;
        }
    }

    private void exportSettings() {
        File f = save(Msg.get("set.exportSettings.file"), ".json");
        if (f == null) return;
        try {
            Files.write(f.toPath(), CosmicSettings.exportJson(CosmicSettings.load().values()).getBytes(StandardCharsets.UTF_8));
            say(Theme.goodText(), Msg.get("set.exported", f.getName()));
        } catch (IOException e) {
            say(Theme.errorText(), e.getMessage());
        }
    }

    private void importSettings() {
        File f = open();
        if (f == null) return;
        try {
            CosmicSettings.save(CosmicSettings.importJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)));
            load();
            applied(running -> Msg.get("set.imported", f.getName()));
        } catch (IOException | IllegalArgumentException e) {
            say(Theme.errorText(), e.getMessage());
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
        JTextArea text = new JTextArea(Msg.get("set.about.text", CosmicAiService.PLUGIN_VERSION, "en".equals(Msg.language()) ? CosmicAiService.BUILD_FEATURES_EN : CosmicAiService.BUILD_FEATURES, vp,
                com.cosmic.vpplugin.service.TechLog.path()), 13, 50);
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
        status.setText(UiKit.html(text));
    }

    private static String now() {
        return new SimpleDateFormat("HH:mm:ss").format(new Date());
    }

    // ------------------------------------------------------------------ costruzione

    /** Un'etichetta alta quanto serve al suo testo nella larghezza che ha (P-10.1.126): da sola una JLabel chiede sempre una riga e taglia il resto. */
    private static JLabel wrapped() {
        return new JLabel(" ") {
            @Override
            public Dimension getPreferredSize() {
                javax.swing.text.View text = (javax.swing.text.View) getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey);
                if (text == null || getWidth() <= 0) return super.getPreferredSize();
                text.setSize(getWidth(), 0);
                return new Dimension(40, (int) Math.ceil(text.getPreferredSpan(javax.swing.text.View.Y_AXIS)));
            }

            @Override
            public Dimension getMinimumSize() { return getPreferredSize(); }

            @Override
            public void setBounds(int x, int y, int width, int height) {
                boolean wider = width != getWidth();
                super.setBounds(x, y, width, height);
                if (wider) revalidate();
            }
        };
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
            if (field instanceof JTextField) TextUndo.install((JTextField) field);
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
            JCheckBox box = new JCheckBox(Msg.get(labelKey));
            box.setToolTipText(Msg.get(labelKey + ".tip"));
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
