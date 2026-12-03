package dev.playertwo.core.work;

import com.google.gson.*;
import java.util.*;
import java.util.function.Predicate;

/** One player's work orders and named places. */
public final class Orders {
    private final Map<Integer, Order> orders = new LinkedHashMap<>();
    private final Map<String, Spot> places = new TreeMap<>();
    private int nextId = 1;

    public Order add(String job, Spot at, int radius) {
        Order o = Order.of(nextId++, job, at, radius);
        orders.put(o.id(), o);
        return o;
    }

    public void put(Order o) { orders.put(o.id(), o); nextId = Math.max(nextId, o.id() + 1); }
    public void clear() { orders.clear(); }
    public boolean remove(int id) { return orders.remove(id) != null; }
    public Optional<Order> get(int id) { return Optional.ofNullable(orders.get(id)); }
    public Collection<Order> all() { return orders.values(); }
    public Optional<Order> last() { return orders.values().stream().reduce((a, b) -> b); }

    public void place(String name, Spot at) { places.put(name.toLowerCase(Locale.ROOT), at); }
    public boolean forget(String name) { return places.remove(name.toLowerCase(Locale.ROOT)) != null; }
    public Optional<Spot> place(String name) { return Optional.ofNullable(places.get(name.toLowerCase(Locale.ROOT))); }
    public Map<String, Spot> places() { return Collections.unmodifiableMap(places); }

    /**
     * The orders this companion could take now, best first: highest priority, then least recently worked (so equal
     * orders take turns).
     *
     * @param usable the world's say: right dimension, not paused by redstone, the role allows it
     */
    public List<Order> candidates(int companion, Predicate<Order> usable, Map<Integer, Long> lastWorked) {
        return orders.values().stream()
                .filter(o -> (o.companion() == 0 || o.companion() == companion) && usable.test(o))
                .sorted(Comparator.<Order>comparingInt(o -> -o.priority())
                        .thenComparingLong(o -> lastWorked.getOrDefault(o.id(), Long.MIN_VALUE))
                        .thenComparingInt(Order::id))
                .toList();
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject(), p = new JsonObject();
        JsonArray a = new JsonArray();
        orders.values().forEach(x -> a.add(x.toJson()));
        places.forEach((k, v) -> p.add(k, v.toJson()));
        o.add("orders", a); o.add("places", p); o.addProperty("next", nextId);
        return o;
    }

    public static Orders fromJson(JsonObject o) {
        Orders r = new Orders();
        if (o.has("orders")) o.getAsJsonArray("orders").forEach(e -> r.put(Order.fromJson(e.getAsJsonObject())));
        if (o.has("places")) o.getAsJsonObject("places").entrySet().forEach(e -> r.places.put(e.getKey(), Spot.fromJson(e.getValue().getAsJsonObject())));
        if (o.has("next")) r.nextId = Math.max(r.nextId, o.get("next").getAsInt());
        return r;
    }
}
