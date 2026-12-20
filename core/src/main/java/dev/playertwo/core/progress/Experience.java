package dev.playertwo.core.progress;

import com.google.gson.JsonObject;

/**
 * Vanilla experience, held by the companion itself: the same level curve a player has, so an enchanting
 * table or an anvil can charge it exactly what it would charge a player. Levels are spent whole (the
 * fraction towards the next level is kept), as {@code Player.giveExperienceLevels} does.
 */
public final class Experience {
    /** Share of its experience death takes, matching {@link Progress#DEATH_LOSS}. */
    public static final double DEATH_LOSS = Progress.DEATH_LOSS;

    private int level;
    private float progress; // fraction of the way to the next level
    private long total;     // every point ever earned; spending levels does not take it back
    private int seed = new java.util.Random().nextInt(); // the enchanting table's, rerolled after each enchant

    public int level() { return level; }
    public float progress() { return progress; }
    public long total() { return total; }
    public int seed() { return seed; }
    public void seed(int seed) { this.seed = seed; }

    /** Points from this level to the next, the vanilla curve. */
    public static int nextLevelCost(int level) {
        if (level >= 30) return 112 + (level - 30) * 9;
        if (level >= 15) return 37 + (level - 15) * 5;
        return 7 + level * 2;
    }

    /** Points it takes to reach {@code level} from nothing. */
    public static long pointsForLevel(int level) {
        long points = 0;
        for (int i = 0; i < level; i++) points += nextLevelCost(i);
        return points;
    }

    /** What the current level and fraction are worth in points. */
    public long points() { return pointsForLevel(level) + (long) (progress * nextLevelCost(level)); }

    /** @return levels gained */
    public int addPoints(int points) {
        if (points <= 0) return 0;
        total += points;
        int before = level;
        float left = progress * nextLevelCost(level) + points;
        while (left >= nextLevelCost(level)) { left -= nextLevelCost(level); level++; }
        progress = left / nextLevelCost(level);
        return level - before;
    }

    /** Whole levels, fraction kept: how enchanting and anvil work are paid for. */
    public void addLevels(int levels) {
        level = Math.max(0, level + levels);
        if (level == 0 && levels < 0) progress = 0;
    }

    /** @return false, changing nothing, if it cannot pay */
    public boolean spendLevels(int levels) {
        if (levels < 0 || level < levels) return false;
        addLevels(-levels);
        return true;
    }

    /** Set from a player's fields after a menu has charged them. */
    public void set(int level, float progress) {
        this.level = Math.max(0, level);
        this.progress = Math.max(0f, Math.min(0.999f, progress));
    }

    /** Death costs a share of the points the level stands for, as it does the rest of its growth. */
    public void die() {
        long kept = (long) (points() * (1 - DEATH_LOSS));
        level = 0;
        while (pointsForLevel(level + 1) <= kept) level++;
        progress = (float) (kept - pointsForLevel(level)) / nextLevelCost(level);
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("level", level);
        o.addProperty("progress", progress);
        o.addProperty("total", total);
        o.addProperty("seed", seed);
        return o;
    }

    public void load(JsonObject o) {
        if (o == null) return;
        level = o.has("level") ? Math.max(0, o.get("level").getAsInt()) : 0;
        progress = o.has("progress") ? Math.max(0f, Math.min(0.999f, o.get("progress").getAsFloat())) : 0f;
        total = o.has("total") ? Math.max(0, o.get("total").getAsLong()) : points();
        if (o.has("seed")) seed = o.get("seed").getAsInt();
    }
}
