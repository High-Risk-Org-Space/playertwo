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
 * /companion report [message]: what the companions have been doing, packed into a zip under config/playertwo/reports, with
 * links to upload it and to open an issue about it under one's own account. Only if config/playertwo/report.properties
 * has a token= does the mod send the zip itself.
 */
final class ReportCommand {
    private ReportCommand() {}

    private static long lastSent;
    private static final String REPO = "High-Risk-Org-Space/playertwo-reports"; // private; report.properties can name another with repo=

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
        about.append("Install ").append(TelemetrySender.installId()).append('\n');
        if (src.getEntity() instanceof ServerPlayer p) about.append("Reporter at ").append(p.blockPosition().toShortString()).append(" in ").append(p.level().dimension().location()).append('\n');
        // the game state is read here, on the server thread; packing and sending happen off it
        for (ServerLevel level : server.getAllLevels()) {
            for (CompanionEntity c : level.getEntities(CompanionEntity.TYPE, x -> true)) {
                about.append("\n== ").append(c.getName().getString()).append(" in ").append(level.dimension().location()).append(" at ").append(c.blockPosition().toShortString())
                        .append("\n").append(Manager.status(c)).append("\n").append(Manager.why(c)).append("\n").append(c.body().debugSnapshot()).append('\n')
                        .append("failure dump:\n").append(String.join("\n", c.body().failureDumpLines())).append('\n');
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
                String repo = p.getProperty("repo", REPO).trim(), token = p.getProperty("token", "").trim();
                if (!repo.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) repo = REPO;
                if (token.isEmpty()) return new Done("Report saved: " + name, repo, issue(repo, name, message, Report.scrub(about.toString(), players)), copy.getParent());
                String failed = Report.upload("https://api.github.com", repo, token, "reports/" + name, zip);
                return failed == null ? new Done("Report sent: " + name, repo, null, copy.getParent())
                        : new Done("Report saved but not sent: " + failed + ".", repo, issue(repo, name, message, Report.scrub(about.toString(), players)), copy.getParent());
            } catch (Exception e) {
                KnowledgeLoader.LOG.warn("report failed: {}", e.toString());
                return new Done("The report failed: " + e.getClass().getSimpleName() + ".", null, null, null);
            }
        }).thenAccept(done -> server.execute(() -> {
            KnowledgeLoader.LOG.info("{}", done.said());
            var line = Component.literal(done.said());
            if (done.issue() != null) {
                line.append(" ").append(Compat.openUrl("[Upload zip]", "https://github.com/" + done.repo() + "/upload/main/reports"));
                line.append(" ").append(Compat.openUrl("[New issue]", done.issue()));
            }
            // the folder can only be opened where the game runs on the reader's own computer
            if (done.folder() != null) line.append(" ").append(server.isDedicatedServer()
                    ? Compat.copyText("[Copy folder path]", done.folder().toAbsolutePath().toString())
                    : Compat.runCommand("[Open folder]", "/companion reportfolder"));
            src.sendSuccess(() -> line, false);
        }));
        return 1;
    }

    private record Done(String said, String repo, String issue, Path folder) {}

    /** A new-issue page with the title and the gist already filled in, short enough for a link. */
    private static String issue(String repo, String zip, String message, String about) {
        String title = message.isEmpty() ? "Report " + zip : Report.scrub(message, List.of());
        String body = "Log: reports/" + zip + "\n\n```\n" + about.substring(0, Math.min(about.length(), 2500)) + "\n```\n";
        return "https://github.com/" + repo + "/issues/new?title=" + encode(title.substring(0, Math.min(title.length(), 100))) + "&body=" + encode(body);
    }

    private static String encode(String s) { return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8); }

    static int openFolder(CommandSourceStack src) {
        if (src.getServer().isDedicatedServer()) return 0;
        Path folder = Platform.configDir().resolve("playertwo").resolve("reports");
        if (!Files.isDirectory(folder)) return 0;
        Compat.openFolder(folder.toFile());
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
