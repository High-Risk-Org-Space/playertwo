package dev.playertwo.mc;

import net.minecraft.world.item.ItemStack;

/** Fabric's transfer API for this Minecraft version has no way to reach inside an item, so only the mod itself could. */
final class Bags {
    private Bags() {}

    static ItemStack stow(ItemStack holder, ItemStack in) { return in; }
}
