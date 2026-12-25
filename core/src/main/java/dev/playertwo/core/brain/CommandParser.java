package dev.playertwo.core.brain;

import dev.playertwo.core.work.Jobs;
import java.util.*;
import java.util.regex.*;

/** Offline chat understanding; the LLM layer falls back to this when unavailable. */
public final class CommandParser {
    private static final Pattern GET = Pattern.compile("^(?:get|gather|craft|make|collect|fetch|mine)\\s+(?:(\\d+)\\s+)?(.+)$");

    private final Set<String> knownItems;
    private final Map<String, Set<String>> idsByDisplay = new HashMap<>();
    private final Set<String> itemFormIds;

    /** @param knownItems full ids (namespace:path) of every registered item, for fuzzy name matching */
    public CommandParser(Collection<String> knownItems) { this(knownItems, Map.of()); }

    /**
     * @param displayNames id -> localized display name a player sees (null/absent: no localized name).
     *        Perception is by display name first; ids are the exact fallback. See
     *        docs/order-name-perception-spec.md.
     */
    public CommandParser(Collection<String> knownItems, Map<String, String> displayNames) {
        this(knownItems, displayNames, knownItems);
    }

    /** @param itemFormIds ids obtainable as an item; a display name shared by one item form
     *        and block-only wall variants ("Torch" / wall torch) perceives the item form. */
    public CommandParser(Collection<String> knownItems, Map<String, String> displayNames, Collection<String> itemFormIds) {
        this.knownItems = new HashSet<>(knownItems);
        this.itemFormIds = new HashSet<>(itemFormIds);
        displayNames.forEach((id, name) -> {
            if (name != null && !name.isBlank())
                idsByDisplay.computeIfAbsent(normalize(name), k -> new TreeSet<>()).add(id);
        });
    }

    /** Player-typed form: case, apostrophes and punctuation do not change the name. */
    public static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replace('’', '\'').replace("'", "")
                .replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
    }

    /** Several orders in one line, in order; {@code append} means after what's already being done. */
    public record Order(List<Goal> goals, boolean append) {}

    private static final Pattern APPEND = Pattern.compile("^(?:also|then|after that|afterwards|next|and then|when you're done,?|queue)\\s+(.+)$");
    private static final Pattern SPLIT = Pattern.compile("\\s*(?:;|,?\\s+(?:and\\s+)?then\\s+)\\s*");
    private static final Pattern BRING = Pattern.compile("^(?:bring|deliver|send|take)\\s+(me\\s+)?(?:(\\d+)\\s+)?(.+?)(?:\\s+to\\s+(?:the\\s+)?(.+?))?$");
    private static final Pattern REQUEST = Pattern.compile("^request\\s+(.+?)(?:\\s+(?:into|to|in)\\s+(?:the\\s+)?([a-z0-9_]+))?$");
    private static final Pattern GOTO = Pattern.compile("^(?:go|walk|head|return)\\s+(?:back\\s+)?(?:to\\s+)?(?:the\\s+)?([a-z0-9_]+)$");
    private static final Pattern RADIUS = Pattern.compile("^(.+?)(?:\\s+(?:radius\\s+|r)?(\\d+))?$");
    private static final Pattern ENCHANT = Pattern.compile("^enchant(?:\\s+(?:my\\s+|the\\s+|your\\s+)?(.+?))?(?:\\s+with\\s+([a-z][a-z ]*?)(?:\\s+\\d+)?)?$");
    private static final Pattern ANVIL = Pattern.compile("^(repair|combine|fix|mend)(?:\\s+(?:my\\s+|the\\s+|your\\s+)?(.+?))?$");
    private static final Pattern GRIND = Pattern.compile("^(?:disenchant|grindstone|grind)(?:\\s+(?:my\\s+|the\\s+|your\\s+)?(.+?))?$");
    public static final int DEFAULT_RADIUS = 8;

    /** Empty unless every part of the line is understood. */
    public Optional<Order> parseOrder(String text) {
        String t = clean(text);
        boolean append = false;
        Matcher a = APPEND.matcher(t);
        if (a.matches()) { append = true; t = a.group(1); }
        List<Goal> goals = new ArrayList<>();
        for (String part : SPLIT.split(t)) {
            List<Goal> g = parseAll(part);
            if (g.isEmpty()) return Optional.empty();
            goals.addAll(g);
        }
        return goals.isEmpty() ? Optional.empty() : Optional.of(new Order(goals, append));
    }

    private static String clean(String text) { return text.toLowerCase(Locale.ROOT).trim().replaceAll("[.!?]+$", ""); }

    private List<Goal> parseAll(String t) {
        Matcher r = REQUEST.matcher(t);
        if (r.matches()) {
            // "request 64 torch, 8 bread into home": each is got, then taken there.
            String to = r.group(2) == null ? "owner" : r.group(2);
            List<Goal> out = new ArrayList<>();
            for (String one : r.group(1).split("\\s*(?:,|\\band\\b)\\s*")) {
                Matcher m = Pattern.compile("^(?:(\\d+)\\s+)?(.+)$").matcher(one);
                if (!m.matches()) return List.of();
                int n = m.group(1) == null ? 1 : Integer.parseInt(m.group(1));
                var id = resolve(m.group(2));
                if (id.isEmpty()) return List.of();
                out.add(new Goal.Obtain(id.get(), n));
                out.add(new Goal.Deliver(id.get(), n, to));
            }
            return out;
        }
        Matcher b = BRING.matcher(t);
        if (b.matches()) {
            int n = b.group(2) == null ? 1 : Integer.parseInt(b.group(2));
            var id = resolve(b.group(3));
            String to = b.group(4) == null || b.group(4).equals("me") ? "owner" : b.group(4);
            if (id.isPresent() && (b.group(1) != null || b.group(4) != null))
                return List.of(new Goal.Obtain(id.get(), n), new Goal.Deliver(id.get(), n, to));
        }
        return parse(t).map(List::of).orElse(List.of());
    }

    public Optional<Goal> parse(String text) {
        String t = clean(text);
        if (t.matches("(come( here)?|come to me)")) return Optional.of(new Goal.Come());
        if (t.matches("(sleep|go to sleep|go to bed)")) return Optional.of(new Goal.Sleep());
        if (t.matches("(follow( me)?|come with me|guard( me)?|protect( me)?)")) return Optional.of(new Goal.Follow());
        if (t.matches("(stay|wait|stop|stay here|hold)")) return Optional.of(new Goal.Stay());
        if (t.matches("(flatten|level)( (the |this )?(area|ground|land))?")) return Optional.of(new Goal.Flatten());
        if (t.matches("(unload|unload (your )?(inventory|stuff|items)|drop (it )?off|drop off (your )?(stuff|items|inventory)|empty (out )?(your )?(inventory|backpack)|store (your )?(stuff|items)|put (your )?(stuff|things|items) away|stash (your )?(stuff|items))")) return Optional.of(new Goal.Unload());
        if (t.matches("(refuel|fuel( up)?|feed)( (the |your )?(generators?|machines?|burners?|endoflames?))?")) return Optional.of(new Goal.Refuel());
        Matcher orb = Pattern.compile("^(?:charge|fill)(?: the| my| your)? (?:blood orb|soul network|orb)(?: (?:with )?(\\d+) ?(?:lp|life essence))?$").matcher(t);
        if (orb.matches()) {
            int lp = orb.group(1) == null ? 1000 : Math.max(200, Math.min(100000, Integer.parseInt(orb.group(1))));
            return Optional.of(new Goal.ChargeOrb(lp));
        }
        Matcher sac = Pattern.compile("^(?:sacrifice|give blood|fill (?:the )?blood altar|charge (?:the )?blood altar)(?: (?:with )?(\\d+) ?(?:lp|life essence))?$").matcher(t);
        if (sac.matches()) {
            int lp = sac.group(1) == null ? (t.startsWith("fill") || t.startsWith("charge") ? 10000 : 1000)
                    : Math.max(200, Math.min(100000, Integer.parseInt(sac.group(1))));
            return Optional.of(new Goal.Sacrifice(lp));
        }
        if (t.matches("(empty|drain|clear|cast out)( (the|your|my))? (smeltery|foundry)")) return Optional.of(new Goal.Smeltery(true));
        if (t.matches("((check|inspect)( on)?|what( is|'s|s)? in)( (the|your|my))? (smeltery|foundry)\\??") || t.matches("(smeltery|foundry)")) return Optional.of(new Goal.Smeltery(false));
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (shelter|house|hut)( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.shelter());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (nether )?portal( frame)?( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.portal());
        var layout = layoutBuild(t);
        if (layout.isPresent()) return layout;
        var machine = machineBuild(t);
        if (machine.isPresent()) return machine;
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (tinkers'? )?smeltery( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.smeltery());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (tinkers'? )?foundry( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.foundry());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (seared |tinkers'? )?melter( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.melter());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (scorched |tinkers'? )?alloyer( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.alloyer());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? coke oven( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.cokeOven());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (crude )?blast furnace( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.blastFurnace());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? improved blast furnace( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.improvedBlastFurnace());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? alloy kiln( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.alloyKiln());
        // Modded structures: the layout is gathered and placed like a shelter; powering it
        // (mana, source, LP) is not part of the build order. See docs/adapter-stations.md.
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (terra plate|terrestrial agglomeration plate)( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.terraPlate());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (alfheim portal|elven gateway|portal to alfheim)( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.alfheimPortal());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? runic altar( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.runicAltar());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (enchanting ring|bookshelf ring|enchanting setup)( here)?"))
            return dev.playertwo.core.blueprint.Blueprints.named("enchanting ring").map(Goal.class::cast);
        if (t.matches("(build|make|put up)( me)?( a| an| the)? enchanting apparatus( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.enchantingApparatus());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? imbuement chamber( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.imbuementChamber());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? infusion altar( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.infusionAltar());
        // Power supplies: semi-permanent generation the refuel order then feeds.
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (mana setup|endoflame setup|mana generation setup)( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.manaSetup());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (source setup|volcanic sourcelink setup|sourcelink setup|source generation setup)( here)?"))
            return Optional.of(dev.playertwo.core.blueprint.Blueprints.sourceSetup());
        if (t.matches("(build|make|put up)( me)?( a| an| the)? source relay( here)?"))
            return dev.playertwo.core.blueprint.Blueprints.named("source relay").map(Goal.class::cast);
        if (t.matches("(build|make|put up)( me)?( a| an| the)? scribe'?s? table( here)?"))
            return dev.playertwo.core.blueprint.Blueprints.named("scribes table").map(Goal.class::cast);
        if (t.matches("(build|make|put up)( me)?( a| an| the)? (mycelial|agronomic|vitalic|alchemical) (source|sourcelink) setup( here)?")) {
            String kind = t.replaceAll(".*(mycelial|agronomic|vitalic|alchemical).*", "$1");
            return dev.playertwo.core.blueprint.Blueprints.named(kind + " sourcelink setup").map(Goal.class::cast);
        }
        Matcher blood = Pattern.compile("^(?:build|make|put up)(?: me)?(?: a| an| the)?(?: tier (\\d))? blood altar(?: here)?$").matcher(t);
        if (blood.matches()) {
            int tier = blood.group(1) == null ? 2 : Integer.parseInt(blood.group(1));
            if (tier >= 1 && tier <= 5) return Optional.of(dev.playertwo.core.blueprint.Blueprints.bloodAltar(tier));
            return Optional.empty(); // tier 6 has no survival caps; don't silently build a lesser altar
        }
        Matcher e = ENCHANT.matcher(t);
        if (e.matches()) {
            String wanted = e.group(2) == null ? "" : e.group(2).trim().replace(' ', '_');
            if (e.group(1) == null) return Optional.of(new Goal.Enchant("", wanted));
            var id = resolve(e.group(1));
            if (id.isPresent()) return Optional.of(new Goal.Enchant(id.get(), wanted));
            return Optional.empty();
        }
        Matcher av = ANVIL.matcher(t);
        if (av.matches()) {
            boolean combine = av.group(1).equals("combine");
            if (av.group(2) == null) return Optional.of(new Goal.Anvil("", combine));
            var id = resolve(av.group(2));
            if (id.isPresent()) return Optional.of(new Goal.Anvil(id.get(), combine));
            return Optional.empty();
        }
        Matcher enc = Pattern.compile("^(?:encode|make|write)(?: a| an| the)?(?: ae2| me)? pattern(?: for)? (.+)$").matcher(t);
        if (enc.matches()) {
            var id = resolve(enc.group(1));
            if (id.isPresent()) return Optional.of(new Goal.EncodePattern(id.get()));
            return Optional.empty();
        }
        Matcher gr = GRIND.matcher(t);
        if (gr.matches()) {
            if (gr.group(1) == null) return Optional.of(new Goal.Grindstone(""));
            var id = resolve(gr.group(1));
            if (id.isPresent()) return Optional.of(new Goal.Grindstone(id.get()));
            return Optional.empty();
        }
        // Explicit portal travel: through a nearby lit/unlit portal (lighting it if carrying flint and
        // steel), walking back to the remembered portal first when it is not nearby. "enter the end"
        // also digs down to the stronghold portal room and fills its frames with carried eyes.
        if (t.matches("(enter|go to|go into|travel to|head to)( the)? nether( portal)?")) return Optional.of(new Goal.Explore("nether", 0));
        if (t.matches("(enter|return to|go to|go back to|travel to|head to)( the)? overworld")) return Optional.of(new Goal.Explore("overworld", 0));
        if (t.matches("(enter|go to|go into|travel to|head to)( the)? end( portal)?")) return Optional.of(new Goal.Explore("end", 0));
        if (t.matches("(find|locate|search for|look for)( a| the)? (stronghold|end portal)")) return Optional.of(new Goal.Explore("stronghold", 0));
        if (t.matches("(find|locate|search for|look for)( a| the)? (nether )?fortress")) return Optional.of(new Goal.Explore("fortress", 0));
        // Finding is biome/xyz-scoped (docs/finding-and-exploration.md): biome and
        // structure targets by id or plain name; anything else find-shaped
        // is excluded named, never wandered after.
        Matcher findKind = Pattern.compile("^(?:find|locate|search for|look for)(?: a| the)? (biome|structure) ([a-z0-9_:/ ]+)$").matcher(t);
        if (findKind.matches()) return Optional.of(new Goal.Explore(
                findKind.group(1) + ":" + findId(findKind.group(2)), 0));
        Matcher findNamed = Pattern.compile("^(?:find|locate|search for|look for)(?: a| the)? ([a-z0-9_ ]+) (biome|structure)$").matcher(t);
        if (findNamed.matches()) return Optional.of(new Goal.Explore(
                findNamed.group(2) + ":" + findId(findNamed.group(1)), 0));
        Matcher findOther = Pattern.compile("^(?:find|locate|search for|look for)(?: a| the)? ([a-z0-9_:/ ]+)$").matcher(t);
        if (findOther.matches())
            return Optional.of(new Goal.Explore("other:" + findOther.group(1).trim().replace(' ', '_'), 0));
        Matcher explore = Pattern.compile("^explore (north|south|east|west)(?: (\\d+))?$").matcher(t);
        if (explore.matches()) return Optional.of(new Goal.Explore(explore.group(1),
                explore.group(2) == null ? 0 : Math.max(1, Math.min(4096, Integer.parseInt(explore.group(2))))));
        Matcher m = GET.matcher(t);
        if (m.matches()) {
            int n = m.group(1) == null ? 1 : Integer.parseInt(m.group(1));
            Optional<Goal> got = resolve(m.group(2)).map(id -> new Goal.Obtain(id, n));
            if (got.isPresent()) return got;
        }
        if (t.matches("(work|get to work|start work(ing)?|on duty|do your (job|duties|orders)|follow your orders)")) return Optional.of(new Goal.Duty());
        if (t.matches("(scan|check|look in|look through)( (the |your |nearby )?(chests|storage|containers))?")) return Optional.of(new Goal.Scan());
        if (t.matches("((fight|kill|slay|beat|take on|help (me )?(fight|kill)) (the )?(ender )?dragon|dragon fight|fight the dragon with me)")) return Optional.of(new Goal.DragonFight());
        if (t.matches("((respawn|resummon|summon|bring back|revive) (the )?(ender )?dragon( again)?|respawn the dragon)")) return Optional.of(new Goal.RespawnDragon());
        Matcher coords = Pattern.compile("^(?:go|walk|head)(?: to)? (-?\\d+) (-?\\d+) (-?\\d+)$").matcher(t);
        if (coords.matches()) return Optional.of(new Goal.GoTo(coords.group(1) + " " + coords.group(2) + " " + coords.group(3)));
        Matcher g = GOTO.matcher(t);
        if (g.matches()) return Optional.of(new Goal.GoTo(g.group(1)));
        Matcher j = RADIUS.matcher(t);
        if (j.matches()) {
            var job = Jobs.named(j.group(1));
            if (job.isPresent() && !dev.playertwo.core.work.Jobs.PRODUCTION.contains(job.get())) return Optional.of(new Goal.Job(job.get(), j.group(2) == null ? DEFAULT_RADIUS
                    : Math.max(1, Math.min(dev.playertwo.core.work.Order.MAX_RADIUS, Integer.parseInt(j.group(2))))));
        }
        return Optional.empty();
    }

    /** Biome/structure id from chat: id form kept, plain words become minecraft:<words>. */
    private static String findId(String words) {
        String w = words.trim().replace(' ', '_');
        return w.contains(":") ? w : "minecraft:" + w;
    }

    /**
     * An arbitrary layout, the build primitive stated directly: "build layout stone bricks at 0 0 0,
     * oak stairs at 1 0 0 facing north, glass at 0 1 0". Offsets are from where the companion
     * stands when the order starts; each cell is exact (that block, that state). A state list
     * rides in brackets joined with '+' ("oak_stairs[facing=north+half=top] at 1 0 0"), since
     * commas separate cells. An unknown item, a repeated cell, or an offset beyond 64 refuses
     * the whole order rather than guessing at part of it. Named blueprints are data over the
     * same Goal.Build; this is the layout itself.
     */
    private Optional<Goal> layoutBuild(String t) {
        Matcher m = Pattern.compile("^build layout (.+)$").matcher(t);
        if (!m.matches()) return Optional.empty();
        List<Goal.Placement> placements = new ArrayList<>();
        Set<String> cells = new HashSet<>();
        for (String cell : m.group(1).split(",")) {
            Matcher c = Pattern.compile("^\\s*(.+?) at (-?\\d+) (-?\\d+) (-?\\d+)(?: facing (north|south|east|west|up|down))?\\s*$")
                    .matcher(cell.trim());
            if (!c.matches()) return Optional.empty();
            String name = c.group(1).trim(), state = "";
            Matcher bracket = Pattern.compile("^(.+?)\\[([a-z0-9_]+=[a-z0-9_]+(?:\\+[a-z0-9_]+=[a-z0-9_]+)*)\\]$").matcher(name);
            if (bracket.matches()) { name = bracket.group(1).trim(); state = bracket.group(2).replace('+', ','); }
            if (c.group(5) != null) state = state.isEmpty() ? "facing=" + c.group(5) : state + ",facing=" + c.group(5);
            var id = resolve(name);
            if (id.isEmpty()) return Optional.empty();
            int x = Integer.parseInt(c.group(2)), y = Integer.parseInt(c.group(3)), z = Integer.parseInt(c.group(4));
            if (Math.abs(x) > 64 || Math.abs(y) > 64 || Math.abs(z) > 64) return Optional.empty();
            if (!cells.add(x + "," + y + "," + z)) return Optional.empty();
            placements.add(new Goal.Placement(x, y, z, id.get(), true, state));
        }
        if (placements.isEmpty() || placements.size() > 1024) return Optional.empty();
        return Optional.of(new Goal.Build("layout", placements));
    }

    /** "build a create press" / "build an me network" / "build a mekanism crusher": the machine setups in Blueprints. */
    private static Optional<Goal> machineBuild(String t) {
        var m = Pattern.compile("(?:build|make|put up)(?: me)?(?: a| an| the)? (.+?)(?: setup| here)?$").matcher(t);
        if (!m.matches()) return Optional.empty();
        String what = m.group(1).replace(' ', '_');
        return switch (what) {
            case "create_millstone", "millstone" -> dev.playertwo.core.blueprint.Blueprints.named("create_millstone").map(Goal.class::cast);
            case "create_press", "mechanical_press" -> dev.playertwo.core.blueprint.Blueprints.named("create_press").map(Goal.class::cast);
            case "create_saw", "mechanical_saw" -> dev.playertwo.core.blueprint.Blueprints.named("create_saw").map(Goal.class::cast);
            case "create_mixer", "mechanical_mixer" -> dev.playertwo.core.blueprint.Blueprints.named("create_mixer").map(Goal.class::cast);
            case "create_compactor", "create_compacting", "compactor" -> dev.playertwo.core.blueprint.Blueprints.named("create_compactor").map(Goal.class::cast);
            case "create_crusher", "create_crushing_wheels", "crushing_wheels" -> dev.playertwo.core.blueprint.Blueprints.named("create_crusher").map(Goal.class::cast);
            case "ae2_inscriber", "inscriber" -> dev.playertwo.core.blueprint.Blueprints.named("ae2_inscriber").map(Goal.class::cast);
            case "ae2_charger", "charger" -> dev.playertwo.core.blueprint.Blueprints.named("ae2_charger").map(Goal.class::cast);
            case "me_network", "ae2_network" -> dev.playertwo.core.blueprint.Blueprints.named("ae2_network").map(Goal.class::cast);
            case "me_controller_network", "ae2_controller_network", "full_me_network", "controller_network" ->
                    dev.playertwo.core.blueprint.Blueprints.named("ae2_controller_network").map(Goal.class::cast);
            case "large_me_network", "ae2_large_network", "big_me_network", "dense_me_network" ->
                    dev.playertwo.core.blueprint.Blueprints.named("ae2_large_network").map(Goal.class::cast);
            case "thermal_generator", "thermal_power_plant", "stirling_dynamo", "power_plant", "generator" ->
                    dev.playertwo.core.blueprint.Blueprints.named("thermal_generator").map(Goal.class::cast);
            case "ender_io_generator", "enderio_generator", "ender_io_power_plant" ->
                    dev.playertwo.core.blueprint.Blueprints.named("enderio_generator").map(Goal.class::cast);
            case "powah_generator", "powah_power_plant", "furnator" ->
                    dev.playertwo.core.blueprint.Blueprints.named("powah_generator").map(Goal.class::cast);
            case "techreborn_generator", "tech_reborn_generator", "solid_fuel_generator" ->
                    dev.playertwo.core.blueprint.Blueprints.named("techreborn_generator").map(Goal.class::cast);
            case "industrial_foregoing_generator", "industrialforegoing_generator", "pitiful_generator" ->
                    dev.playertwo.core.blueprint.Blueprints.named("industrialforegoing_generator").map(Goal.class::cast);
            case "laser_drill", "ore_laser_drill", "ore_laser_base" ->
                    dev.playertwo.core.blueprint.Blueprints.named("laser_drill").map(Goal.class::cast);
            case "fluid_laser_drill", "fluid_laser_base" ->
                    dev.playertwo.core.blueprint.Blueprints.named("fluid_laser_drill").map(Goal.class::cast);
            case "latex_line" ->
                    dev.playertwo.core.blueprint.Blueprints.named("latex_line").map(Goal.class::cast);
            case "stonework_factory", "material_stonework_factory" ->
                    dev.playertwo.core.blueprint.Blueprints.named("stonework_factory").map(Goal.class::cast);
            default -> what.startsWith("mekanism_")
                    ? dev.playertwo.core.blueprint.Blueprints.named(what).map(Goal.class::cast)
                    : Optional.empty();
        };
    }

    /** "iron ingot" / "iron ingots" / "minecraft:iron_ingot" -> id. Prefers minecraft, then shortest match. */
    public Optional<String> resolve(String name) {
        String n = name.trim().replace(' ', '_');
        if (knownItems.contains(n)) return Optional.of(n);
        // Exact display name: unique resolves, shared declines rather than silently
        // picking one of several ids with the same visible name (music discs, potions).
        Set<String> byDisplay = idsByDisplay.get(normalize(name));
        if (byDisplay != null) {
            if (byDisplay.size() == 1) return Optional.of(byDisplay.iterator().next());
            List<String> obtainable = byDisplay.stream().filter(itemFormIds::contains).toList();
            return obtainable.size() == 1 ? Optional.of(obtainable.get(0)) : Optional.empty();
        }
        // A filled cell is named by its fluid: "diesel cell", "cell of sulfuric acid", or
        // the qualified id itself. The fluid's namespace is the cell's own unless it is a
        // vanilla fluid (a water cell), so the order targets that fluid and no other.
        if (knownItems.contains("techreborn:cell")) {
            String fluid = null;
            if (n.startsWith("techreborn:cell|")) fluid = n.substring("techreborn:cell|".length());
            else if (n.endsWith("_cell") && !n.equals("cell")) fluid = n.substring(0, n.length() - 5);
            else if (n.startsWith("cell_of_")) fluid = n.substring("cell_of_".length());
            if (fluid != null && !fluid.isEmpty() && !fluid.equals("empty")) {
                if (!fluid.contains(":"))
                    fluid = (fluid.equals("water") || fluid.equals("lava") ? "minecraft:" : "techreborn:") + fluid;
                return Optional.of(dev.playertwo.core.knowledge.Filled.qualify("techreborn:cell", fluid));
            }
            if (n.equals("empty_cell")) return Optional.of("techreborn:cell");
        }
        List<String> variants = new ArrayList<>(List.of(n));
        if (n.endsWith("s")) variants.add(n.substring(0, n.length() - 1));
        if (n.endsWith("es")) variants.add(n.substring(0, n.length() - 2));
        for (String v : variants) {
            List<String> hits = knownItems.stream().filter(id -> id.substring(id.indexOf(':') + 1).equals(v)).sorted(
                    Comparator.comparing((String id) -> !id.startsWith("minecraft:")).thenComparing(id -> id)).toList();
            if (!hits.isEmpty()) return Optional.of(hits.get(0));
        }
        // Display-name word order: "eye of ender" is minecraft:ender_eye,
        // "heart of the sea" is minecraft:heart_of_the_sea. Match the token
        // multiset ignoring of/the, so any reordered display name resolves
        // by the same mechanism, not a per-item alias.
        List<String> want = tokens(n);
        if (want.size() > 1) {
            Set<String> hits = new TreeSet<>(knownItems.stream()
                    .filter(id -> tokens(id.substring(id.indexOf(':') + 1)).equals(want)).toList());
            idsByDisplay.forEach((display, ids) -> { if (tokens(display).equals(want)) hits.addAll(ids); });
            // A token match naming several ids is ambiguous, not a guess.
            if (hits.size() == 1) return Optional.of(hits.iterator().next());
            if (hits.size() > 1) {
                List<String> vanilla = hits.stream().filter(id -> id.startsWith("minecraft:")).toList();
                // Same path in several namespaces: vanilla preference is the declared tie-break.
                boolean samePath = hits.stream().map(id -> id.substring(id.indexOf(':') + 1)).distinct().count() == 1;
                if (samePath && vanilla.size() == 1) return Optional.of(vanilla.get(0));
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private static List<String> tokens(String s) {
        return Arrays.stream(s.split("_"))
                .filter(t -> !t.equals("of") && !t.equals("the"))
                .map(t -> t.endsWith("s") && t.length() > 1 ? t.substring(0, t.length() - 1) : t)
                .sorted().toList();
    }
}
