package dev.playertwo.mc.category.fighting;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * Body services the Fighting owner calls but does not own: Communication
 * (dbg, fail, event), Inventory (count, cleanEmpty), Navigation (travel,
 * travelNav, gotoEntity, navSkippedNear), Finding (searchStep, startEscape),
 * Ranching (approachDrop), State management (jobTicks, escaping, patient,
 * endJob, fakePlayer) and the kill/cooldown bookkeeping (lastFought,
 * attackCooldown) that the body's tick still reads and decrements.
 * EntityBody implements this through a private adapter; Fighting never
 * reaches into EntityBody directly.
 */
public interface FightingHost {
    void dbg(String line);
    int count(String item);
    boolean approachDrop(String item, double radius);
    void patient();
    void travel(BlockPos to);
    void fail(String why);
    void endJob();
    boolean startEscape(String why);
    Status searchStep(Source src, boolean dwellAtEndpoint);
    boolean navSkippedNear(BlockPos p);
    boolean navPlanFailedFor(BlockPos p);
    void event(String subsystem, String caller, String action, BlockPos at, String reason);
    void travelNav(BlockPos to);
    void travelNav(BlockPos to, boolean preempt);
    void clearSearchLeg();
    void gotoEntity(Entity e);
    ServerPlayer fakePlayer();
    void markWork();
    void cleanEmpty();

    void jobTicks(int value);
    void escaping(boolean value);

    void lastFought(LivingEntity enemy);
    int attackCooldown();
    void attackCooldown(int value);
}
