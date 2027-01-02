package dev.playertwo.core.category.placing;

import dev.playertwo.core.brain.Goal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Single source of truth for scaffold ownership, 1-thick floor/bridge
 * protection, active build cell reservations, valid scaffold block eligibility,
 * restock re-entrancy guarding, and elevated teardown bounds.
 */
public final class ScaffoldReservation {
    public record Cell(int x, int y, int z) {}

    public record ActiveBuild(
            String name,
            int anchorX,
            int anchorY,
            int anchorZ,
            List<Goal.Placement> placements) {}

    private static final Set<String> REJECTED_SCAFFOLD_ITEMS = Set.of(
            "minecraft:crafting_table",
            "minecraft:obsidian",
            "minecraft:crying_obsidian",
            "minecraft:tnt",
            "minecraft:cactus",
            "minecraft:magma_block",
            "minecraft:respawn_anchor",
            "minecraft:lodestone",
            "minecraft:smithing_table",
            "minecraft:fletching_table",
            "minecraft:cartography_table",
            "minecraft:loom",
            "minecraft:stonecutter",
            "minecraft:grindstone",
            "minecraft:anvil",
            "minecraft:chipped_anvil",
            "minecraft:damaged_anvil"
    );

    private final Deque<Cell> scaffold = new ArrayDeque<>();
    private final Set<Cell> transitScaffold = new HashSet<>();
    private ActiveBuild activeBuild;
    private boolean inRestock;

    public void pushScaffold(int x, int y, int z) {
        scaffold.push(new Cell(x, y, z));
    }

    public Cell peekScaffold() {
        return scaffold.peek();
    }

    public Cell popScaffold() {
        return scaffold.isEmpty() ? null : scaffold.pop();
    }

    public void moveTopToTransit() {
        if (!scaffold.isEmpty()) {
            transitScaffold.add(scaffold.pop());
        }
    }

    public void clearScaffold() {
        scaffold.clear();
    }

    public void clearAll() {
        scaffold.clear();
        transitScaffold.clear();
        activeBuild = null;
        inRestock = false;
    }

    public boolean isScaffoldEmpty() {
        return scaffold.isEmpty();
    }

    public int scaffoldSize() {
        return scaffold.size();
    }

    public boolean containsActiveScaffold(int x, int y, int z) {
        return scaffold.contains(new Cell(x, y, z));
    }

    public boolean isOwnScaffold(int x, int y, int z) {
        Cell cell = new Cell(x, y, z);
        return scaffold.contains(cell) || transitScaffold.contains(cell);
    }

    public List<Cell> activeScaffoldCells() {
        return List.copyOf(scaffold);
    }

    public Set<Cell> ownScaffoldCells() {
        Set<Cell> own = new HashSet<>(scaffold);
        own.addAll(transitScaffold);
        return own;
    }

    public void setActiveBuild(
            String name, int anchorX, int anchorY, int anchorZ, List<Goal.Placement> placements) {
        if (name == null || placements == null) {
            activeBuild = null;
            return;
        }
        activeBuild = new ActiveBuild(name, anchorX, anchorY, anchorZ, List.copyOf(placements));
    }

    public void clearActiveBuild() {
        activeBuild = null;
    }

    public boolean hasActiveBuild() {
        return activeBuild != null;
    }

    public boolean isBuildPlacementCell(int x, int y, int z) {
        return isBuildPlacementCell(activeBuild, x, y, z);
    }

    public static boolean isBuildPlacementCell(ActiveBuild build, int x, int y, int z) {
        if (build == null) return false;
        for (Goal.Placement pl : build.placements()) {
            if (build.anchorX() + pl.x() == x
                    && build.anchorY() + pl.y() == y
                    && build.anchorZ() + pl.z() == z) {
                return true;
            }
        }
        return false;
    }

    public boolean isBuildReservedCell(int x, int y, int z) {
        return isBuildReservedCell(activeBuild, x, y, z);
    }

    /**
     * True if {@code (x, y, z)} lies inside the active build's placement cells or
     * interior/doorway prep cells, so torches or scaffold mining never obstruct or
     * consume the structure being built.
     */
    public static boolean isBuildReservedCell(ActiveBuild build, int x, int y, int z) {
        if (build == null) return false;
        if (isBuildPlacementCell(build, x, y, z)) return true;
        int dx = x - build.anchorX();
        int dy = y - build.anchorY();
        int dz = z - build.anchorZ();
        if ("portal frame".equals(build.name())) {
            return dx >= 0 && dx <= 1 && dy >= 0 && dy <= 2 && dz == 0;
        }
        if ("shelter".equals(build.name())) {
            return (Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= 0 && dy <= 1)
                    || (dx == 0 && dz == 2 && dy >= 0 && dy <= 1);
        }
        return false;
    }

    /**
     * True if {@code (x, y, z)} lies inside the 5x4x5 standing shelter footprint
     * anchored at {@code (anchorX, anchorY, anchorZ)} (floor at {@code dy = -1}
     * through roof at {@code dy = 2}).
     */
    public static boolean isShelterCell(
            int anchorX, int anchorY, int anchorZ, int x, int y, int z) {
        int dx = x - anchorX;
        int dy = y - anchorY;
        int dz = z - anchorZ;
        return Math.abs(dx) <= 2 && Math.abs(dz) <= 2 && dy >= -1 && dy <= 2;
    }

    /**
     * Protects blocks directly underfoot and 1-thick bridge/floor cells below
     * feet level over open air or fluid from being mined as scaffold.
     */
    public static boolean isProtectedSupport(
            int x, int y, int z, int feetX, int feetY, int feetZ, boolean belowIsOpenOrFluid) {
        if (x == feetX && z == feetZ && y < feetY) return true;
        return y < feetY && belowIsOpenOrFluid;
    }

    public boolean isProtectedFromScaffoldHarvest(
            int x, int y, int z, int feetX, int feetY, int feetZ, boolean belowIsOpenOrFluid) {
        return isOwnScaffold(x, y, z)
                || isBuildReservedCell(x, y, z)
                || isProtectedSupport(x, y, z, feetX, feetY, feetZ, belowIsOpenOrFluid);
    }

    public static boolean isRejectedScaffoldId(String itemId) {
        return itemId == null || itemId.isEmpty() || REJECTED_SCAFFOLD_ITEMS.contains(itemId);
    }

    /**
     * Valid scaffold block predicate: full-cube block item with no block entity,
     * not falling, and not a hazard or utility block.
     */
    public static boolean isValidScaffoldItem(
            String itemId,
            boolean isBlockItem,
            boolean fullCollisionShape,
            boolean hazardOrFalling,
            boolean hasBlockEntity) {
        if (isRejectedScaffoldId(itemId)) return false;
        return isBlockItem && fullCollisionShape && !hazardOrFalling && !hasBlockEntity;
    }

    public boolean tryEnterRestock() {
        if (inRestock) return false;
        inRestock = true;
        return true;
    }

    public void exitRestock() {
        inRestock = false;
    }

    public boolean isInRestock() {
        return inRestock;
    }

    /**
     * Keep teardown from descending below elevated grounded terrain when the
     * companion is grounded off scaffold and the next scaffold block is out of reach.
     */
    public static boolean shouldAbandonTeardownBelowElevation(
            boolean onGround,
            double bodyY,
            int topY,
            double distSq,
            double reachSq,
            boolean standingOnScaffold) {
        return distSq > reachSq && onGround && topY <= bodyY - 2 && !standingOnScaffold;
    }

    public static boolean shouldAbandonTeardownAboveBody(
            boolean onGround, double bodyY, int topY, boolean standingOnScaffold) {
        return onGround && topY > bodyY + 4 && !standingOnScaffold;
    }

    public static boolean shouldSkipUnderfootOnTeardown(
            boolean isDirectlyBelowFeet, boolean openBelow1, boolean openBelow2, boolean openBelow3) {
        return isDirectlyBelowFeet && !(openBelow1 && openBelow2 && openBelow3);
    }
}
