package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.playertwo.core.report.EventRing;
import dev.playertwo.core.report.MovementTrail;
import dev.playertwo.core.report.SnapshotWindow;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The failure dump is a decision/action timeline, not raw state spam: repeated actions collapse
 * as xN, only the last few distinct snapshots are kept, movement is waypoints/stops, and a
 * synthetic version of run 50764279066's spam (170 snapshots, 180 movement samples, repeated
 * mining cycles) stays bounded while keeping decisions, stop reasons, block map and inputs.
 */
class MeaningfulDumpTest {
    private static EventRing.Event ev(long tick, String subsystem, String caller, String action,
                                      String target, String pos, String reason) {
        return new EventRing.Event(tick, subsystem, caller, action, target, -1, -1, "idle", pos, reason);
    }

    @Test
    void alternatingRepeatedActionsAtSameSpotCollapseAsXN() {
        EventRing ring = new EventRing(300);
        for (int i = 0; i < 100; i++) {
            ring.add(ev(i * 3L, "mining", "mineCell", "progress", "12, 15, 58", "12, 15, 58", "stone"));
            ring.add(ev(i * 3L + 1, "mining", "mineCell", "broken", "12, 15, 58", "12, 15, 58", "stone"));
            ring.add(ev(i * 3L + 2, "mining", "mineCell", "reset", "12, 15, 58", "12, 15, 58", "block broken"));
        }
        assertEquals(3, ring.size());
        assertTrue(ring.tail(10).stream().allMatch(l -> l.contains("x100")), ring.tail(10).toString());
    }

    @Test
    void meaningfulTailKeepsDecisionsAndStopReasonsNotProgressNoise() {
        EventRing ring = new EventRing(300);
        ring.add(ev(1, "decision", "brain", "goal-start", "Obtain[oak_log]", "0, 64, 0", "ordered goal"));
        ring.add(ev(2, "decision", "brain", "plan-chosen", "minecraft:oak_log", "0, 64, 0", "have=0 need=13 steps=2"));
        ring.add(ev(3, "gather", "mineStep", "target-acquired", "4, 64, 0", "0, 64, 0", "oak_log job=oak"));
        for (int i = 0; i < 50; i++)
            ring.add(ev(4 + i, "mining", "mineCell", "progress", "4, 64, 0", "1, 64, 0", "oak_log"));
        ring.add(ev(100, "gather", "giveUp", "give-up", "4, 64, 0", "2, 64, 0", "no path and no approach"));
        ring.add(ev(101, "decision", "brain", "idle-enter", "Obtain[birch_log]", "2, 64, 0", "owner idle"));
        List<String> lines = ring.meaningfulTail(60);
        assertEquals(5, lines.size(), lines.toString());
        assertTrue(lines.get(1).contains("plan-chosen") && lines.get(1).contains("have=0 need=13"));
        assertTrue(lines.get(3).contains("give-up") && lines.get(3).contains("no path"));
        assertFalse(lines.toString().contains("progress"));
    }

    @Test
    void movementIsWaypointsAndStopsNotOneLinePerSecond() {
        MovementTrail trail = new MovementTrail(40);
        for (int i = 0; i < 180; i++)
            trail.add(i * 20L, 12, 15, 58, "standing by", "", "idle");
        assertEquals(1, trail.size());
        assertTrue(trail.lines().get(0).contains("x180"), trail.lines().toString());

        MovementTrail walk = new MovementTrail(40);
        for (int x = 0; x <= 20; x++)
            walk.add(x * 20L, x, 64, 0, "going to oak log", "24, 64, 0", "moving");
        walk.add(500, 24, 64, 0, "mining oak log", "24, 64, 0", "idle");
        assertEquals(2, walk.size(), walk.lines().toString());
        assertTrue(walk.lines().get(0).contains("pos=0, 64, 0 -> 20, 64, 0"), walk.lines().toString());
        assertTrue(walk.lines().get(1).contains("mining oak log"));
    }

    @Test
    void snapshotsKeepOnlyLastFewDistinctWithRepeatsCollapsed() {
        SnapshotWindow window = new SnapshotWindow(3);
        for (int i = 0; i < 170; i++)
            window.add(i, "pos=12, 15, 58 target=none nav=idle mining=" + i / 100.0
                    + " health=20.0 fall=" + i + " motionY=-0.08 inv={oak_log=1}");
        assertEquals(1, window.size());
        assertTrue(window.lines().get(0).contains("x170"), window.lines().toString());

        window.add(200, "pos=13, 15, 58 target=none nav=moving health=20.0 inv={oak_log=2}");
        window.add(201, "pos=14, 15, 58 target=oak nav=moving health=19.0 inv={oak_log=2}");
        window.add(202, "pos=15, 15, 58 target=oak nav=idle health=19.0 inv={oak_log=3}");
        window.add(203, "pos=16, 15, 58 target=none nav=idle health=19.0 inv={oak_log=3}");
        assertEquals(3, window.size());
        assertTrue(window.lines().get(0).contains("pos=14, 15, 58"), window.lines().toString());
    }

    @Test
    void syntheticSpamDumpIsBoundedAndKeepsMandatoryEvidence() {
        EventRing events = new EventRing(300);
        MovementTrail movement = new MovementTrail(40);
        SnapshotWindow snapshots = new SnapshotWindow(3);
        events.add(ev(1, "decision", "brain", "goal-start", "Build[shelter]", "0, 64, 0", "ordered goal"));
        events.add(ev(2, "build", "beginBuild", "anchor", "1, 71, 7", "0, 64, 0", "shelter dry ground site"));
        for (int i = 0; i < 180; i++) {
            movement.add(i * 20L, 12, 15, 58, "standing by", "", "idle");
            if (i < 170) snapshots.add(i, "pos=12, 15, 58 target=none nav=idle mining=0 health=20.0 inv={oak_log=1}");
            events.add(ev(100 + i, "mining", "mineCell", "progress", "12, 15, 58", "12, 15, 58", "stone"));
            events.add(ev(100 + i, "gather", "giveUp", "give-up", "12, 15, 58", "12, 15, 58", "no path"));
        }
        events.add(ev(999, "decision", "brain", "problem", "Build[shelter]", "12, 15, 58",
                "can't reach where the shelter goes"));

        List<String> dump = new ArrayList<>(List.of(
                "inputs: seed=777 segment=foundation sha=abc run=50764279066 order='build a shelter'",
                "state: dim=minecraft:overworld pos=12, 15, 58 biome=minecraft:birch_forest",
                "block map 3x3 by layer (rows z-1..z+1, cols x-1..x+1, @ = companion feet/head):",
                "  y=16: [stone, stone, stone] [air, @, stone] [air, air, air]",
                "symbol map 5x5: y+1=#####/#####/..@##/...../.....",
                "last snapshots (distinct, repeats collapsed):"));
        dump.addAll(snapshots.lines());
        dump.add("movement (waypoints/stops, repeats collapsed):");
        dump.addAll(movement.lines());
        dump.add("decision/action timeline (meaningful events, repeats collapsed):");
        dump.addAll(events.meaningfulTail(60));

        assertTrue(dump.size() <= 20, "dump lines=" + dump.size() + " " + dump);
        String text = String.join("\n", dump);
        assertTrue(text.contains("seed=777") && text.contains("block map 3x3") && text.contains("symbol map 5x5"));
        assertTrue(text.contains("goal-start") && text.contains("anchor") && text.contains("can't reach"));
        assertTrue(text.contains("x180") && text.contains("x170") && text.contains("x180"));
        assertFalse(text.contains("progress"));
    }
}
