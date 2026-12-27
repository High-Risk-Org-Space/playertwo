package dev.playertwo.core.blueprint;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.machine.MachineConnections;
import dev.playertwo.core.category.placing.MachineGroupLayout;
import java.util.*;

/**
 * Named layouts for {@link Goal.Build}: blocks at offsets from wherever the companion stands when
 * the order starts. The brain gathers the materials through the planner first, then the body
 * places them; a layout is data, so other structures (a farm plot) are new lists here,
 * not new goal types.
 *
 * <p>Machine layouts stand east of the companion (the station at x=2, its drive/power behind it to
 * the east or north), every cell exact and oriented: a shaft, cogwheel or machine facing the wrong
 * way is a decoration, not a setup. The source cell of each layout is a placeholder group: a
 * creative source already carried wins, otherwise the survival source is gathered and the layout
 * carries what it needs to actually run: a water wheel gets a contained channel of flowing water
 * beside it (dropped when a creative motor is carried instead), a heat generator or vibration
 * chamber is fed charcoal by the refuel order. These are static, semi-permanent setups: they stay
 * standing where built, unlike the adapter-declared setups that are packed back up.
 */
public final class Blueprints {
    private Blueprints() {}

    /** Placement item meaning "any solid shelter block": the brain resolves it to a real item before gathering. */
    public static final String SHELTER_BLOCK = "playertwo:shelter_block";
    /** Placement item meaning "any bed": resolved to the cheapest colour the planner can get. */
    public static final String BED = "playertwo:bed";
    /** A Create rotation source on a north shaft: carried creative motor, else a water wheel to put water to. */
    public static final String ROTATION_SOURCE = "playertwo:rotation_source";
    /** AE2 power beside the machine: carried creative cell, else a vibration chamber to feed. */
    public static final String AE2_POWER = "playertwo:ae2_power";
    /** Mekanism power behind the cable: a carried creative cell/cube, else a heat generator to feed. */
    public static final String MEKANISM_POWER = "playertwo:mekanism_power";
    /**
     * Power for the oxygen setup: a carried creative cell/cube only. A heat generator's ~112 J/t
     * cannot run an electrolytic separator and a purification chamber together, and charcoal
     * through it costs about 900 J a piece against the pair's draw, so offering one would build
     * a setup that stalls instead of saying what it needs.
     */
    public static final String MEKANISM_GAS_POWER = "playertwo:mekanism_gas_power";
    /** A water source block, poured from a carried bucket (the empty bucket comes back). */
    public static final String WATER = "playertwo:water";
    /** Channel walling for the water beside a wheel: cobblestone, so it survives the flow. */
    public static final String CHANNEL = "playertwo:channel";
    /** Under a mixing basin: a carried blaze burner if there is one, else a cobblestone base. */
    public static final String BLAZE_BURNER_OR_BASE = "playertwo:blaze_burner_or_base";

    /**
     * What a placeholder item may resolve to, in preference tiers. Within a tier the brain picks the
     * cheapest plan (so the local tree species wins, and what's already carried wins over both);
     * if gathering that choice fails it falls through to the next tier rather than giving up.
     */
    public static final Map<String, List<List<String>>> GROUPS = Map.of(
            SHELTER_BLOCK, List.of(
                    List.of("minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks", "minecraft:jungle_planks",
                            "minecraft:acacia_planks", "minecraft:dark_oak_planks", "minecraft:cherry_planks", "minecraft:mangrove_planks"),
                    List.of("minecraft:cobblestone"),
                    List.of("minecraft:dirt")),
            BED, List.of(List.of("minecraft:white_bed", "minecraft:light_gray_bed", "minecraft:gray_bed", "minecraft:black_bed",
                    "minecraft:brown_bed", "minecraft:red_bed", "minecraft:orange_bed", "minecraft:yellow_bed",
                    "minecraft:lime_bed", "minecraft:green_bed", "minecraft:cyan_bed", "minecraft:light_blue_bed",
                    "minecraft:blue_bed", "minecraft:purple_bed", "minecraft:magenta_bed", "minecraft:pink_bed")),
            ROTATION_SOURCE, List.of(List.of("create:creative_motor", "create:water_wheel")),
            AE2_POWER, List.of(List.of("ae2:creative_energy_cell", "ae2:vibration_chamber")),
            MEKANISM_POWER, List.of(List.of("powah:energy_cell_creative", "mekanism:creative_energy_cube", "mekanismgenerators:heat_generator")),
            MEKANISM_GAS_POWER, List.of(List.of("powah:energy_cell_creative", "mekanism:creative_energy_cube")),
            WATER, List.of(List.of("minecraft:water_bucket")),
            CHANNEL, List.of(List.of("minecraft:cobblestone")),
            BLAZE_BURNER_OR_BASE, List.of(List.of("create:blaze_burner", "minecraft:cobblestone")));

    /** Every named layout, by the name chat and the LLM use. */
    public static Optional<Goal.Build> named(String name) {
        return switch (name) {
            case "shelter" -> Optional.of(shelter());
            case "portal" -> Optional.of(portal());
            case "create_press" -> Optional.of(createPress());
            case "create_millstone", "millstone" -> Optional.of(createMillstone());
            case "create_saw" -> Optional.of(createSaw());
            case "create_mixer" -> Optional.of(createMixer());
            case "create_compactor" -> Optional.of(createCompactor());
            case "create_crusher" -> Optional.of(createCrusher());
            case "ae2_inscriber" -> Optional.of(ae2Inscriber());
            case "ae2_charger" -> Optional.of(ae2Charger());
            case "ae2_network" -> Optional.of(ae2Network());
            case "ae2_controller_network", "me_controller_network", "full_me_network" -> Optional.of(ae2ControllerNetwork());
            case "ae2_large_network", "large_me_network", "big_me_network", "dense_me_network" -> Optional.of(ae2LargeNetwork());
            case "smeltery" -> Optional.of(smeltery());
            case "melter", "seared melter" -> Optional.of(melter());
            case "alloyer", "scorched alloyer" -> Optional.of(alloyer());
            case "foundry" -> Optional.of(foundry());
            case "coke_oven", "coke oven" -> Optional.of(cokeOven());
            case "blast_furnace", "blast furnace" -> Optional.of(blastFurnace());
            case "improved_blast_furnace", "improved blast furnace" -> Optional.of(improvedBlastFurnace());
            case "alloy_kiln", "alloy kiln" -> Optional.of(alloyKiln());
            case "terra plate", "terrestrial agglomeration plate" -> Optional.of(terraPlate());
            case "alfheim portal", "elven gateway" -> Optional.of(alfheimPortal());
            case "runic altar" -> Optional.of(runicAltar());
            case "enchanting apparatus" -> Optional.of(enchantingApparatus());
            case "enchanting ring", "enchanting_ring", "bookshelf ring", "enchanting setup" -> Optional.of(enchantingRing());
            case "imbuement chamber" -> Optional.of(imbuementChamber());
            case "mana_setup", "mana setup", "endoflame setup" -> Optional.of(manaSetup());
            case "source_setup", "source setup", "volcanic sourcelink setup" -> Optional.of(sourceSetup());
            case "mycelial_source_setup", "mycelial sourcelink setup" -> Optional.of(sourceSetup("mycelial"));
            case "agronomic_source_setup", "agronomic sourcelink setup" -> Optional.of(sourceSetup("agronomic"));
            case "vitalic_source_setup", "vitalic sourcelink setup" -> Optional.of(sourceSetup("vitalic"));
            case "alchemical_source_setup", "alchemical sourcelink setup" -> Optional.of(sourceSetup("alchemical"));
            case "source_relay", "source relay" -> Optional.of(sourceRelay());
            case "scribes_table", "scribe's table", "scribes table" -> Optional.of(scribesTable());
            case "blood altar", "tier 2 blood altar" -> Optional.of(bloodAltar(2));
            case "infusion altar", "infusion_altar" -> Optional.of(infusionAltar());
            case "tier 1 blood altar" -> Optional.of(bloodAltar(1));
            case "tier 3 blood altar" -> Optional.of(bloodAltar(3));
            case "tier 4 blood altar" -> Optional.of(bloodAltar(4));
            case "tier 5 blood altar" -> Optional.of(bloodAltar(5));
            case "thermal_generator", "power_plant" -> Optional.of(thermalGenerator());
            case "enderio_generator" -> Optional.of(enderioGenerator());
            case "powah_generator" -> Optional.of(powahGenerator());
            case "powah_generator_basic", "powah_generator_hardened", "powah_generator_blazing",
                    "powah_generator_niotic", "powah_generator_spirited", "powah_generator_nitro" ->
                    Optional.of(powahGenerator(name.substring("powah_generator_".length())));
            case "techreborn_generator" -> Optional.of(techrebornGenerator());
            case "industrialforegoing_generator" -> Optional.of(pitifulGenerator());
            case "laser_drill", "ore_laser_drill" -> Optional.of(laserDrill());
            case "fluid_laser_drill" -> Optional.of(fluidLaserDrill());
            case "latex_line" -> Optional.of(latexLine());
            case "stonework_factory", "material_stonework_factory" -> Optional.of(stoneworkFactory());
            default -> mekanismMachine(name.startsWith("mekanism_") ? name.substring("mekanism_".length()) : "");
        };
    }

    /**
     * The setup that makes a standing-only recipe type usable, if one is known: what the companion
     * builds when an order needs a station that is not standing nearby (see Companion). Basin
     * recipes split by type — mixing wants the mixer over it, compacting the press.
     */
    public static Optional<Goal.Build> forRecipe(String recipeType) {
        return switch (recipeType) {
            case "create:milling" -> Optional.of(createMillstone());
            case "create:pressing" -> Optional.of(createPress());
            case "create:cutting" -> Optional.of(createSaw());
            case "create:mixing" -> Optional.of(createMixer());
            case "create:compacting" -> Optional.of(createCompactor());
            case "create:crushing" -> Optional.of(createCrusher());
            case "ae2:inscriber" -> Optional.of(ae2Inscriber());
            case "ae2:charger" -> Optional.of(ae2Charger());
            default -> recipeType.startsWith("mekanism:")
                    ? mekanismMachine(MEKANISM_STATIONS.getOrDefault(recipeType, ""))
                    : Optional.empty();
        };
    }

    /** Mekanism recipe type -> the machine block that runs it (mirrors adapters/mekanism.json). */
    private static final Map<String, String> MEKANISM_STATIONS = Map.of(
            "mekanism:enriching", "enrichment_chamber",
            "mekanism:crushing", "crusher",
            "mekanism:combining", "combiner",
            "mekanism:sawing", "precision_sawmill",
            "mekanism:metallurgic_infusing", "metallurgic_infuser",
            "mekanism:compressing", "osmium_compressor",
            "mekanism:purifying", "purification_chamber",
            "mekanism:injecting", "chemical_injection_chamber",
            "mekanism:slurry_chain", "chemical_dissolution_chamber");

    /** The Mekanism machines with a layout, by block path. */
    public static final List<String> MEKANISM_MACHINES = List.of(
            "enrichment_chamber", "crusher", "combiner", "precision_sawmill", "metallurgic_infuser", "osmium_compressor",
            "purification_chamber", "chemical_injection_chamber", "chemical_dissolution_chamber",
            "chemical_oxidizer", "chemical_infuser", "electrolytic_separator", "rotary_condensentrator",
            "chemical_washer", "chemical_crystallizer", "basic_chemical_tank");

    /**
     * The structure that makes a standing-only adapter station usable, for the stations whose
     * structure is plain blocks in fixed cells. The planner builds one of these (gathering its
     * materials first) instead of refusing the route outright; every other standing station
     * still has to be built and powered by somebody else. The Ars and Botania layouts are the
     * powered variants (a volcanic sourcelink beside the jar, endoflames firing into a pool,
     * drop-fed charcoal as the build completes, see {@link #extras}): a planner-built station
     * whose jar or pool goes down empty would only fail its first recipe. LP is not part of
     * any planner layout yet (see docs/adapter-stations.md).
     */
    public static Optional<Goal.Build> forStation(String station) { return forStation(station, 0); }

    /**
     * As {@link #forStation(String)}, for a recipe that declares the level its station must
     * reach (Recipe.heat: a blood altar recipe's tier, read from its file's upgradeLevel).
     * Only the blood altar has levels among the layouts; the rest ignore it. A tier 1 recipe
     * still builds tier 2, as before: the runes are what make it a structure.
     */
    public static Optional<Goal.Build> forStation(String station, int level) {
        if (station == null) return Optional.empty();
        return switch (station) {
            case "botania:terra_plate" -> Optional.of(poweredTerraPlate());
            case "botania:alfheim_portal" -> Optional.of(poweredAlfheimPortal());
            case "botania:runic_altar" -> Optional.of(poweredRunicAltar());
            case "ars_nouveau:enchanting_apparatus" -> Optional.of(poweredArs(enchantingApparatus(), 2, 3));
            case "ars_nouveau:imbuement_chamber" -> Optional.of(poweredArs(imbuementChamber(), 2, 2));
            case "ars_nouveau:scribes_table" -> Optional.of(scribesTable());
            // Tier 2, not the bare altar: the runes are what make it a structure, and a tier 1
            // altar placed by the planner would silently fail every tier 2 recipe anyway.
            case "bloodmagic:altar" -> Optional.of(bloodAltar(Math.max(2, Math.min(5, level))));
            // The ring is plain blocks in fixed cells and needs no power: altar, eight
            // pedestals and the lever that starts it, so a seed order can raise its own.
            case "mysticalagriculture:infusion_altar" -> Optional.of(infusionAltar());
            // These three work once built, needing no power network; the IE cubes are
            // hammered into form (Goal.Build.finish). A bare casting table is not a
            // smeltery; the melt station behind a faucet is the one this builds.
            case "immersiveengineering:coke_oven" -> Optional.of(cokeOven());
            case "immersiveengineering:blast_furnace" -> Optional.of(blastFurnace());
            // The kiln works once built, like the coke oven: no power network, just fuel in
            // its own slot (the adapter pack models that), so a plan may raise one.
            case "immersiveengineering:alloy_smelter" -> Optional.of(alloyKiln());
            case "melt|tconstruct:seared_table", "melt|tconstruct:seared_basin" -> Optional.of(smeltery());
            case "melt|tconstruct:scorched_table", "melt|tconstruct:scorched_basin" -> Optional.of(foundry());
            // The one-block melters are how the first controller is cast: no controller in
            // either layout, so a plan that needs one can raise it from gathered parts.
            case "melter|tconstruct:seared_table", "melter|tconstruct:seared_basin" -> Optional.of(melter());
            case "alloyer|tconstruct:seared_table", "alloyer|tconstruct:seared_basin" -> Optional.of(alloyer());
            default -> Optional.empty();
        };
    }
    private static Goal.Placement exact(int x, int y, int z, String item) {
        return new Goal.Placement(x, y, z, item, true);
    }

    private static Goal.Placement exact(int x, int y, int z, String item, String state) {
        return new Goal.Placement(x, y, z, item, true, state);
    }

    /**
     * A declared multi-block structure recipe from its mod's bundled adapter pack
     * ({@code structures} in {@code playertwo/adapters/<mod>.json}), derived through the
     * one generic declaration parser. Declared structures have no cell table here: the
     * pack states required blocks, positions, orientation, forming finish and the formed
     * validation pattern, and {@code Structure.toBuild()} is the whole derivation.
     * Layouts not yet declared in a pack remain lists below — a named exception in the
     * capability matrix, not a second derivation path.
     */
    private static final Map<String, dev.playertwo.core.adapter.AdapterRegistry.Structure> DECLARED = new HashMap<>();
    public static Optional<dev.playertwo.core.adapter.AdapterRegistry.Structure> declaredStructure(String station) {
        if (station == null || !station.contains(":")) return Optional.empty();
        var cached = DECLARED.get(station);
        if (cached != null) return Optional.of(cached);
        String pack = "/playertwo/adapters/" + station.substring(0, station.indexOf(':')) + ".json";
        try (var in = Blueprints.class.getResourceAsStream(pack)) {
            if (in == null) return Optional.empty();
            var registry = new dev.playertwo.core.adapter.AdapterRegistry();
            registry.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            var structure = registry.structure(station);
            if (structure != null) DECLARED.put(station, structure);
            return Optional.ofNullable(structure);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("bundled adapter pack unreadable: " + pack, e);
        }
    }

    /** The build a declared structure recipe derives to; fails loud if the pack lost it. */
    private static Goal.Build declaredBuild(String station) {
        return declaredStructure(station).orElseThrow(() ->
                new IllegalStateException("no structure recipe declared for " + station)).toBuild();
    }

    /** Rotation source at the north end of a shaft line: motor facing south, or a wheel on the same axis. */
    private static Goal.Placement rotationSource(int x, int y, int z) {
        return exact(x, y, z, ROTATION_SOURCE, "facing=south,axis=z");
    }

    /**
     * Botania's Terrestrial Agglomeration Plate on its 3x3 base, sunk one block into the ground
     * the companion stands on: livingrock centre and corners, lapis blocks on the edges, plate
     * on top last. The bare layout has no spark and no mana pool; the planner-built variant
     * adds both (see {@link #poweredTerraPlate}).
     */
    public static Goal.Build terraPlate() { return declaredBuild("botania:terra_plate"); }

    /**
     * Botania's Portal to Alfheim, east-west plane through the companion: livingwood frame with
     * glimmering livingwood at the sides' middle and the top centre, gateway core at the bottom
     * centre, and a natura pylon on a mana pool four blocks out on each side (the mod wants at
     * least two such pylons within five blocks of the core). The bare layout's pools go down
     * empty; opening the portal takes a wand click and 200,000 mana from them, which the
     * elven-trade adapter does once the pools hold it. The planner-built variant generates
     * into the east pool (see {@link #poweredAlfheimPortal}).
     */
    public static Goal.Build alfheimPortal() {
        List<Goal.Placement> out = new ArrayList<>();
        out.add(exact(-4, 0, 0, "botania:mana_pool"));
        out.add(exact(4, 0, 0, "botania:mana_pool"));
        out.add(exact(-4, 1, 0, "botania:natura_pylon"));
        out.add(exact(4, 1, 0, "botania:natura_pylon"));
        out.add(exact(-1, 0, 0, "botania:livingwood_log"));
        out.add(exact(1, 0, 0, "botania:livingwood_log"));
        for (int y = 1; y <= 3; y++) for (int x : new int[]{-2, 2})
            out.add(exact(x, y, 0, y == 2 ? "botania:glimmering_livingwood_log" : "botania:livingwood_log"));
        out.add(exact(-1, 4, 0, "botania:livingwood_log"));
        out.add(exact(1, 4, 0, "botania:livingwood_log"));
        out.add(exact(0, 4, 0, "botania:glimmering_livingwood_log"));
        out.add(exact(0, 0, 0, "botania:alfheim_portal"));
        return new Goal.Build("alfheim portal", out);
    }

    /**
     * Botania's runic altar with its mana line: altar where the companion stands, a mana
     * spreader two blocks east of it and a mana pool east of the spreader, which the spreader
     * draws from. A freshly placed spreader fires west (its default rotation, before any wand
     * binding), so the altar sits in its line of fire with one block of air for the burst.
     * The bare layout's pool goes down empty; the planner-built variant fills it (see
     * {@link #poweredRunicAltar}).
     */
    public static Goal.Build runicAltar() {
        return new Goal.Build("runic altar", List.of(
                exact(3, 0, 0, "botania:mana_pool"),
                exact(2, 0, 0, "botania:mana_spreader"),
                exact(0, 0, 0, "botania:runic_altar")));
    }

    /**
     * A semi-permanent mana supply east of the companion: a mana pool, a mana spreader two
     * blocks east of it and four endoflames on dirt around the spreader. The flowers auto-bind
     * to the spreader when placed (within six blocks, no wand work), and a freshly placed
     * spreader fires west, so its bursts land in the pool across the one-block gap — the same
     * default rotation the runic altar layout relies on, run in reverse. The dirt is the
     * flowers' soil, sunk into the ground so the setup stands on a stone floor as well as on
     * grass. Nothing here is picked back up: the refuel order drop-feeds each endoflame one
     * coal or charcoal (about 1,200 mana a charcoal over 40 seconds, so one refuel round of
     * four is roughly 4,800 mana in the pool), and the pool then pays for infusion, a runic
     * altar spreader drawing on it, or a terra plate spark network as the player arranges.
     */
    public static Goal.Build manaSetup() {
        List<Goal.Placement> out = new ArrayList<>();
        out.add(exact(2, 0, 0, "botania:mana_pool"));
        out.add(exact(4, 0, 0, "botania:mana_spreader"));
        for (int x : new int[]{3, 5}) for (int z : new int[]{-2, 2})
            out.add(exact(x, -1, z, "minecraft:dirt"));
        for (int x : new int[]{3, 5}) for (int z : new int[]{-2, 2})
            out.add(exact(x, 0, z, "botania:endoflame"));
        return new Goal.Build("mana setup", out);
    }

    /**
     * The mana generation half of a powered Botania station, east of the pool it fills: a
     * mana spreader two blocks east of the pool firing west into it across the one-block gap,
     * four endoflames on sunk dirt around the spreader — the mana setup's geometry, aimed at
     * a station's own pool. Listed before the station's blocks so the spreader stands before
     * the flowers do: a flower auto-binds to the nearest spreader when placed, and on the
     * runic altar that must be this one, not the altar's own spreader west of the pool
     * (the flowers sit nearer this spreader than that one either way).
     */
    private static List<Goal.Placement> manaGeneration(int poolX) {
        List<Goal.Placement> out = new ArrayList<>();
        out.add(exact(poolX + 2, 0, 0, "botania:mana_spreader"));
        for (int x : new int[]{poolX + 1, poolX + 3}) for (int z : new int[]{-2, 2})
            out.add(exact(x, -1, z, "minecraft:dirt"));
        for (int x : new int[]{poolX + 1, poolX + 3}) for (int z : new int[]{-2, 2})
            out.add(exact(x, 0, z, "botania:endoflame"));
        return out;
    }

    /**
     * The west half of an alfheim portal's generation: a spreader two blocks east of the west
     * pylon pool firing west into it (the default rotation again, so no wand binding), four
     * endoflames on sunk dirt around it. The spreader sits under the frame's west column,
     * outside the portal interior; the flowers sit north and south of the frame plane.
     * Without this line only the east pool fills and the opening's 200,000 mana arrives at
     * one spreader's delivered rate (~80 mana/s, ~42 minutes) instead of two (~160, ~21).
     */
    private static List<Goal.Placement> manaGenerationWest() {
        List<Goal.Placement> out = new ArrayList<>();
        out.add(exact(-2, 0, 0, "botania:mana_spreader"));
        for (int x : new int[]{-3, -1}) for (int z : new int[]{-2, 2})
            out.add(exact(x, -1, z, "minecraft:dirt"));
        for (int x : new int[]{-3, -1}) for (int z : new int[]{-2, 2})
            out.add(exact(x, 0, z, "botania:endoflame"));
        return out;
    }

    /**
     * The generation line that supplies a Botania station already standing with an empty
     * pool, anchored on that station (the body anchors these builds on the standing block,
     * not where the companion happens to stand): a pool or runic altar gets four endoflames
     * firing into its pool from the east, a terra plate gets its pool four east with the
     * line and both sparks, an alfheim portal gets a line into each pylon pool. Empty for
     * stations with no mana supply. Drop-fed {@link #MANA_CHARCOAL} charcoal like the
     * planner-built variants; the sustained fuel for a pool-scale craft is gathered by the
     * planner as carried charcoal (see {@link #charcoalForMana}).
     */
    /** The generation layout that supplies a charge-fed station already standing dry
     *  (readiness "charge"), anchored on that station; empty where none is known. */
    public static Optional<Goal.Build> supplyLayoutFor(String station) { return manaSupplyFor(station); }

    /** The layout of a levelled station at exactly {@code level} (a blood altar at tier
     *  1, where {@link #forStation} builds tier 2 minimum): what an upgrade from that
     *  level already has standing, so only the shortfall is gathered. */
    public static Optional<Goal.Build> layoutAtLevel(String station, int level) {
        if ("bloodmagic:altar".equals(station))
            return Optional.of(bloodAltar(Math.max(1, Math.min(5, level))));
        return forStation(station, level);
    }

    /** Cells of a supply layout that complete its station (an alfheim portal's pylon
     *  pools): not gathered where the scan reports them already standing. */
    public static java.util.Set<String> completionCells(Goal.Build build) {
        return build.name().equals("alfheim mana supply")
                ? java.util.Set.of("botania:mana_pool", "botania:natura_pylon") : java.util.Set.of();
    }

    /** Blocks whose drop-feed counts against a charge craft's gathered fuel: the
     *  generation the charge declaration's fuel feeds (endoflames burning charcoal
     *  into mana). A sourcelink's drop-feed makes source, not mana, and must not
     *  shrink a mana craft's charcoal. */
    public static boolean isDropFeedConsumer(String item) {
        return item.equals("botania:endoflame");
    }

    public static Optional<Goal.Build> manaSupplyFor(String station) {
        if (station == null) return Optional.empty();
        return switch (station) {
            case "botania:mana_pool" ->
                    Optional.of(new Goal.Build("mana supply", manaGeneration(0)));
            case "botania:runic_altar" ->
                    Optional.of(new Goal.Build("runic mana supply", manaGeneration(0)));
            case "botania:terra_plate" -> {
                List<Goal.Placement> out = new ArrayList<>();
                out.add(exact(4, 0, 0, "botania:mana_pool"));
                out.addAll(manaGeneration(4));
                yield Optional.of(new Goal.Build("terra mana supply", out));
            }
            case "botania:alfheim_portal" -> {
                // Pools and pylons included: a portal core standing with a pylon pool
                // missing is not a working portal, and the supply build completes it
                // (cells already standing are not gathered for when the body reports
                // both pools up). West line before east: the east pool/spreader gap
                // wedges the companion (arena run 50910470689), so everything west is
                // finished before the east supply stands.
                List<Goal.Placement> out = new ArrayList<>();
                out.add(exact(-4, 0, 0, "botania:mana_pool"));
                out.add(exact(-4, 1, 0, "botania:natura_pylon"));
                out.addAll(manaGenerationWest());
                out.add(exact(4, 0, 0, "botania:mana_pool"));
                out.add(exact(4, 1, 0, "botania:natura_pylon"));
                out.addAll(manaGeneration(4));
                yield Optional.of(new Goal.Build("alfheim mana supply", out));
            }
            default -> Optional.empty();
        };
    }

    /**
     * The planner-built terra plate: the bare plate plus a mana pool four blocks east, its
     * generation line, and two sparks gathered with the build and placed on the plate and the
     * pool as it completes (a spark is an entity, not a layout block, so the body places it
     * like a player would — see {@link #sparks}). The endoflames are drop-fed
     * {@link #MANA_CHARCOAL} charcoal (about 19,200 mana): a start, not a terrasteel — half a
     * pool is 500,000 mana, roughly 417 charcoal, so the craft waits on the pool and refuels
     * the flowers from carried charcoal instead of throwing the inputs onto a plate that
     * cannot finish before they despawn. Only the planner builds this variant; an explicit
     * "build a terra plate" stays bare, with the mana setup its own order.
     */
    private static Goal.Build poweredTerraPlate() {
        List<Goal.Placement> out = new ArrayList<>();
        out.add(exact(4, 0, 0, "botania:mana_pool"));
        out.addAll(manaGeneration(4));
        out.addAll(terraPlate().placements());
        return new Goal.Build("terra plate", out, null, terraPlate().formed());
    }

    /**
     * The planner-built alfheim portal: the bare portal plus a generation line firing into
     * each pylon pool (east and west, eight endoflames), drop-fed {@link #MANA_CHARCOAL}
     * charcoal. Opening the portal takes 200,000 mana from the pools (about 167 charcoal),
     * so as with the plate the trade waits on the pools and refuels from carried charcoal
     * the planner gathered for it. Explicit builds stay bare.
     */
    private static Goal.Build poweredAlfheimPortal() {
        // Bare portal first, generation last: with the east supply standing, the gap between
        // the east pool and its spreader wedges the companion (pool rim underfoot, pylon at
        // head height west) before it can cross to the west pool and pylon cells — arena
        // run 50723368459 stuck there with only those two cells left. Flower binding is
        // unaffected: the portal has no other spreader for them to bind to.
        List<Goal.Placement> out = new ArrayList<>(alfheimPortal().placements());
        // West generation before east, for the wedge reason in manaSupplyFor.
        out.addAll(manaGenerationWest());
        out.addAll(manaGeneration(4));
        return new Goal.Build("alfheim portal", out);
    }

    /**
     * The planner-built runic altar: the bare altar, its spreader and pool, plus a second
     * spreader east of the pool with four endoflames firing into the pool, drop-fed
     * {@link #RUNIC_CHARCOAL} charcoal (about 9,600 mana — an elemental rune is 5,200, so
     * the first rune runs on generated mana; dearer runes refuel while they wait). No spark:
     * the altar is fed by its spreader drawing on the pool, sparks do not feed it. Explicit
     * builds stay bare.
     */
    private static Goal.Build poweredRunicAltar() {
        List<Goal.Placement> out = new ArrayList<>(manaGeneration(3));
        out.addAll(runicAltar().placements());
        return new Goal.Build("runic altar", out);
    }

    /** Charcoal drop-fed to a planner-built terra plate / alfheim portal's endoflames, four
     *  a flower: about 19,200 mana, burned over 160 seconds so none of it despawns uneaten.
     *  Terrasteel (500,000) and a portal opening (200,000) need far more; the craft refuels
     *  the flowers from carried charcoal while it waits on the pool. */
    public static final int MANA_CHARCOAL = 16;

    /** Charcoal drop-fed to a planner-built runic altar's endoflames, two a flower: about
     *  9,600 mana against an elemental rune's 5,200. */
    public static final int RUNIC_CHARCOAL = 8;

    /** Mana one charcoal makes in an endoflame, burned over {@link #ENDOFLAME_BURN_SECONDS}. */
    public static final int MANA_PER_CHARCOAL = 1_200;
    /** Seconds an endoflame takes to burn one charcoal: 1,200 mana / 40 s = 30 mana/s a flower. */
    public static final int ENDOFLAME_BURN_SECONDS = 40;
    /** Mana a terrasteel ingot draws from the plate's spark network. */
    public static final long TERRASTEEL_MANA = 500_000;
    /** Mana opening an alfheim portal draws from its pylon pools; a trade once open is 500. */
    public static final long ALFHEIM_OPEN_MANA = 200_000;
    public static final long ALFHEIM_TRADE_MANA = 500;

    /** Charcoal whose burning makes at least {@code mana}: terrasteel 417, a portal opening 167. */
    public static int charcoalForMana(long mana) {
        return mana <= 0 ? 0 : (int) Math.ceil(mana / (double) MANA_PER_CHARCOAL);
    }

    /**
     * Mana a basic mana spreader delivers a second: 160-mana bursts on a ~2 s cooldown.
     * Four endoflames generate ~120 mana/s but one spreader only delivers ~80 of it into
     * the pool (arena run 50910470689: terra pool 0 to 20,000 in ~226 s of waiting,
     * bursts of exactly 160), so delivered rate, not generation rate, sets the wait.
     */
    public static final int SPREADER_MANA_PER_SECOND = 80;

    /**
     * Sustained delivered rate of {@code flowers} endoflames kept fed, in mana a second:
     * generation (30 a flower) capped by one spreader per four flowers (~80 a spreader).
     */
    public static int manaPerSecond(int flowers) {
        int generated = flowers * MANA_PER_CHARCOAL / ENDOFLAME_BURN_SECONDS;
        int delivered = (int) Math.ceil(flowers / 4.0) * SPREADER_MANA_PER_SECOND;
        return Math.min(generated, delivered);
    }

    /**
     * Seconds of sustained generation for {@code mana} at {@code flowers} endoflames kept
     * fed: terrasteel at four flowers is 500,000 / 80 = 6,250 s (~104 minutes), a portal
     * opening at eight (both pools generated into, two spreaders) 200,000 / 160 = 1,250 s
     * (~21 minutes). That is the honest scale: no drop-feed covers it, the flowers have
     * to be kept fed from gathered charcoal for the whole wait.
     */
    public static long manaSeconds(long mana, int flowers) {
        return mana <= 0 || flowers <= 0 ? 0
                : (long) Math.ceil(mana / (double) manaPerSecond(flowers));
    }

    /** Sparks a build gathers and places as it completes: the powered terra plate's plate
     *  and pool sparks. Zero for every other layout, the bare plate included. */
    public static int sparks(Goal.Build build) {
        boolean plate = build.placements().stream().anyMatch(p -> p.item().equals("botania:terra_plate"));
        boolean flowers = build.placements().stream().anyMatch(p -> p.item().equals("botania:endoflame"));
        return plate && flowers || build.name().equals("terra mana supply") ? 2 : 0;
    }

    /**
     * A semi-permanent source supply east of the companion: a source jar and a volcanic
     * sourcelink two blocks east of it, inside the five blocks a sourcelink pushes source
     * into a jar. The sourcelink burns fuel items dropped beside it — the refuel order
     * drop-feeds it one coal or charcoal at a time, worth 133 source each (burn time / 12;
     * a lava bucket would be 1,666 but is not drop-feedable fuel the companion carries, and
     * the heat that eventually turns stone under it to lava takes ~150 fuel items, so
     * charcoal is the practical feed). The jar holds 10,000 and goes down empty; machines
     * draw on it by their own reach (an imbuement chamber wants it within two blocks, an
     * enchanting apparatus within ten), so build this beside the machine it should feed.
     * Nothing here is picked back up.
     */
    public static Goal.Build sourceSetup() {
        return new Goal.Build("source setup", List.of(
                exact(2, 0, 0, "ars_nouveau:source_jar"),
                exact(4, 0, 0, "ars_nouveau:volcanic_sourcelink")));
    }

    /** Source setup with another sourcelink kind beside the jar (mycelial eats dropped
     *  food, agronomic/vitalic/alchemical generate passively from growth, deaths and
     *  potion jars nearby); the refuel order drop-feeds the kinds that eat. */
    public static Goal.Build sourceSetup(String kind) {
        if (!List.of("volcanic", "mycelial", "agronomic", "vitalic", "alchemical").contains(kind))
            throw new IllegalArgumentException("sourcelink kind " + kind);
        return new Goal.Build(kind + " source setup", List.of(
                exact(2, 0, 0, "ars_nouveau:source_jar"),
                exact(4, 0, 0, "ars_nouveau:" + kind + "_sourcelink")));
    }

    /**
     * A source relay between two jars: west jar feeds the relay, the relay feeds the east
     * jar, linked with a dominion wand as the build completes (extras gathers the wand;
     * the body clicks jar -> relay -> jar). Relays move source up to 30 blocks, so the
     * east jar can stand by a machine the sourcelinks are too far from.
     */
    public static Goal.Build sourceRelay() {
        return new Goal.Build("source relay", List.of(
                exact(2, 0, 0, "ars_nouveau:source_jar"),
                exact(5, 0, 0, "ars_nouveau:relay"),
                exact(8, 0, 0, "ars_nouveau:source_jar")));
    }

    /** A scribe's table set down east: glyph recipes pick on it, no power or ring needed. */
    public static Goal.Build scribesTable() {
        return new Goal.Build("scribe's table", List.of(exact(2, 0, 0, "ars_nouveau:scribes_table")));
    }

    /** Arcane pedestals in a ring two blocks out: inside the apparatus's three-block reach. */
    private static List<Goal.Placement> pedestalRing() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int x = -2; x <= 2; x += 2) for (int z = -2; z <= 2; z += 2) {
            if (x == 0 && z == 0) continue;
            out.add(exact(x, 0, z, "ars_nouveau:arcane_pedestal"));
        }
        return out;
    }

    /**
     * Ars Nouveau's enchanting apparatus: arcane core sunk under it, eight arcane pedestals in
     * a ring two blocks out (the most any recipe asks for), and a source jar three blocks south,
     * inside the ten-block source reach. The bare layout's jar goes down empty; the planner-built variant adds the
     * sourcelink that fills it (see {@link #poweredArs}).
     */
    /**
     * Vanilla enchanting ring: table centred, fifteen bookshelves in the radius-two
     * ring (the west cell left open as the doorway), air gap at radius one so every
     * shelf counts. Fifteen shelves is the level-30 cap; more would not raise offers.
     */
    public static Goal.Build enchantingRing() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            if (Math.max(Math.abs(x), Math.abs(z)) != 2) continue;
            if (x == -2 && z == 0) continue; // doorway
            out.add(exact(x, 0, z, "minecraft:bookshelf"));
        }
        out.add(exact(0, 0, 0, "minecraft:enchanting_table"));
        return new Goal.Build("enchanting ring", out);
    }

    public static Goal.Build enchantingApparatus() {
        List<Goal.Placement> out = pedestalRing();
        out.add(exact(0, 0, 3, "ars_nouveau:source_jar"));
        out.add(exact(0, -1, 0, "ars_nouveau:arcane_core"));
        out.add(exact(0, 0, 0, "ars_nouveau:enchanting_apparatus"));
        return new Goal.Build("enchanting apparatus", out);
    }

    /**
     * Ars Nouveau's imbuement chamber with eight arcane pedestals directly around it: unlike
     * the apparatus, the chamber only sees pedestals in the blocks touching it, so the ring is
     * one block out, not two. The source jar sits two blocks south, inside the two-block
     * source reach. The bare layout's jar goes down empty, as with the apparatus.
     */
    public static Goal.Build imbuementChamber() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            if (x == 0 && z == 0) continue;
            out.add(exact(x, 0, z, "ars_nouveau:arcane_pedestal"));
        }
        out.add(exact(0, 0, 2, "ars_nouveau:source_jar"));
        out.add(exact(0, 0, 0, "ars_nouveau:imbuement_chamber"));
        return new Goal.Build("imbuement chamber", out);
    }

    /**
     * An Ars station layout with its source supply built in: a volcanic sourcelink two blocks
     * east of the jar (inside the five blocks it pushes source into a jar), drop-fed
     * {@link #SOURCE_CHARCOAL} charcoal as the build completes (see {@link #extras}). Only the
     * planner builds this variant; an explicit "build an imbuement chamber" stays the bare
     * structure, with the source setup its own order.
     */
    private static Goal.Build poweredArs(Goal.Build bare, int x, int z) {
        List<Goal.Placement> out = new ArrayList<>(bare.placements());
        out.add(exact(x, 0, z, "ars_nouveau:volcanic_sourcelink"));
        return new Goal.Build(bare.name(), out);
    }

    /** Charcoal drop-fed to a planner-built Ars station's sourcelink: 16 x 133 = 2,128 source,
     *  enough for a source gem (500) or an essence imbuement (2,000), left in the jar for the
     *  next recipe. The refuel order tops it up after. */
    public static final int SOURCE_CHARCOAL = 16;

    /** Charcoal a build drop-feeds as it completes: a powered Ars layout's sourcelink, or a
     *  powered Botania layout's endoflames (split evenly over the flowers). Zero for the
     *  explicit mana/source setups, which refuel orders feed. */
    public static int dropFedCharcoal(Goal.Build build) {
        boolean sourcelink = build.placements().stream()
                .anyMatch(p -> p.item().equals("ars_nouveau:volcanic_sourcelink"));
        boolean arsStation = build.placements().stream().anyMatch(p ->
                p.item().equals("ars_nouveau:enchanting_apparatus")
                        || p.item().equals("ars_nouveau:imbuement_chamber"));
        if (sourcelink && arsStation) return SOURCE_CHARCOAL;
        boolean flowers = build.placements().stream().anyMatch(p -> p.item().equals("botania:endoflame"));
        if (!flowers) return 0;
        if (build.name().equals("runic mana supply")) return RUNIC_CHARCOAL;
        if (build.name().endsWith("mana supply")) return MANA_CHARCOAL;
        if (build.placements().stream().anyMatch(p -> p.item().equals("botania:runic_altar")))
            return RUNIC_CHARCOAL;
        if (build.placements().stream().anyMatch(p ->
                p.item().equals("botania:terra_plate") || p.item().equals("botania:alfheim_portal")))
            return MANA_CHARCOAL;
        return 0;
    }

    /**
     * Mystical Agriculture's infusion altar with its full ring: eight infusion pedestals
     * three blocks out on the axes and (2,2) on the diagonals (the geometry the harness
     * ring proved), and a floor lever beside the altar, which is what starts an infusion.
     * No power or fluid supply is part of it; the essence is the recipe's own input.
     */
    public static Goal.Build infusionAltar() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int[] d : new int[][]{{3, 0}, {-3, 0}, {0, 3}, {0, -3}, {2, 2}, {2, -2}, {-2, 2}, {-2, -2}})
            out.add(exact(d[0], 0, d[1], "mysticalagriculture:infusion_pedestal"));
        out.add(exact(1, 0, 0, "minecraft:lever", "face=floor,facing=east"));
        out.add(exact(0, 0, 0, "mysticalagriculture:infusion_altar"));
        return new Goal.Build("infusion altar", out);
    }

    /**
     * Blood Magic's blood altar, tiers 1-5, exactly as the mod checks them (AltarTier in
     * Blood Magic 3.3.8): tier 1 the bare altar; tier 2 eight blank runes in a ring one block
     * below it; tier 3 twenty more runes in a wider ring two below, four corner pillars capped
     * with glowstone; tier 4 twenty-eight more runes three below at five out, four taller
     * pillars capped with large bloodstone brick; tier 5 fifty-two more runes four below at
     * eight out, a hellforged block (bloodmagic:dungeon_metal, not a vanilla beacon) at each
     * corner of that ring. The rings sink into the ground the companion stands on, as players
     * dig them; pillar bodies are stone bricks (the mod accepts any solid block). The tier 4/5
     * caps come from the demon-realm loop, so they must be carried or got another way: building
     * never recurses into the altar being built, and a demonic/ethereal slate route that must
     * raise its own altar still needs the caps in hand. LP is not building: the altar goes down
     * empty and the sacrifice order fills it afterwards (docs/power-supply.md).
     */
    public static Goal.Build bloodAltar(int tier) {
        if (tier < 1 || tier > 5) throw new IllegalArgumentException("blood altar tier 1..5, not " + tier);
        List<Goal.Placement> out = new ArrayList<>();
        if (tier == 5) {
            for (int i = -6; i <= 6; i++) {
                out.add(exact(8, -4, i, "bloodmagic:blankrune"));
                out.add(exact(-8, -4, i, "bloodmagic:blankrune"));
                out.add(exact(i, -4, 8, "bloodmagic:blankrune"));
                out.add(exact(i, -4, -8, "bloodmagic:blankrune"));
            }
            for (int x : new int[]{-8, 8}) for (int z : new int[]{-8, 8})
                out.add(exact(x, -4, z, "bloodmagic:dungeon_metal"));
        }
        if (tier >= 4) {
            for (int i = -3; i <= 3; i++) {
                out.add(exact(5, -3, i, "bloodmagic:blankrune"));
                out.add(exact(-5, -3, i, "bloodmagic:blankrune"));
                out.add(exact(i, -3, 5, "bloodmagic:blankrune"));
                out.add(exact(i, -3, -5, "bloodmagic:blankrune"));
            }
            for (int x : new int[]{-5, 5}) for (int z : new int[]{-5, 5}) {
                for (int y = -2; y <= 1; y++) out.add(exact(x, y, z, "minecraft:stone_bricks"));
                out.add(exact(x, 2, z, "bloodmagic:largebloodstonebrick"));
            }
        }
        if (tier >= 3) {
            for (int i = -2; i <= 2; i++) {
                out.add(exact(3, -2, i, "bloodmagic:blankrune"));
                out.add(exact(-3, -2, i, "bloodmagic:blankrune"));
                out.add(exact(i, -2, 3, "bloodmagic:blankrune"));
                out.add(exact(i, -2, -3, "bloodmagic:blankrune"));
            }
            for (int x : new int[]{-3, 3}) for (int z : new int[]{-3, 3}) {
                out.add(exact(x, -1, z, "minecraft:stone_bricks"));
                out.add(exact(x, 0, z, "minecraft:stone_bricks"));
                out.add(exact(x, 1, z, "minecraft:glowstone"));
            }
        }
        if (tier >= 2)
            for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
                if (x != 0 || z != 0) out.add(exact(x, -1, z, "bloodmagic:blankrune"));
        out.add(exact(0, 0, 0, "bloodmagic:altar"));
        return new Goal.Build(tier == 1 ? "blood altar" : "tier " + tier + " blood altar", out);
    }

    /**
     * A 5x5 hut centred on the site the body picks: a floor layer (ground already standing
     * counts, holes and dips are filled so the site is level), walls two high, a flat roof, a
     * one-wide doorway in the south wall, a chest in the north-west corner and a bed in the
     * north-east corner (foot cell; the head extends south), both crafted and placed as part
     * of the build so the shelter is storage and a respawn point from the moment it stands.
     * Any solid block already standing in a non-exact cell counts, so building against a cliff
     * or digging the room underground just fills the gaps. 80 shelter blocks + chest + bed.
     */
    public static Goal.Build shelter() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++)
            out.add(new Goal.Placement(x, -1, z, SHELTER_BLOCK));
        for (int y = 0; y <= 1; y++)
            for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
                if (Math.abs(x) != 2 && Math.abs(z) != 2) continue; // interior
                if (x == 0 && z == 2) continue; // doorway
                out.add(new Goal.Placement(x, y, z, SHELTER_BLOCK));
            }
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++)
            out.add(new Goal.Placement(x, 2, z, SHELTER_BLOCK));
        out.add(new Goal.Placement(-1, 0, -1, "minecraft:chest", true, "", true));
        out.add(new Goal.Placement(1, 0, -1, BED, true, "", true));
        return new Goal.Build("shelter", out);
    }

    /**
     * A nether portal frame in the east-west plane through the companion: the minimal 10-block
     * frame (corners omitted, as players build it to save obsidian), interior two wide and three
     * tall, bottom row sunk into the ground it stands on. Every cell must be obsidian exactly.
     * Lighting it and travelling through are separate work; this is the frame.
     */
    public static Goal.Build portal() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int y = 0; y <= 2; y++) {
            out.add(new Goal.Placement(-1, y, 0, "minecraft:obsidian", true));
            out.add(new Goal.Placement(2, y, 0, "minecraft:obsidian", true));
        }
        out.add(new Goal.Placement(0, 3, 0, "minecraft:obsidian", true));
        out.add(new Goal.Placement(1, 3, 0, "minecraft:obsidian", true));
        // Bottom row last: the companion starts standing on it and has to step off first.
        out.add(new Goal.Placement(0, -1, 0, "minecraft:obsidian", true));
        out.add(new Goal.Placement(1, -1, 0, "minecraft:obsidian", true));
        return new Goal.Build("portal frame", out);
    }

    /**
     * Press drive geared up one cogwheel step from the source: a small cogwheel in the press's
     * north socket, a large cogwheel diagonally beside it (cogwheels mesh in their own plane),
     * then a shaft north to the source. A water wheel turns at 8 RPM; geared up the press runs
     * at 16 RPM and draws 128 of the wheel's 256 SU, so one wheel is enough and no second
     * source is needed. The water channel sits east of the wheel: a contained source one block
     * above and beside it, flowing down the wheel's east face. Channel and water are dropped
     * when the source resolves to a carried creative motor, which needs neither.
     */
    /**
     * The contained water channel east of a water wheel on a north shaft line (axis=z):
     * cobblestone walls holding a poured source one block above and east of the wheel, so it
     * flows down the wheel's east face, and continuing down to the ground as a pit around the
     * outflow column — uncontained, the outflow floods the machine it powers and washes
     * dropped inputs and outputs away (crushing wheels). Dropped whole when a carried
     * creative motor is the source instead (see Companion.resolveBuild).
     */
    private static List<Goal.Placement> eastChannel(int x, int y, int z) {
        List<Goal.Placement> out = new ArrayList<>(List.of(
                exact(x + 2, y + 1, z, CHANNEL), exact(x + 1, y + 1, z + 1, CHANNEL),
                exact(x + 1, y + 1, z - 1, CHANNEL), exact(x, y + 1, z, CHANNEL),
                exact(x + 2, y, z, CHANNEL), exact(x + 1, y, z + 1, CHANNEL),
                exact(x + 1, y, z - 1, CHANNEL),
                exact(x + 1, y + 1, z, WATER)));
        for (int yy = y - 1; yy >= 0; yy--) {
            out.add(exact(x + 2, yy, z, CHANNEL));
            out.add(exact(x + 1, yy, z + 1, CHANNEL));
            out.add(exact(x + 1, yy, z - 1, CHANNEL));
        }
        return out;
    }

    /** The same channel mirrored to the wheel's west face: flow there turns the wheel the other way. */
    private static List<Goal.Placement> westChannel(int x, int y, int z) {
        List<Goal.Placement> out = new ArrayList<>(List.of(
                exact(x - 2, y + 1, z, CHANNEL), exact(x - 1, y + 1, z + 1, CHANNEL),
                exact(x - 1, y + 1, z - 1, CHANNEL), exact(x, y + 1, z, CHANNEL),
                exact(x - 2, y, z, CHANNEL), exact(x - 1, y, z + 1, CHANNEL),
                exact(x - 1, y, z - 1, CHANNEL),
                exact(x - 1, y + 1, z, WATER)));
        for (int yy = y - 1; yy >= 0; yy--) {
            out.add(exact(x - 2, yy, z, CHANNEL));
            out.add(exact(x - 1, yy, z + 1, CHANNEL));
            out.add(exact(x - 1, yy, z - 1, CHANNEL));
        }
        return out;
    }

    private static List<Goal.Placement> pressDrive(String under) {
        List<Goal.Placement> out = new ArrayList<>(List.of(
                exact(2, 0, 0, under),
                exact(2, 2, 0, "create:mechanical_press"),
                exact(2, 2, -1, "create:cogwheel", "axis=z"),
                exact(3, 3, -1, "create:large_cogwheel", "axis=z"),
                exact(3, 3, -2, "create:shaft", "axis=z"),
                rotationSource(3, 3, -3)));
        out.addAll(eastChannel(3, 3, -3));
        return out;
    }

    /**
     * Millstone driven from below, as its socket demands: a vertical shaft under it into a
     * gearbox (axis=x, so it connects up and north), a shaft north to the rotation source on
     * the usual horizontal line, water channel east of a wheel (dropped for a creative
     * motor). The millstone stands two up so the drive fits under it at ground level; inputs
     * go in its top and flour comes out its side, both in reach from the ground.
     */
    public static Goal.Build createMillstone() {
        List<Goal.Placement> out = new ArrayList<>(List.of(
                exact(2, 0, 0, "create:gearbox", "axis=x"),
                exact(2, 1, 0, "create:shaft", "axis=y"),
                exact(2, 2, 0, "create:millstone"),
                exact(2, 0, -1, "create:shaft", "axis=z"),
                rotationSource(2, 0, -2)));
        out.addAll(eastChannel(2, 0, -2));
        return new Goal.Build("create millstone", out);
    }

    /** Depot with a mechanical press two above it, geared up from its rotation source. */
    public static Goal.Build createPress() {
        return new Goal.Build("create press", pressDrive("create:depot"));
    }

    /**
     * Mechanical saw blade-up (the cutting orientation; sideways it chops blocks), geared up one
     * cogwheel step from the source to its east: small cogwheel in the saw's east socket, large
     * cogwheel diagonally beside it, shaft east to the source. A water wheel's 8 RPM becomes 16
     * at the saw, well inside one wheel's 256 SU. The water channel sits south of the wheel: a
     * contained source one block above and beside it, flowing down the wheel's south face.
     * Channel and water are dropped for a carried creative motor, as on the press.
     */
    public static Goal.Build createSaw() {
        // The saw goes down last: a blade-up saw damages whatever stands on it, and placing the
        // drive cells east of a standing saw walks the companion straight over the blade.
        return new Goal.Build("create saw", List.of(
                exact(3, 0, 0, "create:cogwheel", "axis=x"),
                exact(3, 1, 1, "create:large_cogwheel", "axis=x"),
                exact(4, 1, 1, "create:shaft", "axis=x"),
                exact(5, 1, 1, ROTATION_SOURCE, "facing=west,axis=x"),
                exact(5, 2, 3, CHANNEL), exact(5, 2, 1, CHANNEL), exact(4, 2, 2, CHANNEL),
                exact(6, 2, 2, CHANNEL),
                exact(5, 1, 3, CHANNEL), exact(4, 1, 2, CHANNEL), exact(6, 1, 2, CHANNEL),
                exact(5, 2, 2, WATER),
                exact(2, 0, 0, "create:mechanical_saw", "facing=up,axis_along_first=true,flipped=false")));
    }

    /**
     * Basin on a blaze burner (or a cobblestone base when no burner is carried) with a mechanical
     * mixer two above it. The mixer has no shaft socket: its head meshes like a cogwheel, so a
     * cogwheel beside it drives it. A mixer will not turn below 32 RPM, and a water wheel gives
     * 8, so the drive gears up twice: a large cogwheel diagonally beside the drive cogwheel
     * (same height: cogwheels mesh in their own plane), its axle dropping to a small cogwheel
     * meshed by a second large one at basin height, whose socket sits on a gearbox turning the
     * line north to the source — low enough that a water wheel there gets the same contained
     * east channel as the press (dropped for a carried creative motor), and every cell stays
     * in reach from the ground. At 32 RPM the mixer draws 128 of the wheel's 256 SU. The basin
     * stands one block up so the burner under
     * it is exposed to be fed: charcoal heats it for heated recipes (80 s a piece, the furnace
     * burn time), and only a blaze cake superheats it (160 s, then 250 s of normal heat) — no
     * amount of charcoal reaches superheated, so a superheated recipe (cobblestone to lava)
     * wants the refuel order to have fed a cake first.
     */
    public static Goal.Build createMixer() {
        List<Goal.Placement> out = new ArrayList<>(List.of(
                // blaze=smouldering is the filled burner a carried blaze_burner item places as;
                // the block's default state is the empty burner, which no fuel will light.
                // (The cobblestone base has no blaze property, so the state is ignored there.)
                exact(2, 0, 0, BLAZE_BURNER_OR_BASE, "blaze=smouldering"),
                exact(2, 1, 0, "create:basin"),
                exact(2, 3, 0, "create:mechanical_mixer"),
                exact(2, 3, -1, "create:cogwheel", "axis=y"),
                exact(1, 3, -2, "create:large_cogwheel", "axis=y"),
                exact(1, 2, -2, "create:cogwheel", "axis=y"),
                exact(2, 2, -3, "create:large_cogwheel", "axis=y"),
                exact(2, 1, -3, "create:gearbox", "axis=x"),
                exact(2, 1, -4, "create:shaft", "axis=z"),
                rotationSource(2, 1, -5)));
        out.addAll(eastChannel(2, 1, -5));
        return new Goal.Build("create mixer", out);
    }

    /**
     * Basin on a blaze burner (or cobblestone base) with a mechanical press two above it:
     * the compacting setup, raised one block over the press layout so a heated compacting
     * recipe has somewhere for its burner to stand, as the mixer does.
     */
    public static Goal.Build createCompactor() {
        List<Goal.Placement> out = new ArrayList<>(List.of(
                exact(2, 0, 0, BLAZE_BURNER_OR_BASE, "blaze=smouldering"),
                exact(2, 1, 0, "create:basin"),
                exact(2, 3, 0, "create:mechanical_press"),
                exact(2, 3, -1, "create:cogwheel", "axis=z"),
                exact(3, 4, -1, "create:large_cogwheel", "axis=z"),
                exact(3, 4, -2, "create:shaft", "axis=z"),
                rotationSource(3, 4, -3)));
        out.addAll(eastChannel(3, 4, -3));
        return new Goal.Build("create compactor", out);
    }

    /**
     * Two crushing wheels with one block between them. A gearbox branch behind them, driven
     * from above, feeds the right wheel through gearboxes and the left wheel through a pair of
     * cogwheels: that one extra mesh reverses the left wheel against the right, so the pair
     * counter-rotates and pulls items dropped into the gap down through it. (Feeding both
     * wheels the same way — a cogwheel chain, or a symmetric gearbox branch — leaves them
     * turning the same way and the controller between them invalid. Every gearbox here has a
     * socket on the face it is fed through: a gearbox only connects on faces off its axis.)
     * The branch row is fed from above through a cogwheel stage — a large cogwheel under the
     * top gearbox meshing a small one on the right gearbox — because at a water wheel's raw
     * 8 RPM the pair is valid but never pulls an item through; geared up to 16 RPM it crushes
     * in seconds, drawing exactly the wheel's 256 SU (two wheels at 8 SU per RPM). The source
     * itself sits on a horizontal north shaft line through the top gearbox: a creative motor
     * can face down, a water wheel cannot, so the horizontal line is what lets a wheel drive
     * the pair at all. Its channel is on the wheel's west face, not the east one the other
     * layouts use: the pair is direction-sensitive (valid and counter-rotating either way,
     * but only one way pulls items down through the gap), and east-face flow turns the source
     * against the direction a creative motor on the same line gives. Dropped for a motor.
     */
    public static Goal.Build createCrusher() {
        List<Goal.Placement> out = new ArrayList<>(List.of(
                exact(2, 0, 0, "create:crushing_wheel", "axis=z"),
                exact(4, 0, 0, "create:crushing_wheel", "axis=z"),
                exact(2, 0, -1, "create:shaft", "axis=z"),
                exact(2, 0, -2, "create:cogwheel", "axis=z"),
                exact(2, 1, -2, "create:cogwheel", "axis=z"),
                exact(2, 1, -3, "create:shaft", "axis=z"),
                exact(2, 1, -4, "create:gearbox", "axis=y"),
                exact(3, 1, -4, "create:gearbox", "axis=z"),
                exact(3, 2, -5, "create:large_cogwheel", "axis=y"),
                exact(3, 3, -5, "create:gearbox", "axis=x"),
                exact(3, 3, -6, "create:shaft", "axis=z"),
                rotationSource(3, 3, -7),
                exact(4, 2, -4, "create:cogwheel", "axis=y"),
                exact(4, 1, -4, "create:gearbox", "axis=z"),
                exact(4, 0, -4, "create:gearbox", "axis=x"),
                exact(4, 0, -3, "create:shaft", "axis=z"),
                exact(4, 0, -2, "create:shaft", "axis=z"),
                exact(4, 0, -1, "create:shaft", "axis=z")));
        out.addAll(westChannel(3, 3, -7));
        return new Goal.Build("create crushing wheels", out);
    }

    /**
     * Inscriber with power beside it; presses go in its top/bottom slots per recipe, as before.
     * A vibration chamber there is a real supply, not a trickle: it makes 5 AE per fuel burn
     * tick (one charcoal is 1,600 burn ticks, so 8,000 AE) and ramps to 40 AE/t under load,
     * against 1,000 AE for an inscriber run and 1,600 AE for a charger run. It only needs the
     * refuel order to feed it charcoal.
     */
    public static Goal.Build ae2Inscriber() {
        return new Goal.Build("ae2 inscriber", List.of(
                exact(2, 0, 0, "ae2:inscriber"),
                exact(3, 0, 0, AE2_POWER)));
    }

    /** Charger with power beside it. */
    public static Goal.Build ae2Charger() {
        return new Goal.Build("ae2 charger", List.of(
                exact(2, 0, 0, "ae2:charger"),
                exact(3, 0, 0, AE2_POWER)));
    }

    /**
     * The smallest usable ME network: an interface (where the companion puts things in and takes
     * them out), a drive beside it and power behind the interface. No controller — an ad-hoc
     * network carries these two. A 1k storage cell is gathered with the build (a cell already
     * carried is used instead) and fitted into the drive, so the network stores from the start.
     */
    public static Goal.Build ae2Network() {
        return new Goal.Build("me network", List.of(
                exact(2, 0, 0, "ae2:interface"),
                exact(3, 0, 0, "ae2:drive"),
                exact(2, 0, -1, AE2_POWER)));
    }

    /**
     * A controller ME network with room to grow: the controller with an interface west, a
     * pattern provider north (molecular assembler over it) and 1k crafting storage east, power
     * north of the interface, and one fluix glass cable over the controller with the drive on
     * top of the cable. The drive touches nothing but the cable, so storage only works if the
     * cable part really connects it to the controller's channels — an ad-hoc network cannot
     * carry this many devices. The cable is a part, not a block: the body clicks it onto the
     * controller's top face like a player (shift-click: a plain click is swallowed by the
     * controller's own use, arena-proven). A 1k storage cell is
     * gathered and fitted into the drive as on the small network, and encoded patterns carried
     * at build time are fitted into the provider with their encoding intact. A blank pattern is
     * encoded on the encode order (see {@link #ae2LargeNetwork()}), not by hand in a terminal.
     */
    public static Goal.Build ae2ControllerNetwork() {
        return new Goal.Build("me controller network", List.of(
                exact(3, 0, 0, "ae2:controller"),
                exact(3, 1, 0, "ae2:fluix_glass_cable"),
                exact(3, 2, 0, "ae2:drive"),
                exact(2, 0, 0, "ae2:interface"),
                exact(3, 0, -1, "ae2:pattern_provider"),
                exact(3, 1, -1, "ae2:molecular_assembler"),
                exact(4, 0, 0, "ae2:1k_crafting_storage"),
                exact(2, 0, -1, AE2_POWER)));
    }

    /**
     * A larger controller ME network on a dense-cable spine: two fluix smart dense cables over
     * the controller (32 channels, where a glass cable carries 8 and an ad-hoc network 8 in
     * total), a drive on top of the spine and a second drive east of it, two interfaces, two
     * pattern providers each with a molecular assembler, 1k and 4k crafting storage, and an ME
     * terminal and a pattern encoding terminal fitted as parts on glass-cable branches south
     * of the spine for the player (parts cannot attach to a dense cable; full-block devices
     * branch off it directly). Every device beyond the controller's own faces reaches the controller only
     * through a cable cell, so the network working at all proves the cable run connects: each
     * cable is shift-clicked onto the AE2 block or cable bus below it, and each terminal part
     * onto its cable bus's south face, as a player places parts. A 1k storage cell per drive is
     * gathered and fitted (carried cells first, contents intact) and encoded patterns carried
     * at build time are fitted into the providers. Blank patterns are encoded by the encode
     * order: the companion writes the item's crafting recipe (or, where no crafting recipe
     * makes it, the machine recipe the planner knows, as a processing pattern) onto a blank
     * pattern through AE2's pattern API — the same encoding the terminal GUI writes — and fits
     * it into a provider standing nearby, so autocrafting needs no terminal work from anybody.
     * P2P tunnels and spatial IO are not built: linking tunnels is memory-card work and a
     * spatial frame swaps a volume of the world, so both must already stand.
     */
    public static Goal.Build ae2LargeNetwork() {
        return new Goal.Build("large me network", List.of(
                exact(3, 0, 0, "ae2:controller"),
                exact(3, 1, 0, "ae2:fluix_smart_dense_cable"),
                exact(3, 2, 0, "ae2:fluix_smart_dense_cable"),
                exact(3, 1, 1, "ae2:fluix_glass_cable"),
                exact(3, 2, 1, "ae2:fluix_glass_cable"),
                exact(3, 1, 1, "ae2:terminal", "facing=south"),
                exact(3, 2, 1, "ae2:pattern_encoding_terminal", "facing=south"),
                exact(2, 0, 0, "ae2:interface"),
                exact(3, 0, -1, "ae2:pattern_provider"),
                exact(3, 1, -1, "ae2:molecular_assembler"),
                exact(4, 0, 0, "ae2:1k_crafting_storage"),
                exact(2, 0, -1, AE2_POWER),
                exact(3, 3, 0, "ae2:drive"),
                exact(4, 2, 0, "ae2:drive"),
                exact(2, 2, 0, "ae2:interface"),
                exact(3, 2, -1, "ae2:pattern_provider"),
                exact(3, 3, -1, "ae2:molecular_assembler"),
                exact(4, 1, 0, "ae2:4k_crafting_storage")));
    }

    /**
     * Mekanism layouts are declared, not hand-routed: each machine lists the connections it
     * needs, links join one machine's connection to another's, and
     * {@link dev.playertwo.core.machine.MachineConnections} assigns every need the side its
     * kind owns (power south, liquid up, gas in west / second gas in east / gas out north,
     * slurry in west and out east), routes the cable, pipe and tube runs between the cells
     * beside the machines, and reports the side configuration the body applies as the build
     * completes. No machine's facing is tuned to its default output face, and no tube run is
     * listed cell by cell: the earlier layouts did both, and every chain needed its own
     * facing and bridge cells worked out from scenario dumps. The adapter pack declares the
     * same connections per recipe type (adapters/mekanism.json "connections").
     */
    private static final Map<String, MachineConnections.Layout> MEKANISM_LAYOUTS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static MachineConnections.Need need(
            String id, MachineConnections.Kind kind) {
        return new MachineConnections.Need(id, kind);
    }

    private static MachineConnections.Need inactive(
            String id, MachineConnections.Kind kind) {
        return MachineConnections.Need.inactive(id, kind);
    }

    private static MachineConnections.Machine machine(
            String id, String block, int x, int z,
            MachineConnections.Need... needs) {
        return new MachineConnections.Machine(
                id, block, new MachineConnections.Cell(x, 0, z), List.of(needs));
    }

    private static MachineConnections.Machine machine(
            String id, String block, int x, int z, List<String> disable,
            MachineConnections.Need... needs) {
        return new MachineConnections.Machine(
                id, block, new MachineConnections.Cell(x, 0, z), List.of(needs), disable);
    }

    private static MachineConnections.Link link(
            String from, String fromNeed, String to, String toNeed) {
        return new MachineConnections.Link(from, fromNeed, to, toNeed);
    }

    /** A link naming what its conduit carries, so a standing pipeline of the same thing can
     *  be joined instead of duplicated when the group is placed beside an existing plant. */
    private static MachineConnections.Link link(
            String network, String from, String fromNeed, String to, String toNeed) {
        return new MachineConnections.Link(from, fromNeed, to, toNeed, network);
    }

    /** One machine of a grouped chain: needs declared, position chosen by placement. */
    private static MachineGroupLayout.Spec spec(String id, String block,
            MachineConnections.Need... needs) {
        return new MachineGroupLayout.Spec(id, block, List.of(needs));
    }

    private static MachineGroupLayout.Spec spec(String id, String block, List<String> disable,
            MachineConnections.Need... needs) {
        return new MachineGroupLayout.Spec(id, block, List.of(needs), disable, null, null);
    }

    private static MachineGroupLayout.Spec at(MachineGroupLayout.Spec spec, int x, int z) {
        return spec.startingAt(new MachineConnections.Cell(x, 0, z));
    }

    private static MachineConnections.Need[] needsOf(String block) {
        return mekanismNeeds(block).toArray(MachineConnections.Need[]::new);
    }

    /**
     * Place a grouped chain: the primary machine pinned where the build anchor expects it,
     * the rest of the group arranged for short conduit runs, shared pipelines, clear access
     * and room to expand (see {@link MachineGroupLayout}). With nothing standing around it
     * this is the greenfield layout; the same declaration beside existing pipelines reuses
     * them. Declaration order is preserved in the layout, so the first separator standing
     * is still the one the build pours its bucket into.
     */
    private static MachineConnections.Layout grouped(
            List<MachineGroupLayout.Spec> specs, List<MachineConnections.Link> links, int sources) {
        List<MachineGroupLayout.SourceSpec> sourceSpecs = new ArrayList<>();
        for (int i = 0; i < sources; i++)
            sourceSpecs.add(new MachineGroupLayout.SourceSpec(MEKANISM_GAS_POWER, "facing=north"));
        List<MachineGroupLayout.Spec> pinned = new ArrayList<>(specs);
        pinned.set(0, specs.get(0).pinnedAt(new MachineConnections.Cell(2, 0, 0)));
        return MachineGroupLayout.place(pinned, links, sourceSpecs).layout();
    }

    private static MachineConnections.Source source(int x, int z, String item) {
        return new MachineConnections.Source(
                new MachineConnections.Cell(x, 0, z), item, "facing=north");
    }

    /**
     * The connections a Mekanism machine needs, by block: the same declaration the adapter
     * pack makes per recipe type, plus the supply machines only the chains use. Item inputs
     * and outputs are hand-fed by the companion and take no side.
     */
    public static List<MachineConnections.Need> mekanismNeeds(String block) {
        return switch (block) {
            case "mekanism:purification_chamber", "mekanism:chemical_injection_chamber" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("gas_in", MachineConnections.Kind.GAS_IN));
            case "mekanism:chemical_dissolution_chamber" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("gas_in", MachineConnections.Kind.GAS_IN),
                    need("slurry_out", MachineConnections.Kind.SLURRY_OUT));
            case "mekanism:chemical_washer" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("fluid_in", MachineConnections.Kind.FLUID_IN),
                    need("slurry_in", MachineConnections.Kind.SLURRY_IN),
                    need("slurry_out", MachineConnections.Kind.SLURRY_OUT));
            case "mekanism:chemical_crystallizer" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("slurry_in", MachineConnections.Kind.SLURRY_IN));
            case "mekanism:chemical_oxidizer" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("gas_out", MachineConnections.Kind.GAS_OUT));
            case "mekanism:chemical_infuser" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("gas_in_1", MachineConnections.Kind.GAS_IN_1),
                    need("gas_in_2", MachineConnections.Kind.GAS_IN_2),
                    need("gas_out", MachineConnections.Kind.GAS_OUT));
            case "mekanism:electrolytic_separator" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("fluid_in", MachineConnections.Kind.FLUID_IN),
                    need("gas_out_1", MachineConnections.Kind.GAS_OUT_1),
                    need("gas_out_2", MachineConnections.Kind.GAS_OUT_2));
            case "mekanism:rotary_condensentrator" -> List.of(
                    need("power", MachineConnections.Kind.POWER),
                    need("fluid_in", MachineConnections.Kind.FLUID_IN),
                    need("gas_out", MachineConnections.Kind.GAS_OUT));
            case "mekanism:basic_chemical_tank" -> List.of(
                    need("gas_in", MachineConnections.Kind.GAS_IN));
            default -> List.of(need("power", MachineConnections.Kind.POWER));
        };
    }

    /** Transmissions a machine carries that no layout uses, configured NONE on every side. */
    private static List<String> mekanismDisable(String block) {
        return switch (block) {
            case "mekanism:chemical_dissolution_chamber" -> List.of("infusion", "pigment");
            case "mekanism:chemical_crystallizer" -> List.of("gas", "infusion", "pigment");
            case "mekanism:basic_chemical_tank" -> List.of("infusion", "pigment", "slurry");
            default -> List.of();
        };
    }

    private static Goal.Build mekanismBuild(String name,
            java.util.function.Supplier<MachineConnections.Layout> declare) {
        return new Goal.Build(name, MEKANISM_LAYOUTS.computeIfAbsent(name, n -> declare.get()).placements());
    }

    /**
     * The side configurations a build's machines need applied as it completes: the assigned
     * sides for a Mekanism layout, empty for every other build. The body sets each machine's
     * own configuration to these, so the routed conduits connect on the assigned sides
     * whatever the machine's default configuration or facing would have done.
     */
    public static List<MachineConnections.SideConfig> sideConfigs(Goal.Build build) {
        var layout = MEKANISM_LAYOUTS.get(build.name());
        if (layout == null) {
            // The layout may not have been generated through mekanismBuild in this process
            // (a build restored from a save): regenerate it from its name where it is one.
            for (String machine : MEKANISM_MACHINES)
                if (build.name().equals("mekanism " + machine.replace('_', ' '))) {
                    mekanismMachine(machine);
                    layout = MEKANISM_LAYOUTS.get(build.name());
                    break;
                }
        }
        return layout == null ? List.of() : layout.sideConfigs();
    }

    /** The conduit links behind a Mekanism build, for tests. */
    public static List<MachineConnections.Link> mekanismLinks(Goal.Build build) {
        sideConfigs(build);
        var layout = MEKANISM_LAYOUTS.get(build.name());
        return layout == null ? List.of() : layout.links();
    }

    /** The routed conduit networks behind a Mekanism build, for tests: one network per chemical. */
    public static List<MachineConnections.Network> mekanismNetworks(Goal.Build build) {
        sideConfigs(build);
        var layout = MEKANISM_LAYOUTS.get(build.name());
        return layout == null ? List.of() : layout.conduitNetworks();
    }

    /** The side assignments behind a Mekanism build, for tests and debug lines. */
    public static List<MachineConnections.Assignment> mekanismAssignments(Goal.Build build) {
        sideConfigs(build);
        var layout = MEKANISM_LAYOUTS.get(build.name());
        return layout == null ? List.of() : layout.assignments();
    }

    /**
     * One Mekanism machine with its declared connections configured and a cable on its power
     * side (south), the source behind the cable facing north so a heat generator's output
     * face points into the cable.
     *
     * <p>One heat generator is enough for one machine, and neither a second generator nor an
     * energy-cube buffer is needed: burning fuel it settles at about 112 J/t against a basic
     * machine's 50 J/t draw, and its own 160 kJ buffer plus the machine's 20 kJ already buffer
     * the gaps. What starved the earlier arena trial was total fuel, not rate: a charcoal
     * becomes 80 mB of lava and yields only about 900 J, so one 10 kJ enrichment or infusing
     * run needs about a dozen charcoal — the four coal the trial fed it ran out a third of the
     * way through and the machine stalled part-way. Fed a full refuel load (16 charcoal) it
     * finishes with room to spare.
     */
    public static Optional<Goal.Build> mekanismMachine(String machine) {
        if (!MEKANISM_MACHINES.contains(machine)) return Optional.empty();
        if (machine.equals("purification_chamber")) return Optional.of(mekanismPurification());
        if (machine.equals("chemical_injection_chamber")) return Optional.of(mekanismInjection());
        if (machine.equals("chemical_dissolution_chamber")) return Optional.of(mekanismSlurry());
        String block = "mekanism:" + machine;
        // A chemical tank is storage, not a machine: no cable or power, just the tank with
        // its gas input configured on its west side.
        boolean tank = machine.equals("basic_chemical_tank");
        return Optional.of(mekanismBuild("mekanism " + machine.replace('_', ' '), () ->
                MachineConnections.generate(
                        List.of(machine("machine", block, 2, 0, mekanismDisable(block),
                                mekanismNeeds(block).toArray(
                                        MachineConnections.Need[]::new))),
                        List.of(),
                        tank ? List.of() : List.of(source(2, 2, MEKANISM_POWER)))));
    }

    /**
     * A purification chamber with its oxygen supply built in, the first Mekanism gas chain:
     * an electrolytic separator east of it whose second gas output (oxygen, east side) tubes
     * to the chamber's gas input (west side), its first gas output (hydrogen, west side)
     * tubing east into a basic chemical tank — without somewhere to go the hydrogen fills
     * the separator's own tank and stops it after a couple of buckets of water, however much
     * water is poured in. A water bucket is gathered with the build and poured into the
     * separator as it completes (the empty bucket comes back), worth about 500 mB of oxygen
     * against the roughly 200 mB a run spends; while a purification run waits, carried water
     * buckets top the separator up, so a long batch runs on refills instead of stalling dry.
     * Power is a carried creative cell/cube only (see {@link #MEKANISM_GAS_POWER}): no
     * charcoal generator the companion builds runs this pair.
     */
    public static Goal.Build mekanismPurification() {
        return mekanismBuild("mekanism purification chamber", () -> grouped(
                List.of(
                        spec("chamber", "mekanism:purification_chamber",
                                needsOf("mekanism:purification_chamber")),
                        spec("separator", "mekanism:electrolytic_separator",
                                needsOf("mekanism:electrolytic_separator")),
                        spec("tank", "mekanism:basic_chemical_tank",
                                mekanismDisable("mekanism:basic_chemical_tank"),
                                needsOf("mekanism:basic_chemical_tank"))),
                List.of(link("oxygen", "separator", "gas_out_2", "chamber", "gas_in"),
                        link("hydrogen", "separator", "gas_out_1", "tank", "gas_in")),
                1));
    }

    /**
     * A chemical injection chamber with its hydrogen chloride supply built in: the whole
     * chain south of the chamber. Salt in two chemical oxidizers becomes gaseous brine, a
     * rotary condensentrator condenses it to liquid brine piped over into a separator, which
     * splits it into chlorine (second gas output) and sodium (first gas output, configured
     * NONE: it fills its tank harmlessly at this scale and must not eject into a tube). A
     * second separator splits the poured water: hydrogen (first gas output) to the chemical
     * infuser's second gas input, oxygen (second gas output, NONE) left in its tank, and
     * chlorine to the infuser's first gas input — which input each gas takes is the recipe's,
     * which side it arrives on is the model's. The infuser's gas output tubes north to the
     * chamber's gas input. A run spends about 200 mB of hydrogen chloride; at 15 mB of brine
     * a salt and 10 brine a chlorine that is 134 salt, which the recipe gathers (140, with
     * margin) and the body feeds to the oxidizers while the chamber waits. Two oxidizers
     * because one oxidizes a salt in about five seconds, so a run's salt through one machine
     * is twelve minutes of brine making before the chamber can finish. Salt itself is the
     * player's to supply (an evaporation plant is not modelled); power is a carried creative
     * cell/cube only, as no charcoal generator runs six machines, with a source on each row's
     * cable (one source left the supply row's machines unpowered in scenario dumps).
     */
    public static Goal.Build mekanismInjection() {
        return mekanismBuild("mekanism chemical injection chamber", () -> grouped(
                List.of(
                        at(spec("chamber", "mekanism:chemical_injection_chamber",
                                need("power", MachineConnections.Kind.POWER),
                                need("gas_in", MachineConnections.Kind.GAS_IN)), 2, 0),
                        at(spec("infuser", "mekanism:chemical_infuser",
                                needsOf("mekanism:chemical_infuser")), 2, 3),
                        // The water separator is declared before the brine separator: the
                        // build pours its one gathered bucket into the first separator
                        // standing, and the brine separator must start dry.
                        at(spec("water_separator", "mekanism:electrolytic_separator",
                                need("power", MachineConnections.Kind.POWER),
                                need("fluid_in", MachineConnections.Kind.FLUID_IN),
                                need("gas_out_1", MachineConnections.Kind.GAS_OUT_1),
                                inactive("gas_out_2", MachineConnections.Kind.GAS_OUT_2)), -1, 3),
                        at(spec("brine_separator", "mekanism:electrolytic_separator",
                                need("power", MachineConnections.Kind.POWER),
                                need("fluid_in", MachineConnections.Kind.FLUID_IN),
                                inactive("gas_out_1", MachineConnections.Kind.GAS_OUT_1),
                                need("gas_out_2", MachineConnections.Kind.GAS_OUT_2)), 5, 6),
                        at(spec("condensentrator", "mekanism:rotary_condensentrator",
                                need("power", MachineConnections.Kind.POWER),
                                need("fluid_out", MachineConnections.Kind.FLUID_OUT),
                                need("gas_in", MachineConnections.Kind.GAS_IN)), 8, 3),
                        at(spec("oxidizer_1", "mekanism:chemical_oxidizer",
                                needsOf("mekanism:chemical_oxidizer")), 11, 3),
                        at(spec("oxidizer_2", "mekanism:chemical_oxidizer",
                                needsOf("mekanism:chemical_oxidizer")), 11, 6)),
                List.of(link("hydrogen_chloride", "infuser", "gas_out", "chamber", "gas_in"),
                        link("hydrogen", "water_separator", "gas_out_1", "infuser", "gas_in_2"),
                        link("chlorine", "brine_separator", "gas_out_2", "infuser", "gas_in_1"),
                        link("brine_gas", "oxidizer_1", "gas_out", "condensentrator", "gas_in"),
                        link("brine_gas", "oxidizer_2", "gas_out", "condensentrator", "gas_in"),
                        link("liquid_brine", "condensentrator", "fluid_out", "brine_separator", "fluid_in")),
                2));
    }

    /**
     * The 5x slurry chain with its sulfuric acid supply built in. East along the chamber
     * row: dissolution chamber, chemical washer and chemical crystallizer, slurry out of each
     * machine's east side into the next one's west side. South of them the acid chain: a
     * sulfur dust in the oxidizer makes sulfur dioxide for the first chemical infuser's first
     * gas input; a separator's oxygen (second gas output; its hydrogen first output is
     * configured NONE) takes its second input, and sulfur trioxide leaves its gas output for
     * the second infuser's first input. Water vapour from a rotary condensentrator (switched
     * to decondentrating as the build completes, a poured water bucket in it) takes that
     * infuser's second input, and sulfuric acid leaves its gas output for the dissolution
     * chamber's gas input. One ore dissolves in 100 mB of acid (one sulfur dust, gathered
     * with the recipe), washes in 5,000 mB of water (five buckets poured into the washer as
     * the build completes, topped up from carried buckets while it waits) and crystallizes
     * into five crystals, which the body takes out of the crystallizer. Power is a carried
     * creative cell/cube only, a source on each row's cable as in the injection layout.
     */
    public static Goal.Build mekanismSlurry() {
        return mekanismBuild("mekanism chemical dissolution chamber", () -> grouped(
                List.of(
                        at(spec("dissolution", "mekanism:chemical_dissolution_chamber",
                                mekanismDisable("mekanism:chemical_dissolution_chamber"),
                                needsOf("mekanism:chemical_dissolution_chamber")), 2, 0),
                        at(spec("washer", "mekanism:chemical_washer",
                                needsOf("mekanism:chemical_washer")), 5, 0),
                        at(spec("crystallizer", "mekanism:chemical_crystallizer",
                                mekanismDisable("mekanism:chemical_crystallizer"),
                                needsOf("mekanism:chemical_crystallizer")), 8, 0),
                        at(spec("acid_infuser", "mekanism:chemical_infuser",
                                needsOf("mekanism:chemical_infuser")), 2, 4),
                        at(spec("trioxide_infuser", "mekanism:chemical_infuser",
                                needsOf("mekanism:chemical_infuser")), 6, 4),
                        at(spec("condensentrator", "mekanism:rotary_condensentrator",
                                needsOf("mekanism:rotary_condensentrator")), -2, 4),
                        at(spec("oxidizer", "mekanism:chemical_oxidizer",
                                needsOf("mekanism:chemical_oxidizer")), 11, 4),
                        at(spec("separator", "mekanism:electrolytic_separator",
                                need("power", MachineConnections.Kind.POWER),
                                need("fluid_in", MachineConnections.Kind.FLUID_IN),
                                inactive("gas_out_1", MachineConnections.Kind.GAS_OUT_1),
                                need("gas_out_2", MachineConnections.Kind.GAS_OUT_2)), 6, 8)),
                List.of(link("dirty_slurry", "dissolution", "slurry_out", "washer", "slurry_in"),
                        link("clean_slurry", "washer", "slurry_out", "crystallizer", "slurry_in"),
                        link("sulfuric_acid", "acid_infuser", "gas_out", "dissolution", "gas_in"),
                        link("sulfur_trioxide", "trioxide_infuser", "gas_out", "acid_infuser", "gas_in_1"),
                        link("water_vapour", "condensentrator", "gas_out", "acid_infuser", "gas_in_2"),
                        link("sulfur_dioxide", "oxidizer", "gas_out", "trioxide_infuser", "gas_in_1"),
                        link("oxygen", "separator", "gas_out_2", "trioxide_infuser", "gas_in_2")),
                2));
    }

    /**
     * The smallest working Tinkers' Construct smeltery, four blocks north of where the order
     * starts so its basin faces the companion: a 1x1 interior over a seared-brick floor, the
     * controller on the north wall, a fuel tank west, and drains east (faucet over a casting
     * table) and south (faucet over a casting basin). Corners are omitted, as the mod allows.
     * Every cell is exact and the drains, faucets and controller face out of the interior.
     * It still needs lava in the tank and a cast on the table before it makes anything; the
     * melt/cast work already knows how to fetch both. 9 blocks.
     */
    public static Goal.Build smeltery() { return declaredBuild("tconstruct:smeltery_controller"); }

    /**
     * The same smallest layout in scorched blocks with a foundry controller, except a foundry
     * must include its corners and edges where a smeltery may omit them, so the floor is a full
     * 3x3 of scorched bricks and four scorched-brick corners join the walls. A foundry melts
     * like a smeltery (ore byproducts aside, and it does not alloy) and its scorched table/basin
     * run the same casting recipes, so the melt/cast work treats the two alike. 21 blocks.
     */
    public static Goal.Build foundry() { return smelteryLike("foundry", "scorched", "foundry_controller", true); }

    /**
     * A seared melter on its heater, north of the companion: the heater at ground level with
     * charcoal fitted as the build completes (see {@link #FUELLED_GENERATORS}), the melter on
     * top of it, a faucet east over a casting table and one south over a casting basin. Solid
     * fuel burns at 800 degrees: enough for copper (500) and iron (800), so this casts the
     * first smeltery controller (360 mB molten copper over seared bricks in the basin) before
     * any smeltery exists. It holds one fluid and does not alloy. 6 blocks.
     */
    public static Goal.Build melter() {
        return new Goal.Build("seared melter", List.of(
                exact(0, 0, -4, "tconstruct:seared_heater"),
                exact(1, 0, -4, "tconstruct:seared_table"),
                exact(0, 0, -3, "tconstruct:seared_basin"),
                exact(0, 1, -4, "tconstruct:seared_melter"),
                exact(1, 1, -4, "tconstruct:seared_faucet", "facing=east"),
                exact(0, 1, -3, "tconstruct:seared_faucet", "facing=south")));
    }

    /**
     * A scorched alloyer on a fuel tank of lava, north of the companion: the tank at ground
     * level (a lava bucket is gathered with the build and poured in as it completes, see
     * {@link #extras}), the alloyer on top, ingredient tanks west and north of it, a faucet
     * east over a scorched basin and one south over a scorched table. It combines the fluids
     * in its side tanks at lava heat (1000 degrees): water and lava make molten obsidian,
     * which casts the first foundry controller over scorched bricks in the basin. 8 blocks.
     */
    public static Goal.Build alloyer() {
        return new Goal.Build("scorched alloyer", List.of(
                exact(0, 0, -4, "tconstruct:scorched_fuel_tank"),
                exact(1, 0, -4, "tconstruct:scorched_basin"),
                exact(0, 0, -3, "tconstruct:scorched_table"),
                exact(0, 1, -4, "tconstruct:scorched_alloyer"),
                exact(-1, 1, -4, "tconstruct:scorched_fuel_tank"),
                exact(0, 1, -5, "tconstruct:scorched_fuel_tank"),
                exact(1, 1, -4, "tconstruct:scorched_faucet", "facing=east"),
                exact(0, 1, -3, "tconstruct:scorched_faucet", "facing=south")));
    }

    private static Goal.Build smelteryLike(String name, String prefix, String controller, boolean corners) {
        List<Goal.Placement> out = new ArrayList<>();
        // Floor and the two casting stations first, then the walls, then the faucets on them.
        out.add(new Goal.Placement(0, 0, -4, "tconstruct:" + prefix + "_bricks", true));
        out.add(new Goal.Placement(2, 0, -4, "tconstruct:" + prefix + "_table", true));
        out.add(new Goal.Placement(0, 0, -2, "tconstruct:" + prefix + "_basin", true));
        out.add(new Goal.Placement(0, 1, -5, "tconstruct:" + controller, "north"));
        out.add(new Goal.Placement(-1, 1, -4, "tconstruct:" + prefix + "_fuel_tank", true));
        out.add(new Goal.Placement(1, 1, -4, "tconstruct:" + prefix + "_drain", "east"));
        out.add(new Goal.Placement(0, 1, -3, "tconstruct:" + prefix + "_drain", "south"));
        out.add(new Goal.Placement(2, 1, -4, "tconstruct:" + prefix + "_faucet", "east"));
        out.add(new Goal.Placement(0, 1, -2, "tconstruct:" + prefix + "_faucet", "south"));
        if (corners) {
            for (int cx : new int[]{-1, 1}) for (int cz : new int[]{-5, -3})
                out.add(new Goal.Placement(cx, 1, cz, "tconstruct:" + prefix + "_bricks", true));
            for (int fx = -1; fx <= 1; fx++) for (int fz = -5; fz <= -3; fz++)
                if (fx != 0 || fz != -4) out.add(new Goal.Placement(fx, 0, fz, "tconstruct:" + prefix + "_bricks", true));
        }
        return new Goal.Build(name, out);
    }

    /** A solid 3x3x3 cube of one brick, front face two blocks north of the companion. */
    private static List<Goal.Placement> cube(String brick) {
        List<Goal.Placement> out = new ArrayList<>();
        for (int y = 0; y <= 2; y++)
            for (int z = -4; z <= -2; z++)
                for (int x = -1; x <= 1; x++)
                    out.add(new Goal.Placement(x, y, z, brick, true));
        return out;
    }

    /**
     * An Immersive Engineering coke oven: 27 coke bricks in a cube, hammered on the centre of
     * the front (south) face to form it. Turns coal into coal coke and creosote.
     */
    public static Goal.Build cokeOven() { return declaredBuild("immersiveengineering:coke_oven"); }

    /**
     * An Immersive Engineering crude blast furnace: 27 blast bricks in a cube, hammered on the
     * centre of the front (south) face to form it. Iron plus coal coke makes steel (and slag).
     * The improved furnace is its own layout below.
     */
    public static Goal.Build blastFurnace() {
        return new Goal.Build("blast furnace", cube("immersiveengineering:blastbrick"),
                new Goal.Finish("immersiveengineering:hammer", 0, 1, -2, "south", "immersiveengineering:blast_furnace"));
    }

    /**
     * An Immersive Engineering improved blast furnace: the crude cube in reinforced blast
     * bricks with a hopper on top of the centre block (inputs are fed through the top; steel
     * leaves at the front, slag at the back), hammered on the centre of the front face's
     * middle layer. The adapter pack aliases the formed block
     * ({@code immersiveengineering:advanced_blast_furnace}) to the crude station, so a steel
     * order uses it standing; a plan still builds the crude furnace, which needs no steel of
     * its own. Preheaters are not fitted: unpowered they do nothing, and an LV supply to run
     * them is not part of this layout.
     */
    public static Goal.Build improvedBlastFurnace() {
        List<Goal.Placement> out = cube("immersiveengineering:blastbrick_reinforced");
        out.add(exact(0, 3, -3, "minecraft:hopper"));
        // Preheaters on both side faces (the only faces they attach to), each with a
        // stirling dynamo on top of it facing down into its power face: a preheater
        // consumes 32 FE/t through its top, a dynamo makes about 40, and the build
        // fuels each dynamo with charcoal (extras). That is the LV supply without an
        // LV wire run: FE straight into the top, as an LV connector there would feed it.
        // Placed after the cube: the hammer forms the furnace, then they attach.
        out.add(exact(2, 1, -3, "immersiveengineering:blastfurnace_preheater", "facing=east"));
        out.add(exact(-2, 1, -3, "immersiveengineering:blastfurnace_preheater", "facing=west"));
        out.add(exact(2, 2, -3, "thermal:dynamo_stirling", "facing=down"));
        out.add(exact(-2, 2, -3, "thermal:dynamo_stirling", "facing=down"));
        return new Goal.Build("improved blast furnace", out,
                new Goal.Finish("immersiveengineering:hammer", 0, 1, -2, "south",
                        "immersiveengineering:advanced_blast_furnace"));
    }

    /**
     * An Immersive Engineering alloy kiln: 8 kiln bricks in a 2x2x2 cube north of the
     * companion, hammered on the top block of the front face. Two metals and a furnace fuel
     * (the adapter pack models the fuel) make an alloy in about ten seconds.
     */
    public static Goal.Build alloyKiln() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int y = 0; y <= 1; y++)
            for (int z = -3; z <= -2; z++)
                for (int x = -1; x <= 0; x++)
                    out.add(exact(x, y, z, "immersiveengineering:alloybrick"));
        return new Goal.Build("alloy kiln", out,
                new Goal.Finish("immersiveengineering:hammer", 0, 1, -2, "south",
                        "immersiveengineering:alloy_smelter"));
    }

    /**
     * Standing FE power plants: a machine with its charcoal generator beside it, built to stay
     * standing (unlike the adapter setups, which pack up after one recipe). The geometry copies
     * each mod's proven adapter setup — generator east of the machine, facing it where the mod
     * only outputs one way — so the machine runs on generated power, and the refuel order tops
     * the generator up with charcoal the companion can make from logs. Building one also
     * gathers and fits the extras in {@link #extras}: charcoal into the generator, and for
     * Ender IO a capacitor into both machine and generator (neither runs without one).
     */
    public static Goal.Build thermalGenerator() {
        return new Goal.Build("thermal generator", List.of(
                exact(2, 0, 0, "thermal:machine_pulverizer"),
                exact(3, 0, 0, "thermal:dynamo_stirling", "facing=west")));
    }

    /** SAG mill with a stirling generator facing it; a basic capacitor goes in each (see extras). */
    public static Goal.Build enderioGenerator() {
        return new Goal.Build("ender io generator", List.of(
                exact(2, 0, 0, "enderio:sag_mill"),
                exact(3, 0, 0, "enderio:stirling_generator", "facing=west")));
    }

    /** Energizing orb, its rod above a cable two east, and the furnator feeding the cable. */
    public static Goal.Build powahGenerator() { return powahGenerator("starter"); }

    /**
     * The same energizing plant at a higher tier: rod, cable and furnator all of that tier,
     * so a blazing/niotic crystal's 120k/300k FE is minutes, not the starter furnator's
     * 20 FE/t hours. The adapter setup picks tiers the same way by recipe energy.
     */
    public static Goal.Build powahGenerator(String tier) {
        if (!List.of("starter", "basic", "hardened", "blazing", "niotic", "spirited", "nitro").contains(tier))
            throw new IllegalArgumentException("powah tier " + tier);
        return new Goal.Build(tier.equals("starter") ? "powah generator" : "powah " + tier + " generator", List.of(
                exact(2, 0, 0, "powah:energizing_orb"),
                exact(4, 0, 0, "powah:energy_cable_" + tier),
                exact(5, 0, 0, "powah:furnator_" + tier),
                exact(4, 1, 0, "powah:energizing_rod_" + tier)));
    }

    /** Grinder with a solid fuel generator beside it. */
    public static Goal.Build techrebornGenerator() {
        return new Goal.Build("techreborn generator", List.of(
                exact(2, 0, 0, "techreborn:grinder"),
                exact(3, 0, 0, "techreborn:solid_fuel_generator")));
    }

    /**
     * Dissolution chamber with three pitiful generators around it. One generator was
     * arena-disproven as chamber power (60 FE stored in 60 s beside, on top of, facing
     * it, and cabled): a pitiful generator makes 30 FE/t and the chamber draws more
     * than that per tick, so a single one can never keep its work buffer ahead of the
     * draw and the run starves where it stands. Three make 90 FE/t, at or above the
     * draw, which is the same arrangement the adapter setup builds (and pre-charges
     * for 20 s before inputs go in). The generators stay standing; refuel tops them up.
     */
    public static Goal.Build pitifulGenerator() {
        return new Goal.Build("pitiful generator", List.of(
                exact(2, 0, 0, "industrialforegoing:dissolution_chamber"),
                exact(3, 0, 0, "industrialforegoing:pitiful_generator"),
                exact(1, 0, 0, "industrialforegoing:pitiful_generator"),
                exact(2, 0, 1, "industrialforegoing:pitiful_generator")));
    }

    /**
     * Ore laser base with its drill charging it: the drill works the area behind itself
     * (two blocks back, one down), so it stands one up and two north of the base, facing
     * north, with a pitiful generator each side of it and each side of the base: two
     * generators (60 FE/t) progress the base's work bar one output per ~250 s, so a
     * weighted ore is a coin flip inside any sane wait (run 51153075721: raw iron and
     * raw copper, no coal, in 600 s); four double the draw rate. The build gathers and fits a white
     * laser lens (lens 15, coal's catalyst) and sets the mining depth to 10, where coal,
     * redstone, lapis and diamond all carry weight; an obtain order for a named ore
     * re-aims depth and lens for that ore (see the adapter pack). What comes out is
     * weighted by biome and depth, never promised: the planner prices the route dear.
     */
    public static Goal.Build laserDrill() {
        return new Goal.Build("laser drill", List.of(
                exact(2, 0, 0, "industrialforegoing:ore_laser_base"),
                exact(2, 1, -2, "industrialforegoing:laser_drill", "facing=north"),
                exact(3, 1, -2, "industrialforegoing:pitiful_generator"),
                exact(1, 1, -2, "industrialforegoing:pitiful_generator"),
                exact(3, 0, 0, "industrialforegoing:pitiful_generator"),
                exact(1, 0, 0, "industrialforegoing:pitiful_generator")));
    }

    /**
     * Fluid laser base under the same drill arrangement. Its two fluids are gated by
     * place, not by the build: lava wants a nether biome at depth 5-20 with a red lens,
     * ether gas wants a wither under the base with a purple lens, so this is a build
     * order only — no obtain route is declared for either fluid.
     */
    public static Goal.Build fluidLaserDrill() {
        return new Goal.Build("fluid laser drill", List.of(
                exact(2, 0, 0, "industrialforegoing:fluid_laser_base"),
                exact(2, 1, -2, "industrialforegoing:laser_drill", "facing=north"),
                exact(3, 1, -2, "industrialforegoing:pitiful_generator"),
                exact(1, 1, -2, "industrialforegoing:pitiful_generator")));
    }

    /**
     * The piped latex line, standing: a fluid extractor ringed with logs (the east cell
     * is the pipe run), two mechanical pipes carrying its latex east into a latex
     * processing unit, a pitiful generator on the extractor and one beside the unit.
     * The build pours a gathered water bucket into the unit as it completes, so dry
     * rubber follows without a bucket of latex ever being carried. The same geometry
     * is the latex_line adapter setup, packed back up after one recipe.
     */
    public static Goal.Build latexLine() {
        return new Goal.Build("latex line", List.of(
                exact(2, 0, 0, "industrialforegoing:fluid_extractor"),
                exact(1, 0, 0, "minecraft:oak_log"),
                exact(2, 0, 1, "minecraft:oak_log"),
                exact(2, 0, -1, "minecraft:oak_log"),
                exact(3, 0, 0, "mekanism:basic_mechanical_pipe"),
                exact(4, 0, 0, "mekanism:basic_mechanical_pipe"),
                exact(5, 0, 0, "industrialforegoing:latex_processing_unit"),
                exact(6, 0, 0, "industrialforegoing:pitiful_generator"),
                exact(2, 1, 0, "industrialforegoing:pitiful_generator")));
    }

    /**
     * Material stonework factory with two pitiful generators (60 FE/t against its
     * 60 FE/t draw), water and lava buckets poured in as it completes. Generation and
     * its crush/smelt actions are configured per recipe by the adapter; standing, it
     * keeps whatever it was last told to make.
     */
    public static Goal.Build stoneworkFactory() {
        return new Goal.Build("stonework factory", List.of(
                exact(2, 0, 0, "industrialforegoing:material_stonework_factory"),
                exact(3, 0, 0, "industrialforegoing:pitiful_generator"),
                exact(1, 0, 0, "industrialforegoing:pitiful_generator")));
    }

    /** Generator blocks a build fuels with charcoal as it completes, so the plant starts working. */
    public static final Set<String> FUELLED_GENERATORS = Set.of(
            "thermal:dynamo_stirling", "enderio:stirling_generator",
            "powah:furnator_starter", "powah:furnator_basic", "powah:furnator_hardened",
            "powah:furnator_blazing", "powah:furnator_niotic", "powah:furnator_spirited", "powah:furnator_nitro",
            "techreborn:solid_fuel_generator", "industrialforegoing:pitiful_generator",
            // A melter's heater burns solid fuel the same way: charcoal fitted as built.
            "tconstruct:seared_heater",
            // Resolved AE2 power: a controller network must come online during its build,
            // before any refuel order queued after it, so the chamber is fuelled as built.
            "ae2:vibration_chamber");
    /** Charcoal fitted into each generator at build time; the refuel order tops it up after. */
    public static final int GENERATOR_CHARCOAL = 4;
    /** Ender IO blocks that will not run until a capacitor is fitted inside them. */
    public static final Set<String> CAPACITOR_BLOCKS = Set.of("enderio:sag_mill", "enderio:stirling_generator");

    /**
     * Items a build gathers beyond its blocks and fits into them as it completes: charcoal for
     * each generator, a basic capacitor for each Ender IO machine/generator, a 1k storage cell
     * for an ME drive, a water bucket for an electrolytic separator, the charcoal
     * a powered Ars/Botania layout drop-feeds, and a powered terra plate's two sparks.
     * Empty for every other layout. The body
     * skips an extra the standing block already holds, and a storage cell
     * already carried (any size) is fitted instead of gathering the 1k.
     */
    public static Map<String, Integer> extras(Goal.Build build) {
        Map<String, Integer> out = new TreeMap<>();
        for (Goal.Placement p : build.placements()) {
            if (FUELLED_GENERATORS.contains(p.item())) out.merge("minecraft:charcoal", GENERATOR_CHARCOAL, Integer::sum);
            if (CAPACITOR_BLOCKS.contains(p.item())) out.merge("enderio:basic_capacitor", 1, Integer::sum);
            if (p.item().equals("ae2:drive")) out.merge("ae2:item_storage_cell_1k", 1, Integer::sum);
            // A washer rinses one ore's slurry in 5,000 mB of water: five buckets.
            if (p.item().equals("mekanism:chemical_washer")) out.merge("minecraft:water_bucket", 5, Integer::sum);
            // The slurry chain's condensentrator turns a poured bucket of water into the
            // water vapour the acid infuser needs; the injection chain's condenses brine
            // gas instead and starts dry.
            if (p.item().equals("mekanism:rotary_condensentrator")
                    && build.placements().stream().anyMatch(q -> q.item().equals("mekanism:chemical_dissolution_chamber")))
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // An alloyer's heat tank starts empty: a lava bucket poured in as it completes.
            if (p.item().equals("tconstruct:scorched_alloyer")) out.merge("minecraft:lava_bucket", 1, Integer::sum);
            // A laser base with no lens still produces, unweighted; the build fits the
            // white lens so the standing drill is biased to coal from the start.
            if (p.item().equals("industrialforegoing:ore_laser_base"))
                out.merge("industrialforegoing:laser_lens15", 6, Integer::sum);
            // The latex line's unit needs its water half poured in; the latex half
            // arrives through the pipes.
            if (p.item().equals("industrialforegoing:latex_processing_unit")
                    && build.placements().stream().anyMatch(q -> q.item().equals("mekanism:basic_mechanical_pipe")))
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // A stonework factory generates from standing water and lava: both buckets
            // are poured in as it completes (cobblestone consumes neither).
            if (p.item().equals("industrialforegoing:material_stonework_factory")) {
                out.merge("minecraft:water_bucket", 1, Integer::sum);
                out.merge("minecraft:lava_bucket", 1, Integer::sum);
            }
        }
        // One bucket a build, not a separator: the injection chain's second separator
        // splits brine piped in from the condensentrator and must start dry, or it
        // splits the poured water instead and makes no chlorine.
        if (build.placements().stream().anyMatch(p -> p.item().equals("mekanism:electrolytic_separator")))
            out.merge("minecraft:water_bucket", 1, Integer::sum);
        if (build.placements().stream().anyMatch(pl -> pl.item().equals("ars_nouveau:relay")))
            out.merge("ars_nouveau:dominion_wand", 1, Integer::sum);
        if (dropFedCharcoal(build) > 0) out.merge("minecraft:charcoal", dropFedCharcoal(build), Integer::sum);
        if (sparks(build) > 0) out.merge("botania:spark", sparks(build), Integer::sum);
        return out;
    }

    /** Blocks needed per item, placeholder items and fitted extras included, in a stable order. */
    public static Map<String, Integer> materials(Goal.Build build) {
        Map<String, Integer> out = new TreeMap<>();
        for (Goal.Placement p : build.placements()) out.merge(p.item(), 1, Integer::sum);
        extras(build).forEach((item, n) -> out.merge(item, n, Integer::sum));
        return out;
    }
}
