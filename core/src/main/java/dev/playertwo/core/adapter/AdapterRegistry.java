package dev.playertwo.core.adapter;

import com.google.gson.*;
import dev.playertwo.core.knowledge.Ingredient;
import java.io.Reader;
import java.util.*;

/**
 * Per-mod adapter packs. Each JSON file teaches the companion about one mod:
 * <pre>
 * { "mod": "farmersdelight",
 *   "recipe_types": { "farmersdelight:cutting": { "mode": "station_tool", "station": "farmersdelight:cutting_board", "cost": 2 } },
 *   "tool_hints":   { "somemod:ruby_ore": "minecraft:iron_pickaxe" },
 *   "ore_levels":   { "somemod:ruby_ore": 16 } }  // where to start branch mining for it
 * </pre>
 * Packs ship in the jar ({@code playertwo/adapters/}), and may be added by modpacks or
 * resource packs under {@code data/<ns>/playertwo_adapters/}. Later packs override earlier ones.
 */
public final class AdapterRegistry {
    private final Map<String, RecipeSupport> types = new HashMap<>();
    private final Map<String, String> toolHints = new HashMap<>();
    private final Map<String, Integer> oreLevels = new HashMap<>();
    private final Set<String> naturalBlocks = new HashSet<>();
    private final Map<String, RecipeJson.Shape> shapes = new HashMap<>();
    private final Map<String, String> pedestals = new HashMap<>();
    private final Map<String, String> chosen = new HashMap<>();
    private final Map<String, Integer> fuelSlots = new HashMap<>();
    private final Set<String> switched = new HashSet<>();
    private final Set<String> fuelDerived = new HashSet<>();
    private final Set<String> loadedMods = new TreeSet<>();
    private final Map<String, List<Ingredient>> extraInputs = new HashMap<>();
    /** A block that is the same station under another id (an improved blast furnace is a blast furnace). */
    private final Map<String, String> stationAliases = new HashMap<>();
    private final List<dev.playertwo.core.knowledge.Recipe> declared = new ArrayList<>();
    private final List<Refuel> refuels = new ArrayList<>();
    private final Map<String, Setup> setups = new HashMap<>();
    /** Blocks that must stand nearby for a type's station to be usable (a gas supply chain). */
    private final Map<String, List<String>> supplies = new HashMap<>();
    /** Connections a type's station needs, by kind name (the six-side model; see MachineConnections). */
    private final Map<String, List<dev.playertwo.core.machine.MachineConnections.Kind>> connections = new HashMap<>();
    /** Station readiness a type declares (see {@link Readiness}); absent where standing is enough. */
    private final Map<String, Readiness> readiness = new HashMap<>();
    /** Recipe types whose station was derived from registry data, not declared by a pack. */
    private final Set<String> derivedTypes = new HashSet<>();
    /** Interaction prerequisites a pack declares (see {@link Interaction}), by interaction name. */
    private final Map<String, Interaction> interactions = new HashMap<>();
    /** Multi-block structure recipes a pack declares (see {@link Structure}), by station id. */
    private final Map<String, Structure> structures = new LinkedHashMap<>();
    /** Locator items a pack declares (see Locator): item id -> "biome"|"structure". */
    private final Map<String, String> locators = new LinkedHashMap<>();

    /**
     * What an interaction (enchant, anvil, grindstone, brew) needs before it can run,
     * declared by the pack instead of re-encoded in the brain: {@code station} alternatives
     * (any one standing nearby or carried), and {@code consumes} items with counts that must
     * be carried (lapis for the top enchanting offer, blaze powder for a brewing stand).
     * The brain obtains missing prerequisites through the planner, storage first, exactly
     * as it obtains a build's materials; what cannot be obtained fails naming the item.
     */
    public record Interaction(List<String> station, Map<String, Integer> consumes) {
        public Interaction {
            station = station == null ? List.of() : List.copyOf(station);
            consumes = consumes == null ? Map.of() : Map.copyOf(consumes);
        }
    }

    /** Prerequisites declared for an interaction, or null where the pack declares none. */
    public Interaction interaction(String name) { return interactions.get(name); }

    /**
     * A modded multi-block structure recipe, declared by the pack instead of encoded as a
     * per-structure table in code: the required {@code cells} (block, position offset from
     * the anchor, orientation state), an optional forming {@code finish} (a tool used on a
     * cell until it becomes the formed block, as an engineer's hammer forms a coke oven),
     * and the {@code formed} validation pattern that must read back standing — block,
     * position and orientation — before the structure counts as built. A structure with no
     * formed pattern is regular building (repeating Place over a layout), not a structure
     * recipe, and is refused at load. One derivation ({@link #toBuild()}) turns any
     * declaration into the ordinary build goal: the planner obtains the materials, the
     * Place primitive places the cells, and success requires the formed pattern.
     */
    public record Structure(String station, String name,
                            List<dev.playertwo.core.brain.Goal.Placement> cells,
                            dev.playertwo.core.brain.Goal.Finish finish,
                            List<dev.playertwo.core.brain.Goal.Placement> formed) {
        public Structure {
            if (station == null || !station.contains(":") || name == null || name.isBlank())
                throw new IllegalArgumentException("a structure needs a station id and a name");
            if (cells == null || cells.isEmpty())
                throw new IllegalArgumentException(name + ": a structure recipe needs required cells");
            if (formed == null || formed.isEmpty())
                throw new IllegalArgumentException(name + ": a structure recipe needs a formed validation pattern; without one it is regular building, not a structure");
            cells = List.copyOf(cells);
            formed = List.copyOf(formed);
            Set<String> seen = new HashSet<>();
            for (var c : cells) {
                if (!c.item().contains(":"))
                    throw new IllegalArgumentException(name + ": cell block is not an id: " + c.item());
                if (!seen.add(c.x() + "," + c.y() + "," + c.z()))
                    throw new IllegalArgumentException(name + ": two required cells at " + c.x() + "," + c.y() + "," + c.z());
            }
            for (var c : formed)
                if (!c.item().contains(":"))
                    throw new IllegalArgumentException(name + ": formed block is not an id: " + c.item());
            if (finish != null && formed.stream().noneMatch(c -> c.x() == finish.x() && c.y() == finish.y()
                    && c.z() == finish.z() && c.item().equals(finish.formed())))
                throw new IllegalArgumentException(name + ": formed pattern must include the finish block "
                        + finish.formed() + " at its cell");
        }
        /** The one derivation: declaration -> build goal (planner materials, Place cells, formed check). */
        public dev.playertwo.core.brain.Goal.Build toBuild() {
            return new dev.playertwo.core.brain.Goal.Build(name, cells, finish, formed);
        }
        /** Required blocks per item, derived from the declared cells; the forming tool is held, not consumed. */
        public Map<String, Integer> materials() {
            Map<String, Integer> out = new TreeMap<>();
            for (var c : cells) out.merge(c.item(), 1, Integer::sum);
            return out;
        }
    }

    /** The structure recipe declared for a station, or null where the pack declares none. */
    public Structure structure(String station) { return station == null ? null : structures.get(station); }

    /** Every declared structure recipe, by station id, in declaration order. */
    public Map<String, Structure> structures() { return Collections.unmodifiableMap(structures); }

    /** Locator kind declared for an item ("biome"/"structure"), or null where none. */
    public String locatorKind(String item) { return item == null ? null : locators.get(item); }

    /** Every declared locator item by kind, in declaration order. */
    public Map<String, String> locators() { return Collections.unmodifiableMap(locators); }

    /** Every station block any declared interaction names, so the world scan reports them standing. */
    public Set<String> interactionStations() {
        Set<String> out = new TreeSet<>();
        for (Interaction in : interactions.values()) out.addAll(in.station());
        return out;
    }

    /** Whether this type's support was derived from registry data rather than declared. */
    public boolean derived(String recipeType) { return derivedTypes.contains(recipeType); }

    /**
     * What must be true of a station beyond standing before a recipe type runs, declared
     * by the pack instead of re-encoded per mod in the planner. The world scan reports
     * station state as generic standing entries and the planner reads only those:
     * <ul>
     *   <li>{@code level}: the station has a level (a blood altar's tier), reported as
     *       {@code station|level=<n>}; the recipe's declared level is the minimum, and a
     *       standing station below it is upgraded by building its layout at that level,
     *       gathering only the material shortfall against the standing level.</li>
     *   <li>{@code fitted}: an input alternative already fitted in the standing station
     *       (a laser lens), reported as {@code station|fitted=<id>}, satisfies that
     *       ingredient — it is a catalyst the station holds, not a carried spare.</li>
     *   <li>{@code consumable}: supply items gathered for the run, by recipe level
     *       (Create heat: charcoal at heat 1, a blaze cake at heat 2, plus the burner
     *       held where the station is not standing) or per unit of declared level
     *       (Ars source: a charcoal per 133, capped).</li>
     *   <li>{@code charge}: the station draws on a charged supply (Botania mana): a
     *       generation layout is built beside a dry standing station, standing
     *       {@code suppliedBy} entries or a reported {@code station|charge=<n>} credit
     *       count as supplied, and fuel is gathered for {@code opening + perRun*runs}
     *       less the credit and the layout's own drop-feed.</li>
     *   <li>{@code installTiers}: install-group items carry tiers (blood orbs); the
     *       recipe's declared level is the minimum tier gathered.</li>
     * </ul>
     */
    public record Readiness(boolean level, boolean fitted, Consumable consumable, Charge charge,
                            Map<String, Integer> installTiers) {
        /** Supply gathered per run: the highest tier at or under the recipe level, or
         *  {@code perUnit} of level in items where tiers are not declared. */
        public record Consumable(List<Tier> tiers, List<String> items, int perUnit, int cap) {
            public record Tier(int level, List<String> items, int count, List<String> held,
                               boolean heldOnlyWhenNotStanding) {}
            /** The tier applying at {@code level}, or null where none does. */
            public Tier tierFor(int level) {
                Tier best = null;
                for (Tier t : tiers) if (t.level() <= level && (best == null || t.level() > best.level())) best = t;
                return best;
            }
        }
        /** A charged supply the station draws on; {@code fuel} null where generation alone is planned. */
        public record Charge(String fuel, int fuelPerUnit, long perRun, long opening,
                             List<String> suppliedBy, List<String> watch, boolean supply) {}
        public static final Readiness NONE = new Readiness(false, false, null, null, Map.of());
    }

    /** One cell of a setup, as an offset from the station block. */
    public record Cell(int x, int y, int z) {}
    /**
     * A block the companion sets down around a station it builds itself (a generator beside a
     * machine, casing around a multiblock controller, heat under a cooking pot): any one of
     * {@code blocks} in each of {@code at}, optionally turned to face the station, and fed
     * {@code fuelCount} of {@code fuel} once placed. Where the alternatives are tiers of one
     * thing, {@code heat} says what each tier contributes per cell (Tech Reborn casing:
     * standard 40, advanced 68, industrial 95), so a recipe that declares a heat is built
     * from a tier that reaches it instead of the cheapest tier that does not.
     */
    public record Place(List<String> blocks, List<Cell> at, List<String> fuel, int fuelCount, boolean faceStation, String item, List<List<String>> install, List<Integer> heat, String state) {
        /** The inventory item each placed block costs (a water block costs a bucket). */
        public List<String> items() { return item != null ? List.of(item) : blocks; }
        /** Heat one cell of {@code block} contributes, 0 where tiers are not declared. */
        public int heatOf(String block) {
            int i = blocks.indexOf(block);
            return i >= 0 && i < heat.size() ? heat.get(i) : 0;
        }
    }
    /**
     * Everything besides the station itself that a recipe type needs standing before it runs:
     * blocks placed around it, items installed into it (a capacitor, a serving bowl; each inner
     * list is any-one-of, and {@code "$container"} in a group means the recipe's own serving
     * container where it declares one, the rest of the group being the default otherwise),
     * and buckets poured into it (a tank of water). {@code chargeSeconds}
     * lets a minimal generator fill the machine's buffer before inputs go in, for machines
     * whose per-tick draw far outruns the generator (a blast furnace); where the buffer
     * must reach a stated level first, {@code chargeEnergy} ends the wait as soon as the
     * station holds that much (a fusion controller ignites the moment its start energy is
     * met and then takes no more input, so loading it early strands the run). {@code heatBonus} is
     * heat the arrangement adds beyond its placed tiers (the lava in a blast furnace's core:
     * 500). A type with a setup is buildable from materials; without one a machine must
     * already stand, powered. {@code powerPerTick} is the supply the arrangement models
     * where that is the point of it (a fusion ring's generator network: sixteen quantum
     * solar panels at 512/t peak meet the controller's 8192/t input cap), 0 where the
     * arrangement is not a power supply. {@code alternatives} are other whole arrangements
     * that run the same station (that network, or one creative panel inside the ring):
     * the planner gathers whichever it can, execution builds whichever is carried or
     * already standing, and neither pretends the other was built.
     */
    public record Setup(List<Place> place, List<List<String>> install, List<String> pour, int chargeSeconds, int heatBonus,
                        int powerPerTick, long chargeEnergy, List<Setup> alternatives) {
        public Setup {
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
        }
        public Setup(List<Place> place, List<List<String>> install, List<String> pour, int chargeSeconds, int heatBonus) {
            this(place, install, pour, chargeSeconds, heatBonus, 0, 0, List.of());
        }
        /** This arrangement and its alternatives, this one first. */
        public List<Setup> variants() {
            if (alternatives.isEmpty()) return List.of(this);
            List<Setup> out = new ArrayList<>();
            out.add(new Setup(place, install, pour, chargeSeconds, heatBonus, powerPerTick, chargeEnergy, List.of()));
            out.addAll(alternatives);
            return List.copyOf(out);
        }
        /** Heat this arrangement's placed tiers reach at their hottest, bonus included; 0 where no tier declares heat. */
        public int maxHeat() {
            int best = 0;
            for (Place pl : place) if (!pl.heat().isEmpty())
                best = Math.max(best, pl.heat().stream().mapToInt(Integer::intValue).max().orElse(0) * pl.at().size() + heatBonus);
            return best;
        }
    }

    /** A block that burns fuel, and how it takes it: {@code insert} into its storage, {@code use} (right-click) or {@code drop} nearby. */
    public record Refuel(String block, String how, List<String> fuel) {}

    /** Processes the game's recipe manager doesn't describe usably, written out in the pack. */
    public List<dev.playertwo.core.knowledge.Recipe> declaredRecipes() { return declared; }

    public List<Refuel> refuels() { return refuels; }

    /**
     * A pour that starts with melting: the fluid to cast and how much, the items that go in the smeltery (the last inputs of
     * the recipe), every fluid they pass through, and the heat needed.
     */
    public record Pour(String fluid, int amount, List<Ingredient> melts, Set<String> fluids, int temperature) {}
    private final Set<String> meltingTypes = new HashSet<>(), meltingControllers = new HashSet<>(), drains = new HashSet<>(),
            fuelTanks = new HashSet<>(), alloyTypes = new HashSet<>(), fuelTypes = new HashSet<>(),
            melters = new HashSet<>(), alloyers = new HashSet<>(), heaters = new HashSet<>();
    private final Map<String, Pour> pours = new HashMap<>();

    /** Recipe types whose data files say what melts into what. */
    public Set<String> meltingTypes() { return meltingTypes; }
    /** Blocks that melt what is put into them. */
    public Set<String> meltingControllers() { return meltingControllers; }
    /** Blocks a faucet draws the melt out through. */
    public Set<String> drains() { return drains; }
    public Pour pour(String recipeId) { return pours.get(recipeId); }
    /** Tanks a smeltery burns from. */
    public Set<String> fuelTanks() { return fuelTanks; }
    public Set<String> alloyTypes() { return alloyTypes; }
    public Set<String> fuelTypes() { return fuelTypes; }
    /** One-block melters: melt a few items into one fluid, heated from below (a heater or fuel tank). */
    public Set<String> melters() { return melters; }
    /** One-block alloyers: combine fluids from tanks around them, heated from below. */
    public Set<String> alloyers() { return alloyers; }
    /** Solid-fuel heaters a melter sits on; solid fuel burns at 800 degrees. */
    public Set<String> heaters() { return heaters; }

    /** The same casting recipe, fed by melting solid items first in the smeltery behind the faucet. */
    public dev.playertwo.core.knowledge.Recipe melted(String recipeId, String castingType, List<Ingredient> casts, String output, int count, Pour pour) {
        String type = castingType + "~melt";
        RecipeSupport base = types.get(castingType);
        types.put(type, new RecipeSupport(base.mode(), smelteryStation(base.station()), base.cost() + 2, base.fuel(), base.requires(), base.waitSeconds(), base.byproducts(), base.fuelPer()));
        // an alloy is its own way to the same result, so it is named by what goes through the tank
        String id = recipeId + "/melt/" + (pour.fluids().size() > 1 ? String.join("+", new java.util.TreeSet<>(pour.fluids())) + "/" : "") + pour.fluid();
        pours.put(id, pour);
        List<Ingredient> inputs = new ArrayList<>(casts);
        inputs.addAll(pour.melts());
        return new dev.playertwo.core.knowledge.Recipe(id, type, inputs, output, count);
    }

    /**
     * The same casting recipe fed by a one-block melter behind the faucet instead of a smeltery:
     * how the first controller is cast before any smeltery exists. A melter holds one fluid and
     * does not alloy, and the layout the planner builds heats it with solid fuel (800 degrees),
     * so only single-fluid pours at or under that heat get this variant.
     */
    public java.util.Optional<dev.playertwo.core.knowledge.Recipe> meltedInMelter(String recipeId, String castingType,
            List<Ingredient> casts, String output, int count, Pour pour) {
        if (melters.isEmpty() || pour.fluids().size() > 1 || pour.temperature() > 800) return java.util.Optional.empty();
        String type = castingType + "~melter";
        RecipeSupport base = types.get(castingType);
        types.put(type, new RecipeSupport(base.mode(), melterStation(base.station()), base.cost() + 1, base.fuel(), base.requires(), base.waitSeconds(), base.byproducts(), base.fuelPer()));
        String id = recipeId + "/melter/" + pour.fluid();
        pours.put(id, pour);
        List<Ingredient> inputs = new ArrayList<>(casts);
        inputs.addAll(pour.melts());
        return java.util.Optional.of(new dev.playertwo.core.knowledge.Recipe(id, type, inputs, output, count));
    }

    /**
     * The same casting recipe fed by an alloyer behind the faucet: the pour's melts are the
     * buckets of fluid fed into the tanks around it (water and lava for molten obsidian, how
     * the first foundry controller is cast). Only fluids that come in a bucket can be fed so.
     */
    public java.util.Optional<dev.playertwo.core.knowledge.Recipe> alloyed(String recipeId, String castingType,
            List<Ingredient> casts, String output, int count, Pour pour) {
        if (alloyers.isEmpty()) return java.util.Optional.empty();
        String type = castingType + "~alloyer";
        RecipeSupport base = types.get(castingType);
        types.put(type, new RecipeSupport(base.mode(), alloyerStation(base.station()), base.cost() + 1, base.fuel(), base.requires(), base.waitSeconds(), base.byproducts(), base.fuelPer()));
        String id = recipeId + "/alloyer/" + pour.fluid();
        pours.put(id, pour);
        List<Ingredient> inputs = new ArrayList<>(casts);
        inputs.addAll(pour.melts());
        return java.util.Optional.of(new dev.playertwo.core.knowledge.Recipe(id, type, inputs, output, count));
    }

    /** The station a block counts as, where a pack declares an equivalent variant (a scorched
     *  casting table runs the same recipes as a seared one, so it is known by that name). */
    public String stationAlias(String block) { return stationAliases.getOrDefault(block, block); }

    /** The name under which a table or basin with a faucet on a smeltery's drain is known. */
    public static String smelteryStation(String block) { return "melt|" + block; }
    /** The name under which a table or basin with a faucet on a melter is known. */
    public static String melterStation(String block) { return "melter|" + block; }
    /** The name under which a table or basin with a faucet on an alloyer is known. */
    public static String alloyerStation(String block) { return "alloyer|" + block; }
    private final List<dev.playertwo.core.knowledge.Source> extraSourceList = new ArrayList<>();
    /** Block id -> declared search route facts (cast by fluid contact etc.):
     *  data a pack declares where registries cannot express it, so search
     *  derivation never checks item ids in code. */
    private final java.util.Map<String, java.util.List<String>> castRequires = new java.util.HashMap<>();
    private final List<String> extraSourceItems = new ArrayList<>();

    public void load(Reader reader) {
        JsonObject o = JsonParser.parseReader(reader).getAsJsonObject();
        if (o.has("mod")) loadedMods.add(o.get("mod").getAsString());
        if (o.has("station_aliases"))
            for (var e : o.getAsJsonObject("station_aliases").entrySet()) stationAliases.put(e.getKey(), e.getValue().getAsString());
        if (o.has("recipe_types")) {
            for (var e : o.getAsJsonObject("recipe_types").entrySet()) {
                JsonObject t = e.getValue().getAsJsonObject();
                var mode = RecipeSupport.Mode.valueOf(t.get("mode").getAsString().toUpperCase(Locale.ROOT));
                String station = t.has("station") ? t.get("station").getAsString() : null;
                double cost = t.has("cost") ? t.get("cost").getAsDouble() : 1.0;
                // A fuel entry may say how many runs one item covers ("minecraft:oak_planks@1.5");
                // without it, eight, as a coal in a furnace.
                List<String> fuel = new ArrayList<>();
                List<Double> fuelPer = new ArrayList<>();
                if (t.has("fuel")) t.getAsJsonArray("fuel").forEach(f -> {
                    String entry = f.getAsString();
                    int at = entry.lastIndexOf('@');
                    if (at > 0) { fuel.add(entry.substring(0, at)); fuelPer.add(Double.parseDouble(entry.substring(at + 1))); }
                    else { fuel.add(entry); fuelPer.add(8.0); }
                });
                List<String> requires = new ArrayList<>();
                if (t.has("requires")) t.getAsJsonArray("requires").forEach(f -> requires.add(f.getAsString()));
                if (t.has("extra")) {
                    // Each entry is one slot the recipe file doesn't list; "|" separates
                    // alternatives and "@n" says how many of that alternative a run takes
                    // ("immersiveengineering:coal_coke|minecraft:charcoal@4").
                    List<Ingredient> x = new ArrayList<>();
                    t.getAsJsonArray("extra").forEach(f -> x.add(extraSlot(f.getAsString())));
                    extraInputs.put(e.getKey(), x);
                }
                else extraInputs.remove(e.getKey());
                int wait = t.has("wait") ? t.get("wait").getAsInt() : 60;
                List<String> byproducts = new ArrayList<>();
                if (t.has("byproducts")) t.getAsJsonArray("byproducts").forEach(f -> byproducts.add(f.getAsString()));
                types.put(e.getKey(), new RecipeSupport(mode, station, cost, List.copyOf(fuel), List.copyOf(requires), wait, List.copyOf(byproducts), List.copyOf(fuelPer)));
                if (t.has("fuel_derived") && t.get("fuel_derived").getAsBoolean()) fuelDerived.add(e.getKey()); else fuelDerived.remove(e.getKey());
                if (t.has("fuel_slot")) fuelSlots.put(e.getKey(), t.get("fuel_slot").getAsInt()); else fuelSlots.remove(e.getKey());
                if (t.has("switch")) switched.add(e.getKey()); else switched.remove(e.getKey());
                if (t.has("chosen")) chosen.put(e.getKey(), t.get("chosen").getAsString()); else chosen.remove(e.getKey());
                if (t.has("pedestal")) pedestals.put(e.getKey(), t.get("pedestal").getAsString());
                if (t.has("shape")) shapes.put(e.getKey(), shape(t.getAsJsonObject("shape"))); else shapes.remove(e.getKey());
                if (t.has("setup")) setups.put(e.getKey(), setup(t.getAsJsonObject("setup"))); else setups.remove(e.getKey());
                // "supply": blocks that must stand nearby before the station counts as working
                // (an electrolytic separator feeding a purification chamber oxygen). A chamber
                // standing alone plans fine and then fails at use time for want of gas; with
                // the supply declared, the planner refuses that route or builds the chain.
                if (t.has("supply")) supplies.put(e.getKey(), strings(t.get("supply"))); else supplies.remove(e.getKey());
                // "connections": the sides this station needs connected before it runs
                // (power, liquid, gas/slurry in and out, items), named by kind. The layout
                // that builds the station assigns each kind its side and routes to it; a
                // pack naming an unknown kind is a pack bug, said at load rather than
                // silently building a station with a connection missing.
                if (t.has("connections")) {
                    List<dev.playertwo.core.machine.MachineConnections.Kind> kinds = new ArrayList<>();
                    for (String name : strings(t.get("connections"))) {
                        var kind = dev.playertwo.core.machine.MachineConnections.Kind.parse(name);
                        if (kind == null) throw new IllegalArgumentException(
                                e.getKey() + ": unknown connection kind " + name);
                        kinds.add(kind);
                    }
                    connections.put(e.getKey(), List.copyOf(kinds));
                } else connections.remove(e.getKey());
                if (t.has("readiness")) readiness.put(e.getKey(), readiness(t.getAsJsonObject("readiness")));
                else readiness.remove(e.getKey());
            }
        }
        if (o.has("station_aliases"))
            for (var e : o.getAsJsonObject("station_aliases").entrySet())
                stationAliases.put(e.getKey(), e.getValue().getAsString());
        if (o.has("recipes")) {
            for (JsonElement el : o.getAsJsonArray("recipes")) {
                JsonObject x = el.getAsJsonObject();
                // "input" is one slot of alternatives; "inputs" is several slots, each a list of
                // alternatives whose entries may carry a count ("minecraft:water_bucket@5").
                // Processes the recipe manager does not describe (a latex unit turning two tank
                // fluids into rubber) need every slot, or the planner gathers half the process.
                List<dev.playertwo.core.knowledge.Ingredient> inputs = new ArrayList<>();
                if (x.has("inputs")) for (JsonElement slot : x.getAsJsonArray("inputs")) {
                    List<String> alts = new ArrayList<>();
                    int count = 1;
                    for (JsonElement f : slot.getAsJsonArray()) {
                        String entry = f.getAsString();
                        int at = entry.lastIndexOf('@');
                        if (at > 0) { alts.add(entry.substring(0, at)); count = Integer.parseInt(entry.substring(at + 1)); }
                        else alts.add(entry);
                    }
                    inputs.add(new dev.playertwo.core.knowledge.Ingredient(List.copyOf(alts), count));
                } else {
                    List<String> in = new ArrayList<>();
                    x.getAsJsonArray("input").forEach(f -> in.add(f.getAsString()));
                    inputs.add(new dev.playertwo.core.knowledge.Ingredient(List.copyOf(in), 1));
                }
                declared.removeIf(r -> r.id().equals(x.get("id").getAsString())); // packs are re-read on /reload
                declared.add(new dev.playertwo.core.knowledge.Recipe(x.get("id").getAsString(), x.get("type").getAsString(),
                        List.copyOf(inputs), x.get("output").getAsString(),
                        x.has("output_count") ? x.get("output_count").getAsInt() : 1));
            }
        }
        if (o.has("melting")) {
            JsonObject m = o.getAsJsonObject("melting");
            m.getAsJsonArray("types").forEach(x -> meltingTypes.add(x.getAsString()));
            m.getAsJsonArray("controllers").forEach(x -> meltingControllers.add(x.getAsString()));
            m.getAsJsonArray("drains").forEach(x -> drains.add(x.getAsString()));
            m.getAsJsonArray("fuel_tanks").forEach(x -> fuelTanks.add(x.getAsString()));
            m.getAsJsonArray("alloys").forEach(x -> alloyTypes.add(x.getAsString()));
            m.getAsJsonArray("fuels").forEach(x -> fuelTypes.add(x.getAsString()));
            if (m.has("melters")) m.getAsJsonArray("melters").forEach(x -> melters.add(x.getAsString()));
            if (m.has("alloyers")) m.getAsJsonArray("alloyers").forEach(x -> alloyers.add(x.getAsString()));
            if (m.has("heaters")) m.getAsJsonArray("heaters").forEach(x -> heaters.add(x.getAsString()));
        }
        if (o.has("refuel")) {
            for (JsonElement el : o.getAsJsonArray("refuel")) {
                JsonObject x = el.getAsJsonObject();
                List<String> fuel = new ArrayList<>();
                x.getAsJsonArray("fuel").forEach(f -> fuel.add(f.getAsString()));
                refuels.removeIf(r -> r.block().equals(x.get("block").getAsString()));
                refuels.add(new Refuel(x.get("block").getAsString(), x.get("how").getAsString(), List.copyOf(fuel)));
            }
        }
        if (o.has("sources")) {
            // Sources loot tables can't express: laid eggs, milking, shearing, interactions.
            for (JsonElement el : o.getAsJsonArray("sources")) {
                JsonObject x = el.getAsJsonObject();
                extraSourceItems.add(x.get("item").getAsString());
                extraSourceList.add(new dev.playertwo.core.knowledge.Source(
                        dev.playertwo.core.knowledge.Source.Kind.valueOf(x.get("kind").getAsString().toUpperCase(Locale.ROOT)),
                        x.get("id").getAsString(), x.has("yield") ? x.get("yield").getAsDouble() : 1.0,
                        x.has("cost") ? x.get("cost").getAsDouble() : 5.0, x.has("tool") ? x.get("tool").getAsString() : null,
                        x.has("prospectable") && x.get("prospectable").getAsBoolean() || oreLevel(x.get("id").getAsString()).isPresent()));
            }
        }
        if (o.has("cast_sources"))
            for (var el : o.getAsJsonArray("cast_sources")) {
                JsonObject x = el.getAsJsonObject();
                java.util.List<String> req = new ArrayList<>();
                if (x.has("requires")) x.getAsJsonArray("requires").forEach(r -> req.add(r.getAsString()));
                castRequires.put(x.get("id").getAsString(), java.util.List.copyOf(req));
            }
        if (o.has("ore_levels")) for (var e : o.getAsJsonObject("ore_levels").entrySet()) oreLevels.put(e.getKey(), e.getValue().getAsInt());
        if (o.has("natural_blocks")) for (var el : o.getAsJsonArray("natural_blocks")) naturalBlocks.add(el.getAsString());
        if (o.has("interactions")) {
            for (var e : o.getAsJsonObject("interactions").entrySet()) {
                JsonObject x = e.getValue().getAsJsonObject();
                Map<String, Integer> consumes = new LinkedHashMap<>();
                if (x.has("consumes")) for (var c : x.getAsJsonObject("consumes").entrySet())
                    consumes.put(c.getKey(), c.getValue().getAsInt());
                interactions.put(e.getKey(), new Interaction(
                        x.has("station") ? strings(x.get("station")) : List.of(), consumes));
            }
        }
        if (o.has("structures")) {
            for (var e : o.getAsJsonObject("structures").entrySet())
                structures.put(e.getKey(), structure(e.getKey(), e.getValue().getAsJsonObject()));
        }
        if (o.has("locators")) for (var e : o.getAsJsonObject("locators").entrySet()) {
            String kind = e.getValue().getAsString();
            if (kind.equals("biome") || kind.equals("structure")) locators.put(e.getKey(), kind);
        }
        if (o.has("tool_hints")) {
            for (var e : o.getAsJsonObject("tool_hints").entrySet()) toolHints.put(e.getKey(), e.getValue().getAsString());
        }
    }

    private static Structure structure(String station, JsonObject o) {
        String name = o.has("name") ? o.get("name").getAsString() : station;
        List<dev.playertwo.core.brain.Goal.Placement> cells = structureCells(name, o, "cells");
        List<dev.playertwo.core.brain.Goal.Placement> formed = structureCells(name, o, "formed");
        dev.playertwo.core.brain.Goal.Finish finish = null;
        if (o.has("finish")) {
            JsonObject f = o.getAsJsonObject("finish");
            var at = f.getAsJsonArray("at");
            finish = new dev.playertwo.core.brain.Goal.Finish(f.get("tool").getAsString(),
                    at.get(0).getAsInt(), at.get(1).getAsInt(), at.get(2).getAsInt(),
                    f.has("face") ? f.get("face").getAsString() : "south", f.get("formed").getAsString());
        }
        return new Structure(station, name, cells, finish, formed);
    }

    /** Cells of one declaration list: each entry is a block in one cell ({@code "at":[x,y,z]})
     *  or the same block in several ({@code "at":[[x,y,z],...]}), optionally with blockstate. */
    private static List<dev.playertwo.core.brain.Goal.Placement> structureCells(String name, JsonObject o, String key) {
        List<dev.playertwo.core.brain.Goal.Placement> out = new ArrayList<>();
        if (!o.has(key)) return out;
        for (JsonElement el : o.getAsJsonArray(key)) {
            JsonObject x = el.getAsJsonObject();
            String block = x.get("block").getAsString();
            String state = x.has("state") ? x.get("state").getAsString() : "";
            var at = x.getAsJsonArray("at");
            if (!at.isEmpty() && at.get(0).isJsonArray()) {
                for (JsonElement c : at) {
                    var a = c.getAsJsonArray();
                    out.add(new dev.playertwo.core.brain.Goal.Placement(
                            a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt(), block, true, state));
                }
            } else {
                out.add(new dev.playertwo.core.brain.Goal.Placement(
                        at.get(0).getAsInt(), at.get(1).getAsInt(), at.get(2).getAsInt(), block, true, state));
            }
        }
        return out;
    }

    private static Readiness readiness(JsonObject o) {
        Readiness.Consumable consumable = null;
        if (o.has("consumable")) {
            JsonObject c = o.getAsJsonObject("consumable");
            List<Readiness.Consumable.Tier> tiers = new ArrayList<>();
            if (c.has("tiers")) for (JsonElement el : c.getAsJsonArray("tiers")) {
                JsonObject t = el.getAsJsonObject();
                tiers.add(new Readiness.Consumable.Tier(
                        t.has("level") ? t.get("level").getAsInt() : 0,
                        strings(t.get("items")),
                        t.has("count") ? t.get("count").getAsInt() : 1,
                        t.has("held") ? strings(t.get("held")) : List.of(),
                        t.has("held_only_when_not_standing") && t.get("held_only_when_not_standing").getAsBoolean()));
            }
            consumable = new Readiness.Consumable(List.copyOf(tiers),
                    c.has("items") ? strings(c.get("items")) : List.of(),
                    c.has("per_unit") ? c.get("per_unit").getAsInt() : 0,
                    c.has("cap") ? c.get("cap").getAsInt() : Integer.MAX_VALUE);
        }
        Readiness.Charge charge = null;
        if (o.has("charge")) {
            JsonObject c = o.getAsJsonObject("charge");
            charge = new Readiness.Charge(
                    c.has("fuel") ? c.get("fuel").getAsString() : null,
                    c.has("fuel_per_unit") ? c.get("fuel_per_unit").getAsInt() : 1,
                    c.has("per_run") ? c.get("per_run").getAsLong() : 0,
                    c.has("opening") ? c.get("opening").getAsLong() : 0,
                    c.has("supplied_by") ? strings(c.get("supplied_by")) : List.of(),
                    c.has("watch") ? strings(c.get("watch")) : List.of(),
                    !c.has("supply") || c.get("supply").getAsBoolean());
        }
        Map<String, Integer> installTiers = new HashMap<>();
        if (o.has("install_tiers"))
            for (var e : o.getAsJsonObject("install_tiers").entrySet())
                installTiers.put(e.getKey(), e.getValue().getAsInt());
        return new Readiness(
                o.has("level") && o.get("level").getAsBoolean(),
                o.has("fitted") && o.get("fitted").getAsBoolean(),
                consumable, charge, Map.copyOf(installTiers));
    }

    /** Tier an install item carries under any type's declared install tiers (a blood
     *  orb), 0 where it carries none. Execution reads the same declaration the
     *  planner gathered by, instead of its own copy of the tier table. */
    public int installTier(String item) {
        int best = 0;
        for (Readiness r : readiness.values())
            best = Math.max(best, r.installTiers().getOrDefault(item, 0));
        return best;
    }

    /** Readiness this type declares for its station; {@link Readiness#NONE} where standing is enough. */
    public Readiness readiness(String recipeType) { return readiness.getOrDefault(recipeType, Readiness.NONE); }

    private static List<String> strings(JsonElement e) {
        List<String> out = new ArrayList<>();
        if (e.isJsonArray()) e.getAsJsonArray().forEach(x -> out.add(x.getAsString())); else out.add(e.getAsString());
        return List.copyOf(out);
    }

    private static Setup setup(JsonObject o) {
        List<Place> place = new ArrayList<>();
        if (o.has("place")) for (JsonElement el : o.getAsJsonArray("place")) {
            JsonObject x = el.getAsJsonObject();
            List<Cell> at = new ArrayList<>();
            for (JsonElement c : x.getAsJsonArray("at")) {
                var a = c.getAsJsonArray();
                at.add(new Cell(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()));
            }
            List<List<String>> placeInstall = new ArrayList<>();
            if (x.has("install")) for (JsonElement ins : x.getAsJsonArray("install")) placeInstall.add(strings(ins));
            List<Integer> heat = new ArrayList<>();
            if (x.has("heat")) for (JsonElement h : x.getAsJsonArray("heat")) heat.add(h.getAsInt());
            place.add(new Place(strings(x.get("block")), List.copyOf(at),
                    x.has("fuel") ? strings(x.get("fuel")) : List.of(),
                    x.has("fuel_count") ? x.get("fuel_count").getAsInt() : 0,
                    x.has("face") && x.get("face").getAsString().equals("station"),
                    x.has("item") ? x.get("item").getAsString() : null,
                    List.copyOf(placeInstall), List.copyOf(heat),
                    x.has("state") ? x.get("state").getAsString() : null));
        }
        List<List<String>> install = new ArrayList<>();
        if (o.has("install")) for (JsonElement el : o.getAsJsonArray("install")) install.add(strings(el));
        List<Setup> alternatives = new ArrayList<>();
        if (o.has("alternatives")) for (JsonElement el : o.getAsJsonArray("alternatives"))
            alternatives.add(setup(el.getAsJsonObject()));
        return new Setup(List.copyOf(place), List.copyOf(install), o.has("pour") ? strings(o.get("pour")) : List.of(),
                o.has("charge_seconds") ? o.get("charge_seconds").getAsInt() : 0,
                o.has("heat_bonus") ? o.get("heat_bonus").getAsInt() : 0,
                o.has("power_per_tick") ? o.get("power_per_tick").getAsInt() : 0,
                o.has("charge_energy") ? o.get("charge_energy").getAsLong() : 0,
                List.copyOf(alternatives));
    }

    /** What must be built around (and put into) this type's station before it runs, or null if it must already stand working. */
    public Setup setup(String recipeType) { return setups.get(recipeType); }

    /** Supply blocks that must stand nearby for this type's station to count as working. */
    public List<String> supply(String recipeType) { return supplies.getOrDefault(recipeType, List.of()); }

    /** Connections this type's station needs, in declaration order; empty where the pack declares none. */
    public List<dev.playertwo.core.machine.MachineConnections.Kind> connections(String recipeType) {
        return connections.getOrDefault(recipeType, List.of());
    }

    /** An install group with {@code "$container"} resolved against the recipe being run:
     *  its declared serving container (a pumpkin, a glass bottle) replaces the group's
     *  defaults (a bowl); without one the defaults stand. */
    public static List<String> resolveInstall(List<String> group, dev.playertwo.core.knowledge.Recipe recipe) {
        if (!group.contains("$container")) return group;
        if (recipe != null && !recipe.container().isEmpty()) return recipe.container();
        return group.stream().filter(i -> !i.equals("$container")).toList();
    }

    /** Every recipe type whose station the companion can build from materials, setup included. */
    public Set<String> setupTypes() { return Collections.unmodifiableSet(setups.keySet()); }

    /** Stations whose setup casing declares heat tiers, by station block: the world scan
     *  reports the heat actually standing around one ("station|heat=1860") so the planner
     *  can tell a furnace that will fire from one whose casing needs upgrading in place. */
    public Map<String, Setup> heatSetups() {
        Map<String, Setup> out = new HashMap<>();
        for (var e : setups.entrySet()) {
            RecipeSupport sup = types.get(e.getKey());
            if (sup != null && sup.station() != null && e.getValue().maxHeat() > 0)
                out.put(sup.station(), e.getValue());
        }
        return out;
    }

    /** Inputs the process needs that the game's recipe object doesn't list (the seed dropped into an apothecary). */
    public List<Ingredient> extraInputs(String recipeType) { return extraInputs.getOrDefault(recipeType, List.of()); }

    private static Ingredient extraSlot(String entry) {
        List<String> alts = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        for (String alt : entry.split("\\|")) {
            int at = alt.lastIndexOf('@');
            if (at > 0) { alts.add(alt.substring(0, at)); counts.add(Integer.parseInt(alt.substring(at + 1))); }
            else { alts.add(alt); counts.add(1); }
        }
        return new Ingredient(List.copyOf(alts), counts.get(0), List.copyOf(counts));
    }

    private static RecipeJson.Shape shape(JsonObject s) {
        List<String> in = new ArrayList<>();
        s.getAsJsonArray("inputs").forEach(x -> in.add(x.getAsString()));
        Map<String, RecipeJson.Chemical> chemicals = new HashMap<>();
        if (s.has("chemicals")) for (var c : s.getAsJsonObject("chemicals").entrySet()) {
            JsonObject v = c.getValue().getAsJsonObject();
            // A chemical with no item stand-in is supplied by the station's own setup (oxygen
            // piped into a purification chamber): the recipe plans without an item for it, and
            // a chamber standing without that supply fails at use time, like a mana structure
            // built unpowered.
            // "count" instead of "per": a counted chemical input per run, for a gas the
            // recipe file states per tick (hydrogen chloride: 1 mB/tick, ~200 a run, made
            // from 140 salt through the supply chain) where per-unit arithmetic cannot
            // express the run's real cost.
            chemicals.put(c.getKey(), v.has("item")
                    ? new RecipeJson.Chemical(v.get("item").getAsString(),
                            v.has("per") ? v.get("per").getAsInt() : 0,
                            v.has("count") ? v.get("count").getAsInt() : 0)
                    : new RecipeJson.Chemical(null, 0));
        }
        // "fluid_output": {"field": "creosote", "fluid": "immersiveengineering:creosote"} — the
        // recipe file gives only the amount a run leaves in the tank; the pack names the fluid.
        String fluidField = null, fluidId = null;
        if (s.has("fluid_output")) {
            var fo = s.getAsJsonObject("fluid_output");
            fluidField = fo.get("field").getAsString();
            fluidId = fo.get("fluid").getAsString();
        }
        // "level": "upgradeLevel", "level_base": 1 — the recipe file states the station level
        // it needs (a blood altar's tier-1, an alchemy table's orb tier); see Recipe.heat.
        return new RecipeJson.Shape(List.copyOf(in), s.has("centre") ? s.get("centre").getAsString() : null,
                s.has("output") ? s.get("output").getAsString() : "output", s.has("chemical") ? s.get("chemical").getAsString() : null, chemicals,
                s.has("fluid") ? s.get("fluid").getAsString() : null, s.has("centre_first_fallback"), fluidField, fluidId,
                s.has("level") ? s.get("level").getAsString() : null,
                s.has("level_base") ? s.get("level_base").getAsInt() : 0,
                s.has("container") ? s.get("container").getAsString() : null);
    }

    /** Where to find the inputs and result in this recipe type's data files, if the pack says to read them there. */
    public Optional<RecipeJson.Shape> shape(String recipeType) { return Optional.ofNullable(shapes.get(recipeType)); }

    /** Where fuel goes, for machines whose item interface would put it in the wrong slot; -1 if the interface will do. */
    public int fuelSlot(String recipeType) { return fuelSlots.getOrDefault(recipeType, -1); }

    /** Casting depends on what a particular faucet is fed with, so each fluid becomes its own kind of recipe and station. */
    public String casting(String recipeType, String fluid) {
        String type = recipeType + "/" + fluid;
        RecipeSupport base = types.get(recipeType);
        types.put(type, new RecipeSupport(base.mode(), castingStation(base.station(), fluid), base.cost(), base.fuel(), base.requires(), base.waitSeconds(), base.byproducts(), base.fuelPer()));
        return type;
    }

    /** The name under which a table or basin with a faucet full of this fluid is known. */
    public static String castingStation(String block, String fluid) { return "cast|" + block + "|" + fluid; }

    /** Whether the station only starts on a redstone signal: a lever or button beside it is worked. */
    public boolean switched(String recipeType) { return switched.contains(recipeType); }

    /**
     * For stations where a player first picks what to make (and pays for it): the block entity's tag naming the picked
     * recipe. Null if there's nothing to pick.
     */
    public String chosen(String recipeType) { return chosen.get(recipeType); }

    /** The pedestal block a PEDESTAL recipe type sets its inputs on. */
    public String pedestal(String recipeType) { return pedestals.get(recipeType); }

    /** Alias block id -> the station id it counts as standing. */
    public Map<String, String> stationAliases() { return Map.copyOf(stationAliases); }

    /** Every station block any adapter names, pedestals included: the planner checks a pedestal
     *  station's pedestals are standing too, so the world scan must report them. */
    public Set<String> stations() {
        Set<String> out = new TreeSet<>();
        for (RecipeSupport s : types.values()) if (s.station() != null) out.add(s.station());
        out.addAll(pedestals.values());
        supplies.values().forEach(out::addAll);
        // Blocks a declared charge supply is recognised by (generation standing beside a
        // station counts as supplied), so the world scan must report them too.
        for (Readiness r : readiness.values()) if (r.charge() != null) out.addAll(r.charge().watch());
        return out;
    }

    public Set<String> standingStations() {
        Set<String> out = new HashSet<>();
        for (RecipeSupport s : types.values()) if (s.standingOnly()) out.add(s.station());
        return out;
    }

    /** Fuel alternatives derived from the game's burn-time registry, not a pack table:
     *  every item that burns is plannable fuel for a fuel_derived type, runs per item
     *  supplied by the platform (burn ticks / ticks per run). Sorted most efficient
     *  first so held-fuel choice and planner ranking see coal before sticks. */
    public void deriveFuel(Map<String, Double> runsPerItem) {
        List<Map.Entry<String, Double>> sorted = runsPerItem.entrySet().stream()
                .filter(e -> e.getValue() > 0)
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                .toList();
        for (String type : fuelDerived) {
            RecipeSupport base = types.get(type);
            if (base == null) continue;
            types.put(type, new RecipeSupport(base.mode(), base.station(), base.cost(),
                    sorted.stream().map(Map.Entry::getKey).toList(), base.requires(),
                    base.waitSeconds(), base.byproducts(),
                    sorted.stream().map(Map.Entry::getValue).toList()));
        }
    }

    /** Unknown recipe types are unsupported rather than guessed at, until derived below. */
    public RecipeSupport supportFor(String recipeType) { return types.getOrDefault(recipeType, RecipeSupport.UNSUPPORTED); }

    /**
     * Derive support for recipe types no pack declares, from registry data: the type's
     * recipes already load with ingredients and result through the vanilla recipe
     * interface, so the only missing fact is which station runs them. A station is a
     * block-entity block in the type's own namespace whose id path names the process —
     * the exact path, or one path's tokens (stemmed: pressing/press, cutting/cut)
     * containing the other's. The derived support is MACHINE (standing-only): the generic
     * machine executor inserts inputs, waits, and extracts the result, so a station that
     * does not actually run the type fails there with a reason instead of crafting for
     * free. An ambiguous best match (two blocks naming the process equally) and a type
     * with no matching block stay unsupported, and planner explain names the type.
     * Declared pack support always wins; melting/alloy/fuel types are data, not stations.
     *
     * @return type -> derived station block, for the types derived by this call
     */
    public Map<String, String> deriveRecipeTypes(Collection<String> seenTypes, Collection<String> blockEntityBlocks) {
        Map<String, String> derived = new TreeMap<>();
        for (String type : seenTypes) {
            if (types.containsKey(type) || meltingTypes.contains(type)
                    || alloyTypes.contains(type) || fuelTypes.contains(type)) continue;
            int colon = type.indexOf(':');
            if (colon < 0) continue;
            String ns = type.substring(0, colon), path = type.substring(colon + 1);
            String best = null;
            int bestScore = 0;
            boolean ambiguous = false;
            for (String block : blockEntityBlocks) {
                int bColon = block.indexOf(':');
                if (bColon < 0 || !block.substring(0, bColon).equals(ns)) continue;
                int score = stationScore(path, block.substring(bColon + 1));
                if (score <= 0) continue;
                if (score > bestScore) { best = block; bestScore = score; ambiguous = false; }
                else if (score == bestScore && !block.equals(best)) ambiguous = true;
            }
            if (best == null || ambiguous) continue;
            types.put(type, new RecipeSupport(RecipeSupport.Mode.MACHINE, best, 5.0, List.of(), List.of(), 120, List.of()));
            derivedTypes.add(type);
            derived.put(type, best);
        }
        return derived;
    }

    /** How well a block path names a recipe-type path: exact, token containment, or 0. */
    private static int stationScore(String typePath, String blockPath) {
        if (typePath.equals(blockPath)) return 100;
        List<Set<String>> type = tokenVariants(typePath), block = tokenVariants(blockPath);
        if (type.isEmpty() || block.isEmpty()) return 0;
        if (containsAll(block, type)) return 50 + type.size();
        if (containsAll(type, block)) return 50 + block.size();
        return 0;
    }

    /** Every wanted token has a stem variant among the holder's tokens. */
    private static boolean containsAll(List<Set<String>> holder, List<Set<String>> wanted) {
        Set<String> held = new HashSet<>();
        holder.forEach(held::addAll);
        return wanted.stream().allMatch(variants -> variants.stream().anyMatch(held::contains));
    }

    private static List<Set<String>> tokenVariants(String path) {
        List<Set<String>> out = new ArrayList<>();
        for (String token : path.split("_")) if (!token.isEmpty()) out.add(stems(token));
        return out;
    }

    /** pressing->{press,pres}, cutting->{cutt,cut}, crusher->{crush}, cooking->{cook}. */
    private static Set<String> stems(String token) {
        String t = token;
        for (String suffix : List.of("ing", "ed", "er", "s"))
            if (t.length() > suffix.length() + 2 && t.endsWith(suffix)) { t = t.substring(0, t.length() - suffix.length()); break; }
        Set<String> out = new HashSet<>(Set.of(t));
        // cutting -> cutt -> cut, but pressing -> press keeps both s: offer both spellings.
        if (t.length() > 3 && t.charAt(t.length() - 1) == t.charAt(t.length() - 2))
            out.add(t.substring(0, t.length() - 1));
        return out;
    }

    /** Y level an ore is best found at (deepslate variants share their plain ore's entry), if known. */
    public java.util.OptionalInt oreLevel(String blockId) {
        Integer y = oreLevels.get(blockId);
        if (y == null && blockId.contains("deepslate_")) y = oreLevels.get(blockId.replace("deepslate_", ""));
        return y == null ? java.util.OptionalInt.empty() : java.util.OptionalInt.of(y);
    }

    /** Blocks that generate in the world and drop their own item (pumpkin, melon...), unlike placed forms such as pistons. */
    public boolean isNaturalBlock(String blockId) { return naturalBlocks.contains(blockId); }

    public Optional<String> toolHint(String blockId) { return Optional.ofNullable(toolHints.get(blockId)); }

    /** Held-equipment alternatives if this block is cast by fluid contact, else null. */
    public java.util.List<String> castRequires(String blockId) { return castRequires.get(blockId); }

    /** Adapter-declared sources, paired with the item each yields. */
    public void forEachExtraSource(java.util.function.BiConsumer<String, dev.playertwo.core.knowledge.Source> f) {
        for (int i = 0; i < extraSourceList.size(); i++) f.accept(extraSourceItems.get(i), extraSourceList.get(i));
    }

    public Set<String> mods() { return Collections.unmodifiableSet(loadedMods); }

    /** Recipe types seen in the game that no adapter covers; surfaced in /companion debug so packs can be written. */
    public Set<String> uncovered(Collection<String> seenTypes) {
        Set<String> s = new TreeSet<>(seenTypes);
        s.removeIf(types::containsKey);
        s.removeIf(t -> meltingTypes.contains(t) || alloyTypes.contains(t) || fuelTypes.contains(t));
        return s;
    }
}
