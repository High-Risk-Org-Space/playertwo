package dev.playertwo.core.category;

import static dev.playertwo.core.category.Category.*;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.plan.Step;
import java.util.List;

/**
 * Goals compose categories; no goal is a category or an executor
 * (docs/category-regroup-spec.md). This is the executable mapping: every
 * {@link Goal}, planner {@link Step}, {@link Source.Kind} and job name
 * decomposes into stages of the eleven {@link Category categories} plus separate state management only.
 * Prerequisites (item, station, consumables, levels, repair material) are
 * obtained through the one planner, storage first, inside the inventory stage of each composition.
 */
public final class Composition {
    private Composition() {}

    /** One stage of a composition: a category doing a stated piece of work. */
    public record Stage(Category category, String what) {}

    private static Stage s(Category category, String what) { return new Stage(category, what); }

    /** The categories a goal composes, in order. Obtain and enchanting are goals here, never categories. */
    public static List<Stage> of(Goal goal) {
        if (goal instanceof Goal.Obtain o) return List.of(
                s(INVENTORY, "storage first for " + o.count() + " x " + o.item()),
                s(FINDING, "locate the priced source when storage cannot cover it"),
                s(BREAKING, "or fighting, ranching, farming, crafting, placing: whichever source the planner prices cheapest"));
        if (goal instanceof Goal.Follow) return List.of(
                s(STATE_MANAGEMENT, "follow state"), s(NAVIGATION, "repeatedly move to the owner, never teleport"));
        if (goal instanceof Goal.Come) return List.of(
                s(STATE_MANAGEMENT, "come state"), s(NAVIGATION, "move to the owner and stop on arrival"));
        if (goal instanceof Goal.Stay) return List.of(s(STATE_MANAGEMENT, "stay state: hold position"));
        if (goal instanceof Goal.GoTo g) return List.of(
                s(FINDING, "resolve marked place " + g.place()), s(NAVIGATION, "move there"),
                s(STATE_MANAGEMENT, "stay on arrival"));
        if (goal instanceof Goal.Sleep) return List.of(
                s(INVENTORY, "obtain a bed through the planner if none is standing"),
                s(PLACING, "place the bed"), s(INTERACTION, "use the bed, setting respawn"),
                s(STATE_MANAGEMENT, "sleep until waking is allowed"));
        if (goal instanceof Goal.Enchant e) return List.of(
                s(INVENTORY, "obtain item, lapis, table and bookshelves, storage first"
                        + (e.item().isEmpty() ? "" : " for " + e.item())),
                s(NAVIGATION, "go to the enchanting table"),
                s(INTERACTION, "use the enchanting table"
                        + (e.enchantment().isEmpty() ? "" : ", insisting on " + e.enchantment())),
                s(CRAFTING, "wanted outcome not offered: reroll, or anvil-combine a second copy or book"));
        if (goal instanceof Goal.Anvil a) return List.of(
                s(INVENTORY, "obtain item and repair material or second copy, storage first"),
                s(INTERACTION, "use the anvil"), s(CRAFTING, a.combine() ? "combine" : "repair"));
        if (goal instanceof Goal.Grindstone) return List.of(
                s(INVENTORY, "obtain the item"), s(INTERACTION, "use the grindstone"));
        if (goal instanceof Goal.EncodePattern e) return List.of(
                s(INVENTORY, "obtain a blank pattern"), s(CRAFTING, "derive the recipe for " + e.item()),
                s(INTERACTION, "use the pattern provider"));
        if (goal instanceof Goal.Smeltery sm) return List.of(
                s(FINDING, "locate the smeltery controller"), s(NAVIGATION, "go to it"),
                s(INTERACTION, sm.empty() ? "cast the molten contents out" : "read what it holds"),
                s(INVENTORY, "collect the solid output"));
        if (goal instanceof Goal.Sacrifice) return List.of(
                s(INVENTORY, "obtain the dagger"), s(NAVIGATION, "go to the blood altar"),
                s(INTERACTION, "use the altar"), s(USING, "eat to recover health"));
        if (goal instanceof Goal.ChargeOrb) return List.of(
                s(INVENTORY, "obtain the bound orb"), s(NAVIGATION, "go to the blood altar"),
                s(INTERACTION, "put the orb in the altar and take it back out"),
                s(USING, "eat to recover health"));
        if (goal instanceof Goal.Flatten) return List.of(
                s(NAVIGATION, "reach each cell above the mark"), s(BREAKING, "break everything above the marked level"),
                s(INVENTORY, "collect the drops"));
        if (goal instanceof Goal.Refuel) return List.of(
                s(INVENTORY, "obtain fuel"), s(NAVIGATION, "go to each burner"),
                s(INTERACTION, "feed the burner"));
        if (goal instanceof Goal.Unload) return List.of(
                s(NAVIGATION, "go to storage"), s(INVENTORY, "store the surplus, keep tools and armour"));
        if (goal instanceof Goal.Deliver d) return List.of(
                s(INVENTORY, "take " + d.count() + " x " + d.item() + " from pack or storage"),
                s(NAVIGATION, "go to " + d.to()), s(INVENTORY, "hand it over"));
        if (goal instanceof Goal.Scan) return List.of(
                s(FINDING, "locate nearby containers"), s(NAVIGATION, "go to each"),
                s(INVENTORY, "look inside and remember the contents"));
        if (goal instanceof Goal.Explore e) return List.of(
                s(FINDING, "search for " + e.kind()), s(NAVIGATION, "travel the search legs"));
        if (goal instanceof Goal.Retrieve) return List.of(
                s(FINDING, "locate the death spot"), s(NAVIGATION, "go back to it"),
                s(INVENTORY, "pick the dropped things back up"));
        if (goal instanceof Goal.DragonFight) return List.of(
                s(NAVIGATION, "reach the crystals and the perch"), s(BREAKING, "break caged crystals' bars"),
                s(PLACING, "pillar and bridge where needed"), s(USING, "shoot or throw where melee cannot reach"),
                s(FIGHTING, "kill the dragon by its traits"));
        if (goal instanceof Goal.RespawnDragon) return List.of(
                s(CRAFTING, "craft any missing end crystals"), s(NAVIGATION, "go to the exit portal"),
                s(PLACING, "place four crystals on the bedrock edges"));
        if (goal instanceof Goal.Build b) return List.of(
                s(INVENTORY, "obtain all materials aggregated, through the planner"),
                s(NAVIGATION, "go to the anchor"),
                s(PLACING, "place " + b.placements().size() + " cells of " + b.name() + " in layout order"),
                s(INTERACTION, "form the structure with its tool, if the layout needs it"));
        if (goal instanceof Goal.Farm) return List.of(
                s(FARMING, "refused as stated: production is an obtain goal naming item and amount, "
                        + "which the planner may source from farm"));
        if (goal instanceof Goal.Job j) return ofJob(j.job());
        if (goal instanceof Goal.Duty) return List.of(
                s(STATE_MANAGEMENT, "standing orders and schedule state"),
                s(INVENTORY, "each order runs its own composition when due"));
        throw new IllegalArgumentException("goal has no category composition: " + goal);
    }

    /** The categories a planner step composes. Steps are planner nodes, not categories. */
    public static List<Stage> of(Step step) {
        if (step instanceof Step.Gather g) return of(g.source());
        if (step instanceof Step.Craft c) return List.of(
                s(INVENTORY, "inputs and station obtained, storage first"),
                s(NAVIGATION, "go to the station"),
                s(CRAFTING, "run recipe " + c.recipe().id() + " x" + c.runs()
                        + " (smelt, process and repair are craft)"));
        if (step instanceof Step.Build b) return of(b.build());
        throw new IllegalArgumentException("step has no category composition: " + step);
    }

    /** The categories acquiring from one source composes. */
    public static List<Stage> of(Source source) {
        return switch (source.kind()) {
            case BLOCK -> List.of(s(FINDING, "locate " + source.id()), s(NAVIGATION, "reach it"),
                    s(BREAKING, "break it with an adequate tool"), s(INVENTORY, "collect the drops"));
            case MOB -> List.of(s(FINDING, "locate " + source.id()), s(NAVIGATION, "reach it"),
                    s(INVENTORY, "equip adequate weapon and armour first"),
                    s(FIGHTING, "kill it by its traits"), s(INVENTORY, "collect the drops"));
            case INTERACT -> List.of(s(NAVIGATION, "reach " + source.id()),
                    s(RANCHING, "use the held item on it (milk, shear, honey)"),
                    s(INVENTORY, "collect the result"));
            case RANCH -> List.of(s(RANCHING, "lure, pen and breed " + source.id()),
                    s(FIGHTING, "cull the surplus"), s(INVENTORY, "collect the drops"));
            case GROW -> List.of(s(FARMING, "plant, tend, wait for ripeness, harvest " + source.id()),
                    s(INVENTORY, "collect the yield"));
            case FISHING -> List.of(s(NAVIGATION, "reach water"), s(USING, "cast and reel the rod"),
                    s(INVENTORY, "collect the catch"));
            case CHEST, PEER -> List.of(s(NAVIGATION, "go to the storage"),
                    s(INVENTORY, "retrieve from remembered storage or a peer's spares"));
        };
    }

    /** The categories a named job composes. A job name is an order label, never an executor. */
    public static List<Stage> ofJob(String job) {
        return switch (job) {
            case "farm", "sugarcane", "melon", "cocoa", "honey", "grass", "snow" -> List.of(
                    s(FARMING, "tend and harvest ripe plants"), s(INVENTORY, "collect the yield"));
            case "trees", "break", "amethyst" -> List.of(
                    s(FINDING, "locate the blocks"), s(NAVIGATION, "reach them"),
                    s(BREAKING, "break them with an adequate tool"), s(INVENTORY, "collect the drops"));
            case "shear", "milk", "breed" -> List.of(
                    s(RANCHING, job + " the animals"), s(INVENTORY, "collect the result"));
            case "butcher" -> List.of(s(RANCHING, "keep the breeding stock"), s(FIGHTING, "cull the surplus"),
                    s(INVENTORY, "collect the drops"));
            case "fish" -> List.of(s(NAVIGATION, "reach water"), s(USING, "cast and reel the rod"),
                    s(INVENTORY, "collect the catch"));
            case "guard" -> List.of(s(STATE_MANAGEMENT, "guard state"), s(NAVIGATION, "patrol the area"),
                    s(FIGHTING, "kill hostiles that come near"));
            case "collect", "fill", "empty", "provide", "keep", "haul", "sort" -> List.of(
                    s(NAVIGATION, "go between the places"), s(INVENTORY, job + " the items"));
            case "torch" -> List.of(s(FINDING, "find the dark cells"), s(NAVIGATION, "reach them"),
                    s(PLACING, "place torches"));
            case "extinguish" -> List.of(s(FINDING, "find the fire"), s(NAVIGATION, "reach it"),
                    s(BREAKING, "break the burning blocks"), s(USING, "or douse with water"));
            case "use" -> List.of(s(NAVIGATION, "reach the block"), s(INTERACTION, "use it"));
            case "brew", "refuel" -> List.of(
                    s(INVENTORY, "obtain inputs and fuel"), s(CRAFTING, job + " at the station"));
            default -> throw new IllegalArgumentException("job has no category composition: " + job);
        };
    }

    /** Just the categories, in order, without the stage wording. */
    public static List<Category> categoriesOf(Goal goal) {
        return of(goal).stream().map(Stage::category).toList();
    }
}
