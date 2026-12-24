package dev.playertwo.mc.category.navigation;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.control.MoveControl;

/**
 * The ordinary move control, except that a jump doesn't outlast its footing: it waits to land before taking a new
 * heading, so one begun in water kept the mob swimming the same way (into a wall, under a roof) until it drowned.
 */
public class SwimMoveControl extends MoveControl {
    public SwimMoveControl(Mob mob) { super(mob); }

    private void release() { if (operation == Operation.JUMPING && (mob.isInWater() || mob.isInLava())) operation = Operation.WAIT; }

    @Override
    public void setWantedPosition(double x, double y, double z, double speed) { release(); super.setWantedPosition(x, y, z, speed); }

    @Override
    public void tick() { release(); super.tick(); }
}
