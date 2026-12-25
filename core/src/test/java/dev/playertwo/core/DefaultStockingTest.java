package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.category.inventory.DefaultStocking;
import dev.playertwo.core.category.inventory.DefaultStocking.Copy;
import dev.playertwo.core.knowledge.ToolCatalog;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DefaultStockingTest {
    private final ToolCatalog catalog = new ToolCatalog();

    private static Copy copy(String item, String kind, int tier, double left) {
        return new Copy(item, kind, tier, left);
    }

    /** A full fresh kit of every digging kind. */
    private static List<Copy> fullKit() {
        return List.of(
                copy("minecraft:stone_pickaxe", "pickaxe", 1, 1),
                copy("minecraft:stone_axe", "axe", 1, 1),
                copy("minecraft:stone_shovel", "shovel", 1, 1),
                copy("minecraft:stone_hoe", "hoe", 1, 1),
                copy("minecraft:shears", "shears", 0, 1));
    }

    @Test void coverageCountsAllAdequateTiersTogether() {
        var held = List.of(
                copy("minecraft:diamond_pickaxe", "pickaxe", 3, 1),
                copy("minecraft:stone_pickaxe", "pickaxe", 1, 0.5),
                copy("minecraft:wooden_pickaxe", "pickaxe", 0, 1));
        assertEquals(1.5, DefaultStocking.coverage(catalog, "pickaxe", held), 1e-9);
    }

    @Test void missingKindNeedsExactlyOneFirst() {
        var needs = DefaultStocking.assess(catalog, List.of(), Map.of(), k -> 5);
        assertEquals(ToolCatalog.DIGGING_KINDS.size(), needs.size());
        assertTrue(needs.stream().allMatch(n -> n.copies() == 1 && n.coverage() == 0));
    }

    @Test void wornSingleCopyNeedsSpareFreshPairNeedsNone() {
        var worn = new java.util.ArrayList<>(fullKit());
        worn.set(1, copy("minecraft:stone_axe", "axe", 1, 0.05));
        var needs = DefaultStocking.assess(catalog, worn, Map.of(), k -> 5);
        var axe = needs.stream().filter(n -> n.kind().equals("axe")).findFirst().orElseThrow();
        assertEquals(0.05, axe.coverage(), 1e-9);
        assertTrue(axe.copies() >= 1);

        var pair = new java.util.ArrayList<>(fullKit());
        pair.add(copy("minecraft:iron_axe", "axe", 2, 1));
        assertTrue(DefaultStocking.assess(catalog, pair, Map.of(), k -> 5).stream()
                .noneMatch(n -> n.kind().equals("axe")));
    }

    @Test void storedSpareIsWithdrawSourceBeforeCraft() {
        var worn = new java.util.ArrayList<>(fullKit());
        worn.set(0, copy("minecraft:stone_pickaxe", "pickaxe", 1, 0.05));
        var needs = DefaultStocking.assess(catalog, worn,
                Map.of("minecraft:iron_pickaxe", 1), k -> 5);
        var pick = needs.stream().filter(n -> n.kind().equals("pickaxe")).findFirst().orElseThrow();
        assertEquals(1, pick.withdraw());
        assertTrue(pick.reason().contains("storage"), pick.reason());
    }

    @Test void expensiveReplacementRaisesTargetCoverage() {
        assertTrue(DefaultStocking.targetCoverage(100) > DefaultStocking.targetCoverage(1));
        assertTrue(DefaultStocking.targetCoverage(100) <= 2.0);
        // One fresh + one half-worn covers a cheap replacement, not an expensive one.
        var held = new java.util.ArrayList<>(fullKit());
        held.add(copy("minecraft:stone_pickaxe", "pickaxe", 1, 0.5));
        assertTrue(DefaultStocking.assess(catalog, held, Map.of(), k -> 1).stream()
                .noneMatch(n -> n.kind().equals("pickaxe")));
        // Fresh + half-worn is over one full tool: no spare expedition
        // even when replacement is expensive.
        assertTrue(DefaultStocking.assess(catalog, held, Map.of(), k -> 100).stream()
                .noneMatch(n -> n.kind().equals("pickaxe")));
        // Worn single copy: expensive replacement restores more copies.
        var worn = new java.util.ArrayList<>(fullKit());
        worn.set(0, copy("minecraft:stone_pickaxe", "pickaxe", 1, 0.05));
        int cheap = DefaultStocking.assess(catalog, worn, Map.of(), k -> 1).stream()
                .filter(n -> n.kind().equals("pickaxe")).findFirst().orElseThrow().copies();
        int dear = DefaultStocking.assess(catalog, worn, Map.of(), k -> 100).stream()
                .filter(n -> n.kind().equals("pickaxe")).findFirst().orElseThrow().copies();
        assertTrue(dear > cheap, cheap + " vs " + dear);
    }

    @Test void noReplacementRouteDoesNotBlockWork() {
        var worn = new java.util.ArrayList<>(fullKit());
        worn.set(1, copy("minecraft:stone_axe", "axe", 1, 0.05));
        assertTrue(DefaultStocking.assess(catalog, worn, Map.of(),
                k -> Double.POSITIVE_INFINITY).isEmpty());
    }

    @Test void keepCopiesDerivesFromCoverageTarget() {
        assertEquals(3, DefaultStocking.keepCopies("pickaxe", 100));
        assertEquals(3, DefaultStocking.keepCopies("axe", 1));
        assertEquals(2, DefaultStocking.keepCopies("helmet", 100));
    }
}
