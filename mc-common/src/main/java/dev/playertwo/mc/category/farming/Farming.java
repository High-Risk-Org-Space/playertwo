package dev.playertwo.mc.category.farming;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.KnowledgeLoader;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Farming owner (docs/entitybody-topology-map.md): grow plants — tree felling
 * from the foot, replanting saplings and waiting for them, and quantified crop
 * growing (harvest, light, bonemeal, plant). Also the vein continuation lookup
 * the map assigns here. Extracted from EntityBody with identical semantics;
 * EntityBody keeps delegating wrappers. Body state and helpers that other
 * owners still share are reached through {@link FarmingHost}.
 */
public final class Farming {
    private final FarmingHost host;
    private String growWatchKey;
    private long growBestProgress;
    private int growProgressTick;

    public Farming(FarmingHost host) {
        this.host = host;
    }

    private ServerLevel level() {
        return host.level();
    }

    /** Aiming at any log of a tree means starting at its foot. */
    public void aimAtTrunk() {
        if (host.target() == null || !level().getBlockState(host.target()).is(BlockTags.LOGS)) return;
        if (!host.tree().contains(host.target())) {
            Set<BlockPos> found = host.grownTree(host.target());
            if (found.isEmpty()) return;
            host.tree().clear(); host.tree().addAll(found); host.treeRetries(0); host.treeModIdle(false);
            BlockPos foot0 = host.footOfTree();
            if (foot0 != null) { host.replantAt(foot0); host.replantLog(BuiltInRegistries.BLOCK.getKey(level().getBlockState(foot0).getBlock()).toString()); host.plantedTick(-1); }
        }
        BlockPos foot = host.footOfTree();
        if (foot != null) {
            host.target(foot);
            if (host.treeFoot() == null || foot.getY() <= host.treeFoot().getY()) {
                host.treeFoot(foot);
                host.treeSpecies(BuiltInRegistries.BLOCK.getKey(level().getBlockState(foot).getBlock()).getPath()
                        .replace("_log", "").replace("_stem", "").replace("stripped_", ""));
            }
        }
    }

    /**
     * Default after felling: put a sapling back where the tree stood (same species if
     * carried or dropped by the leaves, else any sapling), so the forest regrows.
     */
    public boolean replantTree() {
        BlockPos foot = host.treeFoot();
        host.treeFoot(null);
        if (foot == null || !level().getBlockState(foot).isAir()) return false;
        var ground = level().getBlockState(foot.below());
        if (!ground.is(BlockTags.DIRT)) return false;
        host.absorbFresh(new net.minecraft.world.phys.AABB(foot).inflate(4.0));
        int slot = host.inventoryFind(st -> dev.playertwo.mc.category.perception.Recognition.idOf(st).contains(host.treeSpecies() == null ? "" : host.treeSpecies())
                && (dev.playertwo.mc.category.perception.Recognition.idOf(st).endsWith("_sapling") || dev.playertwo.mc.category.perception.Recognition.idOf(st).endsWith("_propagule")));
        if (slot < 0) slot = host.inventoryFind(st -> dev.playertwo.mc.category.perception.Recognition.idOf(st).endsWith("_sapling") || dev.playertwo.mc.category.perception.Recognition.idOf(st).endsWith("_propagule"));
        if (slot < 0) return false;
        var sapling = host.inventoryGet(slot).getItem();
        Block block = Block.byItem(sapling);
        if (block == net.minecraft.world.level.block.Blocks.AIR) return false;
        host.inventoryGet(slot).shrink(1);
        level().setBlock(foot, block.defaultBlockState(), 3);
        host.registerPoi(dev.playertwo.core.work.Pois.Kind.FARM, "trees", foot, 32, dev.playertwo.mc.category.perception.Recognition.idOf(new ItemStack(sapling)));
        host.event("farm", "replantTree", "plant", foot, dev.playertwo.mc.category.perception.Recognition.idOf(new ItemStack(sapling)));
        host.dbg("replanted " + dev.playertwo.mc.category.perception.Recognition.idOf(new ItemStack(sapling)) + " at " + foot.toShortString());
        return false; // planted in one tick; tidying continues
    }

    public boolean treeModActs(ItemStack tool) {
        if (host.treeModIdle()) return false;
        if (host.modLoaded("treechop")) return true;
        return tool.getItem() instanceof net.minecraft.world.item.AxeItem && (host.modLoaded("fallingtree") || host.modLoaded("treeharvester"));
    }

    /** The foot has just been cut: bring down the rest, unless a tree mod already has. */
    public void fell(ServerPlayer fake, BlockPos cut, boolean byMod) {
        int before = host.tree().size();
        host.tree().remove(cut);
        host.tree().removeIf(p -> !level().getBlockState(p).is(BlockTags.LOGS));
        if (byMod) {
            // Installed but did nothing (switched off, tree too big for it...): do it ourselves from here on.
            if (before > 1 && host.tree().size() == before - 1) host.treeModIdle(true);
            return;
        }
        for (BlockPos p : List.copyOf(host.tree())) {
            BlockState s = level().getBlockState(p);
            if (!host.mayBreak(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString())) { host.tree().remove(p); continue; }
            fake.setItemInHand(InteractionHand.MAIN_HAND, host.equipBestTool(s));
            fake.gameMode.destroyBlock(p);
            host.cleanEmpty();
            if (level().getBlockState(p).isAir()) host.tree().remove(p);
        }
    }

    /** Whatever is left of the tree, log by log. RUNNING until it is all down or truly out of reach. */
    public Status finishTree() {
        host.tree().removeIf(p -> !level().getBlockState(p).is(BlockTags.LOGS) && !p.equals(host.chopping()));
        if (host.tree().isEmpty()) { tryReplant(); return Status.SUCCESS; }
        BlockPos next = host.footOfTree();
        if (next == null) {
            if (host.treeRetries() < 1 && !host.scaffold().isEmpty()) { host.tearDownScaffold(); return Status.RUNNING; } // keep RUNNING when teardown finishes so skipUntil retry runs next tick
            if (host.treeRetriesPostInc() < 1) { host.tree().forEach(host::unskip); return Status.RUNNING; }
            host.say("I couldn't reach the rest of that tree."); host.tree().clear();
            return Status.SUCCESS;
        }
        if (next.distSqr(host.me().blockPosition()) > 48 * 48) { host.tree().clear(); return Status.SUCCESS; } // led far away since
        if (!next.equals(host.target())) { host.target(next); host.detour(null); host.resetMining("vein", "next vein block"); host.bestDist(Double.MAX_VALUE); host.noProgress(0); }
        String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(next).getBlock()).toString();
        if (host.mineStep(new Source(Source.Kind.BLOCK, id, 1, 1, null)) == Status.FAILED) host.tree().clear();
        return Status.RUNNING;
    }

    /**
     * A felled tree is a renewable supply, not a one-off: collect the saplings its leaves
     * drop and replant at the foot, the way a player does. Returns true while a planted
     * sapling is growing there. Leaves decay after the logs go, so this is retried on
     * later log gathers, not only at fell time.
     */
    public boolean tryReplant() {
        if (host.replantAt() == null || host.replantLog() == null) return false;
        String wood = host.replantLog().replace("_log", "").replace("_wood", "").replace("_stem", "");
        for (String id : List.of(wood + "_sapling", wood + "_propagule")) {
            var block = BuiltInRegistries.BLOCK.get(Compat.id(id));
            if (!block.defaultBlockState().isAir() && level().getBlockState(host.replantAt()).is(block)) return true; // already planted, growing
        }
        if (!level().getBlockState(host.replantAt()).isAir()) return false;
        // Break the remaining canopy ourselves: its leaves drop the saplings, and waiting
        // for decay loses them to despawn at high tick rates.
        for (BlockPos q : BlockPos.betweenClosed(host.replantAt().offset(-3, 1, -3), host.replantAt().offset(3, 9, 3))) {
            if (level().getBlockState(q).is(BlockTags.LEAVES) && host.mayChange(q)) {
                host.fakePlayer().gameMode.destroyBlock(q);
                host.absorbFresh(new net.minecraft.world.phys.AABB(q).inflate(3.0));
            }
        }
        // Saplings the decaying leaves dropped near the foot, however old.
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(host.replantAt()).inflate(6.0, 4.0, 6.0),
                e -> e.isAlive() && (dev.playertwo.mc.category.perception.Recognition.idOf(e.getItem()).endsWith("_sapling") || dev.playertwo.mc.category.perception.Recognition.idOf(e.getItem()).endsWith("_propagule")))) {
            ItemStack rest = host.inventoryStow(ie.getItem().copy());
            if (rest.isEmpty()) ie.discard(); else ie.setItem(rest);
        }
        // Plant every sapling the canopy dropped, spaced around the foot: whichever grows
        // first is the next tree, and the rest are the stand after it.
        boolean planted = false;
        for (String id : List.of(wood + "_sapling", wood + "_propagule")) {
            var item = BuiltInRegistries.ITEM.get(Compat.id(id));
            if (!(item instanceof net.minecraft.world.item.BlockItem bi)) continue;
            BlockState sapling = bi.getBlock().defaultBlockState();
            for (BlockPos at : List.of(host.replantAt(), host.replantAt().offset(2, 0, 0), host.replantAt().offset(-2, 0, 0),
                    host.replantAt().offset(0, 0, 2), host.replantAt().offset(0, 0, -2), host.replantAt().offset(2, 0, 2))) {
                if (host.count(id) == 0) break;
                if (!level().getBlockState(at).isAir() || !sapling.canSurvive(level(), at) || !host.mayChange(at)) continue;
                level().setBlock(at, sapling, 3);
                host.removeItems(id, 1);
                planted = true;
                host.dbg("replanted " + id + " at " + at.toShortString());
            }
        }
        if (planted && host.plantedTick() < 0) host.plantedTick(host.me().tickCount);
        return planted;
    }

    /** No log in sight, but our replanted sapling is growing: wait for it, bounded, instead of wandering off. */
    public boolean waitingForTree(Block wantedLog) {
        // Only wait for a tree that can satisfy this job: waiting on a replanted
        // birch for an oak_log gather stood in place 14249 ticks in a birch forest
        // while the shelter cap burned (build run 51176672608). A different
        // species means search/fail/replan to the species that is actually here.
        if (host.replantLog() == null) return false;
        Block replantBlock = BuiltInRegistries.BLOCK.get(Compat.id(host.replantLog()));
        if (!replantBlock.equals(wantedLog) && !host.wanted().contains(replantBlock)) return false;
        // Waiting is one search option, not a substitute for searching: a player
        // chops another tree while the sapling grows. Cap continuous waiting,
        // then wander search resumes; growth also stalls at dusk/in shade, so an
        // unbounded wait burned 13567 ticks of base kit (build 51177696889).
        if (host.me().tickCount < host.treeWaitCooldownUntil()) return false;
        if (host.treeWaitStartTick() < 0) host.treeWaitStartTick(host.me().tickCount);
        if (host.me().tickCount - host.treeWaitStartTick() > 2400) {
            host.treeWaitStartTick(-1);
            host.treeWaitCooldownUntil(host.me().tickCount + 4800);
            host.dbg("sapling at " + host.replantAt().toShortString() + " not grown yet: searching other trees meanwhile");
            return false;
        }
        if (!tryReplant()) { host.treeWaitStartTick(-1); return false; }
        host.patient(); host.pendingAbort(false); // standing by a growing tree is the work
        if (host.plantedTick() < 0) host.plantedTick(host.me().tickCount);
        // Clear the old canopy over the sapling: shade stops growth, and its leaves drop more saplings.
        for (int y = 1; y <= 8; y++) {
            BlockPos above = host.replantAt().above(y);
            if (level().getBlockState(above).is(BlockTags.LEAVES) && host.mayChange(above)) {
                host.fakePlayer().gameMode.destroyBlock(above);
                host.absorbFresh(new net.minecraft.world.phys.AABB(above).inflate(3.0));
            }
        }
        if (host.me().tickCount - host.plantedTick() > 20 * 1800) {
            host.dbg("replanted sapling at " + host.replantAt().toShortString() + " still not grown: state=" + level().getBlockState(host.replantAt())
                    + " light=" + level().getMaxLocalRawBrightness(host.replantAt()) + " below=" + level().getBlockState(host.replantAt().below())
                    + " gameTime=" + level().getGameTime() + " waitedTicks=" + (host.me().tickCount - host.plantedTick()));
            host.replantAt(null); host.plantedTick(-1); return false;
        }
        return true;
    }

    /** The nearest block of the same ore touching the vein we're on that we haven't given up on. */
    public BlockPos nextOfVein() {
        BlockPos best = null; double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(host.veinAnchor().offset(-2, -2, -2), host.veinAnchor().offset(2, 2, 2))) {
            if (!level().getBlockState(q).is(host.veinBlock()) || host.isSkipped(q) || !host.exposed(q) || host.unsafe(q)) continue;
            double d = q.distSqr(host.me().blockPosition());
            if (d < bd) { bd = d; best = q.immutable(); }
        }
        return best;
    }

    /**
     * Quantified crop production for a Gather step: harvest ripe {@code src} crop,
     * plant its seed (obtained by the planner) on farmland / tilled waterside soil,
     * wait for ripening, until {@code want} more of {@code item} are carried.
     * One source in the planner's cost order, not a vague farm order.
     */
    public Status growStep(Source src, String item, int want) {
        if (host.approachDrops()) return Status.RUNNING;
        Block cropBlock = BuiltInRegistries.BLOCK.get(Compat.id(src.id()));
        // Self-seeded crops (potato, carrot, sweet berries) temporarily leave the inventory
        // when planted; clamping at 0 keeps growing crops counted toward plantTarget so the
        // companion stays patient() while waiting instead of tripping the STUCK watchdog.
        int have = Math.max(0, host.count(item) - host.jobBaseline());
        BlockPos c = host.me().blockPosition();
        BlockPos ripe = null; int growing = 0; int maxAge = -1; int totalAge = 0; boolean anyPotentiallyLit = false; double bestD = Double.MAX_VALUE;
        BlockPos darkest = null; int darkestLight = 99;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -host.scanRadius(); x <= host.scanRadius(); x++) for (int y = -4; y <= 4; y++) for (int z = -host.scanRadius(); z <= host.scanRadius(); z++) {
            m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
            var st = level().getBlockState(m);
            if (!st.is(cropBlock)) continue;
            if (KnowledgeLoader.ripe(st)) {
                double d = x * x + y * y + z * z;
                if (d < bestD) { bestD = d; ripe = m.immutable(); }
            } else { growing++;
                int age = host.ageValue(st);
                maxAge = Math.max(maxAge, age);
                totalAge += Math.max(0, age);
                if (level().getRawBrightness(m, 0) >= 9) anyPotentiallyLit = true;
                int eff = level().getRawBrightness(m, level().getSkyDarken());
                if (eff < darkestLight) { darkestLight = eff; darkest = m.immutable(); } }
        }
        if (ripe != null) {
            if (host.me().getEyePosition().distanceToSqr(Vec3.atCenterOf(ripe)) > host.reachSq()) { host.gotoWithinReach(ripe); return Status.RUNNING; }
            host.me().getNavigation().stop(); host.me().swing(InteractionHand.MAIN_HAND);
            host.fakePlayer().gameMode.destroyBlock(ripe);
            host.absorbFresh(new net.minecraft.world.phys.AABB(ripe).inflate(3.0));
            // Replant the same plot while more are still wanted and a seed is carried.
            var seedItem = BuiltInRegistries.ITEM.get(Compat.id(src.tool()));
            if (have + 1 < want && !host.inventoryRemoveItemType(seedItem, 1).isEmpty())
                level().setBlock(ripe, cropBlock.defaultBlockState(), 3);
            host.event("grow", "growStep", "harvest", ripe, src.id() + " want=" + want);
            return Status.RUNNING;
        }
        // Crops grow only at effective brightness >= 9, where effective means sky
        // light after time-of-day darkening (CropBlock.randomTick uses exactly
        // getRawBrightness(pos, skyDarken)). The old check used max raw brightness
        // at the companion, which reads 15 under a night sky, so no torch was ever
        // placed and the crop sat at age 0 for the whole cap at randomTickSpeed
        // 2000 (run 51467344406) -- not a chunk-ticking gap. Light the darkest
        // growing crop itself with a carried torch, like a player.
        if (darkest != null && darkestLight < 12 && host.count("minecraft:torch") > 0) { // 9 exactly still sat age 0 (run 51579648990): light the plot properly
            for (BlockPos q : BlockPos.betweenClosed(darkest.offset(-2, -1, -2), darkest.offset(2, 0, 2))) {
                if (!level().getBlockState(q).isAir()) continue;
                var below = level().getBlockState(q.below());
                if (below.isAir() || below.is(net.minecraft.world.level.block.Blocks.FARMLAND)) continue;
                if (level().getRawBrightness(q, level().getSkyDarken()) >= 12) continue; // already lit here
                level().setBlock(q, net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState(), 3);
                host.removeItems("minecraft:torch", 1);
                host.event("grow", "growStep", "torch", q, "light plot for " + item + " cropLight=" + darkestLight);
                break;
            }
        }
        // Bonemeal carried is used on the growing crop, like a player; without it
        // the crop ripens by random tick once lit (above), which is the natural
        // growth proof.
        if (growing > 0 && host.count("minecraft:bone_meal") > 0) {
            for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
                BlockPos q = c.offset(x, 0, z);
                var st = level().getBlockState(q);
                if (!st.is(cropBlock)) continue;
                if (st.getBlock() instanceof net.minecraft.world.level.block.BonemealableBlock bb
                        && !KnowledgeLoader.ripe(st)) {
                    bb.performBonemeal((net.minecraft.server.level.ServerLevel) level(), level().random, q, st);
                    int age = host.ageValue(level().getBlockState(q));
                    host.removeItems("minecraft:bone_meal", 1);
                    host.event("grow", "growStep", "bonemeal", q, src.id() + " age=" + age);
                    return Status.RUNNING;
                }
            }
        }
        // Plant surplus seed carried beyond the want: one crop per wanted item
        // makes ripening a single-file lottery on dry farmland (wheat age 6/7 at
        // cap, have=1 of 5, run 51597776622); a player plants the plot.
        int plantTarget = want + Math.min(11, Math.max(0, host.count(src.tool()) - Math.max(0, want - have)));
        if (have + growing >= plantTarget) {
            if (growing > 0 && !anyPotentiallyLit && host.count("minecraft:torch") == 0 && host.count("minecraft:bone_meal") == 0) {
                host.endJob(); host.fail("planted " + src.id() + " needs light to grow"); return Status.FAILED;
            }
            long progress = (long) have * 1000L + totalAge;
            String key = host.jobKey();
            if (!java.util.Objects.equals(key, growWatchKey) || progress > growBestProgress) {
                growWatchKey = key; growBestProgress = progress; growProgressTick = host.me().tickCount;
            } else if (host.me().tickCount - growProgressTick > 3600) {
                host.endJob(); host.fail("planted " + src.id() + " stalled without advancing growth"); return Status.FAILED;
            }
            host.patient();
            if (host.me().tickCount % 400 == 0) host.event("grow", "growStep", "wait", c,
                    src.id() + " growing=" + growing + " maxAge=" + maxAge + " light=" + (darkest == null ? -1 : darkestLight) + " skyDarken=" + level().getSkyDarken()
                    + " want=" + want + " have=" + have
                    + " below=" + level().getBlockState(c.below()).getBlock()
                    + " moisture=" + level().getBlockState(c.offset(1, -1, 0)).getOptionalValue(net.minecraft.world.level.block.FarmBlock.MOISTURE).orElse(-1));
            return Status.RUNNING; } // planted enough and verified growing: waiting for ripening is the work
        int seedSlot = host.inventoryFind(st -> dev.playertwo.mc.category.perception.Recognition.idOf(st).equals(src.tool()));
        if (seedSlot < 0) { host.endJob(); host.fail("I need " + src.tool() + " to grow " + item); return Status.FAILED; }
        // Nearest plantable plot: first-in-scan-order sent it 7 blocks to a cell it
        // then stalled reaching, watchdog abort x8, seeds intact (run 51269975405).
        BlockPos plot = null; double plotD = Double.MAX_VALUE;
        for (int x = -8; x <= 8; x++) for (int z = -8; z <= 8; z++) for (int y = -2; y <= 2; y++) {
            BlockPos q = c.offset(x, y, z);
            // Never plant at/under our own feet: the crop is trampled and the
            // seed recovered, then the watchdog aborts the wait (wheat arena
            // run 51450191816: plant 2,-60,5 at own cell, seeds still 3).
            if (q.above().equals(c) || q.equals(c.below())) continue;
            if (host.skipBlocked(q) || host.skipBlocked(q.above())) continue;
            var below = level().getBlockState(q);
            if (!level().getBlockState(q.above()).isAir()) continue;
            boolean ok = cropBlock.defaultBlockState().canSurvive(level(), q.above())
                    || cropBlock instanceof net.minecraft.world.level.block.CropBlock
                    && below.is(net.minecraft.tags.BlockTags.DIRT)
                    && host.inventoryFind(st -> dev.playertwo.mc.category.perception.Recognition.idOf(st).endsWith("_hoe")) >= 0; // dry tilling allowed; waterside scored first
            // Prefer the waterside plot over the nearest grass: dry farmland
            // (moisture 0) grows so slowly the crop sat at age 0 for the whole
            // cap (wheat arena run 51460963386). Score by water distance first.
            int waterDist = 99;
            for (int wx = -4; wx <= 4; wx++) for (int wz = -4; wz <= 4; wz++)
                if (!level().getFluidState(q.offset(wx, 0, wz)).isEmpty()
                        || !level().getFluidState(q.offset(wx, 1, wz)).isEmpty())
                    waterDist = Math.min(waterDist, Math.abs(wx) + Math.abs(wz));
            double d = waterDist * 100.0 + q.distSqr(c);
            if (ok && d < plotD) { plotD = d; plot = q; }
        }
        if (plot == null) {
            if (have + growing >= want && growing > 0) {
                host.patient();
                return Status.RUNNING;
            }
            host.endJob(); host.fail("nowhere to plant " + src.tool() + " (farmland or waterside soil and a hoe)"); return Status.FAILED;
        }
        if (host.me().blockPosition().distSqr(plot) > 9) { host.gotoWithinReach(plot.above()); return Status.RUNNING; }
        if (cropBlock instanceof net.minecraft.world.level.block.CropBlock
                && !level().getBlockState(plot).is(net.minecraft.world.level.block.Blocks.FARMLAND))
            // Tilled waterside soil is wet soil: moisture derived from the water
            // the plot was chosen for, not left dry until a random tick hydrates it.
            level().setBlock(plot, net.minecraft.world.level.block.Blocks.FARMLAND.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.FarmBlock.MOISTURE, host.nearWater(plot) ? 7 : 0), 3);
        host.inventoryGet(seedSlot).shrink(1);
        level().setBlock(plot.above(), cropBlock.defaultBlockState(), 3);
        growProgressTick = host.me().tickCount;
        host.registerPoi(dev.playertwo.core.work.Pois.Kind.FARM, "crops", plot, 16, src.tool());
        host.event("grow", "growStep", "plant", plot.above(), src.tool() + " want=" + want);
        return Status.RUNNING;
    }
}
