package dev.playertwo.core.work;

import com.google.gson.*;
import java.util.*;

/**
 * A standing instruction: a job at a marked place, over an area, limited by an item or block filter, with a priority,
 * optionally paused by redstone, for one companion or any. {@code link} is the other end for jobs that move items.
 *
 * @param filter  item/block ids or {@code namespace:*}
 * @param deny    the filter lists what to leave alone instead of what to act on
 * @param companion roster number it is meant for, 0 for any
 * @param count   how many to keep in stock, for the jobs that count
 */
public record Order(int id, String job, Spot at, int radius, int height, List<String> filter, boolean deny,
                    int priority, boolean redstonePause, int companion, Spot link, int count) {
    public static final int MIN_PRIORITY = -5, MAX_PRIORITY = 5, MAX_RADIUS = 32;

    public Order {
        radius = Math.max(0, Math.min(MAX_RADIUS, radius));
        height = Math.max(0, Math.min(16, height));
        priority = Math.max(MIN_PRIORITY, Math.min(MAX_PRIORITY, priority));
        filter = List.copyOf(filter);
    }

    public static Order of(int id, String job, Spot at, int radius) {
        return new Order(id, job, at, radius, 3, List.of(), false, 0, false, 0, null, 64);
    }

    /** May this item or block be acted on? An empty filter allows everything. */
    public boolean allows(String itemId) {
        if (filter.isEmpty()) return true;
        int c = itemId.indexOf(':');
        boolean listed = filter.contains(itemId) || c > 0 && filter.contains(itemId.substring(0, c) + ":*");
        return listed != deny;
    }

    public boolean covers(int x, int y, int z) {
        return Math.abs(x - at.x()) <= radius && Math.abs(z - at.z()) <= radius && y >= at.y() - height && y <= at.y() + height;
    }

    public Order withFilter(List<String> f, boolean d) { return new Order(id, job, at, radius, height, f, d, priority, redstonePause, companion, link, count); }
    public Order withPriority(int p) { return new Order(id, job, at, radius, height, filter, deny, p, redstonePause, companion, link, count); }
    public Order withRadius(int r) { return new Order(id, job, at, r, height, filter, deny, priority, redstonePause, companion, link, count); }
    public Order withRedstone(boolean r) { return new Order(id, job, at, radius, height, filter, deny, priority, r, companion, link, count); }
    public Order withCompanion(int c) { return new Order(id, job, at, radius, height, filter, deny, priority, redstonePause, c, link, count); }
    public Order withLink(Spot l) { return new Order(id, job, at, radius, height, filter, deny, priority, redstonePause, companion, l, count); }
    public Order withCount(int n) { return new Order(id, job, at, radius, height, filter, deny, priority, redstonePause, companion, link, n); }

    public String describe() {
        StringBuilder b = new StringBuilder("#" + id + " " + job + " at " + at.show() + " r" + radius);
        if (link != null) b.append(" -> ").append(link.show());
        if (!filter.isEmpty()) b.append(deny ? " except " : " only ").append(String.join(", ", filter));
        if (priority != 0) b.append(" priority ").append(priority);
        if (redstonePause) b.append(" redstone-pausable");
        if (companion != 0) b.append(" for p").append(companion);
        return b.toString();
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id); o.addProperty("job", job); o.add("at", at.toJson());
        o.addProperty("radius", radius); o.addProperty("height", height);
        JsonArray f = new JsonArray(); filter.forEach(f::add); o.add("filter", f);
        o.addProperty("deny", deny); o.addProperty("priority", priority); o.addProperty("redstone", redstonePause);
        o.addProperty("companion", companion); o.addProperty("count", count);
        if (link != null) o.add("link", link.toJson());
        return o;
    }

    public static Order fromJson(JsonObject o) {
        List<String> f = new ArrayList<>();
        o.getAsJsonArray("filter").forEach(e -> f.add(e.getAsString()));
        return new Order(o.get("id").getAsInt(), o.get("job").getAsString(), Spot.fromJson(o.getAsJsonObject("at")),
                o.get("radius").getAsInt(), o.get("height").getAsInt(), f, o.get("deny").getAsBoolean(), o.get("priority").getAsInt(),
                o.get("redstone").getAsBoolean(), o.get("companion").getAsInt(),
                o.has("link") ? Spot.fromJson(o.getAsJsonObject("link")) : null, o.get("count").getAsInt());
    }
}
