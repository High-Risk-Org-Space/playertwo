package dev.playertwo.core;

import com.google.gson.*;
import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Baseline for the local model: how much of tools/microllm's eval set the rule parser already answers correctly on its own.
 * Runs only when PLAYERTWO_EVAL (eval.jsonl) and PLAYERTWO_ITEMS (items.txt) are set.
 */
class ParserCoverageTest {
    @Test
    void ruleParserBaseline() throws Exception {
        String eval = System.getenv("PLAYERTWO_EVAL"), items = System.getenv("PLAYERTWO_ITEMS");
        assumeTrue(eval != null && items != null);
        var parser = new CommandParser(Files.readAllLines(Path.of(items)));
        int n = 0, right = 0, wrong = 0, declined = 0;
        for (String line : Files.readAllLines(Path.of(eval))) {
            JsonArray m = JsonParser.parseString(line).getAsJsonObject().getAsJsonArray("messages");
            String user = m.get(1).getAsJsonObject().get("content").getAsString();
            String msg = user.substring(user.indexOf("Player says: ") + 13);
            JsonObject gold = JsonParser.parseString(m.get(2).getAsJsonObject().get("content").getAsString()).getAsJsonObject();
            Optional<Goal> g = parser.parse(msg);
            n++;
            if (g.isEmpty()) { declined++; continue; } // would go to the model (or be ignored when "none" is correct)
            if (matches(g.get(), gold)) right++; else wrong++;
        }
        System.out.printf("PARSER BASELINE n=%d correct=%d (%.1f%%) wrong=%d declined=%d%n", n, right, 100.0 * right / n, wrong, declined);
    }

    private static boolean matches(Goal g, JsonObject gold) {
        String k = gold.get("goal").getAsString();
        if (g instanceof Goal.Obtain o) return k.equals("obtain") && o.item().equals(gold.get("item").getAsString()) && o.count() == gold.get("count").getAsInt();
        return switch (k) { case "follow" -> g instanceof Goal.Follow; case "stay" -> g instanceof Goal.Stay; case "guard" -> g instanceof Goal.Follow; /* following includes defending */ case "farm" -> false; // vague production label: no goal without item + amount default -> false; };
    }
}
