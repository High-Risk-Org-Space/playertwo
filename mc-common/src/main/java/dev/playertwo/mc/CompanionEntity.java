package dev.playertwo.mc;

import dev.playertwo.mc.category.navigation.SwimMoveControl;

import dev.playertwo.core.brain.Companion;
import dev.playertwo.core.plan.Planner;
import dev.playertwo.core.progress.Experience;
import dev.playertwo.core.progress.Progress;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.level.Level;

/**
 * The companion: a real mob (like Touhou Little Maid's maids) with its own inventory, driven by the shared
 * {@link Companion} brain through {@link EntityBody}. Block breaking goes through Fabric's fake player so that
 * other mods' break hooks, loot modifiers and claim protections see an ordinary player action.
 */
public class CompanionEntity extends CompanionBase {
    /** Assigned by the loader module during registration (before any entity exists). */
    public static EntityType<CompanionEntity> TYPE;

    /** 45 slots; how many it fills by itself grows with experience. */
    public final Backpack inventory = new Backpack(45);
    public int inventorySize() { return inventory.getContainerSize(); }
    public ItemStack inventoryItem(int slot) { return inventory.getItem(slot); }
    /** GUI restock marks on backpack slots (ctrl+click in the companion GUI). */
    private final dev.playertwo.core.category.inventory.Restock restock = new dev.playertwo.core.category.inventory.Restock();

    dev.playertwo.core.category.inventory.Restock restock() { return restock; }
    private UUID owner;
    /** Test servers only: ownerless companions on parallel plots must not share orders, POIs or storage. */
    private UUID plotScope;
    private EntityBody body;
    /** Body's sprint intent on land (clear planned run); swimming sprint is derived in travel(). */
    private boolean sprintWanted;

    void setSprintWanted(boolean wanted) { sprintWanted = wanted; }
    private Companion brain;

    public CompanionEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        inventory.restock = restock;
        moveControl = new SwimMoveControl(this);
        setPersistenceRequired();
        // Held and worn items are the companion's own; they leave only with its grave.
        java.util.Arrays.fill(handDropChances, 0f);
        java.util.Arrays.fill(armorDropChances, 0f);
        if (getNavigation() instanceof GroundPathNavigation nav) { nav.setCanOpenDoors(true); nav.setCanFloat(true); }
        if (getCustomName() == null) setCustomName(Component.literal(nameFor(2)));
    }

    /** The first companion is "Player Two", later ones "Player 3", "Player 4"... */
    static String nameFor(int n) { return n == 2 ? "Player Two" : "Player " + n; }

    /** The reverse of {@link #nameFor}; 0 for a name of some other form. */
    static int numberIn(String name) {
        if (name.equals(nameFor(2))) return 2;
        return name.matches("Player [0-9]{1,6}") ? Integer.parseInt(name.substring(7)) : 0;
    }

    /** Recreated in another dimension: this copy is superseded and must not touch the roster on its way out. */
    public boolean superseded;

    @Override
    public void remove(net.minecraft.world.entity.Entity.RemovalReason reason) {
        if (level() instanceof ServerLevel) DebugLog.log(getName().getString(),
                "removed (" + reason + ") at " + blockPosition().toShortString() + " in " + level().dimension().location());
        if (superseded) {
            // The recreated entity on the other side already took over (restoreFrom).
        } else if (reason == net.minecraft.world.entity.Entity.RemovalReason.CHANGED_DIMENSION) {
            // The recreated entity on the other side already took over the roster entry (restoreFrom);
            // tracking this one now would resurrect the old entry beside it.
        } else if (reason.shouldDestroy()) RosterStore.forget(this); // killed or discarded, not merely unloaded
        else RosterStore.track(this);
        super.remove(reason);
    }

    private boolean rosterDirty;

    /**
     * Vanilla recreates the entity when it changes dimension and copies its saved data over (owner,
     * inventory and brain state ride in that data). What does not ride along is keyed by entity id:
     * the roster entry, the chunk-keeping allowance and the busy spot that reloads it after a restart.
     */
    @Override
    public void restoreFrom(net.minecraft.world.entity.Entity old) {
        super.restoreFrom(old);
        if (level() instanceof ServerLevel) DebugLog.log(getName().getString(),
                "recreated in " + level().dimension().location() + " from " + old.level().dimension().location());
        if (!(old instanceof CompanionEntity oc)) return;
        // Discard the original ourselves: left to the caller, its removal can be deferred past the
        // source chunk unloading (or the dimension going idle), and the copy then resurrects in the
        // source dimension beside this one -- same UUID, which on 1.20.1 also blocks the next trip
        // back, because the destination refuses a second entity with that UUID.
        oc.superseded = true;
        oc.discard();
        owner = oc.owner;
        plotScope = oc.plotScope; // dimension travel recreates the entity; the spawn plot must survive the Nether's scaled X
        rosterDirty = true; // position is set after this; track again on the first tick in the new dimension
        RosterStore.transfer(oc, this);
        AreaKeeper.transfer(oc, getUUID());
        if (level() instanceof ServerLevel level) {
            level.resetEmptyTime();
            var data = WorldData.get(level.getServer());
            if (data.busy.remove(oc.getUUID()) != null) {
                data.busy.put(getUUID(), WorldData.spot(level, blockPosition()));
                data.changed();
            }
        }
    }

    public static AttributeSupplier.Builder attributes() {
        return PathfinderMob.createMobAttributes().add(Attributes.MAX_HEALTH, 20).add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 3).add(Attributes.FOLLOW_RANGE, 32);
    }

    /**
     * In water, move with a player's strength. A mob drives itself with its walking speed (0.3) where a player holding
     * forward gives 0.98, which in water is too weak to beat a current; sprint-swim too, as a player would. Standing
     * still in flowing water (to work, or waiting), hold against the flow instead of drifting off. Swimming in a current
     * it gets half as much thrust again, so it gets out of the strongest one with room to spare.
     */
    @Override
    public void travel(net.minecraft.world.phys.Vec3 input) {
        double drive = Math.hypot(input.x, input.z);
        boolean swimming = isInWater() && drive > 1e-3;
        if (swimming) input = new net.minecraft.world.phys.Vec3(input.x * 0.98 / drive, input.y, input.z * 0.98 / drive);
        boolean sprint = swimming || (sprintWanted && !isInWater());
        if (sprint != isSprinting()) setSprinting(sprint);
        if (isInWater()) {
            var flow = level().getFluidState(blockPosition()).getFlow(level(), blockPosition());
            double len = Math.hypot(flow.x, flow.z);
            if (swimming && flow.lengthSqr() > 1e-6) moveRelative(0.01f, input); // on top of the 0.02 that water allows
            else if (!swimming && len > 1e-3) {
                // Upstream, turned into the strafe/forward frame; 0.7 of full input just cancels water's push.
                double wx = -flow.x / len * 0.7, wz = -flow.z / len * 0.7, yaw = Math.toRadians(getYRot());
                input = new net.minecraft.world.phys.Vec3(wx * Math.cos(yaw) + wz * Math.sin(yaw), input.y, wz * Math.cos(yaw) - wx * Math.sin(yaw));
            }
        }
        super.travel(input);
    }

    @Override
    protected void registerGoals() {
        // Do not auto-float into a 2-high ceiling (y+2 solid), which pins the 1.8-tall hitbox against tunnel roofs.
        goalSelector.addGoal(0, new FloatGoal(this) {
            private boolean blockedCeiling() {
                var roof = blockPosition().above(2);
                return !level().getBlockState(roof).getCollisionShape(level(), roof).isEmpty();
            }
            @Override public boolean canUse() { return super.canUse() && !blockedCeiling(); }
            @Override public boolean canContinueToUse() { return !blockedCeiling() && isInWater(); }
        });
    }

    public void setOwner(ServerPlayer p) { owner = p == null ? null : p.getUUID(); }
    void setOwnerId(UUID id) { owner = id; }
    public UUID ownerId() { return owner; }
    public void setPlotScope(UUID scope) { plotScope = scope; }
    public UUID plotScope() { return plotScope; }
    /** Key for shared world data. Ownerless test companions use the plot they spawned on. */
    public UUID dataOwner() {
        if (owner == null && plotScope != null) return plotScope;
        return owner;
    }

    public ServerPlayer ownerPlayer() {
        return owner != null && level() instanceof ServerLevel sl ? sl.getServer().getPlayerList().getPlayer(owner) : null;
    }

    public Companion brain() { ensureBrain(); return brain; }
    EntityBody body() { ensureBrain(); return body; }

    private void ensureBrain() {
        if (brain != null) return;
        body = new EntityBody(this);
        brain = new Companion(body, new Planner(KnowledgeLoader.KNOWLEDGE, KnowledgeLoader.ADAPTERS, PrefsStore.PREFS,
                KnowledgeLoader.TOOLS, body.seen), PrefsStore.PREFS, KnowledgeLoader.ADAPTERS);
        brain.settings(SettingsStore.SETTINGS);
        brain.watch((goal, result, problem, step, steps, seconds) -> TelemetrySender.ended(this, goal, result, problem, step, steps, seconds));
        if (saved != null) { brain.load(saved); saved = null; }
    }

    // ---- growth, role -------------------------------------------------------------------

    /** Which kinds of work orders it takes, so several companions can split the work. */
    enum Role {
        ANY, MINER, FARMER, RANCHER, GUARD, HAULER, CRAFTER;

        boolean takes(String job) {
            if (this == ANY) return true;
            String skill = dev.playertwo.core.work.Jobs.skillOf(job);
            return switch (this) {
                case MINER -> skill.equals("mining");
                case FARMER -> skill.equals("farming") || skill.equals("fishing");
                case RANCHER -> skill.equals("husbandry");
                case GUARD -> skill.equals("combat");
                case HAULER -> skill.equals("hauling");
                default -> skill.equals("crafting");
            };
        }
    }

    private final Progress progress = new Progress();
    /** Its own hunger (food/saturation/exhaustion), like a player's; persisted and
     *  carried across dimensions with the rest of its state. Sustenance and the
     *  planner read this, never the owner's food level. */
    private dev.playertwo.core.category.state.Hunger hunger = new dev.playertwo.core.category.state.Hunger();
    private net.minecraft.world.phys.Vec3 hungerFrom;

    dev.playertwo.core.category.state.Hunger hunger() { return hunger; }
    void setHunger(int food) { hunger = new dev.playertwo.core.category.state.Hunger(food, 0, 0); }

    /** One tick of hunger: activity exhaustion, regeneration, starvation. */
    private void tickHunger() {
        if (hungerFrom != null) {
            double moved = position().distanceTo(hungerFrom);
            if (moved > 0 && moved < 10) // ignore teleports/dimension jumps
                hunger.exhaust((float) (moved * (isSprinting() && !isInWater() ? 0.1
                        : isInWater() ? 0.01 : 0.0)));
        }
        hungerFrom = position();
        var level = (ServerLevel) level();
        boolean naturalRegen = level.getGameRules().getBoolean(
                net.minecraft.world.level.GameRules.RULE_NATURAL_REGENERATION);
        var tick = hunger.tick(getHealth(), getMaxHealth(), naturalRegen);
        if (tick.heal() > 0) heal(tick.heal());
        if (tick.starveDamage() > 0) hurt(level.damageSources().starve(), tick.starveDamage());
    }
    /** Vanilla experience levels of its own, earned and spent like a player's. */
    private final Experience experience = new Experience();
    private Role role = Role.ANY;
    private com.google.gson.JsonObject saved;
    private net.minecraft.world.phys.Vec3 walkedFrom;
    private boolean keptLoaded;

    public Progress progress() { return progress; }
    Experience experience() { return experience; }

    /** Vanilla experience points from something it did itself: a kill, an ore, a furnace it emptied. */
    void gainXp(int points, String source) {
        if (points <= 0) return;
        points = mend(points);
        if (points <= 0) { body().dbg("xp from " + source + " went to mending"); return; }
        int before = experience.level();
        experience.addPoints(points);
        body().dbg("xp +" + points + " from " + source + " -> level " + experience.level());
        if (experience.level() > before && experience.level() % 5 == 0) body().say("I'm level " + experience.level() + " now.");
    }
    Role role() { return role; }
    void role(Role r) { role = r; }
    int number() { return numberIn(getName().getString()); }

    /** Its bed respawn point, like a player's: dimension id + bed foot position; null = world spawn. */
    private String respawnDim;
    private net.minecraft.core.BlockPos respawnPos;
    public void setRespawnBed(ServerLevel level, net.minecraft.core.BlockPos bed) {
        respawnDim = level.dimension().location().toString();
        respawnPos = bed.immutable();
    }
    String respawnDim() { return respawnDim; }
    net.minecraft.core.BlockPos respawnPos() { return respawnPos; }

    /** Experience from having done something in a job. */
    public void gain(String job, double xp) {
        String skill = dev.playertwo.core.work.Jobs.skillOf(job);
        boolean up = progress.practise(skill, xp);
        if (up && progress.skill(skill) == Progress.ABILITY_LEVEL) body().say("I've got the hang of " + skill + ".");
        progress.train(Progress.Stat.WORK, xp);
        if (skill.equals("hauling") || skill.equals("mining")) progress.train(Progress.Stat.CARRY, xp);
        if (skill.equals("combat")) { progress.train(Progress.Stat.DAMAGE, xp); progress.train(Progress.Stat.HEALTH, xp); }
    }

    /** Mending gear is repaired by experience before levels rise, two durability a point. Returns what's left. */
    private int mend(int points) {
        java.util.List<ItemStack> gear = new java.util.ArrayList<>();
        for (int i = 0; i < inventory.getContainerSize(); i++) gear.add(inventory.getItem(i));
        for (var slot : net.minecraft.world.entity.EquipmentSlot.values()) gear.add(getItemBySlot(slot));
        var mending = gear.stream().filter(s -> !s.isEmpty() && s.isDamaged()
                && Compat.enchantments(s).containsKey("minecraft:mending")).toList();
        while (points > 0 && !mending.isEmpty()) {
            ItemStack s = mending.get(getRandom().nextInt(mending.size()));
            int repair = Math.min(s.getDamageValue(), points * 2);
            s.setDamageValue(s.getDamageValue() - repair);
            points -= (repair + 1) / 2;
            mending = mending.stream().filter(ItemStack::isDamaged).toList();
        }
        return Math.max(0, points);
    }

    private void applyProgress() {
        base(getAttribute(Attributes.MAX_HEALTH), progress.maxHealth());
        base(getAttribute(Attributes.ATTACK_DAMAGE), progress.damage());
        base(getAttribute(Attributes.ARMOR), progress.armour());
        base(getAttribute(Attributes.MOVEMENT_SPEED), progress.speed());
        inventory.open(progress.slots());
    }

    private static void base(net.minecraft.world.entity.ai.attributes.AttributeInstance a, double value) {
        if (a != null && a.getBaseValue() != value) a.setBaseValue(value);
    }

    @Override
    public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float amount) {
        // Its owner's stray swings don't hurt it.
        if (source.getEntity() instanceof net.minecraft.world.entity.player.Player p && p.getUUID().equals(owner) && !p.isShiftKeyDown()) return false;
        boolean hit = super.hurt(source, amount);
        if (hit && !level().isClientSide) {
            progress.train(Progress.Stat.DEFENCE, amount); progress.train(Progress.Stat.HEALTH, amount);
            hunger.exhaust(0.1f); // taking damage exhausts, like a player
        }
        return hit;
    }

    /**
     * Restock tidy: the marked item belongs in its marked slot. Move it there from other backpack
     * slots (up to target), and move a different item the player left in a marked slot out to a free
     * slot. The topping-up itself is the stock-rule idle chore (see EntityBody.stockRules).
     */
    void tidyRestock() {
        for (var e : restock.marks().entrySet()) {
            int slot = e.getKey();
            if (slot >= inventory.getContainerSize()) continue;
            ItemStack in = inventory.getItem(slot);
            String want = e.getValue().item();
            if (!in.isEmpty() && !BuiltInRegistries.ITEM.getKey(in.getItem()).toString().equals(want)) {
                for (int i = 0; i < inventory.getContainerSize(); i++) {
                    if (i != slot && inventory.getItem(i).isEmpty() && restock.at(i) == null) {
                        inventory.setItem(i, in);
                        inventory.setItem(slot, ItemStack.EMPTY);
                        in = ItemStack.EMPTY;
                        break;
                    }
                }
            }
            if (in.isEmpty() || in.getCount() < e.getValue().target()) {
                for (int i = 0; i < inventory.getContainerSize(); i++) {
                    if (i == slot) continue;
                    ItemStack s = inventory.getItem(i);
                    if (s.isEmpty() || !BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(want)) continue;
                    int room = Math.min(e.getValue().target(), s.getMaxStackSize()) - (in.isEmpty() ? 0 : in.getCount());
                    if (room <= 0) break;
                    int move = Math.min(room, s.getCount());
                    if (in.isEmpty()) { in = s.copyWithCount(move); inventory.setItem(slot, in); }
                    else in.grow(move);
                    s.shrink(move);
                    if (s.isEmpty()) inventory.setItem(i, ItemStack.EMPTY);
                    if (in.getCount() >= e.getValue().target()) break;
                }
            }
        }
    }

    /** Things that happen on a slower beat: growth, the bond with its owner, keeping the area loaded while working. */
    private void slowTick() {
        tidyRestock();
        var server = ((net.minecraft.server.level.ServerLevel) level()).getServer();
        applyProgress();
        if (walkedFrom != null) progress.train(Progress.Stat.SPEED, Math.min(10, position().distanceTo(walkedFrom)));
        walkedFrom = position();
        ServerPlayer o = ownerPlayer();
        if (o != null && o.level() == level() && distanceToSqr(o) < 256) {
            if (progress.befriend(0.1)) body().say("I feel we know each other better.");
            // A close bond helps the owner along.
            if (progress.bond() >= 3 && o.getHealth() < o.getMaxHealth() * 0.5) o.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 0, true, false));
            if (progress.bond() >= 5 && brain.goal() instanceof dev.playertwo.core.brain.Goal.Follow) o.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 60, 0, true, false));
        }
        var data = WorldData.get(server);
        if (AreaKeeper.keep(this)) { // always: idle Follow released ticket, chunk unloaded, orders lost (run 50883287789)
            var spot = WorldData.spot((net.minecraft.server.level.ServerLevel) level(), blockPosition());
            if (!spot.equals(data.busy.put(getUUID(), spot))) data.changed();
        } else { AreaKeeper.release(this); if (data.busy.remove(getUUID()) != null) data.changed(); }
        WorldData.flush(server);
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (level().isClientSide) return;
        // A dying companion is still in the world for its death animation, but it must not
        // act: its brain kept working and pickUpItems re-collected the things it had just
        // dropped, which then vanished with the corpse -- the respawned companion retrieved
        // "(nothing there)" (seed 777 run 50753140740; scenario run 50769468965).
        if (dead || getHealth() <= 0) return;
        ensureBrain();
        tickHunger();
        body.tickServer();
        if (rosterDirty) {
            rosterDirty = false;
            boolean kept = AreaKeeper.keep(this);
            DebugLog.log(getName().getString(), "arrived in " + level().dimension().location()
                    + " at " + blockPosition().toShortString() + " kept=" + kept);
            RosterStore.track(this);
            var data = WorldData.get(((ServerLevel) level()).getServer());
            if (data.busy.containsKey(getUUID())) { data.busy.put(getUUID(), WorldData.spot((ServerLevel) level(), blockPosition())); data.changed(); }
        }
        else if (tickCount % 100 == 1) RosterStore.track(this);
        if (tickCount % 20 == 2) slowTick();
        // Vanilla natural spawning runs every tick per spawnable chunk.
        Compat.spawnAround((ServerLevel) level(), blockPosition());
        pollQuickAction();
        if (tickCount < pointUntil && tickCount % 4 == 0) drawPointer();
        brain.tick();
    }

    @Override
    public void setRemoved(net.minecraft.world.entity.Entity.RemovalReason reason) {
        super.setRemoved(reason);
        if (reason == net.minecraft.world.entity.Entity.RemovalReason.UNLOADED_TO_CHUNK && level() instanceof ServerLevel) {
            DebugLog.log(getName().getString(), "unloaded to chunk at " + blockPosition().toShortString()
                    + " in " + level().dimension().location());
        }
    }

    private java.util.UUID pointFor;
    private int pointUntil;

    /** "Where are you?": for a few seconds, an outline that shows through walls and a line of sparks leading here from the one asking. */
    void pointOut(ServerPlayer asker) {
        pointFor = asker.getUUID();
        pointUntil = tickCount + 120;
        addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.GLOWING, 120, 0, false, false));
        drawPointer();
    }

    private void drawPointer() {
        var server = level().getServer();
        ServerPlayer asker = server == null || pointFor == null ? null : server.getPlayerList().getPlayer(pointFor);
        if (asker == null || asker.level() != level()) return;
        var from = asker.position().add(0, asker.getBbHeight() / 2, 0);
        var line = position().add(0, getBbHeight() / 2, 0).subtract(from);
        double length = line.length();
        // beyond what is rendered there is nothing to see; the start is left clear of the asker's eyes
        for (double at = 1.0; at < Math.min(length, 64); at += 0.5) {
            var p = from.add(line.scale(at / length));
            Compat.spark(asker, p.x, p.y, p.z);
        }
    }

    /**
     * Right-click opens the action menu (everything else is a click away from there); shift+right-click opens the
     * backpack directly. Only the owner (or an operator) may; an unowned companion adopts whoever
     * interacts first.
     */
    @Override
    public net.minecraft.world.InteractionResult mobInteract(net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) {
        if (hand != net.minecraft.world.InteractionHand.MAIN_HAND) return net.minecraft.world.InteractionResult.PASS;
        if (!(player instanceof ServerPlayer sp)) return net.minecraft.world.InteractionResult.SUCCESS; // client: swallow, server opens the menu
        if (owner == null) owner = sp.getUUID();
        if (!sp.getUUID().equals(owner) && !sp.hasPermissions(2)) return net.minecraft.world.InteractionResult.PASS;
        if (sp.isShiftKeyDown()) { quickPlayer = sp.getUUID(); quickUntil = tickCount + 200; } // next container they open gets the unload
        else Platform.openGui(sp, this);
        return net.minecraft.world.InteractionResult.SUCCESS;
    }

    private static long nextMarkSeq;

    private java.util.UUID markPlayer;
    private int markUntil;
    private long markSeq;

    /** What the next shift+right-click is for. */
    enum Marking { FLATTEN, LINK, CONTAINER }

    private Marking marking;

    /** The next block this player shift+right-clicks (within 30 s) is the answer. */
    void awaitMark(ServerPlayer p, Marking what) {
        if (p == null || what == null) return;
        var id = p.getUUID();
        if (p.getServer() != null) {
            for (var l : p.getServer().getAllLevels()) {
                for (var other : l.getEntities(TYPE, e -> e != this && id.equals(e.markPlayer))) other.clearMark();
            }
        }
        markPlayer = id;
        markUntil = tickCount + 600;
        marking = what;
        markSeq = ++nextMarkSeq;
        quickPlayer = null;
    }

    private void clearMark() {
        markPlayer = null;
        markUntil = 0;
        marking = null;
        markSeq = 0;
    }

    boolean isAwaitingMark(ServerPlayer p) {
        return p != null && isAlive() && p.getUUID().equals(markPlayer) && tickCount <= markUntil && marking != null;
    }

    long markSeq() { return markSeq; }

    boolean takeMark(ServerPlayer p, net.minecraft.core.BlockPos pos) {
        if (p == null || pos == null || !isAwaitingMark(p)) {
            if (p != null && p.getUUID().equals(markPlayer) && tickCount > markUntil) clearMark();
            return false;
        }
        if (!(level() instanceof net.minecraft.server.level.ServerLevel level)) return false;
        var what = marking;
        clearMark();
        var data = WorldData.get(level.getServer());
        switch (what) {
            case FLATTEN -> { body().flattenAt(pos); brain().setGoal(new dev.playertwo.core.brain.Goal.Flatten()); }
            case LINK -> {
                var orders = data.orders(dataOwner());
                var last = orders.last();
                if (last.isPresent()) { orders.put(last.get().withLink(WorldData.spot(level, pos))); data.changed(); body().say("Order #" + last.get().id() + " takes things there."); }
                else body().say("There's no order to link yet.");
            }
            case CONTAINER -> {
                // Round and round: put things here, leave it alone, ordinary.
                if (!Containers.isStorage(level, pos)) { body().say("That isn't a container."); return true; }
                var storage = data.storage(dataOwner());
                var spot = WorldData.spot(level, pos);
                Containers.observe(level, pos, dataOwner());
                var next = switch (storage.get(spot).map(dev.playertwo.core.storage.Storage.Chest::mark).orElse(dev.playertwo.core.storage.Storage.Mark.NONE)) {
                    case NONE -> dev.playertwo.core.storage.Storage.Mark.DEPOSIT;
                    case DEPOSIT -> dev.playertwo.core.storage.Storage.Mark.EXCLUDED;
                    case EXCLUDED -> dev.playertwo.core.storage.Storage.Mark.NONE;
                };
                storage.mark(spot, next); data.changed();
                body().say(switch (next) { case DEPOSIT -> "I'll put things in that one."; case EXCLUDED -> "I'll leave that one alone."; case NONE -> "That one is ordinary again."; });
            }
        }
        return true;
    }

    private java.util.UUID quickPlayer;
    private int quickUntil;

    /** Shift+right-click then a container: the container the player opens next is the unload target. */
    private void pollQuickAction() {
        if (quickPlayer == null) return;
        ServerPlayer sp = tickCount > quickUntil ? null : ((net.minecraft.server.level.ServerLevel) level()).getServer().getPlayerList().getPlayer(quickPlayer);
        if (sp == null) { quickPlayer = null; return; }
        if (sp.containerMenu == sp.inventoryMenu) return;
        quickPlayer = null;
        if (sp.containerMenu instanceof ActionMenu) return;
        if (sp.pick(8.0, 0f, false) instanceof net.minecraft.world.phys.BlockHitResult hit && level().getBlockEntity(hit.getBlockPos()) instanceof net.minecraft.world.Container) {
            sp.closeContainer();
            body().unloadAt(hit.getBlockPos());
            brain().setGoal(new dev.playertwo.core.brain.Goal.Unload());
        }
    }

    @Override
    public void die(net.minecraft.world.damagesource.DamageSource source) {
        if (!level().isClientSide) {
            body().diag("died of " + source.getMsgId());
            body().event("survival", "die", "death", blockPosition(), source.getMsgId());
        }
        if (!level().isClientSide && !isRemoved() && !dead) {
            // Default is player-like: respawn at its bed or world spawn, dropping things
            // per the server's death rules, then go back and retrieve them. The paid-revival
            // grave is an opt-in setting (death_needs_revival).
            if (SettingsStore.SETTINGS.deathNeedsRevival) Graves.bury(this);
            else Graves.playerRespawn(this, source);
            body().event("survival", "die", "respawn", blockPosition(),
                    SettingsStore.SETTINGS.deathNeedsRevival ? "grave revival" : "bed/world spawn, retrieve next");
        }
        super.die(source);
    }

    /** Everything about it beyond what vanilla saves, as JSON. */
    com.google.gson.JsonObject state() {
        com.google.gson.JsonObject o = brain().save();
        o.add("progress", progress.toJson());
        o.add("xp", experience.toJson());
        o.addProperty("role", role.name());
        o.addProperty("skin", skin());
        if (respawnDim != null && respawnPos != null) {
            o.addProperty("respawn_dim", respawnDim);
            o.addProperty("respawn_pos", respawnPos.getX() + "," + respawnPos.getY() + "," + respawnPos.getZ());
        }
        o.add("restock", restock.toJson());
        o.addProperty("hunger_food", hunger.food());
        o.addProperty("hunger_saturation", hunger.saturation());
        o.addProperty("hunger_exhaustion", hunger.exhaustion());
        return o;
    }

    void restore(com.google.gson.JsonObject o) {
        if (o.has("progress")) progress.load(o.getAsJsonObject("progress"));
        if (o.has("xp")) experience.load(o.getAsJsonObject("xp"));
        for (Role r : Role.values()) if (o.has("role") && r.name().equals(o.get("role").getAsString())) role = r;
        if (o.has("skin")) setSkin(o.get("skin").getAsInt());
        if (o.has("respawn_dim") && o.has("respawn_pos")) {
            respawnDim = o.get("respawn_dim").getAsString();
            String[] xyz = o.get("respawn_pos").getAsString().split(",");
            if (xyz.length == 3) respawnPos = new net.minecraft.core.BlockPos(
                    Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
        }
        if (o.has("restock")) restock.load(o.getAsJsonArray("restock"));
        if (o.has("hunger_food")) hunger = new dev.playertwo.core.category.state.Hunger(
                o.get("hunger_food").getAsInt(),
                o.has("hunger_saturation") ? o.get("hunger_saturation").getAsFloat() : 0,
                o.has("hunger_exhaustion") ? o.get("hunger_exhaustion").getAsFloat() : 0);
        applyProgress();
        if (brain != null) brain.load(o); else saved = o;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.put("Inventory", Compat.saveInventory(inventory, this));
        if (owner != null) tag.putUUID("Owner", owner);
        if (plotScope != null) tag.putUUID("PlotScope", plotScope);
        tag.putString("PlayerTwo", state().toString());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains("Inventory", Tag.TAG_LIST)) Compat.loadInventory(inventory, tag.getList("Inventory", Tag.TAG_COMPOUND), this);
        if (tag.hasUUID("Owner")) owner = tag.getUUID("Owner");
        if (tag.hasUUID("PlotScope")) plotScope = tag.getUUID("PlotScope");
        if (tag.contains("PlayerTwo", Tag.TAG_STRING)) {
            try { restore(com.google.gson.JsonParser.parseString(tag.getString("PlayerTwo")).getAsJsonObject()); }
            catch (RuntimeException e) { KnowledgeLoader.LOG.warn("Couldn't read companion state: {}", e.toString()); TelemetrySender.error(this, "read companion state", e); }
        }
    }

    // Its own sound names, mapped to vanilla sounds in sounds.json so a resource pack can give it a voice.
    private static final net.minecraft.sounds.SoundEvent HURT = net.minecraft.sounds.SoundEvent.createVariableRangeEvent(Compat.id("playertwo", "companion.hurt"));
    private static final net.minecraft.sounds.SoundEvent DEATH = net.minecraft.sounds.SoundEvent.createVariableRangeEvent(Compat.id("playertwo", "companion.death"));
    private static final net.minecraft.sounds.SoundEvent AMBIENT = net.minecraft.sounds.SoundEvent.createVariableRangeEvent(Compat.id("playertwo", "companion.ambient"));

    @Override protected net.minecraft.sounds.SoundEvent getHurtSound(net.minecraft.world.damagesource.DamageSource s) { return HURT; }
    @Override protected net.minecraft.sounds.SoundEvent getDeathSound() { return DEATH; }
    @Override protected net.minecraft.sounds.SoundEvent getAmbientSound() { return AMBIENT; }
    @Override public int getAmbientSoundInterval() { return 600; }

    public static String typeId(net.minecraft.world.entity.Entity e) { return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString(); }
}
