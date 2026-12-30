package dev.playertwo.core.category.finding;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure geometric helpers for dry-ground, inland-shore, seafloor-entry, and
 * ceilinged-dimension floor scanning, kept free of Minecraft types so every
 * invariant can be unit-tested in {@code :core:test}.
 */
public final class DryShoreSearch {
    private DryShoreSearch() {}

    /** Visitor for 2D XZ offsets emitted by surface sampling patterns. */
    @FunctionalInterface
    public interface OffsetVisitor {
        void visit(int dx, int dz);
    }

    /**
     * Cardinal support summary around a candidate standing cell {@code (x, y, z)}.
     * {@code dryNeighbors} counts horizontal neighbors at {@code y - 1} that are
     * solid and free of fluid; {@code feetWetEdge} is true when any horizontal
     * neighbor at {@code y} contains fluid.
     */
    public record ShoreSupport(int dryNeighbors, boolean feetWetEdge) {
        /** Four dry solid neighbors around the feet and no adjacent fluid at feet level. */
        public boolean isInland() {
            return !feetWetEdge && dryNeighbors == 4;
        }

        /** Non-wet-edge ground supported by at least {@code minDryNeighbors} dry neighbors. */
        public boolean isDryLanding(int minDryNeighbors) {
            return !feetWetEdge && dryNeighbors >= minDryNeighbors;
        }

        /** Evaluate cardinal support from 4-element horizontal neighbor flags. */
        public static ShoreSupport evaluate(
                boolean[] neighborFeetFluid,
                boolean[] neighborBelowSolid,
                boolean[] neighborBelowFluid) {
            int n = Math.min(neighborFeetFluid.length,
                    Math.min(neighborBelowSolid.length, neighborBelowFluid.length));
            int dry = 0;
            boolean wetEdge = false;
            for (int i = 0; i < n; i++) {
                if (neighborFeetFluid[i]) wetEdge = true;
                if (neighborBelowSolid[i] && !neighborBelowFluid[i]) dry++;
            }
            return new ShoreSupport(dry, wetEdge);
        }
    }

    /**
     * Tracks the closest candidate while optionally preferring inland ground
     * ({@link ShoreSupport#isInland()}) over a narrower shore edge.
     */
    public static final class CandidateSelector<T> {
        private final boolean preferInland;
        private T bestInland;
        private double bestInlandDistSq = Double.MAX_VALUE;
        private T bestFallback;
        private double bestFallbackDistSq = Double.MAX_VALUE;

        public CandidateSelector(boolean preferInland) {
            this.preferInland = preferInland;
        }

        public void offer(T candidate, double distSq, boolean inland) {
            if (preferInland && inland && distSq < bestInlandDistSq) {
                bestInlandDistSq = distSq;
                bestInland = candidate;
            }
            if (distSq < bestFallbackDistSq) {
                bestFallbackDistSq = distSq;
                bestFallback = candidate;
            }
        }

        public boolean hasInland() {
            return bestInland != null;
        }

        public T best() {
            if (preferInland && bestInland != null) return bestInland;
            return bestFallback;
        }
    }

    /**
     * Visit XZ offsets in {@code [-maxRadius, maxRadius]} using {@code innerStep}
     * within {@code innerRadius} and {@code outerStep} outside it.
     */
    public static void forEachSurfaceOffset(
            int maxRadius, int innerRadius, int innerStep, int outerStep, OffsetVisitor visitor) {
        if (maxRadius < 0 || innerStep <= 0 || outerStep <= 0) return;
        for (int dx = -maxRadius; dx <= maxRadius; dx += innerStep) {
            for (int dz = -maxRadius; dz <= maxRadius; dz += innerStep) {
                if (Math.abs(dx) > innerRadius || Math.abs(dz) > innerRadius) {
                    if (Math.floorMod(dx, outerStep) != 0 || Math.floorMod(dz, outerStep) != 0) continue;
                }
                visitor.visit(dx, dz);
            }
        }
    }

    /**
     * Vertical search offsets starting at {@code 0} and expanding symmetrically
     * ({@code 0, +1, -1, +2, -2, ...}) up to {@code maxDy}.
     */
    public static int[] verticalSearchOffsets(int maxDy) {
        if (maxDy <= 0) return new int[]{0};
        int[] out = new int[1 + maxDy * 2];
        out[0] = 0;
        int idx = 1;
        for (int dy = 1; dy <= maxDy; dy++) {
            out[idx++] = dy;
            out[idx++] = -dy;
        }
        return out;
    }

    /**
     * Square-ring perimeter XZ offsets around {@code (0, 0)} for radii
     * {@code step, 2*step, ..., maxRing}.
     */
    public static List<int[]> radialOffsets(int maxRing, int step) {
        List<int[]> out = new ArrayList<>();
        if (maxRing <= 0 || step <= 0) return out;
        for (int r = step; r <= maxRing; r += step) {
            for (int dx = -r; dx <= r; dx += step) {
                for (int dz = -r; dz <= r; dz += step) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    out.add(new int[]{dx, dz});
                }
            }
        }
        return out;
    }
}
