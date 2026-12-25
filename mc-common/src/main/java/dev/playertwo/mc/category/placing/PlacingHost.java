package dev.playertwo.mc.category.placing;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.machine.MachineConnections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Host contract between {@link Placer} and the companion body.
 * Keeps shared body state and cross-owner operations behind an explicit interface
 * while other owners are extracted in parallel.
 */
public interface PlacingHost {
    // ---- Shared body state ----
    String jobKey();
    BlockPos station();
    void station(BlockPos pos);
    Direction pdir();
    void pdir(Direction dir);
    Deque<BlockPos> scaffold();
    Set<BlockPos> transitScaffold();
    void scaffoldJob(String job);
    BlockPos buildAnchor();
    void buildAnchor(BlockPos pos);
    String buildAnchorKey();
    void buildAnchorKey(String key);
    String dropFedFor();
    void sparkAttempts(int count);
    List<BlockPos> setupPlaced();
    void setupFailed(boolean failed);
    AdapterRegistry.Setup chosenSetup();
    void chosenSetup(AdapterRegistry.Setup setup);
    void chargeSeen(long value);
    void chargeSeenAt(int tick);
    void nearbyUntil(int tick);
    Map<BlockPos, Integer> skipUntil();
    boolean below(int depth);
    List<int[]> approachNodes();
    BlockPos approachTarget();
    boolean restocking();

    // ---- Shared platform / world / containers / adapters ----
    ServerPlayer fakePlayer();
    boolean mayChange(BlockPos pos);
    boolean mayBreak(String blockId);
    boolean isStorage(BlockPos pos);
    void observeStorage(BlockPos pos);
    Map<String, Integer> storageCounts(BlockPos pos);
    void unloadAt(BlockPos chest);
    Status unload();
    Map<String, Integer> tankContents(BlockPos pos);
    List<ItemStack> blockContents(BlockPos pos);
    ItemStack extractFrom(BlockPos pos, Item item, int count);
    int insertInto(BlockPos pos, ItemStack stack);
    int insertThrough(BlockPos pos, ItemStack stack, Direction side);
    AdapterRegistry.Setup adapterSetup(String recipeType);
    void logBuiltWithSetup(String station, BlockPos at);

    // ---- Perception / Recognition helpers bound to body ----
    boolean cellHolds(BlockPos cell, String block, String... items);
    boolean cellHoldsAny(BlockPos cell, String block, Predicate<String> want);
    boolean removable(BlockPos pos);
    String dimensionId();
    BlockPos findStation(Block block);

    // ---- Navigation / Approach / Planning ----
    boolean solid(BlockPos pos);
    boolean open(BlockPos pos);
    boolean skipBlocked(BlockPos pos);
    boolean ascend();
    boolean gotoWithinReach(BlockPos work);
    BlockPos nearestDrySpot();
    void travel(BlockPos to);
    void travelNav(BlockPos to);
    boolean walkTo(BlockPos pos);
    void startApproach(BlockPos work, boolean allowPlacement);
    void clearApproach(String reason);
    void completeApproach();
    void markWork();
    void noteProgress();
    boolean stuckAbort();
    AdapterRegistry.Setup chooseVariant(AdapterRegistry.Setup declared, BlockPos at);

    // ---- Breaking / State ----
    boolean mineCell(BlockPos cell);
    boolean unsafe(BlockPos cell);
    void absorbFresh(AABB box);

    // ---- Inventory / Crafting / Using ----
    int count(String item);
    Map<String, Integer> inventory();
    ItemStack equipBestTool(BlockState state);
    void giveItem(String id, int n);
    void keepOrDrop(ItemStack stack);
    void removeItems(String id, int n);
    List<ItemStack> takeStacks(String id, int n);
    boolean restock();
    String scaffoldItem();
    Map<Integer, Integer> surplus();
    boolean pour(String bucket, int count);
    void useOn(BlockPos at, String item, Direction face);
    void useOn(BlockPos at, String item, Direction face, boolean shift);

    // ---- Interaction helpers (owned by Interaction) ----
    void configurePipe(BlockPos cell);
    void enableIfFacing(BlockPos cell);
    boolean fitAlloyerHeat(Goal.Build build);
    boolean fitGeneratorExtras(Goal.Build build);
    boolean fitIndustrialForegoing(Goal.Build build);
    void fitPatterns(Goal.Build build);
    boolean fitSeparatorWater(Goal.Build build);
    Status fitSparks(Goal.Build build);
    void fitStorageCell(Goal.Build build);
    void linkSourceRelay(Goal.Build build);
    int orbTier(String id);
    String relativeSide(String facing, MachineConnections.Side side);
    boolean sparkOver(BlockPos cell);
}
