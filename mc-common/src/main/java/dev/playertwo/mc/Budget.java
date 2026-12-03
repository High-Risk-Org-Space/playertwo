package dev.playertwo.mc;

import net.minecraft.server.level.ServerLevel;

/** Spreads the expensive area scans out: only so many companions may do one in the same tick. */
final class Budget {
    private Budget() {}

    private static final int PER_TICK = 2;
    private static long tick = -1;
    private static int used;

    static boolean heavy(ServerLevel level) {
        long now = level.getServer().getTickCount();
        if (now != tick) { tick = now; used = 0; }
        if (used >= PER_TICK) return false;
        used++;
        return true;
    }
}
