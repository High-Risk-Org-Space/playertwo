package dev.playertwo.mc.category.communication;

import dev.playertwo.core.brain.Explain;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.report.EventRing;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.DebugLog;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Communication owner (docs/entitybody-topology-map.md): what the companion
 * says, the current problem it reports, the debug trace, and the decision
 * timeline failure dumps read. Callers state intent — a message, a problem,
 * a decision with its reason — and this class owns suppression, expiry and
 * recording. Extracted from EntityBody with identical semantics; EntityBody
 * delegates.
 */
public final class Reporter {
    private final CompanionEntity me;
    private CommunicationHost host;
    private float diagHealth;
    private int diagUntil;
    private long lastDiagWall;
    private String lastBlockedKey;
    private int lastBlockedTick;
    private final EventRing events = new EventRing(300);
    private String problem = "";
    private int problemAt;
    private String lastDbg = "";
    private int lastDbgTick = -1000, suppressed;
    private final java.util.Set<String> warnedUnexpected = new java.util.HashSet<>();

    public Reporter(CompanionEntity me) {
        this.me = me;
    }

    public void bind(CommunicationHost host) { this.host = host; }

    public void fail(String why) { problem = why; problemAt = me.tickCount; dbg("problem: " + why); }

    public String problem() { return me.tickCount - problemAt < 1200 ? problem : ""; }

    public void clearProblem() { problem = ""; }

    public void say(String message) {
        ServerPlayer owner = me.ownerPlayer();
        Component c = Component.literal("<" + me.getName().getString() + "> " + message);
        if (owner != null) owner.sendSystemMessage(c);
        else ((net.minecraft.server.level.ServerLevel) me.level()).getServer().getPlayerList().broadcastSystemMessage(c, false);
    }

    public void debug(String line) {
        if (line.startsWith("goal ") && !line.endsWith("(idle chore)")) DebugLog.markTask(me.getName().getString());
        dbg(line);
    }

    /** Same line again within 5 s is counted, not repeated, so a stuck loop doesn't bury the log. */
    public void dbg(String line) {
        if (line.equals(lastDbg) && me.tickCount - lastDbgTick < 100) { suppressed++; return; }
        if (suppressed > 0) DebugLog.log(me.getName().getString(), "(previous line repeated " + suppressed + " more times)");
        suppressed = 0; lastDbg = line; lastDbgTick = me.tickCount;
        DebugLog.log(me.getName().getString(), line);
    }

    /** Record one detailed action for the failure dump: subsystem, caller, target, mining
     *  before/after, navigation state, position, reason. Repeats collapse in the ring. */
    public void event(String subsystem, String caller, String action, BlockPos at,
                      float miningBefore, float miningAfter, String reason) {
        // Also to the debug log (dbg suppresses consecutive identical lines for
        // 100t): the stall detector reads log lines live, the ring only reaches
        // the post-stall dump — registerPoi x19435 (segment 51304101027) was
        // counted in the dump but invisible to any detector while it repeated.
        // Not dbg(): identical-line suppression hid replanned identical
        // commits from the log (audit 2 run 51444077622, 44 step events with
        // no commit line), so the decision trace could not prove why the
        // remaining path changed. Every decision event is logged.
        DebugLog.log(me.getName().getString(), "decision-event " + subsystem + "/" + caller + "/" + action
                + (at == null ? "" : " @ " + at.toShortString())
                + (reason == null || reason.isEmpty() ? "" : " " + reason));
        events.add(new EventRing.Event(me.tickCount, subsystem, caller, action,
                at == null ? "" : at.toShortString(), miningBefore, miningAfter,
                me.getNavigation().isDone() ? "idle" : "moving",
                me.blockPosition().toShortString(), reason == null ? "" : reason));
    }

    /** Same event, with the body's current mining progress recorded before and after. */
    public void event(String subsystem, String caller, String action, BlockPos at, String reason) {
        float mining = host.mining();
        event(subsystem, caller, action, at, mining, mining, reason);
    }

    /** Brain decision (goal/plan/step/idle/stop) recorded with tick, position and reason. */
    public void decision(String action, String target, String reason) {
        DebugLog.log(me.getName().getString(), "decision-event decision/brain/" + action
                + (target == null || target.isEmpty() ? "" : " " + target)
                + (reason == null || reason.isEmpty() ? "" : " " + reason));
        events.add(new EventRing.Event(me.tickCount, "decision", "brain", action,
                target == null ? "" : target, -1, -1,
                me.getNavigation().isDone() ? "idle" : "moving",
                me.blockPosition().toShortString(), reason == null ? "" : reason));
    }

    /** The last meaningful actions/decisions, oldest first, for /companion debug events and dumps. */
    public List<String> recentEvents(int n) { return events.meaningfulTail(n); }

    private CompanionEntity body() { return host.me(); }

    public String debug() {
        var me = body();
        return "job=" + host.jobKey() + " target=" + (host.target() == null ? "none" : host.target().toShortString()) + " navDone=" + me.getNavigation().isDone()
                + " onGround=" + me.onGround() + " inWater=" + me.isInWater() + " idleTicks=" + host.idleTicks() + " scanCd=" + host.scanCooldown()
                + " blockBelow=" + host.level().getBlockState(me.blockPosition().below()).getBlock().getDescriptionId()
                + " search=" + (host.searchPlan() == null ? "none" : host.searchPlan().describe() + " leg=" + (host.searchLegTarget() == null ? "none" : host.searchLegTarget().toShortString()) + " covered=" + host.coverage().covered())
                + " skipped=" + host.skipUntilSize() + " noProgress=" + host.noProgress() + " absorbed=" + host.absorbed() + " noAi=" + me.isNoAi() + " mainhand=" + me.getMainHandItem();
    }

    public String activity() {
        var me = body();
        String at = host.dragonBusy() ? host.dragonActivity()
                : me.brain().goal() instanceof Goal.Build b ? "building the " + b.name() + (host.buildAnchor() == null ? "" : " at " + host.buildAnchor().toShortString())
                : host.explorerActive() ? host.explorerDescribe()
                : host.restocking() ? "collecting blocks to climb with (" + host.scaffoldCount() + "/" + host.restockWant() + ")" + host.digging(host.restockAt())
                : host.escaping() ? "heading up to the surface"
                : host.pillarBase() != null ? "pillaring up"
                : host.detour() != null ? "clearing the way" + host.digging(host.detour())
                : host.station() != null ? "working at " + host.station().toShortString()
                : host.target() != null ? (host.mining() > 0 ? "mining" + host.digging(host.target()) : "going to " + host.blockName(host.target()) + " at " + host.target().toShortString())
                : host.prospectActive() ? "prospecting " + host.prospectId() + (host.mining() > 0 ? host.digging(host.miningAt()) : "")
                : !me.getNavigation().isDone() ? "walking" : "standing by";
        return at;
    }

    public String doing() {
        var me = body();
        if (host.dragonBusy()) return host.dragonActivity();
        if (me.brain().goal() instanceof Goal.Build b) return "building the " + b.name();
        if (host.explorerActive()) return host.explorerDescribe();
        if (host.restocking()) return "collecting blocks to climb with (" + host.scaffoldCount() + " of " + host.restockWant() + ")";
        if (host.escaping()) return "making my way back up to the surface";
        if (host.pillarBase() != null) return "building up to reach it";
        if (host.detour() != null) return "clearing " + host.blockName(host.detour()).replace('_', ' ') + " out of the way";
        if (host.target() != null) return (host.mining() > 0 ? "breaking the " : "walking to the ") + host.blockName(host.target()).replace('_', ' ');
        if (host.station() != null) return "busy at the " + host.blockName(host.station()).replace('_', ' ');
        if (host.prospectActive()) return "digging to look for " + Explain.name(host.prospectId());
        return me.getNavigation().isDone() ? "looking for what to do next" : "walking";
    }

    public String debugSnapshot() {
        var me = body();
        return "pos=" + me.blockPosition().toShortString() + " target=" + (host.target() == null ? "none" : host.target().toShortString()) + " detour=" + (host.detour() == null ? "none" : host.detour().toShortString())
                + " nav=" + (me.getNavigation().isDone() ? "idle" : "moving") + " onGround=" + me.onGround() + " inWater=" + me.isInWater() + " mining=" + host.mining()
                + " health=" + me.getHealth() + " fall=" + me.fallDistance + " motionY=" + String.format(Locale.ROOT, "%.2f", me.getDeltaMovement().y)
                + " tools=" + host.toolDurability()
                + " station=" + host.station() + " scaffold=" + host.scaffoldSize() + " skipped=" + host.skipUntilSize() + " hand=" + me.getMainHandItem()
                + " navSkip=" + (host.navSkipTarget() == null ? "none" : host.navSkipTarget().toShortString() + " until" + host.navSkipUntil())
                + " planFailedUntil=" + host.navPlanFailedUntil() + " approach=" + (host.approachNodes() == null ? "none" : host.approachNodes().size() + " nodes")
                + " hunt=" + host.huntKey() + " prey=" + (host.huntPrey() == null ? "none" : host.huntPrey().blockPosition().toShortString() + "/" + (int) host.huntPrey().getHealth() + "hp")
                + " drop=" + (host.lastDropAt() == null ? "none" : host.lastDropAt().toShortString()) + " inv=" + host.inventory();
    }

    public List<String> failureDumpLines() {
        var me = body();
        var level = host.level();
        List<String> out = new ArrayList<>();
        BlockPos feet = me.blockPosition();
        out.add("state: dim=" + level.dimension().location() + " pos=" + feet.toShortString()
                + " exact=" + String.format(Locale.ROOT, "%.2f,%.2f,%.2f", me.getX(), me.getY(), me.getZ())
                + " biome=" + level.getBiome(feet).unwrapKey().map(k -> k.location().toString()).orElse("?")
                + " gametime=" + level.getGameTime() + " daytime=" + level.getDayTime()
                + " difficulty=" + level.getDifficulty() + " raining=" + level.isRaining() + " thundering=" + level.isThundering()
                + " canSeeSky=" + level.canSeeSky(feet.above()) + " surfaceAround=" + host.surfaceAround()
                + " timeOfDay=" + (level.getDayTime() % 24000)
                + " monsters128=" + level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                        me.getBoundingBox().inflate(128),
                        m -> m.getType().getCategory() == net.minecraft.world.entity.MobCategory.MONSTER).size()
                + " spiders128=" + level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        me.getBoundingBox().inflate(128),
                        e -> host.typeId(e).equals("minecraft:spider")).size());
        var nearestSpider = level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        me.getBoundingBox().inflate(160),
                        e -> host.typeId(e).equals("minecraft:spider") && e.isAlive())
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        var nearestCow = level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        me.getBoundingBox().inflate(160),
                        e -> host.typeId(e).equals("minecraft:cow") && e.isAlive())
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        out.add(host.spawnerStats()
                + " nearestSpider=" + (nearestSpider == null ? "none"
                        : nearestSpider.blockPosition().toShortString()
                                + " dist=" + String.format(Locale.ROOT, "%.1f", Math.sqrt(me.distanceToSqr(nearestSpider))))
                + " nearestCow=" + (nearestCow == null ? "none"
                        : nearestCow.blockPosition().toShortString()
                                + " dist=" + String.format(Locale.ROOT, "%.1f", Math.sqrt(me.distanceToSqr(nearestCow)))));
        out.add("body: health=" + me.getHealth() + "/" + me.getMaxHealth()
                + " hunger=" + host.hungerFood() + "/20 saturation=" + host.hungerSaturation()
                + " air=" + me.getAirSupply() + " xpLevel=" + host.experienceLevel()
                + " onGround=" + me.onGround() + " inWater=" + me.isInWater() + " inLava=" + me.isInLava() + " inWall=" + me.isInWall()
                + " fall=" + me.fallDistance + " motion=" + me.getDeltaMovement() + " effects=" + me.getActiveEffects());
        var brain = me.brain();
        out.add("goal: " + brain.goal() + (brain.idleDriven() ? " (idle chore)" : "")
                + " queued=" + brain.queued()
                + (brain.goal() instanceof Goal.Obtain o
                        ? " have=" + host.count(o.item()) + " need=" + o.count() : "")
                + (brain.problem().isEmpty() ? "" : " problem=" + brain.problem()));
        if (brain.goal() instanceof Goal.Obtain obtain)
            out.add("sources: " + host.sourceLines(obtain.item()));
        out.add("sampling notes: " + host.samplingNotes());
        var plan = brain.plan();
        out.add("plan: " + (plan.isEmpty() ? "none remaining"
                : (brain.planSize() - plan.size() + 1) + "/" + brain.planSize() + " current=" + plan.get(0)
                        + " remaining=" + plan.subList(0, Math.min(12, plan.size()))
                        + (plan.size() > 12 ? " +" + (plan.size() - 12) + " more" : "")));
        out.add("pois: " + host.poiSummary());
        out.add("activity: " + activity() + " problem=" + problem() + " stuckLevel=" + host.stuckLevel() + " escaping=" + host.escaping());
        out.add("job: key=" + host.jobKey() + " ticks=" + host.jobTicks() + "/" + host.jobTotalTicks() + " anchor=" + host.jobAnchor()
                + " target=" + host.target() + " detour=" + host.detour() + " station=" + host.station() + " restocking=" + host.restocking()
                + " scaffold=" + host.scaffold() + " skipUntil=" + host.skipUntil());
        out.add("prospect: id=" + host.prospectId() + " active=" + host.prospectActive() + " y=" + host.prospectY() + " heading=" + host.pdir()
                + " cursor=" + host.prospectCursor() + " cyc=" + host.prospectCyc() + " k=" + host.prospectK()
                + " advances=" + host.prospectAdvances() + " blocked=" + host.prospectBlocked() + " lastTick=" + host.lastProspectTick()
                + " phaseTicks water=" + host.prospectWaterTicks() + " stair=" + host.prospectStairTicks()
                + " branch=" + host.prospectBranchTicks() + " wedgedTotal=" + host.prospectWedgedTotal()
                + " relocateTotal=" + host.prospectRelocateTotal()
                + " retrieveTotalTicks=" + host.retrieveTotalTicks() + " inWallTicks=" + host.inWallTicks()
                + " toolBreakTotal=" + host.toolBreakTotal());
        out.add("mining: progress=" + host.mining() + " at=" + host.miningAt() + " perCell=" + host.cellProgress());
        out.add("inventory: " + host.inventory());
        out.add("tools: " + host.toolDurability() + " hand=" + me.getMainHandItem() + " offhand=" + me.getOffhandItem());
        out.add("per-direction dig evaluation (tunnel / stair-down / stair-up cells, read-only):");
        for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos a = feet.relative(dir);
            out.add("  " + dir + " tunnel dest=" + a.toShortString() + " " + digReason(java.util.List.of(a, a.above()), a)
                    + " | stair-down dest=" + a.below().toShortString() + " " + digReason(java.util.List.of(a.above(), a, a.below()), a.below())
                    + " | stair-up dest=" + a.above().toShortString() + " " + digReason(java.util.List.of(a.above(), a.above(2)), a.above()));
        }
        out.add("block map 3x3 by layer (rows z-1..z+1, cols x-1..x+1, @ = companion feet/head):");
        for (int dy = 2; dy >= -5; dy--) {
            StringBuilder layer = new StringBuilder("  y=" + (feet.getY() + dy) + ":");
            for (int dz = -1; dz <= 1; dz++) {
                layer.append(" [");
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx > -1) layer.append(", ");
                    layer.append(dx == 0 && dz == 0 && (dy == 0 || dy == 1) ? "@" : host.blockName(feet.offset(dx, dy, dz)));
                }
                layer.append(']');
            }
            out.add(layer.toString());
        }
        StringBuilder sym = new StringBuilder("symbol map 5x5 (~ water, ! lava, # solid, + passable, . air, @ itself):");
        for (int dy = 2; dy >= -1; dy--) {
            sym.append("  y").append(dy >= 0 ? "+" : "").append(dy).append('=');
            for (int dz = -2; dz <= 2; dz++) {
                if (dz > -2) sym.append('/');
                for (int dx = -2; dx <= 2; dx++) sym.append(dx == 0 && dz == 0 && (dy == 0 || dy == 1) ? '@' : symbol(feet.offset(dx, dy, dz)));
            }
        }
        out.add(sym.toString());
        host.snapshots().add(me.tickCount, debugSnapshot());
        out.add("last snapshots (distinct, repeats collapsed):");
        host.snapshots().lines().forEach(l -> out.add("  " + l));
        out.add("movement (waypoints/stops, repeats collapsed):");
        host.movement().lines().forEach(l -> out.add("  " + l));
        out.add("decision/action timeline (meaningful events, repeats collapsed):");
        recentEvents(60).forEach(l -> out.add("  " + l));
        return out;
    }

    public String digReason(java.util.List<BlockPos> cells, BlockPos dest) {
        var me = body();
        var level = host.level();
        for (BlockPos cell : cells) {
            BlockState st = level.getBlockState(cell);
            if (st.isAir() || !st.getFluidState().isEmpty() && !st.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) continue;
            if (host.lavaUnsafe(cell)) return "BLOCKED lava beside " + cell.toShortString() + "=" + host.blockName(cell);
            if (st.getDestroySpeed(level, cell) < 0) return "BLOCKED unbreakable " + cell.toShortString() + "=" + host.blockName(cell);
            if (cell.equals(me.blockPosition().below())) return "BLOCKED own floor (never dig straight down)";
            return "dig " + cell.toShortString() + "=" + host.blockName(cell);
        }
        if (host.lavaUnsafe(dest)) return "BLOCKED lava beside dest=" + host.blockName(dest);
        if (!level.getFluidState(dest.below()).isEmpty()) return "BLOCKED fluid under landing=" + host.blockName(dest.below());
        if (!host.solid(dest.below()))
            return host.scaffoldItem() != null ? "bridge landing with " + host.scaffoldItem() + " at " + dest.below().toShortString()
                    : "BLOCKED cave drop under landing, no scaffold";
        return "step to " + dest.toShortString() + "=" + host.blockName(dest) + " floor=" + host.blockName(dest.below());
    }

    public void diagnose() {
        var me = body();
        if (me.getHealth() < diagHealth) diagUntil = me.tickCount + 200;
        diagHealth = me.getHealth();
        if (me.tickCount % 20 != 0) return;
        long now = System.currentTimeMillis();
        if (now - lastDiagWall < 1000) return; // at unlimited tick rate, once per game second is a log flood
        if (me.isUnderWater() || me.getAirSupply() < me.getMaxAirSupply() || me.isInLava() || me.isInWall() || host.stuckLevel() > 0 || me.tickCount < diagUntil) { lastDiagWall = now; diag(""); }
    }

    public void diag(String why) {
        var me = body();
        BlockPos feet = me.blockPosition(), head = BlockPos.containing(me.getX(), me.getEyeY(), me.getZ());
        Vec3 v = me.getDeltaMovement();
        DebugLog.log(me.getName().getString(), String.format(Locale.ROOT, "diag %sair=%d/%d health=%.1f pos=%.2f,%.2f,%.2f motion=%.2f,%.2f,%.2f %s%s%s overhead: %s | %s",
                why.isEmpty() ? "" : why + " ", me.getAirSupply(), me.getMaxAirSupply(), me.getHealth(), me.getX(), me.getY(), me.getZ(), v.x, v.y, v.z,
                me.isUnderWater() ? "head-under " : "", me.onGround() ? "on-ground " : "", me.getNavigation().isDone() ? "nav-idle" : "nav-moving", overhead(head), activity()));
        StringBuilder b = new StringBuilder("diag blocks (~ water, ! lava, # solid, + passable, . air, @ itself)");
        for (int dy = 2; dy >= -1; dy--) {
            b.append("  y").append(dy >= 0 ? "+" : "").append(dy).append('=');
            for (int dz = -2; dz <= 2; dz++) {
                if (dz > -2) b.append('/');
                for (int dx = -2; dx <= 2; dx++) b.append(dx == 0 && dz == 0 && (dy == 0 || dy == 1) ? '@' : symbol(feet.offset(dx, dy, dz)));
            }
        }
        DebugLog.log(me.getName().getString(), b.toString());
    }

    public char symbol(BlockPos p) {
        var level = host.level();
        BlockState s = level.getBlockState(p);
        var fluid = s.getFluidState();
        if (!s.getCollisionShape(level, p).isEmpty()) return '#';
        if (!fluid.isEmpty()) return fluid.is(net.minecraft.tags.FluidTags.LAVA) ? '!' : '~';
        return s.isAir() ? '.' : '+';
    }

    public String overhead(BlockPos head) {
        var level = host.level();
        boolean inFluid = !level.getFluidState(head).isEmpty();
        for (int up = 0; up <= 64; up++) {
            BlockPos p = head.above(up);
            if (!level.getBlockState(p).getCollisionShape(level, p).isEmpty()) return host.blockName(p) + " " + up + " up";
            if (inFluid && level.getFluidState(p).isEmpty()) return "surface " + up + " up";
        }
        if (inFluid) return "water for 64+";
        return level.canSeeSky(head) ? "clear (sky)" : "clear 64+ (no sky)";
    }

    public void blockedEvent(BlockPos at, String reason) {
        var me = body();
        host.lastBlockedReason(reason);
        String key = reason + "@" + me.blockPosition().toShortString();
        if (key.equals(lastBlockedKey) && me.tickCount - lastBlockedTick < 100) return;
        lastBlockedKey = key; lastBlockedTick = me.tickCount;
        event("nav", "digCells", "blocked", at,
                reason + " escaping=" + host.escaping() + " prospect=" + host.prospectActive() + " activity=" + activity());
    }

    public void noteStairBlocked(BlockPos p, net.minecraft.core.Direction dir, java.util.List<BlockPos> cells, BlockPos dest) {
        if (!p.equals(host.stairBlockedAt())) { host.stairBlockedAt(p.immutable()); host.stairBlockedDirs().clear(); host.stairDumped(false); }
        StringBuilder cellText = new StringBuilder();
        for (BlockPos c : cells) cellText.append(c.toShortString()).append('=').append(host.blockName(c)).append(' ');
        host.stairBlockedDirs().put(dir, "cells[" + cellText.toString().trim() + "] dest=" + dest.toShortString()
                + "=" + host.blockName(dest) + " below=" + host.blockName(dest.below()) + " reason=" + host.lastBlockedReason());
        if (host.stairBlockedDirs().size() == 4 && !host.stairDumped()) { host.stairDumped(true); dumpStairBlocked(p); }
    }

    public void dumpStairBlocked(BlockPos p) {
        var me = body();
        dbg("STAIR BLOCKED ALL DIRECTIONS pos=" + p.toShortString() + " prospect=" + host.prospectId() + " prospectY=" + host.prospectY()
                + " health=" + me.getHealth() + " scaffold=" + host.scaffoldItem());
        for (var e : host.stairBlockedDirs().entrySet()) dbg("STAIR BLOCKED " + e.getKey() + " " + e.getValue());
        for (int dy = 2; dy >= -5; dy--) {
            StringBuilder layer = new StringBuilder("STAIR DUMP y=" + (p.getY() + dy) + " (rows z-1..z+1, cols x-1..x+1):");
            for (int dz = -1; dz <= 1; dz++) {
                layer.append(" [");
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx > -1) layer.append(", ");
                    layer.append(host.blockName(p.offset(dx, dy, dz)));
                }
                layer.append(']');
            }
            dbg(layer.toString());
        }
        event("prospect", "stair", "blocked-all-directions", p, host.stairBlockedDirs().toString());
    }

    public void dumpBeFields(String label, BlockPos cell) {
        var be = host.level().getBlockEntity(cell);
        if (be == null) { dbg(label + " be fields: no block entity at " + cell.toShortString()); return; }
        StringBuilder out = new StringBuilder();
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            for (var f : c.getDeclaredFields()) out.append(f.getName()).append(':').append(f.getType().getSimpleName()).append(' ');
            for (var m : c.getDeclaredMethods())
                if (m.getName().toLowerCase().contains("connection") || m.getName().toLowerCase().contains("lens")
                        || m.getName().toLowerCase().contains("augment") || m.getName().toLowerCase().contains("inventory"))
                    out.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
        }
        dbg(label + " be fields " + be.getClass().getName() + " " + out);
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass())
            for (var f : c.getDeclaredFields()) if (f.getName().equals("transmitter")) {
                try {
                    f.setAccessible(true); Object tr = f.get(be);
                    if (tr == null) continue;
                    StringBuilder tm = new StringBuilder();
                    for (Class<?> c2 = tr.getClass(); c2 != null; c2 = c2.getSuperclass()) {
                        for (var f2 : c2.getDeclaredFields()) tm.append(f2.getName()).append(':').append(f2.getType().getSimpleName()).append(' ');
                        for (var m : c2.getDeclaredMethods()) tm.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
                    }
                    dbg(label + " transmitter " + tr.getClass().getName() + " " + tm);
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    if (warnedUnexpected.add("dumpBeFields.transmitter"))
                        dbg("unexpected reflection error at dumpBeFields.transmitter: " + e);
                }
            }
    }

    public String altarDiag(BlockPos altar) {
        var be = host.level().getBlockEntity(altar);
        if (be == null) return "no block entity";
        var names = new java.util.TreeSet<String>();
        for (var m : be.getClass().getMethods()) {
            String name = m.getName().toLowerCase();
            if (name.contains("sacrif") || name.contains("tank") || name.contains("essence") || name.contains("fill"))
                names.add(m.getName() + "/" + m.getParameterCount());
        }
        return be.getClass().getName() + " " + names;
    }

    public void logCharge(dev.playertwo.core.adapter.RecipeSupport sup, dev.playertwo.core.adapter.AdapterRegistry.Setup setup) {
        var me = body();
        if (setup == null || setup.powerPerTick() <= 0 || host.stationWait() % 200 != 1) return;
        long energy = host.stationEnergy();
        long rate = energy >= 0 && host.chargeSeenAt() > 0 && me.tickCount > host.chargeSeenAt()
                ? Math.max(0, (energy - host.chargeSeen()) / (me.tickCount - host.chargeSeenAt())) : 0;
        dbg(sup.station() + " charge energy=" + energy + " rate=" + rate + "/t modelled="
                + setup.powerPerTick() + "/t waited=" + host.stationWait() / 20 + "s");
        if (energy >= 0) { host.chargeSeen(energy); host.chargeSeenAt(me.tickCount); }
    }
}
