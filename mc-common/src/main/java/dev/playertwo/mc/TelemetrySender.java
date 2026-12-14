package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.telemetry.CrashReport;
import dev.playertwo.core.telemetry.Telemetry;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * On by default (/companion telemetry off to turn off). Finished tasks are collected and sent now and then, off the
 * server thread; whatever can't be sent is dropped. config/playertwo/telemetry.properties holds this installation's random key.
 *
 * Failure reports carry scrubbed debug lines (see Telemetry.scrub): no player or companion names, no marked place
 * names, no coordinates. A crash involving playertwo code persists a minimal allowlisted bundle (exception class,
 * playertwo frames, task word — no message, no log lines) to config/playertwo/pending-crashes.json and is sent on
 * the next server start through the same endpoint, toggle and install-approval gate. Reporting never throws into
 * the game: every entry point here is guarded.
 */
final class TelemetrySender {
    private TelemetrySender() {}

    private static final String ENDPOINT = "https://xkbgbgqdth.kytmtelbhbdjsazbab-ho2na4ynmee4vulf1i2r2.workers.dev/v1"; // write-only, see tools/telemetry
    private static final List<Telemetry.Event> QUEUE = new ArrayList<>();
    private static Properties config;
    private static int unrecognised;
    /** Failures waiting to be sent with the blocks and biomes that were around them. */
    private record Scene(Telemetry.Event failure, List<String> blocks, List<String> biomes) {}
    private record FailureReport(String task, String item, String reason, String why, String error, List<String> lines, List<String> names) {}
    private static final List<Scene> SCENES = new ArrayList<>();
    private static final List<FailureReport> FAILURES = new ArrayList<>();
    /** Caught-error fingerprints already queued, so the same error is not re-sent every half minute. */
    private static final Map<String, Long> ERROR_SENT = new HashMap<>();
    private static final long ERROR_DEDUPE_MS = TimeUnit.HOURS.toMillis(1);
    private static long sceneAt, errorSentAt, lastErrorAt;
    private static String lastError = "";
    private static volatile String lastTask = "";
    private static boolean waiting, crashHookInstalled;

    private static Path file() { return Platform.configDir().resolve("playertwo").resolve("telemetry.properties"); }
    private static Path crashFile() { return Platform.configDir().resolve("playertwo").resolve("pending-crashes.json"); }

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
        if (!on) {
            QUEUE.clear(); SCENES.clear(); FAILURES.clear(); unrecognised = 0; lastError = "";
            deletePendingCrashes();
        }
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
        player.sendSystemMessage(Component.literal("Player Two telemetry is on (task outcomes and scrubbed failure logs; no names or coordinates). Install ")
                .append(Compat.copyText(id, id, "Click to copy install ID"))
                .append(". Use /companion telemetry off to disable."));
    }

    static synchronized void unrecognised() {
        if (!enabled()) return;
        unrecognised++;
        later();
    }

    static synchronized void ended(CompanionEntity c, Goal goal, String result, String problem, int step, int steps, int seconds) {
        try {
            if (!enabled()) return;
            String item = goal instanceof Goal.Obtain o ? o.item() : goal instanceof Goal.Deliver d ? d.item() : "";
            var event = Telemetry.event(goal.getClass().getSimpleName().toLowerCase(Locale.ROOT), item, result, problem, step, steps, seconds);
            event.ifPresent(e -> { QUEUE.add(e); lastTask = e.task(); });
            // not more than one picture every half minute: a companion failing over and over fails in the same place
            long now = System.currentTimeMillis();
            if (event.isPresent() && result.equals("failed") && SCENES.size() < 10 && now - sceneAt > 30_000) {
                sceneAt = now;
                Telemetry.Event e = event.get();
                SCENES.add(new Scene(e, around(c), biomesAround(c)));
                String err = now - lastErrorAt < 30_000 ? lastError : "";
                FAILURES.add(new FailureReport(e.task(), e.item(), e.reason(), Manager.why(c), err,
                        DebugLog.taskLines(c.getName().getString(), Telemetry.MAX_LOG_LINES), names(c)));
            }
            if (QUEUE.size() >= Telemetry.BATCH) flush(); else if (!QUEUE.isEmpty() || !FAILURES.isEmpty()) later();
        } catch (Throwable t) { KnowledgeLoader.LOG.debug("telemetry not recorded: {}", t.toString()); }
    }

    static void error(String context, Throwable t) { error((CompanionEntity) null, context, t); }

    static void error(MinecraftServer server, String context, Throwable t) {
        recordError(names(server, null), null, context, t);
    }

    static void error(CompanionEntity c, String context, Throwable t) {
        recordError(names(c), c, context, t);
    }

    private static synchronized void recordError(List<String> names, CompanionEntity c, String context, Throwable t) {
        try {
            String summary = (context == null || context.isEmpty() ? "playertwo" : context) + ": " + Telemetry.stackSummary(t, 12);
            DebugLog.log("playertwo", "error " + summary);
            long now = System.currentTimeMillis();
            lastError = summary;
            lastErrorAt = now;
            if (!enabled() || FAILURES.size() >= 10 || now - errorSentAt <= 30_000) return;
            String fingerprint = Telemetry.errorFingerprint(context, t);
            Long sentAt = ERROR_SENT.get(fingerprint);
            if (sentAt != null && now - sentAt < ERROR_DEDUPE_MS) return;
            ERROR_SENT.entrySet().removeIf(e -> now - e.getValue() >= ERROR_DEDUPE_MS);
            ERROR_SENT.put(fingerprint, now);
            errorSentAt = now;
            List<String> lines = c != null ? DebugLog.taskLines(c.getName().getString(), Telemetry.MAX_LOG_LINES) : DebugLog.tail(500);
            String why = c != null ? Manager.why(c) : "";
            FAILURES.add(new FailureReport("error", "", "", why, summary, lines, names));
            later();
        } catch (Throwable ignored) {
            // The reporter must never take the game down with it.
        }
    }

    /** Every name failure text might contain: online players, the companion, and marked places. */
    private static List<String> names(CompanionEntity c) {
        MinecraftServer server = c != null && c.level() instanceof ServerLevel sl ? sl.getServer() : null;
        return names(server, c);
    }

    private static List<String> names(MinecraftServer server, CompanionEntity c) {
        List<String> names = new ArrayList<>();
        try {
            if (server != null) server.getPlayerList().getPlayers().forEach(p -> names.add(p.getScoreboardName()));
            if (c != null) names.add(c.getName().getString());
            names.addAll(WorldData.placeNames(server));
        } catch (Throwable ignored) {
            // Scrub patterns in Telemetry.failure are the backstop if this comes back short.
        }
        return names;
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

    /**
     * Snapshot the queues under the lock, then build payloads (scrubbing up to thousands of log lines) and send
     * off the calling thread — flush is called from the server thread when a batch fills and at shutdown.
     */
    static void flush() {
        List<Telemetry.Event> events;
        List<Scene> scenes;
        List<FailureReport> failures;
        int unknown;
        synchronized (TelemetrySender.class) {
            waiting = false;
            if (QUEUE.isEmpty() && SCENES.isEmpty() && FAILURES.isEmpty() && unrecognised == 0) return;
            events = new ArrayList<>(QUEUE);
            scenes = new ArrayList<>(SCENES);
            failures = new ArrayList<>(FAILURES);
            unknown = unrecognised;
            QUEUE.clear();
            SCENES.clear();
            FAILURES.clear();
            unrecognised = 0;
        }
        if (!enabled()) return;
        CompletableFuture.runAsync(() -> {
            try {
                String[] versions = versions();
                String mod = versions[0], minecraft = versions[1], loader = versions[2];
                if (!events.isEmpty() || unknown != 0) send(ENDPOINT + "/events", Telemetry.batch(mod, minecraft, loader, unknown, events));
                for (Scene s : scenes) Telemetry.map(mod, minecraft, loader, s.failure(), s.blocks(), s.biomes())
                        .ifPresent(map -> send(ENDPOINT + "/maps", map));
                for (FailureReport f : failures) Telemetry.failure(mod, minecraft, loader, f.task(), f.item(), f.reason(),
                        f.why(), f.error(), f.lines(), f.names()).ifPresent(body -> send(ENDPOINT + "/failures", body));
            } catch (Throwable t) { KnowledgeLoader.LOG.debug("telemetry not sent: {}", t.toString()); }
        });
    }

    private static String[] versions() {
        Map<String, String> versions = new HashMap<>();
        for (String line : Platform.mods()) {
            int space = line.indexOf(' ');
            if (space > 0) versions.put(line.substring(0, space), line.substring(space + 1));
        }
        String loader = versions.containsKey("neoforge") ? "neoforge" : versions.containsKey("fabricloader") ? "fabric" : "forge";
        return new String[] { versions.getOrDefault(PlayerTwoCommon.ID, ""), versions.getOrDefault("minecraft", ""), loader };
    }

    // ---- crash reporting ----------------------------------------------------------------------------

    /** Load config and hook uncaught exceptions. Safe to call once at mod init; never throws. */
    static synchronized void init() {
        try {
            config();
            if (crashHookInstalled) return;
            crashHookInstalled = true;
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
                try { persistCrash(throwable); } catch (Throwable ignored) { }
                if (previous != null) previous.uncaughtException(thread, throwable);
            });
        } catch (Throwable ignored) { }
    }

    /**
     * Persist a minimal crash bundle for the next launch. Runs in a dying thread: no network, no game state,
     * nothing that can throw. Opted-out installs persist nothing.
     */
    private static void persistCrash(Throwable throwable) {
        if (!enabled()) return;
        var bundle = CrashReport.of(throwable, lastTask);
        if (bundle.isEmpty()) return;
        synchronized (TelemetrySender.class) {
            List<CrashReport.Bundle> pending = CrashReport.decode(readPendingCrashes());
            pending = CrashReport.queue(pending, bundle.get());
            try {
                Files.createDirectories(crashFile().getParent());
                Path tmp = crashFile().resolveSibling("pending-crashes.json.tmp");
                Files.writeString(tmp, CrashReport.encode(pending));
                Files.move(tmp, crashFile(), StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception ignored) { }
        }
    }

    private static String readPendingCrashes() {
        try {
            return Files.exists(crashFile()) ? Files.readString(crashFile()) : "";
        } catch (Exception e) { return ""; }
    }

    private static void deletePendingCrashes() {
        try { Files.deleteIfExists(crashFile()); } catch (Exception ignored) { }
    }

    /**
     * Send crash bundles persisted by a previous launch, once per fingerprint. Called at server start, off the
     * server thread; the pending file is deleted whether or not sending worked, matching the drop-on-failure
     * behaviour of the rest of telemetry. While telemetry is off the file is deleted unsent.
     */
    static void sendPendingCrashes() {
        CompletableFuture.runAsync(() -> {
            try {
                List<CrashReport.Bundle> pending;
                synchronized (TelemetrySender.class) {
                    pending = CrashReport.decode(readPendingCrashes());
                    deletePendingCrashes();
                }
                if (pending.isEmpty()) return;
                Set<String> sent = new HashSet<>(Arrays.asList(config().getProperty("crashSent", "").split(",")));
                List<CrashReport.Bundle> toSend = CrashReport.toSend(enabled(), pending, sent);
                if (toSend.isEmpty()) return;
                String[] versions = versions();
                for (CrashReport.Bundle bundle : toSend) {
                    bundle.payload(versions[0], versions[1], versions[2])
                            .ifPresent(body -> send(ENDPOINT + "/failures", body));
                    sent.add(bundle.fingerprint());
                }
                List<String> kept = new ArrayList<>(sent);
                kept.removeIf(String::isBlank);
                if (kept.size() > 50) kept = kept.subList(kept.size() - 50, kept.size());
                synchronized (TelemetrySender.class) {
                    config().setProperty("crashSent", String.join(",", kept));
                    save();
                }
            } catch (Throwable t) { KnowledgeLoader.LOG.debug("crash report not sent: {}", t.toString()); }
        });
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
