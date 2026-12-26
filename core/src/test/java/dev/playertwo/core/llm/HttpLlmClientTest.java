package dev.playertwo.core.llm;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

class HttpLlmClientTest {
    private static final CommandParser ITEMS = new CommandParser(List.of(
            "minecraft:iron_ingot",
            "minecraft:torch",
            "minecraft:cobblestone"));

    private static HttpLlmClient client(HttpLlmClient.Protocol protocol, String apiKey) {
        return new HttpLlmClient(protocol, "http://127.0.0.1:1/v1/chat", "test-model", apiKey, ITEMS);
    }

    private static String requestBody(HttpRequest req) {
        StringBuilder sb = new StringBuilder();
        req.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(ByteBuffer item) { sb.append(StandardCharsets.UTF_8.decode(item)); }
            @Override public void onError(Throwable t) { fail(t); }
            @Override public void onComplete() {}
        });
        return sb.toString();
    }

    @Test
    void buildRequestUsesAnthropicHeadersAndTopLevelSystem() {
        HttpRequest req = client(HttpLlmClient.Protocol.ANTHROPIC, "sk-ant-test").buildRequest("get torches", "ctx");
        assertEquals("sk-ant-test", req.headers().firstValue("x-api-key").orElseThrow());
        assertEquals("2023-06-01", req.headers().firstValue("anthropic-version").orElseThrow());
        assertTrue(req.headers().firstValue("authorization").isEmpty());

        JsonObject body = JsonParser.parseString(requestBody(req)).getAsJsonObject();
        assertEquals("test-model", body.get("model").getAsString());
        assertTrue(body.has("system"));
        assertFalse(body.has("response_format"));
        assertEquals(1, body.getAsJsonArray("messages").size());
        assertEquals("user", body.getAsJsonArray("messages").get(0).getAsJsonObject().get("role").getAsString());
        assertEquals("ctx\nPlayer says: get torches", body.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString());
    }

    @Test
    void buildRequestUsesOpenAiSystemMessageAndRespectsJsonModeAndApiKey() {
        HttpLlmClient c = client(HttpLlmClient.Protocol.OPENAI, "sk-openai-test");
        HttpRequest withJson = c.buildRequest("follow", "ctx");
        assertEquals("Bearer sk-openai-test", withJson.headers().firstValue("authorization").orElseThrow());
        assertTrue(withJson.headers().firstValue("x-api-key").isEmpty());

        JsonObject body = JsonParser.parseString(requestBody(withJson)).getAsJsonObject();
        assertEquals("json_object", body.getAsJsonObject("response_format").get("type").getAsString());
        assertFalse(body.has("system"));
        assertEquals(2, body.getAsJsonArray("messages").size());
        assertEquals("system", body.getAsJsonArray("messages").get(0).getAsJsonObject().get("role").getAsString());

        HttpRequest withoutJson = client(HttpLlmClient.Protocol.OPENAI, "   ").jsonMode(false).buildRequest("stay", "ctx");
        assertTrue(withoutJson.headers().firstValue("authorization").isEmpty());
        JsonObject body2 = JsonParser.parseString(requestBody(withoutJson)).getAsJsonObject();
        assertFalse(body2.has("response_format"));
    }

    @Test
    void extractTextReadsAnthropicAndOpenAiPayloads() {
        String anthropic = """
                {"content":[{"type":"text","text":"{\\"goal\\":\\"follow\\"}"}]}""";
        assertEquals("{\"goal\":\"follow\"}", client(HttpLlmClient.Protocol.ANTHROPIC, "").extractText(anthropic));

        String openai = """
                {"choices":[{"message":{"role":"assistant","content":"{\\"goal\\":\\"stay\\"}"}}]}""";
        assertEquals("{\"goal\":\"stay\"}", client(HttpLlmClient.Protocol.OPENAI, "").extractText(openai));
    }

    @Test
    void parseGoalHandlesDirectGoalsLegacyAliasAndWrappedJson() {
        HttpLlmClient c = client(HttpLlmClient.Protocol.OPENAI, "");
        assertEquals(Optional.of(new Goal.Follow()), c.parseGoal("{\"goal\":\"follow\"}"));
        assertEquals(Optional.of(new Goal.Follow()), c.parseGoal("```json\n{\"goal\":\"guard\"}\n```"));
        assertEquals(Optional.of(new Goal.Stay()), c.parseGoal("Sure! {\"goal\":\"stay\"} done."));
        assertEquals(Optional.of(new Goal.Flatten()), c.parseGoal("{\"goal\":\"flatten\"}"));
        assertEquals(Optional.of(new Goal.Refuel()), c.parseGoal("{\"goal\":\"refuel\"}"));
        assertEquals(Optional.of(new Goal.Unload()), c.parseGoal("{\"goal\":\"unload\"}"));
        assertEquals(Optional.empty(), c.parseGoal("{\"goal\":\"none\"}"));
        assertEquals(Optional.empty(), c.parseGoal("no json here"));
        assertEquals(Optional.empty(), c.parseGoal("} inverted {"));
    }

    @Test
    void parseGoalHandlesObtainEncodePatternAndBuildEdgeCases() {
        HttpLlmClient c = client(HttpLlmClient.Protocol.OPENAI, "");
        assertEquals(Optional.of(new Goal.Obtain("minecraft:torch", 1)), c.parseGoal("{\"goal\":\"obtain\",\"item\":\"minecraft:torch\"}"));
        assertEquals(Optional.of(new Goal.Obtain("minecraft:torch", 1)), c.parseGoal("{\"goal\":\"obtain\",\"item\":\"minecraft:torch\",\"count\":0}"));
        assertEquals(Optional.of(new Goal.Obtain("minecraft:torch", 1)), c.parseGoal("{\"goal\":\"obtain\",\"item\":\"minecraft:torch\",\"count\":-3}"));
        assertEquals(Optional.of(new Goal.Obtain("minecraft:iron_ingot", 12)), c.parseGoal("{\"goal\":\"obtain\",\"item\":\"minecraft:iron_ingot\",\"count\":12}"));
        assertEquals(Optional.empty(), c.parseGoal("{\"goal\":\"obtain\",\"item\":\"minecraft:does_not_exist\"}"));

        assertEquals(Optional.of(new Goal.EncodePattern("minecraft:iron_ingot")),
                c.parseGoal("{\"goal\":\"encode_pattern\",\"item\":\"minecraft:iron_ingot\"}"));
        assertEquals(Optional.empty(), c.parseGoal("{\"goal\":\"encode_pattern\",\"item\":\"minecraft:unknown\"}"));

        Optional<Goal> shelter = c.parseGoal("{\"goal\":\"build\",\"structure\":\"shelter\"}");
        assertTrue(shelter.isPresent());
        assertInstanceOf(Goal.Build.class, shelter.get());
        assertEquals("shelter", ((Goal.Build) shelter.get()).name());
        assertEquals(Optional.empty(), c.parseGoal("{\"goal\":\"build\"}"));
        assertEquals(Optional.empty(), c.parseGoal("{\"goal\":\"build\",\"structure\":\"not_a_real_blueprint\"}"));
    }
}
