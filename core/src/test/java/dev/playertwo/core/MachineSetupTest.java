package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.Planner;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Machine setups built through the build goal (Create press/saw/mixer/compactor/crusher, AE2
 * inscriber/charger/ME network, Mekanism machines): layouts are exact and oriented, orders parse,
 * and an Obtain blocked only by a missing station builds the setup first, then uses it.
 */
class MachineSetupTest {

    private static Map<String, Goal.Placement> cells(Goal.Build b) {
        Map<String, Goal.Placement> out = new HashMap<>();
        for (Goal.Placement p : b.placements())
            assertNull(out.put(p.x() + "," + p.y() + "," + p.z(), p), b.name() + ": no cell twice");
        return out;
    }

    @Test
    void createLayoutsAreOrientedAndDriven() {
        var press = cells(Blueprints.createPress());
        assertEquals("create:depot", press.get("2,0,0").item());
        assertEquals("create:mechanical_press", press.get("2,2,0").item(), "press two above the depot, one block of air between");
        assertEquals("axis=z", press.get("2,2,-1").state());
        assertEquals(Blueprints.ROTATION_SOURCE, press.get("2,2,-2").item());

        var saw = cells(Blueprints.createSaw());
        assertEquals("facing=up,axis_along_first=true,flipped=false", saw.get("2,0,0").state(), "blade up cuts; sideways it would chop blocks");
        assertEquals("create:shaft", saw.get("3,0,0").item(), "shaft into the side the blade axis points at");

        var mixer = cells(Blueprints.createMixer());
        assertEquals("create:basin", mixer.get("2,0,0").item());
        assertEquals("create:mechanical_mixer", mixer.get("2,2,0").item());
        assertEquals("create:cogwheel", mixer.get("2,2,-1").item(), "the mixer meshes like a cogwheel; it has no shaft socket");
        assertEquals("create:large_cogwheel", mixer.get("3,2,-2").item(), "large cog diagonally beside the drive cog gears the mixer up");
        assertEquals("axis=y", mixer.get("3,2,-2").state());
        assertEquals("create:gearbox", mixer.get("3,4,-2").item());
        assertEquals("axis=x", mixer.get("3,4,-2").state(), "a gearbox outputs on faces off its axis: axis=x turns the north line down");

        var compactor = cells(Blueprints.createCompactor());
        assertEquals("create:basin", compactor.get("2,0,0").item());
        assertEquals("create:mechanical_press", compactor.get("2,2,0").item());

        var crusher = cells(Blueprints.createCrusher());
        assertEquals("create:crushing_wheel", crusher.get("2,0,0").item());
        assertEquals("create:crushing_wheel", crusher.get("4,0,0").item(), "one empty block between the wheels");
        assertNull(crusher.get("3,0,0"), "the gap items are dropped into stays empty");
        assertEquals("axis=z", crusher.get("2,0,0").state());
        assertEquals(4, Blueprints.materials(Blueprints.createCrusher()).get("create:gearbox"));
        assertEquals(2, Blueprints.materials(Blueprints.createCrusher()).get("create:cogwheel"),
                "one cogwheel mesh on the left reverses it against the right wheel");
        assertEquals("axis=z", crusher.get("3,1,-4").state(), "middle gearbox fed from above");
        assertEquals("axis=y", crusher.get("2,1,-4").state());
        assertEquals("axis=z", crusher.get("4,1,-4").state());
        assertEquals("axis=x", crusher.get("4,0,-4").state());

        for (Goal.Build b : List.of(Blueprints.createPress(), Blueprints.createSaw(), Blueprints.createMixer(),
                Blueprints.createCompactor(), Blueprints.createCrusher())) {
            assertTrue(b.placements().stream().allMatch(Goal.Placement::exact), b.name());
            assertEquals(1, Blueprints.materials(b).get(Blueprints.ROTATION_SOURCE), b.name());
        }
        assertEquals(List.of("create:creative_motor", "create:water_wheel"),
                Blueprints.GROUPS.get(Blueprints.ROTATION_SOURCE).get(0),
                "a carried creative motor wins; otherwise a water wheel is gathered");
    }

    @Test
    void ae2AndMekanismLayoutsCarryTheirPower() {
        var inscriber = cells(Blueprints.ae2Inscriber());
        assertEquals("ae2:inscriber", inscriber.get("2,0,0").item());
        assertEquals(Blueprints.AE2_POWER, inscriber.get("3,0,0").item());

        var network = cells(Blueprints.ae2Network());
        assertEquals("ae2:interface", network.get("2,0,0").item());
        assertEquals("ae2:drive", network.get("3,0,0").item());
        assertEquals(Blueprints.AE2_POWER, network.get("2,0,-1").item());

        for (String machine : Blueprints.MEKANISM_MACHINES) {
            Goal.Build b = Blueprints.mekanismMachine(machine).orElseThrow();
            var c = cells(b);
            assertEquals("mekanism:" + machine, c.get("2,0,0").item());
            assertEquals("facing=north", c.get("2,0,0").state(), "front north, power face south");
            assertEquals("mekanism:basic_universal_cable", c.get("2,0,1").item());
            assertEquals(Blueprints.MEKANISM_POWER, c.get("2,0,2").item());
            assertEquals("facing=north", c.get("2,0,2").state());
        }
        assertTrue(Blueprints.mekanismMachine("fusion_reactor").isEmpty());
    }

    @Test
    void recipeTypesMapToTheirSetup() {
        assertEquals("create press", Blueprints.forRecipe("create:pressing").orElseThrow().name());
        assertEquals("create saw", Blueprints.forRecipe("create:cutting").orElseThrow().name());
        assertEquals("create mixer", Blueprints.forRecipe("create:mixing").orElseThrow().name());
        assertEquals("create compactor", Blueprints.forRecipe("create:compacting").orElseThrow().name(),
                "basin recipes split: compacting wants the press over the basin, not the mixer");
        assertEquals("create crushing wheels", Blueprints.forRecipe("create:crushing").orElseThrow().name());
        assertEquals("ae2 inscriber", Blueprints.forRecipe("ae2:inscriber").orElseThrow().name());
        assertEquals("mekanism enrichment chamber", Blueprints.forRecipe("mekanism:enriching").orElseThrow().name());
        assertEquals("mekanism metallurgic infuser", Blueprints.forRecipe("mekanism:metallurgic_infusing").orElseThrow().name());
        assertTrue(Blueprints.forRecipe("botania:mana_infusion").isEmpty(), "no layout, no auto-build");
    }

    @Test
    void machineOrdersParseAndSurviveSaving() {
        var parser = new CommandParser(List.of("minecraft:iron_ingot"));
        assertEquals(Blueprints.createPress(), parser.parse("build a create press").orElseThrow());
        assertEquals(Blueprints.createSaw(), parser.parse("build a mechanical saw").orElseThrow());
        assertEquals(Blueprints.createMixer(), parser.parse("put up a create mixer setup").orElseThrow());
        assertEquals(Blueprints.createCompactor(), parser.parse("build a create compactor").orElseThrow());
        assertEquals(Blueprints.createCrusher(), parser.parse("build create crushing wheels").orElseThrow());
        assertEquals(Blueprints.ae2Inscriber(), parser.parse("build an ae2 inscriber").orElseThrow());
        assertEquals(Blueprints.ae2Network(), parser.parse("build an me network").orElseThrow());
        assertEquals(Blueprints.mekanismMachine("enrichment_chamber").orElseThrow(),
                parser.parse("build a mekanism enrichment chamber").orElseThrow());
        assertEquals(Blueprints.mekanismMachine("precision_sawmill").orElseThrow(),
                parser.parse("build a mekanism precision sawmill").orElseThrow());
        assertTrue(parser.parse("build a mekanism fusion reactor").isEmpty());
        // Orientation survives the codec; old saves without state still load.
        assertEquals(Blueprints.createCrusher(), GoalCodec.fromJson(GoalCodec.toJson(Blueprints.createCrusher())).orElseThrow());
        assertEquals(Blueprints.named("mekanism_crusher").orElseThrow(), Blueprints.mekanismMachine("crusher").orElseThrow());
    }

    /** A body whose standing stations are whatever build cells it has placed. */
    static class Fake extends BuildTest.Fake {
        @Override public Set<String> nearbyStations() {
            return placed.contains("2,0,0") ? Set.of("create:depot") : Set.of();
        }
    }

    private Companion companion(Fake f, Knowledge k, AdapterRegistry ad) {
        var c = new Companion(f, new Planner(k, ad));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        return c;
    }

    @Test
    void obtainBuildsTheMissingPressThenUsesIt() throws IOException {
        AdapterRegistry ad = new AdapterRegistry();
        for (String pack : List.of("minecraft", "create"))
            try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/" + pack + ".json"))) { ad.load(r); }
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("create:pressing/iron_sheet", "create:pressing",
                List.of(Ingredient.of(1, "minecraft:iron_ingot")), "create:iron_sheet", 1));
        Fake f = new Fake();
        f.inv.putAll(Map.of("create:depot", 1, "create:mechanical_press", 1, "create:shaft", 1,
                "create:creative_motor", 1, "minecraft:iron_ingot", 1));
        Companion c = companion(f, k, ad);
        c.setGoal(new Goal.Obtain("create:iron_sheet", 1));
        for (int i = 0; i < 200 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertEquals(1, f.inv.getOrDefault("create:iron_sheet", 0), f.said.toString());
        assertEquals(List.of("Built the create press.", "Got 1 create:iron_sheet."), f.said);
        assertEquals(4, f.placed.size());
    }

    @Test
    void noAutoBuildWhenStationStandsOrInputIsMissing() throws IOException {
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/create.json"))) { ad.load(r); }
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("create:pressing/iron_sheet", "create:pressing",
                List.of(Ingredient.of(1, "minecraft:iron_ingot")), "create:iron_sheet", 1));
        Planner planner = new Planner(k, ad);
        Map<String, Integer> inv = Map.of("minecraft:iron_ingot", 1);
        assertEquals("create press", planner.buildableStation("create:iron_sheet", inv, Set.of(), Map.of(), Map.of()).orElseThrow().name());
        assertTrue(planner.buildableStation("create:iron_sheet", inv, Set.of("create:depot"), Map.of(), Map.of()).isEmpty(),
                "standing already: nothing to build");
        assertTrue(planner.buildableStation("create:iron_sheet", Map.of(), Set.of(), Map.of(), Map.of()).isEmpty(),
                "the input is missing too, so the station is not the only blocker");
    }
}
