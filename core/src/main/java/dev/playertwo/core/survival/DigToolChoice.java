package dev.playertwo.core.survival;

import java.util.List;

/**
 * Dig primitive tool selection: which carried stack breaks a block.
 * Facts are derived by the platform (sampled loot yield with that stack,
 * destroy speed, replacement tier, durability left); no kind table here,
 * so shears/silk-touch/modded tools compete on what they actually yield.
 */
public final class DigToolChoice {
    /** One candidate stack; {@code item} empty is the bare hand. */
    public record Candidate(String item, double expectedYield, double destroySpeed,
                            int tier, double durabilityLeft) {}

    private DigToolChoice() {}

    /**
     * Best candidate: highest expected yield first (a tool that keeps the
     * drop beats a faster one that loses it), then cheapest adequate —
     * lowest tier among tools at least as fast as the hand, durability as
     * tiebreak. Yield differences under 0.05 are sampling noise.
     */
    public static Candidate choose(List<Candidate> candidates) {
        Candidate best = null;
        for (Candidate c : candidates) {
            if (best == null || better(c, best)) best = c;
        }
        return best;
    }

    private static boolean better(Candidate c, Candidate best) {
        if (Math.abs(c.expectedYield() - best.expectedYield()) >= 0.05)
            return c.expectedYield() > best.expectedYield();
        boolean cFast = c.destroySpeed() > 1.0, bestFast = best.destroySpeed() > 1.0;
        if (cFast != bestFast) return cFast;
        int ct = c.tier() < 0 ? 99 : c.tier(), bt = best.tier() < 0 ? 99 : best.tier();
        if (ct != bt) return ct < bt;
        if (Math.abs(c.destroySpeed() - best.destroySpeed()) >= 0.01)
            return c.destroySpeed() > best.destroySpeed();
        // Finish the more-worn duplicate tool first instead of round-robining
        // across equal-tier tools (frees inventory slots naturally and lets
        // tool wear/replan trigger after one tool lifetime instead of N).
        return c.durabilityLeft() < best.durabilityLeft();
    }
}
