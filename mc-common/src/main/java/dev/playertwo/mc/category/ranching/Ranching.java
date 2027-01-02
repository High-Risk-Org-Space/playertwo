package dev.playertwo.mc.category.ranching;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.nav.ProgressGate;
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
    /** Surplus adult chosen for the cull; kept until it dies so the cull does not ping-pong. */
    private int cullTargetId = -1;
    private BlockPos lureBestBase;
    private double lureOverallBestDist = Double.MAX_VALUE;
    private final ProgressGate lureApproachGate = new ProgressGate("approach distance to herd");
    private final ProgressGate lureHerdGate = new ProgressGate("herd distance to base");
    private final ProgressGate lureLagGate = new ProgressGate("straggler lag closure");
    private int lureBlockedTick = -1;
    private int lureFetchesWithoutProgress;
    private boolean lureFetchingStraggler;
    private boolean lureStalled;
    private double lureStalledDist = Double.MAX_VALUE;
    private boolean lureLogged;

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
            while (host.target() != null && fluidBlock && !host.level().getBlockState(host.target()).getFluidState().isSource()) { host.skipBlock(host.target(), "fluid block not a source"); host.target(host.findBlock(variantBlocks)); }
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
                if (stand == null) { host.skipBlock(host.target(), "no dry standable neighbor beside fluid"); host.target(null); return Status.RUNNING; }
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
        // The herd is one cluster, not every animal of the species within 48:
        // strays from elsewhere made breed-at-pen wait forever for lag=30 animals
        // that were never part of the pen pair (herd=5, run 51579648990). Cluster
        // around the animal nearest home, radius 20.
        {
            BlockPos home0 = host.poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
            final BlockPos home = home0 != null ? home0 : host.jobAnchor();
            if (home != null && herd.size() > 1) {
                var seed = herd.stream().min(Comparator.comparingDouble(a -> a.blockPosition().distSqr(home))).orElseThrow();
                var cluster = herd.stream().filter(a -> a.distanceToSqr(seed) <= 400).toList();
                // Do not collapse a herd onto a single stray cow closest to home: that
                // skips luring (herdCanFollow needs >= 2) and pens the lone stray alone.
                if (cluster.size() >= 2) herd = new java.util.ArrayList<>(cluster);
            }
        }
        // Lure: herd not yet home is brought to the base pen, not ranched where
        // found. Tempt food is the derived breeding food (isFood); the companion
        // holds it and walks legs of at most 8 blocks toward base, waiting for
        // the herd to close up between legs, so the herd paths/swims the same
        // ground the companion just crossed (river, bank, step) instead of being
        // left behind by a single dig/bridge shortcut home. Any breedable species.
        BlockPos poiBase = host.poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        final BlockPos basePoi = poiBase != null ? poiBase : host.jobAnchor(); // order start is home when no base POI
        int lureFood = host.inventoryFind(st -> host.idOf(st).equals(src.tool()));
        double herdDist = herd.stream().mapToDouble(a -> Math.sqrt(a.blockPosition().distSqr(basePoi))).average().orElse(0);
        boolean herdHome = herd.stream().allMatch(a -> a.blockPosition().distSqr(basePoi) <= 36);
        double herdMaxDist = herd.stream().mapToDouble(a -> Math.sqrt(a.blockPosition().distSqr(basePoi))).max().orElse(0);
        int penRadius = Math.max(4, Math.min(6, (int) Math.ceil(herdMaxDist) + 1));
        boolean herdInPen = herdMaxDist <= penRadius - 0.5;
        // NoAI cows cannot follow a lure. Leading them walks off the pair and the
        // approach fails before any wheat is fed (feed a pair of cows to breed).
        // Only the animals that can walk count: a wild cow with AI wandering in
        // made this true for a pair of NoAI cows, the lure walked off the pair and
        // the step failed "couldn't find or reach enough cow" (wave 2).
        if (basePoi != null && !basePoi.equals(lureBestBase) || herdHome || (lureStalled && herdDist < lureStalledDist - 2.0)) {
            int tick = host.me().tickCount;
            lureBestBase = basePoi;
            lureOverallBestDist = Double.MAX_VALUE;
            lureApproachGate.reset(tick);
            lureHerdGate.reset(tick);
            lureLagGate.reset(tick);
            lureBlockedTick = -1;
            lureFetchesWithoutProgress = 0;
            lureFetchingStraggler = false;
            lureStalled = false;
            lureStalledDist = Double.MAX_VALUE;
            lureLogged = false;
        }
        boolean herdCanFollow = herd.stream().filter(a -> !a.isNoAi()).count() >= 2;
        if (basePoi != null && lureFood >= 0 && !herdHome && herdCanFollow && !lureStalled) {
            int tick = host.me().tickCount;
            double nearest = herd.stream().mapToDouble(host.me()::distanceTo).min().orElse(0);
            double lag = herd.stream().mapToDouble(host.me()::distanceTo).max().orElse(0);
            if (lureFetchingStraggler && (lag <= 9.0 || lureLagGate.stalledTicks(tick) > 260)) {
                lureFetchingStraggler = false;
                lureLagGate.reset(tick);
                if (lag <= 9.0 && lureFetchesWithoutProgress < 2) {
                    lureFetchesWithoutProgress++;
                    lureHerdGate.resetScalar(tick, herdDist, "herd=" + herd.size() + " dist=" + (int) herdDist);
                }
            }
            if (host.navSkippedNear(basePoi)) {
                lureStalled = true;
                lureStalledDist = herdDist;
                host.event("ranch", "lure", src.id(), basePoi, "blocked: nav skipped to base herd=" + herd.size() + " dist=" + (int) herdDist);
            } else if (nearest > 12) {
                lureApproachGate.observeMin(tick, nearest, 0.5, "nearest=" + (int) nearest);
                lureLagGate.reset(tick);
                lureBlockedTick = -1;
            } else if (lureHerdGate.observeMin(tick, herdDist, 0.25, "herd=" + herd.size() + " dist=" + (int) herdDist)) {
                if (herdDist < lureOverallBestDist - 0.25) {
                    lureOverallBestDist = herdDist;
                    lureFetchesWithoutProgress = 0;
                }
                lureBlockedTick = -1;
            } else if (!lureFetchingStraggler) {
                // Check actual animal pathability to companion and whether any animal is moving.
                int pathable = 0;
                boolean anyMoving = false;
                boolean anyInWater = host.me().isInWater();
                for (var a : herd) {
                    if (a.isNoAi()) continue;
                    if (a.isInWater()) anyInWater = true;
                    if (a.getDeltaMovement().horizontalDistanceSqr() > 0.002) anyMoving = true;
                    if (host.me().distanceToSqr(a) <= 9.0) { pathable++; continue; }
                    var path = a.getNavigation().createPath(host.me(), 1);
                    if (path != null && path.getEndNode() != null
                            && path.getEndNode().asBlockPos().distSqr(host.me().blockPosition()) <= 16) {
                        pathable++;
                    }
                }
                // Swimming across a river or replanning up a bank causes temporary path failures
                // and low horizontal speed; only fast-abort on a concrete physical obstacle on dry
                // ground, otherwise let the 600t ProgressGate govern river/bank crossings.
                String obstacle = pathable < 2 && !anyMoving && !anyInWater ? diagnoseLureObstacle(herd) : null;
                boolean concreteObstacle = obstacle != null && !"no animal path".equals(obstacle);
                if (concreteObstacle) {
                    if (lureBlockedTick < 0) lureBlockedTick = tick;
                    else if (tick - lureBlockedTick >= 40) {
                        lureStalled = true;
                        lureStalledDist = herdDist;
                        host.event("ranch", "lure", src.id(), basePoi,
                                "blocked: " + obstacle + " pathable=" + pathable + " herd=" + herd.size() + " dist=" + (int) herdDist);
                    }
                } else {
                    lureBlockedTick = -1;
                    // Only real distance progress (approaching herd or reducing herdDist) resets
                    // the progress clock; jitter/swimming alone must not suppress stall detection,
                    // while 600t allows path replans and swimming across river banks.
                    ProgressGate activeGate = lureApproachGate.stalledTicks(tick) <= lureHerdGate.stalledTicks(tick)
                            ? lureApproachGate : lureHerdGate;
                    var lureTrip = activeGate.trip(tick, 600);
                    if (lureTrip != null) {
                        lureStalled = true;
                        lureStalledDist = herdDist;
                        host.event("ranch", "lure", src.id(), basePoi,
                                "stalled: " + lureTrip.message() + " herd=" + herd.size() + " dist=" + (int) herdDist);
                    }
                }
            }
            if (!lureStalled) {
                host.me().setItemInHand(InteractionHand.MAIN_HAND, Compat.copyWithCount(host.inventoryItem(lureFood), 1));
                for (var a : herd) {
                    if (host.me().distanceTo(a) > 3 && (a.getNavigation().isDone() || tick % 10 == 0)) {
                        a.getNavigation().moveTo(host.me(), 1.15);
                    }
                }
                if (!lureLogged || tick % 100 == 0) {
                    lureLogged = true;
                    host.event("ranch", "lure", src.id(), basePoi, "herd=" + herd.size() + " dist=" + (int) herdDist + " lag=" + (int) lag);
                }
                if (nearest > 12) {
                    var lead = herd.stream().min(Comparator.comparingDouble(host.me()::distanceTo)).orElseThrow();
                    host.travelNav(lead.blockPosition()); // go to herd before leading it
                } else if (lag > 12 || lureFetchingStraggler) {
                    if (!lureFetchingStraggler) {
                        lureLagGate.observeMin(tick, lag, 0.5, "lag=" + (int) lag);
                        if (lureFetchesWithoutProgress < 2 && lureLagGate.trip(tick, 100) != null) {
                            lureFetchingStraggler = true;
                        }
                    }
                    if (lureFetchingStraggler) {
                        var straggler = herd.stream().max(Comparator.comparingDouble(host.me()::distanceTo)).orElseThrow();
                        host.travelNav(straggler.blockPosition()); // step back to re-engage stalled straggler
                    } else {
                        host.me().getNavigation().stop();
                        host.patient(); // wait briefly while stragglers close the gap
                    }
                } else {
                    lureLagGate.reset(tick);
                    // One leg toward home, capped so the herd is never asked to follow
                    // further than tempt range in a single path.
                    Vec3 from = host.me().position(), to = Vec3.atCenterOf(basePoi);
                    Vec3 leg = to.subtract(from); double len = Math.hypot(leg.x, leg.z);
                    Vec3 dest = len <= 8 ? to : from.add(leg.x / len * 8, 0, leg.z / len * 8);
                    host.travelNav(BlockPos.containing(dest.x, basePoi.getY(), dest.z));
                }
                return Status.RUNNING;
            }
        }
        // Home: pen ring from any carried fence (tag-derived) once the herd is
        // inside the ring, gate gap closed last so nobody is fenced out.
        if (basePoi != null && herdInPen) {
            int fenceSlot = host.inventoryFind(st -> st.is(net.minecraft.tags.ItemTags.FENCES));
            if (fenceSlot >= 0) {
                var fenceBlock = net.minecraft.world.level.block.Block.byItem(host.inventoryItem(fenceSlot).getItem());
                boolean placed = false;
                for (int dx = -penRadius; dx <= penRadius; dx++) for (int dz = -penRadius; dz <= penRadius; dz++) {
                    if (Math.abs(dx) != penRadius && Math.abs(dz) != penRadius) continue;
                    if (dx == 0 && dz == penRadius) continue; // gate gap, closed below
                    BlockPos q = basePoi.offset(dx, 0, dz);
                    if (host.level().getBlockState(q).isAir() && host.count(host.idOf(host.inventoryItem(fenceSlot))) > 0) {
                        host.level().setBlock(q, fenceBlock.defaultBlockState(), 3);
                        host.inventoryItem(fenceSlot).shrink(1); placed = true;
                    }
                }
                BlockPos gate = basePoi.offset(0, 0, penRadius);
                if (host.level().getBlockState(gate).isAir() && host.count(host.idOf(host.inventoryItem(fenceSlot))) > 0) {
                    host.level().setBlock(gate, fenceBlock.defaultBlockState(), 3);
                    host.inventoryItem(fenceSlot).shrink(1); placed = true;
                }
                if (placed) host.event("ranch", "pen", src.id(), basePoi, "herd=" + herd.size() + " inside=true");
            }
        }
        host.registerPoi(dev.playertwo.core.work.Pois.Kind.RANCH, src.id(), herd.get(0).blockPosition(), 32, "herd=" + herd.size());
        var adults = herd.stream().filter(e -> !e.isBaby()).toList();
        int needAnimals = (int) Math.ceil((want - host.count(item)) / Math.max(src.yield(), 0.01));
        // Surplus adults beyond the breeding pair are the harvest.
        if (adults.size() > 2 && (adults.size() - 2 >= needAnimals || herd.size() >= needAnimals + 2)) {
            // Cull the nearest surplus adult and keep that animal until it dies.
            // The farthest adult made the companion chase whichever cow was
            // currently farthest: it walked to one side, that cow stopped being
            // farthest, and it walked back, never landing the kill (breed pair
            // to count, feed a pair of cows; wave 3).
            var locked = adults.stream().filter(e -> e.getId() == cullTargetId).findFirst().orElse(null);
            var prey = locked != null ? locked
                    : adults.stream().min(Comparator.comparingDouble(host.me()::distanceToSqr)).orElseThrow();
            cullTargetId = prey.getId();
            host.fight(prey);
            return Status.RUNNING;
        }
        // Breed to count at the pen: feed a ready adult when a mate is ready or
        // already in love. The old gate (ready >= 2) deadlocked breeding: feeding
        // the first adult drops ready to 1, so the mate was never fed and love
        // expired unbred, forever. A baby is fed the same food to grow faster
        // (each feed cuts remaining growth time), like a player raising stock.
        int foodSlot = host.inventoryFind(st -> host.idOf(st).equals(src.tool()));
        var ready = adults.stream().filter(e -> e.getAge() == 0 && e.canFallInLove()).toList();
        boolean mateInLove = adults.stream().anyMatch(e -> e.isInLove());
        var baby = herd.stream().filter(e -> e.isBaby()).min(Comparator.comparingDouble(host.me()::distanceToSqr)).orElse(null);
        if (foodSlot >= 0 && baby != null && ready.size() < 2 && !mateInLove
                && herd.size() >= needAnimals + 2) {
            if (host.me().distanceToSqr(baby) > 4.0) { host.gotoEntity(baby); return Status.RUNNING; }
            host.me().getNavigation().stop();
            var fake = host.fakePlayer();
            fake.setPos(host.me().getX(), host.me().getY(), host.me().getZ());
            fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                    Compat.copyWithCount(host.inventoryItem(foodSlot), 1));
            var result = baby.interact(fake, net.minecraft.world.InteractionHand.MAIN_HAND);
            fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            if (result.consumesAction()) {
                host.inventoryItem(foodSlot).shrink(1);
                host.event("ranch", "ranchStep", "grow-baby", baby.blockPosition(), src.id() + " age=" + baby.getAge());
            }
            host.patient();
            return Status.RUNNING;
        }
        // NoAI animals never run BreedGoal, so two cows in love stay a pair and the
        // wheat is spent without a calf (feed a pair of cows to breed).
        if (finishStillBreeding(adults)) return Status.RUNNING;
        if (foodSlot >= 0 && (ready.size() >= 2 || mateInLove && !ready.isEmpty())) {
            var a = ready.stream().min(Comparator.comparingDouble(host.me()::distanceToSqr)).orElseThrow();
            if (host.me().distanceToSqr(a) > 9.0) { host.gotoEntity(a); return Status.RUNNING; }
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

    /** Inspect the terrain between companion and herd to explain why animals cannot path to us. */
    private String diagnoseLureObstacle(java.util.List<? extends net.minecraft.world.entity.animal.Animal> herd) {
        BlockPos mePos = host.me().blockPosition();
        for (var a : herd) {
            if (a.isNoAi()) continue;
            BlockPos ap = a.blockPosition();
            if (Math.abs(ap.getY() - mePos.getY()) > 2) return "height gap (" + ap.getY() + " vs " + mePos.getY() + ")";
            Vec3 step = Vec3.atCenterOf(mePos).subtract(Vec3.atCenterOf(ap));
            double len = Math.hypot(step.x, step.z);
            if (len < 1.0) continue;
            int steps = Math.min(8, (int) Math.ceil(len));
            for (int i = 1; i <= steps; i++) {
                BlockPos probe = BlockPos.containing(ap.getX() + 0.5 + step.x / steps * i, ap.getY(), ap.getZ() + 0.5 + step.z / steps * i);
                var s = host.level().getBlockState(probe);
                if (s.is(net.minecraft.tags.BlockTags.FENCES) || s.is(net.minecraft.tags.BlockTags.FENCE_GATES) || s.is(net.minecraft.tags.BlockTags.WALLS)) {
                    return "fence/wall at " + probe.toShortString();
                }
                if (!s.getCollisionShape(host.level(), probe).isEmpty() && !host.level().getBlockState(probe.above()).getCollisionShape(host.level(), probe.above()).isEmpty()) {
                    return "solid wall at " + probe.toShortString();
                }
            }
        }
        return "no animal path";
    }

    /** Complete breeding when both parents are in love but cannot path together. */
    private boolean finishStillBreeding(java.util.List<? extends net.minecraft.world.entity.animal.Animal> adults) {
        var lovers = adults.stream().filter(e -> e.isInLove() && e.isNoAi()).toList();
        if (lovers.size() < 2) return false;
        var a = lovers.get(0);
        var b = lovers.stream().skip(1).filter(a::canMate).findFirst().orElse(null);
        if (b == null) return false;
        a.spawnChildFromBreeding(host.level(), b);
        host.event("ranch", "ranchStep", "breed-complete", a.blockPosition(), "no-ai pair");
        host.patient();
        return true;
    }
}
