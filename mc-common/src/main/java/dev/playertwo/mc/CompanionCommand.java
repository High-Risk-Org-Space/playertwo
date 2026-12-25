package dev.playertwo.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.playertwo.core.plan.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** /companion plan <item> [count] and /companion debug: inspect what the companion would do, from live game data. */
final class CompanionCommand {
    private CompanionCommand() {}

    static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("companion")
                .then(Commands.literal("plan")
                        .then(Commands.argument("item", ResourceLocationArgument.id())
                                .executes(c -> plan(c.getSource(), ResourceLocationArgument.getId(c, "item").toString(), 1))
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 4096))
                                        .executes(c -> plan(c.getSource(), ResourceLocationArgument.getId(c, "item").toString(),
                                                IntegerArgumentType.getInteger(c, "count"))))))
                .then(prefCommands())
                .then(Commands.literal("reportfolder").requires(CompanionCommand::isPrivileged)
                        .executes(c -> ReportCommand.openFolder(c.getSource())))
                // someone else's server only sends reports for its operators
                .then(Commands.literal("report").requires(CompanionCommand::isPrivileged)
                        .executes(c -> ReportCommand.run(c.getSource(), ""))
                        .then(Commands.argument("message", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .executes(c -> ReportCommand.run(c.getSource(), com.mojang.brigadier.arguments.StringArgumentType.getString(c, "message")))))
                .then(Commands.literal("telemetry").requires(CompanionCommand::isPrivileged)
                        .executes(c -> telemetry(c.getSource(), null))
                        .then(Commands.literal("on").executes(c -> telemetry(c.getSource(), true)))
                        .then(Commands.literal("off").executes(c -> telemetry(c.getSource(), false))))
                .then(Commands.literal("spawn").executes(c -> {
                    var src = c.getSource();
                    var owner = src.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp ? sp : null;
                    var pos = owner != null ? owner.blockPosition() : BlockPos.containing(src.getPosition()); // console: world spawn, or wherever /execute positioned says
                    if (owner != null && CompanionSpawner.atLimit(owner)) { src.sendFailure(Component.literal("You have as many companions as are allowed (" + SettingsStore.SETTINGS.maxCompanions + ").")); return 0; }
                    var e = CompanionSpawner.spawn(src.getLevel(), pos, owner);
                    src.sendSuccess(() -> Component.literal(e == null ? "Couldn't spawn." : "Spawned at " + pos.toShortString()), false);
                    return e == null ? 0 : 1;
                }))
                // Test harness only: a connection-less fake owner player, so follow/come scenarios have someone to follow.
                .then(Commands.literal("testowner").requires(src -> src.hasPermission(2) && TickSprint.testMode())
                        .then(Commands.literal("bind").executes(c -> testOwner(c.getSource(), true)))
                        .then(Commands.literal("move").executes(c -> testOwner(c.getSource(), false))))
                // Operator removal without death: /kill is a player-like death now, so a killed
                // companion respawns at spawn, retrieves its things and resumes idle chores --
                // which harvested the next scenario arena's tree before its companion spawned
                // (outcomes run 50898733643, iron/diamond). Dismiss discards, no respawn.
                .then(Commands.literal("dismiss").requires(src -> src.hasPermission(2)).executes(c -> {
                    int n = dismissAll(c.getSource());
                    c.getSource().sendSuccess(() -> Component.literal("Dismissed " + n + " companion(s)."), false);
                    return n;
                }))
                // Test harness only: parallel scenarios share one world, so clearing one arena must not dismiss the others.
                .then(Commands.literal("dismissnearest").requires(src -> src.hasPermission(2) && TickSprint.testMode()).executes(c -> {
                    var target = nearest(c.getSource());
                    // Only a companion inside this plot (within 256 blocks): the nearest one anywhere may belong to another parallel plot.
                    if (target != null && target.position().distanceToSqr(c.getSource().getPosition()) > 256 * 256) target = null;
                    if (target == null) { c.getSource().sendFailure(Component.literal("No companion.")); return 0; }
                    dismissOne(target);
                    final String dismissedName = target.getName().getString();
                    c.getSource().sendSuccess(() -> Component.literal("Dismissed " + dismissedName + "."), false);
                    return 1;
                }))
                .then(Commands.literal("tell").then(Commands.argument("text", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                        .executes(c -> {
                            var src = c.getSource();
                            String text = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "text");
                            CompanionEntity target = src.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp
                                    ? CompanionChat.companionOf(sp).orElse(null)
                                    : nearest(src);
                            java.util.function.Consumer<String> out = m -> src.sendSuccess(() -> Component.literal(m), false);
                            var addressed = dev.playertwo.core.brain.Address.parse(text);
                            if (addressed.isPresent()) {
                                CompanionChat.deliver(src.getServer(), src.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp ? sp : null,
                                        addressed.get(), target, out);
                                return 1;
                            }
                            String reply = CompanionChat.apply(src.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp ? sp : null, target, text, out);
                            out.accept(reply == null ? "ok" : reply);
                            return 1;
                        })))
                .then(Commands.literal("give").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("item", ResourceLocationArgument.id())
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 2304))
                                        .executes(c -> give(c, null))
                                        // A filled container (a Tech Reborn cell of oil) is the same
                                        // item id as the empty one; the fluid says which.
                                        .then(Commands.argument("fluid", com.mojang.brigadier.arguments.StringArgumentType.string())
                                                .executes(c -> give(c, com.mojang.brigadier.arguments.StringArgumentType.getString(c, "fluid")))))))
                .then(Commands.literal("xp").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("levels", IntegerArgumentType.integer(-100, 100)).executes(c -> {
                            var target = nearest(c.getSource());
                            if (target == null) { c.getSource().sendFailure(Component.literal("No companion.")); return 0; }
                            int n = IntegerArgumentType.getInteger(c, "levels");
                            target.experience().addLevels(n);
                            c.getSource().sendSuccess(() -> Component.literal(
                                    target.getName().getString() + " is level " + target.experience().level()), false);
                            return 1;
                        })))
                .then(Commands.literal("hunger").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("food", IntegerArgumentType.integer(0, 20)).executes(c -> {
                            var target = nearest(c.getSource());
                            if (target == null) { c.getSource().sendFailure(Component.literal("No companion.")); return 0; }
                            target.setHunger(IntegerArgumentType.getInteger(c, "food"));
                            c.getSource().sendSuccess(() -> Component.literal(
                                    target.getName().getString() + " hunger " + target.hunger().food() + "/20"), false);
                            return 1;
                        })))
                .then(Commands.literal("flatten").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("level", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos()).executes(c -> {
                            var target = nearest(c.getSource());
                            if (target == null) { c.getSource().sendFailure(Component.literal("No companion.")); return 0; }
                            target.body().flattenAt(net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(c, "level"));
                            target.brain().setGoal(new dev.playertwo.core.brain.Goal.Flatten());
                            return 1;
                        })))
                .then(Commands.literal("menu").executes(c -> {
                    if (!(c.getSource().getEntity() instanceof net.minecraft.server.level.ServerPlayer sp)) return 0;
                    var mine = CompanionChat.companionOf(sp);
                    if (mine.isPresent()) Platform.openGui(sp, mine.get()); else PageMenu.open(sp, null, PageMenu.Page.LISTS);
                    return 1;
                }))
                // Same marking as ctrl+click in the GUI, for keyboards/scripts: restock <backpack slot> [target]
                .then(Commands.literal("restock")
                        .then(Commands.argument("slot", IntegerArgumentType.integer(0, 44)).executes(c -> restock(c.getSource(),
                                IntegerArgumentType.getInteger(c, "slot"), 0))
                                .then(Commands.argument("target", IntegerArgumentType.integer(0, 64)).executes(c -> restock(c.getSource(),
                                        IntegerArgumentType.getInteger(c, "slot"), IntegerArgumentType.getInteger(c, "target"))))))
                // Player-assigned POIs: stand where the mine/farm/ranch/base should be.
                // /companion poi <kind> [name] | list | clear <kind> [name]
                .then(Commands.literal("poi")
                        .then(Commands.literal("list").executes(c -> poi(c.getSource(), "list", null, null)))
                        .then(Commands.literal("clear")
                                .then(Commands.argument("kind", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .executes(c -> poi(c.getSource(), "clear",
                                                com.mojang.brigadier.arguments.StringArgumentType.getString(c, "kind"), null))
                                        .then(Commands.argument("name", com.mojang.brigadier.arguments.StringArgumentType.word())
                                                .executes(c -> poi(c.getSource(), "clear",
                                                        com.mojang.brigadier.arguments.StringArgumentType.getString(c, "kind"),
                                                        com.mojang.brigadier.arguments.StringArgumentType.getString(c, "name"))))))
                        .then(Commands.argument("kind", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(c -> poi(c.getSource(), "set",
                                        com.mojang.brigadier.arguments.StringArgumentType.getString(c, "kind"), "main"))
                                .then(Commands.argument("name", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .executes(c -> poi(c.getSource(), "set",
                                                com.mojang.brigadier.arguments.StringArgumentType.getString(c, "kind"),
                                                com.mojang.brigadier.arguments.StringArgumentType.getString(c, "name"))))))
                .then(Commands.literal("revive").requires(src -> src.hasPermission(2)).executes(c -> {
                    var src = c.getSource();
                    String said = Graves.reviveHere(src.getLevel(), BlockPos.containing(src.getPosition()));
                    src.sendSuccess(() -> Component.literal(said), false);
                    return 1;
                }))
                .then(Commands.literal("status").executes(c -> {
                    var src = c.getSource();
                    var companions = visibleCompanions(src);
                    if (companions.isEmpty()) {
                        src.sendSuccess(() -> Component.literal(isPrivileged(src)
                                ? "No companions in this level."
                                : "You have no companions in this level."), false);
                        return 0;
                    }
                    for (var e : companions) {
                        var inv = e.body().inventory();
                        src.sendSuccess(() -> Component.literal(e.getName().getString() + " @ " + e.blockPosition().toShortString()
                                + " goal=" + e.brain().goal() + (e.brain().idleDriven() ? " (idle chore)" : "") + " inv=" + inv
                                + " xp=" + e.experience().level() + " | " + e.body().debug()), false);
                    }
                    return 1;
                }))
                .then(Commands.literal("why").then(Commands.argument("item", ResourceLocationArgument.id()).executes(c -> {
                    // Everything the companion knows about getting an item: recipes and raw sources.
                    String id = ResourceLocationArgument.getId(c, "item").toString();
                    var k = KnowledgeLoader.KNOWLEDGE;
                    c.getSource().sendSuccess(() -> Component.literal(id + ": " + k.recipesFor(id).size() + " recipes, " + k.sourcesFor(id).size() + " sources"), false);
                    k.recipesFor(id).stream().limit(8).forEach(r -> c.getSource().sendSuccess(() -> Component.literal(" recipe " + r.id() + " [" + r.type() + "]"), false));
                    k.sourcesFor(id).stream().limit(8).forEach(r -> c.getSource().sendSuccess(() -> Component.literal(" source " + r), false));
                    return 1;
                })))
                .then(Commands.literal("export_items").requires(src -> src.hasPermission(2)).executes(c -> {
                    // Item ids of this exact modpack, as training/eval vocabulary for a local model (tools/microllm).
                    try {
                        var f = Platform.configDir().resolve("playertwo").resolve("items.txt");
                        java.nio.file.Files.createDirectories(f.getParent());
                        java.nio.file.Files.write(f, KnowledgeLoader.ITEM_IDS);
                        c.getSource().sendSuccess(() -> Component.literal("Wrote " + KnowledgeLoader.ITEM_IDS.size() + " item ids to " + f), false);
                        return 1;
                    } catch (Exception e) { c.getSource().sendFailure(Component.literal(e.toString())); return 0; }
                }))
                .then(Commands.literal("perception").requires(src -> src.hasPermission(2)).executes(c -> {
                    // Exhaustive order-name check over the live registries (docs/order-name-perception-spec.md).
                    KnowledgeLoader.loadDisplayNames();
                    var report = dev.playertwo.core.brain.PerceptionCheck.check(KnowledgeLoader.parser(), KnowledgeLoader.DISPLAY_NAMES, KnowledgeLoader.ITEM_IDS);
                    KnowledgeLoader.LOG.info("{}", report.summary());
                    report.unresolved().forEach(u -> KnowledgeLoader.LOG.info("PERCEPTION unresolved {}", u));
                    report.wrongId().forEach(u -> KnowledgeLoader.LOG.info("PERCEPTION wrongId {}", u));
                    report.ambiguous().forEach((n, ids) -> KnowledgeLoader.LOG.info("PERCEPTION ambiguous '{}' {}", n, ids));
                    report.noDisplayName().forEach(u -> KnowledgeLoader.LOG.info("PERCEPTION noDisplayName {}", u));
                    c.getSource().sendSuccess(() -> Component.literal(report.summary()), false);
                    return report.pass() ? 1 : 0;
                }))
                .then(Commands.literal("felling").requires(src -> src.hasPermission(2))
                        .then(Commands.literal("instant").executes(c -> setFelling(c.getSource(), true)))
                        .then(Commands.literal("logs").executes(c -> setFelling(c.getSource(), false))))
                .then(Commands.literal("debug").executes(c -> debug(c.getSource()))
                        .then(Commands.literal("on").requires(src -> src.hasPermission(2)).executes(c -> setDebug(c.getSource(), true)))
                        .then(Commands.literal("off").requires(src -> src.hasPermission(2)).executes(c -> setDebug(c.getSource(), false)))
                        .then(Commands.literal("trace").requires(CompanionCommand::isPrivileged).executes(c -> {
                            DebugLog.tail(25).forEach(l -> c.getSource().sendSuccess(() -> Component.literal(l), false));
                            return 1;
                        }))
                        .then(Commands.literal("events").executes(c -> {
                            var src = c.getSource();
                            var companions = visibleCompanions(src);
                            if (companions.isEmpty()) {
                                src.sendSuccess(() -> Component.literal("No companions in this level."), false);
                                return 0;
                            }
                            for (var e : companions) {
                                src.sendSuccess(() -> Component.literal(e.getName().getString() + " recent events:"), false);
                                e.body().recentEvents(60).forEach(l ->
                                        src.sendSuccess(() -> Component.literal("event " + l), false));
                            }
                            return 1;
                        }))
                        .then(Commands.literal("dump").executes(c -> {
                            var src = c.getSource();
                            var companions = visibleCompanions(src);
                            if (companions.isEmpty()) {
                                src.sendSuccess(() -> Component.literal("No companions in this level."), false);
                                return 0;
                            }
                            for (var e : companions) {
                                src.sendSuccess(() -> Component.literal(e.getName().getString() + " failure dump:"), false);
                                e.body().failureDumpLines().forEach(l ->
                                        src.sendSuccess(() -> Component.literal(l), false));
                            }
                            return 1;
                        }))
                        .then(Commands.literal("snapshot").executes(c -> {
                            var src = c.getSource();
                            var companions = visibleCompanions(src);
                            if (companions.isEmpty()) {
                                src.sendSuccess(() -> Component.literal(isPrivileged(src)
                                        ? "No companions in this level."
                                        : "You have no companions in this level."), false);
                                return 0;
                            }
                            for (var e : companions)
                                src.sendSuccess(() -> Component.literal(e.getName().getString() + ": " + e.body().debugSnapshot()), false);
                            return 1;
                        }))));
    }

    /** /companion pref <blacklist|whitelist|prefer|prefer_recipe|disable_recipe> <add|remove> <value> | list */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> prefCommands() {
        var root = Commands.literal("pref");
        var p = PrefsStore.PREFS;
        record L(String name, java.util.Collection<String> set) {}
        for (L l : java.util.List.of(new L("blacklist", p.blacklist), new L("whitelist", p.whitelist), new L("prefer", p.preferred),
                new L("prefer_recipe", p.preferredRecipes), new L("disable_recipe", p.disabledRecipes))) {
            root.then(Commands.literal(l.name())
                    .then(Commands.literal("add").then(Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                            .executes(c -> { String v = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "value");
                                if (!l.set().contains(v)) l.set().add(v);
                                PrefsStore.save(); c.getSource().sendSuccess(() -> Component.literal(l.name() + " += " + v), false); return 1; })))
                    .then(Commands.literal("remove").then(Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                            .executes(c -> { String v = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "value");
                                boolean had = l.set().remove(v);
                                PrefsStore.save(); c.getSource().sendSuccess(() -> Component.literal(l.name() + " -= " + v + (had ? "" : " (wasn't set)")), false); return 1; })))
                    .then(Commands.literal("list").executes(c -> { c.getSource().sendSuccess(() -> Component.literal(l.name() + ": " + l.set()), false); return 1; })));
        }
        return root;
    }

    /** Toggle/set a restock mark on a backpack slot; target 0 toggles (default full stack, 1 for tools). */
    private static int restock(CommandSourceStack src, int slot, int target) {
        var target0 = nearest(src);
        if (target0 == null) { src.sendFailure(Component.literal("No companion.")); return 0; }
        ItemStack in = target0.inventory.getItem(slot);
        var marks = target0.restock();
        if (target > 0) {
            String item = marks.at(slot) != null ? marks.at(slot).item()
                    : in.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(in.getItem()).toString();
            if (item.isEmpty()) { src.sendFailure(Component.literal("Slot " + slot + " is empty; nothing to restock.")); return 0; }
            marks.set(slot, item, target);
        } else if (!marks.toggle(slot, in.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(in.getItem()).toString(),
                in.isEmpty() ? 64 : in.getMaxStackSize())) {
            src.sendSuccess(() -> Component.literal("Slot " + slot + " no longer restocked."), false);
            return 1;
        }
        var mark = marks.at(slot);
        src.sendSuccess(() -> Component.literal("Keeping slot " + slot + " stocked: " + mark.item() + " x " + mark.target() + "."), false);
        return 1;
    }

    private static boolean isPrivileged(CommandSourceStack src) {
        return src.hasPermission(2) || !src.getServer().isDedicatedServer();
    }

    /** Companions visible to {@code src}: all for operators/singleplayer, only owned ones for non-op dedicated-server players. */
    private static List<CompanionEntity> visibleCompanions(CommandSourceStack src) {
        if (isPrivileged(src)) {
            return src.getLevel().getEntities(CompanionEntity.TYPE, e -> true).stream()
                    .map(e -> (CompanionEntity) e)
                    .toList();
        }
        if (!(src.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp)) return List.of();
        UUID caller = sp.getUUID();
        return src.getLevel().getEntities(CompanionEntity.TYPE, e -> caller.equals(e.ownerId())).stream()
                .map(e -> (CompanionEntity) e)
                .toList();
    }

    /** The companion closest to where the command was run from, so /execute positioned picks one among several. */
    private static int poi(CommandSourceStack src, String action, String kind, String name) {
        var target = nearest(src);
        if (target == null) { src.sendFailure(Component.literal("No companion.")); return 0; }
        String said = switch (action) {
            case "list" -> target.body().poiSummary();
            case "clear" -> target.body().clearPoi(kind, name);
            default -> target.body().assignPoi(kind, name, BlockPos.containing(src.getPosition()));
        };
        src.sendSuccess(() -> Component.literal(said), false);
        return 1;
    }

    private static int testOwner(CommandSourceStack src, boolean bind) {
        try {
            ServerLevel level = src.getLevel();
            BlockPos at = BlockPos.containing(src.getPosition());
            String said = bind ? TestOwner.bind(level, at) : TestOwner.move(level, at);
            src.sendSuccess(() -> Component.literal(said), false);
            KnowledgeLoader.LOG.info("{}", said);
            return 1;
        } catch (ReflectiveOperationException | RuntimeException e) {
            KnowledgeLoader.LOG.warn("TESTOWNER failed", e);
            src.sendFailure(Component.literal("TESTOWNER failed " + e));
            return 0;
        }
    }

    private static CompanionEntity nearest(CommandSourceStack src) {
        return src.getLevel().getEntities(CompanionEntity.TYPE, e -> true).stream().map(e -> (CompanionEntity) e)
                .min(Comparator.comparingDouble(e -> e.position().distanceToSqr(src.getPosition()))).orElse(null);
    }

    /** Discard one companion the way dismissAll does: no death, no drops, no respawn. */
    private static void dismissOne(CompanionEntity c) {
        var server = c.level().getServer();
        var data = WorldData.get(server);
        AreaKeeper.release(c);
        data.busy.remove(c.getUUID());
        RosterStore.forget(c);
        c.discard();
        data.changed();
    }

    /** Discard every companion on the server (all dimensions, roster included): no death, no drops, no respawn. */
    private static int dismissAll(CommandSourceStack src) {
        var server = src.getServer();
        var found = new java.util.LinkedHashMap<UUID, CompanionEntity>();
        for (var level : server.getAllLevels())
            for (var e : level.getEntities(CompanionEntity.TYPE, e -> true))
                found.put(e.getUUID(), (CompanionEntity) e);
        // Roster entries whose chunk is unloaded: load that chunk so the entity itself is
        // discarded, not just forgotten -- a forgotten entity in chunk storage would walk
        // back in when the chunk next loads.
        for (var entry : RosterStore.get(server).all()) {
            if (found.containsKey(entry.id())) continue;
            for (var level : server.getAllLevels()) {
                if (!level.dimension().location().toString().equals(entry.dimension())) continue;
                level.getChunk(entry.x() >> 4, entry.z() >> 4);
                var c = RosterStore.loaded(server, entry);
                if (c != null) found.put(c.getUUID(), c);
            }
        }
        var data = WorldData.get(server);
        for (var c : found.values()) {
            AreaKeeper.release(c);
            data.busy.remove(c.getUUID());
            RosterStore.forget(c);
            c.discard();
        }
        // Anything still only on the roster (entity storage never materialised it) is forgotten too.
        for (var entry : RosterStore.get(server).all()) {
            data.busy.remove(entry.id());
            RosterStore.forget(server, entry.id());
        }
        data.changed();
        return found.size();
    }

    private static int give(com.mojang.brigadier.context.CommandContext<CommandSourceStack> c, String fluid) {
        var src = c.getSource();
        var id = ResourceLocationArgument.getId(c, "item");
        var item = BuiltInRegistries.ITEM.get(id);
        var target = nearest(src);
        if (target == null || !BuiltInRegistries.ITEM.containsKey(id)) { src.sendFailure(Component.literal("No companion or unknown item.")); return 0; }
        int n = IntegerArgumentType.getInteger(c, "count");
        for (int left = n; left > 0; ) {
            int chunk = Math.min(left, new ItemStack(item).getMaxStackSize());
            ItemStack stack = new ItemStack(item, chunk);
            if (fluid != null && fluid.startsWith("damage")) stack.setDamageValue(Integer.parseInt(fluid.substring(6)));
            else if (fluid != null && fluid.startsWith("potion-")) stack = Compat.withPotion(stack, fluid.substring(7));
            else if (fluid != null && fluid.startsWith("data-")) stack = Compat.withTag(stack, fluid.substring(5));
            else if (fluid != null) stack = Compat.withFluid(stack, fluid, src.getServer());
            target.inventory.addItem(stack);
            left -= chunk;
        }
        src.sendSuccess(() -> Component.literal("Gave " + n + " x " + id + (fluid == null ? "" : " of " + fluid)), false);
        return 1;
    }

    private static int plan(CommandSourceStack src, String item, int count) {
        Map<String, Integer> inv = new HashMap<>();
        if (src.getEntity() instanceof net.minecraft.world.entity.player.Player p) {
            for (ItemStack s : p.getInventory().items)
                if (!s.isEmpty()) inv.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), s.getCount(), Integer::sum);
        }
        Plan plan = new Planner(KnowledgeLoader.KNOWLEDGE, KnowledgeLoader.ADAPTERS, PrefsStore.PREFS, KnowledgeLoader.TOOLS, KnowledgeLoader.SEEN).plan(item, count, inv);
        if (!plan.feasible()) {
            src.sendFailure(Component.literal("No known route to " + item + "."));
            return 0;
        }
        src.sendSuccess(() -> Component.literal("Plan for " + count + " x " + item + " (cost " + Math.round(plan.cost()) + "):"), false);
        int n = 1;
        for (Step s : plan.steps()) {
            String line = s instanceof Step.Gather g
                    ? "gather " + g.count() + " " + g.item() + " from " + g.source().id() + (g.source().tool() != null ? " [" + g.source().tool() + "]" : "")
                    : s instanceof Step.Build b ? "build the " + b.build().name() + " (" + b.build().placements().size() + " blocks)"
                    : "craft " + ((Step.Craft) s).runs() + "x " + ((Step.Craft) s).recipe().id() + " (" + ((Step.Craft) s).support().mode().name().toLowerCase(Locale.ROOT) + ")";
            int idx = n++;
            src.sendSuccess(() -> Component.literal(" " + idx + ". " + line), false);
        }
        return plan.steps().size();
    }

    private static int setFelling(CommandSourceStack src, boolean instant) {
        SettingsStore.SETTINGS.instantFelling = instant;
        SettingsStore.save();
        src.sendSuccess(() -> Component.literal(instant ? "Trees come down whole." : "Trees are cut log by log."), true);
        return 1;
    }

    private static int setDebug(CommandSourceStack src, boolean on) {
        SettingsStore.SETTINGS.debug = on;
        SettingsStore.save();
        src.sendSuccess(() -> Component.literal("Debug " + (on ? "on: tracing to logs/playertwo-debug.log" : "off")), true);
        return 1;
    }

    private static int debug(CommandSourceStack src) {
        var unc = KnowledgeLoader.ADAPTERS.uncovered(KnowledgeLoader.SEEN_TYPES);
        src.sendSuccess(() -> Component.literal(KnowledgeLoader.KNOWLEDGE.recipeCount() + " recipes; adapters: "
                + KnowledgeLoader.ADAPTERS.mods() + "; unsupported recipe types: " + (unc.isEmpty() ? "none" : unc)), false);
        return 1;
    }

    private static int telemetry(CommandSourceStack src, Boolean on) {
        if (on != null) TelemetrySender.enable(on);
        src.sendSuccess(TelemetrySender::describeComponent, false);
        return 1;
    }
}
