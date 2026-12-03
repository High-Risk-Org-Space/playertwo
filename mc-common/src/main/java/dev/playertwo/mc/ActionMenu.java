package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * What right-clicking the companion opens: its backpack with a row of action tabs along the top. Every action available as a
 * chat/command phrase is a tab here too, so nothing depends on typing. A vanilla 9x6 chest menu: no client code, works on every
 * loader and with unmodified clients. "Get", "Preferences" and "Settings" open {@link PageMenu} pages that lead back here.
 */
final class ActionMenu extends ChestMenu {
    private enum Act {
        FOLLOW(Icons.FOLLOW, "Follow"), STAY(Icons.STAY, "Stay"), GET(Icons.GET, "Get"), JOBS(Icons.FARM, "Jobs"), ORDERS(0, "Orders"),
        UNLOAD(Icons.UNLOAD, "Unload"), STATUS(Icons.STATUS, "Status"), PREFS(Icons.PREFS, "Preferences"), SETTINGS(Icons.AUTONOMY, "Settings");
        final int icon; final String label;
        Act(int icon, String label) { this.icon = icon; this.label = label; }
    }

    static final int TABS = 9;

    /** Slots 0-8 are the tab buttons (nothing can be put in or taken out); the rest map onto the companion's inventory. */
    private static final class TabContainer implements Container {
        final ItemStack[] tabs = new ItemStack[TABS];
        final Container inv;
        TabContainer(Container inv) { this.inv = inv; java.util.Arrays.fill(tabs, ItemStack.EMPTY); }
        public int getContainerSize() { return TABS + inv.getContainerSize(); }
        public boolean isEmpty() { return inv.isEmpty(); }
        public ItemStack getItem(int i) { return i < TABS ? tabs[i] : inv.getItem(i - TABS); }
        public ItemStack removeItem(int i, int n) { return i < TABS ? ItemStack.EMPTY : inv.removeItem(i - TABS, n); }
        public ItemStack removeItemNoUpdate(int i) { return i < TABS ? ItemStack.EMPTY : inv.removeItemNoUpdate(i - TABS); }
        public void setItem(int i, ItemStack s) { if (i >= TABS) inv.setItem(i - TABS, s); }
        public boolean canPlaceItem(int i, ItemStack s) { return i >= TABS; }
        public void setChanged() { inv.setChanged(); }
        public boolean stillValid(Player p) { return true; }
        public void clearContent() {}
    }

    private final TabContainer view;
    private final CompanionEntity companion;

    private ActionMenu(int id, net.minecraft.world.entity.player.Inventory inv, TabContainer view, CompanionEntity c) {
        super(MenuType.GENERIC_9x6, id, inv, view, 6);
        this.view = view; this.companion = c;
        refresh();
    }

    static void open(ServerPlayer p, CompanionEntity c) {
        Goal g = c.brain().goal();
        Component title = Component.literal(c.getName().getString() + (g == null ? "" : " - " + CompanionChat.describe(g)));
        p.openMenu(new SimpleMenuProvider((id, inv, pl) -> new ActionMenu(id, inv, new TabContainer(c.inventory), c), title));
    }

    private void refresh() {
        Goal g = companion.brain().goal();
        Act[] acts = Act.values();
        for (int i = 0; i < acts.length; i++) {
            Act a = acts[i];
            boolean active = switch (a) {
                case FOLLOW -> g instanceof Goal.Follow; case STAY -> g instanceof Goal.Stay; case UNLOAD -> g instanceof Goal.Unload;
                case JOBS -> g instanceof Goal.Job || g instanceof Goal.Farm || g instanceof Goal.Flatten || g instanceof Goal.Refuel;
                case ORDERS -> g instanceof Goal.Duty; default -> false;
            };
            ItemStack icon = a == Act.ORDERS ? new ItemStack(Items.WRITABLE_BOOK) : Icons.stack(a.icon);
            view.tabs[i] = Compat.named(icon, Component.literal((active ? "> " : "") + a.label));
        }
        broadcastChanges();
    }

    @Override
    public void clicked(int slot, int button, ClickType type, Player player) {
        if (slot >= 0 && slot < TABS) {
            if (type == ClickType.PICKUP || type == ClickType.QUICK_MOVE) { if (slot < Act.values().length) act(Act.values()[slot], player); }
            return;
        }
        super.clicked(slot, button, type, player);
    }

    private void act(Act a, Player player) {
        if (!(player instanceof ServerPlayer sp)) return;
        var brain = companion.brain();
        switch (a) {
            case FOLLOW -> brain.setGoal(new Goal.Follow());
            case STAY -> brain.setGoal(new Goal.Stay());
            case UNLOAD -> { companion.body().unloadAt(null); brain.setGoal(new Goal.Unload()); } // wherever it belongs
            case GET -> { PageMenu.open(sp, companion, PageMenu.Page.GET); return; }
            case JOBS -> { PageMenu.open(sp, companion, PageMenu.Page.JOBS); return; }
            case ORDERS -> { PageMenu.open(sp, companion, PageMenu.Page.ORDERS); return; }
            case STATUS -> { PageMenu.open(sp, companion, PageMenu.Page.STATUS); return; }
            case PREFS -> { PageMenu.open(sp, companion, PageMenu.Page.LISTS); return; }
            case SETTINGS -> { PageMenu.open(sp, companion, PageMenu.Page.SETTINGS); return; }
        }
        refresh();
    }

    /** Shift-click moves items between the backpack and the player's inventory, never into the tab row. */
    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        Slot sl = slots.get(slot);
        if (slot < TABS || !sl.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = sl.getItem(), copy = stack.copy();
        int top = TABS + companion.inventory.getContainerSize();
        if (slot < top ? !moveItemStackTo(stack, top, slots.size(), true) : !moveItemStackTo(stack, TABS, top, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) sl.setByPlayer(ItemStack.EMPTY); else sl.setChanged();
        return copy;
    }
}
