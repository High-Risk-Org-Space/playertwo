package dev.playertwo.core.category.finding;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Long-range exploration maths, kept pure so it can be unit-tested without a world.
 *
 * <p>Plays-fair rule for everything built on this: bearings come from watching an eye of ender fly (the same
 * information a player gets), and structure blocks are only counted in chunks that are already loaded. Nothing
 * here, or in its callers, asks the server where a structure is.
 */
public final class Exploration {
    private Exploration() {}

    /** A point on the XZ plane. */
    public record Point(double x, double z) {
        public double dist(Point o) { return Math.hypot(x - o.x, z - o.z); }
        public Point plus(double dx, double dz) { return new Point(x + dx, z + dz); }
    }

    /** A direction observed from a point: where an eye was thrown from, and which way it flew. */
    public record Bearing(Point from, double dx, double dz) {
        public Bearing {
            double len = Math.hypot(dx, dz);
            if (len < 1e-9) throw new IllegalArgumentException("a bearing needs a direction");
            dx /= len;
            dz /= len;
        }

        public static Bearing toward(Point from, Point to) { return new Bearing(from, to.x - from.x, to.z - from.z); }

        /** Compass word for chat: north is -z, east is +x. */
        public String compass() {
            String ns = dz < -0.38 ? "north" : dz > 0.38 ? "south" : "";
            String ew = dx > 0.38 ? "east" : dx < -0.38 ? "west" : "";
            return ns.isEmpty() ? ew : ew.isEmpty() ? ns : ns + ew;
        }
    }

    /** Below this sine of the angle between two bearings they are too near-parallel to triangulate from. */
    static final double MIN_SIN = 0.05;

    /**
     * Where two bearings cross, or empty if they are near-parallel (walk further sideways and throw again) or the
     * crossing lies behind either throw (the estimate would be nonsense; the newest bearing is the truth).
     */
    public static Optional<Point> intersect(Bearing a, Bearing b) {
        double cross = a.dx * b.dz - a.dz * b.dx;
        if (Math.abs(cross) < MIN_SIN) return Optional.empty();
        double rx = b.from.x - a.from.x, rz = b.from.z - a.from.z;
        double t = (rx * b.dz - rz * b.dx) / cross;   // along a
        double s = (rx * a.dz - rz * a.dx) / cross;   // along b
        if (t <= 0 || s <= 0) return Optional.empty();
        return Optional.of(a.from.plus(a.dx * t, a.dz * t));
    }

    /**
     * The second throw point after a first bearing: forward along it, but offset sideways. Walking straight at
     * the target keeps both bearings on the same line, which never triangulates; the sideways offset is the
     * baseline that makes the second bearing cross the first at a usable angle.
     */
    public static Point offsetLeg(Point from, Bearing b, double forward, double side) {
        return from.plus(b.dx * forward - b.dz * side, b.dz * forward + b.dx * side);
    }

    /** A leg toward a target, capped in length and stopping short by {@code stopShort} (0 to go all the way). */
    public static Point cappedLeg(Point from, Point target, double maxLeg, double stopShort) {
        double d = from.dist(target);
        double go = Math.min(maxLeg, Math.max(0, d - stopShort));
        if (d < 1e-9 || go <= 0) return from;
        return from.plus((target.x - from.x) / d * go, (target.z - from.z) / d * go);
    }

    /**
     * Best intersection for the latest bearing against prior bearings, searching newest-first.
     *
     * <p>When walking straight toward an earlier estimate, consecutive bearings are collinear and cannot
     * triangulate against each other, while an earlier offset bearing still provides the baseline. If the
     * latest bearing overshot the immediately preceding one, return empty so the caller sidesteps locally
     * instead of intersecting against a distant older bearing.
     */
    public static Optional<Point> triangulate(List<Bearing> bearings) {
        if (bearings.size() < 2) return Optional.empty();
        Bearing last = bearings.get(bearings.size() - 1);
        if (overshot(bearings.get(bearings.size() - 2), last)) return Optional.empty();
        for (int i = bearings.size() - 2; i >= 0; i--) {
            Optional<Point> hit = intersect(bearings.get(i), last);
            if (hit.isPresent()) return hit;
        }
        return Optional.empty();
    }

    /**
     * One stronghold-approach hop toward a triangulated estimate.
     *
     * <p>Advances at most {@code maxLeg} blocks so per-leg watchdog and sidestep budgets stay bounded, and
     * sets {@code throwNext} only when the companion is already within {@code maxLeg} of {@code target} or
     * accumulated travel since the last throw reaches {@code rethrowInterval}.
     */
    public record ApproachStep(Point legTo, double nextWalked, boolean throwNext) {}

    public static ApproachStep strongholdApproachStep(
            Point from, Point target, double walkedSinceThrow, double maxLeg, double rethrowInterval) {
        double remaining = from.dist(target);
        Point legTo = cappedLeg(from, target, maxLeg, 0);
        double nextWalked = walkedSinceThrow + from.dist(legTo);
        boolean throwNext = remaining <= maxLeg || nextWalked >= rethrowInterval;
        return new ApproachStep(legTo, nextWalked, throwNext);
    }

    /** True when a new bearing points back the way the previous one pointed: the target was overshot. */
    public static boolean overshot(Bearing before, Bearing after) {
        return before.dx * after.dx + before.dz * after.dz < -0.5;
    }

    /** Dominant cardinal dig direction (0 east, 1 south, 2 west, 3 north) toward {@code target}, else {@code fallbackDir}. */
    public static int chooseDigDir(double curX, double curZ, Point target, int fallbackDir) {
        if (target == null) return fallbackDir;
        double dx = target.x() - curX;
        double dz = target.z() - curZ;
        if (Math.hypot(dx, dz) <= 8.0) return fallbackDir;
        if (Math.abs(dx) >= Math.abs(dz)) return dx >= 0 ? 0 : 2;
        return dz >= 0 ? 1 : 3;
    }

    /** Unit heading for a cardinal word, or null for anything else. */
    public static double[] heading(String cardinal) {
        return switch (cardinal) {
            case "north" -> new double[] {0, -1};
            case "south" -> new double[] {0, 1};
            case "east" -> new double[] {1, 0};
            case "west" -> new double[] {-1, 0};
            default -> null;
        };
    }

    /**
     * Fortress sweep waypoints from an origin: long east/west legs, stepping south by {@code spacing} between
     * them. Nether fortresses generate in north-south strips, so crossing strips east-west (the route players
     * use) finds one far sooner than wandering; the spacing is about one generation region, so consecutive legs
     * sample fresh strips instead of re-crossing the same one. Detection happens along the way, not just at the
     * waypoints.
     */
    public static List<Point> fortressSweep(Point origin, double leg, double spacing, int legs) {
        List<Point> out = new ArrayList<>();
        double x = origin.x, z = origin.z;
        for (int i = 0; i < legs; i++) {
            x += (i % 2 == 0 ? leg : -leg);
            out.add(new Point(x, z));
            if (i + 1 < legs) {
                z += spacing;
                out.add(new Point(x, z));
            }
        }
        return out;
    }
}
