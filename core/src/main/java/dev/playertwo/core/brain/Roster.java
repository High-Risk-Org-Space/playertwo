package dev.playertwo.core.brain;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Every companion in a world, loaded or not, keyed by its entity UUID. Numbers stay unique. */
public final class Roster {
    public record Entry(UUID id, int number, UUID owner, String dimension, int x, int y, int z) {}

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();

    public Optional<Entry> get(UUID id) { return Optional.ofNullable(entries.get(id)); }

    /** @return true if anything changed */
    public boolean put(Entry e) { return !e.equals(entries.put(e.id(), e)); }

    public boolean remove(UUID id) { return entries.remove(id) != null; }

    public List<Entry> all() { return entries.values().stream().sorted(Comparator.comparingInt(Entry::number)).toList(); }

    /** Smallest number from 2 up that neither the roster nor {@code alsoUsed} holds. */
    public int nextNumber(Collection<Integer> alsoUsed) {
        Set<Integer> used = new java.util.HashSet<>(alsoUsed);
        entries.values().forEach(e -> used.add(e.number()));
        int n = 2;
        while (used.contains(n)) n++;
        return n;
    }

    public JsonObject toJson() {
        JsonArray list = new JsonArray();
        for (Entry e : all()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", e.id().toString());
            o.addProperty("number", e.number());
            if (e.owner() != null) o.addProperty("owner", e.owner().toString());
            o.addProperty("dimension", e.dimension());
            o.addProperty("x", e.x()); o.addProperty("y", e.y()); o.addProperty("z", e.z());
            list.add(o);
        }
        JsonObject root = new JsonObject();
        root.add("companions", list);
        return root;
    }

    public static Roster fromJson(JsonObject root) {
        Roster r = new Roster();
        if (!root.has("companions")) return r;
        for (JsonElement el : new ArrayList<>(root.getAsJsonArray("companions").asList())) {
            JsonObject o = el.getAsJsonObject();
            r.put(new Entry(UUID.fromString(o.get("id").getAsString()), o.get("number").getAsInt(),
                    o.has("owner") ? UUID.fromString(o.get("owner").getAsString()) : null, o.get("dimension").getAsString(),
                    o.get("x").getAsInt(), o.get("y").getAsInt(), o.get("z").getAsInt()));
        }
        return r;
    }
}
