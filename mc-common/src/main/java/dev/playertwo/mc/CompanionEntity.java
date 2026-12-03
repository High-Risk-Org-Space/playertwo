package dev.playertwo.mc;

import dev.playertwo.core.brain.Companion;
import dev.playertwo.core.plan.Planner;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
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
public class CompanionEntity extends PathfinderMob {
    /** Assigned by the loader module during registration (before any entity exists). */
    public static EntityType<CompanionEntity> TYPE;

    /** 54 slots: the usual 36 plus two extra rows. */
    final SimpleContainer inventory = new SimpleContainer(45);
    private UUID owner;
    private EntityBody body;
    private Companion brain;

    public CompanionEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        setPersistenceRequired();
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

    @Override
    public void remove(net.minecraft.world.entity.Entity.RemovalReason reason) {
        if (reason.shouldDestroy()) RosterStore.forget(this); // killed or discarded, not merely unloaded
        else RosterStore.track(this);
        super.remove(reason);
    }

    public static AttributeSupplier.Builder attributes() {
        return PathfinderMob.createMobAttributes().add(Attributes.MAX_HEALTH, 20).add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 3).add(Attributes.FOLLOW_RANGE, 32);
    }

    @Override
    protected void registerGoals() { goalSelector.addGoal(0, new FloatGoal(this)); }

    public void setOwner(ServerPlayer p) { owner = p == null ? null : p.getUUID(); }
    public UUID ownerId() { return owner; }

    public ServerPlayer ownerPlayer() {
        return owner != null && level() instanceof ServerLevel sl ? sl.getServer().getPlayerList().getPlayer(owner) : null;
    }

    public Companion brain() { ensureBrain(); return brain; }
    EntityBody body() { ensureBrain(); return body; }

    private void ensureBrain() {
        if (brain != null) return;
        body = new EntityBody(this);
        brain = new Companion(body, new Planner(KnowledgeLoader.KNOWLEDGE, KnowledgeLoader.ADAPTERS, PrefsStore.PREFS,
                KnowledgeLoader.TOOLS, KnowledgeLoader.SEEN), PrefsStore.PREFS);
        brain.settings(SettingsStore.SETTINGS);
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (level().isClientSide) return;
        ensureBrain();
        body.tickServer();
        if (tickCount % 100 == 1) RosterStore.track(this);
        pollQuickAction();
        brain.tick();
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
        else ActionMenu.open(sp, this);
        return net.minecraft.world.InteractionResult.SUCCESS;
    }

    private java.util.UUID markPlayer;
    private int markUntil;

    /** The next block this player shift+right-clicks (within 30 s) is the level to flatten to. */
    void awaitMark(ServerPlayer p) { markPlayer = p.getUUID(); markUntil = tickCount + 600; quickPlayer = null; }

    boolean takeMark(ServerPlayer p, net.minecraft.core.BlockPos pos) {
        if (!p.getUUID().equals(markPlayer) || tickCount > markUntil) return false;
        markPlayer = null;
        body().flattenAt(pos);
        brain().setGoal(new dev.playertwo.core.brain.Goal.Flatten());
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
        if (!level().isClientSide) for (int i = 0; i < inventory.getContainerSize(); i++) spawnAtLocation(inventory.removeItemNoUpdate(i));
        super.die(source);
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.put("Inventory", Compat.saveInventory(inventory, this));
        if (owner != null) tag.putUUID("Owner", owner);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains("Inventory", Tag.TAG_LIST)) Compat.loadInventory(inventory, tag.getList("Inventory", Tag.TAG_COMPOUND), this);
        if (tag.hasUUID("Owner")) owner = tag.getUUID("Owner");
    }

    static String typeId(net.minecraft.world.entity.Entity e) { return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString(); }
}
