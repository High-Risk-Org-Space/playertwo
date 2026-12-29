package dev.playertwo.mc.category.perception;

import dev.playertwo.mc.CompanionEntity;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Perception: Recognition owner (docs/entitybody-topology-map.md): naming
 * what a thing is — item ids, whether a stack is worn out, whether an item
 * is an AE2 cable/part, reflective enum lookup for mod configuration.
 * Pure recognition, no world state. Extracted from EntityBody with
 * identical semantics; EntityBody delegates where callers already use the
 * old names.
 */
public final class Recognition {
    private Recognition() {}

    public static String idOf(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
    }

    public static boolean isWornOut(ItemStack s) {
        return s.isDamageableItem() && s.getDamageValue() >= s.getMaxDamage() * 0.9;
    }

    public static boolean isAe2Cable(String item) {
        return item.startsWith("ae2:") && item.endsWith("_cable") && !item.contains("pattern");
    }

    /** AE2 parts that live on a cable bus: the cable itself, and the terminals fitted onto its faces. */
    public static boolean isAe2Part(String item) {
        return isAe2Cable(item) || switch (item) {
            case "ae2:terminal", "ae2:crafting_terminal", "ae2:pattern_encoding_terminal",
                    "ae2:pattern_access_terminal", "ae2:cable_interface", "ae2:cable_pattern_provider" -> true;
            default -> false;
        };
    }

    public static Object enumValue(Class<?> enumClass, String name) {
        for (Object constant : enumClass.getEnumConstants())
            if (((Enum<?>) constant).name().equals(name)) return constant;
        return null;
    }

    /** Digging spoil worth keeping at most a stack of; the rest is tossed for room. */
    private static final java.util.Set<String> SPOIL = java.util.Set.of(
            "minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:dirt", "minecraft:gravel",
            "minecraft:granite", "minecraft:diorite", "minecraft:andesite", "minecraft:stone",
            "minecraft:deepslate", "minecraft:netherrack", "minecraft:sand", "minecraft:red_sand",
            "minecraft:tuff", "minecraft:calcite", "minecraft:basalt", "minecraft:blackstone",
            "minecraft:clay_ball", "minecraft:rooted_dirt", "minecraft:mud", "minecraft:soul_sand",
            "minecraft:soul_soil", "minecraft:dripstone_block", "minecraft:pointed_dripstone",
            "minecraft:moss_block", "minecraft:snowball", "minecraft:flint");

    private static final int MAX_TREE = 256;

    /** Spoil plus decorative loot blocks (trial-chamber terracotta/bricks/waxed copper):
     *  a pack full of those left no slot for a crafted stone pickaxe (run 50670030712). */
    public static boolean isSpoil(String item) {
        return SPOIL.contains(item) || item.contains("terracotta") || item.endsWith("_bricks")
                || item.contains(":waxed_") || item.contains("polished_") || item.contains("chiseled_");
    }

    public static boolean isPortalBlock(Block b) {
        return b == net.minecraft.world.level.block.Blocks.NETHER_PORTAL || b == net.minecraft.world.level.block.Blocks.END_PORTAL;
    }

    public static net.minecraft.core.Direction.Axis portalAxis(BlockState s) {
        return s.hasProperty(net.minecraft.world.level.block.NetherPortalBlock.AXIS)
                ? s.getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS) : null;
    }

    public static String blockName(Level level, BlockPos p) {
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(p).getBlock()).getPath();
    }

    /** Tech Reborn cells are qualified by the fluid they hold; the fluid is read only for a cell. */
    public static String qualifiedId(ItemStack s, Supplier<String> heldFluid) {
        String id = idOf(s);
        if (!id.equals("techreborn:cell")) return id;
        return dev.playertwo.core.knowledge.Filled.qualify(id, heldFluid.get());
    }

    public static boolean givesScaffold(BlockState s, ServerLevel level, BlockPos p, CompanionEntity me, ItemStack tool,
                                        List<String> scaffoldBlocks, Predicate<String> allowed) {
        for (ItemStack drop : Block.getDrops(s, level, p, null, me, tool))
            if (scaffoldBlocks.contains(idOf(drop)) && allowed.test(idOf(drop))) return true;
        return false;
    }

    public static boolean isScaffold(Collection<BlockPos> scaffold, Collection<BlockPos> transitScaffold, BlockPos p) {
        return scaffold.contains(p) || transitScaffold.contains(p);
    }

    public static BlockState survivableState(Level level, BlockPos pos, BlockState wanted) {
        if (wanted.canSurvive(level, pos)) return wanted;
        for (var prop : wanted.getProperties()) {
            if (!prop.getName().equals("facing") && !prop.getName().equals("horizontal_facing")
                    && !prop.getName().equals("axis")) continue;
            for (var value : prop.getPossibleValues()) {
                BlockState variant = setPropValue(wanted, prop, value);
                if (variant.canSurvive(level, pos)) return variant;
            }
        }
        return null;
    }

    private static <T extends Comparable<T>> BlockState setPropValue(
            BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop, Object value) {
        return st.setValue(prop, prop.getValueClass().cast(value));
    }

    public static Set<BlockPos> grownTree(Level level, BlockPos from) {
        Block kind = level.getBlockState(from).getBlock();
        Set<BlockPos> logs = new LinkedHashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        logs.add(from.immutable()); queue.add(from.immutable());
        boolean leaves = false;
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                BlockState s = level.getBlockState(p.relative(d));
                if (s.is(BlockTags.PLANKS) || s.is(BlockTags.DOORS) || BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().contains("glass")) return Set.of();
                if (s.is(BlockTags.WART_BLOCKS) || s.is(BlockTags.LEAVES) && (!s.hasProperty(net.minecraft.world.level.block.LeavesBlock.PERSISTENT)
                        || !s.getValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT))) leaves = true;
            }
            for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
                BlockPos q = p.offset(x, y, z);
                if (logs.size() < MAX_TREE && Math.abs(q.getX() - from.getX()) <= 8 && Math.abs(q.getZ() - from.getZ()) <= 8
                        && Math.abs(q.getY() - from.getY()) <= 40 && level.getBlockState(q).is(kind) && logs.add(q)) queue.add(q);
            }
        }
        return leaves ? logs : Set.of();
    }

    /** Aiming at any log of a tree means starting at its foot. */
    public static BlockPos footOfTree(Set<BlockPos> tree, java.util.function.Predicate<BlockPos> skipped, BlockPos chopping, BlockPos here, Level level) {
        BlockPos best = null;
        for (BlockPos p : tree) {
            if (skipped.test(p) || !level.getBlockState(p).is(BlockTags.LOGS) && !p.equals(chopping)) continue;
            if (best == null || p.getY() < best.getY() || p.getY() == best.getY() && p.distSqr(here) < best.distSqr(here)) best = p;
        }
        return best;
    }

    public static net.minecraft.world.phys.AABB treeBox(Collection<BlockPos> tree) {
        net.minecraft.world.phys.AABB box = null;
        for (BlockPos p : tree) box = box == null ? new net.minecraft.world.phys.AABB(p) : box.minmax(new net.minecraft.world.phys.AABB(p));
        return box;
    }

    public static boolean removable(Level level, BlockPos p, java.util.function.BooleanSupplier mayBreak, java.util.function.BooleanSupplier unsafe) {
        BlockState s = level.getBlockState(p);
        return !s.isAir() && s.getFluidState().isEmpty() && s.getDestroySpeed(level, p) >= 0 && level.getBlockEntity(p) == null
                && mayBreak.getAsBoolean() && !unsafe.getAsBoolean();
    }

    public static boolean stateMatches(BlockState st, String state) {
        for (String part : state.split(",")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            for (var prop : st.getProperties())
                if (prop.getName().equals(part.substring(0, eq)) && !propName(st, prop).equals(part.substring(eq + 1))) return false;
        }
        return true;
    }

    public static <T extends Comparable<T>> String propName(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop) {
        return prop.getName(st.getValue(prop));
    }

    public static boolean cellHoldsAny(Level level, BlockPos cell, String block, Predicate<String> want, Supplier<List<ItemStack>> contents) {
        if (!level.hasChunkAt(cell)
                || !BuiltInRegistries.BLOCK.getKey(level.getBlockState(cell).getBlock()).toString().equals(block))
            return false;
        var held = contents.get();
        return held != null && held.stream().anyMatch(st -> !st.isEmpty() && want.test(idOf(st)));
    }

    /** The cell already stands as {@code block} and holds one of {@code items} inside it. */
    public static boolean cellHolds(Level level, BlockPos cell, String block, Supplier<List<ItemStack>> contents, String... items) {
        if (!level.hasChunkAt(cell)
                || !BuiltInRegistries.BLOCK.getKey(level.getBlockState(cell).getBlock()).toString().equals(block))
            return false;
        var held = contents.get();
        if (held == null) return false;
        for (ItemStack st : held) for (String item : items) if (!st.isEmpty() && idOf(st).equals(item)) return true;
        return false;
    }

    public static Item itemOf(String id) {
        return BuiltInRegistries.ITEM.get(dev.playertwo.mc.Compat.id(dev.playertwo.core.knowledge.Filled.base(id)));
    }

    public static boolean portalOpen(Level level, BlockPos at) {
        for (var prop : level.getBlockState(at).getProperties())
            if (prop.getName().contains("open") && propName(level.getBlockState(at), prop).equals("true"))
                return true;
        String tag = dev.playertwo.mc.Compat.savedTag(level.getBlockEntity(at));
        return tag.contains("open:1b") || tag.contains("open:true");
    }

    public static boolean isScaffoldBlock(Level level, BlockPos at, String id) {
        var item = BuiltInRegistries.ITEM.get(dev.playertwo.mc.Compat.id(id));
        if (!(item instanceof net.minecraft.world.item.BlockItem bi)) return false;
        var block = bi.getBlock();
        var state = block.defaultBlockState();
        return state.isCollisionShapeFullBlock(level, at)
                && !(block instanceof net.minecraft.world.level.block.FallingBlock)
                && !(block instanceof net.minecraft.world.level.block.TntBlock)
                && !(block instanceof net.minecraft.world.level.block.MagmaBlock)
                && !(block instanceof net.minecraft.world.level.block.SlimeBlock)
                && !(block instanceof net.minecraft.world.level.block.HoneyBlock)
                && !(block instanceof net.minecraft.world.level.block.InfestedBlock)
                && !state.is(BlockTags.LEAVES);
    }

    public static String toolCategory(ItemStack s, String kind) {
        if (kind != null) return kind;
        if (s.getItem() instanceof net.minecraft.world.item.ArmorItem a) return "armor:" + a.getEquipmentSlot().getName();
        return "other:" + idOf(s);
    }
}
