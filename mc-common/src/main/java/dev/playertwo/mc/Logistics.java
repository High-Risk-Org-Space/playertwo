package dev.playertwo.mc;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.storage.Storage;
import dev.playertwo.core.work.Spot;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Moving things about: scanning containers, fetching from them, putting surplus away and taking deliveries. */
final class Logistics {
    /** How far from itself a companion will go to a container it remembers. */
    static final int RANGE = 48;
    /** Base storage is worth walking back to: planner must consider chests well beyond peer range. */
    /** Remembered storage is priced by Navigate distance, not refused by range: far storage costs travel, never invisibility. */
    static final int STORAGE_RANGE = 8192;
    /** Glance far enough to see base storage a walk away (the far-chest scenario is 80 blocks east; remembered chests may be 192). */
    static final int GLANCE_RANGE = 192;
    private static final int SCAN = 24, SCAN_HEIGHT = 8;

    private final CompanionEntity me;
    private final EntityBody body;
    private BlockPos chosen; // unload target picked by hand
    private final Deque<BlockPos> toScan = new ArrayDeque<>();
    private boolean scanning;
    private int seen;
    private final Set<BlockPos> full = new HashSet<>();
    private int unloadWait; // ticks spent waiting for a just-built network to come up
    private String withdrawKey;
    private double withdrawBest;
    private int withdrawProgressTick;

    Logistics(CompanionEntity me, EntityBody body) { this.me = me; this.body = body; }

    void unloadAt(BlockPos p) { chosen = p; full.clear(); }

    private Storage storage() { return WorldData.get(body.level().getServer()).storage(me.dataOwner()); }
    private Spot here() { return WorldData.spot(body.level(), me.blockPosition()); }
    private static Item item(String id) {
        return BuiltInRegistries.ITEM.get(Compat.id(dev.playertwo.core.knowledge.Filled.base(id)));
    }

    /** Note the contents of every container around, without walking: what's in sight of home is known at a glance. */
    void glance() {
        // Full fetch range: base storage a short walk away must be known before planning,
        // or the companion gathers what a chest already holds.
        var near = Containers.around(body.level(), me.blockPosition(), GLANCE_RANGE, SCAN_HEIGHT);
        for (BlockPos p : near) Containers.observe(body.level(), p, me.dataOwner());
        if (!near.isEmpty()) body.noteStorage(near.get(0));
    }

    /** Walk round the containers nearby and look into each. */
    Status scan() {
        if (!scanning) {
            scanning = true; seen = 0; toScan.clear();
            toScan.addAll(Containers.around(body.level(), me.blockPosition(), SCAN, SCAN_HEIGHT));
        }
        BlockPos next = toScan.peek();
        if (next == null) { scanning = false; scannedAt = me.tickCount; return seen > 0 ? Status.SUCCESS : Status.FAILED; }
        if (body.stuckAbort()) { toScan.poll(); return Status.RUNNING; }
        if (!body.walkTo(next)) return Status.RUNNING;
        toScan.poll();
        me.swing(InteractionHand.MAIN_HAND);
        Containers.observe(body.level(), next, me.dataOwner());
        seen++;
        return Status.RUNNING;
    }

    private static final int SCAN_EVERY = 20 * 60 * 10;
    private int scannedAt = -SCAN_EVERY;

    /** Asked only while idle: has it been long enough, and is there anything to look into? */
    boolean scanDue() {
        if (scanning || me.tickCount < 1200 || me.tickCount - scannedAt < SCAN_EVERY || !Budget.heavy(body.level())) return false;
        if (!Containers.around(body.level(), me.blockPosition(), SCAN, SCAN_HEIGHT).isEmpty()) return true;
        scannedAt = me.tickCount;
        return false;
    }

    Map<String, Integer> stored() {
        glance();
        Map<String, Integer> available = storage().available(here(), STORAGE_RANGE);
        // Price each fetch by distance to the nearest container holding it, so a
        // far chest does not beat crafting from carried materials (segments run
        // 51203119126: one stick fetched from base while carrying 9 birch logs).
        Map<String, Double> costs = new HashMap<>();
        for (String item : available.keySet())
            storage().nearestDistance(item, here(), STORAGE_RANGE)
                    .ifPresent(d -> costs.put(item, 0.1 + d / 20.0));
        body.seen.setFetchCosts(costs);
        return available;
    }

    private List<CompanionEntity> peers() {
        UUID owner = me.ownerId();
        if (owner == null) return List.of();
        return body.level().getEntitiesOfClass(CompanionEntity.class, me.getBoundingBox().inflate(RANGE),
                c -> c != me && c.isAlive() && owner.equals(c.ownerId()) && c.distanceToSqr(me) <= (double) RANGE * RANGE);
    }

    Map<String, Integer> peerSpares() {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (CompanionEntity peer : peers()) {
            peer.body().spareItems().forEach((id, n) -> { if (n > 0) out.merge(id, n, Integer::sum); });
        }
        return out;
    }

    /** Walk to a companion with the same owner and borrow up to {@code count} spare items. */
    Status borrowFromPeer(String id, int count, int baseline) {
        if (body.count(id) - baseline >= count) return Status.SUCCESS;
        if (body.stuckAbort()) return Status.FAILED;
        CompanionEntity peer = peers().stream()
                .filter(c -> c.body().spareItems().getOrDefault(id, 0) > 0)
                .min(Comparator.comparingDouble(me::distanceToSqr))
                .orElse(null);
        if (peer == null) { body.fail("no companion nearby has " + id + " to spare"); return Status.FAILED; }
        if (me.distanceToSqr(peer) > 9) {
            body.gotoEntity(peer);
            me.getLookControl().setLookAt(peer);
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        me.swing(InteractionHand.MAIN_HAND);
        peer.swing(InteractionHand.MAIN_HAND);
        int need = count - (body.count(id) - baseline);
        ItemStack got = peer.body().takeSpare(id, need);
        if (!got.isEmpty()) {
            ItemStack rest = me.inventory.stow(got);
            if (!rest.isEmpty()) {
                peer.inventory.stow(rest);
                body.fail("my backpack is full");
                return Status.FAILED;
            }
        }
        return body.count(id) - baseline >= count ? Status.SUCCESS : Status.RUNNING;
    }

    /** Fetch from remembered containers until {@code count} more are held. */
    Status withdraw(String id, int count, int baseline) {
        if (body.count(id) - baseline >= count) { withdrawKey = null; return Status.SUCCESS; }
        if (body.stuckAbort()) { withdrawKey = null; return Status.FAILED; }
        List<Spot> from = storage().holding(id, here(), STORAGE_RANGE);
        if (from.isEmpty()) { // memory may be stale or was never glanced at this spot: look again before giving up
            glance();
            from = storage().holding(id, here(), STORAGE_RANGE);
        }
        if (from.isEmpty()) { withdrawKey = null; body.fail("there's no " + id + " left in storage"); return Status.FAILED; }
        BlockPos at = WorldData.pos(from.get(0));
        // A remembered chest can be 192 blocks away through caves: flat fetch cost
        // chose it for 1 diamond, then escape-climb / walk / fall-back cycled for the
        // 50-day gear cap (run 51033817177, stuckLevel 942, no pickaxe). Bound the
        // fetch by best-distance progress; failing lets the brain exclude storage
        // and replan gathering instead of cycling forever.
        String key = id + "|" + count + "|" + baseline + "|" + at.toShortString();
        double dist = me.blockPosition().distSqr(at);
        if (!key.equals(withdrawKey)) { withdrawKey = key; withdrawBest = dist; withdrawProgressTick = me.tickCount; }
        else if (dist < withdrawBest - 16) { withdrawBest = dist; withdrawProgressTick = me.tickCount; }
        else if (me.tickCount - withdrawProgressTick > 12000) {
            withdrawKey = null;
            body.fail("couldn't reach storage at " + at.toShortString() + " for " + id);
            return Status.FAILED;
        }
        // A storage cell approach already skipped (wedged route, state
        // unchanged) must not be re-picked: segment 51351818595 re-approached
        // the same barrel x1336 after skipApproach. Fail so the brain
        // excludes storage and replans gathering/crafting instead.
        if (body.navSkippedNear(at) || body.skipBlocked(at)) { withdrawKey = null; body.fail("couldn't reach storage at " + at.toShortString() + " for " + id); return Status.FAILED; }
        if (!body.walkTo(at)) return Status.RUNNING;
        me.swing(InteractionHand.MAIN_HAND);
        int need = count - (body.count(id) - baseline);
        while (need > 0) {
            // A qualified identity withdraws that fluid only, not any cell in the chest.
            String base = dev.playertwo.core.knowledge.Filled.base(id);
            ItemStack out = dev.playertwo.core.knowledge.Filled.isQualified(id)
                    ? Platform.extractMatching(body.level(), at,
                            Compat.withFluid(new ItemStack(item(base)),
                                    dev.playertwo.core.knowledge.Filled.fluid(id), body.level().getServer()),
                            Math.min(need, new ItemStack(item(base)).getMaxStackSize()))
                    : Platform.extract(body.level(), at, item(id), Math.min(need, new ItemStack(item(id)).getMaxStackSize()));
            if (out.isEmpty()) { body.debug("withdraw " + id + " from " + at.toShortString() + " extracted nothing; contents=" + Containers.counts(body.level(), at) + " pos=" + me.blockPosition().toShortString()); break; }
            need -= out.getCount();
            ItemStack rest = me.inventory.stow(out);
            if (!rest.isEmpty()) { me.spawnAtLocation(rest); body.fail("my backpack is full"); return Status.FAILED; }
        }
        Containers.observe(body.level(), at, me.dataOwner());
        // An unobservable or already emptied container mustn't be tried for ever.
        // Forgetting used the 48-block peer range, so a chest remembered out to STORAGE_RANGE
        // stayed listed after a failed withdrawal and was retried forever.
        if (storage().holding(id, here(), STORAGE_RANGE).contains(from.get(0)) && need > 0) storage().gone(from.get(0));
        if (body.count(id) - baseline >= count) { withdrawKey = null; return Status.SUCCESS; }
        return Status.RUNNING;
    }

    /** Put the surplus away: a hand-picked container, else marked ones, ones already holding the item, then any not excluded. */
    Status unload() {
        if (body.stuckAbort()) { body.fail("I can't get to the container"); return Status.FAILED; }
        Map<Integer, Integer> surplus = body.surplus();
        if (surplus.isEmpty()) {
            if (body.unpackSurplus()) return Status.RUNNING;
            chosen = null; full.clear(); return Status.SUCCESS;
        }
        BlockPos at = chosen != null && Containers.isStorage(body.level(), chosen) ? chosen : null;
        boolean skippedAny = false;
        if (at != null && (body.navSkippedNear(at) || body.skipBlocked(at))) {
            at = null;
            chosen = null;
            skippedAny = true;
        }
        if (at == null) {
            glance();
            for (var e : surplus.entrySet()) {
                for (Spot s : storage().depositTargets(EntityBody.idOf(me.inventory.getItem(e.getKey())), here(), RANGE)) {
                    BlockPos p = WorldData.pos(s);
                    if (full.contains(p)) continue;
                    if (body.navSkippedNear(p) || body.skipBlocked(p)) { skippedAny = true; continue; }
                    at = p;
                    break;
                }
                if (at != null) break;
            }
        }
        if (at == null) {
            // A network built a moment ago (an ME interface) needs a few ticks to come up before
            // it reads as a container; give it five seconds before calling the unload impossible.
            if (full.isEmpty() && !skippedAny && ++unloadWait <= 100) return Status.RUNNING;
            unloadWait = 0; chosen = null;
            body.fail(!full.isEmpty() ? "every container is full" : skippedAny ? "I can't get to the container" : "I don't see a container");
            full.clear();
            return Status.FAILED;
        }
        unloadWait = 0;
        if (!body.walkTo(at)) return Status.RUNNING;
        me.swing(InteractionHand.MAIN_HAND);
        boolean moved = false, left = false;
        Spot spot = WorldData.spot(body.level(), at);
        for (var e : surplus.entrySet()) {
            ItemStack s = me.inventory.getItem(e.getKey());
            // Leave for another container what belongs there rather than here.
            if (chosen == null) {
                List<Spot> want = storage().depositTargets(EntityBody.idOf(s), here(), RANGE).stream().filter(p -> !full.contains(WorldData.pos(p))).toList();
                if (!want.isEmpty() && !want.get(0).equals(spot) && preferred(want.get(0), EntityBody.idOf(s)) && !preferred(spot, EntityBody.idOf(s))) { left = true; continue; }
            }
            int in = Platform.insert(body.level(), at, Compat.copyWithCount(s, e.getValue()));
            s.shrink(in);
            moved |= in > 0;
            left |= in < e.getValue();
        }
        body.cleanEmpty();
        Containers.observe(body.level(), at, me.dataOwner());
        if (!moved) full.add(at);
        if (chosen != null && left && !moved) { chosen = null; body.fail("that container is full"); return Status.FAILED; }
        if (left) return Status.RUNNING;
        chosen = null; full.clear();
        return Status.SUCCESS;
    }

    private boolean preferred(Spot at, String id) {
        return storage().get(at).map(c -> c.mark() == Storage.Mark.DEPOSIT || c.contents().containsKey(id)).orElse(false);
    }

    private int delivered;
    private String deliveryKey;

    /** Hand to the owner, or put into the container at a marked place. */
    Status deliver(String id, int count, String to) {
        String key = id + "|" + count + "|" + to;
        if (!key.equals(deliveryKey)) { deliveryKey = key; delivered = 0; }
        if (body.stuckAbort()) { deliveryKey = null; body.fail("I can't get there"); return Status.FAILED; }
        int give = Math.min(count - delivered, body.count(id));
        if (give <= 0) { deliveryKey = null; if (delivered > 0) return Status.SUCCESS; body.fail("I don't have any"); return Status.FAILED; }
        if (to.equals("owner")) {
            ServerPlayer owner = me.ownerPlayer();
            if (owner == null) { body.fail("I can't find you"); deliveryKey = null; return Status.FAILED; }
            if (owner.level() != me.level()) { body.followOwner(2.0); return Status.RUNNING; } // through a portal, as following does
            if (me.distanceToSqr(owner) > 9) { body.followOwner(2.0); return Status.RUNNING; }
            // The carried stacks themselves, fluid and all: a diesel cell delivered as
            // whichever cell the inventory hands over first is the wrong delivery.
            for (ItemStack stack : body.takeStacks(id, give)) {
                delivered += stack.getCount();
                if (!owner.getInventory().add(stack)) owner.drop(stack, false);
            }
            me.swing(InteractionHand.MAIN_HAND);
            return Status.RUNNING;
        }
        var place = WorldData.get(body.level().getServer()).orders(me.dataOwner()).place(to);
        if (place.isEmpty()) { body.fail("I don't know a place called " + to); deliveryKey = null; return Status.FAILED; }
        if (!WorldData.here(body.level(), place.get())) {
            Status st = body.navigate(place.get().dim(), WorldData.pos(place.get()));
            if (st == Status.FAILED) deliveryKey = null;
            return st == Status.SUCCESS ? Status.RUNNING : st;
        }
        BlockPos centre = WorldData.pos(place.get());
        if (me.blockPosition().distSqr(centre) > 36) { body.travel(centre); return Status.RUNNING; }
        for (BlockPos p : Containers.around(body.level(), centre, 6, 4)) {
            if (!body.walkTo(p)) return Status.RUNNING;
            int in = 0;
            for (ItemStack chunk : body.takeStacks(id, give)) {
                int put = Platform.insert(body.level(), p, chunk);
                in += put;
                if (put < chunk.getCount()) body.keepOrDrop(Compat.copyWithCount(chunk, chunk.getCount() - put));
            }
            if (in == 0) continue;
            delivered += in;
            Containers.observe(body.level(), p, me.dataOwner());
            me.swing(InteractionHand.MAIN_HAND);
            return Status.RUNNING;
        }
        body.fail("no container with room at " + to);
        deliveryKey = null;
        return Status.FAILED;
    }
}
