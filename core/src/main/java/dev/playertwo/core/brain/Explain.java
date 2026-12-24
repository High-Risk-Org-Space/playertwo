package dev.playertwo.core.brain;

import dev.playertwo.core.plan.Step;
import dev.playertwo.core.survival.Instinct;
import java.util.List;

/** The answer to "why": what it is after, where that stands in the plan and what comes next, as a person would say it. */
public final class Explain {
    private static final int AHEAD = 3;

    /**
     * @param remaining what is left of the plan, the step in hand first
     * @param total     how many steps the plan had
     * @param doing     what its hands and feet are at, as the end of "Right now I'm ..."
     */
    public static String why(Goal goal, boolean ownIdea, List<Step> remaining, int total, Instinct.Reflex reflex, String doing, String problem) {
        StringBuilder b = new StringBuilder(aim(goal));
        if (ownIdea) b.append(" (nobody asked; I had time)");
        b.append('.');
        if (!remaining.isEmpty()) {
            Step now = remaining.get(0);
            b.append("\nStep ").append(Math.max(1, total - remaining.size() + 1)).append(" of ").append(Math.max(total, remaining.size()))
                    .append(": ").append(phrase(now));
            String use = use(now, remaining.subList(1, remaining.size()));
            if (!use.isEmpty()) b.append(", ").append(use);
            b.append('.');
        }
        String first = urgent(reflex);
        b.append("\nRight now I'm ").append(first.isEmpty() ? doing : first + ", then I'll carry on").append('.');
        if (remaining.size() > 1) {
            b.append("\nAfter this: ");
            for (int i = 1; i < Math.min(remaining.size(), AHEAD + 1); i++) b.append(i > 1 ? ", then " : "").append(phrase(remaining.get(i)));
            if (remaining.size() > AHEAD + 1) b.append(", and ").append(remaining.size() - AHEAD - 1).append(" more");
            b.append('.');
        }
        if (!problem.isEmpty()) b.append("\nThe trouble: ").append(plain(problem)).append('.');
        return b.toString();
    }

    /** An id as words: the namespace and underscores are for machines. */
    public static String name(String id) { return id.substring(id.indexOf(':') + 1).replace('_', ' ').replace('/', ' '); }

    private static String aim(Goal g) {
        if (g instanceof Goal.Obtain o) return "I'm trying to get " + o.count() + " " + name(o.item());
        if (g instanceof Goal.Follow) return "I'm just following you";
        if (g instanceof Goal.Stay) return "I'm staying put";
        if (g instanceof Goal.Come) return "I'm coming to you";
        if (g instanceof Goal.Sleep) return "I'm going to sleep";
        if (g instanceof Goal.Farm) return "I'm trying to look after the crops";
        if (g instanceof Goal.Unload) return "I'm trying to put away what I'm carrying";
        if (g instanceof Goal.Refuel) return "I'm trying to refuel things";
        if (g instanceof Goal.Sacrifice s) return "I'm trying to put about " + s.lp() + " LP into the blood altar";
        if (g instanceof Goal.ChargeOrb s) return "I'm trying to put about " + s.lp() + " LP into the soul network the blood orb is bound to";
        if (g instanceof Goal.Smeltery s) return s.empty() ? "I'm trying to cast out the smeltery" : "I'm trying to check the smeltery";
        if (g instanceof Goal.Deliver d) return "I'm trying to bring " + name(d.item()) + " to " + (d.to().equals("owner") ? "you" : d.to());
        if (g instanceof Goal.GoTo t) return "I'm trying to get to " + t.place();
        if (g instanceof Goal.Job j) return "I'm working as asked: " + j.job().toString().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
        if (g instanceof Goal.Duty) return "I'm on duty, taking work orders";
        if (g instanceof Goal.Scan) return "I'm trying to see what's in the containers";
        if (g instanceof Goal.DragonFight) return "I'm fighting the ender dragon";
        if (g instanceof Goal.RespawnDragon) return "I'm respawning the ender dragon";
        if (g instanceof Goal.Retrieve) return "I'm going back for the things I dropped when I died";
        if (g instanceof Goal.Build b) return "I'm trying to build the " + b.name();
        if (g instanceof Goal.Enchant e) return "I'm trying to enchant " + (e.item().isEmpty() ? "my gear" : name(e.item()))
                + (e.enchantment().isEmpty() ? "" : " with " + e.enchantment().replace('_', ' '));
        if (g instanceof Goal.Anvil a) return "I'm trying to " + (a.combine() ? "combine " : "repair ")
                + (a.item().isEmpty() ? "my gear" : name(a.item())) + " on an anvil";
        if (g instanceof Goal.EncodePattern e) return "I'm trying to encode an AE2 pattern for " + name(e.item()) + " and fit it into a pattern provider";
        if (g instanceof Goal.Grindstone gr) return "I'm trying to grind the enchantments off "
                + (gr.item().isEmpty() ? "my gear" : name(gr.item()));
        if (g instanceof Goal.Explore e) return e.kind().equals("stronghold") ? "I'm trying to find the stronghold by throwing eyes of ender"
                : e.kind().equals("fortress") ? "I'm trying to find a nether fortress by sweeping east and west"
                : e.kind().equals("nether") ? "I'm trying to get through a portal into the nether"
                : e.kind().equals("overworld") ? "I'm trying to get back through a portal to the overworld"
                : e.kind().equals("end") ? "I'm trying to reach the end portal, fill its frames and go through"
                : "I'm exploring " + e.kind();
        return "I'm trying to flatten the ground";
    }

    private static String phrase(Step s) {
        if (s instanceof Step.Gather g) {
            String item = name(g.item()), from = name(g.source().id());
            return switch (g.source().kind()) {
                case CHEST -> "taking " + item + " out of storage";
                case PEER -> "borrowing " + item + " from a companion";
                case MOB -> "hunting " + from + " for " + item;
                case INTERACT -> "getting " + item + " from a " + from;
                case FISHING -> "fishing for " + item;
                default -> from.equals(item) ? "collecting " + item : "mining " + from + " for " + item;
            };
        }
        if (s instanceof Step.Build b) return "building the " + b.build().name();
        var c = (Step.Craft) s;
        String station = c.support().station();
        // some stations are written as a recipe for one ("cast|basin|fluid"); the block is the second part
        if (station != null && station.contains("|")) station = station.split("\\|")[1];
        return "making " + name(c.recipe().output()) + (station == null ? "" : " with the " + name(station));
    }

    /** What a step is for: the first later step that uses what it yields. */
    private static String use(Step now, List<Step> later) {
        if (now instanceof Step.Build) return "";
        String made = now instanceof Step.Gather g ? g.item() : ((Step.Craft) now).recipe().output();
        for (Step s : later) {
            if (!(s instanceof Step.Craft c)) continue;
            String product = name(c.recipe().output());
            if (made.equals(c.support().station())) return "so I have somewhere to make " + product;
            if (c.support().requires().contains(made) || c.recipe().inputs().stream().anyMatch(i -> i.alternatives().contains(made))) return "so I can make " + product;
        }
        return "";
    }

    /** A failure in plain words: what it means, not just the internal reason. */
    public static String plain(String problem) {
        String p = problem.replaceAll("[a-z0-9_.-]+:(?=[a-z])", "").replace('_', ' ').replaceAll("\\.$", "");
        if (p.contains("couldn't find or reach enough")) return p + " — none was found nearby, or it could not be reached safely";
        if (p.contains("can't get to")) return p + " — the way there was blocked";
        if (p.contains("missing ingredients")) return p + " — the materials for it were not in hand";
        if (p.contains("don't know how to get")) return p + " — no known recipe or source for it here";
        if (p.contains("right tool")) return p + " — a better tool is needed first";
        if (p.contains("can't get out from underground")) return p + " — it was trapped below ground";
        if (p.contains("stuck on")) return p + " — it kept failing and gave up for now";
        return p;
    }

    private static String urgent(Instinct.Reflex r) {
        return switch (r) {
            case ESCAPE_FIRE -> "getting out of the fire";
            case SURFACE -> "going up for air";
            case FLEE -> "running from danger";
            case FIGHT -> "fighting something off";
            case EAT -> "eating";
            case EXTINGUISH -> "putting myself out";
            default -> "";
        };
    }
}
