package dev.playertwo.core.category.interaction;

import java.util.List;
import java.util.Map;

/**
 * Choosing between the three offers on an enchanting table. The table only shows one enchantment per
 * offer (the clue); a higher offer usually means more enchantments at higher levels, so the cost leads
 * and the clue breaks the tie towards enchantments worth having and away from ones that are not.
 */
public final class TableOffers {
    private TableOffers() {}

    /** Clue worth, by enchantment path. Anything unlisted (most modded enchantments) is neutral. */
    private static final Map<String, Integer> WORTH = Map.ofEntries(
            Map.entry("sharpness", 12), Map.entry("efficiency", 12), Map.entry("fortune", 14),
            Map.entry("protection", 12), Map.entry("power", 12), Map.entry("unbreaking", 10),
            Map.entry("silk_touch", 12), Map.entry("looting", 12), Map.entry("feather_falling", 10),
            Map.entry("respiration", 8), Map.entry("aqua_affinity", 8), Map.entry("depth_strider", 10),
            Map.entry("fire_aspect", 6), Map.entry("sweeping_edge", 8), Map.entry("flame", 8),
            Map.entry("infinity", 12), Map.entry("punch", 4), Map.entry("luck_of_the_sea", 10),
            Map.entry("lure", 8), Map.entry("thorns", 2), Map.entry("blast_protection", 4),
            Map.entry("fire_protection", 4), Map.entry("projectile_protection", 4),
            Map.entry("impaling", 6), Map.entry("riptide", 8), Map.entry("loyalty", 10),
            Map.entry("channeling", 10), Map.entry("piercing", 8), Map.entry("multishot", 10),
            Map.entry("quick_charge", 10), Map.entry("density", 8), Map.entry("breach", 8),
            Map.entry("wind_burst", 10), Map.entry("mending", 14),
            Map.entry("smite", -2), Map.entry("bane_of_arthropods", -14), Map.entry("knockback", -6),
            Map.entry("frost_walker", -4), Map.entry("binding_curse", -20), Map.entry("vanishing_curse", -20));

    static int worth(String enchantment) {
        if (enchantment == null) return 0;
        return WORTH.getOrDefault(enchantment.substring(enchantment.indexOf(':') + 1), 0);
    }

    /**
     * Which offer to take, 0-2, or -1 if none can be paid for (or, when {@code wanted} names an
     * enchantment, if no affordable offer shows it as its clue).
     *
     * @param costs  level requirement of each offer; 0 means the table offers nothing there
     * @param clues  the enchantment id each offer shows, or null/empty where it shows none
     * @param wanted enchantment path asked for ("sharpness"), or empty for the best offer going
     */
    public static int choose(int[] costs, List<String> clues, int level, int lapis, String wanted) {
        int best = -1, bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < Math.min(3, costs.length); i++) {
            if (costs[i] <= 0 || level < costs[i] || lapis < i + 1) continue;
            String clue = i < clues.size() ? clues.get(i) : null;
            if (wanted != null && !wanted.isEmpty()) {
                if (clue == null || !clue.substring(clue.indexOf(':') + 1).equals(wanted)) continue;
                // The asked-for enchantment at the highest offer that shows it.
                if (i > best) best = i;
                continue;
            }
            int score = costs[i] + worth(clue);
            if (score > bestScore || score == bestScore && i > best) { best = i; bestScore = score; }
        }
        return best;
    }
}
