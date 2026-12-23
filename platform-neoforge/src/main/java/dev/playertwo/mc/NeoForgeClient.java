package dev.playertwo.mc;

import dev.playertwo.mc.client.CompanionRenderer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/** Only loaded on the physical client. */
final class NeoForgeClient {
    private NeoForgeClient() {}

    static void init(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterRenderers e) -> e.registerEntityRenderer(PlayerTwoNeoForge.type(), CompanionRenderer::new));
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterMenuScreensEvent e) ->
                e.register(PlayerTwoNeoForge.menuType(), dev.playertwo.mc.client.CompanionScreen::new));
    }
}
