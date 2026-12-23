package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Le correzioni a mano dei movimenti, con annulla e ripeti. Un gesto (una cella, o la stessa correzione su piu' righe) e' un passo solo.
 * Annullare riporta la riga com'era, segni compresi ("corretto a mano", "non misurato"). Java puro: chi chiama ricalcola i CFP. Solo EDT.
 */
public final class ManualEdits {

    /** Campo di un movimento che si corregge a mano. */
    public enum Field { FUNCTIONAL_USER, DATA_MOVEMENT, DATA_GROUP, OBJECT_OF_INTEREST }

    /** I passi che si possono annullare. */
    static final int KEPT = 200;

    private static final class Values {
        final String type, group, object, user;
        final boolean edited, unmeasured;

        Values(SubProcess sp) {
            type = sp.dataMovementType;
            group = sp.dataGroup;
            object = sp.objectOfInterest;
            user = sp.functionalUser;
            edited = sp.manuallyEdited;
            unmeasured = sp.unmeasured;
        }

        void writeTo(SubProcess sp) {
            sp.dataMovementType = type;
            sp.dataGroup = group;
            sp.objectOfInterest = object;
            sp.functionalUser = user;
            sp.manuallyEdited = edited;
            sp.unmeasured = unmeasured;
        }
    }

    private static final class Change {
        final SubProcess row;
        final Values before, after;

        Change(SubProcess row, Values before) {
            this.row = row;
            this.before = before;
            this.after = new Values(row);
        }
    }

    private final Deque<List<Change>> done = new ArrayDeque<>(), undone = new ArrayDeque<>();

    /** Il modello e' cambiato da sotto (un'analisi, un altro progetto): non c'e' piu' niente da annullare. */
    public void clear() {
        done.clear();
        undone.clear();
    }

    public boolean canUndo() { return !done.isEmpty(); }
    public boolean canRedo() { return !undone.isEmpty(); }

    /**
     * Scrive {@code value} in {@code field} di ogni riga.
     *
     * @param value per {@link Field#DATA_MOVEMENT}: Entry/Exit/Read/Write/E/X/R/W oppure "No data movement"/vuoto
     * @return gli use case cambiati; vuoto se il valore non e' valido o non cambia niente
     */
    public Set<UseCase> apply(CosmicJsonModel model, Collection<SubProcess> rows, Field field, String value) {
        String text = value == null || value.trim().isEmpty() ? null : value.trim();
        if (field == Field.DATA_MOVEMENT) {
            text = CosmicMicroLoop.canonicalMovement(value == null ? "" : value.trim());
            if (CosmicMicroLoop.INVALID.equals(text)) return new LinkedHashSet<>();
        }
        List<Change> step = new ArrayList<>();
        for (SubProcess sp : rows) {
            boolean same = Objects.equals(text, read(sp, field));
            if (same && !(field == Field.DATA_MOVEMENT && sp.unmeasured)) continue;
            Values before = new Values(sp);
            write(sp, field, text);
            sp.manuallyEdited = true;
            sp.unmeasured = false;
            step.add(new Change(sp, before));
        }
        if (!step.isEmpty()) {
            done.push(step);
            if (done.size() > KEPT) done.removeLast();
            undone.clear();
        }
        return owners(model, step);
    }

    /** @return gli use case cambiati; vuoto se non c'e' niente da annullare */
    public Set<UseCase> undo(CosmicJsonModel model) { return move(model, done, undone, true); }

    public Set<UseCase> redo(CosmicJsonModel model) { return move(model, undone, done, false); }

    /** Un passo le cui righe non ci sono piu' (use case cancellato in VP) si salta. */
    private static Set<UseCase> move(CosmicJsonModel model, Deque<List<Change>> from, Deque<List<Change>> to, boolean back) {
        while (!from.isEmpty()) {
            List<Change> step = from.pop();
            Set<UseCase> owners = owners(model, step);
            if (owners.isEmpty()) continue;
            for (Change c : step) (back ? c.before : c.after).writeTo(c.row);
            to.push(step);
            return owners;
        }
        return new LinkedHashSet<>();
    }

    private static Set<UseCase> owners(CosmicJsonModel model, List<Change> step) {
        Set<UseCase> out = new LinkedHashSet<>();
        if (step.isEmpty()) return out;
        for (UseCase uc : model.allUseCases()) {
            for (FunctionalProcess fp : uc.functionalProcesses) {
                for (SubProcess sp : fp.subProcesses) for (Change c : step) if (c.row == sp) out.add(uc);
            }
        }
        return out;
    }

    private static String read(SubProcess sp, Field field) {
        switch (field) {
            case DATA_MOVEMENT: return sp.dataMovementType;
            case DATA_GROUP: return sp.dataGroup;
            case OBJECT_OF_INTEREST: return sp.objectOfInterest;
            default: return sp.functionalUser;
        }
    }

    private static void write(SubProcess sp, Field field, String text) {
        switch (field) {
            case DATA_MOVEMENT: sp.dataMovementType = text; break;
            case DATA_GROUP: sp.dataGroup = text; break;
            case OBJECT_OF_INTEREST: sp.objectOfInterest = text; break;
            default: sp.functionalUser = text;
        }
    }
}
