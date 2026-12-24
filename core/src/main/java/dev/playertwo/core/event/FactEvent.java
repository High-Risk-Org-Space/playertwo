package dev.playertwo.core.event;

/**
 * One fact from a topology owner: what is true, never what to do
 * (docs/event-overlay-spec.md). Sources emit facts; State decides
 * ignore/queue/interrupt/replan; the physical category executing the
 * resulting intent emits an {@link Kind#INTENT_OUTCOME} fact back.
 *
 * @param kind     what happened; carries its source owner and priority class
 * @param subject  what it is about (mob, tool, item, place); part of the coalescing identity
 * @param detail   concrete words for the log and the decision reason (the problem, the change)
 * @param magnitude the measured value where one exists (threat distance, hunger, health), else 0
 * @param tick     tick first seen; repeats keep the first tick
 * @param repeats  how many times this same fact arrived before it drained
 */
public record FactEvent(Kind kind, String subject, String detail, double magnitude, long tick, int repeats) {

    /** Who may emit a fact: the eleven categories plus the separate systems. */
    public enum Source {
        NAVIGATION, BREAKING, PLACING, FINDING, FIGHTING, RANCHING, FARMING, CRAFTING,
        INVENTORY, USING, INTERACTION, PERCEPTION, PLANNING, COMMUNICATION, STATE
    }

    /** Drain order class: survival &gt; order &gt; goal &gt; idle. */
    public enum Priority { SURVIVAL, ORDER, GOAL, IDLE }

    /** The behaviour catalogue: every fact kind, its source and its priority. */
    public enum Kind {
        THREAT_SEEN(Source.PERCEPTION, Priority.SURVIVAL),
        ON_FIRE(Source.STATE, Priority.SURVIVAL),
        IN_LAVA(Source.PERCEPTION, Priority.SURVIVAL),
        FALLING(Source.NAVIGATION, Priority.SURVIVAL),
        DROWNING(Source.STATE, Priority.SURVIVAL),
        WEATHER_HAZARD(Source.PERCEPTION, Priority.SURVIVAL),
        FIRE_NEARBY(Source.PERCEPTION, Priority.SURVIVAL),
        STARVING(Source.STATE, Priority.SURVIVAL),
        HEALTH_LOW(Source.STATE, Priority.SURVIVAL),
        HARMFUL_EFFECT(Source.STATE, Priority.SURVIVAL),
        ORDER_REPLACED(Source.COMMUNICATION, Priority.ORDER),
        ORDER_QUEUED(Source.COMMUNICATION, Priority.ORDER),
        ORDER_CANCELLED(Source.COMMUNICATION, Priority.ORDER),
        PLAYER_LEFT(Source.PERCEPTION, Priority.ORDER),
        PLAYER_RETURNED(Source.PERCEPTION, Priority.ORDER),
        HUNGER_LOW(Source.STATE, Priority.GOAL),
        OWNER_HUNGRY(Source.PERCEPTION, Priority.GOAL),
        TOOL_LOW(Source.INVENTORY, Priority.GOAL),
        TOOL_BROKE(Source.BREAKING, Priority.GOAL),
        INVENTORY_FULL(Source.INVENTORY, Priority.GOAL),
        SEEN_CHANGED(Source.PERCEPTION, Priority.GOAL),
        STEP_FAILED(Source.PLANNING, Priority.GOAL),
        GOAL_DONE(Source.PLANNING, Priority.GOAL),
        INTENT_OUTCOME(Source.STATE, Priority.GOAL),
        DARKNESS(Source.PERCEPTION, Priority.IDLE),
        NIGHTFALL(Source.PERCEPTION, Priority.IDLE),
        INTEREST_SEEN(Source.PERCEPTION, Priority.IDLE);

        private final Source source;
        private final Priority priority;

        Kind(Source source, Priority priority) { this.source = source; this.priority = priority; }

        public Source source() { return source; }
        public Priority priority() { return priority; }
    }

    public FactEvent {
        subject = subject == null ? "" : subject;
        detail = detail == null ? "" : detail;
        repeats = Math.max(1, repeats);
    }

    public static FactEvent of(Kind kind, String subject, String detail, long tick) {
        return new FactEvent(kind, subject, detail, 0, tick, 1);
    }

    public static FactEvent of(Kind kind, String subject, String detail, double magnitude, long tick) {
        return new FactEvent(kind, subject, detail, magnitude, tick, 1);
    }

    /** Coalescing identity: same kind about the same subject is the same fact. */
    String key() { return kind + "|" + subject; }

    /** A repeat of this fact: first tick kept, latest detail and magnitude win. */
    FactEvent repeated(FactEvent newer) {
        return new FactEvent(kind, subject, newer.detail, newer.magnitude, tick, repeats + newer.repeats);
    }
}
