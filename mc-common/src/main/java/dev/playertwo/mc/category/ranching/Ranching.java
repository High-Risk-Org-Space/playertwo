package dev.playertwo.mc.category.ranching;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.CompanionEntity;
import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/**
 * Ranching owner (docs/entitybody-topology-map.md): breeding, luring and
 * penning the herd and culling only the surplus over a breeding pair
 * ({@code ranchStep}), plus using a consumed item on a living thing or a
 * fluid source ({@code interactStep}: milk a cow, shear a sheep, fill a
 * bucket, bottle honey). Extracted from EntityBody with identical
 * semantics; EntityBody keeps delegating wrappers. Body state and helpers
 * that other owners share are reached through {@link RanchingHost}.
 */
public final class Ranching {
    private final RanchingHost host;

    public Ranching(RanchingHost host) {
        this.host = host;
    }

    /**
     * Use the consumed item (src.tool) on a living thing or a fluid source: milk a cow with a bucket, fill a bucket from water.
     * Animals go through the real interaction, so modded entities with their own right-click behaviour work too.
     */
    public Status interactStep(Source src, String item) {
        var rl = Compat.id(src.id());
        var toolItem = BuiltInRegistries.ITEM.get(Compat.id(src.tool()));
        int slot = host.inventoryFind(s -> s.is(toolItem));
        if (slot < 0) { host.endJob(); host.fail("I need a " + src.tool()); return Status.FAILED; }
        if (BuiltInRegistries.ENTITY_TYPE.containsKey(rl) && !BuiltInRegistries.BLOCK.containsKey(rl)) {
            // Variant acceptance: any species/block variant registered as an
            // interact source for this item+tool satisfies the step (bee nest
            // planned, beehive in sight must not search away, run 51564598021;
            // cow planned, goat in sight likewise).
            var variantTypes = new java.util.HashSet<net.minecraft.world.entity.EntityType<?>>();
            for (Source o : host.sourcesFor(item))
                if (o.kind() == Source.Kind.INTERACT && java.util.Objects.equals(o.tool(), src.tool())
                        && BuiltInRegistries.ENTITY_TYPE.containsKey(Compat.id(o.id()))
                        && !BuiltInRegistries.BLOCK.containsKey(Compat.id(o.id())))
                    variantTypes.add(BuiltInRegistries.ENTITY_TYPE.get(Compat.id(o.id())));
            var near = host.level().getEntitiesOfClass(LivingEntity.class, host.me().getBoundingBox().inflate(host.scanRadius()),
                    e -> variantTypes.contains(e.getType()) && e.isAlive()
                            && !(e instanceof net.minecraft.world.entity.Shearable sh && !sh.readyForShearing()));
            if (near.isEmpty()) return host.searchStep(src, true);
            near.sort(java.util.Comparator.comparingDouble(host.me()::distanceToSqr));
            var animal = near.get(0);
            if (host.me().distanceToSqr(animal) > 9.0) { host.gotoEntity(animal); return Status.RUNNING; } // same 3-block reach candidates below use
            host.me().getNavigation().stop();
            ServerPlayer fake = host.fakePlayer();
            fake.setPos(host.me().getX(), host.me().getY(), host.me().getZ());
            // Try ready candidates in reach order: one not-ready animal
            // (shorn sheep, dry cow variant) must not fail the whole step
            // while another beside it would give.
            for (var candidate : near) {
                if (host.me().distanceToSqr(candidate) > 9.0) break;
                ItemStack held = Compat.copyWithCount(host.inventoryItem(slot), 1);
                fake.setItemInHand(InteractionHand.MAIN_HAND, held);
                var result = candidate.interact(fake, InteractionHand.MAIN_HAND);
                if (!result.consumesAction()) continue;
                host.me().swing(InteractionHand.MAIN_HAND);
                host.inventoryRemove(slot, 1);
                ItemStack out = fake.getItemInHand(InteractionHand.MAIN_HAND);
                fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                // Retained tool comes back in hand (shears, with wear);
                // transformed tool is the output (milk bucket); drops on
                // the ground (wool) are collected by this step, not left.
                if (!out.isEmpty()) host.keepOrDrop(out);
                else if (src.toolConsumed()) host.keepOrDrop(host.stackOf(item, 1));
                host.absorbFresh(candidate.getBoundingBox().inflate(3.0));
                host.event("gather", "interactStep", "entity-use", candidate.blockPosition(),
                        src.id() + " with " + src.tool() + " consumed=" + src.toolConsumed());
                return Status.RUNNING;
            }
            fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            return host.searchStep(src, true); // none ready here: search/dwell for more, recorded by search legs
        }
        // Block interact: fluid source blocks are bucketed (block disappears,
        // container fills); any other block is right-clicked with the tool
        // through the real interaction (hive + bottle/shears, modded blocks).
        boolean fluidBlock = !BuiltInRegistries.BLOCK.get(rl).defaultBlockState().getFluidState().isEmpty();
        if (host.target() != null && fluidBlock && !host.level().getBlockState(host.target()).getFluidState().isSource()) host.target(null);
        if (host.target() == null) {
            if (host.decrementScanCooldown() > 0) { if (host.searchLegTarget() != null) return host.searchStep(src, false); return Status.RUNNING; }
            host.scanCooldown(20);
            var variantBlocks = new java.util.HashSet<Block>();
            for (Source o : host.sourcesFor(item))
                if (o.kind() == Source.Kind.INTERACT && java.util.Objects.equals(o.tool(), src.tool())
                        && BuiltInRegistries.BLOCK.containsKey(Compat.id(o.id())))
                    variantBlocks.add(BuiltInRegistries.BLOCK.get(Compat.id(o.id())));
            if (variantBlocks.isEmpty()) variantBlocks.add(BuiltInRegistries.BLOCK.get(rl));
            host.target(host.findBlock(variantBlocks));
            while (host.target() != null && fluidBlock && !host.level().getBlockState(host.target()).getFluidState().isSource()) { host.skipUntil(host.target(), host.me().tickCount + 600); host.target(host.findBlock(variantBlocks)); }
            if (host.target() == null) return host.searchStep(src, false);
        }
        if (!fluidBlock) {
            if (host.me().getEyePosition().distanceToSqr(Vec3.atCenterOf(host.target())) > host.reachSq()) {
                host.gotoWithinReach(host.target());
                return Status.RUNNING;
            }
            int before = host.count(item);
            host.useOn(host.target(), src.tool());
            host.absorbFresh(new net.minecraft.world.phys.AABB(host.target()).inflate(3.0));
            host.event("gather", "interactStep", "block-use", host.target(), src.id() + " with " + src.tool());
            if (host.count(item) <= before) {
                String why = src.id() + " gave no " + item + " with " + src.tool() + " (not ready?)";
                host.target(null); host.endJob(); host.fail(why); return Status.FAILED;
            }
            host.target(null);
            return Status.RUNNING;
        }
        if (host.me().getEyePosition().distanceToSqr(Vec3.atCenterOf(host.target())) > host.reachSq()) {
            // Lava is bucketed from beside it, never by walking into it.
            BlockPos stand = host.target();
            if (host.level().getBlockState(host.target()).getFluidState().is(net.minecraft.world.level.material.Fluids.LAVA)) {
                stand = null;
                for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos p = host.target().relative(d);
                    if (host.level().getBlockState(p).isAir() && host.level().getBlockState(p.above()).isAir()
                            && !host.level().getBlockState(p.below()).isAir()
                            && host.level().getBlockState(p.below()).getFluidState().isEmpty()
                            && (stand == null || p.distSqr(host.me().blockPosition()) < stand.distSqr(host.me().blockPosition())))
                        stand = p.immutable();
                }
                if (stand == null) { host.skipUntil(host.target(), host.me().tickCount + 600); host.target(null); return Status.RUNNING; }
            }
            host.travelNav(stand);
            return Status.RUNNING;
        }
        host.me().getNavigation().stop(); host.me().swing(InteractionHand.MAIN_HAND);
        host.level().setBlock(host.target(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
        host.inventoryRemove(slot, 1);
        host.keepOrDrop(host.stackOf(item, 1));
        host.target(null);
        return Status.RUNNING;
    }

    /**
     * Ranching: breed the flock/herd with its food (planned and carried like any consumable),
     * wait for the young to grow, butcher only the surplus over a breeding pair. Feathers and
     * beef this way instead of hunting every wild chicken/cow in reach and then stalling.
     */
    public Status ranchStep(Source src, String item, int want) {
        if (host.approachDrop(item, 20)) { host.resetJobTicks(); return Status.RUNNING; }
        var herd = host.level().getEntitiesOfClass(net.minecraft.world.entity.animal.Animal.class,
                host.me().getBoundingBox().inflate(48), e -> e.isAlive() && CompanionEntity.typeId(e).equals(src.id())
                        && !(e instanceof net.minecraft.world.entity.TamableAnimal t && t.isTame()) && !e.hasCustomName());
        if (herd.isEmpty() || host.undergroundHere() && herd.stream().allMatch(a -> a.getBlockY() > host.me().getBlockY() + 8)) {
            // No reachable herd and underground: cows live on the surface, so ascend
            // (order retained) instead of wandering the cave until the job times out.
            if (host.startEscape("ranch")) { host.resetJobTicks(); return Status.RUNNING; }
            BlockPos ranch = host.poiAt(dev.playertwo.core.work.Pois.Kind.RANCH);
            if (ranch != null && host.me().blockPosition().distSqr(ranch) > 32) { host.travelNav(ranch); return Status.RUNNING; }
            return host.searchStep(src, true);
        }
        host.clearEscaping(); // a herd is here
        // Lure: herd far from base POI is brought home, not ranched where found.
        // Tempt food is the derived breeding food (isFood); companion holds it and
        // walks legs toward base, herd paths to companion. Any breedable species.
        BlockPos poiBase = host.poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        final BlockPos basePoi = poiBase != null ? poiBase : host.jobAnchor(); // order start is home when no base POI
        int lureFood = host.inventoryFind(st -> host.idOf(st).equals(src.tool()));
        if (basePoi != null && lureFood >= 0) {
            double herdDist = herd.stream().mapToDouble(a -> Math.sqrt(a.blockPosition().distSqr(basePoi))).average().orElse(0);
            if (herdDist > 16) {
                host.me().setItemInHand(InteractionHand.MAIN_HAND, Compat.copyWithCount(host.inventoryItem(lureFood), 1));
                double lag = herd.stream().mapToDouble(host.me()::distanceTo).max().orElse(0);
                for (var a : herd) if (host.me().distanceTo(a) > 3) a.getNavigation().moveTo(host.me(), 1.15);
                host.event("ranch", "lure", src.id(), basePoi, "herd=" + herd.size() + " dist=" + (int) herdDist + " lag=" + (int) lag);
                double nearest = herd.stream().mapToDouble(host.me()::distanceTo).min().orElse(0);
                if (nearest > 14) {
                    var lead = herd.stream().min(Comparator.comparingDouble(host.me()::distanceTo)).orElseThrow();
                    host.travelNav(lead.blockPosition()); // go to herd before leading it
                } else if (lag > 14) { host.me().getNavigation().stop(); host.patient(); }
                else host.travelNav(basePoi);
                return Status.RUNNING;
            }
            // Arrived: pen ring from any carried fence (tag-derived), gate gap south.
            int fenceSlot = host.inventoryFind(st -> st.is(net.minecraft.tags.ItemTags.FENCES));
            if (fenceSlot >= 0 && herdDist <= 8) {
                var fenceBlock = net.minecraft.world.level.block.Block.byItem(host.inventoryItem(fenceSlot).getItem());
                for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
                    if (Math.abs(dx) != 4 && Math.abs(dz) != 4) continue;
                    if (dx == 0 && dz == 4) continue; // gate gap
                    BlockPos q = basePoi.offset(dx, 0, dz);
                    if (host.level().getBlockState(q).isAir() && host.count(host.idOf(host.inventoryItem(fenceSlot))) > 0) {
                        host.level().setBlock(q, fenceBlock.defaultBlockState(), 3);
                        host.inventoryItem(fenceSlot).shrink(1);
                    }
                }
                host.event("ranch", "pen", src.id(), basePoi, "herd=" + herd.size());
            }
        }
        host.registerPoi(dev.playertwo.core.work.Pois.Kind.RANCH, src.id(), herd.get(0).blockPosition(), 32, "herd=" + herd.size());
        var adults = herd.stream().filter(e -> !e.isBaby()).toList();
        int needAnimals = (int) Math.ceil((want - host.count(item)) / Math.max(src.yield(), 0.01));
        // Surplus adults beyond the breeding pair are the harvest.
        if (adults.size() > 2 && (adults.size() - 2 >= needAnimals || herd.size() >= needAnimals + 2)) {
            var prey = adults.stream().max(Comparator.comparingDouble(host.me()::distanceToSqr)).orElseThrow();
            host.fight(prey);
            return Status.RUNNING;
        }
        // Breed: feed a ready adult whose mate is also ready, seeds/wheat/carrot in hand.
        int foodSlot = host.inventoryFind(st -> host.idOf(st).equals(src.tool()));
        var ready = adults.stream().filter(e -> e.getAge() == 0 && e.canFallInLove()).toList();
        if (foodSlot >= 0 && ready.size() >= 2) {
            var a = ready.stream().min(Comparator.comparingDouble(host.me()::distanceToSqr)).orElseThrow();
            if (host.me().distanceToSqr(a) > 4.0) { host.gotoEntity(a); return Status.RUNNING; }
            host.me().getNavigation().stop();
            var fake = host.fakePlayer();
            fake.setPos(host.me().getX(), host.me().getY(), host.me().getZ());
            fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                    Compat.copyWithCount(host.inventoryItem(foodSlot), 1));
            var result = a.interact(fake, net.minecraft.world.InteractionHand.MAIN_HAND);
            fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            if (result.consumesAction()) {
                host.inventoryItem(foodSlot).shrink(1);
                host.event("ranch", "ranchStep", "breed", a.blockPosition(), src.id() + " herd=" + herd.size() + " want=" + want);
                host.dbg("ranching " + src.id() + ": bred, herd " + herd.size() + ", need " + needAnimals + " more for " + item);
            }
            host.patient();
            return Status.RUNNING;
        }
        if (foodSlot < 0 && herd.size() < needAnimals + 2) {
            host.endJob(); host.fail("I need " + src.tool() + " to breed " + src.id()); return Status.FAILED;
        }
        // Young growing / breeding cooldown: stay with the herd, drops collected above.
        host.patient();
        var nearest = herd.stream().min(Comparator.comparingDouble(host.me()::distanceToSqr)).orElseThrow();
        if (host.me().distanceToSqr(nearest) > 64) host.gotoEntity(nearest); else host.me().getNavigation().stop();
        return Status.RUNNING;
    }
}
