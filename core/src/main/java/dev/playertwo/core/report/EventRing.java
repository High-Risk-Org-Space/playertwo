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
 * Consecutive identical events collapse into one line with a repeat count and tick span, so a
 * frozen loop reads as one line ("x2400, ticks 100..2499") instead of burying the dump.
 */
public final class EventRing {
    /** One recorded action. {@code miningBefore}/{@code miningAfter} are -1 when not applicable. */
    public record Event(long tick, String subsystem, String caller, String action, String target,
                        float miningBefore, float miningAfter, String nav, String pos, String reason) {
        String key() {
            return subsystem + '|' + caller + '|' + action + '|' + target + '|' + nav + '|' + pos + '|' + reason;
        }

        String format(long lastTick, int repeats) {
            StringBuilder b = new StringBuilder();
            b.append("t=").append(tick);
            if (repeats > 1) b.append("..").append(lastTick).append(" x").append(repeats);
            b.append(' ').append(subsystem).append('/').append(caller).append(' ').append(action);
            if (target != null && !target.isEmpty()) b.append(" target=").append(target);
            if (miningBefore >= 0 || miningAfter >= 0)
                b.append(String.format(Locale.ROOT, " mining=%.4f->%.4f", miningBefore, miningAfter));
            if (nav != null && !nav.isEmpty()) b.append(" nav=").append(nav);
            if (pos != null && !pos.isEmpty()) b.append(" pos=").append(pos);
            if (reason != null && !reason.isEmpty()) b.append(" -- ").append(reason);
            return b.toString();
        }
    }

    private static final class Slot {
        final Event first;
        long lastTick;
        int repeats = 1;
        float lastMiningAfter;

        Slot(Event e) { first = e; lastTick = e.tick(); lastMiningAfter = e.miningAfter(); }
    }

    private final int capacity;
    private final Deque<Slot> slots = new ArrayDeque<>();

    public EventRing(int capacity) { this.capacity = Math.max(16, capacity); }

    public synchronized void add(Event e) {
        Slot last = slots.peekLast();
        // Same subsystem/caller/action/target/nav/pos/reason again: one line, counted. Mining
        // progress is deliberately not part of the identity -- a loop resetting progress to the
        // same value, or inching it, is one repeated action; the span shows first->last value.
        if (last != null && last.first.key().equals(e.key())) {
            last.lastTick = e.tick();
            last.repeats++;
            last.lastMiningAfter = e.miningAfter();
            return;
        }
        slots.addLast(new Slot(e));
        while (slots.size() > capacity) slots.removeFirst();
    }

    /** The last {@code n} events (collapsed repeats count once), oldest first, one per line. */
    public synchronized List<String> tail(int n) {
        List<Slot> all = new ArrayList<>(slots);
        List<String> out = new ArrayList<>();
        for (Slot s : all.subList(Math.max(0, all.size() - n), all.size())) {
            Event e = s.repeats > 1 && s.lastMiningAfter != e0(s)
                    ? new Event(s.first.tick(), s.first.subsystem(), s.first.caller(), s.first.action(),
                            s.first.target(), s.first.miningBefore(), s.lastMiningAfter,
                            s.first.nav(), s.first.pos(), s.first.reason())
                    : s.first;
            out.add(e.format(s.lastTick, s.repeats));
        }
        return out;
    }

    private static float e0(Slot s) { return s.first.miningAfter(); }

    public synchronized int size() { return slots.size(); }
}
