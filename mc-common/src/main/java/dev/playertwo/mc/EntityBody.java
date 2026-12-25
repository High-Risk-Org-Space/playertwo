package dev.playertwo.mc;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.nav.ApproachPath;
import dev.playertwo.core.prospect.OreDepth;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.plan.Step;
import dev.playertwo.core.report.EventRing;
import dev.playertwo.core.report.MovementTrail;
import dev.playertwo.core.report.SnapshotWindow;
import dev.playertwo.core.survival.MobTactics;
import dev.playertwo.core.work.InventoryPolicy;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Physical implementation of {@link Body} on 1.21.1: pathing, mining, fighting, hand crafting and furnace use.
 * Each call is one tick of work; long jobs keep their progress between calls.
 */
final class EntityBody implements Body {
    private static final double REACH_SQ = 3.6 * 3.6;
    private static final int SCAN_RADIUS = 20;
    /** A gather step may go this long without any sign of progress (movement, loot, digging) before the brain re-plans... */
    private static final int GIVE_UP_TICKS = 20 * 60;
    /** ...and never this long overall, however busy it looks: a staircase down plus a branch is slow, an endless loop isn't allowed. */
    private static final int HARD_CAP_TICKS = 20 * 1800;
    private int jobTotalTicks;

    private final CompanionEntity me;
    private int idleTicks, lastOwnerMove;
    private Vec3 lastOwnerPos = Vec3.ZERO;
    private int scanCooldown, seenCooldown, attackCooldown;
    /** What this companion has seen nearby; never shared with other companions. */
    final dev.playertwo.core.knowledge.SeenIndex seen = KnowledgeLoader.newSeen();

    /** Progress for the gather step currently running. */
    private String jobKey;
    private String jobItem;
    private int jobBaseline, jobTicks, jobHaveMark;
    /** Where the current gather job started: wandering for it stays near here. */
    private BlockPos jobAnchor;
    private BlockPos target;
    private float mining;
    /** Waypoints/stops/activity changes for failure dumps, collapsed instead of one line per second. */
    private final MovementTrail movement = new MovementTrail(40);
    /** Last few distinct state snapshots: final state plus immediate transition, repeats as xN. */
    private final SnapshotWindow snapshots = new SnapshotWindow(3);
    /** Mining progress per cell, so alternating between two cells (escape staircase vs safety
     *  reflex, detour vs target) resumes each where it left off instead of resetting both
     *  forever -- the escape wedge frozen at one tick's increment (iron run 50623611546). */
    private final Map<BlockPos, Float> cellProgress = new HashMap<>();
    private final Map<String, Boolean> warned = new HashMap<>();
    private BlockPos station;
    private final Map<BlockPos, Integer> skipUntil = new HashMap<>();
    /** Decision trace: why each cell was skipped + state fingerprint; re-pick needs a state change, not a clock. */
    private final dev.playertwo.core.nav.SkipRegistry skipRegistry = new dev.playertwo.core.nav.SkipRegistry();
    private String cellFingerprint(BlockPos p) { return navigation.cellFingerprint(p); }
    boolean skipBlocked(BlockPos p) { return navigation.skipBlocked(p); }
    private double bestDist;
    private int noProgress;

    private final Logistics logistics;
    private final Survivor survivor;
    private final WorkRunner runner;
    private final DragonFight dragon;
    private EnchantWork enchantWork;
    private final Explorer explorer;
    /** Communication owner: say/problem/debug/decision timeline. */
    final dev.playertwo.mc.category.communication.Reporter reporter;
    /** Perception: Sight owner. */
    final dev.playertwo.mc.category.perception.Sight sight;
    /** Perception: Memory owner. */
    final dev.playertwo.mc.category.perception.Memory memory;
    /** Placing category owner. */
    final dev.playertwo.mc.category.placing.Placer placer;
    /** Navigation owner. */
    final dev.playertwo.mc.category.navigation.Navigation navigation;
    /** Interaction category owner. */
    final dev.playertwo.mc.category.interaction.Interaction interaction;
    private final dev.playertwo.mc.category.crafting.Crafter crafter;
    /** State management owner: tick lifecycle, safety reflexes, follow/stay/come, escape, absorption. */
    final dev.playertwo.mc.category.state.State state;
    /** Farming owner: tree felling, replanting, crop growing. */
    final dev.playertwo.mc.category.farming.Farming farming;
    /** Ranching owner: herd breeding/luring/penning/culling and item-on-entity/fluid use. */
    final dev.playertwo.mc.category.ranching.Ranching ranching;
    /** Finding owner. */
    final dev.playertwo.mc.category.finding.Finder finder;
    /** Inventory owner. */
    final dev.playertwo.mc.category.inventory.Inventory inv;

    EntityBody(CompanionEntity me) {
        this.me = me;
        logistics = new Logistics(me, this);
        survivor = new Survivor(me, this);
        runner = new WorkRunner(me, this);
        dragon = new DragonFight(me, this);
        explorer = new Explorer(me, this);
        reporter = new dev.playertwo.mc.category.communication.Reporter(me);
        reporter.bind(new CommunicationAccess());
        sight = new dev.playertwo.mc.category.perception.Sight(me, seen, SCAN_RADIUS);
        memory = new dev.playertwo.mc.category.perception.Memory(me, seen, reporter);
        placer = new dev.playertwo.mc.category.placing.Placer(me, reporter, sight, memory, new PlacingAccess());
        navigation = new dev.playertwo.mc.category.navigation.Navigation(me, new NavigationAccess());
        interaction = new dev.playertwo.mc.category.interaction.Interaction(new InteractionAccess());
        crafter = new dev.playertwo.mc.category.crafting.Crafter(me, new CraftingAccess());
        state = new dev.playertwo.mc.category.state.State(new StateAccess());
        farming = new dev.playertwo.mc.category.farming.Farming(new FarmingAccess());
        ranching = new dev.playertwo.mc.category.ranching.Ranching(new RanchingAccess());
        finder = new dev.playertwo.mc.category.finding.Finder(me, sight, memory, reporter, REACH_SQ, SCAN_RADIUS, new FindingAccess());
        inv = new dev.playertwo.mc.category.inventory.Inventory(me, sight, reporter, REACH_SQ, new InventoryAccess());
        seenCooldown = 0; // first plan must know what is in sight; stagger only applies to later scans via Budget
    }

    ServerLevel level() { return (ServerLevel) me.level(); }

    // ---- shared with the other parts of the body ----------------------------------------------

    void fail(String why) { reporter.fail(why); }

    @Override
    public String problem() { return reporter.problem(); }

    /** A stand-in player at the companion's position, acting for its owner, so claims and protections apply as they would to them. */
    ServerPlayer fakePlayer() {
        var owner = me.ownerId();
        ServerPlayer fake = Platform.fakePlayer(level(), owner == null ? null : new com.mojang.authlib.GameProfile(owner, "[PlayerTwo]"));
        fake.setPos(me.getX(), me.getY(), me.getZ());
        return fake;
    }

    /** May the companion put down or remove a block here without going through an ordinary break? */
    boolean mayChange(BlockPos p) { return Platform.mayChange(level(), p, fakePlayer()); }

    /** Digging spoil worth keeping at most a stack of; the rest is tossed for room. */
    /** Spoil plus decorative loot blocks (trial-chamber terracotta/bricks/waxed copper):
     *  a pack full of those left no slot for a crafted stone pickaxe (run 50670030712). */
    private static boolean isSpoil(String item) {
        return dev.playertwo.mc.category.perception.Recognition.isSpoil(item);
    }

    /**
     * Make room for {@code rest} by tossing digging spoil: one stack of the scaffold
     * block stays, every other spoil kind goes. A full inventory of spoil must not spill
     * the thing just made or mined -- smelted iron ingots landed on the ground behind
     * 515 cobblestone and the iron-pickaxe craft then failed for missing ingredients,
     * re-planning the whole gather (diamond segment run 50650680575). Returns whatever
     * still does not fit.
     */
    /** Item entities tossed to make room, by UUID and tick: pickUpItems must not
     *  re-collect them, or tossing big_dripleaf for rotten_flesh and back swaps
     *  forever in a full pack (segment 51054301613 x49, arena 51145765060). */
    private boolean tossedForRoom(ItemEntity ie) { return inv.tossedForRoom(ie); }
    private ItemStack tossSpoilFor(ItemStack rest) { return inv.tossSpoilFor(rest); }
    private boolean spoilCapped(String item) { return inv.spoilCapped(item); }
    void keepOrDrop(ItemStack stack) { inv.keepOrDrop(stack); }
    @Override public int freeSlots() { return inv.freeSlots(); }

    /** Head towards somewhere far off, in hops pathfinding can manage; teleport like a pet if allowed and not getting there. */
    void travel(BlockPos to) { navigation.travel(to); }

    private BlockPos navPlanTarget;
    private int navPlanFailedUntil;
    private BlockPos navSkipTarget;
    private int navSkipUntil;
    /** Exact goto to near p was skipped after repeated wedges: caller should fail/replan, not retry. */
    boolean navSkippedNear(BlockPos p) { return navigation.navSkippedNear(p); }
    /** Move to exact cell over terrain: voxel A* dig/stair/bridge/pillar route
     *  (ApproachPath exact goal), greedy travelNav only if no plan exists.
     *  Greedy heuristics plateaued nav terrain at 31/48 across three patches. */
    void travelNav(BlockPos to) { navigation.travelNav(to); }

    /** Exact goto with path commitment: the committed path executes step by
     *  step; a different target does not replace it on a timer (alternating
     *  callers replanned both routes x39, segment 51390435321). Only
     *  survival preemption, completion, or invalidation with a recorded
     *  reason ends the committed path. */
    void travelNav(BlockPos to, boolean preempt) { navigation.travelNav(to, preempt); }

    /**
     * The one movement entry for "get within arm's reach of this cell": true when already
     * there, otherwise unified navigation (walk/dig/bridge/pillar/swim costed in one plan)
     * owns movement. Callers submit a goal cell; they do not steer, watch stall timers, or
     * escalate from vanilla movement to digging by hand.
     */

    boolean gotoWithinReach(BlockPos work) { return navigation.gotoWithinReach(work); }

    /** Goto a moving entity's cell through unified navigation, retargeting only when it moved. */
    void gotoEntity(net.minecraft.world.entity.Entity e) { navigation.gotoEntity(e); }

    // ---- use held item primitive -------------------------------------------------
    // One executor for eat/drink/use: hold the item in the derived hand, use it
    // for its use duration, finish through the item's own finish-using behaviour
    // (effects, cure, remainder container), then apply the player-only
    // consequence vanilla does not apply to a mob: nutrition into own hunger.
    // No per-item executor: Sustenance states intent, UseHeldItem derives kind/hand.

    private ItemStack usingStack;
    private int usingUntil;
    private dev.playertwo.core.survival.UseHeldItem.Facts usingFacts;

    boolean usingHeldItem() { return usingStack != null; }

    /** Start using the inventory stack in {@code slot}; RUNNING until finished. */
    Status useHeldItem(int slot) {
        ItemStack stack = me.inventory.getItem(slot);
        if (stack.isEmpty()) return Status.SUCCESS;
        var facts = Compat.useFacts(stack, me);
        var plan = dev.playertwo.core.survival.UseHeldItem.derive(facts);
        if (!plan.usable()) {
            event("survival", "useHeldItem", "not-usable", me.blockPosition(),
                    facts.item() + " " + plan.reason());
            return Status.SUCCESS;
        }
        if (plan.kind() == dev.playertwo.core.survival.UseHeldItem.Kind.HOLD) {
            // Death-save: hold in offhand so vanilla death protection applies.
            ItemStack held = me.inventory.removeItem(slot, 1);
            ItemStack previous = me.getItemBySlot(EquipmentSlot.OFFHAND);
            if (!previous.isEmpty()) keepOrDrop(previous.copy());
            me.setItemSlot(EquipmentSlot.OFFHAND, held);
            event("survival", "useHeldItem", "hold-offhand", me.blockPosition(),
                    facts.item() + " " + plan.reason());
            cleanEmpty();
            return Status.SUCCESS;
        }
        usingStack = me.inventory.removeItem(slot, 1);
        usingFacts = facts;
        usingUntil = me.tickCount + plan.durationTicks();
        ItemStack previous = me.getItemBySlot(EquipmentSlot.MAINHAND);
        if (!previous.isEmpty()) keepOrDrop(previous.copy());
        me.setItemSlot(EquipmentSlot.MAINHAND, usingStack);
        me.startUsingItem(InteractionHand.MAIN_HAND);
        event("survival", "useHeldItem", plan.kind().name().toLowerCase(java.util.Locale.ROOT),
                me.blockPosition(), facts.item() + " duration=" + plan.durationTicks()
                + " nutrition=" + facts.nutrition() + " ownHunger=" + me.hunger().food());
        cleanEmpty();
        return Status.RUNNING;
    }

    /** One tick of an in-progress use; finishes through the item itself. */
    Status useHeldItemStep() {
        if (usingStack == null) return Status.SUCCESS;
        if (me.tickCount < usingUntil && me.getItemBySlot(EquipmentSlot.MAINHAND) == usingStack) {
            if (me.tickCount % 4 == 0) me.swing(InteractionHand.MAIN_HAND);
            return Status.RUNNING;
        }
        ItemStack stack = usingStack;
        var facts = usingFacts;
        usingStack = null; usingFacts = null;
        me.stopUsingItem();
        ItemStack hand = me.getItemBySlot(EquipmentSlot.MAINHAND);
        if (hand == stack) {
            // The item's own finish: potion effects, milk cure, food effects and
            // the remainder (bottle/bowl/bucket) are the game's, not a table here.
            ItemStack remainder = stack.finishUsingItem(level(), me);
            me.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            if (remainder != null && !remainder.isEmpty() && remainder != stack) keepOrDrop(remainder);
            else if (!stack.isEmpty()) keepOrDrop(stack);
        } else {
            // Vanilla already completed the use and left the remainder in hand.
            me.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            if (!hand.isEmpty()) keepOrDrop(hand);
        }
        if (facts != null && facts.nutrition() > 0)
            me.hunger().eat(facts.nutrition(), (float) facts.saturation());
        event("survival", "useHeldItem", "finished", me.blockPosition(),
                (facts == null ? "?" : facts.item()) + " ownHunger=" + me.hunger().food()
                + " health=" + Math.round(me.getHealth()) + "/" + Math.round(me.getMaxHealth()));
        cleanEmpty();
        return Status.SUCCESS;
    }

    @Override public int hungerNeed() {
        return me.hunger().nutritionToObtain(
                dev.playertwo.core.survival.Sustenance.carriedNutrition(survivor.carriedOptions()));
    }

    /** Food candidates derived from item nutrition data + planner knowledge (sourced/crafted). */
    @Override public Map<String, Integer> foodCandidates() {
        var knowledge = KnowledgeLoader.KNOWLEDGE;
        Map<String, Integer> out = new TreeMap<>();
        for (Item item : BuiltInRegistries.ITEM) {
            ItemStack stack = new ItemStack(item);
            var facts = Compat.useFacts(stack, me);
            if (facts.nutrition() <= 0 || facts.harmful()) continue;
            if (dev.playertwo.core.survival.UseHeldItem.derive(facts).kind()
                    != dev.playertwo.core.survival.UseHeldItem.Kind.EAT) continue;
            String id = facts.item();
            if (!PrefsStore.PREFS.allowed(id)) continue;
            if (!knowledge.sourced().contains(id) && !knowledge.crafted().contains(id)) continue;
            out.put(id, facts.nutrition());
        }
        return out;
    }


    private java.util.function.Predicate<BlockPos> within;

    /** Limit what gathering may touch (null: no limit), for work confined to an area. */
    void restrict(java.util.function.Predicate<BlockPos> area) { within = area; }

    // ---- the rest of Body, handled by the parts ----------------------------------------------

    @Override public dev.playertwo.core.survival.Vitals vitals() { return state.vitals(); }
    @Override public Status react(dev.playertwo.core.survival.Instinct.Reflex r) { return state.react(r); }
    void attack(LivingEntity enemy) { survivor.fight(enemy); }
    Survivor survivor() { return state.survivor(); }
    @Override public boolean awayFromBase() { return navigation.awayFromBase(); }
    @Override public Status returnToBase(String reason) { return navigation.returnToBase(reason); }
    @Override public Status dragonFight() { markWork(); return dragon.fight(); }
    @Override public Status respawnDragon() { markWork(); return dragon.respawn(); }

    // Death/tool accounting (debug only): suffocation and tool breakage.
    private long inWallTicks, toolBreakTotal;
    private int suffocationTick = -1;

    @Override public Status retrieve(Goal.Retrieve r) { return inv.retrieve(r); }
    void noteFought(LivingEntity enemy) { lastFought = enemy; }
    boolean placeTorch(BlockPos p) { return survivor.placeTorch(p); }

    @Override public Status deliver(String item, int count, String to) { markWork(); return logistics.deliver(item, count, to); }
    @Override
    public boolean scanDue() { return logistics.scanDue(); }

    @Override public Status scanStorage() { markWork(); return logistics.scan(); }
    @Override public Map<String, Integer> stored() { return logistics.stored(); }
    @Override public void glanceStorage() { logistics.glance(); }
    @Override public Map<String, Integer> peerSpares() { return logistics.peerSpares(); }
    @Override public Status borrow(String item, int count) { return gather(item, count, new Source(Source.Kind.PEER, dev.playertwo.core.plan.Planner.PEER, 1, 0.05)); }
    Status withdraw(String item, int count, int baseline) { return logistics.withdraw(item, count, baseline); }
    /** Player stock rules plus GUI restock marks on backpack slots: one standing-goal mechanism for both. */
    @Override public Map<String, Integer> stockRules() { return inv.stockRules(); }
    @Override public long dayTime() { return state.dayTime(); }
    @Override public Status job(Goal.Job job) { return runner.job(job); }
    @Override public Status explore(Goal.Explore explore) { return explorer.explore(explore); }

    // ---- Finding locator items (docs/finding-and-exploration.md) ------------------
    // Declared locator items (compasses) are data; using one is the general
    // Using path (held item use through a fake player, as a player
    // right-clicks), and its data is read generically by core Locator.

    /** Carried declared locator stacks with their item data. */
    java.util.List<dev.playertwo.core.category.finding.Locator.Carried> carriedLocators() { return finder.carriedLocators(); }
    @Override public String locatorNeed(String exploreKind) { return finder.locatorNeed(exploreKind); }

    /** Use a carried locator through the general Using path; data updates stay on the stack. */
    void useLocator(String item) {
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || !idOf(s).equals(item)) continue;
            ItemStack held = me.inventory.removeItem(i, 1);
            ServerPlayer fake = fakePlayer();
            fake.setPos(me.getX(), me.getY(), me.getZ());
            fake.setItemInHand(InteractionHand.MAIN_HAND, held);
            fake.gameMode.useItem(fake, level(), held, InteractionHand.MAIN_HAND);
            ItemStack after = fake.getItemInHand(InteractionHand.MAIN_HAND);
            fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            if (!after.isEmpty()) keepOrDrop(after);
            me.swing(InteractionHand.MAIN_HAND);
            event("finding", "locator", "use", me.blockPosition(), item + " via general using");
            cleanEmpty();
            return;
        }
    }

    /** Biome id where the companion stands. */
    String biomeHere() { return sight.biomeHere(); }
    @Override public Status work(dev.playertwo.core.work.Order order) { return runner.run(order); }

    @Override public Status goTo(String place) { return navigation.goTo(place); }

    // ---- portals and dimension travel ---------------------------------------------------------
    //
    // Vanilla does the dimension change itself when a mob steps into a lit portal (instantly, with a
    // 300-tick portal cooldown afterwards); what was missing is everything around that: finding a
    // nearby portal, lighting an unlit obsidian frame with carried flint and steel, stepping out and
    // waiting out the cooldown before a return trip, and keeping the destination chunks ticking so
    // the companion does not freeze on arrival where no player is. The entity is recreated on the
    // other side; CompanionEntity.restoreFrom carries owner, roster number and busy spot across.

    private static final String OVERWORLD = "minecraft:overworld", NETHER = "minecraft:the_nether", END = "minecraft:the_end";

    private String portalTargetDim;
    private BlockPos portalEntry;    // lowest portal block of the chosen column, or the frame's interior bottom
    private BlockPos portalApproach; // standable cell beside the portal, on the side we came from
    private BlockPos portalIgnite;   // obsidian under the frame interior while it is still unlit, else null
    private int portalStartedAt, portalScanAt, portalAttempts, portalRetryAt, portalCooldownSeen;

    private String lastDimension; // for the dimension-change decision event below

    String dimensionId() { return finder.dimensionId(); }

    /** Mid-trip to another dimension: its chunks must stay loaded even though the goal is only following. */
    boolean portalTravelling() { return navigation.portalTravelling(); }

    private void clearPortal() { navigation.clearPortal(); }

    private Status portalFailed(String why) { return navigation.portalFailed(why); }

    /**
     * One tick of getting to {@code targetDim} through a nearby portal. SUCCESS only once already there
     * (the tick after vanilla moves us, this body is a new one in the destination); FAILED when there is
     * no usable portal nearby, no flint and steel for an unlit frame, or the trip takes far too long.
     */
    /**
     * Navigate to (dimension, cell): one route, legs priced in one planner
     * (core Navigate/ApproachPath — swim and portal transit are costed moves).
     * Same dimension: ApproachPath leg via travelNav. Other dimension: portal
     * transit leg, then the onward leg replans on the other side. SUCCESS when
     * in the target dimension at/near the cell (or cell null: dimension only).
     * Follow/come/goTo/explore/logistics state intent here and nothing else:
     * no teleport, no caller-side portal special.
     */
    Status navigate(String targetDim, BlockPos cell) { return navigation.navigate(targetDim, cell); }

    /** Portal transit leg of a Navigate route: find/light/enter the portal, wait
     *  out cooldown, keep destination chunks ticking (AreaKeeper is leg
     *  infrastructure). Only navigate() calls this. */
    private Status portalLeg(String targetDim) { return navigation.portalLeg(targetDim); }

    private static String shortDim(String dim) { return dev.playertwo.mc.category.finding.Finder.shortDim(dim); }

    private boolean isPortalBlockIn(ServerLevel level, BlockPos p) {
        return dev.playertwo.mc.category.perception.Recognition.isPortalBlock(level.getBlockState(p).getBlock());
    }

    private boolean isPortalBlock(BlockPos p) {
        return dev.playertwo.mc.category.perception.Recognition.isPortalBlock(level().getBlockState(p).getBlock());
    }

    /** Where this portal comes out, near enough to keep the right destination chunks loaded. */
    private BlockPos destinationGuess(BlockPos from) { return finder.destinationGuess(from); }
    private String scanPortal(boolean netherRoute) { return finder.scanPortal(netherRoute); }

    private net.minecraft.core.Direction.Axis portalAxis(BlockPos entry) {
        return dev.playertwo.mc.category.perception.Recognition.portalAxis(level().getBlockState(entry));
    }

    /** A standable cell beside the portal (perpendicular to its plane), nearest first; null if none. */
    private BlockPos approachFor(BlockPos entry, net.minecraft.core.Direction.Axis axis) { return navigation.approachFor(entry, axis); }

    /** Walk to the approach cell; true once close enough to step in (or to reach the frame). */
    private boolean moveToApproach() { return navigation.moveToApproach(); }

    /** Light the frame with carried flint and steel, through the same generic use-on-a-block as everything else. */
    private Status ignitePortal() { return interaction.ignitePortal(); }

    /** Step through: to the approach cell, then straight through the portal plane until vanilla moves us. */
    private Status enterPortal() { return navigation.enterPortal(); }

    @Override
    public java.util.Optional<dev.playertwo.core.work.Order> nextOrder(Map<Integer, Long> lastWorked, Set<Integer> resting) {
        var orders = WorldData.get(level().getServer()).orders(me.ownerId());
        return orders.candidates(me.number(), o -> !resting.contains(o.id()) && WorldData.here(level(), o.at()) && me.role().takes(o.job())
                && me.blockPosition().distSqr(WorldData.pos(o.at())) <= 128 * 128
                && !(o.redstonePause() && level().hasChunkAt(WorldData.pos(o.at())) && level().hasNeighborSignal(WorldData.pos(o.at()))), lastWorked)
                .stream().findFirst();
    }

    /** Off shift: wait (or sleep) at home if one is marked, else stay with the owner. */
    @Override
    public void offShift(boolean sleeping) {
        var home = WorldData.get(level().getServer()).orders(me.ownerId()).place("home");
        if (home.isEmpty()) { followOwner(4.0); return; }
        if (!WorldData.here(level(), home.get())) { navigate(home.get().dim(), WorldData.pos(home.get())); return; }
        BlockPos to = WorldData.pos(home.get());
        if (me.blockPosition().distSqr(to) > 16) travel(to);
        else { me.getNavigation().stop(); if (sleeping && me.tickCount % 200 == 0) me.heal(1); }
    }

    String debug() { return reporter.debug(); }

    // ---- per-tick housekeeping -------------------------------------------------

    private LivingEntity lastFought;

    @Override
    public void debug(String line) { reporter.debug(line); }

    void dbg(String line) { reporter.dbg(line); }

    void event(String subsystem, String caller, String action, BlockPos at, float miningBefore, float miningAfter, String reason) {
        reporter.event(subsystem, caller, action, at, miningBefore, miningAfter, reason);
    }

    void event(String subsystem, String caller, String action, BlockPos at, String reason) {
        reporter.event(subsystem, caller, action, at, mining, mining, reason);
    }

    @Override public void decision(String action, String target, String reason) {
        reporter.decision(action, target, reason);
    }

    List<String> recentEvents(int n) { return reporter.recentEvents(n); }

    /** Zero the live mining progress, recording who did it and how much was lost. Per-cell
     *  progress is kept, so returning to the cell resumes instead of starting over. */
    private void resetMining(String caller, String reason) {
        if (mining > 0) {
            event("mining", caller, "reset", miningAt, mining, 0, reason);
            if (miningAt != null) cellProgress.put(miningAt, mining); // resume this cell later
        }
        mining = 0;
    }

    /** Switch the cell being mined: save the old cell's progress, restore the new cell's. */
    private void switchMiningCell(String caller, BlockPos cell) {
        if (cell.equals(miningAt)) return;
        if (miningAt != null && mining > 0) cellProgress.put(miningAt, mining);
        float restored = cellProgress.getOrDefault(cell, 0f);
        event("mining", caller, "target-switch", cell, mining, restored,
                "from " + (miningAt == null ? "none" : miningAt.toShortString()));
        mining = restored;
        miningAt = cell.immutable();
    }

    // ---- watchdog: notice it's going nowhere --------------------------------------------

    private static final int STUCK_TICKS = 100; // 5 s of work with no movement, loot or digging progress
    private BlockPos wdAnchor;
    private int wdProgressTick, wdWorkTick = -1000, wdInv = -1, stuckLevel;
    private float wdMining;
    private boolean stuckFlag;

    /** Standing still on purpose (a line in the water, a brew, a watch): not a sign of being stuck. */
    void patient() { wdProgressTick = me.tickCount; jobTicks = 0; }

    /** Standing still in a fight (under a canopy, holding range): watchdog-calm, but the job clock still runs. */
    void stillPatient() { wdProgressTick = me.tickCount; }

    void markWork() { wdWorkTick = me.tickCount; if (stuckFlag) stuckFlag = false; }

    /** True once if the watchdog decided this job is hopeless; the brain gets FAILED and re-plans. */
    boolean stuckAbort() {
        markWork();
        if (!pendingAbort) return false;
        pendingAbort = false; endJob(); releaseStation();
        return true;
    }

    private boolean pendingAbort;

    private void watchdog() {
        int t = me.tickCount;
        if (t - wdWorkTick > 5) { wdProgressTick = t; wdAnchor = me.blockPosition(); stuckLevel = 0; pendingAbort = false; return; } // not working on anything
        int inv = 0;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) inv += me.inventory.getItem(i).getCount();
        boolean moved = wdAnchor == null || me.blockPosition().distSqr(wdAnchor) > 4;
        boolean gained = inv != wdInv, dug = mining != wdMining && mining > 0;
        if (moved) { wdAnchor = me.blockPosition(); }
        if (moved || gained || dug || station != null) wdProgressTick = t;
        // Only gaining the wanted item buys more search time. Any inventory change or
        // unrelated digging (pillaring/scaffold churn while searching for an unseen
        // block) resetting the clock let one cobbled_deepslate search run a whole
        // foundation milestone (segments 51206786809: job ticks 290/290 at cap).
        if (jobItem != null && count(jobItem) > jobHaveMark) { jobHaveMark = count(jobItem); jobTicks = 0; }
        if (gained) stuckLevel = 0;
        wdInv = inv; wdMining = mining;
        // An approach route being followed is bounded work, not being stuck: its step timeout
        // replans, and after three replans the block is skipped for five minutes. Aborting the
        // job here instead is what turned unreachable ore into a watchdog loop (issue #64).
        if (approachNodes != null && !restocking && t - approachStepSince < 700) { wdProgressTick = t; return; }
        // Prospecting is intentional underground work bounded by the job clock and its own
        // wedge guard; watchdog escape/abort here staircase-mined from y=-45 to the surface
        // with the iron pickaxe instead of branch-mining diamonds (run 50668395617).
        if ((prospectActive || t - lastProspectTick < 1200) && !escaping) { wdProgressTick = t; stuckLevel = 0; pendingAbort = false; return; }
        if (t - wdProgressTick < STUCK_TICKS) return;
        wdProgressTick = t; stuckLevel++;
        if (stuckLevel <= 2 || stuckLevel % 20 == 0) dbg("STUCK level " + stuckLevel + ": " + debugSnapshot());
        event("watchdog", "watchdog", "stuck", target, "level " + stuckLevel + " escaping=" + escaping
                + " miningAt=" + miningAt + " activity=" + activity());
        me.getNavigation().stop();
        giveUp("watchdog stuck level " + stuckLevel); wanderTo = null; if (!escaping) pillarBase = null; // mid-escape the pillar jump is the progress
        if (restockAt != null) { skipUntil.put(restockAt, t + 600); restockAt = null; }
        // Enclosed counts too: trapped inside its own shelter (roof overhead, doorway
        // path failing) is only ~3 below the heightmap, so below(6) never fired and
        // every gather failed "can't get to" in place (foundation run 50664070271).
        boolean enclosed = enclosedHere();
        if (stuckLevel >= 2 && (below(6) || enclosed) && !escaping && !me.isInWater() && !escapeCoolingDown()) { escaping = true; event("escape", "watchdog", "start", null, "stuck below ground enclosed=" + enclosed); dbg("stuck below ground: heading up"); }
        // While escaping, the ascent itself is the recovery: aborting the gather step stops the only
        // call that drives ascend(), and the brain re-plans into the same shaft forever (nightly 50568493067).
        if (stuckLevel >= 2 && !escaping && !prospectActive) pendingAbort = true; // prospecting relocates itself; abort looped at surface (run 50797557370) // second strike: let the brain re-plan (it reports "stuck" after three)
        else if (me.onGround()) me.getJumpControl().jump();
    }

    /** What its hands and feet are busy with, in words. */
    String activity() { return reporter.activity(); }

    /** The same for a person to read: the end of "Right now I'm ...". */
    String doing() { return reporter.doing(); }

    private String blockName(BlockPos p) { return dev.playertwo.mc.category.perception.Recognition.blockName(level(), p); }

    private String digging(BlockPos p) { return p == null ? "" : ", digging " + blockName(p) + " at " + p.toShortString(); }

    /** Carried damageable tools with remaining durability: a pickaxe about to break is evidence, not a surprise. */
    private String toolDurability() { return inv.toolDurability(); }

    String debugSnapshot() { return reporter.debugSnapshot(); }


    /**
     * Concise failure evidence for every test failure: final state, goal/plan context from the
     * caller, inventory/tools/POIs, per-direction dig reasons, block maps, the last few distinct
     * snapshots, collapsed movement waypoints/stops, and a meaningful decision/action timeline.
     * Raw per-tick state remains in the debug log artifact; this dump is bounded and readable.
     * Read-only: evaluating directions never digs or places.
     */
    List<String> failureDumpLines() { return reporter.failureDumpLines(); }

    /** Why digCells would block on these cells/dest, evaluated without changing the world. */
    private String digReason(java.util.List<BlockPos> cells, BlockPos dest) { return reporter.digReason(cells, dest); }

    // ---- the record kept while in danger ----------------------------------------------------


    /** Once a second while short of air, in lava, stuck in a block, stuck on a job, or for 10 s after being hurt. */
    private void diagnose() { reporter.diagnose(); }

    /**
     * One line of state, then the blocks around: layers from two above the feet to one below, each a 5x5 square with rows
     * north to south and columns west to east, the companion in the middle.
     */
    void diag(String why) { reporter.diag(why); }

    private char symbol(BlockPos p) { return reporter.symbol(p); }

    /** What is above the head: how far to the water's surface, or what is in the way first. */
    private String overhead(BlockPos head) { return reporter.overhead(head); }

    /** Out of air and not getting out by swimming: to the nearest dry spot, if there is one. */
    void teleportToAir() { state.teleportToAir(); }

    /**
     * Last-resort body safety, whatever the brain is doing: dig gravel/sand out of the head
     * cell before it suffocates (iron segment run 50611815808 died inWall at 95,19,317
     * heading up an escape staircase into a gravel column, hand-mining with no pickaxe left),
     * and clutch a fall -- water bucket first, else a scaffold block under the feet -- rather
     * than taking a cave/cliff drop at full damage.
     */
    private void safetyReflex() { state.safetyReflex(); }

    void tickServer() { state.tickServer(); }

    /**
     * Deposit what a break or kill just spawned straight into the inventory, skipping the item entity's whole
     * lifecycle (spawn packet, physics, walk-over pickup). Only items born this tick or the last are taken, from one
     * small box query per event, so mod-specific drops (loot modifiers, vein miners, custom break hooks) are
     * included because they have already happened. Whatever doesn't fit or isn't allowed stays on the ground.
     */
    void absorbFresh(net.minecraft.world.phys.AABB box) { state.absorbFresh(box); }

    private int absorbed; // items deposited straight into the inventory (shown by /companion status)

    /** Experience orbs its own work just spawned (an ore, a furnace, a grindstone): taken before they drift to anyone else. */
    void absorbXp(net.minecraft.world.phys.AABB box, String source) { state.absorbXp(box, source); }

    private void pickUpItems() { inv.pickUpItems(); }

    /** Count blocks around the companion so the planner knows what's really nearby. */
    private void scanSeen() { sight.scanSeen(memory::refreshPoiFactors); }

    // ---- Body -------------------------------------------------------------------

    @Override public String stateFingerprint() {
        BlockPos p = me.blockPosition();
        return level().dimension().location() + "|chunk " + (p.getX() >> 4) + "," + (p.getZ() >> 4)
                + "|" + (surfaceHere() ? "surface" : "underground")
                + "|" + new java.util.TreeMap<>(inventory())
                + "|" + new java.util.TreeMap<>(stored())
                + "|seen" + seen.snapshot();
    }

    @Override public Map<String, Integer> inventory() { return inv.inventory(); }

    /**
     * The planner identity of a carried stack: a filled Tech Reborn cell is qualified by
     * its fluid (techreborn:cell|techreborn:diesel), an empty cell and everything else
     * keep their plain id. Counting plain cells alone is what stops the wrong fluid
     * planning as the right one.
     */
    static String qualifiedId(ItemStack s) {
        return dev.playertwo.mc.category.perception.Recognition.qualifiedId(s, () -> Platform.heldFluid(s));
    }

    @Override public Set<String> wornOut() { return inv.wornOut(); }
    @Override public java.util.List<dev.playertwo.core.category.inventory.DefaultStocking.Copy> toolCopies() { return inv.toolCopies(); }
    int count(String item) { return inv.count(item); }

    static String idOf(ItemStack s) { return dev.playertwo.mc.category.perception.Recognition.idOf(s); }

    @Override public int ownerIdleTicks() { return state.ownerIdleTicks(); }

    @Override
    public void say(String message) { reporter.say(message); }

    private BlockPos followFrom;
    private int followStillSince;

    @Override public Status followOwner(double comfortable) { return state.followOwner(comfortable); }

    /** Only what is actually attacking: a mob targeting the owner or us, or whatever last hit the owner. Neutral mobs are left alone. */
    private LivingEntity threatTo(ServerPlayer owner) { return state.threatTo(owner); }

    @Override public Status stay() { return state.stay(); }

    @Override public Status comeToOwner(double comfortable) { return state.comeToOwner(comfortable); }


    /** Sleep primitive: nearest standing bed (derived BedBlock), respawn set, sleep when night allows. */
    @Override public Status sleep() { return interaction.sleep(); }

    /** Placing category: one carried block item onto the nearest dry, reachable
     *  cell with solid ground, through the general placeCell primitive (support,
     *  orientation and multi-cell shape derived there). No item-specific path:
     *  a bed, station or layout block all place this way. */
    @Override public Status place(String item) { return placer.place(item); }

    // ---- water ------------------------------------------------------------------------


    /**
     * Not getting anywhere in water for 10 s: swim for dry ground and jump onto 1-block ledges;
     * if still stuck after a few seconds, dig a 1-block step or place a scaffold block to climb out;
     * after 30 s, teleport there as a last resort (when that is allowed).
     */
    private void swim() { navigation.swim(); }


    boolean solid(BlockPos p) { return navigation.solid(p); }


    private BlockPos nearestDrySpot() { return navigation.nearestDrySpot(); }

    boolean open(BlockPos p) { return navigation.open(p); }

    // ---- gathering ----------------------------------------------------------------

    @Override
    public void anchorGoal() { jobAnchor = me.blockPosition(); wanderTo = null; searchPlan = null; searchLegTarget = null; }

    @Override
    public void anchorIdle() {
        // Idle chores work around the owner (or the base POI), never wherever the
        // previous job happened to end: chained chores walked 1000+ blocks into
        // unloaded chunks after the base-kit outcome had already completed (#68).
        var owner = me.ownerPlayer();
        BlockPos base = poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        jobAnchor = owner != null && owner.level() == me.level() ? owner.blockPosition()
                : base != null ? base : me.blockPosition();
        wanderTo = null; searchPlan = null; searchLegTarget = null;
    }

    // ---- shared POIs: work at the base/farm/ranch/mine, not wherever we stand ----
    void registerPoi(dev.playertwo.core.work.Pois.Kind kind, String name, BlockPos at, int radius, String detail) { memory.registerPoi(kind, name, at, radius, detail); }

    /** Observed storage is base storage: register STORAGE POI so blocked-goal
     *  base return has somewhere to go even without a shelter build. */
    void noteStorage(BlockPos at) { memory.noteStorage(at); }

    /** Nearest shared POI of a kind in this dimension, or null. */
    BlockPos poiAt(dev.playertwo.core.work.Pois.Kind kind) { return memory.poiAt(kind); }

    /** Price sources worked at a shared POI by distance to that POI, so the
     *  planner prefers the known ranch/mine/farm over unseen searching, and
     *  prices a far site honestly. Quantified goals only: this changes source
     *  cost, never invents a goal. */
    void refreshPoiFactors() { memory.refreshPoiFactors(); }

    /** Player assignment entry point (/companion poi). */
    String assignPoi(String kindName, String name, BlockPos at) { return memory.assignPoi(kindName, name, at); }

    String clearPoi(String kindName, String name) { return memory.clearPoi(kindName, name); }

    String poiSummary() { return memory.poiSummary(); }

    @Override
    public Status gather(String item, int count, Source source) {
        // Ranch/hunt check for a herd/prey here first (a spawner farm underground is
        // legitimate work); every other gather gets out of the shaft first. Clearing
        // escaping for MOB here cancelled the ascent a prey-less hunt had just started,
        // so the order wandered underground until it failed (seed 42).
        // Chest fetch is a goto to a known cell: unified navigation digs/stairs
        // there directly, escape ascent must not preempt it (segments run
        // 51229987772 chest fetch failed x15 underground).
        if (escaping && source.kind() != Source.Kind.MOB && source.kind() != Source.Kind.RANCH
                && source.kind() != Source.Kind.CHEST
                && ascend()) { pendingAbort = false; markWork(); return Status.RUNNING; }
        // Generated ore is dug for, not refused: a watchdog abort relocates the branch
        // pattern instead of failing the gather back to a planner exclusion. Only an
        // actually-running prospect has a pattern to relocate: converting every abort
        // to a heading rotation while the seen-ore surface search wandered in water
        // looped diamond gear at one shoreline cell for the whole cap (run 50902929627,
        // stuck level 52150, target none, nav idle). Otherwise let stuckAbort fail it.
        if (source.prospectable() && pendingAbort) {
            // Consume the abort as a recorded relocation to new ground even
            // when prospecting was not active: otherwise stuckAbort fails
            // instantly, the brain re-picks the identical plan on unchanged
            // state, and the loop repeats (diamond42 arrow flint x283,
            // segments 51526953025).
            pendingAbort = false; relocateProspect("watchdog abort");
        }
        if (source.kind() == Source.Kind.BLOCK && replantAt != null && BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS)) pendingAbort = false; // waiting on our tree is progress
        if (stuckAbort()) { fail(below(6) ? "I can't get out from underground to reach " + source.id() : "I can't get to " + source.id()); return Status.FAILED; }
        if (source.kind() == Source.Kind.CHEST) {
            String key = item + "|" + count + "|chest";
            if (!key.equals(jobKey)) { jobKey = key; jobItem = item; jobBaseline = count(item); jobHaveMark = jobBaseline; }
            markWork();
            Status st = logistics.withdraw(item, count, jobBaseline);
            if (st != Status.RUNNING) jobKey = null;
            return st;
        }
        if (source.kind() == Source.Kind.PEER) {
            String key = item + "|" + count + "|peer";
            if (!key.equals(jobKey)) { jobKey = key; jobItem = item; jobBaseline = count(item); jobHaveMark = jobBaseline; }
            markWork();
            Status st = logistics.borrowFromPeer(item, count, jobBaseline);
            if (st != Status.RUNNING) jobKey = null;
            return st;
        }
        String key = item + "|" + count + "|" + source.kind() + "|" + source.id();
        if (!key.equals(jobKey)) { jobKey = key; wanted = source.kind() == Source.Kind.BLOCK ? wantedBlocks(item, source) : Set.of(); lastBulk = null; jobItem = item; jobBaseline = count(item); jobHaveMark = jobBaseline; jobTicks = 0; jobTotalTicks = 0; if (jobAnchor == null) {
                // Anchor the job at the shared POI for this work (ranch/farm/mine) so every
                // companion works the same ground; only a first-ever job anchors here.
                var poiKind = source.kind() == Source.Kind.RANCH ? dev.playertwo.core.work.Pois.Kind.RANCH
                        : source.prospectable() ? dev.playertwo.core.work.Pois.Kind.MINE
                        : source.kind() == Source.Kind.BLOCK && (KnowledgeLoader.grows(
                                BuiltInRegistries.BLOCK.get(Compat.id(source.id())))
                                || BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS))
                                ? dev.playertwo.core.work.Pois.Kind.FARM : null;
                BlockPos poi = poiKind == null ? null : poiAt(poiKind);
                jobAnchor = poi != null ? poi : me.blockPosition();
            } target = null; resetMining("gather", "job switch to " + key); scanCooldown = 0; prospectActive = false; finder.clearSurvey(); coverage.clear(); searchPlan = null; searchLegTarget = null; event("gather", "gather", "job-switch", null, key); }
        if (count(item) - jobBaseline >= count) {
            if (!tree.isEmpty() && BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS) && finishTree() == Status.RUNNING) {
                jobTicks = 0; markWork(); return Status.RUNNING;
            }
            if (!scaffold.isEmpty() && tearDownScaffold() == Status.RUNNING) {
                jobTicks = 0; markWork(); return Status.RUNNING;
            }
            endJob(); return Status.SUCCESS;
        }
        // The tool this gather needs broke mid-job: fail at once so the brain re-plans with a
        // replacement, instead of prospecting by hand until it falls somewhere (iron segment
        // run 50611815808: pickaxes wore out branch-mining, hand-digging wandered to a fatal fall).
        // Prospectable gathers branch-mine host rock even when drop is by hand
        // (gravel->flint): no pickaxe at all must fail right-tool for replan,
        // not wander underground (segments 51241578378 tools={bow}).
        String needTool = source.tool() != null ? source.tool() : source.prospectable() ? "pickaxe:stone" : null;
        if (source.kind() == Source.Kind.BLOCK && needTool != null && KnowledgeLoader.TOOLS.acceptable(needTool).stream().noneMatch(t -> count(t) > 0)) {
            endJob(); fail("I don't have the right tool for " + source.id()); return Status.FAILED;
        }
        // Prospecting is bounded to the work area like wandering: branch-mining for an
        // ore that does not generate here (nether gold ore in the overworld) walked
        // 338+ blocks from the arena, relocating forever (issue #68 netherite).
        // Failing with this reason lets the brain exclude that source and replan
        // through a route that exists here instead of relocating the same dig.
        if (source.prospectable() && jobAnchor != null && !withinWanderBound(me.blockPosition())
                && !KnowledgeLoader.generatesInDimension(level(), source.id())) {
            String why = "prospecting for " + source.id() + " left the work area around "
                    + jobAnchor.toShortString() + " without finding any";
            event("prospect", "gather", "out-of-area", me.blockPosition(), why);
            endJob(); fail(why); return Status.FAILED;
        }
        // An ore that does not generate in this dimension at all (nether gold ore in
        // the overworld) will never be found by branch-mining, however bounded:
        // fail with that reason so the brain excludes it and replans through a
        // route that exists here (#68 netherite). One in sight is still gathered.
        if (source.prospectable() && seen.count(source.id()) == 0
                && !KnowledgeLoader.generatesInDimension(level(), source.id())) {
            String why = source.id() + " does not generate here (" + level().dimension().location() + ")";
            event("prospect", "gather", "wrong-dimension", me.blockPosition(), why);
            endJob(); fail(why); return Status.FAILED;
        }
        if (prospectActive || me.tickCount - lastProspectTick < 400) jobTicks = 0;
        // Search coverage model (spec): progress is coverage increase, for
        // every search kind. Exhaustion is no new coverage within the
        // give-up window; the hard cap bounds total search. Replaces the
        // chunk-reset heuristic with the declared coverage/exhaustion model.
        if (source.search() != Source.Search.SEEN && source.kind() != Source.Kind.GROW) {
            long chunk = ((long) (me.blockPosition().getX() >> 4) << 32) | (me.blockPosition().getZ() >> 4 & 0xffffffffL);
            if (coverage.record(chunk)) jobTicks = 0;
        }
        if (source.kind() == Source.Kind.GROW) jobTicks = 0; // waiting for a planted crop to ripen is progress; hard cap bounds it // branch-mining is the search; its own wedge/advance caps bound it
        if (++jobTotalTicks > HARD_CAP_TICKS) { endJob(); fail("I couldn't find or reach enough " + source.id()); return Status.FAILED; }
        // Give-up is search-plan exhaustion (all rings/bearings, recorded
        // outcomes) or the hard cap above — never a timer expiring while
        // coverage/legs are still progressing, and never anchor relocation
        // to wherever a leg ended (docs/finding-and-exploration.md). Non-search
        // sources keep the no-progress give-up.
        boolean searching = source.search() != Source.Search.SEEN && source.search() != Source.Search.PROSPECT
                && source.kind() != Source.Kind.GROW;
        if (++jobTicks > GIVE_UP_TICKS && !searching) {
            endJob(); fail("I couldn't find or reach enough " + source.id()); return Status.FAILED;
        }
        switch (source.kind()) {
            case BLOCK:
                if (source.prospectable() && prospectMoveStep()) { markWork(); return Status.RUNNING; }
                return mineStep(source);
            case MOB: return huntStep(source, item, count);
            case RANCH: return ranchStep(source, item, count);
            case GROW: return growStep(source, item, count);
            case INTERACT: return interactStep(source, item);
            default:
                if (warned.put(source.kind().name(), true) == null) say("I can't do " + source.kind().name().toLowerCase(Locale.ROOT) + " sources yet.");
                endJob();
                return Status.FAILED;
        }
    }

    private void endJob() { if (jobKey != null) event("gather", "endJob", "end", target, jobKey);
        jobKey = null; target = null; detour = null; searchLegTarget = null; resetMining("endJob", "job ended"); cellProgress.clear(); restocking = false; restockAt = null; prospectActive = false; scanCooldown = 0; tree.clear(); veinAnchor = null; tearingScaffold = false; clearApproach("job ended"); me.getNavigation().stop(); }

    /**
     * One unseen-search mechanism for every search kind
     * (docs/finding-and-exploration.md): SearchPlan ring/bearing legs from the
     * ORIGINAL job anchor. This is the only leg owner while searching —
     * random, spiral, forest-heading and waterside wander legs never
     * override a ring leg, and the anchor never relocates to a leg end.
     * Leg arrival/expiry/nav-skip/no-progress is recorded, then the
     * bearing advances; ring complete expands radius; budget exhausted
     * fails the step with that reason so the planner excludes/replans.
     */
    private Status searchStep(Source src, boolean dwellAtEndpoint) {
        if ((src.search() == Source.Search.SURFACE || src.search() == Source.Search.WATERSIDE)
                && !surfaceHere() && !escaping && !me.isInWater() && startEscape("search")) return Status.RUNNING;
        if (searchPlan == null) {
            BlockPos origin = jobAnchor != null ? jobAnchor : me.blockPosition();
            // Habitat targeting: bearings ordered by per-biome habitat
            // derivation; coverage/exhaustion semantics stay SearchPlan's.
            // Ring budget from habitat rarity: common sources exhaust
            // early and fall to the next route, rare habitat searches
            // further before exclusion (no one 264 bound for all).
            searchPlan = new dev.playertwo.core.plan.SearchPlan(origin.getX(), origin.getZ(),
                    (x, z) -> KnowledgeLoader.habitatScore(level(), src.id(), x, z),
                    dev.playertwo.core.plan.HabitatRarity.maxRadius(KnowledgeLoader.habitatFraction(level(), src.id())));
            searchLegTarget = null;
            event("gather", "search", "start", origin, src.id() + " kind=" + src.search() + " " + searchPlan.describe());
        }
        if (searchPlan.exhausted()) {
            String why = "searched every ring/bearing around " + searchPlan.describe()
                    + " without finding " + src.id();
            event("gather", "search", "exhausted", me.blockPosition(), why);
            endJob(); fail(why); return Status.FAILED;
        }
        jobTicks = 0; // leg/coverage progress; budget + hard cap bound give-up
        if (me.tickCount < searchDwellUntil) { me.getNavigation().stop(); return Status.RUNNING; }
        if (searchLegTarget == null) {
            int[] xz = searchPlan.legTarget();
            int y = level().hasChunk(xz[0] >> 4, xz[1] >> 4)
                    ? level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xz[0], xz[1])
                    : me.blockPosition().getY();
            BlockPos leg = new BlockPos(xz[0], y, xz[1]);
            if (src.search() == Source.Search.WATERSIDE || src.search() == Source.Search.CAST) {
                BlockPos water = waterEdgeNear(leg, 32);
                if (water != null) leg = water;
            }
            searchLegTarget = leg.immutable();
            double dist = Math.sqrt(me.blockPosition().distSqr(searchLegTarget));
            searchLegUntil = me.tickCount + (int) (dist * 40) + 1200;
            searchLegBestDist = dist; searchLegProgressAt = me.tickCount;
            event("gather", "search", "leg", searchLegTarget,
                    src.id() + " kind=" + src.search() + " " + searchPlan.describe() + " covered=" + coverage.covered());
        }
        double dist = Math.sqrt(me.blockPosition().distSqr(searchLegTarget));
        String outcome = null;
        if (dist < 3) outcome = "arrived";
        else if (navSkippedNear(searchLegTarget)) outcome = "nav-skipped";
        else if (me.tickCount > searchLegUntil) outcome = "expired";
        else if (dist < searchLegBestDist - 4) { searchLegBestDist = dist; searchLegProgressAt = me.tickCount; }
        else if (me.tickCount - searchLegProgressAt > 600) outcome = "no-progress";
        if (outcome != null) {
            event("gather", "search", "leg-outcome", searchLegTarget,
                    src.id() + " " + outcome + " " + searchPlan.describe() + " covered=" + coverage.covered()
                            + " pos=" + me.blockPosition().toShortString());
            searchPlan.advance(outcome);
            searchLegTarget = null;
            wanderTo = null;
            if (dwellAtEndpoint && outcome.equals("arrived")) searchDwellUntil = me.tickCount + 200;
            return Status.RUNNING;
        }
        travelNav(searchLegTarget);
        return Status.RUNNING;
    }

    /** Known water edge near a leg target (loaded chunks only), or null. */
    private BlockPos waterEdgeNear(BlockPos near, int radius) {
        BlockPos best = null; double bestD = Double.MAX_VALUE;
        for (int x = -radius; x <= radius; x += 4) for (int z = -radius; z <= radius; z += 4) {
            int wx = near.getX() + x, wz = near.getZ() + z;
            if (!level().hasChunk(wx >> 4, wz >> 4)) continue;
            int y = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);
            BlockPos cell = new BlockPos(wx, y - 1, wz);
            if (!level().getFluidState(cell).is(net.minecraft.tags.FluidTags.WATER)) continue;
            double d = near.distSqr(cell);
            if (d < bestD) { bestD = d; best = cell.above(); }
        }
        return best;
    }

    /**
     * Cast source (obsidian): seen block is mined by mineStep; unseen, make it.
     * Fill a water bucket at seen water, find lava (seen, or branch-dig to the
     * lava level), pour water onto a lava source, mine the cast obsidian.
     * No bucket and no lava/water route fails with that reason instead of
     * "couldn't find or reach" with no route (nether, run 51483212093).
     */
    private Status castStep(Source src) {
        BlockPos lava = findBlock(net.minecraft.world.level.block.Blocks.LAVA);
        if (lava != null && !level().getFluidState(lava).isSource()) lava = null;
        if (count("minecraft:water_bucket") > 0 && lava != null) {
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(lava)) > REACH_SQ) {
                travelNav(lava.above(2));
                return Status.RUNNING;
            }
            BlockPos pour = lava.above();
            if (mayChange(pour) && level().getBlockState(pour).canBeReplaced()) {
                level().setBlock(pour, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState(), 3);
                removeItems("minecraft:water_bucket", 1);
                giveItem("minecraft:bucket", 1);
                event("gather", "castStep", "pour", lava, "water on lava source, casting " + src.id());
                scanCooldown = 0;
            }
            return Status.RUNNING;
        }
        if (count("minecraft:water_bucket") == 0) {
            if (count("minecraft:bucket") == 0) {
                endJob(); fail("I need a bucket to cast " + src.id() + " from lava and water");
                return Status.FAILED;
            }
            BlockPos water = findBlock(net.minecraft.world.level.block.Blocks.WATER);
            if (water != null && level().getFluidState(water).isSource()) {
                if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(water)) > REACH_SQ) {
                    travelNav(water.above(1));
                    return Status.RUNNING;
                }
                removeItems("minecraft:bucket", 1);
                giveItem("minecraft:water_bucket", 1);
                event("gather", "castStep", "fill", water, "filled water bucket for casting");
                return Status.RUNNING;
            }
            return searchStep(src, false);
        }
        // Water carried, no lava in sight: dig to the lava level and branch.
        prospectActive = true;
        lastProspectTick = me.tickCount;
        int lavaY = level().getMinBuildHeight() + 10;
        BlockPos p = me.blockPosition();
        if (p.getY() > lavaY + 1) return stairDown(p) ? Status.RUNNING : Status.RUNNING;
        if (p.getY() < lavaY - 1) return stairUp(p) ? Status.RUNNING : Status.RUNNING;
        branch(p);
        return Status.RUNNING;
    }

    private Status mineStep(Source src) {
        // Prospectable ore with no pickaxe at all (all broken mid-plan,
        // segment 51401104787 hand-mining scaffold to cap): fail the step
        // so the brain replans with a pickaxe crafted first. Hand-wandering
        // after ore that needs a pickaxe to drop is never progress.
        if (src.prospectable() && inventory().keySet().stream().noneMatch(id -> id.endsWith("_pickaxe"))) {
            event("gather", "mineStep", "no-pickaxe", null, src.id());
            endJob(); fail("I need a pickaxe to mine " + src.id()); return Status.FAILED;
        }
        Block block = BuiltInRegistries.BLOCK.get(Compat.id(src.id()));
        if (restocking && restock()) { noProgress = 0; return Status.RUNNING; }
        if (tearingScaffold) {
            if (!scaffold.isEmpty() && !escaping && tearDownScaffold() == Status.RUNNING) { noProgress = 0; return Status.RUNNING; }
            tearingScaffold = false;
        }
        // Climb back down from a previous step's pillar before scanning or digging for something else.
        // Prospecting bridge landings are infrastructure, not a pillar to reclaim: tearing
        // one down between plan steps made stair-up place->mine->place the same step block
        // forever at 21,6,3 (diamond run 50695057722, event ring bridge-landing/mining loop).
        if (!scaffold.isEmpty() && !Objects.equals(jobKey, scaffoldJob) && tree.isEmpty() && !escaping
                && !prospectActive && me.tickCount - lastProspectTick >= 400 && tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
        if (detour != null && level().getBlockState(detour).isAir()) { detour = null; resetMining("mineStep", "detour already air"); }
        if (target != null && !level().getBlockState(target).is(block) && !wanted.contains(level().getBlockState(target).getBlock()) && !target.equals(chopping)) { target = null; detour = null; resetMining("mineStep", "target no longer wanted block"); }
        if (target == null) {
            if (--scanCooldown > 0) { if (prospectActive && prospecting(src.id())) prospect(block, src.id(), src.prospectable());
                // Active search leg is ticked every tick between scans:
                // steering only on scan ticks took 2340t for 38 blocks
                // (arena 51514579994 ring0 bearing225 at cap).
                else if (searchLegTarget != null) return searchStep(src, false);
                return Status.RUNNING; } // keep digging/searching between looks around
            scanCooldown = 20;
            skipUntil.values().removeIf(t -> t < me.tickCount);
            if (approachDrops()) return Status.RUNNING; // collect what we just broke before digging more
            Set<Block> any = new HashSet<>(wanted); any.add(block);
            target = findBlock(any);
            if (target != null) event("gather", "mineStep", "target-acquired", target,
                    src.id() + " job=" + jobKey + " anchor=" + (jobAnchor == null ? "none" : jobAnchor.toShortString()));
            if (target == null && within != null) { endJob(); return Status.FAILED; }
            bestDist = Double.MAX_VALUE; noProgress = 0;
            if (target == null) {
                if (block.defaultBlockState().is(BlockTags.LOGS) && waitingForTree(block)) { jobTicks = 0; return Status.RUNNING; }
                // Never reclaim prospecting infrastructure mid-prospect: this teardown mined
                // the bridge landing digCells had just placed, so prospecting placed it
                // again, forever, at -236,-25,-192 (diamond gear run 50737615481).
                if (!scaffold.isEmpty() && !Objects.equals(jobKey, scaffoldJob) && !prospectActive && me.tickCount - lastProspectTick >= 400
                        && tearDownScaffold() == Status.RUNNING) { scanCooldown = 0; return Status.RUNNING; } // same-job approach scaffold: tearing it down placed/mined same cell x81 (shelter run 50984218193)
                // No x-ray surface search: hidden ore is never targeted or searched
                // for by position. Prospecting digs to the ore's worldgen level and
                // branch-mines; only ore exposed in tunnel walls is then gathered.
                if (prospect(block, src.id(), src.prospectable())) return Status.RUNNING; // nothing in sight: dig where it's found, the way a player would
                prospectActive = false;
                // Cast sources (obsidian) are made, not just found: lava + water.
                if (src.search() == Source.Search.CAST) return castStep(src);
                // Surface/waterside sources are searched on the surface: underground
                // with none in sight means escape first, one classification.
                // Sugar cane wandered underground x7748 (enchant, run 51483212093).
                boolean surfaceSearch = src.search() == Source.Search.SURFACE || src.search() == Source.Search.WATERSIDE;
                if (surfaceSearch && !surfaceHere() && !escaping && !me.isInWater() && startEscape("gather")) return Status.RUNNING;
                // Surface resource, none in sight, below ground (or shut in), and the escape
                // that would get us to it is cooling down after wedging near here: fail now
                // with that reason. Falling through to wander looped in place underground
                // for the whole foundation cap (seed 1 run 50752369662: idle log stock,
                // 19 oak logs carried, stuck 86, escaping=false). Failing lets the brain
                // exclude the source and rest the idle chore instead. The reason avoids
                // "can't get out from underground", which the brain retries in place.
                boolean surfaceResource = surfaceSearch;
                if (surfaceResource && (below(6) || enclosedHere()) && !escaping && !me.isInWater() && escapeCoolingDown()) {
                    String why = "my last way out wedged near here and there is no " + src.id() + " in reach down here";
                    event("gather", "mineStep", "blocked-cooldown", null, why + " at " + me.blockPosition().toShortString());
                    endJob(); fail(why); return Status.FAILED;
                }
                if (src.search() == Source.Search.SEEN) {
                    String why = "no " + src.id() + " in sight and it has no search route here";
                    event("gather", "mineStep", "seen-only-unseen", me.blockPosition(), why);
                    endJob(); fail(why); return Status.FAILED;
                }
                dbg("no reachable " + src.id() + " in sight; searching ring/bearing");
                return searchStep(src, false);
            }
            prospectActive = false;
            treeWaitStartTick = -1;
            aimAtTrunk();
            dbg("target " + src.id() + " at " + target.toShortString());
        }
        BlockPos work = detour != null ? detour : target;
        Vec3 center = Vec3.atCenterOf(work);
        me.getLookControl().setLookAt(center.x, center.y, center.z);
        double dist = me.getEyePosition().distanceToSqr(center);
        if (dist > REACH_SQ) {
            if (dist < bestDist - 0.25) { bestDist = dist; noProgress = 0; } else noProgress++;
            // Nothing is unreachable in Minecraft: the goal cell goes to the one
            // navigation component, which walks, digs a staircase or tunnel,
            // bridges, pillars or swims as the route prices it, and escalates
            // itself when walking stops closing. Callers do not steer, watch
            // stall timers, or hand-escalate vanilla movement to digging.
            gotoWithinReach(work);
            if (noProgress > 900) giveUp("not closing on target, noProgress=" + noProgress);
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (detour == null) {
            BlockPos blocker = obstruction(target);
            if (blocker != null) { dbg("clearing " + BuiltInRegistries.BLOCK.getKey(level().getBlockState(blocker).getBlock()) + " at " + blocker.toShortString() + " in front of " + target.toShortString()); detour = blocker; resetMining("mineStep", "clearing obstruction"); work = blocker; } // cut through the leaves instead of reaching through them
        }
        BlockState state = level().getBlockState(work);
        ServerPlayer fake = fakePlayer();
        ItemStack tool = equipBestTool(state);
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setOnGround(true); // otherwise the fake player mines at a fifth of normal speed
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        if (detour != null && state.getDestroySpeed(level(), work) < 0) { giveUp("detour unbreakable"); return Status.RUNNING; }
        // Without the right tool a block that needs one yields nothing; fail fast so the planner re-plans with a tool.
        if (detour == null && state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state)) { endJob(); fail("I don't have the right tool for " + src.id()); return Status.FAILED; }
        // The whole tree is known either way; it only comes down at once through a tree mod or when that's switched on.
        boolean inTree = detour == null && tree.contains(work);
        boolean byMod = inTree && treeModActs(tool);
        boolean felling = byMod || inTree && SettingsStore.SETTINGS.instantFelling;
        // Tree Harvester only fells for someone crouching; the pose is what counts as crouching, not just the key.
        // (a vein mining mod may be set to want it too; with the default setting it makes no difference)
        crouch(fake, byMod && Platform.modLoaded("treeharvester") && !Platform.modLoaded("fallingtree") || isOre(state) && Platform.modLoaded("veinminer"));
        // Instant felling costs what cutting the logs one by one would have. A tree mod sets its own price.
        switchMiningCell("mineStep", work);
        float miningBefore = mining;
        mining += destroyProgress(state, fake, work, tool) * me.progress().workSpeed("mining") / (felling && !byMod ? tree.size() : 1);
        event("mining", "mineStep", "progress", work, miningBefore, mining,
                blockName(work) + " tool=" + (tool.isEmpty() ? "hand" : idOf(tool)) + " detour=" + (detour != null));
        me.swing(InteractionHand.MAIN_HAND);
        level().destroyBlockProgress(me.getId(), work, Math.min(9, (int) (mining * 10)));
        tidyTicks = 0;
        if (mining >= 1f) {
            level().destroyBlockProgress(me.getId(), work, -1);
            var box = felling ? treeBox() : new net.minecraft.world.phys.AABB(work);
            fake.gameMode.destroyBlock(work);
            crouch(fake, false);
            // Some tree mods take several chops, leaving a part-chopped block behind until the tree goes.
            if (felling && Platform.modLoaded("treechop") && !level().getBlockState(work).isAir()) {
                chopping = work; resetMining("mineStep", "tree mod part-chopped");
                absorbFresh(box.inflate(4.0));
                return Status.RUNNING;
            }
            chopping = null;
            if (felling) fell(fake, work, byMod);
            absorbFresh(box.inflate(4.0));
            absorbXp(box.inflate(4.0), "mining");
            me.gain("break", 1);
            if (state.is(BlockTags.LOGS)) lastLog = work;
            if (isOre(state)) {
                lastOre = work; veinAnchor = work; veinBlock = state.getBlock(); tidyTicks = 0;
                // A vein mining mod breaks the rest a moment later: stay for what drops.
                if (Platform.modLoaded("veinminer")) { veinModAt = work; veinModUntil = me.tickCount + 15; }
            }
            if (detour == null && isBulk(state)) lastBulk = work;
            if (tool.isEmpty()) cleanEmpty();
            if (detour != null) detour = null; else { if (work.equals(approachTarget)) completeApproach(); target = null; scanCooldown = 0; }
            resetMining("mineStep", "block broken");
            cellProgress.remove(work);
        }
        return Status.RUNNING;
    }

    /**
     * A path that brings {@code work} within mining reach. Plain {@code createPath(work, 1)} fails or routes onto the
     * cliff top when a block sits two or three up on a cave wall, so if it misses reach, try a standable spot at each
     * nearby elevation within mining reach of {@code work}.
     */
    private net.minecraft.world.level.pathfinder.Path pathTo(BlockPos work) { return navigation.pathTo(work); }

    private boolean reachesBlock(net.minecraft.world.level.pathfinder.Path path, BlockPos work) { return navigation.reachesBlock(path, work); }

    /** Nearest standable spot at each elevation from which our eyes are within mining reach of {@code work}. */
    private List<BlockPos> standSpotsFor(BlockPos work) { return navigation.standSpotsFor(work); }

    private static void crouch(ServerPlayer fake, boolean down) { dev.playertwo.mc.category.navigation.Navigation.crouch(fake, down); }

    private void giveUp(String reason) {
        event("gather", "giveUp", "give-up", target, mining, 0,
                reason + " escaping=" + escaping + " miningAt=" + miningAt);
        if (target != null) { dbg("give up on " + target.toShortString() + " (skip 30s): " + reason); skipUntil.put(target, me.tickCount + 600); }
        target = null; detour = null; resetMining("giveUp", reason); scanCooldown = Math.min(scanCooldown, 5);
        clearApproach("give up: " + reason);
    }

    // ---- approach: dig / bridge / pillar to a block walking can't reach ---------------------

    private List<int[]> approachNodes;
    private BlockPos approachTarget;
    private int approachIndex, approachReplans, approachStepSince, approachPlacements;
    private boolean approachRestockTried;
    /** Current route is one segment of a longer goto; splice the next segment on while moving. */
    private boolean approachPartial;
    private double approachBestDist = Double.MAX_VALUE;
    private int approachBestTick;

    private boolean approachBackingUp;

    // Path commitment (2026-12-24 correction): navigation plans once and
    // each step continues the same path; replan only when the situation
    // changed, with the reason recorded. approachTarget is the committed
    // destination, approachWork the work cell the executor must not dig.
    private final dev.playertwo.core.nav.PathCommitment commitment = new dev.playertwo.core.nav.PathCommitment();
    private BlockPos approachWork;
    /** Committed path is itself survival (escape/flee): later survival
     *  targets continue it instead of replanning every tick as the
     *  recomputed surface/away cell moves. */
    private boolean approachPreemptive;
    /** Blocks this path placed and expects to still be there until its step
     *  is passed; removal is a world change under the committed path. */
    private final java.util.Map<BlockPos, String> approachPlaced = new java.util.HashMap<>();

    private static String planKey(java.util.List<int[]> nodes) {
        StringBuilder b = new StringBuilder();
        for (int[] n : nodes) b.append(n[0]).append(',').append(n[1]).append(',').append(n[2]).append(';');
        return b.toString();
    }

    private String pathFingerprint(BlockPos dest, java.util.List<int[]> nodes) {
        StringBuilder b = new StringBuilder(me.blockPosition().toShortString())
                .append('@').append(dest.toShortString());
        if (nodes.size() > 1) {
            int[] n = nodes.get(1);
            BlockPos step = new BlockPos(n[0], n[1], n[2]);
            b.append('|').append(blockName(step.below())).append('/')
             .append(blockName(step)).append('/').append(blockName(step.above()));
        }
        return b.toString();
    }

    /** Commit a freshly planned path, or refuse it. Returns true when the
     *  caller should execute approachNodes (new commit or same path
     *  continuing); false when a different committed path keeps executing
     *  or the identical plan was already invalidated on this state. */
    private boolean commitPath(BlockPos dest, BlockPos work, java.util.List<int[]> nodes,
                               int placements, boolean partial, String reason) {
        var decision = commitment.request(dest.toShortString(), planKey(nodes), pathFingerprint(dest, nodes));
        switch (decision) {
            case CONTINUE -> { return approachNodes != null; }
            case TARGET_CHANGE -> {
                event("nav", "path", "target-change-refused", dest,
                        "committed path to " + commitment.activeTarget() + " continues; new target waits or preempts");
                return false;
            }
            case IDENTICAL_REPLAN -> {
                skipApproach(work, "identical path replanned on unchanged state (last invalidation: "
                        + commitment.lastInvalidationReason() + ")");
                return false;
            }
            default -> {
                approachNodes = nodes;
                approachTarget = dest.immutable();
                approachWork = work.immutable();
                approachIndex = Math.min(1, nodes.size() - 1);
                approachPlacements = placements;
                approachPartial = partial;
                approachStepSince = me.tickCount;
                approachBestDist = Double.MAX_VALUE;
                approachBestTick = me.tickCount;
                approachPlaced.clear();
                event("nav", "path", "commit", dest,
                        nodes.size() + " steps, " + placements + " placements, reason=" + reason);
                return true;
            }
        }
    }

    /** Situation changed: end the committed path with a recorded reason. */
    private void clearApproach(String reason) {
        if (commitment.active())
            event("nav", "path", "invalidate", approachTarget, "reason=" + reason);
        commitment.invalidate(reason,
                reason.startsWith("survival preemption") || reason.equals("job ended")
                        || reason.startsWith("build target no longer needed") || reason.equals("build reset")
                        ? dev.playertwo.core.nav.PathCommitment.Cause.OUTSIDE
                        : dev.playertwo.core.nav.PathCommitment.Cause.SELF);
        approachNodes = null; approachTarget = null; approachWork = null; approachIndex = 0;
        approachReplans = 0; approachRestockTried = false;
        approachPartial = false; approachBackingUp = false;
        approachPlaced.clear();
        approachPreemptive = false;
        me.setSprintWanted(false);
    }

    /** Path walked to its end: complete, not invalidated; may be planned again later. */
    private void completeApproach() {
        commitment.complete();
        approachNodes = null; approachTarget = null; approachWork = null; approachIndex = 0;
        approachReplans = 0; approachRestockTried = false;
        approachPartial = false; approachBackingUp = false;
        approachPlaced.clear();
        approachPreemptive = false;
        me.setSprintWanted(false);
    }

    /** No route, or routes keep failing: skip this block for five minutes and let the scan pick another. */
    private void skipApproach(BlockPos work, String why) {
        // Recording is idempotent while state is unchanged: re-recording
        // the same skip every tick is the loop fingerprint, not new
        // evidence. Clearing the approach still happens every call.
        boolean already = skipRegistry.blocked(work.getX(), work.getY(), work.getZ(), cellFingerprint(work));
        if (!already) {
            dbg(why + ": skipping " + work.toShortString() + " for 5m");
            skipRegistry.record(work.getX(), work.getY(), work.getZ(), me.tickCount, why, cellFingerprint(work));
            event("nav", "skipApproach", "skip", work, "reason=" + why + " fingerprint=" + cellFingerprint(work) + " pos=" + me.blockPosition().toShortString());
        }
        skipUntil.put(work, me.tickCount + 6000);
        if (navPlanTarget != null && work.equals(navPlanTarget.above(2))) {
            navSkipTarget = navPlanTarget; navSkipUntil = me.tickCount + 6000; navPlanTarget = null;
        }
        if (work.equals(target)) { target = null; detour = null; resetMining("skipApproach", why); scanCooldown = Math.min(scanCooldown, 5); }
        clearApproach("skipped: " + why);
    }

    /** Real progress on an approach step: the watchdog should not call this stuck. */
    private void noteProgress() { wdProgressTick = me.tickCount; wdAnchor = me.blockPosition(); }

    /**
     * Plan a dig/bridge/pillar route to {@code work} and start following it. With placement
     * allowed the route may bridge and pillar; without scaffold blocks (or when restocking
     * failed) it staircases through the rock instead, which needs nothing carried. Only bedrock,
     * lava and protected blocks make a route impossible, and then the block is skipped for five
     * minutes so the scan picks another instead of looping back to the same unreachable ore.
     */
    private void startApproach(BlockPos work, boolean allowPlacement) {
        // Committed path continues: a caller asking again for the same work
        // does not replan; a different work waits for the committed path.
        if (approachNodes != null && commitment.active()) {
            if (work.equals(approachWork) || work.equals(approachTarget)) { followApproach(approachWork); return; }
            event("nav", "path", "target-change-refused", work,
                    "committed path to " + commitment.activeTarget() + " continues");
            followApproach(approachWork);
            return;
        }
        if (skipBlocked(work)) return; // skipped work is not re-approached unchanged, any caller
        if (!me.onGround() && !me.isInWater()) return; // plan from where we land, not mid-fall
        if (!work.equals(approachTarget)) { approachReplans = 0; approachRestockTried = false; }
        BlockPos here = me.blockPosition();
        // Reach 3.1, not 3.3: eye reach is 3.6, and a route ending at 3.3 left
        // the body offset/fallen just out of reach, replanning to a 5-minute
        // skip (bridge-to-log run 51281699069). 2.8 forced one extra bridge
        // node the executor fell from (run 51283463657); 3.1 keeps margin both ways.
        var plan = ApproachPath.plan(voxelWorld(work), new int[]{here.getX(), here.getY(), here.getZ()},
                new int[]{work.getX(), work.getY(), work.getZ()}, 3.1, 6, allowPlacement);
        if (plan == null && allowPlacement) { startApproach(work, false); return; }
        if (plan == null) {
            skipApproach(work, "no dig/bridge route (bedrock, lava or protected)");
            return;
        }
        if (!commitPath(work, work, plan.nodes(), plan.placements(), false,
                allowPlacement ? "approach planned" : "approach planned digging only")) return;
        me.getNavigation().stop();
        dbg("approach to " + work.toShortString() + ": " + plan.nodes().size() + " steps, "
                + plan.placements() + " blocks to place" + (allowPlacement ? "" : " (digging only)"));
    }

    /** Follow the planned route one cell at a time: dig what's in the way, place what's missing, step. */
    private void followApproach(BlockPos work) { navigation.followApproach(work); }

    /** Sampled straight line body -> node centre: feet/head open and floor solid all the way. */
    private boolean corridorClear(int[] node) { return navigation.corridorClear(node); }

    private boolean arrived(int[] node) { return navigation.arrived(node); }

    /** Sprinted/lookahead past a level node without centring on it: count it and keep moving. */
    private boolean passedClearNode(int[] node) { return navigation.passedClearNode(node); }

    /** A planned placement with nothing to place: fetch blocks once, else replan digging-only. */
    private void placementNeeded(BlockPos work) { navigation.placementNeeded(work); }

    /** The world as the approach pathfinder sees it, with per-plan caching of cell costs. */
    private ApproachPath.VoxelWorld voxelWorld(BlockPos work) { return navigation.voxelWorld(work); }

    /** First solid block between the eyes and the target that isn't the target itself (leaves in front of a log), if we may break it. */
    private BlockPos obstruction(BlockPos t) { return navigation.obstruction(t); }

    // ---- how each kind of material is taken ---------------------------------------------

    private Set<Block> wanted = Set.of();
    private BlockPos lastOre, veinAnchor, lastBulk;
    private Block veinBlock;

    /** Every natural block that gives the item with the same tool: grass blocks as well as dirt, deepslate ore as well as stone ore. */
    private Set<Block> wantedBlocks(String item, Source source) { return finder.wantedBlocks(item, source); }
    private boolean isOre(BlockState s) { return finder.isOre(s); }
    private static boolean isBulk(BlockState s) { return dev.playertwo.mc.category.finding.Finder.isBulk(s); }
    private boolean nearWater(BlockPos p) { return finder.nearWater(p); }
    int groundUnder(BlockPos p) { return finder.groundUnder(p); }

    // ---- no x-ray: only what a player could see ---------------------------------------------

    /** True if any face of the block touches something see-through (air, leaves, glass, water...). */
    private boolean exposed(BlockPos p) { return sight.exposed(p); }

    /** An exposed face with a clear line (leaves count as see-through) from our eyes. */
    boolean visible(BlockPos p) { return sight.visible(p); }

    // ---- prospecting: stair down to the ore's level, then branch mine ------------------------

    /**
     * Branch mining as a player does it: a staircase down to the depth the ore is found at, then 1x2 tunnels along a spine with a
     * side branch every third block (two solid blocks between neighbouring tunnels, so every branch exposes fresh stone).
     * Whatever becomes visible is mined by the normal path; this only decides where to dig next.
     */
    private String prospectId = "";
    private boolean prospectActive;
    private int prospectY, prospectCyc, prospectK, prospectAdvances, prospectBlocked, lastProspectTick = -1000;
    private net.minecraft.core.Direction pdir = net.minecraft.core.Direction.NORTH;
    private BlockPos prospectCursor;

    private boolean prospecting(String id) { return finder.prospecting(id); }
    private void relocateProspect(String reason) { finder.relocateProspect(reason); }
    private boolean prospectMoveStep() { return finder.prospectMoveStep(); }
    private boolean prospect(Block block, String blockId, boolean prospectable) { return finder.prospect(block, blockId, prospectable); }

    private enum Dig { DONE, WORKING, BLOCKED }

    private boolean unsafe(BlockPos cell) {
        // Lava in or beside the cell would flow into the dig; water beside it only makes it wet.
        // Treating neighbouring water as fatal blocked the escape staircase in all four
        // directions beside an aquifer, spinning direction every tick for a whole milestone
        // cap (segments run 50596626235, base kit torch at 57,49,-2).
        if (!level().getFluidState(cell).isEmpty()) return true;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (level().getFluidState(cell.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        return false;
    }


    /** Destroy progress, guarded: some mods' break-speed handlers assume a real client connection
     *  and NPE on a fake player (Tree Harvester via Collective). Fall back to the vanilla formula. */
    private float destroyProgress(BlockState state, ServerPlayer fake, BlockPos pos, ItemStack tool) {
        try {
            return state.getDestroyProgress(fake, level(), pos);
        } catch (RuntimeException e) {
            float hardness = state.getDestroySpeed(level(), pos);
            return hardness < 0 ? 0 : tool.getDestroySpeed(state) / hardness / (tool.isCorrectToolForDrops(state) ? 30f : 100f);
        }
    }

    private BlockPos miningAt;

    /** Break one adjacent block with the best tool; false while it's still in progress. */
    boolean mineCell(BlockPos cell) {
        // Suffocating: the reflex digs the head/buried cell this tick; any other
        // mining same tick switches the shared progress cell and neither dig
        // completes while the column refills (inWall deaths, run 51208549097).
        if (me.tickCount == suffocationTick && !cell.equals(me.blockPosition().above())
                && !cell.equals(me.blockPosition())) return false;
        BlockState st = level().getBlockState(cell);
        if (st.isAir() || !st.getFluidState().isEmpty()) return true;
        Vec3 c = Vec3.atCenterOf(cell);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        ServerPlayer fake = fakePlayer();
        ItemStack tool = equipBestTool(st);
        fake.setPos(me.getX(), me.getY(), me.getZ()); fake.setOnGround(true);
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        switchMiningCell("mineCell", cell);
        float miningBefore = mining;
        mining += destroyProgress(st, fake, cell, tool) * me.progress().workSpeed("mining");
        event("mining", "mineCell", "progress", cell, miningBefore, mining,
                blockName(cell) + " tool=" + (tool.isEmpty() ? "hand" : idOf(tool)) + " escaping=" + escaping);
        me.swing(InteractionHand.MAIN_HAND);
        level().destroyBlockProgress(me.getId(), cell, Math.min(9, (int) (mining * 10)));
        if (mining < 1f) return false;
        level().destroyBlockProgress(me.getId(), cell, -1);
        String toolId = tool.isEmpty() ? "" : idOf(tool);
        fake.gameMode.destroyBlock(cell);
        absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0));
        absorbXp(new net.minecraft.world.phys.AABB(cell).inflate(3.0), "mining");
        if (tool.isEmpty()) {
            if (!toolId.isEmpty()) {
                toolBreakTotal++; dbg("tool broke: " + toolId + " mining " + cell.toShortString());
                event("tool", "mineCell", "broke", cell, toolId + " while mining " + blockName(cell));
            }
            cleanEmpty();
        }
        event("mining", "mineCell", "broken", cell, mining, 0, blockName(cell));
        approachBestTick = me.tickCount; // a broken block is progress, even holding position clearing a column
        resetMining("mineCell", "block broken");
        cellProgress.remove(cell);
        return true;
    }

    /** Lava in or beside the cell: the one fluid a dig must not open into. Water only makes it wet. */
    private boolean lavaUnsafe(BlockPos cell) {
        if (level().getFluidState(cell).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (level().getFluidState(cell.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        return false;
    }

    /**
     * Clear the cells in order (stopping at lava or bedrock), then walk into {@code dest}.
     * Water-filled cells are swum through, not treated as walls: a prospecting staircase that
     * meets a flooded cave digs on through it the way a player would, instead of rotating
     * through all four directions, giving up, and wandering in the aquifer until the job
     * clock runs out (iron segment, run 50601929787).
     */
    private boolean digBlockedOverhead;
    private String lastBlockedReason = "";

    /** Record a digCells blockage, at most once per 100 ticks per reason+position. */
    private void blockedEvent(BlockPos at, String reason) { reporter.blockedEvent(at, reason); }

    private Dig digCells(java.util.List<BlockPos> cells, BlockPos dest) {
        digBlockedOverhead = false;
        // Gravel or sand already on our head: dig it out before anything else, or it suffocates.
        BlockPos head = me.blockPosition().above();
        if (level().getBlockState(head).getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
            mineCell(head);
            return Dig.WORKING;
        }
        BlockPos feet = me.blockPosition();
        // Support-before-dig: clear a falling column over the destination from
        // beside the step BEFORE removing the cells that support it. Clearing
        // after mining let the column fall into the head cell and refill it
        // (segments run 51208549097 inWall deaths digging sand head cell).
        if (clearFalling(dest)) { holdPosition(); return Dig.WORKING; }
        for (BlockPos cell : cells) {
            BlockState st = level().getBlockState(cell);
            if (st.isAir() || !st.getFluidState().isEmpty() && !st.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) continue;
            if (lavaUnsafe(cell) || st.getDestroySpeed(level(), cell) < 0) {
                // Lava beside the cell over our own head blocks the escape staircase in
                // every direction (that headroom cell is in every direction's cell list),
                // so rotating never helps: flag it like falling/fluid overhead so the
                // staircase tunnels sideways out from under the pocket instead
                // (bow milestone run 50930961983, lava beside -326,-39,61, 1560s cap).
                if (lavaUnsafe(cell) && cell.getX() == feet.getX() && cell.getZ() == feet.getZ()
                        && cell.getY() > feet.getY()) digBlockedOverhead = true;
                blockedEvent(cell, lavaUnsafe(cell) ? "lava beside cell" : "unbreakable"); return Dig.BLOCKED;
            }
            // Never dig straight down through our own floor, and never mine the cell over
            // our own head when falling blocks or fluid sit on top of it: removing it
            // drops/pours them onto us (gravel suffocation, iron segment 50611815808).
            // Blocked turns the staircase instead of digging through.
            if (cell.equals(feet.below())) { blockedEvent(cell, "own floor: never dig straight down"); return Dig.BLOCKED; }
            if (cell.getX() == feet.getX() && cell.getZ() == feet.getZ() && cell.getY() > feet.getY()) {
                BlockState above = level().getBlockState(cell.above());
                if (above.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                        || !above.getFluidState().isEmpty()) { digBlockedOverhead = true; blockedEvent(cell, "falling/fluid over head cell"); return Dig.BLOCKED; }
            }
            if (!mineCell(cell)) return Dig.WORKING;
        }
        if (lavaUnsafe(dest)) { blockedEvent(dest, "lava beside destination"); return Dig.BLOCKED; }
        // Check below before stepping in: a staircase/tunnel step whose landing floor is
        // fluid, or open air with no floor within a safe drop, is a cave/lava edge, not a
        // step. Turn instead of walking off it. (Swimming steps are exempt: dest fluid
        // was already refused for lava, and water steps are swum, not fallen into.)
        if (!me.isInWater() && level().getFluidState(dest).isEmpty()) {
            if (!level().getFluidState(dest.below()).isEmpty()) {
                // Water under the landing: bridge it with carried scaffold instead of
                // blocking every heading and relocating in place (iron run 50992049651,
                // stair blocked fluid under landing x394 at 115,64,-12). Lava stays blocked.
                String id = scaffoldItem();
                if (!level().getFluidState(dest.below()).is(net.minecraft.tags.FluidTags.LAVA)
                        && id != null && mayChange(dest.below())
                        && !me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(dest.below()))) {
                    event("nav", "digCells", "bridge-fluid", dest.below(), "fluid under landing, placing " + id);
                    if (placeScaffold(dest.below(), id)) return Dig.WORKING;
                }
                blockedEvent(dest, "fluid under landing"); return Dig.BLOCKED;
            }
            if (!solid(dest.below())) {
                // A cave opening under the landing: bridge it with a carried block, the way a
                // player would, instead of blocking in every direction forever. The bridge
                // IS the floor, so it must not first require a floor within a safe drop:
                // on a one-block pillar over a cave every direction blocked on "no floor
                // within safe drop" and prospecting relocated in place forever
                // (diamond gear run 50688639553, pos -136,52,-166).
                String id = scaffoldItem();
                if (id != null && level().getBlockState(dest.below()).canBeReplaced() && mayChange(dest.below())) {
                    event("nav", "digCells", "bridge-landing", dest.below(), "cave drop under landing, placing " + id);
                    if (me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(dest.below()))) {
                        // Body overlaps the landing cell (standing off-centre on a stair):
                        // step back to our own cell centre, then place next tick. Blocking
                        // here wedged every heading at once (iron prospecting run 50783676694).
                        Vec3 c = Vec3.atBottomCenterOf(me.blockPosition());
                        me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0);
                        return Dig.WORKING;
                    }
                    if (!placeScaffold(dest.below(), id)) { blockedEvent(dest, "bridge landing placement refused"); return Dig.BLOCKED; }
                } else {
                    // No scaffold carried: a floor 2..4 below the landing is a safe
                    // 1..3-block drop onto it, not a wedge. Refusing it stranded the
                    // companion on the arena stone pile stairing up to an ore level
                    // above the flat surface, blocked in all headings with no scaffold
                    // to bridge (issue #68 iron/diamond outcomes). Deeper than that
                    // still turns instead of walking off a cave edge.
                    int drop = 0;
                    for (int dy = 2; dy <= 4; dy++) if (solid(dest.below(dy))) { drop = dy - 1; break; }
                    if (drop == 0) { blockedEvent(dest, "no floor within safe drop, no scaffold to bridge"); return Dig.BLOCKED; }
                    dest = dest.below(drop);
                }
            }
        }
        if (clearFalling(dest)) return Dig.WORKING;
        Vec3 c = Vec3.atBottomCenterOf(dest);
        if (me.position().distanceToSqr(c) < 0.6) return Dig.DONE;
        if (c.y > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump(); // a staircase step is a hop, not a walk
        if (me.isInWater()) me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0); // swim the step; ground navigation won't
        else if (me.getNavigation().isDone() && !me.getNavigation().moveTo(c.x, c.y, c.z, 1.0)) me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0);
        return Dig.WORKING;
    }

    /**
     * A falling-block column (gravel, sand) over the cell we are about to step into: let it
     * fall and dig it out from beside the step, never step under it. Branch-mining under a
     * gravel pocket otherwise fills the head cell and suffocates the companion while it keeps
     * digging ahead (iron segment run 50602466762: raw_iron obtained, then died inWall).
     * True while there is falling material to clear or still in transit.
     */
    /** Stand still at our own cell centre: clearing a falling column beside the
     *  step must not let move-control momentum carry the body into the column,
     *  where fallen sand pushes it up the pile suffocating (arena 51221738707). */
    private void holdPosition() { state.holdPosition(); }

    /** True while a falling column still stands over {@code dest} under no solid roof. */
    private boolean fallingColumnAbove(BlockPos dest) {
        for (int dy = 0; dy <= 12; dy++) {
            BlockState st = level().getBlockState(dest.above(dy));
            if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return true;
            if (!st.getCollisionShape(level(), dest.above(dy)).isEmpty()) return false;
        }
        return false;
    }

    private boolean clearFalling(BlockPos dest) {
        // Exhaust the whole falling column over the destination from beside the
        // step, lowest first, before stepping in: checking only dest..dest+3 let
        // the rest of the column fall later into feet/head, and the body rode
        // the fallen pile up suffocating (arena run 51220445850 health 20->14,
        // pos climbed tunnel y-49 to y-45). A solid non-falling roof supports
        // whatever is above it, so the scan stops there.
        for (int dy = 0; dy <= 12; dy++) {
            BlockPos cell = dest.above(dy);
            BlockState st = level().getBlockState(cell);
            if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
                if (dy > 2) event("escape", "clearFalling", "dig-overhead", cell,
                        "falling column over step, digging it from beside");
                mineCell(cell);
                return true;
            }
            if (!st.getCollisionShape(level(), cell).isEmpty()) return false; // solid roof
        }
        return false;
    }

    /**
     * The lowest falling block in the column over {@code from} that would drop into it once
     * the cell under it is cleared, or null if a solid roof supports whatever is up there.
     * Pillaring up a shaft into a gravel pocket otherwise jumps the head into the gravel as
     * it falls and suffocates there (iron segment run 50604823642: escape pillar to y=44,
     * died inWall with gravel overhead, health already 2 from an earlier pocket).
     */
    private BlockPos fallingAbove(BlockPos from) {
        for (int dy = 0; dy <= 10; dy++) {
            BlockPos cell = from.above(dy);
            BlockState s = level().getBlockState(cell);
            if (s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return cell;
            if (!s.getCollisionShape(level(), cell).isEmpty()) return null; // solid roof: dig it normally
        }
        return null;
    }

    private void torchIfDark(BlockPos p) {
        if (prospectAdvances % 7 != 6 || count("minecraft:torch") == 0) return;
        if (level().getBlockState(p).isAir() && level().getBlockState(p.below()).isSolid() && mayChange(p)) {
            level().setBlock(p, net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState(), 3);
            removeItems("minecraft:torch", 1);
        }
    }

    // Stair-blocked evidence: which directions blocked at this exact spot, and why.
    private BlockPos stairBlockedAt;
    private final Map<net.minecraft.core.Direction, String> stairBlockedDirs = new java.util.EnumMap<>(net.minecraft.core.Direction.class);
    private boolean stairDumped;

    private void noteStairBlocked(BlockPos p, net.minecraft.core.Direction dir, java.util.List<BlockPos> cells, BlockPos dest) { reporter.noteStairBlocked(p, dir, cells, dest); }

    /** 3x3 chunk dump at a stair blocked in all four directions: pos, per-direction cells/reasons, block layers. */
    private void dumpStairBlocked(BlockPos p) { reporter.dumpStairBlocked(p); }

    /** One step of a diagonal staircase: clear the two blocks ahead and the one below that, then step down into it. */
    private boolean stairDown(BlockPos p) { return navigation.stairDown(p); }

    /** One step of a staircase up: clear headroom ahead, hop onto the block ahead. */
    private boolean stairUp(BlockPos p) { return navigation.stairUp(p); }

    /** Spine of 3, then a 12-long branch each side with the walk back to the spine in between; repeat. */
    private boolean branch(BlockPos p) { return navigation.branch(p); }

    // ---- getting back out: a shaft or tunnel we dug is a dead end for the pathfinder ---------------

    private boolean escaping;

    /** Ground level around us: the median of the eight neighbouring columns, so our own open shaft or one adjacent trunk doesn't fool it. */
    private int surfaceAround() { return sight.surfaceAround(); }

    /** At least this many blocks below the surrounding ground (an open shaft counts: the pathfinder can't climb out of it). */
    private boolean below(int depth) { return me.getBlockY() <= surfaceAround() - depth; }

    /**
     * The one surface/underground classification every caller uses (hunt,
     * gather, idle, watchdog, ascend). Surface = open sky overhead, an open
     * ground neighbour at about this height, not walled in a shaft well
     * below surrounding ground. Heightmap median alone is not surface and
     * enclosed alone is not underground: ascend declared "surface open sky"
     * while hunt re-entered "underground" escape from the same state
     * x18010/x29258 (pearls, run 51483212093).
     */
    private boolean surfaceHere() { return sight.surfaceHere(); }

    /** After a wedged escape gave up here, don't immediately re-escape into the same wedge (iron run 50616179526 looped shield->escape->give-up for the whole cap). */
    private boolean escapeCoolingDown() { return navigation.escapeCoolingDown(); }

    private BlockPos escapeApproachTarget; // staircase wedged too: planned diagonal route up
    private int escapeApproachRetryAt;

    /** Head for the open sky the way a player would: pillar up on blocks if we have any, otherwise dig a staircase up. True while still below ground. */
    private boolean ascend() { return navigation.ascend(); }

    /** Nearest standable open-sky cell at surrounding ground level, within 20 columns. */
    private BlockPos escapeSurfaceCell(BlockPos p, int surface) { return navigation.escapeSurfaceCell(p, surface); }

    /**
     * One diagonal staircase step up. If the headroom cell over our own head has falling
     * blocks or fluid on top of it, digging it would drop them on us and turning does not
     * help (the cell is the same in every direction): tunnel sideways one cell first, so
     * the staircase resumes from beside the pocket, not under it.
     */
    private void escapeStairStep(BlockPos p) { navigation.escapeStairStep(p); }

    // ---- climbing: build a pillar under ourselves --------------------------------------

    private final Deque<BlockPos> scaffold = new ArrayDeque<>();
    private BlockPos detour, pillarBase, lastLog;
    private int pillarSince, tidyTicks;
    private int pillarFails, veinModUntil;
    private BlockPos veinModAt;

    // ---- keeping blocks to build with ----------------------------------------------------

    private static final int RESTOCK = 8;
    private int restockWant = RESTOCK;
    private boolean restocking;
    private BlockPos restockAt;
    private int restockBlockedUntil;

    int scaffoldCount() { return inv.scaffoldCount(); }
    private boolean restock() { return inv.restock(); }
    private void planksFromLogs() { inv.planksFromLogs(); }

    /** Whether digging it yields something to build with. The tags say what a block is like, not what it drops (moss, mud...). */
    private boolean givesScaffold(BlockState s, BlockPos p) {
        return dev.playertwo.mc.category.perception.Recognition.givesScaffold(s, (net.minecraft.server.level.ServerLevel) level(), p, me, equipBestTool(s),
                dev.playertwo.mc.category.inventory.Inventory.SCAFFOLD_BLOCKS, id -> PrefsStore.PREFS.allowed(id));
    }

    /** The target is above anything we can walk to: go to its foot, then jump-and-place blocks beneath us until it's in reach. */
    boolean climbToward(BlockPos t) { return navigation.climbToward(t); }


    /** Whether a straight step toward {@code to} goes off a ledge. */
    private boolean dropAhead(Vec3 to) { return navigation.dropAhead(to); }

    /** A solid block in the space a jump needs. The whole body counts: standing off-centre, a neighbouring ledge stops the jump. */
    private BlockPos headroomBlocker() { return navigation.headroomBlocker(); }

    /** Scaffold placed by navigation while a teardown was running: transit
     *  infrastructure, abandoned in place, never a teardown target. Mining
     *  it made teardown and approach place/mine the same floor cell x7840
     *  (segment 51425012327: floor -40,68,-18 placed to reach stair top
     *  -39,68,-20 became new stack top and was mined next tick). */
    private final java.util.Set<BlockPos> transitScaffold = new java.util.HashSet<>();
    /** Scaffold that existed when the current teardown began; only these
     *  are reclaimed, so the target set strictly shrinks. Null = no
     *  teardown in progress. */
    private String scaffoldJob;
    private boolean tearingScaffold;

    boolean scaffoldStanding() { return !scaffold.isEmpty(); }

    /** Own placed scaffold: never a gather target (dragon run 51299150917 gather mined its own staircase). */
    boolean isScaffold(BlockPos p) { return dev.playertwo.mc.category.perception.Recognition.isScaffold(scaffold, transitScaffold, p); }

    int scaffoldSize() { return scaffold.size(); }


    /**
     * Place primitive: place one carried block item at a cell with a survivable
     * state. Callers state intent (cell, item, optional state spec); support,
     * orientation and multi-cell shape are derived here, never per caller.
     * A state that cannot survive tries orientation variants, then support
     * placed first from carried scaffold; failure names the reason. The placed
     * state is read back before the item is consumed.
     */
    boolean placeCell(BlockPos pos, String item, String stateSpec) { return placer.placeCell(pos, item, stateSpec); }

    boolean placeCell(BlockPos pos, String item, String stateSpec, boolean allowSupport) { return placer.placeCell(pos, item, stateSpec, allowSupport); }

    /** The wanted state if it survives here, else an orientation variant that does, else null. */
    private BlockState survivableState(BlockPos pos, BlockState wanted) {
        return dev.playertwo.mc.category.perception.Recognition.survivableState(level(), pos, wanted);
    }

    private static <T extends Comparable<T>> BlockState setPropValue(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop, Object value) { return dev.playertwo.mc.category.interaction.Interaction.setPropValue(st, prop, value); }

    boolean placeScaffold(BlockPos pos, String id) { return placer.placeScaffold(pos, id); }

    /** Take the pillar back down (top first, so we step down one block at a time) and recover the blocks. */
    Status tearDownScaffold() { return placer.tearDownScaffold(); }

    /**
     * Tidying is over, however it ended: the gather job that led here is ended with it, so
     * Follow does not inherit a stale job key, target, or problem (seed 2026: stranded in
     * the canopy at y=104 still reporting the finished logs job). The scaffold is never
     * just forgotten here — callers tear it down first, which is also the way back down.
     */
    private Status finishTidy() { return navigation.finishTidy(); }

    /** After the item count is met: finish the tree we were in, then take down any scaffolding. */
    @Override public Status tidyUp() { return navigation.tidyUp(); }

    // ---- trees: found whole, cut at the foot ------------------------------------------------

    /** Logs still standing of the tree being felled. It isn't done until this is empty. */
    private final Set<BlockPos> tree = new LinkedHashSet<>();
    private BlockPos chopping;
    private BlockPos treeFoot;
    private String treeSpecies;
    private BlockPos replantAt;
    private String replantLog;
    private int plantedTick = -1;
    private int treeWaitStartTick = -1, treeWaitCooldownUntil = -1;
    private int treeRetries;
    private boolean treeModIdle;

    @Override public boolean unfinished() { return navigation.unfinished(); }

    /**
     * Every log of the grown tree this one belongs to. Empty for anything built: a tree has leaves of its own (not ones someone
     * placed) and no planks, doors or glass against it.
     */
    private Set<BlockPos> grownTree(BlockPos from) {
        return dev.playertwo.mc.category.perception.Recognition.grownTree(level(), from);
    }

    /** Aiming at any log of a tree means starting at its foot. */
    private void aimAtTrunk() { farming.aimAtTrunk(); }

    /**
     * Default after felling: put a sapling back where the tree stood (same species if
     * carried or dropped by the leaves, else any sapling), so the forest regrows.
     */
    private boolean replantTree() { return farming.replantTree(); }

    private BlockPos footOfTree() {
        return dev.playertwo.mc.category.perception.Recognition.footOfTree(tree, skipUntil, chopping, me.blockPosition(), level());
    }

    private boolean treeModActs(ItemStack tool) { return farming.treeModActs(tool); }

    private net.minecraft.world.phys.AABB treeBox() {
        return dev.playertwo.mc.category.perception.Recognition.treeBox(tree);
    }

    /** The foot has just been cut: bring down the rest, unless a tree mod already has. */
    private void fell(ServerPlayer fake, BlockPos cut, boolean byMod) { farming.fell(fake, cut, byMod); }

    /** Whatever is left of the tree, log by log. RUNNING until it is all down or truly out of reach. */
    private Status finishTree() { return farming.finishTree(); }

    /**
     * A felled tree is a renewable supply, not a one-off: collect the saplings its leaves
     * drop and replant at the foot, the way a player does. Returns true while a planted
     * sapling is growing there. Leaves decay after the logs go, so this is retried on
     * later log gathers, not only at fell time.
     */
    private boolean tryReplant() { return farming.tryReplant(); }

    /** No log in sight, but our replanted sapling is growing: wait for it, bounded, instead of wandering off. */
    private boolean waitingForTree(Block wantedLog) { return farming.waitingForTree(wantedLog); }

    /** The nearest block of the same ore touching the vein we're on that we haven't given up on. */
    private BlockPos nextOfVein() { return farming.nextOfVein(); }

    BlockPos findBlock(Block block) { return finder.findBlock(block); }
    BlockPos findBlock(Set<Block> blocks) { return finder.findBlock(blocks); }
    BlockPos findStation(Block block) { return finder.findStation(block); }
    BlockPos findBlock(Set<Block> blocks, boolean closeCounts) { return finder.findBlock(blocks, closeCounts); }

    // ---- flattening ---------------------------------------------------------------------

    private BlockPos flattenAt, flattenTarget;
    private int flattenSkipped;
    private static final int FLATTEN_HEIGHT = 32;

    void flattenAt(BlockPos mark) { flattenAt = mark; flattenTarget = null; flattenSkipped = 0; bestDist = Double.MAX_VALUE; }

    @Override
    public Status flatten() {
        if (stuckAbort() && flattenTarget != null) { skipUntil.put(flattenTarget, me.tickCount + 1200); flattenTarget = null; flattenSkipped++; }
        if (flattenAt == null) { // asked in chat without marking a block: the level the owner stands on
            ServerPlayer owner = me.ownerPlayer();
            flattenAt((owner != null ? owner.blockPosition() : me.blockPosition()).below());
        }
        if (restocking && restock()) return Status.RUNNING;
        if (detour != null && level().getBlockState(detour).isAir()) detour = null;
        if (flattenTarget != null && !removable(flattenTarget)) { flattenTarget = null; detour = null; resetMining("flatten", "target not removable"); }
        if (flattenTarget == null) {
            skipUntil.values().removeIf(t -> t < me.tickCount);
            flattenTarget = nextToFlatten();
            resetMining("flatten", "new flatten target"); bestDist = Double.MAX_VALUE; noProgress = 0;
            if (flattenTarget == null) {
                if (!scaffold.isEmpty()) return tearDownScaffold();
                flattenAt = null;
                return flattenSkipped == 0 ? Status.SUCCESS : Status.FAILED;
            }
        }
        BlockPos work = detour != null ? detour : flattenTarget;
        Vec3 c = Vec3.atCenterOf(work);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        double dist = me.getEyePosition().distanceToSqr(c);
        if (dist > REACH_SQ) {
            if (dist < bestDist - 0.25) { bestDist = dist; noProgress = 0; }
            else if (++noProgress > 80) { skipUntil.put(flattenTarget, me.tickCount + 1200); flattenTarget = null; flattenSkipped++; return Status.RUNNING; }
            gotoWithinReach(work); // pillar/stair/walk costed in one plan; no climbToward special case
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (mineCell(work)) { if (detour != null) detour = null; else flattenTarget = null; }
        return Status.RUNNING;
    }

    /** Solid or plant, and ours to break: not containers or machines, nothing protected, nothing holding back a fluid. */
    private boolean removable(BlockPos p) {
        return dev.playertwo.mc.category.perception.Recognition.removable(level(), p,
                () -> PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString()),
                () -> unsafe(p));
    }

    /** Highest layer first, nearest within it, so nothing is left hanging and we're never buried. */
    private BlockPos nextToFlatten() {
        int r = SettingsStore.SETTINGS.flattenRadius;
        for (int y = flattenAt.getY() + FLATTEN_HEIGHT; y > flattenAt.getY(); y--) {
            BlockPos best = null; double bd = Double.MAX_VALUE;
            for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++) {
                BlockPos p = new BlockPos(flattenAt.getX() + x, y, flattenAt.getZ() + z);
                if (skipUntil.containsKey(p) || !removable(p)) continue;
                double d = p.distSqr(me.blockPosition());
                if (d < bd) { bd = d; best = p; }
            }
            if (best != null) return best;
        }
        return null;
    }


    // ---- building -----------------------------------------------------------------------

    private BlockPos buildAnchor;
    private String buildAnchorKey;
    /** Build site whose formed pattern already logged verified, so the line prints once. */
    /** Cells whose approach wedged recently; another cell is tried first, this one again later. */
    /** Last remaining count seen while the site was loaded; gathering may take it out of loaded chunks. */

    /**
     * Identity of a build site: name and cell positions, not materials (a material swap
     * keeps the site). The shelter's optional exact cells (chest, bed) are excluded: when
     * one is skipped as ungettable the placement list shrinks, and keying on it re-anchored
     * the shelter wherever gathering had wandered to (280,64,-98 underground, run 50613754799).
     */
    private static String buildKey(Goal.Build b) { return dev.playertwo.mc.category.placing.Placer.buildKey(b); }

    /** Exact cells of this layout that something else already occupies at an anchor. */
    private int blockedCells(Goal.Build build, BlockPos anchor) { return placer.blockedCells(build, anchor); }

    @Override public void beginBuild(Goal.Build build) { placer.beginBuild(build); }

    /**
     * Pick where a shelter goes instead of building wherever the order happened to land:
     * ground level, dry (no water or lava in the footprint), as flat and clear as nearby
     * ground offers, within a short walk. Trees and dirt in the way are cleared later, so
     * they cost score rather than ruling a site out; a slope, a canopy and a pond lose to
     * flat dry ground. With no such site in reach -- deep underground, or water all round --
     * the fallback is a dug-out room: the driest clearable spot at about this level, whose
     * stone walls and roof mostly count as already standing.
     */
    private void chooseShelterSite() { placer.chooseShelterSite(); }

    /** Lower is better; -1 is not a site at all (fluid in the footprint, something unbreakable or a container in the room). */
    private double shelterSiteScore(BlockPos anchor, boolean underground) { return placer.shelterSiteScore(anchor, underground); }

    /**
     * Cells to clear before placing: trees and canopy anywhere in the footprint, and whatever
     * solid fills the room or doorway (dirt dug out, a slope levelled, an underground room
     * excavated). Wall/roof stone and dirt already standing count as shelter and stay.
     */
    private List<BlockPos> shelterPrepCells() { return placer.shelterPrepCells(); }

    /** One tick of clearing the shelter site; true while clearing is the work in hand. */
    private boolean clearShelterSite() { return placer.clearShelterSite(); }

    /** Nearest block of this id within scan range, or null. */
    private BlockPos nearestBlock(String id) { return sight.nearestBlock(id); }

    private void ensureBuildAnchor(Goal.Build build) { placer.ensureBuildAnchor(build); }

    @Override public void clearProblem() { reporter.clearProblem(); }

    @Override public boolean escapeIfUnderground() { return state.escapeIfUnderground(); }

    /**
     * Below the surface (or roofed in well below it) with nothing to work on here: start
     * ascending instead of wandering the cave. Enclosed alone is not enough -- a shelter
     * roof two blocks up is enclosed at surface level, and escaping would pillar through
     * it; the depth check (shelter floor reads 3 below its roof) keeps home safe.
     * True while the ascent owns the tick; the active order is retained and replans /
     * resumes at the surface. A wedged escape's cooldown is honoured so a give-up is
     * not immediately re-entered.
     */
    private boolean undergroundHere() { return state.undergroundHere(); }

    private boolean startEscape(String why) { return state.startEscape(why); }

    /** A cell needs nothing: exact cells hold their block, oriented as the layout wants; other cells hold anything solid. */
    private boolean buildCellDone(BlockPos cell, Goal.Placement pl) { return placer.buildCellDone(cell, pl); }

    /** Layout state ("axis=z,facing=west") against a standing block; properties it does not have are ignored. */
    private static boolean stateMatches(BlockState st, String state) {
        return dev.playertwo.mc.category.perception.Recognition.stateMatches(st, state);
    }

    private static <T extends Comparable<T>> String propName(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop) {
        return dev.playertwo.mc.category.perception.Recognition.propName(st, prop);
    }

    /** The block's default state with the layout's properties set; properties it does not have are ignored. */
    private static BlockState withState(BlockState st, String state) { return dev.playertwo.mc.category.placing.Placer.withState(st, state); }

    private static <T extends Comparable<T>> BlockState setProp(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop, String value) { return dev.playertwo.mc.category.placing.Placer.setProp(st, prop, value); }

    /** The placed blocks have already been formed into the machine (a hammered coke oven). */
    private boolean buildFormed(Goal.Build build) { return placer.buildFormed(build); }

    /**
     * The declared formed pattern of a multi-block structure, read back from the world:
     * every formed cell (block, position, orientation) as the structure recipe declares it.
     * Null where it stands; otherwise the exact mismatch. Regular building declares no
     * formed pattern and always passes — placing its cells is the whole job. A structure
     * whose cells were placed but whose formed pattern does not read back (wrong block,
     * wrong facing, a finish that formed something else) is not built, however many
     * blocks were placed.
     */
    private String formedMismatch(Goal.Build build) { return placer.formedMismatch(build); }

    /** AE2 cables are parts clicked onto a neighbouring face, not blocks a layout can set down. */
    private static boolean isAe2Cable(String item) {
        return dev.playertwo.mc.category.perception.Recognition.isAe2Cable(item);
    }

    private static boolean isAe2Part(String item) {
        return dev.playertwo.mc.category.perception.Recognition.isAe2Part(item);
    }

    /** Clicks spent on one AE2 part cell, so a part AE2 refuses fails by name instead of looping. */

    /**
     * One carried stack matching {@code want}, split off with its contents/encoding intact —
     * a storage cell's stored items and a pattern's encoding live in the stack, so fitting a
     * fresh stack of the same id would silently throw them away. Null if none is carried.
     */
    private ItemStack takeCarried(java.util.function.Predicate<ItemStack> want) { return inv.takeCarried(want); }

    /**
     * An ME drive stores nothing until a storage cell is in it: fit one carried cell when the
     * network layout completes (or its drive was already standing). The build gathers a 1k
     * cell when none is carried, so a finished network stores; the fitted stack is the carried
     * one itself, contents and all.
     */

    /** Link a built source relay jar -> relay -> jar with the gathered dominion wand. */
    private void linkSourceRelay(Goal.Build build) { interaction.linkSourceRelay(build); }

    private void fitStorageCell(Goal.Build build) { interaction.fitStorageCell(build); }

    /**
     * Encoded patterns carried at build time go into the pattern providers, encoding intact.
     * A blank pattern is left carried: it encodes nothing until the encode order writes a
     * recipe onto it.
     */
    private void fitPatterns(Goal.Build build) { interaction.fitPatterns(build); }

    /**
     * Encode a blank pattern for {@code item} and fit it into the nearest pattern provider, so
     * the network can autocraft it with no terminal work from anybody. The encoding is AE2's own
     * pattern API (the same stacks its pattern encoding terminal writes): the item's crafting
     * recipe where one exists, else a processing pattern from the machine recipe the planner
     * knows — inputs in, the item out, for a provider facing that machine. A provider already
     * holding a pattern for the item is reported as done and no blank is spent.
     */
    @Override public Status encodePattern(String item) { return interaction.encodePattern(item); }

    /**
     * Set each machine's own side configuration to the layout's assigned sides, as a player
     * would in its side-configuration screen: power on the south face, liquid on top, gas in
     * west and out north, and NONE everywhere the layout connects nothing, so a routed tube
     * beside a machine cannot connect to a face the layout did not declare. This is what
     * makes the layout independent of each machine's default configuration and facing: the
     * conduit runs were routed to the assigned sides, and the machines are told those are
     * the sides that carry each kind. Found reflectively (the mod is not a compile
     * dependency, as with the condensentrator's mode switch); read back afterwards, and a
     * machine that will not take its configuration fails the build rather than standing
     * built and unusable. Once per build site.
     */
    private boolean fitSideConfigs(Goal.Build build) { return placer.fitSideConfigs(build); }

    /** An enum constant by name, or null where this version of the mod has no such constant. */
    private static Object enumValue(Class<?> enumClass, String name) {
        return dev.playertwo.mc.category.perception.Recognition.enumValue(enumClass, name);
    }

    /** The relative side name for an absolute side of a machine facing {@code facing}. */
    private static String relativeSide(String facing, dev.playertwo.core.machine.MachineConnections.Side side) { return dev.playertwo.mc.category.interaction.Interaction.relativeSide(facing, side); }

    /**
     * The gas setups' water consumers start dry: pour the gathered water buckets into
     * them as the build completes, empty buckets back — one into each electrolytic
     * separator, five into a chemical washer (an ore's slurry rinses in 5,000 mB), one
     * into the slurry chain's rotary condensentrator, which is also switched to
     * decondentrating (water to water vapour; its default condenses gas to fluid, which
     * is what the injection chain's brine wants, so only the slurry layout toggles it).
     * False (with the reason set) if a consumer takes no water: a dry separator makes no
     * gas, so the build must not report done.
     */
    private boolean fitSeparatorWater(Goal.Build build) { return interaction.fitSeparatorWater(build); }
    /**
     * An alloyer starts cold: pour the gathered lava bucket into the tank under it as the
     * build completes, empty bucket back. False (with the reason set) if it takes no lava.
     */
    private boolean fitAlloyerHeat(Goal.Build build) { return interaction.fitAlloyerHeat(build); }

    /**
     * Industrial Foregoing layouts finish working, not just standing: the ore laser
     * base gets its white lens fitted and its mining depth set to 10, the latex line's
     * processing unit gets its water bucket poured in (the latex arrives by pipe),
     * and the stonework factory gets its water and lava buckets. False, with the
     * reason set, where a machine refuses what it needs.
     */

    /**
     * Industrial Foregoing machines ship with every side's facing mode NONE, so pipes
     * neither connect nor pull (run 50962697713: extractor full of latex, pipe
     * connections all 0, unit dry). Enable every side, as a player would in the GUI.
     */
    private void enableIfFacing(BlockPos cell) { interaction.enableIfFacing(cell); }

    private int enableFacingIn(Object o, int depth) { return interaction.enableFacingIn(o, depth); }


    /**
     * A Mekanism pipe beside a machine does not pull by contact: its connection on the
     * machine side must be set to pull, as with a configurator (run 50980852633: IF
     * facing ENABLED on every side, pipe connections still all 0, extractor full).
     * Set every side that touches a non-pipe block to pull; pipe-to-pipe sides normal.
     */

    private void dumpBeFields(String label, BlockPos cell) { reporter.dumpBeFields(label, cell); }


    private int lastComponentFitted;

    /** The laser lens fitted in an ore laser base's lens component, or null. */
    private String fittedLens(BlockPos cell) { return interaction.fittedLens(cell); }

    /** Put a stack into a named component field (IF lens:SidedInventoryComponent) reflectively. */
    private boolean putIntoComponent(BlockPos cell, String fieldName, ItemStack stack) { return interaction.putIntoComponent(cell, fieldName, stack); }

    private void configurePipe(BlockPos cell) { interaction.configurePipe(cell); }

    private boolean fitIndustrialForegoing(Goal.Build build) { return interaction.fitIndustrialForegoing(build); }

    /** The cell already stands as {@code block} and holds an item whose id matches. */
    private boolean cellHoldsAny(BlockPos cell, String block, java.util.function.Predicate<String> want) {
        return dev.playertwo.mc.category.perception.Recognition.cellHoldsAny(level(), cell, block, want, () -> Platform.contents(level(), cell));
    }

    /** The cell already stands as {@code block} and holds one of {@code items} inside it. */
    private boolean cellHolds(BlockPos cell, String block, String... items) {
        return dev.playertwo.mc.category.perception.Recognition.cellHolds(level(), cell, block, () -> Platform.contents(level(), cell), items);
    }

    /** Build site whose drop-fed charcoal is already on the ground (fit runs on later ticks too). */
    private String dropFedFor;
    private int sparkAttempts;

    /** A spark entity already hovering over this cell (the plate's or pool's spark). */
    private boolean sparkOver(BlockPos cell) { return interaction.sparkOver(cell); }

    /**
     * A powered terra plate finishes fed, not just standing: a spark placed on the plate and
     * one on its pool, like a player right-clicking each with a spark item — a spark is an
     * entity, so no layout cell can hold it. RUNNING while walking to a cell that still
     * needs its spark; FAILED (reason set) if a spark will not place.
     */
    private Status fitSparks(Goal.Build build) { return interaction.fitSparks(build); }

    /**
     * A generator blueprint finishes working, not just standing: charcoal into each generator,
     * a capacitor into each Ender IO machine/generator, and charcoal drop-fed to a powered
     * Ars layout's sourcelink or a powered Botania layout's endoflames, from what the build
     * gathered. False (with the reason set) if a block refuses what it needs.
     */
    private boolean fitGeneratorExtras(Goal.Build build) { return interaction.fitGeneratorExtras(build); }

    @Override public Map<String, Integer> remainingBuild(Goal.Build build) { return placer.remainingBuild(build); }

    @Override public Status build(Goal.Build build) { return placer.build(build); }

    /**
     * Quantified crop production for a Gather step: harvest ripe {@code src} crop,
     * plant its seed (obtained by the planner) on farmland / tilled waterside soil,
     * wait for ripening, until {@code want} more of {@code item} are carried.
     * One source in the planner's cost order, not a vague farm order.
     */
    private Status growStep(Source src, String item, int want) { return farming.growStep(src, item, want); }

    private Status interactStep(Source src, String item) { return ranching.interactStep(src, item); }

    boolean approachDrops() { return inv.approachDrops(); }

    private BlockPos wanderTo;
    private boolean enclosedHere() { return sight.enclosedHere(); }
    private final dev.playertwo.core.plan.SearchCoverage coverage = new dev.playertwo.core.plan.SearchCoverage();
    private dev.playertwo.core.plan.SearchPlan searchPlan;
    private BlockPos searchLegTarget;
    private int searchLegUntil, searchLegProgressAt, searchDwellUntil;
    private double searchLegBestDist;

    private boolean withinWanderBound(BlockPos p) { return finder.withinWanderBound(p); }
    private boolean wanderLocal() { return finder.wanderLocal(); }

    /**
     * The cheapest tool that does the job, worn ones first -- not the fastest. Digging a
     * staircase to diamond level with the iron pickaxe wore it out on plain stone before any
     * diamond ore was reached, and the goal died trying to replace it underground (diamond
     * segment run 50609975200). A player digs the way down with stone and saves iron for the
     * ore that needs it; expected yield (sampled loot) is the requirement, tier breaks
     * ties upward only when nothing cheaper yields the same.
     */
    /** Sampled expected drop count per (block, tool, enchantments): loot derivation, cached. */
    private final Map<String, Double> digYieldCache = new HashMap<>();

    private double digYield(BlockState state, ItemStack tool) {
        String key = BuiltInRegistries.BLOCK.getKey(state.getBlock()) + "|"
                + (tool.isEmpty() ? "hand" : idOf(tool)) + "|" + Compat.enchantments(tool);
        return digYieldCache.computeIfAbsent(key, k -> {
            int samples = 12, total = 0;
            try {
                for (int i = 0; i < samples; i++)
                    for (ItemStack drop : Block.getDrops(state, (net.minecraft.server.level.ServerLevel) level(),
                            me.blockPosition(), null, me, tool))
                        if (!drop.isEmpty()) total += drop.getCount();
            } catch (RuntimeException ex) {
                return tool.isCorrectToolForDrops(state) ? 1.0 : 0.0;
            }
            return (double) total / samples;
        });
    }

    ItemStack equipBestTool(BlockState state) { return inv.equipBestTool(state); }
    void cleanEmpty() { inv.cleanEmpty(); }

    // ---- hunting / farming ---------------------------------------------------------------
    // A farm is a loop, not one fight: kill, recover the drop, eat if hurt, wait at the anchor
    // (a spawner, a shelter, the platform under a ghast) for the next one, and only wander off
    // searching when there is no anchor worth waiting at. Species tactics live in Survivor.fight.

    private String huntKey;
    private BlockPos huntAnchor;
    private LivingEntity huntPrey;
    private int huntKills, huntWaitSince, huntRetreatSince, huntProgressAt, huntIgnoreId, huntIgnoreUntil;
    private float huntPreyHealth = Float.MAX_VALUE;
    private boolean huntRetreating;
    private BlockPos huntNavTarget;

    /** Place one carried building block (the enderman canopy), tracked as scaffolding to tidy up after. */
    boolean placeBlock(BlockPos p) { return placer.placeBlock(p); }

    /** The farmed drop is lying somewhere we could walk to (not in lava). */
    boolean dropNear(String item, double radius) { return inv.dropNear(item, radius); }
    boolean approachDrop(String item, double radius) { return inv.approachDrop(item, radius); }

    private Status ranchStep(Source src, String item, int want) { return ranching.ranchStep(src, item, want); }

    private Status huntStep(Source src, String item, int want) {
        MobTactics.Traits traits = huntPrey != null && huntPrey.isAlive() ? Survivor.traitsOf(huntPrey) : MobTactics.Traits.GENERIC;
        String key = item + "|" + src.id();
        if (!key.equals(huntKey)) {
            huntKey = key; huntAnchor = me.blockPosition(); huntPrey = null;
            huntKills = 0; huntRetreating = false; huntWaitSince = me.tickCount;
            dbg("farming " + src.id() + " for " + item + " x" + want + " from " + huntAnchor.toShortString());
        }
        // A kill is progress even when the drop roll misses: the farm keeps going.
        if (huntPrey != null && !huntPrey.isAlive()) {
            huntPrey = null; huntKills++; jobTicks = 0; huntWaitSince = me.tickCount;
            me.gain("guard", 3);
            dbg("farmed kill " + huntKills + " (" + src.id() + "), have " + count(item) + " " + item);
        }
        BlockPos spawner = survivor.spawnerNear();
        if (spawner != null) huntAnchor = spawner;

        // Recover the drop before looking for the next one (a ghast tear does not wait around).
        if (approachDrop(item, traits.flying() ? 32 : 20)) { jobTicks = 0; return Status.RUNNING; }

        // Retreat/heal latch: break off early, resume only once healed (hysteresis in MobTactics).
        double health = me.getHealth() / me.getMaxHealth();
        if (!huntRetreating && health < MobTactics.retreatHealth(traits, 1, spawner != null) && survivor.hasFood()) {
            huntRetreating = true; huntRetreatSince = me.tickCount;
            dbg("breaking off to heal at " + (int) (health * 100) + "% health");
        }
        if (huntRetreating) {
            if (MobTactics.healed(health) || !survivor.hasFood() && me.tickCount - huntRetreatSince > 400) {
                huntRetreating = false; huntWaitSince = me.tickCount;
                dbg("healed, resuming the farm");
            } else {
                if (huntPrey != null && huntPrey.isAlive() && me.distanceToSqr(huntPrey) < 144) {
                    Vec3 away = me.position().subtract(huntPrey.position());
                    Vec3 to = me.position().add(new Vec3(away.x, 0, away.z).normalize().scale(12));
                    if (me.getNavigation().isDone()) me.getNavigation().moveTo(to.x, me.getY(), to.z, 1.4);
                } else if (huntAnchor != null && me.blockPosition().distSqr(huntAnchor) > 36) travel(huntAnchor);
                else me.getNavigation().stop();
                survivor.eatIfHurt();
                patient();
                return Status.RUNNING;
            }
        }

        if (huntPrey != null && huntPrey.isAlive() && me.tickCount - huntProgressAt > 600) {
            dbg("no progress on " + src.id() + " for 30 s; breaking off to re-acquire");
            huntIgnoreId = huntPrey.getId(); huntIgnoreUntil = me.tickCount + 12000;
            huntPrey = null; survivor.clearCanopy(); huntWaitSince = me.tickCount;
        }
        LivingEntity prey = acquirePrey(src, traits);
        if (prey == null) {
            survivor.eatIfHurt();
            // At a spawner (or a ghast/blaze anchor) the next one comes to us: wait there, healed,
            // instead of wandering off. Bounded, so an inactive spawner is reported, not waited on forever.
            if (spawner != null) {
                if (me.tickCount - huntWaitSince > 20 * 300) {
                    fail("no " + src.id() + " came to farm here");
                    huntKey = null; endJob();
                    return Status.FAILED;
                }
                if (huntAnchor != null && me.blockPosition().distSqr(huntAnchor) > 64) travel(huntAnchor);
                else { me.getNavigation().stop(); patient(); }
                return Status.RUNNING;
            }
            // No prey in reach and underground: surface prey (cows and the like) is not
            // down here, so ascend with the order retained instead of wandering the cave.
            // Spawner/blaze/ghast waits above are not wander and keep waiting in place.
            if (startEscape("hunt")) { jobTicks = 0; return Status.RUNNING; }
            return searchStep(src, true);
        }
        escaping = false; // prey is here (spawner farm included): fight it where it stands
        huntWaitSince = me.tickCount;
        // No way to reach it is a supply problem to report, not a chase to lose slowly.
        traits = Survivor.traitsOf(prey);
        if (traits.flying() && prey.getY() - me.getY() > 6
                && (me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.BowItem
                        || s.getItem() instanceof net.minecraft.world.item.CrossbowItem) < 0 || count("minecraft:arrow") == 0)) {
            fail(count("minecraft:arrow") == 0 ? "I need arrows to farm flying prey" : "I need a bow to farm flying prey");
            huntKey = null; endJob();
            return Status.FAILED;
        }
        // Melee hunt movement is just goto-prey through unified navigation: the voxel
        // planner costs walking, digging, staircasing, bridging and pillaring in one
        // route, so a leaves wall is dug through and an open stair route around is
        // walked, whichever is cheaper. The old dig-toward-prey heuristic ran before
        // fight pathfinding ever tried (navigation is done until moveTo is called) and
        // dug at an overhang for 5,651 ticks in segment run 51149410533 while the
        // north stair route stood open. Ranged and retreat tactics stay in fight().
        boolean canShoot = !traits.projectileImmune() && me.hasLineOfSight(prey)
                && me.distanceToSqr(prey) <= 400 && count("minecraft:arrow") > 0
                && me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.BowItem
                        || s.getItem() instanceof net.minecraft.world.item.CrossbowItem) >= 0;
        if (!traits.flying() && me.distanceToSqr(prey) > 6.0 && !canShoot
                && me.getHealth() / me.getMaxHealth() >= 0.35) {
            BlockPos preyCell = prey.blockPosition();
            if (navSkippedNear(preyCell)) {
                // Goto to this prey was wedge-skipped: travelNav returns silently
                // until expiry and the watchdog fails the step every 100t in place
                // (dark arena run 51289170755 can't-get-to x10, nav idle). Ignore
                // this prey and search for another instead of idling on the skip.
                event("hunt", "goto-prey-skipped", src.id(), preyCell, "nav skip active; ignoring prey, searching");
                huntIgnoreId = prey.getId(); huntIgnoreUntil = me.tickCount + 600;
                huntPrey = null; huntWaitSince = me.tickCount;
                return Status.RUNNING;
            }
            if (huntNavTarget == null || huntNavTarget.distSqr(preyCell) > 9) huntNavTarget = preyCell;
            event("hunt", "goto-prey", src.id(), huntNavTarget, "unified navigation to prey");
            travelNav(huntNavTarget);
            return Status.RUNNING;
        }
        survivor.fight(prey);
        return Status.RUNNING;
    }

    /** The next one to farm: nearest, preferring the wounded and avoiding a blaze crowd. */
    private LivingEntity acquirePrey(Source src, MobTactics.Traits traits) {
        double keep = traits.flying() ? 128 : 64; // a ghast that rose overhead is still the prey
        if (huntPrey != null && huntPrey.isAlive() && CompanionEntity.typeId(huntPrey).equals(src.id())
                && me.distanceToSqr(huntPrey) < keep * keep) {
            if (huntPrey.getHealth() < huntPreyHealth) { huntPreyHealth = huntPrey.getHealth(); huntProgressAt = me.tickCount; }
            if (me.hasLineOfSight(huntPrey) || me.distanceToSqr(huntPrey) < 144 || me.tickCount - huntProgressAt < 200) return huntPrey;
            huntPrey = null; // out of sight and not getting anywhere: re-acquire from the anchor
        }
        double radius = traits.flying() ? 64 : SCAN_RADIUS;
        // Ghasts climb: a 64-block cube centred on the companion loses one that rose above the
        // arena, and the farm then stands at the anchor with target=none until it times out.
        List<LivingEntity> found = level().getEntitiesOfClass(LivingEntity.class,
                me.getBoundingBox().inflate(radius, traits.flying() ? 128 : radius, radius),
                e -> e != me && e.isAlive() && CompanionEntity.typeId(e).equals(src.id())
                        && !(e.getId() == huntIgnoreId && me.tickCount < huntIgnoreUntil)
                        && (me.distanceToSqr(e) < 144 || me.hasLineOfSight(e)));
        huntPrey = found.stream().min(Comparator.comparingDouble(e -> {
            double score = me.distanceTo(e) - (1 - e.getHealth() / e.getMaxHealth()) * 10;
            if (traits.fireImmune() && traits.ranged() && me.getHealth() < me.getMaxHealth() * 0.75)
                score += 6.0 * found.stream().filter(o -> o != e && o.distanceToSqr(e) < 64).count();
            return score;
        })).orElse(null);
        if (huntPrey != null) { huntPreyHealth = huntPrey.getHealth(); huntProgressAt = me.tickCount; }
        return huntPrey;
    }

    /** Fight with species tactics (Survivor); kept as the body's one combat entry point. */
    void fight(LivingEntity enemy) { survivor.fight(enemy); }

    /** Close in and swing: the generic melee the species tactics fall back to. */
    void meleeHit(LivingEntity enemy) {
        me.setSprinting(true); // a teleported enderman is re-acquired at a run, not a stroll
        lookAtLegs(enemy);
        lastFought = enemy;
        if (me.distanceToSqr(enemy) > 6.0) { gotoEntity(enemy); return; }
        me.getNavigation().stop();
        swingAt(enemy);
    }

    private void lookAtLegs(LivingEntity enemy) {
        double h = enemy.getBbHeight() * MobTactics.aimHeight(Survivor.traitsOf(enemy));
        me.getLookControl().setLookAt(enemy.getX(), enemy.getY() + h, enemy.getZ());
    }

    /**
     * One swing with the best melee weapon carried. The hit lands as the stand-in player's, like its
     * block breaking: a companion is another player, so player-only drops (blaze rods) drop for it,
     * and the weapon's own damage counts instead of a flat mob bite.
     */
    void swingAt(LivingEntity enemy) {
        int best = -1; double bestDmg = 0;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty()) continue;
            double dmg = s.getItem() instanceof net.minecraft.world.item.SwordItem ? 8 : s.getItem() instanceof net.minecraft.world.item.AxeItem ? 6 : 0;
            if (dmg > bestDmg) { bestDmg = dmg; best = i; }
        }
        if (best < 0) best = me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.SwordItem || s.getItem() instanceof net.minecraft.world.item.AxeItem);
        ItemStack weapon = best >= 0 ? me.inventory.getItem(best) : ItemStack.EMPTY;
        me.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        lookAtLegs(enemy);
        lastFought = enemy;
        if (attackCooldown > 0) return;
        attackCooldown = 12;
        me.swing(InteractionHand.MAIN_HAND);
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setYRot(me.getYRot()); fake.setXRot(me.getXRot()); fake.setYHeadRot(me.getYHeadRot());
        fake.setItemInHand(InteractionHand.MAIN_HAND, weapon);
        double damage = Math.max(me.progress().damage(),
                fake.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE));
        if (enemy.hurt(level().damageSources().playerAttack(fake), (float) damage) && enemy.isAlive()) {
            enemy.knockback(0.4, me.getX() - enemy.getX(), me.getZ() - enemy.getZ());
            if (enemy instanceof Mob mob) mob.setTarget(me);
        }
        if (!weapon.isEmpty() && weapon.isDamageableItem()) {
            weapon.setDamageValue(weapon.getDamageValue() + 1);
            if (weapon.getDamageValue() >= weapon.getMaxDamage()) weapon.shrink(1);
            cleanEmpty();
        }
    }

    // ---- crafting -------------------------------------------------------------------

    @Override
    public Status craft(Recipe recipe, int runs, RecipeSupport support) { return crafter.craft(recipe, runs, support); }

    /** Pick concrete items for each ingredient slot from the inventory, most plentiful alternative first. */
    private Map<String, Integer> chooseInputs(Recipe r, int runs) { return crafter.chooseInputs(r, runs); }

    /**
     * Craft by hand or at a menu-only station (crafting table, stonecutter, smithing
     * table) through the game's own recipe, so components survive: an enchanted diamond
     * sword smiths into an enchanted netherite one, a banner keeps its pattern. Minting
     * the output id (the old path) silently dropped every component the inputs carried.
     * Declared recipes with no game object are the only mint left, and say so in the log.
     */
    private boolean handCraft(Recipe r, int runs) { return crafter.handCraft(r, runs); }


    /** The game's recipe object for a core recipe id, or null for a pack-declared process. */
    private net.minecraft.world.item.crafting.Recipe<?> gameRecipe(String id) { return crafter.gameRecipe(id); }

    /**
     * One menu craft per run: the actual carried stacks go into the real crafting or
     * smithing menu, the menu assembles the result (components from the inputs ride
     * through its own logic), and only then are the inputs consumed. A menu that
     * assembles nothing hands every taken stack back and fails with the recipe named.
     */
    private boolean menuCraft(Recipe r, net.minecraft.world.item.crafting.Recipe<?> game, int runs) { return crafter.menuCraft(r, game, runs); }

    /** Put taken stacks into the real menu and read back what it assembles. */
    private ItemStack assembleInMenu(Recipe r, net.minecraft.world.item.crafting.Recipe<?> game, List<ItemStack> taken) { return crafter.assembleInMenu(r, game, taken); }

    void removeItems(String id, int n) { crafter.removeItems(id, n); }

    /** A fresh stack of an identity, fluid and all: a qualified id (a diesel cell) is not a
     *  registry id, and minting its base item alone would hand over an empty cell. */
    ItemStack stackOf(String id, int n) { return crafter.stackOf(id, n); }

    void giveItem(String id, int n) { crafter.giveItem(id, n); }

    /**
     * Take {@code n} of an item out of the inventory as the stacks they actually are, data
     * and all: a filled Tech Reborn cell is the same item id as an empty one, and a machine
     * fed a freshly minted plain stack would see an empty cell and never start. Distinct
     * stacks stay distinct chunks, so two different filled cells land in two machine slots.
     */
    List<ItemStack> takeStacks(String id, int n) { return crafter.takeStacks(id, n); }

    /** Furnace, blast furnace and smoker: find or place one, load input and fuel, wait, collect. */
    private Status stationCraft(Recipe r, int runs, RecipeSupport sup) { return crafter.stationCraft(r, runs, sup); }


    /** Fluid goes into a machine by emptying buckets into it; the empty ones come back. */
    private boolean pour(String bucket, int count) { return crafter.pour(bucket, count); }

    /** A faucet over a table or basin whose tanks beside it hold the fluid; the station name says which of each. */
    BlockPos faucetFor(String station) { return crafter.faucetFor(station); }

    private Set<String> feeding(BlockPos faucet) { return crafter.feeding(faucet); }

    private SmelteryWork smelteryWork;
    private SmelteryWork smeltery() { return smelteryWork != null ? smelteryWork : (smelteryWork = new SmelteryWork(this, me)); }

    @Override public Status smeltery(boolean empty) { return interaction.smeltery(empty); }
    private EnchantWork enchanting() { return enchantWork != null ? enchantWork : (enchantWork = new EnchantWork(this, me)); }
    @Override public Status enchant(String item, String enchantment) { return interaction.enchant(item, enchantment); }
    @Override public Status anvil(String item, boolean combine) { return interaction.anvil(item, combine); }
    @Override public Status grindstone(String item) { return interaction.grindstone(item); }
    @Override public List<Need> interactionNeeds(String name, String item) { return interaction.interactionNeeds(name, item); }
    @Override public int levelBlocker() { return state.levelBlocker(); }
    @Override public int experienceLevel() { return state.experienceLevel(); }
    @Override public String experienceItem() {
        // Derived from the item registry: whatever item class grants experience on use.
        for (var item : BuiltInRegistries.ITEM)
            if (item instanceof net.minecraft.world.item.ExperienceBottleItem)
                return BuiltInRegistries.ITEM.getKey(item).toString();
        return null;
    }
    private int gainLevelWait;
    @Override public Status gainLevels(int levels) {
        if (me.experience().level() >= levels) return Status.SUCCESS;
        String bottle = experienceItem();
        // Orbs from earlier throws, any age, within reach are ours.
        int points = 0;
        for (var orb : level().getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class,
                me.getBoundingBox().inflate(3.0), e -> e.isAlive())) {
            points += orb.getValue(); orb.discard();
        }
        if (points > 0) me.gainXp(points, "bottle");
        if (me.experience().level() >= levels) return Status.SUCCESS;
        if (bottle == null || count(bottle) == 0) {
            // A thrown bottle may still be in flight; wait briefly before failing.
            if (++gainLevelWait <= 40) return Status.RUNNING;
            gainLevelWait = 0;
            return Status.FAILED;
        }
        gainLevelWait = 0;
        // Throw one bottle at our feet through the real item use, absorb its orbs.
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setXRot(90f);
        ItemStack hand = new ItemStack(item(bottle), 1);
        fake.setItemInHand(InteractionHand.MAIN_HAND, hand);
        fake.gameMode.useItem(fake, level(), hand, InteractionHand.MAIN_HAND);
        removeItems(bottle, 1);
        me.swing(InteractionHand.MAIN_HAND);
        absorbXp(me.getBoundingBox().inflate(3.0), "bottle");
        return Status.RUNNING;
    }

    /** Waiting beside a station isn't being stuck. */
    void waitingAt(BlockPos p) { crafter.waitingAt(p); }

    static Item item(String id) { return dev.playertwo.mc.category.crafting.Crafter.item(id); }


    Status castCraft(Recipe r, int runs, RecipeSupport sup) { return crafter.castCraft(r, runs, sup); }

    /** Give the station a fresh redstone signal from a lever or button beside it. */
    private boolean pulse(BlockPos at) { return crafter.pulse(at); }


    /** A standing blood altar's tier from its rune rings, mirroring Blueprints.bloodAltar. */
    private int bloodAltarTier(BlockPos altar) { return crafter.bloodAltarTier(altar); }

    /** Source in a jar/relay block entity's saved tag, else -1. */
    private int sourceAt(BlockPos p) { return crafter.sourceAt(p); }

    /** Place a carried block in a free cell beside a target (jar by station, sourcelink by jar). */
    private BlockPos placeBeside(BlockPos target, String itemId) { return placer.placeBeside(target, itemId); }


    /**
     * Ars standing supply: before pedestal inputs go on, make sure a source jar in the
     * station's reach (imbuement 2, apparatus 10) holds the recipe's sourceCost. An
     * empty jar is fed by drop-feeding a nearby sourcelink charcoal (volcanic) or food
     * (mycelial); no sourcelink but one carried is placed beside the jar; no jar but
     * jar+sourcelink carried are placed by the station. Null to proceed, RUNNING while
     * source generates, FAILED naming the missing piece. Inputs are not thrown first:
     * they would sit on pedestals while an empty jar never fills.
     */
    private Status arsSupply(Recipe r, RecipeSupport sup, BlockPos at) { return crafter.arsSupply(r, sup, at); }

    /** Inputs onto the pedestals around the station, the last one into the station, then wait for what comes of it. */
    private Status pedestalCraft(Recipe r, int runs, RecipeSupport sup) { return crafter.pedestalCraft(r, runs, sup); }

    /** Walk to beside the station: its setup may be a campfire under it or casing around it, not a path. */
    private boolean walkToStation() { return crafter.walkToStation(); }

    boolean walkTo(BlockPos p) { return crafter.walkTo(p); }

    /** The registry item behind an identity; a qualified id names its base item plus a fluid. */
    private Item itemOf(String id) {
        return dev.playertwo.mc.category.perception.Recognition.itemOf(id);
    }

    /**
     * The station and the same-block cells around it: a formed multiblock (a coke oven) is
     * many blocks of one id, and only some of its parts take or give items, so the nearest
     * part is not necessarily a way in. Nearest first, within a multiblock's reach.
     */
    private List<BlockPos> stationParts() { return crafter.stationParts(); }

    /**
     * A manual-only machine's own inventory (an IE crude blast furnace takes no automated
     * input at all; a player loads it through its screen). Found reflectively — a
     * getInventory()/inventory handler with slots — so no mod is linked against. Null if
     * the part has none. Slot validity is the handler's own, as in its screen.
     */
    private Object stationInventory(BlockPos part) { return crafter.stationInventory(part); }

    private static boolean hasSlots(Object inv) { return dev.playertwo.mc.category.crafting.Crafter.hasSlots(inv); }

    private static int slotsOf(Object inv) { return dev.playertwo.mc.category.crafting.Crafter.slotsOf(inv); }

    /** Put a stack into a manual machine's inventory, into a slot that accepts it. */
    private int insertManual(ItemStack give) { return crafter.insertManual(give); }

    /** Take a stack out of a manual machine's inventory, as its screen would. */
    private ItemStack extractManual(String id, int max) { return crafter.extractManual(id, max); }

    /** Insert through the loader's item storage, falling back to a plain container block entity (a campfire). */
    private int insertStation(ItemStack give) { return crafter.insertStation(give); }

    private ItemStack extractStation(String id, int max) { return crafter.extractStation(id, max); }


    /**
     * Creosote auto-bucket: a coke run ordered for coal coke/charcoal leaves 500 mB a run
     * in the oven's tank, and repeated runs fill it until the oven stops. When a full
     * bucket's worth stands there and an empty bucket is carried, fill it as the craft
     * completes instead of waiting for a separate bucket order.
     */
    private void drainCreosote() { crafter.drainCreosote(); }

    /**
     * Create heat, auto-refuelled: a heated/superheated basin recipe (Recipe.heat 1/2, from
     * its heatRequirement) needs the blaze burner under the basin actually burning at that
     * level before inputs go in — charcoal heats (kindling), only a blaze cake superheats
     * (seething). Feeds carried fuel from the side as the refuel order does; false (reason
     * set) when there is no burner under the basin or no fuel that reaches the level, so
     * the craft fails naming the heat instead of waiting out the station timeout cold.
     */
    private boolean feedBlaze(Recipe r) { return crafter.feedBlaze(r); }


    /** Nearest standing block of this id within r of the station, or null. */
    private BlockPos nearbyBlock(String id, int r) { return sight.nearbyBlock(station, id, r); }

    /**
     * Feed a gas-chain input to the chemical oxidizer beside the station instead of into
     * the station itself: salt for hydrogen chloride, sulfur dust for sulfuric acid. The
     * oxidizer's item slot holds a stack, so a run's 140 salt goes in 64 at a time and
     * the rest tops up while the chamber waits (see the wait loop). Returns how many
     * were taken, or -1 when no oxidizer stands nearby.
     */
    private int feedOxidizer(String item, int n) { return crafter.feedOxidizer(item, n); }

    /**
     * While a gas-fed station waits, keep its supply chain fed from what is carried:
     * water buckets into a separator or washer running dry, salt into the oxidizer.
     * Without this a long purification batch stalls when the first bucket is spent and
     * an injection run starves once the oxidizer's first stack of salt is gone.
     */
    private void topUpGasSupply(Recipe r) { crafter.topUpGasSupply(r); }

    /**
     * Industrial Foregoing machines whose choice lives in their screen, set the way the
     * screen's buttons set it (the saw-filter precedent): the stonework factory's
     * generator recipe and its four action slots (0 smelt, 1 crush, 2 small craft,
     * 3 big craft, 4 none), the ore laser base's mining depth for the ore being asked
     * for, and the dye mixer's colour. False, with the reason set, where the machine
     * will not take the setting — running it unconfigured would make the wrong thing
     * or nothing, and say neither.
     */
    private boolean configureIndustrialForegoing(Recipe r, RecipeSupport sup) { return crafter.configureIndustrialForegoing(r, sup); }

    private static void setField(Object be, String name, Object value) throws ReflectiveOperationException { dev.playertwo.mc.category.interaction.Interaction.setField(be, name, value); }

    /** Any station with item storage, vanilla or modded: put the inputs (and fuel) in, wait, take the result out. */
    private Status machineStep(Recipe r, int runs, RecipeSupport sup) { return crafter.machineStep(r, runs, sup); }

    // ---- Botania mana: generation feeding a drop station --------------------------------
    // A planner-built terra plate / alfheim portal / runic altar carries its own endoflames
    // firing into a pool (Blueprints powered variants). Terrasteel and a portal opening are
    // pool-scale mana (500,000 / 200,000) against 1,200 a charcoal, so the craft's job is to
    // keep the flowers fed from carried charcoal and not throw inputs that would despawn
    // long before the mana arrives. A station with no endoflames nearby (somebody else's
    // setup, harness-filled pool) behaves exactly as before.

    /** Charcoal the last mana craft failed short by; the brain gathers and retries. */

    @Override public int manaCharcoalNeeded() { return crafter.manaCharcoalNeeded(); }

    /** Mana a block entity will admit to in its saved tag (pool, plate, altar), else -1. */
    private long manaAt(BlockPos at) { return crafter.manaAt(at); }

    /** Total mana in pools within r of the station (a spark reaches about eleven blocks). */
    private long poolMana(BlockPos at, int r) { return crafter.poolMana(at, r); }

    private List<BlockPos> endoflamesNear(BlockPos at) { return crafter.endoflamesNear(at); }

    /** Drop one carried coal/charcoal on each flower, as the refuel order does. A flower
     *  burns one charcoal in 40 seconds and dropped items despawn in five minutes, so a
     *  flower already queueing two pieces is skipped: feeding faster than it burns would
     *  waste the sustained fuel a pool-scale craft gathered. */
    private void feedEndoflames(List<BlockPos> flowers) { crafter.feedEndoflames(flowers); }

    /**
     * Before throwing terrasteel or elven-trade inputs: if this station has its own
     * endoflames and the pools cannot yet pay (500,000 for the plate, 200,000 to open the
     * portal, 500 a trade once open), wait and refuel instead — inputs thrown early despawn
     * in five minutes with the mana they drew lost. Null when the craft may proceed.
     */
    private Status manaPreWait(Recipe r, RecipeSupport sup, BlockPos at) { return crafter.manaPreWait(r, sup, at); }

    /** The alfheim portal already open (a trade then costs 500, not the 200,000 opening). */
    private boolean portalOpen(BlockPos at) {
        return dev.playertwo.mc.category.perception.Recognition.portalOpen(level(), at);
    }


    /** Throw the inputs onto the station one at a time, then wait for the result to appear. */
    private Status dropCraft(Recipe r, int runs, RecipeSupport sup) { return crafter.dropCraft(r, runs, sup); }

    /** Right-click a block with one of the carried item; whatever the hand holds afterwards (an emptied bucket) comes back to us. */
    void useOn(BlockPos at, String item) { useOn(at, item, net.minecraft.core.Direction.UP); }

    void useOn(BlockPos at, String item, net.minecraft.core.Direction face) {
        useOn(at, item, face, isAe2Part(item));
    }

    void useOn(BlockPos at, String item, net.minecraft.core.Direction face, boolean shift) {
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        // Shift-click: an AE2 block's own use swallows a plain click before the held
        // cable part is ever used (arena-proven on controller and interface faces);
        // sneaking bypasses block use, as a player placing against a machine does. On a
        // cable bus itself the click stays plain: shift-clicking a bus with a terminal
        // consumed the terminal and placed nothing (arena-proven), where a player's
        // plain click on the bus face fits the part there.
        fake.setShiftKeyDown(shift);
        ItemStack hand = stackOf(item, 1);
        fake.setItemInHand(InteractionHand.MAIN_HAND, hand);
        fake.gameMode.useItemOn(fake, level(), hand, InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(at).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5), face, at, false));
        me.swing(InteractionHand.MAIN_HAND);
        ItemStack after = fake.getItemInHand(InteractionHand.MAIN_HAND);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        fake.setShiftKeyDown(false);
        if (!item.equals("minecraft:air") && (after.isEmpty() || !qualifiedId(after).equals(item))) { removeItems(item, 1); if (!after.isEmpty()) giveItem(qualifiedId(after), after.getCount()); }
    }


    /** Set blocks down around the station, wait for them to change, take them back. */
    private Status transformCraft(Recipe r, int runs, RecipeSupport sup) { return crafter.transformCraft(r, runs, sup); }

    // ---- refuelling -----------------------------------------------------------------------


    @Override
    public Status refuel() { return crafter.refuel(); }

    // ---- blood altar LP ---------------------------------------------------------------------
    // The altar itself is a buildable layout; this is its supply. A sacrificial dagger trades
    // one heart for 200 LP in a nearby altar, a dagger of sacrifice takes a mob standing by
    // the altar instead. Both go through the stand-in player, as every other player-only
    // interaction does — but the heart is the companion's: its health is charged for every
    // use that fills the altar, and it eats to recover, so LP costs food and time, not
    // nothing. (The stand-in is not ticked and would neither bleed nor heal on its own.)


    /** LP in the altar if it will say (its life-essence fluid), else -1. */
    private int altarLp(BlockPos altar) { return interaction.altarLp(altar); }

    /**
     * Credit LP to the altar: its fluid tank if it exposes one, else the altar block
     * entity's own sacrifice entry point, found reflectively (Blood Magic is not a
     * compile dependency). Returns LP credited, 0 if neither route exists.
     */
    private int altarCredit(BlockPos altar, int lp, boolean mob) { return interaction.altarCredit(altar, lp, mob); }

    /** What the altar block entity offers, for the failure message when no route works. */
    private String altarDiag(BlockPos altar) { return reporter.altarDiag(altar); }

    @Override public Status sacrifice(int lp) { return interaction.sacrifice(lp); }

    /** Blood orb tiers by item id, highest first: the order installs and charging prefer. */
    /** Tier of an installed item (a blood orb), from the adapter pack's declared
     *  install tiers — the same table the planner gathered by. */
    private static int orbTier(String id) { return dev.playertwo.mc.category.interaction.Interaction.orbTier(id, KnowledgeLoader.ADAPTERS::installTier); }

    /** Bound to a soul network: Blood Magic writes a "binding" compound (owner id and name) on the stack. */
    private static boolean orbBound(ItemStack stack) { return dev.playertwo.mc.category.interaction.Interaction.orbBound(stack); }

    /** The orb in the current station's orb slot (an alchemy table's slot 6), or empty. */
    private ItemStack alchemyOrb() { return interaction.alchemyOrb(); }


    /**
     * Charge the soul network a carried bound orb belongs to: orb into a nearby altar, the
     * sacrifice order's LP in after it (the altar drains through the orb into its owner's
     * network by itself), wait for the drain, orb back out. Binding is the owner's one
     * right-click and cannot be done here: Blood Magic's binding handler and orb use both
     * refuse fake players, and the companion is not a player with a network of its own.
     */
    @Override public Status chargeOrb(int lp) { return interaction.chargeOrb(lp); }

    /** Orb into the altar's single slot, stack and binding intact. */
    private int insertStationOrb(BlockPos altar, ItemStack orb) { return interaction.insertStationOrb(altar, orb); }

    /** Take the charging orb back out of the altar, binding intact. */
    private void retrieveOrb() { interaction.retrieveOrb(); }

    /** Set the base block down, right-click it with the other input, pick the result back up. */
    private Status applyCraft(Recipe r, int runs) { return crafter.applyCraft(r, runs); }

    /** Sandpaper: the tool in one hand, the thing to polish in the other, held until done. */
    private Status polishCraft(Recipe r, int runs, RecipeSupport sup) { return crafter.polishCraft(r, runs, sup); }

    /**
     * Cutting-board style stations: put one input on the block with a right-click, then right-click it with the tool.
     * Both clicks go through the fake player, so the block's own recipe logic (and durability use) decides the result.
     */
    private Status toolStationStep(Recipe r, int runs, RecipeSupport sup) { return crafter.toolStationStep(r, runs, sup); }

    private boolean loadFuel(AbstractFurnaceBlockEntity furnace, int runs, String avoid) { return crafter.loadFuel(furnace, runs, avoid); }

    // ---- unloading ----------------------------------------------------------------

    void unloadAt(BlockPos p) { logistics.unloadAt(p); }

    @Override public void keep(Map<String, Integer> kept) { inv.keep(kept); }
    boolean isScaffoldBlock(String id) { return dev.playertwo.mc.category.perception.Recognition.isScaffoldBlock(level(), me.blockPosition(), id); }
    String scaffoldItem() { return inv.scaffoldItem(); }
    private static String toolCategory(ItemStack s) { return dev.playertwo.mc.category.perception.Recognition.toolCategory(s, KnowledgeLoader.TOOLS.kindOf(idOf(s))); }
    InventoryPolicy policy() { return inv.policy(); }
    Map<Integer, Integer> surplus() { return inv.surplus(); }
    Map<String, Integer> spareItems() { return inv.spareItems(); }
    ItemStack takeSpare(String id, int max) { return inv.takeSpare(id, max); }
    @Override public Status unload() { markWork(); return logistics.unload(); }
    boolean unpackSurplus() { return inv.unpackSurplus(); }
    @Override public Status autoDeposit(boolean idle) { return inv.autoDeposit(idle); }

    /** Unloading as part of another job. */
    Status unloadStep() { return logistics.unload(); }

    /** Stations we set down ourselves; picked back up when the job ends so a worker leaves nothing behind. */

    private int lastStationTick;

    /**
     * Done with the current station. If we placed it, take it (and anything inside) back: break it with the fake player holding
     * our best tool, then make sure the item is in the inventory even when the block gives nothing without a pickaxe (furnaces).
     */
    void releaseStation() { placer.releaseStation(); }

    /** The invisible second cell of a paired station we placed, if any. */

    /** Take back one block we set down, making sure its item is in the inventory even if breaking it drops nothing. */
    private void pickupPlaced(BlockPos at) { placer.pickupPlaced(at); }

    /** Setup blocks we set down around the current station, and items we installed into it. */
    private final List<BlockPos> setupPlaced = new ArrayList<>();
    private boolean setupFailed;
    /** The setup arrangement actually built/used for the current station (a variant choice). */
    private dev.playertwo.core.adapter.AdapterRegistry.Setup chosenSetup;
    private long chargeSeen;
    private int chargeSeenAt;

    /** The arrangement in use for this recipe: the variant ensureSetup chose, else the pack's first. */
    private dev.playertwo.core.adapter.AdapterRegistry.Setup activeSetup(Recipe r) {
        return chosenSetup != null ? chosenSetup : KnowledgeLoader.ADAPTERS.setup(r.type());
    }

    /**
     * A modelled power supply (a fusion ring's generator network) reports what it is
     * actually delivering while the station charges, pre-charge included: stored energy,
     * the rate since the last reading, and the modelled rate, so a network that is not
     * charging says so in numbers instead of timing out silently.
     */
    private void logCharge(RecipeSupport sup, dev.playertwo.core.adapter.AdapterRegistry.Setup setup) { reporter.logCharge(sup, setup); }

    /** Stored energy the station admits to in its saved tag, or -1 where it admits none. */
    private long stationEnergy() { return crafter.stationEnergy(); }

    /**
     * Put a station down where its whole setup fits, then build the setup around it: generator
     * beside the machine, casing around the controller, heat under the pot. Null if nowhere fits.
     */
    /** Setup offsets are declared for a station facing north; rotate them to its actual facing,
        so multiblock casing lands behind the controller however it was set down. */
    private BlockPos setupCell(BlockPos stationPos, dev.playertwo.core.adapter.AdapterRegistry.Cell cell) { return placer.setupCell(stationPos, cell); }

    private BlockPos setupCellFor(BlockPos stationPos, BlockState state, dev.playertwo.core.adapter.AdapterRegistry.Cell cell) { return placer.setupCellFor(stationPos, state, cell); }

    private BlockPos placeStationWithSetup(Block block, String itemId, Recipe r, RecipeSupport sup, dev.playertwo.core.adapter.AdapterRegistry.Setup declared) { return placer.placeStationWithSetup(block, itemId, r, sup, declared); }

    /**
     * Complete a station's setup from what is carried: place missing blocks, fuel the generators,
     * install what goes inside, pour what goes in its tank. Around a station somebody else built
     * this only fills gaps it can; around one we just placed, anything missing is a failure.
     */
    /**
     * The setup variant to build/use here: fewest cells neither already standing in place
     * nor carried, primary arrangement winning ties. A standing creative panel therefore
     * beats building a survival network around it, and carried quantum panels beat
     * demanding a creative panel that is not carried.
     */
    private dev.playertwo.core.adapter.AdapterRegistry.Setup chooseVariant(
            dev.playertwo.core.adapter.AdapterRegistry.Setup declared, BlockPos at) {
        var variants = declared.variants();
        if (variants.size() == 1) return variants.get(0);
        dev.playertwo.core.adapter.AdapterRegistry.Setup best = variants.get(0);
        int bestMissing = Integer.MAX_VALUE;
        for (var variant : variants) {
            Map<String, Integer> carried = new HashMap<>(inventory());
            int missing = 0;
            for (var place : variant.place()) for (var cell : place.at()) {
                if (at != null) {
                    String there = BuiltInRegistries.BLOCK.getKey(
                            level().getBlockState(setupCell(at, cell)).getBlock()).toString();
                    if (place.blocks().contains(there)) continue;
                }
                String item = place.items().stream().filter(i -> carried.getOrDefault(i, 0) > 0)
                        .max(Comparator.comparingInt(place::heatOf)).orElse(null);
                if (item == null) missing++;
                else carried.merge(item, -1, Integer::sum);
            }
            if (missing < bestMissing) { bestMissing = missing; best = variant; }
        }
        return best;
    }

    /** Heat the casing currently around the station reaches, bonus included; -1 where no tier is declared. */
    private int standingCasingHeat(dev.playertwo.core.adapter.AdapterRegistry.Setup setup) { return placer.standingCasingHeat(setup); }

    private boolean ensureSetup(Recipe r, RecipeSupport sup, boolean builtHere) { return placer.ensureSetup(r, sup, builtHere); }

    /** Link an alchemy table's two halves, through its own setter (Blood Magic is not a compile dependency). */
    private void pairAlchemyTable(BlockPos master, BlockPos slave) { placer.pairAlchemyTable(master, slave); }

    /** Install each required item group (e.g. a capacitor or bowl) into {@code target}.
     *  {@code evict} items already inside are taken back out first (a bowl in the serving
     *  slot a stuffed pumpkin needs for its pumpkin); a {@code required} group fails the
     *  job when it cannot be installed, standing station or not. */
    private boolean installInto(BlockPos target, List<List<String>> groups, String label, boolean builtHere, boolean trackOnStation, List<String> evict, boolean required) { return placer.installInto(target, groups, label, builtHere, trackOnStation, evict, required); }

    /** Turn a placed block's facing toward the station, for dynamos and rods that only work pointed at it. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private BlockState facingToward(BlockState state, BlockPos from, BlockPos to) { return placer.facingToward(state, from, to); }

    /**
     * Nowhere to set a station down. In water there is no cell to dig out: swim for dry ground
     * first (segment run 50601127604: ordered the base kit while swimming in a flooded pocket,
     * every station craft failed in 40 ticks with "no room to set anything down here" and the
     * goal died before the swim-out recovery ever triggered). On land, dig out a space beside us.
     * True while still working on it; bounded, so a truly boxed-in spot still fails.
     */
    /** Nearest standable cell (solid floor, open feet/head, no fluid) with an
     *  adjacent cell a station can be set down on, within 24 blocks. */
    private BlockPos placeableStandCell() { return placer.placeableStandCell(); }

    private boolean makeRoom() { return placer.makeRoom(); }


    /** Head for the nearest dry standing cell that has somewhere beside it to set a station down. */
    private boolean relocateForRoom() { return placer.relocateForRoom(); }


    private boolean derivedRecipeTypes;

    /**
     * Recipe types no adapter pack declares get their station derived from registry
     * data once (AdapterRegistry.deriveRecipeTypes): a block-entity block in the
     * type's namespace naming the process. Derived types then plan and execute as
     * standing machines; types with no unambiguous station stay unsupported and are
     * named by planner explain. Runs before the first station scan so the derived
     * stations are scanned for like declared ones.
     */
    private void deriveRecipeTypesOnce() {
        if (derivedRecipeTypes || KnowledgeLoader.SEEN_TYPES.isEmpty()) return;
        derivedRecipeTypes = true;
        List<String> blockEntityBlocks = new ArrayList<>();
        for (Block block : BuiltInRegistries.BLOCK)
            if (block.defaultBlockState().hasBlockEntity())
                blockEntityBlocks.add(BuiltInRegistries.BLOCK.getKey(block).toString());
        var derived = KnowledgeLoader.ADAPTERS.deriveRecipeTypes(KnowledgeLoader.SEEN_TYPES, blockEntityBlocks);
        if (!derived.isEmpty()) dbg("derived recipe-type stations from registry data: " + derived);
        var uncovered = KnowledgeLoader.ADAPTERS.uncovered(KnowledgeLoader.SEEN_TYPES);
        if (!uncovered.isEmpty()) dbg("recipe types with no derived or declared station: " + uncovered);
    }

    @Override public Set<String> nearbyStations() { return finder.nearbyStations(); }

    /** Set a carried block down at an exact cell (bookshelf ring cells); false if blocked/unchangeable. */
    boolean placeBlockAt(BlockPos p, String itemId) { return placer.placeBlockAt(p, itemId); }

    BlockPos placeStation(Block block, String itemId) { return placer.placeStation(block, itemId); }

    /** Communication owner reads body state through this; it does not own the state. */
    private final class CommunicationAccess implements dev.playertwo.mc.category.communication.CommunicationHost {
        public CompanionEntity me() { return me; }
        public String typeId(net.minecraft.world.entity.Entity e) { return CompanionEntity.typeId(e); }
        public int hungerFood() { return me.hunger().food(); }
        public float hungerSaturation() { return me.hunger().saturation(); }
        public int experienceLevel() { return me.experience().level(); }
        public ServerLevel level() { return EntityBody.this.level(); }
        public String jobKey() { return jobKey; }
        public BlockPos target() { return target; }
        public int idleTicks() { return idleTicks; }
        public int scanCooldown() { return scanCooldown; }
        public dev.playertwo.core.plan.SearchPlan searchPlan() { return searchPlan; }
        public BlockPos searchLegTarget() { return searchLegTarget; }
        public dev.playertwo.core.plan.SearchCoverage coverage() { return coverage; }
        public int skipUntilSize() { return skipUntil.size(); }
        public int noProgress() { return noProgress; }
        public int absorbed() { return absorbed; }
        public boolean dragonBusy() { return dragon.busy(); }
        public String dragonActivity() { return dragon.activity(); }
        public boolean explorerActive() { return explorer.active(); }
        public String explorerDescribe() { return explorer.describe(); }
        public boolean restocking() { return restocking; }
        public int scaffoldCount() { return EntityBody.this.scaffoldCount(); }
        public int restockWant() { return restockWant; }
        public BlockPos restockAt() { return restockAt; }
        public boolean escaping() { return escaping; }
        public BlockPos pillarBase() { return pillarBase; }
        public BlockPos detour() { return detour; }
        public BlockPos station() { return station; }
        public float mining() { return mining; }
        public BlockPos miningAt() { return miningAt; }
        public boolean prospectActive() { return prospectActive; }
        public String prospectId() { return prospectId; }
        public BlockPos buildAnchor() { return buildAnchor; }
        public String digging(BlockPos p) { return EntityBody.this.digging(p); }
        public String blockName(BlockPos p) { return EntityBody.this.blockName(p); }
        public BlockPos navSkipTarget() { return navSkipTarget; }
        public int navSkipUntil() { return navSkipUntil; }
        public int navPlanFailedUntil() { return navPlanFailedUntil; }
        public List<int[]> approachNodes() { return approachNodes; }
        public int scaffoldSize() { return scaffold.size(); }
        public String huntKey() { return huntKey; }
        public LivingEntity huntPrey() { return huntPrey; }
        public BlockPos lastDropAt() { return inv.lastDropAt(); }
        public Map<String, Integer> inventory() { return EntityBody.this.inventory(); }
        public String toolDurability() { return EntityBody.this.toolDurability(); }
        public int surfaceAround() { return EntityBody.this.surfaceAround(); }
        public String spawnerStats() { return Compat.spawnerStats(); }
        public int count(String item) { return EntityBody.this.count(item); }
        public Object sourceLines(String item) {
            return KnowledgeLoader.KNOWLEDGE.sourcesFor(item).stream()
                    .map(src -> src.kind() + ":" + src.id() + " yield=" + src.yield() + " cost=" + src.cost()
                            + " factor=" + seen.factor(src) + " seen=" + seen.count(src.id())
                            + " search=" + src.search()).toList();
        }
        public Object samplingNotes() { return KnowledgeLoader.SAMPLING_NOTES.stream().limit(40).toList(); }
        public String poiSummary() { return EntityBody.this.poiSummary(); }
        public int stuckLevel() { return stuckLevel; }
        public int jobTicks() { return jobTicks; }
        public int jobTotalTicks() { return jobTotalTicks; }
        public BlockPos jobAnchor() { return jobAnchor; }
        public Object scaffold() { return scaffold; }
        public Object skipUntil() { return skipUntil; }
        public int prospectY() { return prospectY; }
        public net.minecraft.core.Direction pdir() { return pdir; }
        public BlockPos prospectCursor() { return prospectCursor; }
        public int prospectCyc() { return prospectCyc; }
        public int prospectK() { return prospectK; }
        public int prospectAdvances() { return prospectAdvances; }
        public int prospectBlocked() { return prospectBlocked; }
        public int lastProspectTick() { return lastProspectTick; }
        public long prospectWaterTicks() { return finder.prospectWaterTicks(); }
        public long prospectStairTicks() { return finder.prospectStairTicks(); }
        public long prospectBranchTicks() { return finder.prospectBranchTicks(); }
        public int prospectWedgedTotal() { return finder.prospectWedgedTotal(); }
        public int prospectRelocateTotal() { return finder.prospectRelocateTotal(); }
        public long retrieveTotalTicks() { return inv.retrieveTotalTicks(); }
        public long inWallTicks() { return inWallTicks; }
        public long toolBreakTotal() { return toolBreakTotal; }
        public Map<BlockPos, Float> cellProgress() { return cellProgress; }
        public SnapshotWindow snapshots() { return snapshots; }
        public MovementTrail movement() { return movement; }
        public boolean lavaUnsafe(BlockPos p) { return EntityBody.this.lavaUnsafe(p); }
        public boolean solid(BlockPos p) { return EntityBody.this.solid(p); }
        public String scaffoldItem() { return EntityBody.this.scaffoldItem(); }
        public String lastBlockedReason() { return lastBlockedReason; }
        public void lastBlockedReason(String reason) { lastBlockedReason = reason; }
        public BlockPos stairBlockedAt() { return stairBlockedAt; }
        public void stairBlockedAt(BlockPos p) { stairBlockedAt = p; }
        public Map<net.minecraft.core.Direction, String> stairBlockedDirs() { return stairBlockedDirs; }
        public boolean stairDumped() { return stairDumped; }
        public void stairDumped(boolean dumped) { stairDumped = dumped; }
        public int stationWait() { return crafter.stationWait(); }
        public long stationEnergy() { return EntityBody.this.stationEnergy(); }
        public long chargeSeen() { return chargeSeen; }
        public void chargeSeen(long value) { chargeSeen = value; }
        public int chargeSeenAt() { return chargeSeenAt; }
        public void chargeSeenAt(int value) { chargeSeenAt = value; }
    }

    /** Adapter giving {@link dev.playertwo.mc.category.finding.Finder} its narrow seam into EntityBody. */
    private final class FindingAccess implements dev.playertwo.mc.category.finding.FindingHost {
        public ServerLevel level() { return EntityBody.this.level(); }
        public ResourceLocation id(String raw) { return Compat.id(raw); }
        public String tagString(ItemStack stack) { return Compat.tagString(stack); }
        public int inventorySize() { return me.inventory.getContainerSize(); }
        public ItemStack inventoryItem(int slot) { return me.inventory.getItem(slot); }
        public int count(String item) { return EntityBody.this.count(item); }
        public Map<String, Integer> inventory() { return EntityBody.this.inventory(); }
        public boolean mayBreak(String blockId) { return PrefsStore.PREFS.mayBreak(blockId); }
        public boolean heavyBudget() { return Budget.heavy(level()); }
        public String portalTargetDim() { return portalTargetDim; }
        public net.minecraft.core.Direction.Axis portalAxis(BlockPos entry) { return EntityBody.this.portalAxis(entry); }
        public BlockPos approachFor(BlockPos entry, net.minecraft.core.Direction.Axis axis) { return EntityBody.this.approachFor(entry, axis); }
        public void setPortalFound(BlockPos entry, BlockPos approach, BlockPos ignite) { portalEntry = entry; portalApproach = approach; portalIgnite = ignite; }
        public String prospectId() { return prospectId; }
        public void prospectId(String id) { prospectId = id; }
        public boolean prospectActive() { return prospectActive; }
        public void prospectActive(boolean active) { prospectActive = active; }
        public int prospectY() { return prospectY; }
        public void prospectY(int y) { prospectY = y; }
        public int prospectCyc() { return prospectCyc; }
        public void prospectCyc(int value) { prospectCyc = value; }
        public int prospectK() { return prospectK; }
        public void prospectK(int value) { prospectK = value; }
        public int prospectAdvances() { return prospectAdvances; }
        public void prospectAdvances(int value) { prospectAdvances = value; }
        public int prospectBlocked() { return prospectBlocked; }
        public void prospectBlocked(int value) { prospectBlocked = value; }
        public int lastProspectTick() { return lastProspectTick; }
        public void lastProspectTick(int value) { lastProspectTick = value; }
        public net.minecraft.core.Direction pdir() { return pdir; }
        public void pdir(net.minecraft.core.Direction dir) { pdir = dir; }
        public BlockPos prospectCursor() { return prospectCursor; }
        public void prospectCursor(BlockPos pos) { prospectCursor = pos; }
        public void resetMining(String caller, String reason) { EntityBody.this.resetMining(caller, reason); }
        public void noteProgress() { EntityBody.this.noteProgress(); }
        public void travelNav(BlockPos to) { EntityBody.this.travelNav(to); }
        public BlockPos nearestDrySpot() { return EntityBody.this.nearestDrySpot(); }
        public BlockPos placeableStandCell() { return EntityBody.this.placeableStandCell(); }
        public boolean stairDown(BlockPos p) { return EntityBody.this.stairDown(p); }
        public boolean stairUp(BlockPos p) { return EntityBody.this.stairUp(p); }
        public boolean branch(BlockPos p) { return EntityBody.this.branch(p); }
        public Set<Block> wanted() { return wanted; }
        public boolean skipBlocked(BlockPos p) { return EntityBody.this.skipBlocked(p); }
        public boolean isSkipped(BlockPos p) { return skipUntil.containsKey(p); }
        public boolean withinArea(BlockPos p) { return within == null || within.test(p); }
        public boolean unsafe(BlockPos p) { return EntityBody.this.unsafe(p); }
        public BlockPos lastBulk() { return lastBulk; }
        public BlockPos lastLog() { return lastLog; }
        public BlockPos lastOre() { return lastOre; }
        public BlockPos jobAnchor() { return jobAnchor; }
        public BlockPos wanderTo() { return wanderTo; }
        public void wanderTo(BlockPos pos) { wanderTo = pos; }
        public void deriveRecipeTypesOnce() { EntityBody.this.deriveRecipeTypesOnce(); }
        public int bloodAltarTier(BlockPos altar) { return EntityBody.this.bloodAltarTier(altar); }
        public String fittedLens(BlockPos base) { return EntityBody.this.fittedLens(base); }
        public int standingCasingHeatAt(BlockPos at, dev.playertwo.core.adapter.AdapterRegistry.Setup setup) {
            BlockPos held = station;
            station = at;
            int heat = standingCasingHeat(setup);
            station = held;
            return heat;
        }
        public Set<String> feeding(BlockPos faucet) { return EntityBody.this.feeding(faucet); }
        public boolean smelteryBehind(BlockPos faucet) { return smeltery().behind(faucet) != null; }
        public boolean smelteryBesideMelter(BlockPos faucet) { return smeltery().beside(faucet, KnowledgeLoader.ADAPTERS.melters()) != null; }
        public boolean smelteryBesideAlloyer(BlockPos faucet) { return smeltery().beside(faucet, KnowledgeLoader.ADAPTERS.alloyers()) != null; }
        public long manaAt(BlockPos at) { return EntityBody.this.manaAt(at); }
        public List<BlockPos> endoflamesNear(BlockPos at) { return EntityBody.this.endoflamesNear(at); }
    }

    /** Adapter giving {@link dev.playertwo.mc.category.inventory.Inventory} its narrow seam into EntityBody. */
    private final class InventoryAccess implements dev.playertwo.mc.category.inventory.InventoryHost {
        public ServerLevel level() { return EntityBody.this.level(); }
        public int inventorySize() { return me.inventory.getContainerSize(); }
        public int openSlots() { return me.inventory.open(); }
        public ItemStack inventoryItem(int slot) { return me.inventory.getItem(slot); }
        public void setInventoryItem(int slot, ItemStack stack) { me.inventory.setItem(slot, stack); }
        public void inventoryChanged() { me.inventory.setChanged(); }
        public ItemStack stow(ItemStack stack) { return me.inventory.stow(stack); }
        public List<ItemStack> packed() { return me.inventory.packed(); }
        public int findInInventory(java.util.function.Predicate<ItemStack> want) { return me.inventory.find(want); }
        public ItemStack takePacked(java.util.function.Predicate<ItemStack> want, int max) { return me.inventory.takePacked(want, max); }
        public boolean unpack(java.util.function.Predicate<ItemStack> want) { return me.inventory.unpack(want); }
        public boolean isBag(ItemStack stack) { return Backpack.isBag(stack); }
        public String heldFluid(ItemStack stack) { return Platform.heldFluid(stack); }
        public int nutrition(ItemStack stack) { return Compat.nutrition(stack); }
        public boolean sameItem(ItemStack a, ItemStack b) { return Compat.sameItem(a, b); }
        public boolean allowed(String itemId) { return PrefsStore.PREFS.allowed(itemId); }
        public boolean mayBreak(String blockId) { return PrefsStore.PREFS.mayBreak(blockId); }
        public Map<String, Integer> restockRules(Map<String, Integer> worldRules) { return me.restock().stockRules(worldRules); }
        public void gainXp(int points, String source) { me.gainXp(points, source); }
        public void markWork() { EntityBody.this.markWork(); }
        public void patient() { EntityBody.this.patient(); }
        public boolean navSkippedNear(BlockPos p) { return EntityBody.this.navSkippedNear(p); }
        public void travelNav(BlockPos to) { EntityBody.this.travelNav(to); }
        public void gotoWithinReach(BlockPos to) { EntityBody.this.gotoWithinReach(to); }
        public void resetMining(String caller, String reason) { EntityBody.this.resetMining(caller, reason); }
        public boolean mineCell(BlockPos p) { return EntityBody.this.mineCell(p); }
        public boolean isSkipped(BlockPos p) { return skipUntil.containsKey(p); }
        public boolean unsafe(BlockPos p) { return EntityBody.this.unsafe(p); }
        public boolean nearWater(BlockPos p) { return EntityBody.this.nearWater(p); }
        public boolean givesScaffold(BlockState state, BlockPos p) { return EntityBody.this.givesScaffold(state, p); }
        public boolean hasGrownTree(BlockPos p) { return !EntityBody.this.grownTree(p).isEmpty(); }
        public Item itemOf(String id) { return EntityBody.this.itemOf(id); }
        public void removeItems(String id, int n) { EntityBody.this.removeItems(id, n); }
        public void giveItem(String id, int n) { EntityBody.this.giveItem(id, n); }
        public double digYield(BlockState state, ItemStack tool) { return EntityBody.this.digYield(state, tool); }
        public boolean restocking() { return restocking; }
        public void restocking(boolean value) { restocking = value; }
        public int restockWant() { return restockWant; }
        public BlockPos restockAt() { return restockAt; }
        public void restockAt(BlockPos pos) { restockAt = pos; }
        public void restockBlockedUntil(int tick) { restockBlockedUntil = tick; }
        public void glanceLogistics() { logistics.glance(); }
        public boolean hasContainersAround(BlockPos center) { return !Containers.around(level(), center, Logistics.RANGE, 8).isEmpty(); }
        public Status unloadLogistics() { return logistics.unload(); }
    }
    /** Ranching owner reaches shared body state and helpers through this; it does not own them. */
    private final class RanchingAccess implements dev.playertwo.mc.category.ranching.RanchingHost {
        public CompanionEntity me() { return me; }
        public ServerLevel level() { return EntityBody.this.level(); }
        public int inventoryFind(java.util.function.Predicate<ItemStack> want) { return me.inventory.find(want); }
        public ItemStack inventoryItem(int slot) { return me.inventory.getItem(slot); }
        public ItemStack inventoryRemove(int slot, int amount) { return me.inventory.removeItem(slot, amount); }
        public String idOf(ItemStack stack) { return EntityBody.idOf(stack); }
        public int count(String item) { return EntityBody.this.count(item); }
        public ItemStack stackOf(String id, int n) { return EntityBody.this.stackOf(id, n); }
        public void keepOrDrop(ItemStack stack) { EntityBody.this.keepOrDrop(stack); }
        public void absorbFresh(net.minecraft.world.phys.AABB box) { EntityBody.this.absorbFresh(box); }
        public java.util.List<Source> sourcesFor(String item) { return KnowledgeLoader.KNOWLEDGE.sourcesFor(item); }
        public void endJob() { EntityBody.this.endJob(); }
        public void fail(String why) { EntityBody.this.fail(why); }
        public void dbg(String line) { EntityBody.this.dbg(line); }
        public void event(String subsystem, String caller, String action, BlockPos at, String reason) { EntityBody.this.event(subsystem, caller, action, at, reason); }
        public BlockPos target() { return target; }
        public void target(BlockPos t) { target = t; }
        public int decrementScanCooldown() { return --scanCooldown; }
        public void scanCooldown(int value) { scanCooldown = value; }
        public BlockPos searchLegTarget() { return searchLegTarget; }
        public void skipUntil(BlockPos p, int until) { skipUntil.put(p, until); }
        public void resetJobTicks() { jobTicks = 0; }
        public BlockPos jobAnchor() { return jobAnchor; }
        public void clearEscaping() { escaping = false; }
        public int scanRadius() { return SCAN_RADIUS; }
        public double reachSq() { return REACH_SQ; }
        public Status searchStep(Source src, boolean dwellAtEndpoint) { return EntityBody.this.searchStep(src, dwellAtEndpoint); }
        public boolean approachDrop(String item, double radius) { return EntityBody.this.approachDrop(item, radius); }
        public boolean undergroundHere() { return EntityBody.this.undergroundHere(); }
        public boolean startEscape(String why) { return EntityBody.this.startEscape(why); }
        public void patient() { EntityBody.this.patient(); }
        public void fight(LivingEntity enemy) { survivor.fight(enemy); }
        public void gotoEntity(net.minecraft.world.entity.Entity e) { EntityBody.this.gotoEntity(e); }
        public boolean gotoWithinReach(BlockPos work) { return EntityBody.this.gotoWithinReach(work); }
        public void travelNav(BlockPos to) { EntityBody.this.travelNav(to); }
        public ServerPlayer fakePlayer() { return EntityBody.this.fakePlayer(); }
        public void useOn(BlockPos at, String item) { EntityBody.this.useOn(at, item); }
        public BlockPos findBlock(java.util.Set<Block> blocks) { return EntityBody.this.findBlock(blocks); }
        public BlockPos poiAt(dev.playertwo.core.work.Pois.Kind kind) { return EntityBody.this.poiAt(kind); }
        public void registerPoi(dev.playertwo.core.work.Pois.Kind kind, String name, BlockPos at, int radius, String detail) { EntityBody.this.registerPoi(kind, name, at, radius, detail); }
    }

    /** Farming owner reaches shared body state and helpers through this; the state stays where its other users are. */
    private final class FarmingAccess implements dev.playertwo.mc.category.farming.FarmingHost {
        public CompanionEntity me() { return me; }
        public ServerLevel level() { return EntityBody.this.level(); }
        public int scanRadius() { return SCAN_RADIUS; }
        public double reachSq() { return REACH_SQ; }
        public int inventoryFind(java.util.function.Predicate<ItemStack> want) { return me.inventory.find(want); }
        public ItemStack inventoryGet(int slot) { return me.inventory.getItem(slot); }
        public ItemStack inventoryStow(ItemStack stack) { return me.inventory.stow(stack); }
        public ItemStack inventoryRemoveItemType(net.minecraft.world.item.Item item, int count) { return me.inventory.removeItemType(item, count); }
        public Set<BlockPos> tree() { return tree; }
        public BlockPos chopping() { return chopping; }
        public BlockPos treeFoot() { return treeFoot; }
        public void treeFoot(BlockPos foot) { treeFoot = foot; }
        public String treeSpecies() { return treeSpecies; }
        public void treeSpecies(String species) { treeSpecies = species; }
        public BlockPos replantAt() { return replantAt; }
        public void replantAt(BlockPos at) { replantAt = at; }
        public String replantLog() { return replantLog; }
        public void replantLog(String log) { replantLog = log; }
        public int plantedTick() { return plantedTick; }
        public void plantedTick(int tick) { plantedTick = tick; }
        public int treeWaitStartTick() { return treeWaitStartTick; }
        public void treeWaitStartTick(int tick) { treeWaitStartTick = tick; }
        public int treeWaitCooldownUntil() { return treeWaitCooldownUntil; }
        public void treeWaitCooldownUntil(int tick) { treeWaitCooldownUntil = tick; }
        public int treeRetries() { return treeRetries; }
        public void treeRetries(int retries) { treeRetries = retries; }
        public int treeRetriesPostInc() { return treeRetries++; }
        public boolean treeModIdle() { return treeModIdle; }
        public void treeModIdle(boolean idle) { treeModIdle = idle; }
        public BlockPos veinAnchor() { return veinAnchor; }
        public Block veinBlock() { return veinBlock; }
        public BlockPos target() { return target; }
        public void target(BlockPos t) { target = t; }
        public BlockPos detour() { return detour; }
        public void detour(BlockPos d) { detour = d; }
        public double bestDist() { return bestDist; }
        public void bestDist(double dist) { bestDist = dist; }
        public int noProgress() { return noProgress; }
        public void noProgress(int n) { noProgress = n; }
        public Map<BlockPos, Integer> skipUntil() { return skipUntil; }
        public Deque<BlockPos> scaffold() { return scaffold; }
        public Set<Block> wanted() { return wanted; }
        public void pendingAbort(boolean pending) { pendingAbort = pending; }
        public int jobBaseline() { return jobBaseline; }
        public Set<BlockPos> grownTree(BlockPos from) { return EntityBody.this.grownTree(from); }
        public BlockPos footOfTree() { return EntityBody.this.footOfTree(); }
        public void absorbFresh(net.minecraft.world.phys.AABB box) { EntityBody.this.absorbFresh(box); }
        public void registerPoi(dev.playertwo.core.work.Pois.Kind kind, String name, BlockPos at, int radius, String detail) { EntityBody.this.registerPoi(kind, name, at, radius, detail); }
        public void event(String subsystem, String caller, String action, BlockPos at, String reason) { EntityBody.this.event(subsystem, caller, action, at, reason); }
        public void dbg(String line) { EntityBody.this.dbg(line); }
        public void say(String message) { EntityBody.this.say(message); }
        public ItemStack equipBestTool(BlockState state) { return EntityBody.this.equipBestTool(state); }
        public void cleanEmpty() { EntityBody.this.cleanEmpty(); }
        public boolean mayChange(BlockPos p) { return EntityBody.this.mayChange(p); }
        public ServerPlayer fakePlayer() { return EntityBody.this.fakePlayer(); }
        public Status tearDownScaffold() { return EntityBody.this.tearDownScaffold(); }
        public void resetMining(String caller, String reason) { EntityBody.this.resetMining(caller, reason); }
        public Status mineStep(Source src) { return EntityBody.this.mineStep(src); }
        public void patient() { EntityBody.this.patient(); }
        public void endJob() { EntityBody.this.endJob(); }
        public void fail(String why) { EntityBody.this.fail(why); }
        public int count(String item) { return EntityBody.this.count(item); }
        public void removeItems(String id, int n) { EntityBody.this.removeItems(id, n); }
        public boolean nearWater(BlockPos p) { return EntityBody.this.nearWater(p); }
        public boolean approachDrops() { return EntityBody.this.approachDrops(); }
        public boolean gotoWithinReach(BlockPos work) { return EntityBody.this.gotoWithinReach(work); }
        public boolean exposed(BlockPos p) { return EntityBody.this.exposed(p); }
        public boolean unsafe(BlockPos cell) { return EntityBody.this.unsafe(cell); }
        public boolean modLoaded(String id) { return Platform.modLoaded(id); }
        public boolean mayBreak(String blockId) { return PrefsStore.PREFS.mayBreak(blockId); }
        public int ageValue(BlockState s) { return KnowledgeLoader.ageValue(s); }
    }

    /** State management owner reaches shared body state and helpers through this. */
    private final class StateAccess implements dev.playertwo.mc.category.state.StateHost {
        public CompanionEntity me() { return me; }
        public ServerLevel level() { return EntityBody.this.level(); }
        public Survivor survivor() { return survivor; }
        public dev.playertwo.core.survival.Vitals survivorFeel() { return survivor.feel(); }
        public Status survivorReact(dev.playertwo.core.survival.Instinct.Reflex reflex) { return survivor.react(reflex); }
        public boolean highThreat(LivingEntity e) { return Survivor.traitsOf(e).highThreat(); }
        public boolean shelterMelee(LivingEntity e) { return Survivor.traitsOf(e).shelterMelee(); }
        public void gainXp(int points, String source) { me.gainXp(points, source); }
        public ItemStack stow(ItemStack stack) { return me.inventory.stow(stack); }
        public int experienceLevel() { return me.experience().level(); }
        public void dragonAbandon() { dragon.abandon(); }
        public int enchantLevelBlocker() { return enchanting().levelBlocker; }
        public boolean autoLoot() { return SettingsStore.SETTINGS.autoLoot; }
        public boolean prefsAllowed(String id) { return PrefsStore.PREFS.allowed(id); }
        public boolean budgetHeavy(ServerLevel level) { return Budget.heavy(level); }
        public boolean debugOn() { return DebugLog.on(); }
        public BlockPos nearestDrySpot() { return EntityBody.this.nearestDrySpot(); }
        public void diag(String why) { EntityBody.this.diag(why); }
        public void clearScaffold() { scaffold.clear(); }
        public boolean mineCell(BlockPos cell) { return EntityBody.this.mineCell(cell); }
        public boolean open(BlockPos p) { return EntityBody.this.open(p); }
        public int count(String item) { return EntityBody.this.count(item); }
        public boolean mayChange(BlockPos p) { return EntityBody.this.mayChange(p); }
        public void removeItems(String id, int n) { EntityBody.this.removeItems(id, n); }
        public void keepOrDrop(ItemStack stack) { EntityBody.this.keepOrDrop(stack); }
        public String scaffoldItem() { return EntityBody.this.scaffoldItem(); }
        public boolean placeScaffold(BlockPos pos, String id) { return EntityBody.this.placeScaffold(pos, id); }
        public void dbg(String line) { EntityBody.this.dbg(line); }
        public boolean usingHeldItem() { return EntityBody.this.usingHeldItem(); }
        public Status useHeldItemStep() { return EntityBody.this.useHeldItemStep(); }
        public String dimensionId() { return EntityBody.this.dimensionId(); }
        public boolean portalTravelling() { return EntityBody.this.portalTravelling(); }
        public void event(String subsystem, String caller, String action, BlockPos at, String reason) { EntityBody.this.event(subsystem, caller, action, at, reason); }
        public void releaseStation() { EntityBody.this.releaseStation(); }
        public String activity() { return EntityBody.this.activity(); }
        public void recordMovement(long tick, int x, int y, int z, String activity, String target, String nav) { movement.add(tick, x, y, z, activity, target, nav); }
        public void watchdog() { EntityBody.this.watchdog(); }
        public void diagnose() { EntityBody.this.diagnose(); }
        public String debugSnapshot() { return EntityBody.this.debugSnapshot(); }
        public void recordSnapshot(long tick, String snapshot) { snapshots.add(tick, snapshot); }
        public void pickUpItems() { EntityBody.this.pickUpItems(); }
        public void swim() { EntityBody.this.swim(); }
        public void scanSeen() { EntityBody.this.scanSeen(); }
        public boolean spoilCapped(String item) { return EntityBody.this.spoilCapped(item); }
        public boolean tossedForRoom(ItemEntity ie) { return EntityBody.this.tossedForRoom(ie); }
        public ItemStack tossSpoilFor(ItemStack rest) { return EntityBody.this.tossSpoilFor(rest); }
        public void markWork() { EntityBody.this.markWork(); }
        public Status navigate(String targetDim, BlockPos cell) { return EntityBody.this.navigate(targetDim, cell); }
        public void fight(LivingEntity enemy) { EntityBody.this.fight(enemy); }
        public void gotoEntity(net.minecraft.world.entity.Entity e) { EntityBody.this.gotoEntity(e); }
        public void fail(String why) { EntityBody.this.fail(why); }
        public int surfaceAround() { return EntityBody.this.surfaceAround(); }
        public boolean below(int depth) { return EntityBody.this.below(depth); }
        public boolean enclosedHere() { return EntityBody.this.enclosedHere(); }
        public boolean escapeCoolingDown() { return EntityBody.this.escapeCoolingDown(); }
        public boolean surfaceHere() { return EntityBody.this.surfaceHere(); }
        public boolean ascend() { return EntityBody.this.ascend(); }
        public int idleTicks() { return idleTicks; }
        public void setIdleTicks(int value) { idleTicks = value; }
        public int lastOwnerMove() { return lastOwnerMove; }
        public void setLastOwnerMove(int value) { lastOwnerMove = value; }
        public Vec3 lastOwnerPos() { return lastOwnerPos; }
        public void setLastOwnerPos(Vec3 value) { lastOwnerPos = value; }
        public String lastDimension() { return lastDimension; }
        public void setLastDimension(String value) { lastDimension = value; }
        public LivingEntity lastFought() { return lastFought; }
        public void setLastFought(LivingEntity value) { lastFought = value; }
        public BlockPos station() { return station; }
        public int lastStationTick() { return lastStationTick; }
        public BlockPos target() { return target; }
        public int seenCooldown() { return seenCooldown; }
        public int setSeenCooldown(int value) { seenCooldown = value; return seenCooldown; }
        public int attackCooldown() { return attackCooldown; }
        public void setAttackCooldown(int value) { attackCooldown = value; }
        public long inWallTicks() { return inWallTicks; }
        public void setInWallTicks(long value) { inWallTicks = value; }
        public void setSuffocationTick(int value) { suffocationTick = value; }
        public int absorbed() { return absorbed; }
        public void setAbsorbed(int value) { absorbed = value; }
        public BlockPos followFrom() { return followFrom; }
        public void setFollowFrom(BlockPos value) { followFrom = value; }
        public void setFollowStillSince(int value) { followStillSince = value; }
        public boolean escaping() { return escaping; }
        public void setEscaping(boolean value) { escaping = value; }
        public String portalTargetDim() { return portalTargetDim; }
    }

    private final class CraftingAccess implements dev.playertwo.mc.category.crafting.CraftingHost {
        @Override public ServerLevel level() { return EntityBody.this.level(); }
        @Override public ServerPlayer fakePlayer() { return EntityBody.this.fakePlayer(); }
        @Override public boolean mayChange(BlockPos p) { return EntityBody.this.mayChange(p); }

        @Override public BlockPos station() { return station; }
        @Override public void setStation(BlockPos p) { station = p; }
        @Override public void setLastStationTick(int tick) { lastStationTick = tick; }
        @Override public boolean approachActive() { return approachNodes != null; }
        @Override public void clearEscaping() { escaping = false; }
        @Override public boolean hasScaffold() { return !scaffold.isEmpty(); }
        @Override public int lastComponentFitted() { return lastComponentFitted; }
        @Override public void removePlacedStation(BlockPos at) { placer.removePlacedStation(at); }
        @Override public List<BlockPos> setupPlaced() { return setupPlaced; }
        @Override public boolean setupFailed() { return setupFailed; }
        @Override public boolean warnOnce(String key) { return warned.put(key, true) == null; }
        @Override public int skipUntilSize() { return skipUntil.size(); }

        @Override public void gainXp(int points, String source) { me.gainXp(points, source); }
        @Override public int invSize() { return me.inventory.getContainerSize(); }
        @Override public ItemStack invGet(int slot) { return me.inventory.getItem(slot); }
        @Override public void invStow(ItemStack stack) { me.inventory.stow(stack); }
        @Override public ItemStack invTakePacked(java.util.function.Predicate<ItemStack> pred, int max) { return me.inventory.takePacked(pred, max); }
        @Override public int invFind(java.util.function.Predicate<ItemStack> pred) { return me.inventory.find(pred); }
        @Override public void logDebug(String fmt, Object... args) { KnowledgeLoader.LOG.debug(fmt, args); }
        @Override public void logInfo(String fmt, Object... args) { KnowledgeLoader.LOG.info(fmt, args); }
        @Override public dev.playertwo.core.adapter.AdapterRegistry adapters() { return KnowledgeLoader.ADAPTERS; }
        @Override public boolean isChemical(String recipeType, String itemId) { return KnowledgeLoader.isChemical(recipeType, itemId); }
        @Override public void polymorphChoose(BlockEntity be, String recipeId) { PolymorphSupport.choose(be, recipeId); }
        @Override public boolean prefAllowed(String itemId) { return PrefsStore.PREFS.allowed(itemId); }

        @Override public int platformInsert(ServerLevel l, BlockPos pos, ItemStack stack) { return Platform.insert(l, pos, stack); }
        @Override public int platformInsertThrough(ServerLevel l, BlockPos pos, ItemStack stack, net.minecraft.core.Direction side) { return Platform.insertThrough(l, pos, stack, side); }
        @Override public ItemStack platformExtract(ServerLevel l, BlockPos pos, Item item, int max) { return Platform.extract(l, pos, item, max); }
        @Override public ItemStack platformExtractMatching(ServerLevel l, BlockPos pos, ItemStack template, int max) { return Platform.extractMatching(l, pos, template, max); }
        @Override public List<ItemStack> platformContents(ServerLevel l, BlockPos pos) { return Platform.contents(l, pos); }
        @Override public java.util.LinkedHashMap<String, Integer> platformTankContents(ServerLevel l, BlockPos pos) { return Platform.tankContents(l, pos); }
        @Override public ItemStack platformFill(ServerLevel l, BlockPos pos, ItemStack one, boolean simulate) { return Platform.fill(l, pos, one, simulate); }
        @Override public Set<String> platformFluids(ServerLevel l, BlockPos pos) { return Platform.fluids(l, pos); }
        @Override public ItemStack platformPour(ServerLevel l, BlockPos pos, ItemStack one) { return Platform.pour(l, pos, one); }

        @Override public boolean smelteryHasBehind(BlockPos faucet) { return smeltery().behind(faucet) != null; }
        @Override public boolean smelteryHasBeside(BlockPos faucet, Set<String> blocks) { return smeltery().beside(faucet, blocks) != null; }
        @Override public Status smelteryMeltInMelter(BlockPos faucet, String recipeId, dev.playertwo.core.adapter.AdapterRegistry.Pour pour) { return smeltery().meltInMelter(faucet, recipeId, pour); }
        @Override public Status smelteryAlloyInAlloyer(BlockPos faucet, String recipeId, dev.playertwo.core.adapter.AdapterRegistry.Pour pour) { return smeltery().alloyInAlloyer(faucet, recipeId, pour); }
        @Override public Status smelteryMelt(BlockPos faucet, String recipeId, dev.playertwo.core.adapter.AdapterRegistry.Pour pour) { return smeltery().melt(faucet, recipeId, pour); }
        @Override public Status smelteryRefuel() { return smeltery().refuel(); }

        @Override public void say(String message) { EntityBody.this.say(message); }
        @Override public void fail(String why) { EntityBody.this.fail(why); }
        @Override public void dbg(String line) { EntityBody.this.dbg(line); }
        @Override public void event(String subsystem, String caller, String action, BlockPos at, String reason) { EntityBody.this.event(subsystem, caller, action, at, reason); }
        @Override public void dumpBeFields(String label, BlockPos cell) { EntityBody.this.dumpBeFields(label, cell); }
        @Override public void logCharge(RecipeSupport sup, dev.playertwo.core.adapter.AdapterRegistry.Setup setup) { EntityBody.this.logCharge(sup, setup); }

        @Override public int count(String item) { return EntityBody.this.count(item); }
        @Override public Map<String, Integer> inventory() { return EntityBody.this.inventory(); }
        @Override public void keepOrDrop(ItemStack stack) { EntityBody.this.keepOrDrop(stack); }

        @Override public boolean visible(BlockPos p) { return EntityBody.this.visible(p); }
        @Override public BlockPos nearbyBlock(String id, int r) { return EntityBody.this.nearbyBlock(id, r); }
        @Override public String qualifiedId(ItemStack s) { return EntityBody.this.qualifiedId(s); }

        @Override public BlockPos findStation(Block block) { return EntityBody.this.findStation(block); }

        @Override public void followApproach(BlockPos work) { EntityBody.this.followApproach(work); }
        @Override public boolean gotoWithinReach(BlockPos work) { return EntityBody.this.gotoWithinReach(work); }
        @Override public boolean skipBlocked(BlockPos p) { return EntityBody.this.skipBlocked(p); }
        @Override public void travelNav(BlockPos to) { EntityBody.this.travelNav(to); }

        @Override public boolean ensureSetup(Recipe r, RecipeSupport sup, boolean builtHere) { return EntityBody.this.ensureSetup(r, sup, builtHere); }
        @Override public boolean installInto(BlockPos target, List<List<String>> groups, String label,
                                             boolean builtHere, boolean trackOnStation, List<String> evict, boolean required) {
            return EntityBody.this.installInto(target, groups, label, builtHere, trackOnStation, evict, required);
        }
        @Override public boolean makeRoom() { return EntityBody.this.makeRoom(); }
        @Override public BlockPos placeBeside(BlockPos target, String itemId) { return EntityBody.this.placeBeside(target, itemId); }
        @Override public BlockPos placeStation(Block block, String itemId) { return EntityBody.this.placeStation(block, itemId); }
        @Override public BlockPos placeStationWithSetup(Block block, String itemId, Recipe r, RecipeSupport sup,
                                                        dev.playertwo.core.adapter.AdapterRegistry.Setup declared) {
            return EntityBody.this.placeStationWithSetup(block, itemId, r, sup, declared);
        }
        @Override public void releaseStation() { EntityBody.this.releaseStation(); }
        @Override public BlockPos setupCell(BlockPos stationPos, dev.playertwo.core.adapter.AdapterRegistry.Cell cell) { return EntityBody.this.setupCell(stationPos, cell); }
        @Override public Status tearDownScaffold() { return EntityBody.this.tearDownScaffold(); }

        @Override public dev.playertwo.core.adapter.AdapterRegistry.Setup activeSetup(Recipe r) { return EntityBody.this.activeSetup(r); }
        @Override public void patient() { EntityBody.this.patient(); }
        @Override public boolean stuckAbort() { return EntityBody.this.stuckAbort(); }

        @Override public void absorbFresh(net.minecraft.world.phys.AABB box) { EntityBody.this.absorbFresh(box); }

        @Override public void useOn(BlockPos at, String item) { EntityBody.this.useOn(at, item); }
        @Override public void useOn(BlockPos at, String item, net.minecraft.core.Direction face) { EntityBody.this.useOn(at, item, face); }

        @Override public ItemStack alchemyOrb() { return EntityBody.this.alchemyOrb(); }
        @Override public String fittedLens(BlockPos cell) { return EntityBody.this.fittedLens(cell); }
        @Override public int orbTier(String id) { return EntityBody.this.orbTier(id); }
        @Override public boolean putIntoComponent(BlockPos cell, String fieldName, ItemStack stack) { return EntityBody.this.putIntoComponent(cell, fieldName, stack); }
        @Override public void setField(Object be, String name, Object value) throws ReflectiveOperationException { EntityBody.this.setField(be, name, value); }
    }


    private final class InteractionAccess implements dev.playertwo.mc.category.interaction.InteractionHost {
        @Override public CompanionEntity me() { return me; }
        @Override public ServerLevel level() { return EntityBody.this.level(); }
        @Override public ServerPlayer fakePlayer() { return EntityBody.this.fakePlayer(); }
        @Override public boolean mayChange(BlockPos p) { return EntityBody.this.mayChange(p); }
        @Override public void markWork() { EntityBody.this.markWork(); }

        @Override public void say(String text) { EntityBody.this.say(text); }
        @Override public void fail(String why) { EntityBody.this.fail(why); }
        @Override public void dbg(String msg) { EntityBody.this.dbg(msg); }
        @Override public void event(String category, String action, String outcome, BlockPos at, String detail) {
            EntityBody.this.event(category, action, outcome, at, detail);
        }
        @Override public void dumpBeFields(String label, BlockPos cell) { EntityBody.this.dumpBeFields(label, cell); }
        @Override public String altarDiag(BlockPos altar) { return EntityBody.this.altarDiag(altar); }
        @Override public String idOf(ItemStack s) { return EntityBody.idOf(s); }
        @Override public Item itemOf(String id) { return EntityBody.this.itemOf(id); }
        @Override public boolean cellHolds(BlockPos cell, String block, String... items) {
            return EntityBody.this.cellHolds(cell, block, items);
        }
        @Override public boolean cellHoldsAny(BlockPos cell, String block, java.util.function.Predicate<String> want) {
            return EntityBody.this.cellHoldsAny(cell, block, want);
        }
        @Override public BlockPos nearestBlock(String id) { return EntityBody.this.nearestBlock(id); }
        @Override public BlockPos findStation(Block block) { return EntityBody.this.findStation(block); }

        @Override public int count(String item) { return EntityBody.this.count(item); }
        @Override public void removeItems(String id, int n) { EntityBody.this.removeItems(id, n); }
        @Override public void giveItem(String id, int n) { EntityBody.this.giveItem(id, n); }
        @Override public void keepOrDrop(ItemStack stack) { EntityBody.this.keepOrDrop(stack); }
        @Override public void cleanEmpty() { EntityBody.this.cleanEmpty(); }
        @Override public ItemStack takeCarried(java.util.function.Predicate<ItemStack> want) {
            return EntityBody.this.takeCarried(want);
        }
        @Override public List<ItemStack> takeStacks(String id, int n) { return EntityBody.this.takeStacks(id, n); }
        @Override public int inventorySize() { return me.inventory.getContainerSize(); }
        @Override public ItemStack inventoryItem(int slot) { return me.inventory.getItem(slot); }
        @Override public int findInventorySlot(java.util.function.Predicate<ItemStack> want) { return me.inventory.find(want); }
        @Override public List<Recipe> recipesFor(String item) { return KnowledgeLoader.KNOWLEDGE.recipesFor(item); }
        @Override public int installTier(String id) { return KnowledgeLoader.ADAPTERS.installTier(id); }

        @Override public boolean moveToApproach() { return EntityBody.this.moveToApproach(); }
        @Override public void travelNav(BlockPos to) { EntityBody.this.travelNav(to); }
        @Override public boolean gotoWithinReach(BlockPos work) { return EntityBody.this.gotoWithinReach(work); }
        @Override public boolean walkTo(BlockPos p) { return EntityBody.this.walkTo(p); }
        @Override public void useOn(BlockPos at, String item) { EntityBody.this.useOn(at, item); }
        @Override public boolean installInto(BlockPos target, List<List<String>> groups, String label,
                boolean builtHere, boolean trackOnStation, List<String> evict, boolean required) {
            return EntityBody.this.installInto(target, groups, label, builtHere, trackOnStation, evict, required);
        }
        @Override public int sourceAt(BlockPos p) { return EntityBody.this.sourceAt(p); }
        @Override public List<BlockPos> stationParts() { return EntityBody.this.stationParts(); }
        @Override public boolean hasFood() { return survivor.hasFood(); }
        @Override public void eatIfHurt() { survivor.eatIfHurt(); }
        @Override public void setRespawnBed(ServerLevel level, BlockPos bed) { me.setRespawnBed(level, bed); }

        @Override public Status smeltery(boolean empty) {
            return empty ? EntityBody.this.smeltery().empty() : EntityBody.this.smeltery().report();
        }
        @Override public Status enchant(String item, String enchantment) { return enchanting().enchant(item, enchantment); }
        @Override public Status anvil(String item, boolean combine) { return enchanting().anvil(item, combine); }
        @Override public Status grindstone(String item) { return enchanting().grindstone(item); }
        @Override public List<Body.Need> interactionNeeds(String name, String item) {
            return enchanting().interactionNeeds(name, item);
        }

        @Override public List<ItemStack> platformContents(BlockPos pos) { return Platform.contents(EntityBody.this.level(), pos); }
        @Override public int platformInsert(BlockPos pos, ItemStack stack) { return Platform.insert(EntityBody.this.level(), pos, stack); }
        @Override public ItemStack platformExtract(BlockPos pos, Item item, int max) {
            return Platform.extract(EntityBody.this.level(), pos, item, max);
        }
        @Override public boolean platformFitPattern(BlockPos pos, ItemStack pattern) {
            return Platform.fitPattern(EntityBody.this.level(), pos, pattern);
        }
        @Override public List<ItemStack> platformPatterns(BlockPos pos) { return Platform.patterns(EntityBody.this.level(), pos); }
        @Override public ItemStack platformEncodeCraftingPattern(String item) {
            return Platform.encodeCraftingPattern(EntityBody.this.level(), item);
        }
        @Override public ItemStack platformEncodeProcessingPattern(List<ItemStack> inputs, ItemStack output) {
            return Platform.encodeProcessingPattern(inputs, output);
        }
        @Override public LinkedHashMap<String, Integer> platformTankContents(BlockPos pos) {
            return Platform.tankContents(EntityBody.this.level(), pos);
        }
        @Override public ItemStack platformPour(BlockPos pos, ItemStack one) { return Platform.pour(EntityBody.this.level(), pos, one); }

        @Override public double reachSq() { return REACH_SQ; }
        @Override public BlockPos portalEntry() { return portalEntry; }
        @Override public BlockPos portalIgnite() { return portalIgnite; }
        @Override public int portalAttempts() { return portalAttempts; }
        @Override public int incrementPortalAttempts() { return ++portalAttempts; }
        @Override public Status portalFailed(String why) { return EntityBody.this.portalFailed(why); }

        @Override public BlockPos buildAnchor() { return buildAnchor; }
        @Override public String buildAnchorKey() { return buildAnchorKey; }
        @Override public int lastComponentFitted() { return lastComponentFitted; }
        @Override public void setLastComponentFitted(int fitted) { lastComponentFitted = fitted; }
        @Override public String dropFedFor() { return dropFedFor; }
        @Override public void setDropFedFor(String key) { dropFedFor = key; }
        @Override public int incrementSparkAttempts() { return ++sparkAttempts; }
        @Override public void resetNearbyUntil() { finder.invalidateNearby(); }
    }

    private final class PlacingAccess implements dev.playertwo.mc.category.placing.PlacingHost {
        @Override public String jobKey() { return jobKey; }
        @Override public BlockPos station() { return station; }
        @Override public void station(BlockPos pos) { station = pos; }
        @Override public net.minecraft.core.Direction pdir() { return pdir; }
        @Override public void pdir(net.minecraft.core.Direction dir) { pdir = dir; }
        @Override public Deque<BlockPos> scaffold() { return scaffold; }
        @Override public Set<BlockPos> transitScaffold() { return transitScaffold; }
        @Override public void scaffoldJob(String job) { scaffoldJob = job; }
        @Override public BlockPos buildAnchor() { return buildAnchor; }
        @Override public void buildAnchor(BlockPos pos) { buildAnchor = pos; }
        @Override public String buildAnchorKey() { return buildAnchorKey; }
        @Override public void buildAnchorKey(String key) { buildAnchorKey = key; }
        @Override public String dropFedFor() { return dropFedFor; }
        @Override public void sparkAttempts(int count) { sparkAttempts = count; }
        @Override public List<BlockPos> setupPlaced() { return setupPlaced; }
        @Override public void setupFailed(boolean failed) { setupFailed = failed; }
        @Override public dev.playertwo.core.adapter.AdapterRegistry.Setup chosenSetup() { return chosenSetup; }
        @Override public void chosenSetup(dev.playertwo.core.adapter.AdapterRegistry.Setup setup) { chosenSetup = setup; }
        @Override public void chargeSeen(long value) { chargeSeen = value; }
        @Override public void chargeSeenAt(int tick) { chargeSeenAt = tick; }
        @Override public void nearbyUntil(int tick) { if (tick == 0) finder.invalidateNearby(); }
        @Override public Map<BlockPos, Integer> skipUntil() { return skipUntil; }
        @Override public boolean below(int depth) { return EntityBody.this.below(depth); }
        @Override public List<int[]> approachNodes() { return approachNodes; }
        @Override public BlockPos approachTarget() { return approachTarget; }
        @Override public boolean restocking() { return restocking; }

        @Override public ServerPlayer fakePlayer() { return EntityBody.this.fakePlayer(); }
        @Override public boolean mayChange(BlockPos pos) { return EntityBody.this.mayChange(pos); }
        @Override public boolean mayBreak(String blockId) { return PrefsStore.PREFS.mayBreak(blockId); }
        @Override public boolean isStorage(BlockPos pos) { return Containers.isStorage(level(), pos); }
        @Override public void observeStorage(BlockPos pos) { Containers.observe(level(), pos, me.ownerId()); }
        @Override public Map<String, Integer> storageCounts(BlockPos pos) { return Containers.counts(level(), pos); }
        @Override public void unloadAt(BlockPos chest) { logistics.unloadAt(chest); }
        @Override public Status unload() { return logistics.unload(); }
        @Override public Map<String, Integer> tankContents(BlockPos pos) { return Platform.tankContents(level(), pos); }
        @Override public List<ItemStack> blockContents(BlockPos pos) { return Platform.contents(level(), pos); }
        @Override public ItemStack extractFrom(BlockPos pos, Item item, int count) { return Platform.extract(level(), pos, item, count); }
        @Override public int insertInto(BlockPos pos, ItemStack stack) { return Platform.insert(level(), pos, stack); }
        @Override public int insertThrough(BlockPos pos, ItemStack stack, net.minecraft.core.Direction side) { return Platform.insertThrough(level(), pos, stack, side); }
        @Override public dev.playertwo.core.adapter.AdapterRegistry.Setup adapterSetup(String recipeType) { return KnowledgeLoader.ADAPTERS.setup(recipeType); }
        @Override public void logBuiltWithSetup(String stationName, BlockPos at) { KnowledgeLoader.LOG.debug("built {} with setup at {}", stationName, at); }

        @Override public boolean cellHolds(BlockPos cell, String block, String... items) { return EntityBody.this.cellHolds(cell, block, items); }
        @Override public boolean cellHoldsAny(BlockPos cell, String block, java.util.function.Predicate<String> want) { return EntityBody.this.cellHoldsAny(cell, block, want); }
        @Override public boolean removable(BlockPos pos) { return EntityBody.this.removable(pos); }
        @Override public String dimensionId() { return EntityBody.this.dimensionId(); }
        @Override public BlockPos findStation(Block block) { return EntityBody.this.findStation(block); }

        @Override public boolean solid(BlockPos pos) { return EntityBody.this.solid(pos); }
        @Override public boolean open(BlockPos pos) { return EntityBody.this.open(pos); }
        @Override public boolean skipBlocked(BlockPos pos) { return EntityBody.this.skipBlocked(pos); }
        @Override public boolean ascend() { return EntityBody.this.ascend(); }
        @Override public boolean gotoWithinReach(BlockPos work) { return EntityBody.this.gotoWithinReach(work); }
        @Override public BlockPos nearestDrySpot() { return EntityBody.this.nearestDrySpot(); }
        @Override public void travel(BlockPos to) { EntityBody.this.travel(to); }
        @Override public void travelNav(BlockPos to) { EntityBody.this.travelNav(to); }
        @Override public boolean walkTo(BlockPos pos) { return EntityBody.this.walkTo(pos); }
        @Override public void startApproach(BlockPos work, boolean allowPlacement) { EntityBody.this.startApproach(work, allowPlacement); }
        @Override public void clearApproach(String reason) { EntityBody.this.clearApproach(reason); }
        @Override public void completeApproach() { EntityBody.this.completeApproach(); }
        @Override public void markWork() { EntityBody.this.markWork(); }
        @Override public void noteProgress() { EntityBody.this.noteProgress(); }
        @Override public boolean stuckAbort() { return EntityBody.this.stuckAbort(); }
        @Override public dev.playertwo.core.adapter.AdapterRegistry.Setup chooseVariant(dev.playertwo.core.adapter.AdapterRegistry.Setup declared, BlockPos at) { return EntityBody.this.chooseVariant(declared, at); }

        @Override public boolean mineCell(BlockPos cell) { return EntityBody.this.mineCell(cell); }
        @Override public boolean unsafe(BlockPos cell) { return EntityBody.this.unsafe(cell); }
        @Override public void absorbFresh(net.minecraft.world.phys.AABB box) { EntityBody.this.absorbFresh(box); }

        @Override public int count(String item) { return EntityBody.this.count(item); }
        @Override public Map<String, Integer> inventory() { return EntityBody.this.inventory(); }
        @Override public ItemStack equipBestTool(BlockState state) { return EntityBody.this.equipBestTool(state); }
        @Override public void giveItem(String id, int n) { EntityBody.this.giveItem(id, n); }
        @Override public void keepOrDrop(ItemStack stack) { EntityBody.this.keepOrDrop(stack); }
        @Override public void removeItems(String id, int n) { EntityBody.this.removeItems(id, n); }
        @Override public List<ItemStack> takeStacks(String id, int n) { return EntityBody.this.takeStacks(id, n); }
        @Override public boolean restock() { return EntityBody.this.restock(); }
        @Override public String scaffoldItem() { return EntityBody.this.scaffoldItem(); }
        @Override public Map<Integer, Integer> surplus() { return EntityBody.this.surplus(); }
        @Override public boolean pour(String bucket, int count) { return EntityBody.this.pour(bucket, count); }
        @Override public void useOn(BlockPos at, String item, net.minecraft.core.Direction face) { EntityBody.this.useOn(at, item, face); }
        @Override public void useOn(BlockPos at, String item, net.minecraft.core.Direction face, boolean shift) { EntityBody.this.useOn(at, item, face, shift); }

        @Override public void configurePipe(BlockPos cell) { EntityBody.this.configurePipe(cell); }
        @Override public void enableIfFacing(BlockPos cell) { EntityBody.this.enableIfFacing(cell); }
        @Override public boolean fitAlloyerHeat(Goal.Build build) { return EntityBody.this.fitAlloyerHeat(build); }
        @Override public boolean fitGeneratorExtras(Goal.Build build) { return EntityBody.this.fitGeneratorExtras(build); }
        @Override public boolean fitIndustrialForegoing(Goal.Build build) { return EntityBody.this.fitIndustrialForegoing(build); }
        @Override public void fitPatterns(Goal.Build build) { EntityBody.this.fitPatterns(build); }
        @Override public boolean fitSeparatorWater(Goal.Build build) { return EntityBody.this.fitSeparatorWater(build); }
        @Override public Status fitSparks(Goal.Build build) { return EntityBody.this.fitSparks(build); }
        @Override public void fitStorageCell(Goal.Build build) { EntityBody.this.fitStorageCell(build); }
        @Override public void linkSourceRelay(Goal.Build build) { EntityBody.this.linkSourceRelay(build); }
        @Override public int orbTier(String id) { return EntityBody.this.orbTier(id); }
        @Override public String relativeSide(String facing, dev.playertwo.core.machine.MachineConnections.Side side) { return EntityBody.this.relativeSide(facing, side); }
        @Override public boolean sparkOver(BlockPos cell) { return EntityBody.this.sparkOver(cell); }
    }

    /** Navigation owner reads/writes shared body state and cross-owner helpers through this. */
    private final class NavigationAccess implements dev.playertwo.mc.category.navigation.NavigationHost {
        public void keepHere() { AreaKeeper.keepHere(me); }
        public void keepDestination(String dimension, BlockPos at) { AreaKeeper.keepDestination(level().getServer(), dimension, at); }
        public boolean mayBreak(String blockId) { return PrefsStore.PREFS.mayBreak(blockId); }
        public boolean teleportEnabled() { return SettingsStore.SETTINGS.teleport; }
        public Optional<dev.playertwo.core.work.Spot> orderPlace(String place) { return WorldData.get(level().getServer()).orders(me.ownerId()).place(place); }
        public int companionNumber() { return me.number(); }
        public int companionNumberIn(String name) { return CompanionEntity.numberIn(name); }
        public void setSprintWanted(boolean wanted) { me.setSprintWanted(wanted); }
        public boolean canUsePortal() { return Compat.canUsePortal(me); }
        public BlockPos createExitPortal(ServerLevel dest, BlockPos guess, net.minecraft.core.Direction.Axis axis) { return Compat.createExitPortal(dest, guess, axis); }
        public boolean changeDimension(ServerLevel dest, BlockPos guess) { return Compat.changeDimension(me, dest, guess); }

        public void absorbFresh(net.minecraft.world.phys.AABB box) { EntityBody.this.absorbFresh(box); }
        public void clearApproach(String reason) { EntityBody.this.clearApproach(reason); }
        public boolean clearFalling(BlockPos dest) { return EntityBody.this.clearFalling(dest); }
        public void clearProblem() { EntityBody.this.clearProblem(); }
        public boolean commitPath(BlockPos dest, BlockPos work, List<int[]> nodes, int placements, boolean partial, String reason) { return EntityBody.this.commitPath(dest, work, nodes, placements, partial, reason); }
        public void completeApproach() { EntityBody.this.completeApproach(); }
        public void dbg(String line) { EntityBody.this.dbg(line); }
        public BlockPos destinationGuess(BlockPos from) { return EntityBody.this.destinationGuess(from); }
        public Dig digCells(List<BlockPos> cells, BlockPos dest) {
            return switch (EntityBody.this.digCells(cells, dest)) {
                case DONE -> Dig.DONE;
                case WORKING -> Dig.WORKING;
                case BLOCKED -> Dig.BLOCKED;
            };
        }
        public boolean enclosedHere() { return EntityBody.this.enclosedHere(); }
        public void endJob() { EntityBody.this.endJob(); }
        public void event(String subsystem, String caller, String action, BlockPos at, float miningBefore, float miningAfter, String reason) { EntityBody.this.event(subsystem, caller, action, at, miningBefore, miningAfter, reason); }
        public void event(String subsystem, String caller, String action, BlockPos at, String reason) { EntityBody.this.event(subsystem, caller, action, at, reason); }
        public void fail(String why) { EntityBody.this.fail(why); }
        public BlockPos fallingAbove(BlockPos from) { return EntityBody.this.fallingAbove(from); }
        public boolean fallingColumnAbove(BlockPos dest) { return EntityBody.this.fallingColumnAbove(dest); }
        public Status finishTree() { return EntityBody.this.finishTree(); }
        public int groundUnder(BlockPos p) { return EntityBody.this.groundUnder(p); }
        public void holdPosition() { EntityBody.this.holdPosition(); }
        public Status ignitePortal() { return EntityBody.this.ignitePortal(); }
        public boolean isPortalBlock(BlockPos p) { return EntityBody.this.isPortalBlock(p); }
        public boolean isPortalBlockIn(ServerLevel level, BlockPos p) { return EntityBody.this.isPortalBlockIn(level, p); }
        public boolean lavaUnsafe(BlockPos cell) { return EntityBody.this.lavaUnsafe(cell); }
        public void markWork() { EntityBody.this.markWork(); }
        public boolean mayChange(BlockPos p) { return EntityBody.this.mayChange(p); }
        public boolean mineCell(BlockPos cell) { return EntityBody.this.mineCell(cell); }
        public Status mineStep(Source src) { return EntityBody.this.mineStep(src); }
        public BlockPos nextOfVein() { return EntityBody.this.nextOfVein(); }
        public void noteProgress() { EntityBody.this.noteProgress(); }
        public void noteStairBlocked(BlockPos p, net.minecraft.core.Direction dir, List<BlockPos> cells, BlockPos dest) { EntityBody.this.noteStairBlocked(p, dir, cells, dest); }
        public void patient() { EntityBody.this.patient(); }
        public boolean placeScaffold(BlockPos pos, String id) { return EntityBody.this.placeScaffold(pos, id); }
        public String planKey(List<int[]> nodes) { return EntityBody.planKey(nodes); }
        public void planksFromLogs() { EntityBody.this.planksFromLogs(); }
        public BlockPos poiAt(dev.playertwo.core.work.Pois.Kind kind) { return EntityBody.this.poiAt(kind); }
        public net.minecraft.core.Direction.Axis portalAxis(BlockPos entry) { return EntityBody.this.portalAxis(entry); }
        public boolean replantTree() { return EntityBody.this.replantTree(); }
        public void resetMining(String caller, String reason) { EntityBody.this.resetMining(caller, reason); }
        public void say(String message) { EntityBody.this.say(message); }
        public int scaffoldCount() { return EntityBody.this.scaffoldCount(); }
        public String scaffoldItem() { return EntityBody.this.scaffoldItem(); }
        public String scanPortal(boolean netherRoute) { return EntityBody.this.scanPortal(netherRoute); }
        public String shortDim(String dim) { return EntityBody.shortDim(dim); }
        public void skipApproach(BlockPos work, String why) { EntityBody.this.skipApproach(work, why); }
        public void startApproach(BlockPos work, boolean allowPlacement) { EntityBody.this.startApproach(work, allowPlacement); }
        public boolean stuckAbort() { return EntityBody.this.stuckAbort(); }
        public int surfaceAround() { return EntityBody.this.surfaceAround(); }
        public boolean surfaceHere() { return EntityBody.this.surfaceHere(); }
        public Status tearDownScaffold() { return EntityBody.this.tearDownScaffold(); }
        public void torchIfDark(BlockPos p) { EntityBody.this.torchIfDark(p); }
        public boolean unsafe(BlockPos cell) { return EntityBody.this.unsafe(cell); }
        public boolean wanderLocal() { return EntityBody.this.wanderLocal(); }

        public void incApproachIndex() { approachIndex++; }
        public void addApproachPlacements(int delta) { approachPlacements += delta; }
        public int incApproachReplans() { return ++approachReplans; }
        public int incPillarFails() { return ++pillarFails; }
        public void incProspectAdvances() { prospectAdvances++; }
        public void incProspectBlocked() { prospectBlocked++; }
        public void incProspectK() { prospectK++; }
        public int postIncTidyTicks() { return tidyTicks++; }

        public boolean approachBackingUp() { return approachBackingUp; }
        public void approachBackingUp(boolean value) { approachBackingUp = value; }
        public double approachBestDist() { return approachBestDist; }
        public void approachBestDist(double value) { approachBestDist = value; }
        public int approachBestTick() { return approachBestTick; }
        public void approachBestTick(int value) { approachBestTick = value; }
        public int approachIndex() { return approachIndex; }
        public void approachIndex(int value) { approachIndex = value; }
        public List<int[]> approachNodes() { return approachNodes; }
        public boolean approachPartial() { return approachPartial; }
        public void approachPartial(boolean value) { approachPartial = value; }
        public Map<BlockPos, String> approachPlaced() { return approachPlaced; }
        public int approachPlacements() { return approachPlacements; }
        public void approachPlacements(int value) { approachPlacements = value; }
        public boolean approachPreemptive() { return approachPreemptive; }
        public void approachPreemptive(boolean value) { approachPreemptive = value; }
        public int approachReplans() { return approachReplans; }
        public void approachReplans(int value) { approachReplans = value; }
        public boolean approachRestockTried() { return approachRestockTried; }
        public void approachRestockTried(boolean value) { approachRestockTried = value; }
        public int approachStepSince() { return approachStepSince; }
        public void approachStepSince(int value) { approachStepSince = value; }
        public BlockPos approachTarget() { return approachTarget; }
        public void approachTarget(BlockPos value) { approachTarget = value; }
        public BlockPos approachWork() { return approachWork; }
        public double bestDist() { return bestDist; }
        public void bestDist(double value) { bestDist = value; }
        public dev.playertwo.core.nav.PathCommitment commitment() { return commitment; }
        public BlockPos detour() { return detour; }
        public void detour(BlockPos value) { detour = value; }
        public boolean digBlockedOverhead() { return digBlockedOverhead; }
        public boolean escaping() { return escaping; }
        public void escaping(boolean value) { escaping = value; }
        public String lastBlockedReason() { return lastBlockedReason; }
        public float mining() { return mining; }
        public BlockPos miningAt() { return miningAt; }
        public int navPlanFailedUntil() { return navPlanFailedUntil; }
        public void navPlanFailedUntil(int value) { navPlanFailedUntil = value; }
        public BlockPos navPlanTarget() { return navPlanTarget; }
        public void navPlanTarget(BlockPos value) { navPlanTarget = value; }
        public BlockPos navSkipTarget() { return navSkipTarget; }
        public void navSkipTarget(BlockPos value) { navSkipTarget = value; }
        public int navSkipUntil() { return navSkipUntil; }
        public void navSkipUntil(int value) { navSkipUntil = value; }
        public int noProgress() { return noProgress; }
        public void noProgress(int value) { noProgress = value; }
        public net.minecraft.core.Direction pdir() { return pdir; }
        public void pdir(net.minecraft.core.Direction value) { pdir = value; }
        public boolean pendingAbort() { return pendingAbort; }
        public void pendingAbort(boolean value) { pendingAbort = value; }
        public BlockPos pillarBase() { return pillarBase; }
        public void pillarBase(BlockPos value) { pillarBase = value; }
        public int pillarFails() { return pillarFails; }
        public void pillarFails(int value) { pillarFails = value; }
        public int pillarSince() { return pillarSince; }
        public void pillarSince(int value) { pillarSince = value; }
        public BlockPos portalApproach() { return portalApproach; }
        public void portalApproach(BlockPos value) { portalApproach = value; }
        public int portalAttempts() { return portalAttempts; }
        public void portalAttempts(int value) { portalAttempts = value; }
        public int portalCooldownSeen() { return portalCooldownSeen; }
        public void portalCooldownSeen(int value) { portalCooldownSeen = value; }
        public BlockPos portalEntry() { return portalEntry; }
        public void portalEntry(BlockPos value) { portalEntry = value; }
        public BlockPos portalIgnite() { return portalIgnite; }
        public void portalIgnite(BlockPos value) { portalIgnite = value; }
        public int portalRetryAt() { return portalRetryAt; }
        public void portalRetryAt(int value) { portalRetryAt = value; }
        public int portalScanAt() { return portalScanAt; }
        public void portalScanAt(int value) { portalScanAt = value; }
        public int portalStartedAt() { return portalStartedAt; }
        public void portalStartedAt(int value) { portalStartedAt = value; }
        public String portalTargetDim() { return portalTargetDim; }
        public void portalTargetDim(String value) { portalTargetDim = value; }
        public int prospectAdvances() { return prospectAdvances; }
        public void prospectAdvances(int value) { prospectAdvances = value; }
        public int prospectBlocked() { return prospectBlocked; }
        public void prospectBlocked(int value) { prospectBlocked = value; }
        public BlockPos prospectCursor() { return prospectCursor; }
        public void prospectCursor(BlockPos value) { prospectCursor = value; }
        public int prospectCyc() { return prospectCyc; }
        public void prospectCyc(int value) { prospectCyc = value; }
        public int prospectK() { return prospectK; }
        public void prospectK(int value) { prospectK = value; }
        public int restockBlockedUntil() { return restockBlockedUntil; }
        public int restockWant() { return restockWant; }
        public void restockWant(int value) { restockWant = value; }
        public boolean restocking() { return restocking; }
        public void restocking(boolean value) { restocking = value; }
        public Deque<BlockPos> scaffold() { return scaffold; }
        public String scaffoldJob() { return scaffoldJob; }
        public void scaffoldJob(String value) { scaffoldJob = value; }
        public dev.playertwo.core.nav.SkipRegistry skipRegistry() { return skipRegistry; }
        public Map<net.minecraft.core.Direction, String> stairBlockedDirs() { return stairBlockedDirs; }
        public boolean stairDumped() { return stairDumped; }
        public void stairDumped(boolean value) { stairDumped = value; }
        public BlockPos station() { return station; }
        public BlockPos target() { return target; }
        public void target(BlockPos value) { target = value; }
        public int tidyTicks() { return tidyTicks; }
        public void tidyTicks(int value) { tidyTicks = value; }
        public Set<BlockPos> transitScaffold() { return transitScaffold; }
        public Set<BlockPos> tree() { return tree; }
        public BlockPos treeFoot() { return treeFoot; }
        public BlockPos veinAnchor() { return veinAnchor; }
        public void veinAnchor(BlockPos value) { veinAnchor = value; }
        public Block veinBlock() { return veinBlock; }
        public BlockPos veinModAt() { return veinModAt; }
        public void veinModAt(BlockPos value) { veinModAt = value; }
        public int veinModUntil() { return veinModUntil; }
        public Set<Block> wanted() { return wanted; }
        public void wanted(Set<Block> value) { wanted = value; }
    }
}
