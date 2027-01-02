package dev.playertwo.mc.category.placing;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.category.placing.ScaffoldReservation;
import dev.playertwo.core.category.placing.ScaffoldReservation.Cell;
import dev.playertwo.core.plan.Step;
import dev.playertwo.core.work.Pois;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.WorldData;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.MagmaBlock;
import net.minecraft.world.level.block.TntBlock;

/**
 * Minecraft adapter over {@link ScaffoldReservation}, bridging {@link BlockPos}
 * and world/brain state while keeping one single source of truth.
 */
public final class ScaffoldReservationAdapter {
    private final CompanionEntity me;
    private final ScaffoldReservation model = new ScaffoldReservation();

    public ScaffoldReservationAdapter(CompanionEntity me) {
        this.me = me;
    }

    private ServerLevel level() {
        return (ServerLevel) me.level();
    }

    public void pushScaffold(BlockPos pos) {
        model.pushScaffold(pos.getX(), pos.getY(), pos.getZ());
    }

    public BlockPos peekScaffold() {
        Cell cell = model.peekScaffold();
        return cell == null ? null : toPos(cell);
    }

    public BlockPos popScaffold() {
        Cell cell = model.popScaffold();
        return cell == null ? null : toPos(cell);
    }

    public void moveTopToTransit() {
        model.moveTopToTransit();
    }

    public void clearScaffold() {
        model.clearScaffold();
    }

    public boolean isScaffoldEmpty() {
        return model.isScaffoldEmpty();
    }

    public int scaffoldSize() {
        return model.scaffoldSize();
    }

    public boolean containsActiveScaffold(BlockPos pos) {
        return model.containsActiveScaffold(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean isOwnScaffold(BlockPos pos) {
        return model.isOwnScaffold(pos.getX(), pos.getY(), pos.getZ());
    }

    public List<BlockPos> activeScaffoldPositions() {
        return model.activeScaffoldCells().stream().map(ScaffoldReservationAdapter::toPos).toList();
    }

    public Set<BlockPos> ownScaffoldSet() {
        Set<BlockPos> out = new HashSet<>();
        for (Cell cell : model.ownScaffoldCells()) {
            out.add(toPos(cell));
        }
        return out;
    }

    public String summary() {
        return activeScaffoldPositions().toString();
    }

    public void setActiveBuild(Goal.Build build, BlockPos anchor) {
        if (build == null || anchor == null) {
            model.clearActiveBuild();
            return;
        }
        model.setActiveBuild(build.name(), anchor.getX(), anchor.getY(), anchor.getZ(), build.placements());
    }

    public void clearActiveBuild() {
        model.clearActiveBuild();
    }

    private boolean isBuildActive() {
        if (!model.hasActiveBuild()) return false;
        var brain = me.brain();
        if (brain.goal() instanceof Goal.Build) return true;
        var plan = brain.plan();
        return !plan.isEmpty() && plan.get(0) instanceof Step.Build;
    }

    public boolean isBuildReservedCell(BlockPos p) {
        return isBuildActive() && model.isBuildReservedCell(p.getX(), p.getY(), p.getZ());
    }

    public boolean isBuildPlacementCell(BlockPos p) {
        return isBuildActive() && model.isBuildPlacementCell(p.getX(), p.getY(), p.getZ());
    }

    /**
     * True if {@code p} belongs to own scaffold, an active build reservation, or
     * a standing {@link Pois.Kind#BASE} shelter footprint so perception and block
     * finding never dismantle our own structure.
     */
    public boolean isProtectedFromGather(BlockPos p) {
        if (model.isOwnScaffold(p.getX(), p.getY(), p.getZ()) || isBuildReservedCell(p)) {
            return true;
        }
        return isStandingShelterCell(p);
    }

    private boolean isStandingShelterCell(BlockPos p) {
        if (level().getServer() == null) return false;
        String dim = level().dimension().location().toString();
        for (var poi : WorldData.get(level().getServer()).pois(me.dataOwner()).ofKind(Pois.Kind.BASE)) {
            if (!poi.at().dim().equals(dim)) continue;
            BlockPos anchor = WorldData.pos(poi.at());
            if (ScaffoldReservation.isShelterCell(
                    anchor.getX(), anchor.getY(), anchor.getZ(), p.getX(), p.getY(), p.getZ())) {
                return true;
            }
        }
        return false;
    }

    public boolean isProtectedFromScaffoldHarvest(BlockPos p, BlockPos feet) {
        if (model.isOwnScaffold(p.getX(), p.getY(), p.getZ()) || isBuildReservedCell(p)) {
            return true;
        }
        boolean belowOpenOrFluid = p.getY() < feet.getY()
                && (level().getBlockState(p.below()).getCollisionShape(level(), p.below()).isEmpty()
                    || !level().getFluidState(p.below()).isEmpty());
        return ScaffoldReservation.isProtectedSupport(
                p.getX(), p.getY(), p.getZ(),
                feet.getX(), feet.getY(), feet.getZ(),
                belowOpenOrFluid);
    }

    public static boolean isScaffoldBlock(Level level, BlockPos at, String id) {
        if (ScaffoldReservation.isRejectedScaffoldId(id)) return false;
        var item = BuiltInRegistries.ITEM.get(dev.playertwo.mc.Compat.id(id));
        if (!(item instanceof net.minecraft.world.item.BlockItem bi)) return false;
        var block = bi.getBlock();
        boolean hazardOrFalling = block instanceof FallingBlock
                || block instanceof CraftingTableBlock
                || block instanceof TntBlock
                || block instanceof CactusBlock
                || block instanceof MagmaBlock
                || block instanceof AbstractFurnaceBlock
                || block instanceof BaseEntityBlock;
        var state = block.defaultBlockState();
        boolean fullShape = Block.isShapeFullBlock(state.getCollisionShape(level, at));
        return ScaffoldReservation.isValidScaffoldItem(
                id, true, fullShape, hazardOrFalling, state.hasBlockEntity());
    }

    public boolean tryEnterRestock() {
        return model.tryEnterRestock();
    }

    public void exitRestock() {
        model.exitRestock();
    }

    public boolean isInRestock() {
        return model.isInRestock();
    }

    public boolean shouldAbandonTeardownBelowElevation(BlockPos top, double distSq, double reachSq) {
        BlockPos underfoot = BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ());
        return ScaffoldReservation.shouldAbandonTeardownBelowElevation(
                me.onGround(), me.getY(), top.getY(), distSq, reachSq,
                containsActiveScaffold(underfoot));
    }

    public boolean shouldAbandonTeardownAboveBody(BlockPos top) {
        BlockPos underfoot = BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ());
        return ScaffoldReservation.shouldAbandonTeardownAboveBody(
                me.onGround(), me.getY(), top.getY(), containsActiveScaffold(underfoot));
    }

    public boolean shouldSkipUnderfootOnTeardown(
            BlockPos top, boolean openBelow1, boolean openBelow2, boolean openBelow3) {
        return ScaffoldReservation.shouldSkipUnderfootOnTeardown(
                top.equals(me.blockPosition().below()), openBelow1, openBelow2, openBelow3);
    }

    private static BlockPos toPos(Cell cell) {
        return new BlockPos(cell.x(), cell.y(), cell.z());
    }
}
