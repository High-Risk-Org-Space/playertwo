package dev.playertwo.mc;

import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * Keeps the chunks around a working companion loaded, for at most a set number per owner. The tickets expire by
 * themselves unless renewed, so nothing is left loaded behind and nothing is written into the world.
 * <p>
 * The radius is in FULL chunks: a region ticket's level is {@code FULL - radius} at its centre and rises by one
 * per chunk out, so radius 2 makes only the centre chunk entity-ticking and a companion walking east froze the
 * moment it crossed into the next chunk, before its next renewal could move the ticket (found by the exploration
 * scenarios, which walk beyond the forceloaded arena). Radius 3 keeps the neighbouring chunks entity-ticking too.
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
        level.getChunkSource().addRegionTicket(TICKET, at, 3, at);
        return true;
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
        level.getChunkSource().addRegionTicket(TICKET, ahead, 3, ahead);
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
        }
    }
}
