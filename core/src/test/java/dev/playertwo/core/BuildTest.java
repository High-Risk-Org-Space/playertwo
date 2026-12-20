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
        // Blood altar tiers: bare, 8 runes below, then 28 runes and glowstone-capped pillars.
        assertEquals(Map.of("bloodmagic:altar", 1), Blueprints.materials(Blueprints.bloodAltar(1)));
        assertEquals(Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 8),
                Blueprints.materials(Blueprints.bloodAltar(2)));
        assertEquals(Map.of("bloodmagic:altar", 1, "bloodmagic:blankrune", 28,
                        "minecraft:stone_bricks", 8, "minecraft:glowstone", 4),
                Blueprints.materials(Blueprints.bloodAltar(3)));
        assertThrows(IllegalArgumentException.class, () -> Blueprints.bloodAltar(4));
        // No layout puts two blocks in one cell.
        for (Goal.Build b : List.of(Blueprints.terraPlate(), Blueprints.alfheimPortal(), Blueprints.runicAltar(),
                Blueprints.enchantingApparatus(), Blueprints.imbuementChamber(),
                Blueprints.bloodAltar(1), Blueprints.bloodAltar(2), Blueprints.bloodAltar(3))) {
            var cells = new HashSet<String>();
            b.placements().forEach(pl -> cells.add(pl.x() + "," + pl.y() + "," + pl.z()));
            assertEquals(b.placements().size(), cells.size(), b.name());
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
        assertEquals(Blueprints.bloodAltar(2), parser.parse("build a blood altar").orElseThrow());
        assertEquals(Blueprints.bloodAltar(3), parser.parse("build a tier 3 blood altar").orElseThrow());
        assertTrue(parser.parse("build a tier 4 blood altar").isEmpty(), "no tier 4 layout, no silent lesser altar");
        assertEquals(Blueprints.terraPlate(), GoalCodec.fromJson(GoalCodec.toJson(Blueprints.terraPlate())).orElseThrow());
    }

    @Test
    void plannerBuildsAStationFromCarriedMaterialsThenUsesIt() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/botania.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("terrasteel", "botania:terra_plate",
                List.of(Ingredient.of(1, "botania:manasteel_ingot"), Ingredient.of(1, "botania:mana_diamond"),
                        Ingredient.of(1, "botania:mana_pearl")), "botania:terrasteel_ingot", 1));
        Map<String, Integer> inv = new HashMap<>(Map.of("botania:livingrock", 5, "minecraft:lapis_block", 4,
                "botania:terra_plate", 1, "botania:manasteel_ingot", 1, "botania:mana_diamond", 1, "botania:mana_pearl", 1));
        Planner planner = new Planner(k, ad);
        Plan p = planner.plan("botania:terrasteel_ingot", 1, inv);
        assertTrue(p.feasible(), "materials in hand: build the plate, then use it: " + p.steps());
        int buildAt = -1, craftAt = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Build) buildAt = i;
            if (p.steps().get(i) instanceof dev.playertwo.core.plan.Step.Craft) craftAt = i;
        }
        assertTrue(buildAt >= 0 && craftAt > buildAt, "structure before use: " + p.steps());
        // Without the structure materials there is still no route, and the reason says so.
        Map<String, Integer> bare = new HashMap<>(inv);
        bare.remove("botania:livingrock");
        assertFalse(planner.plan("botania:terrasteel_ingot", 1, bare).feasible());
        assertTrue(planner.explain("botania:terrasteel_ingot", bare, Set.of()).contains("materials to build one"));
        // Standing already: no build step, materials untouched.
        Plan standing = planner.plan("botania:terrasteel_ingot", 1, inv, Set.of("botania:terra_plate"));
        assertTrue(standing.feasible());
        assertTrue(standing.steps().stream().noneMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build));
        // And the companion works the plan: places the structure, then crafts on it.
        Fake f = new Fake();
        f.inv.putAll(inv);
        Companion c = companion(f);
        c.setGoal(new Goal.Obtain("botania:terrasteel_ingot", 1));
        for (int i = 0; i < 500 && c.goal() instanceof Goal.Obtain; i++) c.tick();
        assertEquals(10, f.placed.size(), "the whole terra plate structure was placed");
        assertEquals(1, f.inv.getOrDefault("botania:terrasteel_ingot", 0));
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
    }
}
