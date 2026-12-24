package dev.playertwo.mc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Debug trace. The last few thousand lines are always kept in memory (so /companion debug trace works even if debugging was
 * never switched on); with {@code "debug": true} in settings.json, or /companion debug on, every line is also appended to
 * logs/playertwo-debug.log and mirrored to the server log.
 */
public final class DebugLog {
    private record Entry(long seq, String who, String line, String formatted) {}

    private static final Deque<Entry> RING = new ArrayDeque<>();
    private static final int KEEP = 8000;
    private static final Map<String, Long> TASK_START = new HashMap<>();
    private static long nextSeq = 1;
    private static String lastSnapshot;
    private static int snapshotRepeats;
    private static Path file;

    private DebugLog() {}

    static boolean on() { return SettingsStore.SETTINGS.debug; }

    /** Mark the start of a new task for {@code who} so failure telemetry can scope to this task's lines. */
    public static synchronized void markTask(String who) {
        if (who != null && !who.isEmpty()) TASK_START.put(who, nextSeq);
    }

    public static synchronized void log(String who, String line) {
        // Snapshot lines repeat verbatim for thousands of ticks while standing by
        // (170 of 614 log lines, run 50764279066). Keep the first, count the rest,
        // and emit the count when the snapshot changes. Failure dumps are separate
        // lines and are never deduplicated.
        if (line.startsWith("snapshot pos=")) { // not "snapshot repeated": that recursed to StackOverflow (run 50767895395)
            if (line.equals(lastSnapshot)) { snapshotRepeats++; return; }
            if (snapshotRepeats > 0) log(who, "snapshot repeated x" + snapshotRepeats + " (unchanged)");
            lastSnapshot = line; snapshotRepeats = 0;
        }
        String text = LocalTime.now().withNano(0) + " [" + who + "] " + line;
        RING.addLast(new Entry(nextSeq++, who, line, text));
        while (RING.size() > KEEP) RING.removeFirst();
        if (!on()) return;
        KnowledgeLoader.LOG.info("debug {}", text);
        try {
            if (file == null) { file = Platform.configDir().getParent().resolve("logs").resolve("playertwo-debug.log"); Files.createDirectories(file.getParent()); }
            Files.writeString(file, text + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) { KnowledgeLoader.LOG.warn("debug log write failed: {}", e.toString()); }
    }

    static synchronized List<String> tail(int n) {
        List<String> all = new ArrayList<>(RING.size());
        for (Entry e : RING) all.add(e.formatted());
        return all.subList(Math.max(0, all.size() - n), all.size());
    }

    /**
     * Task-scoped log lines for {@code who} since its last {@link #markTask(String)}, filtering out repetitive
     * tick-level noise and capped at the most recent {@code maxLines} lines.
     */
    static synchronized List<String> taskLines(String who, int maxLines) {
        long from = who != null ? TASK_START.getOrDefault(who, 0L) : 0L;
        List<String> out = new ArrayList<>();
        String prevWho = null, prevLine = null;
        for (Entry e : RING) {
            if (e.seq() < from) continue;
            if (who != null && !who.isEmpty() && !e.who().equals(who) && !e.who().equals("playertwo")) continue;
            if (e.line().startsWith("(previous line repeated ") || e.line().startsWith("snapshot ")) continue;
            if (e.who().equals(prevWho) && e.line().equals(prevLine)) continue;
            prevWho = e.who();
            prevLine = e.line();
            out.add(e.formatted());
        }
        return out.size() <= maxLines ? out : new ArrayList<>(out.subList(out.size() - maxLines, out.size()));
    }
}
