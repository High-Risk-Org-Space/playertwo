package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.progress.Progress;
import dev.playertwo.core.work.Jobs;
import dev.playertwo.core.work.Order;
import dev.playertwo.core.work.Spot;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Shearable;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.goat.Goat;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Area work: farming, gathering, animals, hauling and the rest. Each call is one tick; RUNNING while there is something
 * to do, FAILED while there isn't (the brain decides when that means the job is over).
 */
final class WorkRunner {
    private final CompanionEntity me;
    private final EntityBody body;

    /** What is being worked on now. */
    private Order task;
    private BlockPos target;
    private int scanAt, wait, targetSince;
    private final Map<Object, Integer> skip = new HashMap<>();
    private Goal.Job adHoc;
    private Order adHocOrder;
    private int brewStage;

    WorkRunner(CompanionEntity me, EntityBody body) { this.me = me; this.body = body; }

    /** A job asked for in chat: the area is around where the companion was when it started. */
    Status job(Goal.Job job) {
        if (job != adHoc || adHocOrder == null || !WorldData.here(body.level(), adHocOrder.at())) {
            adHoc = job;
            adHocOrder = Order.of(0, job.job(), WorldData.spot(body.level(), me.blockPosition()), job.radius()).withCount(4);
            // "farm" at a field: also pick up where the owner stands if that's where the work is.
            var owner = me.ownerPlayer();
            if (owner != null && owner.level() == me.level() && me.distanceToSqr(owner) < 400)
                adHocOrder = Order.of(0, job.job(), WorldData.spot(body.level(), owner.blockPosition()), job.radius()).withCount(4);
        }
        return run(adHocOrder);
    }

    Status run(Order order) {
        // Duty caches the Order snapshot it selected. Link, filter, count and priority
        // replace that record, so the cached copy can still be the incomplete order
        // (haul with no destination, brew with no ingredient) after the follow-up command.
        if (order.id() != 0) {
            var latest = WorldData.get(level().getServer()).orders(me.dataOwner()).get(order.id());
            if (latest.isPresent()) order = latest.get();
        }
        if (!order.equals(task)) {
            boolean sameActive = task != null && order.id() != 0 && order.id() == task.id()
                    && order.job().equals(task.job()) && order.filter().equals(task.filter())
                    && order.at().equals(task.at());
            task = order;
            // Updating priority/radius/count on the same active order must not wipe
            // in-flight brewStage or target (otherwise brew() asks for a second
            // nether wart after the first finishes brewing).
            if (!sameActive) { target = null; scanAt = 0; wait = 0; skip.clear(); brewStage = 0; body.restrict(null); }
        }
        if (!WorldData.here(body.level(), order.at())) return nothing("it's in another dimension");
        BlockPos centre = WorldData.pos(order.at());
        if (me.blockPosition().distSqr(centre) > Math.pow(order.radius() + 12, 2) && !order.job().equals("haul")) { body.travel(centre); return Status.RUNNING; }
        if (body.freeSlots() < 2 && !Jobs.LINKED.contains(order.job()) && !order.job().equals("keep")) {
            // Full: put it away before carrying on.
            if (body.unloadStep() == Status.FAILED) return nothing("my backpack is full and there's nowhere to unload");
            return Status.RUNNING;
        }
        if (target != null && me.tickCount - targetSince > 400 || body.stuckAbort()) { if (target != null) skip.put(target, me.tickCount + 1200); target = null; }
        skip.values().removeIf(t -> t < me.tickCount);
        Status st = step(order);
        if (st == Status.RUNNING) body.markWork();
        return st;
    }

    private Status step(Order o) {
        switch (o.job()) {
            case "farm": return nothing("tell me how many of what to get, like 'get 5 wheat'");
            // One derived-facts area harvest for every harvest family
            // (column crop, stem fruit, ripe age, replaceable plant,
            // layer, cluster); no per-block predicate table.
            case "sugarcane", "melon", "cocoa", "grass", "snow", "amethyst": return harvestArea(o);
            case "honey": return honey(o);
            case "break": return o.filter().isEmpty() ? nothing("tell me which blocks: order only <block>") :
                    blocks(o, (p, s) -> !s.isAir() && o.allows(idOf(s)) && s.getDestroySpeed(level(), p) >= 0, (p, s) -> breakAt(p));
            case "use": return use(o);
            case "trees": return trees(o);
            case "fish": return fish(o);
            case "shear": return shear(o);
            case "milk": return milk(o);
            case "breed": return breed(o);
            case "butcher": return butcher(o);
            case "collect": return collect(o, WorldData.pos(o.at()));
            case "torch": return torch(o);
            case "extinguish": return blocks(o, (p, s) -> s.getBlock() instanceof BaseFireBlock && !level().getBlockState(p.below()).is(level().dimensionType().infiniburn()),
                    (p, s) -> { if (body.mayChange(p)) { level().removeBlock(p, false); me.playSound(SoundEvents.FIRE_EXTINGUISH, 1f, 1f); } return Status.RUNNING; });
            case "guard": return guard(o);
            case "fill": return move(o, o.link(), o.at(), 0);
            case "empty": return move(o, o.at(), o.link(), 0);
            case "haul": return haul(o);
            case "sort": return sort(o);
            case "provide": return o.filter().isEmpty() ? nothing("tell me which items: order only <item>") : move(o, o.link(), o.at(), o.count());
            case "keep": return keep(o);
            case "brew": return brew(o);
            case "refuel": { Status st = body.refuel(); return st == Status.SUCCESS ? Status.FAILED : st; }
            default: return nothing("I don't know how to " + o.job());
        }
    }

    // ---- helpers ----------------------------------------------------------------------

    private net.minecraft.server.level.ServerLevel level() { return body.level(); }
    private static String idOf(BlockState s) { return BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString(); }
    private static Item item(String id) {
        return BuiltInRegistries.ITEM.get(Compat.id(dev.playertwo.core.knowledge.Filled.base(id)));
    }

    /** Extract an identity from a container: a qualified id (a diesel cell) takes that
     *  fluid only, a plain id keeps the plain route. */
    private ItemStack extractId(BlockPos at, String id, int want) {
        return dev.playertwo.core.knowledge.Filled.isQualified(id)
                ? Platform.extractMatching(level(), at, body.stackOf(id, 1), want)
                : Platform.extract(level(), at, item(id), want);
    }
    private Status nothing(String why) { if (!why.isEmpty()) body.fail(why); return Status.FAILED; }

    private AABB area(Order o) {
        BlockPos c = WorldData.pos(o.at());
        return new AABB(c.getX() - o.radius(), c.getY() - o.height(), c.getZ() - o.radius(), c.getX() + o.radius() + 1, c.getY() + o.height() + 1, c.getZ() + o.radius() + 1);
    }

    /** Nearest block in the area that passes; looked for at most once a second. */
    private BlockPos find(Order o, BiPredicate<BlockPos, BlockState> want) {
        if (me.tickCount < scanAt) return null;
        if (!Budget.heavy(level())) return null;
        scanAt = me.tickCount + 20;
        BlockPos c = WorldData.pos(o.at()), here = me.blockPosition(), best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-o.radius(), -o.height(), -o.radius()), c.offset(o.radius(), o.height(), o.radius()))) {
            double d = p.distSqr(here);
            if (d >= bd || !level().hasChunkAt(p)) continue;
            BlockState s = level().getBlockState(p);
            if (s.isAir() || skip.containsKey(p) || !want.test(p, s)) continue;
            bd = d; best = p.immutable();
        }
        return best;
    }

    private interface Act { Status on(BlockPos p, BlockState s); }

    /** Go to each matching block in turn and do something to it. */
    private Status blocks(Order o, BiPredicate<BlockPos, BlockState> want, Act act) {
        if (target != null && !want.test(target, level().getBlockState(target))) target = null;
        if (target == null) {
            boolean looking = me.tickCount >= scanAt;
            if (looking && body.approachDrops()) return Status.RUNNING;
            target = find(o, want);
            targetSince = me.tickCount;
            if (target == null) return looking ? Status.FAILED : Status.RUNNING;
        }
        if (!body.walkTo(target)) return Status.RUNNING;
        Status st = act.on(target, level().getBlockState(target));
        if (st != Status.RUNNING) { skip.put(target, me.tickCount + 1200); target = null; }
        return Status.RUNNING;
    }

    /** Dig it out over as many ticks as it takes with the best tool; SUCCESS-like once gone. */
    private Status breakAt(BlockPos p) {
        if (!body.mineCell(p)) return Status.RUNNING;
        scanAt = 0;
        me.gain(task.job(), 1);
        return level().getBlockState(p).isAir() ? Status.RUNNING : Status.FAILED; // a claim or protection said no
    }

    private boolean ripe(BlockPos p, BlockState s) {
        if (!task.allows(idOf(s))) return false;
        if (s.getBlock() instanceof CropBlock c) return c.isMaxAge(s);
        return s.is(Blocks.NETHER_WART) && s.getValue(NetherWartBlock.AGE) == 3;
    }

    private Status harvestCrop(BlockPos p, BlockState s) {
        harvest(p, s);
        // The farming ability: a sweep takes the ripe neighbours too.
        if (me.progress().knows("farming"))
            for (Direction d : Direction.Plane.HORIZONTAL) { BlockPos n = p.relative(d); if (ripe(n, level().getBlockState(n))) harvest(n, level().getBlockState(n)); }
        scanAt = 0;
        return Status.RUNNING;
    }

    private void harvest(BlockPos p, BlockState s) {
        Block block = s.getBlock();
        me.swing(InteractionHand.MAIN_HAND);
        body.fakePlayer().gameMode.destroyBlock(p);
        if (!level().getBlockState(p).isAir()) return;
        body.absorbFresh(new AABB(p).inflate(3.0));
        // Replant with the matching seed, from what is carried (auto-loot just put it there) or off the ground.
        Item seed = block.asItem();
        boolean have = !me.inventory.removeItemType(seed, 1).isEmpty();
        for (ItemEntity ie : have ? List.<ItemEntity>of() : level().getEntitiesOfClass(ItemEntity.class, new AABB(p).inflate(2.0))) {
            if (!ie.isAlive() || !ie.getItem().is(seed)) continue;
            ie.getItem().shrink(1); if (ie.getItem().isEmpty()) ie.discard();
            have = true; break;
        }
        if (have) level().setBlock(p, block.defaultBlockState(), 3);
        me.gain("farm", 1);
    }

    private boolean besideStem(BlockPos p) {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            Block b = level().getBlockState(p.relative(d)).getBlock();
            if (b instanceof AttachedStemBlock || b instanceof StemBlock) return true;
        }
        return false;
    }

    /** Generic area harvest: candidate facts derived from the block, its
     *  sampled drops and neighbours; AreaHarvest decides. Ripe-age blocks
     *  replant at age 0 with their seed item (cocoa), everything else is
     *  broken with the right tool through the one dig path. */
    private Status harvestArea(Order o) {
        String job = o.job().replace("_", "");
        // Sampled drop facts for the family, once per call: which blocks
        // drop anything, and the max yield per item among family variants
        // (amethyst cluster vs buds).
        Map<String, Map<String, Double>> yields = new HashMap<>();
        Map<String, Double> familyMax = new HashMap<>();
        KnowledgeLoader.KNOWLEDGE.sourcesByItem().forEach((item, sources) -> {
            for (var src : sources) {
                if (src.kind() != Source.Kind.BLOCK) continue;
                yields.computeIfAbsent(src.id(), k -> new HashMap<>()).merge(item, src.yield(), Math::max);
            }
        });
        for (var e : yields.entrySet()) {
            if (!family(e.getKey(), job)) continue;
            e.getValue().forEach((item, y) -> familyMax.merge(item, y, Math::max));
        }
        return blocks(o, (p, s) -> {
            String blockId = idOf(s);
            var mine = yields.getOrDefault(blockId, Map.of());
            boolean maxYield = mine.entrySet().stream()
                    .anyMatch(e -> e.getValue() >= familyMax.getOrDefault(e.getKey(), 0.0));
            String path = blockId.substring(blockId.indexOf(':') + 1);
            boolean stemCounterpart = BuiltInRegistries.BLOCK.containsKey(Compat.id(blockId.substring(0, blockId.indexOf(':') + 1) + path + "_stem"))
                    || BuiltInRegistries.BLOCK.containsKey(Compat.id(blockId.substring(0, blockId.indexOf(':') + 1) + "attached_" + path + "_stem"));
            boolean half = s.getProperties().stream().anyMatch(pr -> pr.getName().equals("half"));
            boolean stacks = level().getBlockState(p.below()).is(s.getBlock()) || level().getBlockState(p.above()).is(s.getBlock());
            var facts = new dev.playertwo.core.work.AreaHarvest.Facts(
                    family(blockId, job) && o.allows(blockId),
                    !mine.isEmpty(),
                    KnowledgeLoader.ripe(s),
                    stacks && !half,
                    level().getBlockState(p.below()).is(s.getBlock()) && !level().getBlockState(p.below(2)).is(s.getBlock()),
                    stemCounterpart || path.endsWith("_stem"),
                    besideStem(p),
                    s.canBeReplaced() && s.getFluidState().isEmpty(),
                    s.getProperties().stream().anyMatch(pr -> pr.getName().equals("layers")),
                    s.isCollisionShapeFullBlock(level(), p),
                    maxYield);
            return dev.playertwo.core.work.AreaHarvest.decide(facts).harvest();
        }, (p, s) -> {
            var age = s.getProperties().stream()
                    .filter(pr -> pr instanceof net.minecraft.world.level.block.state.properties.IntegerProperty ip && ip.getName().equals("age"))
                    .map(pr -> (net.minecraft.world.level.block.state.properties.IntegerProperty) pr).findFirst();
            if (age.isEmpty()) return breakAt(p);
            body.fakePlayer().gameMode.destroyBlock(p);
            if (!level().getBlockState(p).isAir()) return Status.FAILED;
            body.absorbFresh(new AABB(p).inflate(2.0));
            String seed = KnowledgeLoader.seedItemFor(s.getBlock());
            if (seed != null && body.count(seed) > 0) {
                body.removeItems(seed, 1);
                level().setBlock(p, s.setValue(age.get(), 0), 3);
            }
            me.swing(InteractionHand.MAIN_HAND);
            me.gain(task.job(), 1);
            scanAt = 0;
            return Status.RUNNING;
        });
    }

    private static boolean family(String blockId, String job) {
        return blockId.substring(blockId.indexOf(':') + 1).replace("_", "").contains(job);
    }


    /** Only hives calmed by smoke from below are touched. */
    private Status honey(Order o) {
        boolean shears = body.count("minecraft:shears") > 0, bottle = body.count("minecraft:glass_bottle") > 0;
        if (!shears && !bottle) return fetch("minecraft:shears", "I need shears or glass bottles");
        return blocks(o, (p, s) -> s.getBlock() instanceof BeehiveBlock && s.getValue(BeehiveBlock.HONEY_LEVEL) >= 5 && CampfireBlock.isSmokeyPos(level(), p),
                (p, s) -> {
                    body.useOn(p, bottle ? "minecraft:glass_bottle" : "minecraft:shears");
                    body.absorbFresh(new AABB(p).inflate(2.0));
                    me.gain("honey", 1);
                    scanAt = 0;
                    return Status.SUCCESS;
                });
    }

    /** Take one from storage, else say what is missing. */
    private Status fetch(String id, String why) {
        if (body.stored().getOrDefault(id, 0) > 0) { body.withdraw(id, 1, body.count(id)); return Status.RUNNING; }
        return nothing(why);
    }

    private Status use(Order o) {
        if (o.filter().isEmpty()) return nothing("tell me which blocks: order only <block>");
        if (wait > 0) { wait--; body.patient(); return Status.RUNNING; }
        return blocks(o, (p, s) -> o.allows(idOf(s)), (p, s) -> {
            // A crank is turned over and over; anything else gets one click every few seconds.
            var fake = body.fakePlayer();
            fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            fake.gameMode.useItemOn(fake, level(), ItemStack.EMPTY, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(p), Direction.UP, p, false));
            me.swing(InteractionHand.MAIN_HAND);
            boolean crank = idOf(s).contains("crank");
            wait = crank ? 4 : 60;
            targetSince = me.tickCount;
            if (crank) return Status.RUNNING;
            skip.put(p, me.tickCount + 100);
            return Status.SUCCESS;
        });
    }

    // ---- trees ------------------------------------------------------------------------

    private String felling;
    private BlockPos fellingAt;
    private boolean tidying;

    private boolean treeBase(BlockPos p, BlockState s) {
        if (!s.is(BlockTags.LOGS) || !task.allows(idOf(s))) return false;
        BlockState below = level().getBlockState(p.below());
        if (!below.is(BlockTags.DIRT)) return false;
        // A real tree has leaves that grew there, not placed ones; this keeps the companion off log buildings.
        for (BlockPos q : BlockPos.betweenClosed(p.offset(-2, 1, -2), p.offset(2, 12, 2))) {
            BlockState l = level().getBlockState(q);
            if (l.is(BlockTags.LEAVES) && (!l.hasProperty(LeavesBlock.PERSISTENT) || !l.getValue(LeavesBlock.PERSISTENT))) return true;
        }
        return false;
    }

    private Status trees(Order o) {
        if (tidying) {
            if (body.tidyUp() == Status.RUNNING) return Status.RUNNING;
            tidying = false;
            plant(fellingAt, felling);
            felling = null; fellingAt = null; body.restrict(null);
            return Status.RUNNING;
        }
        if (felling == null) {
            boolean looking = me.tickCount >= scanAt;
            BlockPos base = find(o, this::treeBase);
            if (base == null) return looking ? (body.approachDrops() ? Status.RUNNING : Status.FAILED) : Status.RUNNING;
            felling = idOf(level().getBlockState(base));
            fellingAt = base;
            targetSince = me.tickCount;
            body.restrict(p -> Math.abs(p.getX() - base.getX()) <= 3 && Math.abs(p.getZ() - base.getZ()) <= 3 && p.getY() >= base.getY());
        }
        Status st = body.gather(felling, 1, new Source(Source.Kind.BLOCK, felling, 1, 1, null));
        if (st == Status.SUCCESS) { tidying = true; me.gain("trees", 3); }
        else if (st == Status.FAILED) { skip.put(fellingAt, me.tickCount + 2400); felling = null; fellingAt = null; body.restrict(null); }
        return Status.RUNNING;
    }

    private void plant(BlockPos at, String log) {
        if (at == null || !level().getBlockState(at).isAir()) return;
        String wood = log.replace("_log", "").replace("_wood", "").replace("_stem", "");
        for (String id : List.of(wood + "_sapling", wood + "_propagule")) {
            if (body.count(id) == 0 || !(item(id) instanceof net.minecraft.world.item.BlockItem bi)) continue;
            BlockState sapling = bi.getBlock().defaultBlockState();
            if (!sapling.canSurvive(level(), at) || !body.mayChange(at)) continue;
            level().setBlock(at, sapling, 3);
            body.removeItems(id, 1);
            return;
        }
    }

    // ---- fishing ----------------------------------------------------------------------

    private int biteAt;

    private Status fish(Order o) {
        int rod = me.inventory.find(s -> s.getItem() instanceof FishingRodItem);
        if (rod < 0) return fetch("minecraft:fishing_rod", "I need a fishing rod");
        BiPredicate<BlockPos, BlockState> water = (p, s) -> s.getFluidState().is(Fluids.WATER) && level().getBlockState(p.above()).isAir()
                && level().getFluidState(p.below()).is(Fluids.WATER);
        if (target == null) {
            boolean looking = me.tickCount >= scanAt;
            target = find(o, water);
            targetSince = me.tickCount; biteAt = 0;
            if (target == null) return looking ? nothing("there's no open water here") : Status.RUNNING;
        }
        if (me.distanceToSqr(Vec3.atCenterOf(target)) > 25) { body.walkTo(target); return Status.RUNNING; }
        me.getNavigation().stop();
        me.getLookControl().setLookAt(Vec3.atCenterOf(target));
        targetSince = me.tickCount;
        body.patient();
        ItemStack stack = me.inventory.getItem(rod);
        me.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, stack);
        if (biteAt == 0) {
            // About as long as a player waits for a bite; skill shortens it.
            int base = 200 + me.getRandom().nextInt(400);
            biteAt = me.tickCount + (int) (base / me.progress().workSpeed("fishing"));
            me.swing(InteractionHand.MAIN_HAND);
            me.playSound(SoundEvents.FISHING_BOBBER_THROW, 0.5f, 1f);
        }
        if (me.tickCount < biteAt) return Status.RUNNING;
        biteAt = 0;
        me.swing(InteractionHand.MAIN_HAND);
        me.playSound(SoundEvents.FISHING_BOBBER_SPLASH, 0.5f, 1f);
        for (ItemStack caught : Compat.fishingLoot(level(), Vec3.atCenterOf(target), stack)) body.keepOrDrop(caught);
        stack.setDamageValue(stack.getDamageValue() + 1);
        if (stack.getDamageValue() >= stack.getMaxDamage()) { stack.shrink(1); body.cleanEmpty(); }
        me.gain("fish", 2);
        me.gainXp(1 + me.getRandom().nextInt(6), "fishing");
        return Status.RUNNING;
    }

    // ---- animals ----------------------------------------------------------------------

    private <T extends LivingEntity> T nearest(Order o, Class<T> type, Predicate<T> want) {
        return level().getEntitiesOfClass(type, area(o), e -> e.isAlive() && e != (Object) me && !skip.containsKey(e.getUUID()) && want.test(e))
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
    }

    private boolean reach(LivingEntity e) {
        me.getLookControl().setLookAt(e);
        if (me.distanceToSqr(e) <= 6) { me.getNavigation().stop(); return true; }
        body.gotoEntity(e);
        return false;
    }

    /** Right-click an animal as a player would with one of {@code slot}, keeping whatever the hand ends up holding. */
    private boolean interact(LivingEntity e, int slot) {
        var fake = body.fakePlayer();
        ItemStack original = me.inventory.getItem(slot);
        boolean single = original.isDamageableItem();
        ItemStack held = single ? original : Compat.copyWithCount(original, 1);
        fake.setItemInHand(InteractionHand.MAIN_HAND, held);
        var result = fake.interactOn(e, InteractionHand.MAIN_HAND); // the whole player path: shearing is the item's doing on (Neo)Forge
        ItemStack after = fake.getItemInHand(InteractionHand.MAIN_HAND);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        if (!single && result.consumesAction()) {
            original.shrink(1);
            if (!after.isEmpty()) body.keepOrDrop(after);
        }
        // Anything else the interaction handed over went into the fake player's pockets.
        for (ItemStack s : fake.getInventory().items) if (!s.isEmpty()) { body.keepOrDrop(s.copy()); s.setCount(0); }
        body.cleanEmpty();
        me.swing(InteractionHand.MAIN_HAND);
        body.absorbFresh(e.getBoundingBox().inflate(3.0));
        return result.consumesAction();
    }

    private int slotOf(Item item) {
        return me.inventory.find(s -> s.is(item));
    }

    private Status shear(Order o) {
        int shears = slotOf(Items.SHEARS);
        if (shears < 0) return fetch("minecraft:shears", "I need shears");
        LivingEntity e = nearest(o, LivingEntity.class, x -> x instanceof Shearable s && s.readyForShearing() && o.allows(CompanionEntity.typeId(x)));
        if (e == null) return body.approachDrops() ? Status.RUNNING : Status.FAILED;
        if (!reach(e)) return Status.RUNNING;
        if (interact(e, shears)) me.gain("shear", 2);
        skip.put(e.getUUID(), me.tickCount + 600);
        return Status.RUNNING;
    }

    private Status milk(Order o) {
        int bucket = slotOf(Items.BUCKET);
        if (bucket < 0) return fetch("minecraft:bucket", "I need an empty bucket");
        LivingEntity e = nearest(o, Animal.class, x -> (x instanceof Cow || x instanceof Goat) && !x.isBaby() && o.allows(CompanionEntity.typeId(x)));
        if (e == null) return Status.FAILED;
        if (!reach(e)) return Status.RUNNING;
        if (interact(e, bucket)) me.gain("milk", 2);
        skip.put(e.getUUID(), me.tickCount + 2400);
        return Status.RUNNING;
    }

    private int foodFor(Animal a) {
        return me.inventory.find(a::isFood);
    }

    /** Pairs are fed until the herd is the size asked for. */
    private Status breed(Order o) {
        int limit = o.count() <= 4 ? 16 : o.count();
        Animal a = nearest(o, Animal.class, x -> !x.isBaby() && x.getAge() == 0 && x.canFallInLove() && o.allows(CompanionEntity.typeId(x)) && foodFor(x) >= 0
                && level().getEntitiesOfClass(Animal.class, area(o), y -> y.getType() == x.getType()).size() < limit
                && !level().getEntitiesOfClass(Animal.class, area(o), y -> y != x && y.getType() == x.getType() && !y.isBaby() && y.getAge() == 0).isEmpty());
        if (a == null) return Status.FAILED;
        if (!reach(a)) return Status.RUNNING;
        if (interact(a, foodFor(a))) { me.gain("breed", 2); body.absorbXp(a.getBoundingBox().inflate(3.0), "breeding"); }
        skip.put(a.getUUID(), me.tickCount + 1200);
        return Status.RUNNING;
    }

    /** Thin a herd down to the number to keep. Named and tamed animals are never touched. */
    private Status butcher(Order o) {
        int keep = Math.max(2, o.count() > 32 ? 4 : o.count());
        Animal a = nearest(o, Animal.class, x -> !x.isBaby() && !x.hasCustomName() && !(x instanceof TamableAnimal t && t.isTame()) && !x.isLeashed()
                && o.allows(CompanionEntity.typeId(x))
                && level().getEntitiesOfClass(Animal.class, area(o), y -> y.getType() == x.getType() && !y.isBaby()).size() > keep);
        if (a == null) return body.approachDrops() ? Status.RUNNING : Status.FAILED;
        body.fight(a);
        if (!a.isAlive()) me.gain("butcher", 2);
        return Status.RUNNING;
    }

    // ---- items, light, guard ------------------------------------------------------------

    private Status collect(Order o, BlockPos centre) {
        ItemEntity ie = level().getEntitiesOfClass(ItemEntity.class, area(o), e -> e.isAlive() && !skip.containsKey(e.getUUID())
                && o.allows(BuiltInRegistries.ITEM.getKey(e.getItem().getItem()).toString())).stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        if (ie == null) return Status.FAILED;
        if (me.distanceToSqr(ie) > 2) body.gotoEntity(ie);
        if (me.distanceToSqr(ie) <= 4 && !ie.hasPickUpDelay() && ++wait > 40) { skip.put(ie.getUUID(), me.tickCount + 600); wait = 0; }
        return Status.RUNNING;
    }

    private Status torch(Order o) {
        if (body.count("minecraft:torch") == 0) return fetch("minecraft:torch", "I'm out of torches");
        BiPredicate<BlockPos, BlockState> floor = (p, s) -> {
            BlockPos up = p.above();
            return s.isSolid() && level().getBlockState(up).isAir() && level().getBrightness(net.minecraft.world.level.LightLayer.BLOCK, up) < 4
                    && Blocks.TORCH.defaultBlockState().canSurvive(level(), up);
        };
        return blocks(o, floor, (p, s) -> {
            boolean placed = body.placeTorch(p.above());
            if (placed) me.gain("torch", 1);
            scanAt = 0;
            return placed ? Status.RUNNING : Status.FAILED;
        });
    }

    /** Hold the area: attack anything hostile in it, otherwise stand watch at its centre. */
    private Status guard(Order o) {
        Mob enemy = level().getEntitiesOfClass(Mob.class, area(o).inflate(2), m -> m.isAlive() && m instanceof Enemy)
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        if (enemy != null) { body.attack(enemy); if (!enemy.isAlive()) me.gain("guard", 3); return Status.RUNNING; }
        BlockPos c = WorldData.pos(o.at());
        if (me.blockPosition().distSqr(c) > 9) body.travel(c); else { me.getNavigation().stop(); body.patient(); }
        return Status.RUNNING;
    }

    // ---- moving items -----------------------------------------------------------------

    private List<BlockPos> containersAt(Spot at, int radius) { return Containers.around(level(), WorldData.pos(at), Math.max(1, radius), 4); }

    private int held(BlockPos p, String id) {
        var counts = Containers.counts(level(), p);
        return counts == null ? 0 : counts.getOrDefault(id, 0);
    }

    /**
     * Carry allowed items from the containers at {@code from} into those at {@code to}. With {@code level} above zero,
     * only until each destination holds that many of each filtered item.
     */
    private Status move(Order o, Spot from, Spot to, int keepAt) {
        if (from == null || to == null) return nothing("it needs a second place: order link <place>");
        if (!WorldData.here(level(), from) || !WorldData.here(level(), to)) return nothing("both places must be in this dimension");
        boolean fromIsArea = from.equals(o.at()), toIsArea = to.equals(o.at());
        List<BlockPos> sources = containersAt(from, fromIsArea ? o.radius() : 3), sinks = containersAt(to, toIsArea ? o.radius() : 3);
        sources.removeAll(sinks);
        if (sinks.isEmpty()) return nothing("there's no container at the destination");
        // Deliver what is carried first.
        me.inventory.unpack(s -> !s.isDamageableItem() && !Backpack.isBag(s) && o.allows(EntityBody.idOf(s)));
        for (BlockPos sink : sinks) {
            for (int i = 0; i < me.inventory.getContainerSize(); i++) {
                ItemStack s = me.inventory.getItem(i);
                if (s.isEmpty() || s.isDamageableItem() || !o.allows(EntityBody.idOf(s))) continue;
                int want = keepAt > 0 ? Math.min(s.getCount(), keepAt - held(sink, EntityBody.idOf(s))) : s.getCount();
                if (want <= 0) continue;
                if (!body.walkTo(sink)) return Status.RUNNING;
                int in = Platform.insert(level(), sink, Compat.copyWithCount(s, want));
                if (in == 0) continue;
                s.shrink(in); body.cleanEmpty();
                me.swing(InteractionHand.MAIN_HAND);
                me.gain("haul", 1);
                Containers.observe(level(), sink, me.dataOwner());
                return Status.RUNNING;
            }
        }
        if (body.freeSlots() == 0) return nothing("the destination is full");
        for (BlockPos source : sources) {
            var counts = Containers.counts(level(), source);
            if (counts == null) continue;
            for (var e : counts.entrySet()) {
                String id = e.getKey();
                if (!o.allows(id)) continue;
                int want = Math.min(e.getValue(), new ItemStack(item(id)).getMaxStackSize());
                if (keepAt > 0) {
                    int missing = 0;
                    for (BlockPos sink : sinks) missing = Math.max(missing, keepAt - held(sink, id));
                    want = Math.min(want, missing - body.count(id));
                } else if (sinks.stream().noneMatch(sink -> Platform.contents(level(), sink).stream().anyMatch(s -> s.isEmpty()
                        || EntityBody.qualifiedId(s).equals(id) && s.getCount() < s.getMaxStackSize()))) continue;
                if (want <= 0) continue;
                if (!body.walkTo(source)) return Status.RUNNING;
                ItemStack out = extractId(source, id, want);
                if (out.isEmpty()) continue;
                body.keepOrDrop(out);
                me.swing(InteractionHand.MAIN_HAND);
                Containers.observe(level(), source, me.dataOwner());
                return Status.RUNNING;
            }
        }
        return Status.FAILED;
    }

    /** The courier: loose items and containers at the source, all to the destination. */
    private Status haul(Order o) {
        if (o.link() == null) return nothing("it needs a destination: order link <place>");
        if (body.freeSlots() > 2 && me.blockPosition().distSqr(WorldData.pos(o.at())) <= Math.pow(o.radius() + 6, 2) && collect(o, WorldData.pos(o.at())) == Status.RUNNING) return Status.RUNNING;
        boolean carrying = false;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            carrying |= !s.isEmpty() && !s.isDamageableItem() && o.allows(EntityBody.idOf(s));
        }
        BlockPos end = WorldData.pos(carrying ? o.link() : o.at());
        if (me.blockPosition().distSqr(end) > 100) {
            if (!carrying && containersAt(o.at(), o.radius()).stream().allMatch(p -> { var c = Containers.counts(level(), p); return c == null || c.keySet().stream().noneMatch(o::allows); })) return Status.FAILED;
            body.travel(end); return Status.RUNNING;
        }
        return move(o, o.at(), o.link(), 0);
    }

    private BlockPos sortTo;
    private String sortItem;

    /** Gather scattered stacks: an item held in several containers moves to whichever already has the most of it. */
    private Status sort(Order o) {
        List<BlockPos> boxes = containersAt(o.at(), o.radius());
        if (sortItem != null && body.count(sortItem) > 0 && boxes.contains(sortTo)) {
            if (!body.walkTo(sortTo)) return Status.RUNNING;
            int in = 0;
            for (ItemStack chunk : body.takeStacks(sortItem, Math.min(body.count(sortItem), new ItemStack(item(sortItem)).getMaxStackSize()))) {
                int put = Platform.insert(level(), sortTo, chunk);
                in += put;
                if (put < chunk.getCount()) body.keepOrDrop(Compat.copyWithCount(chunk, chunk.getCount() - put));
            }
            if (in > 0) { me.gain("haul", 1); Containers.observe(level(), sortTo, me.dataOwner()); }
            sortItem = null;
            return Status.RUNNING;
        }
        sortItem = null;
        // Only ever towards the bigger pile (earlier container on a tie), so it can't go back and forth.
        for (int to = 0; to < boxes.size(); to++) {
            var there = Containers.counts(level(), boxes.get(to));
            if (there == null) continue;
            for (int from = 0; from < boxes.size(); from++) {
                var here = from == to ? null : Containers.counts(level(), boxes.get(from));
                if (here == null) continue;
                for (var e : here.entrySet()) {
                    String id = e.getKey();
                    int theirs = there.getOrDefault(id, 0), max = new ItemStack(item(id)).getMaxStackSize();
                    if (!o.allows(id) || body.count(id) > 0 || theirs == 0 || theirs < e.getValue() || theirs == e.getValue() && to > from) continue;
                    var slots = Platform.contents(level(), boxes.get(to));
                    if (slots.stream().noneMatch(s -> s.isEmpty() || EntityBody.qualifiedId(s).equals(id) && s.getCount() < s.getMaxStackSize())) continue;
                    if (!body.walkTo(boxes.get(from))) return Status.RUNNING;
                    ItemStack out = extractId(boxes.get(from), id, Math.min(e.getValue(), max));
                    if (out.isEmpty()) continue;
                    body.keepOrDrop(out);
                    Containers.observe(level(), boxes.get(from), me.dataOwner());
                    sortItem = id; sortTo = boxes.get(to);
                    return Status.RUNNING;
                }
            }
        }
        return Status.FAILED;
    }

    /** Keep the containers in the area stocked with each filtered item, from what's carried, the link or storage. */
    private Status keep(Order o) {
        if (o.filter().isEmpty()) return nothing("tell me which items: order only <item>");
        if (o.link() != null) return move(o, o.link(), o.at(), o.count());
        // A way into a network comes first: it can make what is short, which the other boxes around it can't.
        List<BlockPos> sinks = containersAt(o.at(), o.radius()).stream().sorted(Comparator.comparing((BlockPos p) -> !Platform.isNetwork(level(), p))).toList();
        if (sinks.isEmpty()) return nothing("there's no container there");
        for (String id : o.filter()) {
            if (!BuiltInRegistries.ITEM.containsKey(Compat.id(dev.playertwo.core.knowledge.Filled.base(id)))) continue;
            for (BlockPos sink : sinks) {
                int missing = o.count() - held(sink, id);
                if (missing <= 0) continue;
                if (body.count(id) > 0) {
                    if (!body.walkTo(sink)) return Status.RUNNING;
                    int in = 0;
                    for (ItemStack chunk : body.takeStacks(id, Math.min(Math.min(missing, body.count(id)), new ItemStack(item(id)).getMaxStackSize()))) {
                        int put = Platform.insert(level(), sink, chunk);
                        in += put;
                        if (put < chunk.getCount()) body.keepOrDrop(Compat.copyWithCount(chunk, chunk.getCount() - put));
                    }
                    if (in > 0) { me.gain("keep", 1); Containers.observe(level(), sink, me.dataOwner()); return Status.RUNNING; }
                    continue;
                }
                var elsewhere = WorldData.get(level().getServer()).storage(me.dataOwner()).holding(id, WorldData.spot(level(), me.blockPosition()), Logistics.RANGE)
                        .stream().map(WorldData::pos).filter(p -> !sinks.contains(p)).findFirst();
                if (elsewhere.isEmpty()) {
                    // A storage network may be able to make more by itself.
                    if (Platform.isNetwork(level(), sink) && Platform.networkCraft(level(), sink, item(id), missing, body.fakePlayer())) return Status.RUNNING;
                    body.fail("I've run out of " + id); continue;
                }
                if (!body.walkTo(elsewhere.get())) return Status.RUNNING;
                ItemStack out = extractId(elsewhere.get(), id, Math.min(missing, new ItemStack(item(id)).getMaxStackSize()));
                Containers.observe(level(), elsewhere.get(), me.dataOwner());
                if (out.isEmpty()) continue;
                body.keepOrDrop(out);
                return Status.RUNNING;
            }
        }
        return Status.FAILED;
    }

    /** The stand's fuel gauge (brews left), which the powder slot feeds and empties into. */
    private static int brewFuel(BrewingStandBlockEntity be) {
        try {
            var field = BrewingStandBlockEntity.class.getDeclaredField("fuel");
            field.setAccessible(true);
            return field.getInt(be);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return 1; // unreadable gauge: do not block brewing on a guess
        }
    }

    // ---- brewing ----------------------------------------------------------------------

    /** The filter lists the ingredients in order; carried bottles go in, then each ingredient, then out they come. */
    private Status brew(Order o) {
        if (o.filter().isEmpty()) return nothing("tell me the ingredients in order: order only <item>, <item>");
        BiPredicate<BlockPos, BlockState> stand = (p, s) -> level().getBlockEntity(p) instanceof BrewingStandBlockEntity;
        if (target == null) {
            boolean looking = me.tickCount >= scanAt;
            target = find(o, stand);
            if (target == null && body.count("minecraft:brewing_stand") > 0)
                target = body.placeStation(Blocks.BREWING_STAND, "minecraft:brewing_stand");
            if (target == null) return looking ? nothing("there's no brewing stand here and I'm not carrying one") : Status.RUNNING;
        }
        targetSince = me.tickCount;
        if (!body.walkTo(target)) return Status.RUNNING;
        if (!(level().getBlockEntity(target) instanceof BrewingStandBlockEntity be)) { target = null; return Status.RUNNING; }
        if (!be.getItem(3).isEmpty()) { body.patient(); return Status.RUNNING; } // brewing
        // Fuel is a prerequisite, fetched from storage before any ingredient is spent
        // into a stand that cannot brew: without blaze powder the ingredient sat in
        // the slot and the bottles came back out unbrewed. The prerequisite is the
        // fuel gauge, not the slot: the stand converts powder to gauge at once and
        // empties the slot, so demanding powder per cycle blocks brewing forever.
        if (be.getItem(4).isEmpty() && brewFuel(be) == 0 && body.count("minecraft:blaze_powder") == 0)
            return fetch("minecraft:blaze_powder", "I need blaze powder to fuel the brewing stand");
        if (be.getItem(4).isEmpty() && body.count("minecraft:blaze_powder") > 0) {
            be.setItem(4, me.inventory.removeItemType(Items.BLAZE_POWDER, 1));
        }
        boolean empty = be.getItem(0).isEmpty() && be.getItem(1).isEmpty() && be.getItem(2).isEmpty();
        if (empty) {
            brewStage = 0;
            int loaded = 0;
            for (int i; loaded < 3 && (i = me.inventory.find(s -> s.is(Items.POTION))) >= 0; )
                be.setItem(loaded++, me.inventory.removeItemNoUpdate(i));
            if (loaded == 0) return fetch("minecraft:potion", "I need bottles of water");
            be.setChanged();
            return Status.RUNNING;
        }
        if (brewStage < o.filter().size()) {
            String id = o.filter().get(brewStage);
            if (body.count(id) == 0) return fetch(id, "I need " + id);
            var ingredient = body.takeStacks(id, 1);
            be.setItem(3, ingredient.isEmpty() ? ItemStack.EMPTY : ingredient.remove(0));
            ingredient.forEach(body::keepOrDrop);
            be.setChanged();
            brewStage++;
            me.swing(InteractionHand.MAIN_HAND);
            return Status.RUNNING;
        }
        for (int i = 0; i < 3; i++) if (!be.getItem(i).isEmpty()) body.keepOrDrop(be.removeItemNoUpdate(i));
        be.setChanged();
        brewStage = 0;
        me.gain("brew", 5);
        return Status.RUNNING;
    }
}
