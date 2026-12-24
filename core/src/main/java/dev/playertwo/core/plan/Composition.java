package dev.playertwo.core.plan;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Source;
import java.util.ArrayList;
import java.util.List;

/**
 * Goal composition over {@link Primitive}s (docs/taxonomy-composition-spec.md).
 * Every goal, planner step, source kind and job decomposes here into
 * primitives only; there is no goal-named executor or category. A
 * composition node is either a primitive, a quantified {@link Obtain}
 * sub-goal the one planner expands (storage first, then craft/mine/… as
 * priced), a bounded {@link RepeatUntil} for a desired chance outcome, or
 * a {@link Choice} of routes the planner prices.
 */
public final class Composition {
    private Composition() {}

    public sealed interface Node {
        record Prim(Primitive primitive) implements Node {}
        /** X amount of X item, expanded by the one planner into steps, each step into primitives. */
        record Obtain(String item, int count) implements Node {}
        /** Repeat {@code body} until {@code condition}; between attempts run {@code reroll}
         *  (the state change that makes the next attempt a new chance outcome), at most
         *  {@code maxAttempts} times, each attempt with a recorded reason. */
        record RepeatUntil(String condition, List<Node> body, List<Node> reroll, int maxAttempts) implements Node {}
        /** Alternative routes to the same outcome, priced by the planner. */
        record Choice(List<List<Node>> alternatives) implements Node {}
    }

    private static Node p(Primitive primitive) { return new Node.Prim(primitive); }
    private static Node obtain(String item, int count) { return new Node.Obtain(item, count); }

    /** Flatten a composition to its primitives, keeping Obtain/RepeatUntil/Choice structure visible by name. */
    public static List<Primitive> primitivesOf(List<Node> nodes) {
        List<Primitive> out = new ArrayList<>();
        for (Node n : nodes) {
            if (n instanceof Node.Prim prim) out.add(prim.primitive());
            else if (n instanceof Node.RepeatUntil r) { out.addAll(primitivesOf(r.body())); out.addAll(primitivesOf(r.reroll())); }
            else if (n instanceof Node.Choice c) c.alternatives().forEach(a -> out.addAll(primitivesOf(a)));
            // Obtain expands through the planner into steps; see ofStep.
        }
        return out;
    }

    /**
     * The enchanted-item goal: obtain the item and materials (inventory,
     * storage, craft or mine — the planner prices it), interact with the
     * enchanting table, and for a desired enchantment reroll the offers
     * (enchant a book) or strip and retry, or combine two copies/books on
     * an anvil. Enchanting itself is only the interact-with-block node.
     */
    public static List<Node> enchantedItem(String item, String wanted) {
        String target = item == null || item.isEmpty() ? "best unenchanted gear carried" : item;
        List<Node> table = new ArrayList<>(List.of(
                obtain(target, 1),
                obtain("minecraft:lapis_lazuli", 3),
                obtain("minecraft:enchanting_table", 1),
                p(new Primitive.Navigate("minecraft:enchanting_table")),
                p(new Primitive.Place("minecraft:bookshelf", 15))));
        Primitive interact = new Primitive.InteractWithBlock("minecraft:enchanting_table", target,
                wanted == null ? "" : wanted);
        if (wanted == null || wanted.isEmpty()) {
            table.add(p(interact));
            return table;
        }
        table.add(new Node.Choice(List.of(
                List.of(new Node.RepeatUntil("table offers " + wanted,
                        List.of(p(interact)),
                        List.of(obtain("minecraft:book", 1), obtain("minecraft:lapis_lazuli", 1),
                                p(new Primitive.InteractWithBlock("minecraft:enchanting_table", "minecraft:book"))),
                        3)),
                List.of(obtain(target, 2), obtain("minecraft:anvil", 1),
                        p(new Primitive.Navigate("minecraft:anvil")),
                        p(new Primitive.InteractWithBlock("minecraft:anvil", target, "combine"))))));
        return table;
    }

    /** A planner step as primitives only. Smelting is transfer+wait+transfer
     *  at a block, building is place per cell, gathering is whichever
     *  primitive its source kind decomposes to. */
    public static List<Primitive> ofStep(Step step) {
        if (step instanceof Step.Gather g) return ofSource(g.item(), g.count(), g.source());
        if (step instanceof Step.Build b) {
            List<Primitive> out = new ArrayList<>();
            out.add(new Primitive.Navigate(b.build().name()));
            for (Goal.Placement cell : b.build().placements())
                out.add(new Primitive.Place(cell.item(), 1, cell.state()));
            if (b.build().finish() != null)
                out.add(new Primitive.InteractWithBlock(b.build().finish().formed(), b.build().finish().tool(), "form"));
            return out;
        }
        Step.Craft c = (Step.Craft) step;
        List<Primitive> out = new ArrayList<>();
        String station = c.support().station();
        if (station == null || station.isEmpty()) {
            out.add(new Primitive.Transfer("inventory", "crafting grid", c.recipe().output(), c.runs()));
            out.add(new Primitive.Transfer("crafting grid", "inventory", c.recipe().output(), c.runs()));
            return out;
        }
        out.add(new Primitive.Navigate(station));
        for (var in : c.recipe().inputs())
            out.add(new Primitive.Transfer("inventory", station, in.alternatives().get(0), in.count() * c.runs()));
        for (String fuel : c.support().fuel())
            out.add(new Primitive.Transfer("inventory", station, fuel, c.runs()));
        out.add(new Primitive.InteractWithBlock(station, c.recipe().output(), c.recipe().type()));
        out.add(new Primitive.Wait(station + " processes " + c.recipe().output()));
        out.add(new Primitive.Transfer(station, "inventory", c.recipe().output(), c.runs()));
        return out;
    }

    /** A source kind as primitives only: ranch/grow/hunt are compositions, not executors. */
    public static List<Primitive> ofSource(String item, int count, Source source) {
        return switch (source.kind()) {
            case BLOCK -> List.of(new Primitive.Navigate(source.id()),
                    new Primitive.Dig(source.id(), item, count),
                    new Primitive.Transfer("world", "inventory", item, count));
            case MOB -> List.of(new Primitive.Navigate(source.id()),
                    new Primitive.Attack(source.id(), item, count),
                    new Primitive.Transfer("world", "inventory", item, count));
            case INTERACT -> List.of(new Primitive.Navigate(source.id()),
                    new Primitive.InteractWithEntity(source.id(), source.tool(), count),
                    new Primitive.Transfer("world", "inventory", item, count));
            case RANCH -> List.of(new Primitive.Navigate(source.id()),
                    new Primitive.InteractWithEntity(source.id(), source.tool(), count),
                    new Primitive.Wait(source.id() + " grows"),
                    new Primitive.Attack(source.id(), item, count),
                    new Primitive.Transfer("world", "inventory", item, count));
            case GROW -> List.of(new Primitive.Navigate(source.id()),
                    new Primitive.Place(source.tool(), count),
                    new Primitive.Wait(source.id() + " ripens"),
                    new Primitive.Dig(source.id(), item, count),
                    new Primitive.Transfer("world", "inventory", item, count));
            case FISHING -> List.of(new Primitive.Navigate("water"),
                    new Primitive.UseHeldItem(source.tool(), count),
                    new Primitive.Wait("fish bites"),
                    new Primitive.Transfer("world", "inventory", item, count));
            case CHEST -> List.of(new Primitive.Navigate("storage"),
                    new Primitive.Observe("storage"),
                    new Primitive.Transfer("storage", "inventory", item, count));
            case PEER -> List.of(new Primitive.Navigate("peer"),
                    new Primitive.Transfer("peer", "inventory", item, count));
        };
    }

    /** Every goal as a composition. The goal name is the order label, never an executor. */
    public static List<Node> ofGoal(Goal goal) {
        if (goal instanceof Goal.Obtain o) return List.of(obtain(o.item(), o.count()));
        if (goal instanceof Goal.Enchant e) return enchantedItem(e.item(), e.enchantment());
        if (goal instanceof Goal.Anvil a) return List.of(
                obtain(a.item(), a.combine() ? 2 : 1), obtain("minecraft:anvil", 1),
                p(new Primitive.Navigate("minecraft:anvil")),
                p(new Primitive.InteractWithBlock("minecraft:anvil", a.item(), a.combine() ? "combine" : "repair")));
        if (goal instanceof Goal.Grindstone g) return List.of(
                obtain(g.item(), 1), obtain("minecraft:grindstone", 1),
                p(new Primitive.Navigate("minecraft:grindstone")),
                p(new Primitive.InteractWithBlock("minecraft:grindstone", g.item())));
        if (goal instanceof Goal.Sleep) return List.of(
                obtain("minecraft:white_bed", 1), p(new Primitive.Place("minecraft:white_bed", 1)),
                p(new Primitive.InteractWithBlock("minecraft:white_bed", "")),
                p(new Primitive.Wait("wake")));
        if (goal instanceof Goal.Build b) {
            List<Node> out = new ArrayList<>();
            dev.playertwo.core.blueprint.Blueprints.materials(b)
                    .forEach((item, n) -> out.add(obtain(item, n)));
            ofStep(new Step.Build(b)).forEach(prim -> out.add(p(prim)));
            return out;
        }
        if (goal instanceof Goal.Follow) return List.of(p(new Primitive.Navigate("owner", "follow")));
        if (goal instanceof Goal.Come) return List.of(p(new Primitive.Navigate("owner", "come")));
        if (goal instanceof Goal.Stay) return List.of(p(new Primitive.Navigate("here", "stay")),
                p(new Primitive.Wait("told otherwise")));
        if (goal instanceof Goal.GoTo g) return List.of(p(new Primitive.Navigate(g.place())));
        if (goal instanceof Goal.Deliver d) return List.of(obtain(d.item(), d.count()),
                p(new Primitive.Navigate(d.to())),
                p(new Primitive.Transfer("inventory", d.to(), d.item(), d.count())));
        if (goal instanceof Goal.Unload) return List.of(p(new Primitive.Navigate("storage")),
                p(new Primitive.Observe("storage")),
                p(new Primitive.Transfer("inventory", "storage", "surplus", 0)));
        if (goal instanceof Goal.Scan) return List.of(p(new Primitive.Navigate("containers")),
                p(new Primitive.Observe("containers")));
        if (goal instanceof Goal.Flatten) return List.of(p(new Primitive.Dig("above mark", "", 0)),
                p(new Primitive.Transfer("world", "inventory", "drops", 0)));
        if (goal instanceof Goal.Refuel) return List.of(obtain("fuel", 1),
                p(new Primitive.Navigate("fuel burner")),
                p(new Primitive.Transfer("inventory", "fuel burner", "fuel", 0)));
        if (goal instanceof Goal.Sacrifice s) return List.of(
                p(new Primitive.Navigate("blood altar")),
                p(new Primitive.InteractWithBlock("blood altar", "sacrificial dagger", String.valueOf(s.lp()))),
                p(new Primitive.UseHeldItem("food", 1)));
        if (goal instanceof Goal.ChargeOrb s) return List.of(
                p(new Primitive.Navigate("blood altar")),
                p(new Primitive.InteractWithBlock("blood altar", "blood orb", String.valueOf(s.lp()))));
        if (goal instanceof Goal.Smeltery s) return s.empty()
                ? List.of(p(new Primitive.Navigate("smeltery controller")),
                        p(new Primitive.InteractWithBlock("smeltery faucet", "", "empty")),
                        p(new Primitive.Transfer("smeltery", "inventory", "cast metal", 0)))
                : List.of(p(new Primitive.Navigate("smeltery controller")),
                        p(new Primitive.Observe("smeltery controller")));
        if (goal instanceof Goal.EncodePattern e) return List.of(obtain("ae2:blank_pattern", 1),
                p(new Primitive.Navigate("pattern provider")),
                p(new Primitive.InteractWithBlock("pattern provider", "ae2:blank_pattern", e.item())));
        if (goal instanceof Goal.Explore e) return List.of(
                p(new Primitive.Navigate(e.kind(), "explore")), p(new Primitive.Observe(e.kind())));
        if (goal instanceof Goal.DragonFight) return List.of(
                p(new Primitive.Navigate("ender dragon")),
                p(new Primitive.Dig("end crystal", "", 0)),
                p(new Primitive.Place("minecraft:dirt", 0)),
                p(new Primitive.Attack("ender dragon", "", 0)),
                p(new Primitive.Navigate("exit portal")));
        if (goal instanceof Goal.RespawnDragon) return List.of(obtain("minecraft:end_crystal", 4),
                p(new Primitive.Navigate("exit portal")),
                p(new Primitive.Place("minecraft:end_crystal", 4)));
        if (goal instanceof Goal.Retrieve r) {
            List<Node> out = new ArrayList<>(List.of(
                    p(new Primitive.Navigate(r.dim() + " " + r.x() + " " + r.y() + " " + r.z())),
                    p(new Primitive.Transfer("world", "inventory", "dropped things", 0))));
            out.addAll(ofGoal(r.then()));
            return out;
        }
        if (goal instanceof Goal.Job j) return ofJob(j.job());
        if (goal instanceof Goal.Duty) return List.of(p(new Primitive.Observe("work orders")));
        if (goal instanceof Goal.Farm) return List.of(); // vague: no item/amount, clarified, never executed
        return List.of();
    }

    /** Every job label as a composition over primitives. */
    public static List<Node> ofJob(String job) {
        return switch (job) {
            case "farm", "sugarcane", "melon", "cocoa", "grass", "snow", "amethyst", "trees", "break" -> List.of(
                    p(new Primitive.Navigate(job)), p(new Primitive.Dig(job, "", 0)),
                    p(new Primitive.Place("seed/sapling", 0)),
                    p(new Primitive.Transfer("world", "inventory", "drops", 0)));
            case "honey" -> List.of(p(new Primitive.Navigate("beehive")),
                    p(new Primitive.InteractWithBlock("beehive", "minecraft:glass_bottle")),
                    p(new Primitive.Transfer("world", "inventory", "minecraft:honey_bottle", 0)));
            case "fish" -> ofSource("fish", 0, new Source(Source.Kind.FISHING, "water", 1, 1, "minecraft:fishing_rod"))
                    .stream().map(Composition::p).toList();
            case "shear" -> List.of(p(new Primitive.Navigate("sheep")),
                    p(new Primitive.InteractWithEntity("sheep", "minecraft:shears", 0)),
                    p(new Primitive.Transfer("world", "inventory", "wool", 0)));
            case "milk" -> List.of(p(new Primitive.Navigate("cow")),
                    p(new Primitive.InteractWithEntity("cow", "minecraft:bucket", 0)),
                    p(new Primitive.Transfer("world", "inventory", "minecraft:milk_bucket", 0)));
            case "breed" -> List.of(p(new Primitive.Navigate("animals")),
                    p(new Primitive.InteractWithEntity("animal", "breeding food", 0)),
                    p(new Primitive.Wait("young grows")));
            case "butcher", "guard" -> List.of(p(new Primitive.Navigate(job)),
                    p(new Primitive.Observe(job)), p(new Primitive.Attack(job, "", 0)),
                    p(new Primitive.Transfer("world", "inventory", "drops", 0)));
            case "collect" -> List.of(p(new Primitive.Navigate("drops")),
                    p(new Primitive.Transfer("world", "inventory", "drops", 0)));
            case "torch" -> List.of(p(new Primitive.Navigate("dark cells")),
                    p(new Primitive.Place("minecraft:torch", 0)));
            case "extinguish" -> List.of(p(new Primitive.Navigate("fire")),
                    p(new Primitive.Dig("fire", "", 0)));
            case "use" -> List.of(p(new Primitive.Navigate("block")),
                    p(new Primitive.InteractWithBlock("block", "")));
            case "fill", "empty", "provide", "keep", "haul", "sort" -> List.of(
                    p(new Primitive.Navigate("containers")), p(new Primitive.Observe("containers")),
                    p(new Primitive.Transfer("container", "container", "items", 0)));
            case "brew" -> List.of(obtain("brewing ingredients", 1),
                    p(new Primitive.Navigate("minecraft:brewing_stand")),
                    p(new Primitive.Transfer("inventory", "minecraft:brewing_stand", "ingredients", 0)),
                    p(new Primitive.Wait("minecraft:brewing_stand processes")),
                    p(new Primitive.Transfer("minecraft:brewing_stand", "inventory", "potion", 0)));
            case "refuel" -> ofGoal(new Goal.Refuel());
            default -> List.of();
        };
    }
}
