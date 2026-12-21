package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.brain.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Standing FE generator blueprints: machine east of the companion, its charcoal generator
 * beside it in the adapter setup's proven geometry, built to stay standing. The build also
 * gathers the fitted extras (charcoal, Ender IO capacitors); the refuel order tops the
 * generator up after. In-game halves: tools/ci/power_scenarios.py.
 */
class PowerBlueprintTest {

    private static Map<String, Goal.Placement> cells(Goal.Build b) {
        Map<String, Goal.Placement> out = new HashMap<>();
        for (Goal.Placement p : b.placements())
            assertNull(out.put(p.x() + "," + p.y() + "," + p.z(), p), b.name() + ": no cell twice");
        assertTrue(b.placements().stream().allMatch(Goal.Placement::exact), b.name());
        return out;
    }

    @Test
    void layoutsCopyTheProvenSetupGeometry() {
        var thermal = cells(Blueprints.thermalGenerator());
        assertEquals("thermal:machine_pulverizer", thermal.get("2,0,0").item());
        assertEquals("thermal:dynamo_stirling", thermal.get("3,0,0").item());
        assertEquals("facing=west", thermal.get("3,0,0").state(), "dynamo outputs through its face, into the machine");

        var enderio = cells(Blueprints.enderioGenerator());
        assertEquals("enderio:sag_mill", enderio.get("2,0,0").item());
        assertEquals("enderio:stirling_generator", enderio.get("3,0,0").item());
        assertEquals("facing=west", enderio.get("3,0,0").state());

        var powah = cells(Blueprints.powahGenerator());
        assertEquals("powah:energizing_orb", powah.get("2,0,0").item());
        assertEquals("powah:energy_cable_starter", powah.get("4,0,0").item(), "cable two east of the orb, as the setup places it");
        assertEquals("powah:furnator_starter", powah.get("5,0,0").item());
        assertEquals("powah:energizing_rod_starter", powah.get("4,1,0").item(), "rod above the cable, in reach of the orb");
        var blazing = cells(Blueprints.powahGenerator("blazing"));
        assertEquals("powah:furnator_blazing", blazing.get("5,0,0").item());
        assertEquals("powah:energizing_rod_blazing", blazing.get("4,1,0").item());
        assertEquals(Blueprints.powahGenerator("niotic"), Blueprints.named("powah_generator_niotic").orElseThrow());
        assertEquals(Map.of("minecraft:charcoal", Blueprints.GENERATOR_CHARCOAL),
                Blueprints.extras(Blueprints.powahGenerator("nitro")), "higher furnators are fuelled at build time too");

        var techreborn = cells(Blueprints.techrebornGenerator());
        assertEquals("techreborn:grinder", techreborn.get("2,0,0").item());
        assertEquals("techreborn:solid_fuel_generator", techreborn.get("3,0,0").item());

        var pitiful = cells(Blueprints.pitifulGenerator());
        assertEquals("industrialforegoing:dissolution_chamber", pitiful.get("2,0,0").item());
        // Three generators at 30 FE/t each: one was arena-disproven against the chamber's
        // draw (60 FE stored in 60 s), three reach 90 FE/t and keep the buffer ahead.
        assertEquals(3, Blueprints.materials(Blueprints.pitifulGenerator())
                .get("industrialforegoing:pitiful_generator"));
        assertEquals("industrialforegoing:pitiful_generator", pitiful.get("3,0,0").item());
        assertEquals("industrialforegoing:pitiful_generator", pitiful.get("1,0,0").item());
        assertEquals("industrialforegoing:pitiful_generator", pitiful.get("2,0,1").item());
    }

    @Test
    void buildsGatherCharcoalAndCapacitorsAsExtras() {
        for (Goal.Build b : List.of(Blueprints.thermalGenerator(), Blueprints.powahGenerator(),
                Blueprints.techrebornGenerator())) {
            assertEquals(Map.of("minecraft:charcoal", Blueprints.GENERATOR_CHARCOAL), Blueprints.extras(b), b.name());
            assertEquals(Blueprints.GENERATOR_CHARCOAL, Blueprints.materials(b).get("minecraft:charcoal"), b.name());
        }
        // Each of the pitiful plant's three generators is fuelled at build time.
        assertEquals(Map.of("minecraft:charcoal", 3 * Blueprints.GENERATOR_CHARCOAL),
                Blueprints.extras(Blueprints.pitifulGenerator()));
        assertEquals(Map.of("minecraft:charcoal", Blueprints.GENERATOR_CHARCOAL, "enderio:basic_capacitor", 2),
                Blueprints.extras(Blueprints.enderioGenerator()), "a capacitor in the mill and one in the generator");
        assertTrue(Blueprints.extras(Blueprints.createPress()).isEmpty(), "no extras on layouts without a generator");
        assertTrue(Blueprints.extras(Blueprints.shelter()).isEmpty());
    }

    @Test
    void generatorOrdersParseAndSurviveSaving() {
        CommandParser parser = new CommandParser(List.of());
        Map<String, String> orders = Map.of(
                "build a thermal generator", "thermal generator",
                "build a thermal power plant", "thermal generator",
                "build a power plant", "thermal generator",
                "build an ender io generator", "ender io generator",
                "build a powah generator", "powah generator",
                "build a furnator", "powah generator",
                "build a techreborn generator", "techreborn generator",
                "build a solid fuel generator", "techreborn generator",
                "build a pitiful generator", "pitiful generator",
                "build an industrial foregoing generator", "pitiful generator");
        orders.forEach((order, name) -> {
            Goal.Build b = assertInstanceOf(Goal.Build.class, parser.parse(order).orElseThrow(), order);
            assertEquals(name, b.name(), order);
            assertEquals(b, GoalCodec.fromJson(GoalCodec.toJson(b)).orElseThrow(), order + " survives saving");
        });
        for (String name : List.of("thermal_generator", "enderio_generator", "powah_generator",
                "techreborn_generator", "industrialforegoing_generator", "power_plant"))
            assertTrue(Blueprints.named(name).isPresent(), name);
        // The refuel loop that feeds a standing plant its charcoal.
        assertEquals(new Goal.Refuel(), parser.parse("refuel the generator").orElseThrow());
    }
}
