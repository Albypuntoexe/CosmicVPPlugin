package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * La revisione a mano della misura, con annulla e ripeti: correggere, togliere e aggiungere un movimento, segnare un processo come rivisto.
 * Un gesto (una cella, o la stessa correzione su piu' righe) e' un passo solo. Ogni riga corretta conserva la proposta dell'LLM. Annullare
 * riporta tutto com'era, segni compresi. Java puro: chi chiama ricalcola i CFP. Solo EDT.
 */
public final class ManualEdits {

    /** Campo di un movimento che si corregge a mano. */
    public enum Field { FUNCTIONAL_USER, DATA_MOVEMENT, DATA_GROUP, OBJECT_OF_INTEREST }

    /** I passi che si possono annullare. */
    static final int KEPT = 200;

    private static final class Values {
        final String type, group, object, user;
        final boolean edited, unmeasured;
        final String[] proposed;

        Values(SubProcess sp) {
            type = sp.dataMovementType;
            group = sp.dataGroup;
            object = sp.objectOfInterest;
            user = sp.functionalUser;
            edited = sp.manuallyEdited;
            unmeasured = sp.unmeasured;
            proposed = sp.proposed;
        }

        void writeTo(SubProcess sp) {
            sp.dataMovementType = type;
            sp.dataGroup = group;
            sp.objectOfInterest = object;
            sp.functionalUser = user;
            sp.manuallyEdited = edited;
            sp.unmeasured = unmeasured;
            sp.proposed = proposed;
        }
    }

    private static final class Change {
        final FunctionalProcess process;
        final Runnable back, forth;

        Change(FunctionalProcess process, Runnable back, Runnable forth) {
            this.process = process;
            this.back = back;
            this.forth = forth;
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
     * Scrive {@code value} in {@code field} di ogni riga. "Nessun movimento" su una riga aggiunta a mano la toglie; su una riga dell'LLM
     * resta la frase, con la sua proposta.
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
            FunctionalProcess fp = processOf(model, sp);
            if (fp == null) continue;
            if (field == Field.DATA_MOVEMENT && text == null && sp.added) {
                final int at = fp.subProcesses.indexOf(sp);
                fp.subProcesses.remove(at);
                step.add(new Change(fp, () -> fp.subProcesses.add(at, sp), () -> fp.subProcesses.remove(sp)));
                continue;
            }
            boolean same = Objects.equals(text, read(sp, field));
            if (same && !(field == Field.DATA_MOVEMENT && sp.unmeasured)) continue;
            final Values before = new Values(sp);
            if (sp.proposed == null && !sp.added) sp.proposed = new String[]{nz(sp.dataMovementType), nz(sp.dataGroup), nz(sp.objectOfInterest), nz(sp.functionalUser)};
            write(sp, field, text);
            sp.manuallyEdited = true;
            sp.unmeasured = false;
            final Values after = new Values(sp);
            step.add(new Change(fp, () -> before.writeTo(sp), () -> after.writeTo(sp)));
        }
        return remember(model, step);
    }

    /** Aggiunge {@code row} al processo, dopo l'ultima riga della stessa frase o in fondo. */
    public Set<UseCase> add(CosmicJsonModel model, FunctionalProcess fp, SubProcess row) {
        row.added = true;
        row.manuallyEdited = true;
        int after = -1;
        for (int i = 0; i < fp.subProcesses.size(); i++) if (Objects.equals(fp.subProcesses.get(i).description, row.description)) after = i;
        final int at = after < 0 ? fp.subProcesses.size() : after + 1;
        row.step = after >= 0 ? fp.subProcesses.get(after).step : at == 0 ? 1 : fp.subProcesses.get(at - 1).step + 1;
        if (after >= 0) row.inlinedFrom = fp.subProcesses.get(after).inlinedFrom;
        fp.subProcesses.add(at, row);
        return remember(model, Collections.singletonList(new Change(fp, () -> fp.subProcesses.remove(row), () -> fp.subProcesses.add(at, row))));
    }

    /** @param mark quando (e da chi) sono stati rivisti; null toglie il segno */
    public Set<UseCase> review(CosmicJsonModel model, Collection<FunctionalProcess> processes, String mark) {
        List<Change> step = new ArrayList<>();
        for (FunctionalProcess fp : new LinkedHashSet<>(processes)) {
            final String before = fp.reviewed;
            if ((before == null) == (mark == null)) continue;
            fp.reviewed = mark;
            step.add(new Change(fp, () -> fp.reviewed = before, () -> fp.reviewed = mark));
        }
        return remember(model, step);
    }

    private Set<UseCase> remember(CosmicJsonModel model, List<Change> step) {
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

    /** Un passo i cui processi non ci sono piu' (use case cancellato in VP) si salta. */
    private static Set<UseCase> move(CosmicJsonModel model, Deque<List<Change>> from, Deque<List<Change>> to, boolean back) {
        while (!from.isEmpty()) {
            List<Change> step = from.pop();
            Set<UseCase> owners = owners(model, step);
            if (owners.isEmpty()) continue;
            if (back) for (int i = step.size() - 1; i >= 0; i--) step.get(i).back.run();
            else for (Change c : step) c.forth.run();
            to.push(step);
            return owners;
        }
        return new LinkedHashSet<>();
    }

    private static Set<UseCase> owners(CosmicJsonModel model, List<Change> step) {
        Set<UseCase> out = new LinkedHashSet<>();
        for (UseCase uc : model.allUseCases()) {
            for (FunctionalProcess fp : uc.functionalProcesses) for (Change c : step) if (c.process == fp) out.add(uc);
        }
        return out;
    }

    private static FunctionalProcess processOf(CosmicJsonModel model, SubProcess row) {
        for (UseCase uc : model.allUseCases()) {
            for (FunctionalProcess fp : uc.functionalProcesses) if (fp.subProcesses.contains(row)) return fp;
        }
        return null;
    }

    private static String nz(String s) { return s == null ? "" : s; }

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
