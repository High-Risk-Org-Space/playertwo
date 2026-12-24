package dev.playertwo.core.knowledge;

/**
 * A way to get an item without a recipe.
 * <ul>
 *   <li>BLOCK: break {@code id}; {@code tool} is a tool requirement like {@code pickaxe:stone} (kind:minimum tier).</li>
 *   <li>MOB: kill (or wait on) entity {@code id}; {@code tool} is the weapon requirement
 *       (e.g. {@code sword:stone}) and {@code armour} the armour-set requirement
 *       (e.g. {@code armour:iron}) the planner must ensure before the hunt.</li>
 *   <li>INTERACT: use item {@code tool} on entity/block {@code id}. {@code toolConsumed}
 *       is sampled from the real interaction: bucket/bottle/bowl are transformed
 *       (consumed per action), shears are retained equipment ensured once.</li>
 *   <li>RANCH: breed entity {@code id} with food {@code tool}, grow the young, butcher the surplus
 *       (feathers from a chicken flock, beef from a herd) instead of hunting the wild population out.</li>
 *   <li>GROW: plant seed item {@code tool} as crop block {@code id}, wait for it to ripen, harvest.
 *       Production for a quantified item goal, priced against chest/ripe/wild sources.</li>
 *   <li>CHEST: take from remembered storage.</li>
 *   <li>PEER: borrow a spare from a companion with the same owner.</li>
 * </ul>
 * {@code yield} is the expected item count per action; {@code cost} the relative effort of one action.
 */
public record Source(Kind kind, String id, double yield, double cost, String tool, boolean prospectable, String armour, Search search, java.util.List<String> requires, boolean toolConsumed) {
    /** Step readiness: held-but-not-consumed equipment alternatives (any one)
     *  the planner ensures storage-first before this source executes, for
     *  every step type. Casting declares bucket/water_bucket here instead of
     *  the executor special-casing it. */
    public enum Kind { BLOCK, MOB, INTERACT, RANCH, GROW, FISHING, CHEST, PEER }
    /**
     * How an unseen source is searched for; part of the source declaration,
     * priced honestly (docs/plan-path-source-stability-spec.md).
     * PROSPECT: dig to worldgen level and branch-mine (ore).
     * SURFACE: walk exposed terrain and dig exposed blocks (sand, dirt, logs).
     * WATERSIDE: surface search along water edges (sugar cane).
     * CAST: make the block by fluid contact, then mine it (obsidian from
     * lava + water), searching for the fluids when none is in sight.
     * SEEN: only counted on in sight; no search route.
     */
    public enum Search { PROSPECT, SURFACE, WATERSIDE, CAST, SEEN }
    public Source(Kind kind, String id, double yield, double cost, String tool, boolean prospectable, String armour, Search search, java.util.List<String> requires) {
        this(kind, id, yield, cost, tool, prospectable, armour, search, requires, true);
    }
    public Source(Kind kind, String id, double yield, double cost, String tool, boolean prospectable, String armour, Search search) {
        this(kind, id, yield, cost, tool, prospectable, armour, search, java.util.List.of(), true);
    }
    /** Same source with the sampled tool-consumption fact set. */
    public Source withToolConsumed(boolean consumed) {
        return new Source(kind, id, yield, cost, tool, prospectable, armour, search, requires, consumed);
    }
    public Source(Kind kind, String id, double yield, double cost, String tool, boolean prospectable, String armour) {
        this(kind, id, yield, cost, tool, prospectable, armour, prospectable ? Search.PROSPECT : Search.SEEN);
    }
    public Source(Kind kind, String id, double yield, double cost, String tool, boolean prospectable) { this(kind, id, yield, cost, tool, prospectable, null); }
    public Source(Kind kind, String id, double yield, double cost, String tool) { this(kind, id, yield, cost, tool, false, null); }
    public Source(Kind kind, String id, double yield, double cost) { this(kind, id, yield, cost, null, false, null); }
}
