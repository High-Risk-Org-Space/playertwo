package dev.playertwo.core.work;

import com.google.gson.JsonObject;

/** A block position in a dimension. */
public record Spot(String dim, int x, int y, int z) {
    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("dim", dim); o.addProperty("x", x); o.addProperty("y", y); o.addProperty("z", z);
        return o;
    }

    public static Spot fromJson(JsonObject o) {
        return new Spot(o.get("dim").getAsString(), o.get("x").getAsInt(), o.get("y").getAsInt(), o.get("z").getAsInt());
    }

    public String show() { return x + ", " + y + ", " + z; }
}
