package dev.playertwo.mc.category.inventory;

import dev.playertwo.core.brain.Status;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Narrow seam from {@link Inventory} back into {@code EntityBody} and
 * package-private helpers in {@code dev.playertwo.mc} (backpack, compat,
 * prefs, logistics, navigation, and mining). Shrinks as sibling owners extract.
 */
public interface InventoryHost {
    ServerLevel level();

    int inventorySize();
    int openSlots();
    ItemStack inventoryItem(int slot);
    void setInventoryItem(int slot, ItemStack stack);
    void inventoryChanged();
    ItemStack stow(ItemStack stack);
    List<ItemStack> packed();
    int findInInventory(Predicate<ItemStack> want);
    ItemStack takePacked(Predicate<ItemStack> want, int max);
    boolean unpack(Predicate<ItemStack> want);
    boolean isBag(ItemStack stack);

    String heldFluid(ItemStack stack);
    int nutrition(ItemStack stack);
    boolean sameItem(ItemStack a, ItemStack b);
    boolean allowed(String itemId);
    boolean mayBreak(String blockId);
    Map<String, Integer> restockRules(Map<String, Integer> worldRules);
    void gainXp(int points, String source);

    void markWork();
    void patient();
    boolean approachActive();
    boolean navSkippedNear(BlockPos p);
    void travelNav(BlockPos to);
    void gotoWithinReach(BlockPos to);
    BlockPos approachTarget();
    void clearApproach(String reason);
    void resetMining(String caller, String reason);
    boolean mineCell(BlockPos p);

    boolean isSkipped(BlockPos p);
    String cellFingerprint(BlockPos p);
    boolean unsafe(BlockPos p);
    boolean givesScaffold(BlockState state, BlockPos p);
    boolean hasGrownTree(BlockPos p);
    dev.playertwo.mc.category.placing.ScaffoldReservationAdapter scaffoldReservation();

    Item itemOf(String id);
    void removeItems(String id, int n);
    void giveItem(String id, int n);
    double digYield(BlockState state, ItemStack tool);

    boolean restocking();
    void restocking(boolean value);
    int restockWant();
    BlockPos restockAt();
    void restockAt(BlockPos pos);
    void restockBlockedUntil(int tick);

    void glanceLogistics();
    boolean hasContainersAround(BlockPos center);
    Status unloadLogistics();
}
