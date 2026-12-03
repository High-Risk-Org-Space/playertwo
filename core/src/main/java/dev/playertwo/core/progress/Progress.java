package dev.playertwo.core.progress;

import com.google.gson.JsonObject;
import java.util.*;

/**
 * How a companion grows: experience from what it actually does raises basic stats, skill in each kind of work,
 * and the bond with its owner. Dying costs a share of all of it.
 */
public final class Progress {
    /** Basic stats. Each is fed by the activity that trains it. */
    public enum Stat {
        HEALTH(40), DAMAGE(25), DEFENCE(30), SPEED(2000), CARRY(150), WORK(100);
        final double per;
        Stat(double per) { this.per = per; }
    }

    public static final int MAX_LEVEL = 10;
    /** Skills with a level at which their ability unlocks. */
    public static final int ABILITY_LEVEL = 3;
    private static final double SKILL_PER = 20, BOND_PER = 200;
    public static final double DEATH_LOSS = 0.2;

    private final Map<Stat, Double> stats = new EnumMap<>(Stat.class);
    private final Map<String, Double> skills = new TreeMap<>();
    private double bond;

    /** Level n needs per * n^2 experience: quick at first, slow later. */
    private static int level(double xp, double per) { return Math.min(MAX_LEVEL, (int) Math.sqrt(xp / per)); }

    /** @return true if this raised the level */
    public boolean train(Stat s, double xp) {
        int before = level(s);
        stats.merge(s, xp, Double::sum);
        return level(s) > before;
    }

    public boolean practise(String skill, double xp) {
        int before = skill(skill);
        skills.merge(skill, xp, Double::sum);
        return skill(skill) > before;
    }

    public boolean befriend(double xp) {
        int before = bond();
        bond += xp;
        return bond() > before;
    }

    public int level(Stat s) { return level(stats.getOrDefault(s, 0.0), s.per); }
    public int skill(String name) { return level(skills.getOrDefault(name, 0.0), SKILL_PER); }
    public boolean knows(String ability) { return skill(ability) >= ABILITY_LEVEL; }
    public int bond() { return level(bond, BOND_PER); }
    public Set<String> skillNames() { return Collections.unmodifiableSet(skills.keySet()); }

    public double maxHealth() { return 20 + 2 * level(Stat.HEALTH); }
    public double damage() { return 3 + 0.5 * level(Stat.DAMAGE); }
    public double armour() { return level(Stat.DEFENCE); }
    public double speed() { return 0.3 + 0.006 * level(Stat.SPEED); }
    /** Backpack slots it can fill, out of 45. */
    public int slots() { return Math.min(45, 27 + 3 * level(Stat.CARRY)); }
    /** Multiplier on mining and work speed, including the job's own skill. */
    public double workSpeed(String skill) { return 1 + 0.05 * level(Stat.WORK) + 0.05 * skill(skill); }

    public void die() {
        stats.replaceAll((k, v) -> v * (1 - DEATH_LOSS));
        skills.replaceAll((k, v) -> v * (1 - DEATH_LOSS));
        bond *= 1 - DEATH_LOSS;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject(), s = new JsonObject(), k = new JsonObject();
        stats.forEach((a, v) -> s.addProperty(a.name(), v));
        skills.forEach(k::addProperty);
        o.add("stats", s); o.add("skills", k); o.addProperty("bond", bond);
        return o;
    }

    public void load(JsonObject o) {
        stats.clear(); skills.clear();
        if (o.has("stats")) for (var e : o.getAsJsonObject("stats").entrySet())
            for (Stat s : Stat.values()) if (s.name().equals(e.getKey())) stats.put(s, e.getValue().getAsDouble());
        if (o.has("skills")) o.getAsJsonObject("skills").entrySet().forEach(e -> skills.put(e.getKey(), e.getValue().getAsDouble()));
        bond = o.has("bond") ? o.get("bond").getAsDouble() : 0;
    }
}
