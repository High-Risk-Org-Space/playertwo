package dev.playertwo.core.survival;

import java.util.List;

/**
 * Eat/heal/survive decision component: what to consume, derived from item
 * data the platform reports (nutrition, effects, cure, death-save), never
 * an id table. Hunger is modelled: food restores hunger first and health
 * only through the game's regeneration rule, so eating at full hunger for
 * health is wasted unless the food itself heals.
 */
public final class Sustenance {
    /** One carried consumable, as derived by the platform from item data. */
    public record Option(String item, int nutrition, double saturation, double instantHeal,
                         boolean harmful, boolean curesEffects, boolean deathSave, boolean drinkable) {}

    public enum Action { NONE, EAT, DRINK, CURE, HOLD_DEATH_SAVE }

    public record Decision(Action action, String item, String reason) {
        static Decision none(String why) { return new Decision(Action.NONE, null, why); }
    }

    private Sustenance() {}

    /**
     * @param health 0..1, hunger 0..20, harmfulEffect active poison/wither/etc,
     *               lethalRisk a hit could kill before eating finishes
     */
    public static Decision decide(double health, int hunger, boolean harmfulEffect,
                                  boolean lethalRisk, List<Option> carried) {
        if (lethalRisk) {
            for (Option o : carried) if (o.deathSave())
                return new Decision(Action.HOLD_DEATH_SAVE, o.item(), "lethal risk: hold death-save item");
        }
        if (harmfulEffect) {
            for (Option o : carried) if (o.curesEffects() && !o.harmful())
                return new Decision(Action.CURE, o.item(), "harmful effect active: cure derived from item data");
        }
        Option best = null;
        double bestScore = 0;
        for (Option o : carried) {
            if (o.harmful() || o.deathSave() || o.curesEffects()) continue;
            if (o.nutrition() <= 0 && o.instantHeal() <= 0) continue;
            // Value: instant heal always counts; nutrition counts only up to
            // the hunger deficit, plus regeneration it enables when hurt.
            double score = o.instantHeal()
                    + Math.min(o.nutrition(), Math.max(0, 20 - hunger)) * (health < 0.9 ? 0.5 : 0.2)
                    + o.saturation() * 0.1;
            if (score > bestScore) { bestScore = score; best = o; }
        }
        if (best == null) return Decision.none("nothing consumable carried");
        boolean needed = health < 0.75 || hunger <= 14 || best.instantHeal() > 0 && health < 0.9;
        if (!needed) return Decision.none("health/hunger adequate: health=" + health + " hunger=" + hunger);
        return new Decision(best.drinkable() ? Action.DRINK : Action.EAT, best.item(),
                "health=" + health + " hunger=" + hunger + " score=" + bestScore);
    }
}
