package dev.playertwo.mc.category.finding;

import dev.playertwo.core.adapter.AdapterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/**
 * Narrow read/write seam from {@link Finder} back into the parts of
 * {@code EntityBody} not yet extracted (portal navigation, prospecting dig
 * steps, station inspection, and loader compat). Shrinks as sibling owners
 * extract.
 */
public interface FindingHost {
    ServerLevel level();
    ResourceLocation id(String raw);
    String tagString(ItemStack stack);

    int inventorySize();
    ItemStack inventoryItem(int slot);
    int count(String item);
    Map<String, Integer> inventory();

    boolean mayBreak(String blockId);
    boolean heavyBudget();

    String portalTargetDim();
    Direction.Axis portalAxis(BlockPos entry);
    BlockPos approachFor(BlockPos entry, Direction.Axis axis);
    void setPortalFound(BlockPos entry, BlockPos approach, BlockPos ignite);

    String prospectId();
    void prospectId(String id);
    boolean prospectActive();
    void prospectActive(boolean active);
    int prospectY();
    void prospectY(int y);
    int prospectCyc();
    void prospectCyc(int value);
    int prospectK();
    void prospectK(int value);
    int prospectAdvances();
    void prospectAdvances(int value);
    int prospectBlocked();
    void prospectBlocked(int value);
    int lastProspectTick();
    void lastProspectTick(int value);
    Direction pdir();
    void pdir(Direction dir);
    BlockPos prospectCursor();
    void prospectCursor(BlockPos pos);

    void resetMining(String caller, String reason);
    void noteProgress();
    void travelNav(BlockPos to);
    BlockPos approachTarget();
    void clearApproach(String reason);
    void completeApproach();
    boolean solid(BlockPos p);
    BlockPos nearestDrySpot();
    BlockPos placeableStandCell();
    boolean stairDown(BlockPos p);
    boolean stairUp(BlockPos p);
    boolean branch(BlockPos p);

    Set<Block> wanted();
    boolean skipBlocked(BlockPos p);
    boolean isSkipped(BlockPos p);
    boolean withinArea(BlockPos p);
    boolean unsafe(BlockPos p);
    BlockPos lastBulk();
    BlockPos lastLog();
    BlockPos lastOre();

    BlockPos jobAnchor();
    BlockPos wanderTo();
    void wanderTo(BlockPos pos);

    void deriveRecipeTypesOnce();
    int bloodAltarTier(BlockPos altar);
    String fittedLens(BlockPos base);
    int standingCasingHeatAt(BlockPos at, AdapterRegistry.Setup setup);
    Set<String> feeding(BlockPos faucet);
    boolean smelteryBehind(BlockPos faucet);
    boolean smelteryBesideMelter(BlockPos faucet);
    boolean smelteryBesideAlloyer(BlockPos faucet);
    long manaAt(BlockPos at);
    List<BlockPos> endoflamesNear(BlockPos at);
}
