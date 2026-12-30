package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.playertwo.core.category.perception.SurfaceEscapeModel;
import dev.playertwo.core.category.perception.SurfaceEscapeModel.BodyState;
import dev.playertwo.core.category.perception.SurfaceEscapeModel.WorldView;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SurfaceEscapeModelTest {
    private static final class GridWorld implements WorldView {
        private final boolean ceiling;
        private final int defaultGroundY;
        private final Set<String> solidBlocks = new HashSet<>();
        private final Set<String> leafBlocks = new HashSet<>();
        private final Map<String, Boolean> skyOverride = new HashMap<>();

        GridWorld(boolean ceiling, int defaultGroundY) {
            this.ceiling = ceiling;
            this.defaultGroundY = defaultGroundY;
        }

        void fillSolid(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        solidBlocks.add(key(x, y, z));
                    }
                }
            }
        }

        private final Set<String> clearedBelowGround = new HashSet<>();

        void clearBlock(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        solidBlocks.remove(key(x, y, z));
                        leafBlocks.remove(key(x, y, z));
                        if (y < defaultGroundY) clearedBelowGround.add(key(x, y, z));
                    }
                }
            }
        }

        void fillLeaves(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        leafBlocks.add(key(x, y, z));
                    }
                }
            }
        }

        @Override public boolean hasCeiling() { return ceiling; }
        @Override public boolean isLoaded(int x, int z) { return true; }

        @Override
        public boolean isOpen(int x, int y, int z) {
            if (y < defaultGroundY) return clearedBelowGround.contains(key(x, y, z));
            return !solidBlocks.contains(key(x, y, z)) && !leafBlocks.contains(key(x, y, z));
        }

        @Override
        public boolean canSeeSky(int x, int y, int z) {
            if (ceiling) return false;
            Boolean ov = skyOverride.get(key(x, y, z));
            if (ov != null) return ov;
            for (int cy = y; cy <= defaultGroundY + 32; cy++) {
                if (!isOpen(x, cy, z)) return false;
            }
            return true;
        }

        @Override
        public int surfaceHeight(int x, int z) {
            if (ceiling) return 128;
            // MOTION_BLOCKING_NO_LEAVES ignores leafBlocks.
            for (int y = defaultGroundY + 32; y >= defaultGroundY - 32; y--) {
                if (solidBlocks.contains(key(x, y, z)) || y < defaultGroundY) {
                    return y + 1;
                }
            }
            return defaultGroundY;
        }

        private static String key(int x, int y, int z) {
            return x + "," + y + "," + z;
        }
    }

    @Test
    void ceilingedDimensionIsNeverUndergroundOrInShaft() {
        GridWorld nether = new GridWorld(true, 63);
        nether.fillSolid(-20, 127, -20, 20, 127, 20);
        BodyState body = new BodyState(0, 63, 0, 63.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(nether, body));
        assertFalse(SurfaceEscapeModel.inOpenShaft(nether, body));
        assertFalse(SurfaceEscapeModel.nearOpenSky(nether, body));
        assertFalse(SurfaceEscapeModel.undergroundHere(nether, body));
    }

    @Test
    void flatSurfaceAndHighTreeCanopyAreSurface() {
        GridWorld world = new GridWorld(false, 64);
        BodyState open = new BodyState(0, 64, 0, 64.0, true, false);
        assertTrue(SurfaceEscapeModel.surfaceHere(world, open));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, open));
        assertFalse(SurfaceEscapeModel.undergroundHere(world, open));

        // Leaves at y+3..y+5 block canSeeSky, while MOTION_BLOCKING_NO_LEAVES stays 64.
        world.fillLeaves(-3, 67, -3, 3, 69, 3);
        assertFalse(world.canSeeSky(0, 65, 0));
        assertTrue(SurfaceEscapeModel.surfaceHere(world, open));
        assertFalse(SurfaceEscapeModel.undergroundHere(world, open));
    }

    @Test
    void lowCanopyOrShelterRoofAtSurfaceIsNotUnderground() {
        GridWorld world = new GridWorld(false, 64);
        // 3x3 air pocket with roof at y+2 (66) — enclosed, not deep.
        world.fillLeaves(-2, 64, -2, 2, 67, 2);
        world.clearBlock(-1, 64, -1, 1, 65, 1);
        BodyState body = new BodyState(0, 64, 0, 64.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, body));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, body));
        assertFalse(SurfaceEscapeModel.undergroundHere(world, body));
    }

    @Test
    void oneByOneAndTwoByOneOpenShaftsAreMutuallyExclusiveWithSurface() {
        GridWorld world = new GridWorld(false, 60);
        // 11x11 mound to y=67 (surface=68), 1x1 open shaft at (0,0) down to 61.
        world.fillSolid(-5, 60, -5, 5, 67, 5);
        world.clearBlock(0, 61, 0, 0, 67, 0);
        BodyState shaftBot = new BodyState(0, 61, 0, 61.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, shaftBot));
        assertTrue(SurfaceEscapeModel.inOpenShaft(world, shaftBot));
        assertTrue(SurfaceEscapeModel.undergroundHere(world, shaftBot));

        // Expand to 2x1 deep pit: still not surface, still open shaft!
        world.clearBlock(1, 61, 0, 1, 67, 0);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, shaftBot));
        assertTrue(SurfaceEscapeModel.inOpenShaft(world, shaftBot));
        assertTrue(SurfaceEscapeModel.undergroundHere(world, shaftBot));

        // Carve 1 block into a 1x1 shaft wall at (-1, 61, 0): still detected as inOpenShaft!
        world.fillSolid(1, 61, 0, 1, 67, 0);
        world.clearBlock(-1, 61, 0, -1, 62, 0);
        BodyState wallNiche = new BodyState(-1, 61, 0, 61.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, wallNiche));
        assertTrue(SurfaceEscapeModel.inOpenShaft(world, wallNiche));
        assertTrue(SurfaceEscapeModel.undergroundHere(world, wallNiche));
    }

    @Test
    void staircaseNotchedInsideShaftWallIsNotSurfaceUntilRim() {
        GridWorld world = new GridWorld(false, 60);
        // 11x11 mound to y=67 (surface=68), 1x1 open shaft at (0,0) down to 61.
        world.fillSolid(-5, 60, -5, 5, 67, 5);
        world.clearBlock(0, 61, 0, 0, 67, 0);
        // Staircase notched at (-1, 65..67, 0) and (-1, 65..66, -1) beside the drop.
        world.clearBlock(-1, 65, 0, -1, 67, 0);
        world.clearBlock(-1, 65, -1, -1, 66, -1);
        BodyState midStair = new BodyState(-1, 65, 0, 65.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, midStair));

        // 2 blocks below rim in shaft column with only the 1-wide stair open: still not surface.
        world.fillSolid(0, 61, 0, 0, 65, 0);
        world.clearBlock(-1, 66, 0, -1, 67, 0);
        BodyState twoBelowRim = new BodyState(0, 66, 0, 66.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, twoBelowRim));

        // Reaching the rim at y=68 is surface.
        BodyState atRim = new BodyState(-1, 68, 0, 68.0, true, false);
        assertTrue(SurfaceEscapeModel.surfaceHere(world, atRim));
    }

    @Test
    void oneBlockCurbIsNotAShaftWall() {
        GridWorld world = new GridWorld(false, 64);
        // 1-block-tall curb on all 4 cardinal sides at y=64; y=65 and y=66 are open.
        world.fillSolid(-1, 64, -1, 1, 64, 1);
        world.clearBlock(0, 64, 0, 0, 64, 0);
        BodyState body = new BodyState(0, 64, 0, 64.0, true, false);
        assertEquals(0, SurfaceEscapeModel.walledSides(world, 0, 64, 0));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, body));
        assertTrue(SurfaceEscapeModel.surfaceHere(world, body));
        assertFalse(SurfaceEscapeModel.undergroundHere(world, body));

        // Placing a block at s.above(2) on east makes that side a wall (curb under overhang).
        world.fillSolid(1, 66, 0, 1, 66, 0);
        assertEquals(1, SurfaceEscapeModel.walledSides(world, 0, 64, 0));
    }

    @Test
    void cliffOverhangWithWalkableOpenSkyIsNotUnderground() {
        GridWorld world = new GridWorld(false, 64);
        // Roof 5x5 at y=66..70, open walkable side to east/south/north/west onto y=64 plain.
        world.fillSolid(-2, 66, -2, 2, 70, 2);
        BodyState underOverhang = new BodyState(0, 64, 0, 64.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, underOverhang));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, underOverhang));
        assertTrue(SurfaceEscapeModel.nearOpenSky(world, underOverhang));
        assertFalse(SurfaceEscapeModel.undergroundHere(world, underOverhang));
    }

    @Test
    void deepRoofedCaveAndPocketAreUnderground() {
        GridWorld world = new GridWorld(false, 64);
        // 5x5 stone block at y=60..66 (surface=67), pocket at y=61 (below localSurface 67 by 6 >= 4).
        world.fillSolid(-2, 60, -2, 2, 66, 2);
        world.clearBlock(0, 61, 0, 0, 62, 0);
        BodyState pocket = new BodyState(0, 61, 0, 61.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, pocket));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, pocket));
        assertFalse(SurfaceEscapeModel.nearOpenSky(world, pocket));
        assertTrue(SurfaceEscapeModel.undergroundHere(world, pocket));
    }

    @Test
    void openSkyWaterIsNotUndergroundWhileRoofedAquiferIs() {
        GridWorld world = new GridWorld(false, 64);
        BodyState openWater = new BodyState(0, 62, 0, 62.0, false, true);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, openWater));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, openWater));
        assertFalse(SurfaceEscapeModel.undergroundHere(world, openWater));

        // Roofed aquifer pocket (cannot see sky)
        world.fillSolid(-2, 60, -2, 2, 66, 2);
        world.clearBlock(0, 61, 0, 0, 62, 0);
        BodyState caveWater = new BodyState(0, 61, 0, 61.0, false, true);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, caveWater));
        assertTrue(SurfaceEscapeModel.undergroundHere(world, caveWater));
    }

    @Test
    void deepCaveBelowWideTerrainIsUndergroundEvenInLargeHall() {
        GridWorld world = new GridWorld(false, 64);
        // Carve a 5x4x5 cavern 10 blocks below surface (y=54..57, wideSurface=64)
        world.clearBlock(-2, 54, -2, 2, 57, 2);
        BodyState inCavern = new BodyState(0, 54, 0, 54.0, true, false);
        assertFalse(SurfaceEscapeModel.surfaceHere(world, inCavern));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, inCavern));
        assertFalse(SurfaceEscapeModel.nearOpenSky(world, inCavern));
        assertTrue(SurfaceEscapeModel.undergroundHere(world, inCavern));
    }

    @Test
    void partialBlockAtSurfaceCountsAsSurface() {
        GridWorld world = new GridWorld(false, 64);
        // Farmland/mud: feetY = 63.875, blockPosition().y = 63, localSurface = 64 -> 63.875 + 0.35 >= 64.
        BodyState onFarmland = new BodyState(0, 63, 0, 63.875, true, false);
        assertTrue(SurfaceEscapeModel.surfaceHere(world, onFarmland));
        assertFalse(SurfaceEscapeModel.inOpenShaft(world, onFarmland));
        assertFalse(SurfaceEscapeModel.undergroundHere(world, onFarmland));
    }
}
