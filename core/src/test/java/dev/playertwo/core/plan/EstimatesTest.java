package dev.playertwo.core.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Knowledge;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import java.io.StringReader;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EstimatesTest {
    private static AdapterRegistry adaptersWith(String json) {
        AdapterRegistry reg = new AdapterRegistry();
        reg.load(new StringReader(json));
        return reg;
    }

    @Test
    void sourcedItemsUseCheapestSourceAndClampTinyYield() {
        Knowledge k = new Knowledge();
        k.addSource("mod:iron", new Source(Source.Kind.BLOCK, "mod:iron_ore", 1.0, 10.0));
        k.addSource("mod:iron", new Source(Source.Kind.BLOCK, "mod:rich_iron_ore", 2.0, 6.0));
        k.addSource("mod:dust", new Source(Source.Kind.BLOCK, "mod:dust_block", 0.0, 1.0));

        Estimates est = new Estimates(k, new AdapterRegistry());

        assertEquals(3.0, est.of("mod:iron"), 1e-9);
        // Yield <= 0 is clamped to 0.01 so cost stays finite.
        assertEquals(100.0, est.of("mod:dust"), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, est.of("mod:missing"));
    }

    @Test
    void unsupportedRecipesAreIgnoredAndFreeRecipesAreSeeded() {
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("r:free", "mod:free", List.of(), "mod:water", 2));
        k.addRecipe(new Recipe("r:unsupported", "mod:unknown", List.of(), "mod:ghost", 1));

        AdapterRegistry reg = adaptersWith("""
                { "mod": "test", "recipe_types": {
                  "mod:free": { "mode": "hand", "cost": 0.0 }
                }}
                """);
        Estimates est = new Estimates(k, reg);

        // Support cost is floored at 0.01 before dividing by output count.
        assertEquals(0.005, est.of("mod:water"), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, est.of("mod:ghost"));
    }

    @Test
    void propagatesMultiStepCostsAndUnevenIngredientCounts() {
        Knowledge k = new Knowledge();
        k.addSource("mod:log", new Source(Source.Kind.BLOCK, "mod:log", 1.0, 4.0));
        k.addSource("mod:coal_coke", new Source(Source.Kind.BLOCK, "mod:coke", 1.0, 2.0));
        k.addSource("mod:charcoal", new Source(Source.Kind.BLOCK, "mod:charcoal", 1.0, 1.0));

        k.addRecipe(new Recipe("r:plank", "mod:craft",
                List.of(Ingredient.of(1, "mod:log")), "mod:plank", 4));
        // Uneven alternative counts: 1 coal_coke (cost 2.0) vs 4 charcoal (cost 4.0).
        k.addRecipe(new Recipe("r:steel", "mod:blast",
                List.of(
                        Ingredient.of(2, "mod:plank"),
                        new Ingredient(List.of("mod:coal_coke", "mod:charcoal"), 1, List.of(1, 4))),
                "mod:steel", 1));

        AdapterRegistry reg = adaptersWith("""
                { "mod": "test", "recipe_types": {
                  "mod:craft": { "mode": "hand", "cost": 1.0 },
                  "mod:blast": { "mode": "hand", "cost": 3.0 }
                }}
                """);
        Estimates est = new Estimates(k, reg);

        // plank = (1.0 + 4.0) / 4 = 1.25
        assertEquals(1.25, est.of("mod:plank"), 1e-9);
        // steel = (3.0 + 2 * 1.25 + min(1 * 2.0, 4 * 1.0)) / 1 = 7.5
        assertEquals(7.5, est.of("mod:steel"), 1e-9);
    }

    @Test
    void pricesExtraOutputsFromSameRecipe() {
        Knowledge k = new Knowledge();
        k.addSource("mod:oil", new Source(Source.Kind.BLOCK, "mod:oil", 1.0, 4.0));
        k.addRecipe(new Recipe("r:distill", "mod:distill",
                List.of(Ingredient.of(1, "mod:oil")),
                "mod:diesel", 2, 0, List.of(), List.of(),
                List.of(Ingredient.of(4, "mod:acid"))));

        AdapterRegistry reg = adaptersWith("""
                { "mod": "test", "recipe_types": {
                  "mod:distill": { "mode": "hand", "cost": 2.0 }
                }}
                """);
        Estimates est = new Estimates(k, reg);

        // diesel = (2.0 + 4.0) / 2 = 3.0
        assertEquals(3.0, est.of("mod:diesel"), 1e-9);
        // acid = diesel * outputCount / extra.count() = 3.0 * 2 / 4 = 1.5
        assertEquals(1.5, est.of("mod:acid"), 1e-9);
    }

    @Test
    void recipeCyclesSettleWithoutLooping() {
        Knowledge k = new Knowledge();
        k.addSource("mod:a", new Source(Source.Kind.BLOCK, "mod:a", 1.0, 10.0));
        k.addRecipe(new Recipe("r:a_to_b", "mod:craft", List.of(Ingredient.of(1, "mod:a")), "mod:b", 1));
        k.addRecipe(new Recipe("r:b_to_a", "mod:craft", List.of(Ingredient.of(1, "mod:b")), "mod:a", 1));
        k.addRecipe(new Recipe("r:x_to_y", "mod:craft", List.of(Ingredient.of(1, "mod:x")), "mod:y", 1));
        k.addRecipe(new Recipe("r:y_to_x", "mod:craft", List.of(Ingredient.of(1, "mod:y")), "mod:x", 1));

        AdapterRegistry reg = adaptersWith("""
                { "mod": "test", "recipe_types": {
                  "mod:craft": { "mode": "hand", "cost": 1.0 }
                }}
                """);
        Estimates est = new Estimates(k, reg);

        assertEquals(10.0, est.of("mod:a"), 1e-9);
        assertEquals(11.0, est.of("mod:b"), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, est.of("mod:x"));
        assertEquals(Double.POSITIVE_INFINITY, est.of("mod:y"));
    }

    @Test
    void unlockedByFindsTransitiveAndExtraOutputsWithoutRepeatingSourcedItems() {
        Knowledge k = new Knowledge();
        k.addSource("mod:iron", new Source(Source.Kind.BLOCK, "mod:iron", 1.0, 5.0));
        k.addRecipe(new Recipe("r:distill", "mod:distill",
                List.of(Ingredient.of(1, "mod:crude"), Ingredient.of(1, "mod:iron")),
                "mod:fuel", 1, 0, List.of(), List.of(),
                List.of(Ingredient.of(1, "mod:tar"))));
        k.addRecipe(new Recipe("r:asphalt", "mod:distill",
                List.of(Ingredient.of(1, "mod:tar")),
                "mod:asphalt", 1));
        k.addRecipe(new Recipe("r:unreachable", "mod:distill",
                List.of(Ingredient.of(1, "mod:unobtanium")),
                "mod:wonder", 1));

        AdapterRegistry reg = adaptersWith("""
                { "mod": "test", "recipe_types": {
                  "mod:distill": { "mode": "hand", "cost": 1.0 }
                }}
                """);
        Estimates est = new Estimates(k, reg);

        Set<String> unlocked = est.unlockedBy(List.of("mod:crude", "mod:iron"));
        assertEquals(Set.of("mod:crude", "mod:fuel", "mod:tar", "mod:asphalt"), unlocked);
        assertFalse(unlocked.contains("mod:iron"));
        assertFalse(unlocked.contains("mod:wonder"));
    }
}
