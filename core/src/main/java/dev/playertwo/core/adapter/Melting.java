package dev.playertwo.core.adapter;

import dev.playertwo.core.knowledge.Ingredient;
import java.util.*;

/**
 * What can be melted into what, so that a pour can start from solid items: the items are fed to the smeltery behind the
 * faucet and the metal is cast once there is enough of it.
 */
public final class Melting {
    /** The amount one ingot melts to; sizes of this kind cover ingots, raw metals and dusts. */
    private static final int INGOT = 90;
    private final Map<String, TreeMap<Integer, Set<String>>> byFluid = new HashMap<>();

    public void add(String fluid, int amount, Collection<String> items) {
        if (amount > 0) byFluid.computeIfAbsent(fluid, f -> new TreeMap<>()).computeIfAbsent(amount, a -> new TreeSet<>()).addAll(items);
    }

    public void clear() { byFluid.clear(); }

    /**
     * What to melt for a pour of {@code amount}: any of the ingot-sized items, or failing those the most common size, as
     * many as it takes. Never the thing being made.
     */
    public Optional<Ingredient> forPour(String fluid, int amount, String output) {
        var sizes = byFluid.get(fluid);
        if (sizes == null) return Optional.empty();
        int size = sizes.containsKey(INGOT) ? INGOT
                : sizes.entrySet().stream().max(Comparator.comparingInt((Map.Entry<Integer, Set<String>> e) -> e.getValue().size())).orElseThrow().getKey();
        List<String> items = sizes.get(size).stream().filter(i -> !i.equals(output)).toList();
        return items.isEmpty() ? Optional.empty() : Optional.of(new Ingredient(items, (amount + size - 1) / size));
    }
}
