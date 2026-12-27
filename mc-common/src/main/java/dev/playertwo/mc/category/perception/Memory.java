package dev.playertwo.mc.category.perception;

import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.core.work.Pois;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.KnowledgeLoader;
import dev.playertwo.mc.WorldData;
import dev.playertwo.mc.category.communication.Reporter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * Perception: Memory owner (docs/entitybody-topology-map.md): shared POIs
 * (base, farm, ranch, mine, station, storage, portal) — registration, lookup,
 * distance-based source pricing, and player /companion poi commands.
 * Extracted from EntityBody with identical semantics; EntityBody keeps
 * delegating wrappers.
 */
public final class Memory {
    private final CompanionEntity me;
    private final SeenIndex seen;
    private final Reporter reporter;

    public Memory(CompanionEntity me, SeenIndex seen, Reporter reporter) {
        this.me = me;
        this.seen = seen;
        this.reporter = reporter;
    }

    private ServerLevel level() {
        return (ServerLevel) me.level();
    }

    public void registerPoi(Pois.Kind kind, String name, BlockPos at, int radius, String detail) {
        var data = WorldData.get(level().getServer());
        if (!data.pois(me.dataOwner()).register(kind, name, WorldData.spot(level(), at), radius, detail)) return;
        data.changed();
        reporter.event("poi", "registerPoi", kind.name().toLowerCase(Locale.ROOT), at, name + " " + detail);
    }

    /** Observed storage is base storage: register STORAGE POI so blocked-goal
     *  base return has somewhere to go even without a shelter build. */
    public void noteStorage(BlockPos at) {
        BlockPos known = poiAt(Pois.Kind.STORAGE);
        if (known != null && (!level().hasChunkAt(known) || level().getBlockEntity(known) != null)) return;
        if (known == null || !known.equals(at))
            registerPoi(Pois.Kind.STORAGE, "storage chest", at, 8, "observed");
    }

    /** Nearest shared POI of a kind in this dimension, or null. */
    public BlockPos poiAt(Pois.Kind kind) {
        var poi = WorldData.get(level().getServer()).pois(me.dataOwner())
                .nearest(kind, WorldData.spot(level(), me.blockPosition()));
        return poi.map(p -> WorldData.pos(p.at())).orElse(null);
    }

    /** Price sources worked at a shared POI by distance to that POI, so the
     *  planner prefers the known ranch/mine/farm over unseen searching, and
     *  prices a far site honestly. Quantified goals only: this changes source
     *  cost, never invents a goal. */
    public void refreshPoiFactors() {
        var pois = WorldData.get(level().getServer()).pois(me.dataOwner());
        Map<String, Double> factors = new HashMap<>();
        var here = WorldData.spot(level(), me.blockPosition());
        for (var poi : pois.all()) {
            if (!poi.at().dim().equals(here.dim())) continue;
            double d = Math.sqrt(poi.at().x() - here.x() == 0 && poi.at().z() - here.z() == 0 ? 0
                    : Math.pow(poi.at().x() - here.x(), 2) + Math.pow(poi.at().z() - here.z(), 2));
            double factor = 0.5 + d / 64.0;
            switch (poi.kind()) {
                case RANCH -> factors.merge(poi.name(), factor, Math::min);
                case FARM -> { if (!poi.detail().isEmpty()) factors.merge(poi.detail(), factor, Math::min); }
                case MINE -> factors.merge("poi:mine", factor, Math::min);
                default -> { }
            }
        }
        // Prospectable sources share the mine POI price under their own ids.
        Double mine = factors.remove("poi:mine");
        if (mine != null) for (String id : KnowledgeLoader.PROSPECTABLE_IDS) factors.merge(id, mine, Math::min);
        seen.setPoiFactors(factors);
    }

    /** Player assignment entry point (/companion poi). */
    public String assignPoi(String kindName, String name, BlockPos at) {
        Pois.Kind kind;
        try { kind = Pois.Kind.valueOf(kindName.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { return "unknown POI kind " + kindName + " (base farm ranch mine construction station storage portal)"; }
        var data = WorldData.get(level().getServer());
        data.pois(me.dataOwner()).assign(kind, name, WorldData.spot(level(), at), 32);
        data.changed();
        reporter.event("poi", "assignPoi", kind.name().toLowerCase(Locale.ROOT), at, name);
        return kind.name().toLowerCase(Locale.ROOT) + " '" + name + "' set at " + at.toShortString()
                + " - work of that kind happens there until cleared";
    }

    public String clearPoi(String kindName, String name) {
        Pois.Kind kind;
        try { kind = Pois.Kind.valueOf(kindName.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { return "unknown POI kind " + kindName; }
        var data = WorldData.get(level().getServer());
        boolean removed = data.pois(me.dataOwner()).remove(kind, name);
        if (removed) data.changed();
        return removed ? "cleared " + kindName + (name == null ? "" : " '" + name + "'") : "no such POI";
    }

    public String poiSummary() {
        var all = WorldData.get(level().getServer()).pois(me.dataOwner()).all();
        if (all.isEmpty()) return "none";
        StringBuilder b = new StringBuilder();
        for (var p : all) b.append(p.kind()).append(' ').append(p.name()).append(" @ ").append(p.at().dim())
                .append(' ').append(p.at().show()).append(" r=").append(p.radius())
                .append(p.detail().isEmpty() ? "" : " (" + p.detail() + ")").append("; ");
        return b.toString();
    }
}
