package dev.playertwo.mc;

import com.mojang.blaze3d.platform.InputConstants;
import dev.playertwo.mc.client.CompanionRenderer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;

/** Only loaded on the physical client. */
final class ForgeClient {
    private ForgeClient() {}

    /** With JEI installed: pressed over an item, asks the companion to get one (a stack with shift). */
    private static final KeyMapping ASK = new KeyMapping("key.playertwo.ask", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.playertwo");

    static void init(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterRenderers e) -> e.registerEntityRenderer(PlayerTwoForge.type(), CompanionRenderer::new));
        modBus.addListener((net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent e) -> e.enqueueWork(() ->
                net.minecraft.client.gui.screens.MenuScreens.register(PlayerTwoForge.menuType(), dev.playertwo.mc.client.CompanionScreen::new)));
        if (!ModList.get().isLoaded("jei")) return;
        modBus.addListener((RegisterKeyMappingsEvent e) -> e.register(ASK));
        MinecraftForge.EVENT_BUS.addListener((ScreenEvent.KeyPressed.Post e) -> {
            var player = Minecraft.getInstance().player;
            if (player == null || !ASK.isActiveAndMatches(InputConstants.getKey(e.getKeyCode(), e.getScanCode()))) return;
            ItemStack item = JeiAsk.hovered();
            if (item.isEmpty()) return;
            int n = net.minecraft.client.gui.screens.Screen.hasShiftDown() ? item.getMaxStackSize() : 1;
            player.connection.sendCommand("companion tell get " + n + " " + BuiltInRegistries.ITEM.getKey(item.getItem()));
            e.setCanceled(true);
        });
    }
}
