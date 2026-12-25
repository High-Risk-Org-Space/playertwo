package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

class InventoryStockRulePriorityTest {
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

    /** keep 4 stick with 4 carried planks and no pickaxe: the stock rule must be picked before default stocking spends the planks. */
    @Test
    void stockRuleIsPickedBeforeDefaultStocking() {
        Map<String, Integer> inv = new HashMap<>(Map.of("minecraft:oak_planks", 4));
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Map<String, Integer> stockRules() { return Map.of("minecraft:stick", 4); }
            public Status gather(String item, int n, Source s) { return Status.FAILED; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) {
                inv.merge(r.output(), r.outputCount() * runs, Integer::sum);
                return Status.SUCCESS;
            }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var c = new Companion(body, new Planner(k, ad), new Preferences());
        for (int i = 0; i < 5 && !(c.goal() instanceof Goal.Obtain o && o.item().equals("minecraft:stick")); i++) c.tick();
        assertEquals(new Goal.Obtain("minecraft:stick", 4), c.goal(), "stock rule should outrank default stocking");
    }
}
