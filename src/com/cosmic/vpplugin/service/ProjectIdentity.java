package com.cosmic.vpplugin.service;

import com.vp.plugin.model.IProject;

import java.io.File;
import java.util.Objects;

/**
 * v6.0 - Identita' LOGICA di un progetto Visual Paradigm.
 *
 * Visual Paradigm spesso riusa la stessa istanza Java di {@code IProject} ricaricandone il contenuto (File > New,
 * File > Open): confrontare i riferimenti ({@code ==}) non basta, e a volte e' vero il contrario (un'istanza nuova per lo
 * stesso progetto). L'identita' e' quindi la terna {@code (project.getId(), percorso del .vpp, nome)}:
 * <ul>
 *   <li>stesso id e stesso percorso -> stesso progetto;</li>
 *   <li>stesso id ma percorso diverso -> "Salva con nome" / primo salvataggio: STESSO progetto (si adotta il nuovo
 *       percorso), a meno che un progetto salvato diventi di colpo "non salvato" con lo stesso id (= contenuto nuovo
 *       nella stessa istanza: progetto DIVERSO);</li>
 *   <li>id diverso -> progetto diverso;</li>
 *   <li>id non disponibile -> si confrontano percorso (se c'e') e, per i progetti non salvati, il nome.</li>
 * </ul>
 * Il getter dell'id e' invocato per riflessione (stesso approccio di {@code VpProjectReader}): nessuna dipendenza
 * dalla firma esatta dell'edizione di VP.
 */
public final class ProjectIdentity {

    /** {@code project.getId()}, null se non disponibile. */
    public final String id;
    /** Percorso assoluto del .vpp, null se il progetto non e' stato ancora salvato. */
    public final String path;
    /** Nome del progetto (solo informativo e per il confronto dei progetti non salvati senza id). */
    public final String name;

    public ProjectIdentity(String id, String path, String name) {
        this.id = blankToNull(id);
        this.path = blankToNull(path);
        this.name = name == null ? "" : name;
    }

    /** null se {@code project} e' null (nessun progetto aperto). */
    public static ProjectIdentity of(IProject project) {
        if (project == null) return null;
        String id = null;
        Object o = VpProjectReader.endOf(project, "getId");
        if (o != null) id = String.valueOf(o);
        File f = fileOf(project);
        String name = null;
        try {
            name = project.getName();
        } catch (RuntimeException ignored) { /* nome non disponibile */ }
        return new ProjectIdentity(id, f == null ? null : f.getAbsolutePath(), name);
    }

    /** Il .vpp del progetto; null se non e' (ancora) su disco. */
    private static File fileOf(IProject project) {
        try {
            File f = project.getProjectFile();
            return f == null || f.getName().isEmpty() || f.isDirectory() ? null : f;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** true se {@code a} e {@code b} designano lo stesso progetto logico (vedi la descrizione della classe). */
    public static boolean same(ProjectIdentity a, ProjectIdentity b) {
        if (a == null || b == null) return false;
        if (a.id != null && b.id != null) {
            if (!a.id.equals(b.id)) return false;
            return !(a.path != null && b.path == null);       // salvato -> "non salvato" con lo stesso id: contenuto nuovo
        }
        if (a.path != null && b.path != null) return a.path.equals(b.path);
        if (a.path == null && b.path == null) return a.name.equals(b.name);
        return false;
    }

    @Override
    public String toString() {
        return "[id=" + id + ", path=" + (path == null ? "<non salvato>" : path) + ", name=" + name + "]";
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof ProjectIdentity)) return false;
        ProjectIdentity p = (ProjectIdentity) o;
        return Objects.equals(id, p.id) && Objects.equals(path, p.path) && name.equals(p.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, path, name);
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}
