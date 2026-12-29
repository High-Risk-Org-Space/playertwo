package dev.playertwo.mc.category.inventory;

import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.brain.Companion;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.category.inventory.DefaultStocking;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.plan.Step;
import dev.playertwo.core.survival.DigToolChoice;
import dev.playertwo.core.work.InventoryPolicy;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.KnowledgeLoader;
import dev.playertwo.mc.WorldData;
import dev.playertwo.mc.category.communication.Reporter;
import dev.playertwo.mc.category.perception.Recognition;
import dev.playertwo.mc.category.perception.Sight;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Inventory owner (docs/entitybody-topology-map.md): carried item accounting,
 * pack room & spoil tossing, drop collection & death retrieval, scaffold
 * restock, tool choice, stocking/surplus policy, peer spares, and auto-deposit.
 * Extracted from EntityBody with identical semantics; EntityBody keeps
 * delegating wrappers.
 */
public final class Inventory {
    public static final List<String> SCAFFOLD_BLOCKS = List.of(
            "minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:dirt",
            "minecraft:coarse_dirt", "minecraft:rooted_dirt", "minecraft:stone", "minecraft:netherrack",
            "minecraft:andesite", "minecraft:diorite", "minecraft:granite", "minecraft:tuff", "minecraft:blackstone",
            "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks", "minecraft:jungle_planks",
            "minecraft:acacia_planks", "minecraft:dark_oak_planks", "minecraft:cherry_planks",
            "minecraft:mangrove_planks", "minecraft:end_stone");

    private final CompanionEntity me;
    private final Sight sight;
    private final Reporter reporter;
    private final double reachSq;
    private final InventoryHost host;

    private final Map<UUID, Integer> tossedForRoom = new HashMap<>();

    private String retrieveKey;
    private int retrieveTicks;
    private int retrieveLeft;
    private int retrieveStall;
    private double retrieveBest;
    private boolean retrieveTook;
    private long retrieveTotalTicks;

    private int restockDry;
    private int restockHad;
    private boolean inRestock;

    private final Map<Integer, String> skippedDrops = new HashMap<>();
    private int dropTargetId = -1;
    private int dropProgressTick;
    private double dropBestDist;
    private BlockPos dropNavTarget;

    private int dropWaitId = -1;
    private int dropWaitSince;
    private int dropIgnoreId = -1;
    private String dropIgnoreFingerprint;
    private BlockPos lastDropAt;

    private Map<String, Integer> kept = Map.of();

    private int autoDepositCooldownUntil;
    private boolean autoDepositing;

    public Inventory(CompanionEntity me, Sight sight, Reporter reporter, double reachSq, InventoryHost host) {
        this.me = me;
        this.sight = sight;
        this.reporter = reporter;
        this.reachSq = reachSq;
        this.host = host;
    }

    private ServerLevel level() { return host.level(); }

    public long retrieveTotalTicks() { return retrieveTotalTicks; }
    public BlockPos lastDropAt() { return lastDropAt; }

    private static String idOf(ItemStack s) { return Recognition.idOf(s); }
    private String qualifiedId(ItemStack s) { return Recognition.qualifiedId(s, () -> host.heldFluid(s)); }
    private static boolean isSpoil(String item) { return Recognition.isSpoil(item); }
    private static boolean isWornOut(ItemStack s) { return Recognition.isWornOut(s); }
    private static String toolCategory(ItemStack s) {
        return Recognition.toolCategory(s, KnowledgeLoader.TOOLS.kindOf(idOf(s)));
    }

    // ---- pack room & spoil tossing --------------------------------------------------------

    private void tossForRoom(ItemStack stack) {
        var dropped = me.spawnAtLocation(stack);
        if (dropped != null) tossedForRoom.put(dropped.getUUID(), me.tickCount);
        tossedForRoom.values().removeIf(t -> me.tickCount - t > 12000);
    }

    public boolean tossedForRoom(ItemEntity ie) {
        Integer t = tossedForRoom.get(ie.getUUID());
        return t != null && me.tickCount - t <= 12000;
    }

    public ItemStack tossSpoilFor(ItemStack rest) {
        if (rest.isEmpty() || isSpoil(idOf(rest))) return rest;
        int size = host.inventorySize();
        // Excess over one stack of a bulk item goes before spoil: cobblestone is
        // spoil, but it is also the ingredient of the stone tools being crafted,
        // and tossing the last 5 to fit the third pickaxe left the craft short
        // (diamond chestplate with full junk pack). Junk beyond one stack is shed first.
        while (!rest.isEmpty()) {
            int worst = -1;
            for (int i = 0; i < size; i++) {
                ItemStack s = host.inventoryItem(i);
                if (s.isEmpty() || s.getMaxStackSize() <= 1 || idOf(s).equals(idOf(rest))) continue;
                int total = count(idOf(s));
                if (total <= 64 || s.getCount() > total - 64) continue;
                if (worst < 0 || s.getCount() < host.inventoryItem(worst).getCount()) worst = i;
            }
            if (worst < 0) break;
            ItemStack ws = host.inventoryItem(worst);
            reporter.dbg("tossing excess " + idOf(ws) + " x" + ws.getCount()
                    + " (over one stack) to make room for " + idOf(rest));
            tossForRoom(ws.split(ws.getCount()));
            rest = host.stow(rest);
        }
        String scaffold = scaffoldItem();
        int keptScaffold = 0;
        for (int i = 0; i < size && !rest.isEmpty(); i++) {
            ItemStack s = host.inventoryItem(i);
            if (s.isEmpty() || !isSpoil(idOf(s))) continue;
            int keep = 0;
            if (idOf(s).equals(scaffold)) {
                keep = Math.max(0, 64 - keptScaffold);
                keptScaffold += Math.min(keep, s.getCount());
            }
            if (s.getCount() <= keep) continue;
            tossForRoom(s.split(s.getCount() - keep));
            rest = host.stow(rest);
        }
        while (!rest.isEmpty()) {
            int worst = -1;
            for (int i = 0; i < size; i++) {
                ItemStack s = host.inventoryItem(i);
                if (s.isEmpty() || s.getCount() > 16) continue;
                String id = idOf(s);
                if (id.matches(".*(pickaxe|axe|shovel|sword|hoe|shield|helmet|chestplate|leggings|boots|bow|arrow|diamond|iron|gold|redstone|lapis|coal|charcoal|stick|log|planks|crafting_table|furnace|chest|bucket|bed|torch|obsidian|flint|string|feather|bone|wool|leather|paper|book|ender|blaze|ghast|nether|quartz|emerald|copper|bread|beef|pork|chicken|mutton|rabbit|fish|apple|carrot|potato|beetroot|melon|berries|stew|soup|milk|egg).*")) continue;
                if (worst < 0 || s.getCount() < host.inventoryItem(worst).getCount()) worst = i;
            }
            if (worst < 0) break;
            ItemStack ws = host.inventoryItem(worst);
            reporter.dbg("tossing " + idOf(ws) + " x" + ws.getCount() + " to make room for " + idOf(rest));
            tossForRoom(ws.split(ws.getCount()));
            rest = host.stow(rest);
        }
        for (int i = 0; i < size && !rest.isEmpty(); i++) {
            ItemStack s = host.inventoryItem(i);
            if (s.isEmpty() || !isSpoil(idOf(s))) continue;
            tossForRoom(s.split(s.getCount()));
            rest = host.stow(rest);
        }
        if (!rest.isEmpty()) {
            int open = host.openSlots();
            int lockedEmpty = -1;
            for (int i = open; i < size; i++)
                if (host.inventoryItem(i).isEmpty()) { lockedEmpty = i; break; }
            if (lockedEmpty >= 0) {
                for (int i = 0; i < open; i++) {
                    if (host.inventoryItem(i).isEmpty()) continue;
                    host.setInventoryItem(lockedEmpty, host.inventoryItem(i));
                    host.setInventoryItem(i, ItemStack.EMPTY);
                    rest = host.stow(rest);
                    break;
                }
            }
        }
        return rest;
    }

    public boolean spoilCapped(String item) {
        return isSpoil(item) && count(item) >= 64;
    }

    public void keepOrDrop(ItemStack stack) {
        ItemStack rest = tossSpoilFor(host.stow(stack));
        if (!rest.isEmpty()) {
            reporter.dbg("no room for " + idOf(rest) + " x" + rest.getCount() + "; dropping it");
            reporter.event("inventory", "keepOrDrop", "drop-no-room", null, idOf(rest) + " x" + rest.getCount());
            me.spawnAtLocation(rest);
        }
    }

    public int freeSlots() {
        int free = 0;
        int open = host.openSlots();
        for (int i = 0; i < open; i++) if (host.inventoryItem(i).isEmpty()) free++;
        return free;
    }

    // ---- death retrieval ------------------------------------------------------------------

    public Status retrieve(Goal.Retrieve r) {
        host.markWork();
        String key = r.dim() + r.x() + "," + r.y() + "," + r.z();
        if (!key.equals(retrieveKey)) {
            retrieveKey = key;
            retrieveTicks = 0;
            retrieveLeft = -1;
            retrieveStall = 0;
            retrieveBest = Double.MAX_VALUE;
            retrieveTook = false;
        }
        if (!level().dimension().location().toString().equals(r.dim())) {
            reporter.fail("my things are in " + r.dim());
            return Status.FAILED;
        }
        BlockPos spot = new BlockPos(r.x(), r.y(), r.z());
        retrieveTotalTicks++;
        if (++retrieveTicks > 12000) {
            reporter.fail("couldn't reach my things at " + spot.toShortString());
            return Status.FAILED;
        }
        double d2 = me.blockPosition().distSqr(spot);
        if (d2 > 36 && host.navSkippedNear(spot)) {
            reporter.event("nav", "retrieve", "nav-skipped", spot, "route to death spot skipped; failing fast");
            reporter.fail("couldn't reach my things at " + spot.toShortString());
            return Status.FAILED;
        }
        if (d2 > 36 && retrieveLeft < 0) { host.travelNav(spot); return Status.RUNNING; }
        if (d2 <= 36) {
            for (BlockPos p : BlockPos.betweenClosed(spot.offset(-2, -2, -2), spot.offset(2, 2, 2))) {
                String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
                if (!(id.contains("tombstone") || id.contains("grave"))) continue;
                if (level().getBlockEntity(p) instanceof Container box) {
                    for (int i = 0; i < box.getContainerSize(); i++) {
                        ItemStack in = box.getItem(i);
                        if (in.isEmpty()) continue;
                        ItemStack rest = tossSpoilFor(host.stow(in.copy()));
                        box.setItem(i, rest);
                        retrieveTook = true;
                    }
                }
            }
        }
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class,
                new AABB(me.blockPosition()).inflate(6),
                e -> e.isAlive() && !e.hasPickUpDelay() && !spoilCapped(idOf(e.getItem())))) {
            ItemStack rest = tossSpoilFor(host.stow(ie.getItem().copy()));
            if (rest.isEmpty()) ie.discard(); else ie.setItem(rest);
            retrieveTook = true;
        }
        var left = level().getEntitiesOfClass(ItemEntity.class,
                new AABB(spot).inflate(24, 16, 24),
                e -> e.isAlive() && !spoilCapped(idOf(e.getItem())));
        if (!left.isEmpty()) {
            left.sort(Comparator.comparingDouble(e -> e.distanceToSqr(me)));
            double nearest = left.get(0).distanceToSqr(me);
            if (retrieveLeft < 0 || left.size() < retrieveLeft || nearest < retrieveBest - 4) {
                retrieveLeft = left.size();
                retrieveBest = nearest;
                retrieveStall = 0;
            } else if (++retrieveStall > 6000) {
                reporter.fail("couldn't reach my things at " + spot.toShortString());
                return Status.FAILED;
            }
            host.travelNav(left.get(0).blockPosition());
            return Status.RUNNING;
        }
        if (d2 > 36) { host.travelNav(spot); return Status.RUNNING; }
        reporter.dbg("retrieved things from " + spot.toShortString() + (retrieveTook ? "" : " (nothing there)"));
        return Status.SUCCESS;
    }

    // ---- accounting, pickup & durability --------------------------------------------------

    public Map<String, Integer> stockRules() {
        return host.restockRules(WorldData.get(level().getServer()).storage(me.dataOwner()).stockRules());
    }

    public String toolDurability() {
        StringBuilder out = new StringBuilder("{");
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) {
            ItemStack st = host.inventoryItem(i);
            if (st.isEmpty() || !st.isDamageableItem()) continue;
            if (out.length() > 1) out.append(", ");
            out.append(idOf(st)).append('=').append(st.getMaxDamage() - st.getDamageValue()).append('/').append(st.getMaxDamage());
        }
        return out.append('}').toString();
    }

    public void pickUpItems() {
        if (!me.isAlive()) return;
        int points = 0;
        for (var orb : level().getEntitiesOfClass(ExperienceOrb.class,
                me.getBoundingBox().inflate(1.0, 0.5, 1.0), e -> e.isAlive())) {
            points += orb.getValue();
            orb.discard();
        }
        if (points > 0) host.gainXp(points, "orb");
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class,
                me.getBoundingBox().inflate(2.0, 1.0, 2.0), e -> !e.hasPickUpDelay() && e.isAlive())) {
            ItemStack stack = ie.getItem();
            if (!host.allowed(idOf(stack)) || spoilCapped(idOf(stack)) || tossedForRoom(ie)) continue;
            ItemStack rest = tossSpoilFor(host.stow(stack.copy()));
            if (rest.isEmpty()) ie.discard(); else if (rest.getCount() != stack.getCount()) ie.setItem(rest);
        }
    }

    public Map<String, Integer> inventory() {
        Map<String, Integer> inv = new HashMap<>();
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) {
            ItemStack s = host.inventoryItem(i);
            if (!s.isEmpty()) inv.merge(qualifiedId(s), s.getCount(), Integer::sum);
        }
        for (ItemStack s : host.packed()) inv.merge(qualifiedId(s), s.getCount(), Integer::sum);
        for (EquipmentSlot slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND)) {
            ItemStack s = me.getItemBySlot(slot);
            if (!s.isEmpty()) inv.merge(qualifiedId(s), s.getCount(), Integer::sum);
        }
        return inv;
    }

    public Set<String> wornOut() {
        Set<String> worn = new HashSet<>(), good = new HashSet<>();
        Map<String, Integer> goodKindTier = new HashMap<>();
        List<ItemStack> all = new ArrayList<>(host.packed());
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) all.add(host.inventoryItem(i));
        for (ItemStack s : all) {
            if (s.isEmpty() || !s.isDamageableItem()) continue;
            String id = idOf(s);
            int lowRemaining = Math.min(160, Math.max(8, (int) Math.ceil(s.getMaxDamage() * 0.1)));
            if (s.getMaxDamage() - s.getDamageValue() <= lowRemaining) worn.add(id);
            else {
                good.add(id);
                String kind = KnowledgeLoader.TOOLS.kindOf(id);
                if (kind != null) goodKindTier.merge(kind, KnowledgeLoader.TOOLS.tierOf(id), Math::max);
            }
        }
        worn.removeIf(id -> {
            if (good.contains(id)) return true;
            // A healthy equal-or-higher-tier tool of the same kind already covers a worn spare.
            String kind = KnowledgeLoader.TOOLS.kindOf(id);
            return kind != null && goodKindTier.getOrDefault(kind, -1) >= KnowledgeLoader.TOOLS.tierOf(id);
        });
        return worn;
    }

    public List<DefaultStocking.Copy> toolCopies() {
        var out = new ArrayList<DefaultStocking.Copy>();
        List<ItemStack> all = new ArrayList<>(host.packed());
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) all.add(host.inventoryItem(i));
        for (EquipmentSlot slot : EquipmentSlot.values()) all.add(me.getItemBySlot(slot));
        for (ItemStack s : all) {
            if (s.isEmpty() || !s.isDamageableItem()) continue;
            String item = idOf(s);
            String kind = KnowledgeLoader.TOOLS.kindOf(item);
            if (kind == null) continue;
            double left = s.getMaxDamage() <= 0 ? 1.0
                    : Math.max(0, 1.0 - (double) s.getDamageValue() / s.getMaxDamage());
            out.add(new DefaultStocking.Copy(item, kind, KnowledgeLoader.TOOLS.tierOf(item), left));
        }
        return out;
    }

    public int count(String item) { return inventory().getOrDefault(item, 0); }

    // ---- scaffold restocking --------------------------------------------------------------

    public int scaffoldCount() {
        int n = 0;
        Map<String, Integer> reserved = reservedItems();
        for (var e : inventory().entrySet())
            if (Recognition.isScaffoldBlock(level(), me.blockPosition(), e.getKey()) && host.allowed(e.getKey()))
                n += Math.max(0, e.getValue() - reserved.getOrDefault(e.getKey(), 0));
        return n;
    }

    /** Collect scaffold blocks without recursively re-entering restock through navigation. */
    public boolean restock() {
        if (inRestock) return false;
        inRestock = true;
        try {
            return restockStep();
        } finally {
            inRestock = false;
        }
    }

    private void stopRestock(int blockTicks) {
        BlockPos at = host.restockAt();
        if (at != null && at.equals(host.approachTarget())) host.clearApproach("restock finished");
        clearDropApproach("restock finished");
        host.restocking(false);
        host.restockAt(null);
        if (blockTicks > 0) host.restockBlockedUntil(me.tickCount + blockTicks);
    }

    private boolean restockStep() {
        int want = host.restockWant();
        if (scaffoldCount() >= want) { stopRestock(0); return false; }
        if (me.isInWater()) {
            planksFromLogs();
            stopRestock(600);
            return false;
        }
        BlockPos at = host.restockAt();
        if (at != null && level().getBlockState(at).isAir()) { host.restockAt(null); at = null; }
        if (at == null && restockDry >= 6) {
            restockDry = 0;
            stopRestock(600);
            reporter.say("I can't collect any blocks to build with.");
            reporter.fail("I can't collect blocks to climb with");
            return false;
        }
        if (at == null) {
            if (approachDrops()) return true;
            at = findScaffoldBlock();
            host.restockAt(at);
            host.resetMining("restock", "new scaffold target");
            if (at == null || level().getBlockState(at).is(BlockTags.LOGS)) {
                planksFromLogs();
                if (scaffoldCount() >= want || at == null && scaffoldCount() > 0) {
                    stopRestock(200);
                    return false;
                }
            }
            if (at == null) {
                stopRestock(600);
                reporter.say("I need some blocks to climb up there.");
                reporter.fail("I need blocks to climb with");
                return false;
            }
        }
        Vec3 c = Vec3.atCenterOf(at);
        if (me.getEyePosition().distanceToSqr(c) > reachSq) {
            host.gotoWithinReach(at);
            return true;
        }
        me.getNavigation().stop();
        int have = scaffoldCount();
        restockDry = have > restockHad ? 0 : restockDry;
        restockHad = have;
        if (host.mineCell(at)) {
            host.restockAt(null);
            restockDry = scaffoldCount() > have ? 0 : restockDry + 1;
        }
        return true;
    }

    private BlockPos findScaffoldBlock() {
        boolean pick = inventory().keySet().stream().anyMatch(id -> id.endsWith("_pickaxe"));
        BlockPos best = scanScaffoldRock(pick, 8, -2, 1);
        if (best != null) return best;
        best = scanScaffoldRock(pick, 16, -4, 4);
        if (best != null) return best;
        BlockPos c = me.blockPosition();
        double bestD = Double.MAX_VALUE;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -8; x <= 8; x++)
            for (int y = -1; y <= 2; y++)
                for (int z = -8; z <= 8; z++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    double d = x * x + y * y + z * z;
                    if (d >= bestD || !level().getBlockState(m).is(BlockTags.LOGS) || host.isSkipped(m)) continue;
                    if (host.isOwnScaffold(m)
                            || !host.mayBreak(BuiltInRegistries.BLOCK.getKey(level().getBlockState(m).getBlock()).toString())
                            || !sight.visible(m) || !host.hasGrownTree(m.immutable())) continue;
                    bestD = d;
                    best = m.immutable();
                }
        return best;
    }

    private BlockPos scanScaffoldRock(boolean pick, int hr, int minDy, int maxDy) {
        BlockPos c = me.blockPosition(), best = null;
        double bestD = Double.MAX_VALUE;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -hr; x <= hr; x++)
            for (int y = minDy; y <= maxDy; y++)
                for (int z = -hr; z <= hr; z++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    if (x == 0 && z == 0 && y < 0) continue;
                    if (!level().hasChunkAt(m) || host.isOwnScaffold(m)) continue;
                    // Never mine a 1-block-thick bridge/floor over open air or fluid.
                    if (y < 0 && (level().getBlockState(m.below()).getCollisionShape(level(), m.below()).isEmpty()
                            || !level().getFluidState(m.below()).isEmpty())) continue;
                    BlockState s = level().getBlockState(m);
                    if (!(s.is(BlockTags.DIRT) || pick && (s.is(BlockTags.BASE_STONE_OVERWORLD)
                            || s.is(BlockTags.BASE_STONE_NETHER)))) continue;
                    if (host.isSkipped(m) || host.unsafe(m) || host.nearWater(m)
                            || !host.mayBreak(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString())) continue;
                    double d = x * x + y * y + z * z;
                    if (d < bestD && sight.visible(m) && host.givesScaffold(s, m)) {
                        bestD = d;
                        best = m.immutable();
                    }
                }
        return best;
    }

    public void planksFromLogs() {
        int want = host.restockWant();
        Map<String, Integer> reserved = reservedItems();
        for (var held : inventory().entrySet()) {
            String log = held.getKey();
            int spare = held.getValue() - reserved.getOrDefault(log, 0);
            if (spare <= 0 || scaffoldCount() >= want || !host.allowed(log)
                    || !new ItemStack(host.itemOf(log)).is(ItemTags.LOGS)) continue;
            for (String planks : SCAFFOLD_BLOCKS) {
                if (!planks.endsWith("_planks") || !host.allowed(planks)) continue;
                var recipe = KnowledgeLoader.KNOWLEDGE.recipesFor(planks).stream()
                        .filter(r -> r.inputs().size() == 1 && r.inputs().get(0).count() == 1
                                && r.inputs().get(0).alternatives().contains(log))
                        .findFirst().orElse(null);
                if (recipe == null) continue;
                while (spare-- > 0 && scaffoldCount() < want) {
                    host.removeItems(log, 1);
                    host.giveItem(planks, recipe.outputCount());
                }
                break;
            }
        }
    }

    public ItemStack takeCarried(Predicate<ItemStack> want) {
        int slot = host.findInInventory(want);
        if (slot < 0) return null;
        ItemStack one = host.inventoryItem(slot).split(1);
        host.inventoryChanged();
        return one;
    }

    // ---- drop recovery & tool equipping ---------------------------------------------------

    private String dropFingerprint(ItemEntity ie) {
        BlockPos pos = ie.blockPosition();
        return pos.toShortString() + "|" + host.cellFingerprint(pos) + "|free=" + freeSlots();
    }

    public boolean approachingDrop() {
        return dropNavTarget != null && dropNavTarget.equals(host.approachTarget());
    }

    private void clearDropApproach(String reason) {
        if (approachingDrop()) {
            host.clearApproach(reason);
        }
        dropNavTarget = null;
    }

    public boolean approachDrops() {
        if (!me.onGround() && !me.isInWater() && !host.approachActive()) return false;
        skippedDrops.entrySet().removeIf(e -> !(level().getEntity(e.getKey()) instanceof ItemEntity ie)
                || !ie.isAlive() || !e.getValue().equals(dropFingerprint(ie)));
        List<ItemEntity> drops = level().getEntitiesOfClass(ItemEntity.class, me.getBoundingBox().inflate(8.0, 4.0, 8.0),
                e -> e.isAlive() && host.allowed(idOf(e.getItem()))
                        && !host.isSkipped(e.blockPosition())
                        && !dropFingerprint(e).equals(skippedDrops.get(e.getId())));
        if (drops.isEmpty()) { dropTargetId = -1; clearDropApproach("drop collected or gone"); return false; }
        drops.sort(Comparator.comparingDouble(me::distanceToSqr));
        for (ItemEntity ie : drops) {
            double d = me.distanceToSqr(ie);
            if (ie.getId() != dropTargetId) { dropTargetId = ie.getId(); dropBestDist = d; dropProgressTick = me.tickCount; }
            else if (d < dropBestDist - 0.25) { dropBestDist = d; dropProgressTick = me.tickCount; }
            else if (me.tickCount - dropProgressTick > 120) {
                skippedDrops.put(ie.getId(), dropFingerprint(ie));
                dropTargetId = -1;
                continue;
            }
            if (d > 2.25 || Math.abs(ie.getY() - me.getY()) > 0.6 || !me.hasLineOfSight(ie)) {
                dropNavTarget = ie.blockPosition().immutable();
                host.travelNav(dropNavTarget);
            } else {
                clearDropApproach("within drop pickup reach");
                me.getMoveControl().setWantedPosition(ie.getX(), ie.getY(), ie.getZ(), 1.0);
            }
            return true;
        }
        clearDropApproach("all nearby drops skipped");
        return false;
    }

    /** Best carried tool for {@code state} without mutating the main-hand slot. */
    public ItemStack bestToolFor(BlockState state) {
        List<DigToolChoice.Candidate> candidates = new ArrayList<>();
        List<ItemStack> stacks = new ArrayList<>();
        candidates.add(new DigToolChoice.Candidate("", host.digYield(state, ItemStack.EMPTY), 1.0, -1, 1.0));
        stacks.add(ItemStack.EMPTY);
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) {
            ItemStack stack = host.inventoryItem(i);
            if (stack.isEmpty()) continue;
            float speed = stack.getDestroySpeed(state);
            if (speed <= 1f && !stack.isCorrectToolForDrops(state)) continue;
            candidates.add(new DigToolChoice.Candidate(
                    idOf(stack), host.digYield(state, stack), speed,
                    KnowledgeLoader.TOOLS.tierOf(idOf(stack)),
                    stack.isDamageableItem()
                            ? 1.0 - (double) stack.getDamageValue() / Math.max(1, stack.getMaxDamage()) : 1.0));
            stacks.add(stack);
        }
        var chosen = DigToolChoice.choose(candidates);
        ItemStack tool = stacks.get(candidates.indexOf(chosen));
        // Sampled yield can read the same for a tool that cannot harvest the block
        // (diamond ore: hand, stone and iron pickaxe all sampled 1.0), and the
        // cheapest-tier tiebreak then picks the stone pickaxe. A block that needs
        // the correct tool is dug with a carried correct tool whenever one exists.
        if (state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state)) {
            int packed = host.findInInventory(stack -> stack.isCorrectToolForDrops(state));
            if (packed >= 0) tool = host.inventoryItem(packed);
        }
        return tool;
    }

    public String capabilityFingerprint() {
        java.util.TreeMap<String, Integer> maxTier = new java.util.TreeMap<>();
        for (DefaultStocking.Copy c : toolCopies()) maxTier.merge(c.kind(), c.tier(), Integer::max);
        return "scaf=" + (scaffoldItem() != null) + "|tools=" + maxTier
                + "|water=" + me.isInWater() + "|fire=" + me.fireImmune();
    }

    public ItemStack equipBestTool(BlockState state) {
        ItemStack tool = bestToolFor(state);
        me.setItemSlot(EquipmentSlot.MAINHAND, tool);
        return tool;
    }

    public void cleanEmpty() {
        int size = host.inventorySize();
        for (int i = 0; i < size; i++)
            if (host.inventoryItem(i).isEmpty()) host.setInventoryItem(i, ItemStack.EMPTY);
    }

    public boolean dropNear(String item, double radius) {
        return nearestDrop(item, radius) != null;
    }

    private ItemEntity nearestDrop(String item, double radius) {
        ItemEntity best = null; double bd = Double.MAX_VALUE;
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, me.getBoundingBox().inflate(radius, radius / 2, radius),
                e -> e.isAlive() && idOf(e.getItem()).equals(item) && host.allowed(item)
                        && !(e.getId() == dropIgnoreId && dropFingerprint(e).equals(dropIgnoreFingerprint)))) {
            BlockPos at = ie.blockPosition();
            if (level().getFluidState(at).is(FluidTags.LAVA)
                    || level().getFluidState(at.below()).is(FluidTags.LAVA)) continue;
            double d = me.distanceToSqr(ie);
            if (d < bd) { bd = d; best = ie; }
        }
        return best;
    }

    public boolean approachDrop(String item, double radius) {
        ItemEntity drop = nearestDrop(item, radius);
        if (drop == null) { lastDropAt = null; return false; }
        lastDropAt = drop.blockPosition();
        if (me.distanceToSqr(drop) <= 4) {
            if (drop.getId() != dropWaitId) { dropWaitId = drop.getId(); dropWaitSince = me.tickCount; }
            else if (me.tickCount - dropWaitSince > 100) {
                reporter.dbg("lost track of " + item + " drop at " + lastDropAt.toShortString()
                        + ": close but not picked up, resuming the hunt");
                dropIgnoreId = drop.getId();
                dropIgnoreFingerprint = dropFingerprint(drop);
                dropWaitId = -1;
                return false;
            }
            me.getNavigation().stop();
            host.patient();
            return true;
        }
        dropWaitId = -1;
        host.travelNav(drop.blockPosition());
        return true;
    }

    // ---- inventory policy, surplus, peer spares & auto-deposit ----------------------------

    public void keep(Map<String, Integer> kept) { this.kept = kept; }

    public String scaffoldItem() {
        Map<String, Integer> inv = inventory(), reserved = reservedItems();
        String best = null;
        int most = 0;
        for (String id : SCAFFOLD_BLOCKS) {
            int have = inv.getOrDefault(id, 0);
            if (have <= 0 || !host.allowed(id)) continue;
            int spare = have - reserved.getOrDefault(id, 0);
            if (spare > most) { most = spare; best = id; }
        }
        if (best != null) return best;
        for (var e : inv.entrySet()) {
            if (!host.allowed(e.getKey())) continue;
            int spare = e.getValue() - reserved.getOrDefault(e.getKey(), 0);
            if (spare <= most) continue;
            if (!Recognition.isScaffoldBlock(level(), me.blockPosition(), e.getKey())) continue;
            most = spare;
            best = e.getKey();
        }
        return best;
    }

    private static long toolScore(ItemStack s) {
        int tier = KnowledgeLoader.TOOLS.tierOf(idOf(s));
        long base = tier >= 0 ? (tier + 1L) * 1_000_000L
                : (s.getItem() instanceof ArmorItem a ? a.getDefense() * 1_000_000L : 0L);
        return base + Math.max(0, s.getMaxDamage() - s.getDamageValue());
    }

    public Map<String, Integer> reservedItems() {
        return reservedItems(false);
    }

    /** Items reserved by kept, goal, order, and remaining plan steps. When {@code skipHeadCraftInputs}
     *  is true, the active head Craft step's already-loaded inputs are omitted so furnace fuel
     *  selection checks only future steps and standing reservations. */
    public Map<String, Integer> reservedItemsForFuel() {
        return reservedItems(true);
    }

    private Map<String, Integer> reservedItems(boolean skipHeadCraftInputs) {
        Map<String, Integer> reserved = new HashMap<>(kept);
        Companion brain = me.brain();
        Goal g = brain.goal();
        if (g instanceof Goal.Obtain o) reserved.merge(o.item(), o.count(), Integer::max);
        else if (g instanceof Goal.Deliver d) reserved.merge(d.item(), d.count(), Integer::max);
        else if (g instanceof Goal.Build b) {
            Blueprints.materials(b).forEach((item, n) -> {
                if (!Blueprints.GROUPS.containsKey(item)) reserved.merge(item, n, Integer::max);
            });
            if (b.finish() != null) reserved.merge(b.finish().tool(), 1, Integer::max);
        }
        List<Step> plan = brain.plan();
        Map<String, Integer> planReserved = new HashMap<>();
        for (int i = plan.size() - 1; i >= 0; i--) {
            Step s = plan.get(i);
            if (s instanceof Step.Craft c) {
                if (c.support().station() != null) reserved.merge(c.support().station(), 1, Integer::max);
                for (String req : c.support().requires()) reserved.merge(req, 1, Integer::max);
                int made = c.runs() * c.recipe().outputCount();
                planReserved.computeIfPresent(c.recipe().output(), (k, v) -> v <= made ? null : v - made);
                for (Ingredient extra : c.recipe().extraOutputs()) {
                    int extraMade = c.runs() * extra.count();
                    for (String alt : extra.alternatives())
                        planReserved.computeIfPresent(alt, (k, v) -> v <= extraMade ? null : v - extraMade);
                }
                if (!skipHeadCraftInputs || i > 0) {
                    for (Ingredient ing : c.recipe().inputs()) {
                        int need = ing.count() * c.runs();
                        for (String alt : ing.alternatives()) planReserved.merge(alt, need, Integer::sum);
                    }
                }
            } else if (s instanceof Step.Build b) {
                Blueprints.materials(b.build()).forEach((item, n) -> reserved.merge(item, n, Integer::max));
                if (b.build().finish() != null) reserved.merge(b.build().finish().tool(), 1, Integer::max);
            } else if (s instanceof Step.Gather sg) {
                int gathered = sg.count();
                planReserved.computeIfPresent(sg.item(), (k, v) -> v <= gathered ? null : v - gathered);
                if (sg.source().kind() == Source.Kind.INTERACT && sg.source().tool() != null)
                    reserved.merge(sg.source().tool(), sg.count(), Integer::sum);
            }
        }
        planReserved.forEach((k, v) -> reserved.merge(k, v, Integer::sum));
        brain.order().ifPresent(o -> {
            if (!o.deny()) {
                for (String f : o.filter()) if (!f.endsWith(":*")) reserved.merge(f, Math.max(1, o.count()), Integer::max);
            }
        });
        return reserved;
    }

    public InventoryPolicy policy() {
        return InventoryPolicy.of(reservedItems(), stockRules(), scaffoldItem());
    }

    private Set<Integer> protectedToolSlots(Map<String, Integer> reserved) {
        InventoryPolicy policy = policy();
        Map<String, List<Integer>> byCat = new HashMap<>();
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) {
            ItemStack st = host.inventoryItem(i);
            if (st.isEmpty() || !st.isDamageableItem() || host.isBag(st) || isWornOut(st)) continue;
            if (st.getItem() instanceof ArmorItem a) {
                ItemStack worn = me.getItemBySlot(a.getEquipmentSlot());
                if (!worn.isEmpty() && !isWornOut(worn) && toolScore(worn) >= toolScore(st)) continue;
            }
            byCat.computeIfAbsent(toolCategory(st), k -> new ArrayList<>()).add(i);
        }
        Set<Integer> keep = new HashSet<>();
        byCat.forEach((cat, slots) -> {
            slots.sort((x, y) -> Long.compare(toolScore(host.inventoryItem(y)), toolScore(host.inventoryItem(x))));
            for (int i = 0; i < Math.min(policy.keepCopies(cat), slots.size()); i++) keep.add(slots.get(i));
        });
        Map<String, Integer> resLeft = new HashMap<>(reserved);
        for (int i = 0; i < size; i++) {
            ItemStack st = host.inventoryItem(i);
            if (st.isEmpty() || !st.isDamageableItem()) continue;
            if (host.isBag(st) || isWornOut(st)) { keep.add(i); continue; }
            String id = idOf(st);
            int need = resLeft.getOrDefault(id, 0);
            if (need > 0) {
                keep.add(i);
                resLeft.put(id, need - st.getCount());
            }
        }
        return keep;
    }

    public Map<Integer, Integer> surplus() {
        InventoryPolicy policy = policy();
        Set<Integer> protectedTools = protectedToolSlots(reservedItems());
        Map<String, Integer> keepLeft = new HashMap<>();
        int keepFood = policy.keepFood();
        Map<Integer, Integer> out = new LinkedHashMap<>();
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) {
            ItemStack st = host.inventoryItem(i);
            if (st.isEmpty() || host.isBag(st)) continue;
            if (st.isDamageableItem()) {
                if (!protectedTools.contains(i)) out.put(i, st.getCount());
                continue;
            }
            String id = idOf(st);
            int n = st.getCount();
            int keep = keepLeft.computeIfAbsent(id, policy::keepOf);
            if (keep > 0) { int k = Math.min(keep, n); keepLeft.put(id, keep - k); n -= k; }
            if (n > 0 && host.nutrition(st) > 0 && keepFood > 0) {
                int k = Math.min(keepFood, n); keepFood -= k; n -= k;
            }
            if (n > 0) out.put(i, n);
        }
        return out;
    }

    public Map<String, Integer> spareItems() {
        Map<String, Integer> out = new LinkedHashMap<>();
        surplus().forEach((slot, n) -> out.merge(idOf(host.inventoryItem(slot)), n, Integer::sum));
        InventoryPolicy policy = policy();
        Map<String, Integer> held = inventory();
        for (ItemStack st : host.packed()) {
            if (st.isEmpty() || host.isBag(st)) continue;
            String id = idOf(st);
            if (st.isDamageableItem()) {
                if (!isWornOut(st) && hasBetterOrEqualTool(st)
                        && held.getOrDefault(id, 0) > policy.keepOf(id)) out.merge(id, st.getCount(), Integer::sum);
                continue;
            }
            int excess = policy.excess(id, held.getOrDefault(id, 0));
            int give = Math.min(excess, st.getCount());
            if (give > 0) { out.merge(id, give, Integer::sum); held.put(id, held.get(id) - give); }
        }
        return out;
    }

    private boolean hasBetterOrEqualTool(ItemStack candidate) {
        String cat = toolCategory(candidate);
        long score = toolScore(candidate);
        if (candidate.getItem() instanceof ArmorItem a) {
            ItemStack worn = me.getItemBySlot(a.getEquipmentSlot());
            if (!worn.isEmpty() && !isWornOut(worn) && toolScore(worn) >= score) return true;
        }
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) {
            ItemStack s = host.inventoryItem(i);
            if (!s.isEmpty() && s.isDamageableItem() && !isWornOut(s)
                    && toolCategory(s).equals(cat) && toolScore(s) >= score) return true;
        }
        return false;
    }

    public ItemStack takeSpare(String id, int max) {
        int available = spareItems().getOrDefault(id, 0);
        int want = Math.min(max, available);
        if (want <= 0) return ItemStack.EMPTY;
        Set<Integer> protectedTools = protectedToolSlots(reservedItems());
        ItemStack out = ItemStack.EMPTY;
        int size = host.inventorySize();
        for (int i = 0; i < size && want > 0; i++) {
            ItemStack s = host.inventoryItem(i);
            if (s.isEmpty() || host.isBag(s) || !idOf(s).equals(id)) continue;
            if (s.isDamageableItem() && protectedTools.contains(i)) continue;
            int take = Math.min(want, s.getCount());
            ItemStack part = s.split(take);
            want -= part.getCount();
            if (out.isEmpty()) out = part;
            else if (host.sameItem(out, part)) out.grow(part.getCount());
            else { host.stow(part); break; }
        }
        while (want > 0) {
            ItemStack got = host.takePacked(s -> idOf(s).equals(id) && !isWornOut(s), want);
            if (got.isEmpty()) break;
            want -= got.getCount();
            if (out.isEmpty()) out = got;
            else if (host.sameItem(out, got)) out.grow(got.getCount());
            else { host.stow(got); break; }
        }
        cleanEmpty();
        return out;
    }

    public boolean unpackSurplus() {
        InventoryPolicy policy = policy();
        Map<String, Integer> held = inventory();
        return host.unpack(st -> !host.isBag(st)
                && (st.isDamageableItem()
                        ? !isWornOut(st) && hasBetterOrEqualTool(st) && held.getOrDefault(idOf(st), 0) > policy.keepOf(idOf(st))
                        : policy.excess(idOf(st), held.getOrDefault(idOf(st), 0)) > 0 && host.nutrition(st) == 0));
    }

    public Status autoDeposit(boolean idle) {
        if (me.tickCount < autoDepositCooldownUntil) return Status.SUCCESS;
        Map<Integer, Integer> excess = surplus();
        if (excess.isEmpty()) { autoDepositing = false; return Status.SUCCESS; }
        boolean packPressure = freeSlots() <= 1;
        if (!autoDepositing) {
            if (idle ? excess.size() < 4 : !packPressure) return Status.SUCCESS;
            host.glanceLogistics();
            if (!host.hasContainersAround(me.blockPosition())) {
                autoDepositCooldownUntil = me.tickCount + 600;
                return Status.SUCCESS;
            }
            autoDepositing = true;
            reporter.dbg("auto-deposit: " + excess.size() + " excess stacks, freeSlots=" + freeSlots()
                    + (idle ? " (idle at base)" : " (pack full)"));
            reporter.event("inventory", "auto-deposit", "start", null,
                    excess.size() + " stacks freeSlots=" + freeSlots());
        }
        Status st = host.unloadLogistics();
        if (st == Status.RUNNING) return Status.RUNNING;
        autoDepositing = false;
        if (st == Status.FAILED) autoDepositCooldownUntil = me.tickCount + 1200;
        else reporter.event("inventory", "auto-deposit", "done", null, "excess deposited");
        return Status.SUCCESS;
    }
}
