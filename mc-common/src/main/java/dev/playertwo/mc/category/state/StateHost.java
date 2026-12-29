package dev.playertwo.mc.category.state;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.survival.Instinct;
import dev.playertwo.core.survival.Vitals;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.Survivor;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Access the State management owner needs to body state and helpers that
 * still live in EntityBody because other owners share them. Implemented by
 * EntityBody (inner adapter), which can reach its own private members, so no
 * helper has to widen its visibility. Field setters write the same fields the
 * moved code wrote; {@code setSeenCooldown} returns the stored value because
 * the tick reads the result of {@code --seenCooldown}.
 */
public interface StateHost {
    CompanionEntity me();
    ServerLevel level();

    // Survivor (package-private class members)
    Survivor survivor();
    Vitals survivorFeel();
    Status survivorReact(Instinct.Reflex reflex);
    boolean highThreat(LivingEntity e);
    boolean shelterMelee(LivingEntity e);

    // Companion entity members that are not public
    void gainXp(int points, String source);
    ItemStack stow(ItemStack stack);
    int experienceLevel();

    // Sibling executors and stores that are package-private
    void dragonAbandon();
    int enchantLevelBlocker();
    boolean autoLoot();
    boolean prefsAllowed(String id);
    boolean budgetHeavy(ServerLevel level);
    boolean debugOn();

    // Helpers
    BlockPos nearestDrySpot();
    void diag(String why);
    void clearScaffold();
    boolean mineCell(BlockPos cell);
    boolean open(BlockPos p);
    int count(String item);
    boolean mayChange(BlockPos p);
    void removeItems(String id, int n);
    void keepOrDrop(ItemStack stack);
    String scaffoldItem();
    boolean placeScaffold(BlockPos pos, String id);
    void dbg(String line);
    boolean usingHeldItem();
    Status useHeldItemStep();
    String dimensionId();
    boolean portalTravelling();
    void event(String subsystem, String caller, String action, BlockPos at, String reason);
    void releaseStation();
    String activity();
    void recordMovement(long tick, int x, int y, int z, String activity, String target, String nav);
    void watchdog();
    void diagnose();
    String debugSnapshot();
    void recordSnapshot(long tick, String snapshot);
    void pickUpItems();
    void swim();
    void scanSeen();
    boolean spoilCapped(String item);
    boolean tossedForRoom(ItemEntity ie);
    ItemStack tossSpoilFor(ItemStack rest);
    void markWork();
    Status navigate(String targetDim, BlockPos cell);
    void fight(LivingEntity enemy);
    void gotoEntity(net.minecraft.world.entity.Entity e);
    void fail(String why);
    int surfaceAround();
    boolean below(int depth);
    boolean belowWide(int depth);
    boolean belowColumn(int depth);
    boolean nearOpenSky();
    boolean enclosedHere();
    boolean inOpenShaft();
    boolean walkingSearchLeg();
    boolean walkingCommittedSearchLeg();
    boolean escapeCoolingDown();
    boolean surfaceHere();
    boolean ascend();

    // Shared state fields
    int idleTicks();
    void setIdleTicks(int value);
    int lastOwnerMove();
    void setLastOwnerMove(int value);
    Vec3 lastOwnerPos();
    void setLastOwnerPos(Vec3 value);
    String lastDimension();
    void setLastDimension(String value);
    LivingEntity lastFought();
    void setLastFought(LivingEntity value);
    BlockPos station();
    int lastStationTick();
    BlockPos target();
    int seenCooldown();
    int setSeenCooldown(int value);
    int attackCooldown();
    void setAttackCooldown(int value);
    long inWallTicks();
    void setInWallTicks(long value);
    void setSuffocationTick(int value);
    int absorbed();
    void setAbsorbed(int value);
    BlockPos followFrom();
    void setFollowFrom(BlockPos value);
    void setFollowStillSince(int value);
    boolean escaping();
    void setEscaping(boolean value);
    String portalTargetDim();
}
