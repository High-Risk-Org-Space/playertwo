package dev.playertwo.core.brain;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.survival.Instinct;
import dev.playertwo.core.survival.Vitals;
import dev.playertwo.core.work.Order;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The companion's physical interface to the game. Implemented once per Minecraft version/loader
 * layer; everything above it (planning, goals, chat, LLM) is shared. Each call is a non-blocking
 * step: it is invoked every tick until it returns SUCCESS or FAILED.
 */
public interface Body {
    /**
     * The one primitive dispatch (docs/architecture-spec.md): goals
     * compose primitives, and nothing above the body calls a goal-named
     * executor. The default routes each primitive to the platform
     * implementation behind it — interacting with an enchanting table,
     * anvil or grindstone, sleeping in a bed, emptying a smeltery are all
     * {@link dev.playertwo.core.plan.Primitive.InteractWithBlock}. The
     * goal-named methods below are implementation detail behind this
     * dispatch until the files implementing them (in open PRs #208/#209)
     * split internally.
     */
    default Status execute(dev.playertwo.core.plan.Primitive primitive) {
        if (primitive instanceof dev.playertwo.core.plan.Primitive.InteractWithBlock b) {
            String block = b.block();
            if (block.endsWith("enchanting_table")) return enchant(b.item(), b.option());
            if (block.endsWith("anvil")) return anvil(b.item(), b.option().equals("combine"));
            if (block.endsWith("grindstone")) return grindstone(b.item());
            if (block.endsWith("_bed") || block.equals("bed")) return sleep();
            if (block.contains("smeltery")) return smeltery(b.option().equals("empty"));
            if (block.contains("blood altar"))
                return b.item().contains("orb") ? chargeOrb(parseLp(b.option())) : sacrifice(parseLp(b.option()));
            if (block.contains("pattern provider")) return encodePattern(b.option());
            return Status.FAILED;
        }
        if (primitive instanceof dev.playertwo.core.plan.Primitive.Navigate n) {
            return switch (n.mode()) {
                case "follow" -> followOwner(4.0);
                case "come" -> comeToOwner(2.0);
                case "stay" -> stay();
                case "explore" -> explore(new Goal.Explore(n.target().contains(":") ? n.target().substring(0, n.target().lastIndexOf(':')) : n.target(), parseLp(n.target().contains(":") ? n.target().substring(n.target().lastIndexOf(':') + 1) : "0")));
                default -> goTo(n.target());
            };
        }
        if (primitive instanceof dev.playertwo.core.plan.Primitive.Transfer t) {
            if (t.to().contains("burner")) return refuel();
            if (t.to().equals("storage")) return unload();
            if (t.from().equals("peer")) return borrow(t.item(), t.count());
            if (!t.to().equals("inventory") && !t.to().equals("storage") && t.count() > 0)
                return deliver(t.item(), t.count(), t.to());
            return Status.FAILED;
        }
        if (primitive instanceof dev.playertwo.core.plan.Primitive.Observe o)
            return o.target().contains("smeltery") ? smeltery(false) : scanStorage();
        if (primitive instanceof dev.playertwo.core.plan.Primitive.Dig d && d.block().equals("above mark"))
            return flatten();
        if (primitive instanceof dev.playertwo.core.plan.Primitive.Attack a && a.entity().contains("dragon"))
            return dragonFight();
        if (primitive instanceof dev.playertwo.core.plan.Primitive.Place pl) {
            if (pl.item().endsWith("end_crystal")) return respawnDragon();
            return place(pl.item());
        }
        return Status.FAILED;
    }

    private static int parseLp(String option) {
        try { return Integer.parseInt(option); } catch (NumberFormatException e) { return 0; }
    }

    Map<String, Integer> inventory();
    Status gather(String item, int count, Source source);
    Status craft(Recipe recipe, int runs, RecipeSupport support);
    /** Station blocks already standing nearby, so there's no need to craft another. */
    default Set<String> nearbyStations() { return Set.of(); }
    Status followOwner(double comfortableDistance);
    /** Come to the owner; SUCCESS on arrival, never teleports. */
    default Status comeToOwner(double comfortableDistance) { return Status.FAILED; }
    Status stay();
    /** Platform implementation of interaction at a bed; SUCCESS when asleep/woke, FAILED with problem() reason (day, no bed). Call via {@link #interact}. */
    default Status sleep() { return Status.FAILED; }
    /** Placing category: set one carried block item down on a dry, reachable cell
     *  (support/orientation/multi-cell derived by the platform place primitive). */
    default Status place(String item) { return Status.FAILED; }
    /** One step of clearing everything above the marked level; SUCCESS when nothing is left, FAILED if some of it can't be removed. */
    default Status flatten() { return Status.FAILED; }
    /** One step of feeding nearby fuel burners; SUCCESS if at least one was fed. */
    default Status refuel() { return Status.FAILED; }
    /**
     * Charcoal a mana craft last failed short by (pools held less than the craft needs and
     * generation had stopped), or 0. The brain gathers a batch and refuels, then retries,
     * instead of leaving a pool-scale craft to fail on fuel nobody planned for.
     */
    default int manaCharcoalNeeded() { return 0; }
    /** One step of putting about {@code lp} life essence into a nearby blood altar; see {@link Goal.Sacrifice}. */
    default Status sacrifice(int lp) { return Status.FAILED; }
    /** One step of charging a carried bound blood orb's soul network at a nearby altar; see {@link Goal.ChargeOrb}. */
    default Status chargeOrb(int lp) { return Status.FAILED; }
    /** Say what the smeltery nearby holds, or with {@code empty} cast it all back into solid form. */
    default Status smeltery(boolean empty) { return Status.FAILED; }
    /** One step of unloading surplus into a container; SUCCESS when done, FAILED if there is no container or it is full. */
    default Status unload() { return Status.FAILED; }
    /**
     * Auto-deposit policy excess at base storage: RUNNING while depositing, SUCCESS when
     * nothing is due or it finished. {@code idle} = no active order (deposit a real load
     * when passing base); otherwise only pack pressure interrupts a quantified goal.
     */
    default Status autoDeposit(boolean idle) { return Status.SUCCESS; }
    /** One step of taking items to the owner or a marked place. */
    default Status deliver(String item, int count, String to) { return Status.FAILED; }
    /** One step of walking to a marked place. */
    default Status goTo(String place) { return Status.FAILED; }

    /** One step of returning to base/storage POI; driven only by the state check, never by a failed step. */
    default Status returnToBase(String reason) { return Status.FAILED; }
    /** Free inventory slots, for the base-return state check. */
    default int freeSlots() { return Integer.MAX_VALUE; }
    /** A base/storage POI is known and the companion is not already there. */
    default boolean awayFromBase() { return false; }
    /** One step of long-range exploration (stronghold by eye, fortress sweep, or a cardinal leg). */
    default Status explore(Goal.Explore explore) { return Status.FAILED; }
    /** Declared locator item (compass) for this explore kind worth obtaining via planner first, or null. */
    default String locatorNeed(String exploreKind) { return null; }
    /** One step of looking through nearby containers. */
    default Status scanStorage() { return Status.FAILED; }
    /** One tick of the ender dragon fight here; SUCCESS once the dragon is down and the exit portal is reached. */
    default Status dragonFight() { return Status.FAILED; }
    /** One tick of respawning the dragon at the exit portal; SUCCESS once a dragon is alive again. */
    default Status respawnDragon() { return Status.FAILED; }
    /** One step of returning to a death spot and picking the dropped things / grave contents back up. */
    default Status retrieve(Goal.Retrieve retrieve) { return Status.FAILED; }
    /**
     * One step of the interaction category: use a standing block.
     * {@code station} names the block kind ("enchanting_table", "anvil",
     * "grindstone", "bed"); {@code item} is what is put into it (empty for a
     * bed); {@code option} is the choice made there (wanted enchantment path,
     * "combine"/"repair", or empty). Goals compose this category; there is no
     * enchanting executor above this dispatch. The goal-named methods below
     * are the platform implementation behind it until EntityBody is split
     * into per-category components (docs/architecture-spec.md).
     */
    default Status interact(String station, String item, String option) {
        return switch (station) {
            case "enchanting_table" -> enchant(item, option);
            case "anvil" -> anvil(item, "combine".equals(option));
            case "grindstone" -> grindstone(item);
            case "bed" -> sleep();
            default -> Status.FAILED;
        };
    }
    /** Platform implementation of interaction at an enchanting table. Call via {@link #interact}. */
    default Status enchant(String item, String enchantment) { return Status.FAILED; }
    /** Platform implementation of interaction at an anvil. Call via {@link #interact}. */
    default Status anvil(String item, boolean combine) { return Status.FAILED; }
    /** A prerequisite only the body can derive (anvil repair material from the damaged item). */
    record Need(java.util.List<String> alternatives, int count) {}
    /** Dynamic prerequisites for an interaction, beyond adapter-declared station/consumables. */
    default java.util.List<Need> interactionNeeds(String name, String item) { return java.util.List.of(); }
    /** Levels the last interaction failed for want of, or -1 when levels were not the blocker. */
    default int levelBlocker() { return -1; }
    /** Current experience level. */
    default int experienceLevel() { return 0; }
    /** Item whose use grants experience, derived by the platform; null when none exists. */
    default String experienceItem() { return null; }
    /** Use carried experience items until {@code levels} is reached. */
    default Status gainLevels(int levels) { return Status.FAILED; }
    /** Platform implementation of interaction at a grindstone. Call via {@link #interact}. */
    default Status grindstone(String item) { return Status.FAILED; }
    /** One step of encoding a carried blank AE2 pattern for {@code item} and fitting it into a nearby pattern provider. */
    default Status encodePattern(String item) { return Status.FAILED; }
    /** There are containers about that haven't been looked into for a while. */
    default boolean scanDue() { return false; }
    /** One step of area work around where it was ordered; FAILED while there is nothing to do. */
    default Status job(Goal.Job job) { return Status.FAILED; }
    /** A new ordered goal is starting: anchor wandering for it where the companion stands now. */
    default void anchorGoal() {}
    /** An idle chore is starting: anchor its wandering at the owner/base, not wherever
     *  the last job ended, so chores cannot chain-walk away from the work area. */
    default void anchorIdle() { anchorGoal(); }
    /**
     * Idle underground with no order: start (or continue) escaping to the surface instead
     * of standing by or picking an idle chore. False at the surface, and false while a
     * recently wedged escape is cooling down near here — the chore that follows must
     * then fail fast with that blocked reason, not wander underground.
     */
    default boolean escapeIfUnderground() { return false; }
    /** The last problem is resolved; don't keep reporting it as current. */
    default void clearProblem() {}
    /** A build order is starting: anchor its placements where the companion stands now. */
    default void beginBuild(Goal.Build build) {}
    /**
     * Blocks still to place for this build, per item: cells already satisfied don't count, so the
     * brain only gathers what's missing. Calling it also anchors the build if that hasn't happened.
     */
    default Map<String, Integer> remainingBuild(Goal.Build build) {
        Map<String, Integer> out = new java.util.TreeMap<>();
        for (Goal.Placement p : build.placements()) out.merge(p.item(), 1, Integer::sum);
        return out;
    }
    /** One step of placing a build's blocks; SUCCESS when every cell is satisfied, FAILED with {@link #problem()} set. */
    default Status build(Goal.Build build) { return remainingBuild(build).isEmpty() ? Status.SUCCESS : Status.FAILED; }
    /** One step of a standing work order; FAILED while there is nothing to do. */
    default Status work(Order order) { return Status.FAILED; }
    /** The work order to take up next, leaving out those just found to have nothing to do. */
    default Optional<Order> nextOrder(Map<Integer, Long> lastWorked, Set<Integer> resting) { return Optional.empty(); }
    /** Between shifts or with nothing ordered: go home and wait, or sleep. */
    default void offShift(boolean sleeping) { stay(); }
    default long dayTime() { return 0; }
    /** What it can feel right now; drives survival instincts. */
    default Vitals vitals() { return Vitals.CALM; }
    /** One tick of an instinct; RUNNING if it took the tick, anything else lets the current job carry on. */
    default Status react(Instinct.Reflex reflex) { return Status.SUCCESS; }
    /** What is remembered to be in reachable storage. */
    default Map<String, Integer> stored() { return Map.of(); }
    /** Refresh remembered storage from nearby containers without walking. */
    default void glanceStorage() {}
    /** Turn/relocate active prospecting onto a fresh heading or spot when a branch is blocked/empty. */
    default void relocateProspect(String reason) {}
    /** Spares held by nearby companions of the same owner that can be borrowed safely. */
    default Map<String, Integer> peerSpares() { return Map.of(); }
    /** One step of borrowing spare items from a nearby companion of the same owner. */
    default Status borrow(String item, int count) { return Status.FAILED; }
    /** Items the player wants kept on hand. */
    default Map<String, Integer> stockRules() { return Map.of(); }
    /** Nutrition the planner must obtain for the companion's own hunger (0 = fed or pack covers it). */
    default int hungerNeed() { return 0; }
    /** Obtainable food candidates derived from item nutrition data: item -> nutrition. */
    default Map<String, Integer> foodCandidates() { return Map.of(); }
    /** Tools of which every held copy is nearly worn out, so a replacement is wanted. */
    default Set<String> wornOut() { return Set.of(); }
    /**
     * Carried tool copies with remaining durability, for default stocking
     * coverage (docs/default-stocking-spec.md). Platform bodies report
     * real per-copy durability; the default derives kind/tier from the
     * item id and treats worn-out kinds as nearly spent.
     */
    default java.util.List<dev.playertwo.core.category.inventory.DefaultStocking.Copy> toolCopies() {
        var catalog = new dev.playertwo.core.knowledge.ToolCatalog();
        var out = new java.util.ArrayList<dev.playertwo.core.category.inventory.DefaultStocking.Copy>();
        inventory().forEach((item, n) -> {
            String kind = catalog.kindOf(item);
            if (kind == null) return;
            double left = wornOut().contains(item) ? 0.05 : 1.0;
            for (int i = 0; i < n; i++)
                out.add(new dev.playertwo.core.category.inventory.DefaultStocking.Copy(
                        item, kind, catalog.tierOf(item), left));
        });
        return out;
    }
    /**
     * Fingerprint of the state a failed plan depended on: searched area,
     * dimension, surface/underground class, inventory/tools, stored items.
     * Failed-source exclusions clear only when this changes; a rest/timer
     * alone must not re-choose the identical failing plan.
     */
    default String stateFingerprint() {
        return new java.util.TreeMap<>(inventory()) + "|" + new java.util.TreeMap<>(stored());
    }
    /** Structured failure category for a failed step, replacing ad-hoc string checks. */
    enum FailureCause {
        MISSING_TOOL,
        UNDERGROUND_TRAPPED,
        OUTSIDE_WORK_AREA,
        DOES_NOT_GENERATE_HERE,
        MISSING_INGREDIENTS,
        NO_FUEL,
        UNREACHABLE,
        OTHER;

        /** Derive a structured failure cause from a reported problem message. */
        public static FailureCause fromProblem(String problem) {
            if (problem == null || problem.isEmpty()) return OTHER;
            if (problem.contains("right tool")) return MISSING_TOOL;
            if (problem.contains("can't get out from underground")) return UNDERGROUND_TRAPPED;
            if (problem.contains("left the work area")) return OUTSIDE_WORK_AREA;
            if (problem.contains("does not generate here")) return DOES_NOT_GENERATE_HERE;
            if (problem.contains("missing ingredients")) return MISSING_INGREDIENTS;
            if (problem.contains("no fuel")) return NO_FUEL;
            if (problem.contains("can't get to")) return UNREACHABLE;
            return OTHER;
        }
    }

    /** Why the last step failed, in words for the owner, or empty if unknown. */
    default String problem() { return ""; }
    /** Structured failure cause for the last step failure. */
    default FailureCause failureCause() { return FailureCause.fromProblem(problem()); }
    /** Whether the body is currently executing an underground escape ascent. */
    default boolean escaping() { return false; }
    /** Housekeeping after a goal's item count is met (finish the tree, take scaffolding down); RUNNING until finished. */
    default Status tidyUp() { return Status.SUCCESS; }
    /** Something half done that shouldn't be left that way: a tree partly cut, a pillar still standing. */
    default boolean unfinished() { return false; }
    /** Ticks the owner has stood essentially still; drives idle work. */
    default int ownerIdleTicks() { return 0; }
    void say(String message);
    /** Items being held for the owner: don't use them up as building material while there's anything else. A live view. */
    default void keep(Map<String, Integer> kept) {}
    /** Trace line for the debug log (no-op unless the implementation records them). */
    default void debug(String line) {}
    /**
     * A meaningful decision for the failure-dump timeline: goal/order accepted or changed, plan
     * chosen or replanned, step started/finished, idle entered/exited, or a stop with its reason.
     * Implementations record it with tick and position; repeats collapse there.
     */
    default void decision(String action, String target, String reason) {}
}
