package dev.playertwo.core.report;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Meaningful movement for failure dumps: waypoints, stops and activity changes, not one line
 * per game second. Samples at the same block with the same activity/target/navigation collapse
 * into one xN line with first/last tick. A continuous walk in one activity also collapses into
 * one segment (first position -&gt; last position) until the activity, target or navigation state
 * changes, the companion stops, or the segment gets long enough that a fresh waypoint is useful.
 */
public final class MovementTrail {
    private static final int MAX_SEGMENT_BLOCKS = 32;

    private static final class Segment {
        final long firstTick;
        long lastTick;
        final int firstX, firstY, firstZ;
        int lastX, lastY, lastZ;
        final String activity, target, nav;
        int samples = 1;

        Segment(long tick, int x, int y, int z, String activity, String target, String nav) {
            firstTick = lastTick = tick;
            firstX = lastX = x; firstY = lastY = y; firstZ = lastZ = z;
            this.activity = activity; this.target = target; this.nav = nav;
        }

        boolean sameWork(String activity, String target, String nav) {
            return this.activity.equals(activity) && this.target.equals(target) && this.nav.equals(nav);
        }

        int span() {
            return Math.max(Math.abs(lastX - firstX), Math.max(Math.abs(lastY - firstY), Math.abs(lastZ - firstZ)));
        }

        String format() {
            StringBuilder b = new StringBuilder("t=").append(firstTick);
            if (lastTick > firstTick) b.append("..").append(lastTick);
            if (samples > 1) b.append(" x").append(samples);
            b.append(" pos=").append(firstX).append(", ").append(firstY).append(", ").append(firstZ);
            if (lastX != firstX || lastY != firstY || lastZ != firstZ)
                b.append(" -> ").append(lastX).append(", ").append(lastY).append(", ").append(lastZ);
            if (!activity.isEmpty()) b.append(" activity=").append(activity);
            if (!target.isEmpty()) b.append(" target=").append(target);
            if (!nav.isEmpty()) b.append(" nav=").append(nav);
            return b.toString();
        }
    }

    private final int capacity;
    private final Deque<Segment> segments = new ArrayDeque<>();

    public MovementTrail(int capacity) { this.capacity = Math.max(4, capacity); }

    public synchronized void add(long tick, int x, int y, int z, String activity, String target, String nav) {
        activity = activity == null ? "" : activity;
        target = target == null ? "" : target;
        nav = nav == null ? "" : nav;
        Segment last = segments.peekLast();
        if (last != null && last.sameWork(activity, target, nav)) {
            int dx = x - last.firstX, dy = y - last.firstY, dz = z - last.firstZ;
            boolean stationary = x == last.lastX && y == last.lastY && z == last.lastZ;
            boolean withinSegment = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) <= MAX_SEGMENT_BLOCKS;
            // Standing still is always one collapsed stop. Walking is one segment until it is
            // long enough to deserve another waypoint; a stop after walking is a new segment
            // only when activity/target/nav changed, otherwise the segment end is the stop.
            if (stationary || withinSegment) {
                last.lastTick = tick;
                last.lastX = x; last.lastY = y; last.lastZ = z;
                last.samples++;
                return;
            }
        }
        segments.addLast(new Segment(tick, x, y, z, activity, target, nav));
        while (segments.size() > capacity) segments.removeFirst();
    }

    public synchronized List<String> lines() {
        List<String> out = new ArrayList<>();
        for (Segment s : segments) out.add(s.format());
        return out;
    }

    public synchronized int size() { return segments.size(); }
}
