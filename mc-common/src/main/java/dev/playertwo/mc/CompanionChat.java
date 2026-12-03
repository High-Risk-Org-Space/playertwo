package dev.playertwo.mc;

import dev.playertwo.core.brain.Address;
import dev.playertwo.core.brain.Roster;
import net.minecraft.server.MinecraftServer;
import java.util.List;
import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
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

    static void onChat(ServerPlayer sender, String text) {
        if (sender == null || text == null) return;
        Address.parse(text).ifPresent(a -> deliver(sender.getServer(), sender, a, companionOf(sender).orElse(null),
                m -> sender.sendSystemMessage(net.minecraft.network.chat.Component.literal(m))));
    }

    /**
     * Hand an addressed command to the companion(s) it names.
     *
     * @param sender  the player speaking, who can only address their own; null for the console, which can address any
     * @param nearest who "companion ..." means
     */
    static void deliver(MinecraftServer server, ServerPlayer sender, Address a, CompanionEntity nearest, java.util.function.Consumer<String> out) {
        if (a.kind() == Address.Kind.NEAREST && !a.asksWhere()) {
            String reply = apply(nearest, a.command(), out);
            if (reply != null) out.accept(reply);
            return;
        }
        // "everyone ..." is ordinary talk unless it is something a companion understands
        if (a.kind() == Address.Kind.EVERYONE && !a.asksWhere() && new CommandParser(KnowledgeLoader.ITEM_IDS).parse(a.command()).isEmpty()) return;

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
        for (Roster.Entry e : meant) {
            CompanionEntity c = RosterStore.loaded(server, e);
            String name = CompanionEntity.nameFor(e.number());
            if (a.asksWhere() || c == null) {
                var p = c == null ? new net.minecraft.core.BlockPos(e.x(), e.y(), e.z()) : c.blockPosition();
                String dim = c == null ? e.dimension() : c.level().dimension().location().toString();
                out.accept("<" + name + "> " + (c == null ? "(out of range, last seen) " : "") + p.toShortString() + " in " + dim.substring(dim.indexOf(':') + 1));
            } else {
                String reply = apply(c, a.command(), out);
                if (reply != null) out.accept(reply);
            }
        }
    }

    /** @return message for the sender, or null if the companion will speak for itself */
    static String apply(CompanionEntity c, String command, java.util.function.Consumer<String> later) {
        if (c == null) return "You don't have a companion here. Use /companion spawn.";
        var parser = new CommandParser(KnowledgeLoader.ITEM_IDS);
        Optional<Goal> g = parser.parse(command);
        if (g.isEmpty() && SettingsStore.SETTINGS.llmEnabled()) {
            askLlm(c, command, parser, later);
            return "<" + c.getName().getString() + "> Let me think...";
        }
        if (g.isEmpty()) return "<" + c.getName().getString() + "> I didn't understand that.";
        c.brain().setGoal(g.get());
        return "<" + c.getName().getString() + "> " + describe(g.get());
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
            if (goal.isPresent()) { c.brain().setGoal(goal.get()); later.accept("<" + name + "> " + describe(goal.get())); }
            else later.accept("<" + name + "> I didn't understand that.");
        }));
    }

    static String describe(Goal g) {
        if (g instanceof Goal.Obtain o) return "On it: " + o.count() + " x " + o.item() + ".";
        if (g instanceof Goal.Follow) return "Following you.";
        if (g instanceof Goal.Stay) return "Staying here.";
        if (g instanceof Goal.Farm) return "I'll tend the crops.";
        if (g instanceof Goal.Unload) return "Unloading.";
        if (g instanceof Goal.Refuel) return "Refuelling.";
        return "Flattening.";
    }
}
