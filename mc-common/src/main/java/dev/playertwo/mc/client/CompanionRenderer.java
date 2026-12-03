package dev.playertwo.mc.client;

import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.Compat;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.resources.ResourceLocation;

/** Renders the companion with the player model and one of 16 original generated skins, picked from its UUID so each companion keeps its own look. */
public final class CompanionRenderer extends HumanoidMobRenderer<CompanionEntity, HumanoidModel<CompanionEntity>> {
    private static final ResourceLocation[] SKINS = new ResourceLocation[16];
    static { for (int i = 0; i < SKINS.length; i++) SKINS[i] = Compat.id("playertwo", "textures/entity/companion_" + i + ".png"); }

    public CompanionRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new HumanoidModel<>(ctx.bakeLayer(ModelLayers.PLAYER)), 0.5f);
    }

    @Override
    public ResourceLocation getTextureLocation(CompanionEntity e) { return SKINS[Math.floorMod(e.skin() > 0 ? e.skin() - 1 : e.getUUID().hashCode(), SKINS.length)]; }
}
