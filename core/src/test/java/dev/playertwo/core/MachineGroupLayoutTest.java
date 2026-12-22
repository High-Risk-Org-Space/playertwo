package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.machine.MachineConnections;
import dev.playertwo.core.machine.MachineGroupLayout;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Grouped-machine placement: a chain declared without positions is arranged for short
 * conduit runs and shared pipelines, reuses standing pipelines carrying the same thing,
 * and never does worse than the naive row it replaces.
 */
class MachineGroupLayoutTest {

    private static MachineConnections.Need need(String id, MachineConnections.Kind kind) {
        return new MachineConnections.Need(id, kind);
    }

    private static List<MachineGroupLayout.Spec> purificationSpecs() {
        return List.of(
                new MachineGroupLayout.Spec("chamber", "mekanism:purification_chamber",
                        Blueprints.mekanismNeeds("mekanism:purification_chamber"))
                        .pinnedAt(new MachineConnections.Cell(2, 0, 0)),
                new MachineGroupLayout.Spec("separator", "mekanism:electrolytic_separator",
                        Blueprints.mekanismNeeds("mekanism:electrolytic_separator")),
                new MachineGroupLayout.Spec("tank", "mekanism:basic_chemical_tank",
                        Blueprints.mekanismNeeds("mekanism:basic_chemical_tank")));
    }

    private static List<MachineConnections.Link> purificationLinks() {
        return List.of(
                new MachineConnections.Link("separator", "gas_out_2", "chamber", "gas_in", "oxygen"),
                new MachineConnections.Link("separator", "gas_out_1", "tank", "gas_in", "hydrogen"));
    }

    @Test
    void greenfieldPlacementBeatsNaiveRow() {
        var result = MachineGroupLayout.place(purificationSpecs(), purificationLinks(),
                List.of(new MachineGroupLayout.SourceSpec(Blueprints.MEKANISM_GAS_POWER, "facing=north")));
        assertTrue(result.naiveConduitCells() > 0, "naive row measured");
        assertTrue(result.newConduitCells() <= result.naiveConduitCells(),
                "grouped placement lays " + result.newConduitCells() + " conduit cells, naive row "
                        + result.naiveConduitCells());
        // Primary machine stays pinned; every link endpoint has its conduit beside it.
        var chamber = result.layout().assignments().stream()
                .filter(a -> a.machine().id().equals("chamber")).findFirst().orElseThrow();
        assertEquals(new MachineConnections.Cell(2, 0, 0), chamber.machine().at());
        for (var link : purificationLinks())
            assertTrue(result.layout().conduitNetworks().stream().anyMatch(n ->
                    n.cells().stream().anyMatch(c -> true)
                            && result.layout().assignments().stream()
                                    .filter(a -> a.machine().id().equals(link.fromMachine())
                                            && a.need().id().equals(link.fromNeed()))
                                    .allMatch(a -> n.cells().contains(a.endpoint()))
                            && result.layout().assignments().stream()
                                    .filter(a -> a.machine().id().equals(link.toMachine())
                                            && a.need().id().equals(link.toNeed()))
                                    .allMatch(a -> n.cells().contains(a.endpoint()))),
                    link.network() + " endpoints in one conduit network");
    }

    @Test
    void existingPipelinesAreReusedNotDuplicated() {
        var source = List.of(new MachineGroupLayout.SourceSpec(Blueprints.MEKANISM_GAS_POWER, "facing=north"));
        var greenfield = MachineGroupLayout.place(purificationSpecs(), purificationLinks(), source);
        // A standing power cable south of where the group wants to be, and a standing oxygen
        // tube west of the chamber: the group joins both instead of laying parallel runs.
        var existing = List.of(
                new MachineConnections.ExistingPipeline("mekanism:basic_universal_cable", "power",
                        Set.of(new MachineConnections.Cell(2, 0, 1), new MachineConnections.Cell(3, 0, 1),
                                new MachineConnections.Cell(4, 0, 1), new MachineConnections.Cell(5, 0, 1),
                                new MachineConnections.Cell(5, 0, 2))),
                new MachineConnections.ExistingPipeline("mekanism:basic_pressurized_tube", "oxygen",
                        Set.of(new MachineConnections.Cell(1, 0, 0), new MachineConnections.Cell(0, 0, 0),
                                new MachineConnections.Cell(0, 0, 1), new MachineConnections.Cell(0, 0, 2))));
        var reused = MachineGroupLayout.place(purificationSpecs(), purificationLinks(), source, existing);
        assertTrue(reused.reusedCells() > 0, "standing pipeline cells joined");
        assertTrue(reused.newConduitCells() < greenfield.newConduitCells(),
                "reuse lays " + reused.newConduitCells() + " new conduit cells, greenfield "
                        + greenfield.newConduitCells() + " greenfield=" + greenfield.layout().placements()
                        + " reused=" + reused.layout().placements());
        // No placement duplicates a standing conduit cell.
        Set<MachineConnections.Cell> standing = new HashSet<>();
        existing.forEach(e -> standing.addAll(e.cells()));
        for (var placement : reused.layout().placements())
            assertFalse(standing.contains(new MachineConnections.Cell(placement.x(), placement.y(), placement.z())),
                    "placement duplicates standing conduit at " + placement);
    }

    @Test
    void differentChemicalPipelineIsNotJoined() {
        // A standing hydrogen tube near the group must not be joined by the oxygen link:
        // placement routes around it, never merges the chemicals.
        var existing = List.of(new MachineConnections.ExistingPipeline(
                "mekanism:basic_pressurized_tube", "hydrogen",
                Set.of(new MachineConnections.Cell(1, 0, -2), new MachineConnections.Cell(0, 0, -2))));
        var result = MachineGroupLayout.place(purificationSpecs(), purificationLinks(),
                List.of(new MachineGroupLayout.SourceSpec(Blueprints.MEKANISM_GAS_POWER, "facing=north")),
                existing);
        assertEquals(0, result.reusedCells(), "hydrogen pipeline not reused for oxygen");
    }
}
