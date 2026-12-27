package dev.playertwo.mc.category.planning;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.nav.ApproachPath;
import dev.playertwo.core.nav.PathCommitment;
import dev.playertwo.core.nav.SkipRegistry;
import dev.playertwo.core.plan.SearchCoverage;
import dev.playertwo.core.plan.SearchPlan;
import dev.playertwo.core.work.Orders;
import dev.playertwo.core.work.Pois;
import dev.playertwo.core.work.Spot;
import dev.playertwo.mc.CompanionEntity;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;

/**
 * Access the Planning owner needs to body state and helpers that still live in
 * EntityBody (shared with other owners, so the state stays where it is).
 * Implemented by a private inner adapter of EntityBody, which can reach its
 * private members; Planning itself only sees this interface. Getters and
 * setters map one-to-one onto the original field reads and writes, so the
 * moved code keeps identical semantics.
 */
public interface PlanningHost {
    // platform
    CompanionEntity me();
    void setSprintWanted(boolean wanted);
    ServerLevel level();
    int carriedCount();
    Orders orders();
    boolean here(Spot spot);
    int number();
    boolean roleTakes(String job);

    // package-private knowledge, reached through the adapter
    List<String> acceptableTools(String requirement);
    boolean generatesInDimension(ServerLevel level, String blockId);
    int habitatScore(ServerLevel level, String sourceId, int x, int z);
    double habitatFraction(ServerLevel level, String sourceId);
    AdapterRegistry.Setup setup(String recipeType);
    Set<String> seenTypes();
    Map<String, String> deriveRecipeTypes(Collection<String> seenTypes, Collection<String> blockEntityBlocks);
    Set<String> uncovered(Collection<String> seenTypes);

    // sibling executors (package-private classes)
    Status job(Goal.Job job);
    Status run(dev.playertwo.core.work.Order order);
    Status withdraw(String item, int count, int baseline);
    Status borrowFromPeer(String item, int count, int baseline);

    // helpers owned by other categories
    String activity();
    boolean ascend();
    boolean below(int depth);
    boolean belowWide(int depth);
    String blockName(BlockPos p);
    String cellFingerprint(BlockPos p);
    int count(String item);
    void dbg(String line);
    String debugSnapshot();
    boolean enclosedHere();
    boolean inOpenShaft();
    boolean escapeCoolingDown();
    void event(String subsystem, String caller, String action, BlockPos at, String reason);
    void event(String subsystem, String caller, String action, BlockPos at, float miningBefore, float miningAfter, String reason);
    void fail(String why);
    Status finishTree();
    void followApproach(BlockPos work);
    Status followOwner(double comfortable);
    Status growStep(Source src, String item, int want);
    Status huntStep(Source src, String item, int want);
    Status interactStep(Source src, String item);
    Map<String, Integer> inventory();
    Status mineStep(Source src);
    boolean navSkippedNear(BlockPos p);
    Status navigate(String targetDim, BlockPos cell);
    BlockPos poiAt(Pois.Kind kind);
    boolean prospectMoveStep();
    Status ranchStep(Source src, String item, int want);
    void releaseStation();
    void relocateProspect(String reason);
    void resetMining(String caller, String reason);
    void say(String message);
    BlockPos setupCell(BlockPos stationPos, AdapterRegistry.Cell cell);
    boolean skipBlocked(BlockPos p);
    boolean startEscape(String why);
    Map<String, Integer> stored();
    boolean surfaceHere();
    Status tearDownScaffold();
    void travel(BlockPos to);
    void travelNav(BlockPos to);
    ApproachPath.VoxelWorld voxelWorld(BlockPos work);
    Set<Block> wantedBlocks(String item, Source source);
    BlockPos waterEdgeNear(BlockPos near, int radius);
    boolean withinWanderBound(BlockPos p);

    // state
    SeenIndex seen();
    // Finding owner: clears surveyed chunks and survey picks
    void clearSurvey();

    Predicate<BlockPos> within();
    void within(Predicate<BlockPos> area);

    String jobKey();
    void jobKey(String value);
    String jobItem();
    void jobItem(String value);
    int jobBaseline();
    void jobBaseline(int value);
    int jobTicks();
    void jobTicks(int value);
    int incJobTicks();
    int jobHaveMark();
    void jobHaveMark(int value);
    int jobTotalTicks();
    void jobTotalTicks(int value);
    int incJobTotalTicks();
    BlockPos jobAnchor();
    void jobAnchor(BlockPos value);
    BlockPos target();
    void target(BlockPos value);
    float mining();
    BlockPos miningAt();
    Map<BlockPos, Float> cellProgress();
    Map<String, Boolean> warned();
    BlockPos station();
    Map<BlockPos, Integer> skipUntil();
    SkipRegistry skipRegistry();
    Set<Block> wanted();
    void wanted(Set<Block> value);
    BlockPos lastBulk();
    void lastBulk(BlockPos value);
    BlockPos veinAnchor();
    void veinAnchor(BlockPos value);
    int scanCooldown();
    void scanCooldown(int value);

    BlockPos wdAnchor();
    void wdAnchor(BlockPos value);
    int wdProgressTick();
    void wdProgressTick(int value);
    int wdWorkTick();
    void wdWorkTick(int value);
    int wdInv();
    void wdInv(int value);
    int stuckLevel();
    void stuckLevel(int value);
    float wdMining();
    void wdMining(float value);
    boolean stuckFlag();
    void stuckFlag(boolean value);
    boolean pendingAbort();
    void pendingAbort(boolean value);

    BlockPos wanderTo();
    void wanderTo(BlockPos value);
    SearchCoverage coverage();
    SearchPlan searchPlan();
    void searchPlan(SearchPlan value);
    BlockPos searchLegTarget();
    void searchLegTarget(BlockPos value);
    int searchLegUntil();
    void searchLegUntil(int value);
    int searchLegProgressAt();
    void searchLegProgressAt(int value);
    int searchDwellUntil();
    void searchDwellUntil(int value);
    double searchLegBestDist();
    void searchLegBestDist(double value);

    boolean prospectActive();
    void prospectActive(boolean value);
    int prospectAdvances();
    int lastProspectTick();
    boolean escaping();
    void escaping(boolean value);
    BlockPos pillarBase();
    void pillarBase(BlockPos value);
    BlockPos detour();
    void detour(BlockPos value);
    Deque<BlockPos> scaffold();
    boolean restocking();
    void restocking(boolean value);
    boolean restock();
    BlockPos restockAt();
    void restockAt(BlockPos value);
    Set<BlockPos> tree();
    BlockPos replantAt();
    boolean tearingScaffold();
    void tearingScaffold(boolean value);

    BlockPos navPlanTarget();
    void navPlanTarget(BlockPos value);
    BlockPos navSkipTarget();
    void navSkipTarget(BlockPos value);

    List<int[]> approachNodes();
    void approachNodes(List<int[]> value);
    BlockPos approachTarget();
    void approachTarget(BlockPos value);
    int approachIndex();
    void approachIndex(int value);
    int approachReplans();
    void approachReplans(int value);
    int approachStepSince();
    void approachStepSince(int value);
    int approachPlacements();
    void approachPlacements(int value);
    boolean approachRestockTried();
    void approachRestockTried(boolean value);
    boolean approachPartial();
    void approachPartial(boolean value);
    double approachBestDist();
    void approachBestDist(double value);
    int approachBestTick();
    void approachBestTick(int value);
    boolean approachBackingUp();
    void approachBackingUp(boolean value);
    PathCommitment commitment();
    BlockPos approachWork();
    void approachWork(BlockPos value);
    boolean approachPreemptive();
    void approachPreemptive(boolean value);
    Map<BlockPos, String> approachPlaced();

    AdapterRegistry.Setup chosenSetup();
    boolean derivedRecipeTypes();
    void derivedRecipeTypes(boolean value);
}
