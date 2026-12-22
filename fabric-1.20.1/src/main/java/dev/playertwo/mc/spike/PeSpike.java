package dev.playertwo.mc.spike;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.commands.Commands;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MobSpawnType;

/**
 * SPIKE ONLY (spike/playerengine, never merges): registers the PlayerEngine-driven entity and a
 * /pespike command surface (spawn / order / give / status) for the evaluation harness.
 * Loaded reflectively from PlayerTwoMod so other loader modules need no PlayerEngine dependency.
 */
public final class PeSpike {
    private PeSpike() {}

    public static void init() {
        PeEntity.TYPE = FabricEntityTypeBuilder.create(MobCategory.MISC, PeEntity::new)
                .dimensions(EntityDimensions.fixed(0.6f, 1.8f)).trackRangeBlocks(80).build();
        Registry.register(BuiltInRegistries.ENTITY_TYPE, new ResourceLocation("playertwo", "pe_companion"), PeEntity.TYPE);
        FabricDefaultAttributeRegistry.register(PeEntity.TYPE, PeEntity.attributes());
        CommandRegistrationCallback.EVENT.register((dispatcher, ctx, env) -> dispatcher.register(
                Commands.literal("pespike")
                        .then(Commands.literal("spawn")
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(c -> {
                                            ServerLevel level = c.getSource().getLevel();
                                            PeEntity e = PeEntity.TYPE.spawn(level,
                                                    new net.minecraft.core.BlockPos(
                                                            IntegerArgumentType.getInteger(c, "x"),
                                                            IntegerArgumentType.getInteger(c, "y"),
                                                            IntegerArgumentType.getInteger(c, "z")),
                                                    MobSpawnType.COMMAND);
                                            System.out.println("[pespike] spawned " + (e == null ? "FAILED" : e.getUUID()));
                                            return 1;
                                        })))))
                        .then(Commands.literal("order")
                                .then(Commands.argument("line", StringArgumentType.greedyString())
                                        .executes(c -> {
                                            PeEntity e = nearest(c.getSource().getLevel());
                                            if (e != null) e.order(StringArgumentType.getString(c, "line"));
                                            return 1;
                                        })))
                        .then(Commands.literal("give")
                                .then(Commands.argument("item", net.minecraft.commands.arguments.ResourceLocationArgument.id())
                                .then(Commands.argument("count", IntegerArgumentType.integer())
                                        .executes(c -> {
                                            PeEntity e = nearest(c.getSource().getLevel());
                                            if (e != null) e.give(net.minecraft.commands.arguments.ResourceLocationArgument.getId(c, "item").toString(),
                                                    IntegerArgumentType.getInteger(c, "count"));
                                            return 1;
                                        }))))
                        .then(Commands.literal("status").executes(c -> {
                            PeEntity e = nearest(c.getSource().getLevel());
                            String line = e == null ? "[pespike] status none" : e.statusLine();
                            System.out.println(line);
                            c.getSource().sendSystemMessage(Component.literal(line));
                            return 1;
                        }))));
        System.out.println("[pespike] PlayerEngine spike registered");
    }

    private static PeEntity nearest(ServerLevel level) {
        PeEntity best = null;
        for (var e : level.getEntities(PeEntity.TYPE, x -> true)) best = e;
        return best;
    }
}
