package dev.playertwo.mc.category.communication;

import dev.playertwo.core.report.EventRing;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.DebugLog;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Communication owner (docs/entitybody-topology-map.md): what the companion
 * says, the current problem it reports, the debug trace, and the decision
 * timeline failure dumps read. Callers state intent — a message, a problem,
 * a decision with its reason — and this class owns suppression, expiry and
 * recording. Extracted from EntityBody with identical semantics; EntityBody
 * delegates.
 */
public final class Reporter {
    private final CompanionEntity me;
    private final EventRing events = new EventRing(300);
    private String problem = "";
    private int problemAt;
    private String lastDbg = "";
    private int lastDbgTick = -1000, suppressed;

    public Reporter(CompanionEntity me) {
        this.me = me;
    }

    public void fail(String why) { problem = why; problemAt = me.tickCount; dbg("problem: " + why); }

    public String problem() { return me.tickCount - problemAt < 1200 ? problem : ""; }

    public void clearProblem() { problem = ""; }

    public void say(String message) {
        ServerPlayer owner = me.ownerPlayer();
        Component c = Component.literal("<" + me.getName().getString() + "> " + message);
        if (owner != null) owner.sendSystemMessage(c);
        else ((net.minecraft.server.level.ServerLevel) me.level()).getServer().getPlayerList().broadcastSystemMessage(c, false);
    }

    public void debug(String line) {
        if (line.startsWith("goal ") && !line.endsWith("(idle chore)")) DebugLog.markTask(me.getName().getString());
        dbg(line);
    }

    /** Same line again within 5 s is counted, not repeated, so a stuck loop doesn't bury the log. */
    public void dbg(String line) {
        if (line.equals(lastDbg) && me.tickCount - lastDbgTick < 100) { suppressed++; return; }
        if (suppressed > 0) DebugLog.log(me.getName().getString(), "(previous line repeated " + suppressed + " more times)");
        suppressed = 0; lastDbg = line; lastDbgTick = me.tickCount;
        DebugLog.log(me.getName().getString(), line);
    }

    /** Record one detailed action for the failure dump: subsystem, caller, target, mining
     *  before/after, navigation state, position, reason. Repeats collapse in the ring. */
    public void event(String subsystem, String caller, String action, BlockPos at,
                      float miningBefore, float miningAfter, String reason) {
        // Also to the debug log (dbg suppresses consecutive identical lines for
        // 100t): the stall detector reads log lines live, the ring only reaches
        // the post-stall dump — registerPoi x19435 (segment 51304101027) was
        // counted in the dump but invisible to any detector while it repeated.
        dbg("decision-event " + subsystem + "/" + caller + "/" + action
                + (at == null ? "" : " @ " + at.toShortString())
                + (reason == null || reason.isEmpty() ? "" : " " + reason));
        events.add(new EventRing.Event(me.tickCount, subsystem, caller, action,
                at == null ? "" : at.toShortString(), miningBefore, miningAfter,
                me.getNavigation().isDone() ? "idle" : "moving",
                me.blockPosition().toShortString(), reason == null ? "" : reason));
    }

    /** Brain decision (goal/plan/step/idle/stop) recorded with tick, position and reason. */
    public void decision(String action, String target, String reason) {
        dbg("decision-event decision/brain/" + action
                + (target == null || target.isEmpty() ? "" : " " + target)
                + (reason == null || reason.isEmpty() ? "" : " " + reason));
        events.add(new EventRing.Event(me.tickCount, "decision", "brain", action,
                target == null ? "" : target, -1, -1,
                me.getNavigation().isDone() ? "idle" : "moving",
                me.blockPosition().toShortString(), reason == null ? "" : reason));
    }

    /** The last meaningful actions/decisions, oldest first, for /companion debug events and dumps. */
    public List<String> recentEvents(int n) { return events.meaningfulTail(n); }
}
