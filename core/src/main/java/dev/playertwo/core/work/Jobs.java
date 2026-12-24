package dev.playertwo.core.work;

import java.util.*;

/** Every kind of area work, and the words a player may use for it. A job name is an
 * order label, never an executor: each decomposes into primitives in
 * {@code dev.playertwo.core.plan.Composition#ofJob}
 * (docs/taxonomy-composition-spec.md). */
public final class Jobs {
    private Jobs() {}

    private static final Map<String, String> WORDS = new LinkedHashMap<>();
    /** Canonical job names, in menu order. */
    public static final List<String> ALL = List.of("farm", "trees", "sugarcane", "melon", "cocoa", "honey", "grass", "snow", "amethyst", "fish",
            "break", "use", "shear", "milk", "breed", "butcher", "collect", "torch", "extinguish", "guard", "fill", "empty", "provide", "keep",
            "haul", "sort", "brew", "refuel");
    /** Production jobs: no longer orders. Producing is a quantified item goal ("get 5 wheat")
     *  through the planner, which prices chest/ripe/grow/wild sources; a category order
     *  naming no item or amount cannot be executed. Kept listed so legacy saved orders
     *  and vague chat are recognised and clarified instead of silently run. */
    public static final Set<String> PRODUCTION = Set.of("farm", "trees", "sugarcane", "melon", "cocoa",
            "honey", "grass", "snow", "amethyst", "fish", "shear", "milk", "breed", "butcher");
    /** Jobs that move items between the work area and somewhere else, so they need a second place. */
    public static final Set<String> LINKED = Set.of("fill", "empty", "provide", "haul");
    /** Jobs that do nothing without a filter naming what they are about. */
    public static final Set<String> FILTERED = Set.of("break", "use", "provide", "keep", "brew");

    private static void words(String job, String... words) { for (String w : words) WORDS.put(w, job); }

    static {
        for (String j : ALL) WORDS.put(j, j);
        words("farm", "crops", "farming", "harvest crops", "tend crops");
        words("trees", "tree", "chop trees", "cut trees", "lumber", "woodcutting", "fell trees");
        words("sugarcane", "sugar cane", "cane", "bamboo", "cactus", "harvest sugarcane");
        words("melon", "melons", "pumpkins", "pumpkin");
        words("cocoa", "cocoa beans");
        words("honey", "beehives", "hives");
        words("grass", "cut grass", "clear grass", "weeds", "weeding");
        words("snow", "clear snow", "shovel snow");
        words("amethyst", "amethysts", "crystals");
        words("fish", "fishing", "go fishing");
        words("break", "break blocks", "mine blocks");
        words("use", "use on", "crank", "turn the crank", "right click");
        words("shear", "shear sheep", "shearing");
        words("milk", "milk cows", "milking");
        words("breed", "breed animals", "breeding");
        words("butcher", "cull", "butcher animals", "slaughter");
        words("collect", "collect drops", "pick up", "pick up items", "collect items", "gather drops");
        words("torch", "torches", "place torches", "light up", "light up the area");
        words("extinguish", "put out fires", "put out fire", "firefighting");
        words("guard", "guard here", "guard area", "guard this area", "patrol");
        words("fill", "fill up");
        words("empty", "empty out");
        words("provide", "supply");
        words("keep", "keep stocked", "stock");
        words("haul", "transport", "move items", "courier");
        words("sort", "tidy", "tidy up", "sort chests", "organise", "organize");
        words("brew", "brewing", "brew potions");
        words("refuel", "fuel", "feed generators");
    }

    public static Optional<String> named(String words) { return Optional.ofNullable(WORDS.get(words.trim().toLowerCase(Locale.ROOT))); }

    /** The progression skill a job exercises — a label for experience, not an executor category. */
    public static String skillOf(String job) {
        return switch (job) {
            case "farm", "sugarcane", "melon", "cocoa", "honey", "grass", "snow" -> "farming";
            case "trees", "break", "amethyst" -> "mining";
            case "shear", "milk", "breed", "butcher" -> "husbandry";
            case "guard" -> "combat";
            case "fish" -> "fishing";
            case "brew", "refuel", "use" -> "crafting";
            default -> "hauling";
        };
    }
}
