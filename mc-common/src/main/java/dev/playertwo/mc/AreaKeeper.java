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
 * <p>The work ticket never expires on a timer: adding an equal ticket again is a no-op in
 * the distance manager and does not refresh its timeout, so a companion working beyond every
 * forceloaded area froze when the first ticket expired 100 ticks in and its chunk unloaded
 * before the next renewal could land (iron segment run 50606150963, frozen at 12,54,-129
 * for the rest of the milestone cap while the server spun 1.7M empty ticks; foundation run
 * 50608354141 froze the same way at 104,70,144). Instead the ticket is removed explicitly
 * when the companion moves to another chunk or stops working, so at most one area per
 * companion is ever held.
 *
 * <p>Every renewal also resets the level's idle timer: a dimension with no player in it stops ticking
 * entities entirely after 300 ticks, tickets or not, so a companion working (or waiting out a portal
 * cooldown) in the nether would freeze mid-task about fifteen seconds after the last player left.
 */
final class AreaKeeper {
    private AreaKeeper() {}

    private static final TicketType<ChunkPos> TICKET = TicketType.create("playertwo", Comparator.comparingLong(ChunkPos::toLong), 0); // no timeout: removed on move/release
    /** After a restart a companion with work in hand gets this long to load and take over renewing. */
    private static final TicketType<ChunkPos> WAKE = TicketType.create("playertwo_wake", Comparator.comparingLong(ChunkPos::toLong), 600);
    /**
     * Work ticket radius in FULL chunks: level is {@code 33 - radius} at centre and +1 per
     * chunk out, so radius 3 only entity-ticks distance <= 1 (3x3 chunks). Ranged combat
     * (ghasts/bosses at 16-28+ blocks) routinely puts the prey and fired arrows at chunk
     * distance 2, where they froze in mid-air at level 32 (ghast runs 51865214227 & 51932747634).
     * Radius 4 keeps 5x5 chunks entity-ticking (level <= 31 through distance 2).
     */
    private static final int WORK_TICKET_RADIUS = 4;

    /** owner -> companion -> last renewal (game time). */
    private static final Map<UUID, Map<UUID, Long>> HELD = new HashMap<>();
    /** companion -> chunk its work ticket currently holds. */
    private static final Map<UUID, ChunkPos> HELD_AT = new HashMap<>();

    /** Call every 20 ticks while busy; false if the owner's allowance is used up by other companions. */
    static boolean keep(CompanionEntity c) {
        ServerLevel level = (ServerLevel) c.level();
        long now = level.getServer().getTickCount();
        var mine = HELD.computeIfAbsent(c.ownerId() == null ? new UUID(0, 0) : c.ownerId(), u -> new HashMap<>());
        mine.values().removeIf(t -> now - t > 100);
        if (!mine.containsKey(c.getUUID()) && mine.size() >= SettingsStore.SETTINGS.keepLoaded) return false;
        mine.put(c.getUUID(), now);
        ChunkPos at = c.chunkPosition();
        ChunkPos was = HELD_AT.put(c.getUUID(), at);
        if (was != null && !was.equals(at)) level.getChunkSource().removeRegionTicket(TICKET, was, WORK_TICKET_RADIUS, was);
        level.getChunkSource().addRegionTicket(TICKET, at, WORK_TICKET_RADIUS, at);
        level.resetEmptyTime();
        randomTickAround(c, level, at);
        return true;
    }

    /**
     * A companion is another player: where no real player is near, its presence
     * must random-tick the area it works in, or crops it plants never ripen,
     * leaves never decay and fire never spreads around it (wheat age 0 for
     * 3600 ticks at randomTickSpeed 2000, light 11, run 51587586437 -- loaded
     * and entity-ticking chunks alone do not random-tick). Same derivation as
     * vanilla tickChunk: gamerule picks per randomly-ticking section, capped
     * for cost; skipped entirely when a player is within simulation range,
     * where vanilla already does this.
     */
    private static net.minecraft.world.level.GameRules.Key<net.minecraft.world.level.GameRules.IntegerValue> randomTickKey;

    /** The randomTickSpeed rule key, found by its registered id (constant name varies by mapping/version). */
    @SuppressWarnings("unchecked")
    private static int randomTickSpeed(ServerLevel level) {
        try {
            if (randomTickKey == null)
                for (var f : net.minecraft.world.level.GameRules.class.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof net.minecraft.world.level.GameRules.Key<?> key
                            && key.toString().contains("randomTickSpeed"))
                        randomTickKey = (net.minecraft.world.level.GameRules.Key<net.minecraft.world.level.GameRules.IntegerValue>) key;
                }
            return randomTickKey == null ? 3 : level.getGameRules().getInt(randomTickKey);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return 3; // vanilla default
        }
    }

    private static void randomTickAround(CompanionEntity c, ServerLevel level, ChunkPos at) {
        for (var player : level.players())
            if (player.distanceToSqr(c) < 160.0 * 160.0) return;
        int speed = randomTickSpeed(level);
        if (speed <= 0) return;
        int picks = Math.min(speed, 128) * 20; // keep() runs every 20 ticks
        var pos = new BlockPos.MutableBlockPos();
        for (int cx = at.x - 1; cx <= at.x + 1; cx++) for (int cz = at.z - 1; cz <= at.z + 1; cz++) {
            if (!level.hasChunk(cx, cz)) continue;
            var chunk = level.getChunk(cx, cz);
            var sections = chunk.getSections();
            for (int i = 0; i < sections.length; i++) {
                if (!sections[i].isRandomlyTicking()) continue;
                int baseY = level.getMinBuildHeight() + i * 16;
                for (int n = 0; n < picks; n++) {
                    pos.set(cx * 16 + level.random.nextInt(16), baseY + level.random.nextInt(16),
                            cz * 16 + level.random.nextInt(16));
                    var state = level.getBlockState(pos);
                    if (state.isRandomlyTicking()) state.randomTick(level, pos.immutable(), level.random);
                }
            }
        }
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
    /**
     * An order just landed on a companion that may be standing in an unloaded chunk far from
     * any player (between milestones it idles, its work ticket is released, the chunk unloads,
     * and the entity stops ticking entirely): wake its chunk so the order can actually run.
     * Diamond gear run 50747876313 froze this way at the surface for the whole 1080 s cap
     * while the server spun empty ticks; entity tickCount never advanced past the order.
     */
    static void wakeHere(CompanionEntity c) { keepHere(c); }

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

    /** Work done: let the held area go. */
    static void release(CompanionEntity c) {
        ChunkPos was = HELD_AT.remove(c.getUUID());
        if (was != null) ((ServerLevel) c.level()).getChunkSource().removeRegionTicket(TICKET, was, WORK_TICKET_RADIUS, was);
        var mine = HELD.get(c.ownerId() == null ? new UUID(0, 0) : c.ownerId());
        if (mine != null) mine.remove(c.getUUID());
    }

    /** The companion was recreated in another dimension under a new entity id: its allowance follows it. */
    static void transfer(CompanionEntity old, UUID newId) {
        release(old); // the old dimension's area is let go; keep() takes the new one
        var mine = HELD.computeIfAbsent(old.ownerId() == null ? new UUID(0, 0) : old.ownerId(), u -> new HashMap<>());
        mine.put(newId, (long) old.level().getServer().getTickCount());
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
        refresh(level, WAKE, ahead); // expiring: the way ahead is a guess, not an area held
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
