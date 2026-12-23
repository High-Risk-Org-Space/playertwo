package dev.playertwo.core;

import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.work.Pois;
import dev.playertwo.core.work.Spot;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PoisTest {
    private static Spot at(int x) { return new Spot("minecraft:overworld", x, 64, 0); }

    @Test
    void playerAssignedPoiWinsAndAutoRegisterNeverMovesIt() {
        Pois pois = new Pois();
        pois.register(Pois.Kind.MINE, "main", at(10), 64, "auto");
        pois.assign(Pois.Kind.MINE, "main", at(500), 64);
        // Automatic prospecting registration must not move the player's mine.
        pois.register(Pois.Kind.MINE, "main", at(20), 64, "auto again");
        var chosen = pois.nearest(Pois.Kind.MINE, at(0)).orElseThrow();
        assertEquals(500, chosen.at().x());
        assertTrue(chosen.assigned());
        // Clearing returns to automatic registration.
        assertTrue(pois.remove(Pois.Kind.MINE, "main"));
        pois.register(Pois.Kind.MINE, "main", at(20), 64, "auto");
        assertEquals(20, pois.nearest(Pois.Kind.MINE, at(0)).orElseThrow().at().x());
    }

    @Test
    void assignedSurvivesJsonRoundTripAndNearestIsPerDimension() {
        Pois pois = new Pois();
        pois.assign(Pois.Kind.FARM, "crops", at(30), 16);
        pois.register(Pois.Kind.FARM, "trees", new Spot("minecraft:the_nether", 5, 64, 0), 32, "oak");
        Pois back = Pois.fromJson(pois.toJson());
        var farm = back.nearest(Pois.Kind.FARM, at(0)).orElseThrow();
        assertEquals("crops", farm.name());
        assertTrue(farm.assigned());
        assertEquals(2, back.ofKind(Pois.Kind.FARM).size());
    }

    @Test
    void poiFactorPricesKnownProductionSiteForUnseenSource() {
        SeenIndex seen = new SeenIndex();
        Source beef = new Source(Source.Kind.RANCH, "minecraft:cow", 1, 4);
        double unseen = seen.factor(beef);
        seen.setPoiFactors(Map.of("minecraft:cow", 0.8));
        assertEquals(0.8, seen.factor(beef));
        assertTrue(0.8 < unseen);
        // In sight still wins over the POI estimate.
        seen.replace(Map.of("minecraft:cow", 40));
        assertTrue(seen.factor(beef) <= 0.7);
    }
    @Test
    void identicalKindNameCellRegistrationIsNotAChange() {
        // ranchStep re-registers the herd POI every tick while ranching;
        // segment 51304101027 counted registerPoi x19435 in the dump.
        Pois pois = new Pois();
        Spot at = new Spot("minecraft:overworld", -19, 18, -155);
        assertTrue(pois.register(Pois.Kind.RANCH, "minecraft:chicken", at, 32, "herd=7"));
        for (int i = 0; i < 19435; i++) {
            assertFalse(pois.register(Pois.Kind.RANCH, "minecraft:chicken", at, 32, "herd=" + (7 + i % 3)));
        }
        assertEquals(1, pois.all().size());
        // Moving the POI, or a different name at the same cell, is a change.
        assertTrue(pois.register(Pois.Kind.RANCH, "minecraft:chicken",
                new Spot("minecraft:overworld", -10, 64, -150), 32, "herd=7"));
        assertTrue(pois.register(Pois.Kind.FARM, "crops", at, 16, ""));
        assertEquals(2, pois.all().size());
    }
}
