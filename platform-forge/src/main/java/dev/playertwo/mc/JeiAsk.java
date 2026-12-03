package dev.playertwo.mc;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Lets the key bound to "ask companion" know which item JEI has under the mouse. JEI finds this by its annotation. */
@JeiPlugin
public final class JeiAsk implements IModPlugin {
    private static IJeiRuntime runtime;

    @Override public ResourceLocation getPluginUid() { return Compat.id(PlayerTwoCommon.ID, "ask"); }
    @Override public void onRuntimeAvailable(IJeiRuntime r) { runtime = r; }
    @Override public void onRuntimeUnavailable() { runtime = null; }

    static ItemStack hovered() {
        if (runtime == null) return ItemStack.EMPTY;
        ItemStack found = runtime.getIngredientListOverlay().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
        if (found == null) found = runtime.getBookmarkOverlay().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
        if (found == null) found = runtime.getRecipesGui().getIngredientUnderMouse(VanillaTypes.ITEM_STACK).orElse(ItemStack.EMPTY);
        return found;
    }
}
