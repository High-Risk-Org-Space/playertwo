package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Building coverage for every bundled adapter pack, stated exactly so it cannot drift silently:
 * which recipe types use a station the companion crafts, carries, places and picks back up
 * (STATION / STATION_TOOL), and which only ever use a station somebody else has already built
 * and powered (MACHINE / DROP / TRANSFORM / PEDESTAL / CAST), unless the pack declares a setup
 * for it (generator, casing, heat), which the companion builds from materials (see MachineSetupTest).
 * Thirteen stations also have block layouts (Blueprints.forStation) the planner builds from gathered
 * materials before use (the Botania and Ars ones with their mana/source supply built in):
 * terra plate, alfheim portal, runic altar,
 * enchanting apparatus, imbuement chamber, blood altar, smeltery, foundry, seared melter,
 * scorched alloyer, coke oven, crude blast furnace and alloy kiln. Every other multiblock
 * must already be standing, complete. In this test's knowledge none of the thirteen layouts'
 * materials can be got, so even they stay unplanned
 * here; BuildTest
 * covers the carried case.
 * The in-game half is in tools/ci/scenarios.py (base, create, botania, techreborn and pack sets).
 */
class AdapterStationTest {
    /** Every bundled recipe type: type, mode, station ("-" = none). */
    static final List<String> EXPECTED = List.of(
            "minecraft:crafting hand -",
            "playertwo:crafting_table station minecraft:crafting_table",
            "minecraft:smelting station minecraft:furnace",
            "minecraft:blasting station minecraft:blast_furnace",
            "minecraft:smoking station minecraft:smoker",
            "minecraft:campfire_cooking station minecraft:campfire",
            "minecraft:smithing station minecraft:smithing_table",
            "minecraft:stonecutting station minecraft:stonecutter",
            "farmersdelight:cutting station_tool farmersdelight:cutting_board",
            "farmersdelight:cooking station farmersdelight:cooking_pot",
            "create:milling machine create:millstone",
            "create:pressing machine create:depot",
            "create:cutting machine create:mechanical_saw",
            "create:mixing machine create:basin",
            "create:compacting machine create:basin",
            "create:crushing drop create:crushing_wheel",
            "create:item_application apply -",
            "create:sandpaper_polishing polish -",
            "botania:mana_infusion drop botania:mana_pool",
            "botania:petal_apothecary drop botania:apothecary_default",
            "botania:terra_plate drop botania:terra_plate",
            "botania:elven_trade drop botania:alfheim_portal",
            "botania:runic_altar drop botania:runic_altar",
            "botania:pure_daisy transform botania:pure_daisy",
            "techreborn:grinder machine techreborn:grinder",
            "techreborn:compressor machine techreborn:compressor",
            "techreborn:extractor machine techreborn:extractor",
            "techreborn:assembling_machine machine techreborn:assembly_machine",
            "techreborn:blast_furnace machine techreborn:industrial_blast_furnace",
            "techreborn:centrifuge machine techreborn:industrial_centrifuge",
            "techreborn:chemical_reactor machine techreborn:chemical_reactor",
            "techreborn:distillation_tower machine techreborn:distillation_tower",
            "techreborn:implosion_compressor machine techreborn:implosion_compressor",
            "techreborn:industrial_electrolyzer machine techreborn:industrial_electrolyzer",
            "techreborn:industrial_grinder machine techreborn:industrial_grinder",
            "techreborn:industrial_sawmill machine techreborn:industrial_sawmill",
            "techreborn:rolling_machine machine techreborn:rolling_machine",
            "techreborn:solid_canning_machine machine techreborn:solid_canning_machine",
            "techreborn:vacuum_freezer machine techreborn:vacuum_freezer",
            "techreborn:wire_mill machine techreborn:wire_mill",
            "techreborn:fusion_reactor machine techreborn:fusion_control_computer",
            "techreborn:alloy_smelter station techreborn:iron_alloy_furnace",
            "mekanism:enriching machine mekanism:enrichment_chamber",
            "mekanism:crushing machine mekanism:crusher",
            "mekanism:combining machine mekanism:combiner",
            "mekanism:sawing machine mekanism:precision_sawmill",
            "mekanism:metallurgic_infusing machine mekanism:metallurgic_infuser",
            "mekanism:compressing machine mekanism:osmium_compressor",
            "mekanism:purifying machine mekanism:purification_chamber",
            "mekanism:injecting machine mekanism:chemical_injection_chamber",
            "mekanism:slurry_chain machine mekanism:chemical_dissolution_chamber",
            "thermal:pulverizer machine thermal:machine_pulverizer",
            "thermal:sawmill machine thermal:machine_sawmill",
            "thermal:smelter machine thermal:machine_smelter",
            "thermal:furnace machine thermal:machine_furnace",
            "thermal:centrifuge machine thermal:machine_centrifuge",
            "ae2:inscriber machine ae2:inscriber",
            "ae2:charger machine ae2:charger",
            "ae2:transform drop minecraft:water",
            "immersiveengineering:coke_oven machine immersiveengineering:coke_oven",
            "immersiveengineering:blast_furnace machine immersiveengineering:blast_furnace",
            "immersiveengineering:alloy machine immersiveengineering:alloy_smelter",
            "powah:energizing machine powah:energizing_orb",
            "enderio:sag_milling machine enderio:sag_mill",
            "enderio:alloy_smelting machine enderio:alloy_smelter",
            "industrialforegoing:dissolution_chamber machine industrialforegoing:dissolution_chamber",
            "industrialforegoing:latex_processing machine industrialforegoing:latex_processing_unit",
            "industrialforegoing:fluid_extractor machine industrialforegoing:fluid_extractor",
            "industrialforegoing:latex_line machine industrialforegoing:latex_processing_unit",
            "industrialforegoing:stonework_generate machine industrialforegoing:material_stonework_factory",
            "industrialforegoing:crusher machine industrialforegoing:material_stonework_factory",
            "industrialforegoing:laser_drill_ore machine industrialforegoing:ore_laser_base",
            "industrialforegoing:laser_drill_fluid machine industrialforegoing:fluid_laser_base",
            "industrialforegoing:bioreactor machine industrialforegoing:bioreactor",
            "industrialforegoing:sewage_composter machine industrialforegoing:sewage_composter",
            "industrialforegoing:spores_recreator machine industrialforegoing:spores_recreator",
            "industrialforegoing:dye_mixer machine industrialforegoing:dye_mixer",
            "industrialforegoing:resourceful_furnace machine industrialforegoing:resourceful_furnace",
            "industrialforegoing:water_condensator machine industrialforegoing:water_condensator",
            "mysticalagriculture:reprocessor machine mysticalagriculture:seed_reprocessor",
            "mysticalagriculture:infusion pedestal mysticalagriculture:infusion_altar",
            "ars_nouveau:glyph drop ars_nouveau:scribes_table",
            "ars_nouveau:enchanting_apparatus pedestal ars_nouveau:enchanting_apparatus",
            "ars_nouveau:imbuement pedestal ars_nouveau:imbuement_chamber",
            "bloodmagic:altar machine bloodmagic:altar",
            "bloodmagic:alchemytable machine bloodmagic:alchemytable",
            "tconstruct:casting_table cast tconstruct:seared_table",
            "tconstruct:casting_basin cast tconstruct:seared_basin",
            "tconstruct:retextured_casting_basin cast tconstruct:seared_basin"
    );

    /** Every block the refuel order knows how to feed, and how. */
    static final List<String> EXPECTED_REFUEL = List.of(
            "create:blaze_burner use",
            "botania:gourmaryllis drop",
            "botania:endoflame drop",
            "techreborn:solid_fuel_generator insert",
            "mekanismgenerators:heat_generator insert",
            "thermal:dynamo_stirling insert",
            "ae2:vibration_chamber insert",
            "powah:furnator_starter insert",
            "powah:furnator_basic insert",
            "powah:furnator_hardened insert",
            "powah:furnator_blazing insert",
            "powah:furnator_niotic insert",
            "powah:furnator_spirited insert",
            "powah:furnator_nitro insert",
            "enderio:stirling_generator insert",
            "industrialforegoing:pitiful_generator insert",
            "industrialforegoing:biofuel_generator insert",
            "ars_nouveau:volcanic_sourcelink drop",
            "ars_nouveau:mycelial_sourcelink drop"
    );

    @Test
    void everyBundledAdapterIsClassifiedExactly() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        assertEquals(new TreeSet<>(ModRecipeTest.PACKS), ad.mods());
        List<String> actual = new ArrayList<>();
        for (String row : EXPECTED) {
            String type = row.split(" ")[0];
            RecipeSupport sup = ad.supportFor(type);
            assertTrue(sup.supported(), type);
            actual.add(type + " " + sup.mode().name().toLowerCase(Locale.ROOT) + " " + (sup.station() == null ? "-" : sup.station()));
        }
        assertEquals(EXPECTED, actual);
        assertEquals(EXPECTED_REFUEL, ad.refuels().stream().map(r -> r.block() + " " + r.how()).toList());
        // Pedestal structures: the altar/chamber is not enough, its pedestals must stand too.
        assertEquals("mysticalagriculture:infusion_pedestal", ad.pedestal("mysticalagriculture:infusion"));
        assertEquals("ars_nouveau:arcane_pedestal", ad.pedestal("ars_nouveau:enchanting_apparatus"));
        assertEquals("ars_nouveau:arcane_pedestal", ad.pedestal("ars_nouveau:imbuement"));
    }

    @Test
    void placeableStationsArePlannedAndStandingOnesAreNeverBuilt() throws IOException {
        for (String row : EXPECTED) {
            String type = row.split(" ")[0];
            AdapterRegistry ad = ModRecipeTest.packs();
            RecipeSupport sup = ad.supportFor(type);
            Knowledge k = new Knowledge();
            for (String item : List.of("test:input", "test:stick", "minecraft:coal"))
                k.addSource(item, new Source(Source.Kind.BLOCK, item, 1, 1));
            Map<String, Integer> inv = new HashMap<>(Map.of("test:input", 4, "test:stick", 4, "minecraft:coal", 8));
            if (!sup.requires().isEmpty()) {
                k.addSource(sup.requires().get(0), new Source(Source.Kind.BLOCK, sup.requires().get(0), 1, 1));
                inv.put(sup.requires().get(0), 1);
            }
            k.addRecipe(new Recipe("test:make", type, List.of(Ingredient.of(1, "test:input")), "test:output", 1));
            // Even a station that is trivial to craft must not turn a standing-only type into a
            // build job on its own: the thirteen layout stations also need every other material.
            if (sup.station() != null)
                k.addRecipe(new Recipe("test:station", "minecraft:crafting", List.of(Ingredient.of(1, "test:stick")), sup.station(), 1));
            // A type with a declared setup is buildable, but only with its setup pieces to hand.
            var setup = ad.setup(type);
            if (setup != null) {
                List<String> pieces = new ArrayList<>();
                for (var place : setup.place()) pieces.addAll(place.items());
                for (var install : setup.install()) pieces.add(AdapterRegistry.resolveInstall(install, null).get(0));
                pieces.addAll(setup.pour());
                for (String piece : pieces) inv.put(piece, 64);
            }
            Planner planner = new Planner(k, ad);
            if (sup.station() == null) {
                assertTrue(planner.plan("test:output", 1, inv).feasible(), type + ": no station needed");
            } else if (sup.standingOnly() && setup == null
                    && sup.station().equals("ars_nouveau:scribes_table")) {
                // The one single-block blueprint station: planner builds it from the
                // crafted/carried table, like the multi-block structures below.
                Plan p = planner.plan("test:output", 1, inv);
                assertTrue(p.feasible(), type + ": scribe table is built");
                assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Build), p.steps().toString());
            } else if (sup.standingOnly() && setup == null) {
                assertFalse(planner.plan("test:output", 1, inv).feasible(), type + ": must not plan to build " + sup.station());
                Map<String, Integer> carrying = new HashMap<>(inv);
                carrying.put(sup.station(), 1);
                assertFalse(planner.plan("test:output", 1, carrying).feasible(), type + ": carrying " + sup.station() + " does not power it");
                // A pedestal station also needs its pedestals standing for a recipe with
                // pedestal inputs; the altar alone is not usable for those (see the
                // centre-only case below).
                String pedestal = ad.pedestal(type);
                Set<String> standing = new HashSet<>(ad.supply(type));
                standing.add(sup.station());
                if (pedestal != null) standing.add(pedestal);
                // A Botania station standing with an empty pool is supplied by the planner
                // or not usable at all: usable where it stands means generation already
                // standing by it (both sides of a portal) and, for the pool-scale crafts,
                // the sustained charcoal gathered (417 covers terrasteel and a portal).
                if (dev.playertwo.core.blueprint.Blueprints.manaSupplyFor(sup.station()).isPresent()) {
                    standing.add("botania:endoflame");
                    standing.add("botania:alfheim_supplied");
                    inv.put("minecraft:charcoal", 417);
                }
                assertTrue(planner.plan("test:output", 1, inv, standing).feasible(), type + ": usable where it stands");
                // A gas-fed station standing without its supply chain is not usable: a
                // purification chamber alone has no oxygen and would fail at use time.
                if (!ad.supply(type).isEmpty())
                    assertFalse(planner.plan("test:output", 1, inv, Set.of(sup.station())).feasible(),
                            type + ": station alone, no supply standing");
            } else {
                Plan p = planner.plan("test:output", 1, inv);
                assertTrue(p.feasible(), type + ": placeable station is planned");
                assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("test:station")),
                        type + ": the station itself is crafted before use");
                Map<String, Integer> carrying = new HashMap<>(inv);
                carrying.put(sup.station(), 1);
                Plan carried = planner.plan("test:output", 1, carrying);
                assertTrue(carried.feasible(), type + ": carried station is used");
                assertTrue(carried.steps().stream().noneMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("test:station")),
                        type + ": a carried station is not crafted again");
            }
        }
    }

    @Test
    void centreOnlyPedestalRecipeNeedsNoRing() throws IOException {
        // A source gem in a standing imbuement chamber: the amethyst is the centre input
        // and nothing sits on pedestals, so the chamber alone is a working station (#87:
        // a built, fuelled source setup was refused for want of a pedestal ring).
        AdapterRegistry ad = ModRecipeTest.packs();
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("test:gem", "ars_nouveau:imbuement",
                List.of(Ingredient.of(1, "minecraft:amethyst_shard")), "ars_nouveau:source_gem", 1));
        k.addRecipe(new Recipe("test:ringed", "ars_nouveau:imbuement",
                List.of(Ingredient.of(1, "minecraft:gold_ingot"), Ingredient.of(1, "minecraft:amethyst_shard")),
                "test:ringed_output", 1));
        Planner planner = new Planner(k, ad);
        Map<String, Integer> inv = Map.of("minecraft:amethyst_shard", 1, "minecraft:gold_ingot", 1);
        assertTrue(planner.plan("ars_nouveau:source_gem", 1, inv,
                Set.of("ars_nouveau:imbuement_chamber")).feasible(),
                "centre-only imbuement plans at a bare standing chamber");
        assertFalse(planner.plan("test:ringed_output", 1, inv,
                Set.of("ars_nouveau:imbuement_chamber")).feasible(),
                "a recipe with pedestal inputs still needs the ring standing");
        assertTrue(planner.plan("test:ringed_output", 1, inv,
                Set.of("ars_nouveau:imbuement_chamber", "ars_nouveau:arcane_pedestal")).feasible(),
                "with the ring standing it plans");
    }

    @Test
    void onlyTheThirteenBlueprintStructuresAreBuildableStations() {
        assertEquals("coke oven", dev.playertwo.core.blueprint.Blueprints.forStation("immersiveengineering:coke_oven").orElseThrow().name());
        assertEquals("blast furnace", dev.playertwo.core.blueprint.Blueprints.forStation("immersiveengineering:blast_furnace").orElseThrow().name());
        assertEquals("alloy kiln", dev.playertwo.core.blueprint.Blueprints.forStation("immersiveengineering:alloy_smelter").orElseThrow().name());
        assertEquals("smeltery", dev.playertwo.core.blueprint.Blueprints.forStation("melt|tconstruct:seared_table").orElseThrow().name());
        assertEquals("smeltery", dev.playertwo.core.blueprint.Blueprints.forStation("melt|tconstruct:seared_basin").orElseThrow().name());
        assertEquals("foundry", dev.playertwo.core.blueprint.Blueprints.forStation("melt|tconstruct:scorched_table").orElseThrow().name());
        assertEquals("foundry", dev.playertwo.core.blueprint.Blueprints.forStation("melt|tconstruct:scorched_basin").orElseThrow().name());
        assertEquals("seared melter", dev.playertwo.core.blueprint.Blueprints.forStation("melter|tconstruct:seared_basin").orElseThrow().name());
        assertEquals("seared melter", dev.playertwo.core.blueprint.Blueprints.forStation("melter|tconstruct:seared_table").orElseThrow().name());
        assertEquals("scorched alloyer", dev.playertwo.core.blueprint.Blueprints.forStation("alloyer|tconstruct:seared_basin").orElseThrow().name());
        assertEquals("terra plate", dev.playertwo.core.blueprint.Blueprints.forStation("botania:terra_plate").orElseThrow().name());
        assertEquals("infusion altar", dev.playertwo.core.blueprint.Blueprints.forStation("mysticalagriculture:infusion_altar").orElseThrow().name(),
                "the 8-pedestal ring and lever are plain blocks in fixed cells");
        // A bare casting table and a powered machine are not built.
        assertTrue(dev.playertwo.core.blueprint.Blueprints.forStation("tconstruct:seared_table").isEmpty());
        assertTrue(dev.playertwo.core.blueprint.Blueprints.forStation("create:millstone").isEmpty());
        assertTrue(dev.playertwo.core.blueprint.Blueprints.forStation(null).isEmpty());
    }

    @Test
    void castingNeedsTheFaucetStructureNotJustATable() throws IOException {
        // In game the station name carries the fluid (cast|<table>|<fluid>) or the smeltery behind
        // the faucet (melt|<table>): a bare seared table in the inventory or standing alone is neither.
        AdapterRegistry ad = ModRecipeTest.packs();
        String castType = ad.casting("tconstruct:casting_table", "tconstruct:molten_iron");
        assertEquals("cast|tconstruct:seared_table|tconstruct:molten_iron", ad.supportFor(castType).station());
        assertTrue(ad.supportFor(castType).standingOnly());
        assertEquals("melt|tconstruct:seared_table", AdapterRegistry.smelteryStation("tconstruct:seared_table"));
        assertEquals(Set.of("tconstruct:smeltery_controller", "tconstruct:foundry_controller"), ad.meltingControllers());
        assertEquals(Set.of("tconstruct:seared_melter"), ad.melters());
        assertEquals(Set.of("tconstruct:scorched_alloyer"), ad.alloyers());
        assertEquals(Set.of("tconstruct:seared_heater"), ad.heaters());
        assertTrue(ad.alloyTypes().contains("tconstruct:alloy"), "the type the mod's alloy files declare");
        // A melter variant exists only for single-fluid pours solid fuel can heat (copper
        // at 500 for the first smeltery controller), never for an alloy or obsidian at 1000.
        var casts = List.of(Ingredient.of(1, "tconstruct:seared_bricks"));
        var copper = new AdapterRegistry.Pour("tconstruct:molten_copper", 360,
                List.of(Ingredient.of(4, "minecraft:raw_copper")), Set.of("tconstruct:molten_copper"), 500);
        var melterRecipe = ad.meltedInMelter("tconstruct:smeltery_controller", "tconstruct:retextured_casting_basin",
                casts, "tconstruct:smeltery_controller", 1, copper).orElseThrow();
        assertEquals("melter|tconstruct:seared_basin", ad.supportFor(melterRecipe.type()).station());
        assertEquals(2, melterRecipe.inputs().size(), "the consumed bricks plus what melts");
        var obsidian = new AdapterRegistry.Pour("tconstruct:molten_obsidian", 1000,
                List.of(Ingredient.of(1, "minecraft:obsidian")), Set.of("tconstruct:molten_obsidian"), 1000);
        assertTrue(ad.meltedInMelter("x", "tconstruct:retextured_casting_basin", casts,
                "tconstruct:foundry_controller", 1, obsidian).isEmpty(), "1000 degrees is past a heater");
        var alloyPour = new AdapterRegistry.Pour("tconstruct:molten_obsidian", 1000,
                List.of(Ingredient.of(1, "minecraft:water_bucket"), Ingredient.of(1, "minecraft:lava_bucket")),
                Set.of("tconstruct:molten_obsidian", "minecraft:water", "minecraft:lava"), 1000);
        var alloyerRecipe = ad.alloyed("tconstruct:foundry_controller", "tconstruct:retextured_casting_basin",
                List.of(Ingredient.of(1, "tconstruct:scorched_bricks")), "tconstruct:foundry_controller", 1, alloyPour).orElseThrow();
        assertEquals("alloyer|tconstruct:seared_basin", ad.supportFor(alloyerRecipe.type()).station());

        // From nothing standing, the first controllers plan through the one-block melters:
        // build the melter (or alloyer) from carried parts, then cast. No smeltery needed.
        Knowledge k = new Knowledge();
        k.addRecipe(melterRecipe);
        k.addRecipe(alloyerRecipe);
        Map<String, Integer> carried = new HashMap<>();
        carried.putAll(Map.of("tconstruct:seared_heater", 1, "tconstruct:seared_melter", 1,
                "tconstruct:seared_table", 1, "tconstruct:seared_basin", 1, "tconstruct:seared_faucet", 2,
                "tconstruct:seared_bricks", 1, "minecraft:charcoal", 4, "minecraft:raw_copper", 4));
        carried.putAll(Map.of("tconstruct:scorched_alloyer", 1, "tconstruct:scorched_basin", 1,
                "tconstruct:scorched_table", 1, "tconstruct:scorched_faucet", 2,
                "tconstruct:scorched_fuel_tank", 3, "tconstruct:scorched_bricks", 1,
                "minecraft:lava_bucket", 2, "minecraft:water_bucket", 1));
        var planner = new Planner(k, ad);
        Plan first = planner.plan("tconstruct:smeltery_controller", 1, carried);
        assertTrue(first.feasible(), "first smeltery controller plans via the melter");
        assertTrue(first.steps().stream().anyMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build b
                && b.build().name().equals("seared melter")), first.steps().toString());
        Plan foundry = planner.plan("tconstruct:foundry_controller", 1, carried);
        assertTrue(foundry.feasible(), "first foundry controller plans via the alloyer");
        assertTrue(foundry.steps().stream().anyMatch(st -> st instanceof dev.playertwo.core.plan.Step.Build b
                && b.build().name().equals("scorched alloyer")), foundry.steps().toString());
        // Scorched casting stations run the same recipes, so they are known by the seared name:
        // a foundry's table/basin is a cast/melt station without a second set of recipe types.
        assertEquals("tconstruct:seared_table", ad.stationAlias("tconstruct:scorched_table"));
        assertEquals("tconstruct:seared_basin", ad.stationAlias("tconstruct:scorched_basin"));
        assertEquals("tconstruct:seared_table", ad.stationAlias("tconstruct:seared_table"));
    }
}
