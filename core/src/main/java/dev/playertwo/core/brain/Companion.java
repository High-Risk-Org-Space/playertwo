package dev.playertwo.core.brain;

import com.google.gson.*;
import dev.playertwo.core.plan.*;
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
    private Goal goal = new Goal.Follow();
    private Goal resume = new Goal.Follow(); // what Unload hands back to
    private final Deque<Goal> queue = new ArrayDeque<>();
    private boolean idleDriven;
    private boolean quickCraft; // a tool made from what's already held: no waiting for the owner to stand still
    private int quickTick;
    private Deque<Step> steps = new ArrayDeque<>();
    private boolean planned;
    private int failures;
    /** Mana resupply rounds for the current explicit order chain (bounded, see tickObtain). */
    private int manaResupplies;
    /** Gather sources ("item|sourceId") that failed for the current goal; replans route around them. */
    private final Set<String> failedSources = new HashSet<>();
    /** Machine setups already built for the current explicit order chain, so a station that still
     *  does not register as standing is not rebuilt forever. Cleared by the next explicit order. */
    private final Set<String> autoBuilt = new HashSet<>();
    private int idleJobTicks;
    private Step lastStep;
    /** Idle chores that just failed, and when (in {@link #clock}) to try them again. */
    private final Map<String, Long> givenUp = new HashMap<>();
    private long clock;
    private Settings settings = new Settings();
    /** What the owner has asked for and not yet had taken away: idle chores don't spend it. */
    private final Map<String, Integer> kept = new HashMap<>();
    private Instinct.Reflex reflex = Instinct.Reflex.NONE;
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
        // A failed order is not instantly buried under idle chores: the owner (and any
        // failure dump) gets a minute where the companion is visibly done, not wandering.
        if (result.equals("failed") && !idleDriven) idleHoldUntil = ticks + 1200;
        if (told || idleDriven || !(goal.finite() || goal instanceof Goal.GoTo || goal instanceof Goal.Farm) || goal instanceof Goal.Scan) return;
        told = true;
        int total = goal instanceof Goal.Obtain && planned ? planSize : 0;
        watcher.ended(goal, result, problem, total == 0 ? 0 : Math.min(total, total - steps.size() + 1), total, (ticks - startedAt) / 20);
    }

    public Companion(Body body, Planner planner) { this(body, planner, new Preferences()); }

    public Companion(Body body, Planner planner, Preferences prefs) { this.body = body; this.planner = planner; this.prefs = prefs; body.keep(Collections.unmodifiableMap(kept)); }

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
    private void recordProblem(String p) { lastProblem = p; lastProblemAt = ticks; }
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
        queue.add(g);
        return true;
    }

    /** Give up the current job and move on to the next. */
    public void skip() { ended("cancelled", ""); next(); }

    /** Drop one queued goal by position (GUI queue Cancel). False if there is no such entry. */
    public boolean cancelQueued(int index) {
        if (index < 0 || index >= queue.size()) return false;
        var it = queue.iterator();
        for (int i = 0; i <= index; i++) { it.next(); if (i == index) it.remove(); }
        return true;
    }

    private void next() {
        Goal g = queue.poll();
        start(g != null ? g : new Goal.Follow(), false);
    }

    private void start(Goal g, boolean idle) {
        if (g instanceof Goal.Unload && !(goal instanceof Goal.Unload)) resume = idleDriven ? new Goal.Follow() : goal;
        body.debug("goal " + g + (idle ? " (idle chore)" : ""));
        goal = g; idleDriven = idle; quickCraft = false; steps = new ArrayDeque<>(); planned = false; failures = 0; failedSources.clear();
        idleJobTicks = 0; order = null; orderTicks = 0; orderNothing = 0;
        told = false; startedAt = ticks;
    }

    public void tick() {
        ticks++;
        clock++;
        if (survive()) return;
        // Java 17 target (1.20.1): no pattern-matching switch.
        if (goal instanceof Goal.Follow) {
            if (!queue.isEmpty()) { next(); return; }
            body.followOwner(4.0);
            if (settings.autonomy == Settings.Autonomy.COMMANDED_ONLY) return;
            if (body.ownerIdleTicks() >= IDLE_AFTER_TICKS && body.unfinished() && body.tidyUp() == Status.RUNNING) return;
            Optional<Goal> tool = quickTick++ % 20 == 0 ? freeTool() : Optional.empty();
            if (tool.isPresent()) { start(tool.get(), true); quickCraft = true; }
            else if (ticks >= idleHoldUntil && body.ownerIdleTicks() >= IDLE_AFTER_TICKS) pickIdleChore().ifPresent(g -> start(g, true));
        }
        else if (goal instanceof Goal.Unload) {
            Status st = body.unload();
            if (st == Status.RUNNING) return;
            if (st == Status.SUCCESS) { kept.clear(); clearProblem(); body.say("Unloaded."); ended("done", ""); }
            else { trouble("I couldn't unload", "no container nearby, or it's full"); ended("failed", lastProblem); }
            if (queue.isEmpty() || !(resume instanceof Goal.Follow)) start(resume, false); else next();
        }
        else if (goal instanceof Goal.Stay) body.stay();
        else if (goal instanceof Goal.Refuel) once(body.refuel(), "Refuelled.", "I couldn't refuel", "nothing here to refuel, or I've no fuel for it");
        else if (goal instanceof Goal.Sacrifice s) once(body.sacrifice(s.lp()), "", "I couldn't fill the blood altar", "");
        else if (goal instanceof Goal.ChargeOrb s) once(body.chargeOrb(s.lp()), "", "I couldn't charge the blood orb", "");
        else if (goal instanceof Goal.Smeltery s) once(body.smeltery(s.empty()), "Done.", s.empty() ? "I couldn't empty the smeltery" : "I couldn't check the smeltery", "");
        else if (goal instanceof Goal.Flatten) once(body.flatten(), "Flattened.", "I couldn't flatten all of it", "");
        else if (goal instanceof Goal.Deliver d) once(body.deliver(d.item(), d.count(), d.to()), "Delivered.", "I couldn't deliver " + d.item(), "");
        else if (goal instanceof Goal.GoTo g) {
            Status st = body.goTo(g.place());
            if (st == Status.SUCCESS) { clearProblem(); ended("done", ""); start(new Goal.Stay(), false); }
            else if (st == Status.FAILED) { trouble("I couldn't get to " + g.place(), ""); ended("failed", lastProblem); next(); }
        }
        else if (goal instanceof Goal.Scan) once(body.scanStorage(), "I've had a look in the containers.", "I found no containers", "");
        else if (goal instanceof Goal.DragonFight) once(body.dragonFight(), "The dragon is down.", "I couldn't finish the dragon fight", "");
        else if (goal instanceof Goal.RespawnDragon) once(body.respawnDragon(), "The dragon is back.", "I couldn't respawn the dragon", "");
        else if (goal instanceof Goal.Enchant e) once(body.enchant(e.item(), e.enchantment()), "", "I couldn't enchant that", "");
        else if (goal instanceof Goal.Anvil a) once(body.anvil(a.item(), a.combine()), "", a.combine() ? "I couldn't combine those" : "I couldn't repair that", "");
        else if (goal instanceof Goal.Grindstone g) once(body.grindstone(g.item()), "", "I couldn't grind that down", "");
        else if (goal instanceof Goal.EncodePattern e) tickEncode(e);
        else if (goal instanceof Goal.Explore e) once(body.explore(e),
                e.kind().equals("stronghold") ? "Found where the stronghold should be." : e.kind().equals("fortress") ? "Found a fortress." : "Explored " + e.kind() + ".",
                "I couldn't finish exploring", "");
        else if (goal instanceof Goal.Farm) {
            // Nothing ripe for a while -> go back to following instead of idling at the field.
            Status st = body.farm();
            if (st != Status.FAILED) idleJobTicks = 0;
            else if (++idleJobTicks > NOTHING_TICKS) { clearProblem(); finish("Nothing left to harvest."); }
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
        else if (goal instanceof Goal.Duty) duty();
        else if (goal instanceof Goal.Build b) tickBuild(b);
        else if (goal instanceof Goal.Obtain o) {
            // An idle chore yields as soon as the owner starts moving again.
            if (idleDriven && !quickCraft && body.ownerIdleTicks() < IDLE_AFTER_TICKS / 2) {
                if (body.unfinished() && body.tidyUp() == Status.RUNNING) return; // not with a tree half down
                start(new Goal.Follow(), false); return;
            }
            tickObtain(o);
        }
    }

    /** @return true if instinct used this tick */
    private boolean survive() {
        boolean working = !(goal instanceof Goal.Follow || goal instanceof Goal.Stay) || idleDriven;
        Instinct.Reflex r = Instinct.decide(body.vitals(), working);
        if (r != reflex) { reflex = r; if (r != Instinct.Reflex.NONE) body.debug("instinct " + r); }
        // Feeding the owner only fits around following them.
        if (r == Instinct.Reflex.NONE || r == Instinct.Reflex.FEED_OWNER && !(goal instanceof Goal.Follow)) return false;
        return body.react(r) == Status.RUNNING;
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
                    once(body.encodePattern(e.item()), "", "I couldn't encode a pattern for " + e.item(),
                            "no blank pattern carried and none I can make here");
                }
                case RUNNING -> {}
            }
            return;
        }
        planned = false;
        once(body.encodePattern(e.item()), "", "I couldn't encode a pattern for " + e.item(), "");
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

    /** The inventory without tools that are about to break. */
    private Map<String, Integer> usable() {
        Set<String> worn = body.wornOut();
        if (worn.isEmpty()) return body.inventory();
        Map<String, Integer> inv = new HashMap<>(body.inventory());
        inv.keySet().removeAll(worn);
        return inv;
    }

    /** A wanted tool that can be crafted or borrowed right now from held, stored, or peer spares, without gathering in the world. */
    private Optional<Goal> freeTool() {
        var inv = usable();
        body.glanceStorage();
        Map<String, Integer> stored = body.stored();
        Map<String, Integer> peerSpares = body.peerSpares();
        if (inv.isEmpty() && stored.isEmpty() && peerSpares.isEmpty()) return Optional.empty();
        for (var w : prefs.idleWants) {
            if (!w.ordered() || w.anyOf().stream().anyMatch(this::resting) || w.anyOf().stream().anyMatch(i -> inv.getOrDefault(i, 0) >= w.stock())) continue;
            // Prefer a ready-made higher-tier tool already sitting in storage or on a peer.
            for (int idx = w.anyOf().size() - 1; idx >= 0; idx--) {
                String direct = w.anyOf().get(idx);
                if (!prefs.mayGather(direct)) continue;
                if (stored.getOrDefault(direct, 0) > 0 || peerSpares.getOrDefault(direct, 0) > 0) {
                    Map<String, Integer> have = spendable(direct);
                    have.keySet().removeAll(body.wornOut());
                    Plan p = planner.plan(direct, 1, have, body.nearbyStations(), stored, peerSpares);
                    if (isFreeToolPlan(p)) return Optional.of(new Goal.Obtain(direct, 1));
                }
            }
            String item = w.anyOf().stream().filter(prefs::mayGather).findFirst().orElse(null);
            if (item == null) continue;
            Map<String, Integer> have = spendable(item);
            have.keySet().removeAll(body.wornOut());
            Plan p = planner.plan(item, 1, have, body.nearbyStations(), stored, peerSpares);
            if (isFreeToolPlan(p)) return Optional.of(new Goal.Obtain(item, 1));
        }
        return Optional.empty();
    }

    private static boolean isFreeToolPlan(Plan p) {
        return p.feasible() && p.steps().stream().allMatch(s -> s instanceof Step.Craft
                || (s instanceof Step.Gather g && (g.source().kind() == dev.playertwo.core.knowledge.Source.Kind.CHEST
                        || g.source().kind() == dev.playertwo.core.knowledge.Source.Kind.PEER)));
    }

    private boolean resting(String item) { return givenUp.getOrDefault(item, 0L) > clock; }

    /** First the player's stock rules, then the first idle want whose stock isn't met (most-preferred item of the group). */
    private Optional<Goal> pickIdleChore() {
        if (body.scanDue()) return Optional.of(new Goal.Scan());
        body.glanceStorage();
        var inv = usable();
        Map<String, Integer> stored = body.stored();
        Map<String, Integer> peerSpares = body.peerSpares();
        for (var rule : body.stockRules().entrySet()) {
            if (inv.getOrDefault(rule.getKey(), 0) >= rule.getValue() || resting(rule.getKey())) continue;
            if (planner.plan(rule.getKey(), rule.getValue(), spendable(rule.getKey()), body.nearbyStations(), stored, peerSpares).feasible())
                return Optional.of(new Goal.Obtain(rule.getKey(), rule.getValue()));
        }
        for (var w : prefs.idleWants) {
            int have = 0;
            for (String item : w.anyOf()) have += inv.getOrDefault(item, 0);
            if (have >= w.stock() || w.anyOf().stream().anyMatch(this::resting)) continue;
            var allowed = w.anyOf().stream().filter(prefs::mayGather);
            String target;
            if (w.byPickaxe()) {
                boolean pick = inv.entrySet().stream().anyMatch(e -> e.getValue() > 0 && e.getKey().endsWith("_pickaxe"));
                var list = allowed.toList();
                target = list.isEmpty() ? null : list.get(pick ? 0 : list.size() - 1);
            } else if (w.ordered()) {
                // A ready-made higher-tier tool in storage or on a peer beats crafting the first tier:
                // otherwise an interrupted free-tool fetch turns into wandering off to make a wooden one.
                var list = allowed.toList();
                target = null;
                for (int i = list.size() - 1; i >= 0 && target == null; i--)
                    if (stored.getOrDefault(list.get(i), 0) > 0 || peerSpares.getOrDefault(list.get(i), 0) > 0) target = list.get(i);
                if (target == null && !list.isEmpty()) target = list.get(0);
            } else target = allowed.min(Comparator.comparingInt(prefs::rank)).orElse(null);
            if (target == null) continue;
            return Optional.of(new Goal.Obtain(target, body.inventory().getOrDefault(target, 0) + (w.stock() - have)));
        }
        return Optional.empty();
    }

    private void finish(String msg) {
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
            if (!w.anyOf().contains(o.item()) || w.ordered() || w.byPickaxe()) continue;
            int have = 0;
            for (String item : w.anyOf()) have += inv.getOrDefault(item, 0);
            String best = o.item(); double bestCost = Double.MAX_VALUE;
            for (String item : w.anyOf().stream().filter(prefs::mayGather).sorted(Comparator.comparingInt(prefs::rank)).toList()) {
                Plan p = planner.plan(item, inv.getOrDefault(item, 0) + 1, inv);
                if (p.feasible() && p.cost() < bestCost - 1e-9) { bestCost = p.cost(); best = item; }
            }
            if (best.equals(o.item())) return o;
            body.debug("retarget idle " + o.item() + " -> " + best);
            Goal.Obtain n = new Goal.Obtain(best, inv.getOrDefault(best, 0) + Math.max(1, w.stock() - have));
            start(n, true);
            return n;
        }
        return o;
    }

    private void tickObtain(Goal.Obtain o) {
        if (idleDriven && (!planned || ++retargetTick % 100 == 0)) { o = retargetIdle(o); }
        switch (executePlan(o.item(), o.count())) {
            case DONE -> {
                if (!idleDriven) kept.merge(o.item(), o.count(), Math::max);
                if (!idleDriven || ticks - lastProblemAt >= 600) clearProblem();
                finish("Got " + o.count() + " " + o.item() + ".");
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
                if (idleDriven) givenUp.put(o.item(), clock + 20 * 30);
                recordProblem(planProblem);
                ended("failed", lastProblem);
                finish(lastProblem + ".");
            }
            case RUNNING -> {}
        }
    }

    private enum PlanResult { RUNNING, DONE, FAILED }
    /** The Step.Build whose site the body has anchored, by identity, so it anchors once. */
    private Step buildStep;
    /** Why {@link #executePlan} last gave up, in words for the owner. */
    private String planProblem = "";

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
            Plan p = planner.plan(item, count, idleDriven ? spendable(item) : body.inventory(), body.nearbyStations(), body.stored(), body.peerSpares(), failedSources);
            if (!p.feasible()) {
                if (tryAutoBuildStation(item)) return PlanResult.RUNNING;
                String why = planner.explain(item, body.inventory(), body.nearbyStations());
                planProblem = "I don't know how to get " + item + " here" + (why.isEmpty() ? "" : ": " + why);
                return PlanResult.FAILED;
            }
            steps = new ArrayDeque<>(p.steps());
            planSize = steps.size();
            planned = true;
            body.debug("plan for " + count + "x " + item + ": " + p.steps().size() + " steps, cost " + Math.round(p.cost()) + " " + p.steps());
        }
        Step s = steps.peek();
        if (s == null) { planned = false; return PlanResult.RUNNING; } // re-plan against real inventory
        if (s != lastStep) { lastStep = s; body.debug("step " + s); }
        Status st;
        if (s instanceof Step.Gather g) st = body.gather(g.item(), g.count(), g.source());
        else if (s instanceof Step.Build b) {
            // The structure goes up where the companion stands now that its materials are in
            // hand; the body anchors it there once, then places a cell a tick like a build order.
            if (buildStep != s) { buildStep = s; body.beginBuild(b.build()); }
            st = body.build(b.build());
        } else st = body.craft(((Step.Craft) s).recipe(), ((Step.Craft) s).runs(), ((Step.Craft) s).support());
        if (st != Status.RUNNING) body.debug("step " + st + ": " + s);
        if (st == Status.SUCCESS) {
            steps.poll(); failures = 0;
            // Felling a whole tree or ore vein yields more than one step asked for: re-plan so we don't gather it again.
            if (s instanceof Step.Gather g && steps.stream().anyMatch(next -> next instanceof Step.Gather g2 && g2.item().equals(g.item())))
                planned = false;
        }
        else if (st == Status.FAILED) {
            // A build step that failed part-way (wedged in a structure's gap, say) retries
            // finishing the same structure before any replan: replanning against the
            // half-built station standing nearby would skip the unfinished cells and
            // plan the craft against a structure that cannot run it (arena run
            // 50910470689: alfheim portal missing its west pool, craft waiting on it).
            if (s instanceof Step.Build && ++failures < 3) {
                body.debug("build step failed, retrying the same structure: " + body.problem());
                return PlanResult.RUNNING;
            }
            planned = false;
            // A gather source that failed here (none in sight, unreachable) is ruled out and the
            // next plan takes another route; only repeated failures with no new route give up.
            boolean newRoute = s instanceof Step.Gather g && failedSources.add(g.item() + "|" + g.source().id());
            if (newRoute) body.debug("gather source failed, replanning without " + ((Step.Gather) s).source().id() + " for " + ((Step.Gather) s).item());
            if (++failures < (newRoute ? 8 : 3)) return PlanResult.RUNNING;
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

    /** The build order being worked on (by identity: resuming the same order keeps its anchor and material). */
    private Goal.Build buildSeen;
    /** The same order with placeholder items resolved to real ones; null while choosing. */
    private Goal.Build buildResolved;
    /** Placeholder group -> the item chosen for it, so a gathering failure can fall through to the next tier. */
    private final Map<String, String> buildChoice = new HashMap<>();
    /** Materials already tried for this build and found ungettable here. */
    private final Set<String> buildTried = new HashSet<>();

    private void tickBuild(Goal.Build b) {
        if (buildSeen != b) {
            buildSeen = b; buildResolved = null; buildChoice.clear(); buildTried.clear();
            planned = false; failures = 0;
            body.beginBuild(b);
        }
        if (buildResolved == null && !resolveBuild(b)) return; // resolveBuild finishes the goal if no material is gettable
        Map<String, Integer> remaining = body.remainingBuild(buildResolved);
        if (remaining.isEmpty()) {
            // Let the body finish up first (step out of a shelter it built around itself, or
            // hammer a cube into a machine). A cube already formed needs no tool; one still
            // waiting to be formed does, so a missing tool is gathered, not a failure.
            Status st = body.build(buildResolved);
            if (st == Status.SUCCESS) { clearProblem(); finish("Built the " + b.name() + "."); }
            else if (st == Status.FAILED) {
                if (b.finish() != null && body.inventory().getOrDefault(b.finish().tool(), 0) == 0
                        && executePlan(b.finish().tool(), 1) != PlanResult.FAILED) return;
                trouble("I couldn't build the " + b.name(), "something is in the way");
                ended("failed", lastProblem);
                next();
            }
            return;
        }
        Map<String, Integer> inv = body.inventory();
        for (var e : new TreeMap<>(remaining).entrySet()) {
            int have = inv.getOrDefault(e.getKey(), 0);
            if (have >= e.getValue()) continue;
            // Gather what's missing through the planner, exactly like an Obtain for it.
            switch (executePlan(e.getKey(), e.getValue())) {
                case DONE -> planned = false;
                case FAILED -> {
                    planned = false;
                    String group = buildChoice.entrySet().stream()
                            .filter(c -> c.getValue().equals(e.getKey())).map(Map.Entry::getKey).findFirst().orElse(null);
                    if (group == null) { // an exact material (obsidian): no substitute to fall through to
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
        Status st = body.build(buildResolved);
        if (st == Status.SUCCESS) { clearProblem(); finish("Built the " + b.name() + "."); }
        else if (st == Status.FAILED) {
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
            if (dropChannel && (e.getKey().equals(dev.playertwo.core.blueprint.Blueprints.WATER)
                    || e.getKey().equals(dev.playertwo.core.blueprint.Blueprints.CHANNEL))) continue;
            if (dev.playertwo.core.blueprint.Blueprints.GROUPS.get(e.getKey()) == null) continue;
            if (!resolveGroup(b, e.getKey(), e.getValue())) return false;
        }
        List<Goal.Placement> placed = new ArrayList<>();
        for (Goal.Placement p : b.placements()) {
            if (dropChannel && (p.item().equals(dev.playertwo.core.blueprint.Blueprints.WATER)
                    || p.item().equals(dev.playertwo.core.blueprint.Blueprints.CHANNEL))) continue;
            placed.add(new Goal.Placement(p.x(), p.y(), p.z(), buildChoice.getOrDefault(p.item(), p.item()), p.exact(), p.state()));
        }
        buildResolved = new Goal.Build(b.name(), placed, b.finish());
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
