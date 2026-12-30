package dev.playertwo.core.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.knowledge.ToolCoveragePolicy.Entry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ToolCoveragePolicyTest {
    private final ToolCatalog catalog = new ToolCatalog();

    @Test
    void healthyHigherTierToolCoversWornLowerTierSameKind() {
        var uncovered = ToolCoveragePolicy.uncoveredWorn(catalog, List.of(
                new Entry("minecraft:stone_pickaxe", false),
                new Entry("minecraft:iron_pickaxe", false),
                new Entry("minecraft:diamond_pickaxe", true)));
        assertEquals(Set.of(), uncovered);
    }

    @Test
    void healthyLowerTierToolDoesNotCoverWornHigherTier() {
        var uncovered = ToolCoveragePolicy.uncoveredWorn(catalog, List.of(
                new Entry("minecraft:stone_pickaxe", true),
                new Entry("minecraft:iron_pickaxe", false)));
        assertEquals(Set.of("minecraft:iron_pickaxe"), uncovered);
    }

    @Test
    void healthyToolOfDifferentKindDoesNotCoverWornTool() {
        var uncovered = ToolCoveragePolicy.uncoveredWorn(catalog, List.of(
                new Entry("minecraft:stone_pickaxe", false),
                new Entry("minecraft:diamond_axe", true)));
        assertEquals(Set.of("minecraft:stone_pickaxe"), uncovered);
    }

    @Test
    void sameItemAndNonCatalogItemsStillCoveredByExactHealthyMatch() {
        var coveredBow = ToolCoveragePolicy.uncoveredWorn(catalog, List.of(
                new Entry("minecraft:bow", false),
                new Entry("minecraft:bow", true)));
        assertEquals(Set.of(), coveredBow);

        var bareBow = ToolCoveragePolicy.uncoveredWorn(catalog, List.of(
                new Entry("minecraft:bow", false)));
        assertEquals(Set.of("minecraft:bow"), bareBow);
    }

    @Test
    void customCatalogToolCoversLowerTierWithoutHardcodedNames() {
        var custom = new ToolCatalog();
        custom.register("pickaxe", 3, "mod:cobalt_pickaxe");
        var uncovered = ToolCoveragePolicy.uncoveredWorn(custom, List.of(
                new Entry("minecraft:iron_pickaxe", false),
                new Entry("mod:cobalt_pickaxe", true)));
        assertEquals(Set.of(), uncovered);
        assertTrue(ToolCoveragePolicy.hasHigherTier(custom, "pickaxe", 2, Map.of("mod:cobalt_pickaxe", 1)));
        assertTrue(ToolCoveragePolicy.oreSpareSatisfied(custom, "pickaxe", 2, Map.of("mod:cobalt_pickaxe", 1), 2));
    }

    @Test
    void oreSpareSatisfiedRulesAcrossTiers() {
        assertFalse(ToolCoveragePolicy.oreSpareSatisfied(catalog, "pickaxe", 2, Map.of("minecraft:iron_pickaxe", 1), 2));
        assertTrue(ToolCoveragePolicy.oreSpareSatisfied(catalog, "pickaxe", 2, Map.of("minecraft:iron_pickaxe", 2), 2));
        assertTrue(ToolCoveragePolicy.oreSpareSatisfied(catalog, "pickaxe", 2, Map.of("minecraft:diamond_pickaxe", 1), 2));
        assertTrue(ToolCoveragePolicy.oreSpareSatisfied(catalog, "pickaxe", 3, Map.of("minecraft:diamond_pickaxe", 1), 2));
        assertFalse(ToolCoveragePolicy.oreSpareSatisfied(catalog, "pickaxe", 3, Map.of("minecraft:iron_pickaxe", 2), 2));
    }

    @Test
    void deterministicKindOfForSwordsAndAxes() {
        assertEquals("sword", catalog.kindOf("minecraft:iron_sword"));
        assertEquals("sword", catalog.kindOf("minecraft:diamond_sword"));
        assertEquals("axe", catalog.kindOf("minecraft:iron_axe"));
        var uncovered = ToolCoveragePolicy.uncoveredWorn(catalog, List.of(
                new Entry("minecraft:stone_sword", false),
                new Entry("minecraft:iron_sword", true)));
        assertEquals(Set.of(), uncovered);
    }
}
