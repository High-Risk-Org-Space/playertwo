package dev.playertwo.mc;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

@Mod(PlayerTwoCommon.ID)
public final class PlayerTwoForge {
    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, PlayerTwoCommon.ID);
    private static final RegistryObject<EntityType<CompanionEntity>> COMPANION = ENTITIES.register("companion",
            () -> EntityType.Builder.of(CompanionEntity::new, MobCategory.MISC).sized(0.6f, 1.8f).clientTrackingRange(10).build("companion"));
    private static final DeferredRegister<net.minecraft.world.inventory.MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, PlayerTwoCommon.ID);
    private static final RegistryObject<net.minecraft.world.inventory.MenuType<CompanionMenu>> MENU = MENUS.register("companion",
            () -> { CompanionMenu.TYPE = net.minecraftforge.common.extensions.IForgeMenuType.create(
                    (id, inv, data) -> new CompanionMenu(id, inv)); return CompanionMenu.TYPE; });

    private static boolean serverRunning;

    public PlayerTwoForge() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        ENTITIES.register(modBus);
        MENUS.register(modBus);
        modBus.addListener(PlayerTwoForge::attributes);
        PlayerTwoCommon.init();
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e) -> { serverRunning = true; PlayerTwoCommon.serverStarted(e.getServer()); });
        MinecraftForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> { serverRunning = false; PlayerTwoCommon.serverStopped(); });
        // Fires after every datapack reload; the first load happens before the server is up, which ServerStartedEvent covers.
        MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent e) -> {
            if (serverRunning && e.getUpdateCause() == TagsUpdatedEvent.UpdateCause.SERVER_DATA_LOAD)
                PlayerTwoCommon.dataReloaded(net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer());
        });
        MinecraftForge.EVENT_BUS.addListener((ServerChatEvent e) -> PlayerTwoCommon.chat(e.getPlayer(), e.getRawText()));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickBlock e) -> {
            if (e.getHand() == net.minecraft.world.InteractionHand.MAIN_HAND && e.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp && PlayerTwoCommon.useBlock(sp, e.getPos())) e.setCanceled(true);
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> PlayerTwoCommon.commands(e.getDispatcher()));
        if (FMLEnvironment.dist == Dist.CLIENT) ForgeClient.init(modBus);
    }

    static EntityType<CompanionEntity> type() { CompanionEntity.TYPE = COMPANION.get(); return CompanionEntity.TYPE; }
    static net.minecraft.world.inventory.MenuType<CompanionMenu> menuType() { CompanionMenu.TYPE = MENU.get(); return CompanionMenu.TYPE; }

    private static void attributes(EntityAttributeCreationEvent e) { e.put(type(), CompanionEntity.attributes().build()); }
}
