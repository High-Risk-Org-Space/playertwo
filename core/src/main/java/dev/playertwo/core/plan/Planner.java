package dev.playertwo.core.plan;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.knowledge.*;
import java.util.*;

/**
 * Backward-chaining planner: "I want N of X" expands through recipes and world sources into an
 * ordered step list. It consumes current inventory first (the most plentiful alternative of a tag
 * slot wins), adds the stations and tools the route needs, honours the player's {@link Preferences},
 * and picks the cheapest route, discounting for what is actually nearby via {@link Availability}.
 */
public final class Planner {
    private static final int MAX_DEPTH = 16;
    private static final int MAX_ALTERNATIVES = 4;
    /**
     * Plans run on the server tick. If looking at every route takes more than the first many steps, look again taking
     * whatever works first, cheapest-looking first, for at most the second.
     */
    private static final int SEARCH_THOROUGH = 3_000, SEARCH_LIMIT = 20_000;
    /** The source id of a step that takes something out of storage or from a peer companion. */
    public static final String STORAGE = "playertwo:storage", PEER = "playertwo:peer";
    private static final double FETCH_COST = 0.1, PEER_COST = 0.05;

    private final Knowledge knowledge;
    private final AdapterRegistry adapters;
    private final Preferences prefs;
    private final ToolCatalog tools;
    private final Availability availability;

    public Planner(Knowledge knowledge, AdapterRegistry adapters) {
        this(knowledge, adapters, new Preferences(), new ToolCatalog(), Availability.NONE);
    }

    public Planner(Knowledge knowledge, AdapterRegistry adapters, Preferences prefs, ToolCatalog tools, Availability availability) {
        this.knowledge = knowledge; this.adapters = adapters; this.prefs = prefs; this.tools = tools; this.availability = availability;
    }

    private Estimates estimates; // as of the plan being made
    private Set<String> excluded = Set.of(); // "item|sourceId" pairs ruled out for the plan being made
    private Set<String> unlocked = Set.of();
    private int searched, limit;
    private boolean greedy;

    private boolean reachable(String item) { return estimates.of(item) < Double.POSITIVE_INFINITY || unlocked.contains(item); }

    private boolean goodEnough(Object found) { return greedy && found != null; }

    /** Mutable search state; copied at every branch point. */
    private static final class State {
        final Map<String, Integer> have;
        final List<Step> steps;
        final Set<String> stations;
        double cost;
        /** Remembered storage contents and peer spares not yet planned for. */
        final Map<String, Integer> stored;
        final Map<String, Integer> peerSpares;
        State(Map<String, Integer> have, List<Step> steps, Set<String> stations, double cost, Map<String, Integer> stored, Map<String, Integer> peerSpares) {
            this.have = have; this.steps = steps; this.stations = stations; this.cost = cost; this.stored = stored; this.peerSpares = peerSpares;
        }
        State copy() { return new State(new HashMap<>(have), new ArrayList<>(steps), new HashSet<>(stations), cost, new HashMap<>(stored), new HashMap<>(peerSpares)); }
    }

    public Plan plan(String item, int count, Map<String, Integer> inventory) { return plan(item, count, inventory, Set.of()); }

    /** {@code standing}: station blocks already placed in the world, usable without carrying one. */
    public Plan plan(String item, int count, Map<String, Integer> inventory, Set<String> standing) { return plan(item, count, inventory, standing, Map.of()); }

    /** {@code stored}: what remembered containers hold; fetching it is much cheaper than getting it anew. */
    public Plan plan(String item, int count, Map<String, Integer> inventory, Set<String> standing, Map<String, Integer> stored) {
        return plan(item, count, inventory, standing, stored, Map.of());
    }

    /** {@code peerSpares}: spares held by nearby companions of the same owner. */
    public Plan plan(String item, int count, Map<String, Integer> inventory, Set<String> standing, Map<String, Integer> stored, Map<String, Integer> peerSpares) {
        return plan(item, count, inventory, standing, stored, peerSpares, Set.of());
    }

    /**
     * {@code excludedSources}: "item|sourceId" pairs that already failed in the world for this goal
     * (a dead bush route to sticks where no dead bush is): plan around them instead of retrying the
     * same cheapest-on-paper source until the goal is abandoned.
     */
    public Plan plan(String item, int count, Map<String, Integer> inventory, Set<String> standing, Map<String, Integer> stored, Map<String, Integer> peerSpares, Set<String> excludedSources) {
        excluded = excludedSources;
        Set<String> standingStations = adapters.standingStations();
        State s = new State(new HashMap<>(inventory), new ArrayList<>(), new HashSet<>(), 0, new HashMap<>(stored), new HashMap<>(peerSpares));
        // Stations the companion already carries count as available.
        for (var e : inventory.entrySet()) if (e.getValue() > 0 && !standingStations.contains(e.getKey())) s.stations.add(e.getKey());
        s.stations.addAll(standing);
        Set<String> held = new HashSet<>();
        inventory.forEach((k, v) -> { if (v > 0) held.add(k); });
        stored.forEach((k, v) -> { if (v > 0) held.add(k); });
        peerSpares.forEach((k, v) -> { if (v > 0) held.add(k); });
        estimates = knowledge.derived(() -> new Estimates(knowledge, adapters));
        unlocked = estimates.unlockedBy(held);
        searched = 0; limit = SEARCH_THOROUGH; greedy = false;
        State r = obtain(item, count, s.copy(), new ArrayDeque<>(), 0);
        if (searched > limit) {
            searched = 0; limit = SEARCH_LIMIT; greedy = true;
            State quick = obtain(item, count, s, new ArrayDeque<>(), 0);
            if (quick != null) r = r == null ? quick : cheaper(r, quick);
        }
        if (r == null) return new Plan(List.of(), List.of(item), Double.MAX_VALUE);
        return new Plan(List.copyOf(r.steps), List.of(), r.cost);
    }

    /** Returns a state in which {@code count} of {@code item} have been added to (and still are in) inventory, or null. */
    private State obtain(String item, int count, State in, Deque<String> stack, int depth) {
        int have = in.have.getOrDefault(item, 0);
        if (have >= count) return in;
        if (depth > MAX_DEPTH || stack.contains(item)) return null;
        int need = count - have;
        if (!reachable(item) && in.stored.getOrDefault(item, 0) == 0 && in.peerSpares.getOrDefault(item, 0) == 0 || ++searched > limit) return null;

        State best = null;
        stack.push(item);

        int borrow = Math.min(need, in.peerSpares.getOrDefault(item, 0));
        if (borrow > 0 && prefs.allowed(item) && !excluded.contains(item + "|" + PEER)) { // a peer fetch that failed here is ruled out like any source
            State s = in.copy();
            s.peerSpares.merge(item, -borrow, Integer::sum);
            s.steps.add(new Step.Gather(item, borrow, new Source(Source.Kind.PEER, PEER, 1, PEER_COST)));
            s.cost += borrow * PEER_COST;
            s.have.merge(item, borrow, Integer::sum);
            stack.pop();
            State rest = obtain(item, count, s, stack, depth);
            stack.push(item);
            if (rest != null) best = cheaper(best, rest);
        }

        int fetch = Math.min(need, in.stored.getOrDefault(item, 0));
        if (fetch > 0 && prefs.allowed(item) && !excluded.contains(item + "|" + STORAGE)) { // storage unreachable from here (underground): gather instead of retrying the chest forever
            State s = in.copy();
            s.stored.merge(item, -fetch, Integer::sum);
            s.steps.add(new Step.Gather(item, fetch, new Source(Source.Kind.CHEST, STORAGE, 1, FETCH_COST)));
            s.cost += fetch * FETCH_COST;
            s.have.merge(item, fetch, Integer::sum);
            // Whatever storage can't cover still has to be got some other way.
            stack.pop();
            State rest = obtain(item, count, s, stack, depth);
            stack.push(item);
            if (rest != null) best = cheaper(best, rest);
        }

        if (prefs.mayGather(item)) {
            // Cheapest-looking source first, and even in greedy mode the direct routes at this
            // node are compared (bounded, estimate-pruned): first-found used to win, so sticks
            // came from mining 32 leaves (or hunting a witch) while crafting them was cheaper.
            List<Source> sources = new ArrayList<>(knowledge.sourcesFor(item));
            sources.sort(Comparator.comparingDouble(src -> Math.ceil(need / Math.max(src.yield(), 0.01)) * src.cost() * availability.factor(src)));
            int tried = 0;
            for (Source src : sources) {
                if (!prefs.allowed(src.id())) continue; // protected blocks and mobs, any source kind
                if (excluded.contains(item + "|" + src.id())) continue; // already failed here; try the next route
                if (Double.isInfinite(availability.factor(src))) continue; // would have to be grown first
                double est = Math.ceil(need / Math.max(src.yield(), 0.01)) * src.cost() * availability.factor(src);
                if (greedy && best != null && est >= best.cost - in.cost) break; // sorted: the rest look worse
                if (greedy && ++tried > MAX_ALTERNATIVES) break;
                State s = in.copy();
                int actions = (int) Math.ceil(need / Math.max(src.yield(), 0.01));
                if (src.kind() == Source.Kind.INTERACT) {
                    // The tool field names an item consumed by the interaction (bucket -> milk bucket).
                    s = obtain(src.tool(), actions, s, stack, depth + 1);
                    if (s == null) continue;
                    s.have.merge(src.tool(), -actions, Integer::sum);
                } else if (src.tool() != null) {
                    s = ensureTool(src.tool(), s, stack, depth + 1);
                    if (s == null) continue;
                }
                s.steps.add(new Step.Gather(item, need, src));
                s.cost += actions * src.cost() * availability.factor(src);
                s.have.merge(item, need, Integer::sum);
                best = cheaper(best, s);
            }
        }

        List<Recipe> recipes = knowledge.recipesFor(item);
        if (recipes.size() > 1) {
            recipes = new ArrayList<>(recipes);
            recipes.sort(Comparator.comparingDouble((Recipe r) -> estimates.of(r) * prefs.recipeBias(r.id())));
        }
        int triedRecipes = 0;
        for (Recipe r : recipes) {
            if (!prefs.recipeAllowed(r.id())) continue;
            RecipeSupport sup = adapters.supportFor(r.type());
            if (!sup.supported()) continue;
            if (greedy && best != null && estimates.of(r) * need >= best.cost - in.cost) continue; // optimistic estimate already loses
            if (greedy && ++triedRecipes > MAX_ALTERNATIVES) break;
            State s = in.copy();
            int runs = (int) Math.ceil(need / (double) r.outputCount());
            if (sup.station() != null && !s.stations.contains(sup.station())) {
                if (sup.standingOnly()) continue; // an unpowered machine we put down ourselves would do nothing
                s = obtain(sup.station(), 1, s, stack, depth + 1);
                if (s == null) continue;
                s.stations.add(sup.station());
            }
            // Held-but-not-consumed items (a knife for a cutting board): any one of them will do.
            if (s != null && !sup.requires().isEmpty()) s = ensureHeld(sup.requires(), s, stack, depth + 1);
            if (s == null) continue;
            for (Ingredient ing : r.inputs()) {
                s = obtainAny(ing, runs, s, stack, depth + 1);
                if (s == null) break;
            }
            // Furnace-style stations burn fuel; burn time varies (coal/charcoal = 8 smelts, planks = 1.5).
            if (s != null && !sup.fuel().isEmpty()) s = obtainFuel(sup.fuel(), runs, s, stack, depth + 1);
            if (s == null) continue;
            s.steps.add(new Step.Craft(r, runs, sup));
            s.cost += runs * sup.cost() * prefs.recipeBias(r.id());
            s.have.merge(item, runs * r.outputCount(), Integer::sum);
            best = cheaper(best, s);
        }

        stack.pop();
        return best;
    }

    /** In a few words, what stands in the way of an infeasible plan, or empty if unclear. */
    public String explain(String item, Map<String, Integer> inventory, Set<String> standing) {
        explainBudget = 12;
        return blocked(item, inventory, standing, new HashSet<>(), 0);
    }

    private int explainBudget;

    private String blocked(String item, Map<String, Integer> inv, Set<String> standing, Set<String> seen, int depth) {
        if (!prefs.allowed(item)) return item + " is blacklisted";
        List<Recipe> recipes = knowledge.recipesFor(item);
        if (recipes.isEmpty() && knowledge.sourcesFor(item).isEmpty()) return "I know no way to get " + item;
        if (recipes.isEmpty() && !prefs.mayGather(item)) return item + " isn't on the whitelist";
        if (recipes.isEmpty() && knowledge.sourcesFor(item).stream().allMatch(s -> Double.isInfinite(availability.factor(s))))
            return item + " has to grow, and I see none ready";
        if (!seen.add(item) || depth > 4) return "";
        for (Recipe r : recipes) {
            RecipeSupport sup = adapters.supportFor(r.type());
            if (!sup.supported()) return "I can't use " + r.type() + " recipes";
            if (sup.standingOnly() && !standing.contains(sup.station())) return "it needs a working " + sup.station() + " nearby";
            for (Ingredient ing : r.inputs()) {
                String first = ing.alternatives().isEmpty() ? null : ing.alternatives().get(0);
                if (first == null || ing.alternatives().stream().anyMatch(a -> inv.getOrDefault(a, 0) >= ing.count() || explainBudget-- > 0 && plan(a, ing.count(), inv, standing).feasible())) continue;
                String why = blocked(first, inv, standing, seen, depth + 1);
                if (!why.isEmpty()) return why;
            }
        }
        return knowledge.sourcesFor(item).isEmpty() ? "" : "I can't find the tool for " + item;
    }

    /** Make sure a tool meeting {@code requirement} (e.g. pickaxe:stone) is in inventory, crafting the cheapest one if not. */
    private State ensureTool(String requirement, State in, Deque<String> stack, int depth) {
        List<String> ok = tools.acceptable(requirement);
        if (ok.isEmpty()) return in; // "any" or unknown kind: bare hands
        for (String t : ok) if (in.have.getOrDefault(t, 0) > 0) return in;
        State best = null;
        for (String t : ok.stream().filter(this::reachable).limit(MAX_ALTERNATIVES).toList()) {
            if (goodEnough(best)) break;
            if (!prefs.allowed(t)) continue;
            State s = obtain(t, 1, in, stack, depth);
            if (s != null) best = cheaper(best, s);
        }
        return best;
    }

    /** Like a tool: one of {@code alts} must be in inventory afterwards, and stays there. */
    private State ensureHeld(List<String> alts, State in, Deque<String> stack, int depth) {
        for (String t : alts) if (in.have.getOrDefault(t, 0) > 0) return in;
        State best = null;
        for (String t : alts.stream().filter(this::reachable).limit(MAX_ALTERNATIVES).toList()) {
            if (goodEnough(best)) break;
            if (!prefs.allowed(t)) continue;
            State s = obtain(t, 1, in, stack, depth);
            if (s != null) best = cheaper(best, s);
        }
        return best;
    }

    /** Satisfy an ingredient slot with the cheapest of its alternatives, preferring plentiful held items, then preferred materials. */
    private State obtainAny(Ingredient ing, int runs, State in, Deque<String> stack, int depth) {
        int need = ing.count() * runs;
        List<String> alts = new ArrayList<>();
        for (String a : ing.alternatives()) if (prefs.allowed(a)) alts.add(a);
        if (alts.isEmpty()) return null;
        // Most plentiful first, then player preference, then name for determinism.
        alts.sort(Comparator.comparingInt((String a) -> -in.have.getOrDefault(a, 0))
                .thenComparingInt(prefs::rank).thenComparing(a -> a));

        State s = in.copy();
        int remaining = need;
        for (String a : alts) {
            int take = Math.min(remaining, s.have.getOrDefault(a, 0));
            if (take > 0) { s.have.merge(a, -take, Integer::sum); remaining -= take; }
        }
        if (remaining == 0) return s;

        // Try the best-ranked few; later alternatives only win if strictly cheaper.
        List<String> byRank = new ArrayList<>(alts);
        byRank.removeIf(a -> !reachable(a) && s.stored.getOrDefault(a, 0) == 0 && s.peerSpares.getOrDefault(a, 0) == 0);
        byRank.sort(Comparator.comparingInt(prefs::rank).thenComparingDouble(estimates::of).thenComparing(a -> a));
        State best = null;
        for (String a : byRank.subList(0, Math.min(MAX_ALTERNATIVES, byRank.size()))) {
            if (goodEnough(best)) break;
            State t = obtain(a, s.have.getOrDefault(a, 0) + remaining, s, stack, depth);
            if (t == null) continue;
            t = t.copy();
            t.have.merge(a, -remaining, Integer::sum);
            best = cheaper(best, t);
        }
        return best;
    }

    /**
     * Satisfy furnace-style fuel for {@code runs} smelting steps. Coal and charcoal smelt 8 items
     * each (1600 ticks); planks and logs smelt 1.5 items each (300 ticks).
     */
    private State obtainFuel(List<String> fuels, int runs, State in, Deque<String> stack, int depth) {
        int ticksNeeded = runs * 200;
        List<String> alts = new ArrayList<>();
        for (String a : fuels) if (prefs.allowed(a)) alts.add(a);
        if (alts.isEmpty()) return null;
        // Consume held fuel first (higher burn value first, then more plentiful).
        alts.sort(Comparator.comparingInt((String a) -> -fuelTicks(a))
                .thenComparingInt(a -> -in.have.getOrDefault(a, 0))
                .thenComparingInt(prefs::rank).thenComparing(a -> a));
        State s = in.copy();
        for (String a : alts) {
            int have = s.have.getOrDefault(a, 0);
            if (have <= 0) continue;
            int unit = fuelTicks(a);
            int take = Math.min(have, (ticksNeeded + unit - 1) / unit);
            s.have.merge(a, -take, Integer::sum);
            ticksNeeded -= take * unit;
            if (ticksNeeded <= 0) return s;
        }
        // Not enough fuel on hand: obtain one fuel type for the remaining ticks.
        final int remainingTicks = ticksNeeded;
        List<String> byRank = new ArrayList<>(alts);
        byRank.removeIf(a -> !reachable(a) && s.stored.getOrDefault(a, 0) == 0 && s.peerSpares.getOrDefault(a, 0) == 0);
        byRank.sort(Comparator.comparingInt(prefs::rank)
                .thenComparingInt(a -> hasRecipeInput(a, s.have) ? 0 : 1)
                .thenComparingDouble(a -> {
                    int unit = fuelTicks(a);
                    int need = (remainingTicks + unit - 1) / unit;
                    double est = estimates.of(a);
                    return Double.isFinite(est) ? est * need : 0;
                })
                .thenComparing(a -> a));
        State best = null;
        int tried = 0;
        for (String a : byRank) {
            if (goodEnough(best)) break;
            if (greedy && best != null && ++tried >= MAX_ALTERNATIVES) break;
            int unit = fuelTicks(a);
            int need = (remainingTicks + unit - 1) / unit;
            State t = obtain(a, s.have.getOrDefault(a, 0) + need, s, stack, depth);
            if (t == null) continue;
            t = t.copy();
            t.have.merge(a, -need, Integer::sum);
            best = cheaper(best, t);
        }
        return best;
    }

    private static int fuelTicks(String item) {
        if (item.endsWith("_planks") || item.endsWith("_log") || item.endsWith("_wood")) return 300;
        if (item.equals("minecraft:stick")) return 100;
        return 1600;
    }

    private boolean hasRecipeInput(String item, Map<String, Integer> have) {
        for (Recipe r : knowledge.recipesFor(item)) {
            boolean ok = true;
            for (Ingredient ing : r.inputs()) {
                if (ing.alternatives().stream().noneMatch(a -> have.getOrDefault(a, 0) >= ing.count())) { ok = false; break; }
            }
            if (ok) return true;
        }
        return false;
    }

    private static State cheaper(State a, State b) { return a == null || b.cost < a.cost - 1e-9 ? b : a; }
}
