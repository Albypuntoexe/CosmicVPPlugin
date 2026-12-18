package com.cosmic.vpplugin.document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * v10.0 (fase 2) - Cio' che della lettura della struttura serve DOPO l'analisi, salvato nel sidecar accanto al modello: il testo del documento,
 * gli use case con la riga del titolo, ogni relazione con la sua prova (anche quelle rimaste fuori dal modello, con il motivo), le segnalazioni
 * e l'ambito di misura scelto dall'utente. Serve alla validazione "modello vs requisiti", che ritrova ogni prova nel testo grezzo invece di
 * confrontare il modello con lo stesso componente che l'ha costruito (P-8.2.5).
 */
public final class StructureRecord {

    /** Uno use case letto dal documento: id univoco, nome e riga del documento su cui e' ancorato. */
    public static final class UseCaseEntry {
        public final String id;
        public final String name;
        public final String anchor;

        public UseCaseEntry(String id, String name, String anchor) {
            this.id = id;
            this.name = name;
            this.anchor = anchor == null ? "" : anchor;
        }
    }

    public final String documentText;
    public final List<UseCaseEntry> useCases;
    public final List<StructureResult.Relation> relations;
    public final List<StructureResult.Finding> findings;
    /** Use case che l'utente ha lasciato fuori dall'ambito di misura (SPECIFICA C8). */
    public final Set<String> outOfScope;

    public StructureRecord(String documentText, List<UseCaseEntry> useCases, List<StructureResult.Relation> relations,
                           List<StructureResult.Finding> findings, Set<String> outOfScope) {
        this.documentText = documentText == null ? "" : documentText;
        this.useCases = Collections.unmodifiableList(new ArrayList<>(useCases));
        this.relations = Collections.unmodifiableList(new ArrayList<>(relations));
        this.findings = Collections.unmodifiableList(new ArrayList<>(findings));
        this.outOfScope = Collections.unmodifiableSet(new LinkedHashSet<>(outOfScope == null ? Collections.<String>emptySet() : outOfScope));
    }

    /** Dalla lettura appena fatta. */
    public static StructureRecord of(StructureResult r, String documentText, Set<String> outOfScope) {
        TextAnchor a = new TextAnchor(documentText);
        List<UseCaseEntry> ucs = new ArrayList<>();
        for (StructureResult.UseCaseDetail d : r.details) {
            String line = d.anchorStart < 0 ? "" : a.substring(d.anchorStart, a.lineEnd(d.anchorStart)).trim();
            ucs.add(new UseCaseEntry(d.uniqueId, d.name, line));
        }
        return new StructureRecord(documentText, ucs, r.relations, r.findings, outOfScope);
    }
}
