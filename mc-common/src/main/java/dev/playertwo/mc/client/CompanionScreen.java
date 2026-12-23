package dev.playertwo.mc.client;

import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.CompanionMenu;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The companion GUI screen (spec v8): white-labelled vanilla panel, 18px slots, creative-style
 * tabs. Inventory / Tasks / Status / Settings tabs over one menu; Planner is an overlay on Status.
 * All actions are menu-button intents to the server (see CompanionMenu); this class only draws
 * and forwards clicks. Restock: ctrl+click a backpack slot toggles its mark, ctrl+scroll sets the
 * target, ctrl+right-click cycles 16/32/64.
 */
public final class CompanionScreen extends AbstractContainerScreen<CompanionMenu> {
    private static final String[] TAB_NAMES = {"Inventory", "Tasks", "Status", "Settings"};
    private static final ItemStack[] TAB_ICONS = {new ItemStack(Items.CHEST), new ItemStack(Items.WRITTEN_BOOK),
            new ItemStack(Items.APPLE), new ItemStack(Items.COMPARATOR)};
    private static final int PANEL = 0xFFC6C6C6, DARK = 0xFF3F3F3F, GREY = 0xFF6B6B6B,
            SLOT_BG = 0xFF8B8B8B, GREEN = 0xFF2ECC40, RED = 0xFFE03030;

    private final List<Button> inventoryWidgets = new ArrayList<>();
    private final List<Button> tasksWidgets = new ArrayList<>();
    private final List<Button> statusWidgets = new ArrayList<>();
    private final List<Button> settingsWidgets = new ArrayList<>();
    private final List<Button> plannerWidgets = new ArrayList<>();
    private EditBox amountBox;
    private int selectedPreset;
    private ItemStack selectedItem = ItemStack.EMPTY; // picked from own inventory for Get
    private boolean plannerOpen;
    /** Test driver hook (ClientCheck sets it reflectively): treat clicks as ctrl-held. */
    static boolean ctrlForTest;

    public CompanionScreen(CompanionMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        imageWidth = CompanionMenu.PANEL_W;
        imageHeight = CompanionMenu.PANEL_H;
    }

    private void send(int id) {
        menu.clickMenuButton(minecraft.player, id);
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
    }

    private Button add(List<Button> group, int x, int y, int w, String label, int intent) {
        Button b = Button.builder(Component.literal(label), btn -> send(intent))
                .bounds(leftPos + x, topPos + y, w, 20).build();
        group.add(b);
        return addRenderableWidget(b);
    }

    @Override protected void init() {
        super.init();
        inventoryWidgets.clear(); tasksWidgets.clear(); statusWidgets.clear(); settingsWidgets.clear(); plannerWidgets.clear();
        // Inventory tab
        add(inventoryWidgets, 30, CompanionMenu.MODE_Y, 40, "Follow", CompanionMenu.BTN_FOLLOW);
        add(inventoryWidgets, 72, CompanionMenu.MODE_Y, 40, "Stay", CompanionMenu.BTN_STAY);
        add(inventoryWidgets, 114, CompanionMenu.MODE_Y, 54, "Unload", CompanionMenu.BTN_UNLOAD);
        Button page = Button.builder(Component.literal("Page"), btn -> send(CompanionMenu.BTN_PAGE))
                .bounds(leftPos + 138, topPos + CompanionMenu.BACKPACK_Y - 16, 30, 14).build();
        inventoryWidgets.add(page); addRenderableWidget(page);
        // Tasks tab: Add for Get, queue cancels
        Button add = Button.builder(Component.literal("Add"), btn -> {
            int amount = amount();
            if (!selectedItem.isEmpty()) send(CompanionMenu.BTN_GET_ADD + amount);
            else send(CompanionMenu.BTN_GET_PRESET + selectedPreset * 1000 + amount);
        }).bounds(leftPos + 132, topPos + 16, 36, 20).build();
        tasksWidgets.add(add); addRenderableWidget(add);
        amountBox = new EditBox(font, leftPos + 96, topPos + 16, 32, 20, Component.literal("Amount"));
        amountBox.setValue("64");
        amountBox.setFilter(s -> s.matches("[0-9]{0,3}"));
        addRenderableWidget(amountBox);
        for (int i = 0; i < 4; i++) {
            int row = i;
            Button cancel = Button.builder(Component.literal("Cancel"), btn -> send(CompanionMenu.BTN_CANCEL + row))
                    .bounds(leftPos + 126, topPos + 182 + i * 13, 42, 12).build();
            tasksWidgets.add(cancel); addRenderableWidget(cancel);
        }
        // Status tab
        Button planner = Button.builder(Component.literal("Planner"), btn -> { plannerOpen = true; menu.overlay = true; })
                .bounds(leftPos + 116, topPos + 176, 52, 20).build();
        statusWidgets.add(planner); addRenderableWidget(planner);
        // Planner overlay
        Button cancelGoal = Button.builder(Component.literal("Cancel goal"), btn -> send(CompanionMenu.BTN_CANCEL_GOAL))
                .bounds(leftPos + 44, topPos + 238, 66, 20).build();
        plannerWidgets.add(cancelGoal); addRenderableWidget(cancelGoal);
        Button close = Button.builder(Component.literal("Close"), btn -> { plannerOpen = false; menu.overlay = false; })
                .bounds(leftPos + 114, topPos + 238, 44, 20).build();
        plannerWidgets.add(close); addRenderableWidget(close);
        // Settings tab: the full pages that predate this screen (nothing lost)
        String[] pages = {"Settings", "Preferences", "Orders", "Get (all items)", "Jobs (all)", "Status (full)", "Five in a row"};
        int[] pageIds = {2, 1, 4, 0, 3, 5, 6}; // PageMenu.Page ordinals: GET LISTS SETTINGS JOBS ORDERS STATUS GAME
        for (int i = 0; i < pages.length; i++)
            add(settingsWidgets, 28, 30 + i * 24, 120, pages[i], CompanionMenu.BTN_PAGE_OLD + pageIds[i]);
        syncWidgets();
    }

    private int amount() {
        try { return Math.max(1, Math.min(999, Integer.parseInt(amountBox.getValue()))); }
        catch (NumberFormatException e) { return 64; }
    }

    private void syncWidgets() {
        inventoryWidgets.forEach(b -> b.visible = menu.tab == 0 && !plannerOpen);
        tasksWidgets.forEach(b -> b.visible = menu.tab == 1 && !plannerOpen);
        for (int i = 0; i < 4 && i + 1 < tasksWidgets.size(); i++)
            if (menu.display(CompanionMenu.D_QUEUE + i).isEmpty()
                    || i == 0 && menu.data(CompanionMenu.DATA_MODE) != 2) tasksWidgets.get(i + 1).visible = false;
        if (amountBox != null) amountBox.visible = menu.tab == 1 && !plannerOpen;
        statusWidgets.forEach(b -> b.visible = menu.tab == 2 && !plannerOpen);
        settingsWidgets.forEach(b -> b.visible = menu.tab == 3 && !plannerOpen);
        plannerWidgets.forEach(b -> b.visible = plannerOpen);
    }

    // ---- drawing ---------------------------------------------------------------------------

    private void panel(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF000000);
        g.fill(x, y, x + w, y + h, PANEL);
        g.fill(x, y, x + w, y + 1, 0xFFFFFFFF);
        g.fill(x, y, x + 1, y + h, 0xFFFFFFFF);
        g.fill(x, y + h - 1, x + w, y + h, 0xFF555555);
        g.fill(x + w - 1, y, x + w, y + h, 0xFF555555);
    }

    private void slotBg(GuiGraphics g, int x, int y) {
        g.fill(x - 1, y - 1, x + 17, y + 17, 0xFF373737);
        g.fill(x, y, x + 16, y + 16, SLOT_BG);
        g.fill(x - 1, y + 16, x + 17, y + 17, 0xFFFFFFFF);
        g.fill(x + 16, y - 1, x + 17, y + 17, 0xFFFFFFFF);
    }

    private void text(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(font, s, leftPos + x, topPos + y, color, false);
    }

    private void smallText(GuiGraphics g, String s, int x, int y, int color) {
        g.pose().pushPose();
        g.pose().translate(leftPos + x, topPos + y, 0);
        g.pose().scale(0.5f, 0.5f, 1);
        g.drawString(font, s, 0, 0, color, false);
        g.pose().popPose();
    }

    @Override protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        // Tabs above the panel, creative-inventory style.
        for (int i = 0; i < 4; i++) {
            int x = leftPos + 4 + i * 34, y = topPos - 28;
            panel(g, x, y + (menu.tab == i ? 0 : 3), 32, menu.tab == i ? 30 : 27);
            g.renderItem(TAB_ICONS[i], x + 8, y + 4);
            smallText(g, TAB_NAMES[i], 4 + i * 34 + 16 - font.width(TAB_NAMES[i]) / 4, -9, DARK);
        }
        panel(g, leftPos, topPos, imageWidth, imageHeight);
        if (plannerOpen) return;
        text(g, title.getString(), 8, 5, DARK);
        if (menu.tab == 0) inventoryBg(g, mouseX, mouseY);
        else if (menu.tab == 1) tasksBg(g);
        else if (menu.tab == 2) statusBg(g);
        else text(g, "More pages", 8, 16, DARK);
        // Player inventory slots always.
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            slotBg(g, leftPos + 8 + c * 18, topPos + CompanionMenu.PLAYER_Y + r * 18);
        for (int c = 0; c < 9; c++) slotBg(g, leftPos + 8 + c * 18, topPos + CompanionMenu.HOTBAR_Y);
        text(g, "Inventory", 8, CompanionMenu.PLAYER_Y - 10, DARK);
    }

    private void inventoryBg(GuiGraphics g, int mouseX, int mouseY) {
        for (int i = 0; i < 5; i++) slotBg(g, leftPos + CompanionMenu.ARMOUR_X, topPos + CompanionMenu.ARMOUR_Y + i * 18);
        // Figure preview box.
        int fx = leftPos + CompanionMenu.FIGURE_X, fy = topPos + CompanionMenu.FIGURE_Y;
        g.fill(fx, fy, fx + CompanionMenu.FIGURE_W, fy + CompanionMenu.FIGURE_H, 0xFF202020);
        LivingEntity figure = companion();
        if (figure != null) drawFigure(g, figure, fx + CompanionMenu.FIGURE_W / 2, fy + CompanionMenu.FIGURE_H - 4, mouseX, mouseY);
        // Crafting grid + arrow + result.
        for (int r = 0; r < 2; r++) for (int c = 0; c < 2; c++)
            slotBg(g, leftPos + CompanionMenu.CRAFT_X + c * 18, topPos + CompanionMenu.CRAFT_Y + r * 18);
        slotBg(g, leftPos + CompanionMenu.RESULT_X, topPos + CompanionMenu.RESULT_Y);
        text(g, "->", CompanionMenu.CRAFT_X + 38, CompanionMenu.CRAFT_Y + 13, GREY);
        text(g, "Craft", CompanionMenu.CRAFT_X, CompanionMenu.CRAFT_Y - 11, DARK);
        text(g, "Backpack " + (menu.page() + 1) + "/2", 8, CompanionMenu.BACKPACK_Y - 13, DARK);
        smallText(g, "Ctrl+click a slot to keep it stocked", 64, CompanionMenu.BACKPACK_Y - 11, GREY);
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            slotBg(g, leftPos + 8 + c * 18, topPos + CompanionMenu.BACKPACK_Y + r * 18);
    }

    private LivingEntity companion() {
        if (minecraft.level == null) return null;
        int id = (menu.data(CompanionMenu.DATA_ENTITY_LO) & 0xffff) | menu.data(CompanionMenu.DATA_ENTITY_HI) << 16;
        if (minecraft.level.getEntity(id) instanceof LivingEntity e) return e;
        LivingEntity best = null;
        double bestDist = 256;
        for (var e : minecraft.level.entitiesForRendering()) {
            if (e instanceof CompanionEntity c && minecraft.player != null) {
                double d = c.distanceToSqr(minecraft.player);
                if (d < bestDist) { bestDist = d; best = c; }
            }
        }
        return best;
    }

    private void drawFigure(GuiGraphics g, LivingEntity e, int cx, int bottom, int mouseX, int mouseY) {
        float scale = 30f;
        g.pose().pushPose();
        g.pose().translate(cx, bottom, 50);
        g.pose().scale(scale, scale, scale);
        g.pose().mulPose(com.mojang.math.Axis.ZP.rotationDegrees(180));
        float yaw = (float) Math.atan((cx - mouseX) / 40f) * 20f;
        float pitch = (float) Math.atan((bottom - 40 - mouseY) / 40f) * 20f;
        float oldBody = e.yBodyRot, oldYaw = e.getYRot(), oldPitch = e.getXRot(), oldHead = e.yHeadRot;
        e.yBodyRot = yaw;
        e.setYRot(yaw);
        e.setXRot(-pitch);
        e.yHeadRot = e.getYRot();
        var dispatcher = minecraft.getEntityRenderDispatcher();
        dispatcher.setRenderShadow(false);
        dispatcher.render(e, 0, 0, 0, 0, 1f, g.pose(), g.bufferSource(), 0xF000F0);
        g.flush();
        dispatcher.setRenderShadow(true);
        e.yBodyRot = oldBody; e.setYRot(oldYaw); e.setXRot(oldPitch); e.yHeadRot = oldHead;
        g.pose().popPose();
    }

    private void tasksBg(GuiGraphics g) {
        text(g, "Get", 8, 20, DARK);
        for (int i = 0; i < CompanionMenu.GET_PRESETS.size(); i++) {
            int x = 8 + i * 20, y = 16;
            slotBg(g, leftPos + x, topPos + y);
            if (selectedItem.isEmpty() && selectedPreset == i)
                g.fill(leftPos + x - 2, topPos + y - 2, leftPos + x + 18, topPos + y - 1, GREEN);
            var item = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.tryParse(CompanionMenu.GET_PRESETS.get(i)));
            g.renderItem(new ItemStack(item), leftPos + x, topPos + y);
        }
        if (!selectedItem.isEmpty()) {
            slotBg(g, leftPos + 8, topPos + 16);
            g.renderItem(selectedItem, leftPos + 8, topPos + 16);
        }
        smallText(g, "or click an item in your inventory", 8, 38, GREY);
        text(g, "Jobs (shift = work order)", 8, 48, DARK);
        for (int i = 0; i < CompanionMenu.JOB_CATEGORIES.size(); i++) {
            String job = CompanionMenu.JOB_CATEGORIES.get(i);
            int x = 8 + (i % 6) * 27, y = 60 + (i / 6) * 34;
            panel(g, leftPos + x, topPos + y, 25, 32);
            g.renderItem(jobIcon(job), leftPos + x + 4, topPos + y + 2);
            smallText(g, CompanionMenu.title(job), x + 12 - font.width(CompanionMenu.title(job)) / 4, y + 21, DARK);
        }
        text(g, "Queue", 8, 170, DARK);
        for (int i = 0; i < 4; i++) {
            ItemStack row = menu.display(CompanionMenu.D_QUEUE + i);
            if (row.isEmpty()) continue;
            int y = 182 + i * 13;
            g.renderItem(row, leftPos + 8, topPos + y - 4);
            String label = row.getHoverName().getString();
            if (font.width(label) > 92) label = font.plainSubstrByWidth(label, 92) + "..";
            text(g, label, 28, y, DARK);
        }
    }

    private static ItemStack jobIcon(String job) {
        return new ItemStack(switch (job) {
            case "farm" -> Items.WHEAT; case "trees" -> Items.OAK_SAPLING; case "fish" -> Items.FISHING_ROD;
            case "guard" -> Items.SHIELD; case "breed" -> Items.EGG; case "butcher" -> Items.PORKCHOP;
            case "shear" -> Items.SHEARS; case "milk" -> Items.MILK_BUCKET; case "honey" -> Items.HONEYCOMB;
            case "torch" -> Items.TORCH; case "sort" -> Items.COMPARATOR; case "refuel" -> Items.COAL;
            case "haul" -> Items.MINECART; case "collect" -> Items.HOPPER; case "sugarcane" -> Items.SUGAR_CANE;
            case "melon" -> Items.MELON_SLICE; case "cocoa" -> Items.COCOA_BEANS; default -> Items.GRASS_BLOCK;
        });
    }

    private void statusBg(GuiGraphics g) {
        int health = menu.data(CompanionMenu.DATA_HEALTH), max = Math.max(1, menu.data(CompanionMenu.DATA_MAX_HEALTH));
        text(g, "Health " + health / 2 + "/" + max / 2, 8, 16, DARK);
        for (int i = 0; i < 10; i++) heart(g, leftPos + 8 + i * 9, topPos + 28, health >= (i + 1) * 2, health == i * 2 + 1);
        // No hunger system exists for the companion; show food it carries instead of a fake meter.
        g.renderItem(new ItemStack(Items.BREAD), leftPos + 8, topPos + 40);
        text(g, "Food carried: " + menu.data(CompanionMenu.DATA_FOOD), 28, 44, DARK);
        int level = menu.data(CompanionMenu.DATA_XP_LEVEL), pct = menu.data(CompanionMenu.DATA_XP_PCT);
        text(g, "Level " + level, 8, 62, DARK);
        g.fill(leftPos + 8, topPos + 74, leftPos + 168, topPos + 79, 0xFF404040);
        g.fill(leftPos + 8, topPos + 74, leftPos + 8 + 160 * pct / 100, topPos + 79, 0xFF7CFC00);
        text(g, "Skills", 8, 86, DARK);
        for (int i = 0; i < 6; i++) {
            ItemStack skill = menu.display(CompanionMenu.D_SKILLS + i);
            int y = 98 + i * 13;
            if (!skill.isEmpty()) g.renderItem(skill, leftPos + 8, topPos + y - 4);
            text(g, skill.isEmpty() ? "" : skill.getHoverName().getString(), 28, y, DARK);
        }
        text(g, "Planner", 8, 180, DARK);
        ItemStack goal = menu.display(CompanionMenu.D_GOAL);
        String label = goal.isEmpty() ? "" : goal.getHoverName().getString();
        if (font.width(label) > 104) label = font.plainSubstrByWidth(label, 104) + "..";
        text(g, label, 8, 192, GREY);
        ItemStack problem = menu.display(CompanionMenu.D_PROBLEM);
        if (!problem.isEmpty()) text(g, problem.getHoverName().getString(), 8, 204, RED);
    }

    private void heart(GuiGraphics g, int x, int y, boolean full, boolean half) {
        int color = full || half ? 0xFFE02020 : 0xFF8B8B8B;
        g.fill(x + 1, y, x + 3, y + 2, color);
        g.fill(x + 5, y, x + 7, y + 2, color);
        g.fill(x, y + 1, x + (half ? 4 : 8), y + 4, color);
        g.fill(x + 1, y + 4, x + 7, y + 5, color);
        g.fill(x + 2, y + 5, x + 6, y + 6, color);
        g.fill(x + 3, y + 6, x + 5, y + 7, color);
    }

    private void plannerOverlay(GuiGraphics g) {
        g.fill(0, 0, width, height, 0xA0000000);
        int x = leftPos + 4, y = topPos + 24, w = 168, h = 240;
        panel(g, x, y, w, h);
        text(g, "Planner", 12, 32, DARK);
        ItemStack goal = menu.display(CompanionMenu.D_GOAL);
        if (!goal.isEmpty()) g.renderItem(goal, leftPos + 12, topPos + 44);
        String label = goal.isEmpty() ? "" : goal.getHoverName().getString();
        if (font.width(label) > 128) label = font.plainSubstrByWidth(label, 128) + "..";
        text(g, label, 32, 48, DARK);
        int have = menu.data(CompanionMenu.DATA_GOAL_HAVE), need = menu.data(CompanionMenu.DATA_GOAL_NEED);
        if (need > 0) {
            text(g, have + "/" + need, 12, 64, GREY);
            g.fill(leftPos + 44, topPos + 64, leftPos + 164, topPos + 69, 0xFF404040);
            g.fill(leftPos + 44, topPos + 64, leftPos + 44 + 120 * Math.min(have, need) / need, topPos + 69, 0xFF7CFC00);
        }
        text(g, "Steps " + menu.data(CompanionMenu.DATA_PLAN_DONE) + "/" + menu.data(CompanionMenu.DATA_PLAN_TOTAL), 12, 78, DARK);
        for (int i = 0; i < 6; i++) {
            ItemStack step = menu.display(CompanionMenu.D_STEPS + i);
            int sy = 90 + i * 13;
            if (step.isEmpty()) continue;
            if (i == 0) g.fill(leftPos + 10, topPos + sy - 2, leftPos + 166, topPos + sy + 11, 0x40FFFFFF);
            g.renderItem(step, leftPos + 12, topPos + sy - 4);
            text(g, (i + 1) + ". " + step.getHoverName().getString(), 32, sy, i == 0 ? DARK : GREY);
        }
        text(g, "Materials", 12, 172, DARK);
        for (int i = 0; i < 8; i++) {
            ItemStack m = menu.display(CompanionMenu.D_MATERIALS + i);
            int mx = 12 + (i % 4) * 40, my = 184 + (i / 4) * 24;
            if (m.isEmpty()) continue;
            slotBg(g, leftPos + mx, topPos + my);
            g.renderItem(m, leftPos + mx, topPos + my);
            smallText(g, m.getHoverName().getString(), mx, my + 18, GREY);
        }
        text(g, "Tools", 12, 222, DARK);
        for (int i = 0; i < 3; i++) {
            ItemStack tool = menu.display(CompanionMenu.D_TOOLS + i);
            int tx = 44 + i * 20;
            slotBg(g, leftPos + tx, topPos + 218);
            if (!tool.isEmpty()) { g.renderItem(tool, leftPos + tx, topPos + 218); g.renderItemDecorations(font, tool, leftPos + tx, topPos + 218); }
        }
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        syncWidgets();
        renderBackgroundDim(g);
        super.render(g, mouseX, mouseY, partial);
        if (menu.tab == 0 && !plannerOpen) restockMarks(g);
        if (plannerOpen) {
            plannerOverlay(g);
            plannerWidgets.forEach(b -> b.render(g, mouseX, mouseY, partial));
        }
        renderTooltip(g, mouseX, mouseY);
    }

    private void renderBackgroundDim(GuiGraphics g) {
        g.fillGradient(0, 0, width, height, 0xC0101010, 0xD0101010);
    }

    /** Green dot/border, target top-left, ghost icon when a marked slot is empty. */
    private void restockMarks(GuiGraphics g) {
        for (int i = 0; i < CompanionMenu.BACKPACK_SLOTS; i++) {
            var item = menu.restockItem(i);
            if (item == null) continue;
            Slot slot = menu.slots.get(CompanionMenu.BACKPACK + i);
            if (!slot.isActive()) continue;
            int x = leftPos + slot.x, y = topPos + slot.y;
            if (slot.getItem().isEmpty()) {
                g.renderItem(new ItemStack(item), x, y);
                g.fill(x, y, x + 16, y + 16, 0x99C6C6C6); // fade the ghost
            }
            int state = menu.restockState(i);
            int color = state == 2 ? RED : GREEN;
            if (state != 1 || (System.currentTimeMillis() / 400) % 2 == 0) {
                g.fill(x - 1, y - 1, x + 17, y, color);
                g.fill(x - 1, y + 16, x + 17, y + 17, color);
                g.fill(x - 1, y, x, y + 16, color);
                g.fill(x + 16, y, x + 17, y + 16, color);
                g.fill(x + 13, y - 1, x + 17, y + 3, color); // corner dot
            }
            smallText(g, String.valueOf(menu.restockTarget(i)), slot.x, slot.y - 1, 0xFF1E7A34);
        }
    }

    @Override protected void renderTooltip(GuiGraphics g, int mouseX, int mouseY) {
        super.renderTooltip(g, mouseX, mouseY);
        if (menu.tab != 0 || hoveredSlot == null) return;
        int idx = hoveredSlot.index - CompanionMenu.BACKPACK;
        if (idx < 0 || idx >= CompanionMenu.BACKPACK_SLOTS || menu.restockItem(idx) == null) return;
        int have = hoveredSlot.getItem().isEmpty() ? 0 : hoveredSlot.getItem().getCount();
        String state = menu.restockState(idx) == 1 ? " — restocking" : menu.restockState(idx) == 2 ? " — can't get more" : "";
        g.renderTooltip(font, Component.literal("Restock: " + have + "/" + menu.restockTarget(idx) + state), mouseX, mouseY + 14);
    }

    @Override protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {}

    // ---- input --------------------------------------------------------------------------------

    private boolean ctrl() { return ctrlForTest || hasControlDown(); }

    private Slot slotAt(double mouseX, double mouseY) {
        for (Slot slot : menu.slots) {
            if (!slot.isActive()) continue;
            int x = leftPos + slot.x, y = topPos + slot.y;
            if (mouseX >= x && mouseX < x + 16 && mouseY >= y && mouseY < y + 16) return slot;
        }
        return null;
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // Tabs.
        for (int i = 0; i < 4; i++) {
            int x = leftPos + 4 + i * 34, y = topPos - 28;
            if (mouseX >= x && mouseX < x + 32 && mouseY >= y && mouseY < y + 30) {
                menu.tab = i;
                plannerOpen = false;
                menu.overlay = false;
                syncWidgets();
                return true;
            }
        }
        if (plannerOpen) return super.mouseClicked(mouseX, mouseY, button);
        Slot clicked = slotAt(mouseX, mouseY);
        if (menu.tab == 0 && ctrl() && clicked != null) {
            int idx = clicked.index - CompanionMenu.BACKPACK;
            if (idx >= 0 && idx < CompanionMenu.BACKPACK_SLOTS) {
                send((button == 1 ? CompanionMenu.BTN_RESTOCK_CYCLE : CompanionMenu.BTN_RESTOCK_TOGGLE) + idx);
                return true;
            }
        }
        if (menu.tab == 1) {
            for (int i = 0; i < CompanionMenu.GET_PRESETS.size(); i++) {
                int x = leftPos + 8 + i * 20, y = topPos + 16;
                if (mouseX >= x && mouseX < x + 18 && mouseY >= y && mouseY < y + 18) {
                    selectedPreset = i;
                    selectedItem = ItemStack.EMPTY;
                    return true;
                }
            }
            for (int i = 0; i < CompanionMenu.JOB_CATEGORIES.size(); i++) {
                int x = leftPos + 8 + (i % 6) * 27, y = topPos + 60 + (i / 6) * 34;
                if (mouseX >= x && mouseX < x + 25 && mouseY >= y && mouseY < y + 32) {
                    send(CompanionMenu.BTN_JOB + (hasShiftDown() ? 100 : 0) + i);
                    return true;
                }
            }
            if (clicked != null && clicked.index >= CompanionMenu.PLAYER && clicked.hasItem()) {
                selectedItem = clicked.getItem().copyWithCount(1);
                send(CompanionMenu.BTN_GET_ITEM + BuiltInRegistries.ITEM.getId(selectedItem.getItem()));
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    // Scroll signature differs by version (1.20.1: one delta; 1.21.1: two): define both, the
    // matching one overrides the screen listener, the other is never called.
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        return scrollRestock(delta);
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double deltaX, double deltaY) {
        return scrollRestock(deltaY != 0 ? deltaY : deltaX);
    }

    private boolean scrollRestock(double delta) {
        if (menu.tab != 0 || !ctrl() || hoveredSlot == null) return false;
        int idx = hoveredSlot.index - CompanionMenu.BACKPACK;
        if (idx < 0 || idx >= CompanionMenu.BACKPACK_SLOTS || menu.restockItem(idx) == null) return false;
        int target = Math.max(1, Math.min(64, menu.restockTarget(idx) + (delta > 0 ? 1 : -1)));
        send(CompanionMenu.BTN_RESTOCK_TARGET + idx * 128 + target);
        return true;
    }
}
