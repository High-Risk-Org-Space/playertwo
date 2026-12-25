package dev.playertwo.mc;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.MobSpawnType;

/** Spawning helpers; entity type registration lives in each loader module. */
public final class CompanionSpawner {
    private CompanionSpawner() {}

    public static CompanionEntity spawn(ServerLevel level, BlockPos pos, ServerPlayer owner) {
        CompanionEntity e = CompanionEntity.TYPE.spawn(level, pos, MobSpawnType.COMMAND);
        if (e == null) return null;
        if (owner != null) e.setOwner(owner);
        else if (TickSprint.testMode()) {
            // Plot spacing is 1024. Bucket by the spawn plot so a companion that walks away keeps its own orders/POIs.
            long plot = Math.floorDiv(pos.getX() + 512, 1024);
            e.setPlotScope(new java.util.UUID(2L, plot));
        }
        e.setCustomName(net.minecraft.network.chat.Component.literal(CompanionEntity.nameFor(nextNumber(level, e))));
        RosterStore.track(e);
        e.body().glanceStorage();
        TelemetrySender.maybeNotify(owner);
        return e;
    }

    static boolean atLimit(ServerPlayer owner) {
        return RosterStore.get(owner.getServer()).all().stream().filter(e -> owner.getUUID().equals(e.owner())).count() >= SettingsStore.SETTINGS.maxCompanions;
    }

    /** Smallest number from 2 up that no companion uses, loaded or not (so a replacement for a dead one reuses its number). */
    private static int nextNumber(ServerLevel level, CompanionEntity self) {
        java.util.List<Integer> loaded = new java.util.ArrayList<>();
        for (ServerLevel l : level.getServer().getAllLevels())
            for (var c : l.getEntities(CompanionEntity.TYPE, x -> x != self)) loaded.add(CompanionEntity.numberIn(c.getName().getString()));
        // The fallen keep their numbers until revived.
        WorldData.get(level.getServer()).graves.forEach(g -> loaded.add(g.number()));
        return RosterStore.get(level.getServer()).nextNumber(loaded);
    }
}
