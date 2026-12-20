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
            case "terra plate", "terrestrial agglomeration plate" -> Optional.of(terraPlate());
            case "alfheim portal", "elven gateway" -> Optional.of(alfheimPortal());
            case "runic altar" -> Optional.of(runicAltar());
            case "enchanting apparatus" -> Optional.of(enchantingApparatus());
            case "imbuement chamber" -> Optional.of(imbuementChamber());
            case "blood altar", "tier 2 blood altar" -> Optional.of(bloodAltar(2));
            case "tier 1 blood altar" -> Optional.of(bloodAltar(1));
            case "tier 3 blood altar" -> Optional.of(bloodAltar(3));
            default -> Optional.empty();
        };
    }

    /**
     * The structure that makes a standing-only adapter station usable, for the stations whose
     * structure is plain blocks in fixed cells. The planner builds one of these (gathering its
     * materials first) instead of refusing the route outright; every other standing station
     * still has to be built and powered by somebody else. Power is not part of any layout:
     * mana, source and LP supplies are separate work (see docs/adapter-stations.md).
     */
    public static Optional<Goal.Build> forStation(String station) {
        if (station == null) return Optional.empty();
        return switch (station) {
            case "botania:terra_plate" -> Optional.of(terraPlate());
            case "botania:alfheim_portal" -> Optional.of(alfheimPortal());
            case "botania:runic_altar" -> Optional.of(runicAltar());
            case "ars_nouveau:enchanting_apparatus" -> Optional.of(enchantingApparatus());
            case "ars_nouveau:imbuement_chamber" -> Optional.of(imbuementChamber());
            // Tier 2, not the bare altar: the runes are what make it a structure, and a tier 1
            // altar placed by the planner would silently fail every tier 2 recipe anyway.
            case "bloodmagic:altar" -> Optional.of(bloodAltar(2));
            // These three work once built, needing no power network; the IE cubes are
            // hammered into form (Goal.Build.finish). A bare casting table is not a
            // smeltery; the melt station behind a faucet is the one this builds.
            case "immersiveengineering:coke_oven" -> Optional.of(cokeOven());
            case "immersiveengineering:blast_furnace" -> Optional.of(blastFurnace());
            case "melt|tconstruct:seared_table", "melt|tconstruct:seared_basin" -> Optional.of(smeltery());
            default -> Optional.empty();
        };
    }

    private static Goal.Placement exact(int x, int y, int z, String item) {
        return new Goal.Placement(x, y, z, item, true);
    }

    /**
     * Botania's Terrestrial Agglomeration Plate on its 3x3 base, sunk one block into the ground
     * the companion stands on: livingrock centre and corners, lapis blocks on the edges, plate
     * on top last. No spark and no mana pool: a spark is an entity placed on the plate, not a
     * block a layout can put down, so feeding the plate its half pool of mana stays outside.
     */
    public static Goal.Build terraPlate() {
        List<Goal.Placement> out = new ArrayList<>();
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            if (x == 0 && z == 0) continue; // centre of the base last, under our feet
            out.add(exact(x, -1, z, x != 0 && z != 0 ? "botania:livingrock" : "minecraft:lapis_block"));
        }
        out.add(exact(0, -1, 0, "botania:livingrock"));
        out.add(exact(0, 0, 0, "botania:terra_plate"));
        return new Goal.Build("terra plate", out);
    }

    /**
     * Botania's Portal to Alfheim, east-west plane through the companion: livingwood frame with
     * glimmering livingwood at the sides' middle and the top centre, gateway core at the bottom
     * centre, and a natura pylon on a mana pool four blocks out on each side (the mod wants at
     * least two such pylons within five blocks of the core). The pools go down empty; opening
     * the portal takes a wand click and 200,000 mana from them, which the elven-trade adapter
     * does once the pools hold it.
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
     * The pool goes down empty; filling it is mana generation, not building.
     */
    public static Goal.Build runicAltar() {
        return new Goal.Build("runic altar", List.of(
                exact(3, 0, 0, "botania:mana_pool"),
                exact(2, 0, 0, "botania:mana_spreader"),
                exact(0, 0, 0, "botania:runic_altar")));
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
     * inside the ten-block source reach. The jar goes down empty; filling it needs a sourcelink
     * setup, which is source generation, not building.
     */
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
     * source reach. The jar goes down empty, as with the apparatus.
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
     * Blood Magic's blood altar at tier 1 (the bare altar), tier 2 (eight blank runes in a ring
     * one block below it) or tier 3 (twenty more runes in a wider ring two blocks below, four
     * corner pillars capped with glowstone). The rings sink into the ground the companion stands
     * on, as players dig them; pillar bodies are stone bricks (the mod accepts any solid block).
     * Tiers 4 and 5 are not laid out: their caps (large bloodstone brick, beacons) come from the
     * demon realm loop, and no recipe the adapter can use needs them yet. LP is not building:
     * filling the altar takes sacrifice into an owner's soul network, which stays outside.
     */
    public static Goal.Build bloodAltar(int tier) {
        if (tier < 1 || tier > 3) throw new IllegalArgumentException("blood altar tier 1..3, not " + tier);
        List<Goal.Placement> out = new ArrayList<>();
        if (tier == 3) {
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
