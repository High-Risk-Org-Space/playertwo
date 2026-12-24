package dev.playertwo.core.nav;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One committed navigation path at a time.
 *
 * <p>Navigation plans once and each step continues the same path. A new
 * plan is only accepted when the situation changed: the committed path
 * completed, was invalidated with a recorded reason (step blocked, world
 * changed under the path, target changed, survival preemption), or the
 * request is for a genuinely different plan. An identical plan may
 * retry once after an invalidation: step-blocked, world-changed and
 * survival invalidations are themselves a situation change (own
 * execution), and banning the sole legitimate approach on the first
 * one starved it (run 51483212093 diamond42 identical skipApproach
 * x152/501t). A second identical invalidation bans it: executing it
 * again on unchanged state is the place/mine and skip-repick loop
 * class (segments 51351818595 identical 24-node route x1336,
 * 51425012327 approach re-placed x7840). Fingerprint oscillation
 * (floor placed, mined, placed) does not evade the ban: every
 * fingerprint is counted, so oscillation is bounded to two cycles.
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
    /** Why a committed path ended. Only SELF bans the identical plan on
     *  unchanged state; OUTSIDE (survival preemption, job/goal ended, target
     *  changed) and CHANCE outcomes are state changes, so the original
     *  target may legitimately replan the same route afterwards. */
    public enum Cause { SELF, OUTSIDE, CHANCE }

    private String lastInvalidationReason;
    private Cause lastInvalidationCause;
    private final Map<String, Integer> invalidated = new LinkedHashMap<>();

    public Decision request(String target, String plan, String fingerprint) {
        if (activeTarget != null) {
            if (target.equals(activeTarget) && plan.equals(activePlan)) return Decision.CONTINUE;
            return Decision.TARGET_CHANGE;
        }
        if (invalidated.getOrDefault(key(target, plan, fingerprint), 0) >= 2) return Decision.IDENTICAL_REPLAN;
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
    public void invalidate(String reason) { invalidate(reason, Cause.SELF); }

    public void invalidate(String reason, Cause cause) {
        if (activeTarget == null) return;
        if (cause == Cause.SELF) {
            invalidated.merge(key(activeTarget, activePlan, activeFingerprint), 1, Integer::sum);
            if (invalidated.size() > 256) invalidated.remove(invalidated.keySet().iterator().next());
        }
        lastInvalidationReason = reason;
        lastInvalidationCause = cause;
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
    public Cause lastInvalidationCause() { return lastInvalidationCause; }

    private static String key(String target, String plan, String fingerprint) {
        return target + "|" + plan + "|" + fingerprint;
    }
}
