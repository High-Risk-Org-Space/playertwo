package dev.playertwo.core.storage;

import com.google.gson.*;
import dev.playertwo.core.work.Spot;
import java.util.*;

/**
 * What one player's companions remember about containers: what was in them when last looked, which the player marked
 * as places to put things or to leave alone, and what to keep in stock.
 */
public final class Storage {
    public enum Mark { NONE, DEPOSIT, EXCLUDED }

    /** @param free whether it had an empty slot when last seen */
    public record Chest(Spot at, Mark mark, Map<String, Integer> contents, boolean free) {}

    private final Map<Spot, Chest> chests = new LinkedHashMap<>();
    /** item -> how many to keep on hand. */
    private final Map<String, Integer> stock = new LinkedHashMap<>();

    /** Record what a container holds now; any mark on it stays. */
    public void saw(Spot at, Map<String, Integer> contents, boolean free) {
        Chest old = chests.get(at);
        chests.put(at, new Chest(at, old == null ? Mark.NONE : old.mark(), new TreeMap<>(contents), free));
    }

    public void mark(Spot at, Mark mark) {
        Chest old = chests.get(at);
        chests.put(at, old == null ? new Chest(at, mark, new TreeMap<>(), true) : new Chest(at, mark, old.contents(), old.free()));
    }

    /** The container isn't there any more. */
    public void gone(Spot at) { chests.remove(at); }

    public Optional<Chest> get(Spot at) { return Optional.ofNullable(chests.get(at)); }
    public Collection<Chest> all() { return chests.values(); }

    private static double dist(Spot a, Spot b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private List<Chest> near(Spot from, int range) {
        return chests.values().stream()
                .filter(c -> c.mark() != Mark.EXCLUDED && c.at().dim().equals(from.dim()) && dist(c.at(), from) <= (double) range * range)
                .sorted(Comparator.comparingDouble(c -> dist(c.at(), from))).toList();
    }

    /** Where to put an item, best first: marked deposit chests, then ones already holding it, then any not excluded. */
    public List<Spot> depositTargets(String item, Spot from, int range) {
        List<Chest> near = near(from, range);
        Set<Spot> out = new LinkedHashSet<>();
        for (Chest c : near) if (c.mark() == Mark.DEPOSIT && c.contents().containsKey(item) && c.free()) out.add(c.at());
        for (Chest c : near) if (c.mark() == Mark.DEPOSIT) out.add(c.at());
        for (Chest c : near) if (c.contents().containsKey(item)) out.add(c.at());
        for (Chest c : near) if (c.free()) out.add(c.at());
        return new ArrayList<>(out);
    }

    /** Containers remembered to hold an item, nearest first. */
    public List<Spot> holding(String item, Spot from, int range) {
        return near(from, range).stream().filter(c -> c.contents().getOrDefault(item, 0) > 0).map(Chest::at).toList();
    }

    /** Distance to the nearest remembered container holding {@code item}, if any in range. */
    public OptionalDouble nearestDistance(String item, Spot from, int range) {
        return near(from, range).stream()
                .filter(c -> c.contents().getOrDefault(item, 0) > 0)
                .mapToDouble(c -> Math.sqrt(dist(c.at(), from))).min();
    }

    /** Everything remembered to be within reach, summed. */
    public Map<String, Integer> available(Spot from, int range) {
        Map<String, Integer> out = new HashMap<>();
        for (Chest c : near(from, range)) c.contents().forEach((k, v) -> out.merge(k, v, Integer::sum));
        return out;
    }

    public void keep(String item, int count) { if (count <= 0) stock.remove(item); else stock.put(item, count); }
    public Map<String, Integer> stockRules() { return Collections.unmodifiableMap(stock); }

    public JsonObject toJson() {
        JsonObject o = new JsonObject(), s = new JsonObject();
        JsonArray a = new JsonArray();
        for (Chest c : chests.values()) {
            JsonObject x = c.at().toJson();
            x.addProperty("mark", c.mark().name()); x.addProperty("free", c.free());
            JsonObject n = new JsonObject(); c.contents().forEach(n::addProperty); x.add("contents", n);
            a.add(x);
        }
        stock.forEach(s::addProperty);
        o.add("chests", a); o.add("stock", s);
        return o;
    }

    public static Storage fromJson(JsonObject o) {
        Storage r = new Storage();
        if (o.has("chests")) for (JsonElement e : o.getAsJsonArray("chests")) {
            JsonObject x = e.getAsJsonObject();
            Map<String, Integer> contents = new TreeMap<>();
            x.getAsJsonObject("contents").entrySet().forEach(c -> contents.put(c.getKey(), c.getValue().getAsInt()));
            Spot at = Spot.fromJson(x);
            r.chests.put(at, new Chest(at, Mark.valueOf(x.get("mark").getAsString()), contents, x.get("free").getAsBoolean()));
        }
        if (o.has("stock")) o.getAsJsonObject("stock").entrySet().forEach(e -> r.stock.put(e.getKey(), e.getValue().getAsInt()));
        return r;
    }
}
