package dev.playertwo.core.knowledge;

import java.util.List;

/**
 * A mod-agnostic recipe. {@code type} is the registry id of the recipe type
 * (e.g. {@code minecraft:smelting}); {@link dev.playertwo.core.adapter.AdapterRegistry}
 * decides whether and how the companion can perform it. {@code heat} is the temperature
 * the station must reach for this recipe where its data file declares one (Tech Reborn's
 * industrial blast furnace: 1000 for a pottery sherd, 3000 for hot tungstensteel), else 0;
 * a setup whose casing provides heat is then built from a tier that reaches it. The same field
 * carries a declared station level where that is what the file states instead (a blood altar
 * recipe's tier, an alchemy table recipe's orb tier, from the pack's shape "level"): the
 * planner then builds the altar layout at that tier, and execution refuses a weaker orb.
 * {@code grid} is the shaped layout where the station reads one (Tech Reborn's rolling
 * machine is a 3x3 crafting grid): nine cells row-major, each the index into
 * {@code inputs} that belongs there or -1 for empty; empty where the station is shapeless.
 * A stack of four in the first slot is not the pattern, and such a machine never starts.
 */
public record Recipe(String id, String type, List<Ingredient> inputs, String output, int outputCount, int heat,
                     List<Integer> grid) {
    public Recipe(String id, String type, List<Ingredient> inputs, String output, int outputCount, int heat) {
        this(id, type, inputs, output, outputCount, heat, List.of());
    }

    public Recipe(String id, String type, List<Ingredient> inputs, String output, int outputCount) {
        this(id, type, inputs, output, outputCount, 0, List.of());
    }
}
