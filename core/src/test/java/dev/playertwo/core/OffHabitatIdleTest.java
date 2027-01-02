package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Knowledge;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.knowledge.ToolCatalog;
import dev.playertwo.core.plan.Plan;
import dev.playertwo.core.plan.Planner;
import dev.playertwo.core.plan.Preferences;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class OffHabitatIdleTest {
    @Test
    void unseenOffHabitatStepDetectedWhileExplicitOffHabitatOrderStillPlans() throws IOException {
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) {
            ad.load(r);
        }

        Knowledge knowledge = new Knowledge();
        knowledge.addTag("#playertwo:tool/axe/stone", List.of("minecraft:stone_axe"));
        knowledge.addSource("minecraft:stick", new Source(
                Source.Kind.MOB, "minecraft:witch", 1.0, 6.0, "weapon:wood", false, null, Source.Search.SURFACE, List.of(), false));
        knowledge.addSource("minecraft:cobblestone", new Source(
                Source.Kind.BLOCK, "minecraft:stone", 1.0, 2.0, "pickaxe:wood", true, null, Source.Search.PROSPECT, List.of(), true));
        knowledge.addSource("minecraft:ghast_tear", new Source(
                Source.Kind.MOB, "minecraft:ghast", 0.5, 9.0, "weapon:stone"));
        knowledge.addRecipe(new Recipe(
                "minecraft:stone_axe", "minecraft:crafting",
                List.of(
                        Ingredient.of(3, "minecraft:cobblestone"),
                        Ingredient.of(2, "minecraft:stick")),
                "minecraft:stone_axe", 1, 0, List.of(), List.of()));

        SeenIndex seen = new SeenIndex();
        seen.setBlocked(Set.of("minecraft:witch", "minecraft:stone", "minecraft:ghast"));

        Planner planner = new Planner(knowledge, ad, new Preferences(), new ToolCatalog(), seen);

        // Unseen off-habitat mob hunt (witch for sticks) is still plannable via offHabitatFactor,
        // and must be flagged by hasUnseenOffHabitatStep so idle/stocking chores skip it in the End.
        Plan axePlan = planner.plan("minecraft:stone_axe", 1, Map.of("minecraft:cobblestone", 3, "minecraft:iron_sword", 1));
        assertTrue(axePlan.feasible(), "stone_axe falls back via offHabitatFactor when witch is the only stick source: " + axePlan.steps());
        assertTrue(planner.hasUnseenOffHabitatStep(axePlan), "idle/stocking must reject unseen off-habitat witch hunt: " + axePlan.steps());

        // Explicit Goal.Obtain("minecraft:ghast_tear", 1) keeps planning via offHabitatFactor.
        Plan ghastPlan = planner.plan("minecraft:ghast_tear", 1, Map.of("minecraft:iron_sword", 1, "minecraft:bow", 1, "minecraft:arrow", 64));
        assertTrue(ghastPlan.feasible(), "explicit off-habitat ghast_tear order must keep working: " + ghastPlan.steps());
        assertTrue(planner.hasUnseenOffHabitatStep(ghastPlan));
    }
}
