package dev.playertwo.core.work;

import com.google.gson.*;
import java.util.*;

/**
 * Points of interest shared by every companion of one owner: where the base, farm, ranch,
 * mine and constructions are, so work happens at those places instead of wherever a
 * companion happens to stand (no fresh mine shaft / farm plot / herd hunt per job).
 * Registered automatically when a companion builds, plants, breeds or prospects, and
 * consulted by gather jobs (ranch/farm/mine anchors) and idle work through the same
 * planner/job path as explicit orders.
 */
public final class Pois {
    public enum Kind { BASE, FARM, RANCH, MINE, CONSTRUCTION, STATION, STORAGE, PORTAL }

    public record Poi(Kind kind, String name, Spot at, int radius, String detail) {
        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("kind", kind.name()); o.addProperty("name", name); o.add("at", at.toJson());
            o.addProperty("radius", radius); o.addProperty("detail", detail);
            return o;
        }
        public static Poi fromJson(JsonObject o) {
            return new Poi(Kind.valueOf(o.get("kind").getAsString()), o.get("name").getAsString(),
                    Spot.fromJson(o.getAsJsonObject("at")), o.has("radius") ? o.get("radius").getAsInt() : 16,
                    o.has("detail") ? o.get("detail").getAsString() : "");
        }
    }

    private final List<Poi> pois = new ArrayList<>();

    /** Register or move the named POI; one entry per kind+name. Returns false when
     *  the identical kind+name+cell is already registered (detail refreshed in
     *  memory only): callers re-register every tick while working at a POI
     *  (ranch herd, segment 51304101027 registerPoi x19435), and an unchanged
     *  registration is not a decision, an event, or a state change. */
    public boolean register(Kind kind, String name, Spot at, int radius, String detail) {
        for (int i = 0; i < pois.size(); i++) {
            Poi old = pois.get(i);
            if (old.kind() == kind && old.name().equals(name)) {
                pois.set(i, new Poi(kind, name, at, radius, detail));
                return !old.at().equals(at);
            }
        }
        pois.add(new Poi(kind, name, at, radius, detail));
        return true;
    }

    public List<Poi> all() { return List.copyOf(pois); }

    /** Nearest POI of a kind in a dimension to a spot, if any. */
    public Optional<Poi> nearest(Kind kind, Spot from) {
        return pois.stream().filter(p -> p.kind() == kind && p.at().dim().equals(from.dim()))
                .min(Comparator.comparingDouble(p -> dist2(p.at(), from)));
    }

    public Optional<Poi> named(Kind kind, String name) {
        return pois.stream().filter(p -> p.kind() == kind && p.name().equals(name)).findFirst();
    }

    private static double dist2(Spot a, Spot b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }

    public JsonArray toJson() {
        JsonArray a = new JsonArray();
        pois.forEach(p -> a.add(p.toJson()));
        return a;
    }

    public static Pois fromJson(JsonArray a) {
        Pois r = new Pois();
        if (a != null) a.forEach(e -> r.pois.add(Poi.fromJson(e.getAsJsonObject())));
        return r;
    }
}
