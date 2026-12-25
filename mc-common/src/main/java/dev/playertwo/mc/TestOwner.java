package dev.playertwo.mc;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;

/**
 * Test harness only (registered behind TickSprint.testMode(), like /companion dismissnearest):
 * the scenario server has no player, and follow/come need an owner ServerPlayer to walk to.
 * "bind" puts a connection-less fake owner at the command position and makes the nearest
 * companion belong to it; "move" moves that owner (across dimensions too) so a scenario can
 * walk the owner away, across water or through a portal. Never enabled on a real server.
 */
final class TestOwner {
    private TestOwner() {}

    private static final Map<UUID, ServerPlayer> OWNERS = new HashMap<>();
    private static int serial = 0;

    static CompanionEntity nearest(ServerLevel level, BlockPos at) {
        return level.getEntities(CompanionEntity.TYPE, e -> true).stream()
                .min(java.util.Comparator.comparingDouble(e -> e.blockPosition().distSqr(at))).orElse(null);
    }

    static String bind(ServerLevel level, BlockPos at) throws ReflectiveOperationException {
        CompanionEntity c = nearest(level, at);
        if (c == null) return "TESTOWNER no companion";
        ServerPlayer old = OWNERS.remove(c.getUUID());
        if (old != null) old.server.getPlayerList().remove(old);
        ServerPlayer p = create(level, at);
        c.setOwnerId(p.getUUID());
        OWNERS.put(c.getUUID(), p);
        return "TESTOWNER bound " + p.getGameProfile().getName() + " at " + at.toShortString();
    }

    static String move(ServerLevel level, BlockPos at) {
        CompanionEntity c = nearest(level, at);
        ServerPlayer p = c == null ? null : OWNERS.get(c.getUUID());
        if (p == null) {
            // The companion may have followed into another dimension: fall back to the only owner.
            if (OWNERS.size() == 1) p = OWNERS.values().iterator().next();
            else return "TESTOWNER no owner";
        }
        p.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, p.getYRot(), p.getXRot());
        return "TESTOWNER moved to " + level.dimension().location() + " " + at.toShortString();
    }

    private static ServerPlayer create(ServerLevel level, BlockPos at) throws ReflectiveOperationException {
        var server = level.getServer();
        GameProfile profile = new GameProfile(UUID.randomUUID(), "P2Owner" + (++serial));
        ServerPlayer p;
        try {
            Class<?> info = Class.forName("net.minecraft.server.level.ClientInformation");
            Constructor<ServerPlayer> ctor = ServerPlayer.class.getConstructor(
                    server.getClass().getSuperclass() != null ? net.minecraft.server.MinecraftServer.class : net.minecraft.server.MinecraftServer.class,
                    ServerLevel.class, GameProfile.class, info);
            p = ctor.newInstance(server, level, profile, info.getMethod("createDefault").invoke(null));
        } catch (NoSuchMethodException | ClassNotFoundException e) {
            Constructor<ServerPlayer> ctor = ServerPlayer.class.getConstructor(
                    net.minecraft.server.MinecraftServer.class, ServerLevel.class, GameProfile.class);
            p = ctor.newInstance(server, level, profile);
        }
        p.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        PlayerList list = server.getPlayerList();
        boolean placed = false;
        for (var m : PlayerList.class.getMethods()) {
            if (!m.getName().equals("placeNewPlayer")) continue;
            if (m.getParameterCount() == 3) {
                Class<?> cookie = m.getParameterTypes()[2];
                Object ck = cookie.getConstructor(GameProfile.class, int.class,
                        Class.forName("net.minecraft.server.level.ClientInformation"), boolean.class)
                        .newInstance(profile, 0, Class.forName("net.minecraft.server.level.ClientInformation").getMethod("createDefault").invoke(null), false);
                m.invoke(list, connection, p, ck);
            } else {
                m.invoke(list, connection, p);
            }
            placed = true;
            break;
        }
        if (!placed) {
            ServerGamePacketListenerImpl listener = null;
            throw new IllegalStateException("no placeNewPlayer " + listener);
        }
        p.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        return p;
    }
}
