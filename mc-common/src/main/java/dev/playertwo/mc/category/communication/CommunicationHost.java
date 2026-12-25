package dev.playertwo.mc.category.communication;

import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.core.plan.SearchCoverage;
import dev.playertwo.core.plan.SearchPlan;
import dev.playertwo.core.report.MovementTrail;
import dev.playertwo.core.report.SnapshotWindow;
import dev.playertwo.mc.CompanionEntity;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;

/**
 * Read access the Communication owner needs from the body that still holds
 * category state. Implemented by EntityBody; getters only, except the
 * blocked-event and stair-dump bookkeeping Communication itself records.
 */
public interface CommunicationHost {
    CompanionEntity me();
    String typeId(net.minecraft.world.entity.Entity e);
    int hungerFood();
    float hungerSaturation();
    int experienceLevel();
    ServerLevel level();

    String jobKey();
    BlockPos target();
    int idleTicks();
    int scanCooldown();
    SearchPlan searchPlan();
    BlockPos searchLegTarget();
    SearchCoverage coverage();
    int skipUntilSize();
    int noProgress();
    int absorbed();

    boolean dragonBusy();
    String dragonActivity();
    boolean explorerActive();
    String explorerDescribe();
    boolean restocking();
    int scaffoldCount();
    int restockWant();
    BlockPos restockAt();
    boolean escaping();
    BlockPos pillarBase();
    BlockPos detour();
    BlockPos station();
    float mining();
    BlockPos miningAt();
    boolean prospectActive();
    String prospectId();
    BlockPos buildAnchor();
    String digging(BlockPos p);
    String blockName(BlockPos p);

    BlockPos navSkipTarget();
    int navSkipUntil();
    int navPlanFailedUntil();
    List<int[]> approachNodes();
    int scaffoldSize();
    String huntKey();
    LivingEntity huntPrey();
    BlockPos lastDropAt();
    Map<String, Integer> inventory();
    String toolDurability();

    int surfaceAround();
    String spawnerStats();
    int count(String item);
    Object sourceLines(String item);
    Object samplingNotes();
    String poiSummary();
    int stuckLevel();
    int jobTicks();
    int jobTotalTicks();
    BlockPos jobAnchor();
    Object scaffold();
    Object skipUntil();
    int prospectY();
    Direction pdir();
    BlockPos prospectCursor();
    int prospectCyc();
    int prospectK();
    int prospectAdvances();
    int prospectBlocked();
    int lastProspectTick();
    long prospectWaterTicks();
    long prospectStairTicks();
    long prospectBranchTicks();
    int prospectWedgedTotal();
    int prospectRelocateTotal();
    long retrieveTotalTicks();
    long inWallTicks();
    long toolBreakTotal();
    Map<BlockPos, Float> cellProgress();
    SnapshotWindow snapshots();
    MovementTrail movement();

    boolean lavaUnsafe(BlockPos p);
    boolean solid(BlockPos p);
    String scaffoldItem();

    String lastBlockedReason();
    void lastBlockedReason(String reason);

    BlockPos stairBlockedAt();
    void stairBlockedAt(BlockPos p);
    Map<Direction, String> stairBlockedDirs();
    boolean stairDumped();
    void stairDumped(boolean dumped);

    int stationWait();
    long stationEnergy();
    long chargeSeen();
    void chargeSeen(long value);
    int chargeSeenAt();
    void chargeSeenAt(int value);
}
