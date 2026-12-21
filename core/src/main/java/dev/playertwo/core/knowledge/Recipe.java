package dev.playertwo.core.knowledge;

import java.util.List;

/**
 * A mod-agnostic recipe. {@code type} is the registry id of the recipe type
 * (e.g. {@code minecraft:smelting}); {@link dev.playertwo.core.adapter.AdapterRegistry}
 * decides whether and how the companion can perform it. {@code heat} is the temperature
 * the station must reach for this recipe where its data file declares one (Tech Reborn's
 * industrial blast furnace: 1000 for a pottery sherd, 3000 for hot tungstensteel), else 0;
 * a setup whose casing provides heat is then built from a tier that reaches it.
 */
public record Recipe(String id, String type, List<Ingredient> inputs, String output, int outputCount, int heat) {
    public Recipe(String id, String type, List<Ingredient> inputs, String output, int outputCount) {
        this(id, type, inputs, output, outputCount, 0);
    }
}
