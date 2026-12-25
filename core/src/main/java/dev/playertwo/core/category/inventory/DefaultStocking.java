package dev.playertwo.core.category.inventory;

import dev.playertwo.core.knowledge.ToolCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * Default stocking (docs/default-stocking-spec.md): the Inventory
 * category's standing kit assessment. Stock is durability coverage
 * over every adequate copy of a digging kind, counting all adequate
 * tiers together; the target is one full tool plus spare coverage
 * sized by replacement cost, never a fixed copy count. This class
 * only assesses — obtaining is the planner's ordinary job
 * (storage-first withdraw, peer spare, craft/gather), and depositing
 * excess is the inventory policy's.
 */
public final class DefaultStocking {
    private DefaultStocking() {}

    /** One carried or stored tool copy. {@code durabilityLeft} is a fraction 0..1. */
    public record Copy(String item, String kind, int tier, double durabilityLeft) {}

    /**
     * A kind below its coverage target.
     *
     * @param copies fresh copies to obtain to restore coverage
     * @param withdraw of those, how many remembered storage already holds
     *                 (withdrawn before any craft/gather, by planner order)
     */
    public record Need(String kind, int adequateTier, double coverage, double targetCoverage,
                       int copies, int withdraw, String reason) {}

    /** Stone tier: adequate for every digging job short of ore-tier requirements. */
    public static final int ADEQUATE_TIER = 1;

    /**
     * Spare coverage beyond one full tool, from replacement cost (the
     * planner's cost to obtain one more adequate copy here and now, in
     * its action-cost units). Cheap replacement bridges a short gap;
     * expensive replacement carries up to a second full tool.
     */
    public static double targetCoverage(double replacementCost) {
        if (!Double.isFinite(replacementCost) || replacementCost < 0) replacementCost = 0;
        return 1.0 + Math.max(0.34, Math.min(1.0, replacementCost / (replacementCost + 10.0)));
    }

    /** Adequate tier for a kind: stone where such a tool exists, else the best registered (shears). */
    public static int adequateTier(ToolCatalog catalog, String kind) {
        return Math.min(ADEQUATE_TIER, Math.max(0, catalog.maxTier(kind)));
    }

    /** Durability coverage of {@code kind}: adequate copies only, all adequate tiers summed. */
    public static double coverage(ToolCatalog catalog, String kind, List<Copy> held) {
        int adequate = adequateTier(catalog, kind);
        double sum = 0;
        for (Copy c : held) if (c.kind().equals(kind) && c.tier() >= adequate)
            sum += Math.max(0, Math.min(1, c.durabilityLeft()));
        return sum;
    }

    /**
     * Assess every digging kind. {@code replacementCost} prices one more
     * adequate copy of a kind (planner plan cost; infinite/NaN when no
     * route is known — then only a missing kind is reported, since a
     * spare that cannot be obtained must not block work).
     * {@code stored} is remembered storage counts by item.
     */
    public static List<Need> assess(ToolCatalog catalog, List<Copy> held,
                                    Map<String, Integer> stored,
                                    ToDoubleFunction<String> replacementCost) {
        List<Need> needs = new ArrayList<>();
        for (String kind : ToolCatalog.DIGGING_KINDS) {
            List<Copy> copies = held.stream().filter(c -> c.kind().equals(kind)).toList();
            int adequate = adequateTier(catalog, kind);
            double coverage = coverage(catalog, kind, held);
            // A lone wooden tool is still a tool: its remaining durability
            // counts toward coverage even though the spare obtained is
            // stone-tier-or-better where reachable.
            if (coverage == 0 && !copies.isEmpty())
                coverage = copies.stream().mapToDouble(c -> Math.max(0, Math.min(1, c.durabilityLeft()))).sum();
            int storedAdequate = catalog.acceptable(kind + ":" + ToolCatalog.TIERS.get(adequate))
                    .stream().mapToInt(i -> stored.getOrDefault(i, 0)).sum();
            if (copies.isEmpty()) {
                needs.add(new Need(kind, adequate, 0, targetCoverage(0), 1,
                        Math.min(1, storedAdequate),
                        "no " + kind + " held: stock one adequate copy"
                                + (storedAdequate > 0 ? " from storage" : "")));
                continue;
            }
            double cost = replacementCost.applyAsDouble(kind);
            if (!Double.isFinite(cost)) continue; // no known replacement route: work with what is held
            double target = targetCoverage(cost);
            // A fresh full tool needs no spare expedition: spare coverage
            // is restored when coverage drops below one full tool
            // (worn/broken), sized by replacement cost. Expensive
            // replacement in a resource-poor place must not send the
            // companion searching for a spare it does not yet need
            // (scenario run 51702844299: fresh pickaxe, oak search).
            if (coverage >= 1.0 - 1e-9) continue;
            // Half-copy tolerance: one fresh copy overshooting the target
            // is enough; only expensive replacement justifies a second.
            int obtain = Math.max(1, (int) Math.ceil(target - coverage - 0.5));
            needs.add(new Need(kind, adequate, coverage, target, obtain,
                    Math.min(obtain, storedAdequate),
                    kind + " coverage " + String.format("%.2f", coverage)
                            + " below target " + String.format("%.2f", target)
                            + " (replacement cost " + String.format("%.1f", cost) + ")"
                            + (storedAdequate > 0 ? ": withdraw spare from storage first" : ": craft/gather spare")));
        }
        // Missing kinds before spares: a working kit first, coverage second.
        needs.sort(java.util.Comparator.comparingInt(n -> n.coverage() == 0 ? 0 : 1));
        return needs;
    }

    /**
     * Copies of a kind the inventory policy keeps on the person: enough
     * fresh copies to hold target coverage, so deposit never unloads a
     * spare stocking just obtained. Derived from the same target, not
     * a per-kind count table.
     */
    public static int keepCopies(String kind, double replacementCost) {
        if (!ToolCatalog.DIGGING_KINDS.contains(kind)) return 2; // best copy plus a spare
        // Worn copy plus the fresh copies restoring target coverage.
        return 1 + (int) Math.ceil(targetCoverage(replacementCost));
    }
}
