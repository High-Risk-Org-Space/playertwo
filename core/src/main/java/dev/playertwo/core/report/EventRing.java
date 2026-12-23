package dev.playertwo.core.report;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * The most recent things the body actually did, in detail, for failure dumps.
 *
 * <p>The debug log says what the companion meant to do ("heading up to the surface"); when it
 * wedges, the question is which subsystem last touched the state and why it stopped -- which
 * caller reset mining progress, what the give-up reason was, whether navigation was moving.
 * Every action that changes that state records one event here: tick, subsystem, caller,
 * action, target, mining progress before/after, navigation state, position, and the reason.
 * Repeated identical events collapse into one line with a repeat count and tick/position span,
 * so a frozen loop reads as one line ("x2400, ticks 100..2499") instead of burying the dump.
 * {@link #meaningfulTail(int)} is the failure-dump view: decisions, stops, give-ups, target and
 * interaction outcomes, without per-tick mining progress or target-switch noise.
 */
public final class EventRing {
    /** One recorded action. {@code miningBefore}/{@code miningAfter} are -1 when not applicable. */
    public record Event(long tick, String subsystem, String caller, String action, String target,
                        float miningBefore, float miningAfter, String nav, String pos, String reason) {
        String key() {
            // Position is span evidence, not identity: the same action repeated while shuffling
            // around one spot is one xN line showing first -> last position.
            return subsystem + '|' + caller + '|' + action + '|' + target + '|' + nav + '|' + reason;
        }

        String format(long lastTick, int repeats) { return format(lastTick, repeats, pos); }

        String format(long lastTick, int repeats, String lastPos) {
            StringBuilder b = new StringBuilder();
            b.append("t=").append(tick);
            if (repeats > 1) b.append("..").append(lastTick).append(" x").append(repeats);
            b.append(' ').append(subsystem).append('/').append(caller).append(' ').append(action);
            if (target != null && !target.isEmpty()) b.append(" target=").append(target);
            if (miningBefore >= 0 || miningAfter >= 0)
                b.append(String.format(Locale.ROOT, " mining=%.4f->%.4f", miningBefore, miningAfter));
            if (nav != null && !nav.isEmpty()) b.append(" nav=").append(nav);
            if (pos != null && !pos.isEmpty()) {
                b.append(" pos=").append(pos);
                if (lastPos != null && !lastPos.isEmpty() && !lastPos.equals(pos)) b.append(" -> ").append(lastPos);
            }
            if (reason != null && !reason.isEmpty()) b.append(" -- ").append(reason);
            return b.toString();
        }
    }

    private static final class Slot {
        final Event first;
        long lastTick;
        int repeats = 1;
        float lastMiningAfter;
        String lastPos;

        Slot(Event e) { first = e; lastTick = e.tick(); lastMiningAfter = e.miningAfter(); lastPos = e.pos(); }
    }

    private final int capacity;
    private final Deque<Slot> slots = new ArrayDeque<>();

    public EventRing(int capacity) { this.capacity = Math.max(16, capacity); }

    public synchronized void add(Event e) {
        // Same subsystem/caller/action/target/nav/pos/reason again: one line, counted. Mining
        // progress is deliberately not part of the identity -- a loop resetting progress to the
        // same value, or inching it, is one repeated action; the span shows first->last value.
        // The match window covers short alternating cycles (progress -> broken -> reset ->
        // progress at the same spot), which are one repeated action, not four new decisions.
        List<Slot> recent = new ArrayList<>(slots);
        for (int i = recent.size() - 1; i >= Math.max(0, recent.size() - 6); i--) {
            Slot slot = recent.get(i);
            if (slot.first.key().equals(e.key())) {
                slot.lastTick = e.tick();
                slot.repeats++;
                slot.lastMiningAfter = e.miningAfter();
                slot.lastPos = e.pos();
                return;
            }
        }
        slots.addLast(new Slot(e));
        while (slots.size() > capacity) slots.removeFirst();
    }

    /** Low-level per-tick noise: useful in the raw ring, not in a readable failure timeline. */
    private static boolean meaningful(Event e) {
        return !(e.action().equals("progress") || e.action().equals("target-switch")
                || e.action().equals("reset") || e.action().equals("rotate-cell"));
    }

    /**
     * The last {@code n} meaningful actions/decisions, oldest first. Decisions, travel/gather/
     * build choices, stops and give-ups with reasons, target/interaction outcomes, tool breaks,
     * POI registration, idle entry/exit and watchdog interventions are kept; mining progress,
     * target switches and progress resets are not.
     */
    public synchronized List<String> meaningfulTail(int n) {
        List<Slot> kept = new ArrayList<>();
        for (Slot s : slots) if (meaningful(s.first)) kept.add(s);
        List<String> out = new ArrayList<>();
        for (Slot s : kept.subList(Math.max(0, kept.size() - n), kept.size())) out.add(format(s));
        return out;
    }

    /** The last {@code n} events (collapsed repeats count once), oldest first, one per line. */
    public synchronized List<String> tail(int n) {
        List<Slot> all = new ArrayList<>(slots);
        List<String> out = new ArrayList<>();
        for (Slot s : all.subList(Math.max(0, all.size() - n), all.size())) out.add(format(s));
        return out;
    }

    private static String format(Slot s) {
        Event e = s.repeats > 1 && s.lastMiningAfter != s.first.miningAfter()
                ? new Event(s.first.tick(), s.first.subsystem(), s.first.caller(), s.first.action(),
                        s.first.target(), s.first.miningBefore(), s.lastMiningAfter,
                        s.first.nav(), s.first.pos(), s.first.reason())
                : s.first;
        return e.format(s.lastTick, s.repeats, s.lastPos);
    }

    public synchronized int size() { return slots.size(); }
}
