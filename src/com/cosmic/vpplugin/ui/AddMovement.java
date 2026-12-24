package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/** La finestra "Aggiungi un movimento": da quale frase viene (o il motivo), tipo, data group, oggetto, functional user. */
final class AddMovement {

    private static final String[] TYPES = {"E", "X", "R", "W"};

    final JPanel panel = new JPanel(new GridBagLayout());
    final JComboBox<String> sentence = new JComboBox<>(), type = new JComboBox<>(), group, object, user;
    final JTextField reason = new JTextField(40);
    private final JLabel problem = new JLabel(" ");
    private int row;

    /** @param near la riga da cui si parte: la sua frase e' gia' scelta; puo' essere null */
    AddMovement(Collection<UseCase> all, FunctionalProcess fp, SubProcess near) {
        for (SubProcess sp : fp.subProcesses) if (!sp.added || sp.reason == null) once(sentence, sp.description);
        sentence.addItem(Msg.get("add.noSentence"));
        sentence.setSelectedItem(near == null || near.reason != null ? Msg.get("add.noSentence") : near.description);
        sentence.setPrototypeDisplayValue("x".repeat(60));
        sentence.setRenderer(new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean hasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, hasFocus);
                setToolTipText(String.valueOf(value));
                return this;
            }
        });
        type.addItem("");
        for (String t : TYPES) type.addItem(Msg.get("struct.type." + t));
        TreeSet<String> groups = new TreeSet<>(String.CASE_INSENSITIVE_ORDER), objects = new TreeSet<>(String.CASE_INSENSITIVE_ORDER), users = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (UseCase uc : all) {
            for (FunctionalProcess p : uc.functionalProcesses) {
                for (SubProcess sp : p.subProcesses) {
                    if (p == fp) keep(groups, sp.dataGroup);
                    keep(objects, sp.objectOfInterest);
                    keep(users, sp.functionalUser);
                }
            }
        }
        group = written(groups);
        object = written(objects);
        user = written(users);
        line("add.sentence", sentence);
        line("add.reason", reason);
        line("add.type", type);
        line("struct.col.group", group);
        line("struct.col.object", object);
        line("struct.col.user", user);
        problem.setForeground(Theme.errorText());
        line(null, problem);
        TextUndo.install(reason);
        sentence.addActionListener(e -> follow());
        type.addActionListener(e -> follow());
        follow();
    }

    /** Il motivo serve solo senza una frase; il functional user solo per chi attraversa il confine. */
    private void follow() {
        reason.setEnabled(!fromSentence());
        user.setEnabled(type.getSelectedIndex() <= 2);
    }

    private boolean fromSentence() { return sentence.getSelectedIndex() < sentence.getItemCount() - 1; }

    /** @return null se manca qualcosa */
    SubProcess result() {
        String g = text(group), o = text(object), why = reason.getText().trim();
        if (type.getSelectedIndex() <= 0 || g == null && o == null || !fromSentence() && why.isEmpty()) return null;
        SubProcess sp = new SubProcess();
        sp.dataMovementType = TYPES[type.getSelectedIndex() - 1];
        sp.dataGroup = g == null ? o : g;
        sp.objectOfInterest = o == null ? g : o;
        sp.functionalUser = user.isEnabled() ? text(user) : null;
        sp.description = fromSentence() ? String.valueOf(sentence.getSelectedItem()) : why;
        if (!fromSentence()) sp.reason = why;
        return sp;
    }

    /** @return null se si annulla */
    static SubProcess ask(Component parent, Collection<UseCase> all, FunctionalProcess fp, SubProcess near) {
        AddMovement a = new AddMovement(all, fp, near);
        while (JOptionPane.showConfirmDialog(parent, a.panel, Msg.get("add.title", fp.fpName), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            SubProcess sp = a.result();
            if (sp != null) return sp;
            a.problem.setText(Msg.get("add.missing"));
        }
        return null;
    }

    private void line(String key, JComponent c) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = row++;
        g.insets = new Insets(3, 3, 3, 6);
        g.anchor = GridBagConstraints.WEST;
        if (key != null) panel.add(UiKit.label(Msg.get(key)), g);
        g.gridx = 1;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        panel.add(c, g);
    }

    private static JComboBox<String> written(Collection<String> known) {
        List<String> items = new ArrayList<>(known);
        items.add(0, "");
        JComboBox<String> c = new JComboBox<>(items.toArray(new String[0]));
        c.setEditable(true);
        return c;
    }

    private static String text(JComboBox<String> c) {
        Object v = c.isEditable() ? c.getEditor().getItem() : c.getSelectedItem();
        return v == null || v.toString().trim().isEmpty() ? null : v.toString().trim();
    }

    private static void once(JComboBox<String> c, String text) {
        for (int i = 0; i < c.getItemCount(); i++) if (c.getItemAt(i).equals(text)) return;
        if (text != null && !text.isEmpty()) c.addItem(text);
    }

    private static void keep(Collection<String> to, String s) { if (s != null && !s.trim().isEmpty()) to.add(s.trim()); }
}
