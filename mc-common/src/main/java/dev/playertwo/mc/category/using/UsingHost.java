package dev.playertwo.mc.category.using;

import dev.playertwo.core.category.state.Hunger;
import dev.playertwo.core.progress.Experience;
import dev.playertwo.core.survival.Sustenance;
import dev.playertwo.mc.CompanionEntity;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

/**
 * Access the Using owner needs to body state and helpers that still live in
 * EntityBody (or are package-private to dev.playertwo.mc). Implemented by an
 * EntityBody adapter; every call forwards to the original member unchanged.
 */
public interface UsingHost {
    CompanionEntity me();
    ServerLevel level();
    /** The companion's own inventory (package-private Backpack field on CompanionEntity). */
    Container inventory();
    /** Own hunger (package-private accessor on CompanionEntity). */
    Hunger hunger();
    /** Own experience (package-private accessor on CompanionEntity). */
    Experience experience();
    void gainXp(int points, String source);

    void keepOrDrop(ItemStack stack);
    void cleanEmpty();
    void event(String subsystem, String caller, String action, BlockPos at, String reason);

    List<Sustenance.Option> carriedOptions();
    boolean placeTorch(BlockPos p);
    boolean allowed(String id);
    /** Planner knowledge lists the id as sourced or crafted. */
    boolean foodKnown(String id);

    ServerPlayer fakePlayer();
    int count(String item);
    boolean mayChange(BlockPos p);
    int prospectAdvances();
    Item item(String id);
    void removeItems(String id, int n);
    void absorbXp(AABB box, String source);
    ItemStack stackOf(String id, int n);
    String qualifiedId(ItemStack s);
    void giveItem(String id, int n);
}
