package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.storage.Storage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/**
 * Test only, never shipped (added to the sources by -PclientTest): plays the part of a person at a real client. It makes a
 * flat world, then right-clicks, clicks menu slots, shift-clicks chests and presses keys the way a player does, and reads
 * the integrated server to see what came of it. Prints one "CLIENTCHECK name PASS|FAIL" line per step and quits.
 */
@Mod.EventBusSubscriber(modid = "playertwo", value = Dist.CLIENT)
public final class ClientCheck {
    private ClientCheck() {}

    private record Step(String name, Runnable act, BooleanSupplier ok) {}

    private static final List<Step> STEPS = new ArrayList<>();
    private static int ticks, step = -1, since, failed;
    private static boolean worldAsked, done;
    private static String asked = "";
    private static BlockPos chest, chest2;

    private static Minecraft mc() { return Minecraft.getInstance(); }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END || done) return;
        ticks++;
        try {
            if (!worldAsked) {
                if (ticks > 100 && mc().getOverlay() == null && mc().screen != null) { worldAsked = true; makeWorld(); }
                return;
            }
            if (mc().player == null || mc().level == null || mc().getSingleplayerServer() == null) {
                if (ticks > 20 * 900) finish("the world never loaded");
                return;
            }
            if (STEPS.isEmpty()) { script(); since = ticks + 100; return; }
            if (ticks < since) return;
            if (step < 0) { next(); return; }
            Step s = STEPS.get(step);
            if (ticks - since < 10) return;
            boolean ok;
            try { ok = s.ok().getAsBoolean(); } catch (RuntimeException ex) { ok = false; }
            if (ok) { report(s.name(), true, ""); next(); }
            else if (ticks - since > 400) { report(s.name(), false, state()); next(); }
        } catch (Throwable t) {
            t.printStackTrace();
            finish(t.toString());
        }
    }

    private static void makeWorld() {
        var settings = new LevelSettings("check", GameType.CREATIVE, false, Difficulty.EASY, true, new GameRules(), WorldDataConfiguration.DEFAULT);
        mc().createWorldOpenFlows().createFreshLevel("check" + System.currentTimeMillis(), settings, new WorldOptions(1L, false, false),
                access -> access.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions());
    }

    private static void next() {
        step++;
        if (step >= STEPS.size()) { finish(null); return; }
        since = ticks;
        System.out.println("CLIENTCHECK step " + STEPS.get(step).name());
        try { STEPS.get(step).act().run(); } catch (RuntimeException ex) { ex.printStackTrace(); }
    }

    private static void report(String name, boolean ok, String detail) {
        if (!ok) failed++;
        System.out.println("CLIENTCHECK " + (ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : " | " + detail));
        Screenshot.grab(mc().gameDirectory, String.format("%02d-%s.png", step, name.replaceAll("[^A-Za-z0-9]+", "-")), mc().getMainRenderTarget(), m -> {});
    }

    private static void finish(String why) {
        done = true;
        System.out.println("CLIENTCHECK DONE " + (why == null && failed == 0 ? "PASS" : "FAIL " + failed + (why == null ? "" : " " + why)));
        mc().stop();
    }

    private static String state() {
        return "screen=" + (mc().screen == null ? "none" : mc().screen.getClass().getSimpleName() + " '" + mc().screen.getTitle().getString() + "'")
                + " goal=" + server(() -> companion() == null ? "no companion" : String.valueOf(companion().brain().goal())) + " asked=" + asked;
    }

    // ---- reading the integrated server -----------------------------------------------------

    private static <T> T server(Supplier<T> read) {
        try { return mc().getSingleplayerServer().submit(read).get(5, java.util.concurrent.TimeUnit.SECONDS); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static ServerPlayer me() { return mc().getSingleplayerServer().getPlayerList().getPlayers().get(0); }

    private static CompanionEntity companion() { return CompanionChat.companionOf(me()).orElse(null); }

    private static CompanionEntity shown() {
        for (var e : mc().level.entitiesForRendering()) if (e instanceof CompanionEntity c) return c;
        return null;
    }

    private static boolean goal(Class<? extends Goal> type) { return server(() -> companion() != null && type.isInstance(companion().brain().goal())); }

    private static int carried(net.minecraft.world.item.Item item) {
        return server(() -> me().getInventory().items.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum());
    }

    // ---- doing what a player does -----------------------------------------------------------

    private static void command(String c) { mc().player.connection.sendCommand(c); }

    private static void lookAt(Vec3 at) {
        Vec3 d = at.subtract(mc().player.getEyePosition());
        mc().player.setYRot((float) Math.toDegrees(Math.atan2(-d.x, d.z)));
        mc().player.setXRot((float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z))));
    }

    private static void rightClickCompanion() {
        mc().setScreen(null);
        var c = shown();
        command("tp @s " + (c.getX() - 1.5) + " " + c.getY() + " " + c.getZ());
        lookAt(c.getEyePosition());
        mc().gameMode.interact(mc().player, c, InteractionHand.MAIN_HAND);
    }

    private static boolean screenTitled(String start) { return mc().screen instanceof AbstractContainerScreen<?> s && s.getTitle().getString().startsWith(start); }

    /** A click on a menu slot, through the screen's own mouse handling. */
    private static void click(int slot, int button) {
        AbstractContainerScreen<?> s = (AbstractContainerScreen<?>) mc().screen;
        Slot at = s.getMenu().slots.get(slot);
        double x = s.getGuiLeft() + at.x + 8, y = s.getGuiTop() + at.y + 8;
        s.mouseClicked(x, y, button);
        s.mouseReleased(x, y, button);
    }

    private static void sneak(boolean on) { mc().options.keyShift.setDown(on); }

    /** Click at GUI-panel-relative coordinates on the companion screen. */
    private static void clickGui(int x, int y) {
        AbstractContainerScreen<?> s = (AbstractContainerScreen<?>) mc().screen;
        s.mouseClicked(s.getGuiLeft() + x, s.getGuiTop() + y, 0);
        s.mouseReleased(s.getGuiLeft() + x, s.getGuiTop() + y, 0);
    }

    private static void tab(int i) { clickGui(4 + i * 34 + 16, -14); }

    private static void ctrl(boolean on) {
        try {
            var f = dev.playertwo.mc.client.CompanionScreen.class.getDeclaredField("ctrlForTest");
            f.setAccessible(true);
            f.setBoolean(null, on);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static boolean guiTab(int i) {
        return mc().screen instanceof dev.playertwo.mc.client.CompanionScreen s
                && ((CompanionMenu) s.getMenu()).tab == i;
    }

    private static void useBlock(BlockPos pos) {
        mc().gameMode.useItemOn(mc().player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false));
    }

    private static void press(int key) {
        long window = mc().getWindow().getWindow();
        mc().keyboardHandler.keyPress(window, key, GLFW.glfwGetKeyScancode(key), GLFW.GLFW_PRESS, 0);
        mc().keyboardHandler.keyPress(window, key, GLFW.glfwGetKeyScancode(key), GLFW.GLFW_RELEASE, 0);
    }

    /** Put the mouse over a point of the window (in GUI coordinates), where JEI looks for what is hovered. */
    private static void hover(double x, double y) {
        try {
            // A development run uses the official names.
            double scale = mc().getWindow().getGuiScale();
            for (var f : new String[]{"xpos", "ypos"}) {
                var field = net.minecraft.client.MouseHandler.class.getDeclaredField(f);
                field.setAccessible(true);
                field.set(mc().mouseHandler, (f.equals("xpos") ? x : y) * scale);
            }
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    // ---- the script ---------------------------------------------------------------------------

    private static void add(String name, Runnable act, BooleanSupplier ok) { STEPS.add(new Step(name, act, ok)); }

    // Old chest-menu pages, reached through the GUI Settings tab. Button order there:
    // Settings, Preferences, Orders, Get, Jobs, Status, Five in a row.
    private static void menu(String name, int tab, String title) {
        int button = switch (title) {
            case "Jobs" -> 4; case "Orders" -> 2; case "Get" -> 3;
            case "Settings" -> 0; case "Preferences" -> 1; case "Status" -> 5; default -> 0;
        };
        add(name + " menu opens", ClientCheck::rightClickCompanion, () -> screenTitled("Player Two"));
        add(name + " page opens", () -> { tab(3); clickGui(88, 40 + button * 24); }, () -> screenTitled(title));
    }

    private static void script() {
        add("companion spawns", () -> { command("gamerule doMobSpawning false"); command("gamerule doDaylightCycle false"); command("companion spawn"); },
                () -> shown() != null && server(() -> companion() != null));
        add("companion is given torches", () -> command("companion give minecraft:torch 10"),
                () -> server(() -> companion().inventory.getItem(0).is(Items.TORCH)));
        add("right-click opens the companion GUI", ClientCheck::rightClickCompanion,
                () -> mc().screen instanceof dev.playertwo.mc.client.CompanionScreen && guiTab(0));
        add("Stay button", () -> clickGui(110, 120), () -> goal(Goal.Stay.class));
        add("Follow button", () -> clickGui(56, 120), () -> goal(Goal.Follow.class));
        add("ctrl+click marks the torch slot for restock", () -> { ctrl(true); click(CompanionMenu.BACKPACK, 0); ctrl(false); },
                () -> server(() -> companion().restock().at(0) != null && companion().restock().at(0).target() == 64));
        add("ctrl+click again unmarks it", () -> { ctrl(true); click(CompanionMenu.BACKPACK, 0); ctrl(false); },
                () -> server(() -> companion().restock().at(0) == null));
        add("marked again for the screenshot", () -> { ctrl(true); click(CompanionMenu.BACKPACK, 0); ctrl(false); },
                () -> server(() -> companion().restock().at(0) != null));
        add("Tasks tab", () -> tab(1), () -> guiTab(1));
        add("Status tab", () -> tab(2), () -> guiTab(2));
        add("Planner popup opens", () -> clickGui(142, 186),
                () -> mc().screen instanceof dev.playertwo.mc.client.CompanionScreen);
        add("Settings tab", () -> tab(3), () -> guiTab(3));
        add("back to Inventory tab", () -> tab(0), () -> guiTab(0));

        menu("jobs", 3, "Jobs");
        add("a job starts from its button", () -> click(0, 0), () -> mc().screen == null && !goal(Goal.Follow.class) && !goal(Goal.Stay.class));
        menu("jobs again", 3, "Jobs");
        add("right-click on a job makes a work order", () -> click(0, 1), () -> server(() -> WorldData.get(me().getServer()).orders(me().getUUID()).all().size() == 1));
        add("stay put", () -> { mc().setScreen(null); command("companion tell stay"); }, () -> goal(Goal.Stay.class));

        add("chests are placed", () -> {
            var c = shown().blockPosition();
            chest = c.offset(0, 0, 2);
            chest2 = c.offset(0, 0, -2);
            for (BlockPos p : new BlockPos[]{chest, chest2}) command("setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " minecraft:chest");
        }, () -> mc().level.getBlockState(chest2).is(net.minecraft.world.level.block.Blocks.CHEST));
        menu("orders", 4, "Orders");
        add("Mark container closes the menu", () -> click(50, 0), () -> mc().screen == null);
        add("shift-click marks the chest", () -> {
            command("tp @s " + (chest.getX() + 1.5) + " " + chest.getY() + " " + (chest.getZ() + 0.5));
            sneak(true);
        }, new BooleanSupplier() {
            private int waited;
            @Override public boolean getAsBoolean() {
                if (waited++ == 20) useBlock(chest);
                return waited > 20 && server(() -> WorldData.get(me().getServer()).storage(me().getUUID()).get(WorldData.spot(me().serverLevel(), chest))
                        .map(Storage.Chest::mark).orElse(Storage.Mark.NONE) == Storage.Mark.DEPOSIT);
            }
        });
        add("sneak released", () -> sneak(false), () -> !mc().player.isShiftKeyDown());
        menu("orders for linking", 4, "Orders");
        add("Mark destination closes the menu", () -> click(49, 0), () -> mc().screen == null);
        add("shift-click links the order", () -> {
            command("tp @s " + (chest2.getX() + 1.5) + " " + chest2.getY() + " " + (chest2.getZ() + 0.5));
            sneak(true);
        }, new BooleanSupplier() {
            private int waited;
            @Override public boolean getAsBoolean() {
                if (waited++ == 20) useBlock(chest2);
                return waited > 20 && server(() -> WorldData.get(me().getServer()).orders(me().getUUID()).last().map(o -> o.link() != null).orElse(false));
            }
        });
        add("sneak released again", () -> sneak(false), () -> !mc().player.isShiftKeyDown());

        menu("get", 2, "Get");
        add("picking an item asks for it", () -> click(0, 0), () -> mc().screen == null && goal(Goal.Obtain.class));

        boolean[] before = new boolean[1];
        menu("settings", 8, "Settings");
        add("a setting toggles", () -> { before[0] = SettingsStore.SETTINGS.autoLoot; click(1, 0); }, () -> server(() -> SettingsStore.SETTINGS.autoLoot) != before[0]);

        add("player is given dirt", () -> command("give @s minecraft:dirt 5"), () -> mc().player.getInventory().contains(new ItemStack(Items.DIRT)));
        menu("preferences", 7, "Preferences");
        add("clicking your item blacklists it", () -> {
            var s = (AbstractContainerScreen<?>) mc().screen;
            for (int i = 54; i < s.getMenu().slots.size(); i++) if (s.getMenu().slots.get(i).getItem().is(Items.DIRT)) { click(i, 0); return; }
        }, () -> server(() -> PrefsStore.PREFS.blacklist.contains("minecraft:dirt")));

        menu("status", 6, "Status");
        add("board game opens", () -> click(49, 0), () -> screenTitled("Five in a row"));
        add("a stone is placed and answered", () -> click(22, 0), () -> {
            var slots = ((AbstractContainerScreen<?>) mc().screen).getMenu().slots;
            return slots.get(22).getItem().is(Items.BLACK_CONCRETE) && slots.subList(0, 45).stream().anyMatch(s -> s.getItem().is(Items.WHITE_CONCRETE));
        });

        // JEI: hover an ingredient in its list beside the inventory and press the bound key
        add("inventory opens with JEI", () -> {
            mc().setScreen(null);
            command("companion tell stay");
            command("gamemode survival");
            command("clear @s");
        }, new BooleanSupplier() {
            private int waited;
            @Override public boolean getAsBoolean() {
                if (waited++ == 20) mc().setScreen(new InventoryScreen(mc().player));
                return waited > 60 && mc().screen instanceof InventoryScreen;
            }
        });
        add("the JEI key asks for the hovered item", () -> {}, new BooleanSupplier() {
            private int n;
            @Override public boolean getAsBoolean() {
                if (!asked.isEmpty()) return server(() -> companion().brain().goal() instanceof Goal.Obtain o && o.item().equals(asked));
                int width = mc().getWindow().getGuiScaledWidth(), height = mc().getWindow().getGuiScaledHeight();
                int across = (width / 4) / 18, down = (height - 60) / 18;
                if (n >= across * down) n = 0;
                ItemStack item = JeiAsk.hovered();
                if (!item.isEmpty()) {
                    asked = BuiltInRegistries.ITEM.getKey(item.getItem()).toString();
                    press(GLFW.GLFW_KEY_G);
                } else {
                    hover(width - 10 - 18 * (n % across), 30 + 18 * (n / across));
                    n++;
                }
                return false;
            }
        });

        // revival that has to be paid for
        add("companion dies and leaves a grave", () -> { mc().setScreen(null); command("kill @e[type=playertwo:companion]"); },
                () -> server(() -> companion() == null && !WorldData.get(me().getServer()).graves.isEmpty()));
        add("revival is refused without the price", () -> mc().player.connection.sendChat("p2 revive"), new BooleanSupplier() {
            private int waited;
            @Override public boolean getAsBoolean() { return waited++ > 60 && server(() -> companion() == null && !WorldData.get(me().getServer()).graves.isEmpty()); }
        });
        add("player gathers the price", () -> { command("give @s minecraft:gold_ingot 6"); command("give @s minecraft:iron_ingot 10"); },
                () -> carried(Items.GOLD_INGOT) == 6 && carried(Items.IRON_INGOT) == 10);
        add("paying brings the companion back", () -> mc().player.connection.sendChat("p2 revive"),
                () -> server(() -> companion() != null && WorldData.get(me().getServer()).graves.isEmpty())
                        && carried(Items.GOLD_INGOT) == 2 && carried(Items.IRON_INGOT) == 2);
        // Reviving once crashed the server some of the time, so do it over and over.
        for (int i = 2; i <= 25; i++) {
            add("death " + i, () -> command("kill @e[type=playertwo:companion]"),
                    () -> server(() -> companion() == null && !WorldData.get(me().getServer()).graves.isEmpty()));
            add("price " + i, () -> { command("clear @s"); command("give @s minecraft:gold_ingot 4"); command("give @s minecraft:iron_ingot 8"); },
                    () -> carried(Items.GOLD_INGOT) == 4 && carried(Items.IRON_INGOT) == 8);
            add("revival " + i, () -> mc().player.connection.sendChat("p2 revive"),
                    () -> server(() -> companion() != null && WorldData.get(me().getServer()).graves.isEmpty()));
        }
    }
}
