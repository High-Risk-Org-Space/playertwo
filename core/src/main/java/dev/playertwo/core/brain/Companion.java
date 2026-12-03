package dev.playertwo.core.brain;

import dev.playertwo.core.plan.*;
import java.util.*;

/**
 * Shared brain: holds the current goal, plans it, and drives the {@link Body} one step per tick.
 * Platform layers call {@link #tick()} every game tick and {@link #setGoal} from chat/commands.
 * <p>
 * When following and the owner has been still for a while, the companion does idle chores from
 * {@link Preferences#idleWants} (by default: punch trees until it holds a stack of logs). Any
 * explicit command immediately replaces the chore.
 */
public final class Companion {
    /** Owner stationary this long (ticks) before the companion starts idle work. */
    public static final int IDLE_AFTER_TICKS = 100;

    private final Body body;
    private final Planner planner;
    private final Preferences prefs;
    private Goal goal = new Goal.Follow();
    private Goal resume = new Goal.Follow(); // what Unload hands back to
    private boolean idleDriven;
    private boolean quickCraft; // a tool made from what's already held: no waiting for the owner to stand still
    private int quickTick;
    private Deque<Step> steps = new ArrayDeque<>();
    private boolean planned;
    private int failures;
    private int farmIdle;
    private Step lastStep;
    private Settings settings = new Settings();
    /** What the owner has asked for and not yet had taken away: idle chores don't spend it. */
    private final Map<String, Integer> kept = new HashMap<>();

    public Companion(Body body, Planner planner) { this(body, planner, new Preferences()); }

    public Companion(Body body, Planner planner, Preferences prefs) { this.body = body; this.planner = planner; this.prefs = prefs; body.keep(Collections.unmodifiableMap(kept)); }

    public void settings(Settings s) { this.settings = s; }

    public Goal goal() { return goal; }
    public boolean idleDriven() { return idleDriven; }

    /** Explicit command: replaces whatever the companion was doing, including idle chores. */
    public void setGoal(Goal g) { start(g, false); }

    private void start(Goal g, boolean idle) {
        if (g instanceof Goal.Unload && !(goal instanceof Goal.Unload)) resume = goal;
        body.debug("goal " + g + (idle ? " (idle chore)" : ""));
        goal = g; idleDriven = idle; quickCraft = false; steps = new ArrayDeque<>(); planned = false; failures = 0;
    }

    public void tick() {
        // Java 17 target (1.20.1): no pattern-matching switch.
        if (goal instanceof Goal.Follow) {
            body.followOwner(4.0);
            if (settings.autonomy == Settings.Autonomy.COMMANDED_ONLY) return;
            Optional<Goal> tool = quickTick++ % 20 == 0 ? freeTool() : Optional.empty();
            if (tool.isPresent()) { start(tool.get(), true); quickCraft = true; }
            else if (body.ownerIdleTicks() >= IDLE_AFTER_TICKS) pickIdleChore().ifPresent(g -> start(g, true));
        }
        else if (goal instanceof Goal.Unload) {
            Status st = body.unload();
            if (st == Status.SUCCESS) { kept.clear(); body.say("Unloaded."); start(resume, false); }
            else if (st == Status.FAILED) { body.say("I couldn't unload (no container nearby, or it's full)."); start(resume, false); }
        }
        else if (goal instanceof Goal.Stay) body.stay();
        else if (goal instanceof Goal.Refuel) {
            Status st = body.refuel();
            if (st != Status.RUNNING) { body.say(st == Status.SUCCESS ? "Refuelled." : "Nothing here to refuel, or I've no fuel for it."); start(new Goal.Follow(), false); }
        }
        else if (goal instanceof Goal.Flatten) {
            Status st = body.flatten();
            if (st != Status.RUNNING) { body.say(st == Status.SUCCESS ? "Flattened." : "I couldn't flatten all of it."); start(new Goal.Follow(), false); }
        }
        else if (goal instanceof Goal.Farm) {
            // Nothing ripe for a while -> go back to following instead of idling at the field.
            if (body.farm() == Status.FAILED && ++farmIdle > 200) { farmIdle = 0; body.say("Nothing left to harvest."); start(new Goal.Follow(), false); }
        }
        else if (goal instanceof Goal.Obtain o) {
            // An idle chore yields as soon as the owner starts moving again.
            if (idleDriven && !quickCraft && body.ownerIdleTicks() < IDLE_AFTER_TICKS / 2) { start(new Goal.Follow(), false); return; }
            tickObtain(o);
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

    /** A wanted tool that can be crafted right now from what's held, without gathering anything. */
    private Optional<Goal> freeTool() {
        var inv = body.inventory();
        if (inv.isEmpty()) return Optional.empty();
        for (var w : prefs.idleWants) {
            if (!w.ordered() || w.anyOf().stream().anyMatch(i -> inv.getOrDefault(i, 0) >= w.stock())) continue;
            String item = w.anyOf().stream().filter(prefs::mayGather).findFirst().orElse(null);
            if (item == null) continue;
            Plan p = planner.plan(item, 1, spendable(item), body.nearbyStations());
            if (p.feasible() && p.steps().stream().allMatch(s -> s instanceof Step.Craft)) return Optional.of(new Goal.Obtain(item, 1));
        }
        return Optional.empty();
    }

    /** First idle want whose stock isn't met; targets the most-preferred item of the group. */
    private Optional<Goal> pickIdleChore() {
        var inv = body.inventory();
        for (var w : prefs.idleWants) {
            int have = 0;
            for (String item : w.anyOf()) have += inv.getOrDefault(item, 0);
            if (have >= w.stock()) continue;
            var allowed = w.anyOf().stream().filter(prefs::mayGather);
            String target;
            if (w.byPickaxe()) {
                boolean pick = inv.entrySet().stream().anyMatch(e -> e.getValue() > 0 && e.getKey().endsWith("_pickaxe"));
                var list = allowed.toList();
                target = list.isEmpty() ? null : list.get(pick ? 0 : list.size() - 1);
            } else target = (w.ordered() ? allowed.findFirst() : allowed.min(Comparator.comparingInt(prefs::rank))).orElse(null);
            if (target == null) continue;
            return Optional.of(new Goal.Obtain(target, inv.getOrDefault(target, 0) + (w.stock() - have)));
        }
        return Optional.empty();
    }

    private void finish(String msg) {
        if (!idleDriven) body.say(msg);
        start(new Goal.Follow(), false);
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
        if (body.inventory().getOrDefault(o.item(), 0) >= o.count()) {
            if (body.tidyUp() == Status.RUNNING) return; // finish the tree, take scaffolding down
            if (!idleDriven) kept.merge(o.item(), o.count(), Math::max);
            finish("Got " + o.count() + " " + o.item() + "."); return;
        }
        if (!planned) {
            Plan p = planner.plan(o.item(), o.count(), idleDriven ? spendable(o.item()) : body.inventory(), body.nearbyStations());
            if (!p.feasible()) { finish("I don't know how to get " + o.item() + " here."); return; }
            steps = new ArrayDeque<>(p.steps());
            planned = true;
            body.debug("plan for " + o.count() + "x " + o.item() + ": " + p.steps().size() + " steps, cost " + Math.round(p.cost()) + " " + p.steps());
        }
        Step s = steps.peek();
        if (s == null) { planned = false; return; } // re-plan against real inventory
        if (s != lastStep) { lastStep = s; body.debug("step " + s); }
        Status st = s instanceof Step.Gather g
                ? body.gather(g.item(), g.count(), g.source())
                : body.craft(((Step.Craft) s).recipe(), ((Step.Craft) s).runs(), ((Step.Craft) s).support());
        if (st != Status.RUNNING) body.debug("step " + st + ": " + s);
        if (st == Status.SUCCESS) { steps.poll(); failures = 0; }
        else if (st == Status.FAILED && ++failures >= 3) finish("I'm stuck on " + o.item() + ".");
        else if (st == Status.FAILED) planned = false;
    }
}
