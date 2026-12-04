package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.telemetry.Telemetry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Off unless turned on with /companion telemetry on. Finished tasks are collected and sent now and then, off the server
 * thread; whatever can't be sent is dropped. config/playertwo/telemetry.properties holds this installation's random key.
 */
final class TelemetrySender {
    private TelemetrySender() {}

    private static final String ENDPOINT = ""; // set once the receiver is deployed; until then nothing is sent
    private static final List<Telemetry.Event> QUEUE = new ArrayList<>();
    private static Properties config;
    private static int unrecognised;
    private static boolean waiting;

    private static Path file() { return Platform.configDir().resolve("playertwo").resolve("telemetry.properties"); }

    private static synchronized Properties config() {
        if (config != null) return config;
        config = new Properties();
        try {
            if (Files.exists(file())) try (var r = Files.newBufferedReader(file())) { config.load(r); }
        } catch (Exception e) { KnowledgeLoader.LOG.warn("Couldn't read {}: {}", file(), e.toString()); }
        if (!Telemetry.isKey(config.getProperty("key", ""))) { config.setProperty("key", Telemetry.newKey()); save(); }
        return config;
    }

    private static void save() {
        try {
            Files.createDirectories(file().getParent());
            try (var w = Files.newBufferedWriter(file())) { config.store(w, null); }
        } catch (Exception e) { KnowledgeLoader.LOG.warn("Couldn't save {}: {}", file(), e.toString()); }
    }

    static boolean enabled() { return Boolean.parseBoolean(config().getProperty("enabled", "false")); }

    static String installId() { return Telemetry.installId(config().getProperty("key")); }

    static synchronized void enable(boolean on) {
        config().setProperty("enabled", Boolean.toString(on));
        save();
        if (!on) { QUEUE.clear(); unrecognised = 0; }
    }

    static String describe() { return "Telemetry " + (enabled() ? "on" : "off") + ". Install " + installId() + "."; }

    static synchronized void unrecognised() {
        if (!enabled()) return;
        unrecognised++;
        later();
    }

    static synchronized void ended(Goal goal, String result, String problem, int step, int steps, int seconds) {
        if (!enabled()) return;
        String item = goal instanceof Goal.Obtain o ? o.item() : goal instanceof Goal.Deliver d ? d.item() : "";
        Telemetry.event(goal.getClass().getSimpleName().toLowerCase(Locale.ROOT), item, result, problem, step, steps, seconds).ifPresent(QUEUE::add);
        if (QUEUE.size() >= Telemetry.BATCH) flush(); else if (!QUEUE.isEmpty()) later();
    }

    private static void later() {
        if (waiting) return;
        waiting = true;
        CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(TelemetrySender::flush);
    }

    static synchronized void flush() {
        waiting = false;
        if (QUEUE.isEmpty() && unrecognised == 0) return;
        Map<String, String> versions = new HashMap<>();
        for (String line : Platform.mods()) {
            int space = line.indexOf(' ');
            if (space > 0) versions.put(line.substring(0, space), line.substring(space + 1));
        }
        String loader = versions.containsKey("neoforge") ? "neoforge" : versions.containsKey("fabricloader") ? "fabric" : "forge";
        String body = Telemetry.batch(versions.getOrDefault(PlayerTwoCommon.ID, ""), versions.getOrDefault("minecraft", ""), loader, unrecognised, QUEUE);
        QUEUE.clear();
        unrecognised = 0;
        if (ENDPOINT.isEmpty() || !enabled()) return;
        try {
            var request = HttpRequest.newBuilder(URI.create(ENDPOINT)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + config().getProperty("key"))
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().sendAsync(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) { KnowledgeLoader.LOG.debug("telemetry not sent: {}", e.toString()); }
    }
}
