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
    void fortressSpiralExpandsAcrossAllFourQuadrants() {
        Point origin = new Point(0, 0);
        List<Point> spiral = Exploration.fortressSpiral(origin, 160, 3);
        assertEquals(12, spiral.size());
        assertEquals(new Point(160, 0), spiral.get(0));
        assertEquals(new Point(160, 160), spiral.get(1));
        assertEquals(new Point(-160, 160), spiral.get(2));
        assertEquals(new Point(-160, -160), spiral.get(3));
        assertEquals(new Point(480, 480), spiral.get(9));
        assertEquals(new Point(-480, -480), spiral.get(11));

        boolean posX = false, negX = false, posZ = false, negZ = false;
        double total = 0;
        Point prev = origin;
        for (int i = 0; i < spiral.size(); i++) {
            Point p = spiral.get(i);
            double leg = prev.dist(p);
            assertTrue(leg > 0 && leg % 160 == 0, "leg should be a positive multiple of step: " + leg);
            total += leg;
            if (i == 7) assertEquals(3200.0, total, 1e-6);
            posX |= p.x() > 0; negX |= p.x() < 0;
            posZ |= p.z() > 0; negZ |= p.z() < 0;
            prev = p;
        }
        assertEquals(6720.0, total, 1e-6);
        assertTrue(posX && negX && posZ && negZ);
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
}
