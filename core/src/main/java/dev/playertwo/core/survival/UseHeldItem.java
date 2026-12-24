package dev.playertwo.core.survival;

/**
 * The use-held-item primitive's derivation: what using a held item means,
 * from the item's own use animation and components as the platform reports
 * them — never an id table, never a per-item executor. One executor holds
 * the item in the derived hand, uses it for its use duration, and finishes
 * through the item's own finish-using behaviour; this component only says
 * what kind of use that is and which hand it belongs in.
 */
public final class UseHeldItem {
    private UseHeldItem() {}

    public enum Kind {
        /** Use animation "eat": consumed over the use duration, nutrition into own hunger. */
        EAT,
        /** Use animation "drink": consumed over the use duration, effects/cure applied, remainder kept. */
        DRINK,
        /** Not consumed by using: held so its passive protection applies (death-save in offhand). */
        HOLD,
        /** No consumable/hold use derived from its data. */
        NONE
    }

    public enum Hand { MAIN, OFF }

    /** Facts the platform derives from one stack: animation name and component data. */
    public record Facts(String item, String useAnimation, int nutrition, double saturation,
                        double instantHeal, boolean harmful, boolean curesEffects,
                        boolean deathSave, int useDurationTicks) {
        public Facts {
            useAnimation = useAnimation == null ? "none" : useAnimation.toLowerCase(java.util.Locale.ROOT);
        }
    }

    public record Plan(Kind kind, Hand hand, int durationTicks, String reason) {
        public boolean usable() { return kind != Kind.NONE; }
    }

    /** Derive the use from animation first, components second: a drinkable cure is a drink, a held death-save is a hold. */
    public static Plan derive(Facts f) {
        return switch (f.useAnimation()) {
            case "eat" -> new Plan(Kind.EAT, Hand.MAIN, Math.max(1, f.useDurationTicks()),
                    "use animation eat, nutrition=" + f.nutrition());
            case "drink" -> new Plan(Kind.DRINK, Hand.MAIN, Math.max(1, f.useDurationTicks()),
                    "use animation drink" + (f.curesEffects() ? ", cures effects" : ""));
            default -> f.deathSave()
                    ? new Plan(Kind.HOLD, Hand.OFF, 0, "death-save derived from item data: hold in offhand")
                    : new Plan(Kind.NONE, Hand.MAIN, 0,
                            "no consumable use derived: animation=" + f.useAnimation());
        };
    }
}
