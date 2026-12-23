package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.playertwo.core.work.Pois;
import dev.playertwo.core.work.Spot;
import org.junit.jupiter.api.Test;

class PoisTest {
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
