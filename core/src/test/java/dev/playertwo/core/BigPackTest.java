package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;

/** A modpack's recipe graph is wide and tangled; planning runs on the server tick, so it must stay quick. */
class BigPackTest {
    /** 4000 items, each made six ways from four others, many of them loops, resting on a few raw materials. */
    private static Knowledge tangle() {
        Knowledge k = new Knowledge();
        Random r = new Random(7);
        for (int raw = 0; raw < 20; raw++) k.addSource("pack:item" + raw, new Source(Source.Kind.BLOCK, "pack:ore" + raw, 1, 5));
        for (int i = 20; i < 4000; i++) for (int way = 0; way < 6; way++) {
            List<Ingredient> in = new ArrayList<>();
            for (int s = 0; s < 4; s++) {
                List<String> alts = new ArrayList<>();
                // mostly earlier items, sometimes later ones, which makes the loops
                for (int a = 0; a < 3; a++) alts.add("pack:item" + (r.nextInt(5) == 0 ? r.nextInt(4000) : r.nextInt(i)));
                in.add(new Ingredient(alts, 1));
            }
            k.addRecipe(new Recipe("pack:r" + i + "_" + way, "playertwo:crafting_table", in, "pack:item" + i, 1));
        }
        return k;
    }

    @Test
    void staysQuickOnATangledGraph() throws Exception {
        AdapterRegistry adapters = new AdapterRegistry();
        try (var in = new java.io.InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) { adapters.load(in); }
        Planner planner = new Planner(tangle(), adapters);
        Set<String> table = Set.of("minecraft:crafting_table");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            for (int i = 100; i < 4000; i += 400) assertTrue(planner.plan("pack:item" + i, 1, Map.of(), table).feasible(), "item" + i);
            assertFalse(planner.plan("pack:nothing", 1, Map.of()).feasible());
            planner.explain("pack:item3999", Map.of(), Set.of());
            planner.plan("pack:item3999", 1, Map.of()); // no table to craft at: a search that must give up
        });
    }
}
