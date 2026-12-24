package dev.playertwo.core.plan;

/**
 * Failed-source exclusions clear only on a recorded state change.
 *
 * <p>Clearing exclusions wholesale on a rest/timer re-chose the identical
 * failing plan with no state change (segment run 51483212093: enchanting
 * table plan re-chosen x127/x151, sugar_cane search failing each time).
 * A state fingerprint covers searched area (chunk), dimension, surface/
 * underground class, inventory/tools and stored items. The first clear
 * for a goal is allowed (the companion may have moved since the source
 * failed); a further clear requires a different fingerprint.
 */
public final class ExclusionGate {
    private String lastClearFingerprint;
    private int clears;

    /** True when exclusions may clear now; records the fingerprint. */
    public boolean tryClear(String fingerprint) {
        if (fingerprint != null && fingerprint.equals(lastClearFingerprint)) return false;
        lastClearFingerprint = fingerprint;
        clears++;
        return true;
    }

    public void reset() { lastClearFingerprint = null; clears = 0; }
    public int clears() { return clears; }
    public String lastClearFingerprint() { return lastClearFingerprint; }
}
