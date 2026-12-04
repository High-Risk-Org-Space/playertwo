package dev.playertwo.mc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Debug trace. The last few hundred lines are always kept in memory (so /companion debug trace works even if debugging was
 * never switched on); with {@code "debug": true} in settings.json, or /companion debug on, every line is also appended to
 * logs/playertwo-debug.log and mirrored to the server log.
 */
public final class DebugLog {
    private static final Deque<String> RING = new ArrayDeque<>();
    private static final int KEEP = 4000;
    private static Path file;

    private DebugLog() {}

    static boolean on() { return SettingsStore.SETTINGS.debug; }

    static synchronized void log(String who, String line) {
        String text = LocalTime.now().withNano(0) + " [" + who + "] " + line;
        RING.addLast(text);
        while (RING.size() > KEEP) RING.removeFirst();
        if (!on()) return;
        KnowledgeLoader.LOG.info("debug {}", text);
        try {
            if (file == null) { file = Platform.configDir().getParent().resolve("logs").resolve("playertwo-debug.log"); Files.createDirectories(file.getParent()); }
            Files.writeString(file, text + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) { KnowledgeLoader.LOG.warn("debug log write failed: {}", e.toString()); }
    }

    static synchronized List<String> tail(int n) {
        List<String> all = new ArrayList<>(RING);
        return all.subList(Math.max(0, all.size() - n), all.size());
    }
}
