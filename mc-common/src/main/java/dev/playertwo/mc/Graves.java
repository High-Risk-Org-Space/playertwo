package dev.playertwo.mc;

import com.google.gson.JsonParser;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

/**
 * Death costs something: the companion's things are held with it, it loses part of its experience, and its owner pays
 * materials to bring it back.
 */
final class Graves {
    private Graves() {}

    private static String tag(int number, UUID owner) { return "playertwo_grave_" + owner + "_" + number; }

    static void bury(CompanionEntity c) {
        ServerLevel level = (ServerLevel) c.level();
        SimpleContainer all = new SimpleContainer(c.inventory.getContainerSize() + 4);
        int n = 0;
        // What it holds is the same stack as in the backpack, so only worn armour is added to the backpack.
        for (int i = 0; i < c.inventory.getContainerSize(); i++) { ItemStack s = c.inventory.removeItemNoUpdate(i); if (!s.isEmpty()) all.setItem(n++, s); }
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack worn = c.getItemBySlot(slot);
            if (slot.getType() != EquipmentSlot.Type.HAND && !worn.isEmpty()) all.setItem(n++, worn.copy());
            c.setItemSlot(slot, ItemStack.EMPTY);
        }
        CompoundTag items = new CompoundTag();
        items.put("Items", Compat.saveInventory(all, c));
        c.progress().die();
        c.experience().die();
        BlockPos at = c.blockPosition();
        var data = WorldData.get(level.getServer());
        data.graves.removeIf(g -> g.number() == c.number() && Objects.equals(g.owner(), c.ownerId()));
        data.graves.add(new WorldData.Grave(c.number(), c.ownerId(), WorldData.spot(level, at), items.toString(), c.state().toString()));
        data.busy.remove(c.getUUID());
        data.changed();
        WorldData.flush(level.getServer());

        ArmorStand marker = EntityType.ARMOR_STAND.create(level);
        marker.setPos(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        marker.setInvisible(true);
        marker.setInvulnerable(true);
        marker.setNoGravity(true);
        marker.setCustomName(Component.literal("Here fell " + c.getName().getString()));
        marker.setCustomNameVisible(true);
        marker.addTag(tag(c.number(), c.ownerId()));
        level.addFreshEntity(marker);
        c.body().say("I fell at " + at.toShortString() + ". Say \"p" + c.number() + " revive\" with " + price() + " to bring me back.");
    }

    private static String price() {
        StringJoiner j = new StringJoiner(", ");
        SettingsStore.SETTINGS.reviveCost.forEach((item, n) -> j.add(n + " " + item.substring(item.indexOf(':') + 1).replace('_', ' ')));
        return j.length() == 0 ? "nothing" : j.toString();
    }

    static String list(ServerPlayer player) {
        var graves = WorldData.get(player.getServer()).graves.stream().filter(g -> player.getUUID().equals(g.owner())).toList();
        if (graves.isEmpty()) return "Nobody of yours has fallen.";
        StringJoiner j = new StringJoiner("; ");
        graves.forEach(g -> j.add(CompanionEntity.nameFor(g.number()) + " at " + g.at().show() + " in " + g.at().dim().substring(g.at().dim().indexOf(':') + 1)));
        return j + ". Revival costs " + price() + ".";
    }

    private static int has(ServerPlayer p, String id) {
        int n = 0;
        for (ItemStack s : p.getInventory().items) if (BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(id)) n += s.getCount();
        return n;
    }

    /** Bring one back beside its owner. {@code number} 0 means the first one found. */
    static String revive(ServerPlayer player, int number) {
        var data = WorldData.get(player.getServer());
        var grave = data.graves.stream().filter(g -> player.getUUID().equals(g.owner()) && (number == 0 || g.number() == number)).findFirst().orElse(null);
        if (grave == null) return "There's no one to revive.";
        if (!player.isCreative()) {
            for (var e : SettingsStore.SETTINGS.reviveCost.entrySet()) if (has(player, e.getKey()) < e.getValue()) return "Revival costs " + price() + ".";
            for (var e : SettingsStore.SETTINGS.reviveCost.entrySet()) {
                int left = e.getValue();
                for (ItemStack s : player.getInventory().items) {
                    if (left == 0 || !BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(e.getKey())) continue;
                    int take = Math.min(left, s.getCount()); s.shrink(take); left -= take;
                }
            }
        }
        return back(data, grave, player.serverLevel(), player.blockPosition(), player);
    }

    /** A server operator brings back the last fallen companion that nobody owns (spawned from the console), free of charge. */
    static String reviveHere(ServerLevel level, BlockPos pos) {
        var data = WorldData.get(level.getServer());
        var grave = data.graves.stream().filter(g -> g.owner() == null).reduce((a, b) -> b).orElse(null); // the latest
        return grave == null ? "There's no one to revive." : back(data, grave, level, pos, null);
    }

    private static String back(WorldData data, WorldData.Grave grave, ServerLevel level, BlockPos pos, ServerPlayer player) {
        CompanionEntity c = CompanionEntity.TYPE.spawn(level, pos, net.minecraft.world.entity.MobSpawnType.COMMAND);
        if (c == null) return "I couldn't come back here.";
        if (player != null) c.setOwner(player);
        c.setCustomName(Component.literal(CompanionEntity.nameFor(grave.number())));
        try {
            c.restore(JsonParser.parseString(grave.state()).getAsJsonObject());
            ListTag items = Compat.parseTag(grave.items()).getList("Items", Tag.TAG_COMPOUND);
            SimpleContainer all = new SimpleContainer(c.inventory.getContainerSize() + 4);
            Compat.loadInventory(all, items, c);
            for (int i = 0; i < all.getContainerSize(); i++) {
                ItemStack rest = c.inventory.addItem(all.getItem(i));
                if (!rest.isEmpty()) c.spawnAtLocation(rest);
            }
        } catch (Exception e) {
            KnowledgeLoader.LOG.warn("Couldn't restore a revived companion", e);
        }
        RosterStore.track(c);
        data.graves.remove(grave);
        data.changed();
        WorldData.flush(level.getServer());
        ServerLevel old = WorldData.level(level.getServer(), grave.at());
        if (old != null && old.hasChunkAt(WorldData.pos(grave.at())))
            old.getEntitiesOfClass(ArmorStand.class, new AABB(WorldData.pos(grave.at())).inflate(3), a -> a.getTags().contains(tag(grave.number(), grave.owner()))).forEach(a -> a.discard());
        return "<" + c.getName().getString() + "> I'm back.";
    }
}
