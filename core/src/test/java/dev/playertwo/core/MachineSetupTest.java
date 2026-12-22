package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Machine setups the companion builds from materials instead of needing a working station
 * already standing. Through the build goal: Create press/saw/mixer/compactor/crusher, AE2
 * inscriber/charger/ME network, Mekanism machines (layouts exact and oriented, orders parse,
 * an Obtain blocked only by a missing station builds the setup first, then uses it). Through
 * adapter-declared setups: Thermal and Ender IO machines with a generator beside them (and a
 * capacitor in the Ender IO ones), Powah energizing with a rod and furnator, a Farmer's Delight
 * cooking pot over heat with a bowl, and Tech Reborn's single-block machines, casing
 * multiblocks (tiered by the recipe's heat) and fusion coil ring. The in-game halves are
 * tools/ci/machine_scenarios.py and tools/ci/machine_setup_scenarios.py.
 */
class MachineSetupTest {

    private static Map<String, Goal.Placement> cells(Goal.Build b) {
        Map<String, Goal.Placement> out = new HashMap<>();
        for (Goal.Placement p : b.placements())
            assertNull(out.put(p.x() + "," + p.y() + "," + p.z(), p), b.name() + ": no cell twice");
        return out;
    }

    @Test
    void createLayoutsAreOrientedAndDriven() {
        var press = cells(Blueprints.createPress());
        assertEquals("create:depot", press.get("2,0,0").item());
        assertEquals("create:mechanical_press", press.get("2,2,0").item(), "press two above the depot, one block of air between");
        assertEquals("create:cogwheel", press.get("2,2,-1").item(), "small cog in the press's north socket");
        assertEquals("axis=z", press.get("2,2,-1").state());
        assertEquals("create:large_cogwheel", press.get("3,3,-1").item(),
                "large cog diagonally beside the small one gears a water wheel's 8 RPM up to 16 at the press");
        assertEquals(Blueprints.ROTATION_SOURCE, press.get("3,3,-3").item());
        assertEquals(Blueprints.WATER, press.get("4,4,-3").item(),
                "contained water one block above and east of the wheel, flowing down its east face");
        assertEquals(16, Blueprints.materials(Blueprints.createPress()).get(Blueprints.CHANNEL),
                "channel walls contain the source so the flow goes down the wheel, not sideways");

        var saw = cells(Blueprints.createSaw());
        assertEquals("facing=up,axis_along_first=true,flipped=false", saw.get("2,0,0").state(), "blade up cuts; sideways it would chop blocks");
        assertEquals("create:cogwheel", saw.get("3,0,0").item(), "small cog into the side the blade axis points at");
        assertEquals("create:large_cogwheel", saw.get("3,1,1").item(), "large cog diagonally beside it gears the saw up");
        assertEquals(Blueprints.ROTATION_SOURCE, saw.get("5,1,1").item());
        assertEquals(Blueprints.WATER, saw.get("5,2,2").item(),
                "contained water one block above and south of the wheel, flowing down its south face");
        assertEquals(7, Blueprints.materials(Blueprints.createSaw()).get(Blueprints.CHANNEL));
        assertEquals("create:mechanical_saw",
                Blueprints.createSaw().placements().get(Blueprints.createSaw().placements().size() - 1).item(),
                "the saw is placed last, so building its drive never walks over the blade");

        var mixer = cells(Blueprints.createMixer());
        assertEquals(Blueprints.BLAZE_BURNER_OR_BASE, mixer.get("2,0,0").item(),
                "a carried blaze burner under the basin, else a cobblestone base");
        assertEquals("blaze=smouldering", mixer.get("2,0,0").state(),
                "the filled burner, not the empty default state no fuel will light");
        assertEquals("create:basin", mixer.get("2,1,0").item(), "basin one up so the burner under it can be fed");
        assertEquals("create:mechanical_mixer", mixer.get("2,3,0").item());
        assertEquals("create:cogwheel", mixer.get("2,3,-1").item(), "the mixer meshes like a cogwheel; it has no shaft socket");
        assertEquals("create:large_cogwheel", mixer.get("1,3,-2").item(), "large cog diagonally beside the drive cog gears the mixer up");
        assertEquals("axis=y", mixer.get("1,3,-2").state());
        assertEquals("create:cogwheel", mixer.get("1,2,-2").item(),
                "the large cog's axle drops to a small cog: a mixer needs 32 RPM, a water wheel gives 8, so one stage (16) never turns it");
        assertEquals("create:large_cogwheel", mixer.get("2,2,-3").item(),
                "second large cog diagonally beside that small cog completes 8 -> 16 -> 32 RPM");
        assertEquals("create:gearbox", mixer.get("2,1,-3").item());
        assertEquals("axis=x", mixer.get("2,1,-3").state(), "a gearbox outputs on faces off its axis: axis=x turns the drop north");
        assertEquals(Blueprints.ROTATION_SOURCE, mixer.get("2,1,-5").item());
        assertEquals(Blueprints.WATER, mixer.get("3,2,-5").item(),
                "contained water one block above and east of the wheel, as on the press");
        assertEquals(10, Blueprints.materials(Blueprints.createMixer()).get(Blueprints.CHANNEL),
                "seven channel walls plus the outflow pit walls down to the ground");

        var compactor = cells(Blueprints.createCompactor());
        assertEquals(Blueprints.BLAZE_BURNER_OR_BASE, compactor.get("2,0,0").item(),
                "basin raised on a burner/base so heated compacting has a burner cell");
        assertEquals("create:basin", compactor.get("2,1,0").item());
        assertEquals("create:mechanical_press", compactor.get("2,3,0").item());
        assertEquals(Blueprints.WATER, compactor.get("4,5,-3").item(), "channel east of the raised source");

        var millstone = cells(Blueprints.createMillstone());
        assertEquals("create:millstone", millstone.get("2,2,0").item());
        assertEquals("create:shaft", millstone.get("2,1,0").item());
        assertEquals("axis=y", millstone.get("2,1,0").state(), "driven from below through a vertical shaft");
        assertEquals("create:gearbox", millstone.get("2,0,0").item());
        assertEquals("axis=x", millstone.get("2,0,0").state(), "gearbox connects up to the millstone and north to the source");
        assertEquals(Blueprints.ROTATION_SOURCE, millstone.get("2,0,-2").item());

        var crusher = cells(Blueprints.createCrusher());
        assertEquals("create:crushing_wheel", crusher.get("2,0,0").item());
        assertEquals("create:crushing_wheel", crusher.get("4,0,0").item(), "one empty block between the wheels");
        assertNull(crusher.get("3,0,0"), "the gap items are dropped into stays empty");
        assertEquals("axis=z", crusher.get("2,0,0").state());
        assertEquals(5, Blueprints.materials(Blueprints.createCrusher()).get("create:gearbox"),
                "the fifth gearbox turns the vertical feed north to a horizontal source a water wheel can be");
        assertEquals(3, Blueprints.materials(Blueprints.createCrusher()).get("create:cogwheel"),
                "one cogwheel mesh on the left reverses it against the right wheel, plus the gear-up stage");
        assertEquals("axis=z", crusher.get("3,1,-4").state(), "middle gearbox in the branch row");
        assertEquals("create:large_cogwheel", crusher.get("3,2,-5").item());
        assertEquals("create:cogwheel", crusher.get("4,2,-4").item(),
                "large-to-small stage gears a water wheel's 8 RPM up to 16: at 8 the valid pair never pulls an item through");
        assertEquals("axis=y", crusher.get("2,1,-4").state());
        assertEquals("axis=z", crusher.get("4,1,-4").state());
        assertEquals("axis=x", crusher.get("4,0,-4").state());
        assertEquals("create:gearbox", crusher.get("3,3,-5").item());
        assertEquals("axis=x", crusher.get("3,3,-5").state(), "axis=x connects the drop from below to the north shaft line");
        assertEquals(Blueprints.ROTATION_SOURCE, crusher.get("3,3,-7").item(),
                "the source faces south on a horizontal line, never down: a water wheel cannot face down");
        assertEquals("facing=south,axis=z", crusher.get("3,3,-7").state());
        assertEquals(Blueprints.WATER, crusher.get("2,4,-7").item(),
                "channel on the wheel's west face: east-face flow turns the valid pair the way that never pulls items down");
        assertEquals(16, Blueprints.materials(Blueprints.createCrusher()).get(Blueprints.CHANNEL),
                "channel plus outflow pit: uncontained outflow floods the wheels and washes items away");

        for (Goal.Build b : List.of(Blueprints.createPress(), Blueprints.createSaw(), Blueprints.createMixer(),
                Blueprints.createCompactor(), Blueprints.createCrusher(), Blueprints.createMillstone())) {
            assertTrue(b.placements().stream().allMatch(Goal.Placement::exact), b.name());
            assertEquals(1, Blueprints.materials(b).get(Blueprints.ROTATION_SOURCE), b.name());
        }
        assertEquals(List.of("create:creative_motor", "create:water_wheel"),
                Blueprints.GROUPS.get(Blueprints.ROTATION_SOURCE).get(0),
                "a carried creative motor wins; otherwise a water wheel is gathered");
    }

    @Test
    void ae2AndMekanismLayoutsCarryTheirPower() {
        var inscriber = cells(Blueprints.ae2Inscriber());
        assertEquals("ae2:inscriber", inscriber.get("2,0,0").item());
        assertEquals(Blueprints.AE2_POWER, inscriber.get("3,0,0").item());

        var network = cells(Blueprints.ae2Network());
        assertEquals("ae2:interface", network.get("2,0,0").item());
        assertEquals("ae2:drive", network.get("3,0,0").item());
        assertEquals(Blueprints.AE2_POWER, network.get("2,0,-1").item());
        assertEquals(Map.of("ae2:item_storage_cell_1k", 1), Blueprints.extras(Blueprints.ae2Network()),
                "a drive with no cell stores nothing, so the build gathers one");

        var full = cells(Blueprints.ae2ControllerNetwork());
        assertEquals("ae2:controller", full.get("3,0,0").item());
        assertEquals("ae2:fluix_glass_cable", full.get("3,1,0").item(), "one cable over the controller");
        assertEquals("ae2:interface", full.get("2,0,0").item());
        assertEquals("ae2:drive", full.get("3,2,0").item(), "drive touches only the cable");
        assertEquals("ae2:pattern_provider", full.get("3,0,-1").item());
        assertEquals("ae2:molecular_assembler", full.get("3,1,-1").item(), "assembler over the provider");
        assertEquals("ae2:1k_crafting_storage", full.get("4,0,0").item());
        assertEquals(Blueprints.AE2_POWER, full.get("2,0,-1").item());
        assertEquals("ae2:controller", Blueprints.ae2ControllerNetwork().placements().get(0).item(),
                "controller first: the cable part is clicked onto its face");
        assertEquals("ae2:fluix_glass_cable", Blueprints.ae2ControllerNetwork().placements().get(1).item(),
                "cable second, clicked onto the controller top face");
        assertEquals(Map.of("ae2:item_storage_cell_1k", 1), Blueprints.extras(Blueprints.ae2ControllerNetwork()));

        // The large network: a two-cable dense spine over the controller, terminals fitted as
        // parts on the spine cells themselves (the one layout whose cells repeat, by design),
        // two drives/providers/assemblers/interfaces and two crafting storages branching off it.
        var large = Blueprints.ae2LargeNetwork();
        assertEquals("ae2:controller", large.placements().get(0).item(), "controller first: the spine clicks onto it");
        assertEquals(List.of("ae2:fluix_smart_dense_cable", "ae2:fluix_smart_dense_cable"),
                large.placements().stream().filter(pl -> pl.item().endsWith("_dense_cable")).map(Goal.Placement::item).toList(),
                "dense cable run, not one glass cable");
        assertEquals(2, large.placements().stream().filter(pl -> pl.item().equals("ae2:drive")).count());
        assertEquals(2, large.placements().stream().filter(pl -> pl.item().equals("ae2:pattern_provider")).count());
        assertEquals(2, large.placements().stream().filter(pl -> pl.item().equals("ae2:molecular_assembler")).count());
        assertEquals(2, large.placements().stream().filter(pl -> pl.item().equals("ae2:interface")).count());
        assertEquals(2, large.placements().stream().filter(pl -> pl.item().equals("ae2:fluix_glass_cable")).count(),
                "glass branches south of the spine: parts cannot attach to a dense cable");
        assertTrue(large.placements().stream().anyMatch(pl -> pl.item().equals("ae2:pattern_encoding_terminal")
                && pl.state().equals("facing=south")), "encoding terminal part on a glass branch's south face");
        assertTrue(large.placements().stream().anyMatch(pl -> pl.item().equals("ae2:terminal")
                && pl.state().equals("facing=south")), "ME terminal part on a glass branch's south face");
        assertEquals(Map.of("ae2:item_storage_cell_1k", 2), Blueprints.extras(large),
                "one storage cell gathered per drive");
        assertEquals(large, GoalCodec.fromJson(GoalCodec.toJson(large)).orElseThrow(),
                "part placements survive saving");

        for (String machine : Blueprints.MEKANISM_MACHINES) {
            // Gas layouts and the storage tank are asserted below, not the bare machine.
            if (List.of("purification_chamber", "chemical_injection_chamber", "chemical_dissolution_chamber",
                    "basic_chemical_tank").contains(machine)) continue;
            Goal.Build b = Blueprints.mekanismMachine(machine).orElseThrow();
            var c = cells(b);
            assertEquals("mekanism:" + machine, c.get("2,0,0").item());
            assertEquals("facing=north", c.get("2,0,0").state(), "front north; the power side is configured south");
            assertEquals("mekanism:basic_universal_cable", c.get("2,0,1").item());
            assertEquals(Blueprints.MEKANISM_POWER, c.get("2,0,2").item());
            assertEquals("facing=north", c.get("2,0,2").state());
        }
        assertTrue(Blueprints.mekanismMachine("fusion_reactor").isEmpty());

        // The purification chamber is not the bare machine: its oxygen supply is built with it,
        // on the model's assigned sides (power south, gas in west, separator gas out west/east),
        // not on whichever faces the machines' default configurations use.
        var purify = cells(Blueprints.mekanismMachine("purification_chamber").orElseThrow());
        assertEquals(1, countItem(purify, "mekanism:electrolytic_separator"));
        
        
        assertEquals("mekanism:basic_pressurized_tube", purify.get("1,0,0").item(), "oxygen into the chamber's west side");
        assertEquals("mekanism:purification_chamber", purify.get("2,0,0").item());
        
        assertEquals("mekanism:basic_universal_cable", purify.get("2,0,1").item(), "power south of the chamber");
        assertEquals(1, countItem(purify, Blueprints.MEKANISM_GAS_POWER));
        assertEquals(List.of("powah:energy_cell_creative", "mekanism:creative_energy_cube"),
                Blueprints.GROUPS.get(Blueprints.MEKANISM_GAS_POWER).get(0),
                "no heat generator: ~112 J/t cannot run the separator and chamber together");
        assertEquals(Map.of("minecraft:water_bucket", 1),
                Blueprints.extras(Blueprints.mekanismPurification()),
                "a dry separator makes no oxygen, so the build gathers its water");
assertEquals(1, countItem(purify, "mekanism:basic_chemical_tank"), "hydrogen tubes into a tank");
        
        

        // The injection chamber is not the bare machine either: its hydrogen chloride
        // chain stands south of it (oxidizers, condensentrator, two separators, infuser),
        // every machine facing north and connected on its assigned sides.
        var inject = cells(Blueprints.mekanismMachine("chemical_injection_chamber").orElseThrow());
        assertEquals("mekanism:chemical_injection_chamber", inject.get("2,0,0").item());
        assertEquals("mekanism:basic_pressurized_tube", inject.get("1,0,0").item(), "acid into the chamber's west side");
        assertEquals(1, countItem(inject, "mekanism:chemical_infuser"));
        
        assertEquals(2, countItem(inject, "mekanism:electrolytic_separator"), "water and brine separators");
        
        
        assertEquals(1, countItem(inject, "mekanism:rotary_condensentrator"));
        assertEquals(2, countItem(inject, "mekanism:chemical_oxidizer"));
        
        
        assertTrue(countItem(inject, "mekanism:basic_mechanical_pipe") > 0, "liquid brine pipe run");
        
        assertEquals(2, countItem(inject, Blueprints.MEKANISM_GAS_POWER));
        assertEquals(Map.of("minecraft:water_bucket", 1), Blueprints.extras(Blueprints.mekanismInjection()),
                "only the water separator starts with a bucket; brine is made, not poured");

        // The slurry chain: dissolution, washer and crystallizer east along the row, slurry
        // out of each east side into the next west side, the sulfuric acid chain south.
        var slurry = cells(Blueprints.mekanismMachine("chemical_dissolution_chamber").orElseThrow());
        assertEquals("mekanism:chemical_dissolution_chamber", slurry.get("2,0,0").item());
        assertEquals(1, countItem(slurry, "mekanism:chemical_washer"));
        assertEquals(1, countItem(slurry, "mekanism:chemical_crystallizer"));
        
        
        
        
        assertEquals("mekanism:basic_pressurized_tube", slurry.get("1,0,0").item(), "acid into the chamber's west side");
        assertEquals(2, countItem(slurry, "mekanism:chemical_infuser"), "acid and trioxide infusers");
        
        assertEquals(1, countItem(slurry, "mekanism:rotary_condensentrator"));
        assertEquals(1, countItem(slurry, "mekanism:chemical_oxidizer"));
        assertEquals(1, countItem(slurry, "mekanism:electrolytic_separator"));
        assertEquals(Map.of("minecraft:water_bucket", 7), Blueprints.extras(Blueprints.mekanismSlurry()),
                "separator, washer (five) and condensentrator water");

        // Gas storage on its own: just the tank, no cable or power.
        var tank = cells(Blueprints.mekanismMachine("basic_chemical_tank").orElseThrow());
        assertEquals(Map.of("2,0,0", tank.get("2,0,0")), tank);
        assertEquals("mekanism:basic_chemical_tank", tank.get("2,0,0").item());
    }

    /**
     * The six-side connection model behind the Mekanism layouts: every need takes its
     * kind's side on every machine, the conduit cell beside the machine on that side is in
     * the layout, each link's conduit run actually connects its two endpoint cells, tube
     * networks carrying different chemicals never touch, and the side configuration the
     * body applies names the assigned side for each active need and NONE elsewhere. The
     * adapter pack declares the same connections per recipe type.
     */
    private static long countItem(Map<String, Goal.Placement> cells, String item) {
        return cells.values().stream().filter(c -> c.item().equals(item)).count();
    }

    @Test
    void mekanismLayoutsUseAssignedSides() throws Exception {
        List<Goal.Build> builds = new ArrayList<>();
        for (String machine : Blueprints.MEKANISM_MACHINES)
            builds.add(Blueprints.mekanismMachine(machine).orElseThrow());
        for (Goal.Build build : builds) {
            var cells = cells(build);
            var assignments = Blueprints.mekanismAssignments(build);
            assertFalse(assignments.isEmpty(), build.name());
            Map<String, dev.playertwo.core.machine.MachineConnections.Assignment> byNeed = new HashMap<>();
            for (var a : assignments) {
                byNeed.put(a.machine().id() + "." + a.need().id(), a);
                assertEquals(a.need().kind().side, a.side(),
                        build.name() + " " + a.machine().id() + "." + a.need().id() + " takes its kind's side");
                assertEquals(a.machine().at().plus(a.side()), a.endpoint());
                if (a.need().active() && Blueprints.mekanismLinks(build).stream().anyMatch(l ->
                        (l.fromMachine() + "." + l.fromNeed()).equals(a.machine().id() + "." + a.need().id())
                                || (l.toMachine() + "." + l.toNeed()).equals(a.machine().id() + "." + a.need().id())
                                || a.need().kind() == dev.playertwo.core.machine.MachineConnections.Kind.POWER)) {
                    var endpoint = cells.get(a.endpoint().x() + "," + a.endpoint().y() + "," + a.endpoint().z());
                    assertNotNull(endpoint, build.name() + " " + a.machine().id() + "." + a.need().id() + " endpoint");
                    assertEquals(a.need().kind().conduit, endpoint.item(),
                            build.name() + " " + a.machine().id() + "." + a.need().id() + " conduit beside the machine");
                }
                // Every machine faces north: connections come from the configuration, not facing.
                var machineCell = cells.get(a.machine().at().x() + ",0," + a.machine().at().z());
                assertEquals("facing=north", machineCell.state(), build.name() + " " + a.machine().id());
            }
            // Each link's run connects its endpoints through conduit cells of its kind.
            for (var link : Blueprints.mekanismLinks(build)) {
                var from = byNeed.get(link.fromMachine() + "." + link.fromNeed());
                var to = byNeed.get(link.toMachine() + "." + link.toNeed());
                String conduit = from.need().kind().conduit;
                Set<String> reached = new HashSet<>();
                Deque<String> queue = new ArrayDeque<>();
                String start = from.endpoint().x() + "," + from.endpoint().y() + "," + from.endpoint().z();
                String goal = to.endpoint().x() + "," + to.endpoint().y() + "," + to.endpoint().z();
                reached.add(start);
                queue.add(start);
                while (!queue.isEmpty()) {
                    String[] parts = queue.poll().split(",");
                    int x = Integer.parseInt(parts[0]), y = Integer.parseInt(parts[1]), z = Integer.parseInt(parts[2]);
                    for (var side : dev.playertwo.core.machine.MachineConnections.Side.values()) {
                        String next = (x + side.dx) + "," + (y + side.dy) + "," + (z + side.dz);
                        var cell = cells.get(next);
                        if (cell != null && cell.item().equals(conduit) && reached.add(next)) queue.add(next);
                    }
                }
                assertTrue(reached.contains(goal),
                        build.name() + " link " + link.fromMachine() + "." + link.fromNeed()
                                + " -> " + link.toMachine() + "." + link.toNeed() + " connects");
            }
            // Conduit networks of one conduit kind carrying different chemicals never touch:
            // touching pressurized tubes (or mechanical pipes) merge into one network. A pipe
            // against a tube is a different transmitter and connects to nothing.
            var networks = Blueprints.mekanismNetworks(build);
            for (int i = 0; i < networks.size(); i++) for (int j = i + 1; j < networks.size(); j++) {
                assertTrue(Collections.disjoint(networks.get(i).cells(), networks.get(j).cells()), build.name());
                if (!networks.get(i).conduit().equals(networks.get(j).conduit())) continue;
                for (var cell : networks.get(i).cells())
                    for (var side : dev.playertwo.core.machine.MachineConnections.Side.values())
                        assertFalse(networks.get(j).cells().contains(cell.plus(side)),
                                build.name() + ": conduit networks touch at " + cell);
            }
            // Each link's endpoints lie in one routed network.
            for (var link : Blueprints.mekanismLinks(build)) {
                var from = byNeed.get(link.fromMachine() + "." + link.fromNeed());
                var to = byNeed.get(link.toMachine() + "." + link.toNeed());
                assertTrue(networks.stream().anyMatch(n -> n.cells().contains(from.endpoint()) && n.cells().contains(to.endpoint())),
                        build.name() + " link " + link.fromMachine() + "." + link.fromNeed() + " in one network");
            }
            // The configuration applied at build completion matches the assignments.
            for (var config : Blueprints.sideConfigs(build)) {
                assertEquals(6, config.dataBySide().size(), build.name() + " " + config.block());
                for (var a : assignments) {
                    if (!a.machine().at().equals(config.at())) continue;
                    if (!a.need().kind().transmission.equals(config.transmission())) continue;
                    assertEquals(a.need().active() ? a.need().kind().dataType : "NONE",
                            config.dataBySide().get(a.side()),
                            build.name() + " " + a.machine().id() + "." + a.need().id() + " configured side");
                }
            }
        }
        // The adapter pack declares the same connections the layouts are built from.
        AdapterRegistry ad = new AdapterRegistry();
        try (var in = getClass().getResourceAsStream("/playertwo/adapters/mekanism.json")) {
            assertNotNull(in, "bundled mekanism adapter pack");
            ad.load(new InputStreamReader(in));
        }
        for (String type : List.of("mekanism:enriching", "mekanism:crushing", "mekanism:combining",
                "mekanism:sawing", "mekanism:metallurgic_infusing", "mekanism:compressing",
                "mekanism:purifying", "mekanism:injecting", "mekanism:slurry_chain")) {
            var declared = ad.connections(type);
            assertFalse(declared.isEmpty(), type + " declares its connections");
            String station = ad.supportFor(type).station();
            var layoutKinds = Blueprints.mekanismNeeds(station).stream().map(n -> n.kind()).toList();
            var declaredKinds = declared.stream()
                    .filter(k -> k.conduit != null).toList();
            assertEquals(layoutKinds, declaredKinds, type + " connections match the layout declaration");
        }
    }

    @Test
    void recipeTypesMapToTheirSetup() {
        assertEquals("create press", Blueprints.forRecipe("create:pressing").orElseThrow().name());
        assertEquals("create saw", Blueprints.forRecipe("create:cutting").orElseThrow().name());
        assertEquals("create mixer", Blueprints.forRecipe("create:mixing").orElseThrow().name());
        assertEquals("create compactor", Blueprints.forRecipe("create:compacting").orElseThrow().name(),
                "basin recipes split: compacting wants the press over the basin, not the mixer");
        assertEquals("create crushing wheels", Blueprints.forRecipe("create:crushing").orElseThrow().name());
        assertEquals("ae2 inscriber", Blueprints.forRecipe("ae2:inscriber").orElseThrow().name());
        assertEquals("mekanism enrichment chamber", Blueprints.forRecipe("mekanism:enriching").orElseThrow().name());
        assertEquals("mekanism metallurgic infuser", Blueprints.forRecipe("mekanism:metallurgic_infusing").orElseThrow().name());
        assertEquals("mekanism purification chamber", Blueprints.forRecipe("mekanism:purifying").orElseThrow().name(),
                "a clump order builds the chamber with its oxygen supply, not the bare chamber");
        for (String type : List.of("mekanism:crushing", "mekanism:combining", "mekanism:sawing", "mekanism:compressing"))
            assertTrue(Blueprints.forRecipe(type).isPresent(), type);
        assertEquals("mekanism chemical injection chamber", Blueprints.forRecipe("mekanism:injecting").orElseThrow().name(),
                "a shard order builds the chamber with its hydrogen chloride chain");
        assertEquals("mekanism chemical dissolution chamber", Blueprints.forRecipe("mekanism:slurry_chain").orElseThrow().name(),
                "a crystal order builds the slurry chain with its acid supply");
        assertTrue(Blueprints.forRecipe("botania:mana_infusion").isEmpty(), "no layout, no auto-build");
    }

    @Test
    void machineOrdersParseAndSurviveSaving() {
        var parser = new CommandParser(List.of("minecraft:iron_ingot"));
        assertEquals(Blueprints.createPress(), parser.parse("build a create press").orElseThrow());
        assertEquals(Blueprints.createSaw(), parser.parse("build a mechanical saw").orElseThrow());
        assertEquals(Blueprints.createMixer(), parser.parse("put up a create mixer setup").orElseThrow());
        assertEquals(Blueprints.createCompactor(), parser.parse("build a create compactor").orElseThrow());
        assertEquals(Blueprints.createCrusher(), parser.parse("build create crushing wheels").orElseThrow());
        assertEquals(Blueprints.ae2Inscriber(), parser.parse("build an ae2 inscriber").orElseThrow());
        assertEquals(Blueprints.ae2Network(), parser.parse("build an me network").orElseThrow());
        assertEquals(Blueprints.ae2ControllerNetwork(), parser.parse("build an me controller network").orElseThrow());
        assertEquals(Blueprints.ae2ControllerNetwork(), parser.parse("build a full me network").orElseThrow());
        assertEquals(Blueprints.ae2LargeNetwork(), parser.parse("build a large me network").orElseThrow());
        assertEquals(Blueprints.ae2LargeNetwork(), parser.parse("build a dense me network").orElseThrow());
        var encodeParser = new CommandParser(List.of("minecraft:oak_planks", "ae2:printed_silicon"));
        assertEquals(new Goal.EncodePattern("minecraft:oak_planks"),
                encodeParser.parse("encode a pattern for oak planks").orElseThrow());
        assertEquals(new Goal.EncodePattern("ae2:printed_silicon"),
                encodeParser.parse("encode pattern for ae2:printed_silicon").orElseThrow());
        assertEquals(new Goal.EncodePattern("minecraft:oak_planks"),
                GoalCodec.fromJson(GoalCodec.toJson(new Goal.EncodePattern("minecraft:oak_planks"))).orElseThrow(),
                "encode order survives saving");
        assertEquals(Blueprints.mekanismPurification(),
                parser.parse("build a mekanism purification chamber").orElseThrow());
        assertEquals(Blueprints.mekanismMachine("enrichment_chamber").orElseThrow(),
                parser.parse("build a mekanism enrichment chamber").orElseThrow());
        assertEquals(Blueprints.mekanismMachine("precision_sawmill").orElseThrow(),
                parser.parse("build a mekanism precision sawmill").orElseThrow());
        assertEquals(Blueprints.mekanismInjection(),
                parser.parse("build a mekanism chemical injection chamber").orElseThrow());
        assertEquals(Blueprints.mekanismSlurry(),
                parser.parse("build a mekanism chemical dissolution chamber").orElseThrow());
        assertEquals(Blueprints.mekanismMachine("chemical_oxidizer").orElseThrow(),
                parser.parse("build a mekanism chemical oxidizer").orElseThrow());
        assertEquals(Blueprints.mekanismMachine("chemical_infuser").orElseThrow(),
                parser.parse("build a mekanism chemical infuser").orElseThrow());
        assertEquals(Blueprints.mekanismMachine("basic_chemical_tank").orElseThrow(),
                parser.parse("build a mekanism basic chemical tank").orElseThrow());
        assertTrue(parser.parse("build a mekanism fusion reactor").isEmpty());
        // Orientation survives the codec; old saves without state still load.
        assertEquals(Blueprints.createCrusher(), GoalCodec.fromJson(GoalCodec.toJson(Blueprints.createCrusher())).orElseThrow());
        assertEquals(Blueprints.named("mekanism_crusher").orElseThrow(), Blueprints.mekanismMachine("crusher").orElseThrow());
    }

    /** A body whose standing stations are whatever build cells it has placed. */
    static class Fake extends BuildTest.Fake {
        @Override public Set<String> nearbyStations() {
            return placed.contains("2,0,0") ? Set.of("create:depot") : Set.of();
        }
    }

    private Companion companion(Fake f, Knowledge k, AdapterRegistry ad) {
        var c = new Companion(f, new Planner(k, ad));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        return c;
    }

    @Test
    void obtainBuildsTheMissingPressThenUsesIt() throws IOException {
        AdapterRegistry ad = new AdapterRegistry();
        for (String pack : List.of("minecraft", "create"))
            try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/" + pack + ".json"))) { ad.load(r); }
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("create:pressing/iron_sheet", "create:pressing",
                List.of(Ingredient.of(1, "minecraft:iron_ingot")), "create:iron_sheet", 1));
        Fake f = new Fake();
        f.inv.putAll(Map.of("create:depot", 1, "create:mechanical_press", 1, "create:cogwheel", 1,
                "create:large_cogwheel", 1, "create:shaft", 1,
                "create:creative_motor", 1, "minecraft:iron_ingot", 1));
        Companion c = companion(f, k, ad);
        c.setGoal(new Goal.Obtain("create:iron_sheet", 1));
        for (int i = 0; i < 200 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertEquals(1, f.inv.getOrDefault("create:iron_sheet", 0), f.said.toString());
        assertEquals(List.of("Built the create press.", "Got 1 create:iron_sheet."), f.said);
        assertEquals(6, f.placed.size(), "a carried creative motor builds no water channel");
    }

    @Test
    void waterWheelPressBuildsItsChannelAndCreativeMotorDoesNot() {
        // Survival source: the wheel, its channel walls and a bucket of water are all placed.
        Fake f = new Fake();
        f.inv.putAll(Map.of("create:depot", 1, "create:mechanical_press", 1, "create:cogwheel", 1,
                "create:large_cogwheel", 1, "create:shaft", 1, "create:water_wheel", 1,
                "minecraft:cobblestone", 16, "minecraft:water_bucket", 1));
        Companion c = companion(f, new Knowledge(), new AdapterRegistry());
        c.setGoal(Blueprints.createPress());
        for (int i = 0; i < 200 && c.goal() instanceof Goal.Build; i++) c.tick();
        assertEquals(List.of("Built the create press."), f.said);
        assertEquals(23, f.placed.size(), "machine, geared drive, channel with outflow pit and water");
        assertEquals(0, f.inv.getOrDefault("minecraft:water_bucket", 0), "the bucket was poured");

        // Creative source: no channel materials are gathered or placed.
        Fake g = new Fake();
        g.inv.putAll(Map.of("create:depot", 1, "create:mechanical_press", 1, "create:cogwheel", 1,
                "create:large_cogwheel", 1, "create:shaft", 1, "create:creative_motor", 1));
        Companion d = companion(g, new Knowledge(), new AdapterRegistry());
        d.setGoal(Blueprints.createPress());
        for (int i = 0; i < 200 && d.goal() instanceof Goal.Build; i++) d.tick();
        assertEquals(List.of("Built the create press."), g.said);
        assertEquals(6, g.placed.size());
    }

    @Test
    void noAutoBuildWhenStationStandsOrInputIsMissing() throws IOException {
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/create.json"))) { ad.load(r); }
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("create:pressing/iron_sheet", "create:pressing",
                List.of(Ingredient.of(1, "minecraft:iron_ingot")), "create:iron_sheet", 1));
        Planner planner = new Planner(k, ad);
        Map<String, Integer> inv = Map.of("minecraft:iron_ingot", 1);
        assertEquals("create press", planner.buildableStation("create:iron_sheet", inv, Set.of(), Map.of(), Map.of()).orElseThrow().name());
        assertTrue(planner.buildableStation("create:iron_sheet", inv, Set.of("create:depot"), Map.of(), Map.of()).isEmpty(),
                "standing already: nothing to build");
        assertTrue(planner.buildableStation("create:iron_sheet", Map.of(), Set.of(), Map.of(), Map.of()).isEmpty(),
                "the input is missing too, so the station is not the only blocker");
    }

    @Test
    void fittedLaserLensSatisfiesCoalOreRecipe() throws IOException {
        // Run 51145586092: building the laser drill fitted all six lenses, then
        // "get 1 minecraft:coal_ore" found no route because the recipe declares
        // the lens as a carried input. A fitted lens is the catalyst: credit it.
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/industrialforegoing.json"))) { ad.load(r); }
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("playertwo:laser_drill_ore/coal_ore", "industrialforegoing:laser_drill_ore",
                List.of(Ingredient.of(1, "industrialforegoing:laser_lens15")), "minecraft:coal_ore", 1));
        k.addSource("industrialforegoing:laser_lens15",
                new Source(Source.Kind.BLOCK, "industrialforegoing:laser_lens15", 1, 50));
        Planner planner = new Planner(k, ad);
        var fitted = planner.plan("minecraft:coal_ore", 1, Map.of(),
                Set.of("industrialforegoing:ore_laser_base",
                        "industrialforegoing:ore_laser_base|lens=industrialforegoing:laser_lens15"),
                Map.of());
        assertTrue(fitted.feasible(), "fitted lens15 credits the coal recipe");
        assertTrue(fitted.steps().stream().noneMatch(s -> s instanceof Step.Gather g
                && g.item().equals("industrialforegoing:laser_lens15")),
                "fitted lens: no spare lens gathered");
        var unfitted = planner.plan("minecraft:coal_ore", 1, Map.of(),
                Set.of("industrialforegoing:ore_laser_base"), Map.of());
        assertTrue(unfitted.steps().stream().anyMatch(s -> s instanceof Step.Gather g
                && g.item().equals("industrialforegoing:laser_lens15")),
                "no lens fitted: a lens is gathered");
        var wrongLens = planner.plan("minecraft:coal_ore", 1, Map.of(),
                Set.of("industrialforegoing:ore_laser_base",
                        "industrialforegoing:ore_laser_base|lens=industrialforegoing:laser_lens3"),
                Map.of());
        assertTrue(wrongLens.steps().stream().anyMatch(s -> s instanceof Step.Gather g
                && g.item().equals("industrialforegoing:laser_lens15")),
                "a diamond lens does not credit the coal recipe");
    }

    static final List<String> SETUP_TYPES = List.of(
            "farmersdelight:cooking",
            "thermal:pulverizer", "thermal:sawmill", "thermal:smelter", "thermal:furnace", "thermal:centrifuge",
            "enderio:sag_milling", "enderio:alloy_smelting",
            "powah:energizing",
            "industrialforegoing:dissolution_chamber", "industrialforegoing:latex_processing",
            "industrialforegoing:fluid_extractor", "industrialforegoing:latex_line",
            "industrialforegoing:stonework_generate", "industrialforegoing:crusher",
            "industrialforegoing:laser_drill_ore", "industrialforegoing:laser_drill_fluid",
            "industrialforegoing:bioreactor", "industrialforegoing:sewage_composter",
            "industrialforegoing:spores_recreator", "industrialforegoing:dye_mixer",
            "industrialforegoing:resourceful_furnace", "industrialforegoing:water_condensator",
            "mysticalagriculture:reprocessor",
            "techreborn:grinder", "techreborn:compressor", "techreborn:extractor", "techreborn:assembling_machine",
            "techreborn:blast_furnace", "techreborn:centrifuge", "techreborn:chemical_reactor",
            "techreborn:distillation_tower", "techreborn:implosion_compressor", "techreborn:industrial_electrolyzer",
            "techreborn:industrial_grinder", "techreborn:industrial_sawmill", "techreborn:rolling_machine",
            "techreborn:solid_canning_machine", "techreborn:vacuum_freezer", "techreborn:wire_mill",
            "techreborn:fusion_reactor",
            "bloodmagic:alchemytable");

    @Test
    void exactlyTheseTypesAreBuildable() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        assertEquals(new TreeSet<>(SETUP_TYPES), new TreeSet<>(ad.setupTypes()));
        // Every setup is a real arrangement: blocks around the station, never on top of it,
        // or an item installed into it (the alchemy table's blood orb).
        for (String type : SETUP_TYPES) {
            var setup = ad.setup(type);
            // The seed reprocessor burns coal in its own fuel slot, so its setup is empty:
            // placing the machine is the whole arrangement. The alchemy table's setup is
            // its installed orb. Every other setup places blocks.
            if (!type.equals("mysticalagriculture:reprocessor"))
                assertTrue(!setup.place().isEmpty() || !setup.install().isEmpty(), type);
            for (var place : setup.place()) {
                assertFalse(place.blocks().isEmpty(), type);
                assertFalse(place.at().isEmpty(), type);
                for (var cell : place.at())
                    assertFalse(cell.x() == 0 && cell.y() == 0 && cell.z() == 0, type + ": setup cell on the station");
            }
        }
        // The multiblock casing counts, so a layout edit cannot silently shrink a structure.
        assertEquals(34, cells(ad, "techreborn:blast_furnace", "techreborn:basic_machine_casing"));
        assertEquals(18, cells(ad, "techreborn:vacuum_freezer", "techreborn:advanced_machine_casing"));
        assertEquals(8, cells(ad, "techreborn:vacuum_freezer", "techreborn:industrial_machine_casing"));
        assertEquals(26, cells(ad, "techreborn:implosion_compressor", "techreborn:advanced_machine_casing"));
        assertEquals(18, cells(ad, "techreborn:industrial_grinder", "techreborn:basic_machine_casing"));
        assertEquals(8, cells(ad, "techreborn:industrial_grinder", "techreborn:advanced_machine_casing"));
        assertEquals(18, cells(ad, "techreborn:industrial_sawmill", "techreborn:basic_machine_casing"));
        assertEquals(8, cells(ad, "techreborn:industrial_sawmill", "techreborn:advanced_machine_casing"));
        assertEquals(17, cells(ad, "techreborn:distillation_tower", "techreborn:basic_machine_casing"));
        assertEquals(17, cells(ad, "techreborn:distillation_tower", "techreborn:industrial_machine_casing"));
        // The fusion ring at the controller's default size 6 is 16 coils, radius 3. Its
        // survival power network is sixteen quantum solar panels (512/t peak each, the
        // controller's 8192/t input cap between them) on a glassfiber cable spine; one
        // creative panel inside the ring is the alternative arrangement, not the model.
        assertEquals(16, cells(ad, "techreborn:fusion_reactor", "techreborn:fusion_coil"));
        assertEquals(16, cells(ad, "techreborn:fusion_reactor", "techreborn:quantum_solar_panel"));
        assertEquals(13, cells(ad, "techreborn:fusion_reactor", "techreborn:glassfiber_cable"));
        var fusion = ad.setup("techreborn:fusion_reactor");
        assertEquals(8192, fusion.powerPerTick(), "16 x 512/t meets the 8192/t input cap");
        assertEquals(2, fusion.variants().size());
        assertEquals(1, fusion.variants().get(1).place().stream()
                .filter(pl -> pl.blocks().contains("techreborn:creative_solar_panel"))
                .mapToInt(pl -> pl.at().size()).sum());
        // The controller ignites as soon as its 80M start energy is met, consumes it, and
        // then takes no input while the run draws 2048/t for 1024t: inputs loaded before
        // the buffer holds start + run (82.1M) strand the run at tick 1 (nightly #115).
        // Whichever arrangement supplies it, the setup pre-charges to 85M before loading:
        // the creative panel at 8192/t needs 519 s of the 620 s cap; the survival network
        // meets that rate only at solar peak, so its cap is daylight-scale.
        for (var variant : fusion.variants()) assertEquals(85_000_000, variant.chargeEnergy());
        assertEquals(620, fusion.variants().get(1).chargeSeconds());
        assertTrue(fusion.chargeSeconds() >= 520);
        // The distillation tower pre-charges: 20/t for 400t against a 10/t generator.
        assertEquals(240, ad.setup("techreborn:distillation_tower").chargeSeconds());
        // Blast furnace casing tiers and the lava bonus: 34 cells at 40/68/95 plus 500
        // reaches 1860/2812/3730, against recipe heats of 1000 to 3000.
        var casing = ad.setup("techreborn:blast_furnace").place().get(0);
        assertEquals(List.of(40, 68, 95), casing.heat());
        assertEquals(500, ad.setup("techreborn:blast_furnace").heatBonus());
        // The alchemy table's setup is its orb, highest tier first so the best carried orb is
        // the one installed; a gathered orb is priced cheapest by the planner regardless.
        assertEquals(List.of(List.of("bloodmagic:archmagebloodorb", "bloodmagic:masterbloodorb",
                        "bloodmagic:magicianbloodorb", "bloodmagic:apprenticebloodorb", "bloodmagic:weakbloodorb")),
                ad.setup("bloodmagic:alchemytable").install());
    }

    @Test
    void blastFurnaceCasingTierFollowsRecipeHeat() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        // Everything a blast furnace setup needs carried, with one casing tier.
        java.util.function.Function<String, Map<String, Integer>> carried = tier -> Map.of(
                "techreborn:industrial_blast_furnace", 1, tier, 34,
                "techreborn:solid_fuel_generator", 1, "minecraft:coal", 8,
                "minecraft:lava_bucket", 2, "techreborn:copper_cable", 1, "test:input", 1);
        for (int[] c : new int[][]{{1000, 0}, {1700, 0}, {2000, 1}, {2500, 1}, {3000, 2}}) {
            Knowledge k = new Knowledge();
            k.addRecipe(new Recipe("test:blast", "techreborn:blast_furnace",
                    List.of(Ingredient.of(1, "test:input")), "test:output", 1, c[0]));
            Planner planner = new Planner(k, ad);
            List<String> tiers = List.of("techreborn:basic_machine_casing",
                    "techreborn:advanced_machine_casing", "techreborn:industrial_machine_casing");
            for (int i = 0; i < tiers.size(); i++)
                assertEquals(i >= c[1], planner.plan("test:output", 1, carried.apply(tiers.get(i))).feasible(),
                        "heat " + c[0] + " with " + tiers.get(i));
        }
    }

    private static int cells(AdapterRegistry ad, String type, String block) {
        return ad.setup(type).place().stream().filter(p -> p.blocks().contains(block))
                .mapToInt(p -> p.at().size()).sum();
    }

    @Test
    void plannerBuildsFromMaterialsAndStillUsesAStandingStation() throws IOException {
        for (String type : SETUP_TYPES) {
            AdapterRegistry ad = ModRecipeTest.packs();
            var sup = ad.supportFor(type);
            var setup = ad.setup(type);
            Knowledge k = new Knowledge();
            Map<String, Integer> materials = new HashMap<>(Map.of("test:input", 4, "minecraft:coal", 64));
            k.addSource("test:input", new Source(Source.Kind.BLOCK, "test:input", 1, 1));
            k.addSource("minecraft:coal", new Source(Source.Kind.BLOCK, "minecraft:coal", 1, 1));
            // The station and every setup piece are craftable from a stick, as they are in game.
            List<String> pieces = new ArrayList<>(List.of(sup.station()));
            for (var place : setup.place()) pieces.addAll(place.items());
            for (var install : setup.install()) pieces.add(AdapterRegistry.resolveInstall(install, null).get(0));
            pieces.addAll(setup.pour());
            for (String piece : new TreeSet<>(pieces)) {
                k.addSource("test:stick", new Source(Source.Kind.BLOCK, "test:stick", 1, 1));
                k.addRecipe(new Recipe("test:make:" + piece, "minecraft:crafting",
                        List.of(Ingredient.of(1, "test:stick")), piece, 1));
                materials.put(piece, 64);
            }
            k.addRecipe(new Recipe("test:make", type, List.of(Ingredient.of(1, "test:input")), "test:output", 1));
            Planner planner = new Planner(k, ad);
            assertTrue(planner.plan("test:output", 1, materials).feasible(),
                    type + ": builds " + sup.station() + " and its setup from materials");
            // Without the setup pieces (and no way to make them) it must not pretend the bare machine works.
            Knowledge bare = new Knowledge();
            bare.addSource("test:input", new Source(Source.Kind.BLOCK, "test:input", 1, 1));
            bare.addRecipe(new Recipe("test:make", type, List.of(Ingredient.of(1, "test:input")), "test:output", 1));
            assertFalse(new Planner(bare, ad).plan("test:output", 1, Map.of("test:input", 4, sup.station(), 1)).feasible(),
                    type + ": carrying the bare station is not a working setup");
            assertTrue(new Planner(bare, ad).plan("test:output", 1,
                    Map.of("test:input", 4, "minecraft:coal", 4), Set.of(sup.station())).feasible(),
                    type + ": a standing station needs no setup gathered (its own fuel still burns)");
        }
    }

    @Test
    void purifyingRecipesPlanWithoutAnOxygenItem() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        var shape = ad.shape("mekanism:purifying").orElseThrow();
        // The iron clump recipe as Mekanism 10.4 ships it: oxygen is a chemical input with no
        // item stand-in, supplied by the separator-and-tube setup the layout builds.
        var parsed = dev.playertwo.core.adapter.RecipeJson.parse(
                com.google.gson.JsonParser.parseString("{\"type\":\"mekanism:purifying\","
                        + "\"chemicalInput\":{\"amount\":1,\"gas\":\"mekanism:oxygen\"},"
                        + "\"itemInput\":{\"ingredient\":{\"tag\":\"forge:ores/iron\"}},"
                        + "\"output\":{\"count\":3,\"item\":\"mekanism:clump_iron\"}}").getAsJsonObject(), shape).orElseThrow();
        assertEquals("mekanism:clump_iron", parsed.output());
        assertEquals(3, parsed.outputCount());
        assertEquals(1, parsed.inputs().size(), "the ore only: oxygen is piped, not carried");
        assertEquals(List.of("#forge:ores/iron"), parsed.inputs().get(0).alternatives());
    }

    @Test
    void cookingPotRecipesReadFromTheirDataFiles() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        var shape = ad.shape("farmersdelight:cooking").orElseThrow();
        var soup = dev.playertwo.core.adapter.RecipeJson.parse(
                com.google.gson.JsonParser.parseString("{\"type\":\"farmersdelight:cooking\",\"ingredients\":"
                        + "[{\"tag\":\"forge:crops/carrot\"},{\"item\":\"minecraft:potato\"}],"
                        + "\"result\":{\"item\":\"farmersdelight:vegetable_soup\"}}").getAsJsonObject(), shape).orElseThrow();
        assertEquals("farmersdelight:vegetable_soup", soup.output());
        assertEquals(2, soup.inputs().size());
        assertNull(soup.container(), "no container declared: the result's remainder (a bowl) serves it");
        // A stuffed pumpkin declares its container in the file: a whole pumpkin, not a bowl.
        var stuffed = dev.playertwo.core.adapter.RecipeJson.parse(
                com.google.gson.JsonParser.parseString("{\"type\":\"farmersdelight:cooking\","
                        + "\"container\":{\"item\":\"minecraft:pumpkin\"},\"ingredients\":[{\"tag\":\"forge:crops/rice\"}],"
                        + "\"result\":{\"item\":\"farmersdelight:stuffed_pumpkin_block\"}}").getAsJsonObject(), shape).orElseThrow();
        assertEquals(List.of("minecraft:pumpkin"), stuffed.container().alternatives());
        // The setup's install group resolves to the recipe's container over its bowl default.
        var group = ad.setup("farmersdelight:cooking").install().get(0);
        var recipe = new Recipe("farmersdelight:cooking/stuffed_pumpkin_block", "farmersdelight:cooking",
                List.of(Ingredient.of(1, "test:input")), "farmersdelight:stuffed_pumpkin_block", 1, 0, List.of(),
                List.of("minecraft:pumpkin"));
        assertEquals(List.of("minecraft:pumpkin"), AdapterRegistry.resolveInstall(group, recipe));
        assertEquals(List.of("minecraft:bowl"), AdapterRegistry.resolveInstall(group,
                new Recipe("test:soup", "farmersdelight:cooking", List.of(), "test:soup", 1)));
    }

    @Test
    void plannerGathersTheServingContainerPerRun() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("farmersdelight:cooking/stuffed_pumpkin_block", "farmersdelight:cooking",
                List.of(Ingredient.of(1, "test:input")), "farmersdelight:stuffed_pumpkin_block", 1, 0, List.of(),
                List.of("minecraft:pumpkin")));
        Planner planner = new Planner(k, ad);
        Map<String, Integer> carried = Map.of("farmersdelight:cooking_pot", 1, "minecraft:campfire", 1,
                "test:input", 2, "minecraft:pumpkin", 2);
        assertTrue(planner.plan("farmersdelight:stuffed_pumpkin_block", 2, carried).feasible(),
                "built pot: a pumpkin a run, no bowl wanted");
        assertFalse(planner.plan("farmersdelight:stuffed_pumpkin_block", 2,
                Map.of("farmersdelight:cooking_pot", 1, "minecraft:campfire", 1, "test:input", 2,
                        "minecraft:pumpkin", 1, "minecraft:bowl", 2)).feasible(),
                "one pumpkin and bowls do not serve two stuffed pumpkins");
        assertTrue(planner.plan("farmersdelight:stuffed_pumpkin_block", 1,
                Map.of("test:input", 1, "minecraft:pumpkin", 1), Set.of("farmersdelight:cooking_pot")).feasible(),
                "standing pot: the pumpkin is still gathered");
        assertFalse(planner.plan("farmersdelight:stuffed_pumpkin_block", 1,
                Map.of("test:input", 1, "minecraft:bowl", 1), Set.of("farmersdelight:cooking_pot")).feasible(),
                "standing pot with only a bowl: the meal would never serve");
    }

    @Test
    void fusionPlansSurvivalNetworkOrCreativePanelWhicheverIsCarried() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("techreborn:fusion_reactor/platinum_dust", "techreborn:fusion_reactor",
                List.of(Ingredient.of(1, "techreborn:cell|techreborn:wolframium"),
                        Ingredient.of(1, "techreborn:cell|techreborn:beryllium")),
                "techreborn:platinum_dust", 1));
        Planner planner = new Planner(k, ad);
        Map<String, Integer> cells = Map.of("techreborn:cell|techreborn:wolframium", 1,
                "techreborn:cell|techreborn:beryllium", 1);
        // Survival: controller, ring, sixteen quantum panels and the cable spine.
        Map<String, Integer> survival = new HashMap<>(cells);
        survival.putAll(Map.of("techreborn:fusion_control_computer", 1, "techreborn:fusion_coil", 16,
                "techreborn:quantum_solar_panel", 16, "techreborn:glassfiber_cable", 13));
        assertTrue(planner.plan("techreborn:platinum_dust", 1, survival).feasible(),
                "survival network plans without any creative panel");
        // Fifteen panels is below the modelled network and there is no other supply.
        Map<String, Integer> short15 = new HashMap<>(survival);
        short15.put("techreborn:quantum_solar_panel", 15);
        assertFalse(planner.plan("techreborn:platinum_dust", 1, short15).feasible());
        // Creative alternative: one panel inside the ring, no network demanded.
        Map<String, Integer> creative = new HashMap<>(cells);
        creative.putAll(Map.of("techreborn:fusion_control_computer", 1, "techreborn:fusion_coil", 16,
                "techreborn:creative_solar_panel", 1));
        assertTrue(planner.plan("techreborn:platinum_dust", 1, creative).feasible());
        // Wrong fluids in the cells do not plan as the right ones.
        Map<String, Integer> wrong = new HashMap<>(survival);
        wrong.remove("techreborn:cell|techreborn:wolframium");
        wrong.put("techreborn:cell|techreborn:oil", 1);
        wrong.put("techreborn:cell", 1);
        assertFalse(planner.plan("techreborn:platinum_dust", 1, wrong).feasible(),
                "an oil cell and an empty cell are not a wolframium cell");
    }

    @Test
    void distillationTowerTargetsDieselAndFurtherResultsByFluid() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        Knowledge k = new Knowledge();
        // The tower's only recipe, as its data file states it.
        k.addRecipe(new Recipe("techreborn:distillation_tower/cell", "techreborn:distillation_tower",
                List.of(Ingredient.of(16, "techreborn:cell"),
                        Ingredient.of(16, "techreborn:cell|techreborn:oil")),
                "techreborn:cell|techreborn:diesel", 16, 0, List.of(), List.of(),
                List.of(Ingredient.of(15, "techreborn:cell|techreborn:sulfuric_acid"),
                        Ingredient.of(1, "techreborn:cell|techreborn:glyceryl"))));
        Planner planner = new Planner(k, ad);
        Map<String, Integer> carried = new HashMap<>(Map.of(
                "techreborn:distillation_tower", 1, "techreborn:basic_machine_casing", 17,
                "techreborn:industrial_machine_casing", 17, "techreborn:solid_fuel_generator", 1,
                "minecraft:coal", 8, "techreborn:cell", 16, "techreborn:cell|techreborn:oil", 16));
        var dieselPlan = planner.plan("techreborn:cell|techreborn:diesel", 16, carried);
        assertTrue(dieselPlan.feasible(),
                "diesel cells are an Obtain target: missing=" + dieselPlan.missing()
                        + " steps=" + dieselPlan.steps() + " support=" + ad.supportFor("techreborn:distillation_tower")
                        + " setup=" + ad.setup("techreborn:distillation_tower") + " carried=" + carried);
        assertTrue(planner.plan("techreborn:cell|techreborn:sulfuric_acid", 15, carried).feasible(),
                "a further result is a target too, at its own yield");
        assertTrue(planner.plan("techreborn:cell|techreborn:glyceryl", 1, carried).feasible());
        // Sixteen plain cells and sixteen water cells are not the recipe.
        Map<String, Integer> wrong = new HashMap<>(carried);
        wrong.remove("techreborn:cell|techreborn:oil");
        wrong.put("techreborn:cell|minecraft:water", 16);
        assertFalse(planner.plan("techreborn:cell|techreborn:diesel", 16, wrong).feasible());
        // The order names the fluid.
        var parser = new CommandParser(List.of("techreborn:cell"));
        assertEquals(Optional.of(new Goal.Obtain("techreborn:cell|techreborn:diesel", 16)),
                parser.parse("get 16 diesel cell"));
        assertEquals(Optional.of(new Goal.Obtain("techreborn:cell|techreborn:sulfuric_acid", 15)),
                parser.parse("get 15 cell of sulfuric acid"));
        assertEquals("techreborn:cell", Filled.qualify("techreborn:cell", "minecraft:empty"));
    }

    @Test
    void standingColdCasingPlansAnUpgradeAndHotCasingPlansNone() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("test:blast", "techreborn:blast_furnace",
                List.of(Ingredient.of(1, "test:input")), "test:output", 1, 3000));
        Planner planner = new Planner(k, ad);
        Set<String> cold = Set.of("techreborn:industrial_blast_furnace",
                "techreborn:industrial_blast_furnace|heat=1860");
        Map<String, Integer> carried = Map.of("test:input", 1, "techreborn:industrial_machine_casing", 34);
        assertTrue(planner.plan("test:output", 1, carried, cold).feasible(),
                "standing cold furnace + hotter casing carried: upgrade in place");
        assertFalse(planner.plan("test:output", 1, Map.of("test:input", 1), cold).feasible(),
                "standing cold furnace with no hotter casing does not plan as usable");
        assertFalse(planner.plan("test:output", 1,
                Map.of("test:input", 1, "techreborn:basic_machine_casing", 34), cold).feasible(),
                "more of the cold tier is not an upgrade");
        Set<String> hot = Set.of("techreborn:industrial_blast_furnace",
                "techreborn:industrial_blast_furnace|heat=3730");
        assertTrue(planner.plan("test:output", 1, Map.of("test:input", 1), hot).feasible(),
                "standing hot furnace needs nothing gathered");
    }
}
