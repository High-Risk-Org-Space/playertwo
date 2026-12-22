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

    /**
     * A gas or infusion type and the item that provides it, {@code per} units each; a null
     * item means the station's setup supplies it. {@code count} overrides the per-unit
     * arithmetic with a fixed item count a run, for a chemical the file states per tick.
     */
    public record Chemical(String item, int per, int count) {
        public Chemical(String item, int per) { this(item, per, 0); }
    }

    /**
     * @param inputs    dotted paths; a trailing {@code []} means every element of the array is a separate input
     *                  (otherwise an array lists alternatives). A path that isn't there is skipped.
     * @param centre    a path whose input goes in last, into the station itself (pedestal recipes), or null
     * @param output    path of the result
     * @param chemical  path of a chemical input, or null
     */
    /**
     * @param fluidOutputField a numeric field naming how much fluid a run leaves in the station
     *                         beside its item result (a coke oven's {@code "creosote": 500}), or null
     * @param fluidOutputId    that fluid's id, as the pack names it (the file gives only the amount)
     * @param levelField       a numeric field naming the station level the recipe needs (Blood
     *                         Magic's "upgradeLevel"), or null; the level lands in Recipe.heat
     * @param levelBase        added to that field: an altar recipe states tier-1, so base 1
     *                         makes the level the tier; an alchemy recipe states the orb tier
     * @param containerField   a field naming what the result is served into (a cooking pot
     *                         recipe's {@code "container"}), or null; where the file omits it
     *                         the result's own crafting remainder is the container instead
     */
    public record Shape(List<String> inputs, String centre, String output, String chemical, Map<String, Chemical> chemicals, String fluid, boolean askTheGame,
                        String fluidOutputField, String fluidOutputId, String levelField, int levelBase, String containerField) {
        public Shape(List<String> inputs, String centre, String output, String chemical, Map<String, Chemical> chemicals, String fluid, boolean askTheGame,
                     String fluidOutputField, String fluidOutputId, String levelField, int levelBase) {
            this(inputs, centre, output, chemical, chemicals, fluid, askTheGame, fluidOutputField, fluidOutputId, levelField, levelBase, null);
        }
        public Shape(List<String> inputs, String centre, String output, String chemical, Map<String, Chemical> chemicals, String fluid, boolean askTheGame) {
            this(inputs, centre, output, chemical, chemicals, fluid, askTheGame, null, null, null, 0, null);
        }
    }

    /** {@code name} is a fluid id, or a tag written {@code #namespace:path}; {@code amount} in millibuckets. */
    public record Fluid(String name, int amount) {}

    /** {@code alternatives} are item ids, or tags written {@code #namespace:path}. */
    public record Slot(List<String> alternatives, int count) {}

    /**
     * @param fluid       a fluid the recipe consumes, poured in from buckets, or null
     * @param fluidOutput a fluid the recipe leaves in the station's tank — either its whole
     *                    result (superheated mixing turns cobblestone into lava) or a byproduct
     *                    beside the item result (creosote beside coal coke) — or null. Either
     *                    way it comes out by filling an empty bucket at the station.
     */
    /** {@code container} is the serving slot's item where the file declares one, else null. */
    public record Parsed(List<Slot> inputs, String output, int outputCount, Fluid fluid, Fluid fluidOutput, int level, Slot container) {
        public Parsed(List<Slot> inputs, String output, int outputCount, Fluid fluid, Fluid fluidOutput, int level) {
            this(inputs, output, outputCount, fluid, fluidOutput, level, null);
        }
        public Parsed(List<Slot> inputs, String output, int outputCount, Fluid fluid, Fluid fluidOutput) {
            this(inputs, output, outputCount, fluid, fluidOutput, 0, null);
        }
        public Parsed(List<Slot> inputs, String output, int outputCount, Fluid fluid) { this(inputs, output, outputCount, fluid, null); }
        public Parsed(List<Slot> inputs, String output, int outputCount) { this(inputs, output, outputCount, null, null); }
    }

    /** Solid items that melt down to a fluid, and the heat that takes. */
    public record Melt(List<String> items, Fluid result, int temperature) {}
    /** Alloy inputs; {@code catalysts} runs parallel: a catalyst fluid is present, not consumed. */
    public record Alloy(List<Fluid> inputs, Fluid result, int temperature, List<Boolean> catalysts) {}
    public record Fuel(Fluid fluid, int temperature) {}

    public static Optional<Melt> melting(JsonObject recipe) {
        return read(recipe, r -> {
            Fluid result = fluid(r.get("result"));
            return result == null ? null : new Melt(slot(r.get("ingredient")).alternatives(), result, heat(r));
        });
    }

    public static Optional<Alloy> alloy(JsonObject recipe) {
        return read(recipe, r -> {
            List<Fluid> in = new ArrayList<>();
            List<Boolean> catalysts = new ArrayList<>();
            for (JsonElement e : r.getAsJsonArray("inputs")) {
                in.add(Objects.requireNonNull(fluid(e)));
                catalysts.add(e.isJsonObject() && e.getAsJsonObject().has("catalyst")
                        && e.getAsJsonObject().get("catalyst").getAsBoolean());
            }
            Fluid result = fluid(r.get("result"));
            return result == null ? null : new Alloy(in, result, heat(r), List.copyOf(catalysts));
        });
    }

    /** Fuels without a fluid (solid fuel burners) are left out. */
    public static Optional<Fuel> fuel(JsonObject recipe) {
        return read(recipe, r -> {
            Fluid f = r.has("fluid") ? fluid(r.get("fluid")) : null;
            return f == null ? null : new Fuel(f, heat(r));
        });
    }

    private static int heat(JsonObject r) { return r.has("temperature") ? r.get("temperature").getAsInt() : 0; }

    /**
     * Bucket arithmetic for a recipe-file fluid amount. Forge/NeoForge state millibuckets
     * (1000 to a bucket); Fabric states droplets (81000 to a bucket, so {@code unit} is 81).
     * Reading a Fabric amount as millibuckets made superheated mixing look like one
     * cobblestone fills a lava bucket (4050 droplets a run) and compacting diorite look
     * like it needs nine lava buckets (8100 droplets in) — nightly #114.
     */
    public static int runsToFillBucket(int amount, int unit) {
        int mb = Math.max(1, amount / Math.max(1, unit));
        return Math.max(1, (1000 + mb - 1) / mb);
    }

    /** Whole buckets to pour in for a recipe-file fluid amount; see {@link #runsToFillBucket}. */
    public static int bucketsNeeded(int amount, int unit) {
        int mb = Math.max(1, amount / Math.max(1, unit));
        return (mb + 999) / 1000;
    }

    /**
     * The nine cells of a shaped station recipe (the rolling machine's 3x3 grid), in pattern
     * order, null where the pattern is blank; empty where the file declares no shaped grid.
     * Newer files put pattern/key at the top level; Tech Reborn's 1.20.1 files nest them
     * under "shaped" beside the result, and reading only the top level left the grid empty
     * there -- the inputs then went in as plain stacks in the first slots and the machine
     * never started (nightly #115).
     */
    public static List<Slot> shapedGrid(JsonObject recipe) {
        try {
            JsonObject shaped = recipe.has("shaped") && recipe.get("shaped").isJsonObject()
                    ? recipe.getAsJsonObject("shaped") : recipe;
            if (!shaped.has("pattern") || !shaped.has("key")) return List.of();
            var key = shaped.getAsJsonObject("key");
            List<Slot> cells = new ArrayList<>(Collections.nCopies(9, null));
            var rows = shaped.getAsJsonArray("pattern");
            for (int row = 0; row < Math.min(3, rows.size()); row++) {
                String line = rows.get(row).getAsString();
                for (int col = 0; col < Math.min(3, line.length()); col++) {
                    char c = line.charAt(col);
                    if (c == ' ') continue;
                    if (!key.has(String.valueOf(c))) return List.of();
                    cells.set(row * 3 + col, slot(key.get(String.valueOf(c))));
                }
            }
            return cells;
        } catch (No | IllegalStateException | NullPointerException | UnsupportedOperationException
                | IndexOutOfBoundsException | NumberFormatException | ClassCastException e) {
            return List.of();
        }
    }

    private static <T> Optional<T> read(JsonObject recipe, java.util.function.Function<JsonObject, T> how) {
        try {
            if (recipe.has("type") && recipe.get("type").getAsString().endsWith(":conditional"))
                recipe = recipe.getAsJsonArray("recipes").get(0).getAsJsonObject().getAsJsonObject("recipe");
            return Optional.ofNullable(how.apply(recipe));
        } catch (No | IllegalStateException | NullPointerException | UnsupportedOperationException | IndexOutOfBoundsException | NumberFormatException | ClassCastException e) {
            return Optional.empty();
        }
    }

    private static final class No extends RuntimeException { No() { super(null, null, false, false); } }

    public static Optional<Parsed> parse(JsonObject recipe, Shape shape) {
        try {
            if (recipe.has("type") && recipe.get("type").getAsString().endsWith(":conditional"))
                recipe = recipe.getAsJsonArray("recipes").get(0).getAsJsonObject().getAsJsonObject("recipe");
            // A fluid the pack doesn't say how to read means the recipe can't be done.
            for (String f : new String[] {"inputFluid", "fluid", "fluidInput", "water"}) if (recipe.has(f) && !f.equals(shape.fluid())) return Optional.empty();
            Fluid fluid = null;
            if (shape.fluid() != null && recipe.has(shape.fluid())) {
                fluid = fluid(recipe.get(shape.fluid()));
                if (fluid == null) return Optional.empty();
            }
            List<Slot> in = new ArrayList<>();
            for (String path : shape.inputs()) {
                boolean each = path.endsWith("[]");
                JsonElement e = at(recipe, each ? path.substring(0, path.length() - 2) : path);
                if (e == null) continue;
                if (each) for (JsonElement x : e.getAsJsonArray()) {
                    // Create lists a fluid among the item ingredients: it is poured from a bucket.
                    if (x.isJsonObject() && (x.getAsJsonObject().has("fluid") || x.getAsJsonObject().has("fluidTag"))) {
                        if (fluid == null) fluid = fluid(x);
                        continue;
                    }
                    in.add(slot(x));
                }
                else in.add(slot(e));
            }
            if (shape.chemical() != null) {
                JsonObject c = at(recipe, shape.chemical()).getAsJsonObject();
                String kind = c.has("tag") ? c.get("tag").getAsString() : c.has("gas") ? c.get("gas").getAsString()
                        : c.has("slurry") ? c.get("slurry").getAsString()
                        : c.has("infuse_type") ? c.get("infuse_type").getAsString() : "";
                Chemical known = shape.chemicals().get(kind);
                if (known == null) return Optional.empty();
                if (known.item() != null) {
                    int amount = c.has("amount") ? c.get("amount").getAsInt() : 1;
                    in.add(new Slot(List.of(known.item()),
                            known.count() > 0 ? known.count() : (amount + known.per() - 1) / known.per()));
                }
            }
            if (shape.centre() != null) {
                JsonElement e = at(recipe, shape.centre());
                if (e == null) return Optional.empty();
                in.add(slot(e));
            }
            JsonElement out = at(recipe, shape.output());
            if (in.isEmpty() && fluid == null || out == null) return Optional.empty();
            // A fluid result is not an item slot: the tank holds it and a bucket takes it out.
            Fluid fluidOutput = fluidResult(out);
            String output = null;
            int count = 1;
            if (fluidOutput == null) {
                Slot result = result(out);
                output = result.alternatives().get(0);
                // Some mods put the result count beside the result rather than in it.
                count = result.count() == 1 && recipe.has("count") && out.isJsonPrimitive() ? recipe.get("count").getAsInt() : result.count();
            }
            if (shape.fluidOutputField() != null && recipe.has(shape.fluidOutputField())
                    && recipe.get(shape.fluidOutputField()).isJsonPrimitive()) {
                int amount = recipe.get(shape.fluidOutputField()).getAsInt();
                if (amount > 0 && shape.fluidOutputId() != null)
                    fluidOutput = new Fluid(shape.fluidOutputId(), amount);
            }
            int level = 0;
            // Create's heat field is "heatRequirement" in some versions, "heat_requirement"
            // in others; accept either spelling when that is the declared field.
            String levelField = shape.levelField();
            if ("heatRequirement".equals(levelField) && !recipe.has(levelField) && recipe.has("heat_requirement"))
                levelField = "heat_requirement";
            if (levelField != null && recipe.has(levelField)
                    && recipe.get(levelField).isJsonPrimitive()) {
                var lv = recipe.get(levelField);
                // Create states heat as a word: none / heated / superheated -> 0 / 1 / 2.
                level = lv.getAsJsonPrimitive().isString()
                        ? switch (lv.getAsString().toLowerCase(java.util.Locale.ROOT)) {
                            case "heated" -> 1; case "superheated" -> 2; default -> 0; }
                        : lv.getAsInt() + shape.levelBase();
            }
            Slot container = shape.containerField() != null && recipe.has(shape.containerField())
                    ? slot(recipe.get(shape.containerField())) : null;
            return Optional.of(new Parsed(List.copyOf(in), output, count, fluid, fluidOutput, level, container));
        } catch (No | IllegalStateException | NullPointerException | UnsupportedOperationException | IndexOutOfBoundsException | NumberFormatException | ClassCastException e) {
            return Optional.empty();
        }
    }

    private static final java.util.regex.Pattern NBT_NAME = java.util.regex.Pattern.compile("FluidName:\\s*\"([^\"]+)\""), NBT_AMOUNT = java.util.regex.Pattern.compile("Amount:\\s*(\\d+)");

    /** The fluid a result element (or the first certain entry of a results list) holds, or null if it holds an item. */
    private static Fluid fluidResult(JsonElement out) {
        if (out == null) return null;
        if (out.isJsonArray()) {
            for (JsonElement x : out.getAsJsonArray()) {
                if (x.isJsonObject() && x.getAsJsonObject().has("chance")
                        && x.getAsJsonObject().get("chance").getAsDouble() < 1) continue;
                return fluidResult(x);
            }
            return null;
        }
        if (!out.isJsonObject()) return null;
        var o = out.getAsJsonObject();
        return o.has("fluid") || o.has("fluidTag") ? fluid(o) : null;
    }

    /** Written as an object with a name or tag, or (some mods) as the game's own tag text. */
    private static Fluid fluid(JsonElement e) {
        if (e.isJsonPrimitive()) {
            var name = NBT_NAME.matcher(e.getAsString());
            var amount = NBT_AMOUNT.matcher(e.getAsString());
            return name.find() && amount.find() ? new Fluid(name.group(1), Integer.parseInt(amount.group(1))) : null;
        }
        JsonObject o = e.getAsJsonObject();
        String name = o.has("tag") ? "#" + o.get("tag").getAsString()
                : o.has("fluidTag") ? "#" + o.get("fluidTag").getAsString() : o.has("fluid") ? o.get("fluid").getAsString()
                : o.has("name") ? o.get("name").getAsString() : null;
        return name == null || !o.has("amount") ? null : new Fluid(name, o.get("amount").getAsInt());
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
        for (String wrapper : new String[] {"ingredient", "base_ingredient", "value"}) {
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
