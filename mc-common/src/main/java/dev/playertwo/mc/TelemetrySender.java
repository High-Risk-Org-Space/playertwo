package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.telemetry.Telemetry;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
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
    /** Failures waiting to be sent with the blocks and biomes that were around them. */
    private record Scene(Telemetry.Event failure, List<String> blocks, List<String> biomes) {}
    private record FailureReport(String task, String item, String reason, String why, String error, List<String> lines, List<String> players) {}
    private static final List<Scene> SCENES = new ArrayList<>();
    private static final List<FailureReport> FAILURES = new ArrayList<>();
    private static long sceneAt, errorSentAt, lastErrorAt;
    private static String lastError = "";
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
        if (!on) { QUEUE.clear(); SCENES.clear(); FAILURES.clear(); unrecognised = 0; lastError = ""; }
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
        long now = System.currentTimeMillis();
        if (event.isPresent() && result.equals("failed") && SCENES.size() < 10 && now - sceneAt > 30_000) {
            sceneAt = now;
            Telemetry.Event e = event.get();
            SCENES.add(new Scene(e, around(c), biomesAround(c)));
            String err = now - lastErrorAt < 30_000 ? lastError : "";
            FAILURES.add(new FailureReport(e.task(), e.item(), e.reason(), Manager.why(c), err,
                    DebugLog.taskLines(c.getName().getString(), Telemetry.MAX_LOG_LINES), onlinePlayers(c)));
        }
        if (QUEUE.size() >= Telemetry.BATCH) flush(); else if (!QUEUE.isEmpty() || !FAILURES.isEmpty()) later();
    }

    static void error(String context, Throwable t) { error(null, context, t); }

    static synchronized void error(CompanionEntity c, String context, Throwable t) {
        String summary = (context == null || context.isEmpty() ? "playertwo" : context) + ": " + Telemetry.stackSummary(t, 12);
        DebugLog.log("playertwo", "error " + summary);
        long now = System.currentTimeMillis();
        lastError = summary;
        lastErrorAt = now;
        if (!enabled() || FAILURES.size() >= 10 || now - errorSentAt <= 30_000) return;
        errorSentAt = now;
        List<String> lines = c != null ? DebugLog.taskLines(c.getName().getString(), Telemetry.MAX_LOG_LINES) : DebugLog.tail(500);
        String why = c != null ? Manager.why(c) : "";
        FAILURES.add(new FailureReport("error", "", "", why, summary, lines, onlinePlayers(c)));
        later();
    }

    private static List<String> onlinePlayers(CompanionEntity c) {
        if (c == null || !(c.level() instanceof ServerLevel sl)) return List.of();
        return sl.getServer().getPlayerList().getPlayers().stream().map(ServerPlayer::getScoreboardName).toList();
    }

    private static List<String> around(CompanionEntity c) {
        List<String> blocks = new ArrayList<>(Telemetry.SIDE * Telemetry.SIDE * Telemetry.SIDE);
        int min = -Telemetry.SIDE / 2, max = min + Telemetry.SIDE;
        BlockPos at = c.blockPosition();
        for (int y = min; y < max; y++) for (int z = min; z < max; z++) for (int x = min; x < max; x++) {
            BlockPos p = at.offset(x, y, z);
            blocks.add(c.level().isLoaded(p) ? BuiltInRegistries.BLOCK.getKey(c.level().getBlockState(p).getBlock()).toString() : "unloaded:block");
        }
        return blocks;
    }

    private static List<String> biomesAround(CompanionEntity c) {
        List<String> biomes = new ArrayList<>(Telemetry.BIOME_SIDE * Telemetry.BIOME_SIDE);
        int min = -Telemetry.BIOME_SIDE / 2, max = min + Telemetry.BIOME_SIDE;
        BlockPos at = c.blockPosition();
        int cx = at.getX() >> 4, cz = at.getZ() >> 4;
        for (int dz = min; dz < max; dz++) for (int dx = min; dx < max; dx++) {
            int chunkX = cx + dx, chunkZ = cz + dz;
            if (!c.level().hasChunk(chunkX, chunkZ)) {
                biomes.add("unloaded:biome");
                continue;
            }
            BlockPos p = new BlockPos((chunkX << 4) + 8, at.getY(), (chunkZ << 4) + 8);
            biomes.add(c.level().getBiome(p).unwrapKey().map(k -> k.location().toString()).orElse("unknown:biome"));
        }
        return biomes;
    }

    private static void later() {
        if (waiting) return;
        waiting = true;
        CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(TelemetrySender::flush);
    }

    static synchronized void flush() {
        waiting = false;
        if (QUEUE.isEmpty() && SCENES.isEmpty() && FAILURES.isEmpty() && unrecognised == 0) return;
        Map<String, String> versions = new HashMap<>();
        for (String line : Platform.mods()) {
            int space = line.indexOf(' ');
            if (space > 0) versions.put(line.substring(0, space), line.substring(space + 1));
        }
        String loader = versions.containsKey("neoforge") ? "neoforge" : versions.containsKey("fabricloader") ? "fabric" : "forge";
        String mod = versions.getOrDefault(PlayerTwoCommon.ID, ""), minecraft = versions.getOrDefault("minecraft", "");
        String body = QUEUE.isEmpty() && unrecognised == 0 ? null : Telemetry.batch(mod, minecraft, loader, unrecognised, QUEUE);
        List<String> maps = SCENES.stream().flatMap(s -> Telemetry.map(mod, minecraft, loader, s.failure(), s.blocks(), s.biomes()).stream()).toList();
        List<String> failures = FAILURES.stream()
                .flatMap(f -> Telemetry.failure(mod, minecraft, loader, f.task(), f.item(), f.reason(), f.why(), f.error(), f.lines(), f.players()).stream())
                .toList();
        QUEUE.clear();
        SCENES.clear();
        FAILURES.clear();
        unrecognised = 0;
        if (!enabled()) return;
        if (body != null) send(ENDPOINT + "/events", body);
        maps.forEach(map -> send(ENDPOINT + "/maps", map));
        failures.forEach(f -> send(ENDPOINT + "/failures", f));
    }

    private static void send(String url, String body) {
        try {
            byte[] raw = body.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream gz = new ByteArrayOutputStream();
            try (GZIPOutputStream out = new GZIPOutputStream(gz)) { out.write(raw); }
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("Content-Encoding", "gzip")
                    .header("Authorization", "Bearer " + config().getProperty("key"))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(gz.toByteArray())).build();
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().sendAsync(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) { KnowledgeLoader.LOG.debug("telemetry not sent: {}", e.toString()); }
    }
}
