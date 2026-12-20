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
    }

    /** A body that places one cell per tick out of its inventory, and remembers what's standing. */
    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        final List<String> said = new ArrayList<>();
        final Set<String> placed = new HashSet<>();
        final Set<String> ungatherable = new HashSet<>();
        int gathers, began;
        boolean formed;
        String problem = "";
        public Map<String, Integer> inventory() { return inv; }
        public Status gather(String item, int n, Source s) {
            gathers++;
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
        assertEquals(55, shelter.placements().size());
        assertEquals(Map.of(Blueprints.SHELTER_BLOCK, 55), Blueprints.materials(shelter));
        var cells = new HashSet<String>();
        shelter.placements().forEach(p -> cells.add(p.x() + "," + p.y() + "," + p.z()));
        assertEquals(55, cells.size(), "no cell twice");
        assertFalse(cells.contains("0,0,2") || cells.contains("0,1,2"), "doorway in the south wall");
        assertTrue(cells.contains("0,2,2") && cells.contains("0,2,0"), "roof over doorway and middle");
        assertFalse(cells.contains("0,0,0") || cells.contains("0,1,0"), "interior is hollow");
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
        assertEquals(55, f.placed.size());
        assertEquals(1, f.began);
        assertTrue(f.gathers > 0, "logs were gathered for planks");
        assertEquals(1, f.inv.getOrDefault("minecraft:oak_planks", 0), "14 logs make 56 planks, 55 placed");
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
        assertEquals(55, f.placed.size());
        assertEquals(0, f.inv.getOrDefault("minecraft:cobblestone", 0), "built of cobblestone instead");
        assertEquals(List.of("Built the shelter."), f.said);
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
    void cellsAlreadyStandingAreNotGatheredFor() {
        Fake f = new Fake();
        Blueprints.shelter().placements().stream().limit(50)
                .forEach(p -> f.placed.add(p.x() + "," + p.y() + "," + p.z()));
        f.inv.put("minecraft:oak_planks", 5);
        Companion c = companion(f);
        c.setGoal(Blueprints.shelter());
        run(c);
        assertEquals(55, f.placed.size());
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
    }

    @Test
    void multiblockOrdersAreUnderstoodAndSurviveSaving() {
        var parser = new CommandParser(List.of());
        assertEquals(Blueprints.smeltery(), parser.parse("build a smeltery").orElseThrow());
        assertEquals(Blueprints.cokeOven(), parser.parse("build a coke oven").orElseThrow());
        assertEquals(Blueprints.blastFurnace(), parser.parse("put up a crude blast furnace here").orElseThrow());
        for (var build : List.of(Blueprints.smeltery(), Blueprints.cokeOven(), Blueprints.blastFurnace()))
            assertEquals(build, GoalCodec.fromJson(GoalCodec.toJson(build)).orElseThrow(), build.name());
        assertEquals(Blueprints.smeltery(), Blueprints.named("smeltery").orElseThrow());
        assertEquals(Blueprints.cokeOven(), Blueprints.named("coke oven").orElseThrow());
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
}
