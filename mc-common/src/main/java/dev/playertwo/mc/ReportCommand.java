package dev.playertwo.mc;

import dev.playertwo.core.report.Report;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * /companion report [message]: what the companions have been doing, packed and sent to the private repository named in
 * config/playertwo/report.properties (repo=owner/name, token=...). Without that file nothing leaves the computer. A copy
 * of what was sent is kept under config/playertwo/reports.
 */
final class ReportCommand {
    private ReportCommand() {}

    private static long lastSent;

    static int run(CommandSourceStack src, String message) {
        MinecraftServer server = src.getServer();
        long now = System.currentTimeMillis();
        if (now - lastSent < 20_000) { src.sendFailure(Component.literal("A report just went; give it a few seconds.")); return 0; }
        lastSent = now;
        Path dir = Platform.configDir().resolve("playertwo");
        String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + Integer.toHexString(new Random().nextInt(0x10000)) + ".zip";

        List<String> players = new ArrayList<>();
        server.getPlayerList().getPlayers().forEach(p -> players.add(p.getScoreboardName()));
        StringBuilder about = new StringBuilder("Message: ").append(message.isEmpty() ? "(none)" : message).append('\n');
        if (src.getEntity() instanceof ServerPlayer p) about.append("Reporter at ").append(p.blockPosition().toShortString()).append(" in ").append(p.level().dimension().location()).append('\n');
        // the game state is read here, on the server thread; packing and sending happen off it
        for (ServerLevel level : server.getAllLevels()) {
            for (CompanionEntity c : level.getEntities(CompanionEntity.TYPE, x -> true)) {
                about.append("\n== ").append(c.getName().getString()).append(" in ").append(level.dimension().location()).append(" at ").append(c.blockPosition().toShortString())
                        .append("\n").append(Manager.status(c)).append("\n").append(Manager.why(c)).append("\n").append(c.body().debugSnapshot()).append('\n');
                c.body().diag("report");
            }
        }
        String debug = String.join("\n", DebugLog.tail(4000));
        String mods = String.join("\n", Platform.mods());

        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                Map<String, String> files = new LinkedHashMap<>();
                files.put("report.txt", Report.scrub(about.toString(), players));
                files.put("debug.log", Report.scrub(debug, players));
                files.put("game.log", Report.scrub(Report.ownLines(tail(Platform.configDir().getParent().resolve("logs").resolve("latest.log")), 800), players));
                files.put("mods.txt", mods); // versions look like addresses, and say nothing about anyone
                Path settings = dir.resolve("settings.json");
                if (Files.exists(settings)) files.put("settings.json", Report.scrub(Files.readString(settings), players));
                byte[] zip = Report.zip(files);
                Path copy = dir.resolve("reports").resolve(name);
                Files.createDirectories(copy.getParent());
                Files.write(copy, zip);

                Path config = dir.resolve("report.properties");
                Properties p = new Properties();
                if (Files.exists(config)) try (var r = Files.newBufferedReader(config)) { p.load(r); }
                String repo = p.getProperty("repo", "").trim(), token = p.getProperty("token", "").trim();
                if (repo.isEmpty() || token.isEmpty()) return "Report saved to " + name + " in config/playertwo/reports. To send them, put repo= and token= in config/playertwo/report.properties.";
                String failed = Report.upload("https://api.github.com", repo, token, "reports/" + name, zip);
                return failed == null ? "Report sent: " + name : "Report saved to " + name + " but not sent: " + failed + ".";
            } catch (Exception e) {
                KnowledgeLoader.LOG.warn("report failed: {}", e.toString());
                return "The report failed: " + e.getClass().getSimpleName() + ".";
            }
        }).thenAccept(said -> server.execute(() -> {
            KnowledgeLoader.LOG.info("{}", said);
            src.sendSuccess(() -> Component.literal(said), false);
        }));
        return 1;
    }

    /** The end of a text file, at most a couple of megabytes of it. */
    private static List<String> tail(Path file) throws java.io.IOException {
        if (!Files.exists(file)) return List.of();
        try (var in = new java.io.RandomAccessFile(file.toFile(), "r")) {
            byte[] bytes = new byte[(int) Math.min(2_000_000, in.length())];
            in.seek(in.length() - bytes.length);
            in.readFully(bytes);
            return Arrays.asList(new String(bytes, StandardCharsets.UTF_8).split("\r?\n"));
        }
    }
}
