package dev.playertwo.mc.category.inventory;

import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.item.ItemStack;

/** The inside of a backpack item, whichever mod made it; each loader reaches it its own way. */
public interface Bag {
    /** Returns what didn't fit. */
    ItemStack put(ItemStack in);

    /** Copies of what is inside. */
    List<ItemStack> list();

    /** Takes up to {@code max} from the first stack that matches; empty if none does. */
    ItemStack take(Predicate<ItemStack> want, int max);
}
