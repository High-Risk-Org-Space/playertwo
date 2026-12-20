package dev.playertwo.core.blueprint;

import dev.playertwo.core.brain.Goal;
import java.util.*;

/**
 * Named layouts for {@link Goal.Build}: blocks at offsets from wherever the companion stands when
 * the order starts. The brain gathers the materials through the planner first, then the body
 * places them; a layout is data, so other structures (a farm plot) are new lists here,
 * not new goal types.
 */
public final class Blueprints {
    private Blueprints() {}

    /** Placement item meaning "any solid shelter block": the brain resolves it to a real item before gathering. */
    public static final String SHELTER_BLOCK = "playertwo:shelter_block";

    /**
     * What a placeholder item may resolve to, in preference tiers. Within a tier the brain picks the
     * cheapest plan (so the local tree species wins, and what's already carried wins over both);
     * if gathering that choice fails it falls through to the next tier rather than giving up.
     */
    public static final Map<String, List<List<String>>> GROUPS = Map.of(SHELTER_BLOCK, List.of(
            List.of("minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks", "minecraft:jungle_planks",
                    "minecraft:acacia_planks", "minecraft:dark_oak_planks", "minecraft:cherry_planks", "minecraft:mangrove_planks"),
            List.of("minecraft:cobblestone"),
            List.of("minecraft:dirt")));

    public static Optional<Goal.Build> named(String name) {
        return switch (name) {
            case "shelter" -> Optional.of(shelter());
            case "portal" -> Optional.of(portal());
            case "smeltery" -> Optional.of(smeltery());
            case "coke_oven", "coke oven" -> Optional.of(cokeOven());
            case "blast_furnace", "blast furnace" -> Optional.of(blastFurnace());
            default -> Optional.empty();
        };
    }

    /**
     * The build that raises the station a recipe needs, if this companion knows how to build
     * that station at all: the planner puts one of these in the plan instead of refusing a
     * route whose machine isn't standing yet. Only structures that work once built are here —
     * a machine that also needs power, rotation or mana it cannot supply stays standing-only.
     * A bare casting table is not a smeltery; the melt station (a faucet on a drain, fed by a
     * complete smeltery) is the one this builds.
     */
    public static Optional<Goal.Build> forStation(String station) {
        if (station == null) return Optional.empty();
        return switch (station) {
            case "immersiveengineering:coke_oven" -> Optional.of(cokeOven());
            case "immersiveengineering:blast_furnace" -> Optional.of(blastFurnace());
            case "melt|tconstruct:seared_table", "melt|tconstruct:seared_basin" -> Optional.of(smeltery());
            default -> Optional.empty();
        };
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

    /**
     * The smallest working Tinkers' Construct smeltery, four blocks north of where the order
     * starts so its basin faces the companion: a 1x1 interior over a seared-brick floor, the
     * controller on the north wall, a fuel tank west, and drains east (faucet over a casting
     * table) and south (faucet over a casting basin). Corners are omitted, as the mod allows.
     * Every cell is exact and the drains, faucets and controller face out of the interior.
     * It still needs lava in the tank and a cast on the table before it makes anything; the
     * melt/cast work already knows how to fetch both. 9 blocks.
     */
    public static Goal.Build smeltery() {
        List<Goal.Placement> out = new ArrayList<>();
        // Floor and the two casting stations first, then the walls, then the faucets on them.
        out.add(new Goal.Placement(0, 0, -4, "tconstruct:seared_bricks", true));
        out.add(new Goal.Placement(2, 0, -4, "tconstruct:seared_table", true));
        out.add(new Goal.Placement(0, 0, -2, "tconstruct:seared_basin", true));
        out.add(new Goal.Placement(0, 1, -5, "tconstruct:smeltery_controller", "north"));
        out.add(new Goal.Placement(-1, 1, -4, "tconstruct:seared_fuel_tank", true));
        out.add(new Goal.Placement(1, 1, -4, "tconstruct:seared_drain", "east"));
        out.add(new Goal.Placement(0, 1, -3, "tconstruct:seared_drain", "south"));
        out.add(new Goal.Placement(2, 1, -4, "tconstruct:seared_faucet", "east"));
        out.add(new Goal.Placement(0, 1, -2, "tconstruct:seared_faucet", "south"));
        return new Goal.Build("smeltery", out);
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
    public static Goal.Build cokeOven() {
        return new Goal.Build("coke oven", cube("immersiveengineering:cokebrick"),
                new Goal.Finish("immersiveengineering:hammer", 0, 1, -2, "south", "immersiveengineering:coke_oven"));
    }

    /**
     * An Immersive Engineering crude blast furnace: 27 blast bricks in a cube, hammered on the
     * centre of the front (south) face to form it. Iron plus coal coke makes steel (and slag).
     * The improved furnace (reinforced bricks, a hopper on top, preheaters) is not built.
     */
    public static Goal.Build blastFurnace() {
        return new Goal.Build("blast furnace", cube("immersiveengineering:blastbrick"),
                new Goal.Finish("immersiveengineering:hammer", 0, 1, -2, "south", "immersiveengineering:blast_furnace"));
    }

    /** Blocks needed per item, placeholder items included, in a stable order. */
    public static Map<String, Integer> materials(Goal.Build build) {
        Map<String, Integer> out = new TreeMap<>();
        for (Goal.Placement p : build.placements()) out.merge(p.item(), 1, Integer::sum);
        return out;
    }
}
