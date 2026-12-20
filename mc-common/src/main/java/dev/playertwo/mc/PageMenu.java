package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Settings;
import java.util.*;
import java.util.function.IntConsumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The pages behind the action menu, as vanilla chest menus (no client code, works with unmodified clients):
 * <ul>
 *   <li>Get: pick any obtainable item from a paged, grouped grid, or click one in your own inventory. Left click fetches the
 *       chosen amount, right click a stack.</li>
 *   <li>Preferences: the five lists. Click an entry to remove it (in Preferred, left click moves it up and right click removes).
 *       Add through the item grid or by clicking an item in your inventory.</li>
 *   <li>Settings: left click cycles forward, right click back.</li>
 * </ul>
 * The bottom row is the same everywhere: back, previous page, tabs, next page. Each player's last tab, group and amount are kept.
 */
final class PageMenu extends ChestMenu {
    enum Page { GET, LISTS, SETTINGS, JOBS, ORDERS, STATUS, GAME }

    private enum PList {
        BLACKLIST("Blacklist", Icons.BLACKLIST), WHITELIST("Whitelist", Icons.WHITELIST), PREFER("Preferred", Icons.PREFERRED),
        PREFER_RECIPE("Preferred recipes", Icons.RECIPE_PREFERRED), DISABLE_RECIPE("Disabled recipes", Icons.RECIPE_DISABLED),
        STOCK("Keep stocked", Icons.BACKPACK);
        final String label; final int icon;
        PList(String label, int icon) { this.label = label; this.icon = icon; }
        boolean recipes() { return this == PREFER_RECIPE || this == DISABLE_RECIPE; }
    }

    private enum Group {
        ALL("All", Items.CHEST), WOOD("Wood", Items.OAK_LOG), EARTH("Stone and earth", Items.STONE), ORES("Ores and metals", Items.IRON_INGOT),
        TOOLS("Tools and armour", Items.IRON_PICKAXE);
        final String label; final Item icon;
        Group(String label, Item icon) { this.label = label; this.icon = icon; }

        boolean has(String id, Item item) {
            String p = id.substring(id.indexOf(':') + 1);
            return switch (this) {
                case ALL -> true;
                case WOOD -> p.matches(".*(_log|_wood|_planks|_sapling|_stem|_hyphae)|stick|.*(oak|spruce|birch|jungle|acacia|cherry|mangrove|bamboo)_.*");
                case EARTH -> p.matches(".*(stone|dirt|sand|gravel|deepslate|andesite|diorite|granite|tuff|clay|mud|terracotta|netherrack|basalt|blackstone).*");
                case ORES -> p.matches(".*(_ore|_ingot|_nugget|_dust|_gem|_plate)|raw_.*|coal|charcoal|diamond|emerald|redstone|lapis_lazuli|quartz|amethyst_shard");
                case TOOLS -> new ItemStack(item).isDamageableItem();
            };
        }
    }

    private static final int CONTENT = 45, SLOTS = 54, BACK = 45, PREV = 46, TABS = 47, EXTRA = 52, NEXT = 53;
    private static final int[] AMOUNTS = {1, 8, 16, 32, 64, 128};

    private static final class Memory { PList list = PList.BLACKLIST; Group group = Group.ALL; int amount = 64; }
    private static final Map<UUID, Memory> MEMORY = new HashMap<>();

    private final SimpleContainer view;
    private final ServerPlayer player;
    private final CompanionEntity companion; // null when opened by command without one
    private final Page page;
    private final Memory memory;
    private final Map<Integer, IntConsumer> buttons = new HashMap<>();
    private boolean adding; // picking an item to add to the current list
    private int pageNo;

    private PageMenu(int id, net.minecraft.world.entity.player.Inventory inv, SimpleContainer view, ServerPlayer player, CompanionEntity companion, Page page) {
        super(MenuType.GENERIC_9x6, id, inv, view, 6);
        this.view = view; this.player = player; this.companion = companion; this.page = page;
        this.memory = MEMORY.computeIfAbsent(player.getUUID(), u -> new Memory());
        refresh();
    }

    static void open(ServerPlayer p, CompanionEntity c, Page page) {
        String title = switch (page) { case GET -> "Get"; case LISTS -> "Preferences"; case SETTINGS -> "Settings"; case JOBS -> "Jobs"; case ORDERS -> "Orders"; case STATUS -> "Status"; case GAME -> "Five in a row"; };
        p.openMenu(new SimpleMenuProvider((id, inv, pl) -> new PageMenu(id, inv, new SimpleContainer(SLOTS), p, c, page), Component.literal(title)));
    }

    private boolean mayConfigure() { return player.hasPermissions(2) || player.server.isSingleplayerOwner(player.getGameProfile()); }

    private void button(int slot, ItemStack icon, String label, IntConsumer onClick) {
        view.setItem(slot, label == null ? icon : Compat.named(icon, Component.literal(label)));
        buttons.put(slot, onClick);
    }

    private void refresh() {
        view.clearContent();
        buttons.clear();
        for (int i = CONTENT; i < SLOTS; i++) view.setItem(i, Compat.named(new ItemStack(Items.GRAY_STAINED_GLASS_PANE), Component.literal(" ")));
        button(BACK, new ItemStack(Items.BARRIER), "Back", b -> back());
        if (companion == null && (page == Page.JOBS || page == Page.ORDERS || page == Page.STATUS || page == Page.GAME)) { broadcastChanges(); return; }
        if (page == Page.SETTINGS) settings();
        else if (page == Page.JOBS) jobs();
        else if (page == Page.ORDERS) orders();
        else if (page == Page.STATUS) status();
        else if (page == Page.GAME) game();
        else if (page == Page.GET || adding) picker();
        else list();
        broadcastChanges();
    }

    private void back() {
        if (adding) { adding = false; pageNo = 0; refresh(); }
        else if (companion != null && companion.isAlive()) ActionMenu.open(player, companion);
        else player.closeContainer();
    }

    private <T> List<T> paged(List<T> all) {
        int pages = Math.max(1, (all.size() + CONTENT - 1) / CONTENT);
        pageNo = Math.floorMod(pageNo, pages); // wraps both ways
        if (pages > 1) {
            button(PREV, new ItemStack(Items.ARROW), "Previous (" + (pageNo + 1) + "/" + pages + ")", b -> { pageNo--; refresh(); });
            button(NEXT, new ItemStack(Items.ARROW), "Next (" + (pageNo + 1) + "/" + pages + ")", b -> { pageNo++; refresh(); });
        }
        return all.subList(pageNo * CONTENT, Math.min(all.size(), (pageNo + 1) * CONTENT));
    }

    // ---- item grid ------------------------------------------------------------------------

    private void picker() {
        List<String> ids = new ArrayList<>();
        for (String id : KnowledgeLoader.ITEM_IDS) {
            if (!adding && KnowledgeLoader.KNOWLEDGE.recipesFor(id).isEmpty() && KnowledgeLoader.KNOWLEDGE.sourcesFor(id).isEmpty()) continue;
            Item item = BuiltInRegistries.ITEM.get(Compat.id(id));
            if (item != Items.AIR && memory.group.has(id, item)) ids.add(id);
        }
        List<String> shown = paged(ids);
        for (int i = 0; i < shown.size(); i++) {
            String id = shown.get(i);
            button(i, new ItemStack(BuiltInRegistries.ITEM.get(Compat.id(id))), null, b -> picked(id, b));
        }
        Group[] groups = Group.values();
        for (int i = 0; i < groups.length; i++) {
            Group g = groups[i];
            button(TABS + i, new ItemStack(g.icon), (g == memory.group ? "> " : "") + g.label, b -> { memory.group = g; pageNo = 0; refresh(); });
        }
        if (!adding) button(EXTRA, new ItemStack(Items.HOPPER), "Amount: " + memory.amount, b -> {
            int i = 0;
            while (i < AMOUNTS.length - 1 && AMOUNTS[i] != memory.amount) i++;
            memory.amount = AMOUNTS[Math.floorMod(i + (b == 1 ? -1 : 1), AMOUNTS.length)];
            refresh();
        });
    }

    private void picked(String id, int mouseButton) {
        if (adding) {
            if (memory.list == PList.STOCK) {
                var data = WorldData.get(player.getServer());
                data.storage(owner()).keep(id, 16);
                data.changed();
                adding = false; pageNo = 0; refresh();
                return;
            }
            var coll = collection();
            if (memory.list.recipes()) { for (var r : KnowledgeLoader.KNOWLEDGE.recipesFor(id)) if (!coll.contains(r.id())) coll.add(r.id()); }
            else if (!coll.contains(id)) coll.add(id);
            PrefsStore.save();
            adding = false; pageNo = 0; refresh();
            return;
        }
        if (page != Page.GET || companion == null || !companion.isAlive()) return;
        int n = mouseButton == 1 ? new ItemStack(BuiltInRegistries.ITEM.get(Compat.id(id))).getMaxStackSize() : memory.amount;
        // "Get 64" means 64 more than it already carries.
        companion.brain().setGoal(new Goal.Obtain(id, companion.body().inventory().getOrDefault(id, 0) + n));
        player.sendSystemMessage(Component.literal("<" + companion.getName().getString() + "> On it: " + n + " x " + id + "."));
        player.closeContainer();
    }

    // ---- preference lists -----------------------------------------------------------------

    private Collection<String> collection() {
        var p = PrefsStore.PREFS;
        return switch (memory.list) {
            case BLACKLIST -> p.blacklist; case WHITELIST -> p.whitelist; case PREFER -> p.preferred;
            case PREFER_RECIPE -> p.preferredRecipes; case DISABLE_RECIPE -> p.disabledRecipes; case STOCK -> new ArrayList<>();
        };
    }

    /** Whose storage memory the stock rules belong to. */
    private UUID owner() { return companion != null ? companion.ownerId() : player.getUUID(); }

    /** What the companion keeps on hand while idle: left click asks for more, right click drops the rule. */
    private void stock() {
        var data = WorldData.get(player.getServer());
        var storage = data.storage(owner());
        var shown = paged(new ArrayList<>(storage.stockRules().entrySet()));
        for (int i = 0; i < shown.size(); i++) {
            String id = shown.get(i).getKey();
            int n = shown.get(i).getValue();
            Item item = BuiltInRegistries.ITEM.get(Compat.id(id));
            button(i, new ItemStack(item), id + " x " + n, b -> {
                storage.keep(id, b == 1 ? 0 : n >= 256 ? 1 : n < 16 ? 16 : n * 2);
                data.changed(); refresh();
            });
        }
    }

    private void list() {
        if (memory.list == PList.STOCK) { stock(); tabs(); button(EXTRA, new ItemStack(Items.LIME_DYE), "Add", b -> { adding = true; pageNo = 0; refresh(); }); return; }
        List<String> entries = new ArrayList<>(collection());
        List<String> shown = paged(entries);
        for (int i = 0; i < shown.size(); i++) {
            String token = shown.get(i);
            var rl = net.minecraft.resources.ResourceLocation.tryParse(token);
            Item item = rl != null && BuiltInRegistries.ITEM.containsKey(rl) ? BuiltInRegistries.ITEM.get(rl) : Items.PAPER;
            button(i, new ItemStack(item), token, b -> {
                if (memory.list == PList.PREFER && b == 0) {
                    var order = PrefsStore.PREFS.preferred;
                    int at = order.indexOf(token);
                    if (at > 0) Collections.swap(order, at, at - 1);
                } else collection().remove(token);
                PrefsStore.save(); refresh();
            });
        }
        tabs();
    }

    private void tabs() {
        PList[] lists = PList.values();
        for (int i = 0; i < lists.length; i++) {
            PList l = lists[i];
            button(TABS + i, Icons.stack(l.icon), (l == memory.list ? "> " : "") + l.label, b -> { memory.list = l; pageNo = 0; refresh(); });
        }
        button(EXTRA, new ItemStack(Items.LIME_DYE), "Add", b -> { adding = true; pageNo = 0; refresh(); });
    }

    // ---- settings ---------------------------------------------------------------------------

    private void settings() {
        Settings s = SettingsStore.SETTINGS;
        setting(0, Icons.stack(Icons.AUTONOMY), "Autonomy: " + s.autonomy.name().toLowerCase(Locale.ROOT).replace('_', ' '), b -> {
            var v = Settings.Autonomy.values();
            s.autonomy = v[Math.floorMod(s.autonomy.ordinal() + (b == 1 ? -1 : 1), v.length)];
        });
        setting(1, Icons.stack(Icons.LOOT), "Auto-loot: " + onOff(s.autoLoot), b -> s.autoLoot = !s.autoLoot);
        setting(2, new ItemStack(Items.ENDER_PEARL), "Teleport: " + onOff(s.teleport), b -> s.teleport = !s.teleport);
        int side = s.flattenRadius * 2 + 1;
        setting(3, new ItemStack(Items.IRON_SHOVEL), "Flatten area: " + side + " x " + side, b -> s.flattenRadius = 1 + Math.floorMod(s.flattenRadius - 1 + (b == 1 ? -1 : 1), 16));
        setting(4, new ItemStack(Items.BOOK), "Debug log: " + onOff(s.debug), b -> s.debug = !s.debug);
        setting(5, new ItemStack(Items.IRON_AXE), "Instant felling: " + onOff(s.instantFelling), b -> s.instantFelling = !s.instantFelling);
    }

    private static String onOff(boolean on) { return on ? "on" : "off"; }

    private void setting(int slot, ItemStack icon, String label, IntConsumer change) {
        button(slot, icon, label, b -> {
            if (!mayConfigure()) return;
            change.accept(b);
            SettingsStore.save(); refresh();
        });
    }

    // ---- jobs, orders, status, games -----------------------------------------------------------

    private static Item jobIcon(String job) {
        return switch (job) {
            case "farm" -> Items.WHEAT; case "trees" -> Items.OAK_SAPLING; case "sugarcane" -> Items.SUGAR_CANE; case "melon" -> Items.MELON_SLICE;
            case "cocoa" -> Items.COCOA_BEANS; case "honey" -> Items.HONEYCOMB; case "grass" -> Items.GRASS_BLOCK; case "snow" -> Items.SNOWBALL;
            case "amethyst" -> Items.AMETHYST_SHARD; case "fish" -> Items.FISHING_ROD; case "break" -> Items.IRON_PICKAXE; case "use" -> Items.LEVER;
            case "shear" -> Items.SHEARS; case "milk" -> Items.MILK_BUCKET; case "breed" -> Items.EGG; case "butcher" -> Items.PORKCHOP;
            case "collect" -> Items.HOPPER; case "torch" -> Items.TORCH; case "extinguish" -> Items.WATER_BUCKET; case "guard" -> Items.SHIELD;
            case "fill" -> Items.BUCKET; case "empty" -> Items.BARREL; case "provide" -> Items.CHEST; case "keep" -> Items.ITEM_FRAME;
            case "haul" -> Items.MINECART; case "sort" -> Items.COMPARATOR; case "brew" -> Items.BREWING_STAND; case "refuel" -> Items.COAL; default -> Items.PAPER;
        };
    }

    private static String title(String word) { return Character.toUpperCase(word.charAt(0)) + word.substring(1); }

    private void tell(String message) { player.sendSystemMessage(Component.literal("<" + companion.getName().getString() + "> " + message)); }

    private void start(dev.playertwo.core.brain.Goal g) {
        companion.brain().setGoal(g);
        tell(CompanionChat.describe(g));
        player.closeContainer();
    }

    private void mark(CompanionEntity.Marking what) {
        companion.awaitMark(player, what);
        player.closeContainer();
        tell(switch (what) {
            case FLATTEN -> "Shift+right-click the level to flatten to.";
            case LINK -> "Shift+right-click where the last order should take things.";
            case CONTAINER -> "Shift+right-click a container.";
        });
    }

    private void jobs() {
        var all = dev.playertwo.core.work.Jobs.ALL;
        for (int i = 0; i < all.size(); i++) {
            String job = all.get(i);
            button(i, new ItemStack(jobIcon(job)), title(job), b -> {
                if (b == 1) {
                    var data = WorldData.get(player.getServer());
                    var o = data.orders(companion.ownerId()).add(job, WorldData.spot(player.serverLevel(), player.blockPosition()), dev.playertwo.core.brain.CommandParser.DEFAULT_RADIUS);
                    data.changed();
                    tell("Order " + o.describe() + ".");
                    start(new dev.playertwo.core.brain.Goal.Duty());
                } else if (job.equals("farm")) start(new dev.playertwo.core.brain.Goal.Farm());
                else if (job.equals("refuel")) start(new dev.playertwo.core.brain.Goal.Refuel());
                else start(new dev.playertwo.core.brain.Goal.Job(job, dev.playertwo.core.brain.CommandParser.DEFAULT_RADIUS));
            });
        }
        button(36, new ItemStack(Items.IRON_SHOVEL), "Flatten", b -> mark(CompanionEntity.Marking.FLATTEN));
        button(37, new ItemStack(Items.SPYGLASS), "Check containers", b -> start(new dev.playertwo.core.brain.Goal.Scan()));
    }

    private void orders() {
        var data = WorldData.get(player.getServer());
        var orders = data.orders(companion.ownerId());
        var shown = paged(new ArrayList<>(orders.all()));
        for (int i = 0; i < shown.size(); i++) {
            var o = shown.get(i);
            button(i, new ItemStack(jobIcon(o.job())), o.describe(), b -> {
                if (b == 1) orders.remove(o.id());
                else orders.put(o.withPriority(o.priority() >= dev.playertwo.core.work.Order.MAX_PRIORITY ? dev.playertwo.core.work.Order.MIN_PRIORITY : o.priority() + 1));
                data.changed(); refresh();
            });
        }
        var brain = companion.brain();
        button(TABS, new ItemStack(Items.CLOCK), "Schedule: " + brain.schedule().name().toLowerCase(Locale.ROOT), b -> {
            var v = dev.playertwo.core.work.Schedule.values();
            brain.schedule(v[(brain.schedule().ordinal() + 1) % v.length]);
            refresh();
        });
        button(TABS + 1, new ItemStack(Items.BELL), "Start work", b -> start(new dev.playertwo.core.brain.Goal.Duty()));
        button(TABS + 2, new ItemStack(Items.OAK_SIGN), "Mark destination", b -> mark(CompanionEntity.Marking.LINK));
        button(TABS + 3, new ItemStack(Items.CHEST), "Mark container", b -> mark(CompanionEntity.Marking.CONTAINER));
    }

    private void status() {
        var brain = companion.brain();
        var p = companion.progress();
        int i = 0;
        view.setItem(i++, Compat.named(new ItemStack(Items.APPLE), Component.literal("Health " + (int) companion.getHealth() + " / " + (int) companion.getMaxHealth())));
        view.setItem(i++, Compat.named(new ItemStack(Items.EXPERIENCE_BOTTLE, Math.max(1, Math.min(64, companion.experience().level()))),
                Component.literal("Experience level " + companion.experience().level())));
        view.setItem(i++, Compat.named(new ItemStack(Items.COMPASS), Component.literal(CompanionChat.describe(brain.goal()))));
        for (var g : brain.queued()) if (i < 9) view.setItem(i++, Compat.named(new ItemStack(Items.MAP), Component.literal("Then: " + CompanionChat.describe(g))));
        String trouble = brain.problem().isEmpty() ? companion.body().problem() : brain.problem();
        if (!trouble.isEmpty() && i < 9) view.setItem(i, Compat.named(new ItemStack(Items.REDSTONE_TORCH), Component.literal(trouble)));
        i = 9;
        Item[] statIcons = {Items.GOLDEN_APPLE, Items.IRON_SWORD, Items.IRON_CHESTPLATE, Items.FEATHER, Items.CHEST, Items.ANVIL};
        for (var s : dev.playertwo.core.progress.Progress.Stat.values()) {
            ItemStack icon = new ItemStack(statIcons[s.ordinal()]);
            icon.setCount(Math.max(1, p.level(s)));
            view.setItem(i++, Compat.named(icon, Component.literal(title(s.name().toLowerCase(Locale.ROOT)) + " " + p.level(s))));
        }
        view.setItem(i, Compat.named(new ItemStack(Items.POPPY, Math.max(1, p.bond())), Component.literal("Bond " + p.bond())));
        i = 18;
        for (String skill : p.skillNames()) view.setItem(i++, Compat.named(new ItemStack(Items.EXPERIENCE_BOTTLE, Math.max(1, p.skill(skill))), Component.literal(title(skill) + " " + p.skill(skill))));
        button(TABS, new ItemStack(Items.NAME_TAG), "Role: " + companion.role().name().toLowerCase(Locale.ROOT), b -> {
            var v = CompanionEntity.Role.values();
            companion.role(v[(companion.role().ordinal() + 1) % v.length]);
            refresh();
        });
        button(TABS + 1, new ItemStack(Items.LEATHER_CHESTPLATE), "Skin: " + (companion.skin() == 0 ? "auto" : companion.skin()), b -> {
            companion.setSkin(Math.floorMod(companion.skin() + (b == 1 ? -1 : 1), 17));
            refresh();
        });
        button(TABS + 2, new ItemStack(Items.TARGET), "Five in a row", b -> open(player, companion, Page.GAME));
    }

    private static final Map<UUID, dev.playertwo.core.game.FiveInRow> GAMES = new HashMap<>();

    private void game() {
        var game = GAMES.computeIfAbsent(player.getUUID(), u -> new dev.playertwo.core.game.FiveInRow());
        for (int i = 0; i < CONTENT; i++) {
            int cell = i;
            Item stone = game.at(i) == 1 ? Items.BLACK_CONCRETE : game.at(i) == 2 ? Items.WHITE_CONCRETE : Items.LIGHT_GRAY_STAINED_GLASS_PANE;
            button(i, new ItemStack(stone), " ", b -> {
                if (game.play(cell) && game.over()) {
                    tell(game.winner() == 1 ? "You win!" : game.winner() == 2 ? "Five in a row. I win!" : "A draw.");
                    companion.progress().befriend(20);
                }
                refresh();
            });
        }
        button(TABS, new ItemStack(Items.PAPER), "New game", b -> { GAMES.remove(player.getUUID()); refresh(); });
    }

    // ---- input ------------------------------------------------------------------------------

    /** Nothing ever moves in or out: clicks are button presses, and a click on your own inventory picks that item. */
    @Override
    public void clicked(int slot, int mouseButton, ClickType type, Player who) {
        if (slot < 0 || type != ClickType.PICKUP && type != ClickType.QUICK_MOVE) return;
        if (slot < SLOTS) {
            IntConsumer b = buttons.get(slot);
            if (b != null) b.accept(mouseButton);
            return;
        }
        if (slot >= slots.size() || page != Page.GET && page != Page.LISTS) return;
        ItemStack s = slots.get(slot).getItem();
        if (s.isEmpty()) return;
        String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
        if (page == Page.LISTS) adding = true;
        picked(id, mouseButton);
    }

    @Override
    public ItemStack quickMoveStack(Player who, int slot) { return ItemStack.EMPTY; }
}
