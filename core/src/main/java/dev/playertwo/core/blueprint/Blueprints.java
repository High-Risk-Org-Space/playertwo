package dev.playertwo.core.blueprint;

import dev.playertwo.core.brain.Goal;
import java.util.*;

/**
 * Named layouts for {@link Goal.Build}: blocks at offsets from wherever the companion stands when
 * the order starts. The brain gathers the materials through the planner first, then the body
 * places them; a layout is data, so other structures (a smeltery, a farm plot) are new lists here,
 * not new goal types.
 */
public final class Blueprints {
    private Blueprints() {}

    /** Placement item meaning "any solid shelter block": the brain resolves it to a real item before gathering. */
    public static final String SHELTER_BLOCK = "playertwo:shelter_block";
    /** Placement item meaning "any bed": resolved to the cheapest colour the planner can get. */
    public static final String BED = "playertwo:bed";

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
                    "minecraft:blue_bed", "minecraft:purple_bed", "minecraft:magenta_bed", "minecraft:pink_bed")));

    public static Optional<Goal.Build> named(String name) {
        return switch (name) {
            case "shelter" -> Optional.of(shelter());
            case "portal" -> Optional.of(portal());
            default -> Optional.empty();
        };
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
        out.add(new Goal.Placement(-1, 0, -1, "minecraft:chest", true));
        out.add(new Goal.Placement(1, 0, -1, BED, true));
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

    /** Blocks needed per item, placeholder items included, in a stable order. */
    public static Map<String, Integer> materials(Goal.Build build) {
        Map<String, Integer> out = new TreeMap<>();
        for (Goal.Placement p : build.placements()) out.merge(p.item(), 1, Integer::sum);
        return out;
    }
}
