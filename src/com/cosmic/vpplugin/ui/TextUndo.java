package com.cosmic.vpplugin.ui;

import javax.swing.AbstractAction;
import javax.swing.KeyStroke;
import javax.swing.text.JTextComponent;
import javax.swing.undo.UndoManager;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

/** Ctrl+Z e Ctrl+Y dentro un campo di testo, come in un blocco note: Swing da solo non li ha. */
final class TextUndo {

    private final UndoManager manager = new UndoManager();

    private TextUndo() { }

    static TextUndo install(JTextComponent field) {
        TextUndo u = new TextUndo();
        field.getDocument().addUndoableEditListener(u.manager);
        // chi sostituisce il documento ricomincia da capo
        field.addPropertyChangeListener("document", e -> {
            u.forget();
            field.getDocument().addUndoableEditListener(u.manager);
        });
        key(field, "text-undo", KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), () -> { if (u.manager.canUndo()) u.manager.undo(); });
        key(field, "text-redo", KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK), () -> { if (u.manager.canRedo()) u.manager.redo(); });
        field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK), "text-redo");
        return u;
    }

    /** Il testo messo dal programma non e' una modifica di chi scrive. */
    void forget() { manager.discardAllEdits(); }

    private static void key(JTextComponent field, String name, KeyStroke stroke, Runnable action) {
        field.getInputMap().put(stroke, name);
        field.getActionMap().put(name, new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(ActionEvent e) { if (field.isEditable() && field.isEnabled()) action.run(); }
        });
    }
}
