package dev.playertwo.core.plan;

/**
 * One player-like action with no outcome in its name — the only executors
 * (docs/taxonomy-composition-spec.md). Enchanting, smelting, ranching,
 * farming, hunting, building and sleeping are not primitives and have no
 * executor: they are goal compositions over these. Using an enchanting
 * table is {@link InteractWithBlock}; an enchanted-item goal composes
 * obtaining the item/materials, interacting with the table, and rerolling
 * or combining on an anvil for a desired outcome. Repetition, sequencing,
 * choice and prerequisites are composition ({@link Composition}), owned by
 * the planner/brain, never by the primitive.
 */
public sealed interface Primitive {
    /** Move the body to a target (cell, entity, place, dimension, owner);
     *  walk/dig/scaffold/swim/portal are costed means inside navigation.
     *  Mode: goto, follow, come, stay, explore. */
    record Navigate(String target, String mode) implements Primitive {
        public Navigate(String target) { this(target, "goto"); }
    }
    /** Break {@code block} blocks, keeping {@code item} drops, until {@code count} held. */
    record Dig(String block, String item, int count) implements Primitive {}
    /** Place {@code item} block items with intended {@code state} ("" for derived). */
    record Place(String item, int count, String state) implements Primitive {
        public Place(String item, int count) { this(item, count, ""); }
    }
    /**
     * Use a block: a station menu (enchanting table, anvil, grindstone,
     * furnace, brewing stand, machine, pattern provider), bed, door, lever,
     * container or altar, with {@code item} in hand / in the menu and
     * {@code option} naming the menu choice (wanted enchantment, combine,
     * empty, …). This is the whole of "enchanting" as an action.
     */
    record InteractWithBlock(String block, String item, String option) implements Primitive {
        public InteractWithBlock(String block, String item) { this(block, item, ""); }
    }
    /** Use held {@code item} on an entity: feed/breed, milk, shear, lead, trade. */
    record InteractWithEntity(String entity, String item, int count) implements Primitive {}
    /** Hit entities, keeping {@code item} drops, until {@code count} held. */
    record Attack(String entity, String item, int count) implements Primitive {}
    /** Eat, drink, throw, cast or shoot the held item. */
    record UseHeldItem(String item, int count) implements Primitive {}
    /** Move items: container/inventory/slot/world/place to container/inventory/slot/world/place. */
    record Transfer(String from, String to, String item, int count) implements Primitive {}
    /** Let game time pass for a stated condition: growth, processing, sleep. */
    record Wait(String condition) implements Primitive {}
    /** Look: scan containers, read a station, search coverage. */
    record Observe(String target) implements Primitive {}
}
