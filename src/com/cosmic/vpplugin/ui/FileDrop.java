package com.cosmic.vpplugin.ui;

import javax.swing.JComponent;
import javax.swing.TransferHandler;
import javax.swing.text.JTextComponent;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.io.File;
import java.util.List;
import java.util.function.Consumer;

/** Un file trascinato su un componente. Un testo in sola lettura continua a copiare la sua selezione. */
final class FileDrop extends TransferHandler {

    private static final long serialVersionUID = 1L;
    private final transient Consumer<File> dropped;

    private FileDrop(Consumer<File> dropped) { this.dropped = dropped; }

    static void on(Consumer<File> dropped, JComponent... components) {
        for (JComponent c : components) c.setTransferHandler(new FileDrop(dropped));
    }

    @Override public boolean canImport(TransferSupport s) { return s.isDrop() && s.isDataFlavorSupported(DataFlavor.javaFileListFlavor); }

    @Override
    public boolean importData(TransferSupport s) {
        if (!canImport(s)) return false;
        try {
            List<?> files = (List<?>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
            if (files.isEmpty()) return false;
            dropped.accept((File) files.get(0));
            return true;
        } catch (java.awt.datatransfer.UnsupportedFlavorException | java.io.IOException e) {
            return false;
        }
    }

    @Override public int getSourceActions(JComponent c) { return c instanceof JTextComponent ? COPY : NONE; }

    @Override
    protected Transferable createTransferable(JComponent c) {
        String text = c instanceof JTextComponent ? ((JTextComponent) c).getSelectedText() : null;
        return text == null ? null : new StringSelection(text);
    }
}
