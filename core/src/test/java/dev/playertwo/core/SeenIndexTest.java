package dev.playertwo.core;

import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.core.knowledge.Source;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeenIndexTest {
    @Test
    void copiesKeepPriorsAndGrownButNotAnotherCompanionsCounts() {
        SeenIndex template = new SeenIndex();
        template.prior("minecraft:oak_log", 1.3);
        template.grows("minecraft:wheat");
        template.replace(Map.of("minecraft:wheat", 12, "minecraft:gold_ore", 8));

        SeenIndex mine = template.copy();
        SeenIndex other = template.copy();
        mine.replace(Map.of("minecraft:wheat", 12));
        other.replace(Map.of());

        Source wheat = new Source(Source.Kind.BLOCK, "minecraft:wheat", 1, 16);
        Source oak = new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 3);
        assertEquals(0.02, mine.factor(wheat));
        assertTrue(Double.isInfinite(other.factor(wheat)), "another companion's scan must not make ripe wheat vanish here");
        assertEquals(1.3, mine.factor(oak), "shared prior survives the copy");
        assertEquals(0, mine.count("minecraft:gold_ore"), "template counts are not inherited");

        template.seenOnly("minecraft:hay_block");
        SeenIndex dismantle = template.copy();
        Source hay = new Source(Source.Kind.BLOCK, "minecraft:hay_block", 1, 1.5);
        assertTrue(Double.isInfinite(dismantle.factor(hay)), "unseen hay bale must not trigger a wander");
        dismantle.replace(Map.of("minecraft:hay_block", 2));
        assertTrue(Double.isFinite(dismantle.factor(hay)), "a hay bale in sight is a real source");
    }

    @Test
    void seenOnlyPlacedFormWithSurfaceRouteIsNotSearchedUnseen() {
        SeenIndex seen = new SeenIndex();
        seen.seenOnly("minecraft:hay_block");
        Source haySurface = new Source(Source.Kind.BLOCK, "minecraft:hay_block", 1, 1.5, null, false, null,
                Source.Search.SURFACE);
        assertTrue(Double.isInfinite(seen.factor(haySurface)),
                "unseen placed form must not beat known production via surface search");
        seen.replace(Map.of("minecraft:hay_block", 1));
        assertTrue(Double.isFinite(seen.factor(haySurface)), "placed form in sight is dismantlable");
    }

    @Test
    void habitatBlockedSourceIsInfiniteUnseenAndGatherableSeen() {
        SeenIndex seen = new SeenIndex();
        seen.setBlocked(java.util.Set.of("minecraft:hoglin", "minecraft:crimson_fungus"));
        Source hoglin = new Source(Source.Kind.MOB, "minecraft:hoglin", 0.42, 18);
        Source cow = new Source(Source.Kind.MOB, "minecraft:cow", 1.5, 9);
        assertTrue(Double.isInfinite(seen.factor(hoglin)), "nether habitat must not price as overworld search");
        assertTrue(Double.isFinite(seen.factor(cow)));
        seen.replace(Map.of("minecraft:hoglin", 1));
        assertTrue(Double.isFinite(seen.factor(hoglin)), "a hoglin actually in sight is gatherable");
    }

    @Test
    void grownWithDeclaredSearchRouteIsSearchableUnseen() {
        SeenIndex seen = new SeenIndex();
        seen.grows("minecraft:sugar_cane");
        Source cane = new Source(Source.Kind.BLOCK, "minecraft:sugar_cane", 2, 1, null, false, null,
                Source.Search.WATERSIDE);
        Source seenOnly = new Source(Source.Kind.BLOCK, "minecraft:sugar_cane", 2, 1);
        assertTrue(Double.isFinite(seen.factor(cane)), "declared waterside search must price unseen cane");
        assertTrue(Double.isInfinite(seen.factor(seenOnly)), "seen-only grown source stays seen-only");
    }

    @Test
    void ripeGrownBlockInSightBeatsGrowing() {
        SeenIndex seen = new SeenIndex();
        seen.grows("minecraft:wheat");
        seen.replace(Map.of("minecraft:wheat", 5));
        Source ripe = new Source(Source.Kind.BLOCK, "minecraft:wheat", 1, 1.5, null, false, null,
                Source.Search.SURFACE);
        Source grow = new Source(Source.Kind.GROW, "minecraft:wheat", 1, 1.5, null, false, null,
                Source.Search.SURFACE);
        assertTrue(seen.factor(ripe) < seen.factor(grow),
                "a ripe crop in sight is harvested before planting another");
        seen.replace(Map.of());
        assertTrue(Double.isInfinite(seen.factor(ripe)),
                "unseen ripe crop is not a surface search");
    }

    @Test
    void habitatReachabilitySeparatesOffHabitatMobsAndProspectSearch() {
        SeenIndex seen = new SeenIndex();
        seen.prior("minecraft:ghast", 7.5);
        seen.prior("minecraft:coal_ore", 2.0);
        seen.setBlocked(java.util.Set.of("minecraft:ghast", "minecraft:crimson_fungus"));
        Source ghast = new Source(Source.Kind.MOB, "minecraft:ghast", 0.5, 9);
        Source fungus = new Source(Source.Kind.BLOCK, "minecraft:crimson_fungus", 1, 2);
        Source coal = new Source(Source.Kind.BLOCK, "minecraft:coal_ore", 1, 4, "pickaxe:wood", true);
        assertTrue(Double.isInfinite(seen.factor(ghast)));
        assertEquals(7.5, seen.offHabitatFactor(ghast), 1e-9);
        assertTrue(Double.isInfinite(seen.offHabitatFactor(fungus)));
        assertTrue(seen.factor(coal) > 2.0, "unseen prospectable ore includes prospecting search cost");
    }
}
