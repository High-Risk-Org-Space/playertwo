package dev.playertwo.mc.category.farming;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.work.Pois;
import dev.playertwo.mc.CompanionEntity;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Access the Farming owner needs to body state and helpers that still live in
 * EntityBody (tree/vein/job state is shared with Breaking, Planning and State
 * management, and the inventory type is package-private). Implemented by
 * EntityBody. Getters return the live collections, so mutations through them
 * are the same mutations the original code made; setters assign the same
 * fields the original statements assigned.
 */
public interface FarmingHost {
    CompanionEntity me();
    ServerLevel level();
    int scanRadius();
    double reachSq();

    // Inventory (Backpack and its find/stow are package-private in dev.playertwo.mc).
    int inventoryFind(Predicate<ItemStack> want);
    ItemStack inventoryGet(int slot);
    ItemStack inventoryStow(ItemStack stack);
    ItemStack inventoryRemoveItemType(Item item, int count);

    // Tree state.
    Set<BlockPos> tree();
    BlockPos chopping();
    BlockPos treeFoot();
    void treeFoot(BlockPos foot);
    String treeSpecies();
    void treeSpecies(String species);
    BlockPos replantAt();
    void replantAt(BlockPos at);
    String replantLog();
    void replantLog(String log);
    int plantedTick();
    void plantedTick(int tick);
    int treeWaitStartTick();
    void treeWaitStartTick(int tick);
    int treeWaitCooldownUntil();
    void treeWaitCooldownUntil(int tick);
    int treeRetries();
    void treeRetries(int retries);
    /** Returns the old value, then increments (post-increment semantics). */
    int treeRetriesPostInc();
    boolean treeModIdle();
    void treeModIdle(boolean idle);

    // Vein state.
    BlockPos veinAnchor();
    Block veinBlock();

    // Shared job/navigation state.
    BlockPos target();
    void target(BlockPos target);
    BlockPos detour();
    void detour(BlockPos detour);
    double bestDist();
    void bestDist(double dist);
    int noProgress();
    void noProgress(int n);
    Map<BlockPos, Integer> skipUntil();
    boolean isSkipped(BlockPos p);
    void unskip(BlockPos p);
    Deque<BlockPos> scaffold();
    Set<Block> wanted();
    void pendingAbort(boolean pending);
    int jobBaseline();
    String jobKey();

    // Helpers owned by other owners / shared platform.
    Set<BlockPos> grownTree(BlockPos from);
    BlockPos footOfTree();
    void absorbFresh(AABB box);
    void registerPoi(Pois.Kind kind, String name, BlockPos at, int radius, String detail);
    void event(String subsystem, String caller, String action, BlockPos at, String reason);
    void dbg(String line);
    void say(String message);
    ItemStack equipBestTool(BlockState state);
    void cleanEmpty();
    boolean mayChange(BlockPos p);
    ServerPlayer fakePlayer();
    Status tearDownScaffold();
    void resetMining(String caller, String reason);
    Status mineStep(Source src);
    void patient();
    void endJob();
    void fail(String why);
    int count(String item);
    void removeItems(String id, int n);
    boolean nearWater(BlockPos p);
    boolean approachDrops();
    boolean gotoWithinReach(BlockPos work);
    boolean skipBlocked(BlockPos p);
    boolean exposed(BlockPos p);
    boolean unsafe(BlockPos cell);
    boolean modLoaded(String id);
    boolean mayBreak(String blockId);
    int ageValue(BlockState s);
}
