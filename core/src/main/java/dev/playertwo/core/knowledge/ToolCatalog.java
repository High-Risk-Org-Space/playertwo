package dev.playertwo.core.knowledge;

import java.util.*;

/**
 * Which items satisfy a tool requirement such as {@code pickaxe:stone} (a pickaxe of at least stone tier).
 * Vanilla tools are built in; the platform registers modded tools it discovers (any pickaxe/axe/... with a tier).
 */
public final class ToolCatalog {
    public static final List<String> TIERS = List.of("wood", "stone", "iron", "diamond", "netherite");
    private static final List<String> VANILLA_PREFIX = List.of("wooden", "stone", "iron", "diamond", "netherite");
    private static final List<String> KINDS = List.of("pickaxe", "axe", "shovel", "hoe", "sword");
    /** Kinds that dig/break by material type: default stocking keeps one of each plus spare coverage. */
    public static final List<String> DIGGING_KINDS = List.of("pickaxe", "axe", "shovel", "hoe", "shears");
    /** Armour slots are equipment kinds too, so {@code helmet:iron} names a requirement the
     *  same way {@code pickaxe:iron} does. Tier ladder maps onto armour materials:
     *  wood=leather, stone=chainmail/golden, iron, diamond, netherite. */
    public static final List<String> ARMOUR_SLOTS = List.of("helmet", "chestplate", "leggings", "boots");
    private static final List<String> ARMOUR_PREFIX = List.of("leather", "chainmail", "iron", "diamond", "netherite");

    /** kind -> tier index -> items (insertion order keeps kindOf deterministic) */
    private final Map<String, List<Set<String>>> tools = new LinkedHashMap<>();

    public ToolCatalog() {
        for (String kind : KINDS) {
            for (int t = 0; t < TIERS.size(); t++) register(kind, t, "minecraft:" + VANILLA_PREFIX.get(t) + "_" + kind);
        }
        register("shears", 0, "minecraft:shears"); // sampled shears-gated drops declare shears:wood
        // Weapon adequacy is not sword-only: axes are weapons at their tier, trident mid-tier.
        for (int t = 0; t < TIERS.size(); t++) {
            register("weapon", t, "minecraft:" + VANILLA_PREFIX.get(t) + "_sword");
            register("weapon", t, "minecraft:" + VANILLA_PREFIX.get(t) + "_axe");
        }
        register("weapon", 2, "minecraft:trident");
        // Shears are a tool kind like any other: sources whose loot only shears
        // yield require them, and the planner obtains them the same way.
        register("shears", 0, "minecraft:shears");
        for (String slot : ARMOUR_SLOTS) {
            for (int t = 0; t < TIERS.size(); t++) register(slot, t, "minecraft:" + ARMOUR_PREFIX.get(t) + "_" + slot);
            register(slot, 1, "minecraft:golden_" + slot);
        }
    }

    public void register(String kind, int tier, String item) {
        var byTier = tools.computeIfAbsent(kind, k -> {
            List<Set<String>> l = new ArrayList<>();
            for (int i = 0; i < TIERS.size(); i++) l.add(new LinkedHashSet<>());
            return l;
        });
        byTier.get(Math.max(0, Math.min(tier, TIERS.size() - 1))).add(item);
    }

    /** Items meeting {@code requirement}, weakest tier first ("any" kind matches nothing: no tool needed). */
    public List<String> acceptable(String requirement) {
        String[] p = requirement.split(":");
        String kind = p[0];
        int min = p.length > 1 ? Math.max(0, TIERS.indexOf(p[1])) : 0;
        var byTier = tools.get(kind);
        if (byTier == null) return List.of();
        List<String> out = new ArrayList<>();
        for (int t = min; t < byTier.size(); t++) out.addAll(byTier.get(t));
        return out;
    }

    /** Items of exactly one tier of a kind (the cheap digging tools, not the ore tool). */
    public List<String> atTier(String kind, int tier) {
        var byTier = tools.get(kind);
        if (byTier == null || tier < 0 || tier >= byTier.size()) return List.of();
        return List.copyOf(byTier.get(tier));
    }

    /** Highest tier with a registered item of {@code kind}, or -1. */
    public int maxTier(String kind) {
        var byTier = tools.get(kind);
        if (byTier == null) return -1;
        for (int t = byTier.size() - 1; t >= 0; t--) if (!byTier.get(t).isEmpty()) return t;
        return -1;
    }

    /** Tool category ({@code "pickaxe"}, {@code "axe"}, etc.) for a known tool, or {@code null}. */
    public String kindOf(String item) {
        // Deterministic: an axe is a digging kind first, a weapon second.
        for (String kind : DIGGING_KINDS) {
            var byTier = tools.get(kind);
            if (byTier != null) for (var set : byTier) if (set.contains(item)) return kind;
        }
        for (var e : tools.entrySet()) {
            for (var set : e.getValue()) if (set.contains(item)) return e.getKey();
        }
        return null;
    }

    /** Tier index (0 = wood .. 4 = netherite) for a known tool, or {@code -1}. */
    public int tierOf(String item) {
        for (var byTier : tools.values()) {
            for (int t = 0; t < byTier.size(); t++) if (byTier.get(t).contains(item)) return t;
        }
        return -1;
    }
}
