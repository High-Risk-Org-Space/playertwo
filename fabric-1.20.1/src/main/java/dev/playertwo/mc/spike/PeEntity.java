package dev.playertwo.mc.spike;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.entity.IAutomatone;
import com.player2.playerengine.automaton.api.entity.IHungerManagerProvider;
import com.player2.playerengine.automaton.api.entity.IInteractionManagerProvider;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityHungerManager;
import com.player2.playerengine.automaton.api.entity.LivingEntityInteractionManager;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.player2api.Character;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;

/**
 * SPIKE ONLY (spike/playerengine, never merges): a PlayerEngine-driven entity, wired the way
 * PlayerEngine's own demo wires it (interfaces + provider objects + controller), so the framework
 * can be exercised end to end against our scenarios. No PlayerEngine source is copied; it is a
 * Gradle dependency (LGPL-3.0) present only on this branch.
 */
public class PeEntity extends LivingEntity implements IAutomatone, IInventoryProvider,
        IInteractionManagerProvider, IHungerManagerProvider {
    public static EntityType<PeEntity> TYPE;

    final LivingEntityInteractionManager manager;
    final LivingEntityInventory inventory;
    final LivingEntityHungerManager hunger;
    PlayerEngineController controller;

    public PeEntity(EntityType<? extends PeEntity> type, Level level) {
        super(type, level);
        setMaxUpStep(0.6f);
        manager = new LivingEntityInteractionManager(this);
        inventory = new LivingEntityInventory(this);
        hunger = new LivingEntityHungerManager();
    }

    public static AttributeSupplier.Builder attributes() {
        return LivingEntity.createLivingAttributes()
                .add(Attributes.MAX_HEALTH, 20).add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 3).add(Attributes.FOLLOW_RANGE, 32)
                .add(Attributes.ATTACK_KNOCKBACK, 0);
    }

    /** Controller is created lazily server-side; Character is a plain record, no Player2 service needed to construct. */
    void ensureController() {
        if (controller == null && !level().isClientSide) {
            controller = new PlayerEngineController(IBaritone.KEY.get(this),
                    new Character("Spike", "Spike", "", "evaluation spike", "", "", new String[0]),
                    "playertwo-evaluation-spike");
            System.out.println("[pespike] controller created for " + getUUID());
        }
    }

    @Override
    public void tick() {
        manager.update();
        inventory.updateItems();
        if (!level().isClientSide) {
            ensureController();
            if (controller != null) controller.serverTick();
        }
        super.tick();
        updateSwingTime();
        if (!level().isClientSide && NAV_TRACE) navTrace();
    }

    // SPIKE fair-race harness instrumentation (ours, not PlayerEngine internals):
    // per-tick position trace + block-change observation in a 5x5x5 box around
    // the entity, so dig/place timing can be derived externally. Enabled by
    // NAV_TRACE=1 in the server process environment.
    private static final boolean NAV_TRACE = "1".equals(System.getenv("NAV_TRACE"));
    private final java.util.Map<Long, Integer> navBlocks = new java.util.HashMap<>();

    private void navTrace() {
        long tick = level().getGameTime();
        System.out.printf("[navtrace] tick=%d pos=%.3f,%.3f,%.3f water=%d%n",
                tick, getX(), getY(), getZ(), isInWater() ? 1 : 0);
        var bp = blockPosition();
        boolean first = navBlocks.isEmpty();
        var seen = new java.util.HashSet<Long>();
        for (int dx = -2; dx <= 2; dx++) for (int dy = -1; dy <= 3; dy++) for (int dz = -2; dz <= 2; dz++) {
            var pos = bp.offset(dx, dy, dz);
            long key = pos.asLong();
            seen.add(key);
            var state = level().getBlockState(pos);
            int id = net.minecraft.world.level.block.Block.getId(state);
            Integer old = navBlocks.put(key, id);
            if (!first && old != null && old != id) {
                var oldState = net.minecraft.world.level.block.Block.stateById(old);
                System.out.printf("[navblock] tick=%d at %d,%d,%d %s->%s%n", tick,
                        pos.getX(), pos.getY(), pos.getZ(),
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(oldState.getBlock()),
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()));
            }
        }
        navBlocks.keySet().retainAll(seen);
    }

    @Override
    public void aiStep() {
        super.aiStep();
        yHeadRot = getYRot();
        if (!level().isClientSide && isAlive()
                && level().getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) {
            for (ItemEntity item : level().getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(3))) {
                if (!item.isRemoved() && !item.getItem().isEmpty() && !item.hasPickUpDelay()) {
                    ItemStack stack = item.getItem();
                    int count = stack.getCount();
                    if (inventory.insertStack(stack)) {
                        take(item, count);
                        if (stack.isEmpty()) { item.discard(); stack.setCount(count); }
                    }
                }
            }
        }
    }

    @Override public LivingEntityInventory getLivingInventory() { return inventory; }
    @Override public LivingEntityInteractionManager getInteractionManager() { return manager; }
    @Override public LivingEntityHungerManager getHungerManager() { return hunger; }
    @Override public HumanoidArm getMainArm() { return HumanoidArm.RIGHT; }

    @Override
    public Iterable<ItemStack> getArmorSlots() { return inventory.armor; }

    @Override
    public ItemStack getItemBySlot(EquipmentSlot slot) {
        if (slot == EquipmentSlot.MAINHAND) return inventory.getMainHandStack();
        if (slot == EquipmentSlot.OFFHAND) return inventory.offHand.get(0);
        return slot.getType() == EquipmentSlot.Type.ARMOR ? inventory.armor.get(slot.getIndex()) : ItemStack.EMPTY;
    }

    @Override
    public void setItemSlot(EquipmentSlot slot, ItemStack stack) {
        if (slot == EquipmentSlot.MAINHAND) inventory.setItem(inventory.selectedSlot, stack);
        else if (slot == EquipmentSlot.OFFHAND) inventory.offHand.set(0, stack);
        else if (slot.getType() == EquipmentSlot.Type.ARMOR) inventory.armor.set(slot.getIndex(), stack);
    }

    /** One-line status for the spike harness: position + inventory contents. */
    String statusLine() {
        StringBuilder inv = new StringBuilder();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack s = inventory.getItem(i);
            if (!s.isEmpty()) inv.append(net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(s.getItem())).append('=').append(s.getCount()).append(", ");
        }
        return "[pespike] status @ " + blockPosition().getX() + ", " + blockPosition().getY() + ", "
                + blockPosition().getZ() + String.format(" posf=%.2f,%.2f,%.2f rot=%.1f,%.1f",
                        getX(), getY(), getZ(), getYRot(), getXRot())
                + " health=" + getHealth() + " inv={" + inv + "}";
    }

    void order(String line) {
        ensureController();
        System.out.println("[pespike] order-tick=" + level().getGameTime());
        System.out.println("[pespike] order: " + line);
        System.out.println("[pespike] commands=" + controller.getCommandExecutor().allCommands());
        System.out.println("[pespike] prefix=" + controller.getCommandExecutor().getCommandPrefix());
        controller.getCommandExecutor().executeWithPrefix(line);
        System.out.println("[pespike] after order taskRunner=" + reflect(controller, "taskRunner")
                + " userTaskChain=" + reflect(controller, "userTaskChain"));
    }

    private static String reflect(Object o, String field) {
        try {
            var f = o.getClass().getDeclaredField(field); f.setAccessible(true);
            Object v = f.get(o);
            StringBuilder sb = new StringBuilder(String.valueOf(v));
            if (v != null) for (var g : v.getClass().getDeclaredFields()) {
                g.setAccessible(true);
                Object gv = g.get(v);
                if (gv != null && (gv.toString().contains("Task") || g.getName().toLowerCase().contains("task")
                        || g.getName().toLowerCase().contains("chain") || g.getName().toLowerCase().contains("active")))
                    sb.append(" ").append(g.getName()).append("=").append(gv);
            }
            return sb.toString();
        } catch (Exception e) { return "reflect-failed:" + e; }
    }

    void give(String itemId, int count) {
        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM
                .get(new net.minecraft.resources.ResourceLocation(itemId));
        inventory.insertStack(new ItemStack(item, count));
    }
}
