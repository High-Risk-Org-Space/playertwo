package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.telemetry.CrashReport;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CrashReportTest {
    private static RuntimeException crash() {
        // The message is player-facing text full of exactly what must not be sent.
        return new IllegalStateException("Steve_1's secret base at 1234, 64, -987",
                new IllegalArgumentException("near hidden stash"));
    }

    @Test
    void bundleIsAllowlistedAndMessageFree() {
        var bundle = CrashReport.of(crash(), "obtain").orElseThrow();
        assertEquals("java.lang.IllegalStateException", bundle.exception());
        assertEquals("java.lang.IllegalArgumentException", bundle.cause());
        assertEquals("obtain", bundle.task());
        assertFalse(bundle.frames().isEmpty());
        assertTrue(bundle.frames().stream().allMatch(f -> f.startsWith("dev.playertwo.") && f.contains(".java:")));
        String encoded = CrashReport.encode(List.of(bundle));
        for (String leaked : List.of("Steve_1", "secret base", "1234", "-987", "hidden stash"))
            assertFalse(encoded.contains(leaked), "leaked: " + leaked);
        String payload = bundle.payload("0.1+1", "1.21.1", "neoforge").orElseThrow();
        var obj = com.google.gson.JsonParser.parseString(payload).getAsJsonObject();
        assertEquals("obtain", obj.get("task").getAsString());
        assertTrue(obj.get("error").getAsString().startsWith("crash: java.lang.IllegalStateException"));
        assertEquals(0, obj.getAsJsonArray("lines").size());
        for (String leaked : List.of("Steve_1", "secret base", "1234", "hidden stash"))
            assertFalse(payload.contains(leaked), "leaked: " + leaked);
    }

    @Test
    void unknownTaskAndForeignCrashesAreDropped() {
        assertEquals("", CrashReport.of(crash(), "say anything").orElseThrow().task());
        assertTrue(CrashReport.of(crash(), "").orElseThrow().payload("1", "1", "forge").orElseThrow()
                .contains("\"task\":\"error\""));
        // No playertwo frame anywhere: not our crash to report.
        var foreign = new RuntimeException("boom");
        foreign.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("net.minecraft.server.MinecraftServer", "tick", "MinecraftServer.java", 1) });
        assertTrue(CrashReport.of(foreign, "obtain").isEmpty());
        assertTrue(CrashReport.of(null, "obtain").isEmpty());
    }

    @Test
    void decodeRechecksTheAllowlist() {
        var bundle = CrashReport.of(crash(), "farm").orElseThrow();
        assertEquals(List.of(bundle), CrashReport.decode(CrashReport.encode(List.of(bundle))));
        // A tampered or stale file cannot smuggle text back in: bad frames and tasks are dropped.
        String tampered = "[{\"exception\":\"java.lang.RuntimeException\",\"frames\":[\"dev.playertwo.mc.Foo.bar(Foo.java:1)\","
                + "\"evil: Steve_1 at 1, 2, 3\"],\"cause\":\"not a class\",\"causeFrames\":[],\"task\":\"secret base\"},"
                + "{\"exception\":\"nope\",\"frames\":[],\"cause\":\"\",\"causeFrames\":[],\"task\":\"\"}]";
        var decoded = CrashReport.decode(tampered);
        assertEquals(1, decoded.size());
        assertEquals(List.of("dev.playertwo.mc.Foo.bar(Foo.java:1)"), decoded.get(0).frames());
        assertEquals("", decoded.get(0).cause());
        assertEquals("", decoded.get(0).task());
        assertTrue(CrashReport.decode("not json").isEmpty());
        assertTrue(CrashReport.decode(null).isEmpty());
    }

    @Test
    void dedupeAndOptOut() {
        var a = CrashReport.of(crash(), "obtain").orElseThrow();
        var same = CrashReport.of(crash(), "obtain").orElseThrow();
        assertEquals(a.fingerprint(), same.fingerprint());
        // Queueing the same crash twice keeps one; the pending list is capped.
        assertEquals(1, CrashReport.queue(List.of(a), same).size());
        // Opted out: nothing is sent, however much is pending.
        assertTrue(CrashReport.toSend(false, List.of(a), Set.of()).isEmpty());
        // Already sent once: never again. Duplicates within pending collapse too.
        assertTrue(CrashReport.toSend(true, List.of(a), Set.of(a.fingerprint())).isEmpty());
        var once = CrashReport.toSend(true, List.of(a, same), Set.of());
        assertEquals(1, once.size());
        assertEquals(a.fingerprint(), once.get(0).fingerprint());
    }
}
