package dev.playertwo.core.work;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The one inventory policy: what the companion keeps on its person, and therefore what is
 * excess to deposit at base, spare to hand a peer, or shed when the pack is full. Every
 * consumer (surplus, spareItems, unpack, toss) derives from this single keep table instead
 * of re-encoding its own counts — the three disagreeing copies let plan inputs and planner
 * spare tools be unloaded, then re-gathered (audit #6).
 *
 * Keep = max of, per item:
 *  - reserved: goal item, plan inputs/stations/tools, build materials, owner-kept items;
 *  - stock rules: player stock rules + GUI restock-mark targets (a marked slot's target
 *    stock is never deposited away and re-fetched);
 *  - role keeps: one scaffold stack, food, torches, arrows (below).
 * Damageable kit is kept by category copy count (below), best copies first: the planner
 * stocks up to four pickaxes total for prospecting (cheap digging + ore tools), so four
 * pickaxe copies are kit, not surplus. Other tool/armour categories keep a spare copy.
 */
public final class InventoryPolicy {
    public static final int KEEP_SCAFFOLD = 64;
    public static final int KEEP_FOOD = 16;
    public static final int KEEP_TORCHES = 32;
    public static final int KEEP_ARROWS = 64;

    private final Map<String, Integer> keep;

    private InventoryPolicy(Map<String, Integer> keep) { this.keep = keep; }

    /**
     * @param reserved   item -> count the current goal/plan/order needs held
     * @param stockRules item -> standing target (stock rules + restock marks)
     * @param scaffold   the scaffold block item currently in use, or null
     */
    public static InventoryPolicy of(Map<String, Integer> reserved, Map<String, Integer> stockRules, String scaffold) {
        Map<String, Integer> keep = new LinkedHashMap<>();
        reserved.forEach((item, n) -> keep.merge(item, n, Math::max));
        stockRules.forEach((item, n) -> keep.merge(item, n, Math::max));
        if (scaffold != null) keep.merge(scaffold, KEEP_SCAFFOLD, Math::max);
        keep.merge("minecraft:torch", KEEP_TORCHES, Math::max);
        keep.merge("minecraft:arrow", KEEP_ARROWS, Math::max);
        return new InventoryPolicy(keep);
    }

    /** Count of {@code item} to keep on the person (0 = all of it is excess). Food is role-kept separately. */
    public int keepOf(String item) { return keep.getOrDefault(item, 0); }

    /** Food is kept by total nutrition-bearing count, not per kind. */
    public int keepFood() { return KEEP_FOOD; }

    /**
     * Damageable copies kept per tool/armour category, best first. Pickaxes: the planner's
     * prospecting kit is four total across adequate tiers, so all four are protected from
     * deposit/spare/toss. Everything else: the best copy plus one spare.
     */
    public int keepCopies(String category) {
        // Prospecting kit (planner) is four pickaxes; other digging kinds
        // keep what default stocking's coverage target can obtain.
        if ("pickaxe".equals(category)) return 4;
        return dev.playertwo.core.category.inventory.DefaultStocking.keepCopies(category, 10);
    }

    /** Excess of {@code item} over policy given {@code held} carried. */
    public int excess(String item, int held) {
        return Math.max(0, held - keepOf(item));
    }
}
