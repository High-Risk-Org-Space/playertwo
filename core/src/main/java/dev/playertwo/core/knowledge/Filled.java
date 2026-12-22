package dev.playertwo.core.knowledge;

/**
 * A filled container whose contents are not in its item id: a Tech Reborn cell of diesel and
 * an empty cell share {@code techreborn:cell}, so the planner knows the filled one as
 * {@code techreborn:cell|techreborn:diesel}. Without the fluid in the identity, carrying the
 * wrong fluid planned as carrying the right one and only failed at the machine, and a recipe
 * whose whole result is a filled cell (the distillation tower's diesel) could not be targeted
 * by an Obtain order at all. An empty container keeps its plain id.
 */
public final class Filled {
    private Filled() {}

    /** The planner identity of {@code item} holding {@code fluid}; plain where it holds nothing. */
    public static String qualify(String item, String fluid) {
        if (fluid == null || fluid.isEmpty() || fluid.equals("minecraft:empty")) return item;
        return item + "|" + fluid;
    }

    /** Whether this identity names a filled container rather than a plain item. */
    public static boolean isQualified(String id) {
        int bar = id.indexOf('|');
        return bar > 0 && id.substring(bar + 1).contains(":");
    }

    /** The item id under a qualified identity (itself where plain). */
    public static String base(String id) {
        return isQualified(id) ? id.substring(0, id.indexOf('|')) : id;
    }

    /** The fluid a qualified identity holds, or null where plain. */
    public static String fluid(String id) {
        return isQualified(id) ? id.substring(id.indexOf('|') + 1) : null;
    }
}
