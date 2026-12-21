package dev.playertwo.mc;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

/** Item storage in the world: chests, barrels and whatever modded blocks offer storage through the loader. */
final class Containers {
    private Containers() {}

    /** A block that is somewhere to keep things, not a machine that happens to hold items. */
    static boolean isStorage(ServerLevel level, BlockPos p) {
        BlockEntity be = level.getBlockEntity(p);
        if (be != null && Platform.isNetwork(level, p)) return Platform.contents(level, p) != null;
        if (be == null || be instanceof AbstractFurnaceBlockEntity || be instanceof HopperBlockEntity || be instanceof DispenserBlockEntity
                || be instanceof BrewingStandBlockEntity) return false;
        if (be instanceof net.minecraft.world.Container) return true;
        String id = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).getPath();
        // Modded storage is recognised by name; machines also expose item slots and must not be filled with clutter.
        return id.matches(".*(chest|barrel|drawer|crate|shulker|cabinet|cupboard|shelf|warehouse|silo|bin|vault|backpack).*") && Platform.contents(level, p) != null;
    }

    /** Containers around a point, nearest first. Only looks through loaded chunks' block entities, so it is cheap. */
    static List<BlockPos> around(ServerLevel level, BlockPos centre, int radius, int height) {
        List<BlockPos> out = new ArrayList<>();
        for (int cx = (centre.getX() - radius) >> 4; cx <= (centre.getX() + radius) >> 4; cx++)
            for (int cz = (centre.getZ() - radius) >> 4; cz <= (centre.getZ() + radius) >> 4; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                for (BlockPos p : chunk.getBlockEntities().keySet())
                    if (Math.abs(p.getX() - centre.getX()) <= radius && Math.abs(p.getZ() - centre.getZ()) <= radius
                            && Math.abs(p.getY() - centre.getY()) <= height && isStorage(level, p)) out.add(p.immutable());
            }
        out.sort(Comparator.comparingDouble(p -> p.distSqr(centre)));
        return out;
    }

    /** What's in it by item id, or null if it holds no items at all. */
    static Map<String, Integer> counts(ServerLevel level, BlockPos p) {
        List<ItemStack> slots = Platform.contents(level, p);
        if (slots == null) return null;
        Map<String, Integer> out = new TreeMap<>();
        for (ItemStack s : slots) if (!s.isEmpty()) out.merge(EntityBody.qualifiedId(s), s.getCount(), Integer::sum); // filled cells by fluid, as carried
        return out;
    }

    /** Remember (or forget) what is at {@code p} now. */
    static void observe(ServerLevel level, BlockPos p, UUID owner) {
        var data = WorldData.get(level.getServer());
        var spot = WorldData.spot(level, p);
        Map<String, Integer> counts = isStorage(level, p) ? counts(level, p) : null;
        if (counts == null) data.storage(owner).gone(spot);
        else data.storage(owner).saw(spot, counts, Platform.contents(level, p).stream().anyMatch(ItemStack::isEmpty));
        data.changed();
    }
}
