package dev.playertwo.core.category.state;

/**
 * The companion's own hunger, modelled on a player's food data: a food level
 * (0..20), saturation capped by it, and exhaustion that activity accrues.
 * Crossing the exhaustion threshold spends saturation first, then food.
 * Well-fed (food >= 18) regenerates health at exhaustion cost; empty food
 * starves toward 1 health. This is body state: sustenance and the planner
 * read it, never the owner's food level.
 */
public final class Hunger {
    public static final int MAX = 20;
    /** Exhaustion that spends one saturation/food point, as vanilla. */
    static final float EXHAUSTION_PER_POINT = 4.0f;
    /** Eat/obtain threshold: below this, regeneration stops (vanilla 18) with margin. */
    public static final int HUNGRY_AT = 14;

    private int food;
    private float saturation;
    private float exhaustion;
    private int tickTimer;

    public Hunger() { this(MAX, 5.0f, 0.0f); }

    public Hunger(int food, float saturation, float exhaustion) {
        this.food = clamp(food);
        this.saturation = Math.max(0, Math.min(saturation, this.food));
        this.exhaustion = Math.max(0, exhaustion);
    }

    private static int clamp(int food) { return Math.max(0, Math.min(MAX, food)); }

    public int food() { return food; }
    public float saturation() { return saturation; }
    public float exhaustion() { return exhaustion; }
    public boolean hungry() { return food <= HUNGRY_AT; }
    public boolean starving() { return food == 0; }

    /** Eating: nutrition raises food, saturation modifier scales with it, both capped like vanilla. */
    public void eat(int nutrition, float saturationModifier) {
        if (nutrition <= 0) return;
        food = clamp(food + nutrition);
        saturation = Math.min(saturation + nutrition * saturationModifier * 2.0f, food);
    }

    /** Activity exhaustion (moving, sprinting, swimming, jumping, damage taken, regenerating). */
    public void exhaust(float amount) {
        if (amount <= 0) return;
        exhaustion += amount;
        while (exhaustion >= EXHAUSTION_PER_POINT) {
            exhaustion -= EXHAUSTION_PER_POINT;
            if (saturation > 0) saturation = Math.max(0, saturation - 1.0f);
            else if (food > 0) food--;
        }
        if (saturation > food) saturation = food;
    }

    /** What one tick of hunger does to health: heal amount, or starve damage amount. */
    public record Tick(float heal, float starveDamage) {
        public static final Tick NONE = new Tick(0, 0);
    }

    /**
     * One tick at the given health. Regeneration mirrors vanilla: saturated and
     * full heals fast, food >= 18 heals slowly, both paid in exhaustion.
     * Starving damages toward 1 health, never below it here (difficulty floor).
     */
    public Tick tick(float health, float maxHealth, boolean naturalRegen) {
        if (naturalRegen && saturation > 0 && food >= MAX && health < maxHealth) {
            if (++tickTimer >= 10) {
                tickTimer = 0;
                float heal = Math.min(saturation, 6.0f) / 6.0f;
                exhaust(heal);
                return new Tick(heal, 0);
            }
            return Tick.NONE;
        }
        if (naturalRegen && food >= 18 && health < maxHealth) {
            if (++tickTimer >= 80) {
                tickTimer = 0;
                exhaust(6.0f);
                return new Tick(1.0f, 0);
            }
            return Tick.NONE;
        }
        if (food == 0) {
            if (++tickTimer >= 80) {
                tickTimer = 0;
                if (health > 1.0f) return new Tick(0, 1.0f);
            }
            return Tick.NONE;
        }
        tickTimer = 0;
        return Tick.NONE;
    }

    /**
     * Nutrition the planner must obtain so eating can restore this hunger to
     * full, counting nutrition already carried. Zero when not hungry or the
     * pack already covers the deficit: a quantified need, not "get food".
     */
    public int nutritionToObtain(int carriedNutrition) {
        if (!hungry()) return 0;
        return Math.max(0, MAX - food - Math.max(0, carriedNutrition));
    }
}
