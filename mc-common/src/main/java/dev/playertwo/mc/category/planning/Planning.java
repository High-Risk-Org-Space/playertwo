package dev.playertwo.mc.category.planning;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.nav.ApproachPath;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.KnowledgeLoader;
import dev.playertwo.mc.WorldData;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;

/**
 * Planning owner (docs/entitybody-topology-map.md): dispatch of priced
 * sources to the category that works them ({@code gather}), job and
 * order bookkeeping ({@code job}, {@code work}, {@code nextOrder},
 * {@code offShift}, anchors), the search-leg plan ({@code searchStep}),
 * give-up and watchdog patience, approach path commitment
 * ({@code commitPath}, {@code startApproach}, skips), and station setup
 * variant choice. Body state stays in EntityBody and is reached through
 * {@link PlanningHost}. Extracted from EntityBody with identical
 * semantics; EntityBody keeps delegating wrappers.
 */
public final class Planning {
    /** A gather step may go this long without any sign of progress (movement, loot, digging) before the brain re-plans... */
    private static final int GIVE_UP_TICKS = 20 * 60;
    /** ...and never this long overall, however busy it looks: a staircase down plus a branch is slow, an endless loop isn't allowed. */
    private static final int HARD_CAP_TICKS = 20 * 1800;
    private static final int STUCK_TICKS = 100; // 5 s of work with no movement, loot or digging progress

    private final PlanningHost host;
    private int wdProspectAdvances = -1;
    private int wdProspectProgressTick = -1;
    private int jobProspectAdvances = -1;
    private boolean wdEscapeTried;
    private int waterLegSkips;
    private int waterRelocates;
    private BlockPos lastWaterRelocateFrom;
    private boolean wdWasEscaping;
    private BlockPos wdStuckOrigin;

    public Planning(PlanningHost host) {
        this.host = host;
    }

    /** Limit what gathering may touch (null: no limit), for work confined to an area. */
    public void restrict(java.util.function.Predicate<BlockPos> area) { host.within(area); }

    public Status job(Goal.Job job) { return host.job(job); }

    public Status work(dev.playertwo.core.work.Order order) { return host.run(order); }

    public java.util.Optional<dev.playertwo.core.work.Order> nextOrder(Map<Integer, Long> lastWorked, Set<Integer> resting) {
        var orders = host.orders();
        return orders.candidates(host.number(), o -> !resting.contains(o.id()) && host.here( o.at()) && host.roleTakes(o.job())
                && host.me().blockPosition().distSqr(WorldData.pos(o.at())) <= 128 * 128
                && !(o.redstonePause() && host.level().hasChunkAt(WorldData.pos(o.at())) && host.level().hasNeighborSignal(WorldData.pos(o.at()))), lastWorked)
                .stream().findFirst();
    }


    public void offShift(boolean sleeping) {
        var home = host.orders().place("home");
        if (home.isEmpty()) { host.followOwner(4.0); return; }
        if (!host.here( home.get())) { host.navigate(home.get().dim(), WorldData.pos(home.get())); return; }
        BlockPos to = WorldData.pos(home.get());
        if (host.me().blockPosition().distSqr(to) > 16) host.travel(to);
        else { host.me().getNavigation().stop(); if (sleeping && host.me().tickCount % 200 == 0) host.me().heal(1); }
    }

    /** Standing still on purpose (a line in the water, a brew, a watch): not a sign of being stuck. */
    public void patient() { host.wdProgressTick(host.me().tickCount); host.jobTicks(0); }

    /** Standing still in a fight (under a canopy, holding range): watchdog-calm, but the job clock still runs. */
    public void stillPatient() { host.wdProgressTick(host.me().tickCount); }

    public void markWork() { host.wdWorkTick(host.me().tickCount); if (host.stuckFlag()) host.stuckFlag(false); }

    /** True once if the watchdog decided this job is hopeless; the brain gets FAILED and re-plans. */
    public boolean stuckAbort() {
        markWork();
        if (!host.pendingAbort()) return false;
        host.pendingAbort(false); endJob(); host.releaseStation();
        return true;
    }

    public void watchdog() {
        int t = host.me().tickCount;
        if (t - host.wdWorkTick() > 5) { host.wdProgressTick(t); host.wdAnchor(host.me().blockPosition()); host.stuckLevel(0); wdEscapeTried = false; wdWasEscaping = false; wdStuckOrigin = null; host.pendingAbort(false); return; } // not working on anything
        boolean escaping = host.escaping();
        if (wdWasEscaping && !escaping && host.surfaceHere()) {
            host.stuckLevel(0); wdEscapeTried = false; wdStuckOrigin = null; host.wdProgressTick(t); host.pendingAbort(false);
        }
        // Active step (walkTo/ranch/etc.) cleared escaping before surfacing without progress: abort now instead of suppressing stuckAbort.
        boolean escapeClearedMidStuck = wdWasEscaping && !escaping && !host.surfaceHere() && !host.me().isInWater() && host.stuckLevel() >= 2;
        wdWasEscaping = escaping;
        int inv = 0;
        inv = host.carriedCount();
        boolean moved = host.wdAnchor() == null || host.me().blockPosition().distSqr(host.wdAnchor()) > 4;
        boolean gained = inv != host.wdInv(), dug = host.mining() != host.wdMining() && host.mining() > 0;
        if (moved) { host.wdAnchor(host.me().blockPosition()); }
        if (moved || gained || dug || host.station() != null) host.wdProgressTick(t);
        if (host.stuckLevel() > 0 && !host.escaping() && wdStuckOrigin != null
                && host.me().blockPosition().distSqr(wdStuckOrigin) >= 256) {
            host.stuckLevel(0); wdEscapeTried = false; wdStuckOrigin = null; host.pendingAbort(false);
        }
        // Only gaining the wanted item buys more search time. Any inventory change or
        // unrelated digging (pillaring/scaffold churn while searching for an unseen
        // block) resetting the clock let one cobbled_deepslate search run a whole
        // foundation milestone (segments 51206786809: job ticks 290/290 at cap).
        if (host.jobItem() != null && host.count(host.jobItem()) > host.jobHaveMark()) { host.jobHaveMark(host.count(host.jobItem())); host.jobTicks(0); }
        if (gained) { host.stuckLevel(0); wdEscapeTried = false; wdStuckOrigin = null; }
        host.wdInv(inv); host.wdMining(host.mining());
        if (escapeClearedMidStuck && !moved && !gained && !dug && host.station() == null) {
            host.pendingAbort(true);
            return;
        }
        // An approach route being followed is bounded work, not being stuck: its step timeout
        // replans, and after three replans the block is skipped for five minutes. Aborting the
        // job here instead is what turned unreachable ore into a watchdog loop (issue #64).
        if (host.approachNodes() != null && !host.restocking() && t - host.approachStepSince() < 700) { host.wdProgressTick(t); return; }
        // Active prospecting is bounded by its own wedge/advance caps; only keep watchdog
        // suppressed when prospecting itself is actively advancing (not during approachDrops/nav).
        boolean prospectProgress = false;
        if (host.prospectActive()) {
            int adv = host.prospectAdvances();
            if (adv != wdProspectAdvances || dug || moved) {
                wdProspectAdvances = adv;
                wdProspectProgressTick = t;
                prospectProgress = true;
            }
        } else {
            wdProspectAdvances = -1;
        }
        if (host.prospectActive() && !host.escaping() && host.approachTarget() == null
                && (prospectProgress || t - wdProspectProgressTick < 200)) {
            host.wdProgressTick(t); host.stuckLevel(0); wdEscapeTried = false; wdStuckOrigin = null; host.pendingAbort(false); return;
        }
        if (t - host.wdProgressTick() < STUCK_TICKS) return;
        host.wdProgressTick(t); host.stuckLevel(host.stuckLevel() + 1);
        if (wdStuckOrigin == null) wdStuckOrigin = host.me().blockPosition();
        if (host.stuckLevel() <= 2 || host.stuckLevel() % 20 == 0) host.dbg("STUCK level " + host.stuckLevel() + ": " + host.debugSnapshot());
        host.event("watchdog", "watchdog", "stuck", host.target(), "level " + host.stuckLevel() + " escaping=" + host.escaping()
                + " miningAt=" + host.miningAt() + " activity=" + host.activity());
        host.me().getNavigation().stop();
        giveUp("watchdog stuck level " + host.stuckLevel()); host.wanderTo(null); if (!host.escaping()) host.pillarBase(null); // mid-escape the pillar jump is the progress
        if (host.restockAt() != null) {
            BlockPos rAt = host.restockAt();
            host.skipRegistry().record(rAt.getX(), rAt.getY(), rAt.getZ(), t, "restock watchdog stuck", host.cellFingerprint(rAt));
            host.restockAt(null);
        }
        // Enclosed counts too: trapped inside its own shelter (roof overhead, doorway
        // path failing) is only ~3 below the heightmap, so below(6) never fired and
        // every gather failed "can't get to" in place (foundation run 50664070271).
        boolean enclosed = host.enclosedHere();
        boolean escapeStarted = false;
        if (host.stuckLevel() >= 2 && !wdEscapeTried && !host.level().dimensionType().hasCeiling() && (host.belowWide(6) || enclosed || host.inOpenShaft()) && !host.escaping() && !host.me().isInWater() && !host.escapeCoolingDown()) {
            wdEscapeTried = true;
            escapeStarted = true;
            host.escaping(true); host.event("escape", "watchdog", "start", null, "stuck below ground enclosed=" + enclosed); host.dbg("stuck below ground: heading up");
        }
        wdWasEscaping = host.escaping();
        // While escaping, the ascent itself is the recovery: aborting the gather step stops the only
        // call that drives ascend(), and the brain re-plans into the same shaft forever (nightly 50568493067).
        // When an active step ignores escaping (stuckLevel >= 3 without ascend resetting pendingAbort) or
        // prospecting is stale/stopped, do not suppress pendingAbort forever.
        // Wait before aborting an active cross-country search leg so searchStep can rotate past blocked bearings first.
        boolean walkingSearch = host.searchLegTarget() != null && host.target() == null && !host.escaping();
        if (host.stuckLevel() >= (walkingSearch ? 4 : 2) && (!host.escaping() || host.stuckLevel() >= 3 && !escapeStarted)
                && (!walkingSearch || t - host.searchLegProgressAt() >= 350)
                && (!host.prospectActive() || t - host.lastProspectTick() >= 200 || host.stuckLevel() >= 14))
            host.pendingAbort(true); // active prospecting relocates itself; abort when stale/stopped (diamond run 52102105335) or after 1400t, while avoiding surface abort loops (run 50797557370)
        else if (host.me().onGround()) host.me().getJumpControl().jump();
    }

    public String stateFingerprint() {
        BlockPos p = host.me().blockPosition();
        return host.level().dimension().location() + "|chunk " + (p.getX() >> 4) + "," + (p.getZ() >> 4)
                + "|" + (host.surfaceHere() ? "surface" : "underground")
                + (host.escapeCoolingDown() ? "|escCool" : "")
                + "|" + (host.level().isDay() ? "day" : "night")
                + "|" + new java.util.TreeMap<>(host.inventory())
                + "|" + new java.util.TreeMap<>(host.stored())
                + "|seen" + host.seen().snapshot();
    }


    public void anchorGoal() { host.jobAnchor(host.me().blockPosition()); host.wanderTo(null); host.searchPlan(null); host.searchLegTarget(null); }


    public void anchorIdle() {
        // Idle chores work around the owner (or the base POI), never wherever the
        // previous job happened to end: chained chores walked 1000+ blocks into
        // unloaded chunks after the base-kit outcome had already completed (#68).
        var owner = host.me().ownerPlayer();
        BlockPos base = host.poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        host.jobAnchor(owner != null && owner.level() == host.me().level() ? owner.blockPosition()
                : base != null ? base : host.me().blockPosition());
        host.wanderTo(null); host.searchPlan(null); host.searchLegTarget(null);
    }


    public Status gather(String item, int count, Source source) {
        // Ranch/hunt check for a herd/prey here first (a spawner farm underground is
        // legitimate work); every other gather gets out of the shaft first. Clearing
        // escaping for MOB here cancelled the ascent a prey-less hunt had just started,
        // so the order wandered underground until it failed (seed 42).
        // Chest fetch is a goto to a known cell: unified navigation digs/stairs
        // there directly, escape ascent must not preempt it (segments run
        // 51229987772 chest fetch failed x15 underground).
        if (host.escaping() && source.kind() != Source.Kind.MOB && source.kind() != Source.Kind.RANCH
                && (source.kind() != Source.Kind.CHEST || host.stuckLevel() >= 2)
                && host.ascend()) { host.pendingAbort(false); markWork(); return Status.RUNNING; }
        if (source.kind() == Source.Kind.BLOCK && host.replantAt() != null && BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS)) host.pendingAbort(false); // waiting on our tree is progress
        if (stuckAbort()) {
            host.fail((host.belowWide(6) || host.inOpenShaft()) ? "I can't get out from underground to reach " + source.id() : "I can't get to " + source.id());
            return Status.FAILED;
        }
        // Drive scaffold restocking here for every gather kind (hunt, ranch, chest, block)
        // so placementNeeded() during travel cannot orphan restocking=true until watchdog aborts.
        if (host.restocking() && host.restock()) { markWork(); return Status.RUNNING; }
        if (source.kind() == Source.Kind.CHEST) {
            String key = item + "|" + count + "|chest";
            if (!key.equals(host.jobKey())) { host.jobKey(key); host.jobItem(item); host.jobBaseline(host.count(item)); host.jobHaveMark(host.jobBaseline()); }
            markWork();
            Status st = host.withdraw(item, count, host.jobBaseline());
            if (st != Status.RUNNING) host.jobKey(null);
            return st;
        }
        if (source.kind() == Source.Kind.PEER) {
            String key = item + "|" + count + "|peer";
            if (!key.equals(host.jobKey())) { host.jobKey(key); host.jobItem(item); host.jobBaseline(host.count(item)); host.jobHaveMark(host.jobBaseline()); }
            markWork();
            Status st = host.borrowFromPeer(item, count, host.jobBaseline());
            if (st != Status.RUNNING) host.jobKey(null);
            return st;
        }
        String key = item + "|" + count + "|" + source.kind() + "|" + source.id();
        if (!key.equals(host.jobKey())) { host.jobKey(key); host.wanted(source.kind() == Source.Kind.BLOCK ? host.wantedBlocks(item, source) : Set.of()); host.lastBulk(null); host.jobItem(item); host.jobBaseline(host.count(item)); host.jobHaveMark(host.jobBaseline()); host.jobTicks(0); host.jobTotalTicks(0); if (host.jobAnchor() == null) {
                // Anchor the job at the shared POI for this work (ranch/farm/mine) so every
                // companion works the same ground; only a first-ever job anchors here.
                var poiKind = source.kind() == Source.Kind.RANCH ? dev.playertwo.core.work.Pois.Kind.RANCH
                        : source.prospectable() ? dev.playertwo.core.work.Pois.Kind.MINE
                        : source.kind() == Source.Kind.BLOCK && (KnowledgeLoader.grows(
                                BuiltInRegistries.BLOCK.get(Compat.id(source.id())))
                                || BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS))
                                ? dev.playertwo.core.work.Pois.Kind.FARM : null;
                BlockPos poi = poiKind == null ? null : host.poiAt(poiKind);
                host.jobAnchor(poi != null ? poi : host.me().blockPosition());
            } host.target(null); host.resetMining("gather", "job switch to " + key); host.scanCooldown(0); host.prospectActive(false); host.clearSurvey(); host.coverage().clear(); host.searchPlan(null); host.searchLegTarget(null); waterLegSkips = 0; waterRelocates = 0; lastWaterRelocateFrom = null; host.event("gather", "gather", "job-switch", null, key); }
        if (host.count(item) - host.jobBaseline() >= count) {
            if (!host.tree().isEmpty() && BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS) && host.finishTree() == Status.RUNNING) {
                host.jobTicks(0); markWork(); return Status.RUNNING;
            }
            if (!host.scaffold().isEmpty() && host.tearDownScaffold() == Status.RUNNING) {
                host.jobTicks(0); markWork(); return Status.RUNNING;
            }
            endJob(); return Status.SUCCESS;
        }
        // The tool this gather needs broke mid-job: fail at once so the brain re-plans with a
        // replacement, instead of prospecting by hand until it falls somewhere (iron segment
        // run 50611815808: pickaxes wore out branch-mining, hand-digging wandered to a fatal fall).
        // Prospectable gathers branch-mine host rock even when drop is by hand
        // (gravel->flint): no pickaxe at all must fail right-tool for replan,
        // not wander underground (segments 51241578378 tools={bow}).
        String needTool = source.tool() != null ? source.tool() : source.prospectable() ? "pickaxe:stone" : null;
        // "any:<tier>" is not a tool requirement: no catalog kind is "any", so its
        // acceptable list is empty and the check refused every such gather. Cobweb
        // string is stamped any:wood, so after the spider search failed the cobweb
        // fallback died with "I don't have the right tool for minecraft:cobweb"
        // while holding two stone swords (wave-2 regression).
        if (source.kind() == Source.Kind.BLOCK && needTool != null && !needTool.startsWith("any:")
                && host.acceptableTools(needTool).stream().noneMatch(t -> host.count(t) > 0)) {
            endJob(); host.fail("I don't have the right tool for " + source.id()); return Status.FAILED;
        }
        // Prospecting is bounded to the work area like wandering: branch-mining for an
        // ore that does not generate here (nether gold ore in the overworld) walked
        // 338+ blocks from the arena, relocating forever (issue #68 netherite).
        // Failing with this reason lets the brain exclude that source and replan
        // through a route that exists here instead of relocating the same dig.
        if (source.prospectable() && host.jobAnchor() != null && !host.withinWanderBound(host.me().blockPosition())
                && !host.generatesInDimension(host.level(), source.id())) {
            String why = "prospecting for " + source.id() + " left the work area around "
                    + host.jobAnchor().toShortString() + " without finding any";
            host.event("prospect", "gather", "out-of-area", host.me().blockPosition(), why);
            endJob(); host.fail(why); return Status.FAILED;
        }
        // An ore that does not generate in this dimension at all (nether gold ore in
        // the overworld) will never be found by branch-mining, however bounded:
        // fail with that reason so the brain excludes it and replans through a
        // route that exists here (#68 netherite). One in sight is still gathered.
        if (source.prospectable() && host.seen().count(source.id()) == 0
                && !host.generatesInDimension(host.level(), source.id())) {
            String why = source.id() + " does not generate here (" + host.level().dimension().location() + ")";
            host.event("prospect", "gather", "wrong-dimension", host.me().blockPosition(), why);
            endJob(); host.fail(why); return Status.FAILED;
        }
        if (host.prospectActive() && host.prospectAdvances() != jobProspectAdvances) {
            jobProspectAdvances = host.prospectAdvances();
            host.jobTicks(0);
        }
        // Search coverage model (spec): progress is coverage increase, for
        // every search kind. Exhaustion is no new coverage within the
        // give-up window; the hard cap bounds total search. Replaces the
        // chunk-reset heuristic with the declared coverage/exhaustion model.
        if (source.search() != Source.Search.SEEN && source.kind() != Source.Kind.GROW) {
            long chunk = ((long) (host.me().blockPosition().getX() >> 4) << 32) | (host.me().blockPosition().getZ() >> 4 & 0xffffffffL);
            if (host.coverage().record(chunk)) host.jobTicks(0);
        }
        if (host.incJobTotalTicks() > HARD_CAP_TICKS) { endJob(); host.fail("I couldn't find or reach enough " + source.id()); return Status.FAILED; }
        // Give-up is search-plan exhaustion (all rings/bearings, recorded
        // outcomes) or the hard cap above — never a timer expiring while
        // coverage/legs are still progressing, and never anchor relocation
        // to wherever a leg ended (docs/finding-and-exploration.md). Non-search
        // sources keep the no-progress give-up.
        boolean searching = source.search() != Source.Search.SEEN && source.search() != Source.Search.PROSPECT
                && source.kind() != Source.Kind.GROW;
        if (host.incJobTicks() > GIVE_UP_TICKS && !searching) {
            endJob(); host.fail("I couldn't find or reach enough " + source.id()); return Status.FAILED;
        }
        switch (source.kind()) {
            case BLOCK:
                if (source.prospectable() && host.prospectMoveStep()) { markWork(); return Status.RUNNING; }
                return host.mineStep(source);
            case MOB: return host.huntStep(source, item, count);
            case RANCH: return host.ranchStep(source, item, count);
            case GROW: return host.growStep(source, item, count);
            case INTERACT: return host.interactStep(source, item);
            case FISHING: {
                // Anchor the fish order: a spot taken from the current position changes as
                // the companion walks to water, and WorkRunner resets the cast whenever the order changes.
                var at = host.jobAnchor() != null ? host.jobAnchor() : host.me().blockPosition();
                var order = dev.playertwo.core.work.Order.of(0, "fish", WorldData.spot(host.level(), at), 16);
                return host.run(order);
            }
            default:
                if (host.warned().put(source.kind().name(), true) == null) host.say("I can't do " + source.kind().name().toLowerCase(Locale.ROOT) + " sources yet.");
                endJob();
                return Status.FAILED;
        }
    }

    public void endJob() { if (host.jobKey() != null) host.event("gather", "endJob", "end", host.target(), host.jobKey());
        jobProspectAdvances = -1;
        wdEscapeTried = false; wdStuckOrigin = null;
        host.jobKey(null); host.target(null); host.detour(null); host.searchLegTarget(null); host.resetMining("endJob", "job ended"); host.cellProgress().clear(); host.restocking(false); host.restockAt(null); host.prospectActive(false); host.scanCooldown(0); host.tree().clear(); host.veinAnchor(null); host.tearingScaffold(false); clearApproach("job ended"); host.me().getNavigation().stop(); }

    /**
     * One unseen-search mechanism for every search kind
     * (docs/finding-and-exploration.md): SearchPlan ring/bearing legs from the
     * ORIGINAL job anchor. This is the only leg owner while searching —
     * random, spiral, forest-heading and waterside wander legs never
     * override a ring leg, and the anchor never relocates to a leg end.
     * Leg arrival/expiry/nav-skip/no-progress is recorded, then the
     * bearing advances; ring complete expands radius; budget exhausted
     * fails the step with that reason so the planner excludes/replans.
     */
    public Status searchStep(Source src, boolean dwellAtEndpoint) {
        if ((src.search() == Source.Search.SURFACE || src.search() == Source.Search.WATERSIDE)
                && !host.surfaceHere() && !host.escaping() && !host.me().isInWater() && host.startEscape("search")) return Status.RUNNING;
        // Step back down our own scaffold pillar before walking cross-country search legs so we don't strand atop a drop.
        if (host.approachNodes() == null && !host.scaffold().isEmpty()
                && host.scaffold().contains(host.me().blockPosition().below())
                && host.tearDownScaffold() == Status.RUNNING) {
            markWork();
            return Status.RUNNING;
        }
        if (host.searchPlan() == null) {
            BlockPos origin = host.jobAnchor() != null ? host.jobAnchor() : host.me().blockPosition();
            // Habitat targeting: bearings ordered by per-biome habitat
            // derivation; coverage/exhaustion semantics stay SearchPlan's.
            // Ring budget from habitat rarity: common sources exhaust
            // early and fall to the next route, rare habitat searches
            // further before exclusion (no one 264 bound for all).
            host.searchPlan(new dev.playertwo.core.plan.SearchPlan(origin.getX(), origin.getZ(),
                    (x, z) -> host.habitatScore(host.level(), src.id(), x, z),
                    dev.playertwo.core.plan.HabitatRarity.maxRadius(host.habitatFraction(host.level(), src.id()))));
            host.searchLegTarget(null);
            waterLegSkips = 0;
            host.event("gather", "search", "start", origin, src.id() + " kind=" + src.search() + " " + host.searchPlan().describe());
        }
        if (host.searchPlan().exhausted()) {
            if (host.jobItem() != null && host.count(host.jobItem()) > host.jobBaseline()) {
                host.event("gather", "search", "reanchor", host.me().blockPosition(),
                        src.id() + " gained items during patrol; re-anchoring search");
                host.jobAnchor(host.me().blockPosition());
                host.jobBaseline(host.count(host.jobItem()));
                host.searchPlan(null);
                host.searchLegTarget(null);
                return Status.RUNNING;
            }
            relocateSearchAnchor(src);
            waterRelocates = 0;
            lastWaterRelocateFrom = null;
            String why = "searched every ring/bearing around " + host.searchPlan().describe()
                    + " without finding " + src.id();
            host.event("gather", "search", "exhausted", host.me().blockPosition(), why);
            endJob(); host.fail(why); return Status.FAILED;
        }
        host.jobTicks(0); // leg/coverage progress; budget + hard cap bound give-up
        if (host.me().tickCount < host.searchDwellUntil()) {
            // Intentional bounded dwell (200 ticks) waiting for spawns at the leg endpoint;
            // keep the stuck watchdog patient so it does not abort the search on arrival.
            host.me().getNavigation().stop();
            patient();
            return Status.RUNNING;
        }
        if (host.searchLegTarget() == null) {
            int[] xz = host.searchPlan().legTarget();
            int y = host.level().hasChunk(xz[0] >> 4, xz[1] >> 4)
                    ? host.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xz[0], xz[1])
                    : host.me().blockPosition().getY();
            BlockPos leg = new BlockPos(xz[0], y, xz[1]);
            if (src.search() == Source.Search.WATERSIDE || src.search() == Source.Search.CAST) {
                BlockPos water = host.waterEdgeNear(leg, 32);
                if (water != null) leg = water;
            } else if (!host.level().getFluidState(leg.below()).isEmpty()) {
                // Land/mob search leg landed over water: MOTION_BLOCKING_NO_LEAVES returns the
                // air cell above the water surface, which has no floor without scaffold blocks.
                // Snap to nearby dry ground, or drop into the water cell itself so it is swimmable.
                BlockPos dry = null;
                double bestDry = Double.MAX_VALUE;
                for (int dx = -12; dx <= 12; dx += 2) for (int dz = -12; dz <= 12; dz += 2) {
                    int x = leg.getX() + dx, z = leg.getZ() + dz;
                    if (!host.level().hasChunk(x >> 4, z >> 4)) continue;
                    int y2 = host.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos cand = new BlockPos(x, y2, z);
                    if (!host.level().getFluidState(cand.below()).isEmpty()
                            || host.level().getBlockState(cand.below()).getCollisionShape(host.level(), cand.below()).isEmpty()) continue;
                    double d = dx * dx + dz * dz;
                    if (d < bestDry) { bestDry = d; dry = cand; }
                }
                if (dry == null && !host.me().isInWater() && !waterTarget(src)) {
                    if (waterLegSkips < dev.playertwo.core.plan.SearchPlan.BEARINGS) {
                        waterLegSkips++;
                        host.searchPlan().advance("open-water");
                        return Status.RUNNING;
                    }
                    waterLegSkips = 0;
                    if (waterRelocates < 3) {
                        BlockPos prevAnchor = host.jobAnchor();
                        waterRelocates++;
                        relocateSearchAnchor(src);
                        lastWaterRelocateFrom = prevAnchor;
                        host.searchPlan(null);
                        host.searchLegTarget(null);
                        return Status.RUNNING;
                    }
                }
                waterLegSkips = 0;
                leg = dry != null ? dry : leg.below();
            } else {
                waterLegSkips = 0;
            }
            host.searchLegTarget(leg.immutable());
            double dist = Math.sqrt(host.me().blockPosition().distSqr(host.searchLegTarget()));
            host.searchLegUntil(host.me().tickCount + (int) (dist * 40) + 1200);
            host.searchLegBestDist(dist); host.searchLegProgressAt(host.me().tickCount);
            host.event("gather", "search", "leg", host.searchLegTarget(),
                    src.id() + " kind=" + src.search() + " " + host.searchPlan().describe() + " covered=" + host.coverage().covered());
        }
        double dist = Math.sqrt(host.me().blockPosition().distSqr(host.searchLegTarget()));
        String outcome = null;
        if (dist < 3) outcome = "arrived";
        else if (host.navSkippedNear(host.searchLegTarget())) outcome = "nav-skipped";
        else if (host.me().tickCount > host.searchLegUntil()) outcome = "expired";
        else if (host.stuckLevel() >= 2 && host.me().tickCount - host.searchLegProgressAt() >= 200) outcome = "watchdog-stuck";
        else if (dist < host.searchLegBestDist() - 4) { host.searchLegBestDist(dist); host.searchLegProgressAt(host.me().tickCount); }
        else if (host.me().tickCount - host.searchLegProgressAt() > 600) outcome = "no-progress";
        if (outcome != null) {
            host.event("gather", "search", "leg-outcome", host.searchLegTarget(),
                    src.id() + " " + outcome + " " + host.searchPlan().describe() + " covered=" + host.coverage().covered()
                            + " pos=" + host.me().blockPosition().toShortString());
            host.searchPlan().advance(outcome);
            host.searchLegTarget(null);
            host.wanderTo(null);
            if ("watchdog-stuck".equals(outcome)) clearApproach("search leg watchdog-stuck");
            if (dwellAtEndpoint && outcome.equals("arrived")) host.searchDwellUntil(host.me().tickCount + 200);
            return Status.RUNNING;
        }
        host.travelNav(host.searchLegTarget());
        return Status.RUNNING;
    }

    private void relocateSearchAnchor(Source src) {
        if (src.kind() == Source.Kind.RANCH) return;
        BlockPos here = host.me().blockPosition();
        BlockPos oldAnchor = host.jobAnchor();
        int shift = host.searchPlan() != null ? Math.max(host.searchPlan().maxRadius(), 64) : 104;
        boolean landOnly = src.search() != Source.Search.WATERSIDE
                && src.search() != Source.Search.CAST && !waterTarget(src);
        if (oldAnchor != null && here.distSqr(oldAnchor) >= (long) shift * shift
                && (!landOnly || isDrySurface(here.getX(), here.getZ()))) {
            host.jobAnchor(here);
            return;
        }
        BlockPos base = oldAnchor != null ? oldAnchor : here;
        double theta = 0.0;
        if (oldAnchor != null && here.distSqr(oldAnchor) >= 32 * 32) {
            theta = Math.atan2(here.getZ() - oldAnchor.getZ(), here.getX() - oldAnchor.getX());
        }
        if (landOnly) {
            double[] offsets = {0, 45, -45, 90, -90, 135, -135, 180};
            for (double deg : offsets) {
                double a = theta + Math.toRadians(deg);
                int nx = base.getX() + (int) Math.round(Math.cos(a) * shift);
                int nz = base.getZ() + (int) Math.round(Math.sin(a) * shift);
                if (host.level().hasChunk(nx >> 4, nz >> 4) && isDrySurface(nx, nz)) {
                    if (lastWaterRelocateFrom != null
                            && lastWaterRelocateFrom.distSqr(new BlockPos(nx, base.getY(), nz)) < 32 * 32) continue;
                    int ny = host.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, nx, nz);
                    host.jobAnchor(new BlockPos(nx, ny, nz));
                    return;
                }
            }
        }
        int nx = base.getX() + (int) Math.round(Math.cos(theta) * shift);
        int nz = base.getZ() + (int) Math.round(Math.sin(theta) * shift);
        int ny = host.level().hasChunk(nx >> 4, nz >> 4)
                ? host.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, nx, nz)
                : here.getY();
        host.jobAnchor(new BlockPos(nx, ny, nz));
    }

    private boolean isDrySurface(int x, int z) {
        if (!host.level().hasChunk(x >> 4, z >> 4)) return false;
        int y = host.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        BlockPos p = new BlockPos(x, y, z);
        return host.level().getFluidState(p.below()).isEmpty()
                && !host.level().getBlockState(p.below()).getCollisionShape(host.level(), p.below()).isEmpty();
    }

    private static boolean waterTarget(Source src) {
        if (src.kind() != Source.Kind.MOB) return false;
        return net.minecraft.world.entity.EntityType.byString(src.id()).map(t -> {
            var cat = t.getCategory();
            return cat == net.minecraft.world.entity.MobCategory.WATER_CREATURE
                    || cat == net.minecraft.world.entity.MobCategory.WATER_AMBIENT
                    || cat == net.minecraft.world.entity.MobCategory.UNDERGROUND_WATER_CREATURE
                    || cat == net.minecraft.world.entity.MobCategory.AXOLOTLS;
        }).orElse(false);
    }

    public void giveUp(String reason) {
        host.event("gather", "giveUp", "give-up", host.target(), host.mining(), 0,
                reason + " escaping=" + host.escaping() + " miningAt=" + host.miningAt());
        if (host.target() != null) {
            BlockPos t = host.target();
            host.dbg("give up on " + t.toShortString() + ": " + reason);
            host.skipRegistry().record(t.getX(), t.getY(), t.getZ(), host.me().tickCount, reason, host.cellFingerprint(t));
        }
        host.target(null); host.detour(null); host.resetMining("giveUp", reason); host.scanCooldown(Math.min(host.scanCooldown(), 5));
        host.restocking(false); host.restockAt(null);
        clearApproach("give up: " + reason);
    }

    public static String planKey(java.util.List<int[]> nodes) {
        StringBuilder b = new StringBuilder();
        for (int[] n : nodes) b.append(n[0]).append(',').append(n[1]).append(',').append(n[2]).append(';');
        return b.toString();
    }

    /** Remaining-path fingerprint from index: hash + count, so logs can prove
     *  executing a node only consumed it (remaining-after = remaining-before
     *  minus that node) instead of rewriting the rest of the plan. */
    public static String remainingKey(java.util.List<int[]> nodes, int from) {
        if (nodes == null) return "none";
        long h = 1469598103934665603L;
        for (int i = Math.max(0, from); i < nodes.size(); i++) {
            int[] n = nodes.get(i);
            for (int v : n) { h ^= (v + 0x9e3779b97f4a7c15L); h *= 1099511628211L; }
        }
        return Long.toHexString(h) + "/" + Math.max(0, nodes.size() - Math.max(0, from));
    }

    public String pathFingerprint(BlockPos dest, java.util.List<int[]> nodes) {
        StringBuilder b = new StringBuilder(host.me().blockPosition().toShortString())
                .append('@').append(dest.toShortString());
        if (nodes.size() > 1) {
            int[] n = nodes.get(1);
            BlockPos step = new BlockPos(n[0], n[1], n[2]);
            b.append('|').append(host.blockName(step.below())).append('/')
             .append(host.blockName(step)).append('/').append(host.blockName(step.above()));
        }
        return b.toString();
    }

    /** Commit a freshly planned path, or refuse it. Returns true when the
     *  caller should execute approachNodes (new commit or same path
     *  continuing); false when a different committed path keeps executing
     *  or the identical plan was already invalidated on this state. */
    public boolean commitPath(BlockPos dest, BlockPos work, java.util.List<int[]> nodes,
                               int placements, boolean partial, String reason) {
        var decision = host.commitment().request(dest.toShortString(), planKey(nodes), pathFingerprint(dest, nodes));
        switch (decision) {
            case CONTINUE -> { return host.approachNodes() != null; }
            case TARGET_CHANGE -> {
                host.event("nav", "path", "target-change-refused", dest,
                        "committed path to " + host.commitment().activeTarget() + " continues; new target waits or preempts");
                return false;
            }
            case IDENTICAL_REPLAN -> {
                skipApproach(work, "identical path replanned on unchanged state (last invalidation: "
                        + host.commitment().lastInvalidationReason() + ")");
                return false;
            }
            default -> {
                host.approachNodes(nodes);
                host.approachTarget(dest.immutable());
                host.approachWork(work.immutable());
                host.approachIndex(Math.min(1, nodes.size() - 1));
                host.approachPlacements(placements);
                host.approachPartial(partial);
                host.approachStepSince(host.me().tickCount);
                host.approachBestDist(Double.MAX_VALUE);
                host.approachBestTick(host.me().tickCount);
                host.approachPlaced().clear();
                host.event("nav", "path", "commit", dest,
                        nodes.size() + " steps, " + placements + " placements, reason=" + reason
                        + " route=" + planKey(nodes)
                        + " remaining=" + remainingKey(nodes, host.approachIndex()));
                return true;
            }
        }
    }

    /** Situation changed: end the committed path with a recorded reason. */
    public void clearApproach(String reason) {
        if (host.commitment().active())
            host.event("nav", "path", "invalidate", host.approachTarget(), "reason=" + reason
                    + " index=" + host.approachIndex() + "/" + (host.approachNodes() == null ? 0 : host.approachNodes().size())
                    + " remaining=" + remainingKey(host.approachNodes(), host.approachIndex()));
        host.commitment().invalidate(reason,
                reason.startsWith("survival preemption") || reason.equals("job ended")
                        || reason.startsWith("escape reached") || reason.startsWith("escape ended")
                        || reason.startsWith("partial segment ended")
                        || reason.startsWith("build target no longer needed") || reason.equals("build reset")
                        ? dev.playertwo.core.nav.PathCommitment.Cause.OUTSIDE
                        : dev.playertwo.core.nav.PathCommitment.Cause.SELF);
        host.approachNodes(null); host.approachTarget(null); host.approachWork(null); host.approachIndex(0);
        host.approachReplans(0); host.approachRestockTried(false);
        host.approachPartial(false); host.approachBackingUp(false);
        host.pillarBase(null);
        host.approachPlaced().clear();
        host.approachPreemptive(false);
        host.setSprintWanted(false);
    }

    /** Path walked to its end: complete, not invalidated; may be planned again later. */
    public void completeApproach() {
        if (host.commitment().active())
            host.event("nav", "path", "complete", host.approachTarget(),
                    "index=" + host.approachIndex() + "/" + (host.approachNodes() == null ? 0 : host.approachNodes().size())
                            + " remaining=" + remainingKey(host.approachNodes(), host.approachIndex()));
        host.commitment().complete();
        host.approachNodes(null); host.approachTarget(null); host.approachWork(null); host.approachIndex(0);
        host.approachReplans(0); host.approachRestockTried(false);
        host.approachPartial(false); host.approachBackingUp(false);
        host.pillarBase(null);
        host.approachPlaced().clear();
        host.approachPreemptive(false);
        host.setSprintWanted(false);
    }

    /** No route, or routes keep failing: skip this block until its cell or capability state changes. */
    public void skipApproach(BlockPos work, String why) {
        // Recording is idempotent while state is unchanged: re-recording
        // the same skip every tick is the loop fingerprint, not new
        // evidence. Clearing the approach still happens every call.
        boolean already = host.skipRegistry().blocked(work.getX(), work.getY(), work.getZ(), host.cellFingerprint(work));
        if (!already) {
            host.dbg(why + ": skipping " + work.toShortString());
            host.skipRegistry().record(work.getX(), work.getY(), work.getZ(), host.me().tickCount, why, host.cellFingerprint(work));
            host.event("nav", "skipApproach", "skip", work, "reason=" + why + " fingerprint=" + host.cellFingerprint(work) + " pos=" + host.me().blockPosition().toShortString());
        }
        if (host.navPlanTarget() != null && work.equals(host.navPlanTarget().above(2))) {
            host.navSkipTarget(host.navPlanTarget()); host.navPlanTarget(null);
        }
        if (work.equals(host.target())) { host.target(null); host.detour(null); host.resetMining("skipApproach", why); host.scanCooldown(Math.min(host.scanCooldown(), 5)); }
        clearApproach("skipped: " + why);
    }

    /** Real progress on an approach step: the watchdog should not call this stuck. */
    public void noteProgress() { host.wdProgressTick(host.me().tickCount); host.wdAnchor(host.me().blockPosition()); }

    /**
     * Plan a dig/bridge/pillar route to {@code work} and start following it. With placement
     * allowed the route may bridge and pillar; without scaffold blocks (or when restocking
     * failed) it staircases through the rock instead, which needs nothing carried. Only bedrock,
     * lava and protected blocks make a route impossible, and then the block is skipped for five
     * minutes so the scan picks another instead of looping back to the same unreachable ore.
     */
    public void startApproach(BlockPos work, boolean allowPlacement) {
        // Committed path continues: a caller asking again for the same work
        // does not replan; a different work waits for the committed path.
        if (host.approachNodes() != null && host.commitment().active()) {
            if (work.equals(host.approachWork()) || work.equals(host.approachTarget())) { host.followApproach(host.approachWork()); return; }
            host.event("nav", "path", "target-change-refused", work,
                    "committed path to " + host.commitment().activeTarget() + " continues");
            host.followApproach(host.approachWork());
            return;
        }
        if (host.skipBlocked(work)) return; // skipped work is not re-approached unchanged, any caller
        if (!host.me().onGround() && !host.me().isInWater() && !host.me().onClimbable()) return; // plan from where we land, not mid-fall
        if (!work.equals(host.approachTarget())) { host.approachReplans(0); host.approachRestockTried(false); }
        BlockPos here = host.me().blockPosition();
        // Reach 3.1, not 3.3: eye reach is 3.6, and a route ending at 3.3 left
        // the body offset/fallen just out of reach, replanning to a 5-minute
        // skip (bridge-to-log run 51281699069). 2.8 forced one extra bridge
        // node the executor fell from (run 51283463657); 3.1 keeps margin both ways.
        boolean place = allowPlacement && !host.restocking();
        var plan = ApproachPath.plan(host.voxelWorld(work), new int[]{here.getX(), here.getY(), here.getZ()},
                new int[]{work.getX(), work.getY(), work.getZ()}, 3.1, 6, place);
        if (plan == null && place) { startApproach(work, false); return; }
        if (plan == null) {
            skipApproach(work, "no dig/bridge route (bedrock, lava or protected)");
            return;
        }
        if (!commitPath(work, work, plan.nodes(), plan.placements(), false,
                place ? "approach planned" : "approach planned digging only")) return;
        host.me().getNavigation().stop();
        host.dbg("approach to " + work.toShortString() + ": " + plan.nodes().size() + " steps, "
                + plan.placements() + " blocks to place" + (place ? "" : " (digging only)"));
    }

    /** The arrangement in use for this recipe: the variant ensureSetup chose, else the pack's first. */
    public dev.playertwo.core.adapter.AdapterRegistry.Setup activeSetup(Recipe r) {
        return host.chosenSetup() != null ? host.chosenSetup() : host.setup(r.type());
    }

    /**
     * The setup variant to build/use here: fewest cells neither already standing in place
     * nor carried, primary arrangement winning ties. A standing creative panel therefore
     * beats building a survival network around it, and carried quantum panels beat
     * demanding a creative panel that is not carried.
     */
    public dev.playertwo.core.adapter.AdapterRegistry.Setup chooseVariant(
            dev.playertwo.core.adapter.AdapterRegistry.Setup declared, BlockPos at) {
        var variants = declared.variants();
        if (variants.size() == 1) return variants.get(0);
        dev.playertwo.core.adapter.AdapterRegistry.Setup best = variants.get(0);
        int bestMissing = Integer.MAX_VALUE;
        for (var variant : variants) {
            Map<String, Integer> carried = new HashMap<>(host.inventory());
            int missing = 0;
            for (var place : variant.place()) for (var cell : place.at()) {
                if (at != null) {
                    String there = BuiltInRegistries.BLOCK.getKey(
                            host.level().getBlockState(host.setupCell(at, cell)).getBlock()).toString();
                    if (place.blocks().contains(there)) continue;
                }
                String item = place.items().stream().filter(i -> carried.getOrDefault(i, 0) > 0)
                        .max(Comparator.comparingInt(place::heatOf)).orElse(null);
                if (item == null) missing++;
                else carried.merge(item, -1, Integer::sum);
            }
            if (missing < bestMissing) { bestMissing = missing; best = variant; }
        }
        return best;
    }

    /**
     * Recipe types no adapter pack declares get their station derived from registry
     * data once (AdapterRegistry.deriveRecipeTypes): a block-entity block in the
     * type's namespace naming the process. Derived types then plan and execute as
     * standing machines; types with no unambiguous station stay unsupported and are
     * named by planner explain. Runs before the first station scan so the derived
     * stations are scanned for like declared ones.
     */
    public void deriveRecipeTypesOnce() {
        if (host.derivedRecipeTypes() || host.seenTypes().isEmpty()) return;
        host.derivedRecipeTypes(true);
        List<String> blockEntityBlocks = new ArrayList<>();
        for (Block block : BuiltInRegistries.BLOCK)
            if (block.defaultBlockState().hasBlockEntity())
                blockEntityBlocks.add(BuiltInRegistries.BLOCK.getKey(block).toString());
        var derived = host.deriveRecipeTypes(host.seenTypes(), blockEntityBlocks);
        if (!derived.isEmpty()) host.dbg("derived recipe-type stations from registry data: " + derived);
        var uncovered = host.uncovered(host.seenTypes());
        if (!uncovered.isEmpty()) host.dbg("recipe types with no derived or declared station: " + uncovered);
    }
}
