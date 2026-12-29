package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.Body;
import dev.playertwo.core.brain.Companion;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Settings;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.event.EventQueue;
import dev.playertwo.core.event.FactEvent;
import dev.playertwo.core.event.StateDecider;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Knowledge;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.knowledge.ToolCatalog;
import dev.playertwo.core.plan.HabitatRarity;
import dev.playertwo.core.plan.Planner;
import dev.playertwo.core.plan.Preferences;
import dev.playertwo.core.report.EventRing;
import dev.playertwo.core.survival.Instinct;
import dev.playertwo.core.survival.Vitals;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Falsifiers for docs/event-overlay-spec.md. */
class EventOverlayTest {
    private static FactEvent fact(FactEvent.Kind kind, String subject, String detail) {
        return FactEvent.of(kind, subject, detail, 100);
    }

    private static StateDecider.Context ctx(boolean active, boolean idle, boolean following,
            boolean between, boolean food, boolean cure, boolean totem, boolean falling,
            boolean bed, boolean spare, boolean seenStep, boolean changed, boolean interestGoal) {
        return new StateDecider.Context(active, idle, following, between, food, cure, totem,
                falling, bed, spare, seenStep, changed, interestGoal, true, true);
    }

    private static StateDecider.Context mining() {
        return ctx(true, false, false, false, true, false, false, false, false, false, false, false, false);
    }

    @Test
    void threatInterruptsMiningAndResumesSameGoalAndPlan() {
        var d = StateDecider.decide(
                FactEvent.of(FactEvent.Kind.THREAT_SEEN, "zombie", "1 attacking", 1.0, 100), mining());
        assertEquals(StateDecider.Handling.INTERRUPT, d.handling());
        assertEquals(StateDecider.Intent.FIGHT, d.intent());
        assertTrue(d.resumeSameGoal());
        assertTrue(d.stepUnchanged());
        assertEquals(StateDecider.ReplanScope.NONE, d.replanScope());

        var hurt = StateDecider.decide(
                FactEvent.of(FactEvent.Kind.THREAT_SEEN, "zombie", "1 attacking", 0.2, 100), mining());
        assertEquals(StateDecider.Intent.FLEE, hurt.intent());
        assertTrue(hurt.resumeSameGoal());
    }

    @Test
    void toolBreakSwapsSpareOrCraftsWithoutWholeReplan() {
        var spare = StateDecider.decide(fact(FactEvent.Kind.TOOL_BROKE, "minecraft:iron_pickaxe", "broke"),
                ctx(true, false, false, false, false, false, false, false, false, true, false, false, false));
        assertEquals(StateDecider.Intent.SWAP_TOOL, spare.intent());
        assertTrue(spare.stepUnchanged());
        assertEquals(StateDecider.ReplanScope.NONE, spare.replanScope());

        var craft = StateDecider.decide(fact(FactEvent.Kind.TOOL_BROKE, "minecraft:iron_pickaxe", "broke"),
                mining());
        assertEquals(StateDecider.Intent.CRAFT_SPARE, craft.intent());
        assertEquals(StateDecider.ReplanScope.NONE, craft.replanScope());
        assertTrue(craft.resumeSameGoal());
    }

    @Test
    void nightfallSleepsOnlyIdleOrFollowingWithBedGoalContinues() {
        var followBed = ctx(false, false, true, true, false, false, false, false, true, false, false, false, false);
        assertEquals(StateDecider.Intent.SLEEP,
                StateDecider.decide(fact(FactEvent.Kind.NIGHTFALL, "", "night fell"), followBed).intent());

        var goalBed = ctx(true, false, false, false, false, false, false, false, true, false, false, false, false);
        var duringGoal = StateDecider.decide(fact(FactEvent.Kind.NIGHTFALL, "", "night fell"), goalBed);
        assertEquals(StateDecider.Handling.IGNORE, duringGoal.handling());
        assertTrue(duringGoal.resumeSameGoal());

        var followNoBed = StateDecider.Context.calm();
        assertEquals(StateDecider.Handling.IGNORE,
                StateDecider.decide(fact(FactEvent.Kind.NIGHTFALL, "", "night fell"), followNoBed).handling());
    }

    @Test
    void repeatedFactCoalescesToOneEntryAndOneDecision() {
        EventRing bus = new EventRing(50);
        EventQueue q = new EventQueue(bus);
        for (long t = 100; t < 200; t++)
            q.publish(FactEvent.of(FactEvent.Kind.THREAT_SEEN, "zombie", "1 attacking", 1.0, t));
        List<FactEvent> drained = q.drain();
        assertEquals(1, drained.size());
        assertEquals(100, drained.get(0).repeats());
        assertEquals(100, drained.get(0).tick());
        assertEquals(0, q.pending());
        q.decided(drained.get(0), StateDecider.decide(drained.get(0), mining()));
        assertTrue(bus.tail(10).stream().anyMatch(l -> l.contains("x100")), bus.tail(10).toString());
    }

    @Test
    void drainOrderIsSurvivalOrderGoalIdleRegardlessOfArrival() {
        EventQueue q = new EventQueue(new EventRing(50));
        q.publish(fact(FactEvent.Kind.INTEREST_SEEN, "village", "seen"));
        q.publish(fact(FactEvent.Kind.TOOL_BROKE, "pickaxe", "broke"));
        q.publish(fact(FactEvent.Kind.ORDER_QUEUED, "obtain", "queued"));
        q.publish(fact(FactEvent.Kind.THREAT_SEEN, "zombie", "attacking"));
        q.publish(fact(FactEvent.Kind.NIGHTFALL, "", "night"));
        List<FactEvent.Kind> order = q.drain().stream().map(FactEvent::kind).toList();
        assertEquals(List.of(FactEvent.Kind.THREAT_SEEN, FactEvent.Kind.ORDER_QUEUED,
                FactEvent.Kind.TOOL_BROKE, FactEvent.Kind.INTEREST_SEEN,
                FactEvent.Kind.NIGHTFALL), order);
    }

    @Test
    void hungerBetweenStepsStarvingInterrupts() {
        var hungry = StateDecider.decide(fact(FactEvent.Kind.HUNGER_LOW, "", "hunger 10"), mining());
        assertEquals(StateDecider.Handling.QUEUE, hungry.handling());
        assertEquals(StateDecider.Intent.EAT, hungry.intent());
        assertTrue(hungry.stepUnchanged());

        var noFood = ctx(true, false, false, true, false, false, false, false, false, false, false, false, false);
        assertEquals(StateDecider.Intent.OBTAIN_FOOD,
                StateDecider.decide(fact(FactEvent.Kind.HUNGER_LOW, "", "hunger 10"), noFood).intent());

        var starving = StateDecider.decide(fact(FactEvent.Kind.STARVING, "", "hunger 0"), mining());
        assertEquals(StateDecider.Handling.INTERRUPT, starving.handling());
        assertTrue(starving.resumeSameGoal());
    }

    @Test
    void healthAndEffectCureTotemHeldRetreat() {
        var cure = ctx(true, false, false, false, true, true, true, true, false, false, false, false, false);
        assertEquals(StateDecider.Intent.CURE,
                StateDecider.decide(fact(FactEvent.Kind.HARMFUL_EFFECT, "", "poison"), cure).intent());

        var noCureFalling = ctx(true, false, false, false, false, false, true, true, false, false, false, false, false);
        var retreat = StateDecider.decide(fact(FactEvent.Kind.HEALTH_LOW, "", "health 0.1"), noCureFalling);
        assertEquals(StateDecider.Intent.RETREAT, retreat.intent());
        assertTrue(retreat.reason().contains("totem held"), retreat.reason());
        assertTrue(retreat.resumeSameGoal());
    }

    @Test
    void inventoryFullDepositsSameStepOrdersAndPlayer() {
        var full = StateDecider.decide(fact(FactEvent.Kind.INVENTORY_FULL, "", "no free slots"), mining());
        assertEquals(StateDecider.Intent.DEPOSIT, full.intent());
        assertTrue(full.stepUnchanged() && full.resumeSameGoal());

        assertEquals(StateDecider.Intent.REPLACE_ORDER, StateDecider.decide(
                fact(FactEvent.Kind.ORDER_REPLACED, "obtain", ""), mining()).intent());
        assertEquals(StateDecider.Handling.QUEUE, StateDecider.decide(
                fact(FactEvent.Kind.ORDER_QUEUED, "obtain", ""), mining()).handling());
        assertEquals(StateDecider.Intent.CANCEL_ORDER, StateDecider.decide(
                fact(FactEvent.Kind.ORDER_CANCELLED, "obtain", ""), mining()).intent());

        assertEquals(StateDecider.Intent.PAUSE_FOLLOW, StateDecider.decide(
                fact(FactEvent.Kind.PLAYER_LEFT, "", ""), StateDecider.Context.calm()).intent());
        assertEquals(StateDecider.Handling.IGNORE, StateDecider.decide(
                fact(FactEvent.Kind.PLAYER_LEFT, "", ""), mining()).handling());
        assertEquals(StateDecider.Intent.RESUME_FOLLOW, StateDecider.decide(
                fact(FactEvent.Kind.PLAYER_RETURNED, "", ""), StateDecider.Context.calm()).intent());
    }

    @Test
    void seenChangeReplansAffectedStepOnlyStepFailureNeedsStateChange() {
        var affects = ctx(true, false, false, false, false, false, false, false, false, false, true, false, false);
        var d = StateDecider.decide(fact(FactEvent.Kind.SEEN_CHANGED, "iron_ore", "vein mined out"), affects);
        assertEquals(StateDecider.Handling.REPLAN, d.handling());
        assertEquals(StateDecider.ReplanScope.STEP, d.replanScope());
        assertTrue(d.reason().contains("vein mined out"), d.reason());

        var unaffected = StateDecider.decide(fact(FactEvent.Kind.SEEN_CHANGED, "oak_log", "tree felled"), mining());
        assertEquals(StateDecider.Handling.IGNORE, unaffected.handling());
        assertEquals(StateDecider.Intent.REMEMBER, unaffected.intent());

        var unchanged = StateDecider.decide(fact(FactEvent.Kind.STEP_FAILED, "iron", "no route"), mining());
        assertEquals(StateDecider.Handling.IGNORE, unchanged.handling());
        assertTrue(unchanged.reason().contains("no route"), unchanged.reason());

        var changed = ctx(true, false, false, false, false, false, false, false, false, false, false, true, false);
        var retry = StateDecider.decide(fact(FactEvent.Kind.STEP_FAILED, "iron", "no route"), changed);
        assertEquals(StateDecider.Handling.REPLAN, retry.handling());
        assertEquals(StateDecider.Intent.RETRY_STEP, retry.intent());
    }

    @Test
    void hazardsReflexResumeInterestMemoryOnlyGoalDoneReports() {
        for (FactEvent.Kind kind : List.of(FactEvent.Kind.ON_FIRE, FactEvent.Kind.IN_LAVA,
                FactEvent.Kind.FALLING, FactEvent.Kind.WEATHER_HAZARD)) {
            var d = StateDecider.decide(fact(kind, "", ""), mining());
            assertEquals(StateDecider.Handling.INTERRUPT, d.handling(), kind.name());
            assertEquals(StateDecider.Intent.REFLEX, d.intent(), kind.name());
            assertTrue(d.resumeSameGoal() && d.stepUnchanged(), kind.name());
        }
        var interest = StateDecider.decide(fact(FactEvent.Kind.INTEREST_SEEN, "village", ""), mining());
        assertEquals(StateDecider.Handling.IGNORE, interest.handling());
        assertEquals(StateDecider.Intent.REMEMBER, interest.intent());

        var done = StateDecider.decide(fact(FactEvent.Kind.GOAL_DONE, "obtain", ""), mining());
        assertEquals(StateDecider.Intent.REPORT_DONE, done.intent());
        assertFalse(StateDecider.idleMayStart(mining(), false, false));
        assertFalse(StateDecider.idleMayStart(StateDecider.Context.calm(), true, false));
        assertTrue(StateDecider.idleMayStart(StateDecider.Context.calm(), false, false));
    }

    @Test
    void instinctIsSurvivalSubscriberOnly() {
        Instinct.Subscriber sub = new Instinct.Subscriber();
        sub.observe(new Vitals(1, false, 4, 1, true, true, 20, false, false, false), true);
        sub.accept(fact(FactEvent.Kind.INTEREST_SEEN, "village", ""));
        assertEquals(Instinct.Reflex.NONE, sub.reflex());
        sub.accept(fact(FactEvent.Kind.THREAT_SEEN, "zombie", "attacking"));
        assertEquals(Instinct.Reflex.FIGHT, sub.reflex());
    }

    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        Vitals vitals = Vitals.CALM;
        Instinct.Reflex reacted;
        long dayTime;
        public Map<String, Integer> inventory() { return inv; }
        public Status gather(String item, int count, Source source) { return Status.RUNNING; }
        public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
        public Status followOwner(double d) { return Status.RUNNING; }
        public Status stay() { return Status.RUNNING; }
        public Vitals vitals() { return vitals; }
        public long dayTime() { return dayTime; }
        public Status react(Instinct.Reflex r) { reacted = r; return Status.RUNNING; }
        public void say(String m) {}
    }

    private static Companion companion(Fake f) {
        var c = new Companion(f, new Planner(new Knowledge(), new AdapterRegistry()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        return c;
    }

    @Test
    void companionThreatTickLeavesGoalAndPlanIntactAndLogsBus() {
        Fake f = new Fake();
        Companion c = companion(f);
        c.setGoal(new Goal.Obtain("minecraft:iron_ingot", 4));
        Goal before = c.goal();
        f.vitals = new Vitals(1, false, 4, 1, true, true, 20, false, false, false);
        c.tick();
        assertEquals(Instinct.Reflex.FIGHT, f.reacted);
        assertSame(before, c.goal());
        assertTrue(c.lastEventDecisions().stream().anyMatch(d ->
                d.handling() == StateDecider.Handling.INTERRUPT
                        && d.intent() == StateDecider.Intent.FIGHT && d.resumeSameGoal()),
                c.lastEventDecisions().toString());
        assertTrue(c.eventLog(20).stream().anyMatch(l -> l.contains("THREAT_SEEN")),
                c.eventLog(20).toString());
        // Outcome fact drains next tick as a recorded ignore: no loop.
        f.vitals = Vitals.CALM;
        c.tick();
        assertSame(before, c.goal());
    }

    @Test
    void companionNightfallFollowWithBedSleepsGoalContinues() {
        Fake f = new Fake();
        f.inv.put("minecraft:white_bed", 1);
        Companion c = companion(f);
        f.dayTime = 13000;
        c.tick();
        assertInstanceOf(Goal.Sleep.class, c.goal());

        Fake g = new Fake();
        g.inv.put("minecraft:white_bed", 1);
        Companion working = companion(g);
        working.setGoal(new Goal.Obtain("minecraft:iron_ingot", 4));
        g.dayTime = 13000;
        working.tick();
        assertInstanceOf(Goal.Obtain.class, working.goal());
    }

    @Test
    void companionPlayerLeavePausesFollowReturnResumes() {
        Fake f = new Fake();
        Companion c = companion(f);
        c.publish(fact(FactEvent.Kind.PLAYER_LEFT, "", "left"));
        c.tick();
        assertTrue(c.followPaused());
        c.publish(fact(FactEvent.Kind.PLAYER_RETURNED, "", "back"));
        c.tick();
        assertFalse(c.followPaused());
    }

    @Test
    void companionStarvingInterruptsActiveGoalToObtainFoodAndResumes() {
        var k = new Knowledge();
        k.addSource("minecraft:beef", new Source(Source.Kind.MOB, "minecraft:cow", 1.5, 9.0, "weapon:wood"));
        k.addSource("minecraft:ender_pearl", new Source(Source.Kind.MOB, "minecraft:enderman", 0.6, 18.0, "weapon:iron"));
        var inv = new HashMap<>(Map.of("minecraft:diamond_sword", 1));
        int[] anchors = {0, 0}; // [goal, idle]
        List<String> decisions = new ArrayList<>();
        Body b = new Body() {
            Vitals v = new Vitals(0.6, false, -1, 0, false, true, 20, false, false, false, false, 0, false);
            public Map<String, Integer> inventory() { return inv; }
            public Vitals vitals() { return v; }
            public int hungerNeed() { return v.hunger() <= 14 ? 20 - v.hunger() : 0; }
            public Map<String, Integer> foodCandidates() { return Map.of("minecraft:beef", 3); }
            public void anchorGoal() { anchors[0]++; }
            public void anchorIdle() { anchors[1]++; }
            public void decision(String category, String subject, String detail) { decisions.add(category + ":" + subject); }
            public Status gather(String item, int count, Source source) {
                if (item.equals("minecraft:beef")) {
                    inv.merge("minecraft:beef", count, Integer::sum);
                    v = new Vitals(0.9, false, -1, 0, true, true, 20, false, false, false, false, 20, false);
                    return Status.SUCCESS;
                }
                return Status.RUNNING;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var c = new Companion(b, new Planner(k, new AdapterRegistry()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(new Goal.Obtain("minecraft:ender_pearl", 24));
        c.tick();
        assertEquals(new Goal.Obtain("minecraft:beef", 7), c.goal(), "starving interrupts to obtain food");
        assertTrue(decisions.stream().noneMatch(d -> d.startsWith("idle-enter:")),
                "mid-order hunger interrupt must not log idle-enter: " + decisions);
        assertTrue(decisions.contains("goal-start:Obtain[item=minecraft:beef, count=7]"), decisions.toString());
        assertEquals(0, anchors[1], "hunger interrupt must anchor locally, not at base");
        assertEquals(List.of(new Goal.Obtain("minecraft:ender_pearl", 24)), c.queued());
        for (int i = 0; i < 4; i++) c.tick();
        assertEquals(new Goal.Obtain("minecraft:ender_pearl", 24), c.goal(), "resumes original goal after food");
    }

    @Test
    void failedFoodInterruptAbortsQuietlyAndResumesOrderedGoal() {
        var k = new Knowledge();
        k.addSource("minecraft:beef", new Source(Source.Kind.MOB, "minecraft:cow", 1.5, 9.0, "weapon:wood"));
        k.addSource("minecraft:ender_pearl", new Source(Source.Kind.MOB, "minecraft:enderman", 0.6, 18.0, "weapon:iron"));
        var inv = new HashMap<>(Map.of("minecraft:diamond_sword", 1));
        List<String> says = new ArrayList<>();
        List<String> decisions = new ArrayList<>();
        Body b = new Body() {
            final Vitals v = new Vitals(0.6, false, -1, 0, false, true, 20, false, false, false, false, 0, false);
            public Map<String, Integer> inventory() { return inv; }
            public Vitals vitals() { return v; }
            public int hungerNeed() { return 20; }
            public Map<String, Integer> foodCandidates() { return Map.of("minecraft:beef", 3); }
            public void decision(String category, String subject, String detail) { decisions.add(category + ":" + subject); }
            public Status gather(String item, int count, Source source) {
                return item.equals("minecraft:beef") ? Status.FAILED : Status.RUNNING;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) { says.add(m); }
        };
        var c = new Companion(b, new Planner(k, new AdapterRegistry()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(new Goal.Obtain("minecraft:ender_pearl", 24));
        for (int i = 0; i < 6; i++) c.tick();
        assertEquals(new Goal.Obtain("minecraft:ender_pearl", 24), c.goal(),
                "failed food interrupt must restore ordered goal");
        assertTrue(decisions.stream().noneMatch(d -> d.startsWith("idle-enter:")), decisions.toString());
        assertTrue(says.isEmpty(), "failed food interrupt must not emit stuck chat: " + says);
    }

    @Test
    void starvingDoesNotInterruptActiveBuildOrSpamIdenticalEventDecisions() {
        var k = new Knowledge();
        k.addSource("minecraft:beef", new Source(Source.Kind.MOB, "minecraft:cow", 1.5, 9.0, "weapon:wood"));
        var inv = new HashMap<>(Map.of("minecraft:diamond_sword", 1));
        List<String> decisions = new ArrayList<>();
        Body b = new Body() {
            final Vitals v = new Vitals(0.6, false, -1, 0, false, true, 20, false, false, false, false, 0, false);
            public Map<String, Integer> inventory() { return inv; }
            public Vitals vitals() { return v; }
            public int hungerNeed() { return 20; }
            public Map<String, Integer> foodCandidates() { return Map.of("minecraft:beef", 3); }
            public void decision(String category, String subject, String detail) { decisions.add(category + ":" + subject); }
            public Status build(Goal.Build b) { return Status.RUNNING; }
            public Map<String, Integer> remainingBuild(Goal.Build b) { return Map.of(); }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var c = new Companion(b, new Planner(k, new AdapterRegistry()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(dev.playertwo.core.blueprint.Blueprints.shelter());
        for (int i = 0; i < 5; i++) c.tick();
        assertInstanceOf(Goal.Build.class, c.goal(), "starving must not hijack an active build");
        long starvingLogs = decisions.stream().filter(d -> d.startsWith("event:STARVING:")).count();
        assertEquals(1L, starvingLogs, "repeated unchanged STARVING decision should log once: " + decisions);
    }

    @Test
    void starvingExcludesRareOrMultiSourceUnseenFoodLikeMushroomStewAndFollowSkipsBlindUnseenHunts() {
        var k = new Knowledge();
        k.addSource("minecraft:brown_mushroom", new Source(Source.Kind.BLOCK, "minecraft:brown_mushroom_block", 1.0, 1.0));
        k.addSource("minecraft:red_mushroom", new Source(Source.Kind.BLOCK, "minecraft:red_mushroom_block", 1.0, 1.0));
        k.addSource("minecraft:bowl", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 4.0, 2.0));
        k.addRecipe(new Recipe("mushroom_stew", "minecraft:crafting",
                List.of(Ingredient.of(1, "minecraft:brown_mushroom"),
                        Ingredient.of(1, "minecraft:red_mushroom"),
                        Ingredient.of(1, "minecraft:bowl")),
                "minecraft:mushroom_stew", 1));
        k.addSource("minecraft:beef", new Source(Source.Kind.MOB, "minecraft:cow", 1.5, 9.0));
        k.addRecipe(new Recipe("bread", "minecraft:crafting",
                List.of(Ingredient.of(3, "minecraft:wheat")), "minecraft:bread", 1));
        var seen = new SeenIndex(10.0, 10.0);
        seen.prior("minecraft:brown_mushroom_block", HabitatRarity.prior(0.03));
        seen.prior("minecraft:red_mushroom_block", HabitatRarity.prior(0.03));
        seen.prior("minecraft:oak_log", HabitatRarity.prior(0.3));
        seen.prior("minecraft:cow", HabitatRarity.prior(0.5));

        var inv = new HashMap<String, Integer>();
        Body followOnly = new Body() {
            final Vitals v = new Vitals(1.0, false, -1, 0, false, true, 20, false, false, false, false, 8, false);
            public Map<String, Integer> inventory() { return inv; }
            public Vitals vitals() { return v; }
            public int hungerNeed() { return 12; }
            public Map<String, Integer> foodCandidates() {
                return Map.of("minecraft:mushroom_stew", 6, "minecraft:beef", 3, "minecraft:bread", 5);
            }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var calmFollow = new Companion(followOnly, new Planner(k, new AdapterRegistry(), new Preferences(), new ToolCatalog(), seen));
        calmFollow.tick();
        assertInstanceOf(Goal.Follow.class, calmFollow.goal(), "peaceful Follow must not launch unseen wild hunts");

        inv.put("minecraft:wheat", 9);
        calmFollow.tick();
        assertEquals(new Goal.Obtain("minecraft:bread", 3), calmFollow.goal(), "peaceful Follow still crafts carried food");

        var starvingInv = new HashMap<String, Integer>();
        Body starvingBody = new Body() {
            final Vitals v = new Vitals(0.6, false, -1, 0, false, true, 20, false, false, false, false, 0, false);
            public Map<String, Integer> inventory() { return starvingInv; }
            public Vitals vitals() { return v; }
            public int hungerNeed() { return 20; }
            public Map<String, Integer> foodCandidates() {
                return Map.of("minecraft:mushroom_stew", 6, "minecraft:beef", 3);
            }
            public Status gather(String item, int count, Source source) { return Status.RUNNING; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var starving = new Companion(starvingBody, new Planner(k, new AdapterRegistry(), new Preferences(), new ToolCatalog(), seen));
        starving.setGoal(new Goal.Obtain("minecraft:cobblestone", 16));
        starving.tick();
        assertEquals(new Goal.Obtain("minecraft:beef", 7), starving.goal(),
                "starving must reject rare/multi-source unseen mushroom stew and choose common single-source beef");
    }
}
