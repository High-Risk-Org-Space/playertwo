package dev.playertwo.core;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.category.finding.Locator;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LocatorTest {
    @Test void scopeBiomeStructureXyzInOtherExcludedNamed() {
        assertTrue(Locator.target("biome:minecraft:desert").inScope());
        assertTrue(Locator.target("structure:minecraft:village_plains").inScope());
        assertTrue(Locator.target("xyz:10,64,-20").inScope());
        var d = Locator.decide(Locator.target("item:minecraft:diamond"), List.of(), null);
        assertEquals(Locator.Route.EXCLUDED, d.route());
        assertTrue(d.reason().contains("not biome/xyz-locatable"), d.reason());
    }

    @Test void carriedCompassNamingTargetRoutesCompassWithCoords() {
        var carried = List.of(new Locator.Carried("naturescompass:naturescompass", "biome",
                "{BiomeID:\"minecraft:desert\",FoundX:120,FoundZ:-340,maxDistance:5000}"));
        var d = Locator.decide(Locator.target("biome:minecraft:desert"), carried, null);
        assertEquals(Locator.Route.COMPASS, d.route());
        assertEquals(120, d.x()); assertEquals(-340, d.z());
    }

    @Test void variedKeyNamesAndStructureKind() {
        var carried = List.of(new Locator.Carried("explorerscompass:explorerscompass", "structure",
                "{\"structure\":\"minecraft:village_plains\",\"x\":-64,\"y\":70,\"z\":128}"));
        var d = Locator.decide(Locator.target("structure:minecraft:village_plains"), carried, null);
        assertEquals(Locator.Route.COMPASS, d.route());
        assertEquals(-64, d.x()); assertEquals(70, d.y()); assertEquals(128, d.z());
    }

    @Test void wrongKindOrDifferentTargetFallsBack() {
        var wrongKind = List.of(new Locator.Carried("explorerscompass:explorerscompass", "structure",
                "{structure:\"minecraft:desert\",x:1,z:2}"));
        assertEquals(Locator.Route.FALLBACK_SEARCH,
                Locator.decide(Locator.target("biome:minecraft:desert"), wrongKind, null).route());
        var otherTarget = List.of(new Locator.Carried("naturescompass:naturescompass", "biome",
                "{BiomeID:\"minecraft:jungle\",FoundX:1,FoundZ:2}"));
        assertEquals(Locator.Route.FALLBACK_SEARCH,
                Locator.decide(Locator.target("biome:minecraft:desert"), otherTarget, null).route());
        // Uncalibrated: no target/coords in data.
        var blank = List.of(new Locator.Carried("naturescompass:naturescompass", "biome", "{}"));
        assertEquals(Locator.Route.FALLBACK_SEARCH,
                Locator.decide(Locator.target("biome:minecraft:desert"), blank, null).route());
    }

    @Test void obtainableCompassRoutesObtain() {
        var d = Locator.decide(Locator.target("biome:minecraft:desert"), List.of(),
                "naturescompass:naturescompass");
        assertEquals(Locator.Route.OBTAIN_COMPASS, d.route());
        assertEquals("naturescompass:naturescompass", d.item());
    }

    @Test void shippedCompassPacksDeclareLocators() throws Exception {
        var ad = new AdapterRegistry();
        for (String pack : List.of("naturescompass", "explorerscompass"))
            try (var r = new InputStreamReader(getClass().getResourceAsStream(
                    "/playertwo/adapters/" + pack + ".json"))) { ad.load(r); }
        assertEquals("biome", ad.locatorKind("naturescompass:naturescompass"));
        assertEquals("structure", ad.locatorKind("explorerscompass:explorerscompass"));
    }
}
