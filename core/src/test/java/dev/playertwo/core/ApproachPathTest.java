package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.nav.ApproachPath;
import dev.playertwo.core.nav.ApproachPath.Plan;
import dev.playertwo.core.nav.ApproachPath.VoxelWorld;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The approach pathfinder behind "nothing is unreachable": ore in a cave wall, across a ravine,
 * or overhead gets a dig/bridge/pillar route instead of a scaffold loop and a watchdog give-up.
 */
class ApproachPathTest {
    /** A tiny voxel world: solid stone everywhere except carved-open cells and named specials. */
    private static final class World implements VoxelWorld {
        final Set<String> open = new HashSet<>();
        final Set<String> bedrock = new HashSet<>();
        final Set<String> lava = new HashSet<>();
        final Set<String> water = new HashSet<>();
        final Set<String> climb = new HashSet<>();
        final Set<String> hazard = new HashSet<>();
        int[] target;

        World carve(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) open.add(key(x, y, z));
            return this;
        }

        static String key(int x, int y, int z) { return x + "," + y + "," + z; }

        @Override public double clearCost(int x, int y, int z) {
            if (target != null && x == target[0] && y == target[1] && z == target[2]) return INF;
            if (bedrock.contains(key(x, y, z)) || lava.contains(key(x, y, z))) return INF;
            if (water.contains(key(x, y, z))) return 0; // swimmable: passable, priced by swim cost
            return open.contains(key(x, y, z)) ? 0 : 8; // stone: diggable, at a price
        }

        @Override public double supportCost(int x, int y, int z) {
            if (lava.contains(key(x, y - 1, z))) return INF;
            return open.contains(key(x, y - 1, z)) ? 4 : 0; // air below: place a block; stone below: stand
        }

        @Override public boolean climbAt(int x,int y,int z){return climb.contains(key(x,y,z));}
        @Override public boolean swimAt(int x, int y, int z) { return water.contains(key(x, y, z)); }
        @Override public boolean hazardAt(int x, int y, int z) { return hazard.contains(key(x, y, z)); }

        @Override public boolean needsPlacement(int x, int y, int z) {
            return open.contains(key(x, y - 1, z)) && !lava.contains(key(x, y - 1, z));
        }
    }

    /** Basic mining safety, structural: never dig straight down, never dig straight up. */
    private static void assertNeverStraightDownOrDigUp(Plan plan, World w) {
        for (int i = 1; i < plan.nodes().size(); i++) {
            int[] a = plan.nodes().get(i - 1), b = plan.nodes().get(i);
            assertFalse(b[0] == a[0] && b[2] == a[2] && b[1] == a[1] - 1,
                    "no dig-straight-down step at " + java.util.Arrays.toString(b));
            if (b[0] == a[0] && b[2] == a[2] && b[1] == a[1] + 1)
                assertEquals(0, w.clearCost(a[0], a[1] + 2, a[2]),
                        "pillar only through already-open headroom, never mining overhead");
        }
    }

    private static void assertReaches(Plan plan, int[] target) {
        assertNotNull(plan, "expected a route");
        int[] end = plan.nodes().get(plan.nodes().size() - 1);
        double dx = end[0] - target[0], dy = end[1] + 1.62 - (target[1] + 0.5), dz = end[2] - target[2];
        assertTrue(dx * dx + dy * dy + dz * dz <= 3.3 * 3.3, "plan ends within reach");
    }

    @Test
    void tunnelsThroughStoneToOreInACaveWall() {
        // Standing in a cave at y=16; the iron is six blocks inside the wall. No walking route
        // exists, but digging a 1x2 tunnel does — the old code pillared, tore down, and looped.
        World w = new World().carve(-2, 16, -1, 2, 17, 1);
        int[] target = {8, 16, 0};
        w.target = target;
        Plan plan = ApproachPath.plan(w, new int[]{0, 16, 0}, target, 3.3, 6, true);
        assertReaches(plan, target);
        assertNeverStraightDownOrDigUp(plan, w);
        assertEquals(0, plan.placements(), "tunnelling needs no scaffold blocks");
    }

    @Test
    void bridgesAndPillarsToOreHighOnACliff() {
        // Ore eight up a cliff face with air in front of it: bridge out and pillar/step up.
        World w = new World().carve(-6, 60, -6, 6, 80, 6);
        for (int y = 60; y <= 80; y++) w.open.remove(World.key(3, y, 0)); // the cliff column stays stone
        w.carve(-6, 59, -6, 6, 59, 6); // air below the start level too: no floor but what we place
        // ...except the ground we start on
        w.open.remove(World.key(0, 59, 0));
        int[] target = {3, 70, 0};
        w.target = target;
        Plan plan = ApproachPath.plan(w, new int[]{0, 60, 0}, target, 3.3, 6, true);
        assertReaches(plan, target);
        assertNeverStraightDownOrDigUp(plan, w);
        assertTrue(plan.placements() > 0, "getting up there takes placed blocks");
    }

    @Test
    void exactPillarShaftReachesTopCell() {
        // Bedrock shaft, open column: exact goto top cell, pillar every step.
        World w = new World().carve(0, 0, 0, 0, 9, 0);
        for (int y = -1; y <= 9; y++) for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++)
            if (!(x == 0 && z == 0 && y >= 0)) w.bedrock.add(World.key(x, y, z));
        Plan plan = ApproachPath.planExact(w, new int[]{0, 0, 0}, new int[]{0, 7, 0}, 4, true);
        assertNotNull(plan);
        assertArrayEquals(new int[]{0, 7, 0}, plan.nodes().get(plan.nodes().size() - 1));
        assertEquals(7, plan.placements());
    }

    @Test
    void ladderShaftClimbsWithoutPlacement() {
        World w = new World().carve(0, 0, 0, 0, 9, 0);
        for (int y = -1; y <= 9; y++) for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++)
            if (!(x == 0 && z == 0 && y >= 0)) w.bedrock.add(World.key(x, y, z));
        for (int y = 0; y <= 6; y++) w.climb.add(World.key(0, y, 0));
        Plan plan = ApproachPath.planExact(w, new int[]{0, 0, 0}, new int[]{0, 7, 0}, 4, false);
        assertNotNull(plan, "climbable column is a route with no scaffold");
        assertEquals(0, plan.placements());
    }

    @Test
    void digsAStaircaseWhenNoScaffoldBlocksAreAvailable() {
        // Same cliff, but placement forbidden (empty pockets, nothing to dig up for blocks):
        // the route must staircase through the rock instead of giving up.
        World w = new World().carve(-2, 60, -2, 2, 61, 2);
        int[] target = {3, 68, 0};
        w.target = target;
        Plan plan = ApproachPath.plan(w, new int[]{0, 60, 0}, target, 3.3, 6, false);
        assertReaches(plan, target);
        assertEquals(0, plan.placements());
    }

    @Test
    void dropsAndDigsDownToOreBelow() {
        World w = new World().carve(-2, 62, -2, 2, 63, 2);
        int[] target = {4, 54, 0};
        w.target = target;
        Plan plan = ApproachPath.plan(w, new int[]{0, 62, 0}, target, 3.3, 6, true);
        assertReaches(plan, target);
        // Descending to ore below is a diagonal staircase, never a shaft dug straight down
        // through the floor (whatever is under it -- lava, cave, long fall -- is unseen).
        assertNeverStraightDownOrDigUp(plan, w);
    }

    @Test
    void diagonalDropRefusesBlockedTakeoffCorner() {
        // Tree-branch drop: (0,19,0) to (1,16,1) is dy=-3 with open air at landing y=16..17,
        // but leaf/wall blocks sit at takeoff corner (1,20,0) and (0,20,1). Must not cut diagonally.
        World w = new World().carve(-1, 16, -1, 3, 21, 3);
        w.open.remove(World.key(0, 18, 0)); // solid branch underfoot at start
        w.open.remove(World.key(1, 15, 1)); // solid landing floor
        w.open.remove(World.key(1, 20, 0)); // blocked corner at takeoff head
        w.open.remove(World.key(0, 20, 1)); // blocked corner at takeoff head
        Plan plan = ApproachPath.planExact(w, new int[]{0, 19, 0}, new int[]{1, 16, 1}, 4, false);
        assertNotNull(plan);
        assertNeverStraightDownOrDigUp(plan, w);
        assertFalse(plan.nodes().size() >= 2
                        && plan.nodes().get(1)[0] == 1 && plan.nodes().get(1)[2] == 1,
                "first step must not drop diagonally through blocked takeoff corners: " + plan.nodes());
    }

    @Test
    void prefersWalkingAroundToDiggingThrough() {
        // Open corridor around a stone block: the plan should not pay digging costs.
        World w = new World().carve(0, 16, -2, 10, 17, 2);
        int[] target = {10, 16, 0};
        w.target = target;
        Plan plan = ApproachPath.plan(w, new int[]{0, 16, 0}, target, 3.3, 4, true);
        assertReaches(plan, target);
        assertTrue(plan.cost() < 12, "walked, not tunnelled: cost " + plan.cost());
    }

    @Test
    void bridgesLevelAcrossAGapToALogLevelWithThePlatform() {
        // "bridge across a gap to a log": stone platform (top y=-55, standing y=-54) at x 0..3,
        // gap x 4..8 with nothing underneath down to the ground at y=-61, log at 9,-54,5.
        // The cheapest route stepped down onto a bridge one below the platform (4,-55) and
        // mined the log from y=-55, failing the proof y > -55 (v2 sweep).
        World w = new World().carve(-20, -60, -20, 30, -40, 30);
        for (int x = 0; x <= 3; x++) for (int z = 3; z <= 7; z++) w.open.remove(World.key(x, -55, z));
        int[] target = {9, -54, 5};
        w.target = target;
        Plan plan = ApproachPath.plan(w, new int[]{2, -54, 5}, target, 3.1, 6, true);
        assertReaches(plan, target);
        assertTrue(plan.placements() > 0, "crossing the gap takes a bridge");
        for (int[] n : plan.nodes())
            assertTrue(n[1] >= -54, "bridge stays level with the platform, node " + java.util.Arrays.toString(n));
    }

    @Test
    void openShaftClimbsToTheRimInsteadOfTunnellingOutSideways() {
        // Dirt shaft: mound x 0..10, z 0..10, y -60..-53, open column at 5,5; bottom 5,-59,5.
        // Empty-handed, the rim cell 6,-52,5 is reached by a staircase carved up the wall;
        // with blocks, pillaring up our own column. Either way the route gets to y=-52.
        World w = new World().carve(-30, -60, -30, 40, -40, 30);
        for (int x = 0; x <= 10; x++) for (int z = 0; z <= 10; z++) for (int y = -60; y <= -53; y++) w.open.remove(World.key(x, y, z));
        for (int y = -59; y <= -53; y++) w.open.add(World.key(5, y, 5));
        for (boolean placement : new boolean[]{false, true}) {
            Plan plan = ApproachPath.planExact(w, new int[]{5, -59, 5}, new int[]{6, -52, 5}, 8, placement);
            assertNotNull(plan, "route to the rim, placement=" + placement);
            assertArrayEquals(new int[]{6, -52, 5}, plan.nodes().get(plan.nodes().size() - 1));
            int highest = plan.nodes().stream().mapToInt(n -> n[1]).max().orElse(Integer.MIN_VALUE);
            assertTrue(highest >= -52, "climbs to the rim, placement=" + placement);
        }
    }

    @Test
    void bedrockBoxIsTheOneTrulyUnreachableCase() {
        World w = new World().carve(-2, 16, -2, 2, 17, 2);
        int[] target = {6, 16, 0};
        w.target = target;
        // A solid bedrock cube around the ore: every cell within arm's reach of it is bedrock,
        // so no dig/bridge/pillar route can stand anywhere useful. (A manhattan diamond would
        // leave diagonal cells within reach through its corners.)
        for (int x = 2; x <= 10; x++) for (int y = 12; y <= 20; y++) for (int z = -4; z <= 4; z++)
            w.bedrock.add(World.key(x, y, z));
        assertNull(ApproachPath.plan(w, new int[]{0, 16, 0}, target, 3.3, 6, true));
    }

    @Test
    void lavaIsRoutedAroundNotThrough() {
        World w = new World().carve(-2, 16, -1, 2, 17, 1);
        int[] target = {8, 16, 0};
        w.target = target;
        for (int y = 12; y <= 20; y++) for (int z = -2; z <= 2; z++) w.lava.add(World.key(5, y, z));
        Plan plan = ApproachPath.plan(w, new int[]{0, 16, 0}, target, 3.3, 6, true);
        assertReaches(plan, target);
        for (int[] n : plan.nodes()) assertFalse(n[0] == 5 && Math.abs(n[2]) <= 2 && n[1] >= 12 && n[1] <= 20, "never stands in the lava wall");
    }

    @Test
    void swimsAcrossAPoolInsteadOfBridgingOrRefusing() {
        // Bank, four-wide pool two deep, far bank. No scaffold blocks: the only routes are
        // swimming the surface or tunnelling under the pool. Swimming must win on cost.
        World w = new World().carve(-2, 16, -1, 2, 17, 1).carve(7, 16, -1, 10, 17, 1);
        for (int x = 3; x <= 6; x++) for (int y = 15; y <= 16; y++) for (int z = -1; z <= 1; z++)
            w.water.add(World.key(x, y, z));
        w.carve(3, 17, -1, 6, 17, 1); // air over the surface
        Plan plan = ApproachPath.planExact(w, new int[]{0, 16, 0}, new int[]{8, 16, 0}, 6, false);
        assertNotNull(plan, "a pool is swimmable, not unreachable");
        assertArrayEquals(new int[]{8, 16, 0}, plan.nodes().get(plan.nodes().size() - 1));
        assertEquals(0, plan.placements(), "swimming places no blocks");
        assertTrue(plan.nodes().stream().anyMatch(n -> w.swimAt(n[0], n[1], n[2])
                || w.swimAt(n[0], n[1] + 1, n[2])), "route actually enters the water");
        assertNeverStraightDownOrDigUp(plan, w);
    }

    @Test
    void swimsUpThroughAFloodedCaveToTheSurface() {
        // Underground pool: start submerged at y=10, water column up to y=15, dry ledge at
        // y=16. Escape is goto(surfaceCell) with vertical swim moves, no staircase digging.
        World w = new World();
        for (int y = 10; y <= 15; y++) for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
            w.water.add(World.key(x, y, z));
        w.carve(-1, 16, -1, 3, 17, 1); // air above water + ledge approach
        w.open.remove(World.key(3, 15, 0)); // ledge floor stays stone
        Plan plan = ApproachPath.planExact(w, new int[]{0, 10, 0}, new int[]{3, 16, 0}, 6, false);
        assertNotNull(plan, "flooded cave escape is a swim, not a dig");
        assertArrayEquals(new int[]{3, 16, 0}, plan.nodes().get(plan.nodes().size() - 1));
        assertEquals(0, plan.placements());
    }

    @Test
    void segmentBudgetReturnsPartialPlanThatSplicesToTheGoal() {
        // Long flat corridor: a tiny expansion budget cannot reach the goal, so the segment
        // must end part-way (reachedGoal=false) strictly closer than the start, and repeated
        // segments from each segment end must splice together into a full route.
        World w = new World().carve(-2, 16, -2, 202, 17, 2);
        int[] target = {200, 16, 0};
        int[] at = {0, 16, 0};
        int segments = 0;
        while (true) {
            Plan seg = ApproachPath.planSegment(w, at, target, 8, true, 400);
            assertNotNull(seg, "a segment always makes progress on open ground");
            int[] end = seg.nodes().get(seg.nodes().size() - 1);
            assertTrue(Math.abs(end[0] - target[0]) < Math.abs(at[0] - target[0]),
                    "segment ends closer to the goal than it started");
            assertNeverStraightDownOrDigUp(seg, w);
            at = end;
            segments++;
            if (seg.reachedGoal()) break;
            assertTrue(segments < 50, "spliced segments converge instead of looping");
        }
        assertTrue(segments > 1, "the budget really did split the route: " + segments + " segments");
        assertArrayEquals(target, at);
    }

    @Test
    void diagonalMovesCrossOpenGroundWithoutStaircaseWaypoints() {
        World w = new World().carve(-2, 16, -2, 12, 17, 12);
        Plan plan = ApproachPath.planExact(w, new int[]{0, 16, 0}, new int[]{10, 16, 10}, 8, true);
        assertNotNull(plan);
        assertArrayEquals(new int[]{10, 16, 10}, plan.nodes().get(plan.nodes().size() - 1));
        // Pure diagonal: 10 diagonal steps + start, not 20 cardinal waypoints.
        assertEquals(11, plan.nodes().size(), "diagonal route node count");
        for (int i = 1; i < plan.nodes().size(); i++) {
            int[] a = plan.nodes().get(i - 1), b = plan.nodes().get(i);
            assertEquals(1, Math.abs(b[0] - a[0]));
            assertEquals(1, Math.abs(b[2] - a[2]));
        }
    }

    @Test
    void diagonalNeverCutsASolidCorner() {
        // Open L: east arm and north arm, solid block filling the inside corner.
        // A diagonal from the corner cell would clip the solid; route must stay cardinal.
        World w = new World().carve(0, 16, 0, 10, 17, 0).carve(10, 16, 0, 10, 17, 10);
        Plan plan = ApproachPath.planExact(w, new int[]{0, 16, 0}, new int[]{10, 16, 10}, 8, true);
        assertNotNull(plan);
        for (int i = 1; i < plan.nodes().size(); i++) {
            int[] a = plan.nodes().get(i - 1), b = plan.nodes().get(i);
            if (b[0] != a[0] && b[2] != a[2]) {
                assertEquals(0, w.clearCost(b[0], b[1], a[2]), "corner column open");
                assertEquals(0, w.clearCost(a[0], b[1], b[2]), "corner column open");
            }
        }
        assertNeverStraightDownOrDigUp(plan, w);
    }

    @Test
    void segmentWithinBudgetReachesGoalDirectly() {
        World w = new World().carve(-2, 16, -2, 12, 17, 2);
        Plan seg = ApproachPath.planSegment(w, new int[]{0, 16, 0}, new int[]{10, 16, 0}, 8, true, 60_000);
        assertNotNull(seg);
        assertTrue(seg.reachedGoal());
        assertArrayEquals(new int[]{10, 16, 0}, seg.nodes().get(seg.nodes().size() - 1));
    }

    @Test
    void routesAroundFireWhenOpenDetourExists() {
        World w = new World().carve(0, 16, -2, 6, 17, 2);
        w.hazard.add(World.key(3, 16, 0));
        Plan plan = ApproachPath.planExact(w, new int[]{0, 16, 0}, new int[]{6, 16, 0}, 4, true);
        assertNotNull(plan);
        assertTrue(plan.nodes().stream().noneMatch(n -> w.hazardAt(n[0], n[1], n[2])),
                "must route around fire cell when open detour exists");
    }

    @Test
    void crossesFireWhenNoSafeDetourExists() {
        World w = new World().carve(0, 16, 0, 4, 17, 0);
        w.hazard.add(World.key(2, 16, 0));
        Plan plan = ApproachPath.planExact(w, new int[]{0, 16, 0}, new int[]{4, 16, 0}, 0, true);
        assertNotNull(plan);
        assertTrue(plan.cost() >= ApproachPath.HAZARD_COST,
                "crossing unavoidable hazard must include HAZARD_COST");
    }

    @Test
    void wrongToolObstaclePrefersWalkAround() {
        // Obsidian wall between start and target: wrong-tool clearCost = INF forces walk-around.
        World w = new World().carve(0, 16, -2, 6, 17, 2);
        VoxelWorld obsidianWall = new VoxelWorld() {
            @Override public double clearCost(int x, int y, int z) {
                if (x == 3 && z >= -1 && z <= 1 && (y == 16 || y == 17)) return INF;
                return w.clearCost(x, y, z);
            }
            @Override public double supportCost(int x, int y, int z) { return w.supportCost(x, y, z); }
            @Override public boolean needsPlacement(int x, int y, int z) { return w.needsPlacement(x, y, z); }
        };
        Plan plan = ApproachPath.planExact(obsidianWall, new int[]{0, 16, 0}, new int[]{6, 16, 0}, 4, true);
        assertNotNull(plan);
        assertTrue(plan.nodes().stream().noneMatch(n -> n[0] == 3 && Math.abs(n[2]) <= 1),
                "must walk around INF wrong-tool wall");
    }

    @Test
    void exitsHazardImmediatelyInsteadOfMiningAdjacentWall() {
        // Standing in fire at (0,16,0); direct east (1,16,0) is solid wall with hazard-weighted dig cost,
        // while (0,16,1) is an open safe cell to walk around to (4,16,0).
        World w = new World().carve(0, 16, 0, 0, 17, 2).carve(0, 16, 2, 4, 17, 2).carve(4, 16, 0, 4, 17, 2);
        w.hazard.add(World.key(0, 16, 0));
        VoxelWorld hazardDigWorld = new VoxelWorld() {
            @Override public double clearCost(int x, int y, int z) {
                double base = w.clearCost(x, y, z);
                if (base > 0 && !Double.isInfinite(base) && x <= 2 && z <= 2) {
                    return base + ApproachPath.HAZARD_COST * base;
                }
                return base;
            }
            @Override public double supportCost(int x, int y, int z) { return w.supportCost(x, y, z); }
            @Override public boolean needsPlacement(int x, int y, int z) { return w.needsPlacement(x, y, z); }
            @Override public boolean hazardAt(int x, int y, int z) { return w.hazardAt(x, y, z); }
        };
        Plan plan = ApproachPath.planExact(hazardDigWorld, new int[]{0, 16, 0}, new int[]{4, 16, 0}, 4, true);
        assertNotNull(plan);
        int[] firstStep = plan.nodes().get(1);
        assertEquals(0, hazardDigWorld.clearCost(firstStep[0], firstStep[1], firstStep[2]),
                "first step out of hazard must enter open safe cell rather than mining");
        assertArrayEquals(new int[]{0, 16, 1}, firstStep);
    }

    @Test
    void swimsThroughChannelInsteadOfPillaringOverRoof() {
        // 6-block water channel under a solid roof (y=17..18) with open air over the roof at y=19..20:
        // swimming 6 cells through the channel (0 placements) must beat pillaring onto and dropping off the roof.
        World w = new World().carve(-1, 16, 0, 0, 17, 0).carve(7, 16, 0, 8, 17, 0);
        for (int x = 1; x <= 6; x++) {
            w.water.add(World.key(x, 16, 0));
            w.carve(x, 17, 0, x, 17, 0);
        }
        // Roof sits on solid y=18 (`open` has no entry at y=18 -> clearCost > 0), air above at y=19..20.
        w.carve(-1, 19, 0, 8, 20, 0);
        w.open.remove(World.key(0, 18, 0));
        w.open.remove(World.key(7, 18, 0));
        Plan plan = ApproachPath.planExact(w, new int[]{0, 16, 0}, new int[]{8, 16, 0}, 6, true);
        assertNotNull(plan);
        assertEquals(0, plan.placements(), "swimming 6 cells must place zero scaffold blocks: " + plan.nodes());
        assertTrue(plan.nodes().stream().allMatch(n -> n[1] == 16), "stays in channel at y=16");
    }

    @Test
    void walksAndDropsAcrossFallingFloorWithoutScaffold() {
        // Beach sand has a soft cost penalty (supportCost=12) yet is a real solid floor
        // (needsPlacement=false): allowPlacement=false must still walk, step up, and drop onto it.
        World w = new World().carve(0, 14, 0, 5, 19, 0);
        w.open.remove(World.key(1, 16, 0)); // ridge step-up: (1,17,0)
        w.open.remove(World.key(0, 15, 0));
        w.open.remove(World.key(1, 15, 0));
        w.open.remove(World.key(2, 13, 0)); // 2-block drop: (2,14,0)
        w.open.remove(World.key(3, 13, 0));
        VoxelWorld sandBeach = new VoxelWorld() {
            @Override public double clearCost(int x, int y, int z) { return w.clearCost(x, y, z); }
            @Override public double supportCost(int x, int y, int z) {
                double base = w.supportCost(x, y, z);
                return base == 0 ? 12.0 : base;
            }
            @Override public boolean needsPlacement(int x, int y, int z) { return w.needsPlacement(x, y, z); }
        };
        Plan plan = ApproachPath.planSegment(sandBeach, new int[]{0, 16, 0}, new int[]{3, 14, 0}, 0, false, 5_000);
        assertNotNull(plan, "must plan across sand floor without scaffold");
        assertTrue(plan.reachedGoal());
        assertEquals(0, plan.placements());
    }

    @Test
    void avoidsLongSubmergedAquiferDiveWhenDryStaircaseExists() {
        // Air pocket at (0, 10, 0) beside a 15-block submerged aquifer tunnel (-1..-14, y=8..9)
        // leading up to surface (0, 16, 0). The route must not dive >8 cells horizontally
        // underwater (which triggers drowning); it staircases through stone instead.
        World w = new World().carve(0, 10, 0, 0, 11, 0).carve(-15, 16, -1, 10, 17, 1);
        w.water.add(World.key(-1, 9, 0));
        w.water.add(World.key(-1, 10, 0));
        for (int x = -1; x >= -14; x--) {
            w.water.add(World.key(x, 8, 0));
            w.water.add(World.key(x, 9, 0));
        }
        for (int y = 9; y <= 15; y++) {
            w.water.add(World.key(-14, y, 0));
            w.water.add(World.key(-14, y + 1, 0));
        }
        Plan plan = ApproachPath.planExact(w, new int[]{0, 10, 0}, new int[]{0, 16, 0}, 8, true);
        assertNotNull(plan, "must staircase out instead of failing or diving");
        assertTrue(plan.reachedGoal());
        assertTrue(plan.nodes().stream().noneMatch(n -> n[0] <= -10 && n[1] <= 12),
                "must not take 14-block submerged aquifer detour: " + plan.nodes());
        assertNeverStraightDownOrDigUp(plan, w);

        // When already trapped in a flooded bedrock tunnel >8 blocks long, swim route still succeeds.
        for (int x = -14; x <= 0; x++) for (int y = 7; y <= 16; y++) for (int z = -1; z <= 1; z++) {
            if (!w.water.contains(World.key(x, y, z)) && !(x == 0 && y >= 16)) w.bedrock.add(World.key(x, y, z));
        }
        Plan trapped = ApproachPath.planExact(w, new int[]{0, 8, 0}, new int[]{0, 16, 0}, 8, false);
        assertNotNull(trapped, "must still find swim route out of >8-block flooded tunnel");
        assertTrue(trapped.reachedGoal());
    }
}
