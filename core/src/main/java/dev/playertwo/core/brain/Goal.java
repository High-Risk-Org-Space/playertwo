package dev.playertwo.core.brain;

/** What the companion has been asked to do. */
public sealed interface Goal {
    record Obtain(String item, int count) implements Goal {}
    record Follow() implements Goal {}
    record Stay() implements Goal {}
    /** Remove everything standing higher than a marked block, in a square around it. */
    record Flatten() implements Goal {}
    /** Feed whatever fuel-burning blocks are nearby from what's carried. No reading of power or mana levels: just top them up. */
    record Refuel() implements Goal {}
    /** Report on the smeltery nearby, or empty it into blocks, ingots and nuggets. */
    record Smeltery(boolean empty) implements Goal {}
    /** Harvest ripe crops nearby and replant them, until told otherwise. */
    record Farm() implements Goal {}
    /** Put surplus into storage, keeping tools, armour and a stack of scaffolding blocks; then resume what it was doing. */
    record Unload() implements Goal {}
    /** Take up to {@code count} of {@code item} to {@code to}: "owner" or the name of a marked place. */
    record Deliver(String item, int count, String to) implements Goal {}
    /** Walk to a marked place and stay there. */
    record GoTo(String place) implements Goal {}
    /** One kind of area work around where it was ordered, until there has been nothing to do for a while. */
    record Job(String job, int radius) implements Goal {}
    /** Work through the standing work orders, following the day's schedule. */
    record Duty() implements Goal {}
    /** Look into the containers nearby and remember what's in them. */
    record Scan() implements Goal {}
    /** Fight the ender dragon here: crystals first (pillaring up to caged ones), then the perch, then wait at the exit portal. */
    record DragonFight() implements Goal {}
    /** Bring the dragon back: craft any missing end crystals and place four on the exit portal's bedrock edges. */
    record RespawnDragon() implements Goal {}
    /** Enchant {@code item} at an enchanting table; empty item means the best unenchanted gear carried,
     *  and {@code enchantment} (a path like "sharpness", or empty) is the clue to insist on. */
    record Enchant(String item, String enchantment) implements Goal {}
    /** Anvil work on {@code item}: repair it (material or a spare copy) or combine two copies into one.
     *  Empty item means whatever carried gear needs it most. */
    record Anvil(String item, boolean combine) implements Goal {}
    /** Strip the enchantments off {@code item} at a grindstone, taking the experience back. */
    record Grindstone(String item) implements Goal {}
    /**
     * Long-range exploration: {@code kind} is "stronghold" (eye-of-ender triangulation), "fortress" (an
     * east-west sweep in the nether) or a cardinal direction to travel; {@code distance} caps a cardinal leg
     * (0 = the default leg). Ends when the place is found / the leg is walked, or when the search budget runs out.
     */
    record Explore(String kind, int distance) implements Goal {}

    /** Goals that end by themselves; the others carry on until replaced, so nothing queued behind them would ever run. */
    default boolean finite() {
        return this instanceof Obtain || this instanceof Flatten || this instanceof Refuel || this instanceof Smeltery || this instanceof Unload
                || this instanceof Deliver || this instanceof Job || this instanceof Scan
                || this instanceof DragonFight || this instanceof RespawnDragon
                || this instanceof Enchant || this instanceof Anvil || this instanceof Grindstone
                || this instanceof Explore;
    }
}
