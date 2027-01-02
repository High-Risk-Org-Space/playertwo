package dev.playertwo.core.report;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Collapses repeated decision-event log lines. Level facts (hunger low,
 * health low, starving) are published and decided every tick while the
 * condition holds, so logging each decision verbatim made scenario logs
 * 86% duplicate lines (120k lines, same event x1,500-1,700). The first
 * occurrence logs immediately; repeats are counted per key (alternating
 * keys in one tick cycle coalesce too), and when a key stops appearing a
 * single summary line preserves the count and tick span: first + last +
 * reason, nothing hidden. Behaviour is untouched — only the log line is
 * coalesced; the EventRing bus log already counted repeats the same way.
 */
public final class DecisionLogCoalescer {
    private static final class Slot {
        final String action, target, reason;
        final long firstTick;
        long lastTick;
        int count = 1;
        Slot(String action, String target, String reason, long tick) {
            this.action = action; this.target = target; this.reason = reason;
            this.firstTick = tick; this.lastTick = tick;
        }
    }

    private final Map<String, Slot> active = new LinkedHashMap<>();

    /**
     * Record one tick's decision lines. {@code lines} entries are
     * {action, target, reason}; new keys emit at once via {@code emit},
     * repeats only count, and keys absent this tick flush their xN summary.
     */
    public void tick(long tick, List<String[]> lines, Consumer<String[]> emit) {
        Map<String, Slot> seen = new LinkedHashMap<>();
        for (String[] line : lines) {
            String key = line[0] + '|' + line[1] + '|' + line[2];
            Slot slot = seen.get(key);
            if (slot == null) slot = active.get(key);
            if (slot == null) {
                slot = new Slot(line[0], line[1], line[2], tick);
                emit.accept(line);
            } else {
                slot.count++;
                slot.lastTick = tick;
            }
            seen.put(key, slot);
        }
        for (Map.Entry<String, Slot> e : active.entrySet()) {
            if (seen.containsKey(e.getKey())) continue;
            Slot s = e.getValue();
            if (s.count > 1)
                emit.accept(new String[]{s.action, s.target, s.reason
                        + " (repeated x" + s.count + ", ticks " + s.firstTick + ".." + s.lastTick + ")"});
        }
        active.clear();
        active.putAll(seen);
    }
}
