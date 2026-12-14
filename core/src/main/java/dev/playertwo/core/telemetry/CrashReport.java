package dev.playertwo.core.telemetry;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A crash worth reporting, reduced to an allowlist before it ever touches disk: the exception class, the
 * playertwo stack frames (class, method, file, line), the cause's class and frames, and the task that was
 * running. No exception message and no debug lines — both are player-facing text and can carry names,
 * coordinates and place names. The bundle is persisted by the caller at crash time and sent on the next
 * launch through the existing failure endpoint, toggle and install-approval gate.
 */
public final class CrashReport {
    private CrashReport() {}

    public static final int MAX_FRAMES = 30;
    public static final int MAX_PENDING = 5;

    private static final Pattern CLASS_NAME = Pattern.compile("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)+");
    private static final Pattern FRAME = Pattern.compile("dev\\.playertwo\\.[\\w$.]+\\([\\w$.]+\\.java:\\d+\\)");

    public record Bundle(String exception, List<String> frames, String cause, List<String> causeFrames, String task) {
        public Bundle {
            frames = List.copyOf(frames);
            causeFrames = List.copyOf(causeFrames);
        }

        /**
         * Identity for dedupe: exception class and the top playertwo frame (without line numbers, which shift
         * between builds, and without the rest of the stack, which varies with the caller). A crash loop
         * fingerprints the same every time, so it is reported once.
         */
        public String fingerprint() {
            return Telemetry.fingerprint(exception, topFrame(frames), cause, topFrame(causeFrames));
        }

        private static String topFrame(List<String> frames) {
            if (frames.isEmpty()) return "";
            String frame = frames.get(0);
            int paren = frame.indexOf('(');
            return paren < 0 ? frame : frame.substring(0, paren);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("exception", exception);
            JsonArray f = new JsonArray();
            frames.forEach(f::add);
            o.add("frames", f);
            o.addProperty("cause", cause);
            JsonArray cf = new JsonArray();
            causeFrames.forEach(cf::add);
            o.add("causeFrames", cf);
            o.addProperty("task", task);
            return o;
        }

        /** The wire payload: the existing failure shape, so the receiver and its approval gate need no change. */
        public Optional<String> payload(String mod, String minecraft, String loader) {
            StringBuilder error = new StringBuilder("crash: ").append(exception);
            for (String frame : frames) error.append("\n\tat ").append(frame);
            if (!cause.isEmpty()) {
                error.append("\nCaused by: ").append(cause);
                for (String frame : causeFrames) error.append("\n\tat ").append(frame);
            }
            String why = task.isEmpty() ? "" : "crash during " + task;
            return Telemetry.failure(mod, minecraft, loader, task.isEmpty() ? "error" : task, "", "", why,
                    error.toString(), List.of(), List.of());
        }
    }

    /**
     * Shape a throwable into a bundle, or empty if playertwo is nowhere in its stack — somebody else's crash
     * is not ours to report. {@code task} is kept only if it is a known task word.
     */
    public static Optional<Bundle> of(Throwable t, String task) {
        if (t == null) return Optional.empty();
        List<String> frames = playertwoFrames(t);
        Throwable cause = t.getCause() != null && t.getCause() != t ? t.getCause() : null;
        List<String> causeFrames = cause == null ? List.of() : playertwoFrames(cause);
        if (frames.isEmpty() && causeFrames.isEmpty()) return Optional.empty();
        return Optional.of(new Bundle(className(t), frames, cause == null ? "" : className(cause), causeFrames,
                Telemetry.isTask(task) ? task : ""));
    }

    private static String className(Throwable t) {
        String name = t.getClass().getName();
        return CLASS_NAME.matcher(name).matches() ? name : "unknown.Exception";
    }

    private static List<String> playertwoFrames(Throwable t) {
        List<String> out = new ArrayList<>();
        for (StackTraceElement f : t.getStackTrace()) {
            if (out.size() >= MAX_FRAMES) break;
            if (!f.getClassName().startsWith("dev.playertwo.")) continue;
            String file = f.getFileName() != null && f.getFileName().endsWith(".java") ? f.getFileName() : "Unknown.java";
            out.add(f.getClassName() + "." + f.getMethodName() + "(" + file + ":" + Math.max(0, f.getLineNumber()) + ")");
        }
        return out;
    }

    /** Serialise pending bundles for disk. The fingerprint is recomputed on read, never trusted from disk. */
    public static String encode(List<Bundle> bundles) {
        JsonArray list = new JsonArray();
        for (Bundle b : bundles.subList(0, Math.min(bundles.size(), MAX_PENDING))) list.add(b.toJson());
        return list.toString();
    }

    /** Read pending bundles back, re-checking every field against the allowlist; anything else is dropped. */
    public static List<Bundle> decode(String json) {
        List<Bundle> out = new ArrayList<>();
        try {
            var parsed = JsonParser.parseString(json == null ? "" : json);
            if (!parsed.isJsonArray()) return out;
            for (var element : parsed.getAsJsonArray()) {
                if (out.size() >= MAX_PENDING || !element.isJsonObject()) continue;
                JsonObject o = element.getAsJsonObject();
                String exception = string(o, "exception");
                if (!CLASS_NAME.matcher(exception).matches()) continue;
                List<String> frames = frames(o, "frames");
                String cause = string(o, "cause");
                if (!cause.isEmpty() && !CLASS_NAME.matcher(cause).matches()) cause = "";
                List<String> causeFrames = cause.isEmpty() ? List.of() : frames(o, "causeFrames");
                if (frames.isEmpty() && causeFrames.isEmpty()) continue;
                String task = string(o, "task");
                out.add(new Bundle(exception, frames, cause, causeFrames, Telemetry.isTask(task) ? task : ""));
            }
        } catch (RuntimeException e) {
            return List.of();
        }
        return out;
    }

    private static String string(JsonObject o, String key) {
        var v = o.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString() ? v.getAsString() : "";
    }

    private static List<String> frames(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        var v = o.get(key);
        if (v == null || !v.isJsonArray()) return out;
        for (var element : v.getAsJsonArray()) {
            if (out.size() >= MAX_FRAMES) break;
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                    && FRAME.matcher(element.getAsString()).matches()) out.add(element.getAsString());
        }
        return out;
    }

    /** Add a bundle to the pending list, dropping duplicates and keeping only the most recent few. */
    public static List<Bundle> queue(List<Bundle> pending, Bundle next) {
        Map<String, Bundle> byFingerprint = new LinkedHashMap<>();
        for (Bundle b : pending) byFingerprint.put(b.fingerprint(), b);
        byFingerprint.put(next.fingerprint(), next);
        List<Bundle> out = new ArrayList<>(byFingerprint.values());
        return out.size() <= MAX_PENDING ? out : new ArrayList<>(out.subList(out.size() - MAX_PENDING, out.size()));
    }

    /**
     * Which pending bundles may be sent now: none at all while telemetry is off, and never one whose
     * fingerprint was already sent. The caller deletes the pending file either way once this has run.
     */
    public static List<Bundle> toSend(boolean enabled, List<Bundle> pending, Set<String> sentFingerprints) {
        if (!enabled) return List.of();
        Map<String, Bundle> byFingerprint = new LinkedHashMap<>();
        for (Bundle b : pending)
            if (sentFingerprints == null || !sentFingerprints.contains(b.fingerprint()))
                byFingerprint.put(b.fingerprint(), b);
        return new ArrayList<>(byFingerprint.values());
    }
}
