package dev.playertwo.core.brain;

import java.util.List;

/** What the companion has been asked to do. A goal is an outcome label, never an
 * executor: every goal composes primitives
 * ({@code dev.playertwo.core.plan.Composition#ofGoal},
 * docs/architecture-spec.md). Enchanting, for example, is obtaining
 * the item/materials plus interacting with an enchanting table, with
 * reroll/anvil composition for a desired outcome. */
public sealed interface Goal {
    record Obtain(String item, int count) implements Goal {}
    record Follow() implements Goal {}
    /** Come to the owner and stop on arrival (finite, unlike Follow). */
    record Come() implements Goal {}
    record Stay() implements Goal {}
    /** Sleep in a bed: obtain/place via planner if none standing, set respawn, sleep when game allows. */
    record Sleep() implements Goal {}
    /** Remove everything standing higher than a marked block, in a square around it. */
    record Flatten() implements Goal {}
    /** Feed whatever fuel-burning blocks are nearby from what's carried. No reading of power or mana levels: just top them up. */
    record Refuel() implements Goal {}
    /**
     * Put about {@code lp} life essence into a nearby blood altar (Blood Magic): sacrifice a
     * mob standing by the altar with a dagger of sacrifice if one is there, else give its own
     * health with a sacrificial dagger, eating to recover. Stops short, with a reason, when
     * it is too hurt and has nothing to eat.
     */
    record Sacrifice(int lp) implements Goal {}
    /**
     * Put about {@code lp} life essence into the soul network a carried blood orb is bound to:
     * the orb goes into a nearby blood altar and the sacrifice order's LP drains through it into
     * its owner's network, then the orb comes back out. The orb must already be bound by its
     * owner (right-click): Blood Magic refuses fake players, so the companion cannot bind an
     * orb or start a network of its own, and an unbound orb is refused with that reason.
     */
    record ChargeOrb(int lp) implements Goal {}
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
     * Encode a blank AE2 pattern for {@code item} (its crafting recipe where one exists, else a
     * processing pattern from the recipe the planner knows) and fit it into a pattern provider
     * standing nearby, so the network can autocraft it. A blank pattern is gathered through the
     * planner first where none is carried.
     */
    record EncodePattern(String item) implements Goal {}
    /**
     * One block of a {@link Build}, at an offset from where the companion stood when the order
     * started. {@code exact} cells must hold that block itself (a portal frame); the rest are
     * satisfied by any solid block already standing there. {@code state} is comma-separated
     * blockstate properties a machine needs to work ("axis=z", "facing=west"); properties the
     * placed block does not have are ignored, so one cell can accept either of two source blocks.
     * {@code optional} marks interior/furnishing placements placed after the required shell
     * completes and skipped when their material cannot be gathered.
     */
    record Placement(int x, int y, int z, String item, boolean exact, String state, boolean optional) {
        public Placement {
            if (state == null) state = "";
        }
        public Placement(int x, int y, int z, String item, boolean exact, String state) {
            this(x, y, z, item, exact, state, false);
        }
        public Placement(int x, int y, int z, String item) { this(x, y, z, item, false, "", false); }
        public Placement(int x, int y, int z, String item, boolean exact) { this(x, y, z, item, exact, "", false); }
        /** An exact cell facing a given horizontal direction (e.g. "north" -> "facing=north"). */
        public Placement(int x, int y, int z, String item, String facing) {
            this(x, y, z, item, true, facing == null || facing.isEmpty() ? "" : (facing.contains("=") ? facing : "facing=" + facing), false);
        }
        /** Horizontal direction name from {@code state} ("facing=north" -> "north"), or empty if unset. */
        public String facing() {
            for (String part : state.split(",")) {
                if (part.startsWith("facing=")) return part.substring("facing=".length());
            }
            return "";
        }
    }
    /**
     * The last step of a {@link Build} whose blocks only become a machine when worked with a
     * tool: use {@code tool} on the cell at the offset, from its {@code face} side, until that
     * cell holds {@code formed} (an Immersive Engineering cube hammered into a coke oven).
     * The tool is gathered through the planner like the materials, but is not consumed.
     */
    record Finish(String tool, int x, int y, int z, String face, String formed) {}
    /**
     * Put blocks at given positions: gather the materials through the planner, then place them.
     * Layouts live in {@code dev.playertwo.core.blueprint.Blueprints}; the item of a placement may be
     * a placeholder group (see {@code Blueprints.GROUPS}) the brain resolves to a real item first.
     * {@code finish} is null unless the placed blocks still need forming into a machine.
     *
     * <p>Regular building (a shelter, a stated layout) is this goal with no {@code formed}
     * cells: repeating the Place primitive. Build capability is a modded multi-block
     * structure following its recipe declaration: {@code formed} is the validation pattern
     * the declaration states (blocks, positions, orientation that must read back standing
     * after placement and any forming finish) and the build only succeeds when every formed
     * cell reads back as declared. Placing the cells alone never reports a structure built.
     */
    record Build(String name, List<Placement> placements, Finish finish, List<Placement> formed) implements Goal {
        public Build {
            if (name == null || name.isBlank() || placements == null || placements.isEmpty() || placements.size() > 1024)
                throw new IllegalArgumentException("a build needs a name and 1..1024 placements");
            placements = List.copyOf(placements);
            formed = formed == null ? List.of() : List.copyOf(formed);
        }
        public Build(String name, List<Placement> placements, Finish finish) { this(name, placements, finish, List.of()); }
        public Build(String name, List<Placement> placements) { this(name, placements, null, List.of()); }
        /** Whether this build is a declared multi-block structure (formed validation), not regular building. */
        public boolean structure() { return !formed.isEmpty() || finish != null; }
        @Override public String toString() { return "Build[" + name + ", " + placements.size() + " blocks]"; }
    }
    /**
     * Long-range exploration: {@code kind} is "stronghold" (eye-of-ender triangulation), "fortress" (an
     * east-west sweep in the nether) or a cardinal direction to travel; {@code distance} caps a cardinal leg
     * (0 = the default leg). Ends when the place is found / the leg is walked, or when the search budget runs out.
     */
    record Explore(String kind, int distance) implements Goal {}
    /**
     * After a player-like death respawn: go back to where it fell, pick its dropped things
     * (or empty its grave) back up, then resume {@code then}. Death interrupts work; it does
     * not cancel the order.
     */
    record Retrieve(String dim, int x, int y, int z, Goal then) implements Goal {}

    /** Goals that end by themselves; the others carry on until replaced, so nothing queued behind them would ever run. */
    default boolean finite() {
        return this instanceof Obtain || this instanceof Flatten || this instanceof Refuel || this instanceof Sacrifice || this instanceof ChargeOrb || this instanceof Smeltery || this instanceof Unload
                || this instanceof Deliver || this instanceof Job || this instanceof Scan || this instanceof Build
                || this instanceof DragonFight || this instanceof RespawnDragon
                || this instanceof Enchant || this instanceof Anvil || this instanceof Grindstone || this instanceof EncodePattern
                || this instanceof Explore || this instanceof Retrieve || this instanceof Come || this instanceof Sleep;
    }
}
