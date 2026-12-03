package dev.playertwo.mc;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.level.Level;

/** The data the client needs to know about a companion; declaring it differs between Minecraft versions. */
public abstract class CompanionBase extends PathfinderMob {
    private static final EntityDataAccessor<Integer> SKIN = SynchedEntityData.defineId(CompanionBase.class, EntityDataSerializers.INT);

    protected CompanionBase(EntityType<? extends PathfinderMob> type, Level level) { super(type, level); }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(SKIN, 0); }

    public int skin() { return entityData.get(SKIN); }
    public void setSkin(int n) { entityData.set(SKIN, n); }
}
