package dev.playertwo.core.telemetry;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.playertwo.core.report.Report;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.Pattern;

/**
 * What may be told about a finished task: fixed words, numbers and item ids, nothing a player typed. The receiving end
 * (tools/telemetry) checks the same shape again and keeps only data from install keys that have been approved.
 */
public final class Telemetry {
    private Telemetry() {}

    public static final int BATCH = 50;
    /** Length in hex characters of the public install id (128 bits of the key's SHA-256). */
    public static final int INSTALL_ID_LENGTH = 32;
    /** A failure's surroundings are a cube this many blocks on a side, the companion's feet in the middle. */
    public static final int SIDE = 48, PALETTE = 256;
    /** Chunk-level biome grid side length and max palette size (36x36 base-36 codes). */
    public static final int BIOME_SIDE = 60, BIOME_PALETTE = 36 * 36;
    public static final int MAX_LOG_LINES = 5000;

    private static final Pattern ITEM = Pattern.compile("[a-z0-9_.-]{1,32}:[a-z0-9_./-]{1,64}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9.+_-]{1,32}");
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> TASKS = Set.of("obtain", "deliver", "goto", "flatten", "refuel", "smeltery", "unload", "job", "farm");
    private static final Set<String> RESULTS = Set.of("done", "failed", "cancelled");
    private static final Set<String> REASONS = Set.of("", "no_route", "no_tool", "no_fuel", "no_container", "no_path", "no_station", "missing_item", "stuck", "other");

    public record Event(String task, String item, String result, String reason, int step, int steps, int seconds) {}

    /** An event with everything forced into the allowed shape, or empty if the task or result isn't a known one. */
    public static Optional<Event> event(String task, String item, String result, String problem, int step, int steps, int seconds) {
        if (!TASKS.contains(task) || !RESULTS.contains(result)) return Optional.empty();
        return Optional.of(new Event(task, ITEM.matcher(item).matches() ? item : "", result,
                result.equals("failed") ? reason(problem) : "", clamp(step, 999), clamp(steps, 999), clamp(seconds, 86_400)));
    }

    /** A failure sentence reduced to one of a few words; the sentence itself is never sent. */
    public static String reason(String problem) {
        String p = problem.toLowerCase(Locale.ROOT);
        if (p.contains("don't know how") || p.contains("don't know a place")) return "no_route";
        if (p.contains("right tool") || p.contains("pick ")) return "no_tool";
        if (p.contains("fuel")) return "no_fuel";
        if (p.contains("container") || p.contains("backpack")) return "no_container";
        if (p.contains("get there") || p.contains("get to") || p.contains("find or reach") || p.contains("climb") || p.contains("find you")) return "no_path";
        if (p.contains("smeltery") || p.contains("faucet") || p.contains("cast") || p.contains("lever") || p.contains("room to set")) return "no_station";
        if (p.contains("missing") || p.contains("i need") || p.contains("run out") || p.contains("don't have") || p.contains("can't see") || p.contains("there's no")) return "missing_item";
        if (p.contains("keeps failing") || p.contains("stuck")) return "stuck";
        return "other";
    }

    public static String batch(String mod, String minecraft, String loader, int unrecognised, List<Event> events) {
        JsonObject o = header(mod, minecraft, loader);
        o.addProperty("unrecognised", clamp(unrecognised, 10_000));
        JsonArray list = new JsonArray();
        for (Event e : events.subList(0, Math.min(events.size(), BATCH))) {
            JsonObject j = new JsonObject();
            j.addProperty("task", e.task());
            j.addProperty("item", e.item());
            j.addProperty("result", e.result());
            j.addProperty("reason", e.reason());
            j.addProperty("step", e.step());
            j.addProperty("steps", e.steps());
            j.addProperty("seconds", e.seconds());
            list.add(j);
        }
        o.add("events", list);
        return o.toString();
    }

    /**
     * The blocks around a failure (palette + run-length encoded) and chunk-level biome grid (palette + base-36 codes):
     * nothing of where in the world it was, and nothing written on or held in them.
     * {@code blocks} runs bottom layer first, north to south within a layer, west to east within a row.
     */
    public static Optional<String> map(String mod, String minecraft, String loader, Event failure, List<String> blocks, List<String> biomes) {
        if (blocks.size() != SIDE * SIDE * SIDE || biomes.size() != BIOME_SIDE * BIOME_SIDE) return Optional.empty();
        List<String> palette = new ArrayList<>();
        Map<String, Integer> indexOf = new HashMap<>();
        JsonArray cells = new JsonArray();
        int runIdx = -1, runCount = 0;
        for (String block : blocks) {
            String id = block != null && ITEM.matcher(block).matches() ? block : "other:block";
            int idx = paletteIndex(id, "other:block", palette, indexOf, PALETTE);
            if (idx == runIdx) {
                runCount++;
            } else {
                if (runCount > 0) { cells.add(runIdx); cells.add(runCount); }
                runIdx = idx;
                runCount = 1;
            }
        }
        if (runCount > 0) { cells.add(runIdx); cells.add(runCount); }

        List<String> biomePalette = new ArrayList<>();
        Map<String, Integer> biomeIndex = new HashMap<>();
        JsonArray biomeGrid = new JsonArray();
        for (String biome : biomes) {
            String id = biome != null && ITEM.matcher(biome).matches() ? biome : "unknown:biome";
            int idx = paletteIndex(id, "unknown:biome", biomePalette, biomeIndex, BIOME_PALETTE);
            biomeGrid.add(Integer.toString(idx, 36));
        }

        JsonObject o = header(mod, minecraft, loader);
        o.addProperty("task", failure.task());
        o.addProperty("item", failure.item());
        o.addProperty("reason", failure.reason());
        o.addProperty("size", SIDE);
        JsonArray names = new JsonArray();
        palette.forEach(names::add);
        o.add("palette", names);
        o.add("cells", cells);

        JsonObject biomesObj = new JsonObject();
        biomesObj.addProperty("size", BIOME_SIDE);
        JsonArray biomeNames = new JsonArray();
        biomePalette.forEach(biomeNames::add);
        biomesObj.add("palette", biomeNames);
        biomesObj.add("grid", biomeGrid);
        o.add("biomes", biomesObj);
        return Optional.of(o.toString());
    }

    private static int paletteIndex(String id, String fallback, List<String> palette, Map<String, Integer> indexOf, int max) {
        Integer idx = indexOf.get(id);
        if (idx != null) return idx;
        if (palette.size() >= max - 1) {
            id = fallback;
            idx = indexOf.get(id);
            if (idx != null) return idx;
        }
        idx = palette.size();
        palette.add(id);
        indexOf.put(id, idx);
        return idx;
    }

    // Debug lines and "why" text are written for the player, so they carry exact positions, the names of marked
    // places and the companion's name. None of that may leave the machine: strip it here, at the one choke point
    // every failure payload passes through, on top of Report.scrub's names/IPs/paths/URLs/tokens.
    private static final Pattern LOG_PREFIX = Pattern.compile("(?m)^(\\d{2}:\\d{2}:\\d{2}) \\[[^\\]\\n]*\\]");
    private static final Pattern BLOCK_POS = Pattern.compile("\\b(?:BlockPos|Vec3|Spot)\\{[^}]*\\}|\\bSpot\\[[^\\]]*\\]");
    private static final Pattern COORDS = Pattern.compile("-?\\d+(?:\\.\\d+)?\\s*,\\s*-?\\d+(?:\\.\\d+)?\\s*,\\s*-?\\d+(?:\\.\\d+)?");
    private static final Pattern AXIS = Pattern.compile("\\b[xyz]=-?\\d+(?:\\.\\d+)?");
    private static final Pattern NAMED_VALUE = Pattern.compile("\\b(place|to|job)=[^,\\]\\s]+");
    private static final Pattern INVENTORY = Pattern.compile("\\binv=\\{[^}]*\\}");
    private static final Pattern HELD = Pattern.compile("(?m)\\b(hand|mainhand)=.*?(?=\\s+inv=|$)");
    private static final Pattern[] PLACE_PROSE = {
            Pattern.compile("(?i)(place called )[^.\\n]+"),
            Pattern.compile("(?i)(trying to get to )[^.\\n]+"),
            Pattern.compile("(?i)(bring .+? to )(?!you\\b)[^.\\n]+"),
            Pattern.compile("(?i)(no container with room at )[^.\\n]+"),
            Pattern.compile("(?im)^[^.\\n]+?( is in another dimension)"),
    };

    /**
     * Make player-facing text safe to send: known names (players, the companion, marked places) become
     * {@code <name>}, coordinates and place names in prose are stripped, and Report.scrub removes the rest.
     * The patterns are a backstop; callers should still pass every name they know.
     */
    public static String scrub(String text, List<String> names) {
        if (text == null || text.isEmpty()) return "";
        String out = text;
        if (names != null) {
            List<String> sorted = new ArrayList<>(names);
            sorted.sort(Comparator.comparingInt(String::length).reversed());
            for (String name : sorted) {
                if (name == null || name.isBlank()) continue;
                out = out.replaceAll("(?i)(?<![A-Za-z0-9_])" + Pattern.quote(name) + "(?![A-Za-z0-9_])", "<name>");
            }
        }
        out = LOG_PREFIX.matcher(out).replaceAll("$1 [companion]");
        out = BLOCK_POS.matcher(out).replaceAll("<pos>");
        out = COORDS.matcher(out).replaceAll("<pos>");
        out = AXIS.matcher(out).replaceAll("<pos>");
        out = NAMED_VALUE.matcher(out).replaceAll("$1=<place>");
        out = INVENTORY.matcher(out).replaceAll("inv={}");
        out = HELD.matcher(out).replaceAll("$1=<held>");
        for (Pattern p : PLACE_PROSE) out = p.matcher(out).replaceAll(p == PLACE_PROSE[4] ? "<place>$1" : "$1<place>");
        return Report.scrub(out, List.of());
    }

    static boolean isTask(String task) { return task != null && TASKS.contains(task); }

    /** Short stable fingerprint of the given parts, for dropping repeats of the same error or crash. */
    public static String fingerprint(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) digest.update((part == null ? "" : part).getBytes(StandardCharsets.UTF_8));
            return hex(digest.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /**
     * Identity of a caught error for dedupe: where it was caught, what it was, and the first playertwo frame.
     * The message is left out on purpose — it varies with positions and names, which would defeat dedupe.
     */
    public static String errorFingerprint(String context, Throwable t) {
        String frame = "";
        if (t != null) {
            for (StackTraceElement f : t.getStackTrace()) {
                if (frame.isEmpty()) frame = f.getClassName() + "." + f.getMethodName();
                if (f.getClassName().startsWith("dev.playertwo.")) { frame = f.getClassName() + "." + f.getMethodName(); break; }
            }
        }
        return fingerprint(context == null ? "" : context, t == null ? "" : t.getClass().getName(), frame);
    }

    /**
     * Task-scoped failure log and/or caught error summary, scrubbed of names, coordinates, place names, IPs,
     * paths, URLs, and tokens. {@code players} should list every known name: online players, the companion,
     * and marked places.
     */
    public static Optional<String> failure(String mod, String minecraft, String loader, String task, String item, String reason,
            String why, String error, List<String> lines, List<String> players) {
        if (!TASKS.contains(task) && !"error".equals(task)) return Optional.empty();
        String safeItem = item != null && ITEM.matcher(item).matches() ? item : "";
        String safeReason = reason != null && REASONS.contains(reason) ? reason : ("error".equals(task) ? "" : reason(reason == null ? "" : reason));
        List<String> safePlayers = players == null ? List.of() : players;
        String safeWhy = truncate(scrub(why, safePlayers), 2000);
        String safeError = truncate(scrub(error, safePlayers), 8000);
        JsonArray logLines = new JsonArray();
        if (lines != null && !lines.isEmpty()) {
            int start = Math.max(0, lines.size() - MAX_LOG_LINES);
            for (int i = start; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line != null) logLines.add(truncate(scrub(line, safePlayers), 1000));
            }
        }
        JsonObject o = header(mod, minecraft, loader);
        o.addProperty("task", task);
        o.addProperty("item", safeItem);
        o.addProperty("reason", safeReason);
        o.addProperty("why", safeWhy);
        o.addProperty("error", safeError);
        o.add("lines", logLines);
        return Optional.of(o.toString());
    }

    /** Concise exception and stack summary for caught playertwo errors. */
    public static String stackSummary(Throwable t, int maxFrames) {
        if (t == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(t.getClass().getName());
        if (t.getMessage() != null && !t.getMessage().isEmpty()) sb.append(": ").append(t.getMessage());
        StackTraceElement[] frames = t.getStackTrace();
        int added = 0;
        for (StackTraceElement f : frames) {
            if (added >= maxFrames) break;
            if (added < 4 || f.getClassName().startsWith("dev.playertwo.")) {
                sb.append("\n\tat ").append(f);
                added++;
            }
        }
        if (t.getCause() != null && t.getCause() != t) {
            sb.append("\nCaused by: ").append(t.getCause().getClass().getName());
            if (t.getCause().getMessage() != null) sb.append(": ").append(t.getCause().getMessage());
        }
        return sb.toString();
    }

    private static String truncate(String s, int max) { return s.length() <= max ? s : s.substring(0, max); }

    private static JsonObject header(String mod, String minecraft, String loader) {
        JsonObject o = new JsonObject();
        o.addProperty("v", 1);
        o.addProperty("mod", version(mod));
        o.addProperty("mc", version(minecraft));
        o.addProperty("loader", Set.of("fabric", "forge", "neoforge").contains(loader) ? loader : "other");
        return o;
    }

    /** A random key for this installation. Nothing about the computer goes into it. */
    public static String newKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return hex(bytes);
    }

    public static boolean isKey(String key) { return KEY.matcher(key).matches(); }

    /** The short name an installation is approved by: part of the key's hash, so showing it gives nothing away. */
    public static String installId(String key) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8))).substring(0, INSTALL_ID_LENGTH); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String version(String v) { return VERSION.matcher(v).matches() ? v : "unknown"; }

    private static int clamp(int n, int max) { return Math.max(0, Math.min(n, max)); }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder();
        for (byte b : bytes) s.append(String.format("%02x", b & 255));
        return s.toString();
    }
}
