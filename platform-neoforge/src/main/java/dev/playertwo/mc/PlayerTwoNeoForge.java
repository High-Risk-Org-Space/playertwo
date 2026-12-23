package dev.playertwo.mc;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod(PlayerTwoCommon.ID)
public final class PlayerTwoNeoForge {
    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE, PlayerTwoCommon.ID);
    private static final DeferredHolder<EntityType<?>, EntityType<CompanionEntity>> COMPANION = ENTITIES.register("companion",
            () -> EntityType.Builder.of(CompanionEntity::new, MobCategory.MISC).sized(0.6f, 1.8f).clientTrackingRange(10).build("companion"));
    private static final DeferredRegister<net.minecraft.world.inventory.MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, PlayerTwoCommon.ID);
    private static final DeferredHolder<net.minecraft.world.inventory.MenuType<?>, net.minecraft.world.inventory.MenuType<CompanionMenu>> MENU =
            MENUS.register("companion", () -> { CompanionMenu.TYPE = net.neoforged.neoforge.common.extensions.IMenuTypeExtension.create(
                    (id, inv, data) -> new CompanionMenu(id, inv)); return CompanionMenu.TYPE; });

    private static boolean serverRunning;

    public PlayerTwoNeoForge(IEventBus modBus) {
        ENTITIES.register(modBus);
        MENUS.register(modBus);
        modBus.addListener(PlayerTwoNeoForge::attributes);
        PlayerTwoCommon.init();
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> { serverRunning = true; PlayerTwoCommon.serverStarted(e.getServer()); });
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> { serverRunning = false; PlayerTwoCommon.serverStopped(); });
        // Fires after every datapack reload; the first load happens before the server is up, which ServerStartedEvent covers.
        NeoForge.EVENT_BUS.addListener((TagsUpdatedEvent e) -> {
            if (serverRunning && e.getUpdateCause() == TagsUpdatedEvent.UpdateCause.SERVER_DATA_LOAD)
                PlayerTwoCommon.dataReloaded(net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer());
        });
        NeoForge.EVENT_BUS.addListener((ServerChatEvent e) -> PlayerTwoCommon.chat(e.getPlayer(), e.getRawText()));
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock e) -> {
            if (e.getHand() == net.minecraft.world.InteractionHand.MAIN_HAND && e.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp && PlayerTwoCommon.useBlock(sp, e.getPos())) e.setCanceled(true);
        });
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> PlayerTwoCommon.commands(e.getDispatcher()));
        if (FMLEnvironment.dist == Dist.CLIENT) NeoForgeClient.init(modBus);
    }

    static EntityType<CompanionEntity> type() { CompanionEntity.TYPE = COMPANION.get(); return CompanionEntity.TYPE; }
    static net.minecraft.world.inventory.MenuType<CompanionMenu> menuType() { CompanionMenu.TYPE = MENU.get(); return CompanionMenu.TYPE; }

    private static void attributes(EntityAttributeCreationEvent e) { e.put(type(), CompanionEntity.attributes().build()); }
}
