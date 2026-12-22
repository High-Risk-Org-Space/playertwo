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
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * SPIKE ONLY (spike/automatone-nav, never merges without an adoption decision):
 * Automatone 0.11.0 as a Gradle dependency, wired to CompanionEntity, to benchmark
 * server-side Baritone navigation against our own. Upstream ships quilt.mod.json
 * only, so its entrypoints/mixins do not self-register under Fabric loader; this
 * class registers the CCA components AutomatoneComponents would, plus a goto
 * command for the scenario harness. No Automatone source is vendored.
 */
public final class AutomatoneSpike implements ModInitializer, EntityComponentInitializer, WorldComponentInitializer {
    @Override
    public void registerEntityComponentFactories(EntityComponentFactoryRegistry registry) {
        // Upstream registration (players get IBaritone), plus IBaritone for our mob.
        new baritone.AutomatoneComponents().registerEntityComponentFactories(registry);
        registry.registerFor(CompanionEntity.class, IBaritone.KEY, BaritoneAPI.getProvider().componentFactory());
    }

    @Override
    public void registerWorldComponentFactories(WorldComponentFactoryRegistry registry) {
        new baritone.AutomatoneComponents().registerWorldComponentFactories(registry);
    }

    @Override
    public void onInitialize() {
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

    private static List<CompanionEntity> companions(ServerLevel level) {
        return level.getEntitiesOfClass(CompanionEntity.class, new AABB(-30000000, -2048, -30000000, 30000000, 2048, 30000000));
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
            b.getCustomGoalProcess().setGoalAndPath(new GoalBlock(to));
            reply.accept("automatone: goto " + to + " from " + e.blockPosition());
            n++;
        }
        if (n == 0) reply.accept("automatone: no companion found");
        return n;
    }
}
