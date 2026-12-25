package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import dev.playertwo.core.progress.Progress;
import dev.playertwo.core.storage.Storage;
import dev.playertwo.core.survival.*;
import dev.playertwo.core.work.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class RoadmapTest {
    /** A body whose every step succeeds or fails as told. */
    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        final List<String> said = new ArrayList<>();
        Status refuel = Status.SUCCESS, job = Status.FAILED;
        Vitals vitals = Vitals.CALM;
        Instinct.Reflex reacted;
        String problem = "";
        public Map<String, Integer> inventory() { return inv; }
        public Status gather(String item, int count, Source source) { inv.merge(item, count, Integer::sum); return Status.SUCCESS; }
        public Status craft(Recipe r, int runs, RecipeSupport s) { return Status.FAILED; }
        public Status followOwner(double d) { return Status.RUNNING; }
        public Status stay() { return Status.RUNNING; }
        public Status refuel() { return refuel; }
        public Status flatten() { return Status.SUCCESS; }
        public Status job(Goal.Job j) { return job; }
        public Vitals vitals() { return vitals; }
        public Status react(Instinct.Reflex r) { reacted = r; return Status.RUNNING; }
        public String problem() { return problem; }
        public void say(String m) { said.add(m); }
    }

    static Companion companion(Fake f) {
        var c = new Companion(f, new Planner(new Knowledge(), new AdapterRegistry()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        return c;
    }

    @Test
    void queuedOrdersRunInTurnAndReplacingClearsThem() {
        Fake f = new Fake();
        Companion c = companion(f);
        c.enqueue(new Goal.Refuel());
        c.enqueue(new Goal.Flatten());
        assertInstanceOf(Goal.Refuel.class, c.goal());
        assertEquals(1, c.queued().size());
        c.tick();
        assertInstanceOf(Goal.Flatten.class, c.goal());
        c.tick();
        assertInstanceOf(Goal.Follow.class, c.goal());
        c.enqueue(new Goal.Refuel()); c.enqueue(new Goal.Flatten());
        c.setGoal(new Goal.Stay());
        assertTrue(c.queued().isEmpty());
    }

    @Test
    void eachAskedForTaskIsReportedOnceWithHowItEnded() {
        Fake f = new Fake();
        f.refuel = Status.FAILED; f.problem = "I've no coal";
        Companion c = companion(f);
        List<String> seen = new ArrayList<>();
        c.watch((goal, result, problem, step, steps, seconds) -> seen.add(goal.getClass().getSimpleName() + " " + result));
        c.enqueue(new Goal.Refuel());
        c.enqueue(new Goal.Flatten());
        c.tick();
        c.tick();
        c.enqueue(new Goal.Refuel());
        c.setGoal(new Goal.Stay());
        c.setGoal(new Goal.Follow());
        assertEquals(List.of("Refuel failed", "Flatten done", "Refuel cancelled"), seen);
    }

    @Test
    void failureSaysWhyAndMovesOn() {
        Fake f = new Fake();
        f.refuel = Status.FAILED; f.problem = "I've no coal";
        Companion c = companion(f);
        c.enqueue(new Goal.Refuel());
        c.enqueue(new Goal.Flatten());
        c.tick();
        assertEquals("I couldn't refuel: I've no coal.", f.said.get(0));
        assertEquals("I couldn't refuel: I've no coal", c.problem());
        assertInstanceOf(Goal.Flatten.class, c.goal());
        c.tick(); // queued Flatten succeeds: old trouble is cleared
        assertEquals("", c.problem());
    }

    @Test
    void orderedObtainThatKeepsFailingIsRetriedNotDroppedToFollow() {
        // Seed 777 run 50753140740: after death the resumed cooked_beef order exhausted its
        // routes, fell back to Follow/idle chores, and unloaded (dim=None) for the rest of
        // the milestone. An explicit order rests and replans instead; the queue waits.
        Knowledge k = new Knowledge();
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 3));
        boolean[] reachable = {false};
        Fake f = new Fake() {
            @Override public String stateFingerprint() { return "reachable=" + reachable[0] + "|" + inv; }
            @Override public Status gather(String item, int count, Source source) {
                if (!reachable[0]) { problem = "I couldn't find or reach enough " + item; return Status.FAILED; }
                inv.merge(item, count, Integer::sum);
                return Status.SUCCESS;
            }
        };
        var c = new Companion(f, new Planner(k, new AdapterRegistry()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.enqueue(new Goal.Obtain("minecraft:oak_log", 4));
        c.enqueue(new Goal.Flatten());
        for (int i = 0; i < 4000; i++) c.tick(); // failure cycles plus the rests between them
        assertInstanceOf(Goal.Obtain.class, c.goal(), "ordered goal must persist, not drop to Follow");
        assertTrue(c.busy(), "persisting order keeps its chunks loaded");
        assertEquals(1, c.queued().size(), "queued order waits behind the persisting one");
        assertTrue(f.said.stream().anyMatch(m -> m.contains("I'll keep trying")), f.said.toString());
        reachable[0] = true;
        for (int i = 0; i < 4000 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertEquals(4, f.inv.getOrDefault("minecraft:oak_log", 0));
        assertInstanceOf(Goal.Follow.class, c.goal(), "queue runs once the order is done");
    }

    @Test
    void staleProblemClearsOnNewTaskSuccessOrExpiry() {
        Fake f = new Fake();
        f.refuel = Status.FAILED; f.problem = "I've no coal";
        Companion c = companion(f);
        c.setGoal(new Goal.Refuel());
        c.tick();
        assertEquals("I couldn't refuel: I've no coal", c.problem());

        // Switching to Follow or Stay keeps the last failure visible for status/why.
        c.setGoal(new Goal.Stay());
        assertEquals("I couldn't refuel: I've no coal", c.problem());

        // Starting a new explicit working goal clears the previous failure.
        c.setGoal(new Goal.Flatten());
        assertEquals("", c.problem());

        // A failure that is never replaced still expires after two minutes.
        c.setGoal(new Goal.Refuel());
        c.tick();
        assertFalse(c.problem().isEmpty());
        for (int i = 0; i < 20 * 120; i++) c.tick();
        assertEquals("", c.problem());
    }

    @Test
    void replansWhenGatherYieldsEnoughForLaterSteps() throws java.io.IOException {
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new java.io.InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) { ad.load(r); }
        Knowledge k = new Knowledge();
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 3));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("table", "minecraft:crafting", List.of(Ingredient.of(4, "minecraft:oak_planks")), "minecraft:crafting_table", 1));
        k.addRecipe(new Recipe("stick", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("pick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:oak_planks"), Ingredient.of(2, "minecraft:stick")), "minecraft:wooden_pickaxe", 1));
        int[] gathers = {0};
        Fake f = new Fake() {
            @Override public Status gather(String item, int count, Source source) {
                gathers[0]++;
                inv.merge(item, 9, Integer::sum); // felling one tree yields 9 logs
                return Status.SUCCESS;
            }
            @Override public Status craft(Recipe r, int runs, RecipeSupport s) {
                for (var in : r.inputs()) {
                    String use = in.alternatives().stream().filter(a -> inv.getOrDefault(a, 0) >= in.count() * runs).findFirst().orElse(null);
                    if (use == null) return Status.FAILED;
                    inv.merge(use, -in.count() * runs, Integer::sum);
                }
                inv.merge(r.output(), r.outputCount() * runs, Integer::sum);
                return Status.SUCCESS;
            }
        };
        var c = new Companion(f, new Planner(k, ad));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(new Goal.Obtain("minecraft:wooden_pickaxe", 1));
        for (int i = 0; i < 20 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertEquals(1, f.inv.getOrDefault("minecraft:wooden_pickaxe", 0));
        assertEquals(1, gathers[0], "should re-plan after one tree yielded 9 logs instead of gathering again");
    }

    /** Wooden-pickaxe knowledge whose oak logs are split across storage (1 in a
     *  chest) and trees, so the plan has a later gather of the same item. */
    private static Knowledge splitLogKnowledge() throws java.io.IOException {
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new java.io.InputStreamReader(RoadmapTest.class.getResourceAsStream("/playertwo/adapters/minecraft.json"))) { ad.load(r); }
        Knowledge k = new Knowledge();
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 3));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("table", "minecraft:crafting", List.of(Ingredient.of(4, "minecraft:oak_planks")), "minecraft:crafting_table", 1));
        k.addRecipe(new Recipe("stick", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("pick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:oak_planks"), Ingredient.of(2, "minecraft:stick")), "minecraft:wooden_pickaxe", 1));
        return k;
    }

    private static AdapterRegistry adapters() throws java.io.IOException {
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new java.io.InputStreamReader(RoadmapTest.class.getResourceAsStream("/playertwo/adapters/minecraft.json"))) { ad.load(r); }
        return ad;
    }

    @Test
    void exactYieldGatherKeepsRemainingPlan() throws java.io.IOException {
        // Plan stability: doing A must not change B/C. A gather yielding
        // exactly its planned count, with a later gather of the same item,
        // keeps the remaining plan; only surplus covering later gathers
        // replans (replansWhenGatherYieldsEnoughForLaterSteps).
        // Storage holds 1 of the 3 logs, so the plan is chest gather 1, then
        // tree gather 2: a later gather of the same item.
        Knowledge k = splitLogKnowledge();
        List<String> decisions = new ArrayList<>();
        Fake f = new Fake() {
            @Override public Map<String, Integer> stored() { return Map.of("minecraft:oak_log", 1); }
            @Override public void decision(String action, String target, String reason) {
                decisions.add(action + " " + target + " " + reason);
            }
            @Override public Status craft(Recipe r, int runs, RecipeSupport s) {
                for (var in : r.inputs()) {
                    String use = in.alternatives().stream().filter(a -> inv.getOrDefault(a, 0) >= in.count() * runs).findFirst().orElse(null);
                    if (use == null) return Status.FAILED;
                    inv.merge(use, -in.count() * runs, Integer::sum);
                }
                inv.merge(r.output(), r.outputCount() * runs, Integer::sum);
                return Status.SUCCESS;
            }
        };
        var c = new Companion(f, new Planner(k, adapters()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(new Goal.Obtain("minecraft:wooden_pickaxe", 1));
        for (int i = 0; i < 20 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertEquals(1, f.inv.getOrDefault("minecraft:wooden_pickaxe", 0));
        assertTrue(decisions.stream().anyMatch(d -> d.startsWith("plan-after-step") && d.contains("completed=Gather")
                && d.contains("sameItemLater=true")), "setup: the plan must have a later gather of the same item " + decisions);
        long plans = decisions.stream().filter(d -> d.startsWith("plan-chosen")).count();
        assertEquals(1, plans, "exact-yield steps must not discard and replan the remaining plan " + decisions);
    }

    @Test
    void planChangesRecordTriggerAndClassification() throws java.io.IOException {
        // Plan stability audit: executing a step must not alter the remaining plan
        // without a recorded trigger. A surplus gather yield and an empty-branch
        // (prospectable) failure are chance outcomes; both replans must say so,
        // with remaining-plan fingerprint, and the next plan-chosen must carry it.
        // Storage holds 1 of the 3 logs: chest gather 1, later tree gather 2.
        // The chest gather here yields 9 (surplus covering the later gather),
        // so the remaining plan is replanned for that recorded chance outcome.
        Knowledge k = splitLogKnowledge();
        List<String> decisions = new ArrayList<>();
        Fake f = new Fake() {
            @Override public Map<String, Integer> stored() { return Map.of("minecraft:oak_log", 1); }
            @Override public void decision(String action, String target, String reason) {
                decisions.add(action + " " + target + " " + reason);
            }
            @Override public Status gather(String item, int count, Source source) {
                inv.merge(item, source.kind() == Source.Kind.CHEST ? 9 : count, Integer::sum); // surplus from storage
                return Status.SUCCESS;
            }
            @Override public Status craft(Recipe r, int runs, RecipeSupport s) {
                for (var in : r.inputs()) {
                    String use = in.alternatives().stream().filter(a -> inv.getOrDefault(a, 0) >= in.count() * runs).findFirst().orElse(null);
                    if (use == null) return Status.FAILED;
                    inv.merge(use, -in.count() * runs, Integer::sum);
                }
                inv.merge(r.output(), r.outputCount() * runs, Integer::sum);
                return Status.SUCCESS;
            }
        };
        var c = new Companion(f, new Planner(k, adapters()));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(new Goal.Obtain("minecraft:wooden_pickaxe", 1));
        for (int i = 0; i < 20 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertTrue(decisions.stream().anyMatch(d -> d.contains("replan")
                && d.contains("trigger=gather-yield") && d.contains("classification=chance")
                && d.contains("remaining-before=")), decisions.toString());
        assertTrue(decisions.stream().anyMatch(d -> d.contains("plan-chosen")
                && d.contains("trigger=gather-yield") && d.contains("plan=[")), decisions.toString());

        // Empty branch: prospectable gather fails, replan is chance, not hand-digging.
        Knowledge k2 = new Knowledge();
        k2.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 10, "pickaxe:stone", true));
        List<String> decisions2 = new ArrayList<>();
        Fake f2 = new Fake() {
            @Override public void decision(String action, String target, String reason) {
                decisions2.add(action + " " + target + " " + reason);
            }
            @Override public Status gather(String item, int count, Source source) {
                problem = "branch exhausted, no minecraft:iron_ore exposed";
                return Status.FAILED;
            }
        };
        f2.inv.put("minecraft:stone_pickaxe", 1);
        var c2 = new Companion(f2, new Planner(k2, adapters()));
        c2.settings(s);
        c2.setGoal(new Goal.Obtain("minecraft:raw_iron", 1));
        for (int i = 0; i < 5; i++) c2.tick();
        assertTrue(decisions2.stream().anyMatch(d -> d.contains("replan")
                && d.contains("trigger=step-failed") && d.contains("classification=chance")
                && d.contains("branch exhausted")), decisions2.toString());
    }

    @Test
    void fightingPausesTheJobWhichThenResumes() {
        Fake f = new Fake();
        Companion c = companion(f);
        c.setGoal(new Goal.Flatten());
        f.vitals = new Vitals(1, false, 3, 1, false, true, 20, false, false, false);
        c.tick();
        assertEquals(Instinct.Reflex.FIGHT, f.reacted);
        assertInstanceOf(Goal.Flatten.class, c.goal());
        f.vitals = Vitals.CALM;
        c.tick();
        assertEquals(List.of("Flattened."), f.said);
    }

    @Test
    void goalsSurviveASaveAndLoad() {
        Companion c = companion(new Fake());
        c.setGoal(new Goal.Obtain("minecraft:torch", 8));
        c.enqueue(new Goal.Deliver("minecraft:torch", 8, "owner"));
        c.enqueue(new Goal.Job("collect", 6));
        Companion d = companion(new Fake());
        d.load(c.save());
        assertEquals(c.goal(), d.goal());
        assertEquals(c.queued(), d.queued());
    }

    @Test
    void instincts() {
        assertEquals(Instinct.Reflex.ESCAPE_FIRE, Instinct.decide(new Vitals(1, true, 2, 1, true, true, 20, false, false, false), true));
        assertEquals(Instinct.Reflex.SURFACE, Instinct.decide(new Vitals(1, false, 2, 1, true, true, 20, false, false, false, true), true));
        assertEquals(Instinct.Reflex.FLEE, Instinct.decide(new Vitals(0.2, false, 3, 1, true, true, 20, false, false, false), true));
        assertEquals(Instinct.Reflex.EAT, Instinct.decide(new Vitals(0.5, false, -1, 0, true, true, 20, false, false, false), true));
        assertEquals(Instinct.Reflex.FEED_OWNER, Instinct.decide(new Vitals(1, false, -1, 0, true, false, 8, false, false, false), true));
        assertEquals(Instinct.Reflex.TORCH, Instinct.decide(new Vitals(1, false, -1, 0, false, false, 20, false, true, true), true));
        assertEquals(Instinct.Reflex.NONE, Instinct.decide(new Vitals(1, false, -1, 0, false, false, 20, false, true, true), false));
    }

    @Test
    void progressRaisesStatsAndDyingCostsSome() {
        Progress p = new Progress();
        assertEquals(20, p.maxHealth());
        assertEquals(27, p.slots());
        p.train(Progress.Stat.HEALTH, 40 * 16);
        for (int i = 0; i < 200; i++) p.practise("mining", 1);
        assertEquals(28, p.maxHealth());
        assertTrue(p.knows("mining"));
        p.die();
        assertTrue(p.maxHealth() < 28);
        Progress q = new Progress();
        q.load(p.toJson());
        assertEquals(p.maxHealth(), q.maxHealth());
        assertEquals(p.skill("mining"), q.skill("mining"));
    }

    @Test
    void ordersByPriorityTakingTurnsAndRoundTrip() {
        Orders o = new Orders();
        Spot at = new Spot("minecraft:overworld", 0, 64, 0);
        Order a = o.add("farm", at, 8), b = o.add("trees", at, 8), c = o.add("fish", at, 4);
        o.put(c.withPriority(9).withCompanion(3));
        o.place("Home", at);
        assertEquals(List.of(a.id(), b.id()), o.candidates(2, x -> true, Map.of()).stream().map(Order::id).toList());
        assertEquals(List.of(b.id(), a.id()), o.candidates(2, x -> true, Map.of(a.id(), 100L)).stream().map(Order::id).toList());
        assertEquals(c.id(), o.candidates(3, x -> true, Map.of()).get(0).id());
        assertEquals(5, o.get(c.id()).orElseThrow().priority());
        Orders r = Orders.fromJson(o.toJson());
        assertEquals(o.get(c.id()), r.get(c.id()));
        assertEquals(at, r.place("home").orElseThrow());
        assertTrue(r.add("farm", at, 1).id() > c.id());
    }

    @Test
    void filtersAndSchedules() {
        Order o = Order.of(1, "break", new Spot("d", 0, 0, 0), 4).withFilter(List.of("minecraft:stone", "create:*"), false);
        assertTrue(o.allows("create:cogwheel"));
        assertFalse(o.allows("minecraft:dirt"));
        assertTrue(o.withFilter(o.filter(), true).allows("minecraft:dirt"));
        assertEquals(Schedule.Shift.WORK, Schedule.DAY.at(1000));
        assertEquals(Schedule.Shift.SLEEP, Schedule.DAY.at(18000));
        assertEquals(Schedule.Shift.WORK, Schedule.NIGHT.at(18000));
        assertEquals(Optional.of("trees"), Jobs.named("chop trees"));
    }

    @Test
    void storagePrefersMarkedThenMatchingThenAny() {
        Storage s = new Storage();
        Spot here = new Spot("d", 0, 0, 0), any = new Spot("d", 1, 0, 0), matching = new Spot("d", 5, 0, 0),
                marked = new Spot("d", 9, 0, 0), excluded = new Spot("d", 2, 0, 0);
        s.saw(any, Map.of(), true);
        s.saw(matching, Map.of("minecraft:dirt", 3), true);
        s.saw(excluded, Map.of("minecraft:dirt", 3), true);
        s.mark(marked, Storage.Mark.DEPOSIT);
        s.mark(excluded, Storage.Mark.EXCLUDED);
        assertEquals(List.of(marked, matching, any), s.depositTargets("minecraft:dirt", here, 32));
        assertEquals(List.of(matching), s.holding("minecraft:dirt", here, 32));
        s.keep("minecraft:torch", 64);
        Storage r = Storage.fromJson(s.toJson());
        assertEquals(s.all().size(), r.all().size());
        assertEquals(64, r.stockRules().get("minecraft:torch"));
    }

    @Test
    void storageIsUsedBeforeGatheringAndTopsUpTheRest() {
        Knowledge k = new Knowledge();
        k.addSource("minecraft:dirt", new Source(Source.Kind.BLOCK, "minecraft:dirt", 1, 1));
        Plan p = new Planner(k, new AdapterRegistry()).plan("minecraft:dirt", 10, Map.of(), Set.of(), Map.of("minecraft:dirt", 4));
        assertEquals(2, p.steps().size());
        assertEquals(Source.Kind.CHEST, ((Step.Gather) p.steps().get(0)).source().kind());
        assertEquals(6, ((Step.Gather) p.steps().get(1)).count());
        assertEquals("I know no way to get minecraft:egg", new Planner(k, new AdapterRegistry()).explain("minecraft:egg", Map.of(), Set.of()));
    }

    @Test
    void chatUnderstandsSequencesJobsAndManagement() {
        var parser = new CommandParser(List.of("minecraft:torch", "minecraft:bread", "minecraft:oak_log"));
        var o = parser.parseOrder("get 8 torches then unload; collect drops 6").orElseThrow();
        assertEquals(List.of(new Goal.Obtain("minecraft:torch", 8), new Goal.Unload(), new Goal.Job("collect", 6)), o.goals());
        assertFalse(o.append());
        assertTrue(parser.parseOrder("also guard").orElseThrow().append());
        assertEquals(List.of(new Goal.Obtain("minecraft:bread", 4), new Goal.Deliver("minecraft:bread", 4, "owner")),
                parser.parseOrder("bring me 4 bread").orElseThrow().goals());
        assertEquals(4, parser.parseOrder("request 64 torch, 8 bread into home").orElseThrow().goals().size());
        assertEquals(new Goal.GoTo("home"), parser.parse("go home").orElseThrow());
        assertTrue(parser.parse("farm").isEmpty()); // vague: needs item + amount
        assertEquals(new Goal.Job("collect", 8), parser.parse("collect drops").orElseThrow());
        assertEquals(new Goal.Obtain("minecraft:oak_log", 1), parser.parse("collect oak log").orElseThrow());
        assertTrue(parser.parseOrder("get 8 torches then dance").isEmpty());
        assertEquals(new Goal.DragonFight(), parser.parse("fight the ender dragon").orElseThrow());
        assertEquals(new Goal.RespawnDragon(), parser.parse("respawn the dragon").orElseThrow());
        assertEquals(List.of(new Goal.DragonFight(), new Goal.RespawnDragon(), new Goal.DragonFight()),
                parser.parseOrder("fight the dragon then respawn the dragon then fight the dragon").orElseThrow().goals());

        assertEquals(Manage.Verb.WHY, Manage.parse("why?").orElseThrow().verb());
        assertEquals(new Manage(Manage.Verb.MARK, "home", "", 0), Manage.parse("mark home").orElseThrow());
        assertTrue(Manage.parse("order chop trees 12 at farm").isEmpty()); // production order: quantified get instead
        assertEquals(new Manage(Manage.Verb.ORDER_SET, "priority", "-2", 3), Manage.parse("order 3 priority -2").orElseThrow());
        assertEquals(new Manage(Manage.Verb.KEEP, "torches", "", 64), Manage.parse("keep 64 torches").orElseThrow());
        assertEquals(Manage.Verb.CHEST, Manage.parse("chest deposit").orElseThrow().verb());
        assertTrue(Manage.parse("hello there").isEmpty());
    }
}
