package dev.playertwo.core.brain;

import com.google.gson.*;
import dev.playertwo.core.category.Composition;
import dev.playertwo.core.plan.*;
import dev.playertwo.core.event.EventQueue;
import dev.playertwo.core.event.FactEvent;
import dev.playertwo.core.event.StateDecider;
import dev.playertwo.core.report.EventRing;
import dev.playertwo.core.survival.Instinct;
import dev.playertwo.core.work.Order;
import dev.playertwo.core.work.Schedule;
import java.util.*;

/**
 * Shared brain: holds the current goal and the ones queued behind it, plans them, and drives the {@link Body} one
 * step per tick. Platform layers call {@link #tick()} every game tick and {@link #setGoal} from chat/commands.
 * Survival instincts come first each tick and leave the goal untouched, so work resumes where it was.
 * <p>
 * When following and the owner has been still for a while, the companion does idle chores from
 * {@link Preferences#idleWants} (by default: punch trees until it holds a stack of logs). Any
 * explicit command immediately replaces the chore.
 */
public final class Companion {
    /** Owner stationary this long (ticks) before the companion starts idle work. */
    public static final int IDLE_AFTER_TICKS = 100;
    public static final int MAX_QUEUE = 16;
    /** A job with nothing to do for this long is over; a work order with nothing to do is set aside for a while. */
    private static final int NOTHING_TICKS = 200, ORDER_NOTHING_TICKS = 40, ORDER_SHIFT_TICKS = 1200, ORDER_REST_TICKS = 200;

    private final Body body;
    private final Planner planner;
    private final Preferences prefs;
    /** Adapter declarations (interaction prerequisites); empty where none was handed in. */
    private final dev.playertwo.core.adapter.AdapterRegistry adapters;
    private Goal goal = new Goal.Follow();
    private Goal resume = new Goal.Follow(); // what Unload hands back to
    private final Deque<Goal> queue = new ArrayDeque<>();
    private boolean idleDriven;
    private boolean hungerChore;
    private boolean needFoodInterrupt;
    private final Map<FactEvent.Kind, String> lastLoggedEventDecision = new EnumMap<>(FactEvent.Kind.class);
    /** The idle want the current chore is stocking, so a mixed-species total reaching its stock ends the chore. */
    private Preferences.IdleWant idleWant;
    private Preferences.IdleWant pendingIdleWant;
    private boolean quickCraft; // a tool made from what's already held: no waiting for the owner to stand still
    private int quickTick;
    private Deque<Step> steps = new ArrayDeque<>();
    private boolean planned;
    private int failures;
    private int failureLimit = 20;
    /** Gather sources ("item|kind|sourceId") that failed for the current goal; replans route around them. */
    /** Mana resupply rounds for the current explicit order chain (bounded, see tickObtain). */
    private int manaResupplies;
    /** Gather sources ("item|sourceId") that failed for the current goal; replans route around them. */
    private final Set<String> failedSources = new HashSet<>();
    /** Times the excluded-source list has been cleared and the plan retried for this goal. */
    private int planRetries;
    private int searchRetries;
    private int lastRetryHave;
    private String lastRetryChunk = "";
    private String hungerEmptyKey = "";
    /** Exclusions clear only on recorded state change, never on rest alone. */
    private final dev.playertwo.core.plan.ExclusionGate exclusionGate = new dev.playertwo.core.plan.ExclusionGate();
    /** Waiting on an explicit body.escaping() true -> false transition before retrying or replanning. */
    private boolean waitingForEscape;
    /** Remaining block count when the active Step.Build started or last made progress. */
    private int stepBuildRemaining = -1;
    /** Machine setups already built for the current explicit order chain, so a station that still
     *  does not register as standing is not rebuilt forever. Cleared by the next explicit order. */
    private final Set<String> autoBuilt = new HashSet<>();
    private int idleJobTicks;
    /** Ordered Obtain that exhausted its routes: when (in {@link #clock}) to replan it from scratch. */
    private long retryAt;
    private Step lastStep;
    /** Plan-stability audit: inventory of the step's item when the step started,
     *  so a gather's actual yield vs planned count is in the step outcome. */
    private int stepStartHave;
    /** Why the current plan was discarded, carried into the next plan-chosen decision so a
     *  plan change can be classified outside/chance/self-induced from the record alone:
     *  executing a step must not alter the remaining plan without a recorded trigger. */
    private String pendingReplan = "";
    /** Idle chores that just failed, and when (in {@link #clock}) to try them again. */
    private final Map<String, Long> givenUp = new HashMap<>();
    private long clock;
    private Settings settings = new Settings();
    /** What the owner has asked for and not yet had taken away: idle chores don't spend it. */
    private final Map<String, Integer> kept = new HashMap<>();
    private Instinct.Reflex reflex = Instinct.Reflex.NONE;
    // Event overlay (docs/event-overlay-spec.md): owners emit facts, State
    // (this brain) classifies each one ignore/queue/interrupt/replan once
    // per tick, physical execution emits outcome facts back. Instinct is
    // the survival subscriber; the EventRing is the bus log.
    private final EventRing eventBus = new EventRing(300);
    private final EventQueue events = new EventQueue(eventBus);
    private final Instinct.Subscriber instinct = new Instinct.Subscriber();
    private List<StateDecider.Decision> lastDecisions = List.of();
    private boolean wasNight, wasFull;
    private final Set<String> wasWornOut = new HashSet<>();
    private String lastStepFailureFingerprint = "";
    private boolean followPaused;

    /** A topology owner emits a fact; State classifies it at the next tick drain. */
    public void publish(FactEvent fact) { events.publish(fact); }
    /** The bus log: fact -> decision -> intent -> outcome, repeats collapsed. */
    public List<String> eventLog(int n) { return eventBus.meaningfulTail(n); }
    /** State's classifications from the most recent tick drain. */
    public List<StateDecider.Decision> lastEventDecisions() { return lastDecisions; }
    public boolean followPaused() { return followPaused; }
    private String lastProblem = "";
    private int lastProblemAt = -10000;
    private static final int PROBLEM_TTL = 20 * 120; // 2 min before an old failure stops showing in status/why

    // duty
    private Schedule schedule = Schedule.ALWAYS;
    private Order order;
    private int orderTicks, orderNothing, ticks;
    private final Map<Integer, Long> orderWorked = new HashMap<>(), orderResting = new HashMap<>();

    /** Told how each thing that was asked for ended: "done", "failed" or "cancelled". Idle chores aren't. */
    public interface Watcher { void ended(Goal goal, String result, String problem, int step, int steps, int seconds); }
    private Watcher watcher = (goal, result, problem, step, steps, seconds) -> {};
    private boolean told;
    private int startedAt;

    public void watch(Watcher w) { watcher = w; }

    private int idleHoldUntil;
    private void ended(String result, String problem) {
        if (result.equals("done"))
            publish(FactEvent.of(FactEvent.Kind.GOAL_DONE, String.valueOf(goal), "goal done", ticks));
        // A failed order is not instantly buried under idle chores: the owner (and any
        // failure dump) gets a minute where the companion is visibly done, not wandering.
        if (result.equals("failed") && !idleDriven) idleHoldUntil = ticks + 1200;
        if (told || idleDriven || !(goal.finite() || goal instanceof Goal.GoTo || goal instanceof Goal.Farm) || goal instanceof Goal.Scan) return;
        told = true;
        int total = goal instanceof Goal.Obtain && planned ? planSize : 0;
        watcher.ended(goal, result, problem, total == 0 ? 0 : Math.min(total, total - steps.size() + 1), total, (ticks - startedAt) / 20);
    }

    public Companion(Body body, Planner planner) { this(body, planner, new Preferences()); }

    public Companion(Body body, Planner planner, Preferences prefs) {
        this(body, planner, prefs, new dev.playertwo.core.adapter.AdapterRegistry());
    }

    public Companion(Body body, Planner planner, Preferences prefs,
                     dev.playertwo.core.adapter.AdapterRegistry adapters) {
        this.body = body; this.planner = planner; this.prefs = prefs; this.adapters = adapters;
        body.keep(Collections.unmodifiableMap(kept));
        events.subscribe(instinct);
    }

    public void settings(Settings s) { this.settings = s; }

    public Goal goal() { return goal; }
    public boolean idleDriven() { return idleDriven; }
    /** What is left of the current plan; the first step is the one being worked on. */
    public List<Step> plan() { return List.copyOf(steps); }
    /** How many steps that plan had to begin with. */
    public int planSize() { return planSize; }
    private int planSize;
    public List<Goal> queued() { return List.copyOf(queue); }
    public Instinct.Reflex reflex() { return reflex; }
    /** Why the last thing that went wrong did, or empty. */
    public String problem() { return !lastProblem.isEmpty() && ticks - lastProblemAt < PROBLEM_TTL ? lastProblem : ""; }
    private void recordProblem(String p) {
        if (!p.equals(lastProblem)) body.decision("problem", String.valueOf(goal), p);
        lastProblem = p; lastProblemAt = ticks;
    }
    private void clearProblem() { lastProblem = ""; }
    public Schedule schedule() { return schedule; }
    public void schedule(Schedule s) { schedule = s; }
    public Optional<Order> order() { return Optional.ofNullable(order); }
    /** Working at something finite, ordered or idle-driven: its chunks must stay loaded or it freezes mid-job
     *  once it wanders beyond the loaded area (found by the real-world playthrough). Going to a marked
     *  place counts too: through a portal it arrives where no player may be keeping chunks loaded. */
    public boolean busy() { return goal.finite() || goal instanceof Goal.Farm || goal instanceof Goal.Duty || goal instanceof Goal.GoTo; }

    /** Explicit command: replaces whatever the companion was doing, including idle chores and anything queued. */
    public void setGoal(Goal g) {
        publish(FactEvent.of(FactEvent.Kind.ORDER_REPLACED, String.valueOf(g), "explicit order", ticks));
        if (!(g instanceof Goal.Follow || g instanceof Goal.Stay)) clearProblem();
        if (!(g instanceof Goal.Unload)) ended("cancelled", "");
        queue.clear(); autoBuilt.clear(); manaResupplies = 0;
        if (g instanceof Goal.Unload) { start(g, false); return; }
        resume = new Goal.Follow(); start(g, false);
    }

    /** Do this after what's already been asked. Starts at once if there is nothing finite to wait for. */
    public boolean enqueue(Goal g) {
        autoBuilt.clear(); manaResupplies = 0;
        if (idleDriven || !goal.finite() && queue.isEmpty()) {
            if (!(g instanceof Goal.Follow || g instanceof Goal.Stay)) clearProblem();
            start(g, false); return true;
        }
        if (queue.size() >= MAX_QUEUE) return false;
        publish(FactEvent.of(FactEvent.Kind.ORDER_QUEUED, String.valueOf(g), "queued order", ticks));
        queue.add(g);
        return true;
    }

    /** Give up the current job and move on to the next. */
    public void skip() {
        publish(FactEvent.of(FactEvent.Kind.ORDER_CANCELLED, String.valueOf(goal), "current goal cancelled", ticks));
        ended("cancelled", ""); next();
    }

    /** Drop one queued goal by position (GUI queue Cancel). False if there is no such entry. */
    public boolean cancelQueued(int index) {
        if (index < 0 || index >= queue.size()) return false;
        var it = queue.iterator();
        for (int i = 0; i <= index; i++) { Goal q = it.next(); if (i == index) {
            publish(FactEvent.of(FactEvent.Kind.ORDER_CANCELLED, String.valueOf(q), "queued goal cancelled", ticks));
            it.remove();
        } }
        return true;
    }

    private void next() {
        Goal g = queue.poll();
        start(g != null ? g : new Goal.Follow(), false);
    }

    private void start(Goal g, boolean idle) {
        start(g, idle, idle && hungerChore);
    }

    private void start(Goal g, boolean idle, boolean hunger) {
        if (g instanceof Goal.Unload && !(goal instanceof Goal.Unload)) resume = idleDriven ? new Goal.Follow() : goal;
        body.debug("goal " + g + (idle ? " (idle chore)" : ""));
        body.decision(idle ? "idle-enter" : "goal-start", String.valueOf(g),
                "from " + goal + (idleDriven ? " (idle chore)" : "") + (idle ? "; " + idleGateReason() : "; ordered/queued goal")
                        + "; categories=" + Composition.of(g).stream()
                                .map(stage -> stage.category().label() + ": " + stage.what())
                                .collect(java.util.stream.Collectors.joining(" -> ")));
        goal = g; idleDriven = idle; hungerChore = hunger; quickCraft = false; steps = new ArrayDeque<>(); planned = false; lastPlanKey = ""; lastPlanFailed = false; failures = 0; prospectRelocates = 0; failedSources.clear(); planRetries = 0; searchRetries = 0; lastRetryHave = 0; lastRetryChunk = ""; hungerEmptyKey = ""; exclusionGate.reset(); waitingForEscape = false; stepBuildRemaining = -1; lastStepProblem = ""; lastStepProblemItem = "";
        prereqIndex = 0; prereqDone = false; locatorTried = false; locatorLogged = false; sleepPhase = 0; sleepBed = ""; levelBlockerTried = 0; gainingLevels = false; obtainingLevels = 0; enchantAttempts = 0; rerollPhase = 0;
        // A retargeted chore keeps its want; an explicit order has none, so tag stock never ends it early.
        if (!idle) idleWant = null;
        else if (pendingIdleWant != null) { idleWant = pendingIdleWant; pendingIdleWant = null; }
        // Wander bound anchors to the ordered goal, not each gather job or idle chore:
        // re-anchoring per job let excluded-source and idle-chore chains walk 96 blocks
        // at a time into unloaded chunks (diamond segment run 50650680575).
        // A hunger interrupt hunts/gathers food right where the companion stands.
        if (idle && !hungerChore) body.anchorIdle(); else body.anchorGoal();
        idleJobTicks = 0; retryAt = 0; order = null; orderTicks = 0; orderNothing = 0;
        told = false; startedAt = ticks;
    }

    /** Idle gate inputs, recorded on idle-enter: no active/queued/resume goal,
     *  autonomy allows, owner idle, post-failure hold passed. */
    private boolean idleGateOpen() {
        return goal instanceof Goal.Follow && queue.isEmpty() && !resume.finite()
                && settings.autonomy != Settings.Autonomy.COMMANDED_ONLY
                && ticks >= idleHoldUntil;
    }
    private String idleGateReason() {
        return "idle gate: goal=" + goal + " queue=" + queue.size() + " resume=" + resume
                + " autonomy=" + settings.autonomy + " ownerIdleTicks=" + body.ownerIdleTicks()
                + " holdUntil=" + idleHoldUntil + " ticks=" + ticks;
    }

    public void tick() {
        ticks++;
        clock++;
        boolean sleepQueued = drainEvents();
        if (survive()) return;
        if (sleepQueued && goal instanceof Goal.Follow && queue.isEmpty()) {
            start(new Goal.Sleep(), false); return;
        }
        if (needFoodInterrupt && !hungerChore
                && !(goal instanceof Goal.Follow || goal instanceof Goal.Stay
                        || goal instanceof Goal.Build || goal instanceof Goal.DragonFight
                        || goal instanceof Goal.Retrieve || goal instanceof Goal.Unload
                        || goal instanceof Goal.Sleep)) {
            var food = pickHungerChore(true);
            if (food.isPresent()) {
                boolean wasIdle = idleDriven;
                if (!wasIdle) queue.addFirst(goal);
                start(food.get(), wasIdle, true);
                return;
            }
        }
        if (baseTrip()) return;
        // Java 17 target (1.20.1): no pattern-matching switch.
        if (goal instanceof Goal.Follow) {
            if (!queue.isEmpty()) { next(); return; }
            // No order queued and stranded underground (seed 42: a food order collapsed
            // below ground, then Follow stood at y=47): head for the surface instead of
            // following/idling in the cave. The body refuses when the owner is nearby
            // underground too, so this never abandons an owner who is down there.
            if (body.escapeIfUnderground()) return;
            if (!followPaused) body.execute(new Primitive.Navigate("owner", "follow"));
            // Own hunger is survival, not an idle chore: hungry with nothing
            // consumable carried, the planner obtains quantified food without
            // waiting for the owner to idle (while avoiding blind unseen
            // expeditions unless starving).
            if (body.hungerNeed() > 0) {
                var food = pickHungerChore(needFoodInterrupt);
                if (food.isPresent()) { start(food.get(), true, true); return; }
            }
            // One idle gate for every idle entry (free tool, tidy, deposit, chore):
            // idle reuses task behaviours only when there is no active goal, order
            // or queued work. Segment 51331149527: idle chores consumed the
            // foundation cap after shelter finished without chest; freeTool also
            // bypassed owner-idle/hold checks entirely.
            if (!idleGateOpen()) return;
            // Free-tool quick craft is not a chore: it may run while following
            // (no active goal/order, gate above), without waiting for owner idle.
            Optional<Goal> tool = quickTick++ % 20 == 0 ? freeTool() : Optional.empty();
            if (tool.isPresent()) { start(tool.get(), true); quickCraft = true; }
            else if (body.ownerIdleTicks() >= IDLE_AFTER_TICKS) {
                if (body.unfinished() && body.tidyUp() == Status.RUNNING) return;
                if (body.autoDeposit(true) == Status.RUNNING) return;
                pickIdleChore().ifPresent(g -> start(g, true));
            }
        }
        else if (goal instanceof Goal.Unload) {
            Status st = body.execute(new Primitive.Transfer("inventory", "storage", "surplus", 0));
            if (st == Status.RUNNING) return;
            if (st == Status.SUCCESS) { kept.clear(); clearProblem(); body.say("Unloaded."); ended("done", ""); }
            else { trouble("I couldn't unload", "no container nearby, or it's full"); ended("failed", lastProblem); }
            if (queue.isEmpty() || !(resume instanceof Goal.Follow)) start(resume, false); else next();
        }
        else if (goal instanceof Goal.Stay) body.execute(new Primitive.Navigate("here", "stay"));
        else if (goal instanceof Goal.Come) {
            Status st = body.execute(new Primitive.Navigate("owner", "come"));
            if (st == Status.SUCCESS) { clearProblem(); ended("done", ""); start(new Goal.Stay(), false); }
            else if (st == Status.FAILED) { trouble("I couldn't come to you", ""); ended("failed", lastProblem); next(); }
        }
        else if (goal instanceof Goal.Sleep) tickSleep();
        else if (goal instanceof Goal.Refuel) once(body.execute(new Primitive.Transfer("inventory", "fuel burner", "fuel", 0)), "Refuelled.", "I couldn't refuel", "nothing here to refuel, or I've no fuel for it");
        else if (goal instanceof Goal.Sacrifice s) once(body.execute(new Primitive.InteractWithBlock("blood altar", "sacrificial dagger", String.valueOf(s.lp()))), "", "I couldn't fill the blood altar", "");
        else if (goal instanceof Goal.ChargeOrb s) once(body.execute(new Primitive.InteractWithBlock("blood altar", "blood orb", String.valueOf(s.lp()))), "", "I couldn't charge the blood orb", "");
        else if (goal instanceof Goal.Smeltery s) once(body.execute(s.empty() ? new Primitive.InteractWithBlock("smeltery faucet", "", "empty") : new Primitive.Observe("smeltery controller")), "Done.", s.empty() ? "I couldn't empty the smeltery" : "I couldn't check the smeltery", "");
        else if (goal instanceof Goal.Flatten) once(body.execute(new Primitive.Dig("above mark", "", 0)), "Flattened.", "I couldn't flatten all of it", "");
        else if (goal instanceof Goal.Deliver d) once(body.execute(new Primitive.Transfer("inventory", d.to(), d.item(), d.count())), "Delivered.", "I couldn't deliver " + d.item(), "");
        else if (goal instanceof Goal.GoTo g) {
            Status st = body.execute(new Primitive.Navigate(g.place()));
            if (st == Status.SUCCESS) { clearProblem(); ended("done", ""); start(new Goal.Stay(), false); }
            else if (st == Status.FAILED) {
            lastPlanFailed = true; trouble("I couldn't get to " + g.place(), ""); ended("failed", lastProblem); next(); }
        }
        else if (goal instanceof Goal.Scan) once(body.execute(new Primitive.Observe("containers")), "I've had a look in the containers.", "I found no containers", "");
        else if (goal instanceof Goal.DragonFight) once(body.execute(new Primitive.Attack("ender dragon", "", 0)), "The dragon is down.", "I couldn't finish the dragon fight", "");
        else if (goal instanceof Goal.RespawnDragon) once(body.execute(new Primitive.Place("minecraft:end_crystal", 4)), "The dragon is back.", "I couldn't respawn the dragon", "");
        else if (goal instanceof Goal.Enchant e) tickEnchant(e);
        else if (goal instanceof Goal.Anvil a) tickInteract("anvil", a.item(), a.combine() ? 2 : 1,
                () -> body.execute(new Primitive.InteractWithBlock("minecraft:anvil", a.item(), a.combine() ? "combine" : "repair")),
                a.combine() ? "I couldn't combine those" : "I couldn't repair that", problem -> false);
        else if (goal instanceof Goal.Grindstone g) tickInteract("grindstone", g.item(), 1,
                () -> body.execute(new Primitive.InteractWithBlock("minecraft:grindstone", g.item())),
                "I couldn't grind that down", problem -> false);
        else if (goal instanceof Goal.EncodePattern e) tickEncode(e);
        else if (goal instanceof Goal.Explore e) tickExplore(e);
        else if (goal instanceof Goal.Farm) {
            // Legacy vague goal: producing needs an item and an amount.
            finish("Tell me how many of what to get, like 'get 5 wheat'.");
        }
        else if (goal instanceof Goal.Job j) {
            Status st = body.job(j);
            if (st != Status.FAILED) idleJobTicks = 0;
            else if (++idleJobTicks > NOTHING_TICKS) {
                String why = body.problem();
                if (why.isEmpty()) clearProblem(); else recordProblem("Stopping " + j.job() + ": " + why);
                ended(why.isEmpty() ? "done" : "failed", why);
                finish(why.isEmpty() ? "Nothing more to do for " + j.job() + "." : "Stopping " + j.job() + ": " + why + ".");
            }
        }
        else if (goal instanceof Goal.Retrieve r) {
            Status st = body.retrieve(r);
            if (st == Status.SUCCESS) { clearProblem(); body.say("Got my things back."); start(r.then(), false); }
            else if (st == Status.FAILED) {
            lastPlanFailed = true; body.say("I couldn't get my things back; carrying on."); start(r.then(), false); }
        }
        else if (goal instanceof Goal.Duty) duty();
        else if (goal instanceof Goal.Build b) tickBuild(b);
        else if (goal instanceof Goal.Obtain o) {
            // An idle chore yields as soon as the owner starts moving again.
            if (idleDriven && !quickCraft && !hungerChore && body.ownerIdleTicks() < IDLE_AFTER_TICKS / 2) {
                if (body.unfinished() && body.tidyUp() == Status.RUNNING) return; // not with a tree half down
                start(new Goal.Follow(), false); return;
            }
            if (body.autoDeposit(false) == Status.RUNNING) return;
            tickObtain(o);
        }
    }


    // Base return is a state check, like a player ending a mining run: tools
    // running out AND pack nearly full, checked periodically whatever the goal
    // is. Thresholds: wornOut = every copy of a tool at >=90% damage (<10%
    // durability left, less than the trip home plus a few more blocks at any
    // tier); freeSlots <= 2 leaves room for the goal item and one drop stack
    // before pickups start hitting the ground. Either alone is normal work
    // (planner restocks a tool; surplus toss frees a slot); both together mean
    // the run is over. Hysteresis: after a trip the state must clear (deposit
    // frees slots / fresh tool) before it can trigger again.
    private int baseTripPhase; // 0 none, 1 returning, 2 depositing
    private boolean baseTripArmed = true;
    private String lastBaseTripCheck = "";
    private boolean baseTrip() {
        if (baseTripPhase == 1) {
            Status rs = body.returnToBase("tools worn out, pack full");
            if (rs == Status.RUNNING) return true;
            baseTripPhase = rs == Status.SUCCESS ? 2 : 0;
            body.decision("base-trip", String.valueOf(goal), "arrived=" + rs + "; depositing");
            return true;
        }
        if (baseTripPhase == 2) {
            Status us = body.execute(new Primitive.Transfer("inventory", "storage", "surplus", 0));
            if (us == Status.RUNNING) return true;
            baseTripPhase = 0; planned = false;
            body.decision("base-trip-done", String.valueOf(goal),
                    "deposit=" + us + " freeSlots=" + body.freeSlots() + "; resuming, planner restocks tools");
            return true;
        }
        if (clock % 5 != 0) return false;
        boolean worn = !body.wornOut().isEmpty();
        boolean full = body.freeSlots() <= 2;
        // Debug on state change only: logging every 5 ticks while one
        // condition holds flooded the log and became the fail-fast loop
        // fingerprint, masking the real repeated action (build 51323070630).
        String check = worn || full ? "base-trip check worn=" + body.wornOut() + " freeSlots=" + body.freeSlots()
                + " away=" + body.awayFromBase() + " armed=" + baseTripArmed + " goal=" + goal : "";
        if (!check.equals(lastBaseTripCheck)) { lastBaseTripCheck = check; if (!check.isEmpty()) body.debug(check); }
        if (!worn || !full) { baseTripArmed = true; return false; }
        if (!baseTripArmed || !body.awayFromBase()) return false;
        if (goal instanceof Goal.Follow || goal instanceof Goal.Stay
                || goal instanceof Goal.DragonFight || goal instanceof Goal.Retrieve) return false;
        baseTripArmed = false;
        baseTripPhase = 1;
        body.decision("base-trip", String.valueOf(goal),
                "state check: wornOut=" + body.wornOut() + " freeSlots=" + body.freeSlots() + "; returning to base");
        body.debug("base-trip state check: wornOut=" + body.wornOut() + " freeSlots=" + body.freeSlots());
        return true;
    }

    /**
     * Publish this tick's felt/world facts, drain the queue in priority
     * order, and classify each fact. Returns true when State queued sleep
     * (idle/following with a bed at nightfall; an active goal ignores it).
     */
    private boolean drainEvents() {
        var v = body.vitals();
        boolean working = !(goal instanceof Goal.Follow || goal instanceof Goal.Stay) || idleDriven;
        instinct.observe(v, working);
        if (v.burning()) publish(FactEvent.of(FactEvent.Kind.ON_FIRE, "", "burning", ticks));
        if (v.drowning()) publish(FactEvent.of(FactEvent.Kind.DROWNING, "", "head under water", ticks));
        if (v.threat() >= 0 && v.threat() <= 12)
            publish(FactEvent.of(FactEvent.Kind.THREAT_SEEN, "threat",
                    v.threats() + " attacking" + (!v.weapon() && v.threats() >= 3 ? ", hopeless bare-handed" : ""),
                    v.health(), ticks));
        if (v.hunger() <= 0) publish(FactEvent.of(FactEvent.Kind.STARVING, "", "hunger 0", v.hunger(), ticks));
        else if (v.hunger() <= dev.playertwo.core.category.state.Hunger.HUNGRY_AT)
            publish(FactEvent.of(FactEvent.Kind.HUNGER_LOW, "", "hunger " + v.hunger(), v.hunger(), ticks));
        if (v.health() < 0.75) publish(FactEvent.of(FactEvent.Kind.HEALTH_LOW, "", "health " + v.health(), v.health(), ticks));
        if (v.harmfulEffect()) publish(FactEvent.of(FactEvent.Kind.HARMFUL_EFFECT, "", "harmful effect active", ticks));
        if (v.ownerFood() <= dev.playertwo.core.category.state.Hunger.HUNGRY_AT)
            publish(FactEvent.of(FactEvent.Kind.OWNER_HUNGRY, "", "owner food " + v.ownerFood(), ticks));
        if (v.fireNearby()) publish(FactEvent.of(FactEvent.Kind.FIRE_NEARBY, "", "fire nearby", ticks));
        if (v.dark() && v.torches()) publish(FactEvent.of(FactEvent.Kind.DARKNESS, "", "dark where it stands", ticks));
        long tod = Math.floorMod(body.dayTime(), 24000);
        boolean night = tod >= 12542 && tod < 23460;
        if (night && !wasNight) publish(FactEvent.of(FactEvent.Kind.NIGHTFALL, "", "night fell", ticks));
        wasNight = night;
        boolean full = body.freeSlots() <= 0;
        if (full && !wasFull) publish(FactEvent.of(FactEvent.Kind.INVENTORY_FULL, "", "no free slots", ticks));
        wasFull = full;
        Set<String> worn = body.wornOut();
        for (String tool : worn)
            if (wasWornOut.add(tool))
                publish(FactEvent.of(FactEvent.Kind.TOOL_LOW, tool, "every copy nearly worn out", ticks));
        wasWornOut.retainAll(worn);

        List<FactEvent> drained = events.drain();
        boolean bed = body.inventory().keySet().stream().anyMatch(i -> i.endsWith("_bed"));
        var ctx = new StateDecider.Context(
                goal.finite() || goal instanceof Goal.Farm || goal instanceof Goal.Duty || goal instanceof Goal.GoTo,
                idleDriven, goal instanceof Goal.Follow, steps.isEmpty(),
                v.food(), v.food(), body.inventory().keySet().stream().anyMatch(i -> i.endsWith("totem_of_undying")),
                v.health() < Instinct.FLEE_HEALTH, bed, false, false,
                // Fingerprint is the expensive read; only a step failure needs it.
                drained.stream().anyMatch(f -> f.kind() == FactEvent.Kind.STEP_FAILED)
                        && !body.stateFingerprint().equals(lastStepFailureFingerprint), false,
                idleGateOpen(), !followPaused);
        List<StateDecider.Decision> decisions = new ArrayList<>();
        Set<FactEvent.Kind> drainedKinds = EnumSet.noneOf(FactEvent.Kind.class);
        for (FactEvent fact : drained) drainedKinds.add(fact.kind());
        lastLoggedEventDecision.keySet().retainAll(drainedKinds);
        boolean sleepQueued = false;
        needFoodInterrupt = false;
        for (FactEvent fact : drained) {
            StateDecider.Decision d = StateDecider.decide(fact, ctx);
            decisions.add(d);
            events.decided(fact, d);
            if (d.handling() != StateDecider.Handling.IGNORE || fact.kind() == FactEvent.Kind.NIGHTFALL) {
                String msg = d.handling() + " " + d.intent() + " -- " + d.reason();
                String logKey = fact.subject() + "|" + msg;
                if (fact.kind() == FactEvent.Kind.STEP_FAILED || !logKey.equals(lastLoggedEventDecision.put(fact.kind(), logKey))) {
                    body.decision("event:" + fact.kind(), fact.subject(),
                            msg + (fact.repeats() > 1 ? " (x" + fact.repeats() + ")" : ""));
                }
            }
            if (d.intent() == StateDecider.Intent.SLEEP) sleepQueued = true;
            if (d.handling() == StateDecider.Handling.INTERRUPT && d.intent() == StateDecider.Intent.OBTAIN_FOOD)
                needFoodInterrupt = true;
            if (d.intent() == StateDecider.Intent.PAUSE_FOLLOW) followPaused = true;
            if (d.intent() == StateDecider.Intent.RESUME_FOLLOW) followPaused = false;
        }
        lastDecisions = List.copyOf(decisions);
        return sleepQueued;
    }

    /** @return true if instinct used this tick */
    private boolean survive() {
        Instinct.Reflex r = instinct.reflex();
        if (r != reflex) {
            reflex = r;
            if (r != Instinct.Reflex.NONE) { body.debug("instinct " + r); body.decision("survival-reflex", String.valueOf(goal), String.valueOf(r)); }
        }
        // Feeding the owner only fits around following them.
        if (r == Instinct.Reflex.NONE || r == Instinct.Reflex.FEED_OWNER && !(goal instanceof Goal.Follow)) return false;
        Status st = body.react(r);
        publish(FactEvent.of(FactEvent.Kind.INTENT_OUTCOME, "instinct:" + r,
                "reflex " + r + " -> " + st + "; goal and plan unchanged", ticks));
        return st == Status.RUNNING;
    }

    private void once(Status st, String done, String failed, String why) {
        if (st == Status.RUNNING) return;
        if (st == Status.SUCCESS) { clearProblem(); finish(done); }
        else { trouble(failed, why); ended("failed", lastProblem); next(); }
    }

    /**
     * Encoding needs a blank pattern in hand: gather one through the planner (craft it where the
     * materials allow) before the body walks to a provider, exactly as a build gathers its blocks.
     * Where a provider already holds a pattern for the item the body reports that and the
     * gathered blank stays carried for the next pattern.
     */
    private void tickEncode(Goal.EncodePattern e) {
        if (body.inventory().getOrDefault("ae2:blank_pattern", 0) == 0) {
            switch (executePlan("ae2:blank_pattern", 1)) {
                case DONE -> planned = false;
                case FAILED -> {
                    planned = false;
                    // No blank to be had here: the body may still find the pattern already fitted.
                    once(body.execute(new Primitive.InteractWithBlock("pattern provider", "ae2:blank_pattern", e.item())), "", "I couldn't encode a pattern for " + e.item(),
                            "no blank pattern carried and none I can make here");
                }
                case RUNNING -> {}
            }
            return;
        }
        planned = false;
        once(body.execute(new Primitive.InteractWithBlock("pattern provider", "ae2:blank_pattern", e.item())), "", "I couldn't encode a pattern for " + e.item(), "");
    }

    private boolean locatorTried;
    private boolean locatorLogged;
    /** Explore composition: obtain a declared locator (compass) via planner first where
     *  the body says one is obtainable, then Finding (compass route or biome/xyz fallback). */
    private void tickExplore(Goal.Explore e) {
        if (!locatorTried) {
            String need = body.locatorNeed(e.kind());
            if (need != null) {
                if (!locatorLogged) { locatorLogged = true;
                    body.decision("find-locator", e.kind(), "obtaining " + need + " before searching"); }
                switch (executePlan(need, 1)) {
                    case DONE -> { planned = false; locatorTried = true; }
                    case FAILED -> { planned = false; locatorTried = true;
                        body.decision("find-locator", e.kind(), "could not obtain " + need + "; biome/xyz fallback"); }
                    case RUNNING -> { return; }
                }
            } else locatorTried = true;
        }
        once(body.execute(new Primitive.Navigate(e.kind() + ":" + e.distance(), "explore")),
                e.kind().equals("stronghold") ? "Found where the stronghold should be." : e.kind().equals("fortress") ? "Found a fortress."
                        : e.kind().equals("nether") ? "I'm in the nether." : e.kind().equals("overworld") ? "I'm back in the overworld."
                        : e.kind().equals("end") ? "I'm in the end."
                        : e.kind().startsWith("biome:") ? "Found " + e.kind().substring(6) + "."
                        : e.kind().startsWith("structure:") ? "Found " + e.kind().substring(10) + "."
                        : "Explored " + e.kind() + ".",
                "I couldn't finish exploring", "");
    }

    private int prereqIndex;
    private boolean prereqDone;
    private int levelBlockerTried;
    private boolean gainingLevels;
    private int obtainingLevels; // experience items still to obtain, 0 = not obtaining

    /**
     * An interaction's prerequisites come first, obtained through the planner storage-first
     * like a build's materials: the named item itself, the station (any declared alternative
     * standing nearby or carried counts; otherwise the first alternative is obtained), and
     * the declared consumables (lapis, blaze powder). Prerequisites are adapter data
     * (AdapterRegistry.Interaction), not per-goal tables in the brain. What cannot be
     * obtained here still goes to the body, which fails naming the missing prerequisite.
     * Prerequisites only the body can derive (anvil repair material) arrive through
     * {@link Body#interactionNeeds}; a level blocker is obtained the same way, as
     * experience items the body then uses, with one retry of the interaction.
     */
    private void tickInteract(String name, String item, int itemCount,
                              java.util.function.Supplier<Status> act, String failed,
                              java.util.function.Predicate<String> onFailure) {
        var declared = adapters.interaction(name);
        if (!prereqDone) {
            // Each need: alternatives (any one satisfies), count of the chosen one.
            List<Map.Entry<List<String>, Integer>> needs = new ArrayList<>();
            if (item != null && !item.isEmpty()) needs.add(Map.entry(List.of(item), itemCount));
            if (declared != null && !declared.station().isEmpty())
                needs.add(Map.entry(declared.station(), 1));
            if (declared != null)
                declared.consumes().forEach((id, n) -> needs.add(Map.entry(List.of(id), n)));
            for (Body.Need dyn : body.interactionNeeds(name, item))
                if (!dyn.alternatives().isEmpty()) needs.add(Map.entry(dyn.alternatives(), dyn.count()));
            while (prereqIndex < needs.size()) {
                var need = needs.get(prereqIndex);
                boolean stationNeed = declared != null && need.getKey().equals(declared.station());
                boolean satisfied = need.getKey().stream().anyMatch(id ->
                        body.inventory().getOrDefault(id, 0) >= need.getValue()
                                || stationNeed && body.nearbyStations().contains(id));
                if (satisfied) { prereqIndex++; continue; }
                body.decision("interact-prerequisite", name,
                        "obtaining " + need.getValue() + "x " + need.getKey() + " before " + name);
                String chosen = need.getKey().stream().max(java.util.Comparator.comparingInt(id ->
                        body.inventory().getOrDefault(id, 0) + body.stored().getOrDefault(id, 0)))
                        .orElse(need.getKey().get(0));
                switch (executePlan(chosen, need.getValue())) {
                    case DONE -> { planned = false; prereqIndex++; }
                    case FAILED -> { planned = false; prereqDone = true; }
                    case RUNNING -> { return; }
                }
                if (prereqDone) break;
            }
            if (prereqIndex >= needs.size()) prereqDone = true;
        }
        if (obtainingLevels > 0) {
            switch (executePlan(body.experienceItem(), obtainingLevels)) {
                case DONE -> { planned = false; obtainingLevels = 0; gainingLevels = true; }
                case FAILED -> { planned = false; obtainingLevels = 0; once(Status.FAILED, "", failed, ""); }
                case RUNNING -> {}
            }
            return;
        }
        if (gainingLevels) {
            switch (body.gainLevels(body.levelBlocker())) {
                case RUNNING -> { return; }
                case SUCCESS -> gainingLevels = false;
                case FAILED -> { gainingLevels = false; once(Status.FAILED, "", failed, ""); return; }
            }
        }
        Status st = act.get();
        if (st == Status.FAILED && body.levelBlocker() > Math.max(body.experienceLevel(), levelBlockerTried)
                && body.experienceItem() != null) {
            levelBlockerTried = body.levelBlocker();
            long points = dev.playertwo.core.progress.Experience.pointsForLevel(body.levelBlocker())
                    - dev.playertwo.core.progress.Experience.pointsForLevel(body.experienceLevel());
            int bottles = (int) Math.max(1, points / 7 + 2);
            body.decision("interact-prerequisite", name,
                    "obtaining " + bottles + "x " + body.experienceItem() + " for level "
                            + body.levelBlocker() + " before retrying " + name);
            obtainingLevels = body.inventory().getOrDefault(body.experienceItem(), 0) + bottles;
            return;
        }
        // A chance outcome the composition can reroll is not a terminal
        // failure: the handler records the reason and the state change.
        if (st == Status.FAILED && onFailure.test(body.problem())) return;
        once(st, "", failed, "");
    }

    // Enchanted-item composition state (docs/architecture-spec.md):
    // enchanting is interact-with-block; a desired enchantment the table is
    // not showing rerolls the offers by enchanting a book, and an item
    // already enchanted the wrong way is ground clean and retried. Bounded
    // attempts, each with its reason recorded; prerequisites (item, lapis,
    // table, book) are obtained through the planner storage-first.
    private int enchantAttempts;
    private int rerollPhase; // 0 main, 1 obtain book, 2 interact table with book, 3 grind clean
    private static final int MAX_ENCHANT_ATTEMPTS = 3;

    private void tickEnchant(Goal.Enchant e) {
        if (rerollPhase == 1) {
            switch (executePlan("minecraft:book", 1)) {
                case DONE -> { planned = false; rerollPhase = 2; }
                case FAILED -> { planned = false; rerollPhase = 0;
                        once(Status.FAILED, "", "I couldn't enchant that", "no book to reroll the table's offers with"); }
                case RUNNING -> {}
            }
            return;
        }
        if (rerollPhase == 2) {
            Status st = body.execute(new Primitive.InteractWithBlock("minecraft:enchanting_table", "minecraft:book"));
            if (st == Status.RUNNING) return;
            rerollPhase = 0;
            if (st == Status.FAILED) { once(st, "", "I couldn't enchant that", ""); return; }
            body.decision("enchant-reroll", e.item(),
                    "offers rerolled with a book; retrying for " + e.enchantment()
                            + " (attempt " + enchantAttempts + "/" + MAX_ENCHANT_ATTEMPTS + ")");
            prereqIndex = 0; prereqDone = false; sleepPhase = 0; sleepBed = ""; planned = false;
            return;
        }
        if (rerollPhase == 3) {
            Status st = body.execute(new Primitive.InteractWithBlock("minecraft:grindstone", e.item()));
            if (st == Status.RUNNING) return;
            rerollPhase = 0;
            if (st == Status.FAILED) { once(st, "", "I couldn't enchant that", ""); return; }
            body.decision("enchant-reroll", e.item(),
                    "ground clean; retrying for " + e.enchantment()
                            + " (attempt " + enchantAttempts + "/" + MAX_ENCHANT_ATTEMPTS + ")");
            prereqIndex = 0; prereqDone = false; sleepPhase = 0; sleepBed = ""; planned = false;
            return;
        }
        tickInteract("enchant", e.item(), 1,
                () -> body.execute(new Primitive.InteractWithBlock("minecraft:enchanting_table", e.item(), e.enchantment())),
                "I couldn't enchant that",
                problem -> {
                    if (e.enchantment() == null || e.enchantment().isEmpty()
                            || enchantAttempts >= MAX_ENCHANT_ATTEMPTS) return false;
                    if (problem.contains("isn't showing")) {
                        enchantAttempts++; rerollPhase = 1;
                        body.decision("enchant-reroll", e.item(),
                                problem + "; rerolling offers with a book (attempt "
                                        + enchantAttempts + "/" + MAX_ENCHANT_ATTEMPTS + ")");
                        return true;
                    }
                    if (problem.contains("already enchanted")) {
                        enchantAttempts++; rerollPhase = 3;
                        body.decision("enchant-reroll", e.item(),
                                problem + "; grinding clean and retrying (attempt "
                                        + enchantAttempts + "/" + MAX_ENCHANT_ATTEMPTS + ")");
                        return true;
                    }
                    return false;
                });
    }

    // Sleep goal composition (no bed executor): interact with a standing bed;
    // none standing -> obtain any bed through the planner (storage first, then
    // craft/gather), place it through general Placing, then interact. Daytime
    // refuses once with the reason, before obtaining anything (no churn).
    private int sleepPhase; // 0 standing, 1 obtain, 2 place, 3 interact
    private String sleepBed = "";
    private void tickSleep() {
        if (sleepPhase == 0) {
            Status st = body.execute(new Primitive.InteractWithBlock("minecraft:white_bed", ""));
            if (st != Status.FAILED) { once(st, "Slept.", "I couldn't sleep", ""); return; }
            if (!body.problem().contains("no bed standing")) { once(st, "Slept.", "I couldn't sleep", ""); return; }
            long tod = Math.floorMod(body.dayTime(), 24000);
            if (!(tod >= 12542 && tod < 23460)) {
                body.decision("sleep-refused", "day", "no bed standing and it is day: cannot sleep until night; obtaining nothing");
                // Record this reason directly: once()/trouble() prefers the body's
                // last problem ("no bed standing"), which would bury the day reason.
                recordProblem("I couldn't sleep: it is day: cannot sleep until night, and no bed is standing");
                body.say(lastProblem + ".");
                ended("failed", lastProblem); next();
                return;
            }
            sleepPhase = 1;
            body.decision("sleep-compose", "bed", "no bed standing at night: obtain through planner, place, then interact");
        }
        if (sleepPhase == 1) {
            String carried = body.inventory().keySet().stream().filter(i -> i.endsWith("_bed")).findFirst().orElse("");
            if (!carried.isEmpty()) { sleepBed = carried; sleepPhase = 2; }
            else {
                if (sleepBed.isEmpty())
                    sleepBed = body.stored().entrySet().stream().filter(e -> e.getKey().endsWith("_bed") && e.getValue() > 0)
                            .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("minecraft:white_bed");
                switch (executePlan(sleepBed, 1)) {
                    case DONE -> { planned = false; sleepPhase = 2; }
                    case FAILED -> { planned = false; once(Status.FAILED, "", "I couldn't sleep", planProblem); return; }
                    case RUNNING -> { return; }
                }
            }
        }
        if (sleepPhase == 2) {
            Status st = body.execute(new Primitive.Place(sleepBed, 1));
            if (st == Status.RUNNING) return;
            if (st == Status.FAILED) { once(st, "", "I couldn't sleep", ""); return; }
            body.decision("sleep-compose", sleepBed, "bed placed through Placing; interacting to sleep, respawn set by interaction");
            sleepPhase = 3;
        }
        once(body.execute(new Primitive.InteractWithBlock(sleepBed, "")), "Slept.", "I couldn't sleep", "");
    }

    /** Say what went wrong and why, preferring what the body actually saw. */
    private void trouble(String what, String fallback) {
        String why = body.problem();
        if (why.isEmpty()) why = fallback;
        recordProblem(why.isEmpty() ? what : what + ": " + why);
        body.say(lastProblem + ".");
    }

    private void duty() {
        Schedule.Shift shift = schedule.at(body.dayTime());
        if (shift != Schedule.Shift.WORK) { order = null; body.offShift(shift == Schedule.Shift.SLEEP); return; }
        orderResting.values().removeIf(until -> until <= ticks);
        if (order == null || ++orderTicks > ORDER_SHIFT_TICKS) {
            if (ticks % 10 != 0 && order == null) return;
            order = body.nextOrder(orderWorked, orderResting.keySet()).orElse(null);
            orderTicks = 0; orderNothing = 0;
            if (order == null) { body.offShift(false); return; }
            body.debug("work order " + order.describe());
        }
        Status st = body.work(order);
        orderWorked.put(order.id(), (long) ticks);
        if (st != Status.FAILED) orderNothing = 0;
        else if (++orderNothing > ORDER_NOTHING_TICKS) {
            if (!body.problem().isEmpty()) recordProblem("Order #" + order.id() + ": " + body.problem());
            orderResting.put(order.id(), (long) ticks + ORDER_REST_TICKS);
            order = null;
        }
    }

    /** The inventory as an idle chore may plan with it: less what's being kept for the owner (except the thing it is after). */
    private Map<String, Integer> spendable(String target) {
        Map<String, Integer> inv = new HashMap<>(body.inventory());
        kept.entrySet().removeIf(e -> { e.setValue(Math.min(e.getValue(), inv.getOrDefault(e.getKey(), 0))); return e.getValue() <= 0; });
        kept.forEach((item, n) -> { if (!item.equals(target)) inv.merge(item, -n, Integer::sum); });
        inv.values().removeIf(n -> n <= 0);
        return inv;
    }

    private Map<String, Integer> spendableAny(List<String> targets) {
        Map<String, Integer> inv = new HashMap<>(body.inventory());
        kept.entrySet().removeIf(e -> { e.setValue(Math.min(e.getValue(), inv.getOrDefault(e.getKey(), 0))); return e.getValue() <= 0; });
        kept.forEach((item, n) -> { if (!targets.contains(item)) inv.merge(item, -n, Integer::sum); });
        inv.values().removeIf(n -> n <= 0);
        return inv;
    }

    /** The inventory without tools that are about to break. */
    private Map<String, Integer> usable() {
        Set<String> worn = body.wornOut();
        if (worn.isEmpty()) return body.inventory();
        Map<String, Integer> inv = new HashMap<>(body.inventory());
        inv.keySet().removeAll(worn);
        return inv;
    }

    /** A wanted item that can be crafted or borrowed right now from held, stored, or peer spares, without gathering in the world. */
    private Optional<Goal> freeTool() {
        pendingIdleWant = null;
        // Player stock rules (keep rules and marked-slot restock) outrank default
        // stocking here too: a free stocking craft otherwise spends the materials a
        // stock rule was about to use (keep 4 stick from 4 carried planks).
        var rule = pickStockRuleChore(true);
        if (rule.isPresent()) return rule;
        var stocking = pickStockingChore(true);
        if (stocking.isPresent()) return stocking;
        var inv = usable();
        body.glanceStorage();
        Map<String, Integer> stored = body.stored();
        Map<String, Integer> peerSpares = body.peerSpares();
        if (inv.isEmpty() && stored.isEmpty() && peerSpares.isEmpty()) return Optional.empty();
        for (var w : prefs.idleWants) {
            var members = planner.tagItems(w.tag());
            if (members.isEmpty() || members.stream().anyMatch(this::resting)) continue;
            Map<String, Integer> have = spendableAny(members);
            have.keySet().removeAll(body.wornOut());
            var any = planner.planAny(members, w.stock(), have, body.nearbyStations(), stored, peerSpares);
            if (any.isPresent() && isFreeToolPlan(any.get().plan())) {
                pendingIdleWant = w;
                return Optional.of(new Goal.Obtain(any.get().item(), have.getOrDefault(any.get().item(), 0) + 1));
            }
        }
        return Optional.empty();
    }

    private static boolean isFreeToolPlan(Plan p) {
        return p.feasible() && p.steps().stream().allMatch(s -> s instanceof Step.Craft
                || (s instanceof Step.Gather g && (g.source().kind() == dev.playertwo.core.knowledge.Source.Kind.CHEST
                        || g.source().kind() == dev.playertwo.core.knowledge.Source.Kind.PEER)));
    }

    private boolean resting(String item) { return givenUp.getOrDefault(item, 0L) > clock; }

    /**
     * Hungry with nothing consumable covering the deficit: obtain quantified
     * food through the one planner. Candidates are derived from item nutrition
     * data (body.foodCandidates); the chosen item/count is the cheapest
     * feasible plan per nutrition point — no food id table, no vague order.
     */
    private Optional<Goal> pickHungerChore(boolean allowUnseen) {
        int need = body.hungerNeed();
        if (need <= 0) return Optional.empty();
        var inv = usable();
        var stored = body.stored();
        var peerSpares = body.peerSpares();
        String fp = body.stateFingerprint();
        StringBuilder restSig = new StringBuilder();
        for (var e : givenUp.entrySet()) if (e.getValue() > clock) restSig.append(e.getKey()).append(',');
        String emptyKey = need + "|" + allowUnseen + "|" + inv.hashCode() + "|" + stored.hashCode()
                + "|" + peerSpares.hashCode() + "|" + restSig + "|" + fp;
        if (emptyKey.equals(hungerEmptyKey)) return Optional.empty();
        var candidates = new java.util.ArrayList<>(body.foodCandidates().entrySet());
        if (candidates.isEmpty()) { hungerEmptyKey = emptyKey; return Optional.empty(); }
        candidates.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        Goal.Obtain best = null;
        double bestCostPerNutrition = Double.MAX_VALUE;
        long deadline = System.nanoTime() + 250_000_000L;
        int plannedCount = 0;
        var baseAvail = planner.availability();
        dev.playertwo.core.knowledge.Availability hungerAvail = new dev.playertwo.core.knowledge.Availability() {
            @Override public double factor(dev.playertwo.core.knowledge.Source s) {
                if (baseAvail.seen(s)) return baseAvail.factor(s);
                if (!allowUnseen) return Double.POSITIVE_INFINITY;
                double f = baseAvail.factor(s);
                return f > 4.5 ? Double.POSITIVE_INFINITY : f;
            }
            @Override public boolean seen(dev.playertwo.core.knowledge.Source s) { return baseAvail.seen(s); }
            @Override public boolean inHabitat(dev.playertwo.core.knowledge.Source s) { return baseAvail.inHabitat(s); }
            @Override public double offHabitatFactor(dev.playertwo.core.knowledge.Source s) { return Double.POSITIVE_INFINITY; }
            @Override public double fetchCost(String item) { return baseAvail.fetchCost(item); }
        };
        planner.beginBatch(hungerAvail);
        try {
            for (var c : candidates) {
                if (resting(c.getKey())) continue;
                if (plannedCount > 0 && System.nanoTime() > deadline) break;
                plannedCount++;
                int count = inv.getOrDefault(c.getKey(), 0)
                        + Math.max(1, (need + c.getValue() - 1) / c.getValue());
                var plan = planner.plan(c.getKey(), count, spendable(c.getKey()),
                        body.nearbyStations(), stored, peerSpares);
                if (!plan.feasible() || !eligibleHungerPlan(plan, allowUnseen)) continue;
                double per = plan.cost() / Math.max(1, (count - inv.getOrDefault(c.getKey(), 0)) * c.getValue());
                if (per < bestCostPerNutrition) { bestCostPerNutrition = per; best = new Goal.Obtain(c.getKey(), count); }
            }
        } finally {
            planner.endBatch();
        }
        if (best != null) {
            hungerEmptyKey = "";
            body.decision("hunger-obtain", String.valueOf(best),
                    "own hunger need=" + need + " nutrition; cheapest feasible food plan per nutrition");
        } else {
            hungerEmptyKey = emptyKey;
        }
        return Optional.ofNullable(best);
    }

    /**
     * Hunger obtains only local/crafted/seen food when following peacefully, or at
     * most a single common-habitat unseen source when starving — never multi-source
     * rare-biome expeditions such as unseen mushroom stew across barren arenas.
     */
    private boolean eligibleHungerPlan(Plan plan, boolean allowUnseen) {
        var avail = planner.availability();
        Set<String> unseenItems = new HashSet<>();
        for (var st : plan.steps()) {
            if (!(st instanceof Step.Gather g)) continue;
            var kind = g.source().kind();
            if (kind == dev.playertwo.core.knowledge.Source.Kind.CHEST
                    || kind == dev.playertwo.core.knowledge.Source.Kind.PEER) continue;
            if (avail.seen(g.source())) continue;
            if (!allowUnseen) return false;
            if (avail.factor(g.source()) > 4.5) return false;
            unseenItems.add(g.item());
            if (unseenItems.size() > 1) return false;
        }
        return true;
    }

    /**
     * Default stocking (docs/default-stocking-spec.md): one tool per
     * digging kind plus spare durability coverage sized by replacement
     * cost, and basic supplies from storage/carried materials. Obtaining
     * is the planner's ordinary storage-first route; this only picks
     * the quantified goal. {@code freeOnly} restricts to withdraw/craft
     * from what is held or stored (quick craft while following).
     */
    private Optional<Goal> pickStockingChore(boolean freeOnly) {
        body.glanceStorage();
        Map<String, Integer> stored = body.stored();
        Map<String, Integer> peerSpares = body.peerSpares();
        var catalog = planner.toolCatalog();
        var held = body.toolCopies();
        Map<String, Double> costs = new HashMap<>();
        var needs = dev.playertwo.core.category.inventory.DefaultStocking.assess(
                catalog, held, stored, kind -> costs.computeIfAbsent(kind, k -> {
                    var members = planner.tagItems("#playertwo:tool/" + k + "/"
                            + dev.playertwo.core.knowledge.ToolCatalog.TIERS.get(
                                    dev.playertwo.core.category.inventory.DefaultStocking.adequateTier(catalog, k)));
                    int have = members.stream().mapToInt(i -> usable().getOrDefault(i, 0)).sum();
                    var spendable = spendableAny(members);
                    spendable.keySet().removeAll(body.wornOut());
                    var any = planner.planAny(members, have + 1, spendable,
                            body.nearbyStations(), stored, peerSpares);
                    return any.map(a -> a.plan().cost()).orElse(Double.POSITIVE_INFINITY);
                }));
        for (var need : needs) {
            var members = planner.tagItems("#playertwo:tool/" + need.kind() + "/"
                    + dev.playertwo.core.knowledge.ToolCatalog.TIERS.get(need.adequateTier()));
            if (members.isEmpty() || members.stream().anyMatch(this::resting)) continue;
            int have = members.stream().mapToInt(i -> usable().getOrDefault(i, 0)).sum();
            var spendable = spendableAny(members);
            spendable.keySet().removeAll(body.wornOut());
            var any = planner.planAny(members, have + need.copies(), spendable,
                    body.nearbyStations(), stored, peerSpares);
            if (any.isEmpty() || freeOnly && !isFreeToolPlan(any.get().plan())) continue;
            body.decision("default-stocking", need.kind(),
                    need.reason() + "; obtaining " + need.copies() + " x " + any.get().item()
                            + " storage-first, goal unchanged");
            return Optional.of(new Goal.Obtain(any.get().item(),
                    body.inventory().getOrDefault(any.get().item(), 0) + need.copies()));
        }
        // Basic supplies: top up torches/sticks only from storage or
        // carried materials (free plan), never a gathering expedition.
        for (var supply : Map.of("minecraft:torch",
                        dev.playertwo.core.work.InventoryPolicy.KEEP_TORCHES).entrySet()) {
            if (stored.getOrDefault(supply.getKey(), 0) <= 0) continue;
            int have = usable().getOrDefault(supply.getKey(), 0);
            if (have >= supply.getValue() || resting(supply.getKey())) continue;
            var plan = planner.plan(supply.getKey(), supply.getValue(), spendable(supply.getKey()),
                    body.nearbyStations(), stored, peerSpares);
            if (plan.feasible() && isFreeToolPlan(plan)) {
                body.decision("default-stocking", supply.getKey(),
                        "basic supply " + have + " below keep " + supply.getValue()
                                + "; topping up from storage/carried only");
                return Optional.of(new Goal.Obtain(supply.getKey(), supply.getValue()));
            }
        }
        return Optional.empty();
    }

    /**
     * A player stock rule (keep rule or marked-slot restock) below its count with a
     * feasible plan. {@code freeOnly} keeps the quick-craft path to withdraw/craft
     * from what is held or stored.
     */
    private Optional<Goal> pickStockRuleChore(boolean freeOnly) {
        if (body.stockRules().isEmpty()) return Optional.empty();
        body.glanceStorage();
        var inv = usable();
        Map<String, Integer> stored = body.stored();
        Map<String, Integer> peerSpares = body.peerSpares();
        // A marked slot that can be topped up from a chest must not wait behind a
        // keep rule that needs a gathering trip. Restock-from-chest wandered off
        // on "keep 4 stick" and never withdrew the marked torches.
        String fallback = null;
        int fallbackTarget = 0;
        for (var rule : body.stockRules().entrySet()) {
            if (inv.getOrDefault(rule.getKey(), 0) >= rule.getValue() || resting(rule.getKey())) continue;
            var plan = planner.plan(rule.getKey(), rule.getValue(), spendable(rule.getKey()),
                    body.nearbyStations(), stored, peerSpares);
            if (!plan.feasible() || freeOnly && !isFreeToolPlan(plan)) continue;
            if (isFreeToolPlan(plan)) {
                body.decision("stock-rule", rule.getKey(),
                        "player stock rule " + inv.getOrDefault(rule.getKey(), 0) + " below " + rule.getValue()
                                + "; before default stocking");
                return Optional.of(new Goal.Obtain(rule.getKey(), rule.getValue()));
            }
            if (fallback == null) { fallback = rule.getKey(); fallbackTarget = rule.getValue(); }
        }
        if (fallback != null) {
            body.decision("stock-rule", fallback,
                    "player stock rule " + inv.getOrDefault(fallback, 0) + " below " + fallbackTarget
                            + "; before default stocking");
            return Optional.of(new Goal.Obtain(fallback, fallbackTarget));
        }
        return Optional.empty();
    }

    /** First own hunger, then the player's stock rules, then default stocking, then idle wants. */
    private Optional<Goal> pickIdleChore() {
        var hunger = pickHungerChore(false);
        if (hunger.isPresent()) { hungerChore = true; return hunger; }
        hungerChore = false;
        pendingIdleWant = null;
        // The player's stock rules come before default stocking: a missing-kind
        // stocking chore (no pickaxe held) otherwise runs a long gathering
        // expedition and the keep rule / marked-slot restock never gets a turn.
        var rule = pickStockRuleChore(false);
        if (rule.isPresent()) return rule;
        var stocking = pickStockingChore(false);
        if (stocking.isPresent()) return stocking;
        if (body.scanDue()) return Optional.of(new Goal.Scan());
        body.glanceStorage();
        var inv = usable();
        Map<String, Integer> stored = body.stored();
        Map<String, Integer> peerSpares = body.peerSpares();
        for (var w : prefs.idleWants) {
            var members = planner.tagItems(w.tag());
            int have = members.stream().mapToInt(i -> inv.getOrDefault(i, 0)).sum();
            if (have >= w.stock() || members.stream().anyMatch(this::resting)) continue;
            // The planner picks the member and the route, exactly as for an explicit order:
            // no species list, ordering, or by-pickaxe rule lives in idle any more.
            var any = planner.planAny(members, w.stock(), spendableAny(members), body.nearbyStations(), stored, peerSpares);
            if (any.isEmpty()) continue;
            String target = any.get().item();
            pendingIdleWant = w;
            return Optional.of(new Goal.Obtain(target, body.inventory().getOrDefault(target, 0) + (w.stock() - have)));
        }
        return Optional.empty();
    }

    private void finish(String msg) {
        body.decision(idleDriven ? "idle-exit" : "goal-finished", String.valueOf(goal), msg);
        ended("done", ""); // unless it has already been told otherwise
        if (!idleDriven && !msg.isEmpty()) body.say(msg); // empty: the body already said what happened
        next();
    }

    private int retargetTick;

    /**
     * Idle wants name a group ("any log"): work on whichever member is cheapest to get right now (the kind of tree in view),
     * so a birch forest isn't searched for oak. The want's stock is what's counted, whatever mix is held.
     */
    private Goal.Obtain retargetIdle(Goal.Obtain o) {
        var inv = body.inventory();
        for (var w : prefs.idleWants) {
            var members = planner.tagItems(w.tag());
            if (!members.contains(o.item())) continue;
            int have = members.stream().mapToInt(i -> inv.getOrDefault(i, 0)).sum();
            var any = planner.planAny(members, w.stock(), inv, body.nearbyStations(), body.stored(), body.peerSpares());
            if (any.isEmpty() || any.get().item().equals(o.item())) return o;
            body.debug("retarget idle " + o.item() + " -> " + any.get().item());
            Goal.Obtain n = new Goal.Obtain(any.get().item(), inv.getOrDefault(any.get().item(), 0) + Math.max(1, w.stock() - have));
            start(n, true);
            return n;
        }
        return o;
    }

    /**
     * The chore's tag stock is met, whatever the mix: finishing a tree of another species
     * (seed 2026: 26 oak carried, tidy felled the total past 32) must end the logs chore,
     * not send it after the original species' remaining count. planAny is empty in exactly
     * this state, which retargetIdle used to read as "keep the current target".
     */
    private boolean idleStockMet(Goal.Obtain o) {
        if (idleWant == null) return false;
        var members = planner.tagItems(idleWant.tag());
        if (!members.contains(o.item())) return false;
        var inv = body.inventory();
        return members.stream().mapToInt(i -> inv.getOrDefault(i, 0)).sum() >= idleWant.stock();
    }

    private void tickObtain(Goal.Obtain o) {
        if (idleDriven && idleStockMet(o)) {
            if (body.tidyUp() == Status.RUNNING) return; // finish the tree, take scaffolding down, then stop
            if (ticks - lastProblemAt >= 600) clearProblem();
            finish("Got " + o.count() + " " + o.item() + ".");
            return;
        }
        if (hungerChore) {
            var v = body.vitals();
            if (v.hunger() >= 18 && v.health() >= 0.75 && !v.harmfulEffect()) {
                if (body.tidyUp() == Status.RUNNING) return;
                finish("");
                return;
            }
        }
        if (idleDriven && (!planned || ++retargetTick % 100 == 0)) { o = retargetIdle(o); }
        // An ordered goal resting between retry cycles stays the goal (and stays busy, so its
        // chunks stay loaded): it is not dropped to Follow/idle chores.
        if (!idleDriven && clock < retryAt) return;
        switch (executePlan(o.item(), o.count())) {
            case DONE -> {
                if (!idleDriven && !hungerChore) kept.merge(o.item(), o.count(), Math::max);
                if (!idleDriven || ticks - lastProblemAt >= 600) clearProblem();
                finish(hungerChore ? "" : "Got " + o.count() + " " + o.item() + ".");
            }
            case FAILED -> {
                // A mana craft that stopped short of its pool's price is a fuel problem,
                // not a dead end: gather a batch of charcoal, refuel the endoflames, and
                // retry the order. Bounded rounds (8 x 64 charcoal covers a terrasteel's
                // ~417 with room for waste); past that the failure stands as reported.
                int manaShort = body.manaCharcoalNeeded();
                if (!idleDriven && manaShort > 0 && manaResupplies < 8) {
                    manaResupplies++;
                    int batch = Math.min(manaShort, 64);
                    int target = body.inventory().getOrDefault("minecraft:charcoal", 0) + batch;
                    body.debug("mana short by about " + manaShort + " charcoal: gathering " + batch
                            + ", refuelling, retrying " + o.item() + " (round " + manaResupplies + ")");
                    queue.addFirst(o);
                    queue.addFirst(new Goal.Refuel());
                    start(new Goal.Obtain("minecraft:charcoal", target), false);
                    return;
                }
                recordProblem(planProblem);
                if (hungerChore && !idleDriven) {
                    givenUp.put(o.item(), clock + 20 * 30);
                    body.decision("hunger-obtain-aborted", o.item(), lastProblem);
                    clearProblem();
                    next();
                } else if (idleDriven) {
                    givenUp.put(o.item(), clock + 20 * 30);
                    ended("failed", lastProblem);
                    finish(lastProblem + ".");
                } else {
                    // An explicit order is not abandoned because every route failed here and
                    // now: death can strip its tools, a hunt can find no prey in reach, and
                    // falling back to Follow left it idle in an unloaded chunk for the rest
                    // of the milestone (seed 777 run 50753140740: cooked_beef failed, the
                    // queued cobblestone finished, then Follow/idle until dim=None). Report
                    // the trouble, rest, then replan the same goal through the ordinary
                    // planner with the excluded routes cleared. The owner can still cancel
                    // or skip it; the queue behind it waits its turn.
                    body.debug("ordered " + o.item() + " failed (" + planProblem + "); resting, then replanning it");
                    body.say("I'm stuck on " + o.item() + " for now; I'll keep trying.");
                    // Exclusions persist across rest/replan: clearing them here
                    // re-chose the unreachable spider every cycle (run 50957419523).
                    planned = false; failures = 0; // exclusions/retries persist: rest alone is not a state change (enchant x127 identical plan, run 51483212093)
                    retryAt = clock + 20 * 60;
                }
            }
            case RUNNING -> {}
        }
    }

    private enum PlanResult { RUNNING, DONE, FAILED }
    /** The Step.Build whose site the body has anchored, by identity, so it anchors once. */
    private Step buildStep;
    /** Why {@link #executePlan} last gave up, in words for the owner. */
    private String planProblem = "";
    /** Last step failure for the item being got, so a plan that then turns infeasible
     *  (every source excluded by that failure) reports the concrete blocked reason
     *  instead of "I don't know how to get it" (seed 1 escape-cooldown log gather). */
    private String lastStepProblem = "", lastStepProblemItem = "";
    /** Last plan produced and the state it was produced on: identical steps on
     *  unchanged state after a failure are refused at production, not executed. */
    private String lastPlanKey = "", lastPlanFingerprint = "";
    private boolean lastPlanFailed;
    private int exclusionGeneration;
    private int prospectRelocates;

    /**
     * One tick of getting {@code count} of {@code item} into the inventory, planning through the
     * planner and re-planning as steps fail. Shared by Obtain and by a build gathering its
     * materials, so a build's blocks are got exactly the way asked-for items are.
     */
    private PlanResult executePlan(String item, int count) {
        if (body.inventory().getOrDefault(item, 0) >= count) {
            if (body.tidyUp() == Status.RUNNING) return PlanResult.RUNNING; // finish the tree, take scaffolding down
            return PlanResult.DONE;
        }
        if (!planned) {
            // Carried first, then nearby chests/storage, then gathering: refresh what
            // nearby containers hold before planning, or the planner gathers materials
            // that are sitting in a chest beside the companion.
            body.glanceStorage();
            Plan p = planner.plan(item, count, (idleDriven || hungerChore) ? spendable(item) : body.inventory(), body.nearbyStations(), body.stored(), body.peerSpares(), failedSources);
            if (!p.feasible() && !failedSources.isEmpty()) {
                int haveNow = body.inventory().getOrDefault(item, 0);
                String fpNow = body.stateFingerprint();
                int chunkIdx = fpNow == null ? -1 : fpNow.indexOf("|chunk ");
                int chunkEnd = chunkIdx >= 0 ? fpNow.indexOf('|', chunkIdx + 7) : -1;
                String chunkNow = chunkIdx >= 0 && chunkEnd > chunkIdx ? fpNow.substring(0, chunkEnd) : "";
                if (haveNow > lastRetryHave || (!chunkNow.isEmpty() && !chunkNow.equals(lastRetryChunk))) {
                    planRetries = 0;
                    searchRetries = 0;
                    lastRetryHave = haveNow;
                    lastRetryChunk = chunkNow;
                } else if (!idleDriven && !hungerChore && searchRetries < 32
                        && lastStepProblem.startsWith("searched every ring/bearing")) {
                    planRetries = 0;
                    searchRetries++;
                }
            }
            if (!p.feasible() && !failedSources.isEmpty() && planRetries < (idleDriven || hungerChore ? 2 : 3)
                    && exclusionGate.tryClear(body.stateFingerprint())) {
                planRetries++;
                // Every route was ruled out by a local wedge (a flooded cave, a cliff), not by
                // the item being ungettable: clear the exclusions and try again from wherever
                // the companion has got to, rather than declaring it unknowable (iron segment
                // run 50609471757: both iron ores excluded, "I don't know how to get
                // minecraft:iron_pickaxe here" 19 s into the milestone).
                body.debug("plan for " + item + " infeasible only through excluded sources; clearing and retrying");
                pendingReplan = "trigger=excluded-sources-only classification=outside remaining-before=" + steps;
                body.decision("replan", item, "only excluded sources remained; state changed ("
                        + body.stateFingerprint() + "), clearing exclusions and retrying; " + pendingReplan);
                failedSources.clear(); exclusionGeneration++;
                return PlanResult.RUNNING;
            }
            if (!p.feasible()) {
                if (tryAutoBuildStation(item)) return PlanResult.RUNNING;
                if (item.equals(lastStepProblemItem) && !lastStepProblem.isEmpty()) {
                    planProblem = "I'm stuck on " + item + ": " + lastStepProblem;
                    return PlanResult.FAILED;
                }
                String why = planner.explain(item, body.inventory(), body.nearbyStations());
                planProblem = "I don't know how to get " + item + " here" + (why.isEmpty() ? "" : ": " + why);
                body.decision("plan-failed", item, planProblem + "; have=" + body.inventory().getOrDefault(item, 0) + " need=" + count + " " + planner.debugRoutes(item));
                return PlanResult.FAILED;
            }
            String planKey = item + "x" + count + p.steps();
            String fingerprint = body.stateFingerprint() + "|" + body.inventory() + "|excludedGen=" + exclusionGeneration + new java.util.TreeSet<>(failedSources);
            if (lastPlanFailed && planKey.equals(lastPlanKey) && fingerprint.equals(lastPlanFingerprint)) {
                planProblem = "I'm stuck on " + item + ": " + (lastStepProblem.isEmpty() ? "the same plan failed on unchanged state" : lastStepProblem);
                body.decision("replan-identical-refused", item,
                        "identical plan produced on unchanged state after failure; fingerprint=" + fingerprint + "; problem=" + lastStepProblem);
                return PlanResult.FAILED;
            }
            lastPlanKey = planKey; lastPlanFingerprint = fingerprint; lastPlanFailed = false;
            steps = new ArrayDeque<>(p.steps());
            planSize = steps.size();
            planned = true;
            body.debug("plan for " + count + "x " + item + ": " + p.steps().size() + " steps, cost " + Math.round(p.cost()) + " " + p.steps());
            body.decision("plan-chosen", item, "have=" + body.inventory().getOrDefault(item, 0) + " need=" + count
                    + " steps=" + p.steps().size() + " cost=" + Math.round(p.cost())
                    + " plan=" + p.steps()
                    + (pendingReplan.isEmpty() ? " trigger=initial" : " " + pendingReplan));
            pendingReplan = "";
        }
        Step s = steps.peek();
        if (s == null) { // re-plan against real inventory: plan exhausted, goal unmet (yield shortfall)
            pendingReplan = "trigger=plan-exhausted classification=chance:yield-shortfall have="
                    + body.inventory().getOrDefault(item, 0) + " need=" + count
                    + (lastStep != null ? " lastStep=" + describe(lastStep) : "")
                    + " remaining-before=[]";
            body.decision("replan", item, "plan steps exhausted, have="
                    + body.inventory().getOrDefault(item, 0) + " need=" + count + "; " + pendingReplan);
            planned = false; return PlanResult.RUNNING;
        }
        if (s != lastStep) {
            lastStep = s; body.debug("step " + s);
            // Steps are composition nodes; the trace names the primitives
            // actually executed (docs/architecture-spec.md).
            stepStartHave = s instanceof Step.Gather g ? body.inventory().getOrDefault(g.item(), 0) : -1;
            stepBuildRemaining = s instanceof Step.Build b ? totalRemaining(body.remainingBuild(b.build())) : -1;
            body.decision("step-start", item, s + " primitives=" + s.primitives() + " remainingBefore=" + steps
                    + (stepStartHave >= 0 ? " haveBefore=" + stepStartHave : ""));
        }
        Status st;
        // Storage is planner-owned: glance + stored contents at plan time put the
        // chest fetch in the plan itself. No per-step readiness patching here.
        if (s instanceof Step.Gather g) st = body.gather(g.item(), g.count(), g.source());
        else if (s instanceof Step.Build b) {
            // The structure goes up where the companion stands now that its materials are in
            // hand; the body anchors it there once, then places a cell a tick like a build order.
            if (buildStep != s) { buildStep = s; body.beginBuild(b.build()); stepBuildRemaining = totalRemaining(body.remainingBuild(b.build())); }
            st = body.build(b.build());
            if (st == Status.RUNNING) {
                int remainingNow = totalRemaining(body.remainingBuild(b.build()));
                if (stepBuildRemaining < 0 || remainingNow < stepBuildRemaining) stepBuildRemaining = remainingNow;
            }
        } else st = body.craft(((Step.Craft) s).recipe(), ((Step.Craft) s).runs(), ((Step.Craft) s).support());
        if (st != Status.RUNNING) {
            body.debug("step " + st + ": " + s);
            body.decision(st == Status.SUCCESS ? "step-done" : "step-failed", item,
                    s + (st == Status.FAILED && !body.problem().isEmpty() ? "; " + body.problem() : "")
                    + "; have=" + body.inventory().getOrDefault(item, 0) + " need=" + count
                    + " remaining-before=" + steps);
            if (st == Status.FAILED) {
                publish(FactEvent.of(FactEvent.Kind.STEP_FAILED, item,
                        body.problem().isEmpty() ? String.valueOf(s) : body.problem(), ticks));
                lastStepFailureFingerprint = body.stateFingerprint();
            }
        }
        if (st == Status.SUCCESS) {
            steps.poll(); failures = 0; planRetries = 0; searchRetries = 0; lastRetryHave = body.inventory().getOrDefault(item, 0); if (s instanceof Step.Gather g && g.source().prospectable()) prospectRelocates = 0; waitingForEscape = false; stepBuildRemaining = -1; lastStepProblem = ""; lastStepProblemItem = "";
            // Felling a whole tree or ore vein can yield more than the step
            // asked for: only then is the remaining plan wrong. Exact yield
            // must not discard B/C and replan (plan stability, audit 1:
            // yield=plannedCount replanned an identical plan twice). Replan
            // only when the surplus already covers every later gather of the
            // same item, so those steps are genuinely redundant.
            boolean sameItemLater = s instanceof Step.Gather g
                    && steps.stream().anyMatch(next -> next instanceof Step.Gather g2 && g2.item().equals(g.item()));
            if (s instanceof Step.Gather g && sameItemLater) {
                int laterTotal = steps.stream()
                        .filter(next -> next instanceof Step.Gather g2 && g2.item().equals(g.item()))
                        .mapToInt(next -> ((Step.Gather) next).count()).sum();
                // Surplus is yield beyond what the step planned to add, not
                // inventory in hand: that stock is earmarked for the crafts
                // between here and the later gather.
                int expectedDelta = Math.max(0, g.count() - Math.max(0, stepStartHave));
                int surplus = body.inventory().getOrDefault(g.item(), 0) - Math.max(0, stepStartHave) - expectedDelta;
                if (surplus >= laterTotal) {
                    // Surplus yield is a chance outcome: record it as the trigger
                    // the next plan-chosen carries (audit 3).
                    pendingReplan = "trigger=gather-yield classification=chance step=" + s
                            + " yield=" + (body.inventory().getOrDefault(g.item(), 0) - stepStartHave)
                            + " plannedCount=" + g.count() + " surplus=" + surplus + " laterTotal=" + laterTotal
                            + " have=" + body.inventory().getOrDefault(g.item(), 0)
                            + " remaining-before=" + steps;
                    body.decision("replan", item, pendingReplan);
                    planned = false;
                }
            }
            // Plan-stability: remainingAfter must equal remainingBefore minus
            // the completed step; a full replan here is recorded with the
            // gather's actual yield so self-induced vs chance is decidable.
            body.decision("plan-after-step", item, "completed=" + s
                    + " remainingAfter=" + steps + " replanNext=" + !planned
                    + (s instanceof Step.Gather g ? " yield=" + (body.inventory().getOrDefault(g.item(), 0) - stepStartHave)
                            + " plannedCount=" + g.count() + " sameItemLater=" + sameItemLater : ""));
        }
        else if (st == Status.FAILED) {
            body.decision("plan-after-step", item, "failed=" + s
                    + " remainingDiscarded=" + steps + " problem=" + body.problem()
                    + (s instanceof Step.Gather g ? " yield=" + (body.inventory().getOrDefault(g.item(), 0) - stepStartHave)
                            + " plannedCount=" + g.count() : ""));
            lastPlanFailed = true;
            // Spare digging pickaxes are best-effort stock, not the goal: a spare craft
            // that cannot fit must not terminal-fail diamond gear while an iron/diamond
            // pickaxe is in hand (runs 50670030712, 50674713198). Skip it, keep the plan.
            if (s instanceof Step.Craft c && (c.recipe().output().equals("minecraft:stone_pickaxe") || c.recipe().output().equals("minecraft:wooden_pickaxe"))
                    && !item.equals(c.recipe().output())
                    && body.inventory().keySet().stream().anyMatch(i -> i.endsWith("_pickaxe"))) {
                body.debug("spare " + c.recipe().output() + " craft failed (" + body.problem() + "); proceeding with held pickaxe");
                body.decision("step-dropped", item, "trigger=spare-craft-failed classification=spare-craft-failed:" + (body.problem().isEmpty() ? "no-problem-recorded" : body.problem()) + " step=" + s
                        + " problem=" + body.problem() + " remaining-before=" + steps);
                steps.poll();
                return PlanResult.RUNNING;
            }
            if (!body.problem().isEmpty()) { lastStepProblem = body.problem(); lastStepProblemItem = item; }
            Body.FailureCause causeKind = body.failureCause();
            // Wait only on an explicit escaping true -> false transition; never spin blind
            // retry counters when escape is inactive on unchanged state.
            if (causeKind == Body.FailureCause.UNDERGROUND_TRAPPED && body.escaping()) {
                if (!waitingForEscape) {
                    waitingForEscape = true;
                    body.debug("waiting for underground escape transition before retrying " + s);
                }
                return PlanResult.RUNNING;
            }
            if (waitingForEscape && !body.escaping()) {
                waitingForEscape = false;
                body.debug("underground escape ended; retrying step " + s);
                return PlanResult.RUNNING;
            }
            waitingForEscape = false;
            // Retry a Step.Build only when structured build-progress delta shows blocks were
            // actually placed since the last failure; a zero-delta stall replans immediately.
            int buildPlacedDelta = 0;
            if (s instanceof Step.Build b) {
                int remainingNow = totalRemaining(body.remainingBuild(b.build()));
                buildPlacedDelta = stepBuildRemaining >= 0 ? Math.max(0, stepBuildRemaining - remainingNow) : 0;
                if (buildPlacedDelta > 0) {
                    stepBuildRemaining = remainingNow;
                    body.debug("build step failed after placing " + buildPlacedDelta + " block(s) (remaining="
                            + remainingNow + "); continuing: " + body.problem());
                    return PlanResult.RUNNING;
                }
            }
            // A failed step never triggers base return: that is a state check
            // (tools running out + pack full), independent of the current goal.
            // Record why the remaining plan is being discarded, with a structured
            // classification so the next plan-chosen can be audited.
            String stepKind = s instanceof Step.Craft ? "craft" : s instanceof Step.Build ? "build" : "gather";
            String cause = body.problem().isEmpty() ? "no-problem-recorded" : body.problem();
            String causeTag = causeKind.name().toLowerCase(java.util.Locale.ROOT);
            String classification = causeKind == Body.FailureCause.MISSING_TOOL ? "chance:missing-tool"
                    : causeKind == Body.FailureCause.UNDERGROUND_TRAPPED ? "outside:underground"
                    : s instanceof Step.Gather g && g.source().prospectable() ? "chance:prospect"
                    : s instanceof Step.Gather ? "outside:gather:" + causeTag
                    : "self:" + stepKind + "-failed:" + causeTag + ":" + cause;
            pendingReplan = "trigger=step-failed classification=" + classification + " step=" + s
                    + " problem=" + cause
                    + (s instanceof Step.Build ? " placedDelta=" + buildPlacedDelta : "")
                    + " have=" + body.inventory().getOrDefault(item, 0) + " need=" + count
                    + " remaining-before=" + steps;
            body.decision("replan", item, pendingReplan);
            if (!(s instanceof Step.Gather)) {
                StackTraceElement[] trace = Thread.currentThread().getStackTrace();
                StringBuilder frames = new StringBuilder();
                int limit = Math.min(trace.length, 8);
                for (int i = 1; i < limit; i++) {
                    if (i > 1) frames.append(" <- ");
                    String cls = trace[i].getClassName();
                    frames.append(cls.substring(cls.lastIndexOf('.') + 1))
                            .append('.').append(trace[i].getMethodName()).append(':').append(trace[i].getLineNumber());
                }
                body.debug("unexpected " + stepKind + " failure: cause=" + causeTag + " item=" + item + " step=" + s
                        + " problem=" + cause + " have=" + body.inventory().getOrDefault(item, 0) + "/" + count
                        + (s instanceof Step.Build ? " placedDelta=" + buildPlacedDelta : "")
                        + " failures=" + failures + " remaining=" + steps + " trace=[" + frames + "]");
            }
            planned = false;
            // A gather source that failed here (none in sight, unreachable) is ruled out and the
            // next plan takes another route; only repeated failures with no new route give up.
            // A missing/broken tool is not the source's fault: re-planning crafts a replacement
            // and tries the same source again, so it is not excluded.
            boolean toolFailure = causeKind == Body.FailureCause.MISSING_TOOL;
            // Generated ore: an empty branch or a wedged shaft relocates the dig, it does
            // not rule the ore out. Re-plan (resupplying tools/food as needed) and dig again
            // rather than refusing diamond etc. because none was visible at the surface.
            if (!toolFailure && s instanceof Step.Gather g && g.source().prospectable()
                    && causeKind != Body.FailureCause.OUTSIDE_WORK_AREA
                    && causeKind != Body.FailureCause.DOES_NOT_GENERATE_HERE
                    && prospectRelocates < 4) {
                prospectRelocates++;
                body.debug("ore gather failed (" + body.problem() + "); relocating prospecting for " + g.source().id()
                        + " (" + prospectRelocates + "/4)");
                body.relocateProspect(body.problem());
                lastPlanFailed = false;
                failures = 0;
                return PlanResult.RUNNING;
            }
            boolean newRoute = !toolFailure && causeKind != Body.FailureCause.UNDERGROUND_TRAPPED
                    && s instanceof Step.Gather g && failedSources.add(g.item() + "|" + g.source().kind() + "|" + g.source().id());
            if (newRoute) exclusionGeneration++;
            if (!toolFailure && causeKind != Body.FailureCause.UNDERGROUND_TRAPPED && s instanceof Step.Gather g) {
                // No oak here means no oak in any form: without this, charcoal for torches
                // re-planned through oak_wood, stripped_oak_log and stripped_oak_wood, each a
                // long wander, before trying the birch standing all around (foundation run
                // 50608354141). The same species' other forms are ruled out together.
                var m = java.util.regex.Pattern.compile("^([^:]+):(?:stripped_)?(.+?)_(?:log|wood)$").matcher(g.item());
                if (m.matches()) for (String form : List.of("_log", "_wood"))
                    for (String pre : List.of("", "stripped_")) {
                        String formItem = m.group(1) + ":" + pre + m.group(2) + form;
                        newRoute |= failedSources.add(formItem + "|BLOCK|" + formItem);
                    }
            }
            if (newRoute) body.debug("gather source failed, replanning without " + ((Step.Gather) s).source().id() + " for " + ((Step.Gather) s).item());
            // An ordered goal keeps trying new routes longer than an idle chore: torch
            // planning burned its 8 failures on excluded log species, coal prospecting
            // and a wither-skeleton route in seconds, then idled the milestone away
            // (foundation segment run 50663047779).
            if (++failures < (idleDriven ? (newRoute ? 8 : 3) : failureLimit)) return PlanResult.RUNNING; // ordered goal: replan/resupply, never refuse on a craft/station hiccup
            String why = body.problem();
            if (why.isEmpty()) why = describe(s) + " keeps failing";
            planProblem = "I'm stuck on " + item + ": " + why;
            failures = 0;
            return PlanResult.FAILED;
        }
        return PlanResult.RUNNING;
    }

    /**
     * An explicit Obtain whose only blocker is a machine station that is not standing nearby:
     * build the setup first (once per order chain), feed it if its source burns fuel (topping
     * carried fuel up to a full refuel load of charcoal first — a heat generator fed only a few
     * coal runs dry a third of the way through a run and the machine stalls part-way), then
     * resume the Obtain against the standing station. Only when every material of
     * the setup is carried or plannable here — otherwise the Obtain fails with its usual reason
     * instead of wandering off after machine parts it cannot get.
     */
    private boolean tryAutoBuildStation(String item) {
        if (idleDriven || !(goal instanceof Goal.Obtain obtain)) return false;
        var build = planner.buildableStation(item, body.inventory(), body.nearbyStations(), body.stored(), body.peerSpares());
        if (build.isEmpty() || autoBuilt.contains(build.get().name())) return false;
        // A carried creative motor needs no water channel, so its materials are not blockers.
        boolean creativeMotor = body.inventory().getOrDefault("create:creative_motor", 0) > 0;
        for (var e : dev.playertwo.core.blueprint.Blueprints.materials(build.get()).entrySet()) {
            if (creativeMotor && (e.getKey().equals(dev.playertwo.core.blueprint.Blueprints.WATER)
                    || e.getKey().equals(dev.playertwo.core.blueprint.Blueprints.CHANNEL))) continue;
            var tiers = dev.playertwo.core.blueprint.Blueprints.GROUPS.get(e.getKey());
            boolean gettable = tiers == null
                    ? body.inventory().getOrDefault(e.getKey(), 0) >= e.getValue()
                            || planner.plan(e.getKey(), e.getValue(), body.inventory(), body.nearbyStations(), body.stored(), body.peerSpares()).feasible()
                    : tiers.stream().flatMap(List::stream).anyMatch(c -> body.inventory().getOrDefault(c, 0) >= e.getValue()
                            || planner.plan(c, e.getValue(), body.inventory(), body.nearbyStations(), body.stored(), body.peerSpares()).feasible());
            if (!gettable) return false;
        }
        autoBuilt.add(build.get().name());
        body.debug("building the " + build.get().name() + " first: " + item + " needs its station standing");
        queue.addFirst(obtain);
        boolean fedSource = build.get().placements().stream().anyMatch(pl ->
                pl.item().equals(dev.playertwo.core.blueprint.Blueprints.AE2_POWER)
                        || pl.item().equals(dev.playertwo.core.blueprint.Blueprints.MEKANISM_POWER));
        boolean creativePower = body.inventory().getOrDefault("powah:energy_cell_creative", 0) > 0
                || body.inventory().getOrDefault("mekanism:creative_energy_cube", 0) > 0
                || body.inventory().getOrDefault("ae2:creative_energy_cell", 0) > 0;
        if (fedSource && !creativePower) {
            int fuel = body.inventory().getOrDefault("minecraft:coal", 0)
                    + body.inventory().getOrDefault("minecraft:charcoal", 0);
            if (fuel < 16 && planner.plan("minecraft:charcoal", 16, body.inventory(),
                    body.nearbyStations(), body.stored(), body.peerSpares()).feasible()) {
                queue.addFirst(new Goal.Refuel());
                queue.addFirst(new Goal.Obtain("minecraft:charcoal", 16));
            } else if (fuel > 0) queue.addFirst(new Goal.Refuel());
        }
        start(build.get(), false);
        return true;
    }

    // ---- building -------------------------------------------------------------

    private static int totalRemaining(Map<String, Integer> remaining) {
        int sum = 0;
        for (int n : remaining.values()) sum += Math.max(0, n);
        return sum;
    }

    /** The build order being worked on (by identity: resuming the same order keeps its anchor and material). */
    private Goal.Build buildSeen;
    /** The same order with placeholder items resolved to real ones; null while choosing. */
    private Goal.Build buildResolved;
    /** Placeholder group -> the item chosen for it, so a gathering failure can fall through to the next tier. */
    private final Map<String, String> buildChoice = new HashMap<>();
    /** Materials already tried for this build and found ungettable here. */
    private final Set<String> buildTried = new HashSet<>();
    /** Placement failures for this build order; a wedged attempt is retried, not terminal. */
    private int buildFailures;
    /** Remaining block count when the active Goal.Build last placed a block. */
    private int buildRemaining = -1;
    /** Optional placement items skipped for this build because they were ungettable here. */
    private final Set<String> buildSkippedOptional = new HashSet<>();
    /** The shelter bed could not be got here (no wool): build without it; respawn stays world spawn. */
    private boolean buildSkipBed;
    /** Exact build materials whose obtain failed once while other materials were still
     *  missing: deferred, retried after the rest is gathered (segment 51331149527:
     *  chest species chain failed in a birch forest, shelter built without chest,
     *  milestone proof unpassable while idle chores burned the cap; logs carried
     *  later would have crafted it). */
    private final Set<String> buildDeferred = new HashSet<>();

    private void tickBuild(Goal.Build b) {
        if (buildSeen != b) {
            buildSeen = b; buildResolved = null; buildChoice.clear(); buildTried.clear();
            planned = false; failures = 0; buildFailures = 0; buildRemaining = -1;
            buildSkippedOptional.clear(); buildSkipBed = false; buildDeferred.clear();
            body.beginBuild(b);
        }
        if (buildResolved == null && !resolveBuild(b)) return; // resolveBuild finishes the goal if no material is gettable
        Map<String, Integer> remaining = body.remainingBuild(buildResolved);
        if (remaining.isEmpty()) {
            // Let the body finish up first (step out of a shelter it built around itself, or
            // hammer a cube into a machine). A cube still waiting to be formed needs its tool:
            // a missing one is gathered, not a failure.
            if (b.finish() != null && body.inventory().getOrDefault(b.finish().tool(), 0) == 0
                    && executePlan(b.finish().tool(), 1) != PlanResult.FAILED) return;
            buildStep(b);
            return;
        }
        Map<String, Integer> inv = body.inventory();
        // Required shell placements gather before optional interior placements so
        // optional furnishings never starve structural blocks.
        Set<String> requiredItems = new HashSet<>();
        for (Goal.Placement pl : buildResolved.placements()) if (!pl.optional()) requiredItems.add(pl.item());
        dev.playertwo.core.blueprint.Blueprints.extras(buildResolved).keySet().forEach(requiredItems::add);
        boolean requiredMissing = remaining.entrySet().stream()
                .anyMatch(o -> requiredItems.contains(o.getKey()) && inv.getOrDefault(o.getKey(), 0) < o.getValue());
        for (var e : new TreeMap<>(remaining).entrySet()) {
            int have = inv.getOrDefault(e.getKey(), 0);
            if (have >= e.getValue()) continue;
            if (requiredMissing && !requiredItems.contains(e.getKey())) continue;
            boolean othersMissing = remaining.entrySet().stream().anyMatch(o ->
                    !o.getKey().equals(e.getKey()) && inv.getOrDefault(o.getKey(), 0) < o.getValue());
            if (buildDeferred.contains(e.getKey()) && othersMissing) continue;
            // Gather what's missing through the planner, exactly like an Obtain for it.
            // A required build material that isn't here (oak logs for shelter planks,
            // run 50687676642) must fail over to the next material kind in a few tries,
            // not burn the whole shelter cap retrying one species; an optional interior
            // furnishing (chest) after the shell stands fails fast after one attempt so
            // missing timber never sends the companion starving 200 blocks from base.
            boolean optionalEntry = !requiredItems.contains(e.getKey())
                    && buildResolved.placements().stream()
                            .anyMatch(pl -> pl.optional() && pl.item().equals(e.getKey()));
            failureLimit = optionalEntry ? 1 : 3;
            PlanResult materialResult = executePlan(e.getKey(), e.getValue());
            failureLimit = 20;
            switch (materialResult) {
                case DONE -> planned = false;
                case FAILED -> {
                    planned = false;
                    String group = buildChoice.entrySet().stream()
                            .filter(c -> c.getValue().equals(e.getKey())).map(Map.Entry::getKey).findFirst().orElse(null);
                    boolean optionalOnly = !requiredItems.contains(e.getKey())
                            && buildResolved.placements().stream()
                                    .anyMatch(pl -> pl.optional() && pl.item().equals(e.getKey()));
                    if (dev.playertwo.core.blueprint.Blueprints.BED.equals(group) && !buildSkipBed) {
                        // No wool gettable here: every bed colour fails the same way, so don't
                        // try all sixteen. The hut still stands; respawn stays world spawn.
                        buildSkipBed = true;
                        body.debug("build " + b.name() + ": no bed gettable here (" + planProblem + "), building without one");
                        buildResolved = new Goal.Build(b.name(), buildResolved.placements().stream()
                                .filter(pl -> !pl.item().endsWith("_bed")).toList(), b.finish(), b.formed());
                    } else if (group == null && !buildDeferred.contains(e.getKey()) && othersMissing) {
                        // Defer once: gather the rest first, then retry this material
                        // with whatever that brought in, before giving up on it.
                        buildDeferred.add(e.getKey());
                        body.debug("build material " + e.getKey() + " deferred until other materials gathered (" + planProblem + ")");
                        continue;
                    } else if (group == null && optionalOnly && buildSkippedOptional.add(e.getKey())) {
                        body.debug("build " + b.name() + ": optional " + e.getKey() + " ungettable here (" + planProblem + "), skipping");
                        buildResolved = new Goal.Build(b.name(), buildResolved.placements().stream()
                                .filter(pl -> !(pl.optional() && pl.item().equals(e.getKey()))).toList(), b.finish(), b.formed());
                    } else if (group == null) { // an exact material (obsidian): no substitute to fall through to
                        recordProblem(planProblem);
                        ended("failed", lastProblem);
                        finish("I couldn't build the " + b.name() + ": " + planProblem + ".");
                    } else {
                        body.debug("build material " + e.getKey() + " ungettable here, trying the next kind");
                        buildTried.add(e.getKey());
                        buildResolved = null; // re-resolve without it; the anchor stays where it was
                    }
                }
                case RUNNING -> {}
            }
            return;
        }
        // The forming tool (an engineer's hammer) is gathered like a material, before placing
        // starts, so a finished cube is never left unformed for want of it. It is not consumed.
        if (b.finish() != null && body.inventory().getOrDefault(b.finish().tool(), 0) == 0) {
            switch (executePlan(b.finish().tool(), 1)) {
                case DONE -> planned = false;
                case FAILED -> {
                    planned = false;
                    recordProblem(planProblem);
                    ended("failed", lastProblem);
                    finish("I couldn't build the " + b.name() + ": " + planProblem + ".");
                }
                case RUNNING -> {}
            }
            return;
        }
        planned = false; // materials in hand; a later shortage re-plans from scratch
        buildStep(b);
    }

    /**
     * One placement tick. A single FAILED is not the end of the order: the watchdog can abort
     * the first placement tick for a wedge that happened while gathering materials (the shelter
     * runs that died 1-3 s after "Building the shelter", with most cells already placed), and
     * the body rotates to another cell on retry. Only repeated failures give up, like a plan step.
     */
    private void buildStep(Goal.Build b) {
        if (buildRemaining < 0) buildRemaining = totalRemaining(body.remainingBuild(buildResolved));
        Status st = body.build(buildResolved);
        int remainingNow = totalRemaining(body.remainingBuild(buildResolved));
        int placedDelta = Math.max(0, buildRemaining - remainingNow);
        if (placedDelta > 0) { buildRemaining = remainingNow; buildFailures = 0; }
        if (st == Status.SUCCESS) { buildFailures = 0; buildRemaining = -1; clearProblem(); finish("Built the " + b.name() + "."); }
        else if (st == Status.FAILED && ++buildFailures < 3) {
            body.debug("build " + b.name() + " attempt failed (" + buildFailures + ", placedDelta=" + placedDelta + "), retrying: " + body.problem());
        } else if (st == Status.FAILED) {
            trouble("I couldn't build the " + b.name(), "something is in the way");
            ended("failed", lastProblem);
            next();
        }
    }

    /**
     * Resolve placeholder placement items to real ones: within each preference tier the cheapest
     * planner route for the full count wins (what's carried, and the local tree species, beat
     * abstractly-cheaper material that isn't here). False if the goal was finished as unbuildable.
     */
    private boolean resolveBuild(Goal.Build b) {
        Map<String, Integer> wanted = dev.playertwo.core.blueprint.Blueprints.materials(b);
        buildChoice.clear();
        // The water channel only exists for a water wheel: resolve the rotation source first,
        // and drop channel and water entirely when a carried creative motor wins, so a motor
        // build never gathers cobblestone and a bucket it does not need.
        boolean dropChannel = false;
        if (wanted.containsKey(dev.playertwo.core.blueprint.Blueprints.ROTATION_SOURCE)) {
            if (!resolveGroup(b, dev.playertwo.core.blueprint.Blueprints.ROTATION_SOURCE,
                    wanted.get(dev.playertwo.core.blueprint.Blueprints.ROTATION_SOURCE))) return false;
            dropChannel = buildChoice.get(dev.playertwo.core.blueprint.Blueprints.ROTATION_SOURCE)
                    .equals("create:creative_motor");
        }
        for (var e : wanted.entrySet()) {
            if (buildChoice.containsKey(e.getKey())) continue;
            if (e.getKey().equals(dev.playertwo.core.blueprint.Blueprints.BED) && !buildSkipBed) {
                // A bed is only crafted from wool already in hand (or storage): hunting sheep
                // for it wandered 280 blocks from the site through string sources (run
                // 50613754799). No wool carried, no bed; respawn stays world spawn.
                Map<String, Integer> have = new HashMap<>(body.inventory());
                body.stored().forEach((k, v) -> have.merge(k, v, Integer::sum));
                boolean canBed = have.keySet().stream().anyMatch(k -> k.endsWith("_bed"))
                        || have.entrySet().stream().anyMatch(en -> en.getKey().endsWith("_wool") && en.getValue() >= 3);
                if (!canBed) {
                    buildSkipBed = true;
                    body.debug("build " + b.name() + ": no bed gettable here (no wool carried), building without one");
                    continue;
                }
            }
            if (dropChannel && (e.getKey().equals(dev.playertwo.core.blueprint.Blueprints.WATER)
                    || e.getKey().equals(dev.playertwo.core.blueprint.Blueprints.CHANNEL))) continue;
            if (dev.playertwo.core.blueprint.Blueprints.GROUPS.get(e.getKey()) == null) continue;
            if (!resolveGroup(b, e.getKey(), e.getValue())) return false;
        }
        List<Goal.Placement> placed = new ArrayList<>();
        for (Goal.Placement p : b.placements()) {
            if (p.optional() && buildSkippedOptional.contains(p.item())) continue; // a material re-resolve must not resurrect it
            if (buildSkipBed && p.item().equals(dev.playertwo.core.blueprint.Blueprints.BED)) continue;
            if (dropChannel && (p.item().equals(dev.playertwo.core.blueprint.Blueprints.WATER)
                    || p.item().equals(dev.playertwo.core.blueprint.Blueprints.CHANNEL))) continue;
            placed.add(new Goal.Placement(p.x(), p.y(), p.z(), buildChoice.getOrDefault(p.item(), p.item()), p.exact(), p.state(), p.optional()));
        }
        buildResolved = new Goal.Build(b.name(), placed, b.finish(), b.formed());
        return true;
    }

    /** Resolve one placeholder group to the cheapest gettable candidate in its first workable tier. */
    private boolean resolveGroup(Goal.Build b, String group, int count) {
        String best = null; double bestCost = Double.MAX_VALUE;
        for (List<String> tier : dev.playertwo.core.blueprint.Blueprints.GROUPS.get(group)) {
            for (String candidate : tier) {
                if (buildTried.contains(candidate)) continue;
                Plan p = planner.plan(candidate, count, body.inventory(), body.nearbyStations(), body.stored(), body.peerSpares());
                if (p.feasible() && p.cost() < bestCost - 1e-9) { bestCost = p.cost(); best = candidate; }
            }
            if (best != null) break; // a dearer tier is only for when this one can't be got at all
        }
        if (best == null && group.equals(dev.playertwo.core.blueprint.Blueprints.BED)) {
            buildSkipBed = true; // no bed route at all here: optional, like the chest
            body.debug("build " + b.name() + ": no bed gettable here, building without one");
            return true;
        }
        if (best == null) {
            recordProblem("I don't know how to get building material for the " + b.name() + " here");
            ended("failed", lastProblem);
            finish(lastProblem + ".");
            return false;
        }
        buildChoice.put(group, best);
        body.debug("build " + b.name() + ": " + group + " -> " + best);
        return true;
    }

    public static String describe(Step s) {
        if (s instanceof Step.Gather g) return "getting " + g.item() + " from " + g.source().id();
        if (s instanceof Step.Build b) return "building the " + b.build().name();
        return "making " + ((Step.Craft) s).recipe().output();
    }

    // ---- persistence --------------------------------------------------------

    public JsonObject save() {
        JsonObject o = new JsonObject(), k = new JsonObject();
        // An idle chore isn't worth resuming.
        o.add("goal", GoalCodec.toJson(idleDriven ? new Goal.Follow() : goal));
        o.add("resume", GoalCodec.toJson(resume));
        JsonArray q = new JsonArray();
        queue.forEach(g -> q.add(GoalCodec.toJson(g)));
        o.add("queue", q);
        kept.forEach(k::addProperty);
        o.add("kept", k);
        o.addProperty("schedule", schedule.name());
        return o;
    }

    public void load(JsonObject o) {
        queue.clear(); kept.clear();
        if (o.has("queue")) o.getAsJsonArray("queue").forEach(e -> GoalCodec.fromJson(e.getAsJsonObject()).ifPresent(queue::add));
        if (o.has("kept")) o.getAsJsonObject("kept").entrySet().forEach(e -> kept.put(e.getKey(), e.getValue().getAsInt()));
        if (o.has("schedule")) for (Schedule s : Schedule.values()) if (s.name().equals(o.get("schedule").getAsString())) schedule = s;
        if (o.has("goal")) GoalCodec.fromJson(o.getAsJsonObject("goal")).ifPresent(g -> start(g, false));
        if (o.has("resume")) GoalCodec.fromJson(o.getAsJsonObject("resume")).ifPresent(g -> resume = g);
    }
}
