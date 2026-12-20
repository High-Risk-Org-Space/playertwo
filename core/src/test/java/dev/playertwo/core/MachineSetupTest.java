package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Machine/structure setups the companion builds from materials instead of needing a working
 * station already standing: Thermal and Ender IO machines with a generator beside them (and a
 * capacitor in the Ender IO ones), Powah energizing with a rod and furnator, a Farmer's Delight
 * cooking pot over heat with a bowl, and Tech Reborn's single-block and casing multiblocks.
 * Tech Reborn's fusion reactor deliberately has none. The in-game half is
 * tools/ci/machine_setup_scenarios.py.
 */
class MachineSetupTest {
    static final List<String> SETUP_TYPES = List.of(
            "farmersdelight:cooking",
            "thermal:pulverizer", "thermal:sawmill", "thermal:smelter", "thermal:furnace", "thermal:centrifuge",
            "enderio:sag_milling", "enderio:alloy_smelting",
            "powah:energizing",
            "techreborn:grinder", "techreborn:compressor", "techreborn:extractor", "techreborn:assembling_machine",
            "techreborn:blast_furnace", "techreborn:centrifuge", "techreborn:chemical_reactor",
            "techreborn:distillation_tower", "techreborn:implosion_compressor", "techreborn:industrial_electrolyzer",
            "techreborn:industrial_grinder", "techreborn:industrial_sawmill", "techreborn:rolling_machine",
            "techreborn:solid_canning_machine", "techreborn:vacuum_freezer", "techreborn:wire_mill");

    @Test
    void exactlyTheseTypesAreBuildable() throws IOException {
        AdapterRegistry ad = ModRecipeTest.packs();
        assertEquals(new TreeSet<>(SETUP_TYPES), new TreeSet<>(ad.setupTypes()));
        assertNull(ad.setup("techreborn:fusion_reactor"), "fusion needs a coil ring and a start charge, not a minimal setup");
        // Every setup is a real arrangement: blocks around the station, never on top of it.
        for (String type : SETUP_TYPES) {
            var setup = ad.setup(type);
            assertFalse(setup.place().isEmpty(), type);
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
        assertEquals(26, cells(ad, "techreborn:industrial_grinder", "techreborn:basic_machine_casing"));
        assertEquals(17, cells(ad, "techreborn:distillation_tower", "techreborn:basic_machine_casing"));
        assertEquals(17, cells(ad, "techreborn:distillation_tower", "techreborn:industrial_machine_casing"));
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
            for (var install : setup.install()) pieces.add(install.get(0));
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
            assertTrue(new Planner(bare, ad).plan("test:output", 1, Map.of("test:input", 4), Set.of(sup.station())).feasible(),
                    type + ": a standing station needs no setup gathered");
        }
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
    }
}
