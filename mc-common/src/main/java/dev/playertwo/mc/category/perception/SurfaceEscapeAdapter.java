package dev.playertwo.mc.category.perception;

import dev.playertwo.core.category.perception.SurfaceEscapeModel;
import dev.playertwo.core.category.perception.SurfaceEscapeModel.BodyState;
import dev.playertwo.core.category.perception.SurfaceEscapeModel.WorldView;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.category.finding.DryShoreLocator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * Thin Minecraft world adapter feeding {@link SurfaceEscapeModel} with a
 * per-tick cache for the 33x33 wide terrain height median.
 */
public final class SurfaceEscapeAdapter {
    private final CompanionEntity me;
    private final WorldView worldView = new LevelWorldView();
    private int wideCacheTick = Integer.MIN_VALUE;
    private BlockPos wideCachePos;
    private int wideCacheVal;

    public SurfaceEscapeAdapter(CompanionEntity me) {
        this.me = me;
    }

    private ServerLevel level() {
        return (ServerLevel) me.level();
    }

    private BodyState bodyState() {
        BlockPos p = me.blockPosition();
        return new BodyState(p.getX(), p.getY(), p.getZ(), me.getY(), me.onGround(), me.isInWater());
    }

    public int localSurfaceAround() {
        BlockPos p = me.blockPosition();
        return SurfaceEscapeModel.localSurfaceY(worldView, p.getX(), p.getZ());
    }

    public int wideSurfaceAround() {
        BlockPos p = me.blockPosition();
        if (me.tickCount == wideCacheTick && p.equals(wideCachePos)) {
            return wideCacheVal;
        }
        int val = SurfaceEscapeModel.wideSurfaceY(worldView, p.getX(), p.getZ(), localSurfaceAround());
        wideCacheTick = me.tickCount;
        wideCachePos = p.immutable();
        wideCacheVal = val;
        return val;
    }

    public boolean surfaceHere() {
        return SurfaceEscapeModel.surfaceHere(worldView, bodyState(), localSurfaceAround());
    }

    public boolean inOpenShaft() {
        return SurfaceEscapeModel.inOpenShaft(worldView, bodyState(), localSurfaceAround());
    }

    public boolean nearOpenSky() {
        return SurfaceEscapeModel.nearOpenSky(worldView, bodyState());
    }

    public boolean undergroundHere() {
        if (worldView.hasCeiling()) return false;
        return SurfaceEscapeModel.undergroundHere(
                worldView, bodyState(), localSurfaceAround(), wideSurfaceAround());
    }

    public int walledSides(BlockPos p) {
        return SurfaceEscapeModel.walledSides(worldView, p.getX(), p.getY(), p.getZ());
    }

    public boolean isColumnSkyOpen(BlockPos p) {
        return SurfaceEscapeModel.isColumnSkyOpen(worldView, p.getX(), p.getY(), p.getZ());
    }

    public boolean isShaftColumnOpenToSky(BlockPos p, int surfaceY) {
        return SurfaceEscapeModel.isShaftColumnOpenToSky(
                worldView, p.getX(), p.getY(), p.getZ(), surfaceY);
    }

    private final class LevelWorldView implements WorldView {
        @Override
        public boolean hasCeiling() {
            return level().dimensionType().hasCeiling();
        }

        @Override
        public boolean isLoaded(int x, int z) {
            return level().hasChunk(x >> 4, z >> 4);
        }

        @Override
        public boolean isOpen(int x, int y, int z) {
            BlockPos p = new BlockPos(x, y, z);
            return level().getBlockState(p).getCollisionShape(level(), p).isEmpty()
                    && level().getFluidState(p).isEmpty();
        }

        @Override
        public boolean canSeeSky(int x, int y, int z) {
            return level().canSeeSky(new BlockPos(x, y, z));
        }

        @Override
        public int surfaceHeight(int x, int z) {
            return DryShoreLocator.surfaceOrFloorY(level(), x, z, me.getBlockY());
        }
    }
}
