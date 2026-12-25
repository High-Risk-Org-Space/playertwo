package dev.playertwo.mc;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Loader-independent entry points; each loader module wires its own events to these. */
public final class PlayerTwoCommon {
    public static final String ID = "playertwo";

    private PlayerTwoCommon() {}

    public static void init() { PrefsStore.load(); SettingsStore.load(); TelemetrySender.init(); }
    public static void serverStarted(MinecraftServer s) { KnowledgeLoader.reload(s); AreaKeeper.wake(s); TelemetrySender.sendPendingCrashes(); }
    public static void dataReloaded(MinecraftServer s) { KnowledgeLoader.reload(s); }
    public static void serverStopped() { TelemetrySender.flush(); KnowledgeLoader.clear(); WorldData.unload(); }
    public static void chat(ServerPlayer p, String text) { CompanionChat.onChat(p, text); }
    /** A player right-clicked a block; true if a companion used the click (marking a level while sneaking). */
    public static boolean useBlock(ServerPlayer p, net.minecraft.core.BlockPos pos) {
        return p != null && pos != null && p.isShiftKeyDown()
                && CompanionChat.markingCompanionOf(p).map(c -> c.takeMark(p, pos)).orElse(false);
    }
    public static void commands(CommandDispatcher<CommandSourceStack> d) { CompanionCommand.register(d); TickSprint.register(d); }
}
