package dev.playertwo.core.knowledge;

import java.util.*;

/**
 * Everything the companion knows about how items come to exist. The platform layer fills it
 * from the live registries (recipes, loot tables, tags) of whatever mods are loaded, so unknown
 * mods work without bespoke code as long as they use standard data-driven recipes and loot.
 */
public final class Knowledge {
    private final Map<String, List<Recipe>> byOutput = new HashMap<>();
    private final Map<String, List<Source>> sources = new HashMap<>();
    private final Map<String, List<String>> tags = new HashMap<>();

    private int revision;

    public void addRecipe(Recipe r) {
        revision++;
        byOutput.computeIfAbsent(r.output(), k -> new ArrayList<>()).add(r);
        // A run's further results are ways to obtain those items too: the distillation
        // tower is how a sulfuric acid cell exists, even though diesel is its first output.
        for (Ingredient extra : r.extraOutputs())
            for (String item : extra.alternatives())
                if (!item.equals(r.output())) byOutput.computeIfAbsent(item, k -> new ArrayList<>()).add(r);
    }

    public void addSource(String item, Source s) { revision++; sources.computeIfAbsent(item, k -> new ArrayList<>()).add(s); }

    public void clearSources(String item) { revision++; sources.remove(item); }

    /** Item tag membership as the platform registry reports it ("#minecraft:logs" -> every log, modded included). */
    public void addTag(String tag, List<String> items) { tags.put(tag, List.copyOf(items)); }
    public List<String> tagItems(String tag) { return tags.getOrDefault(tag, List.of()); }

    /** Changes whenever what is known does, so anything worked out from it can be redone. */
    public int revision() { return revision; }

    private Object derived;
    private int derivedAt = -1;

    /** Something worked out from all of this, kept until it changes (every planner shares it). */
    @SuppressWarnings("unchecked")
    public synchronized <T> T derived(java.util.function.Supplier<T> work) {
        if (derived == null || derivedAt != revision) { derived = work.get(); derivedAt = revision; }
        return (T) derived;
    }

    /** Items some recipe makes. */
    public Set<String> crafted() { return Collections.unmodifiableSet(byOutput.keySet()); }

    /** Items the world gives without a recipe. */
    public Set<String> sourced() { return Collections.unmodifiableSet(sources.keySet()); }

    public List<Recipe> recipesFor(String item) { return byOutput.getOrDefault(item, List.of()); }

    public List<Source> sourcesFor(String item) { return sources.getOrDefault(item, List.of()); }

    /** Every declared source, for habitat derivation over all source kinds. */
    public List<Source> allSources() { return sources.values().stream().flatMap(List::stream).toList(); }

    /** Item -> sources, for sampled-yield grouping (area harvest variants). */
    public Map<String, List<Source>> sourcesByItem() { return Collections.unmodifiableMap(sources); }

    public int recipeCount() { return byOutput.values().stream().mapToInt(List::size).sum(); }

    public void clear() { revision++; byOutput.clear(); sources.clear(); tags.clear(); }
}
