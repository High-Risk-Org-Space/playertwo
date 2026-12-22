package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

class CompanionSharingTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) { ad.load(r); }
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("sticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("table", "minecraft:crafting", List.of(Ingredient.of(4, "minecraft:oak_planks")), "minecraft:crafting_table", 1));
        k.addRecipe(new Recipe("wpick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:oak_planks"), Ingredient.of(2, "minecraft:stick")), "minecraft:wooden_pickaxe", 1));
    }

    @Test
    void freeToolGlancesStorageAndUsesStoredToolOrMaterials() {
        Map<String, Integer> inv = new HashMap<>();
        Map<String, Integer> stored = new HashMap<>(Map.of("minecraft:stone_pickaxe", 1));
        int[] glances = {0};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Map<String, Integer> stored() { return stored; }
            public void glanceStorage() { glances[0]++; }
            public Status gather(String item, int n, Source s) {
                assertEquals(Source.Kind.CHEST, s.kind());
                stored.merge(item, -n, Integer::sum);
                inv.merge(item, n, Integer::sum);
                return Status.SUCCESS;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var prefs = new Preferences();
        prefs.idleWants.add(new Preferences.IdleWant(List.of("minecraft:wooden_pickaxe", "minecraft:stone_pickaxe", "minecraft:iron_pickaxe"), 1, true, false));
        var c = new Companion(body, new Planner(k, ad), prefs);

        c.tick();
        assertTrue(glances[0] >= 1, "freeTool must refresh remembered storage");
        assertEquals(new Goal.Obtain("minecraft:stone_pickaxe", 1), c.goal());
        c.tick();
        assertEquals(1, inv.get("minecraft:stone_pickaxe"));
        c.tick();
        assertTrue(c.goal() instanceof Goal.Follow);

        // With empty inventory and only logs in storage, freeTool crafts a wooden pickaxe from stored logs.
        inv.clear();
        stored.clear();
        stored.put("minecraft:oak_log", 4);
        c = new Companion(body, new Planner(k, ad), prefs);
        c.tick();
        assertEquals(new Goal.Obtain("minecraft:wooden_pickaxe", 1), c.goal());
    }

    @Test
    void obtainUsesChestMaterialsDiscoveredByGlance() {
        Map<String, Integer> inv = new HashMap<>();
        Map<String, Integer> stored = new HashMap<>(); // unknown until glanced at
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Map<String, Integer> stored() { return stored; }
            public void glanceStorage() { stored.put("minecraft:oak_log", 4); }
            public Status gather(String item, int n, Source s) {
                assertEquals(Source.Kind.CHEST, s.kind(), "must withdraw from chest, not gather");
                stored.merge(item, -n, Integer::sum);
                inv.merge(item, n, Integer::sum);
                return Status.SUCCESS;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) {
                inv.merge(r.output(), r.outputCount() * runs, Integer::sum);
                return Status.SUCCESS;
            }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var c = new Companion(body, new Planner(k, ad), new Preferences());
        c.setGoal(new Goal.Obtain("minecraft:oak_planks", 8));
        for (int i = 0; i < 10 && inv.getOrDefault("minecraft:oak_planks", 0) < 8; i++) c.tick();
        assertTrue(inv.getOrDefault("minecraft:oak_planks", 0) >= 8, inv.toString());
    }

    @Test
    void freeToolBorrowsPeerSparesWithoutPingPong() {
        Map<String, Integer> invA = new HashMap<>(Map.of("minecraft:iron_pickaxe", 1, "minecraft:stone_pickaxe", 1));
        Map<String, Integer> invB = new HashMap<>();

        // Simulate A only offering its superseded stone_pickaxe (anti-ping-pong reserve: never its best iron_pickaxe).
        Body bodyA = new Body() {
            public Map<String, Integer> inventory() { return invA; }
            public Map<String, Integer> peerSpares() {
                return invB.getOrDefault("minecraft:stone_pickaxe", 0) > 1 ? Map.of("minecraft:stone_pickaxe", 1) : Map.of();
            }
            public Status gather(String item, int n, Source s) { return Status.FAILED; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        Body bodyB = new Body() {
            public Map<String, Integer> inventory() { return invB; }
            public Map<String, Integer> peerSpares() {
                int spareStone = invA.getOrDefault("minecraft:stone_pickaxe", 0) > 0 && invA.getOrDefault("minecraft:iron_pickaxe", 0) > 0 ? 1 : 0;
                return spareStone > 0 ? Map.of("minecraft:stone_pickaxe", spareStone) : Map.of();
            }
            public Status gather(String item, int n, Source s) {
                assertEquals(Source.Kind.PEER, s.kind());
                invA.merge(item, -n, Integer::sum);
                invB.merge(item, n, Integer::sum);
                return Status.SUCCESS;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };

        var prefs = new Preferences();
        prefs.idleWants.add(new Preferences.IdleWant(List.of("minecraft:wooden_pickaxe", "minecraft:stone_pickaxe", "minecraft:iron_pickaxe"), 1, true, false));
        var compA = new Companion(bodyA, new Planner(k, ad), prefs);
        var compB = new Companion(bodyB, new Planner(k, ad), prefs);

        // B borrows A's superseded stone_pickaxe.
        compB.tick();
        assertEquals(new Goal.Obtain("minecraft:stone_pickaxe", 1), compB.goal());
        compB.tick();
        assertEquals(1, invB.get("minecraft:stone_pickaxe"));
        assertEquals(0, invA.getOrDefault("minecraft:stone_pickaxe", 0));

        // Subsequent ticks on both companions must not trigger any further borrowing or ping-pong.
        for (int i = 0; i < 40; i++) {
            compA.tick();
            compB.tick();
            assertTrue(compA.goal() instanceof Goal.Follow);
            assertTrue(compB.goal() instanceof Goal.Follow);
        }
        assertEquals(1, invA.get("minecraft:iron_pickaxe"));
        assertEquals(1, invB.get("minecraft:stone_pickaxe"));
    }

    @Test
    void plannerPrefersPeerOverChestAndToolCatalogClassifies() {
        var planner = new Planner(k, ad);
        Plan p = planner.plan("minecraft:oak_log", 1, Map.of(), Set.of(), Map.of("minecraft:oak_log", 1), Map.of("minecraft:oak_log", 1));
        assertTrue(p.feasible());
        assertEquals(Source.Kind.PEER, ((Step.Gather) p.steps().get(0)).source().kind());

        var tools = new ToolCatalog();
        assertEquals("pickaxe", tools.kindOf("minecraft:iron_pickaxe"));
        assertEquals(2, tools.tierOf("minecraft:iron_pickaxe"));
        assertNull(tools.kindOf("minecraft:oak_log"));
        assertEquals(-1, tools.tierOf("minecraft:oak_log"));
    }
}
