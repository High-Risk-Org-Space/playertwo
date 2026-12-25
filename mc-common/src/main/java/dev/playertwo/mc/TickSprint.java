package dev.playertwo.mc;

import com.mojang.brigadier.CommandDispatcher;
import java.lang.reflect.Field;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;

/**
 * Test-only tick sprint for Minecraft 1.20.1, which has no vanilla {@code /tick rate} (added in 1.20.3).
 *
 * <p>Everything here is inert unless the JVM was started with {@code -Dplayertwo.test.tickSprint=true}:
 * {@code /p2tick} is only registered then, so normal gameplay never sees it.
 *
 * <p>How it sprints: the 1.20.1 server loop runs a tick, then parks in short slices until
 * {@code nextTickTime} (and, while it waits, {@code delayedTasksMaxNextTickTime}, at least 50 ms later).
 * While sprinting, a daemon thread keeps both deadlines in the past and unparks the server thread, so the
 * next tick starts as soon as the previous one finished: as fast as the CPU allows, like {@code /tick rate 10000}.
 * Field names are the official Mojang names both loaders run with in development.
 */
public final class TickSprint {
    public static final String PROPERTY = "playertwo.test.tickSprint";
    private static volatile boolean sprinting;
    private static volatile Thread worker;
    private static volatile MinecraftServer server;
    private static Field nextTick;
    private static Field delayedNextTick;
    private static boolean fieldsAreNanos;

    private TickSprint() {}

    public static boolean testMode() { return Boolean.getBoolean(PROPERTY); }

    public static void register(CommandDispatcher<CommandSourceStack> d) {
        if (!testMode()) return;
        d.register(Commands.literal("p2tick").requires(src -> src.hasPermission(2))
                .then(Commands.literal("sprint").executes(c -> set(c.getSource(), true)))
                .then(Commands.literal("normal").executes(c -> set(c.getSource(), false)))
                .then(Commands.literal("status").executes(c -> {
                    reply(c.getSource());
                    return 1;
                })));
    }

    private static int set(CommandSourceStack src, boolean on) {
        server = src.getServer();
        if (on && !resolveFields()) {
            src.sendFailure(Component.literal("p2tick: tick sprint unavailable on this version"));
            return 0;
        }
        sprinting = on;
        if (on) startWorker();
        reply(src);
        return 1;
    }

    private static void reply(CommandSourceStack src) {
        String state = sprinting ? "sprint" : "normal";
        src.sendSuccess(() -> Component.literal("p2tick " + state), false);
    }

    private static synchronized boolean resolveFields() {
        if (nextTick != null) return true;
        for (String[] names : new String[][] {{ "nextTickTime", "delayedTasksMaxNextTickTime" },
                                              { "nextTickTimeNanos", "delayedTasksMaxNextTickTimeNanos" }}) {
            try {
                Field a = MinecraftServer.class.getDeclaredField(names[0]);
                Field b = MinecraftServer.class.getDeclaredField(names[1]);
                a.setAccessible(true);
                b.setAccessible(true);
                nextTick = a;
                delayedNextTick = b;
                fieldsAreNanos = names[0].endsWith("Nanos");
                return true;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // try the other version's names
            }
        }
        return false;
    }

    private static synchronized void startWorker() {
        if (worker != null && worker.isAlive()) return;
        Thread t = new Thread(TickSprint::loop, "playertwo-test-tick-sprint");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    private static void loop() {
        while (true) {
            MinecraftServer s = server;
            if (sprinting && s != null && s.isRunning()) {
                try {
                    // The server clock is Util.getMillis() (nanoTime / 1e6), not currentTimeMillis: an epoch value would park the server forever.
                    long past = fieldsAreNanos ? System.nanoTime() - 1_000_000_000L : Util.getMillis() - 1000L;
                    nextTick.setLong(s, past);
                    delayedNextTick.setLong(s, past);
                    LockSupport.unpark(s.getRunningThread());
                } catch (IllegalAccessException e) {
                    sprinting = false;
                }
                LockSupport.parkNanos(20_000L);  // 0.02 ms: the server never waits a whole 0.1 ms park slice
            } else {
                LockSupport.parkNanos(5_000_000L);
            }
        }
    }
}
