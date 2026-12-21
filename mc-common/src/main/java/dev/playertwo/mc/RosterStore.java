package dev.playertwo.mc;

import com.google.gson.JsonParser;
import dev.playertwo.core.brain.Roster;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** The roster of the running world, saved inside the world folder (playertwo/roster.json). */
final class RosterStore {
    private RosterStore() {}

    private static MinecraftServer loadedFor;
    private static Roster roster = new Roster();

    private static Path file(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("playertwo").resolve("roster.json");
    }

    static Roster get(MinecraftServer server) {
        if (loadedFor != server) {
            loadedFor = server;
            roster = new Roster();
            try {
                if (Files.exists(file(server))) roster = Roster.fromJson(JsonParser.parseString(Files.readString(file(server))).getAsJsonObject());
            } catch (Exception e) { org.slf4j.LoggerFactory.getLogger("playertwo").warn("Couldn't read the companion roster", e); }
        }
        return roster;
    }

    private static void save(MinecraftServer server) {
        try {
            Files.createDirectories(file(server).getParent());
            Files.writeString(file(server), get(server).toJson().toString());
        } catch (Exception e) { org.slf4j.LoggerFactory.getLogger("playertwo").warn("Couldn't save the companion roster", e); }
    }

    /** Record where a companion is; its number comes from the roster, or on first sight from its name. */
    static void track(CompanionEntity c) {
        if (!(c.level() instanceof ServerLevel level) || !c.isAlive()) return;
        var server = level.getServer();
        var known = get(server).get(c.getUUID());
        int number = known.map(Roster.Entry::number).orElseGet(() -> {
            int named = CompanionEntity.numberIn(c.getName().getString());
            boolean taken = get(server).all().stream().anyMatch(e -> e.number() == named);
            return named >= 2 && !taken ? named : get(server).nextNumber(java.util.List.of());
        });
        int shown = CompanionEntity.numberIn(c.getName().getString());
        if (shown != 0 && shown != number) c.setCustomName(net.minecraft.network.chat.Component.literal(CompanionEntity.nameFor(number))); // a duplicate from before the roster
        var p = c.blockPosition();
        if (get(server).put(new Roster.Entry(c.getUUID(), number, c.ownerId(), level.dimension().location().toString(), p.getX(), p.getY(), p.getZ())))
            save(server);
    }

    /**
     * A dimension change recreates the entity, possibly under a new UUID: the roster entry (number and
     * owner included) moves to the new entity in its new dimension, instead of the old entry lingering
     * and the recreated companion being renumbered as a duplicate on its next track.
     */
    static void transfer(CompanionEntity oldC, CompanionEntity newC) {
        if (!(newC.level() instanceof ServerLevel level)) return;
        var server = level.getServer();
        var known = get(server).get(oldC.getUUID());
        int number = known.map(Roster.Entry::number).orElseGet(() -> {
            int named = CompanionEntity.numberIn(newC.getName().getString());
            return named >= 2 ? named : get(server).nextNumber(java.util.List.of());
        });
        if (!oldC.getUUID().equals(newC.getUUID())) get(server).remove(oldC.getUUID());
        var p = newC.blockPosition();
        get(server).put(new Roster.Entry(newC.getUUID(), number, newC.ownerId(),
                level.dimension().location().toString(), p.getX(), p.getY(), p.getZ()));
        save(server);
    }

    /**
     * A respawned/revived companion keeps its number and name. The dead entity's roster entry
     * may still be present when the new entity first tracks (removal is deferred), and plain
     * track() then sees the number as taken and renumbers it -- "Player Two" came back as
     * "Player 3" and orders addressed to p2 were never delivered (diamond run 50648254686).
     */
    static void adopt(CompanionEntity c, int number) {
        if (!(c.level() instanceof ServerLevel level)) return;
        var server = level.getServer();
        get(server).all().stream().filter(e -> e.number() == number && !e.id().equals(c.getUUID()))
                .forEach(e -> get(server).remove(e.id()));
        c.setCustomName(net.minecraft.network.chat.Component.literal(CompanionEntity.nameFor(number)));
        var p = c.blockPosition();
        get(server).put(new Roster.Entry(c.getUUID(), number, c.ownerId(),
                level.dimension().location().toString(), p.getX(), p.getY(), p.getZ()));
        save(server);
    }

    static void forget(MinecraftServer server, UUID id) {
        if (get(server).remove(id)) save(server);
    }

    static void forget(CompanionEntity c) {
        if (c.level() instanceof ServerLevel level && get(level.getServer()).remove(c.getUUID())) save(level.getServer());
    }

    /** The loaded entity for an entry, in whichever dimension, or null. */
    static CompanionEntity loaded(MinecraftServer server, Roster.Entry entry) {
        for (ServerLevel l : server.getAllLevels())
            if (l.getEntity(entry.id()) instanceof CompanionEntity c && c.isAlive()) return c;
        return null;
    }
}
