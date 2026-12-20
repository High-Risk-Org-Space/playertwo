package dev.playertwo.core.blueprint;

import dev.playertwo.core.brain.Goal;
import java.util.*;

/**
 * Named layouts for {@link Goal.Build}: blocks at offsets from wherever the companion stands when
 * the order starts. The brain gathers the materials through the planner first, then the body
 * places them; a layout is data, so other structures (a smeltery, a farm plot) are new lists here,
 * not new goal types.
 *
 * <p>Machine layouts stand east of the companion (the station at x=2, its drive/power behind it to
 * the east or north), every cell exact and oriented: a shaft, cogwheel or machine facing the wrong
 * way is a decoration, not a setup. The source cell of each layout is a placeholder group: a
 * creative source already carried wins, otherwise the survival source is gathered (a water wheel
 * still needs flowing water put to it, a heat generator or vibration chamber still needs fuel —
 * the refuel order feeds those; see docs/building.md).
 */
public final class Blueprints {
    private Blueprints() {}

    /** Placement item meaning "any solid shelter block": the brain resolves it to a real item before gathering. */
    public static final String SHELTER_BLOCK = "playertwo:shelter_block";
    /** A Create rotation source on a north shaft: carried creative motor, else a water wheel to put water to. */
    public static final String ROTATION_SOURCE = "playertwo:rotation_source";
    /** AE2 power beside the machine: carried creative cell, else a vibration chamber to feed. */
    public static final String AE2_POWER = "playertwo:ae2_power";
    /** Mekanism power behind the cable: carried creative cube, else a heat generator to feed. */
    public static final String MEKANISM_POWER = "playertwo:mekanism_power";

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
            ROTATION_SOURCE, List.of(List.of("create:creative_motor", "create:water_wheel")),
            AE2_POWER, List.of(List.of("ae2:creative_energy_cell", "ae2:vibration_chamber")),
            MEKANISM_POWER, List.of(List.of("mekanism:creative_energy_cube", "mekanismgenerators:heat_generator")));

    /** Every named layout, by the name chat and the LLM use. */
    public static Optional<Goal.Build> named(String name) {
        return switch (name) {
            case "shelter" -> Optional.of(shelter());
            case "portal" -> Optional.of(portal());
            case "create_press" -> Optional.of(createPress());
            case "create_saw" -> Optional.of(createSaw());
            case "create_mixer" -> Optional.of(createMixer());
            case "create_compactor" -> Optional.of(createCompactor());
            case "create_crusher" -> Optional.of(createCrusher());
            case "ae2_inscriber" -> Optional.of(ae2Inscriber());
            case "ae2_charger" -> Optional.of(ae2Charger());
            case "ae2_network" -> Optional.of(ae2Network());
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
            "mekanism:compressing", "osmium_compressor");

    /** The Mekanism machines with a layout, by block path. */
    public static final List<String> MEKANISM_MACHINES = List.of(
            "enrichment_chamber", "crusher", "combiner", "precision_sawmill", "metallurgic_infuser", "osmium_compressor");

    private static Goal.Placement exact(int x, int y, int z, String item) {
        return new Goal.Placement(x, y, z, item, true);
    }

    private static Goal.Placement exact(int x, int y, int z, String item, String state) {
        return new Goal.Placement(x, y, z, item, true, state);
    }

    /** Rotation source at the north end of a shaft line: motor facing south, or a wheel on the same axis. */
    private static Goal.Placement rotationSource(int x, int y, int z) {
        return exact(x, y, z, ROTATION_SOURCE, "facing=south,axis=z");
    }

    /**
     * A 5x5 hut centred on the companion: walls two high, a flat roof, and a one-wide doorway in
     * the south wall. Any solid block already standing in a cell counts, so building against a
     * cliff or an existing wall just fills the gaps. 55 blocks.
     */
    public static Goal.Build shelter() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int y = 0; y <= 1; y++)
            for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
                if (Math.abs(x) != 2 && Math.abs(z) != 2) continue; // interior
                if (x == 0 && z == 2) continue; // doorway
                out.add(new Goal.Placement(x, y, z, SHELTER_BLOCK));
            }
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++)
            out.add(new Goal.Placement(x, 2, z, SHELTER_BLOCK));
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

    /** Depot with a mechanical press two above it; rotation enters the press on a horizontal shaft from the north. */
    public static Goal.Build createPress() {
        return new Goal.Build("create press", List.of(
                exact(2, 0, 0, "create:depot"),
                exact(2, 2, 0, "create:mechanical_press"),
                exact(2, 2, -1, "create:shaft", "axis=z"),
                rotationSource(2, 2, -2)));
    }

    /** Mechanical saw blade-up (the cutting orientation; sideways it chops blocks), shaft into its north side. */
    public static Goal.Build createSaw() {
        return new Goal.Build("create saw", List.of(
                exact(2, 0, 0, "create:mechanical_saw", "facing=up"),
                exact(2, 0, -1, "create:shaft", "axis=z"),
                rotationSource(2, 0, -2)));
    }

    /**
     * Basin with a mechanical mixer two above it. The mixer has no shaft socket: its head meshes
     * like a small cogwheel, so a cogwheel beside it is driven from above through a gearbox that
     * turns the north shaft line down. Heated recipes still need a blaze burner under the basin.
     */
    public static Goal.Build createMixer() {
        return new Goal.Build("create mixer", List.of(
                exact(2, 0, 0, "create:basin"),
                exact(2, 2, 0, "create:mechanical_mixer"),
                exact(2, 2, -1, "create:cogwheel", "axis=y"),
                exact(2, 3, -1, "create:shaft", "axis=y"),
                exact(2, 4, -1, "create:gearbox", "axis=x"),
                exact(2, 4, -2, "create:shaft", "axis=z"),
                rotationSource(2, 4, -3)));
    }

    /** Basin with a mechanical press two above it: the compacting setup (the press layout's depot swapped for a basin). */
    public static Goal.Build createCompactor() {
        return new Goal.Build("create compactor", List.of(
                exact(2, 0, 0, "create:basin"),
                exact(2, 2, 0, "create:mechanical_press"),
                exact(2, 2, -1, "create:shaft", "axis=z"),
                rotationSource(2, 2, -2)));
    }

    /**
     * Two crushing wheels with one block between them, axles north. Three cogwheels behind them:
     * the middle one drives both wheel cogs, so the wheels counter-rotate; a fourth cogwheel
     * above the middle one, driven by the source, sets that counter-rotation pulling items
     * dropped into the gap down through it instead of throwing them back out.
     */
    public static Goal.Build createCrusher() {
        return new Goal.Build("create crushing wheels", List.of(
                exact(2, 0, 0, "create:crushing_wheel", "axis=z"),
                exact(4, 0, 0, "create:crushing_wheel", "axis=z"),
                exact(2, 0, -1, "create:shaft", "axis=z"),
                exact(4, 0, -1, "create:shaft", "axis=z"),
                exact(2, 0, -2, "create:cogwheel", "axis=z"),
                exact(3, 0, -2, "create:cogwheel", "axis=z"),
                exact(4, 0, -2, "create:cogwheel", "axis=z"),
                exact(3, 1, -2, "create:cogwheel", "axis=z"),
                exact(3, 1, -3, "create:shaft", "axis=z"),
                rotationSource(3, 1, -4)));
    }

    /** Inscriber with power beside it; presses go in its top/bottom slots per recipe, as before. */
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
     * network carries these two. A storage cell carried at build time is fitted into the drive;
     * without one the network stands but stores nothing.
     */
    public static Goal.Build ae2Network() {
        return new Goal.Build("me network", List.of(
                exact(2, 0, 0, "ae2:interface"),
                exact(3, 0, 0, "ae2:drive"),
                exact(2, 0, -1, AE2_POWER)));
    }

    /**
     * One Mekanism machine facing the companion, a basic universal cable behind it (Mekanism
     * machines take power on the back face) and the power source behind the cable, output west.
     */
    public static Optional<Goal.Build> mekanismMachine(String machine) {
        if (!MEKANISM_MACHINES.contains(machine)) return Optional.empty();
        return Optional.of(new Goal.Build("mekanism " + machine.replace('_', ' '), List.of(
                exact(2, 0, 0, "mekanism:" + machine, "facing=west"),
                exact(3, 0, 0, "mekanism:basic_universal_cable"),
                exact(4, 0, 0, MEKANISM_POWER, "facing=west"))));
    }

    /** Blocks needed per item, placeholder items included, in a stable order. */
    public static Map<String, Integer> materials(Goal.Build build) {
        Map<String, Integer> out = new TreeMap<>();
        for (Goal.Placement p : build.placements()) out.merge(p.item(), 1, Integer::sum);
        return out;
    }
}
