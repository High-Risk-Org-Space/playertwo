package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.knowledge.*;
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
                return placed.size() >= b.placements().size() ? Status.SUCCESS : Status.RUNNING;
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
        assertTrue(shelter.placements().stream().anyMatch(pl -> pl.exact() && pl.item().equals("minecraft:chest")
                && pl.x() == -1 && pl.y() == 0 && pl.z() == -1), "a chest in the corner, crafted and placed");
        assertTrue(shelter.placements().stream().anyMatch(pl -> pl.exact() && pl.item().equals(Blueprints.BED)
                && pl.x() == 1 && pl.y() == 0 && pl.z() == -1), "a bed in the other corner, crafted, placed and slept in for respawn");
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
}
