package dev.playertwo.core.work;

/** When a companion on duty works, takes it easy and sleeps, by Minecraft day time (0 = sunrise, 24000 ticks a day). */
public enum Schedule {
    ALWAYS, DAY, NIGHT;

    public enum Shift { WORK, REST, SLEEP }

    public Shift at(long dayTime) {
        if (this == ALWAYS) return Shift.WORK;
        long t = Math.floorMod(dayTime + (this == NIGHT ? 12000 : 0), 24000);
        if (t < 11000) return Shift.WORK;
        return t < 13000 || t >= 23000 ? Shift.REST : Shift.SLEEP;
    }
}
