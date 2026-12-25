package dev.playertwo.mc.category.interaction;

import dev.playertwo.core.brain.Body;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.mc.CompanionEntity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/**
 * Access the Interaction owner needs from EntityBody and package-private
 * dev.playertwo.mc helpers (Platform, Backpack, KnowledgeLoader, Survivor,
 * SmelteryWork, EnchantWork) while other categories are still extracting.
 */
public interface InteractionHost {
    CompanionEntity me();
    ServerLevel level();
    ServerPlayer fakePlayer();
    boolean mayChange(BlockPos p);
    void markWork();

    // ---- communication & perception ----
    void say(String text);
    void fail(String why);
    void dbg(String msg);
    void event(String category, String action, String outcome, BlockPos at, String detail);
    void dumpBeFields(String label, BlockPos cell);
    String altarDiag(BlockPos altar);
    String idOf(ItemStack s);
    Item itemOf(String id);
    boolean cellHolds(BlockPos cell, String block, String... items);
    boolean cellHoldsAny(BlockPos cell, String block, Predicate<String> want);
    BlockPos nearestBlock(String id);
    BlockPos findStation(Block block);

    // ---- inventory & knowledge ----
    int count(String item);
    void removeItems(String id, int n);
    void giveItem(String id, int n);
    void keepOrDrop(ItemStack stack);
    void cleanEmpty();
    ItemStack takeCarried(Predicate<ItemStack> want);
    List<ItemStack> takeStacks(String id, int n);
    int inventorySize();
    ItemStack inventoryItem(int slot);
    int findInventorySlot(Predicate<ItemStack> want);
    List<Recipe> recipesFor(String item);
    int installTier(String id);

    // ---- navigation, using, placing, crafting, survival ----
    boolean moveToApproach();
    void travelNav(BlockPos to);
    boolean gotoWithinReach(BlockPos work);
    boolean walkTo(BlockPos p);
    void useOn(BlockPos at, String item);
    boolean installInto(BlockPos target, List<List<String>> groups, String label,
            boolean builtHere, boolean trackOnStation, List<String> evict, boolean required);
    int sourceAt(BlockPos p);
    List<BlockPos> stationParts();
    boolean hasFood();
    void eatIfHurt();
    void setRespawnBed(ServerLevel level, BlockPos bed);

    // ---- sibling station executors ----
    Status smeltery(boolean empty);
    Status enchant(String item, String enchantment);
    Status anvil(String item, boolean combine);
    Status grindstone(String item);
    List<Body.Need> interactionNeeds(String name, String item);

    // ---- shared platform calls (Platform is package-private in dev.playertwo.mc) ----
    List<ItemStack> platformContents(BlockPos pos);
    int platformInsert(BlockPos pos, ItemStack stack);
    ItemStack platformExtract(BlockPos pos, Item item, int max);
    boolean platformFitPattern(BlockPos pos, ItemStack pattern);
    List<ItemStack> platformPatterns(BlockPos pos);
    ItemStack platformEncodeCraftingPattern(String item);
    ItemStack platformEncodeProcessingPattern(List<ItemStack> inputs, ItemStack output);
    LinkedHashMap<String, Integer> platformTankContents(BlockPos pos);
    ItemStack platformPour(BlockPos pos, ItemStack one);

    // ---- shared cross-owner state still held on EntityBody ----
    double reachSq();
    BlockPos portalEntry();
    BlockPos portalIgnite();
    int portalAttempts();
    int incrementPortalAttempts();
    Status portalFailed(String why);

    BlockPos buildAnchor();
    String buildAnchorKey();
    int lastComponentFitted();
    void setLastComponentFitted(int fitted);
    String dropFedFor();
    void setDropFedFor(String key);
    int incrementSparkAttempts();
    void resetNearbyUntil();
}
