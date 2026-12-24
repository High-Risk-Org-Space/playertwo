package dev.playertwo.core.survival;

import dev.playertwo.core.category.state.Hunger;
import dev.playertwo.core.event.FactEvent;
import java.util.function.Consumer;

/**
 * Looking after itself comes before the job; the job is left as it was and picked up again afterwards.
 * Hunger here is the companion's own ({@link Vitals#hunger}); the owner's food
 * level only decides sharing food it does not itself need.
 */
public final class Instinct {
    public enum Reflex { NONE, ESCAPE_FIRE, SURFACE, FLEE, FIGHT, EAT, FEED_OWNER, EXTINGUISH, TORCH }

    /** Below this it runs from a fight it could otherwise take. */
    public static final double FLEE_HEALTH = 0.3;

    private Instinct() {}

    /**
     * The survival subscriber on the event overlay (docs/event-overlay-spec.md):
     * observes facts, never decides handling. Survival facts (and the
     * owner-hunger/darkness facts its reflexes cover) recompute the reflex
     * from the latest vitals; any other fact leaves it alone. State still
     * classifies the interrupt; this only says which reflex fits.
     */
    public static final class Subscriber implements Consumer<FactEvent> {
        private Vitals vitals = Vitals.CALM;
        private boolean working;
        private Reflex reflex = Reflex.NONE;

        /** Latest felt state, set by State before it publishes this tick's facts. */
        public void observe(Vitals vitals, boolean working) {
            this.vitals = vitals; this.working = working; this.reflex = Reflex.NONE;
        }

        @Override public void accept(FactEvent fact) {
            switch (fact.kind()) {
                case THREAT_SEEN, ON_FIRE, IN_LAVA, FALLING, DROWNING, WEATHER_HAZARD,
                        FIRE_NEARBY, STARVING, HEALTH_LOW, HARMFUL_EFFECT, HUNGER_LOW,
                        OWNER_HUNGRY, DARKNESS -> reflex = decide(vitals, working);
                default -> { }
            }
        }

        public Reflex reflex() { return reflex; }
    }

    public static Reflex decide(Vitals v, boolean working) {
        if (v.burning()) return Reflex.ESCAPE_FIRE;
        if (v.drowning()) return Reflex.SURFACE;
        boolean attacked = v.threat() >= 0 && v.threat() <= 12;
        if (attacked) {
            // Badly hurt: eat if there's room to, otherwise get away. Hopeless odds with bare hands: also get away.
            if (v.health() < FLEE_HEALTH) return v.food() && v.threat() > 6 ? Reflex.EAT : Reflex.FLEE;
            if (!v.weapon() && v.threats() >= 3) return Reflex.FLEE;
            return Reflex.FIGHT;
        }
        // Own hunger/health first: eat or drink what it carries (Sustenance
        // picks which; a harmful effect makes the cure the choice).
        if (v.food() && (v.health() < 0.75 || v.hunger() <= Hunger.HUNGRY_AT || v.harmfulEffect()))
            return Reflex.EAT;
        // Sharing comes after its own hunger: never give away food it needs.
        if (v.ownerFood() <= Hunger.HUNGRY_AT && v.food() && v.hunger() > Hunger.HUNGRY_AT)
            return Reflex.FEED_OWNER;
        if (v.fireNearby()) return Reflex.EXTINGUISH;
        if (working && v.dark() && v.torches()) return Reflex.TORCH;
        return Reflex.NONE;
    }
}
