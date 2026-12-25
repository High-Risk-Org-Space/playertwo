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
 * Death, two ways. Default is player-like: respawn at its bed (or world spawn if no bed is
 * set/valid), drop everything per the server's death rules (keepInventory honoured; a grave
 * mod's grave block, e.g. Corail Tombstone, receives the things when one is detected), lose
 * part of its experience, then walk back and retrieve its things before resuming its order.
 * Opt-in (death_needs_revival): the legacy grave below, things held until the owner pays.
 */
final class Graves {
    private Graves() {}

    private static String tag(int number, UUID owner) { return "playertwo_grave_" + owner + "_" + number; }

    /**
     * Player-like death: schedule the respawn for the next tick (this entity is mid-removal),
     * at the bed if set and still a bed, else world spawn. The order it was on is wrapped in
     * a Retrieve goal so death interrupts work instead of cancelling it -- a segment/order
     * continues after death rather than stalling on a corpse.
     */
    static void playerRespawn(CompanionEntity c, net.minecraft.world.damagesource.DamageSource source) {
        ServerLevel level = (ServerLevel) c.level();
        var server = level.getServer();
        boolean keep = level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_KEEPINVENTORY);
        BlockPos deathAt = c.blockPosition();
        String deathDim = level.dimension().location().toString();
        List<ItemStack> things = new ArrayList<>();
        for (int i = 0; i < c.inventory.getContainerSize(); i++) {
            ItemStack s = c.inventory.removeItemNoUpdate(i);
            if (!s.isEmpty()) things.add(s);
        }
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack worn = c.getItemBySlot(slot);
            if (slot.getType() != EquipmentSlot.Type.HAND && !worn.isEmpty()) things.add(worn.copy());
            c.setItemSlot(slot, ItemStack.EMPTY);
        }
        if (!keep) { c.progress().die(); c.experience().die(); }
        var state = c.state();
        if (!keep && !things.isEmpty()) {
            // Wrap the interrupted order: retrieve first, then resume it.
            var retrieve = new com.google.gson.JsonObject();
            retrieve.addProperty("goal", "Retrieve");
            retrieve.addProperty("dim", deathDim);
            retrieve.addProperty("x", deathAt.getX()); retrieve.addProperty("y", deathAt.getY()); retrieve.addProperty("z", deathAt.getZ());
            // Dying again while going back for earlier drops must not wrap the
            // Retrieve in another Retrieve: nested retrieves piled up on the wither
            // hunt. Keep the pending retrieve chain and go to this death spot first.
            var pending = state.has("goal") ? state.get("goal") : null;
            if (pending != null && pending.isJsonObject() && pending.getAsJsonObject().has("goal")
                    && "Retrieve".equals(pending.getAsJsonObject().get("goal").getAsString())) {
                var inner = pending.getAsJsonObject();
                boolean sameSpot = inner.has("x") && inner.has("y") && inner.has("z")
                        && inner.get("x").getAsInt() == deathAt.getX() && inner.get("y").getAsInt() == deathAt.getY()
                        && inner.get("z").getAsInt() == deathAt.getZ();
                if (!sameSpot) retrieve.add("then", inner); // earlier drops elsewhere stay in the chain
                else if (inner.has("then")) retrieve.add("then", inner.get("then"));
                else retrieve.add("then", new com.google.gson.JsonObject());
            } else retrieve.add("then", pending != null ? pending : new com.google.gson.JsonObject());
            state.add("goal", retrieve);
        }
        String where;
        if (keep) where = "kept its things (keepInventory)";
        else if (things.isEmpty()) where = "dropped nothing";
        else where = dropThings(c, level, deathAt, things);
        int number = c.number();
        UUID owner = c.ownerId();
        UUID plotScope = c.plotScope();
        String respawnDim = c.respawnDim();
        BlockPos respawnPos = c.respawnPos();
        c.body().dbg("died of " + source.getMsgId() + " at " + deathAt.toShortString() + " in " + deathDim
                + ": " + where + "; respawning at " + (respawnPos != null ? "bed " + respawnPos.toShortString() : "world spawn"));
        var data = WorldData.get(server);
        data.busy.remove(c.getUUID());
        data.changed();
        server.execute(() -> {
            ServerLevel at = null;
            BlockPos spawn = null;
            if (respawnDim != null && respawnPos != null) {
                for (ServerLevel l : server.getAllLevels())
                    if (l.dimension().location().toString().equals(respawnDim)) at = l;
                if (at != null && at.getBlockState(respawnPos).getBlock() instanceof net.minecraft.world.level.block.BedBlock)
                    spawn = besideBed(at, respawnPos);
                else at = null; // bed gone: players fall back to world spawn, and so does it
            }
            if (at == null) {
                at = server.overworld();
                spawn = at.getSharedSpawnPos();
                // Parallel test plots sit 1024 blocks apart, far from world spawn. Respawning
                // there makes the walk back burn the scenario tick cap (death and lava deaths).
                if (plotScope != null && TickSprint.testMode()) {
                    int px = dev.playertwo.core.PlotScopes.originX(plotScope);
                    spawn = new BlockPos(px, spawn.getY(), spawn.getZ());
                }
                for (int up = 0; up < 8 && !at.getBlockState(spawn).getCollisionShape(at, spawn).isEmpty(); up++) spawn = spawn.above();
            }
            CompanionEntity back = CompanionEntity.TYPE.spawn(at, spawn, net.minecraft.world.entity.MobSpawnType.COMMAND);
            if (back == null) { KnowledgeLoader.LOG.warn("Companion respawn failed at {}", spawn); return; }
            back.setOwnerId(owner);
            if (plotScope != null) back.setPlotScope(plotScope);
            back.setCustomName(Component.literal(CompanionEntity.nameFor(number)));
            try {
                back.restore(state);
                if (keep) for (ItemStack s : things) {
                    ItemStack rest = back.inventory.addItem(s);
                    if (!rest.isEmpty()) back.spawnAtLocation(rest);
                }
            } catch (Exception e) {
                KnowledgeLoader.LOG.warn("Couldn't restore respawned companion", e);
            }
            RosterStore.adopt(back, number);
            back.body().dbg("respawned at " + spawn.toShortString() + " in " + at.dimension().location()
                    + (keep ? " with its things" : things.isEmpty() ? "" : "; retrieving things from " + deathAt.toShortString()));
            back.body().say("I died and respawned" + (respawnPos != null && at.dimension().location().toString().equals(respawnDim)
                    ? " at my bed" : " at spawn") + (keep || things.isEmpty() ? "." : "; going back for my things."));
        });
    }

    /** A standable cell beside the bed, or the bed cell itself. */
    private static BlockPos besideBed(ServerLevel level, BlockPos bed) {
        for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos side = bed.relative(dir);
            if (level.getBlockState(side).getCollisionShape(level, side).isEmpty()
                    && level.getBlockState(side.above()).getCollisionShape(level, side.above()).isEmpty()
                    && !level.getBlockState(side.below()).getCollisionShape(level, side.below()).isEmpty())
                return side;
        }
        return bed.above();
    }

    /**
     * Drop everything the way a player's death does, except that a detected grave mod
     * (Corail Tombstone and kin: a registered block whose id says tombstone/grave) gets a
     * grave block at the death spot and the things go into it when it is a container, or
     * onto it when it is not. Returns a log phrase saying which happened.
     */
    private static String dropThings(CompanionEntity c, ServerLevel level, BlockPos at, List<ItemStack> things) {
        net.minecraft.world.level.block.Block grave = null;
        String graveId = null;
        for (var e : BuiltInRegistries.BLOCK.entrySet()) {
            String id = e.getKey().location().toString();
            String path = e.getKey().location().getPath();
            if (id.startsWith("minecraft:") || id.startsWith("playertwo:")) continue;
            if (path.contains("tombstone") || path.contains("grave")) {
                grave = e.getValue(); graveId = id;
                if (id.contains("tombstone")) break; // prefer a tombstone over a generic grave
            }
        }
        if (grave != null) {
            BlockPos spot = null;
            for (BlockPos p : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1)))
                if (level.getBlockState(p).canBeReplaced()
                        && !level.getBlockState(p.below()).getCollisionShape(level, p.below()).isEmpty()) { spot = p.immutable(); break; }
            if (spot != null && level.setBlock(spot, grave.defaultBlockState(), 3)) {
                if (level.getBlockEntity(spot) instanceof net.minecraft.world.Container box) {
                    List<ItemStack> left = new ArrayList<>();
                    for (ItemStack s : things) {
                        ItemStack rest = s;
                        for (int i = 0; i < box.getContainerSize() && !rest.isEmpty(); i++) {
                            ItemStack in = box.getItem(i);
                            if (in.isEmpty()) { box.setItem(i, rest); rest = ItemStack.EMPTY; }
                            else if (Compat.sameItem(in, rest) && in.getCount() < in.getMaxStackSize()) {
                                int move = Math.min(rest.getCount(), in.getMaxStackSize() - in.getCount());
                                in.grow(move); rest.shrink(move);
                            }
                        }
                        if (!rest.isEmpty()) left.add(rest);
                    }
                    left.forEach(s -> c.spawnAtLocation(s));
                    return "things in grave " + graveId + " at " + spot.toShortString()
                            + (left.isEmpty() ? "" : " (" + left.size() + " stacks beside it, grave full)");
                }
                things.forEach(s -> c.spawnAtLocation(s));
                return "grave " + graveId + " at " + spot.toShortString() + ", things dropped on it (not a container)";
            }
        }
        things.forEach(s -> {
            var dropped = c.spawnAtLocation(s);
            if (dropped != null) dropped.setUnlimitedLifetime(); // retrieval is coming; don't despawn first
        });
        return "dropped " + things.size() + " stacks at the death spot (no grave mod detected)";
    }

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
        RosterStore.adopt(c, grave.number());
        data.graves.remove(grave);
        data.changed();
        WorldData.flush(level.getServer());
        ServerLevel old = WorldData.level(level.getServer(), grave.at());
        if (old != null && old.hasChunkAt(WorldData.pos(grave.at())))
            old.getEntitiesOfClass(ArmorStand.class, new AABB(WorldData.pos(grave.at())).inflate(3), a -> a.getTags().contains(tag(grave.number(), grave.owner()))).forEach(a -> a.discard());
        return "<" + c.getName().getString() + "> I'm back.";
    }
}
