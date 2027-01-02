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
    // Iterative deepening, not a depth table: start shallow (prunes tangled
    // graphs on the server tick), double only when the depth bound was hit
    // and the searched-node resource limit was not exhausted. A deep
    // legitimate chain searches few nodes; a tangled infeasible search
    // exhausts nodes first and never deepens. Cycle detection and the named
    // search bound remain the hard limits.
    private static final int DEPTH_START = 16, DEPTH_MAX = 256;
    private int depthLimit = DEPTH_START;
    private boolean depthBoundHit;
    private static final int MAX_ALTERNATIVES = 4;
    /**
     * Plans run on the server tick. If looking at every route takes more than the first many steps, look again taking
     * whatever works first, cheapest-looking first, for at most the second.
     */
    private static final int SEARCH_THOROUGH = 3_000, SEARCH_LIMIT = 20_000;
    /** The source id of a step that takes something out of storage or from a peer companion. */
    public static final String STORAGE = "playertwo:storage", PEER = "playertwo:peer";
    private static final double FETCH_COST = 0.1, PEER_COST = 0.05;
    private static final double UNSEEN_SEARCH_BASE_COST = 3.0;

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

    private Estimates estimates; // structural reachability (Availability.NONE), cached on Knowledge
    private Estimates rankEstimates; // availability-weighted estimates propagated through recipes
    private Set<String> excluded = Set.of(); // "item|kind|sourceId" pairs ruled out for the plan being made
    private Set<String> standingNow = Set.of(); // stations already standing for the plan being made
    private Set<String> unlocked = Set.of();
    private int searched, limit;
    private boolean greedy;
    private String boundReason;

    /**
     * Members of a tag: registry tags from Knowledge ("#minecraft:logs"), plus tool tags
     * from the same catalog gather requirements use ("#playertwo:tool/pickaxe",
     * "#playertwo:tool/pickaxe/stone" for stone tier or better).
     */
    /** The tool catalog requirements and stocking assess against. */
    public ToolCatalog toolCatalog() { return tools; }

    public List<String> tagItems(String tag) {
        if (tag.startsWith("#playertwo:tool/")) {
            String[] p = tag.substring("#playertwo:tool/".length()).split("/");
            return tools.acceptable(p[0] + (p.length > 1 ? ":" + p[1] : ""));
        }
        return knowledge.tagItems(tag);
    }

    /** The member the planner would work on, and its ordinary plan. */
    public record AnyPlan(String item, Plan plan) {}

    /**
     * Plan for {@code stock} of any of {@code items} in total (what is held of every member
     * counts): the cheapest member by the same plan cost an explicit order would use, so
     * idle work follows the trees in view instead of a hardcoded species.
     */
    public Optional<AnyPlan> planAny(List<String> items, int stock, Map<String, Integer> inventory,
                                     Set<String> standing, Map<String, Integer> stored, Map<String, Integer> peerSpares) {
        int have = items.stream().mapToInt(i -> inventory.getOrDefault(i, 0)).sum();
        if (have >= stock) return Optional.empty();
        AnyPlan best = null;
        // planAny runs on the server tick (idle retargeting): a pathological member
        // search must not hold the tick hostage (watchdog crash, run 50795844914).
        long deadline = System.nanoTime() + 500_000_000L;
        for (String item : items.stream().filter(prefs::mayGather)
                // Held first; otherwise tag order (tool catalog is weakest tier first).
                // Preference rank must not break ties here: "stone" is a preferred material
                // prefix, which made stone tools beat wooden ones in the first idle want.
                .sorted(Comparator.<String>comparingInt(i -> -inventory.getOrDefault(i, 0))).limit(12).toList()) {
            if (best != null && System.nanoTime() > deadline) break;
            Plan p = plan(item, inventory.getOrDefault(item, 0) + (stock - have), inventory, standing, stored, peerSpares);
            if (p.feasible() && (best == null || p.cost() < best.plan().cost() - 1e-9)) best = new AnyPlan(item, p);
        }
        return Optional.ofNullable(best);
    }

    private boolean reachable(String item) { return estimates.of(item) < Double.POSITIVE_INFINITY || unlocked.contains(item); }

    private boolean goodEnough(Object found) { return greedy && found != null; }

    /** Mutable search state; copied at every branch point. */
    private static final class State {
        final Map<String, Integer> have;
        final List<Step> steps;
        final Set<String> stations;
        /** Stations whose setup materials are already gathered for this plan (they come back on teardown). */
        final Set<String> setups;
        /** Stations whose structure this branch is already gathering materials for: building one
         *  must not recurse into needing itself (blank runes are made on the altar they upgrade). */
        final Set<String> building;
        double cost;
        /** Remembered storage contents and peer spares not yet planned for. */
        final Map<String, Integer> stored;
        final Map<String, Integer> peerSpares;
        State(Map<String, Integer> have, List<Step> steps, Set<String> stations, double cost, Map<String, Integer> stored, Map<String, Integer> peerSpares) {
            this(have, steps, stations, cost, stored, peerSpares, new HashSet<>(), new HashSet<>());
        }
        State(Map<String, Integer> have, List<Step> steps, Set<String> stations, double cost, Map<String, Integer> stored, Map<String, Integer> peerSpares, Set<String> setups, Set<String> building) {
            this.have = have; this.steps = steps; this.stations = stations; this.cost = cost; this.stored = stored; this.peerSpares = peerSpares; this.setups = setups; this.building = building;
        }
        State copy() { return new State(new HashMap<>(have), new ArrayList<>(steps), new HashSet<>(stations), cost, new HashMap<>(stored), new HashMap<>(peerSpares), new HashSet<>(setups), new HashSet<>(building)); }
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
     * {@code excludedSources}: "item|kind|sourceId" pairs that already failed in the world for this goal
     * (a dead bush route to sticks where no dead bush is): plan around them instead of retrying the
     * same cheapest-on-paper source until the goal is abandoned.
     */
    public Plan plan(String item, int count, Map<String, Integer> inventory, Set<String> standing, Map<String, Integer> stored, Map<String, Integer> peerSpares, Set<String> excludedSources) {
        excluded = excludedSources;
        standingNow = standing;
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
        rankEstimates = availability == Availability.NONE ? estimates : new Estimates(knowledge, adapters, availability);
        unlocked = estimates.unlockedBy(held);
        searched = 0; limit = SEARCH_THOROUGH; greedy = false; boundReason = null;
        depthLimit = DEPTH_START; depthBoundHit = false;
        State r = obtain(item, count, s.copy(), new ArrayDeque<>(), 0);
        while (r == null && depthBoundHit && searched <= limit && depthLimit < DEPTH_MAX) {
            depthLimit *= 2; depthBoundHit = false; boundReason = null; searched = 0;
            r = obtain(item, count, s.copy(), new ArrayDeque<>(), 0);
        }
        if (searched > limit) {
            searched = 0; limit = SEARCH_LIMIT; greedy = true;
            State quick = obtain(item, count, s, new ArrayDeque<>(), 0);
            if (quick != null) r = r == null ? quick : cheaper(r, quick);
        }
        if (r == null) {
            String why = boundReason != null ? boundReason : cycleFrom(item, new ArrayDeque<>(), new HashSet<>());
            return new Plan(List.of(), List.of(why == null ? item : item + " (" + why + ")"), Double.MAX_VALUE);
        }
        return new Plan(consolidate(r.steps), List.of(), r.cost);
    }

    /** Cost of gathering {@code actions} units from {@code src}; unseen search trips pay at least
     *  {@link #UNSEEN_SEARCH_BASE_COST} on the trip itself rather than discounting by 0-hardness break cost. */
    static double gatherCost(Source src, int actions, double factor, Availability availability) {
        if (Double.isInfinite(factor)) return Double.POSITIVE_INFINITY;
        boolean unseenSearch = availability != Availability.NONE
                && src.kind() == Source.Kind.BLOCK
                && src.search() != Source.Search.SEEN
                && !availability.seen(src);
        double firstAction = unseenSearch ? Math.max(src.cost(), UNSEEN_SEARCH_BASE_COST) : src.cost();
        return (firstAction + Math.max(0, actions - 1) * src.cost()) * factor;
    }

    /** Returns a state in which {@code count} of {@code item} have been added to (and still are in) inventory, or null. */
    private State obtain(String item, int count, State in, Deque<String> stack, int depth) {
        int have = in.have.getOrDefault(item, 0);
        if (have >= count) return in;
        if (stack.contains(item)) { boundReason = "cyclic production: " + String.join(" -> ", stack) + " -> " + item; return null; }
        if (depth > depthLimit) {
            depthBoundHit = true;
            boundReason = "planner depth bound " + depthLimit + " reached at " + item;
            return null;
        }
        int need = count - have;
        if (++searched > limit) { boundReason = "planner search bound " + limit + " reached at " + item; return null; }
        if (!reachable(item) && in.stored.getOrDefault(item, 0) == 0 && in.peerSpares.getOrDefault(item, 0) == 0) return null;

        State best = null;
        stack.push(item);

        int borrow = Math.min(need, in.peerSpares.getOrDefault(item, 0));
        if (borrow > 0 && prefs.allowed(item) && !excluded.contains(item + "|PEER|" + PEER)) { // a peer fetch that failed here is ruled out like any source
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
        if (fetch > 0 && prefs.allowed(item) && !excluded.contains(item + "|CHEST|" + STORAGE)) { // storage unreachable from here (underground): gather instead of retrying the chest forever
            State s = in.copy();
            s.stored.merge(item, -fetch, Integer::sum);
            double fetchCost = availability.fetchCost(item);
            s.steps.add(new Step.Gather(item, fetch, new Source(Source.Kind.CHEST, STORAGE, 1, fetchCost)));
            // Distance walk is paid once per chest trip, plus minor per-item handling.
            s.cost += fetchCost + (fetch - 1) * 0.1;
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
            sources.sort(Comparator.comparingDouble(src -> gatherCost(
                    src, (int) Math.ceil(need / Math.max(src.yield(), 0.01)),
                    Availability.effectiveFactor(src, sources, availability), availability)));
            int tried = 0;
            for (Source src : sources) {
                if (!prefs.allowed(src.id())) continue; // protected blocks and mobs, any source kind
                // A generated ore is not refused merely because none was in sight or one
                // branch came up empty: dig to its worldgen level and branch mine,
                // relocating as needed. But an exclusion earned by prospecting out of
                // the work area (nether gold ore in the overworld, issue #68) must switch
                // routes when another source exists; ignoring it replanned the same
                // hopeless dig forever. Only when every source is excluded does the
                // prospectable route stay available, so diamond is never unknowable
                // (runs 50678094670, 50678982063).
                boolean anyUnexcluded = sources.stream().anyMatch(o ->
                        !excluded.contains(item + "|" + o.kind() + "|" + o.id()));
                if (excluded.contains(item + "|" + src.kind() + "|" + src.id())
                        && (!src.prospectable() || anyUnexcluded)) continue;
                double factor = Availability.effectiveFactor(src, sources, availability);
                if (Double.isInfinite(factor)) continue;
                double est = gatherCost(src, (int) Math.ceil(need / Math.max(src.yield(), 0.01)), factor, availability);
                if (greedy && best != null && est >= best.cost - in.cost) break; // sorted: the rest look worse
                if (greedy && ++tried > MAX_ALTERNATIVES) break;
                State s = in.copy();
                int actions = (int) Math.ceil(need / Math.max(src.yield(), 0.01));
                if (src.kind() == Source.Kind.GROW) {
                    // Seed is revolving: harvest returns seed and the executor
                    // replants, so one seed grows any amount sequentially.
                    // Demanding one seed per wanted item upfront sent the
                    // companion searching grass/fern for 2 extra seeds while
                    // holding 3, instead of planting (wheat arena 51448994276).
                    s = obtain(src.tool(), 1, s, stack, depth + 1);
                    if (s == null) continue;
                } else if (src.kind() == Source.Kind.INTERACT && !src.toolConsumed()) {
                    // Retained tool (shears on a sheep): sampled interaction leaves it
                    // in hand, so it is equipment ensured once, never one per action
                    // (8 wool demanded ~4 shears before this fact existed).
                    s = ensureHeld(java.util.List.of(src.tool()), s, stack, depth + 1);
                    if (s == null) continue;
                } else if (src.kind() == Source.Kind.INTERACT || src.kind() == Source.Kind.RANCH) {
                    // The tool field names an item consumed by the interaction (bucket -> milk
                    // bucket; breeding food -> a grown surplus animal to butcher).
                    s = obtain(src.tool(), actions, s, stack, depth + 1);
                    if (s == null) continue;
                    s.have.merge(src.tool(), -actions, Integer::sum);
                } else if (src.kind() == Source.Kind.MOB && (src.tool() != null || src.armour() != null)) {
                    // Equipment adequacy for the prey, declared on the source from the
                    // mob's traits (hostile/damage/health): a sword, not fists, for a
                    // hunt, and an armour set before a dangerous mob (enderman tier).
                    // Ensured through the same tool machinery as a block gather, so
                    // crafting/fetching the kit is ordinary planner work.
                    if (src.armour() != null && !skipArmourPrep(src, s)) {
                        s = ensureArmour(src.armour(), s, stack, depth + 1);
                        if (s == null) continue;
                    }
                    if (src.tool() != null) {
                        s = ensureTool(src.tool(), s, stack, depth + 1, false);
                        if (s == null) continue;
                    }
                } else if (src.kind() == Source.Kind.BLOCK && (src.tool() != null || src.prospectable())) {
                    // Equipment adequacy is about the method, not only the drop: a
                    // prospectable gather searches by branch-mining host rock, which
                    // needs a pickaxe even when the block itself (gravel for flint)
                    // drops by hand. Without this the arrow plan sent the companion
                    // to hand-dig deepslate at y=2 for a whole milestone with no
                    // pickaxe at all (segment run 51159226906).
                    boolean digging = !availability.seen(src) && (src.prospectable() || availability.factor(src) > 1.5);
                    if (src.prospectable() && (src.tool() == null || !src.tool().startsWith("pickaxe"))) {
                        s = ensureTool("pickaxe:stone", s, stack, depth + 1, digging);
                        if (s == null) continue;
                    }
                    if (src.tool() != null) {
                        s = ensureTool(src.tool(), s, stack, depth + 1, digging);
                        if (s == null) continue;
                    }
                }
                // Step readiness, every source kind: held equipment alternatives
                // ensured storage-first (chest fetch is an ordinary obtain step)
                // before execution; the executor never special-cases equipment.
                // Cast buckets are for unseen obsidian (lava + water). Seen
                // obsidian is mined with a diamond pickaxe; requiring a bucket
                // first sent the plan off to gather logs and never mine the
                // obsidian in front of it (get 10 obsidian / portal frame).
                boolean castUnseen = src.search() == Source.Search.CAST && !availability.seen(src);
                if (!src.requires().isEmpty() && (src.search() != Source.Search.CAST || castUnseen)) {
                    s = ensureHeld(src.requires(), s, stack, depth + 1);
                    if (s == null) continue;
                }
                s.steps.add(new Step.Gather(item, need, src));
                s.cost += gatherCost(src, actions, factor, availability);
                s.have.merge(item, need, Integer::sum);
                best = cheaper(best, s);
            }
        }

        List<Recipe> recipes = knowledge.recipesFor(item);
        if (recipes.size() > 1) {
            recipes = new ArrayList<>(recipes);
            recipes.sort(Comparator.comparingDouble((Recipe r) -> rankEstimates.of(r) * prefs.recipeBias(r.id())));
        }
        int triedRecipes = 0;
        for (Recipe r : recipes) {
            if (!prefs.recipeAllowed(r.id())) continue;
            RecipeSupport sup = adapters.supportFor(r.type());
            if (!sup.supported()) continue;
            if (greedy && best != null && Math.min(estimates.of(r), rankEstimates.of(r)) * need >= best.cost - in.cost) continue; // optimistic estimate already loses
            if (greedy && ++triedRecipes > MAX_ALTERNATIVES) break;
            State s = in.copy();
            // A run may make the wanted item beside its main result (sulfuric acid cells
            // beside the distillation tower's diesel): runs follow that yield, not the main one.
            int perRun = r.output().equals(item) ? r.outputCount()
                    : r.extraOutputs().stream().filter(e -> e.alternatives().contains(item))
                            .mapToInt(Ingredient::count).findFirst().orElse(r.outputCount());
            int runs = (int) Math.ceil(need / (double) Math.max(1, perRun));
            // A pedestal station standing without its pedestals is not a working station
            // for a recipe with pedestal inputs: the altar alone plans fine and then fails
            // at use time with no ring to set inputs on. Treat it as not standing, so the
            // layout below builds the ring around it (or the route is refused where no
            // layout is known). A centre-only recipe (a source gem in an imbuement
            // chamber: the amethyst goes in the chamber, nothing on pedestals) needs no
            // ring, and refusing it left a built, fuelled source setup unused (#87).
            String pedestal = adapters.pedestal(r.type());
            boolean ringNeeded = pedestal != null && r.inputs().size() > 1;
            // A gas-fed station standing without its supply chain (a purification chamber
            // with no separator feeding it oxygen) is not a working station either: it
            // plans fine and then fails at use time. The supply blocks must stand nearby,
            // like a pedestal ring, or the route is refused / the chain built instead.
            boolean supplyMissing = !standingNow.containsAll(adapters.supply(r.type()));
            boolean stationUsable = sup.station() != null && standingNow.contains(sup.station())
                    && (!ringNeeded || standingNow.contains(pedestal)) && !supplyMissing;
            // A levelled station's standing level is checked, not assumed (readiness
            // "level": a blood altar's tier): the scan reports "station|level=<n>", and
            // a recipe declaring a higher level builds the upgrade layout around the
            // standing station instead of planning a craft that fails there. No level
            // report (older scan) keeps the old behaviour.
            var readiness = adapters.readiness(r.type());
            int standingLevel = readiness.level() ? standingLevel(sup.station()) : 0;
            boolean tierShort = readiness.level() && standingLevel > 0 && r.heat() > standingLevel;
            if (tierShort) stationUsable = false;
            // A charge-fed station standing dry is not a working station (readiness
            // "charge": a Botania pool with no generation): the planner supplies it
            // (the generation layout anchored on the standing station) instead of
            // planning a craft that throws its inputs at a dry pool. Supplied already
            // means a declared supplied-by entry standing, or charge the scan reports
            // ("station|charge=<n>") covering the run.
            if (stationUsable && readiness.charge() != null && readiness.charge().supply()
                    && dev.playertwo.core.blueprint.Blueprints.supplyLayoutFor(sup.station()).isPresent()
                    && !chargeSupplied(readiness.charge(), sup.station(), runs)
                    && s.setups.add("charge_supply:" + sup.station())) {
                State supplied = buildChargeSupply(sup.station(), s, stack, depth + 1);
                // Nightly run 51089567794 (#138): a portal/altar just built from carried parts
                // stands with empty pools a moment before they are filled (by a player, or the
                // harness poll). If the supply line's own materials cannot be got here, refusing
                // the route drops the ordered goal as "don't know how" instead of planning the
                // craft at the standing station and waiting on its pool. Prefer the supply line
                // when it can be built; fall back to the standing station when it cannot.
                if (supplied != null) s = supplied;
            } else if (sup.station() != null && !stationUsable) {
                // A machine with no declared setup must already stand powered unless it has a
                // buildable blueprint layout. With a setup (generator, casing, heat, capacitor)
                // the companion builds the whole working arrangement from materials instead.
                var setup = adapters.setup(r.type());
                if (sup.standingOnly() && setup == null) {
                    // s.stations holds a standing altar even with no ring around it, so
                    // "already have the station" is not "already built the structure":
                    // build unless this branch already raised it (s.building remembers).
                    boolean ringMissing = ringNeeded && !standingNow.contains(pedestal);
                    if (!s.building.contains(sup.station())
                            && (!s.stations.contains(sup.station()) || ringMissing || supplyMissing || tierShort)) {
                        // A station whose structure is plain blocks in fixed cells can be built where
                        // the companion stands, materials and any forming tool planned like any other
                        // inputs. The rest stay standing-only: an unpowered machine we put down would
                        // do nothing.
                        s = buildStation(sup.station(), r.heat(), s, stack, depth + 1);
                        if (s == null) continue;
                    }
                } else {
                    if (!s.stations.contains(sup.station())) {
                        s = obtain(sup.station(), 1, s, stack, depth + 1);
                        if (s == null) continue;
                        s.stations.add(sup.station());
                    }
                    if (setup != null && s.setups.add(sup.station())) {
                        // Whole alternative arrangements (a fusion ring's survival generator
                        // network, or one creative panel): gather whichever can be gathered,
                        // cheapest first in effect -- a carried creative panel must not make
                        // the planner demand sixteen quantum panels, nor the reverse.
                        State gathered = null;
                        for (var variant : setup.variants()) {
                            State t = gatherSetup(variant, r, s.copy(), stack, depth);
                            if (t != null) gathered = cheaper(gathered, t);
                            if (goodEnough(gathered)) break;
                        }
                        if (gathered == null) continue;
                        s = gathered;
                    }
                }
            }
            // A standing station in too cold a casing is upgraded in place, not used as it
            // stands and not rebuilt: gather a tier whose cells reach this recipe's heat
            // (execution swaps the cold cells for it and hands the old casing back). Where
            // the world scan reported the standing heat and it already reaches, nothing is
            // gathered; where it reported none, gathering is the safe side -- carried hot
            // casing simply stays carried if the standing casing was hot after all.
            if (s != null && stationUsable && r.heat() > 0) {
                var setup = adapters.setup(r.type());
                if (setup != null && setup.maxHeat() >= r.heat() && standingHeat(sup.station()) < r.heat()
                        && s.setups.add(sup.station())) {
                    State t = s;
                    for (var variant : setup.variants()) {
                        t = s.copy();
                        for (var place : variant.place()) {
                            if (place.heat().isEmpty()) continue;
                            List<String> items = place.items().stream()
                                    .filter(i -> place.heatOf(i) * place.at().size() + variant.heatBonus() >= r.heat())
                                    .toList();
                            if (items.isEmpty()) { t = null; break; }
                            t = obtainAny(new Ingredient(items, place.at().size()), 1, t, stack, depth + 1);
                            if (t == null) break;
                        }
                        if (t != null) break;
                    }
                    if (t == null) continue;
                    s = t;
                }
            }
            // The serving container is consumed a run (a pumpkin a stuffed pumpkin, a bowl a
            // soup), so it is gathered like an input whether the station stands or is built:
            // a standing pot with no pumpkin to hand would cook a meal it cannot serve.
            if (s != null && !r.container().isEmpty())
                s = obtainAny(new Ingredient(r.container(), 1), runs, s, stack, depth + 1);
            // Declared consumable supply is gathered, not left to a prior refuel order
            // (readiness "consumable"): Create heat gathers the tier's fuel for the
            // recipe's heat level — charcoal at heat 1, a blaze cake at heat 2, since
            // charcoal alone never superheats — plus the burner held where the basin
            // is not standing; Ars source gathers charcoal per 133 declared source,
            // capped, to drop-feed a sourcelink. Execution feeds the station before
            // the inputs go in and tops it up while a long batch waits.
            if (s != null && readiness.consumable() != null && r.heat() > 0) {
                var consumable = readiness.consumable();
                var tier = consumable.tierFor(r.heat());
                if (tier != null) {
                    if (!tier.held().isEmpty()
                            && !(tier.heldOnlyWhenNotStanding() && standingNow.contains(sup.station())))
                        s = ensureHeld(tier.held(), s, stack, depth + 1);
                    if (s != null) s = obtainAny(new Ingredient(tier.items(), tier.count()), 1, s, stack, depth + 1);
                } else if (consumable.perUnit() > 0) {
                    int pieces = Math.min(consumable.cap(),
                            Math.max(1, (r.heat() + consumable.perUnit() - 1) / consumable.perUnit()));
                    s = obtainAny(new Ingredient(consumable.items(), pieces), 1, s, stack, depth + 1);
                }
            }
            // Held-but-not-consumed items (a knife for a cutting board): any one of them will do.
            if (s != null && !sup.requires().isEmpty()) s = ensureHeld(sup.requires(), s, stack, depth + 1);
            // Pool-scale charge is gathered, not hoped for (readiness "charge" with
            // fuel): a terrasteel is 500,000 mana (~417 charcoal at 1,200 a charcoal)
            // and opening a portal 200,000 (~167), against a build's 16-charcoal
            // drop-feed. The planner gathers the rest as carried fuel the craft
            // drop-feeds the generation from while it waits, less charge the scan
            // reports already stored. Leftover fuel stays carried; a part-charged
            // supply the scan cannot credit is not assumed.
            if (s != null && readiness.charge() != null && readiness.charge().fuel() != null) {
                State fuelled = gatherChargeFuel(readiness.charge(), sup.station(), runs, s, stack, depth + 1);
                // Same fallback as the supply line above: fuel that cannot be got here must
                // not refuse a craft at a station already standing (its supply may be charged
                // by the time the craft runs); a station still to be built keeps the requirement.
                if (fuelled != null) s = fuelled;
                else if (sup.station() == null || !standingNow.contains(sup.station())) s = null;
            }
            if (s == null) continue;
            for (Ingredient ing : r.inputs()) {
                // A fitted catalyst is not a consumed input (readiness "fitted": a
                // laser lens): a standing station already holding the recipe's
                // catalyst satisfies it (the world scan reports
                // "station|fitted=<id>"). Without this, building the drill consumed
                // every lens and a following obtain order found no route to coal ore
                // despite the fitted lenses (run 51145586092).
                if (readiness.fitted() && sup.station() != null && ing.alternatives().stream()
                        .anyMatch(a -> standingNow.contains(sup.station() + "|fitted=" + a)
                                || standingNow.contains(sup.station() + "|lens=" + a))) continue;
                s = obtainAny(ing, runs, s, stack, depth + 1);
                if (s == null) break;
            }
            // Furnace-style stations burn fuel; how much depends on the fuel (a coal smelts
            // eight items, a plank one and a half), so each alternative is priced at its own
            // count. That is what lets a first batch of charcoal burn planks from the same
            // trees instead of demanding coal or charcoal that does not exist yet.
            if (s != null && !sup.fuel().isEmpty()) {
                List<Integer> counts = sup.fuel().stream()
                        .map(f -> Math.max(1, (int) Math.ceil(runs / sup.fuelPer(f)))).toList();
                s = obtainAny(new Ingredient(sup.fuel(), counts.get(0), counts), 1, s, stack, depth + 1);
            }
            if (s == null) continue;
            s.steps.add(new Step.Craft(r, runs, sup));
            s.cost += runs * sup.cost() * prefs.recipeBias(r.id());
            s.have.merge(r.output(), runs * r.outputCount(), Integer::sum);
            for (Ingredient extra : r.extraOutputs())
                for (String made : extra.alternatives())
                    s.have.merge(made, runs * extra.count(), Integer::sum);
            best = cheaper(best, s);
        }

        stack.pop();
        return best;
    }

    /** Heat the world scan reported around a standing station ("station|heat=1860"), or -1 where it reported none. */
    private int standingHeat(String station) {
        int best = -1;
        for (String entry : standingNow) {
            if (!entry.startsWith(station + "|heat=")) continue;
            try { best = Math.max(best, Integer.parseInt(entry.substring(station.length() + 6))); }
            catch (NumberFormatException ignored) {}
        }
        return best;
    }

    /** Gather one setup arrangement's pieces (station itself already in hand), or null where a piece cannot be got. */
    private State gatherSetup(AdapterRegistry.Setup setup, Recipe r, State in, Deque<String> stack, int depth) {
        State s = in;
        for (var place : setup.place()) {
            // Tiered casing: only tiers whose cells plus the arrangement's bonus
            // reach this recipe's heat are gathered. Standard casing around a
            // blast furnace reaches 1860, so a 3000-heat recipe planned with it
            // would build a furnace that never fires; industrial reaches 3730.
            List<String> items = place.items();
            if (r.heat() > 0 && !place.heat().isEmpty()) {
                items = items.stream()
                        .filter(i -> place.heatOf(i) * place.at().size() + setup.heatBonus() >= r.heat())
                        .toList();
                if (items.isEmpty()) return null;
            }
            s = obtainAny(new Ingredient(items, place.at().size()), 1, s, stack, depth + 1);
            if (s == null) return null;
            if (!place.fuel().isEmpty() && place.fuelCount() > 0) {
                s = obtainAny(new Ingredient(place.fuel(), place.fuelCount()), 1, s, stack, depth + 1);
                if (s == null) return null;
            }
            for (var install : place.install()) {
                s = obtainAny(new Ingredient(install, place.at().size()), 1, s, stack, depth + 1);
                if (s == null) return null;
            }
            s.cost += place.at().size() * 0.2;
        }
        for (var install : setup.install()) {
            // A "$container" group is the recipe's serving container, gathered
            // per run below (it is consumed, unlike a fitted capacitor);
            // only its default (a bowl) is a one-off setup piece.
            if (install.contains("$container") && !r.container().isEmpty()) continue;
            // Install-tier planning (readiness "install_tiers"): a recipe declaring
            // a tier gathers an installed item of at least that tier (a blood orb),
            // not the cheapest the group lists.
            List<String> group = AdapterRegistry.resolveInstall(install, r);
            var installTiers = adapters.readiness(r.type()).installTiers();
            if (r.heat() > 0 && group.stream().anyMatch(installTiers::containsKey)) {
                group = group.stream().filter(i -> installTiers.getOrDefault(i, 0) >= r.heat()).toList();
                if (group.isEmpty()) return null;
            }
            s = obtainAny(new Ingredient(group, 1), 1, s, stack, depth + 1);
            if (s == null) return null;
        }
        for (String bucket : setup.pour()) {
            s = obtain(bucket, 1, s, stack, depth + 1);
            if (s == null) return null;
        }
        s.cost += 2;
        return s;
    }

    /**
     * The machine setup whose building would make {@code item} plannable, if the only thing in the
     * way is a standing-only station that is not standing nearby and a layout for it is known
     * (Blueprints.forRecipe). Empty when the item is plannable already, when no layout covers the
     * station, or when something else (a missing input) blocks the plan even with the station up.
     * Whether the setup's own materials can be got is the caller's check.
     */
    public Optional<dev.playertwo.core.brain.Goal.Build> buildableStation(String item, Map<String, Integer> inventory,
            Set<String> standing, Map<String, Integer> stored, Map<String, Integer> peerSpares) {
        for (Recipe r : knowledge.recipesFor(item)) {
            RecipeSupport sup = adapters.supportFor(r.type());
            // A station standing without its supply chain is as blocked as no station:
            // building the layout raises the supply (and a station of its own) beside it.
            if (!sup.standingOnly() || standing.contains(sup.station())
                    && standing.containsAll(adapters.supply(r.type()))) continue;
            var build = dev.playertwo.core.blueprint.Blueprints.forRecipe(r.type());
            if (build.isEmpty()) continue;
            Set<String> withStation = new HashSet<>(standing);
            withStation.add(sup.station());
            withStation.addAll(adapters.supply(r.type()));
            if (plan(item, inventory.getOrDefault(item, 0) + 1, inventory, withStation, stored, peerSpares).feasible())
                return build;
        }
        return Optional.empty();
    }

    /** Level the scan reported for a standing station ("station|level=<n>", or the
     *  older "station@<n>"), 0 where it reported none. */
    private int standingLevel(String station) {
        if (station == null) return 0;
        int best = 0;
        for (String entry : standingNow) {
            String value = null;
            if (entry.startsWith(station + "|level=")) value = entry.substring(station.length() + 7);
            else if (entry.startsWith(station + "@")) value = entry.substring(station.length() + 1);
            if (value == null) continue;
            try { best = Math.max(best, Integer.parseInt(value)); }
            catch (NumberFormatException ignored) {}
        }
        return best;
    }

    /** Charge the scan reported stored for a standing station ("station|charge=<n>"), 0 where none. */
    private long standingCharge(String station) {
        if (station == null) return 0;
        long best = 0;
        for (String entry : standingNow) {
            if (!entry.startsWith(station + "|charge=")) continue;
            try { best = Math.max(best, Long.parseLong(entry.substring(station.length() + 8))); }
            catch (NumberFormatException ignored) {}
        }
        return best;
    }

    /** Whether a standing charge-fed station is already supplied: a declared
     *  supplied-by entry standing (generation by it, both sides of a portal), or
     *  stored charge covering the run. */
    private boolean chargeSupplied(AdapterRegistry.Readiness.Charge charge, String station, int runs) {
        for (String entry : charge.suppliedBy()) if (standingNow.contains(entry)) return true;
        long need = charge.opening() + charge.perRun() * runs;
        return need > 0 && standingCharge(station) >= need;
    }

    /** Plan the generation layout that supplies a standing charge-fed station. */
    private State buildChargeSupply(String station, State in, Deque<String> stack, int depth) {
        var build = dev.playertwo.core.blueprint.Blueprints.supplyLayoutFor(station);
        if (build.isEmpty()) return null;
        return raiseLayout(build.get(), null, 0, in, stack, depth);
    }

    /**
     * Gather the carried fuel a charge-fed craft will drop-feed its generation while it
     * waits, less the build's own drop-feed already gathered in this plan and less
     * charge the scan reports already stored. The fuel is spent by the craft, so it
     * leaves the planned inventory here; what a part-charged supply saves stays carried
     * for the next craft instead of being assumed away.
     */
    private State gatherChargeFuel(AdapterRegistry.Readiness.Charge charge, String station,
            int runs, State in, Deque<String> stack, int depth) {
        long need = charge.opening() + charge.perRun() * runs - standingCharge(station);
        int dropFed = in.setups.stream().filter(k -> k.startsWith("dropfed:"))
                .mapToInt(k -> Integer.parseInt(k.substring("dropfed:".length()))).sum();
        int want = Math.max(0, (need <= 0 ? 0
                : (int) Math.ceil(need / (double) Math.max(1, charge.fuelPerUnit()))) - dropFed);
        if (want == 0) return in;
        State s = obtain(charge.fuel(), Math.max(in.have.getOrDefault(charge.fuel(), 0), want),
                in, stack, depth);
        if (s == null) return null;
        s.have.merge(charge.fuel(), -want, Integer::sum);
        s.setups.removeIf(k -> k.startsWith("dropfed:")); // spent on this craft
        return s;
    }

    /**
     * Plan raising a buildable station where the companion stands: gather its materials (and
     * its forming tool, kept), then a Build step. The materials leave the inventory into the
     * structure, so a second route needing the same station reuses the one now standing
     * (it is in {@code stations}) rather than building another. Null if this station is not
     * one the companion builds, or its materials cannot be got.
     */
    private State buildStation(String station, int level, State in, Deque<String> stack, int depth) {
        var build = dev.playertwo.core.blueprint.Blueprints.forStation(station, level);
        if (build.isEmpty() || in.building.contains(station)) return null;
        return raiseLayout(build.get(), station, level, in, stack, depth);
    }

    /** Gather a layout's materials and add its Build step; {@code station} is the standing
     *  station whose own block need not be gathered again, or null for a supply line. */
    private State raiseLayout(dev.playertwo.core.brain.Goal.Build layout, String station, int level,
            State in, Deque<String> stack, int depth) {
        var build = Optional.of(layout);
        State s = in.copy();
        // Building must not recurse into itself: blank runes are made on the altar they
        // upgrade, so a station being built cannot supply its own materials.
        if (station != null) s.building.add(station);
        // Hardest part first: a smeltery whose controller cannot be got (it is cast, not
        // crafted) should fail before planning the bricks, drains and table around it.
        var materials = new ArrayList<>(dev.playertwo.core.blueprint.Blueprints.materials(build.get()).entrySet());
        // The station itself may already stand (an altar with no pedestal ring): the build
        // fills the cells around it, so gathering a second altar would only refuse routes
        // the standing one could run once ringed.
        if (station != null && standingNow.contains(station))
            materials.removeIf(e -> e.getKey().equals(station) && e.getValue() <= 1);
        // A supply build carries cells that complete its station (an alfheim portal's
        // pylon pools); when the body reports those cells already up
        // ("<layout> complete" standing entry), gathering another set would only
        // refuse routes the standing station can run once supplied.
        if (standingNow.contains(build.get().name() + " complete"))
            materials.removeIf(e -> dev.playertwo.core.blueprint.Blueprints.completionCells(build.get())
                    .contains(e.getKey()));
        // Upgrading a standing levelled station: its existing structure already
        // stands, so only the shortfall to the wanted level is gathered.
        if (station != null && level > 0) {
            int have = standingLevel(station);
            if (have >= 1 && have < level) {
                var standingLayout = dev.playertwo.core.blueprint.Blueprints.layoutAtLevel(station, have);
                if (standingLayout.isPresent()) {
                    var standingMats = dev.playertwo.core.blueprint.Blueprints.materials(standingLayout.get());
                    materials.replaceAll(e -> Map.entry(e.getKey(),
                            Math.max(0, e.getValue() - standingMats.getOrDefault(e.getKey(), 0))));
                    materials.removeIf(e -> e.getValue() <= 0);
                }
            }
        }
        materials.sort(Comparator.comparingDouble((Map.Entry<String, Integer> e) -> estimates.of(e.getKey())).reversed());
        for (var e : materials) {
            s = obtain(e.getKey(), Math.max(s.have.getOrDefault(e.getKey(), 0), e.getValue()), s, stack, depth);
            if (s == null) return null;
            s.have.merge(e.getKey(), -e.getValue(), Integer::sum);
        }
        if (build.get().finish() != null) {
            s = ensureHeld(List.of(build.get().finish().tool()), s, stack, depth);
            if (s == null) return null;
        }
        s.steps.add(new Step.Build(build.get()));
        // Dear enough that a standing machine or a simpler route always wins, cheap enough
        // that building once beats refusing the route outright.
        s.cost += 40 + build.get().placements().size();
        if (station != null) s.stations.add(station);
        int dropFed = dev.playertwo.core.blueprint.Blueprints.dropFedCharcoal(build.get());
        if (dropFed > 0 && build.get().placements().stream()
                .anyMatch(pl -> dev.playertwo.core.blueprint.Blueprints.isDropFeedConsumer(pl.item())))
            s.setups.add("dropfed:" + dropFed);
        return s;
    }

    /** In a few words, what stands in the way of an infeasible plan, or empty if unclear. */
    /** Debug: known sources/recipes for an infeasible item, with availability factors. */
    public String debugRoutes(String item) {
        return "sources=" + knowledge.sourcesFor(item).stream()
                .map(src -> src.kind() + ":" + src.id() + " tool=" + src.tool()
                        + " factor=" + availability.factor(src) + " prospectable=" + src.prospectable()
                        + " search=" + src.search()).toList()
                + " recipes=" + knowledge.recipesFor(item).stream().map(Recipe::id).toList()
                + " searched=" + searched;
    }

    /** A production cycle reachable from item through recipe inputs, named, or null.
     *  Estimates price a pure cycle infinite, so obtain() never enters it; the cycle
     *  must still be named instead of silent infeasibility. */
    private String cycleFrom(String item, Deque<String> path, Set<String> done) {
        if (path.contains(item)) return "cyclic production: " + String.join(" -> ", path) + " -> " + item;
        if (!done.add(item)) return null;
        path.addLast(item);
        for (Recipe r : knowledge.recipesFor(item))
            for (Ingredient ing : r.inputs())
                for (String alt : ing.alternatives()) {
                    String found = cycleFrom(alt, path, done);
                    if (found != null) return found;
                }
        path.removeLast();
        return null;
    }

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
            String pedestal = adapters.pedestal(r.type());
            boolean usable = sup.station() != null && standing.contains(sup.station())
                    && (pedestal == null || r.inputs().size() <= 1 || standing.contains(pedestal))
                    && standing.containsAll(adapters.supply(r.type()));
            if (sup.standingOnly() && adapters.setup(r.type()) == null && !usable) {
                var missingSupply = adapters.supply(r.type()).stream()
                        .filter(b -> !standing.contains(b)).toList();
                if (standing.contains(sup.station()) && !missingSupply.isEmpty())
                    return "the " + sup.station() + " standing nearby has no supply: it needs "
                            + String.join(" and ", missingSupply) + " standing with it, or the materials to build the chain";
                return dev.playertwo.core.blueprint.Blueprints.forRecipe(r.type()).isPresent()
                        || dev.playertwo.core.blueprint.Blueprints.forStation(sup.station()).isPresent()
                        ? "it needs a working " + sup.station() + " nearby, or the materials to build one"
                        : "it needs a working " + sup.station() + " nearby";
            }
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
    private State ensureTool(String requirement, State in, Deque<String> stack, int depth, boolean digging) {
        List<String> ok = tools.acceptable(requirement);
        if (ok.isEmpty()) return in; // "any" or unknown kind: bare hands
        State ready = null;
        for (String t : ok) if (in.have.getOrDefault(t, 0) > 0) { ready = in; break; }
        if (ready == null) {
            // Storage-first readiness: a stored acceptable tool is tried before
            // crafting a lesser one (stored iron pickaxe lost to oak-log craft
            // chain, stored-equipment arena 51503195410).
            for (String t : ok.stream().filter(this::reachable)
                    .sorted(Comparator.comparingInt(t -> in.stored.getOrDefault(t, 0) > 0 ? 0 : 1))
                    .limit(MAX_ALTERNATIVES).toList()) {
                if (goodEnough(ready)) break;
                if (!prefs.allowed(t)) continue;
                State s = obtain(t, 1, in, stack, depth);
                if (s != null) ready = cheaper(ready, s);
            }
        }
        if (ready == null) return null;
        // Prospecting digs far more plain stone than ore: a staircase to diamond level wore
        // the only iron pickaxe out before any diamond ore, and branch-mining iron broke
        // stone pickaxe after stone pickaxe until the sticks ran out underground and the
        // replacement plan wandered after potted bamboo (diamond segment run 50650680575).
        // A player carries cheap digging pickaxes and saves the ore tool for ore, so stock
        // two stone-tier pickaxes before a stone-or-better pickaxe gather. Best effort:
        // if the spares cannot be made here, the gather still goes ahead with what is held.
        String[] p = requirement.split(":");
        int minTier = p.length > 1 ? ToolCatalog.TIERS.indexOf(p[1]) : 0;
        // Spares are for digging to ore that is not in sight. Stocking eight stone
        // pickaxes and 64 sticks before mining gold ore already in view made the
        // iron-tier route lose to prospecting nether gold ore in the overworld (#68).
        if (!digging || !p[0].equals("pickaxe") || minTier < 1) return ready;
        // Spares are best-effort from carried materials only: stocking sticks
        // via a log-species gather chain ahead of the goal wandered oak->
        // spruce->birch->jungle->bamboo with a stone pickaxe already held
        // (gravel arena run 51247550152). Replacements re-plan on breakage.
        int carriedSticks = ready.have.getOrDefault("minecraft:stick", 0);
        int carriedWood = countCarriedWood(ready.have);
        List<String> cheap = tools.atTier("pickaxe", 1);
        final State stocked = ready;
        int held = cheap.stream().mapToInt(t -> stocked.have.getOrDefault(t, 0)).sum();
        int wantTotal = minTier >= 2 ? 4 : 3;
        int heldEvery = held + ok.stream().filter(t -> !cheap.contains(t))
                .mapToInt(t -> stocked.have.getOrDefault(t, 0)).sum();
        int oreMissing = minTier >= 2 && !ToolCoveragePolicy.oreSpareSatisfied(tools, p[0], minTier, stocked.have, 2)
                ? Math.max(0, 2 - ToolCoveragePolicy.countAtOrAboveTier(tools, p[0], minTier, stocked.have)) : 0;
        int sparesNeeded = Math.max(oreMissing, Math.max(0, wantTotal - heldEvery));
        if (carriedWood == 0 && carriedSticks < 2 * sparesNeeded) return ready; // spares themselves need sticks
        State withSpares = stocked;
        // Iron-tier prospecting broke the only iron pickaxe at diamond depth and escape
        // dug stone by hand (gear run 50989042810, tools {}): carry a spare ore tool
        // unless ToolCoveragePolicy shows a higher-tier or high-durability tool already covers it.
        if (minTier >= 2) {
            String kind = p[0];
            if (!ToolCoveragePolicy.oreSpareSatisfied(tools, kind, minTier, stocked.have, 2)) {
                int heldOre = ToolCoveragePolicy.countAtOrAboveTier(tools, kind, minTier, stocked.have);
                for (String t : tools.atTier(kind, minTier)) {
                    if (!prefs.allowed(t) || !reachable(t) || stack.contains(t)) continue;
                    int stepsBefore = stocked.steps.size();
                    State s2 = obtain(t, stocked.have.getOrDefault(t, 0) + (2 - heldOre), stocked, stack, depth);
                    if (s2 != null && !requiresUnseenOrExcludedBlockGather(
                            s2.steps.subList(stepsBefore, s2.steps.size()))) {
                        withSpares = s2;
                        break;
                    }
                }
            }
            // Adequate pickaxes already carried: two cheap digging pickaxes plus two
            // ore tools (or higher-tier/high-durability coverage) is a player's kit.
            // Replacements re-plan when tools actually break.
            if (held >= 2 && ToolCoveragePolicy.oreSpareSatisfied(tools, kind, minTier, withSpares.have, 2)) {
                return withSpares;
            }
        }
        final State current = withSpares;
        int heldCheap = cheap.stream().mapToInt(t -> current.have.getOrDefault(t, 0)).sum();
        int heldTotal = heldCheap + ok.stream().filter(t -> !cheap.contains(t))
                .mapToInt(t -> current.have.getOrDefault(t, 0)).sum();
        if (heldTotal < wantTotal) for (String t : cheap) {
            if (!prefs.allowed(t) || !reachable(t) || stack.contains(t)) continue;
            State s = obtain(t, withSpares.have.getOrDefault(t, 0) + (wantTotal - heldTotal), withSpares, stack, depth);
            if (s != null) { withSpares = s; break; }
        }
        // 16 sticks make eight replacement pickaxes; more only bloats the plan and
        // inserts a log chain ahead of the goal when sticks are short. Re-check
        // carried wood after crafting spares and reject any world-gather stick route.
        if (withSpares.have.getOrDefault("minecraft:stick", 0) < 16 && countCarriedWood(withSpares.have) > 0
                && prefs.allowed("minecraft:stick") && reachable("minecraft:stick") && !stack.contains("minecraft:stick")) {
            int stepsBefore = withSpares.steps.size();
            State s = obtain("minecraft:stick", 16, withSpares, stack, depth);
            if (s != null && s.steps.subList(stepsBefore, s.steps.size()).stream()
                    .noneMatch(st -> st instanceof Step.Gather g && g.source().kind() == Source.Kind.BLOCK)) {
                return s;
            }
        }
        return withSpares;
    }

    /** True when any gather step relies on a source outside the current dimension's habitat that is not currently seen. */
    public boolean hasUnseenOffHabitatStep(Plan plan) {
        if (plan == null) return false;
        for (Step st : plan.steps()) {
            if (st instanceof Step.Gather g
                    && !availability.inHabitat(g.source())
                    && !availability.seen(g.source())) {
                return true;
            }
        }
        return false;
    }

    private boolean requiresUnseenOrExcludedBlockGather(List<Step> added) {
        for (Step st : added) {
            if (st instanceof Step.Gather g && g.source().kind() == Source.Kind.BLOCK) {
                String key = g.item() + "|" + g.source().kind() + "|" + g.source().id();
                if (!availability.seen(g.source()) || excluded.contains(key)) return true;
            }
        }
        return false;
    }

    private static int countCarriedWood(Map<String, Integer> have) {
        return have.entrySet().stream()
                .filter(e -> e.getKey().endsWith("_planks") || e.getKey().endsWith("_log") || e.getKey().endsWith("_wood"))
                .mapToInt(java.util.Map.Entry::getValue).sum();
    }


    /** True when {@code item} is held/stored or a recipe makes it directly from a held or stored item. */
    private boolean madeFromHeld(String item, State s) {
        if (s.have.getOrDefault(item, 0) > 0 || s.stored.getOrDefault(item, 0) > 0) return true;
        for (Recipe r : knowledge.recipesFor(item)) {
            if (r.inputs().isEmpty()) continue;
            boolean all = true;
            for (Ingredient ing : r.inputs()) {
                boolean ok = false;
                for (String a : ing.alternatives()) {
                    int need = ing.countFor(a);
                    if (s.have.getOrDefault(a, 0) >= need || s.stored.getOrDefault(a, 0) >= need) { ok = true; break; }
                }
                if (!ok) { all = false; break; }
            }
            if (all) return true;
        }
        return false;
    }

    /** A dangerous hunt already holding its weapon should not abandon the prey to gather
     *  a full armour set from logs and ore. Armour already held or stored is still used,
     *  and a hunter with no weapon still prepares the kit (pearl armour-first). */
    private boolean skipArmourPrep(Source src, State s) {
        if (armourSatisfied(src.armour(), s)) return false;
        if (src.tool() == null) return false;
        List<String> weapons = tools.acceptable(src.tool());
        boolean weaponHeld = weapons.stream().anyMatch(t -> s.have.getOrDefault(t, 0) > 0);
        if (!weaponHeld) return false;
        return !armourStored(src.armour(), s);
    }

    private boolean armourSatisfied(String requirement, State s) {
        String[] p = requirement.split(":");
        String tier = p.length > 1 ? p[1] : "wood";
        for (String slot : ToolCatalog.ARMOUR_SLOTS) {
            List<String> ok = tools.acceptable(slot + ":" + tier);
            if (ok.isEmpty()) continue;
            if (ok.stream().noneMatch(t -> s.have.getOrDefault(t, 0) > 0)) return false;
        }
        return true;
    }

    private boolean armourStored(String requirement, State s) {
        String[] p = requirement.split(":");
        String tier = p.length > 1 ? p[1] : "wood";
        for (String slot : ToolCatalog.ARMOUR_SLOTS) {
            List<String> ok = tools.acceptable(slot + ":" + tier);
            if (ok.stream().anyMatch(t -> s.stored.getOrDefault(t, 0) > 0)) return true;
        }
        return false;
    }

    /** Make sure a full armour set meeting {@code requirement} (e.g. armour:iron) is held:
     *  one piece per slot at that tier or better, obtained like any other planned item. */
    private State ensureArmour(String requirement, State in, Deque<String> stack, int depth) {
        String[] p = requirement.split(":");
        String tier = p.length > 1 ? p[1] : "wood";
        State s = in;
        for (String slot : ToolCatalog.ARMOUR_SLOTS) {
            List<String> ok = tools.acceptable(slot + ":" + tier);
            if (ok.isEmpty()) continue;
            s = ensureHeld(ok, s, stack, depth);
            if (s == null) return null;
        }
        return s;
    }

    /** Like a tool: one of {@code alts} must be in inventory afterwards, and stays there. */
    private State ensureHeld(List<String> alts, State in, Deque<String> stack, int depth) {
        for (String t : alts) if (in.have.getOrDefault(t, 0) > 0) return in;
        State best = null;
        for (String t : alts.stream().filter(this::reachable)
                .sorted(Comparator.comparingInt(t -> in.stored.getOrDefault(t, 0) > 0 ? 0 : 1))
                .limit(MAX_ALTERNATIVES).toList()) {
            if (goodEnough(best)) break;
            if (!prefs.allowed(t)) continue;
            State s = obtain(t, 1, in, stack, depth);
            if (s != null) best = cheaper(best, s);
        }
        return best;
    }

    private double rankCost(String item, State s) {
        if (s.stored.getOrDefault(item, 0) > 0) return availability.fetchCost(item);
        return rankEstimates.of(item);
    }

    /** Estimated cost to obtain {@code need} of {@code item} starting from {@code s},
     *  discounting held, stored, and locally craftable quantities so ranking prefers
     *  local materials over unseen exploration without item-name branches. */
    private double marginalRankCost(String item, int need, State s) {
        int shortBy = Math.max(0, need - s.have.getOrDefault(item, 0));
        if (shortBy == 0) return 0.0;
        int stored = Math.min(shortBy, s.stored.getOrDefault(item, 0));
        double cost = stored > 0 ? availability.fetchCost(item) + (stored - 1) * 0.1 : 0.0;
        int rem = shortBy - stored;
        if (rem <= 0) return cost;
        if (madeFromHeld(item, s)) return cost + rem * 0.5;
        return cost + rem * rankCost(item, s);
    }

    /** Satisfy an ingredient slot with the cheapest of its alternatives, preferring plentiful held items, then preferred materials. */
    private State obtainAny(Ingredient ing, int runs, State in, Deque<String> stack, int depth) {
        List<String> alts = new ArrayList<>();
        for (String a : ing.alternatives()) if (prefs.allowed(a)) alts.add(a);
        if (alts.isEmpty()) return null;
        // Alternatives that cost different numbers of items (one coal coke or four charcoal,
        // one coal or six planks) are satisfied by one kind alone, each at its own count;
        // mixing kinds would leave execution unable to tell what was planned.
        if (ing.uneven()) {
            List<String> heldFirst = new ArrayList<>(alts);
            heldFirst.sort(Comparator.comparingInt((String a) -> ing.countFor(a) * runs)
                    .thenComparingInt(prefs::rank).thenComparing(a -> a));
            for (String a : heldFirst) {
                int need = ing.countFor(a) * runs;
                if (in.have.getOrDefault(a, 0) >= need) {
                    State s = in.copy();
                    s.have.merge(a, -need, Integer::sum);
                    return s;
                }
            }
            List<String> byRank = new ArrayList<>(alts);
            byRank.removeIf(a -> !reachable(a) && in.stored.getOrDefault(a, 0) == 0 && in.peerSpares.getOrDefault(a, 0) == 0);
            // Rank by marginal cost from current state (held/stored/craftable-from-held,
            // then availability-propagated estimates) instead of item-name penalties.
            byRank.sort(Comparator.comparingInt((String a) -> madeFromHeld(a, in) || in.stored.getOrDefault(a, 0) > 0 ? 0 : 1)
                    .thenComparingDouble((String a) -> marginalRankCost(a, ing.countFor(a) * runs, in))
                    .thenComparingInt(prefs::rank).thenComparing(a -> a));
            State best = null;
            for (String a : byRank) {
                if (goodEnough(best)) break;
                int need = ing.countFor(a) * runs;
                int shortBy = Math.max(0, need - in.have.getOrDefault(a, 0));
                if (best != null && in.stored.getOrDefault(a, 0) == 0 && !madeFromHeld(a, in)
                        && Math.min(estimates.of(a), rankEstimates.of(a)) * shortBy >= best.cost - in.cost) continue;
                State t = obtain(a, need, in, stack, depth);
                if (t == null) continue;
                t = t.copy();
                t.have.merge(a, -need, Integer::sum);
                best = cheaper(best, t);
            }
            return best;
        }
        int need = ing.count() * runs;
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
        // An alternative made straight from something already carried (birch planks
        // from birch logs in hand) costs almost nothing, but the estimate ignores
        // carried items. Ranked by estimate alone, birch planks fell outside the
        // few alternatives tried once oak was ruled out, and torch sticks came
        // from searching dead bushes while birch logs were held (birch charcoal torches).
        int remNeed = remaining;
        byRank.sort(Comparator.comparingInt((String a) -> madeFromHeld(a, s) || s.stored.getOrDefault(a, 0) > 0 ? 0 : 1)
                .thenComparingDouble((String a) -> marginalRankCost(a, remNeed, s))
                .thenComparingInt(prefs::rank).thenComparing(a -> a));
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
     * Requirement aggregation (docs/planner-and-stability-spec.md): the goal is
     * one thing/set/base, so the plan gathers/crafts each item's total once.
     * Depth-first recipe expansion produced same-item split steps (get 4
     * planks now, 4 more later) and surplus replans were symptoms of that.
     * Merge same item+source gathers and same-recipe crafts into the earliest
     * step, total count/runs, only where dependency order is preserved: no
     * intervening step produces the gathered item, a craft ingredient, or is
     * a structure build. Splits forced by source availability (chest part,
     * craft remainder) have different sources and stay split.
     */
    static List<Step> consolidate(List<Step> steps) {
        List<Step> out = new ArrayList<>(steps);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < out.size() && !changed; i++) {
                for (int j = i + 1; j < out.size(); j++) {
                    Step a = out.get(i), b = out.get(j);
                    if (a instanceof Step.Gather ga && b instanceof Step.Gather gb
                            && ga.item().equals(gb.item())
                            && ga.source().kind() == gb.source().kind()
                            && ga.source().id().equals(gb.source().id())
                            && !blockedBetween(out, i, j, Set.of(ga.item()))) {
                        out.set(i, new Step.Gather(ga.item(), ga.count() + gb.count(), ga.source()));
                        out.remove(j);
                        changed = true;
                        break;
                    }
                    if (a instanceof Step.Craft ca && b instanceof Step.Craft cb
                            && ca.recipe().id().equals(cb.recipe().id())
                            && ca.support().equals(cb.support())) {
                        Set<String> ingredients = new HashSet<>();
                        for (Ingredient ing : ca.recipe().inputs()) ingredients.addAll(ing.alternatives());
                        if (!blockedBetween(out, i, j, ingredients)) {
                            out.set(i, new Step.Craft(ca.recipe(), ca.runs() + cb.runs(), ca.support()));
                            out.remove(j);
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    /** An intervening step produces one of {@code items}, or builds a structure:
     *  merging across it would move a step before its dependency. */
    private static boolean blockedBetween(List<Step> steps, int i, int j, Set<String> items) {
        for (int k = i + 1; k < j; k++) {
            Step s = steps.get(k);
            if (s instanceof Step.Build) return true;
            if (s instanceof Step.Gather g && items.contains(g.item())) return true;
            if (s instanceof Step.Craft c && items.contains(c.recipe().output())) return true;
        }
        return false;
    }

    private static State cheaper(State a, State b) { return a == null || b.cost < a.cost - 1e-9 ? b : a; }
}
