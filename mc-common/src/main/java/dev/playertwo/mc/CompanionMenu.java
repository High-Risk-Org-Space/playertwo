package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.plan.Step;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The companion GUI menu (spec v8): one menu for every tab. Inventory tab slots are real (armour,
 * shield, 2x2 craft, backpack, player inventory); Tasks/Status/Planner text rides in inactive
 * display slots (named icons, synced like any slot, never rendered as slots) and numbers in
 * ContainerData. Client intents arrive as vanilla menu-button clicks ({@link #clickMenuButton}),
 * so there are no custom packets to keep in step across loaders/versions; server is authoritative.
 * The client screen is {@code client.CompanionScreen}; registration/opening is per-loader Platform.
 */
public final class CompanionMenu extends AbstractContainerMenu {
    /** Assigned by the loader module during registration (before any menu opens). */
    public static MenuType<CompanionMenu> TYPE;

    // Layout (GUI units, 18px slots, panel 176 wide). Shared with the client screen.
    public static final int PANEL_W = 176, PANEL_H = 296;
    public static final int ARMOUR_X = 8, ARMOUR_Y = 16;
    public static final int FIGURE_X = 30, FIGURE_Y = 16, FIGURE_W = 52, FIGURE_H = 72;
    public static final int CRAFT_X = 98, CRAFT_Y = 27, RESULT_X = 144, RESULT_Y = 36;
    public static final int MODE_Y = 110;
    public static final int BACKPACK_Y = 144;
    public static final int PLAYER_Y = 212, HOTBAR_Y = 270;

    // Slot ranges.
    public static final int ARMOUR = 0, CRAFT = 5, RESULT = 9, BACKPACK = 10, BACKPACK_SLOTS = 45;
    public static final int PLAYER = BACKPACK + BACKPACK_SLOTS, DISPLAY = PLAYER + 36;
    public static final int D_GOAL = 0, D_QUEUE = 1, D_STEPS = 5, D_MATERIALS = 11, D_SKILLS = 19, D_PROBLEM = 25, D_TOOLS = 26;
    public static final int DISPLAY_SLOTS = 29;

    // ContainerData indices. Entity id is split: data values sync as shorts.
    public static final int DATA_ENTITY_LO = 0, DATA_ENTITY_HI = 1, DATA_HEALTH = 2, DATA_MAX_HEALTH = 3,
            DATA_FOOD = 4, DATA_XP_LEVEL = 5, DATA_XP_PCT = 6, DATA_MODE = 7, DATA_GOAL_HAVE = 8,
            DATA_GOAL_NEED = 9, DATA_PLAN_DONE = 10, DATA_PLAN_TOTAL = 11, DATA_PAGE = 12,
            DATA_RESTOCK = 20; // then per backpack slot: item registry id + 1, target | state << 8
    private static final int DATA_COUNT = DATA_RESTOCK + BACKPACK_SLOTS * 2;

    // Menu-button intent ids (client -> server through the vanilla packet).
    public static final int BTN_FOLLOW = 1, BTN_STAY = 2, BTN_UNLOAD = 3, BTN_PAGE = 4;
    public static final int BTN_JOB = 10;          // + job index; +100 = make it a work order instead
    public static final int BTN_CANCEL = 40;       // + queue row (0 = current goal)
    public static final int BTN_CANCEL_GOAL = 60;
    public static final int BTN_PAGE_OLD = 70;     // + PageMenu.Page ordinal (Settings tab links)
    public static final int BTN_GET_PRESET = 1000; // + preset * 1000 + amount
    public static final int BTN_GET_ITEM = 100_000; // + item registry id: select it for Get
    public static final int BTN_GET_ADD = 200_000;  // + amount: add selected item to queue
    public static final int BTN_RESTOCK_TOGGLE = 300_000; // + backpack slot
    public static final int BTN_RESTOCK_CYCLE = 300_100;  // + backpack slot
    public static final int BTN_RESTOCK_TARGET = 301_000; // + slot * 128 + target

    public static final List<String> GET_PRESETS = List.of("minecraft:iron_ingot", "minecraft:oak_log", "minecraft:torch", "minecraft:bread");
    /** The 18 job categories on the Tasks tab: real jobs, in menu order. */
    public static final List<String> JOB_CATEGORIES = List.of("farm", "trees", "fish", "guard", "breed", "butcher",
            "shear", "milk", "honey", "torch", "sort", "refuel", "haul", "collect", "sugarcane", "melon", "cocoa", "grass");

    private final CompanionEntity companion; // null on the client
    private final Container display;
    private final TransientCraftingContainer craft;
    private final ResultContainer result = new ResultContainer();
    private final int[] data = new int[DATA_COUNT];
    private int page; // backpack page: 0 = rows 1-3, 1 = rows 4-5
    public int tab; // client only: 0 Inventory, 1 Tasks, 2 Status, 3 Settings
    public boolean overlay; // client only: planner popup open, hide slots under it
    private String getItem = GET_PRESETS.get(0);
    private long lastRefresh = -100;

    /** Client side: dummy containers, filled by slot sync. */
    public CompanionMenu(int id, Inventory inv) {
        this(id, inv, null, new SimpleContainer(BACKPACK_SLOTS), new SimpleContainer(5), new SimpleContainer(DISPLAY_SLOTS));
    }

    CompanionMenu(int id, Inventory inv, CompanionEntity companion, Container backpack, Container armour, Container display) {
        super(TYPE, id);
        this.companion = companion;
        this.display = display;
        this.craft = new TransientCraftingContainer(this, 2, 2);
        EquipmentSlot[] worn = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND};
        for (int i = 0; i < 5; i++) {
            EquipmentSlot slot = worn[i];
            addSlot(new Slot(armour, i, ARMOUR_X, ARMOUR_Y + i * 18) {
                @Override public boolean isActive() { return tab == 0; }
                @Override public boolean mayPlace(ItemStack s) {
                    return slot == EquipmentSlot.OFFHAND || s.getItem() instanceof net.minecraft.world.item.ArmorItem a && a.getEquipmentSlot() == slot
                            || slot == EquipmentSlot.CHEST && s.is(Items.ELYTRA);
                }
                @Override public int getMaxStackSize() { return slot == EquipmentSlot.OFFHAND ? 64 : 1; }
            });
        }
        for (int r = 0; r < 2; r++) for (int c = 0; c < 2; c++)
            addSlot(new Slot(craft, c + r * 2, CRAFT_X + c * 18, CRAFT_Y + r * 18) {
                @Override public boolean isActive() { return tab == 0; }
            });
        addSlot(new Slot(result, 0, RESULT_X, RESULT_Y) {
            @Override public boolean isActive() { return tab == 0; }
            @Override public boolean mayPlace(ItemStack s) { return false; }
            @Override public void onTake(Player p, ItemStack s) { craftTaken(); super.onTake(p, s); }
        });
        for (int i = 0; i < BACKPACK_SLOTS; i++) {
            int row = i / 9, col = i % 9;
            addSlot(new Slot(backpack, i, 8 + col * 18, BACKPACK_Y + (row % 3) * 18) {
                @Override public boolean isActive() { return tab == 0 && row / 3 == page; }
            });
        }
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            addSlot(new Slot(inv, c + r * 9 + 9, 8 + c * 18, PLAYER_Y + r * 18) {
                @Override public boolean isActive() { return !overlay; }
            });
        for (int c = 0; c < 9; c++) addSlot(new Slot(inv, c, 8 + c * 18, HOTBAR_Y) {
            @Override public boolean isActive() { return !overlay; }
        });
        for (int i = 0; i < DISPLAY_SLOTS; i++)
            addSlot(new Slot(display, i, -1000, -1000) {
                @Override public boolean isActive() { return false; }
                @Override public boolean mayPlace(ItemStack s) { return false; }
                @Override public boolean mayPickup(Player p) { return false; }
            });
        addDataSlots(new ContainerData() {
            public int get(int i) { return data[i]; }
            public void set(int i, int v) { data[i] = v; }
            public int getCount() { return DATA_COUNT; }
        });
        if (companion != null) refresh();
    }

    static CompanionMenu server(int id, Inventory inv, CompanionEntity c) {
        return new CompanionMenu(id, inv, c, c.inventory, equipmentOf(c), new SimpleContainer(DISPLAY_SLOTS));
    }

    /** Armour/shield as a container over the entity's equipment slots. */
    private static Container equipmentOf(CompanionEntity c) {
        EquipmentSlot[] worn = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND};
        return new Container() {
            public int getContainerSize() { return 5; }
            public boolean isEmpty() { for (var s : worn) if (!c.getItemBySlot(s).isEmpty()) return false; return true; }
            public ItemStack getItem(int i) { return c.getItemBySlot(worn[i]); }
            public ItemStack removeItem(int i, int n) {
                ItemStack s = c.getItemBySlot(worn[i]).split(n);
                if (c.getItemBySlot(worn[i]).isEmpty()) c.setItemSlot(worn[i], ItemStack.EMPTY);
                return s;
            }
            public ItemStack removeItemNoUpdate(int i) {
                ItemStack s = c.getItemBySlot(worn[i]);
                c.setItemSlot(worn[i], ItemStack.EMPTY);
                return s;
            }
            public void setItem(int i, ItemStack s) { c.setItemSlot(worn[i], s); }
            public void setChanged() {}
            public boolean stillValid(Player p) { return true; }
            public void clearContent() { for (var s : worn) c.setItemSlot(s, ItemStack.EMPTY); }
        };
    }

    public int data(int i) { return data[i]; }
    public int page() { return page; }
    public ItemStack display(int i) { return display.getItem(i); }

    /** Restock mark for a backpack slot as synced: item or null, target, state (0 ok, 1 restocking, 2 unobtainable). */
    public Item restockItem(int slot) {
        int id = data[DATA_RESTOCK + slot * 2] - 1;
        return id < 0 ? null : BuiltInRegistries.ITEM.byId(id);
    }
    public int restockTarget(int slot) { return data[DATA_RESTOCK + slot * 2 + 1] & 0xff; }
    public int restockState(int slot) { return data[DATA_RESTOCK + slot * 2 + 1] >> 8; }

    // ---- crafting grid --------------------------------------------------------------------

    @Override public void slotsChanged(Container c) {
        if (companion == null || c != craft) return;
        result.setItem(0, Compat.craftResult(companion.level(), craft));
        broadcastChanges();
    }

    private void craftTaken() {
        if (companion == null) return;
        for (int i = 0; i < craft.getContainerSize(); i++) {
            ItemStack s = craft.getItem(i);
            if (!s.isEmpty()) { s.shrink(1); craft.setItem(i, s.isEmpty() ? ItemStack.EMPTY : s); }
        }
        slotsChanged(craft);
    }

    @Override public void removed(Player p) {
        super.removed(p);
        if (companion != null) clearContainer(p, craft);
    }

    // ---- server refresh: numbers + display text --------------------------------------------

    @Override public void broadcastChanges() {
        if (companion != null && companion.level().getGameTime() - lastRefresh >= 10) refresh();
        super.broadcastChanges();
    }

    private void put(int i, ItemStack icon, String label) {
        display.setItem(i, label == null ? icon : Compat.named(icon, Component.literal(label)));
    }

    private static ItemStack icon(String itemId) {
        Item item = BuiltInRegistries.ITEM.get(Compat.id(itemId));
        return new ItemStack(item == Items.AIR ? Items.PAPER : item);
    }

    private void refresh() {
        lastRefresh = companion.level().getGameTime();
        var brain = companion.brain();
        Goal goal = brain.goal();
        data[DATA_ENTITY_LO] = companion.getId() & 0xffff;
        data[DATA_ENTITY_HI] = companion.getId() >> 16;
        data[DATA_HEALTH] = (int) Math.round(companion.getHealth() * 2);
        data[DATA_MAX_HEALTH] = (int) Math.round(companion.getMaxHealth() * 2);
        data[DATA_FOOD] = companion.body().inventory().entrySet().stream()
                .filter(e -> Compat.nutrition(icon(e.getKey())) > 0).mapToInt(java.util.Map.Entry::getValue).sum();
        data[DATA_XP_LEVEL] = companion.experience().level();
        data[DATA_XP_PCT] = (int) (companion.experience().progress() * 100);
        data[DATA_MODE] = goal instanceof Goal.Follow ? 0 : goal instanceof Goal.Stay ? 1 : 2;
        data[DATA_PAGE] = page;
        int have = 0, need = 0;
        String goalIcon = "minecraft:compass";
        if (goal instanceof Goal.Obtain o) {
            goalIcon = o.item();
            have = companion.body().inventory().getOrDefault(o.item(), 0);
            need = o.count();
        }
        data[DATA_GOAL_HAVE] = have;
        data[DATA_GOAL_NEED] = need;
        List<Step> plan = brain.plan();
        data[DATA_PLAN_TOTAL] = brain.planSize();
        data[DATA_PLAN_DONE] = Math.max(0, brain.planSize() - plan.size());
        put(D_GOAL, icon(goalIcon), CompanionChat.describe(goal));
        List<Goal> queued = brain.queued();
        for (int i = 0; i < 4; i++) {
            if (i == 0) put(D_QUEUE, icon(goalIcon), "Now: " + CompanionChat.describe(goal)
                    + (need > 0 ? " " + have + "/" + need : ""));
            else if (i - 1 < queued.size()) {
                Goal g = queued.get(i - 1);
                put(D_QUEUE + i, icon(g instanceof Goal.Obtain o ? o.item() : "minecraft:map"),
                        CompanionChat.describe(g));
            } else put(D_QUEUE + i, ItemStack.EMPTY, null);
        }
        for (int i = 0; i < 6; i++) {
            if (i < plan.size()) {
                Step s = plan.get(i);
                if (s instanceof Step.Gather g) put(D_STEPS + i, icon(g.item()), "Gather " + g.count() + " x " + shortName(g.item()));
                else if (s instanceof Step.Craft c) put(D_STEPS + i, icon(c.recipe().output()),
                        "Make " + (c.recipe().outputCount() * c.runs()) + " x " + shortName(c.recipe().output()));
                else if (s instanceof Step.Build b) put(D_STEPS + i, new ItemStack(Items.BRICKS), "Build the " + b.build().name());
            } else put(D_STEPS + i, ItemStack.EMPTY, null);
        }
        // Materials: what the remaining plan still needs, have/need, from step inputs.
        var materials = new java.util.LinkedHashMap<String, Integer>();
        for (Step s : plan) {
            if (s instanceof Step.Gather g) materials.merge(g.item(), g.count(), Integer::sum);
            else if (s instanceof Step.Craft c) for (var in : c.recipe().inputs())
                if (!in.alternatives().isEmpty()) materials.merge(in.alternatives().get(0), in.count() * c.runs(), Integer::sum);
        }
        int mi = 0;
        for (var e : materials.entrySet()) {
            if (mi >= 8) break;
            int held = companion.body().inventory().getOrDefault(e.getKey(), 0);
            put(D_MATERIALS + mi++, icon(e.getKey()), shortName(e.getKey()) + " " + held + "/" + (held + e.getValue()));
        }
        while (mi < 8) put(D_MATERIALS + mi++, ItemStack.EMPTY, null);
        var progress = companion.progress();
        String[] skills = {"mining", "combat", "farming", "crafting", "hauling", "fishing"};
        Item[] skillIcons = {Items.IRON_PICKAXE, Items.IRON_SWORD, Items.WHEAT, Items.CRAFTING_TABLE, Items.CHEST, Items.FISHING_ROD};
        for (int i = 0; i < skills.length; i++)
            put(D_SKILLS + i, new ItemStack(skillIcons[i]), title(skills[i]) + " " + progress.skill(skills[i]));
        String trouble = brain.problem().isEmpty() ? companion.body().problem() : brain.problem();
        put(D_PROBLEM, trouble.isEmpty() ? ItemStack.EMPTY : new ItemStack(Items.REDSTONE_TORCH), trouble.isEmpty() ? null : trouble);
        String[] tools = {"_pickaxe", "_axe", "_sword"};
        for (int i = 0; i < tools.length; i++) {
            ItemStack best = ItemStack.EMPTY;
            for (int s = 0; s < companion.inventory.getContainerSize(); s++) {
                ItemStack stack = companion.inventory.getItem(s);
                if (!stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().endsWith(tools[i])) { best = stack; break; }
            }
            display.setItem(D_TOOLS + i, best.copy());
        }
        // Restock marks.
        boolean restocking = brain.idleDriven() && goal instanceof Goal.Obtain;
        for (int slot = 0; slot < BACKPACK_SLOTS; slot++) {
            var mark = companion.restock().at(slot);
            if (mark == null) { data[DATA_RESTOCK + slot * 2] = 0; data[DATA_RESTOCK + slot * 2 + 1] = 0; continue; }
            Item item = BuiltInRegistries.ITEM.get(Compat.id(mark.item()));
            data[DATA_RESTOCK + slot * 2] = BuiltInRegistries.ITEM.getId(item) + 1;
            int state = restocking && goal instanceof Goal.Obtain o && o.item().equals(mark.item()) ? 1
                    : trouble.contains(mark.item()) ? 2 : 0;
            data[DATA_RESTOCK + slot * 2 + 1] = mark.target() | state << 8;
        }
    }

    static String shortName(String itemId) {
        String path = itemId.substring(itemId.indexOf(':') + 1);
        return title(path.replace('_', ' '));
    }

    public static String title(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    // ---- client intents ----------------------------------------------------------------------

    @Override public boolean clickMenuButton(Player player, int id) {
        if (companion == null) { // client prediction for the backpack page flip
            if (id == BTN_PAGE) { page = page == 0 ? 1 : 0; return true; }
            return false;
        }
        if (!(player instanceof ServerPlayer sp)) return false;
        var brain = companion.brain();
        if (id == BTN_FOLLOW) brain.setGoal(new Goal.Follow());
        else if (id == BTN_STAY) brain.setGoal(new Goal.Stay());
        else if (id == BTN_UNLOAD) { companion.body().unloadAt(null); brain.setGoal(new Goal.Unload()); }
        else if (id == BTN_PAGE) page = page == 0 ? 1 : 0;
        else if (id >= BTN_JOB && id < BTN_JOB + JOB_CATEGORIES.size()) startJob(JOB_CATEGORIES.get(id - BTN_JOB), false, sp);
        else if (id >= BTN_JOB + 100 && id < BTN_JOB + 100 + JOB_CATEGORIES.size())
            startJob(JOB_CATEGORIES.get(id - BTN_JOB - 100), true, sp);
        else if (id >= BTN_CANCEL && id < BTN_CANCEL + 4) {
            int row = id - BTN_CANCEL;
            if (row == 0) { if (brain.goal().finite()) brain.skip(); }
            else brain.cancelQueued(row - 1);
        }
        else if (id == BTN_CANCEL_GOAL) { if (brain.goal().finite()) brain.skip(); }
        else if (id >= BTN_PAGE_OLD && id < BTN_PAGE_OLD + PageMenu.Page.values().length) {
            PageMenu.open(sp, companion, PageMenu.Page.values()[id - BTN_PAGE_OLD]);
            return true;
        }
        else if (id >= BTN_RESTOCK_TARGET && id < BTN_RESTOCK_TARGET + BACKPACK_SLOTS * 128) {
            int slot = (id - BTN_RESTOCK_TARGET) / 128, target = (id - BTN_RESTOCK_TARGET) % 128;
            var mark = companion.restock().at(slot);
            if (mark != null && target >= 1) companion.restock().set(slot, mark.item(), target);
        }
        else if (id >= BTN_RESTOCK_CYCLE && id < BTN_RESTOCK_CYCLE + BACKPACK_SLOTS) companion.restock().cycle(id - BTN_RESTOCK_CYCLE);
        else if (id >= BTN_RESTOCK_TOGGLE && id < BTN_RESTOCK_TOGGLE + BACKPACK_SLOTS) {
            int slot = id - BTN_RESTOCK_TOGGLE;
            ItemStack in = companion.inventory.getItem(slot);
            companion.restock().toggle(slot, in.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(in.getItem()).toString(),
                    in.isEmpty() ? 64 : in.getMaxStackSize());
        }
        else if (id >= BTN_GET_ADD && id < BTN_GET_ADD + 1000) get(getItem, id - BTN_GET_ADD, sp);
        else if (id >= BTN_GET_ITEM && id < BTN_GET_ADD) {
            Item item = BuiltInRegistries.ITEM.byId(id - BTN_GET_ITEM);
            if (item != null && item != Items.AIR) getItem = BuiltInRegistries.ITEM.getKey(item).toString();
        }
        else if (id >= BTN_GET_PRESET && id < BTN_GET_ITEM) {
            int preset = (id - BTN_GET_PRESET) / 1000, amount = (id - BTN_GET_PRESET) % 1000;
            if (preset < GET_PRESETS.size()) { getItem = GET_PRESETS.get(preset); get(getItem, amount, sp); }
        }
        else return false;
        refresh();
        broadcastChanges();
        return true;
    }

    private void get(String item, int amount, ServerPlayer sp) {
        if (amount < 1) return;
        // "Get 64" means 64 more than it already carries; queued behind an active order.
        int total = companion.body().inventory().getOrDefault(item, 0) + amount;
        companion.brain().enqueue(new Goal.Obtain(item, total));
        sp.sendSystemMessage(Component.literal("<" + companion.getName().getString() + "> On it: " + amount + " x " + item + "."));
    }

    private void startJob(String job, boolean order, ServerPlayer sp) {
        if (order) {
            var data = WorldData.get(sp.getServer());
            var o = data.orders(companion.ownerId()).add(job, WorldData.spot(sp.serverLevel(), sp.blockPosition()),
                    dev.playertwo.core.brain.CommandParser.DEFAULT_RADIUS);
            data.changed();
            sp.sendSystemMessage(Component.literal("<" + companion.getName().getString() + "> Order " + o.describe() + "."));
            companion.brain().setGoal(new Goal.Duty());
        } else if (job.equals("farm")) companion.brain().setGoal(new Goal.Farm());
        else if (job.equals("refuel")) companion.brain().setGoal(new Goal.Refuel());
        else companion.brain().setGoal(new Goal.Job(job, dev.playertwo.core.brain.CommandParser.DEFAULT_RADIUS));
    }

    @Override public boolean stillValid(Player p) {
        return companion == null || companion.isAlive() && p.distanceToSqr(companion) < 64;
    }

    /** Shift-click: backpack/armour/craft <-> player inventory; result shift-click crafts into the backpack. */
    @Override public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem() || index >= DISPLAY) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem(), copy = stack.copy();
        boolean moved;
        if (index == RESULT) moved = moveItemStackTo(stack, BACKPACK, PLAYER, false) || moveItemStackTo(stack, PLAYER, DISPLAY, false);
        else if (index < PLAYER) moved = moveItemStackTo(stack, PLAYER, DISPLAY, false);
        else moved = moveItemStackTo(stack, BACKPACK, PLAYER, false);
        if (!moved) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY); else slot.setChanged();
        if (index == RESULT) craftTaken();
        return copy;
    }
}
