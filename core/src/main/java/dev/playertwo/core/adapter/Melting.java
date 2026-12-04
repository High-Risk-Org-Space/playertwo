package dev.playertwo.core.adapter;

import dev.playertwo.core.knowledge.Ingredient;
import java.util.*;

/**
 * What a smeltery does: which items melt into which fluid and how hot that needs to be, what the fluids alloy into, and
 * what can serve as fuel. Used to plan a pour that starts from solid items.
 */
public final class Melting {
    /** The amount one ingot melts to; sizes of this kind cover ingots, raw metals and dusts. */
    private static final int INGOT = 90;

    public record Part(String fluid, int amount) {}
    private record Alloy(List<Part> inputs, Part result, int temperature) {}

    /** What to put in for a pour: the solid items, every fluid they pass through, and the heat needed. */
    public record Plan(List<Ingredient> melts, Set<String> fluids, int temperature) {}

    private final Map<String, TreeMap<Integer, Set<String>>> byFluid = new HashMap<>();
    private final Map<String, Integer> heat = new HashMap<>();
    private final Map<String, Set<String>> meltsInto = new HashMap<>();
    private final Map<String, Integer> fuels = new HashMap<>();
    private final List<Alloy> alloys = new ArrayList<>();

    public void add(String fluid, int amount, Collection<String> items, int temperature) {
        if (amount <= 0 || items.isEmpty()) return;
        byFluid.computeIfAbsent(fluid, f -> new TreeMap<>()).computeIfAbsent(amount, a -> new TreeSet<>()).addAll(items);
        heat.merge(fluid, temperature, Math::max);
        items.forEach(i -> meltsInto.computeIfAbsent(i, k -> new HashSet<>()).add(fluid));
    }

    public void alloy(List<Part> inputs, Part result, int temperature) {
        if (!inputs.isEmpty() && result.amount() > 0) alloys.add(new Alloy(List.copyOf(inputs), result, temperature));
    }

    public void fuel(String fluid, int temperature) { fuels.merge(fluid, temperature, Math::max); }

    /** How hot this fuel burns; 0 if it isn't one. */
    public int fuelTemperature(String fluid) { return fuels.getOrDefault(fluid, 0); }

    /** Whether putting this item back in would give the fluid again, so that casting it loses nothing for good. */
    public boolean meltsBack(String item, String fluid) { return meltsInto.getOrDefault(item, Set.of()).contains(fluid); }

    /** What would form by itself if these fluids shared a tank. */
    public Set<String> forms(Collection<String> together) {
        Set<String> out = new TreeSet<>();
        for (Alloy a : alloys)
            if (a.inputs().stream().allMatch(p -> together.contains(p.fluid()))) out.add(a.result().fluid());
        return out;
    }

    public void clear() { byFluid.clear(); heat.clear(); meltsInto.clear(); fuels.clear(); alloys.clear(); }

    /**
     * Every way to get the fluid: melting something that gives it, and melting the parts of each alloy that makes it.
     * All are offered, since what melts straight into an alloy may be nothing that can be had here.
     */
    public List<Plan> forPour(String fluid, int amount, String output) {
        List<Plan> ways = new ArrayList<>();
        solid(fluid, amount, output).ifPresent(i -> ways.add(new Plan(List.of(i), Set.of(fluid), heat.get(fluid))));
        for (Alloy a : alloys) {
            if (!a.result().fluid().equals(fluid)) continue;
            int batches = (amount + a.result().amount() - 1) / a.result().amount();
            List<Ingredient> melts = new ArrayList<>();
            Set<String> through = new TreeSet<>(Set.of(fluid));
            int temperature = a.temperature();
            for (Part p : a.inputs()) {
                var in = solid(p.fluid(), p.amount() * batches, output);
                if (in.isEmpty()) break;
                melts.add(in.get());
                through.add(p.fluid());
                temperature = Math.max(temperature, heat.get(p.fluid()));
            }
            if (melts.size() == a.inputs().size()) ways.add(new Plan(List.copyOf(melts), through, temperature));
        }
        return ways;
    }

    /**
     * What to melt for {@code amount} of a fluid: any of the ingot-sized items, or failing those the most common size, as
     * many as it takes. Never the thing being made.
     */
    private Optional<Ingredient> solid(String fluid, int amount, String output) {
        var sizes = byFluid.get(fluid);
        if (sizes == null) return Optional.empty();
        int size = sizes.containsKey(INGOT) ? INGOT
                : sizes.entrySet().stream().max(Comparator.comparingInt((Map.Entry<Integer, Set<String>> e) -> e.getValue().size())).orElseThrow().getKey();
        List<String> items = sizes.get(size).stream().filter(i -> !i.equals(output)).toList();
        return items.isEmpty() ? Optional.empty() : Optional.of(new Ingredient(items, (amount + size - 1) / size));
    }
}
