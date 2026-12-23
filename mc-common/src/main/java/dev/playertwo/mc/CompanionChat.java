package dev.playertwo.mc;

import dev.playertwo.core.brain.Address;
import dev.playertwo.core.brain.Roster;
import net.minecraft.server.MinecraftServer;
import java.util.List;
import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Manage;
import java.util.Comparator;
import java.util.Optional;
import net.minecraft.server.level.ServerPlayer;

/** Chat and command handling: "p2 get 8 iron ingots", "p2 follow", "p2 stay". */
public final class CompanionChat {
    private CompanionChat() {}

    /** The player's own companion (nearest owned one). */
    static Optional<CompanionEntity> companionOf(ServerPlayer p) {
        return p.serverLevel().getEntities(CompanionEntity.TYPE, e -> p.getUUID().equals(e.ownerId())).stream()
                .map(e -> (CompanionEntity) e)
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(p)));
    }

    /** The player's loaded companion in the same level currently awaiting a block mark from them. */
    static Optional<CompanionEntity> markingCompanionOf(ServerPlayer p) {
        if (p == null) return Optional.empty();
        return p.serverLevel().getEntities(CompanionEntity.TYPE,
                        e -> e.isAlive() && p.getUUID().equals(e.ownerId()) && e.isAwaitingMark(p)).stream()
                .map(e -> (CompanionEntity) e)
                .max(Comparator.comparingLong(CompanionEntity::markSeq)
                        .thenComparingDouble(e -> -e.distanceToSqr(p)));
    }

    static void onChat(ServerPlayer sender, String text) {
        if (sender == null || text == null) return;
        // Forge 1.20.1 delivers chat on a worker thread; a command can spawn or change entities, which off the server thread crashes.
        Address.parse(text).ifPresent(a -> sender.getServer().execute(() -> {
            TelemetrySender.maybeNotify(sender);
            deliver(sender.getServer(), sender, a, companionOf(sender).orElse(null),
                    m -> sender.sendSystemMessage(net.minecraft.network.chat.Component.literal(m)));
        }));
    }

    /**
     * Hand an addressed command to the companion(s) it names.
     *
     * @param sender  the player speaking, who can only address their own; null for the console, which can address any
     * @param nearest who "companion ..." means
     */
    static void deliver(MinecraftServer server, ServerPlayer sender, Address a, CompanionEntity nearest, java.util.function.Consumer<String> out) {
        if (a.kind() == Address.Kind.NEAREST && !a.asksWhere()) {
            String reply = apply(sender, nearest, a.command(), out);
            if (reply != null) out.accept(reply);
            return;
        }
        // "everyone ..." is ordinary talk unless it is something a companion understands
        var parser = new CommandParser(KnowledgeLoader.ITEM_IDS);
        if (a.kind() == Address.Kind.EVERYONE && !a.asksWhere() && parser.parseOrder(a.command()).isEmpty() && Manage.parse(a.command()).isEmpty()) return;
        // Reviving addresses someone who isn't in the world to be found.
        var manage = Manage.parse(a.command());
        if (sender != null && manage.map(m -> m.verb() == Manage.Verb.REVIVE).orElse(false)) { out.accept(Graves.revive(sender, a.kind() == Address.Kind.NUMBER ? a.number() : 0)); return; }
        if (sender != null && manage.map(m -> m.verb() == Manage.Verb.GRAVE).orElse(false)) { out.accept(Graves.list(sender)); return; }

        List<Roster.Entry> mine = RosterStore.get(server).all().stream()
                .filter(e -> sender == null || sender.getUUID().equals(e.owner())).toList();
        List<Roster.Entry> meant = switch (a.kind()) {
            case EVERYONE -> mine;
            case NUMBER -> mine.stream().filter(e -> e.number() == a.number()).toList();
            case NEAREST -> nearest == null ? List.of() : mine.stream().filter(e -> e.id().equals(nearest.getUUID())).toList();
        };
        if (meant.isEmpty()) {
            if (a.kind() == Address.Kind.EVERYONE) return;
            out.accept(mine.isEmpty() ? "You don't have a companion. Use /companion spawn."
                    : "You have no " + CompanionEntity.nameFor(a.number()) + ". Yours: "
                    + mine.stream().map(e -> CompanionEntity.nameFor(e.number())).collect(java.util.stream.Collectors.joining(", ")) + ".");
            return;
        }
        // "everyone get 64 logs" is one load shared out between them.
        String command = a.command();
        long present = meant.stream().filter(e -> RosterStore.loaded(server, e) != null).count();
        var shared = a.kind() == Address.Kind.EVERYONE && present > 1 ? parser.parse(command).filter(g -> g instanceof Goal.Obtain).map(g -> (Goal.Obtain) g) : Optional.<Goal.Obtain>empty();
        for (Roster.Entry e : meant) {
            CompanionEntity c = RosterStore.loaded(server, e);
            String name = CompanionEntity.nameFor(e.number());
            if (a.asksWhere() && c != null && sender != null) c.pointOut(sender);
            if (a.asksWhere() || c == null) {
                var p = c == null ? new net.minecraft.core.BlockPos(e.x(), e.y(), e.z()) : c.blockPosition();
                String dim = c == null ? e.dimension() : c.level().dimension().location().toString();
                out.accept("<" + name + "> " + (c == null ? "(out of range, last seen) " : "") + p.toShortString() + " in " + dim.substring(dim.indexOf(':') + 1));
            } else if (shared.isPresent()) {
                int each = (int) Math.ceil(shared.get().count() / (double) present);
                c.brain().setGoal(new Goal.Obtain(shared.get().item(), c.body().inventory().getOrDefault(shared.get().item(), 0) + each));
                out.accept("<" + c.getName().getString() + "> My share: " + each + " x " + shared.get().item() + ".");
            } else {
                String reply = apply(sender, c, command, out);
                if (reply != null) out.accept(reply);
            }
        }
    }

    /** @return message for the sender, or null if the companion will speak for itself */
    static String apply(ServerPlayer sender, CompanionEntity c, String command, java.util.function.Consumer<String> later) {
        if (c == null) {
            var m = Manage.parse(command);
            if (sender != null && m.map(x -> x.verb() == Manage.Verb.REVIVE).orElse(false)) return Graves.revive(sender, 0);
            if (sender != null && m.map(x -> x.verb() == Manage.Verb.GRAVE).orElse(false)) return Graves.list(sender);
            return "You don't have a companion here. Use /companion spawn.";
        }
        var parser = new CommandParser(KnowledgeLoader.ITEM_IDS);
        // Orders to do something come first ("farm", "cancel" aside, the two never overlap).
        var manage = Manage.parse(command);
        if (manage.isPresent()) return Manager.apply(sender, c, manage.get());
        var order = parser.parseOrder(command);
        if (order.isEmpty() && SettingsStore.SETTINGS.llmEnabled()) {
            askLlm(c, command, parser, later);
            return "<" + c.getName().getString() + "> Let me think...";
        }
        // The shipped model has a go at what the rules couldn't read.
        if (order.isEmpty() && SettingsStore.SETTINGS.bundledModel) {
            var goals = dev.playertwo.core.llm.BundledModel.load(parser).map(m -> m.goals(command)).orElse(java.util.List.of());
            if (!goals.isEmpty()) order = Optional.of(new CommandParser.Order(goals, false));
        }
        if (order.isEmpty()) {
            String t = command.trim().toLowerCase(java.util.Locale.ROOT).replaceFirst("^order\\s+", "").replaceFirst("\\s+\\d+$", "");
            if (dev.playertwo.core.work.Jobs.named(t).map(dev.playertwo.core.work.Jobs.PRODUCTION::contains).orElse(false)
                    || t.matches("farm|harvest.*|tend.*|hunt.*|gather.*"))
                return "<" + c.getName().getString() + "> Tell me how many of what to get, like 'get 5 wheat'.";
            TelemetrySender.unrecognised(); return "<" + c.getName().getString() + "> I didn't understand that.";
        }
        AreaKeeper.wakeHere(c); // the chunk may be unloaded; an order must wake it or it never runs
        var goals = order.get().goals();
        boolean queued = order.get().append();
        for (int i = 0; i < goals.size(); i++) {
            if (i == 0 && !queued) c.brain().setGoal(goals.get(i));
            else if (!c.brain().enqueue(goals.get(i))) return "<" + c.getName().getString() + "> That's as much as I can remember.";
        }
        String first = describe(goals.get(0));
        return "<" + c.getName().getString() + "> " + (queued ? "After this: " : "") + first + (goals.size() > 1 ? " (and " + (goals.size() - 1) + " more)" : "");
    }

    /** The model only picks a goal; the request runs on its own thread so a slow model never stalls the server. */
    private static void askLlm(CompanionEntity c, String command, CommandParser parser, java.util.function.Consumer<String> later) {
        var s = SettingsStore.SETTINGS;
        String key = System.getenv(s.llmApiKeyEnv);
        var client = new dev.playertwo.core.llm.HttpLlmClient(
                "anthropic".equalsIgnoreCase(s.llmProtocol) ? dev.playertwo.core.llm.HttpLlmClient.Protocol.ANTHROPIC : dev.playertwo.core.llm.HttpLlmClient.Protocol.OPENAI,
                s.llmEndpoint, s.llmModel, key, parser).jsonMode(s.llmJsonMode);
        String context = "Companion inventory: " + c.body().inventory();
        var server = c.level().getServer();
        java.util.concurrent.CompletableFuture.supplyAsync(() -> client.interpret(command, context)).thenAccept(goal -> server.execute(() -> {
            String name = c.getName().getString();
            if (goal.isPresent()) { AreaKeeper.wakeHere(c); c.brain().setGoal(goal.get()); later.accept("<" + name + "> " + describe(goal.get())); }
            else { TelemetrySender.unrecognised(); later.accept("<" + name + "> I didn't understand that."); }
        }));
    }

    static String describe(Goal g) {
        if (g instanceof Goal.Obtain o) return "On it: " + o.count() + " x " + o.item() + ".";
        if (g instanceof Goal.Follow) return "Following you.";
        if (g instanceof Goal.Stay) return "Staying here.";
        if (g instanceof Goal.Farm) return "I'll tend the crops.";
        if (g instanceof Goal.Unload) return "Unloading.";
        if (g instanceof Goal.Refuel) return "Refuelling.";
        if (g instanceof Goal.Smeltery s) return s.empty() ? "Casting out the smeltery." : "Checking the smeltery.";
        if (g instanceof Goal.Deliver d) return "Delivering " + d.item() + (d.to().equals("owner") ? " to you." : " to " + d.to() + ".");
        if (g instanceof Goal.GoTo t) return "Going to " + t.place() + ".";
        if (g instanceof Goal.Job j) return "Working: " + j.job() + ".";
        if (g instanceof Goal.Duty) return "On duty.";
        if (g instanceof Goal.Scan) return "Checking the containers.";
        if (g instanceof Goal.DragonFight) return "Fighting the dragon. Crystals first.";
        if (g instanceof Goal.RespawnDragon) return "Respawning the dragon.";
        if (g instanceof Goal.Build b) return "Building the " + b.name() + ".";
        if (g instanceof Goal.EncodePattern e) return "Encoding a pattern for " + e.item() + ".";
        if (g instanceof Goal.Enchant e) return "Enchanting " + (e.item().isEmpty() ? "my gear" : e.item())
                + (e.enchantment().isEmpty() ? "." : " with " + e.enchantment().replace('_', ' ') + ".");
        if (g instanceof Goal.Anvil a) return (a.combine() ? "Combining " : "Repairing ")
                + (a.item().isEmpty() ? "my gear" : a.item()) + " on an anvil.";
        if (g instanceof Goal.Grindstone gr) return "Grinding the enchantments off " + (gr.item().isEmpty() ? "my gear" : gr.item()) + ".";
        return "Flattening.";
    }
}
