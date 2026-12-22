package dev.playertwo.mc;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.MobCategory;

public final class PlayerTwoMod implements ModInitializer {
    @Override
    public void onInitialize() {
        CompanionEntity.TYPE = FabricEntityTypeBuilder.create(MobCategory.MISC, CompanionEntity::new)
                .dimensions(EntityDimensions.fixed(0.6f, 1.8f)).trackRangeBlocks(80).build();
        Registry.register(BuiltInRegistries.ENTITY_TYPE, Compat.id(PlayerTwoCommon.ID, "companion"), CompanionEntity.TYPE);
        FabricDefaultAttributeRegistry.register(CompanionEntity.TYPE, CompanionEntity.attributes());

        PlayerTwoCommon.init();
        ServerLifecycleEvents.SERVER_STARTED.register(PlayerTwoCommon::serverStarted);
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, rm, ok) -> { if (ok) PlayerTwoCommon.dataReloaded(server); });
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> PlayerTwoCommon.serverStopped());
        ServerMessageEvents.CHAT_MESSAGE.register((msg, sender, params) -> PlayerTwoCommon.chat(sender, msg.signedContent()));
        net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register((player, world, hand, hit) ->
                hand == net.minecraft.world.InteractionHand.MAIN_HAND && player instanceof net.minecraft.server.level.ServerPlayer sp && PlayerTwoCommon.useBlock(sp, hit.getBlockPos())
                        ? net.minecraft.world.InteractionResult.SUCCESS : net.minecraft.world.InteractionResult.PASS);
        CommandRegistrationCallback.EVENT.register((d, ctx, env) -> PlayerTwoCommon.commands(d));
        // SPIKE ONLY (spike/playerengine): reflective so modules without the PlayerEngine dependency still build.
        try {
            Class.forName("dev.playertwo.mc.spike.PeSpike").getMethod("init").invoke(null);
        } catch (ClassNotFoundException ignored) {
        } catch (Exception e) { throw new RuntimeException("PlayerEngine spike init failed", e); }
    }
}
