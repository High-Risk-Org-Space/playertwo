package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.Body;
import dev.playertwo.core.brain.Companion;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Settings;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Knowledge;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.plan.Planner;
import dev.playertwo.core.survival.Vitals;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Sleep is a composition: obtain (planner) -> place (Placing) -> interact.
 *  No bed-specific executor above the primitives. */
class SleepCompositionTest {
    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        final List<String> calls = new ArrayList<>();
        boolean standing;
        long dayTime = 14000; // night
        String problem = "";
        public Map<String, Integer> inventory() { return inv; }
        public Status gather(String item, int count, Source source) { return Status.RUNNING; }
        public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
        public Status followOwner(double d) { return Status.RUNNING; }
        public Status stay() { return Status.RUNNING; }
        public Vitals vitals() { return Vitals.CALM; }
        public long dayTime() { return dayTime; }
        public String problem() { return problem; }
        public Status sleep() {
            calls.add("interact-bed");
            if (!standing) { problem = "no bed standing nearby to sleep in"; return Status.FAILED; }
            problem = ""; return Status.SUCCESS;
        }
        public Status place(String item) {
            calls.add("place:" + item);
            inv.merge(item, -1, Integer::sum);
            standing = true;
            return Status.SUCCESS;
        }
        public void say(String m) {}
    }

    private static Companion companion(Fake f) {
        var c = new Companion(f, new Planner(new Knowledge(), new AdapterRegistry()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        return c;
    }

    @Test
    void carriedBedPlacedThroughPlacingThenSlept() {
        Fake f = new Fake();
        f.inv.put("minecraft:red_bed", 1);
        Companion c = companion(f);
        c.setGoal(new Goal.Sleep());
        for (int i = 0; i < 5 && c.goal() instanceof Goal.Sleep; i++) c.tick();
        assertEquals(List.of("interact-bed", "place:minecraft:red_bed", "interact-bed"), f.calls);
        assertFalse(c.goal() instanceof Goal.Sleep, "sleep goal finished, not churning");
    }

    @Test
    void dayRefusalNamesReasonAndPlacesNothing() {
        Fake f = new Fake();
        f.dayTime = 1000; // day, no bed standing or carried
        Companion c = companion(f);
        c.setGoal(new Goal.Sleep());
        for (int i = 0; i < 5 && c.goal() instanceof Goal.Sleep; i++) c.tick();
        assertTrue(f.calls.stream().noneMatch(call -> call.startsWith("place:")), f.calls.toString());
        assertTrue(c.problem().contains("cannot sleep until night"), c.problem());
        assertFalse(c.goal() instanceof Goal.Sleep, "refused once, goal ended");
    }
}
