package dev.playertwo.mc.category.breaking;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Access the Breaking owner needs to body state and helpers that still live in
 * EntityBody because other owners share them (mining progress, gather target,
 * detour, scaffold, prospecting flags, navigation and inventory helpers).
 * Implemented by an inner adapter of EntityBody, so nothing in EntityBody has
 * to change visibility. Setters return the stored value so {@code --x    boolean removable(BlockPos p);
} and
 * {@code ++x    boolean removable(BlockPos p);
} used as expressions keep their original result.
 */
public interface BreakingHost {
    ServerLevel level();

    // Communication
    void fail(String why);
    void dbg(String line);
    void event(String subsystem, String caller, String action, BlockPos at, float miningBefore, float miningAfter, String reason);
    void event(String subsystem, String caller, String action, BlockPos at, String reason);
    void blockedEvent(BlockPos at, String reason);

    // Recognition
    String blockName(BlockPos p);
    String idOf(ItemStack s);

    // Shared platform
    ServerPlayer fakePlayer();
    boolean mayChange(BlockPos p);
    boolean modLoaded(String id);
    boolean instantFelling();
    int flattenRadius();
    double miningSpeed();
    void gain(String job, double xp);

    // Shared state
    float mining();
    float mining(float value);
    BlockPos miningAt();
    BlockPos miningAt(BlockPos value);
    Map<BlockPos, Float> cellProgress();
    BlockPos detour();
    BlockPos detour(BlockPos value);
    BlockPos target();
    BlockPos target(BlockPos value);
    double bestDist();
    double bestDist(double value);
    int noProgress();
    int noProgress(int value);
    boolean prospectActive();
    boolean prospectActive(boolean value);
    String prospectId();
    void prospectId(String id);
    BlockPos prospectCursor();
    void prospectCursor(BlockPos pos);
    int prospectBlocked();
    void prospectBlocked(int value);
    void incProspectAdvances();
    net.minecraft.core.Direction pdir();
    void pdir(net.minecraft.core.Direction dir);
    int lastProspectTick();
    int lastProspectTick(int value);
    boolean restocking();
    boolean tearingScaffold();
    boolean tearingScaffold(boolean value);
    Deque<BlockPos> scaffold();
    boolean escaping();
    String jobKey();
    String scaffoldJob();
    Set<BlockPos> tree();
    BlockPos chopping();
    BlockPos chopping(BlockPos value);
    int scanCooldown();
    int scanCooldown(int value);
    Map<BlockPos, Integer> skipUntil();
    Set<Block> wanted();
    java.util.function.Predicate<BlockPos> within();
    BlockPos searchLegTarget();
    BlockPos jobAnchor();
    int jobTicks(int value);
    int treeWaitStartTick(int value);
    BlockPos approachTarget();
    BlockPos lastLog(BlockPos value);
    BlockPos lastOre(BlockPos value);
    BlockPos veinAnchor(BlockPos value);
    Block veinBlock(Block value);
    BlockPos veinModAt(BlockPos value);
    int veinModUntil(int value);
    BlockPos lastBulk(BlockPos value);
    int tidyTicks(int value);
    int suffocationTick();
    long toolBreakTotal();
    long toolBreakTotal(long value);
    int approachBestTick(int value);
    boolean digBlockedOverhead(boolean value);

    // Helpers owned by other categories
    BlockPos findBlock(Block block);
    BlockPos findBlock(Set<Block> blocks);
    int count(String item);
    Map<String, Integer> inventory();
    void removeItems(String id, int n);
    void giveItem(String id, int n);
    void endJob();
    void travelNav(BlockPos to);
    void clearApproach(String reason);
    void clearSearchLeg();
    void noteProgress();
    BlockPos nearestDrySpot();
    BlockPos placeableStandCell();
    BlockPos findDrySpot(boolean preferShore);
    boolean isValidDryTarget(BlockPos pos);
    boolean isDryLanding(BlockPos pos, BlockPos target);
    Status searchStep(Source src, boolean dwellAtEndpoint);
    boolean stairDown(BlockPos p);
    boolean stairUp(BlockPos p);
    boolean branch(BlockPos p);
    boolean restock();
    Status tearDownScaffold();
    boolean approachDrops();
    boolean approachingDrop();
    boolean waitingForTree(Block wantedLog);
    boolean prospect(Block block, String blockId, boolean prospectable);
    boolean prospecting(String id);
    boolean surfaceHere();
    boolean startEscape(String why);
    boolean below(int depth);
    boolean enclosedHere();
    boolean escapeCoolingDown();
    void aimAtTrunk();
    boolean gotoWithinReach(BlockPos work);
    void giveUp(String reason);
    BlockPos unobstructedStandSpot(BlockPos t);
    boolean isSkipped(BlockPos p);
    void skipBlock(BlockPos p, String reason);
    ItemStack equipBestTool(BlockState state);
    void crouch(ServerPlayer fake, boolean down);
    boolean treeModActs(ItemStack tool);
    net.minecraft.world.phys.AABB treeBox();
    void fell(ServerPlayer fake, BlockPos cut, boolean byMod);
    boolean isOre(BlockState s);
    boolean isBulk(BlockState s);
    void cleanEmpty();
    void completeApproach();
    void absorbFresh(net.minecraft.world.phys.AABB box);
    void absorbXp(net.minecraft.world.phys.AABB box, String source);
    void holdPosition();
    void torchIfDark(BlockPos p);
    String scaffoldItem();
    boolean placeScaffold(BlockPos pos, String id);
    boolean solid(BlockPos p);
    boolean stuckAbort();
    BlockPos obstruction(BlockPos t);
    boolean removable(BlockPos p);
}
