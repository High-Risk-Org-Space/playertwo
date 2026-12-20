package dev.playertwo.core.adapter;

import java.util.List;

/**
 * How the companion performs a recipe type.
 * <ul>
 *   <li>{@code HAND}: crafting grid / inventory, no station.</li>
 *   <li>{@code STATION}: place or find {@code station}, insert inputs (and {@code fuel} if listed), wait, collect.</li>
 *   <li>{@code requires} (any mode): items, any one of which must be held but is not consumed (a knife for a cutting board).</li>
 *   <li>{@code STATION_TOOL}: like STATION but the companion applies a tool by hand (cutting boards, anvils).</li>
 *   <li>{@code MACHINE}: a station that must already be standing and powered (rotation, energy, mana): insert, wait, collect.
 *       Never crafted or placed as a single block; a few are raised whole by a blueprint (see Blueprints.forStation).</li>
 *   <li>{@code DROP}: like MACHINE, but the inputs are thrown onto the standing station (apothecary, mana pool, altar).</li>
 *       With {@code requires} (a wand), the last input is thrown after a pause and the station is clicked with that tool until it takes.</li>
 *   <li>{@code TRANSFORM}: set the input down as blocks around a standing station that changes them over time (pure daisy).</li>
 *   <li>{@code APPLY}: place the first input as a block and right-click it with the second.</li>
 *   <li>{@code POLISH}: hold a {@code requires} tool in one hand and the input in the other, and use it.</li>
 *   <li>{@code PEDESTAL}: set the inputs on the pedestals around a standing station, put the last into the station, wait.</li>
 *   <li>{@code CAST}: put the cast on a casting table or basin whose faucet is fed with the fluid, open the faucet, wait.</li>
 *   <li>{@code UNSUPPORTED}: planner ignores recipes of this type.</li>
 * </ul>
 */
/**
 * @param waitSeconds how long one run may take before the station is judged dead (a coke
 *                    oven's 90-second run is not a broken machine); the adapter pack's "wait"
 * @param byproducts  items a run leaves in the station beside the result, taken out with it
 *                    so they cannot fill the station and stop it (blast-furnace slag)
 * @param fuelPer     runs one item of each {@code fuel} alternative covers, parallel to
 *                    {@code fuel}; empty means eight for every one (a coal in a furnace).
 *                    A pack writes a shorter-lived fuel as {@code "minecraft:oak_planks@1.5"}.
 */
public record RecipeSupport(Mode mode, String station, double cost, List<String> fuel, List<String> requires,
                            int waitSeconds, List<String> byproducts, List<Double> fuelPer) {
    public RecipeSupport {
        fuelPer = fuelPer == null ? List.of() : List.copyOf(fuelPer);
        if (!fuelPer.isEmpty() && fuelPer.size() != fuel.size())
            throw new IllegalArgumentException("fuelPer must run parallel to fuel");
    }
    public enum Mode { HAND, STATION, STATION_TOOL, MACHINE, DROP, TRANSFORM, APPLY, POLISH, PEDESTAL, CAST, UNSUPPORTED }
    public static final RecipeSupport UNSUPPORTED = new RecipeSupport(Mode.UNSUPPORTED, null, Double.MAX_VALUE, List.of(), List.of());
    public RecipeSupport(Mode mode, String station, double cost, List<String> fuel, List<String> requires,
                         int waitSeconds, List<String> byproducts) {
        this(mode, station, cost, fuel, requires, waitSeconds, byproducts, List.of());
    }
    public RecipeSupport(Mode mode, String station, double cost, List<String> fuel, List<String> requires) {
        this(mode, station, cost, fuel, requires, 60, List.of());
    }
    /** Runs one item of this fuel alternative covers. */
    public double fuelPer(String item) {
        int i = fuel.indexOf(item);
        return i >= 0 && !fuelPer.isEmpty() ? fuelPer.get(i) : 8.0;
    }
    public RecipeSupport(Mode mode, String station, double cost) { this(mode, station, cost, List.of(), List.of()); }
    public RecipeSupport(Mode mode, String station, double cost, List<String> fuel) { this(mode, station, cost, fuel, List.of()); }
    /** The station must already be standing in the world. */
    public boolean standingOnly() { return mode == Mode.MACHINE || mode == Mode.DROP || mode == Mode.TRANSFORM || mode == Mode.PEDESTAL || mode == Mode.CAST; }
    public boolean supported() { return mode != Mode.UNSUPPORTED; }
}
