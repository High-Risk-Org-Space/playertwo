package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.GoalCodec;
import dev.playertwo.core.category.finding.Exploration;
import dev.playertwo.core.category.finding.Exploration.Bearing;
import dev.playertwo.core.category.finding.Exploration.Point;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExplorationTest {
    @Test
    void twoEyeBearingsTriangulateTheStronghold() {
        Point stronghold = new Point(1000, -400);
        Bearing first = Bearing.toward(new Point(0, 0), stronghold);
        // The offset leg is what makes the second bearing usable.
        Point secondAt = Exploration.offsetLeg(new Point(0, 0), first, 160, 96);
        Bearing second = Bearing.toward(secondAt, stronghold);
        Point estimate = Exploration.intersect(first, second).orElseThrow();
        assertEquals(stronghold.x(), estimate.x(), 1e-6);
        assertEquals(stronghold.z(), estimate.z(), 1e-6);
    }

    @Test
    void walkingStraightAtItNeverTriangulates() {
        Point stronghold = new Point(1000, 0);
        Bearing first = Bearing.toward(new Point(0, 0), stronghold);
        Bearing second = Bearing.toward(new Point(300, 0), stronghold);
        assertTrue(Exploration.intersect(first, second).isEmpty());
    }

    @Test
    void aCrossingBehindTheThrowIsRejected() {
        Bearing east = new Bearing(new Point(0, 0), 1, 0);
        Bearing northEastBehind = Bearing.toward(new Point(100, 100), new Point(0, 0));
        assertTrue(Exploration.intersect(east, northEastBehind).isEmpty());
    }

    @Test
    void cappedLegStopsShortAndNeverOvershoots() {
        Point from = new Point(0, 0), target = new Point(300, 400);
        assertEquals(256, from.dist(Exploration.cappedLeg(from, target, 256, 0)), 1e-9);
        assertEquals(460, from.dist(Exploration.cappedLeg(from, target, 1000, 40)), 1e-9);
        assertEquals(from, Exploration.cappedLeg(from, new Point(10, 0), 256, 40));
    }

    @Test
    void overshootIsABearingThatPointsBack() {
        Bearing east = new Bearing(new Point(0, 0), 1, 0.1);
        assertTrue(Exploration.overshot(east, new Bearing(new Point(500, 0), -1, 0.2)));
        assertFalse(Exploration.overshot(east, new Bearing(new Point(500, 0), 0.2, 1)));
    }

    @Test
    void fortressSweepCrossesStripsEastWest() {
        List<Point> sweep = Exploration.fortressSweep(new Point(10, 20), 512, 384, 3);
        assertEquals(List.of(new Point(522, 20), new Point(522, 404), new Point(10, 404),
                new Point(10, 788), new Point(522, 788)), sweep);
    }

    @Test
    void compassWordsMatchTheMap() {
        assertEquals("east", new Bearing(new Point(0, 0), 1, 0).compass());
        assertEquals("northwest", new Bearing(new Point(0, 0), -1, -1).compass());
        assertEquals("south", new Bearing(new Point(0, 0), 0.1, 1).compass());
    }

    @Test
    void explorationOrdersParseAndSurviveARestart() {
        CommandParser parser = new CommandParser(List.of("minecraft:ender_eye"));
        assertEquals(new Goal.Explore("stronghold", 0), parser.parse("find the stronghold").orElseThrow());
        assertEquals(new Goal.Explore("fortress", 0), parser.parse("search for a nether fortress").orElseThrow());
        assertEquals(new Goal.Explore("east", 80), parser.parse("explore east 80").orElseThrow());
        assertEquals(new Goal.Explore("north", 0), parser.parse("explore north").orElseThrow());
        assertEquals(new Goal.Explore("nether", 0), parser.parse("enter the nether").orElseThrow());
        assertEquals(new Goal.Explore("overworld", 0), parser.parse("return to the overworld").orElseThrow());
        assertEquals(new Goal.Explore("end", 0), parser.parse("enter the end").orElseThrow());
        // "go home" is still a marked place, not portal travel
        assertEquals(new Goal.GoTo("home"), parser.parse("go home").orElseThrow());
        Goal goal = new Goal.Explore("fortress", 0);
        assertEquals(goal, GoalCodec.fromJson(GoalCodec.toJson(goal)).orElseThrow());
        assertTrue(goal.finite());
    }

    @Test
    void strongholdApproachChainsHopsAndRethrowsOnCadence() {
        Point target = new Point(1500, 0);
        // First 256-block hop from 0 -> 256 does not re-throw.
        Exploration.ApproachStep hop1 = Exploration.strongholdApproachStep(new Point(0, 0), target, 0, 256, 768);
        assertEquals(new Point(256, 0), hop1.legTo());
        assertEquals(256, hop1.nextWalked(), 1e-9);
        assertFalse(hop1.throwNext());

        // Second hop -> 512 does not re-throw.
        Exploration.ApproachStep hop2 = Exploration.strongholdApproachStep(hop1.legTo(), target, hop1.nextWalked(), 256, 768);
        assertEquals(new Point(512, 0), hop2.legTo());
        assertEquals(512, hop2.nextWalked(), 1e-9);
        assertFalse(hop2.throwNext());

        // Third hop reaches 768-block checkpoint and triggers a re-throw.
        Exploration.ApproachStep hop3 = Exploration.strongholdApproachStep(hop2.legTo(), target, hop2.nextWalked(), 256, 768);
        assertEquals(new Point(768, 0), hop3.legTo());
        assertEquals(768, hop3.nextWalked(), 1e-9);
        assertTrue(hop3.throwNext());

        // Within MAX_LEG (256) of target, goes straight to target and re-throws.
        Exploration.ApproachStep finalHop = Exploration.strongholdApproachStep(new Point(1300, 0), target, 0, 256, 768);
        assertEquals(target, finalHop.legTo());
        assertTrue(finalHop.throwNext());
    }

    @Test
    void triangulateFallsBackAcrossCollinearApproachBearingsButRejectsOvershoot() {
        Point target = new Point(1500, 0);
        Bearing first = Bearing.toward(new Point(0, 0), target);
        Point secondAt = Exploration.offsetLeg(new Point(0, 0), first, 160, 96);
        Bearing second = Bearing.toward(secondAt, target);
        // Walking straight from secondAt toward target makes third collinear with second,
        // so triangulate must fall back to first rather than forcing a sidestep.
        Point thirdAt = Exploration.cappedLeg(secondAt, target, 768, 0);
        Bearing third = Bearing.toward(thirdAt, target);
        assertTrue(Exploration.intersect(second, third).isEmpty());
        Point est = Exploration.triangulate(List.of(first, second, third)).orElseThrow();
        assertEquals(target.x(), est.x(), 1e-6);
        assertEquals(target.z(), est.z(), 1e-6);

        // Overshooting the target between consecutive bearings returns empty so the caller sidesteps locally.
        Bearing overshot = Bearing.toward(new Point(1560, 0), target);
        assertTrue(Exploration.triangulate(List.of(first, third, overshot)).isEmpty());
    }

    @Test
    void chooseDigDirSteersTowardStrongholdOriginAndFallsBackWhenClose() {
        Point target = new Point(-432, -1568);
        // Dry-land start 40 blocks north of target -> south (+Z = 1).
        assertEquals(1, Exploration.chooseDigDir(-432, -1608, target, 0));
        // Seafloor start 40 blocks NW (dx=+30, dz=+26.5) -> dominant east (+X = 0).
        assertEquals(0, Exploration.chooseDigDir(-462, -1594.5, target, 3));
        // Close-range (<= 8 blocks) falls back to caller rotation (digDir + 1) % 4.
        assertEquals((1 + 1) % 4, Exploration.chooseDigDir(-432, -1574, target, (1 + 1) % 4));
        // Null target also preserves fallback.
        assertEquals(2, Exploration.chooseDigDir(0, 0, null, 2));
        // After a fluid turn-aside while still > 8 blocks away, re-steering picks target axis again.
        int turnedAside = (1 + 1) % 4;
        assertEquals(1, Exploration.chooseDigDir(-432, -1608, target, (turnedAside + 1) % 4));
    }

    @Test
    void strongholdSearchReaches1500And2600BlockTargetsWithinEightThrows() {
        assertStrongholdSearchConverges(new Point(1200, -900), 0.0, false);   // 1,500 blocks
        assertStrongholdSearchConverges(new Point(1200, -900), 0.004, false); // 1,500 blocks with slight eye wobble
        assertStrongholdSearchConverges(new Point(2000, -1661), 0.0, false);  // ~2,600 blocks (outer first ring)
        assertStrongholdSearchConverges(new Point(2000, -1661), 0.0, true);   // ~2,600 blocks + parallel sidestep
        assertStrongholdSearchConverges(new Point(2000, -1797), 0.0, false);  // ~2,688 blocks (max outer first ring)
    }

    private static void assertStrongholdSearchConverges(
            Point stronghold, double bearingNoiseRad, boolean forceParallelFirstPair) {
        final int maxThrows = 8;
        final double maxLeg = 256, rethrowInterval = 768, closeEnough = 40;
        Point pos = new Point(0, 0);
        List<Bearing> bearings = new java.util.ArrayList<>();
        int throwsUsed = 0;
        boolean confirmed = false;

        while (true) {
            throwsUsed++;
            assertTrue(throwsUsed <= maxThrows, "exceeded " + maxThrows + " throws at " + pos);
            if (pos.dist(stronghold) < 3.5) break;
            Bearing raw = Bearing.toward(pos, stronghold);
            double angle = Math.atan2(raw.dz(), raw.dx())
                    + (bearingNoiseRad == 0.0 ? 0.0 : (throwsUsed % 2 == 0 ? bearingNoiseRad : -bearingNoiseRad));
            Bearing b = new Bearing(pos, Math.cos(angle), Math.sin(angle));
            bearings.add(b);

            if (bearings.size() == 1) {
                pos = forceParallelFirstPair
                        ? Exploration.cappedLeg(pos, stronghold, 160, 0)
                        : Exploration.offsetLeg(pos, b, 160, 96);
                continue;
            }
            var est = Exploration.triangulate(bearings);
            if (est.isEmpty()) {
                pos = Exploration.offsetLeg(pos, b, 32, 128);
                continue;
            }
            Point target = est.get();
            if (pos.dist(target) <= closeEnough) {
                if (confirmed) break;
                confirmed = true;
                // Simulate Explorer.walkLeg stopping up to ~5 blocks short of the target before confirming.
                pos = Exploration.cappedLeg(pos, target, maxLeg, 5);
                continue;
            }
            double walked = 0;
            while (true) {
                double rem = pos.dist(target);
                Exploration.ApproachStep step = Exploration.strongholdApproachStep(
                        pos, target, walked, maxLeg, rethrowInterval);
                assertTrue(pos.dist(step.legTo()) <= maxLeg + 1e-9);
                // Simulate Explorer.walkLeg stopping up to ~5 blocks short when reaching the final leg target.
                pos = rem <= maxLeg ? Exploration.cappedLeg(pos, target, maxLeg, 5) : step.legTo();
                walked = step.nextWalked();
                if (step.throwNext()) break;
            }
        }
        assertTrue(pos.dist(stronghold) <= closeEnough, "ended too far: " + pos.dist(stronghold));
        assertTrue(throwsUsed <= maxThrows, "throwsUsed=" + throwsUsed);
    }
}
