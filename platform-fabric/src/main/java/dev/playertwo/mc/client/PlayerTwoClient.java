package dev.playertwo.mc.client;

import dev.playertwo.mc.CompanionEntity;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;

public final class PlayerTwoClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(CompanionEntity.TYPE, CompanionRenderer::new);
        net.minecraft.client.gui.screens.MenuScreens.register(dev.playertwo.mc.CompanionMenu.TYPE, CompanionScreen::new);
    }
}
