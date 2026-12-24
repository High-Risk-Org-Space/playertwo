package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.Planner;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

/**
 * Interact prerequisites are planner-obtained, storage first: enchanting with
 * lapis only in storage fetches it instead of failing, and a grindstone order
 * with no grindstone standing or carried crafts one from carried materials.
 */
class InteractPrerequisiteTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) {
            ad.load(r);
        }
        k.addSource("minecraft:lapis_lazuli", new Source(Source.Kind.BLOCK, "minecraft:lapis_ore", 1, 5));
        k.addRecipe(new Recipe("grindstone", "minecraft:crafting",
                List.of(Ingredient.of(1, "minecraft:stone_slab"), Ingredient.of(2, "minecraft:oak_planks")),
                "minecraft:grindstone", 1));
    }

    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        final Map<String, Integer> stored = new HashMap<>();
        final Set<String> standing = new HashSet<>();
        final List<String> calls = new ArrayList<>();
        String problem = "";
        public Map<String, Integer> inventory() { return inv; }
        public Map<String, Integer> stored() { return stored; }
        public Set<String> nearbyStations() { return standing; }
        public Status gather(String item, int n, Source s) {
            calls.add("gather " + item + " x" + n + " from " + s.kind());
            if (s.kind() == Source.Kind.CHEST) stored.merge(item, -n, Integer::sum);
            inv.merge(item, n, Integer::sum);
            return Status.SUCCESS;
        }
        public Status craft(Recipe r, int runs, RecipeSupport s) {
            calls.add("craft " + r.output());
            for (var in : r.inputs()) inv.merge(in.alternatives().get(0), -in.count() * runs, Integer::sum);
            inv.merge(r.output(), r.outputCount() * runs, Integer::sum);
            return Status.SUCCESS;
        }
        public Status enchant(String item, String wanted) {
            calls.add("enchant " + item + " lapis=" + inv.getOrDefault("minecraft:lapis_lazuli", 0));
            if (inv.getOrDefault("minecraft:lapis_lazuli", 0) == 0) { problem = "I need lapis lazuli to enchant"; return Status.FAILED; }
            return Status.SUCCESS;
        }
        public Status grindstone(String item) {
            calls.add("grindstone " + item + " carried=" + inv.getOrDefault("minecraft:grindstone", 0));
            if (inv.getOrDefault("minecraft:grindstone", 0) == 0 && !standing.contains("minecraft:grindstone")) {
                problem = "I can't see a grindstone and I'm not carrying one";
                return Status.FAILED;
            }
            return Status.SUCCESS;
        }
        public Status followOwner(double d) { return Status.RUNNING; }
        public Status stay() { return Status.RUNNING; }
        public void say(String m) { calls.add("say " + m); }
        public String problem() { return problem; }
    }

    private void tickUntilDone(Companion c, Fake f) {
        for (int i = 0; i < 200 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
    }

    @Test
    void enchantFetchesLapisFromStorageFirst() {
        Fake f = new Fake();
        f.inv.put("minecraft:diamond_sword", 1);
        f.stored.put("minecraft:lapis_lazuli", 5);
        f.standing.add("minecraft:enchanting_table");
        var c = new Companion(f, new Planner(k, ad), new dev.playertwo.core.plan.Preferences(), ad);
        c.setGoal(new Goal.Enchant("minecraft:diamond_sword", ""));
        tickUntilDone(c, f);
        assertTrue(f.calls.stream().anyMatch(x -> x.startsWith("gather minecraft:lapis_lazuli") && x.contains("CHEST")),
                "lapis fetched from storage, calls=" + f.calls);
        assertTrue(f.calls.stream().anyMatch(x -> x.startsWith("enchant minecraft:diamond_sword lapis=3")),
                "enchant ran with lapis in hand, calls=" + f.calls);
    }

    @Test
    void grindstoneCraftedAsPrerequisite() {
        Fake f = new Fake();
        f.inv.put("minecraft:diamond_sword", 1);
        f.inv.put("minecraft:stone_slab", 1);
        f.inv.put("minecraft:oak_planks", 2);
        var c = new Companion(f, new Planner(k, ad), new dev.playertwo.core.plan.Preferences(), ad);
        c.setGoal(new Goal.Grindstone("minecraft:diamond_sword"));
        tickUntilDone(c, f);
        assertTrue(f.calls.contains("craft minecraft:grindstone"), "grindstone crafted, calls=" + f.calls);
        assertTrue(f.calls.stream().anyMatch(x -> x.startsWith("grindstone minecraft:diamond_sword carried=1")),
                "grind ran with the crafted grindstone, calls=" + f.calls);
    }
}
