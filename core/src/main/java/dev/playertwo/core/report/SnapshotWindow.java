package dev.playertwo.core.report;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The last few distinct companion state snapshots for a failure dump. A snapshot is evidence of
 * the final state and the immediate transition into it; hundreds of near-identical snapshots are
 * not. Volatile fields (vertical motion, fall distance, mining progress) do not make a snapshot
 * distinct, and repeats collapse as xN with first/last tick.
 */
public final class SnapshotWindow {
    private static final Pattern VOLATILE = Pattern.compile(
            "\\b(?:motionY|fall|mining)=[^ ]+");

    private static final class Entry {
        final long firstTick;
        long lastTick;
        final String key;
        String text;
        int repeats = 1;

        Entry(long tick, String key, String text) {
            firstTick = lastTick = tick; this.key = key; this.text = text;
        }

        String format() {
            StringBuilder b = new StringBuilder("t=").append(firstTick);
            if (lastTick > firstTick) b.append("..").append(lastTick);
            if (repeats > 1) b.append(" x").append(repeats);
            return b.append(' ').append(text).toString();
        }
    }

    private final int capacity;
    private final Deque<Entry> entries = new ArrayDeque<>();

    public SnapshotWindow(int capacity) { this.capacity = Math.max(1, capacity); }

    static String keyOf(String snapshot) {
        return VOLATILE.matcher(snapshot == null ? "" : snapshot).replaceAll("").replaceAll("\\s+", " ").trim();
    }

    public synchronized void add(long tick, String snapshot) {
        if (snapshot == null || snapshot.isBlank()) return;
        String key = keyOf(snapshot);
        Entry last = entries.peekLast();
        if (last != null && last.key.equals(key)) {
            last.lastTick = tick;
            last.text = snapshot;
            last.repeats++;
            return;
        }
        entries.addLast(new Entry(tick, key, snapshot));
        while (entries.size() > capacity) entries.removeFirst();
    }

    public synchronized List<String> lines() {
        List<String> out = new ArrayList<>();
        for (Entry e : entries) out.add(e.format());
        return out;
    }

    public synchronized int size() { return entries.size(); }
}
