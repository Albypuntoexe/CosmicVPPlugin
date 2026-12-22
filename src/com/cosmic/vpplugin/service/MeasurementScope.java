package com.cosmic.vpplugin.service;

import java.util.Set;

/**
 * Cio' che chi misura decide prima della misura: quali use case (posizioni nell'elenco letto; COSMIC MM Part 1, RULE 2) e la versione del
 * software (RULE 26 a). Il plugin la usa anche per proporre i valori di partenza.
 */
public final class MeasurementScope {

    public final Set<Integer> positions;
    public final String softwareVersion;

    public MeasurementScope(Set<Integer> positions, String softwareVersion) {
        this.positions = positions;
        this.softwareVersion = softwareVersion == null ? "" : softwareVersion.trim();
    }

    /** Si misura solo se c'e' almeno uno use case e si sa quale versione del software si misura. */
    public boolean complete() {
        return !positions.isEmpty() && !softwareVersion.isEmpty();
    }
}
