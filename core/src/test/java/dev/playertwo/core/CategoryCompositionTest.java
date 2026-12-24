package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.brain.Body;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.category.Category;
import dev.playertwo.core.category.ComponentMap;
import dev.playertwo.core.category.Composition;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.plan.Step;
import dev.playertwo.core.work.Jobs;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Falsifiers for the category regroup (docs/category-regroup-spec.md): exactly
 * eleven categories plus separate state management, goals compose them, no
 * enchanting/obtain/build category or executor above the interaction dispatch, and every component class
 * is mapped. Varied per category, not one example.
 */
class CategoryCompositionTest {

    @Test
    void exactlyElevenCategoriesPlusStateAndNoneGoalNamed() {
        assertEquals(12, Category.values().length);
        assertEquals(List.of("Navigation", "Breaking", "Placing", "Finding", "Fighting", "Ranching",
                        "Farming", "Crafting", "Inventory", "Using", "Interaction", "State management"),
                java.util.Arrays.stream(Category.values()).map(Category::label).toList());
        for (Category c : Category.values()) {
            assertFalse(c.name().contains("ENCHANT"), c + " is a goal, not a category");
            assertFalse(c.name().contains("OBTAIN"), c + " is a goal, not a category");
            assertFalse(c.name().contains("BUILD"), c + " is placing driven by a layout, not a category");
            assertFalse(c.covers().isBlank(), c + " must say what it covers");
        }
    }

    /** One instance of every Goal type; count checked against the sealed hierarchy. */
    private static List<Goal> everyGoal() {
        return List.of(
                new Goal.Obtain("minecraft:dirt", 64), new Goal.Follow(), new Goal.Come(), new Goal.Stay(),
                new Goal.Sleep(), new Goal.Flatten(), new Goal.Refuel(), new Goal.Sacrifice(1000),
                new Goal.ChargeOrb(1000), new Goal.Smeltery(true), new Goal.Farm(), new Goal.Unload(),
                new Goal.Deliver("minecraft:apple", 2, "owner"), new Goal.GoTo("home"),
                new Goal.Job("breed", 16), new Goal.Duty(), new Goal.Scan(), new Goal.DragonFight(),
                new Goal.RespawnDragon(), new Goal.Enchant("minecraft:diamond_sword", "sharpness"),
                new Goal.Anvil("minecraft:iron_pickaxe", true), new Goal.Grindstone("minecraft:bow"),
                new Goal.EncodePattern("minecraft:iron_ingot"),
                new Goal.Build("shelter", List.of(new Goal.Placement(0, 0, 0, "minecraft:oak_planks"))),
                new Goal.Explore("stronghold", 0), new Goal.Retrieve("minecraft:overworld", 1, 64, 1, new Goal.Follow()));
    }

    @Test
    void everyGoalComposesCategoriesOnly() {
        assertEquals(Goal.class.getPermittedSubclasses().length, everyGoal().size(),
                "a new Goal type needs a composition instance here");
        Set<Category> seen = EnumSet.noneOf(Category.class);
        for (Goal g : everyGoal()) {
            List<Composition.Stage> stages = Composition.of(g);
            assertFalse(stages.isEmpty(), g + " has no composition");
            for (Composition.Stage stage : stages) {
                assertNotNull(stage.category(), g.toString());
                assertFalse(stage.what().isBlank(), g + " stage must say what it does");
                seen.add(stage.category());
            }
        }
        assertEquals(EnumSet.allOf(Category.class), seen,
                "goal compositions together must exercise every category");
    }

    @Test
    void enchantingAndObtainAreCompositionsNotCategories() {
        assertEquals(List.of(Category.INVENTORY, Category.NAVIGATION,
                        Category.INTERACTION, Category.CRAFTING),
                Composition.categoriesOf(new Goal.Enchant("minecraft:diamond_sword", "sharpness")));
        assertEquals(List.of(Category.INVENTORY, Category.FINDING, Category.BREAKING),
                Composition.categoriesOf(new Goal.Obtain("minecraft:dirt", 64)));
        // Varied interaction goals share the one category.
        for (Goal g : List.of(new Goal.Sleep(), new Goal.Anvil("", false),
                new Goal.Grindstone(""), new Goal.EncodePattern("minecraft:stone")))
            assertTrue(Composition.categoriesOf(g).contains(Category.INTERACTION), g.toString());
        assertEquals(List.of(Category.INVENTORY, Category.PLACING,
                        Category.INTERACTION, Category.STATE_MANAGEMENT),
                Composition.categoriesOf(new Goal.Sleep()));
    }

    @Test
    void stateAndNavigationGoals() {
        assertEquals(List.of(Category.STATE_MANAGEMENT, Category.NAVIGATION),
                Composition.categoriesOf(new Goal.Follow()));
        assertEquals(List.of(Category.STATE_MANAGEMENT, Category.NAVIGATION),
                Composition.categoriesOf(new Goal.Come()));
        assertEquals(List.of(Category.STATE_MANAGEMENT), Composition.categoriesOf(new Goal.Stay()));
        assertTrue(Composition.categoriesOf(new Goal.Explore("fortress", 0))
                .containsAll(List.of(Category.FINDING, Category.NAVIGATION)));
        assertTrue(Composition.categoriesOf(new Goal.DragonFight())
                .containsAll(List.of(Category.NAVIGATION, Category.BREAKING, Category.PLACING,
                        Category.USING, Category.FIGHTING)));
    }

    @Test
    void everySourceKindStepAndJobComposes() {
        for (Source.Kind kind : Source.Kind.values()) {
            List<Composition.Stage> stages = Composition.of(new Source(kind, "minecraft:thing", 1, 1));
            assertFalse(stages.isEmpty(), kind + " has no composition");
        }
        assertEquals(Category.RANCHING, Composition.of(new Source(Source.Kind.RANCH, "minecraft:cow", 1, 1))
                .get(0).category());
        assertEquals(Category.FARMING, Composition.of(new Source(Source.Kind.GROW, "minecraft:wheat", 1, 1))
                .get(0).category());
        assertTrue(Composition.of(new Source(Source.Kind.MOB, "minecraft:zombie", 1, 1)).stream()
                .anyMatch(s -> s.category() == Category.FIGHTING));
        assertTrue(Composition.of(new Source(Source.Kind.CHEST, "storage", 1, 1)).stream()
                .anyMatch(s -> s.category() == Category.INVENTORY));

        Recipe smelt = new Recipe("ingot", "minecraft:smelting",
                List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1);
        assertTrue(Composition.of(new Step.Craft(smelt, 3, null)).stream()
                .anyMatch(s -> s.category() == Category.CRAFTING),
                "smelting is crafting, not its own category");
        assertTrue(Composition.of(new Step.Build(new Goal.Build("portal",
                        List.of(new Goal.Placement(0, 0, 0, "minecraft:obsidian", true))))).stream()
                .anyMatch(s -> s.category() == Category.PLACING));
        assertEquals(Step.class.getPermittedSubclasses().length, 3,
                "a new Step type needs a composition");

        for (String job : Jobs.ALL) assertFalse(Composition.ofJob(job).isEmpty(), job);
        assertThrows(IllegalArgumentException.class, () -> Composition.ofJob("enchant"));
        assertThrows(IllegalArgumentException.class, () -> Composition.ofJob("obtain"));
    }

    @Test
    void interactionDispatchRoutesByStation() {
        List<String> calls = new java.util.ArrayList<>();
        Body body = new Body() {
            public java.util.Map<String, Integer> inventory() { return java.util.Map.of(); }
            public Status gather(String item, int count, Source source) { return Status.FAILED; }
            public Status craft(Recipe recipe, int runs,
                                dev.playertwo.core.adapter.RecipeSupport support) { return Status.FAILED; }
            public Status followOwner(double d) { return Status.FAILED; }
            public Status stay() { return Status.FAILED; }
            public void say(String message) {}
            @Override public Status enchant(String item, String enchantment) {
                calls.add("table:" + item + ":" + enchantment); return Status.SUCCESS;
            }
            @Override public Status anvil(String item, boolean combine) {
                calls.add("anvil:" + item + ":" + combine); return Status.SUCCESS;
            }
            @Override public Status grindstone(String item) {
                calls.add("grindstone:" + item); return Status.SUCCESS;
            }
            @Override public Status sleep() { calls.add("bed"); return Status.SUCCESS; }
        };
        assertEquals(Status.SUCCESS, body.interact("enchanting_table", "sword", "sharpness"));
        assertEquals(Status.SUCCESS, body.interact("anvil", "sword", "combine"));
        assertEquals(Status.SUCCESS, body.interact("anvil", "sword", "repair"));
        assertEquals(Status.SUCCESS, body.interact("grindstone", "bow", ""));
        assertEquals(Status.SUCCESS, body.interact("bed", "", ""));
        assertEquals(Status.FAILED, body.interact("enchanting", "sword", ""),
                "a goal name is not a station");
        assertEquals(List.of("table:sword:sharpness", "anvil:sword:true", "anvil:sword:false",
                "grindstone:bow", "bed"), calls);
    }

    @Test
    void componentMapCoversExactlyBothSourceTrees() throws IOException {
        Path cwd = Path.of("").toAbsolutePath();
        Path root = Files.isDirectory(cwd.resolve("core/src/main/java")) ? cwd : cwd.getParent();
        Set<String> onDisk = new java.util.TreeSet<>();
        for (String tree : List.of("core/src/main/java", "mc-common/src/main/java")) {
            Path dir = root.resolve(tree);
            assertTrue(Files.isDirectory(dir), "source tree missing: " + dir);
            try (var walk = Files.walk(dir)) {
                walk.filter(p -> p.toString().endsWith(".java"))
                        .forEach(p -> onDisk.add(root.relativize(p).toString().replace('\\', '/')));
            }
        }
        Set<String> mapped = ComponentMap.BY_PATH.keySet();
        assertEquals(onDisk, mapped,
                "unmapped: " + diff(onDisk, mapped) + " stale: " + diff(mapped, onDisk));
        for (ComponentMap.Component component : ComponentMap.ALL) {
            assertTrue(component.path().endsWith("/" + component.className() + ".java"), component.path());
            assertFalse(component.note().isBlank(), component.path());
        }
        // Ranching and farming executors still live inside the spanning
        // EntityBody/WorkRunner (split pending PRs #208/#209); every other
        // category has at least one component of its own.
        Set<Category> withComponents = ComponentMap.ALL.stream()
                .filter(c -> c.placement() instanceof ComponentMap.Placement.Of)
                .map(c -> ((ComponentMap.Placement.Of) c.placement()).category())
                .collect(Collectors.toSet());
        assertTrue(withComponents.containsAll(EnumSet.complementOf(
                EnumSet.of(Category.RANCHING, Category.FARMING))), withComponents.toString());
    }

    private static Set<String> diff(Set<String> a, Set<String> b) {
        Set<String> out = new java.util.TreeSet<>(a);
        out.removeAll(b);
        return out;
    }
}
