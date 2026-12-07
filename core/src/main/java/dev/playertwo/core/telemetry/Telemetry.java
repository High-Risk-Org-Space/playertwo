package dev.playertwo.core.telemetry;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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
    public static final int SIDE = 9, PALETTE = 64;

    private static final Pattern ITEM = Pattern.compile("[a-z0-9_.-]{1,32}:[a-z0-9_./-]{1,64}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9.+_-]{1,32}");
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> TASKS = Set.of("obtain", "deliver", "goto", "flatten", "refuel", "smeltery", "unload", "job", "farm");
    private static final Set<String> RESULTS = Set.of("done", "failed", "cancelled");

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
     * The blocks around a failure, as block ids only: nothing of where in the world it was, and nothing written on or held in them.
     * {@code blocks} runs bottom layer first, north to south within a layer, west to east within a row.
     */
    public static Optional<String> map(String mod, String minecraft, String loader, Event failure, List<String> blocks) {
        if (blocks.size() != SIDE * SIDE * SIDE) return Optional.empty();
        List<String> palette = new ArrayList<>();
        JsonArray cells = new JsonArray();
        for (String block : blocks) {
            String id = ITEM.matcher(block).matches() ? block : "other:block";
            if (!palette.contains(id) && palette.size() >= PALETTE - 1) id = "other:block";
            if (!palette.contains(id)) palette.add(id);
            cells.add(palette.indexOf(id));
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
        return Optional.of(o.toString());
    }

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
