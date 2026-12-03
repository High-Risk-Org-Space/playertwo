package dev.playertwo.core.adapter;

import com.google.gson.*;
import java.util.*;

/**
 * Reads a mod's recipe straight from its data file, for the many whose recipe objects don't describe themselves through
 * the game's interface. A pack says where the inputs and the result are; the shapes of the entries themselves are the
 * handful every mod uses. Anything that can't be done with items (fluids, gases without an item form) is refused.
 */
public final class RecipeJson {
    private RecipeJson() {}

    /** A gas or infusion type and the item that provides it, {@code per} units each. */
    public record Chemical(String item, int per) {}

    /**
     * @param inputs    dotted paths; a trailing {@code []} means every element of the array is a separate input
     *                  (otherwise an array lists alternatives). A path that isn't there is skipped.
     * @param centre    a path whose input goes in last, into the station itself (pedestal recipes), or null
     * @param output    path of the result
     * @param chemical  path of a chemical input, or null
     */
    public record Shape(List<String> inputs, String centre, String output, String chemical, Map<String, Chemical> chemicals) {}

    /** {@code alternatives} are item ids, or tags written {@code #namespace:path}. */
    public record Slot(List<String> alternatives, int count) {}

    public record Parsed(List<Slot> inputs, String output, int outputCount) {}

    private static final class No extends RuntimeException { No() { super(null, null, false, false); } }

    public static Optional<Parsed> parse(JsonObject recipe, Shape shape) {
        try {
            if (recipe.has("type") && recipe.get("type").getAsString().endsWith(":conditional"))
                recipe = recipe.getAsJsonArray("recipes").get(0).getAsJsonObject().getAsJsonObject("recipe");
            for (String fluid : new String[] {"inputFluid", "fluid", "fluidInput", "water"}) if (recipe.has(fluid)) return Optional.empty();
            List<Slot> in = new ArrayList<>();
            for (String path : shape.inputs()) {
                boolean each = path.endsWith("[]");
                JsonElement e = at(recipe, each ? path.substring(0, path.length() - 2) : path);
                if (e == null) continue;
                if (each) e.getAsJsonArray().forEach(x -> in.add(slot(x)));
                else in.add(slot(e));
            }
            if (shape.chemical() != null) {
                JsonObject c = at(recipe, shape.chemical()).getAsJsonObject();
                String kind = c.has("tag") ? c.get("tag").getAsString() : c.has("gas") ? c.get("gas").getAsString()
                        : c.has("infuse_type") ? c.get("infuse_type").getAsString() : "";
                Chemical known = shape.chemicals().get(kind);
                if (known == null) return Optional.empty();
                int amount = c.has("amount") ? c.get("amount").getAsInt() : 1;
                in.add(new Slot(List.of(known.item()), (amount + known.per() - 1) / known.per()));
            }
            if (shape.centre() != null) {
                JsonElement e = at(recipe, shape.centre());
                if (e == null) return Optional.empty();
                in.add(slot(e));
            }
            JsonElement out = at(recipe, shape.output());
            if (in.isEmpty() || out == null) return Optional.empty();
            Slot result = result(out);
            // Some mods put the result count beside the result rather than in it.
            int count = result.count() == 1 && recipe.has("count") && out.isJsonPrimitive() ? recipe.get("count").getAsInt() : result.count();
            return Optional.of(new Parsed(List.copyOf(in), result.alternatives().get(0), count));
        } catch (No | IllegalStateException | NullPointerException | UnsupportedOperationException | IndexOutOfBoundsException | NumberFormatException | ClassCastException e) {
            return Optional.empty();
        }
    }

    private static JsonElement at(JsonObject o, String path) {
        JsonElement e = o;
        for (String part : path.split("\\.")) {
            if (e == null || !e.isJsonObject()) return null;
            e = e.getAsJsonObject().get(part);
        }
        return e;
    }

    private static Slot slot(JsonElement e) {
        if (e.isJsonPrimitive()) return new Slot(List.of(e.getAsString()), 1);
        if (e.isJsonArray()) {
            List<String> alts = new ArrayList<>();
            int count = 1;
            for (JsonElement x : e.getAsJsonArray()) { Slot s = slot(x); alts.addAll(s.alternatives()); count = s.count(); }
            if (alts.isEmpty()) throw new No();
            return new Slot(List.copyOf(alts), count);
        }
        JsonObject o = e.getAsJsonObject();
        if (o.has("fluid") || o.has("fluidTag") || o.has("gas") || o.has("type") && o.get("type").getAsString().matches(".*(fluid|crop_component).*")) throw new No();
        Integer count = o.has("count") ? o.get("count").getAsInt() : null;
        for (String wrapper : new String[] {"ingredient", "base_ingredient"}) {
            if (!o.has(wrapper)) continue;
            Slot s = slot(o.get(wrapper));
            return new Slot(s.alternatives(), count == null ? s.count() : count);
        }
        Slot s;
        if (o.has("item")) s = o.get("item").isJsonPrimitive() ? new Slot(List.of(o.get("item").getAsString()), 1) : slot(o.get("item"));
        else if (o.has("tag")) s = new Slot(List.of("#" + o.get("tag").getAsString()), 1);
        else throw new No();
        return new Slot(s.alternatives(), count == null ? s.count() : count);
    }

    /** Of several results, the first that is certain. */
    private static Slot result(JsonElement e) {
        if (!e.isJsonArray()) return slot(e);
        JsonArray a = e.getAsJsonArray();
        for (JsonElement x : a)
            if (!x.isJsonObject() || !x.getAsJsonObject().has("chance") || x.getAsJsonObject().get("chance").getAsDouble() >= 1) return slot(x);
        return slot(a.get(0));
    }
}
