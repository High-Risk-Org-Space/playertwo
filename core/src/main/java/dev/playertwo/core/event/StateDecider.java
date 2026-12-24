package dev.playertwo.core.event;

import dev.playertwo.core.survival.Instinct;

/**
 * State's classification of one fact (docs/event-overlay-spec.md): ignore,
 * queue, interrupt, or replan — with the intent a physical category executes
 * and what happens to the current goal and plan afterwards. Interrupt pauses
 * and resumes the same goal and step; replan is scoped to the affected step
 * unless the goal itself changed. Pure: same fact and context, same decision.
 */
public final class StateDecider {
    private StateDecider() {}

    public enum Handling { IGNORE, QUEUE, INTERRUPT, REPLAN }

    /** What a physical category is asked to do; NONE when nothing runs. */
    public enum Intent {
        NONE, FIGHT, FLEE, EAT, OBTAIN_FOOD, CURE, RETREAT, REFLEX, FEED_OWNER, TORCH,
        SWAP_TOOL, CRAFT_SPARE, DEPOSIT, SLEEP, REPLACE_ORDER, QUEUE_ORDER, CANCEL_ORDER,
        PAUSE_FOLLOW, RESUME_FOLLOW, REMEMBER, RETRY_STEP, REPORT_DONE
    }

    public enum ReplanScope { NONE, STEP, WHOLE }

    /**
     * @param resumeSameGoal the current goal and plan continue after the intent
     * @param stepUnchanged  the current step is not replanned or replaced
     */
    public record Decision(Handling handling, Intent intent, boolean resumeSameGoal,
                           boolean stepUnchanged, ReplanScope replanScope, String reason) {
        static Decision of(Handling h, Intent i, String reason) {
            return new Decision(h, i, true, true, ReplanScope.NONE, reason);
        }
    }

    /** What State knows when the fact drains. Defaults are a calm follow. */
    public record Context(boolean activeGoal, boolean idleDriven, boolean following,
                          boolean betweenSteps, boolean hasFood, boolean hasCure,
                          boolean hasTotem, boolean healthFalling, boolean bedAvailable,
                          boolean toolSpareCarried, boolean seenAffectsStep,
                          boolean stateChangedSinceFailure, boolean interestForGoal,
                          boolean idleAllowed, boolean playerPresent) {
        public static Context calm() {
            return new Context(false, false, true, true, false, false, false, false,
                    false, false, false, false, false, true, true);
        }
        public Context withActiveGoal() {
            return new Context(true, idleDriven, false, betweenSteps, hasFood, hasCure, hasTotem,
                    healthFalling, bedAvailable, toolSpareCarried, seenAffectsStep,
                    stateChangedSinceFailure, interestForGoal, idleAllowed, playerPresent);
        }
    }

    public static Decision decide(FactEvent fact, Context ctx) {
        return switch (fact.kind()) {
            case THREAT_SEEN -> {
                // Fight what can be taken; flee when badly hurt or hopeless.
                // Magnitude is health fraction when the source measured it.
                boolean flee = fact.magnitude() > 0 && fact.magnitude() < Instinct.FLEE_HEALTH
                        || fact.detail().contains("hopeless");
                yield Decision.of(Handling.INTERRUPT, flee ? Intent.FLEE : Intent.FIGHT,
                        "threat interrupts; resume same goal and step afterwards");
            }
            case ON_FIRE, IN_LAVA, FALLING, DROWNING, WEATHER_HAZARD, FIRE_NEARBY ->
                    Decision.of(Handling.INTERRUPT, Intent.REFLEX,
                            fact.kind() + " reflex; resume same goal and step afterwards");
            case STARVING -> Decision.of(Handling.INTERRUPT,
                    ctx.hasFood() ? Intent.EAT : Intent.OBTAIN_FOOD,
                    "starving interrupts; resume same goal afterwards");
            case HEALTH_LOW, HARMFUL_EFFECT -> {
                if (ctx.hasCure()) yield Decision.of(Handling.INTERRUPT, Intent.CURE,
                        "cure carried (potion/milk/food); resume same goal afterwards");
                if (ctx.healthFalling()) yield Decision.of(Handling.INTERRUPT, Intent.RETREAT,
                        "no cure and health falling; retreat, then resume same goal"
                                + (ctx.hasTotem() ? " (totem held, not spent by choice)" : ""));
                yield Decision.of(Handling.QUEUE, Intent.EAT,
                        "eat between steps to recover; step unchanged");
            }
            case HUNGER_LOW -> ctx.betweenSteps() || !ctx.activeGoal()
                    ? Decision.of(Handling.QUEUE, ctx.hasFood() ? Intent.EAT : Intent.OBTAIN_FOOD,
                            "hunger handled between steps; step unchanged")
                    : Decision.of(Handling.QUEUE, ctx.hasFood() ? Intent.EAT : Intent.OBTAIN_FOOD,
                            "hunger waits for the step boundary; step unchanged");
            case OWNER_HUNGRY -> ctx.following() && ctx.hasFood()
                    ? Decision.of(Handling.QUEUE, Intent.FEED_OWNER, "share food it does not itself need")
                    : Decision.of(Handling.IGNORE, Intent.NONE, "feeding the owner only fits around following");
            case TOOL_LOW, TOOL_BROKE -> Decision.of(Handling.QUEUE,
                    ctx.toolSpareCarried() ? Intent.SWAP_TOOL : Intent.CRAFT_SPARE,
                    (fact.kind() == FactEvent.Kind.TOOL_BROKE ? "tool broke" : "tool low")
                            + "; spare for the same step, no whole-plan replan");
            case INVENTORY_FULL -> Decision.of(Handling.QUEUE, Intent.DEPOSIT,
                    "deposit surplus at base storage; same step continues");
            case NIGHTFALL -> {
                if (ctx.activeGoal() && !ctx.idleDriven())
                    yield Decision.of(Handling.IGNORE, Intent.NONE,
                            "nightfall does not stop an active goal");
                if ((ctx.following() || ctx.idleDriven()) && ctx.bedAvailable())
                    yield Decision.of(Handling.QUEUE, Intent.SLEEP,
                            "idle/following with a bed: sleep");
                yield Decision.of(Handling.IGNORE, Intent.NONE,
                        "no bed available; nothing to sleep in");
            }
            case DARKNESS -> ctx.activeGoal()
                    ? Decision.of(Handling.QUEUE, Intent.TORCH, "dark where it works: place a torch")
                    : Decision.of(Handling.IGNORE, Intent.NONE, "dark, but not working");
            case ORDER_REPLACED -> new Decision(Handling.INTERRUPT, Intent.REPLACE_ORDER,
                    false, false, ReplanScope.WHOLE, "new order replaces the current goal");
            case ORDER_QUEUED -> Decision.of(Handling.QUEUE, Intent.QUEUE_ORDER,
                    "queued order runs after the current goal");
            case ORDER_CANCELLED -> new Decision(Handling.INTERRUPT, Intent.CANCEL_ORDER,
                    false, false, ReplanScope.WHOLE, "cancelled; move on to the next goal");
            case PLAYER_LEFT -> ctx.following()
                    ? Decision.of(Handling.QUEUE, Intent.PAUSE_FOLLOW,
                            "player gone: follow pauses, no idle chores for an absent player")
                    : Decision.of(Handling.IGNORE, Intent.NONE, "player left; active goal unaffected");
            case PLAYER_RETURNED -> Decision.of(Handling.QUEUE, Intent.RESUME_FOLLOW,
                    "player back: following resumes");
            case SEEN_CHANGED -> ctx.seenAffectsStep()
                    ? new Decision(Handling.REPLAN, Intent.NONE, true, false, ReplanScope.STEP,
                            "seen change affects the current step: " + fact.detail()
                                    + "; replan that step only")
                    : Decision.of(Handling.IGNORE, Intent.REMEMBER,
                            "memory updated; current step unaffected: " + fact.detail());
            case STEP_FAILED -> ctx.stateChangedSinceFailure()
                    ? new Decision(Handling.REPLAN, Intent.RETRY_STEP, true, false, ReplanScope.STEP,
                            "step failed (" + fact.detail() + "); state changed since, retry replanned step")
                    : Decision.of(Handling.IGNORE, Intent.NONE,
                            "step failed (" + fact.detail()
                                    + "); state unchanged, identical retry refused");
            case INTEREST_SEEN -> ctx.interestForGoal()
                    ? Decision.of(Handling.QUEUE, Intent.REMEMBER,
                            "interest serves the current goal; remembered for its step")
                    : ctx.idleAllowed() && !ctx.activeGoal()
                            ? Decision.of(Handling.QUEUE, Intent.REMEMBER,
                                    "idle: interest remembered as a possible chore")
                            : Decision.of(Handling.IGNORE, Intent.REMEMBER,
                                    "interest is memory/POI only while a goal is active");
            case GOAL_DONE -> Decision.of(Handling.QUEUE, Intent.REPORT_DONE,
                    "report done, then idle/follow; idle never runs during an active goal");
            case INTENT_OUTCOME -> Decision.of(Handling.IGNORE, Intent.NONE,
                    "outcome recorded: " + fact.detail());
        };
    }

    /** Idle chores may start only with no active, queued or resumable goal. */
    public static boolean idleMayStart(Context ctx, boolean queuedGoal, boolean resumableGoal) {
        return !ctx.activeGoal() && !queuedGoal && !resumableGoal && ctx.idleAllowed()
                && ctx.playerPresent();
    }
}
