package dev.playertwo.core.work;

/**
 * Area-harvest decision (primitive-components spec, Gather): one
 * mechanism for every legacy area job (sugarcane, melon, cocoa, grass,
 * snow, amethyst, modded equivalents). The platform derives facts from
 * the block, its sampled drops and its neighbours; no block id is
 * consulted here. Renewable supply is left standing: a column crop's
 * base, an unripe age, a stem's unripe fruit and a low-yield growth
 * variant (amethyst bud) are not harvested.
 */
public final class AreaHarvest {
    private AreaHarvest() {}

    /** Facts the platform derives for one candidate block in the area. */
    public record Facts(boolean familyMatch, boolean dropsSomething, boolean ripe,
                        boolean columnPlant, boolean aboveBase, boolean stemFruit,
                        boolean besideStem, boolean replaceablePlant, boolean layered,
                        boolean fullCube, boolean maxYieldVariant) {}

    public record Decision(boolean harvest, String reason) {}

    public static Decision decide(Facts f) {
        if (!f.familyMatch()) return new Decision(false, "not the ordered family");
        if (!f.dropsSomething()) return new Decision(false, "sampled drops give nothing");
        if (!f.ripe()) return new Decision(false, "not ripe yet, leave to grow");
        if (f.stemFruit())
            return f.besideStem()
                    ? new Decision(true, "fruit beside its stem, stem keeps producing")
                    : new Decision(false, "fruit with no stem is placed decoration");
        if (f.columnPlant())
            return f.aboveBase()
                    ? new Decision(true, "column crop above its renewable base")
                    : new Decision(false, "column base is the renewable supply, leave it");
        if (f.replaceablePlant()) return new Decision(true, "replaceable plant with sampled drops");
        if (f.layered()) return new Decision(true, "layered block, shovel the layer");
        if (f.fullCube()) return new Decision(false, "full-cube block is building material, not a harvest");
        if (!f.maxYieldVariant()) return new Decision(false, "growth variant below max sampled yield, leave to mature");
        return new Decision(true, "ripe max-yield variant with sampled drops");
    }
}
