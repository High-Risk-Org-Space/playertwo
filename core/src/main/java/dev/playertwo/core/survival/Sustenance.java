package dev.playertwo.core.survival;

import dev.playertwo.core.category.state.Hunger;

import java.util.List;

/**
 * Eat/heal/survive decision component: what to consume, derived from item
 * data the platform reports (use animation, nutrition, effects, cure,
 * death-save), never an id table. Hunger is the companion's own
 * ({@link Hunger}): food restores hunger first and health only through the
 * regeneration rule, so eating at full hunger for health is wasted unless
 * the item itself heals. Execution is the one use-held-item primitive
 * ({@link UseHeldItem}); this component only states intent.
 */
public final class Sustenance {
    /** One carried consumable, as derived by the platform from item data. */
    public record Option(String item, int nutrition, double saturation, double instantHeal,
                         boolean harmful, boolean curesEffects, boolean deathSave, String useAnimation) {
        public Option(String item, int nutrition, double saturation, double instantHeal,
                      boolean harmful, boolean curesEffects, boolean deathSave, boolean drinkable) {
            this(item, nutrition, saturation, instantHeal, harmful, curesEffects, deathSave,
                    drinkable ? "drink" : nutrition > 0 ? "eat" : "none");
        }

        public static Option of(UseHeldItem.Facts f) {
            return new Option(f.item(), f.nutrition(), f.saturation(), f.instantHeal(),
                    f.harmful(), f.curesEffects(), f.deathSave(), f.useAnimation());
        }

        public boolean drinkable() { return "drink".equals(useAnimation); }
        public UseHeldItem.Kind kind() {
            return UseHeldItem.derive(new UseHeldItem.Facts(item, useAnimation, nutrition,
                    saturation, instantHeal, harmful, curesEffects, deathSave, 0)).kind();
        }
    }

    public enum Action { NONE, EAT, DRINK, CURE, HOLD_DEATH_SAVE }

    public record Decision(Action action, String item, String reason) {
        static Decision none(String why) { return new Decision(Action.NONE, null, why); }
    }

    private Sustenance() {}

    /**
     * @param health 0..1, hunger the companion's own food level 0..20,
     *               harmfulEffect active poison/wither/etc,
     *               lethalRisk a hit could kill before using finishes
     */
    public static Decision decide(double health, int hunger, boolean harmfulEffect,
                                  boolean lethalRisk, List<Option> carried) {
        if (lethalRisk) {
            for (Option o : carried) if (o.kind() == UseHeldItem.Kind.HOLD)
                return new Decision(Action.HOLD_DEATH_SAVE, o.item(), "lethal risk: hold death-save item in offhand");
        }
        if (harmfulEffect) {
            for (Option o : carried) if (o.curesEffects() && !o.harmful()
                    && o.kind() == UseHeldItem.Kind.DRINK)
                return new Decision(Action.CURE, o.item(), "harmful effect active: drink cure derived from item data");
        }
        Option best = null;
        double bestScore = 0;
        for (Option o : carried) {
            if (o.harmful() || o.deathSave() || o.curesEffects()) continue;
            if (o.kind() != UseHeldItem.Kind.EAT && o.kind() != UseHeldItem.Kind.DRINK) continue;
            if (o.nutrition() <= 0 && o.instantHeal() <= 0) continue;
            // Value: instant heal counts only when hurt (at full health it is
            // wasted, so a hungry companion eats food, not a healing potion);
            // nutrition counts only up to the hunger deficit.
            double score = (health < 0.9 ? o.instantHeal() : 0)
                    + Math.min(o.nutrition(), Math.max(0, Hunger.MAX - hunger)) * (health < 0.9 ? 0.5 : 0.2)
                    + o.saturation() * 0.1;
            if (score > bestScore) { bestScore = score; best = o; }
        }
        if (best == null) return Decision.none("nothing consumable carried");
        boolean needed = health < 0.75 || hunger <= Hunger.HUNGRY_AT || best.instantHeal() > 0 && health < 0.9;
        if (!needed) return Decision.none("health/hunger adequate: health=" + health + " hunger=" + hunger);
        return new Decision(best.kind() == UseHeldItem.Kind.DRINK ? Action.DRINK : Action.EAT, best.item(),
                "own health=" + health + " own hunger=" + hunger + " score=" + bestScore);
    }

    /** Total nutrition carried in consumable (eat-animation, non-harmful) options. */
    public static int carriedNutrition(List<Option> carried) {
        int total = 0;
        for (Option o : carried)
            if (!o.harmful() && o.kind() == UseHeldItem.Kind.EAT) total += Math.max(0, o.nutrition());
        return total;
    }
}
