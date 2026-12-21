package dev.playertwo.core.plan;

import com.google.gson.*;
import java.io.Reader;
import java.util.*;

/**
 * What the companion should and shouldn't do, editable by the player (GUI/commands) and persisted as JSON.
 * <ul>
 *   <li>{@code blacklist}: item or block ids (or {@code namespace:*}) never gathered, consumed or broken.</li>
 *   <li>{@code whitelist}: if non-empty, raw materials may only be gathered from this set; crafted intermediates are unrestricted.</li>
 *   <li>{@code preferred}: ordered name prefixes (whole tokens); an item matching an earlier one wins ties (oak before dark_oak, cobblestone before blackstone).</li>
 *   <li>{@code preferredRecipes} / {@code disabledRecipes}: recipe ids to favour or never use (preferred crafting patterns).</li>
 * </ul>
 */
public final class Preferences {
    public final Set<String> blacklist = new LinkedHashSet<>();
    public final Set<String> whitelist = new LinkedHashSet<>();
    public final List<String> preferred = new ArrayList<>();
    public final Set<String> preferredRecipes = new LinkedHashSet<>();
    public final Set<String> disabledRecipes = new LinkedHashSet<>();
    public final List<IdleWant> idleWants = new ArrayList<>();
    public static final int IDLE_WANTS_V = 5;

    /**
     * Keep at least {@code stock} of a tag on hand while idle ("#minecraft:logs",
     * "#playertwo:tool/pickaxe/stone"). Which member, and how to get it, is the planner's
     * ordinary job choice — idle has no species list or ordering rules of its own.
     */
    public record IdleWant(String tag, int stock) {}

    private static boolean matches(Set<String> set, String id) {
        if (set.contains(id)) return true;
        int c = id.indexOf(':');
        return c > 0 && set.contains(id.substring(0, c) + ":*");
    }

    /** May this raw item/block be gathered or consumed? */
    public boolean allowed(String id) {
        if (matches(blacklist, id)) return false;
        return true;
    }

    /** May this raw item be gathered from the world? Applies the whitelist. */
    public boolean mayGather(String item) {
        return allowed(item) && (whitelist.isEmpty() || matches(whitelist, item));
    }

    public boolean mayBreak(String blockId) { return allowed(blockId); }
    public boolean recipeAllowed(String recipeId) { return !disabledRecipes.contains(recipeId); }
    public double recipeBias(String recipeId) { return preferredRecipes.contains(recipeId) ? 0.5 : 1.0; }

    /** Lower is better. Unlisted items rank last. */
    public int rank(String item) {
        String path = item.substring(item.indexOf(':') + 1);
        // Prefix match on whole name tokens, so "oak" matches oak_log but not dark_oak_log.
        for (int i = 0; i < preferred.size(); i++) { String p = preferred.get(i); if (path.equals(p) || path.startsWith(p + "_")) return i; }
        return Integer.MAX_VALUE;
    }

    public void load(Reader r) {
        JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
        readSet(o, "blacklist", blacklist); readSet(o, "whitelist", whitelist);
        readSet(o, "preferred_recipes", preferredRecipes); readSet(o, "disabled_recipes", disabledRecipes);
        if (o.has("preferred")) { preferred.clear(); o.getAsJsonArray("preferred").forEach(e -> preferred.add(e.getAsString())); }
        // A saved list from before the current defaults would pin the old chores; only a list written at this version is kept.
        if (o.has("idle_wants") && o.has("idle_wants_v") && o.get("idle_wants_v").getAsInt() == IDLE_WANTS_V) {
            idleWants.clear();
            for (JsonElement e : o.getAsJsonArray("idle_wants")) {
                JsonObject w = e.getAsJsonObject();
                idleWants.add(new IdleWant(w.get("tag").getAsString(), w.get("stock").getAsInt()));
            }
        }
    }

    private static void readSet(JsonObject o, String key, Set<String> into) {
        if (!o.has(key)) return;
        into.clear();
        o.getAsJsonArray(key).forEach(e -> into.add(e.getAsString()));
    }

    public String toJson() {
        JsonObject o = new JsonObject();
        o.add("blacklist", arr(blacklist)); o.add("whitelist", arr(whitelist));
        o.add("preferred", arr(preferred));
        o.add("preferred_recipes", arr(preferredRecipes)); o.add("disabled_recipes", arr(disabledRecipes));
        JsonArray w = new JsonArray();
        for (IdleWant iw : idleWants) { JsonObject x = new JsonObject(); x.addProperty("tag", iw.tag()); x.addProperty("stock", iw.stock()); w.add(x); }
        o.add("idle_wants", w); o.addProperty("idle_wants_v", IDLE_WANTS_V);
        return new GsonBuilder().setPrettyPrinting().create().toJson(o);
    }

    private static JsonArray arr(Collection<String> c) { JsonArray a = new JsonArray(); c.forEach(a::add); return a; }
}
