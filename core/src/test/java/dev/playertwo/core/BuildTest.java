package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.Plan;
import dev.playertwo.core.plan.Planner;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

class BuildTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) { ad.load(r); }
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        k.addSource("minecraft:cobblestone", new Source(Source.Kind.BLOCK, "minecraft:stone", 1, 1));
        k.addSource("minecraft:dirt", new Source(Source.Kind.BLOCK, "minecraft:dirt", 1, 1));
        k.addSource("minecraft:obsidian", new Source(Source.Kind.BLOCK, "minecraft:obsidian", 1, 5));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("chest", "minecraft:crafting", List.of(Ingredient.of(8, "minecraft:oak_planks", "minecraft:cobblestone")), "minecraft:chest", 1));
    }

    /** A body that places one cell per tick out of its inventory, and remembers what's standing. */
    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        final List<String> said = new ArrayList<>();
        final Set<String> placed = new HashSet<>();
        final Set<String> ungatherable = new HashSet<>();
        int gathers, began, buildFailuresLeft;
        final List<String> gatheredItems = new ArrayList<>();
        boolean formed;
        String problem = "";
        public Map<String, Integer> inventory() { return inv; }
        public Status gather(String item, int n, Source s) {
            gathers++; gatheredItems.add(item);
            if (ungatherable.contains(item)) { problem = "there's no " + item + " here"; return Status.FAILED; }
            inv.merge(item, n, Integer::sum); return Status.SUCCESS;
        }
        public Status craft(Recipe r, int runs, RecipeSupport s) {
            for (var in : r.inputs()) inv.merge(in.alternatives().get(0), -in.count() * runs, Integer::sum);
            inv.merge(r.output(), r.outputCount() * runs, Integer::sum); return Status.SUCCESS;
        }
        public Status followOwner(double d) { return Status.RUNNING; }
        public Status stay() { return Status.RUNNING; }
        public void say(String m) { said.add(m); }
        public String problem() { return problem; }
        public void beginBuild(Goal.Build b) { began++; }
        public Map<String, Integer> remainingBuild(Goal.Build b) {
            if (formed) return Map.of();
            Map<String, Integer> out = new TreeMap<>();
            for (Goal.Placement p : b.placements())
                if (!placed.contains(p.x() + "," + p.y() + "," + p.z())) out.merge(p.item(), 1, Integer::sum);
            return out;
        }
        public Status build(Goal.Build b) {
            if (buildFailuresLeft > 0) { buildFailuresLeft--; problem = "I got stuck building the " + b.name(); return Status.FAILED; }
            for (Goal.Placement p : b.placements()) {
                String cell = p.x() + "," + p.y() + "," + p.z();
                if (placed.contains(cell)) continue;
                if (inv.getOrDefault(p.item(), 0) <= 0) { problem = "I need " + p.item(); return Status.FAILED; }
                inv.merge(p.item(), -1, Integer::sum);
                placed.add(cell);
                if (placed.size() < b.placements().size()) return Status.RUNNING;
                if (b.finish() == null) return Status.SUCCESS;
                if (inv.getOrDefault(b.finish().tool(), 0) == 0) { problem = "I need " + b.finish().tool(); return Status.FAILED; }
                formed = true;
                return Status.SUCCESS;
            }
            return Status.SUCCESS;
        }
    }

    Companion companion(Fake f) {
        var c = new Companion(f, new Planner(k, ad));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        return c;
    }

    void run(Companion c) { for (int i = 0; i < 500 && c.goal() instanceof Goal.Build; i++) c.tick(); }

    @Test
    void shelterIsAHutWithADoorwayAndARoof() {
        Goal.Build shelter = Blueprints.shelter();
        assertEquals(82, shelter.placements().size());
        assertEquals(Map.of(Blueprints.SHELTER_BLOCK, 80, "minecraft:chest", 1, Blueprints.BED, 1), Blueprints.materials(shelter));
        var cells = new HashSet<String>();
        shelter.placements().forEach(p -> cells.add(p.x() + "," + p.y() + "," + p.z()));
        assertEquals(82, cells.size(), "no cell twice");
        assertFalse(cells.contains("0,0,2") || cells.contains("0,1,2"), "doorway in the south wall");
        assertTrue(cells.contains("0,2,2") && cells.contains("0,2,0"), "roof over doorway and middle");
        assertFalse(cells.contains("0,0,0") || cells.contains("0,1,0"), "interior is hollow");
        assertTrue(cells.contains("0,-1,0") && cells.contains("-2,-1,-2"), "floor layer levels the site");
        assertTrue(shelter.placements().stream().anyMatch(pl -> pl.exact() && pl.optional() && pl.item().equals("minecraft:chest")
                && pl.x() == -1 && pl.y() == 0 && pl.z() == -1), "an optional chest in the corner, crafted and placed");
        assertTrue(shelter.placements().stream().anyMatch(pl -> pl.exact() && pl.optional() && pl.item().equals(Blueprints.BED)
                && pl.x() == 1 && pl.y() == 0 && pl.z() == -1), "an optional bed in the other corner, crafted, placed and slept in for respawn");
        assertTrue(shelter.finite());
    }

    @Test
    void portalIsTheMinimalExactFrame() {
        Goal.Build portal = Blueprints.portal();
        assertEquals(10, portal.placements().size());
        assertEquals(Map.of("minecraft:obsidian", 10), Blueprints.materials(portal));
        assertTrue(portal.placements().stream().allMatch(p -> p.exact() && p.z() == 0));
        var cells = new HashSet<String>();
        portal.placements().forEach(p -> cells.add(p.x() + "," + p.y()));
        // two-wide, three-tall interior; corners omitted; bottom row sunk into the ground
        for (String interior : List.of("0,0", "1,0", "0,1", "1,1", "0,2", "1,2")) assertFalse(cells.contains(interior));
        for (String frame : List.of("-1,0", "2,0", "-1,2", "2,2", "0,3", "1,3", "0,-1", "1,-1")) assertTrue(cells.contains(frame), frame);
    }

    @Test
    void buildOrdersAreUnderstoodAndSurviveSaving() {
        var parser = new CommandParser(List.of("minecraft:oak_planks"));
        assertEquals(Blueprints.shelter(), parser.parse("build a shelter").orElseThrow());
        assertEquals(Blueprints.shelter(), parser.parse("make me a house here").orElseThrow());
        assertEquals(Blueprints.portal(), parser.parse("build a nether portal").orElseThrow());
        assertEquals(Blueprints.portal(), parser.parse("put up a portal frame").orElseThrow());
        assertEquals(Blueprints.portal(), GoalCodec.fromJson(GoalCodec.toJson(Blueprints.portal())).orElseThrow());
        assertEquals(Blueprints.shelter(), GoalCodec.fromJson(GoalCodec.toJson(Blueprints.shelter())).orElseThrow());
    }

    @Test
    void gathersMaterialsThroughThePlannerThenPlacesThem() {
        Fake f = new Fake();
        Companion c = companion(f);
        c.setGoal(Blueprints.shelter());
        run(c);
        assertInstanceOf(Goal.Follow.class, c.goal());
        assertEquals(81, f.placed.size());
        assertEquals(1, f.began);
        assertTrue(f.gathers > 0, "logs were gathered for planks");
        assertEquals(0, f.inv.getOrDefault("minecraft:oak_planks", 0), "22 logs make 88 planks: 80 placed, 8 into the chest");
        assertEquals(List.of("Built the shelter."), f.said);
    }

    @Test
    void fallsThroughToTheNextMaterialWhenTheFirstCannotBeGot() {
        Fake f = new Fake();
        f.ungatherable.add("minecraft:oak_log"); // no oak here, whatever the plan hoped
        Companion c = companion(f);
        c.setGoal(Blueprints.shelter());
        run(c);
        assertInstanceOf(Goal.Follow.class, c.goal());
        assertEquals(81, f.placed.size());
        assertEquals(0, f.inv.getOrDefault("minecraft:cobblestone", 0), "built of cobblestone instead");
        assertEquals(List.of("Built the shelter."), f.said);
    }

    @Test
    void shelterWithoutAnyWoodStillBuildsWithoutItsChest() {
        Fake f = new Fake();
        f.ungatherable.add("minecraft:oak_log");
        f.ungatherable.add("minecraft:cobblestone");
        Companion c = companion(f);
        c.setGoal(Blueprints.shelter());
        run(c);
        assertInstanceOf(Goal.Follow.class, c.goal());
        assertEquals(80, f.placed.size(), "dirt hut, no chest");
        assertEquals(List.of("Built the shelter."), f.said);
    }

    @Test
    void aMissingSpeciesIsRuledOutInAllItsForms() {
        k.addSource("minecraft:oak_wood", new Source(Source.Kind.BLOCK, "minecraft:oak_wood", 1, 1));
        k.addSource("minecraft:birch_log", new Source(Source.Kind.BLOCK, "minecraft:birch_log", 1, 10)); // oak looks cheaper, so it is tried first
        k.addRecipe(new Recipe("charcoal", "minecraft:smelting",
                List.of(Ingredient.of(1, "minecraft:oak_log", "minecraft:oak_wood", "minecraft:birch_log")),
                "minecraft:charcoal", 1));
        Fake f = new Fake();
        f.inv.put("minecraft:furnace", 1); // smelting station already in hand
        f.inv.put("minecraft:coal", 1); // and its fuel, so the plan is ingredient-only
        f.ungatherable.add("minecraft:oak_log");
        f.ungatherable.add("minecraft:oak_wood");
        Companion c = companion(f);
        c.setGoal(new Goal.Obtain("minecraft:charcoal", 1));
        for (int i = 0; i < 50 && c.goal() instanceof Goal.Obtain; i++) c.tick();
        assertEquals(1, f.inv.getOrDefault("minecraft:charcoal", 0), "birch charcoal, without trying every oak form");
        // Evidence, not a count guess: charcoal also gathers fuel, so total gathers vary.
        // The rule under test is that no other oak form is tried after oak_log fails.
        assertFalse(f.gatheredItems.contains("minecraft:oak_wood"),
                "oak ruled out in all its forms after one failure; gathered=" + f.gatheredItems);
        assertTrue(f.gatheredItems.contains("minecraft:birch_log"), "birch used instead; gathered=" + f.gatheredItems);
    }

    @Test
    void excludedSourcesAreRetriedNotTerminal() {
        Fake f = new Fake();
        f.ungatherable.add("minecraft:oak_log");
        Companion c = companion(f);
        c.setGoal(new Goal.Obtain("minecraft:oak_log", 1));
        c.tick(); // gather fails: the only source is excluded
        c.tick(); // plan infeasible only through the exclusion: clear and retry, not terminal
        f.ungatherable.clear(); // the companion has moved on; oak is reachable now
        for (int i = 0; i < 10 && c.goal() instanceof Goal.Obtain; i++) c.tick();
        assertEquals(1, f.inv.getOrDefault("minecraft:oak_log", 0));
    }

    @Test
    void exactMaterialHasNoSubstitute() {
        Fake f = new Fake();
        f.ungatherable.add("minecraft:obsidian");
        Companion c = companion(f);
        c.setGoal(Blueprints.portal());
        run(c);
        assertInstanceOf(Goal.Follow.class, c.goal());
        assertTrue(f.placed.isEmpty());
        assertTrue(f.said.get(0).contains("couldn't build the portal frame"), f.said.toString());
        assertTrue(c.problem().contains("obsidian"), c.problem());
    }

    @Test
    void aWedgedPlacementAttemptIsRetriedNotTerminal() {
        Fake f = new Fake();
        f.buildFailuresLeft = 2; // watchdog abort carried over from gathering, then a wedged cell
        Companion c = companion(f);
        c.setGoal(Blueprints.shelter());
        run(c);
        assertEquals(81, f.placed.size());
        assertEquals(List.of("Built the shelter."), f.said);
    }

    @Test
    void cellsAlreadyStandingAreNotGatheredFor() {
        Fake f = new Fake();
        var placements = Blueprints.shelter().placements();
        placements.stream().limit(placements.size() - 5)
                .forEach(p -> f.placed.add(p.x() + "," + p.y() + "," + p.z()));
        f.inv.put("minecraft:oak_planks", 4);
        f.inv.put("minecraft:chest", 1);
        Companion c = companion(f);
        c.setGoal(Blueprints.shelter());
        run(c);
        assertEquals(81, f.placed.size());
        assertEquals(0, f.gathers, "what was standing and carried was enough");
        assertEquals(List.of("Built the shelter."), f.said);
    }

    @Test
    void smelteryIsTheSmallestWorkingOne() {
        Goal.Build smeltery = Blueprints.smeltery();
        assertEquals(9, smeltery.placements().size());
        assertEquals(Map.of("tconstruct:seared_basin", 1, "tconstruct:seared_bricks", 1, "tconstruct:seared_drain", 2,
                "tconstruct:seared_faucet", 2, "tconstruct:seared_fuel_tank", 1, "tconstruct:seared_table", 1,
                "tconstruct:smeltery_controller", 1), Blueprints.materials(smeltery));
        assertTrue(smeltery.placements().stream().allMatch(Goal.Placement::exact));
        assertNull(smeltery.finish(), "a smeltery forms itself once complete");
        var byCell = new HashMap<String, Goal.Placement>();
        smeltery.placements().forEach(pl -> byCell.put(pl.x() + "," + pl.y() + "," + pl.z(), pl));
        assertEquals(9, byCell.size(), "no cell twice");
        assertFalse(byCell.containsKey("0,1,-4"), "the interior stays hollow");
        assertEquals("north", byCell.get("0,1,-5").facing(), "controller faces out");
        assertEquals("east", byCell.get("1,1,-4").facing(), "east drain faces out");
        assertEquals("south", byCell.get("0,1,-3").facing(), "south drain faces the companion");
        assertEquals("tconstruct:seared_table", byCell.get("2,0,-4").item(), "table under the east faucet");
        assertEquals("tconstruct:seared_basin", byCell.get("0,0,-2").item(), "basin under the south faucet");
    }

    @Test
    void foundryIsTheSmelteryLayoutInScorchedBlocks() {
        Goal.Build foundry = Blueprints.foundry();
        assertEquals(21, foundry.placements().size(), "a foundry must include its corners and edges");
        assertEquals(Map.of("tconstruct:scorched_basin", 1, "tconstruct:scorched_bricks", 13, "tconstruct:scorched_drain", 2,
                "tconstruct:scorched_faucet", 2, "tconstruct:scorched_fuel_tank", 1, "tconstruct:scorched_table", 1,
                "tconstruct:foundry_controller", 1), Blueprints.materials(foundry));
        assertTrue(foundry.placements().stream().allMatch(Goal.Placement::exact));
        assertNull(foundry.finish(), "a foundry forms itself once complete");
        var cells = new HashSet<String>();
        foundry.placements().forEach(pl -> cells.add(pl.x() + "," + pl.y() + "," + pl.z()));
        assertEquals(21, cells.size(), "no cell twice");
        assertFalse(cells.contains("0,1,-4"), "the interior stays hollow");
        for (String corner : List.of("-1,1,-5", "1,1,-5", "-1,1,-3", "1,1,-3"))
            assertTrue(cells.contains(corner), "foundry corner " + corner);
    }

    @Test
    void melterAndAlloyerCastTheFirstControllers() {
        // Seared melter on its heater: no controller anywhere in the layout, charcoal
        // gathered with the blocks and fitted into the heater as it completes.
        Goal.Build melter = Blueprints.melter();
        assertEquals(6, melter.placements().size());
        assertEquals(Map.of("tconstruct:seared_basin", 1, "tconstruct:seared_faucet", 2,
                "tconstruct:seared_heater", 1, "tconstruct:seared_melter", 1, "tconstruct:seared_table", 1,
                "minecraft:charcoal", 4), Blueprints.materials(melter));
        var melterCells = new HashMap<String, Goal.Placement>();
        melter.placements().forEach(pl -> melterCells.put(pl.x() + "," + pl.y() + "," + pl.z(), pl));
        assertEquals("tconstruct:seared_heater", melterCells.get("0,0,-4").item(), "heater under the melter");
        assertEquals("tconstruct:seared_melter", melterCells.get("0,1,-4").item());
        assertEquals("tconstruct:seared_basin", melterCells.get("0,0,-3").item(), "basin under the south faucet");
        assertEquals("tconstruct:seared_table", melterCells.get("1,0,-4").item(), "table under the east faucet");
        assertEquals("facing=east", melterCells.get("1,1,-4").state(), "east faucet faces away from the melter");
        assertEquals("facing=south", melterCells.get("0,1,-3").state(), "south faucet faces away from the melter");
        // Scorched alloyer on a lava tank, ingredient tanks west and north, basin east.
        Goal.Build alloyer = Blueprints.alloyer();
        assertEquals(8, alloyer.placements().size());
        assertEquals(Map.of("tconstruct:scorched_alloyer", 1, "tconstruct:scorched_basin", 1,
                "tconstruct:scorched_faucet", 2, "tconstruct:scorched_fuel_tank", 3,
                "tconstruct:scorched_table", 1, "minecraft:lava_bucket", 1), Blueprints.materials(alloyer));
        var alloyerCells = new HashMap<String, Goal.Placement>();
        alloyer.placements().forEach(pl -> alloyerCells.put(pl.x() + "," + pl.y() + "," + pl.z(), pl));
        assertEquals("tconstruct:scorched_fuel_tank", alloyerCells.get("0,0,-4").item(), "heat tank under the alloyer");
        assertEquals("tconstruct:scorched_alloyer", alloyerCells.get("0,1,-4").item());
        assertEquals("tconstruct:scorched_basin", alloyerCells.get("1,0,-4").item(), "basin under the east faucet");
        assertEquals("facing=east", alloyerCells.get("1,1,-4").state(), "east faucet faces away from the alloyer");
        assertEquals("facing=south", alloyerCells.get("0,1,-3").state(), "south faucet faces away from the alloyer");
        for (var build : List.of(melter, alloyer)) {
            assertTrue(build.placements().stream().allMatch(Goal.Placement::exact), build.name());
            assertNull(build.finish(), build.name() + " forms itself once complete");
            assertEquals(build, GoalCodec.fromJson(GoalCodec.toJson(build)).orElseThrow(), build.name());
        }
        var parser = new CommandParser(List.of());
        assertEquals(melter, parser.parse("build a seared melter").orElseThrow());
        assertEquals(alloyer, parser.parse("build a scorched alloyer").orElseThrow());
        assertEquals(melter, Blueprints.named("melter").orElseThrow());
        assertEquals(alloyer, Blueprints.named("alloyer").orElseThrow());
    }

    @Test
    void ieCubesAre27BricksHammeredOnTheFrontCentre() {
        for (var build : List.of(Blueprints.cokeOven(), Blueprints.blastFurnace())) {
            assertEquals(27, build.placements().size(), build.name());
            assertEquals(1, Blueprints.materials(build).size(), build.name());
            assertEquals(27, Blueprints.materials(build).values().iterator().next(), build.name());
            assertTrue(build.placements().stream().allMatch(Goal.Placement::exact), build.name());
            var cells = new HashSet<String>();
            build.placements().forEach(pl -> cells.add(pl.x() + "," + pl.y() + "," + pl.z()));
            assertEquals(27, cells.size(), build.name() + ": solid 3x3x3, no cell twice");
            assertEquals("immersiveengineering:hammer", build.finish().tool(), build.name());
            assertEquals("south", build.finish().face(), build.name());
            assertTrue(cells.contains(build.finish().x() + "," + build.finish().y() + "," + build.finish().z()),
                    build.name() + ": the hammered cell is part of the cube");
        }
        assertEquals(Map.of("immersiveengineering:cokebrick", 27), Blueprints.materials(Blueprints.cokeOven()));
        assertEquals("immersiveengineering:coke_oven", Blueprints.cokeOven().finish().formed());
        assertEquals(Map.of("immersiveengineering:blastbrick", 27), Blueprints.materials(Blueprints.blastFurnace()));
        assertEquals("immersiveengineering:blast_furnace", Blueprints.blastFurnace().finish().formed());
        // Improved: the reinforced cube plus the hopper on top of its centre block.
        var improved = Blueprints.improvedBlastFurnace();
        assertEquals(32, improved.placements().size());
        assertEquals(Map.of("immersiveengineering:blastbrick_reinforced", 27, "minecraft:hopper", 1,
                        "immersiveengineering:blastfurnace_preheater", 2, "thermal:dynamo_stirling", 2,
                        "minecraft:charcoal", 2 * Blueprints.GENERATOR_CHARCOAL),
                Blueprints.materials(improved));
        assertTrue(improved.placements().stream().anyMatch(pl -> pl.x() == 2 && pl.y() == 1 && pl.z() == -3
                && pl.item().equals("immersiveengineering:blastfurnace_preheater")), "preheater on the east face");
        assertTrue(improved.placements().stream().anyMatch(pl -> pl.x() == -2 && pl.y() == 2 && pl.z() == -3
                && pl.item().equals("thermal:dynamo_stirling") && "facing=down".equals(pl.state())),
                "dynamo on top of the west preheater, output down into its power face");
        assertTrue(improved.placements().stream().anyMatch(pl -> pl.x() == 0 && pl.y() == 3 && pl.z() == -3
                && pl.item().equals("minecraft:hopper")), "hopper on top of the centre block");
        assertEquals("immersiveengineering:advanced_blast_furnace", improved.finish().formed());
        // Alloy kiln: a 2x2x2 of kiln bricks, hammered on the front face's top block.
        var kiln = Blueprints.alloyKiln();
        assertEquals(8, kiln.placements().size());
        assertEquals(Map.of("immersiveengineering:alloybrick", 8), Blueprints.materials(kiln));
        assertEquals("immersiveengineering:alloy_smelter", kiln.finish().formed());
        assertEquals("alloy kiln", Blueprints.forStation("immersiveengineering:alloy_smelter").orElseThrow().name(),
                "a plan may raise the kiln, like the coke oven");
    }

    @Test
    void multiblockOrdersAreUnderstoodAndSurviveSaving() {
        var parser = new CommandParser(List.of());
        assertEquals(Blueprints.smeltery(), parser.parse("build a smeltery").orElseThrow());
        assertEquals(Blueprints.foundry(), parser.parse("build a foundry").orElseThrow());
        assertEquals(Blueprints.cokeOven(), parser.parse("build a coke oven").orElseThrow());
        assertEquals(Blueprints.blastFurnace(), parser.parse("put up a crude blast furnace here").orElseThrow());
        assertEquals(Blueprints.improvedBlastFurnace(), parser.parse("build an improved blast furnace").orElseThrow());
        assertEquals(Blueprints.alloyKiln(), parser.parse("build an alloy kiln here").orElseThrow());
        for (var build : List.of(Blueprints.smeltery(), Blueprints.foundry(), Blueprints.cokeOven(), Blueprints.blastFurnace(),
                Blueprints.improvedBlastFurnace(), Blueprints.alloyKiln()))
            assertEquals(build, GoalCodec.fromJson(GoalCodec.toJson(build)).orElseThrow(), build.name());
        assertEquals(Blueprints.smeltery(), Blueprints.named("smeltery").orElseThrow());
        assertEquals(Blueprints.foundry(), Blueprints.named("foundry").orElseThrow());
        assertEquals(Blueprints.cokeOven(), Blueprints.named("coke oven").orElseThrow());
        assertEquals(Blueprints.improvedBlastFurnace(), Blueprints.named("improved blast furnace").orElseThrow());
        assertEquals(Blueprints.alloyKiln(), Blueprints.named("alloy kiln").orElseThrow());
    }

    @Test
    void buildsACokeOvenFromCarriedBricksGatheringTheHammer() {
        k.addSource("immersiveengineering:hammer", new Source(Source.Kind.BLOCK, "immersiveengineering:hammer", 1, 1));
        Fake f = new Fake();
        f.inv.put("immersiveengineering:cokebrick", 27);
        Companion c = companion(f);
        c.setGoal(Blueprints.cokeOven());
        run(c);
        assertInstanceOf(Goal.Follow.class, c.goal());
        assertEquals(27, f.placed.size());
        assertTrue(f.formed, "hammered into a coke oven, not left as a cube of bricks");
        assertEquals(1, f.inv.getOrDefault("immersiveengineering:hammer", 0), "the hammer is kept");
        assertEquals(0, f.inv.getOrDefault("immersiveengineering:cokebrick", 0));
        assertEquals(List.of("Built the coke oven."), f.said);
    }

    @Test
    void plannerBuildsTheCokeOvenACoalCokeRouteNeeds() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/immersiveengineering.json"))) { ad.load(r); }
        k.addSource("minecraft:coal", new Source(Source.Kind.BLOCK, "minecraft:coal_ore", 1, 1));
        k.addRecipe(new Recipe("coke", "immersiveengineering:coke_oven",
                List.of(Ingredient.of(1, "minecraft:coal")), "immersiveengineering:coal_coke", 1));
        var planner = new Planner(k, ad);
        // No oven standing and no bricks: the route is refused, not planned around a phantom.
        assertFalse(planner.plan("immersiveengineering:coal_coke", 1, Map.of("minecraft:coal", 1)).feasible());
        // Bricks and hammer carried: building the oven is a step of the plan, before the run.
        Plan p = planner.plan("immersiveengineering:coal_coke", 1,
                Map.of("minecraft:coal", 1, "immersiveengineering:cokebrick", 27, "immersiveengineering:hammer", 1));
        assertTrue(p.feasible(), p.toString());
        int buildAt = -1, craftAt = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Build b) {
                buildAt = i;
                assertEquals(Blueprints.cokeOven(), b.build());
            }
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Craft) craftAt = i;
        }
        assertTrue(buildAt >= 0 && craftAt > buildAt, "oven built before coal goes in: " + p.steps());
        // An oven already standing is used, not rebuilt.
        Plan standing = planner.plan("immersiveengineering:coal_coke", 1, Map.of("minecraft:coal", 1),
                Set.of("immersiveengineering:coke_oven"));
        assertTrue(standing.feasible());
        assertTrue(standing.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build));
        assertTrue(standing.cost() < p.cost(), "building once is dearer than using what stands");
    }

    @Test
    void moddedStructureLayoutsAreExact() {
        // Terra plate: livingrock centre/corners and lapis edges one down, plate on top.
        assertEquals(Map.of("botania:livingrock", 5, "minecraft:lapis_block", 4, "botania:terra_plate", 1),
                Blueprints.materials(Blueprints.terraPlate()));
        assertTrue(Blueprints.terraPlate().placements().stream().allMatch(Goal.Placement::exact));
        // Alfheim: 8 livingwood + 3 glimmering frame, core, two pylons on pools.
        assertEquals(Map.of("botania:livingwood_log", 8, "botania:glimmering_livingwood_log", 3,
                        "botania:alfheim_portal", 1, "botania:natura_pylon", 2, "botania:mana_pool", 2),
                Blueprints.materials(Blueprints.alfheimPortal()));
        var alf = new HashSet<String>();
        Blueprints.alfheimPortal().placements().forEach(pl -> alf.add(pl.x() + "," + pl.y() + "," + pl.z() + "=" + pl.item()));
        assertTrue(alf.contains("0,4,0=botania:glimmering_livingwood_log"), alf.toString());
        assertTrue(alf.contains("-2,2,0=botania:glimmering_livingwood_log") && alf.contains("2,1,0=botania:livingwood_log"));
        assertTrue(alf.contains("-4,1,0=botania:natura_pylon") && alf.contains("4,0,0=botania:mana_pool"));
        assertFalse(alf.stream().anyMatch(c -> c.startsWith("0,1,0") || c.startsWith("0,2,0") || c.startsWith("0,3,0")),
                "portal interior stays open");
        // Runic altar: pool east of spreader east of altar, burst line west into the altar.
        assertEquals(Map.of("botania:mana_pool", 1, "botania:mana_spreader", 1, "botania:runic_altar", 1),
                Blueprints.materials(Blueprints.runicAltar()));
        // Ars: apparatus on its core with eight pedestals and a jar; chamber ringed by eight
        // pedestals it can actually see (touching blocks only), jar two south.
        assertEquals(Map.of("ars_nouveau:arcane_core", 1, "ars_nouveau:enchanting_apparatus", 1,
                        "ars_nouveau:arcane_pedestal", 8, "ars_nouveau:source_jar", 1),
                Blueprints.materials(Blueprints.enchantingApparatus()));
        assertEquals(Map.of("ars_nouveau:imbuement_chamber", 1, "ars_nouveau:arcane_pedestal", 8,
                        "ars_nouveau:source_jar", 1),
                Blueprints.materials(Blueprints.imbuementChamber()));
        for (Goal.Build b : List.of(Blueprints.enchantingApparatus(), Blueprints.imbuementChamber()))
            for (Goal.Placement pl : b.placements())
                if (pl.item().endsWith("arcane_pedestal"))
                    assertTrue(Math.abs(pl.x()) <= 2 && Math.abs(pl.z()) <= 2, "pedestal within reach: " + pl);
        // Blood altar tiers, as Blood Magic 3.3.8 checks them: bare; 8 runes below; 28 runes
        // and glowstone-capped pillars; 56 runes and large-bloodstone-capped taller pillars;
        // 108 runes with a hellforged block at each outer corner.
        assertEquals(Map.of("bloodmagic:altar", 1), Blueprints.materials(Blueprints.bloodAltar(1)));
        assertEquals(Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 8),
                Blueprints.materials(Blueprints.bloodAltar(2)));
        assertEquals(Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 28,
                        "minecraft:stone_bricks", 8, "minecraft:glowstone", 4),
                Blueprints.materials(Blueprints.bloodAltar(3)));
        assertEquals(Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 56,
                        "minecraft:stone_bricks", 24, "minecraft:glowstone", 4,
                        "bloodmagic:largebloodstonebrick", 4),
                Blueprints.materials(Blueprints.bloodAltar(4)));
        assertEquals(Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 108,
                        "minecraft:stone_bricks", 24, "minecraft:glowstone", 4,
                        "bloodmagic:largebloodstonebrick", 4, "bloodmagic:dungeon_metal", 4),
                Blueprints.materials(Blueprints.bloodAltar(5)));
        assertThrows(IllegalArgumentException.class, () -> Blueprints.bloodAltar(6));
        // The exact cap cells: tier 4 caps two above the altar at five out, tier 5 corners
        // four below at eight out (hellforged, not beacons).
        var t5 = new HashSet<String>();
        Blueprints.bloodAltar(5).placements().forEach(pl -> t5.add(pl.x() + "," + pl.y() + "," + pl.z() + "=" + pl.item()));
        assertTrue(t5.contains("5,2,5=bloodmagic:largebloodstonebrick") && t5.contains("-5,2,-5=bloodmagic:largebloodstonebrick"), t5.toString());
        assertTrue(t5.contains("8,-4,8=bloodmagic:dungeon_metal") && t5.contains("-8,-4,-8=bloodmagic:dungeon_metal"), t5.toString());
        assertTrue(t5.contains("8,-4,6=bloodmagic:blankrune") && t5.contains("5,-3,3=bloodmagic:blankrune"), t5.toString());
        assertFalse(t5.stream().anyMatch(c -> c.contains("beacon")), "tier 5 caps are hellforged blocks");
        // Mana setup: pool west of the spreader (its default west burst line, one block of
        // air between), four endoflames on sunk dirt around the spreader, inside the six
        // blocks a generating flower auto-binds over, none in the burst line.
        assertEquals(Map.of("botania:mana_pool", 1, "botania:mana_spreader", 1,
                        "botania:endoflame", 4, "minecraft:dirt", 4),
                Blueprints.materials(Blueprints.manaSetup()));
        var mana = new HashSet<String>();
        Blueprints.manaSetup().placements().forEach(pl -> mana.add(pl.x() + "," + pl.y() + "," + pl.z() + "=" + pl.item()));
        assertTrue(mana.contains("2,0,0=botania:mana_pool") && mana.contains("4,0,0=botania:mana_spreader"), mana.toString());
        assertFalse(mana.stream().anyMatch(c -> c.startsWith("3,0,0=")), "burst line stays open");
        for (Goal.Placement pl : Blueprints.manaSetup().placements())
            if (pl.item().equals("botania:endoflame")) {
                assertTrue(Math.abs(pl.x() - 4) <= 6 && Math.abs(pl.z()) <= 6, "flower auto-binds: " + pl);
                assertTrue(mana.contains(pl.x() + ",-1," + pl.z() + "=minecraft:dirt"), "flower has soil: " + pl);
            }
        // Source setup: jar and volcanic sourcelink two apart, inside the five blocks a
        // sourcelink pushes source into a jar.
        assertEquals(Map.of("ars_nouveau:source_jar", 1, "ars_nouveau:volcanic_sourcelink", 1),
                Blueprints.materials(Blueprints.sourceSetup()));
        // No layout puts two blocks in one cell.
        for (Goal.Build b : List.of(Blueprints.terraPlate(), Blueprints.alfheimPortal(), Blueprints.runicAltar(),
                Blueprints.enchantingApparatus(), Blueprints.imbuementChamber(),
                Blueprints.manaSetup(), Blueprints.sourceSetup(),
                Blueprints.bloodAltar(1), Blueprints.bloodAltar(2), Blueprints.bloodAltar(3),
                Blueprints.bloodAltar(4), Blueprints.bloodAltar(5))) {
            var cells = new HashSet<String>();
            b.placements().forEach(pl -> cells.add(pl.x() + "," + pl.y() + "," + pl.z()));
            assertEquals(b.placements().size(), cells.size(), b.name());
        }
        // The planner-built Ars variants carry their source supply: a sourcelink two east of
        // the jar and 16 charcoal to drop-feed it (2,128 source). The explicit builds above
        // stay bare, and the explicit source setup gathers no charcoal (refuel orders feed it).
        assertEquals(Map.of("ars_nouveau:arcane_core", 1, "ars_nouveau:enchanting_apparatus", 1,
                        "ars_nouveau:arcane_pedestal", 8, "ars_nouveau:source_jar", 1,
                        "ars_nouveau:volcanic_sourcelink", 1, "minecraft:charcoal", Blueprints.SOURCE_CHARCOAL),
                Blueprints.materials(Blueprints.forStation("ars_nouveau:enchanting_apparatus").orElseThrow()));
        assertEquals(Map.of("ars_nouveau:imbuement_chamber", 1, "ars_nouveau:arcane_pedestal", 8,
                        "ars_nouveau:source_jar", 1, "ars_nouveau:volcanic_sourcelink", 1,
                        "minecraft:charcoal", Blueprints.SOURCE_CHARCOAL),
                Blueprints.materials(Blueprints.forStation("ars_nouveau:imbuement_chamber").orElseThrow()));
        assertTrue(Blueprints.extras(Blueprints.imbuementChamber()).isEmpty(), "explicit build is bare");
        assertTrue(Blueprints.extras(Blueprints.sourceSetup()).isEmpty(), "source setup is refuel-fed");
        // The planner-built Botania variants carry their mana supply: four endoflames on dirt
        // around a second spreader firing west into the station's pool, charcoal drop-fed to
        // the flowers, and two sparks for the terra plate (plate and pool). Explicit builds
        // and the explicit mana setup stay bare/refuel-fed.
        assertEquals(Map.of("botania:livingrock", 5, "minecraft:lapis_block", 4, "botania:terra_plate", 1,
                        "botania:mana_pool", 1, "botania:mana_spreader", 1, "botania:endoflame", 4,
                        "minecraft:dirt", 4, "minecraft:charcoal", Blueprints.MANA_CHARCOAL,
                        "botania:spark", 2),
                Blueprints.materials(Blueprints.forStation("botania:terra_plate").orElseThrow()));
        // Both pylon pools generated into: east and west lines, eight endoflames.
        assertEquals(Map.of("botania:livingwood_log", 8, "botania:glimmering_livingwood_log", 3,
                        "botania:alfheim_portal", 1, "botania:natura_pylon", 2, "botania:mana_pool", 2,
                        "botania:mana_spreader", 2, "botania:endoflame", 8, "minecraft:dirt", 8,
                        "minecraft:charcoal", Blueprints.MANA_CHARCOAL),
                Blueprints.materials(Blueprints.forStation("botania:alfheim_portal").orElseThrow()));
        assertEquals(Map.of("botania:runic_altar", 1, "botania:mana_pool", 1, "botania:mana_spreader", 2,
                        "botania:endoflame", 4, "minecraft:dirt", 4,
                        "minecraft:charcoal", Blueprints.RUNIC_CHARCOAL),
                Blueprints.materials(Blueprints.forStation("botania:runic_altar").orElseThrow()));
        for (Goal.Build bare : List.of(Blueprints.terraPlate(), Blueprints.alfheimPortal(),
                Blueprints.runicAltar(), Blueprints.manaSetup()))
            assertTrue(Blueprints.extras(bare).isEmpty(), bare.name() + " gathers no supply extras");
        // No powered layout puts two blocks in one cell, and each flower sits nearer the
        // generation spreader than any other spreader, so auto-binding picks the right one.
        for (String station : List.of("botania:terra_plate", "botania:alfheim_portal", "botania:runic_altar")) {
            Goal.Build b = Blueprints.forStation(station).orElseThrow();
            var cells = new HashSet<String>();
            b.placements().forEach(pl -> cells.add(pl.x() + "," + pl.y() + "," + pl.z()));
            assertEquals(b.placements().size(), cells.size(), b.name());
            var spreaders = b.placements().stream().filter(pl -> pl.item().equals("botania:mana_spreader")).toList();
            for (Goal.Placement pl : b.placements()) {
                if (!pl.item().equals("botania:endoflame")) continue;
                assertTrue(cells.contains(pl.x() + ",-1," + pl.z()), "flower has soil: " + pl);
                double nearest = spreaders.stream()
                        .mapToDouble(sp -> Math.hypot(pl.x() - sp.x(), pl.z() - sp.z())).min().orElseThrow();
                assertTrue(nearest <= 6, "flower auto-binds: " + pl);
                if (spreaders.size() > 1) {
                    double farthest = spreaders.stream()
                            .mapToDouble(sp -> Math.hypot(pl.x() - sp.x(), pl.z() - sp.z())).max().orElseThrow();
                    assertTrue(nearest < farthest, "flower binds the generation spreader: " + pl);
                }
            }
        }
        // The planner's station map covers exactly the six buildable stations.
        for (String station : List.of("botania:terra_plate", "botania:alfheim_portal", "botania:runic_altar",
                "ars_nouveau:enchanting_apparatus", "ars_nouveau:imbuement_chamber", "bloodmagic:altar"))
            assertTrue(Blueprints.forStation(station).isPresent(), station);
        for (String station : List.of("botania:mana_pool", "bloodmagic:alchemytable", "create:millstone"))
            assertTrue(Blueprints.forStation(station).isEmpty(), station);
    }

    @Test
    void moddedBuildOrdersAreUnderstood() {
        var parser = new CommandParser(List.of());
        assertEquals(Blueprints.terraPlate(), parser.parse("build a terra plate").orElseThrow());
        assertEquals(Blueprints.alfheimPortal(), parser.parse("build an alfheim portal").orElseThrow());
        assertEquals(Blueprints.runicAltar(), parser.parse("put up a runic altar here").orElseThrow());
        assertEquals(Blueprints.enchantingApparatus(), parser.parse("build an enchanting apparatus").orElseThrow());
        assertEquals(Blueprints.imbuementChamber(), parser.parse("build an imbuement chamber").orElseThrow());
        assertEquals(Blueprints.manaSetup(), parser.parse("build a mana setup").orElseThrow());
        assertEquals(Blueprints.manaSetup(), parser.parse("build an endoflame setup here").orElseThrow());
        assertEquals(Blueprints.sourceSetup(), parser.parse("build a source setup").orElseThrow());
        assertEquals(Blueprints.sourceSetup(), parser.parse("put up a volcanic sourcelink setup").orElseThrow());
        assertEquals(Blueprints.manaSetup(), Blueprints.named("mana_setup").orElseThrow());
        assertEquals(Blueprints.sourceSetup(), Blueprints.named("source_setup").orElseThrow());
        assertEquals(Blueprints.bloodAltar(2), parser.parse("build a blood altar").orElseThrow());
        assertEquals(Blueprints.bloodAltar(3), parser.parse("build a tier 3 blood altar").orElseThrow());
        assertEquals(Blueprints.bloodAltar(4), parser.parse("build a tier 4 blood altar").orElseThrow());
        assertEquals(Blueprints.bloodAltar(5), parser.parse("build a tier 5 blood altar").orElseThrow());
        assertTrue(parser.parse("build a tier 6 blood altar").isEmpty(), "no tier 6 layout, no silent lesser altar");
        assertEquals(Blueprints.terraPlate(), GoalCodec.fromJson(GoalCodec.toJson(Blueprints.terraPlate())).orElseThrow());
    }

    @Test
    void plannerBuildsAStationFromCarriedMaterialsThenUsesIt() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/botania.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("terrasteel", "botania:terra_plate",
                List.of(Ingredient.of(1, "botania:manasteel_ingot"), Ingredient.of(1, "botania:mana_diamond"),
                        Ingredient.of(1, "botania:mana_pearl")), "botania:terrasteel_ingot", 1));
        Map<String, Integer> inv = new HashMap<>(Map.ofEntries(
                Map.entry("botania:livingrock", 5), Map.entry("minecraft:lapis_block", 4),
                Map.entry("botania:terra_plate", 1), Map.entry("botania:manasteel_ingot", 1),
                Map.entry("botania:mana_diamond", 1), Map.entry("botania:mana_pearl", 1),
                // the powered variant's supply: pool, generation spreader, flowers, sparks, fuel
                Map.entry("botania:mana_pool", 1), Map.entry("botania:mana_spreader", 1),
                Map.entry("botania:endoflame", 4), Map.entry("minecraft:dirt", 4),
                // sustained fuel: 417 charcoal for 500,000 mana, not one 16-charcoal drop-feed
                Map.entry("minecraft:charcoal", Blueprints.charcoalForMana(Blueprints.TERRASTEEL_MANA)),
                Map.entry("botania:spark", 2)));
        Planner planner = new Planner(k, ad);
        Plan p = planner.plan("botania:terrasteel_ingot", 1, inv);
        assertTrue(p.feasible(), "materials in hand: build the powered plate, then use it: " + p.steps());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build b
                        && b.build().placements().stream().anyMatch(pl -> pl.item().equals("botania:endoflame"))),
                "the planner's plate comes with its mana generation: " + p.steps());
        int buildAt = -1, craftAt = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Build) buildAt = i;
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Craft) craftAt = i;
        }
        assertTrue(buildAt >= 0 && craftAt > buildAt, "structure before use: " + p.steps());
        // Without the structure materials there is still no route, and the reason says so.
        // Without the supply (endoflames, sparks) there is none either: a bare plate the
        // planner raised would only fail its first terrasteel on an empty pool.
        Map<String, Integer> noSupply = new HashMap<>(inv);
        noSupply.remove("botania:endoflame");
        assertFalse(planner.plan("botania:terrasteel_ingot", 1, noSupply).feasible());
        noSupply.put("botania:endoflame", 4);
        noSupply.remove("botania:spark");
        assertFalse(planner.plan("botania:terrasteel_ingot", 1, noSupply).feasible());
        Map<String, Integer> bare = new HashMap<>(inv);
        bare.remove("botania:livingrock");
        assertFalse(planner.plan("botania:terrasteel_ingot", 1, bare).feasible());
        assertTrue(planner.explain("botania:terrasteel_ingot", bare, Set.of()).contains("materials to build one"));
        // Standing and supplied already (endoflames by it): no build step.
        Plan standing = planner.plan("botania:terrasteel_ingot", 1, inv,
                Set.of("botania:terra_plate", "botania:endoflame"));
        assertTrue(standing.feasible(), standing.steps().toString());
        assertTrue(standing.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build));
        // Standing with an empty pool and no generation: the planner supplies the standing
        // plate (pool, generation line, sparks) instead of planning a dry-pool craft.
        Plan dry = planner.plan("botania:terrasteel_ingot", 1, inv, Set.of("botania:terra_plate"));
        assertTrue(dry.feasible(), dry.steps().toString());
        assertTrue(dry.steps().stream().anyMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build b
                        && b.build().name().equals("terra mana supply")),
                "standing empty pool gets a supply line: " + dry.steps());
        // Standing with pools reported charged: no supply, no charcoal gathering.
        Map<String, Integer> noFuel = new HashMap<>(inv);
        noFuel.remove("minecraft:charcoal");
        Plan charged = planner.plan("botania:terrasteel_ingot", 1, noFuel,
                Set.of("botania:terra_plate", "botania:terra_plate|charge=500000"));
        assertTrue(charged.feasible(), charged.steps().toString());
        assertTrue(charged.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build));
        // And the companion works the plan: places the structure, then crafts on it.
        Fake f = new Fake();
        f.inv.putAll(inv);
        Companion c = companion(f);
        c.setGoal(new Goal.Obtain("botania:terrasteel_ingot", 1));
        for (int i = 0; i < 500 && c.goal() instanceof Goal.Obtain; i++) c.tick();
        assertEquals(20, f.placed.size(), "the whole powered terra plate structure was placed");
        assertEquals(1, f.inv.getOrDefault("botania:terrasteel_ingot", 0));
    }

    @Test
    void plannerBuildsAPoweredRunicAltarThenUsesIt() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/botania.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("rune", "botania:runic_altar",
                List.of(Ingredient.of(1, "botania:mana_powder"), Ingredient.of(1, "botania:manasteel_ingot")),
                "botania:rune_water", 1));
        Map<String, Integer> inv = new HashMap<>(Map.ofEntries(
                Map.entry("botania:runic_altar", 1), Map.entry("botania:mana_pool", 1),
                Map.entry("botania:mana_spreader", 2), Map.entry("botania:endoflame", 4),
                Map.entry("minecraft:dirt", 4), Map.entry("minecraft:charcoal", Blueprints.RUNIC_CHARCOAL),
                Map.entry("botania:mana_powder", 1), Map.entry("botania:manasteel_ingot", 1),
                Map.entry("botania:livingrock", 1), Map.entry("botania:twig_wand", 1)));
        Planner planner = new Planner(k, ad);
        Plan p = planner.plan("botania:rune_water", 1, inv);
        assertTrue(p.feasible(), "materials in hand: build the powered altar, then make the rune: " + p.steps());
        int buildAt = -1, craftAt = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Build b) {
                buildAt = i;
                assertTrue(b.build().placements().stream()
                                .anyMatch(pl -> pl.item().equals("botania:endoflame")),
                        "the planner's altar comes with its endoflames: " + b.build());
            }
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Craft) craftAt = i;
        }
        assertTrue(buildAt >= 0 && craftAt > buildAt, "structure before use: " + p.steps());
        // Without the flowers there is no route: an empty pool would only fail the rune.
        Map<String, Integer> bare = new HashMap<>(inv);
        bare.remove("botania:endoflame");
        assertFalse(planner.plan("botania:rune_water", 1, bare).feasible());
        // Standing and supplied already: no build step.
        Plan standing = planner.plan("botania:rune_water", 1, inv,
                Set.of("botania:runic_altar", "botania:endoflame"));
        assertTrue(standing.feasible(), standing.steps().toString());
        assertTrue(standing.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build));
        // Standing with an empty pool: a supply line into the standing pool is planned.
        Plan dry = planner.plan("botania:rune_water", 1, inv, Set.of("botania:runic_altar"));
        assertTrue(dry.feasible(), dry.steps().toString());
        assertTrue(dry.steps().stream().anyMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build b
                        && b.build().name().equals("runic mana supply")),
                "standing empty pool gets a supply line: " + dry.steps());
        // Standing with an empty pool and no supply materials to be had (nightly #138: altar
        // just built from carried parts, pool filled a moment later): plan the craft at the
        // standing altar instead of refusing the route outright.
        Map<String, Integer> carried = new HashMap<>(Map.of(
                "botania:mana_powder", 1, "botania:manasteel_ingot", 1,
                "minecraft:bone_meal", 1, "minecraft:sugar_cane", 1,
                "minecraft:fishing_rod", 1, "botania:livingrock", 1, "botania:twig_wand", 1));
        Plan waiting = planner.plan("botania:rune_water", 1, carried, Set.of("botania:runic_altar"));
        assertTrue(waiting.feasible(), "standing altar, empty pool, no supply materials: " + waiting.steps());
        assertTrue(waiting.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build),
                "no supply build is planned from materials that are not there: " + waiting.steps());
    }

    @Test
    void manaArithmeticAndSustainedCharcoalGathering() throws IOException {
        // The honest scale, in numbers: 1,200 mana a charcoal over 40 s is 30 mana/s a
        // flower generated, but one basic spreader delivers only ~80 mana/s into the
        // pool (160-mana bursts, arena-measured), so terrasteel is 417 charcoal and
        // ~104 minutes at four flowers, a portal opening 167 charcoal and ~42 minutes
        // at four, ~21 with both pools generated into (two spreaders).
        assertEquals(417, Blueprints.charcoalForMana(Blueprints.TERRASTEEL_MANA));
        assertEquals(167, Blueprints.charcoalForMana(Blueprints.ALFHEIM_OPEN_MANA));
        assertEquals(80, Blueprints.manaPerSecond(4));
        assertEquals(160, Blueprints.manaPerSecond(8));
        assertEquals(6250, Blueprints.manaSeconds(Blueprints.TERRASTEEL_MANA, 4));
        assertEquals(2500, Blueprints.manaSeconds(Blueprints.ALFHEIM_OPEN_MANA, 4));
        assertEquals(1250, Blueprints.manaSeconds(Blueprints.ALFHEIM_OPEN_MANA, 8));

        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/botania.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("terrasteel", "botania:terra_plate",
                List.of(Ingredient.of(1, "botania:manasteel_ingot")), "botania:terrasteel_ingot", 1));
        k.addSource("minecraft:charcoal", new Source(Source.Kind.BLOCK, "minecraft:charcoal", 1, 1));
        Map<String, Integer> inv = new HashMap<>(Map.ofEntries(
                Map.entry("botania:livingrock", 5), Map.entry("minecraft:lapis_block", 4),
                Map.entry("botania:terra_plate", 1), Map.entry("botania:manasteel_ingot", 1),
                Map.entry("botania:mana_pool", 1), Map.entry("botania:mana_spreader", 1),
                Map.entry("botania:endoflame", 4), Map.entry("minecraft:dirt", 4),
                Map.entry("minecraft:charcoal", Blueprints.MANA_CHARCOAL), Map.entry("botania:spark", 2)));
        Planner planner = new Planner(k, ad);
        Plan p = planner.plan("botania:terrasteel_ingot", 1, inv);
        assertTrue(p.feasible(), p.steps().toString());
        // Beyond the build's 16-charcoal drop-feed, the plan gathers the sustained fuel:
        // 417 total, so 401 more carried charcoal before the craft waits on the pool.
        int gathered = p.steps().stream()
                .filter(st -> st instanceof dev.playertwo.core.plan.Step.Gather g
                        && g.item().equals("minecraft:charcoal"))
                .mapToInt(st -> ((dev.playertwo.core.plan.Step.Gather) st).count()).sum();
        assertEquals(401, gathered, "sustained charcoal gathered: " + p.steps());

        // Alfheim: both pools generated into, 167 charcoal gathered/carried in total.
        k.addRecipe(new Recipe("elementium", "botania:elven_trade",
                List.of(Ingredient.of(2, "botania:manasteel_ingot")), "botania:elementium_ingot", 1));
        Map<String, Integer> portal = new HashMap<>(Map.ofEntries(
                Map.entry("botania:livingwood_log", 8), Map.entry("botania:glimmering_livingwood_log", 3),
                Map.entry("botania:alfheim_portal", 1), Map.entry("botania:natura_pylon", 2),
                Map.entry("botania:mana_pool", 2), Map.entry("botania:mana_spreader", 2),
                Map.entry("botania:endoflame", 8), Map.entry("minecraft:dirt", 8),
                Map.entry("botania:manasteel_ingot", 2), Map.entry("botania:twig_wand", 1),
                Map.entry("minecraft:charcoal", Blueprints.MANA_CHARCOAL)));
        Plan trade = planner.plan("botania:elementium_ingot", 1, portal);
        assertTrue(trade.feasible(), trade.steps().toString());
        var build = trade.steps().stream()
                .filter(st -> st instanceof dev.playertwo.core.plan.Step.Build)
                .map(st -> ((dev.playertwo.core.plan.Step.Build) st).build()).findFirst().orElseThrow();
        assertTrue(build.placements().stream().anyMatch(pl -> pl.item().equals("botania:endoflame") && pl.x() < 0),
                "west pool generated into: " + build.placements());
        assertTrue(build.placements().stream().anyMatch(pl -> pl.item().equals("botania:endoflame") && pl.x() > 4),
                "east pool generated into: " + build.placements());
        int portalCharcoal = trade.steps().stream()
                .filter(st -> st instanceof dev.playertwo.core.plan.Step.Gather g
                        && g.item().equals("minecraft:charcoal"))
                .mapToInt(st -> ((dev.playertwo.core.plan.Step.Gather) st).count()).sum();
        // 167 for the opening + 1 for the 500-mana trade, less the 16 drop-fed.
        assertEquals(152, portalCharcoal, "portal charcoal gathered: " + trade.steps());
        // A standing portal supplied only on the east is supplied on both sides.
        Plan dryPortal = planner.plan("botania:elementium_ingot", 1, portal,
                Set.of("botania:alfheim_portal", "botania:endoflame"));
        assertTrue(dryPortal.steps().stream().anyMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build b
                        && b.build().name().equals("alfheim mana supply")),
                "east-only generation still gets the west line: " + dryPortal.steps());
    }

    @Test
    void failedBuildStepRetriesTheSameStructureBeforeReplanning() throws IOException {
        // Arena run 50910470689: the alfheim build wedged in the east pool/spreader gap
        // with the west pool unbuilt, and the replan treated the half-built portal as a
        // supplied station and waited on it. A failed build step that made progress
        // (placed > 0 blocks) retries finishing the same structure first.
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/botania.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("terrasteel", "botania:terra_plate",
                List.of(Ingredient.of(1, "botania:manasteel_ingot")), "botania:terrasteel_ingot", 1));
        class Wedged extends Fake {
            int buildCalls;
            @Override public Status build(Goal.Build b) {
                buildCalls++;
                if (buildCalls == 1) {
                    // Place one cell before wedging so structured build-progress delta > 0.
                    super.build(b);
                    problem = "I got stuck building the terra plate";
                    return Status.FAILED;
                }
                return super.build(b);
            }
        }
        Wedged f = new Wedged();
        f.inv.putAll(Map.ofEntries(
                Map.entry("botania:livingrock", 5), Map.entry("minecraft:lapis_block", 4),
                Map.entry("botania:terra_plate", 1), Map.entry("botania:manasteel_ingot", 1),
                Map.entry("botania:mana_pool", 1), Map.entry("botania:mana_spreader", 1),
                Map.entry("botania:endoflame", 4), Map.entry("minecraft:dirt", 4),
                Map.entry("minecraft:charcoal", 417), Map.entry("botania:spark", 2)));
        Companion c = companion(f);
        c.setGoal(new Goal.Obtain("botania:terrasteel_ingot", 1));
        for (int i = 0; i < 500 && c.goal() instanceof Goal.Obtain; i++) c.tick();
        assertTrue(f.buildCalls > 1, "the same structure was retried");
        assertEquals(20, f.placed.size(), "the whole powered terra plate structure was placed");
        assertEquals(1, f.inv.getOrDefault("botania:terrasteel_ingot", 0));
    }

    @Test
    void zeroProgressBuildStepStopsWithoutBlindRetries() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/botania.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("terrasteel", "botania:terra_plate",
                List.of(Ingredient.of(1, "botania:manasteel_ingot")), "botania:terrasteel_ingot", 1));
        int[] buildCalls = {0};
        Fake f = new Fake() {
            @Override public Status build(Goal.Build b) {
                buildCalls[0]++;
                problem = "I can't reach where the terra plate goes";
                return Status.FAILED;
            }
        };
        f.inv.putAll(Map.ofEntries(
                Map.entry("botania:livingrock", 5), Map.entry("minecraft:lapis_block", 4),
                Map.entry("botania:terra_plate", 1), Map.entry("botania:manasteel_ingot", 1),
                Map.entry("botania:mana_pool", 1), Map.entry("botania:mana_spreader", 1),
                Map.entry("botania:endoflame", 4), Map.entry("minecraft:dirt", 4),
                Map.entry("minecraft:charcoal", 417), Map.entry("botania:spark", 2)));
        Companion c = companion(f);
        c.setGoal(new Goal.Obtain("botania:terrasteel_ingot", 1));
        for (int i = 0; i < 10 && c.goal() instanceof Goal.Obtain; i++) c.tick();
        assertEquals(1, buildCalls[0], "zero-delta build stall stops without blind retries: " + buildCalls[0]);
    }

    @Test
    void plannerBuildsAPoweredImbuementChamberThenUsesIt() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/ars_nouveau.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("gem", "ars_nouveau:imbuement",
                List.of(Ingredient.of(1, "minecraft:amethyst_shard")), "ars_nouveau:source_gem", 1));
        Map<String, Integer> inv = new HashMap<>(Map.of("ars_nouveau:imbuement_chamber", 1,
                "ars_nouveau:arcane_pedestal", 8, "ars_nouveau:source_jar", 1,
                "ars_nouveau:volcanic_sourcelink", 1, "minecraft:charcoal", Blueprints.SOURCE_CHARCOAL,
                "minecraft:amethyst_shard", 1));
        Planner planner = new Planner(k, ad);
        Plan p = planner.plan("ars_nouveau:source_gem", 1, inv);
        assertTrue(p.feasible(), "materials in hand: build the powered chamber, then imbue: " + p.steps());
        int buildAt = -1, craftAt = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Build b) {
                buildAt = i;
                assertTrue(b.build().placements().stream()
                        .anyMatch(pl -> pl.item().equals("ars_nouveau:volcanic_sourcelink")),
                        "the planner's chamber comes with its sourcelink: " + b.build());
            }
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Craft) craftAt = i;
        }
        assertTrue(buildAt >= 0 && craftAt > buildAt, "structure before use: " + p.steps());
        // Without the sourcelink there is no route: an empty jar would only fail the imbuement.
        Map<String, Integer> bare = new HashMap<>(inv);
        bare.remove("ars_nouveau:volcanic_sourcelink");
        assertFalse(planner.plan("ars_nouveau:source_gem", 1, bare).feasible());
        // Standing already, pedestals and all: no build step, supply untouched.
        Plan standing = planner.plan("ars_nouveau:source_gem", 1, inv,
                Set.of("ars_nouveau:imbuement_chamber", "ars_nouveau:arcane_pedestal"));
        assertTrue(standing.feasible());
        assertTrue(standing.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build));
        // A chamber standing without its pedestals is usable for this recipe: a source
        // gem's only input is the centre amethyst, nothing sits on pedestals (#87: a
        // built, fuelled source setup beside a bare chamber was refused for the ring).
        Plan ringless = planner.plan("ars_nouveau:source_gem", 1, inv, Set.of("ars_nouveau:imbuement_chamber"));
        assertTrue(ringless.feasible());
        assertTrue(ringless.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build),
                "centre-only recipe needs no ring built: " + ringless.steps());
    }

    @Test
    void buildingAnAltarDoesNotRecurseIntoItself() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/bloodmagic.json"))) { ad.load(r); }
        // Blank slates are made on the altar; blank runes are crafted from blank slates. Building
        // a tier 2 altar to make the first slate must not plan to make its runes on itself.
        k.addRecipe(new Recipe("slate", "bloodmagic:altar", List.of(Ingredient.of(1, "minecraft:stone")),
                "bloodmagic:blankslate", 1));
        k.addRecipe(new Recipe("rune", "minecraft:crafting", List.of(Ingredient.of(1, "bloodmagic:blankslate")),
                "bloodmagic:blankrune", 1));
        Planner planner = new Planner(k, ad);
        Map<String, Integer> carried = Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 8, "minecraft:stone", 1);
        assertTrue(planner.plan("bloodmagic:blankslate", 1, carried).feasible(), "runes in hand: build, then use");
        Map<String, Integer> noRunes = Map.of("bloodmagic:altar", 1, "minecraft:stone", 9);
        assertFalse(planner.plan("bloodmagic:blankslate", 1, noRunes).feasible(),
                "runes cannot come from the altar being built");
        // A recipe declaring its altar tier (heat) builds that tier, not the tier 2 default:
        // a demonic slate (tier 4) with every cap carried plans a tier 4 build step.
        k.addRecipe(new Recipe("demonic", "bloodmagic:altar", List.of(Ingredient.of(1, "bloodmagic:infusedslate")),
                "bloodmagic:demonslate", 1, 4));
        Map<String, Integer> t4 = new HashMap<>(Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 56,
                "minecraft:stone_bricks", 24, "minecraft:glowstone", 4,
                "bloodmagic:largebloodstonebrick", 4, "bloodmagic:infusedslate", 1));
        var p4 = planner.plan("bloodmagic:demonslate", 1, t4);
        assertTrue(p4.feasible(), "tier 4 materials carried: " + p4);
        assertTrue(p4.steps().stream().anyMatch(s -> s instanceof dev.playertwo.core.plan.Step.Build b
                && b.build().name().equals("tier 4 blood altar")), p4.steps().toString());
        // Without the bloodstone caps there is no route: a tier 2 altar would never run it.
        Map<String, Integer> noCaps = new HashMap<>(t4);
        noCaps.remove("bloodmagic:largebloodstonebrick");
        assertFalse(planner.plan("bloodmagic:demonslate", 1, noCaps).feasible(),
                "caps cannot come from the altar being built either");
    }

    @Test
    void enchantingRingIsFifteenShelvesAndADoorway() {
        var ring = dev.playertwo.core.blueprint.Blueprints.named("enchanting ring").orElseThrow();
        assertEquals(16, ring.placements().size());
        assertEquals(15, ring.placements().stream().filter(pl -> pl.item().equals("minecraft:bookshelf")).count());
        assertTrue(ring.placements().stream().anyMatch(pl -> pl.item().equals("minecraft:enchanting_table")
                && pl.x() == 0 && pl.y() == 0 && pl.z() == 0));
        assertTrue(ring.placements().stream().noneMatch(pl -> pl.x() == -2 && pl.z() == 0), "west doorway stays open");
        assertTrue(ring.placements().stream().filter(pl -> pl.item().equals("minecraft:bookshelf"))
                .allMatch(pl -> Math.max(Math.abs(pl.x()), Math.abs(pl.z())) == 2 && pl.y() == 0));
    }

    @Test
    void genericBlueprintWithOptionalPlacementSkipsUngettableInteriorAfterShell() {
        var custom = new Goal.Build("custom hut", List.of(
                new Goal.Placement(0, 0, 0, "minecraft:cobblestone", true),
                new Goal.Placement(1, 0, 0, "minecraft:oak_fence", true, "", true)));
        assertEquals(custom, GoalCodec.fromJson(GoalCodec.toJson(custom)).orElseThrow());
        Fake f = new Fake();
        f.ungatherable.add("minecraft:oak_fence");
        Companion c = companion(f);
        c.setGoal(custom);
        run(c);
        assertInstanceOf(Goal.Follow.class, c.goal());
        assertEquals(Set.of("0,0,0"), f.placed, "shell built while optional interior skipped");
        assertEquals(List.of("Built the custom hut."), f.said);
    }

    @Test
    void buildStepDoesNotQueryRemainingBuildAfterSuccess() {
        var custom = new Goal.Build("custom hut", List.of(
                new Goal.Placement(0, 0, 0, "minecraft:cobblestone", true)));
        boolean[] finished = {false};
        int[] remainingAfterSuccess = {0};
        Fake f = new Fake() {
            @Override
            public Map<String, Integer> remainingBuild(Goal.Build b) {
                if (finished[0]) remainingAfterSuccess[0]++;
                return super.remainingBuild(b);
            }

            @Override
            public Status build(Goal.Build b) {
                Status st = super.build(b);
                if (st == Status.SUCCESS) finished[0] = true;
                return st;
            }
        };
        f.inv.put("minecraft:cobblestone", 1);
        Companion c = companion(f);
        c.setGoal(custom);
        run(c);
        assertEquals(List.of("Built the custom hut."), f.said);
        assertEquals(0, remainingAfterSuccess[0], "remainingBuild must not re-anchor after build succeeds");
    }
}
