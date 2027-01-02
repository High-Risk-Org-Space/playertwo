package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.category.placing.ScaffoldReservation;
import dev.playertwo.core.category.placing.ScaffoldReservation.Cell;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScaffoldReservationTest {
    @Test
    void tracksOwnAndTransitScaffoldConsistently() {
        ScaffoldReservation res = new ScaffoldReservation();
        res.pushScaffold(10, 64, 5);
        res.pushScaffold(10, 65, 5);
        assertEquals(2, res.scaffoldSize());
        assertTrue(res.containsActiveScaffold(10, 64, 5));
        assertTrue(res.isOwnScaffold(10, 65, 5));

        res.moveTopToTransit();
        assertEquals(1, res.scaffoldSize());
        assertFalse(res.containsActiveScaffold(10, 65, 5));
        assertTrue(res.isOwnScaffold(10, 65, 5), "transit scaffold stays protected as own scaffold");

        res.clearScaffold();
        assertTrue(res.isScaffoldEmpty());
        assertTrue(res.isOwnScaffold(10, 65, 5), "clearing active stack preserves transit protection");
        assertNull(res.popScaffold());
    }

    @Test
    void protectsOneThickBridgeAndUnderfootSupport() {
        ScaffoldReservation res = new ScaffoldReservation();
        // Directly underfoot is always protected.
        assertTrue(res.isProtectedFromScaffoldHarvest(5, 63, 5, 5, 64, 5, false));
        // Adjacent block below feet over open air/fluid (1-thick bridge/floor) is protected.
        assertTrue(res.isProtectedFromScaffoldHarvest(6, 63, 5, 5, 64, 5, true));
        // Supported ground block below feet (solid underneath) may be mined as scaffold.
        assertFalse(res.isProtectedFromScaffoldHarvest(6, 63, 5, 5, 64, 5, false));
        // Block at feet height or above with solid support is not protected unless own/reserved.
        assertFalse(res.isProtectedFromScaffoldHarvest(6, 64, 5, 5, 64, 5, true));
    }

    @Test
    void reservesActiveBuildPlacementsAndPortalShelterPrepCells() {
        ScaffoldReservation res = new ScaffoldReservation();
        Goal.Build portal = Blueprints.portal();
        res.setActiveBuild(portal.name(), 10, 64, 20, portal.placements());

        // Portal frame placement cells
        assertTrue(res.isBuildPlacementCell(9, 64, 20));
        assertTrue(res.isBuildReservedCell(9, 64, 20));
        assertTrue(res.isBuildReservedCell(10, 63, 20));
        // Portal interior (dx 0..1, dy 0..2, dz 0) is reserved against torches/mining, but not a placement cell.
        assertFalse(res.isBuildPlacementCell(10, 64, 20));
        assertTrue(res.isBuildReservedCell(10, 64, 20));
        assertTrue(res.isBuildReservedCell(11, 66, 20));
        // Outside portal frame is unreserved.
        assertFalse(res.isBuildReservedCell(10, 64, 21));

        Goal.Build shelter = Blueprints.shelter();
        res.setActiveBuild(shelter.name(), 0, 70, 0, shelter.placements());
        // Shelter wall placement
        assertTrue(res.isBuildPlacementCell(-2, 70, 0));
        // Shelter interior and south doorway (dx=0, dz=2, dy=0..1) are reserved.
        assertFalse(res.isBuildPlacementCell(0, 70, 0));
        assertTrue(res.isBuildReservedCell(0, 70, 0));
        assertTrue(res.isBuildReservedCell(0, 71, 2));
        assertFalse(res.isBuildReservedCell(0, 70, 3));
        // Active build cells are protected from scaffold harvest.
        assertTrue(res.isProtectedFromScaffoldHarvest(-2, 70, 0, 5, 70, 5, false));

        res.clearActiveBuild();
        assertFalse(res.isBuildReservedCell(-2, 70, 0));
    }

    @Test
    void rejectsNonFullHazardAndUtilityBlocksAsScaffold() {
        assertTrue(ScaffoldReservation.isValidScaffoldItem("minecraft:cobblestone", true, true, false, false));
        assertTrue(ScaffoldReservation.isValidScaffoldItem("minecraft:glass", true, true, false, false));
        assertTrue(ScaffoldReservation.isValidScaffoldItem("minecraft:netherrack", true, true, false, false));

        // Explicit hazard/utility rejections even when block shape is full
        for (String id : List.of(
                "minecraft:crafting_table", "minecraft:obsidian", "minecraft:crying_obsidian",
                "minecraft:tnt", "minecraft:cactus", "minecraft:magma_block",
                "minecraft:smithing_table", "minecraft:loom")) {
            assertFalse(ScaffoldReservation.isValidScaffoldItem(id, true, true, false, false), id);
        }
        // Non-full, falling, block-entity, or non-block items
        assertFalse(ScaffoldReservation.isValidScaffoldItem("minecraft:oak_slab", true, false, false, false));
        assertFalse(ScaffoldReservation.isValidScaffoldItem("minecraft:sand", true, true, true, false));
        assertFalse(ScaffoldReservation.isValidScaffoldItem("minecraft:furnace", true, true, false, true));
        assertFalse(ScaffoldReservation.isValidScaffoldItem("minecraft:chest", true, false, false, true));
        assertFalse(ScaffoldReservation.isValidScaffoldItem("minecraft:stick", false, false, false, false));
    }

    @Test
    void restockReentrancyGuardPreventsNestedEntry() {
        ScaffoldReservation res = new ScaffoldReservation();
        assertFalse(res.isInRestock());
        assertTrue(res.tryEnterRestock());
        assertTrue(res.isInRestock());
        assertFalse(res.tryEnterRestock());
        res.exitRestock();
        assertFalse(res.isInRestock());
        assertTrue(res.tryEnterRestock());
    }

    @Test
    void teardownKeepsElevatedGroundedTerrainAndUnwindsHighPillars() {
        double reachSq = 3.6 * 3.6;
        // Grounded at y=70 off scaffold, scaffold at y=68 out of reach -> abandon to keep elevation.
        assertTrue(ScaffoldReservation.shouldAbandonTeardownBelowElevation(true, 70.0, 68, 25.0, reachSq, false));
        // Within reach -> still mineable without descending.
        assertFalse(ScaffoldReservation.shouldAbandonTeardownBelowElevation(true, 70.0, 68, 4.0, reachSq, false));
        // Standing on scaffold itself -> do not abandon.
        assertFalse(ScaffoldReservation.shouldAbandonTeardownBelowElevation(true, 70.0, 68, 25.0, reachSq, true));
        // Underfoot on ground/shallow ledge -> skip/transit; high pillar (>=3 open below) -> allow step-back unwind.
        assertTrue(ScaffoldReservation.shouldSkipUnderfootOnTeardown(true, false, true, true));
        assertFalse(ScaffoldReservation.shouldSkipUnderfootOnTeardown(true, true, true, true));
        assertFalse(ScaffoldReservation.shouldSkipUnderfootOnTeardown(false, false, false, false));
    }

    @Test
    void shelterFootprintCoversStandingShelterBoxOnly() {
        assertTrue(ScaffoldReservation.isShelterCell(0, 71, 1, 0, 70, 1));
        assertTrue(ScaffoldReservation.isShelterCell(0, 71, 1, 1, 72, -1));
        assertTrue(ScaffoldReservation.isShelterCell(0, 71, 1, -2, 73, 3));
        assertFalse(ScaffoldReservation.isShelterCell(0, 71, 1, 3, 71, 1));
        assertFalse(ScaffoldReservation.isShelterCell(0, 71, 1, 0, 69, 1));
        assertFalse(ScaffoldReservation.isShelterCell(0, 71, 1, 0, 74, 1));
    }
}
