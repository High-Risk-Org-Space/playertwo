package dev.playertwo.mc;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * Keeps the chunks around a working companion loaded, for at most a set number per owner. The tickets expire by
 * themselves unless renewed, so nothing is left loaded behind and nothing is written into the world.
 *
 * <p>The radius is in FULL chunks: a region ticket's level is {@code FULL - radius} at its centre and rises by one
 * per chunk out, so radius 2 makes only the centre chunk entity-ticking and a companion walking east froze the
 * moment it crossed into the next chunk, before its next renewal could move the ticket (found by the exploration
 * scenarios, which walk beyond the forceloaded arena). Radius 3 keeps the neighbouring chunks entity-ticking too.
 *
 * <p>Renewal removes and re-adds the ticket: adding an equal ticket again is a no-op in the
 * distance manager and does not refresh its timeout, so a companion working beyond every
 * forceloaded area froze when the first ticket expired 100 ticks in and its chunk unloaded
 * before the next renewal could land (iron segment run 50606150963, frozen at 12,54,-129
 * for the rest of the milestone cap while the server spun 1.7M empty ticks).
 *
 * <p>Every renewal also resets the level's idle timer: a dimension with no player in it stops ticking
 * entities entirely after 300 ticks, tickets or not, so a companion working (or waiting out a portal
 * cooldown) in the nether would freeze mid-task about fifteen seconds after the last player left.
 */
final class AreaKeeper {
    private AreaKeeper() {}

    private static final TicketType<ChunkPos> TICKET = TicketType.create("playertwo", Comparator.comparingLong(ChunkPos::toLong), 100);
    /** After a restart a companion with work in hand gets this long to load and take over renewing. */
    private static final TicketType<ChunkPos> WAKE = TicketType.create("playertwo_wake", Comparator.comparingLong(ChunkPos::toLong), 600);

    /** owner -> companion -> last renewal (game time). */
    private static final Map<UUID, Map<UUID, Long>> HELD = new HashMap<>();

    /** Call every 20 ticks while busy; false if the owner's allowance is used up by other companions. */
    static boolean keep(CompanionEntity c) {
        ServerLevel level = (ServerLevel) c.level();
        long now = level.getServer().getTickCount();
        var mine = HELD.computeIfAbsent(c.ownerId() == null ? new UUID(0, 0) : c.ownerId(), u -> new HashMap<>());
        mine.values().removeIf(t -> now - t > 100);
        if (!mine.containsKey(c.getUUID()) && mine.size() >= SettingsStore.SETTINGS.keepLoaded) return false;
        mine.put(c.getUUID(), now);
        ChunkPos at = c.chunkPosition();
        refresh(level, TICKET, at);
        level.resetEmptyTime();
        return true;
    }

    /**
     * Keep a portal's destination chunks ticking before the companion arrives there. Renewed while it
     * travels; once through, keep() takes over for as long as it has work in hand. Radius 3, not 2:
     * the destination is a guess (scaled portal coordinates) and vanilla may put the exit portal a
     * chunk away from it, where a radius-2 ticket only block-ticks and the companion would freeze
     * on arrival before it could renew anything itself.
     */
    static void keepDestination(MinecraftServer server, String dimension, BlockPos at) {
        for (ServerLevel level : server.getAllLevels()) {
            if (!level.dimension().location().toString().equals(dimension)) continue;
            ChunkPos chunk = new ChunkPos(at);
            refresh(level, WAKE, chunk);
            level.resetEmptyTime();
            return;
        }
    }

    /**
     * Keep the chunk a portal traveller is standing in ticking, renewed by the travel itself rather
     * than the slower busy-work beat: waiting out a portal cooldown beside the exit portal, far from
     * any player, is exactly when it must not freeze. Bounded by the trip, so no allowance check.
     */
    static void keepHere(CompanionEntity c) {
        ServerLevel level = (ServerLevel) c.level();
        ChunkPos at = c.chunkPosition();
        refresh(level, WAKE, at);
        level.resetEmptyTime();
    }

    private static void refresh(ServerLevel level, TicketType<ChunkPos> type, ChunkPos at) {
        level.getChunkSource().removeRegionTicket(type, at, 3, at);
        level.getChunkSource().addRegionTicket(type, at, 3, at);
    }

    /** The companion was recreated in another dimension under a new entity id: its allowance follows it. */
    static void transfer(UUID owner, UUID oldId, UUID newId) {
        var mine = HELD.get(owner == null ? new UUID(0, 0) : owner);
        if (mine == null) return;
        Long held = mine.remove(oldId);
        if (held != null) mine.put(newId, held);
    }

    /**
     * Long-range travel: also hold the chunks just ahead of a companion that already holds its own area, so the
     * ground it is walking into exists (and can be pathed over) before it arrives, the way a player's view
     * distance loads the way ahead. Same expiring ticket, same per-owner allowance: no new chunks are held for a
     * companion that was refused its own area, and nothing stays loaded once it stops renewing.
     */
    static void keepAhead(CompanionEntity c, double dx, double dz) {
        var mine = HELD.get(c.ownerId() == null ? new UUID(0, 0) : c.ownerId());
        if (mine == null || !mine.containsKey(c.getUUID())) return;
        ServerLevel level = (ServerLevel) c.level();
        ChunkPos at = c.chunkPosition();
        ChunkPos ahead = new ChunkPos(at.x + (int) Math.round(dx) * 3, at.z + (int) Math.round(dz) * 3);
        refresh(level, TICKET, ahead);
        level.resetEmptyTime();
    }

    /** At server start: load whoever was working when it stopped. */
    static void wake(MinecraftServer server) {
        HELD.clear();
        Map<UUID, Integer> woken = new HashMap<>();
        for (var e : WorldData.get(server).busy.entrySet()) {
            var entry = RosterStore.get(server).get(e.getKey());
            if (entry.isEmpty()) continue;
            if (woken.merge(entry.get().owner() == null ? new UUID(0, 0) : entry.get().owner(), 1, Integer::sum) > SettingsStore.SETTINGS.keepLoaded) continue;
            ServerLevel level = WorldData.level(server, e.getValue());
            if (level == null) continue;
            ChunkPos at = new ChunkPos(WorldData.pos(e.getValue()));
            level.getChunkSource().addRegionTicket(WAKE, at, 3, at);
            level.resetEmptyTime();
        }
    }
}
