package dev.playertwo.mc.category.crafting;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Recipe;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;

/**
 * Host callbacks the Crafting owner needs from EntityBody and package-private
 * dev.playertwo.mc helpers while sibling owners are extracted.
 */
public interface CraftingHost {
    // Shared platform
    ServerLevel level();
    ServerPlayer fakePlayer();
    boolean mayChange(BlockPos p);

    // Shared EntityBody state
    BlockPos station();
    void setStation(BlockPos p);
    void setLastStationTick(int tick);
    boolean approachActive();
    void clearEscaping();
    boolean hasScaffold();
    int lastComponentFitted();
    void removePlacedStation(BlockPos at);
    List<BlockPos> setupPlaced();
    boolean setupFailed();
    boolean warnOnce(String key);
    int skipRegistrySize();

    // Package-private CompanionEntity / Backpack / mc helpers
    void gainXp(int points, String source);
    int invSize();
    ItemStack invGet(int slot);
    void invStow(ItemStack stack);
    ItemStack invTakePacked(Predicate<ItemStack> pred, int max);
    int invFind(Predicate<ItemStack> pred);
    void logDebug(String fmt, Object... args);
    void logInfo(String fmt, Object... args);
    AdapterRegistry adapters();
    boolean isChemical(String recipeType, String itemId);
    void polymorphChoose(BlockEntity be, String recipeId);
    boolean prefAllowed(String itemId);

    // Platform wrappers (dev.playertwo.mc.Platform is package-private)
    int platformInsert(ServerLevel level, BlockPos pos, ItemStack stack);
    int platformInsertThrough(ServerLevel level, BlockPos pos, ItemStack stack, Direction side);
    ItemStack platformExtract(ServerLevel level, BlockPos pos, Item item, int max);
    ItemStack platformExtractMatching(ServerLevel level, BlockPos pos, ItemStack template, int max);
    List<ItemStack> platformContents(ServerLevel level, BlockPos pos);
    LinkedHashMap<String, Integer> platformTankContents(ServerLevel level, BlockPos pos);
    ItemStack platformFill(ServerLevel level, BlockPos pos, ItemStack one, boolean simulate);
    Set<String> platformFluids(ServerLevel level, BlockPos pos);
    ItemStack platformPour(ServerLevel level, BlockPos pos, ItemStack one);

    // SmelteryWork wrappers (dev.playertwo.mc.SmelteryWork is package-private)
    boolean smelteryHasBehind(BlockPos faucet);
    boolean smelteryHasBeside(BlockPos faucet, Set<String> blocks);
    Status smelteryMeltInMelter(BlockPos faucet, String recipeId, AdapterRegistry.Pour pour);
    Status smelteryAlloyInAlloyer(BlockPos faucet, String recipeId, AdapterRegistry.Pour pour);
    Status smelteryMelt(BlockPos faucet, String recipeId, AdapterRegistry.Pour pour);
    Status smelteryRefuel();

    // Communication
    void say(String message);
    void fail(String why);
    void dbg(String line);
    void event(String subsystem, String caller, String action, BlockPos at, String reason);
    void dumpBeFields(String label, BlockPos cell);
    void logCharge(RecipeSupport sup, AdapterRegistry.Setup setup);

    // Inventory
    int count(String item);
    Map<String, Integer> inventory();
    Map<String, Integer> reservedItemsForFuel();
    void keepOrDrop(ItemStack stack);
    boolean approachDrops();
    boolean approachDrop(String item, double radius);

    // Perception
    boolean visible(BlockPos p);
    BlockPos nearbyBlock(String id, int r);
    String qualifiedId(ItemStack s);

    // Finding
    BlockPos findStation(Block block);

    // Navigation
    void followApproach(BlockPos work);
    boolean gotoWithinReach(BlockPos work);
    boolean skipBlocked(BlockPos p);
    void travelNav(BlockPos to);

    // Placing
    boolean ensureSetup(Recipe r, RecipeSupport sup, boolean builtHere);
    boolean installInto(BlockPos target, List<List<String>> groups, String label,
                        boolean builtHere, boolean trackOnStation, List<String> evict, boolean required);
    boolean makeRoom();
    BlockPos placeBeside(BlockPos target, String itemId);
    BlockPos placeStation(Block block, String itemId);
    BlockPos placeStationWithSetup(Block block, String itemId, Recipe r, RecipeSupport sup,
                                   AdapterRegistry.Setup declared);
    void releaseStation();
    BlockPos setupCell(BlockPos stationPos, AdapterRegistry.Cell cell);
    Status tearDownScaffold();

    // Planning
    AdapterRegistry.Setup activeSetup(Recipe r);
    void patient();
    boolean stuckAbort();

    // State management
    void absorbFresh(AABB box);

    // Using
    void useOn(BlockPos at, String item);
    void useOn(BlockPos at, String item, Direction face);

    // Interaction
    ItemStack alchemyOrb();
    String fittedLens(BlockPos cell);
    int orbTier(String id);
    boolean putIntoComponent(BlockPos cell, String fieldName, ItemStack stack);
    void setField(Object be, String name, Object value) throws ReflectiveOperationException;
}
