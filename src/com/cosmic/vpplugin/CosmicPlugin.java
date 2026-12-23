package com.cosmic.vpplugin;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.CosmicAiService;
import com.cosmic.vpplugin.service.PluginDescriptor;
import com.cosmic.vpplugin.service.TechLog;
import com.cosmic.vpplugin.ui.CosmicAnalyzerDialogHandler;
import com.vp.plugin.ApplicationManager;
import com.vp.plugin.VPPlugin;
import com.vp.plugin.VPPluginInfo;

import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.io.InputStream;

/** L'avvio del plugin. Il pannello si apre dalla scheda "Plugin", dal tasto destro su un diagramma o con Ctrl+Alt+C. */
public class CosmicPlugin implements VPPlugin {

    private static final String ACTION_ID = "com.cosmic.vpplugin.open";
    private static final int SHORTCUT_KEYCODE = KeyEvent.VK_C;
    private static final int SHORTCUT_MODIFIERS = KeyEvent.CTRL_DOWN_MASK | KeyEvent.ALT_DOWN_MASK;
    private KeyEventDispatcher keyEventDispatcher;

    @Override
    public void loaded(VPPluginInfo info) {
        TechLog.open(info.getPluginDir(), "COSMIC AI Analyzer " + CosmicAiService.PLUGIN_VERSION + ", Visual Paradigm "
                + ApplicationManager.instance().getBuildNo() + ", Java " + System.getProperty("java.version") + ", " + System.getProperty("os.name"));
        CosmicAiService.getInstance().applyLanguage();
        CosmicAiService.getInstance().start();
        installGlobalShortcut();
        ApplicationManager.instance().getViewManager().showMessage(startMessage(info));
        TechLog.add("Cartella " + info.getPluginDir() + ", jar del " + jarDate() + ", azione "
                + ACTION_ID + (registered() ? " registrata" : " NON registrata"));
    }

    @Override
    public void unloaded() {
        if (keyEventDispatcher != null) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyEventDispatcher);
            keyEventDispatcher = null;
        }
        com.cosmic.vpplugin.ui.CosmicAnalyzerDialogHandler.closeDot();
        CosmicAiService.getInstance().stop();
        TechLog.add("Plugin disattivato.");
        TechLog.close();
    }

    /** Il messaggio di avvio; se e' stato sostituito solo il jar, prima si aggiorna il plugin.xml nella cartella del plugin. */
    private static String startMessage(VPPluginInfo info) {
        String version = CosmicAiService.PLUGIN_VERSION;
        try (InputStream mine = CosmicPlugin.class.getResourceAsStream("plugin.xml")) {
            if (mine == null) TechLog.add("plugin.xml assente nel jar");
            boolean updated = PluginDescriptor.update(mine == null ? null : mine.readAllBytes(), info.getPluginDir());
            return Msg.get(updated ? "plugin.updated" : "plugin.loaded", version);
        } catch (IOException | RuntimeException e) {
            TechLog.error("plugin.xml non aggiornato", e);
            return Msg.get("plugin.notUpdated", version, info.getPluginDir());
        }
    }

    /** Quale jar gira davvero: due jar della stessa versione si distinguono solo dalla data. */
    private static String jarDate() {
        try {
            java.io.File jar = new java.io.File(CosmicPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(jar.lastModified()));
        } catch (Exception e) {
            return "data sconosciuta";
        }
    }

    private static boolean registered() {
        try {
            return ApplicationManager.instance().getActionManager().getAction(ACTION_ID) != null;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private void installGlobalShortcut() {
        keyEventDispatcher = event -> {
            if (event.getID() == KeyEvent.KEY_PRESSED
                    && event.getKeyCode() == SHORTCUT_KEYCODE
                    && (event.getModifiersEx() & SHORTCUT_MODIFIERS) == SHORTCUT_MODIFIERS) {
                CosmicAnalyzerDialogHandler.openOrNotify();
                return true;
            }
            return false;
        };
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyEventDispatcher);
    }
}
