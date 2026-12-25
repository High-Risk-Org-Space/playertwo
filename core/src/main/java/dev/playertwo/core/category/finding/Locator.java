package dev.playertwo.core.category.finding;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finding scope and locator-item route (docs/find-compass-spec.md).
 * Finding is biome/xyz-scoped: biome, structure and xyz targets are in;
 * anything else is excluded with a named reason, never wandered after.
 * A locator item (Nature's Compass, Explorer's Compass, any mod's) is
 * adapter-declared data — item id to kind — used through the general
 * Using path; this component only decides the route and reads the
 * target/coordinates the locator mod wrote into the item's data,
 * whatever keys it used. No compass executor, no per-mod key table.
 */
public final class Locator {
    private Locator() {}

    public enum Kind { BIOME, STRUCTURE, XYZ, OTHER }

    public enum Route { COMPASS, OBTAIN_COMPASS, FALLBACK_SEARCH, EXCLUDED }

    /** A find target: kind plus id (biome/structure) or xyz text. */
    public record Target(Kind kind, String id) {
        public boolean inScope() { return kind != Kind.OTHER; }
        public String excludedReason() {
            return id + " is not biome/xyz-locatable: finding covers biomes, structures and coordinates only";
        }
    }

    /** One carried locator stack as the platform reports it: item id, declared kind, item-data text. */
    public record Carried(String item, String declaredKind, String data) {}

    public record Decision(Route route, String item, Integer x, Integer y, Integer z, String reason) {}

    /** Parse an explore kind: "biome:<id>", "structure:<id>", "xyz:<x>,<y>,<z>", else OTHER. */
    public static Target target(String exploreKind) {
        if (exploreKind == null) return new Target(Kind.OTHER, "");
        if (exploreKind.startsWith("biome:")) return new Target(Kind.BIOME, exploreKind.substring(6));
        if (exploreKind.startsWith("structure:")) return new Target(Kind.STRUCTURE, exploreKind.substring(10));
        if (exploreKind.startsWith("xyz:")) return new Target(Kind.XYZ, exploreKind.substring(4));
        return new Target(Kind.OTHER, exploreKind);
    }

    /**
     * Route for a target: carried matching locator naming this target in
     * its data (coordinates read from that data) -> COMPASS; else an
     * obtainable locator item -> OBTAIN_COMPASS; else FALLBACK_SEARCH
     * (biome/xyz ring search). Out-of-scope -> EXCLUDED, named.
     */
    public static Decision decide(Target target, List<Carried> carried, String obtainableItem) {
        if (!target.inScope())
            return new Decision(Route.EXCLUDED, null, null, null, null, target.excludedReason());
        if (target.kind() == Kind.XYZ)
            return new Decision(Route.FALLBACK_SEARCH, null, null, null, null,
                    "xyz target: navigate/search directly, no locator needed");
        String wantKind = target.kind() == Kind.BIOME ? "biome" : "structure";
        for (Carried c : carried) {
            if (!wantKind.equals(c.declaredKind())) continue;
            Optional<int[]> coords = coordsFor(c.data(), target.id());
            if (coords.isPresent()) {
                int[] v = coords.get();
                return new Decision(Route.COMPASS, c.item(), v[0], v.length > 2 ? v[1] : null,
                        v[v.length - 1], c.item() + " data names " + target.id()
                        + " at " + v[0] + "," + v[v.length - 1]);
            }
        }
        if (obtainableItem != null && carried.stream().noneMatch(c -> c.item().equals(obtainableItem)))
            return new Decision(Route.OBTAIN_COMPASS, obtainableItem, null, null, null,
                    "no carried " + wantKind + " locator; " + obtainableItem + " obtainable via planner");
        return new Decision(Route.FALLBACK_SEARCH, null, null, null, null,
                "no usable " + wantKind + " locator naming " + target.id() + "; biome/xyz search");
    }

    /**
     * Coordinates a locator wrote for {@code targetId}, read generically
     * from item-data text: the target id must appear, and x/z integers
     * under keys containing x/z (FoundX, x, posX, ...) are read; y when
     * present. Returns {x,z} or {x,y,z}; empty when the data names a
     * different target or no coordinates — an uncalibrated locator.
     */
    public static Optional<int[]> coordsFor(String data, String targetId) {
        if (data == null || targetId == null || !data.contains(targetId)) return Optional.empty();
        Integer x = coord(data, 'x'), z = coord(data, 'z'), y = coord(data, 'y');
        if (x == null || z == null) return Optional.empty();
        return Optional.of(y == null ? new int[]{x, z} : new int[]{x, y, z});
    }

    private static Integer coord(String data, char axis) {
        // key containing the axis letter (case-insensitive), then : or = then integer
        Matcher m = Pattern.compile("(?i)\"?[A-Za-z_]*" + axis + "[A-Za-z_]*\"?\\s*[:=]\\s*(-?\\d+)")
                .matcher(data);
        Integer found = null;
        while (m.find()) {
            String key = m.group(0);
            // Skip keys that merely contain the letter inside another word
            // (e.g. "maxDistance" for x, "size" for z): axis must start a
            // word part — key start, after _ , or capitalised axis.
            String k = key.replaceAll("[\"\\s:=].*$", "");
            if (axisPart(k, axis)) found = Integer.parseInt(m.group(1));
        }
        return found;
    }

    private static boolean axisPart(String key, char axis) {
        for (int i = 0; i < key.length(); i++) {
            if (Character.toLowerCase(key.charAt(i)) != axis) continue;
            if (i == 0 || key.charAt(i - 1) == '_' || Character.isUpperCase(key.charAt(i))) return true;
        }
        return false;
    }
}
