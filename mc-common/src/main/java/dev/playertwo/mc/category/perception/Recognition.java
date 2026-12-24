package dev.playertwo.mc.category.perception;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

/**
 * Perception: Recognition owner (docs/entitybody-topology-map.md): naming
 * what a thing is — item ids, whether a stack is worn out, whether an item
 * is an AE2 cable/part, reflective enum lookup for mod configuration.
 * Pure recognition, no world state. Extracted from EntityBody with
 * identical semantics; EntityBody delegates where callers already use the
 * old names.
 */
public final class Recognition {
    private Recognition() {}

    public static String idOf(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
    }

    public static boolean isWornOut(ItemStack s) {
        return s.isDamageableItem() && s.getDamageValue() >= s.getMaxDamage() * 0.9;
    }

    public static boolean isAe2Cable(String item) {
        return item.startsWith("ae2:") && item.endsWith("_cable") && !item.contains("pattern");
    }

    /** AE2 parts that live on a cable bus: the cable itself, and the terminals fitted onto its faces. */
    public static boolean isAe2Part(String item) {
        return isAe2Cable(item) || switch (item) {
            case "ae2:terminal", "ae2:crafting_terminal", "ae2:pattern_encoding_terminal",
                    "ae2:pattern_access_terminal", "ae2:cable_interface", "ae2:cable_pattern_provider" -> true;
            default -> false;
        };
    }

    public static Object enumValue(Class<?> enumClass, String name) {
        for (Object constant : enumClass.getEnumConstants())
            if (((Enum<?>) constant).name().equals(name)) return constant;
        return null;
    }
}
