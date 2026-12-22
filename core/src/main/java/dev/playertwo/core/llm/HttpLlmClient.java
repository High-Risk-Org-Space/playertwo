package dev.playertwo.core.llm;

import com.google.gson.*;
import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Optional;

/**
 * Turns a chat message into a {@link Goal} via Anthropic's Messages API or any OpenAI-compatible
 * endpoint (Ollama, LM Studio, vLLM). The model only picks a goal; the local planner does the work,
 * so a slow or absent model never blocks the companion.
 */
public final class HttpLlmClient implements LlmClient {
    public enum Protocol { ANTHROPIC, OPENAI }

    private static final String SYSTEM = """
            You control a Minecraft companion. Reply with ONLY one JSON object:
            {"goal":"obtain","item":"<namespace:item_id>","count":<int>} | {"goal":"encode_pattern","item":"<namespace:item_id>"} | {"goal":"follow"} | {"goal":"stay"} | {"goal":"flatten"} | {"goal":"refuel"} | {"goal":"farm"} | {"goal":"unload"} | {"goal":"build","structure":"shelter"|"portal"|"smeltery"|"foundry"|"melter"|"alloyer"|"coke oven"|"blast furnace"|"improved blast furnace"|"alloy kiln"|"create_press"|"create_saw"|"create_mixer"|"create_compactor"|"create_crusher"|"ae2_inscriber"|"ae2_charger"|"ae2_network"|"ae2_controller_network"|"ae2_large_network"|"mekanism_enrichment_chamber"|"mekanism_crusher"|"mekanism_combiner"|"mekanism_precision_sawmill"|"mekanism_metallurgic_infuser"|"mekanism_osmium_compressor"|"mekanism_purification_chamber"|"mekanism_chemical_injection_chamber"|"mekanism_chemical_dissolution_chamber"|"mekanism_chemical_oxidizer"|"mekanism_chemical_infuser"|"mekanism_basic_chemical_tank"|"thermal_generator"|"enderio_generator"|"powah_generator"|"techreborn_generator"|"industrialforegoing_generator"|"power_plant"|"mana_setup"|"source_setup"} | {"goal":"none"}
            Use "none" if the message is not a request to the companion.""";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Protocol protocol;
    private final String endpoint, model, apiKey;
    private final CommandParser resolver;
    private boolean jsonMode = true;

    public HttpLlmClient(Protocol protocol, String endpoint, String model, String apiKey, CommandParser resolver) {
        this.protocol = protocol; this.endpoint = endpoint; this.model = model; this.apiKey = apiKey; this.resolver = resolver;
    }

    /** Ask OpenAI-compatible endpoints for JSON-only output; a tiny local model stays well-formed this way. */
    public HttpLlmClient jsonMode(boolean on) { this.jsonMode = on; return this; }

    @Override
    public Optional<Goal> interpret(String message, String context) {
        try {
            HttpRequest req = buildRequest(message, context);
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 == 4 && jsonMode && protocol == Protocol.OPENAI) { // server doesn't know response_format
                jsonMode = false;
                resp = http.send(buildRequest(message, context), HttpResponse.BodyHandlers.ofString());
            }
            if (resp.statusCode() / 100 != 2) return Optional.empty();
            return parseGoal(extractText(resp.body()));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    HttpRequest buildRequest(String message, String context) {
        JsonObject body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("max_tokens", 80);
        body.addProperty("temperature", 0);
        if (protocol == Protocol.OPENAI && jsonMode) { JsonObject f = new JsonObject(); f.addProperty("type", "json_object"); body.add("response_format", f); }
        JsonArray msgs = new JsonArray();
        String user = context + "\nPlayer says: " + message;
        if (protocol == Protocol.ANTHROPIC) {
            body.addProperty("system", SYSTEM);
        } else {
            msgs.add(msg("system", SYSTEM));
        }
        msgs.add(msg("user", user));
        body.add("messages", msgs);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(20))
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (protocol == Protocol.ANTHROPIC) b.header("x-api-key", apiKey).header("anthropic-version", "2023-06-01");
        else if (apiKey != null && !apiKey.isBlank()) b.header("authorization", "Bearer " + apiKey);
        return b.build();
    }

    private static JsonObject msg(String role, String content) {
        JsonObject o = new JsonObject(); o.addProperty("role", role); o.addProperty("content", content); return o;
    }

    String extractText(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        if (protocol == Protocol.ANTHROPIC) return o.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        return o.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message").get("content").getAsString();
    }

    Optional<Goal> parseGoal(String text) {
        int a = text.indexOf('{'), z = text.lastIndexOf('}');
        if (a < 0 || z < a) return Optional.empty();
        JsonObject o = JsonParser.parseString(text.substring(a, z + 1)).getAsJsonObject();
        return switch (o.get("goal").getAsString()) {
            case "follow" -> Optional.of(new Goal.Follow());
            case "stay" -> Optional.of(new Goal.Stay());
            case "guard" -> Optional.of(new Goal.Follow()); // older models: following includes defending
            case "flatten" -> Optional.of(new Goal.Flatten());
            case "refuel" -> Optional.of(new Goal.Refuel());
            case "farm" -> Optional.of(new Goal.Farm());
            case "unload" -> Optional.of(new Goal.Unload());
            case "build" -> dev.playertwo.core.blueprint.Blueprints.named(o.has("structure") ? o.get("structure").getAsString() : "").map(Goal.class::cast);
            case "encode_pattern" -> resolver.resolve(o.get("item").getAsString()).map(Goal.EncodePattern::new);
            case "obtain" -> resolver.resolve(o.get("item").getAsString())
                    .map(id -> new Goal.Obtain(id, o.has("count") ? Math.max(1, o.get("count").getAsInt()) : 1));
            default -> Optional.empty();
        };
    }
}
