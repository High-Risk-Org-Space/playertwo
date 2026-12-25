package dev.playertwo.mc;

import com.google.gson.*;
import dev.playertwo.core.storage.Storage;
import dev.playertwo.core.work.Orders;
import dev.playertwo.core.work.Pois;
import dev.playertwo.core.work.Spot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;

/**
 * What the running world's companions share, kept in the world folder (playertwo/data.json): each owner's work orders,
 * places and storage memory, the dead waiting to be revived, and which companions had work in hand.
 */
public final class WorldData {
    /** A companion that died: everything needed to bring it back. */
    record Grave(int number, UUID owner, Spot at, String items, String state) {}

    /** Stands in for "no owner" (spawned from the console). */
    private static final UUID NOBODY = new UUID(0, 0);

    private static MinecraftServer loadedFor;
    private static WorldData data = new WorldData();

    private final Map<UUID, Orders> orders = new HashMap<>();
    private final Map<UUID, Storage> storage = new HashMap<>();
    private final Map<UUID, Pois> pois = new HashMap<>();
    final List<Grave> graves = new ArrayList<>();
    final Map<UUID, Spot> busy = new HashMap<>();
    private boolean dirty;

    private static Path file(MinecraftServer s) { return s.getWorldPath(LevelResource.ROOT).resolve("playertwo").resolve("data.json"); }

    public static WorldData get(MinecraftServer server) {
        if (loadedFor != server) {
            loadedFor = server;
            data = new WorldData();
            try {
                if (Files.exists(file(server))) data.read(JsonParser.parseString(Files.readString(file(server))).getAsJsonObject());
            } catch (Exception e) { KnowledgeLoader.LOG.warn("Couldn't read companion data", e); TelemetrySender.error(server, "read companion data", e); }
        }
        return data;
    }

    /** Every marked place name in the loaded world, so telemetry can scrub them out of failure text. */
    static List<String> placeNames(MinecraftServer server) {
        if (server == null || loadedFor != server) return List.of();
        List<String> names = new ArrayList<>();
        for (Orders o : data.orders.values()) names.addAll(o.places().keySet());
        return names;
    }

    Orders orders(UUID owner) { return orders.computeIfAbsent(owner == null ? NOBODY : owner, u -> new Orders()); }
    /** POIs shared by all of an owner's companions (base/farm/ranch/mine/constructions). */
    public Pois pois(UUID owner) { return pois.computeIfAbsent(owner == null ? NOBODY : owner, u -> new Pois()); }
    public Storage storage(UUID owner) { return storage.computeIfAbsent(owner == null ? NOBODY : owner, u -> new Storage()); }

    public void changed() { dirty = true; }

    public static Spot spot(ServerLevel level, BlockPos p) { return new Spot(level.dimension().location().toString(), p.getX(), p.getY(), p.getZ()); }
    public static BlockPos pos(Spot s) { return new BlockPos(s.x(), s.y(), s.z()); }
    static boolean here(ServerLevel level, Spot s) { return level.dimension().location().toString().equals(s.dim()); }

    static ServerLevel level(MinecraftServer server, Spot s) {
        for (ServerLevel l : server.getAllLevels()) if (here(l, s)) return l;
        return null;
    }

    /** Write out if anything changed since the last time. */
    static void flush(MinecraftServer server) {
        WorldData d = get(server);
        if (!d.dirty) return;
        d.dirty = false;
        try {
            Files.createDirectories(file(server).getParent());
            Files.writeString(file(server), d.write().toString());
        } catch (Exception e) { KnowledgeLoader.LOG.warn("Couldn't save companion data", e); }
    }

    static void unload() { loadedFor = null; data = new WorldData(); }

    private JsonObject write() {
        JsonObject o = new JsonObject(), os = new JsonObject(), ss = new JsonObject(), bs = new JsonObject(), ps = new JsonObject();
        orders.forEach((k, v) -> os.add(k.toString(), v.toJson()));
        storage.forEach((k, v) -> ss.add(k.toString(), v.toJson()));
        busy.forEach((k, v) -> bs.add(k.toString(), v.toJson()));
        JsonArray gs = new JsonArray();
        for (Grave g : graves) {
            JsonObject x = new JsonObject();
            x.addProperty("number", g.number()); x.add("at", g.at().toJson()); x.addProperty("items", g.items()); x.addProperty("state", g.state());
            if (g.owner() != null) x.addProperty("owner", g.owner().toString());
            gs.add(x);
        }
        pois.forEach((k, v) -> ps.add(k.toString(), v.toJson()));
        o.add("orders", os); o.add("storage", ss); o.add("busy", bs); o.add("graves", gs); o.add("pois", ps);
        return o;
    }

    private void read(JsonObject o) {
        if (o.has("orders")) o.getAsJsonObject("orders").entrySet().forEach(e -> orders.put(UUID.fromString(e.getKey()), Orders.fromJson(e.getValue().getAsJsonObject())));
        if (o.has("storage")) o.getAsJsonObject("storage").entrySet().forEach(e -> storage.put(UUID.fromString(e.getKey()), Storage.fromJson(e.getValue().getAsJsonObject())));
        if (o.has("pois")) o.getAsJsonObject("pois").entrySet().forEach(e -> pois.put(UUID.fromString(e.getKey()), Pois.fromJson(e.getValue().getAsJsonArray())));
        if (o.has("busy")) o.getAsJsonObject("busy").entrySet().forEach(e -> busy.put(UUID.fromString(e.getKey()), Spot.fromJson(e.getValue().getAsJsonObject())));
        if (o.has("graves")) for (JsonElement e : o.getAsJsonArray("graves")) {
            JsonObject x = e.getAsJsonObject();
            graves.add(new Grave(x.get("number").getAsInt(), x.has("owner") ? UUID.fromString(x.get("owner").getAsString()) : null,
                    Spot.fromJson(x.getAsJsonObject("at")), x.get("items").getAsString(), x.get("state").getAsString()));
        }
    }
}
