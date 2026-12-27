package dev.playertwo.mc.category.ranching;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.work.Pois;
import dev.playertwo.mc.CompanionEntity;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

/**
 * Access the Ranching owner needs to body state and helpers that still live
 * in EntityBody and are shared with other owners (job progress, the gather
 * target, search legs, navigation, inventory, POIs). Implemented by a
 * private adapter inside EntityBody, so nothing here widens visibility.
 * Each member forwards to the original EntityBody member unchanged.
 */
public interface RanchingHost {
    CompanionEntity me();
    ServerLevel level();

    // inventory (Backpack is package-private to dev.playertwo.mc)
    int inventoryFind(Predicate<ItemStack> want);
    ItemStack inventoryItem(int slot);
    ItemStack inventoryRemove(int slot, int amount);
    String idOf(ItemStack stack);
    int count(String item);
    ItemStack stackOf(String id, int n);
    void keepOrDrop(ItemStack stack);
    void absorbFresh(AABB box);
    List<Source> sourcesFor(String item);

    // job / gather state shared with Planning and other categories
    void endJob();
    void fail(String why);
    void dbg(String line);
    void event(String subsystem, String caller, String action, BlockPos at, String reason);
    BlockPos target();
    void target(BlockPos target);
    int decrementScanCooldown();
    void scanCooldown(int value);
    BlockPos searchLegTarget();
    void skipBlock(BlockPos p, String reason);
    boolean navSkippedNear(BlockPos p);
    void resetJobTicks();
    BlockPos jobAnchor();
    void clearEscaping();
    int scanRadius();
    double reachSq();

    // steps owned by other categories
    Status searchStep(Source src, boolean dwellAtEndpoint);
    boolean approachDrop(String item, double radius);
    boolean undergroundHere();
    boolean startEscape(String why);
    void patient();
    void fight(LivingEntity enemy);

    // movement
    void gotoEntity(Entity e);
    boolean gotoWithinReach(BlockPos work);
    void travelNav(BlockPos to);
    ServerPlayer fakePlayer();
    void useOn(BlockPos at, String item);

    // shared POIs (Perception: Memory)
    BlockPos findBlock(java.util.Set<net.minecraft.world.level.block.Block> blocks);
    BlockPos poiAt(Pois.Kind kind);
    void registerPoi(Pois.Kind kind, String name, BlockPos at, int radius, String detail);
}
