package dev.playertwo.mc;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.GoalBlock;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.onyxstudios.cca.api.v3.entity.EntityComponentFactoryRegistry;
import dev.onyxstudios.cca.api.v3.entity.EntityComponentInitializer;
import dev.onyxstudios.cca.api.v3.world.WorldComponentFactoryRegistry;
import dev.onyxstudios.cca.api.v3.world.WorldComponentInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * SPIKE ONLY (spike/automatone-nav, never merges without an adoption decision):
 * Automatone 0.11.0 as a Gradle dependency, wired to CompanionEntity, to benchmark
 * server-side Baritone navigation against our own. Upstream ships quilt.mod.json
 * only, so its entrypoints/mixins do not self-register under Fabric loader; this
 * class registers the CCA components AutomatoneComponents would, plus a goto
 * command for the scenario harness. No Automatone source is vendored.
 *
 * Fair-race upgrade (spike/nav-fair-race-automatone): precise state, per-tick
 * FAIRTRACE lines (pos/rotation/velocity/pathing/inventory/nearby block
 * changes, all observed externally from our own entity, no Automatone
 * internals), and a deterministic arena block hash. Benchmark only.
 */
public final class AutomatoneSpike implements ModInitializer, EntityComponentInitializer, WorldComponentInitializer {
    private static volatile boolean tracing = false;
    private static final Map<BlockPos, String> lastBlocks = new HashMap<>();

    @Override
    public void registerEntityComponentFactories(EntityComponentFactoryRegistry registry) {
        // AutomatoneComponents (entrypoint in the repackaged jar) registers the
        // upstream components; add IBaritone for our mob (upstream: players only).
        registry.registerFor(CompanionEntity.class, IBaritone.KEY, BaritoneAPI.getProvider().componentFactory());
    }

    @Override
    public void registerWorldComponentFactories(WorldComponentFactoryRegistry registry) {
        // World components come from AutomatoneComponents' entrypoint.
    }

    @Override
    public void onInitialize() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (!tracing) return;
            for (ServerLevel level : server.getAllLevels())
                for (CompanionEntity e : companions(level)) traceTick(level, e);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, ctx, env) -> dispatcher.register(
                Commands.literal("automatone")
                        .then(Commands.literal("goto")
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                                        .executes(c -> {
                                                            BlockPos to = new BlockPos(
                                                                    IntegerArgumentType.getInteger(c, "x"),
                                                                    IntegerArgumentType.getInteger(c, "y"),
                                                                    IntegerArgumentType.getInteger(c, "z"));
                                                            return gotoAll(c.getSource().getLevel(), to,
                                                                    msg -> c.getSource().sendSuccess(() -> Component.literal(msg), true));
                                                        })))))
                        .then(Commands.literal("stop").executes(c -> {
                            for (CompanionEntity e : companions(c.getSource().getLevel())) {
                                IBaritone b = IBaritone.KEY.get(e);
                                if (b != null) b.getPathingBehavior().cancelEverything();
                            }
                            c.getSource().sendSuccess(() -> Component.literal("automatone: stopped"), true);
                            return 1;
                        }))
                        .then(Commands.literal("trace")
                                .then(Commands.literal("on").executes(c -> {
                                    lastBlocks.clear(); tracing = true;
                                    c.getSource().sendSuccess(() -> Component.literal("automatone: trace on"), true);
                                    return 1;
                                }))
                                .then(Commands.literal("off").executes(c -> {
                                    tracing = false;
                                    c.getSource().sendSuccess(() -> Component.literal("automatone: trace off"), true);
                                    return 1;
                                })))
                        .then(Commands.literal("state").executes(c -> {
                            for (CompanionEntity e : companions(c.getSource().getLevel())) {
                                String s = stateOf(e);
                                c.getSource().sendSuccess(() -> Component.literal("automatone: state " + s), true);
                            }
                            return 1;
                        }))
                        .then(Commands.literal("hash")
                                .then(Commands.argument("x1", IntegerArgumentType.integer())
                                .then(Commands.argument("y1", IntegerArgumentType.integer())
                                .then(Commands.argument("z1", IntegerArgumentType.integer())
                                .then(Commands.argument("x2", IntegerArgumentType.integer())
                                .then(Commands.argument("y2", IntegerArgumentType.integer())
                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                        .executes(c -> {
                                            String s = arenaHash(c.getSource().getLevel(),
                                                    IntegerArgumentType.getInteger(c, "x1"), IntegerArgumentType.getInteger(c, "y1"),
                                                    IntegerArgumentType.getInteger(c, "z1"), IntegerArgumentType.getInteger(c, "x2"),
                                                    IntegerArgumentType.getInteger(c, "y2"), IntegerArgumentType.getInteger(c, "z2"));
                                            c.getSource().sendSuccess(() -> Component.literal("automatone: " + s), true);
                                            return 1;
                                        }))))))))
                        .then(Commands.literal("status").executes(c -> {
                            for (CompanionEntity e : companions(c.getSource().getLevel())) {
                                IBaritone b = IBaritone.KEY.get(e);
                                String s = b == null ? "no component"
                                        : "pathing=" + b.getPathingBehavior().isPathing()
                                        + " goal=" + b.getPathingBehavior().getGoal()
                                        + " pos=" + e.blockPosition();
                                c.getSource().sendSuccess(() -> Component.literal("automatone: " + s), true);
                            }
                            return 1;
                        }))));
    }

    private static String invOf(CompanionEntity e) {
        Map<String, Integer> counts = new TreeMap<>();
        for (int i = 0; i < e.inventory.getContainerSize(); i++) {
            ItemStack s = e.inventory.getItem(i);
            if (!s.isEmpty())
                counts.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), s.getCount(), Integer::sum);
        }
        StringBuilder sb = new StringBuilder();
        counts.forEach((k, v) -> { if (sb.length() > 0) sb.append(','); sb.append(k).append(':').append(v); });
        return sb.length() == 0 ? "empty" : sb.toString();
    }

    private static String stateOf(CompanionEntity e) {
        return String.format(java.util.Locale.ROOT,
                "pos=%.4f,%.4f,%.4f cell=%d,%d,%d yaw=%.2f pitch=%.2f health=%.1f inv=%s",
                e.getX(), e.getY(), e.getZ(),
                e.blockPosition().getX(), e.blockPosition().getY(), e.blockPosition().getZ(),
                e.getYRot(), e.getXRot(), e.getHealth(), invOf(e));
    }

    /** One FAIRTRACE line per tick: external observation only (entity state +
     *  block changes within +-2 x/z, -1..+2 y of the entity cell). A block
     *  entering the scan box as the entity moves is not a change; only a
     *  position present in both ticks with a different block id counts, which
     *  is the dig/place proxy (water flow / gravity would also register). */
    private static void traceTick(ServerLevel level, CompanionEntity e) {
        BlockPos cell = e.blockPosition();
        Map<BlockPos, String> now = new HashMap<>();
        StringBuilder changes = new StringBuilder();
        for (int dx = -2; dx <= 2; dx++) for (int dy = -1; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) {
            BlockPos p = cell.offset(dx, dy, dz);
            String id = BuiltInRegistries.BLOCK.getKey(level.getBlockState(p).getBlock()).toString();
            now.put(p, id);
            String prev = lastBlocks.get(p);
            if (prev != null && !prev.equals(id)) {
                if (changes.length() > 0) changes.append(';');
                changes.append(p.getX()).append(',').append(p.getY()).append(',').append(p.getZ())
                        .append(':').append(prev).append('>').append(id);
                System.out.printf(java.util.Locale.ROOT, "[navblock] tick=%d at %d,%d,%d %s->%s%n",
                        level.getGameTime(), p.getX(), p.getY(), p.getZ(), prev, id);
            }
        }
        lastBlocks.clear(); lastBlocks.putAll(now);
        IBaritone b = IBaritone.KEY.get(e);
        System.out.printf(java.util.Locale.ROOT, "[navtrace] tick=%d pos=%.4f,%.4f,%.4f water=%d%n",
                level.getGameTime(), e.getX(), e.getY(), e.getZ(), e.isInWater() ? 1 : 0);
        System.out.printf(java.util.Locale.ROOT,
                "FAIRTRACE tick=%d pos=%.4f,%.4f,%.4f cell=%d,%d,%d yaw=%.2f pitch=%.2f "
                        + "vel=%.4f,%.4f,%.4f ground=%s pathing=%s inv=%s changes=[%s]%n",
                level.getGameTime(), e.getX(), e.getY(), e.getZ(),
                cell.getX(), cell.getY(), cell.getZ(), e.getYRot(), e.getXRot(),
                e.getDeltaMovement().x, e.getDeltaMovement().y, e.getDeltaMovement().z,
                e.onGround(), b != null && b.getPathingBehavior().isPathing(),
                invOf(e), changes);
    }

    /** SHA-256 over "x,y,z,blockid\n" for every non-air block in the region,
     *  iterated x then y then z: deterministic arena identity. */
    private static String arenaHash(ServerLevel level, int x1, int y1, int z1, int x2, int y2, int z2) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long nonAir = 0;
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++)
                    for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                        p.set(x, y, z);
                        var state = level.getBlockState(p);
                        if (state.isAir()) continue;
                        nonAir++;
                        md.update((x + "," + y + "," + z + ","
                                + BuiltInRegistries.BLOCK.getKey(state.getBlock()) + "\n")
                                .getBytes(StandardCharsets.UTF_8));
                    }
            return "hash=" + HexFormat.of().formatHex(md.digest()) + " nonair=" + nonAir
                    + " region=" + x1 + "," + y1 + "," + z1 + ".." + x2 + "," + y2 + "," + z2;
        } catch (Exception ex) {
            return "hash=ERROR " + ex;
        }
    }

    private static List<CompanionEntity> companions(ServerLevel level) {
        // Entity-type index, NOT a huge-AABB scan: the latter per tick (trace)
        // dropped the server to ~7 TPS in run 51241455123.
        return level.getEntities(CompanionEntity.TYPE, e -> true).stream()
                .map(e -> (CompanionEntity) e).toList();
    }

    private static int gotoAll(ServerLevel level, BlockPos to, java.util.function.Consumer<String> reply) {
        int n = 0;
        for (CompanionEntity e : companions(level)) {
            IBaritone b = IBaritone.KEY.get(e);
            if (b == null) { reply.accept("automatone: no component on companion at " + e.blockPosition()); continue; }
            b.settings().allowBreak.set(true);
            b.settings().allowPlace.set(true);
            b.settings().allowInventory.set(true);
            b.settings().allowSprint.set(true);
            System.out.printf(java.util.Locale.ROOT, "[automatone] order-tick=%d%n", level.getGameTime());
            b.getCustomGoalProcess().setGoalAndPath(new GoalBlock(to));
            reply.accept("automatone: goto " + to + " from " + e.blockPosition());
            n++;
        }
        if (n == 0) reply.accept("automatone: no companion found");
        return n;
    }
}
