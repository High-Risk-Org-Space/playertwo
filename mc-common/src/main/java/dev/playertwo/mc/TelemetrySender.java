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
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * On by default (/companion telemetry off to turn off). Finished tasks are collected and sent now and then, off the
 * server thread; whatever can't be sent is dropped. config/playertwo/telemetry.properties holds this installation's random key.
 */
final class TelemetrySender {
    private TelemetrySender() {}

    private static final String ENDPOINT = "https://xkbgbgqdth.kytmtelbhbdjsazbab-ho2na4ynmee4vulf1i2r2.workers.dev/v1"; // write-only, see tools/telemetry
    private static final List<Telemetry.Event> QUEUE = new ArrayList<>();
    private static Properties config;
    private static int unrecognised;
    /** Failures waiting to be sent with the blocks that were around them. */
    private record Scene(Telemetry.Event failure, List<String> blocks) {}
    private static final List<Scene> SCENES = new ArrayList<>();
    private static long sceneAt;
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

    static boolean enabled() { return Boolean.parseBoolean(config().getProperty("enabled", "true")); }

    static String installId() { return Telemetry.installId(config().getProperty("key")); }

    static synchronized void enable(boolean on) {
        config().setProperty("enabled", Boolean.toString(on));
        save();
        if (!on) { QUEUE.clear(); SCENES.clear(); unrecognised = 0; }
    }

    static String describe() { return "Telemetry " + (enabled() ? "on" : "off") + ". Install " + installId() + "."; }

    static Component describeComponent() {
        String id = installId();
        return Component.literal("Telemetry " + (enabled() ? "on" : "off") + ". Install ")
                .append(Compat.copyText(id, id, "Click to copy install ID"))
                .append(".");
    }

    /** Show a one-time in-game notice when telemetry is on by default so players know how to copy their ID or opt out. */
    static synchronized void maybeNotify(ServerPlayer player) {
        if (player == null || !enabled() || Boolean.parseBoolean(config().getProperty("notified", "false"))) return;
        config().setProperty("notified", "true");
        save();
        String id = installId();
        player.sendSystemMessage(Component.literal("Player Two telemetry is on (task outcomes only, no names or coordinates). Install ")
                .append(Compat.copyText(id, id, "Click to copy install ID"))
                .append(". Use /companion telemetry off to disable."));
    }

    static synchronized void unrecognised() {
        if (!enabled()) return;
        unrecognised++;
        later();
    }

    static synchronized void ended(CompanionEntity c, Goal goal, String result, String problem, int step, int steps, int seconds) {
        if (!enabled()) return;
        String item = goal instanceof Goal.Obtain o ? o.item() : goal instanceof Goal.Deliver d ? d.item() : "";
        var event = Telemetry.event(goal.getClass().getSimpleName().toLowerCase(Locale.ROOT), item, result, problem, step, steps, seconds);
        event.ifPresent(QUEUE::add);
        // not more than one picture every half minute: a companion failing over and over fails in the same place
        if (event.isPresent() && result.equals("failed") && SCENES.size() < 10 && System.currentTimeMillis() - sceneAt > 30_000) {
            sceneAt = System.currentTimeMillis();
            SCENES.add(new Scene(event.get(), around(c)));
        }
        if (QUEUE.size() >= Telemetry.BATCH) flush(); else if (!QUEUE.isEmpty()) later();
    }

    private static List<String> around(CompanionEntity c) {
        List<String> blocks = new ArrayList<>();
        int r = Telemetry.SIDE / 2;
        BlockPos at = c.blockPosition();
        for (int y = -r; y <= r; y++) for (int z = -r; z <= r; z++) for (int x = -r; x <= r; x++) {
            BlockPos p = at.offset(x, y, z);
            blocks.add(c.level().isLoaded(p) ? BuiltInRegistries.BLOCK.getKey(c.level().getBlockState(p).getBlock()).toString() : "unloaded:block");
        }
        return blocks;
    }

    private static void later() {
        if (waiting) return;
        waiting = true;
        CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(TelemetrySender::flush);
    }

    static synchronized void flush() {
        waiting = false;
        if (QUEUE.isEmpty() && SCENES.isEmpty() && unrecognised == 0) return;
        Map<String, String> versions = new HashMap<>();
        for (String line : Platform.mods()) {
            int space = line.indexOf(' ');
            if (space > 0) versions.put(line.substring(0, space), line.substring(space + 1));
        }
        String loader = versions.containsKey("neoforge") ? "neoforge" : versions.containsKey("fabricloader") ? "fabric" : "forge";
        String mod = versions.getOrDefault(PlayerTwoCommon.ID, ""), minecraft = versions.getOrDefault("minecraft", "");
        String body = Telemetry.batch(mod, minecraft, loader, unrecognised, QUEUE);
        List<String> maps = SCENES.stream().flatMap(s -> Telemetry.map(mod, minecraft, loader, s.failure(), s.blocks()).stream()).toList();
        QUEUE.clear();
        SCENES.clear();
        unrecognised = 0;
        if (!enabled()) return;
        send(ENDPOINT + "/events", body);
        maps.forEach(map -> send(ENDPOINT + "/maps", map));
    }

    private static void send(String url, String body) {
        try {
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + config().getProperty("key"))
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().sendAsync(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) { KnowledgeLoader.LOG.debug("telemetry not sent: {}", e.toString()); }
    }
}
