package dev.playertwo.core.plan;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.knowledge.*;
import java.util.*;

/**
 * A rough, optimistic price for getting one of each item (ignoring tools, stations and preferences). In a large pack the
 * recipe graph is far too wide to search blindly: this says which routes lead nowhere and which to try first.
 */
final class Estimates {
    private final Knowledge knowledge;
    private final AdapterRegistry adapters;
    private final Map<String, Double> cost = new HashMap<>();
    private final Map<String, List<Recipe>> users = new HashMap<>();

    Estimates(Knowledge knowledge, AdapterRegistry adapters) {
        this(knowledge, adapters, Availability.NONE);
    }

    Estimates(Knowledge knowledge, AdapterRegistry adapters, Availability availability) {
        this.knowledge = knowledge;
        this.adapters = adapters;
        Deque<String> changed = new ArrayDeque<>();
        for (String item : knowledge.sourced()) {
            Collection<Source> sources = knowledge.sourcesFor(item);
            boolean anyFinite = false;
            for (Source s : sources) if (Double.isFinite(availability.factor(s))) { anyFinite = true; break; }
            double best = Double.POSITIVE_INFINITY;
            for (Source s : sources) {
                double f = availability.factor(s);
                if (Double.isInfinite(f)) {
                    if (s.kind() == Source.Kind.MOB && !anyFinite) f = 2.0;
                    else continue;
                }
                best = Math.min(best, (s.cost() / Math.max(s.yield(), 0.01)) * f);
            }
            if (best < Double.POSITIVE_INFINITY) { cost.put(item, best); changed.add(item); }
        }
        List<Recipe> free = new ArrayList<>();
        for (String output : knowledge.crafted()) for (Recipe r : knowledge.recipesFor(output)) {
            if (!adapters.supportFor(r.type()).supported()) continue;
            if (r.inputs().isEmpty()) free.add(r);
            for (Ingredient ing : r.inputs()) for (String a : ing.alternatives()) users.computeIfAbsent(a, k -> new ArrayList<>()).add(r);
        }
        for (Recipe r : free) lower(r, changed);
        while (!changed.isEmpty()) for (Recipe r : users.getOrDefault(changed.poll(), List.of())) lower(r, changed);
    }

    private void lower(Recipe r, Deque<String> changed) {
        double now = of(r);
        if (now == Double.POSITIVE_INFINITY) return;
        // A run's further results are priced too, at their own yield: a sulfuric acid
        // cell beside the distillation tower's diesel is obtainable the same way, and
        // unpriced it read as unreachable however much oil was carried.
        lower(r.output(), now, changed);
        for (Ingredient extra : r.extraOutputs())
            for (String made : extra.alternatives())
                lower(made, now * r.outputCount() / Math.max(1, extra.count()), changed);
    }

    private void lower(String item, double now, Deque<String> changed) {
        Double before = cost.get(item);
        // A real improvement only, so that recipe loops settle.
        if (before != null && now > before * 0.999 - 1e-6) return;
        cost.put(item, now);
        changed.add(item);
    }

    double of(String item) { return cost.getOrDefault(item, Double.POSITIVE_INFINITY); }

    double of(Recipe r) {
        RecipeSupport sup = adapters.supportFor(r.type());
        double total = Math.max(sup.cost(), 0.01);
        for (Ingredient ing : r.inputs()) {
            double cheapest = Double.POSITIVE_INFINITY;
            for (String a : ing.alternatives()) cheapest = Math.min(cheapest, of(a) * ing.countFor(a));
            total += cheapest;
        }
        return total / Math.max(r.outputCount(), 1);
    }

    /** Items that can only be had because of what's already held or stored. */
    Set<String> unlockedBy(Collection<String> held) {
        Set<String> extra = new HashSet<>();
        Deque<String> next = new ArrayDeque<>();
        for (String h : held) if (!cost.containsKey(h) && extra.add(h)) next.add(h);
        while (!next.isEmpty()) {
            for (Recipe r : users.getOrDefault(next.poll(), List.of())) {
                boolean all = true;
                for (Ingredient ing : r.inputs()) all &= ing.alternatives().stream().anyMatch(a -> cost.containsKey(a) || extra.contains(a));
                if (!all) continue;
                // Every result of the run unlocks, not just the first: the tower's
                // sulfuric acid and glyceryl exist because the diesel run does.
                if (!cost.containsKey(r.output()) && extra.add(r.output())) next.add(r.output());
                for (Ingredient made : r.extraOutputs())
                    for (String item : made.alternatives())
                        if (!cost.containsKey(item) && extra.add(item)) next.add(item);
            }
        }
        return extra;
    }
}
