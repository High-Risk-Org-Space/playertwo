package dev.playertwo.core.nav;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * One committed navigation path at a time.
 *
 * <p>Navigation plans once and each step continues the same path. A new
 * plan is only accepted when the situation changed: the committed path
 * completed, was invalidated with a recorded reason (step blocked, world
 * changed under the path, target changed, survival preemption), or the
 * request is for a genuinely different plan. Replanning the identical
 * plan (same target, same nodes, same step-cell fingerprint) after it
 * was invalidated is refused: executing it again on unchanged state is
 * the place/mine and skip-repick loop class (segments 51351818595
 * identical 24-node route x1336, 51425012327 approach re-placed x7840).
 * Fingerprint oscillation (floor placed, mined, placed) does not evade
 * the ban: every invalidated fingerprint for a plan is remembered.
 */
public final class PathCommitment {

    public enum Decision {
        /** No path was committed (or the old one ended); this plan is now committed. */
        COMMIT,
        /** The requested plan is the committed path; keep executing it. */
        CONTINUE,
        /** A different target/plan was requested while a path is committed.
         *  The caller must finish, invalidate with a reason, or preempt;
         *  the committed path keeps executing meanwhile. */
        TARGET_CHANGE,
        /** Identical plan already invalidated on this state; never execute again. */
        IDENTICAL_REPLAN
    }

    private String activeTarget;
    private String activePlan;
    private String activeFingerprint;
    private String lastInvalidationReason;
    private final Set<String> invalidated = new LinkedHashSet<>();

    public Decision request(String target, String plan, String fingerprint) {
        if (activeTarget != null) {
            if (target.equals(activeTarget) && plan.equals(activePlan)) return Decision.CONTINUE;
            return Decision.TARGET_CHANGE;
        }
        if (invalidated.contains(key(target, plan, fingerprint))) return Decision.IDENTICAL_REPLAN;
        activeTarget = target;
        activePlan = plan;
        activeFingerprint = fingerprint;
        return Decision.COMMIT;
    }

    /** The committed path grew by splicing the next segment: same path, longer plan. */
    public void extend(String plan) {
        if (activeTarget != null) activePlan = plan;
    }

    /** Situation changed: end the committed path and remember why, so the
     *  identical plan on the same state is not executed again. */
    public void invalidate(String reason) {
        if (activeTarget == null) return;
        invalidated.add(key(activeTarget, activePlan, activeFingerprint));
        if (invalidated.size() > 256) invalidated.remove(invalidated.iterator().next());
        lastInvalidationReason = reason;
        activeTarget = null;
        activePlan = null;
        activeFingerprint = null;
    }

    /** Path walked to its end: no ban; the same plan may be committed again later. */
    public void complete() {
        activeTarget = null;
        activePlan = null;
        activeFingerprint = null;
    }

    public boolean active() { return activeTarget != null; }
    public String activeTarget() { return activeTarget; }
    public String lastInvalidationReason() { return lastInvalidationReason; }

    private static String key(String target, String plan, String fingerprint) {
        return target + "|" + plan + "|" + fingerprint;
    }
}
