package dev.playertwo.core.brain;

import com.google.gson.*;
import java.io.Reader;

/**
 * Per-installation settings, loaded from {@code config/playertwo/settings.json}.
 * <ul>
 *   <li>{@code autonomy}: ALWAYS (default), OWNER_ONLY (acts only while its owner is online) or COMMANDED_ONLY
 *       (never starts chores; only does what it is told). Servers that ban automation should use COMMANDED_ONLY.</li>
 *   <li>{@code llm}: optional natural-language layer; disabled unless an endpoint is configured.</li>
 * </ul>
 */
public final class Settings {
    public enum Autonomy { ALWAYS, OWNER_ONLY, COMMANDED_ONLY }

    public Autonomy autonomy = Autonomy.ALWAYS;
    public String llmProtocol = "openai";           // "openai" (Ollama, LM Studio, vLLM, ...) or "anthropic"
    public String llmEndpoint = "";                 // empty = LLM disabled
    public String llmModel = "";
    public String llmApiKeyEnv = "PLAYERTWO_LLM_KEY"; // key is read from this environment variable, never stored on disk

    public boolean bundledModel = true;             // the small model in the jar reads phrasings the rules don't
    public boolean llmJsonMode = true;              // ask the endpoint for JSON-only output (helps very small models); retried without if rejected
    public boolean debug = true;                    // trace goals, plans, steps and stuck events to logs/playertwo-debug.log
    public boolean autoLoot = true;                 // blocks/mobs it breaks or kills deposit straight into its inventory instead of spawning item entities

    public boolean teleport = true;                 // like a pet: teleport to the owner when left behind, stuck or caught in a current
    public boolean instantFelling = false;          // cutting a tree's foot drops the whole tree at once; off = log by log
    public int flattenRadius = 5;                   // "flatten" covers a square of 2r+1 blocks around the marked one

    public boolean survival = true;                 // protect itself, eat, feed the owner, put out fires
    public int keepLoaded = 3;                      // companions per owner whose surroundings stay loaded while they work (0 = none)
    public int maxCompanions = 8;                   // companions one player may have
    public boolean deathNeedsRevival = false;       // false (default): respawn like a player, at its bed or world spawn, dropping things per server rules; true: legacy grave + paid revival
    public final java.util.Map<String, Integer> reviveCost = new java.util.LinkedHashMap<>(java.util.Map.of("minecraft:gold_ingot", 4, "minecraft:iron_ingot", 8));

    public boolean llmEnabled() { return !llmEndpoint.isBlank() && !llmModel.isBlank(); }

    public void load(Reader r) {
        JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
        if (o.has("autonomy")) autonomy = Autonomy.valueOf(o.get("autonomy").getAsString().toUpperCase());
        if (o.has("debug")) debug = o.get("debug").getAsBoolean();
        if (o.has("auto_loot")) autoLoot = o.get("auto_loot").getAsBoolean();
        if (o.has("teleport")) teleport = o.get("teleport").getAsBoolean();
        if (o.has("instant_felling")) instantFelling = o.get("instant_felling").getAsBoolean();
        if (o.has("flatten_radius")) flattenRadius = Math.max(1, Math.min(16, o.get("flatten_radius").getAsInt()));
        if (o.has("survival")) survival = o.get("survival").getAsBoolean();
        if (o.has("keep_loaded")) keepLoaded = Math.max(0, o.get("keep_loaded").getAsInt());
        if (o.has("max_companions")) maxCompanions = Math.max(1, o.get("max_companions").getAsInt());
        if (o.has("death_needs_revival")) deathNeedsRevival = o.get("death_needs_revival").getAsBoolean();
        if (o.has("revive_cost")) { reviveCost.clear(); o.getAsJsonObject("revive_cost").entrySet().forEach(e -> reviveCost.put(e.getKey(), e.getValue().getAsInt())); }
        if (o.has("bundled_model")) bundledModel = o.get("bundled_model").getAsBoolean();
        if (o.has("llm")) {
            JsonObject l = o.getAsJsonObject("llm");
            if (l.has("protocol")) llmProtocol = l.get("protocol").getAsString();
            if (l.has("endpoint")) llmEndpoint = l.get("endpoint").getAsString();
            if (l.has("model")) llmModel = l.get("model").getAsString();
            if (l.has("json_mode")) llmJsonMode = l.get("json_mode").getAsBoolean();
            if (l.has("api_key_env")) llmApiKeyEnv = l.get("api_key_env").getAsString();
        }
    }

    public String toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("autonomy", autonomy.name());
        o.addProperty("auto_loot", autoLoot);
        o.addProperty("debug", debug);
        o.addProperty("teleport", teleport);
        o.addProperty("instant_felling", instantFelling);
        o.addProperty("flatten_radius", flattenRadius);
        o.addProperty("survival", survival);
        o.addProperty("keep_loaded", keepLoaded);
        o.addProperty("max_companions", maxCompanions);
        o.addProperty("death_needs_revival", deathNeedsRevival);
        JsonObject cost = new JsonObject(); reviveCost.forEach(cost::addProperty); o.add("revive_cost", cost);
        JsonObject l = new JsonObject();
        l.addProperty("json_mode", llmJsonMode);
        l.addProperty("protocol", llmProtocol); l.addProperty("endpoint", llmEndpoint);
        l.addProperty("model", llmModel); l.addProperty("api_key_env", llmApiKeyEnv);
        o.addProperty("bundled_model", bundledModel);
        o.add("llm", l);
        return new GsonBuilder().setPrettyPrinting().create().toJson(o);
    }
}
