package dev.playertwo.mc.category.finding;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.category.finding.Locator;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.nav.ProgressGate;
import dev.playertwo.core.prospect.OreDepth;
import dev.playertwo.core.work.Pois;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.KnowledgeLoader;
import dev.playertwo.mc.WorldData;
import dev.playertwo.mc.category.communication.Reporter;
import dev.playertwo.mc.category.perception.Memory;
import dev.playertwo.mc.category.perception.Recognition;
import dev.playertwo.mc.category.perception.Sight;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.Vec3;

/**
 * Finding owner (docs/entitybody-topology-map.md): locating blocks, stations,
 * portals, ore depths (worldgen registry sampling + prospecting control),
 * locator compasses, and bounded wandering / forest headings. Extracted from
 * EntityBody with identical semantics; EntityBody keeps delegating wrappers.
 */
public final class Finder {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final String END = "minecraft:the_end";
    private static final int PORTAL_RADIUS = 40;
    private static final int PORTAL_HEIGHT = 20;
    private static final int WANDER_BOUND = 96;

    private final CompanionEntity me;
    private final Sight sight;
    private final Memory memory;
    private final Reporter reporter;
    private final double reachSq;
    private final int scanRadius;
    private final FindingHost host;
    private final TagKey<Block> cOres;
    private final TagKey<Block> forgeOres;

    private int prospectDryTicks;
    private BlockPos prospectDryTarget;
    private int prospectDryScanTick;
    private final ProgressGate prospectGate = new ProgressGate("prospect advances");
    private long prospectWaterTicks;
    private long prospectStairTicks;
    private long prospectBranchTicks;
    private int prospectWedgedTotal;
    private int prospectRelocateTotal;
    private int prospectInPlaceRelocates;
    private int prospectLastAdvances;
    private boolean prospectInPlaceExhausted;
    private BlockPos prospectMoveTarget;
    private BlockPos prospectMoveStart;
    private int prospectMoveTick;

    /** Sampled height distributions, keyed by dimension + biome + block; the registry doesn't change mid-world. */
    private final Map<String, Map<Integer, Double>> oreDensity = new HashMap<>();

    private int wanderUntil;
    private int wanderCooldown;
    private double exploreBearing;
    private int searchLegs;
    private final Set<Long> surveyed = new HashSet<>();
    private final Map<Long, Integer> surveyPicks = new HashMap<>();

    private Set<String> nearby = Set.of();
    private int nearbyUntil;

    public Finder(CompanionEntity me, Sight sight, Memory memory, Reporter reporter,
            double reachSq, int scanRadius, FindingHost host) {
        this.me = me;
        this.sight = sight;
        this.memory = memory;
        this.reporter = reporter;
        this.reachSq = reachSq;
        this.scanRadius = scanRadius;
        this.host = host;
        this.cOres = TagKey.create(Registries.BLOCK, host.id("c:ores"));
        this.forgeOres = TagKey.create(Registries.BLOCK, host.id("forge:ores"));
    }

    private ServerLevel level() { return host.level(); }

    public long prospectWaterTicks() { return prospectWaterTicks; }
    public long prospectStairTicks() { return prospectStairTicks; }
    public long prospectBranchTicks() { return prospectBranchTicks; }
    public int prospectWedgedTotal() { return prospectWedgedTotal; }
    public int prospectRelocateTotal() { return prospectRelocateTotal; }

    public void clearSurvey() {
        surveyed.clear();
        surveyPicks.clear();
    }

    public void invalidateNearby() {
        nearbyUntil = 0;
    }

    // ---- locator items --------------------------------------------------------------------

    /** Carried declared locator stacks with their item data. */
    public List<Locator.Carried> carriedLocators() {
        var out = new ArrayList<Locator.Carried>();
        int size = host.inventorySize();
        for (int i = 0; i < size; i++) {
            ItemStack s = host.inventoryItem(i);
            if (s.isEmpty()) continue;
            String kind = KnowledgeLoader.ADAPTERS.locatorKind(Recognition.idOf(s));
            if (kind != null) out.add(new Locator.Carried(Recognition.idOf(s), kind, host.tagString(s)));
        }
        return out;
    }

    /** Declared locator for this target kind that the planner can obtain and we don't carry. */
    public String locatorNeed(String exploreKind) {
        var target = Locator.target(exploreKind);
        if (target.kind() != Locator.Kind.BIOME && target.kind() != Locator.Kind.STRUCTURE) return null;
        String want = target.kind() == Locator.Kind.BIOME ? "biome" : "structure";
        var decision = Locator.decide(target, carriedLocators(), null);
        if (decision.route() == Locator.Route.COMPASS) return null;
        for (var e : KnowledgeLoader.ADAPTERS.locators().entrySet()) {
            if (!e.getValue().equals(want) || host.count(e.getKey()) > 0) continue;
            if (!BuiltInRegistries.ITEM.containsKey(host.id(e.getKey()))) continue;
            var k = KnowledgeLoader.KNOWLEDGE;
            if (k.crafted().contains(e.getKey()) || k.sourced().contains(e.getKey())) return e.getKey();
        }
        return null;
    }

    // ---- dimensions & portals -------------------------------------------------------------

    public String dimensionId() {
        return level().dimension().location().toString();
    }

    public static String shortDim(String dim) {
        return dim.substring(dim.indexOf(':') + 1).replace('_', ' ');
    }

    /** Where this portal comes out, near enough to keep the right destination chunks loaded. */
    public BlockPos destinationGuess(BlockPos from) {
        String targetDim = host.portalTargetDim();
        if (dimensionId().equals(OVERWORLD) && NETHER.equals(targetDim))
            return new BlockPos(Math.floorDiv(from.getX(), 8), from.getY(), Math.floorDiv(from.getZ(), 8));
        if (dimensionId().equals(NETHER) && OVERWORLD.equals(targetDim))
            return new BlockPos(from.getX() * 8, from.getY(), from.getZ() * 8);
        if (END.equals(targetDim)) return new BlockPos(100, 50, 0);
        return from;
    }

    /**
     * Find the nearest lit portal that leads the right way, or an unlit obsidian frame to light.
     * Returns why not, when neither is within reach; on success portalEntry/portalApproach are set.
     */
    public String scanPortal(boolean netherRoute) {
        var remembered = WorldData.get(level().getServer()).pois(me.dataOwner()).named(
                Pois.Kind.PORTAL, netherRoute ? "nether" : "end");
        if (remembered.isPresent() && remembered.get().at().dim().equals(dimensionId())) {
            BlockPos at = WorldData.pos(remembered.get().at());
            if (level().hasChunkAt(at) && Recognition.isPortalBlock(level().getBlockState(at).getBlock())) {
                BlockPos approach = host.approachFor(at, host.portalAxis(at));
                if (approach != null) {
                    host.setPortalFound(at, approach, null);
                    return "";
                }
            }
        }
        BlockPos c = me.blockPosition();
        List<BlockPos> lit = new ArrayList<>(), obsidian = new ArrayList<>();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -PORTAL_RADIUS; x <= PORTAL_RADIUS; x++)
            for (int z = -PORTAL_RADIUS; z <= PORTAL_RADIUS; z++)
                for (int y = -PORTAL_HEIGHT; y <= PORTAL_HEIGHT; y++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    BlockState s = level().getBlockState(m);
                    if (!sight.visible(m)) continue;
                    if (netherRoute && s.is(Blocks.NETHER_PORTAL)
                            && !level().getBlockState(m.below()).is(Blocks.NETHER_PORTAL))
                        lit.add(m.immutable());
                    else if (!netherRoute && s.is(Blocks.END_PORTAL))
                        lit.add(m.immutable());
                    else if (netherRoute && s.is(Blocks.OBSIDIAN))
                        obsidian.add(m.immutable());
                }
        lit.sort(Comparator.comparingDouble(p -> p.distSqr(c)));
        for (BlockPos entry : lit.subList(0, Math.min(lit.size(), 16))) {
            BlockPos approach = host.approachFor(entry, host.portalAxis(entry));
            if (approach == null) continue;
            host.setPortalFound(entry, approach, null);
            memory.registerPoi(Pois.Kind.PORTAL, netherRoute ? "nether" : "end", entry, 8, "");
            return "";
        }
        // Already inside a matching lit portal when no adjacent standable cell is open: hold inside the portal.
        if (level().getBlockState(c).is(netherRoute ? Blocks.NETHER_PORTAL : Blocks.END_PORTAL)) {
            host.setPortalFound(c, c, null);
            memory.registerPoi(Pois.Kind.PORTAL, netherRoute ? "nether" : "end", c, 8, "");
            return "";
        }
        if (!netherRoute) return !lit.isEmpty()
                ? "there's an end portal near me but nowhere to stand beside it"
                : "there's no end portal near me";
        obsidian.sort(Comparator.comparingDouble(p -> p.distSqr(c)));
        boolean frameSeen = false;
        int tried = 0;
        Set<BlockPos> candidates = new LinkedHashSet<>();
        var frame = WorldData.get(level().getServer()).pois(me.dataOwner()).named(Pois.Kind.CONSTRUCTION, "portal frame");
        if (frame.isPresent() && frame.get().at().dim().equals(dimensionId())) {
            BlockPos anchor = WorldData.pos(frame.get().at());
            if (anchor.distSqr(c) <= PORTAL_RADIUS * PORTAL_RADIUS
                    && level().hasChunkAt(anchor) && level().hasChunkAt(anchor.east())) {
                candidates.add(anchor);
                candidates.add(anchor.east());
            }
        }
        for (BlockPos obs : obsidian)
            for (int dy : new int[] {1, 0, -1, -2, -3})
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = -1; dz <= 1; dz++)
                        candidates.add(obs.offset(dx, dy, dz));
        for (BlockPos inside : candidates) {
            if (tried >= 128) break;
            BlockState s = level().getBlockState(inside);
            if (!s.isAir() && !s.is(Blocks.FIRE)) continue;
            if (!level().getBlockState(inside.below()).is(Blocks.OBSIDIAN)) continue;
            tried++;
            for (Direction.Axis axis : List.of(Direction.Axis.X, Direction.Axis.Z)) {
                if (PortalShape.findEmptyPortalShape(level(), inside, axis).isEmpty()) continue;
                frameSeen = true;
                BlockPos approach = host.approachFor(inside, axis);
                if (approach == null) continue;
                host.setPortalFound(inside, approach, inside.below());
                return "";
            }
        }
        String msg = !lit.isEmpty() ? "there's a lit portal near me but nowhere to stand beside it"
                : frameSeen ? "there's a portal frame near me but nowhere to stand beside it"
                : "there's no lit portal or portal frame near me";
        return msg
                + " [scan lit=" + lit.size() + " obsidian=" + obsidian.size()
                + " frameSeen=" + frameSeen + " tried=" + tried + " at=" + c.toShortString() + "]";
    }

    // ---- block classification & terrain checks --------------------------------------------

    public Set<Block> wantedBlocks(String item, Source source) {
        Set<Block> out = new HashSet<>();
        out.add(BuiltInRegistries.BLOCK.get(host.id(source.id())));
        for (Source s : KnowledgeLoader.KNOWLEDGE.sourcesFor(item)) {
            if (s.kind() != Source.Kind.BLOCK || s.yield() < 0.5 || !Objects.equals(s.tool(), source.tool()) || !host.mayBreak(s.id())) continue;
            Block b = BuiltInRegistries.BLOCK.get(host.id(s.id()));
            if (s.prospectable() || KnowledgeLoader.isWorldgenMaterial(b.defaultBlockState())) out.add(b);
        }
        return out;
    }

    public boolean isOre(BlockState s) {
        return s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES)
                || s.is(BlockTags.GOLD_ORES) || s.is(BlockTags.DIAMOND_ORES) || s.is(BlockTags.REDSTONE_ORES)
                || s.is(BlockTags.LAPIS_ORES) || s.is(BlockTags.EMERALD_ORES) || s.is(cOres) || s.is(forgeOres);
    }

    /** Material that comes in great masses, where the shape of the hole left behind matters. */
    public static boolean isBulk(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.BASE_STONE_OVERWORLD)
                || s.is(BlockTags.BASE_STONE_NETHER) || s.is(Blocks.GRAVEL);
    }

    /** Fluid close enough that digging here would leave a waterfall or a bog. */
    public boolean nearWater(BlockPos p) {
        for (BlockPos q : BlockPos.betweenClosed(p.offset(-3, -1, -3), p.offset(3, 1, 3)))
            if (!level().getFluidState(q).isEmpty()) return true;
        return false;
    }

    /** Y of the first standable space below {@code p} (leaves don't count as ground). */
    public int groundUnder(BlockPos p) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos().set(p);
        for (int i = 0; i < 40; i++) {
            m.move(0, -1, 0);
            BlockState s = level().getBlockState(m);
            if (!s.is(BlockTags.LEAVES) && !s.is(BlockTags.LOGS) && !s.getCollisionShape(level(), m).isEmpty())
                return m.getY() + 1;
        }
        return p.getY() - 40;
    }

    // ---- prospecting & worldgen ore depths ------------------------------------------------

    public boolean prospecting(String id) {
        return id.equals(host.prospectId())
                && me.tickCount - host.lastProspectTick() < 400
                && host.prospectBlocked() < 8
                && host.prospectAdvances() < 3000;
    }

    /** Turn the dig and start a fresh branch pattern here: an empty/wedged branch relocates, never refuses the ore. */
    public void relocateProspect(String reason) {
        prospectRelocateTotal++;
        Direction dir = host.pdir().getClockWise();
        host.pdir(dir);
        host.prospectBlocked(0);
        host.prospectAdvances(0);
        prospectLastAdvances = 0;
        host.prospectCursor(null);
        host.prospectCyc(0);
        host.prospectK(0);
        prospectDryTicks = 0;
        prospectDryTarget = null;
        prospectDryScanTick = 0;
        host.resetMining("prospect", "relocate: " + reason);
        memory.registerPoi(Pois.Kind.MINE, String.valueOf(host.prospectId()), me.blockPosition(), 64, reason);
        BlockPos from = me.blockPosition();
        int minTop = level().getMinBuildHeight() + 14 + 8;
        int branchY = host.prospectY() > level().getMinBuildHeight() ? Math.max(from.getY(), host.prospectY()) : from.getY();
        BlockPos target = null;
        for (int dist : new int[]{48, 24, 12, 6}) {
            Direction d = dir;
            for (int i = 0; i < 4; i++, d = d.getClockWise()) {
                int tx = from.getX() + d.getStepX() * dist, tz = from.getZ() + d.getStepZ() * dist;
                boolean loaded = level().hasChunk(tx >> 4, tz >> 4);
                int ty = loaded
                        ? DryShoreLocator.resolveColumn(level(), tx, tz, branchY, 0, false, host::skipBlocked).pos().getY()
                        : from.getY();
                if (ty >= minTop) {
                    BlockPos cand = new BlockPos(tx, Math.min(ty, branchY), tz);
                    if (host.skipBlocked(cand)) continue;
                    if (loaded && ((level().getBlockState(cand).isAir() && level().canSeeSky(cand))
                            || !level().getFluidState(cand).isEmpty()
                            || !level().getFluidState(cand.above()).isEmpty()
                            || !level().getFluidState(cand.below()).isEmpty())) continue;
                    host.pdir(d);
                    target = cand;
                    break;
                }
            }
            if (target != null) break;
        }
        if (target == null) {
            // Stay inside the massif instead of stepping off its edge into open sky.
            // Do not reset prospectGate on an in-place failure; after 4 consecutive
            // in-place rotations without advancing, stop prospecting cleanly instead of spinning.
            prospectMoveTarget = null;
            prospectMoveStart = null;
            prospectInPlaceRelocates++;
            reporter.dbg("prospecting " + host.prospectId() + " relocating (" + reason + ") in place at "
                    + from.toShortString() + " heading " + dir + " (no interior target, "
                    + prospectInPlaceRelocates + "/4)");
            reporter.event("prospect", "prospect", "relocate", null, reason + " (in-place)");
            if (prospectInPlaceRelocates >= 4) {
                prospectInPlaceExhausted = true;
                host.prospectActive(false);
                reporter.event("prospect", "prospect", "relocate-exhausted", from, reason);
            }
            return;
        }
        prospectGate.reset(me.tickCount);
        prospectMoveTarget = target;
        prospectMoveStart = from;
        prospectMoveTick = me.tickCount;
        reporter.dbg("prospecting " + host.prospectId() + " relocating (" + reason + ") at "
                + from.toShortString() + " heading " + dir + " to " + prospectMoveTarget.toShortString());
        reporter.event("prospect", "prospect", "relocate", null, reason);
    }

    private void finishRelocateAbort(BlockPos p, String reason) {
        reporter.event("prospect", "prospect", "relocate-arrived", prospectMoveTarget, reason);
        BlockPos start = prospectMoveStart;
        prospectMoveTarget = null;
        prospectMoveStart = null;
        if (start != null && p.distSqr(start) > 64) {
            prospectInPlaceRelocates = 0;
        } else if (start != null) {
            prospectInPlaceRelocates++;
            if (prospectInPlaceRelocates >= 4) {
                prospectInPlaceExhausted = true;
                host.prospectActive(false);
                reporter.event("prospect", "prospect", "relocate-exhausted", p, "relocate failed: " + reason);
            }
        }
        prospectGate.reset(me.tickCount);
    }

    public boolean prospectMoveStep() {
        if (prospectMoveTarget == null) return false;
        BlockPos p = me.blockPosition();
        if (host.skipBlocked(prospectMoveTarget)) {
            finishRelocateAbort(p, "nav-skipped");
            return false;
        }
        if (level().hasChunk(prospectMoveTarget.getX() >> 4, prospectMoveTarget.getZ() >> 4)) {
            boolean openSky = level().getBlockState(prospectMoveTarget).isAir() && level().canSeeSky(prospectMoveTarget);
            boolean wet = !level().getFluidState(prospectMoveTarget).isEmpty()
                    || !level().getFluidState(prospectMoveTarget.above()).isEmpty();
            if (openSky || wet) {
                finishRelocateAbort(p, openSky ? "open-sky" : "fluid");
                return false;
            }
        }
        if (p.distSqr(prospectMoveTarget) <= 9) {
            reporter.event("prospect", "prospect", "relocate-arrived", prospectMoveTarget, "arrived");
            prospectMoveTarget = null;
            prospectMoveStart = null;
            prospectInPlaceRelocates = 0;
            prospectGate.reset(me.tickCount);
            return false;
        }
        if (me.tickCount - prospectMoveTick > 2400) {
            finishRelocateAbort(p, "expired");
            return false;
        }
        host.noteProgress();
        host.travelNav(prospectMoveTarget);
        return true;
    }

    /** Highest motion-blocking ground column within {@code radius} (loaded chunks only), returning the air cell atop it. */
    private BlockPos highestGroundColumn(int radius) {
        return DryShoreLocator.highestSurfaceColumn(level(), me.blockPosition(), radius);
    }

    public boolean prospect(Block block, String blockId, boolean prospectable) {
        if (!prospectable) return false;
        if (host.inventory().keySet().stream().noneMatch(id -> id.endsWith("_pickaxe"))) {
            host.prospectActive(false);
            return false;
        }
        if (prospectInPlaceExhausted) {
            prospectInPlaceExhausted = false;
            prospectInPlaceRelocates = 0;
            host.prospectActive(false);
            host.prospectId(null);
            return false;
        }
        int floor = level().getMinBuildHeight() + 14;
        int surface = sight.surfaceAround();
        int bandTop = surface;
        if (surface - 8 < floor) {
            // Flat arena near bedrock with a raised stone massif nearby: walk onto the
            // raised ground and branch-mine its interior through this single state machine.
            BlockPos high = highestGroundColumn(24);
            if (high == null || high.getY() - 1 - 8 < floor) {
                host.prospectActive(false);
                return false;
            }
            bandTop = high.getY();
            BlockPos p0 = me.blockPosition();
            if (level().canSeeSky(p0) && (!prospecting(blockId) || p0.getY() <= surface + 1)
                    && bandTop - 1 - p0.getY() > 3 && high.distSqr(p0) > 4
                    && !host.skipBlocked(high.above(2))) {
                host.prospectActive(true);
                host.lastProspectTick(me.tickCount);
                reporter.dbg("prospecting " + blockId + ": walking to raised ground at " + high.toShortString());
                host.noteProgress();
                host.travelNav(high);
                return true;
            }
        }
        BlockPos cursor = host.prospectCursor();
        boolean movedAway = cursor != null && cursor.distSqr(me.blockPosition()) > 24 * 24;
        if (!prospecting(blockId) || movedAway) {
            if (!blockId.equals(host.prospectId()) || movedAway) {
                int localSurface = DryShoreLocator.surfaceOrFloorY(level(), me.getBlockX(), me.getBlockZ(), me.getBlockY());
                var worldgen = worldgenOreLevel(block, blockId, bandTop);
                var lvl = worldgen.isPresent() ? worldgen : KnowledgeLoader.ADAPTERS.oreLevel(blockId);
                int y = lvl.isPresent() ? lvl.getAsInt() : Math.min(localSurface, me.getBlockY() + 1) - 7;
                y = Math.max(y, floor);
                y = Math.min(y, bandTop - 8);
                host.prospectY(y);
                host.prospectCyc(0);
                host.prospectK(0);
                host.prospectAdvances(0);
                host.prospectBlocked(0);
                host.prospectCursor(null);
                prospectInPlaceRelocates = 0;
                prospectLastAdvances = 0;
                prospectInPlaceExhausted = false;
                prospectGate.reset(me.tickCount);
                reporter.dbg("prospecting " + blockId + ": branch level y=" + y + " from y=" + me.getBlockY()
                        + (worldgen.isPresent() ? " (worldgen)" : lvl.isPresent() ? " (adapter)" : " (near surface)"));
            }
            host.prospectId(blockId);
            if (host.prospectBlocked() >= 8 || host.prospectAdvances() >= 3000) {
                relocateProspect(host.prospectBlocked() >= 8 ? "branch blocked" : "branch exhausted");
                if (prospectInPlaceExhausted) {
                    prospectInPlaceExhausted = false;
                    prospectInPlaceRelocates = 0;
                    host.prospectActive(false);
                    host.prospectId(null);
                    return false;
                }
            }
        }
        if (host.prospectAdvances() != prospectLastAdvances) {
            prospectLastAdvances = host.prospectAdvances();
            if (prospectLastAdvances > 0) prospectInPlaceRelocates = 0;
        }
        host.prospectActive(true);
        host.lastProspectTick(me.tickCount);
        prospectGate.observeChange(me.tickCount, host.prospectAdvances(),
                "advances=" + host.prospectAdvances() + " dir=" + host.pdir());
        var prospectTrip = prospectGate.tripAndAcknowledge(me.tickCount, 1200);
        if (prospectTrip != null) {
            prospectWedgedTotal++;
            reporter.dbg("prospecting wedged (" + prospectTrip.message() + ") at "
                    + me.blockPosition().toShortString() + " heading " + host.pdir() + ": turning");
            host.pdir(host.pdir().getClockWise());
            host.prospectBlocked(host.prospectBlocked() + 1);
            host.prospectCursor(null);
            host.prospectCyc(0);
            host.prospectK(0);
            host.resetMining("prospect", "prospect restart");
            if (host.prospectBlocked() >= 8) {
                relocateProspect("wedged");
                if (prospectInPlaceExhausted) {
                    prospectInPlaceExhausted = false;
                    prospectInPlaceRelocates = 0;
                    host.prospectActive(false);
                    host.prospectId(null);
                    return false;
                }
            }
        }
        BlockPos p = me.blockPosition();
        if (prospectMoveStep()) return true;
        if (!host.prospectActive()) {
            prospectInPlaceExhausted = false;
            prospectInPlaceRelocates = 0;
            host.prospectId(null);
            return false;
        }
        if (me.isInWater()) {
            prospectWaterTicks++;
            boolean nearSurface = !level().dimensionType().hasCeiling()
                    && (level().canSeeSky(p) || p.getY() >= sight.surfaceAround() - 6);
            if (!nearSurface && prospectDryTarget != null && prospectDryTarget.getY() >= sight.surfaceAround() - 6) {
                prospectDryTarget = null;
                prospectDryScanTick = 0;
            }
            if (prospectDryTarget != null && !isValidDryTarget(prospectDryTarget)) {
                prospectDryTarget = null;
                prospectDryScanTick = 0;
            }
            String emptyReason = null;
            if (prospectDryTarget == null && (prospectDryScanTick == 0 || me.tickCount - prospectDryScanTick >= 20)) {
                prospectDryScanTick = me.tickCount;
                Predicate<BlockPos> blocked = pos -> !isValidDryTarget(pos);
                DryShoreLocator.Result res = nearSurface
                        ? DryShoreLocator.findDryShore(level(), p, 128, 48,
                                level().getMinBuildHeight() + 1, level().getMaxBuildHeight() - 2,
                                2, true, 0, blocked)
                        : DryShoreLocator.findLocalDry(level(), p, 10, -3, 8, 0, false, blocked);
                if (res.found() && (nearSurface || res.pos().getY() < sight.surfaceAround() - 6)) {
                    prospectDryTarget = res.pos();
                } else if (!res.found()) {
                    emptyReason = res.reason();
                } else {
                    emptyReason = "underground water relocation excluded surface candidate " + res.pos().toShortString();
                }
                if (prospectDryTarget == null && nearSurface) {
                    DryShoreLocator.Result local = DryShoreLocator.findLocalDry(level(), p, 10, -3, 8, 0, false, blocked);
                    if (local.found()) {
                        prospectDryTarget = local.pos();
                    } else {
                        BlockPos stand = host.placeableStandCell();
                        if (stand != null && isValidDryTarget(stand)) prospectDryTarget = stand;
                        else if (emptyReason == null) emptyReason = local.reason();
                    }
                }
            }
            int maxDryTicks = nearSurface ? 400 : 200;
            if (prospectDryTarget != null && ++prospectDryTicks <= maxDryTicks) {
                host.noteProgress();
                host.travelNav(prospectDryTarget);
                return true;
            }
            if (nearSurface) {
                String reason = prospectDryTarget != null
                        ? "dry shore relocation timed out after " + maxDryTicks + "t toward " + prospectDryTarget.toShortString()
                        : (emptyReason != null ? emptyReason : "no dry shore available");
                if (prospectDryScanTick == me.tickCount || prospectDryTicks > maxDryTicks) {
                    reporter.dbg("prospecting " + blockId + " paused in surface water: " + reason);
                    reporter.event("prospect", "prospect", "water-pause", p, reason);
                }
                prospectDryTicks = 0;
                prospectDryTarget = null;
                prospectDryScanTick = 0;
                host.prospectActive(false);
                return false;
            }
            prospectDryTicks = 0;
            prospectDryTarget = null;
            prospectDryScanTick = 0;
        } else if (prospectDryTarget != null && (!me.onGround()
                || !DryShoreLocator.isDryLanding(level(), p, prospectDryTarget, 2))) {
            if (++prospectDryTicks <= 400) {
                host.noteProgress();
                host.travelNav(prospectDryTarget);
                return true;
            }
            reporter.dbg("prospecting " + blockId + " dry-landing wait timed out at " + p.toShortString());
            prospectDryTicks = 0;
            prospectDryTarget = null;
            prospectDryScanTick = 0;
        } else if (me.onGround()) {
            prospectDryTicks = 0;
            prospectWaterTicks = 0;
            prospectDryTarget = null;
            prospectDryScanTick = 0;
        }
        boolean moved = false;
        if (p.getY() > host.prospectY() + 1) { prospectStairTicks++; moved = host.stairDown(p); }
        else if (p.getY() < host.prospectY() - 1) { prospectStairTicks++; moved = host.stairUp(p); }
        else { prospectBranchTicks++; moved = host.branch(p); }
        if (host.prospectBlocked() >= 8 || host.prospectAdvances() >= 3000) {
            relocateProspect(host.prospectBlocked() >= 8 ? "branch blocked" : "branch exhausted");
            if (prospectInPlaceExhausted) {
                prospectInPlaceExhausted = false;
                prospectInPlaceRelocates = 0;
                host.prospectActive(false);
                host.prospectId(null);
                return false;
            }
        }
        return moved;
    }

    private boolean isValidDryTarget(BlockPos pos) {
        return !host.isSkipped(pos)
                && !host.skipBlocked(pos)
                && !(me.isInWater() && pos.equals(me.blockPosition()))
                && level().getFluidState(pos).isEmpty()
                && level().getFluidState(pos.above()).isEmpty();
    }

    private OptionalInt worldgenOreLevel(Block block, String blockId, int bandTop) {
        try {
            var biome = level().getBiome(me.blockPosition());
            String biomeId = biome.unwrapKey().map(k -> k.location().toString()).orElse("?");
            String key = level().dimension().location() + "|" + biomeId + "|" + blockId;
            Map<Integer, Double> density = oreDensity.get(key);
            if (density == null) {
                density = sampleOreDensity(block, biome.value());
                oreDensity.put(key, density);
            }
            if (density.isEmpty()) return OptionalInt.empty();
            int floor = level().getMinBuildHeight() + 14;
            int ceiling = Math.max(floor, Math.max(sight.surfaceAround(), bandTop) - 6);
            return OreDepth.bestLevelNear(density, floor, ceiling, me.getBlockY());
        } catch (RuntimeException e) {
            reporter.dbg("worldgen ore level for " + blockId + " unavailable: " + e);
            return OptionalInt.empty();
        }
    }

    private Map<Integer, Double> sampleOreDensity(Block block, Biome biome) {
        Set<Block> blocks = new HashSet<>(host.wanted());
        blocks.add(block);
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        String other = id.contains(":deepslate_") ? id.replace(":deepslate_", ":") : id.replace(":", ":deepslate_");
        if (BuiltInRegistries.BLOCK.containsKey(host.id(other))) blocks.add(BuiltInRegistries.BLOCK.get(host.id(other)));

        var registry = level().registryAccess().registryOrThrow(Registries.PLACED_FEATURE);
        Set<Object> inBiome = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var step : biome.getGenerationSettings().features())
            step.stream().forEach(h -> inBiome.add(h.value()));

        Map<Integer, Double> all = OreDepth.histogram(), local = OreDepth.histogram();
        var context = new WorldGenerationContext(level().getChunkSource().getGenerator(), level());
        for (var placed : registry) {
            if (!(placed.feature().value().config() instanceof OreConfiguration ore)) continue;
            boolean generates = false;
            for (var target : ore.targetStates) if (blocks.contains(target.state.getBlock())) { generates = true; break; }
            if (!generates) continue;
            HeightProvider height = null;
            double weight = Math.max(1, ore.size);
            boolean everyLayer = false;
            for (var modifier : placed.placement()) {
                if (modifier instanceof HeightRangePlacement range)
                    height = fieldOfType(range, HeightProvider.class);
                else if (modifier instanceof CountPlacement count)
                    weight *= average(fieldOfType(count, IntProvider.class));
                else if (modifier instanceof CountOnEveryLayerPlacement layers) {
                    weight *= average(fieldOfType(layers, IntProvider.class));
                    everyLayer = true;
                } else if (modifier instanceof RarityFilter rarity) {
                    int chance = intField(rarity);
                    if (chance > 0) weight /= chance;
                }
            }
            if (height == null || weight <= 0) continue;
            var random = RandomSource.create(0xC0FFEEL);
            List<Integer> samples = new ArrayList<>();
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
            for (int i = 0; i < 8192; i++) {
                int y = height.sample(random, context);
                samples.add(y);
                lo = Math.min(lo, y);
                hi = Math.max(hi, y);
            }
            double perSample = weight / samples.size() * (everyLayer ? hi - lo + 1 : 1);
            OreDepth.addSamples(all, samples, perSample);
            if (inBiome.contains(placed)) OreDepth.addSamples(local, samples, perSample);
        }
        return local.isEmpty() ? all : local;
    }

    private static double average(IntProvider provider) {
        return provider == null ? 1.0 : Math.max(0.0, (provider.getMinValue() + provider.getMaxValue()) / 2.0);
    }

    private static <T> T fieldOfType(Object owner, Class<T> type) {
        for (var field : owner.getClass().getDeclaredFields()) {
            if (!type.isAssignableFrom(field.getType())) continue;
            try {
                field.setAccessible(true);
                return type.cast(field.get(owner));
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    private static int intField(Object owner) {
        for (var field : owner.getClass().getDeclaredFields()) {
            if (field.getType() != int.class) continue;
            try {
                field.setAccessible(true);
                return field.getInt(owner);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return 0;
            }
        }
        return 0;
    }

    // ---- block & station search -----------------------------------------------------------

    public BlockPos findBlock(Block block) { return findBlock(Set.of(block), false); }
    public BlockPos findBlock(Set<Block> blocks) { return findBlock(blocks, false); }

    public BlockPos findStation(Block block) {
        BlockPos seenAt = findBlock(Set.of(block), false);
        if (seenAt != null && host.skipBlocked(seenAt)
                && me.getEyePosition().distanceToSqr(Vec3.atCenterOf(seenAt)) > reachSq) seenAt = null;
        if (seenAt != null) {
            memory.registerPoi(Pois.Kind.STATION, BuiltInRegistries.BLOCK.getKey(block).toString(), seenAt, 8, "");
            return seenAt;
        }
        var poi = WorldData.get(level().getServer()).pois(me.dataOwner()).named(
                Pois.Kind.STATION, BuiltInRegistries.BLOCK.getKey(block).toString());
        if (poi.isPresent() && poi.get().at().dim().equals(dimensionId())) {
            BlockPos at = WorldData.pos(poi.get().at());
            if (level().hasChunkAt(at) && level().getBlockState(at).is(block) && !host.skipBlocked(at)) return at;
        }
        return null;
    }

    public BlockPos findBlock(Set<Block> blocks, boolean closeCounts) {
        BlockPos c = me.blockPosition(), best = null;
        double bestD = Double.MAX_VALUE;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        BlockPos lastBulk = host.lastBulk();
        BlockPos lastLog = host.lastLog();
        BlockPos lastOre = host.lastOre();
        for (int x = -scanRadius; x <= scanRadius; x++)
            for (int y = -scanRadius / 2; y <= scanRadius; y++)
                for (int z = -scanRadius; z <= scanRadius; z++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    BlockState s = level().getBlockState(m);
                    if (!blocks.contains(s.getBlock()) || host.isSkipped(m) || !host.withinArea(m) || host.isProtectedFromGather(m)) continue;
                    if (KnowledgeLoader.grows(s.getBlock()) && !KnowledgeLoader.ripe(s)) continue;
                    boolean logs = s.is(BlockTags.LOGS), wet = !s.getFluidState().isEmpty(), bulk = isBulk(s);
                    boolean safeCastObsidian = s.is(Blocks.OBSIDIAN)
                            && level().getFluidState(m.above()).is(FluidTags.WATER)
                            && (!m.equals(c.below()) || !level().getFluidState(m.below()).is(FluidTags.LAVA));
                    if (!wet && !logs && !s.hasBlockEntity() && !safeCastObsidian && host.unsafe(m)) continue;
                    double d;
                    if (bulk) {
                        if (x == 0 && z == 0 && y < 0) continue;
                        d = x * x + y * y + z * z + (y == 0 || y == 1 ? 0 : y == -1 ? 8 : 60);
                        if (lastBulk != null) d += 3 * m.distSqr(lastBulk);
                    } else {
                        d = x * x + z * z + y * y + Math.max(0, y) * 4.0;
                        if (logs && lastLog != null && m.distSqr(lastLog) < 49) d *= 0.05;
                        if (lastOre != null && isOre(s) && m.distSqr(lastOre) < 10) d *= 0.05;
                    }
                    if (d < bestD && (sight.visible(m) || closeCounts && m.distSqr(c) <= scanRadius * scanRadius)
                            && !(bulk && nearWater(m))) {
                        bestD = d;
                        best = m.immutable();
                    }
                }
        return best;
    }

    // ---- bounded wandering & forest headings ----------------------------------------------

    public void wander() { wander(false); }

    private BlockPos forestHeading() {
        if (level().dimensionType().hasCeiling()) return null;
        final int radius = 96, step = 6;
        BlockPos me0 = me.blockPosition();
        Map<Long, int[]> cells = new HashMap<>();
        for (int dx = -radius; dx <= radius; dx += step)
            for (int dz = -radius; dz <= radius; dz += step) {
                int x = me0.getX() + dx, z = me0.getZ() + dz;
                if (!level().hasChunk(x >> 4, z >> 4)) continue;
                int y = level().getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
                BlockState top = level().getBlockState(new BlockPos(x, y, z));
                if (!top.is(BlockTags.LEAVES) && !top.is(BlockTags.LOGS)) continue;
                long key = ChunkPos.asLong(x >> 4, z >> 4);
                int[] c = cells.computeIfAbsent(key, k -> new int[3]);
                c[0]++; c[1] += x; c[2] += z;
            }
        long bestKey = 0; double bestScore = 0; BlockPos best = null;
        for (var e : cells.entrySet()) {
            if (surveyed.contains(e.getKey()) || e.getValue()[0] < 2) continue;
            if (!withinWanderBound(new BlockPos(e.getValue()[1] / e.getValue()[0], me0.getY(), e.getValue()[2] / e.getValue()[0]))) continue;
            int[] c = e.getValue();
            int x = c[1] / c[0], z = c[2] / c[0];
            double score = c[0] / (1.0 + Math.sqrt(me0.distSqr(new BlockPos(x, me0.getY(), z))) / 24.0);
            if (score > bestScore) {
                bestScore = score;
                bestKey = e.getKey();
                best = new BlockPos(x, level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            }
        }
        if (best == null) return null;
        if (surveyPicks.merge(bestKey, 1, Integer::sum) > 8) surveyed.add(bestKey);
        if (me0.distSqr(best) < 24 * 24) surveyed.add(bestKey);
        reporter.dbg("forest heading " + best.toShortString() + " (" + (int) Math.sqrt(me0.distSqr(best)) + " blocks)");
        return best;
    }

    public boolean withinWanderBound(BlockPos p) {
        BlockPos anchor = host.jobAnchor();
        if (anchor == null) return true;
        int dx = p.getX() - anchor.getX(), dz = p.getZ() - anchor.getZ();
        return dx * dx + dz * dz <= WANDER_BOUND * WANDER_BOUND;
    }

    private boolean wanderGoto(BlockPos g, int ticks) {
        BlockPos dest = g.immutable();
        host.wanderTo(dest);
        wanderUntil = me.tickCount + ticks;
        me.getNavigation().stop();
        host.travelNav(dest);
        return true;
    }

    public boolean wanderLocal() {
        BlockPos wanderTo = host.wanderTo();
        if (wanderTo != null) {
            if (me.blockPosition().distSqr(wanderTo) < 9 || me.tickCount > wanderUntil) host.wanderTo(null);
            else { host.travelNav(wanderTo); return true; }
        }
        if (me.tickCount < wanderCooldown || !me.onGround() && !me.isInWater()) return true;
        for (int tries = 0; tries < 6; tries++) {
            double a = me.getRandom().nextDouble() * Math.PI * 2, r = 6 + me.getRandom().nextInt(7);
            int x = (int) Math.floor(me.getX() + Math.cos(a) * r), z = (int) Math.floor(me.getZ() + Math.sin(a) * r);
            if (!level().hasChunk(x >> 4, z >> 4)) continue;
            BlockPos g = DryShoreLocator.resolveColumn(level(), x, z, me.getBlockY(), 0, false, host::skipBlocked).pos();
            if (!withinWanderBound(g)) continue;
            return wanderGoto(g, 400);
        }
        wanderCooldown = me.tickCount + 40;
        return false;
    }

    public boolean wander(boolean forLogs) {
        BlockPos wanderTo = host.wanderTo();
        if (wanderTo != null) {
            if (me.blockPosition().distSqr(wanderTo) < 9) {
                host.wanderTo(null);
                wanderCooldown = Math.max(wanderCooldown, me.tickCount + 200);
                reporter.event("explore", "wander", "search-dwell", me.blockPosition(), "scanning at leg endpoint");
                return true;
            }
            if (me.tickCount > wanderUntil) host.wanderTo(null);
            else {
                host.travelNav(wanderTo);
                return true;
            }
        }
        if (me.tickCount < wanderCooldown || !me.onGround() && !me.isInWater()) return true;
        BlockPos jobAnchor = host.jobAnchor();
        if (!withinWanderBound(me.blockPosition()) && jobAnchor != null) {
            if (level().hasChunk(jobAnchor.getX() >> 4, jobAnchor.getZ() >> 4)) {
                BlockPos back = DryShoreLocator.resolveColumn(level(), jobAnchor.getX(), jobAnchor.getZ(),
                        jobAnchor.getY(), 0, false, host::skipBlocked).pos();
                return wanderGoto(back, 2400);
            }
            reporter.dbg("job anchor chunk unloaded " + jobAnchor.toShortString() + "; exploring locally instead");
            reporter.event("explore", "wander", "anchor-unloaded", jobAnchor, "outside wander bound, anchor chunk unloaded");
        }
        if (forLogs) {
            BlockPos h = forestHeading();
            if (h == null) {
                double a = exploreBearing;
                int x = (int) Math.floor(me.getX() + Math.cos(a) * 48), z = (int) Math.floor(me.getZ() + Math.sin(a) * 48);
                if (!level().hasChunk(x >> 4, z >> 4)) {
                    exploreBearing += Math.PI / 3;
                    wanderCooldown = me.tickCount + 40;
                    return false;
                }
                BlockPos g = DryShoreLocator.resolveColumn(level(), x, z, me.getBlockY(), 16, true, host::skipBlocked).pos();
                if (!withinWanderBound(g)) {
                    exploreBearing += Math.PI / 3;
                    wanderCooldown = me.tickCount + 40;
                    return false;
                }
                reporter.dbg("no trees in sight; exploring for a forest toward " + g.toShortString());
                reporter.event("explore", "wander", "forest", g, "no trees in sight");
                return wanderGoto(g, 1200);
            }
            if (withinWanderBound(h)) return wanderGoto(h, 1200);
        }
        for (int tries = 0; tries < 6; tries++) {
            double a = exploreBearing + tries * Math.PI / 3;
            boolean hasCeiling = level().dimensionType().hasCeiling();
            boolean enclosed = sight.enclosedHere() || (!hasCeiling && me.getBlockY() <= sight.surfaceAround() - 4);
            int r = 16 + (searchLegs % (enclosed ? 3 : 6)) * 16;
            double cx = jobAnchor != null ? jobAnchor.getX() : me.getX();
            double cz = jobAnchor != null ? jobAnchor.getZ() : me.getZ();
            int x = (int) Math.floor(cx + Math.cos(a) * r), z = (int) Math.floor(cz + Math.sin(a) * r);
            if (!level().hasChunk(x >> 4, z >> 4)) continue;
            int fallbackY = jobAnchor != null ? jobAnchor.getY() : me.blockPosition().getY();
            BlockPos g = enclosed
                    ? new BlockPos(x, fallbackY, z)
                    : DryShoreLocator.resolveColumn(level(), x, z, fallbackY, 16, true, host::skipBlocked).pos();
            if (!withinWanderBound(g)) continue;
            exploreBearing = a + Math.PI / 3;
            searchLegs++;
            reporter.event("explore", "wander", "search-leg", g, "systematic bearing sweep");
            return wanderGoto(g, 1200);
        }
        exploreBearing += Math.PI / 3;
        wanderCooldown = me.tickCount + 40;
        return false;
    }

    // ---- nearby stations scan -------------------------------------------------------------

    public Set<String> nearbyStations() {
        host.deriveRecipeTypesOnce();
        if (me.tickCount < nearbyUntil || nearbyUntil > 0 && !host.heavyBudget()) return nearby;
        nearbyUntil = me.tickCount + 100;
        Map<Block, String> stations = new HashMap<>();
        stations.put(Blocks.CRAFTING_TABLE, "minecraft:crafting_table");
        for (String id : KnowledgeLoader.ADAPTERS.stations())
            if (!id.contains("|") && BuiltInRegistries.BLOCK.containsKey(host.id(id)))
                stations.put(BuiltInRegistries.BLOCK.get(host.id(id)), id);
        for (String id : KnowledgeLoader.ADAPTERS.interactionStations())
            if (BuiltInRegistries.BLOCK.containsKey(host.id(id)))
                stations.put(BuiltInRegistries.BLOCK.get(host.id(id)), id);
        for (var alias : KnowledgeLoader.ADAPTERS.stationAliases().entrySet())
            if (BuiltInRegistries.BLOCK.containsKey(host.id(alias.getKey())))
                stations.put(BuiltInRegistries.BLOCK.get(host.id(alias.getKey())), alias.getValue());
        Set<String> found = new HashSet<>();
        BlockPos c = me.blockPosition();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -scanRadius; x <= scanRadius; x++)
            for (int y = -scanRadius / 2; y <= scanRadius; y++)
                for (int z = -scanRadius; z <= scanRadius; z++) {
                    String id = stations.get(level().getBlockState(m.set(c.getX() + x, c.getY() + y, c.getZ() + z)).getBlock());
                    if (id != null && !found.contains(id) && sight.visible(m)) {
                        found.add(id);
                        if (KnowledgeLoader.ADAPTERS.interactionStations().contains(id))
                            memory.registerPoi(Pois.Kind.STATION, id, m.immutable(), 8, "");
                    }
                }
        for (var poi : WorldData.get(level().getServer()).pois(me.dataOwner()).ofKind(Pois.Kind.STATION)) {
            if (!poi.at().dim().equals(dimensionId()) || found.contains(poi.name())) continue;
            BlockPos at = WorldData.pos(poi.at());
            if (at.distSqr(c) <= (double) scanRadius * scanRadius && level().hasChunkAt(at)
                    && BuiltInRegistries.BLOCK.getKey(level().getBlockState(at).getBlock()).toString().equals(poi.name()))
                found.add(poi.name());
        }
        if (found.contains("bloodmagic:altar") && BuiltInRegistries.BLOCK.containsKey(host.id("bloodmagic:altar"))) {
            BlockPos altar = findStation(BuiltInRegistries.BLOCK.get(host.id("bloodmagic:altar")));
            if (altar != null) {
                found.add("bloodmagic:altar@" + host.bloodAltarTier(altar));
                found.add("bloodmagic:altar|level=" + host.bloodAltarTier(altar));
            }
        }
        if (found.contains("industrialforegoing:ore_laser_base")
                && BuiltInRegistries.BLOCK.containsKey(host.id("industrialforegoing:ore_laser_base"))) {
            BlockPos base = findStation(BuiltInRegistries.BLOCK.get(host.id("industrialforegoing:ore_laser_base")));
            String lens = host.fittedLens(base);
            if (lens != null) {
                found.add("industrialforegoing:ore_laser_base|lens=" + lens);
                found.add("industrialforegoing:ore_laser_base|fitted=" + lens);
            }
        }
        for (var e : KnowledgeLoader.ADAPTERS.heatSetups().entrySet()) {
            if (!found.contains(e.getKey()) || !BuiltInRegistries.BLOCK.containsKey(host.id(e.getKey()))) continue;
            BlockPos at = findStation(BuiltInRegistries.BLOCK.get(host.id(e.getKey())));
            if (at == null) continue;
            int heat = host.standingCasingHeatAt(at, e.getValue());
            if (heat >= 0) found.add(e.getKey() + "|heat=" + heat);
        }
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -4, -10), c.offset(10, 5, 10))) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).getPath().endsWith("faucet")) continue;
            String below = KnowledgeLoader.ADAPTERS.stationAlias(BuiltInRegistries.BLOCK.getKey(level().getBlockState(p.below()).getBlock()).toString());
            for (String fluid : host.feeding(p)) found.add(AdapterRegistry.castingStation(below, fluid));
            if (host.smelteryBehind(p)) found.add(AdapterRegistry.smelteryStation(below));
            if (host.smelteryBesideMelter(p)) found.add(AdapterRegistry.melterStation(below));
            if (host.smelteryBesideAlloyer(p)) found.add(AdapterRegistry.alloyerStation(below));
        }
        long poolTotal = 0;
        BlockPos portal = null;
        boolean flowerWest = false, flowerEast = false;
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-scanRadius, -4, -scanRadius),
                c.offset(scanRadius, 5, scanRadius))) {
            if (!level().hasChunkAt(q)) continue;
            String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
            if (id.equals("botania:mana_pool")) poolTotal += Math.max(0, host.manaAt(q));
            else if (id.equals("botania:alfheim_portal") && portal == null) portal = q.immutable();
        }
        boolean poolsBoth = false;
        if (portal != null) {
            for (BlockPos f : host.endoflamesNear(portal)) {
                if (f.getX() < portal.getX()) flowerWest = true;
                if (f.getX() > portal.getX()) flowerEast = true;
            }
            poolsBoth = true;
            for (int dx : new int[]{-4, 4}) {
                String pool = BuiltInRegistries.BLOCK.getKey(
                        level().getBlockState(portal.offset(dx, 0, 0)).getBlock()).toString();
                String pylon = BuiltInRegistries.BLOCK.getKey(
                        level().getBlockState(portal.offset(dx, 1, 0)).getBlock()).toString();
                if (!pool.equals("botania:mana_pool") || !pylon.equals("botania:natura_pylon"))
                    poolsBoth = false;
            }
        }
        if (poolTotal >= Blueprints.ALFHEIM_OPEN_MANA) found.add("botania:mana_200k");
        if (poolTotal >= Blueprints.TERRASTEEL_MANA) found.add("botania:mana_500k");
        if (poolTotal > 0) {
            found.add("botania:terra_plate|charge=" + poolTotal);
            found.add("botania:alfheim_portal|charge=" + poolTotal);
        }
        if (poolsBoth) found.add("botania:alfheim_pools");
        if (poolsBoth) found.add("alfheim mana supply complete");
        if (poolsBoth && flowerWest && flowerEast) found.add("botania:alfheim_supplied");
        return nearby = found;
    }
}
