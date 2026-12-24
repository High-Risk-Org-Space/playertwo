package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.*;
import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeJson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;

class ModRecipeTest {
    static final List<String> PACKS = List.of("minecraft", "farmersdelight", "create", "botania", "techreborn", "mekanism", "thermal", "ae2",
            "immersiveengineering", "powah", "enderio", "industrialforegoing", "mysticalagriculture", "ars_nouveau", "bloodmagic", "tconstruct");

    static AdapterRegistry packs() throws IOException {
        AdapterRegistry ad = new AdapterRegistry();
        for (String f : PACKS) try (var r = new InputStreamReader(ModRecipeTest.class.getResourceAsStream("/playertwo/adapters/" + f + ".json"))) { ad.load(r); }
        ad.deriveFuel(java.util.Map.of("minecraft:coal",8.0,"minecraft:charcoal",8.0,"minecraft:oak_planks",1.5,"minecraft:birch_planks",1.5,"minecraft:stick",0.5));
        return ad;
    }

    private static Optional<RecipeJson.Parsed> parse(String type, String json) throws IOException {
        return RecipeJson.parse(JsonParser.parseString(json).getAsJsonObject(), packs().shape(type).orElseThrow());
    }

    @Test
    void readsEachModsRecipeShapes() throws IOException {
        var steel = parse("mekanism:metallurgic_infusing", "{\"chemicalInput\":{\"amount\":10,\"tag\":\"mekanism:carbon\"},\"itemInput\":{\"ingredient\":{\"tag\":\"forge:ingots/iron\"}},\"output\":{\"item\":\"mekanism:enriched_iron\"}}").orElseThrow();
        assertEquals(List.of(new RecipeJson.Slot(List.of("#forge:ingots/iron"), 1), new RecipeJson.Slot(List.of("minecraft:coal"), 1)), steel.inputs());
        // Injecting spends ~200 mB of hydrogen chloride a run (the file states 1 mB/tick),
        // made from salt through the supply chain: 140 salt a run, not one. Water vapour
        // injecting is supplied by the chain and gathers nothing.
        var shard = parse("mekanism:injecting", "{\"chemicalInput\":{\"amount\":1,\"gas\":\"mekanism:hydrogen_chloride\"},\"itemInput\":{\"ingredient\":{\"tag\":\"forge:ores/iron\"}},\"output\":{\"count\":4,\"item\":\"mekanism:shard_iron\"}}").orElseThrow();
        assertEquals(List.of(new RecipeJson.Slot(List.of("#forge:ores/iron"), 1), new RecipeJson.Slot(List.of("mekanism:salt"), 140)), shard.inputs());
        assertEquals(4, shard.outputCount());
        var concrete = parse("mekanism:injecting", "{\"chemicalInput\":{\"amount\":1,\"tag\":\"mekanism:water_vapor\"},\"itemInput\":{\"ingredient\":{\"item\":\"minecraft:white_concrete_powder\"}},\"output\":{\"item\":\"minecraft:white_concrete\"}}").orElseThrow();
        assertEquals(List.of(new RecipeJson.Slot(List.of("minecraft:white_concrete_powder"), 1)), concrete.inputs());
        // The slurry chain is declared whole: ore and a sulfur dust in, five crystals out.
        var slurry = packs().declaredRecipes().stream()
                .filter(r -> r.type().equals("mekanism:slurry_chain")).toList();
        assertEquals(7, slurry.size());
        assertTrue(slurry.stream().allMatch(r -> r.outputCount() == 5
                && r.inputs().get(1).alternatives().equals(List.of("mekanism:dust_sulfur"))));
        assertEquals(List.of("mekanism:electrolytic_separator"), packs().supply("mekanism:purifying"));
        var saw = parse("thermal:sawmill", "{\"ingredient\":{\"tag\":\"minecraft:cherry_logs\"},\"result\":[{\"item\":\"minecraft:cherry_planks\",\"count\":6},{\"item\":\"thermal:sawdust\",\"chance\":1.25}]}").orElseThrow();
        assertEquals("minecraft:cherry_planks", saw.output());
        assertEquals(6, saw.outputCount());
        var ie = parse("immersiveengineering:alloy", "{\"input0\":{\"base_ingredient\":{\"tag\":\"forge:glass\"},\"count\":2},\"input1\":{\"tag\":\"forge:dusts/iron\"},\"result\":{\"count\":2,\"item\":\"immersiveengineering:insulating_glass\"}}").orElseThrow();
        assertEquals(2, ie.inputs().get(0).count());
        var coke = parse("immersiveengineering:coke_oven",
                "{\"input\":{\"item\":\"minecraft:coal\"},\"result\":{\"item\":\"immersiveengineering:coal_coke\"},\"time\":1800}").orElseThrow();
        assertEquals("immersiveengineering:coal_coke", coke.output());
        var blast = parse("immersiveengineering:blast_furnace",
                "{\"input\":{\"item\":\"minecraft:iron_ingot\"},\"result\":{\"item\":\"immersiveengineering:ingot_steel\"},\"slag\":{\"item\":\"immersiveengineering:slag\"},\"time\":1200}").orElseThrow();
        assertEquals(List.of(new RecipeJson.Slot(List.of("minecraft:iron_ingot"), 1)), blast.inputs());
        assertEquals("immersiveengineering:ingot_steel", blast.output());
        // The fuel burnt per steel run is an extra input (one coal coke or four charcoal),
        // slag a byproduct, and both IE machines run longer than the default minute before
        // they are judged dead.
        var blastFuel = packs().extraInputs("immersiveengineering:blast_furnace");
        assertEquals(List.of("immersiveengineering:coal_coke", "minecraft:charcoal"), blastFuel.get(0).alternatives());
        assertEquals(4, blastFuel.get(0).countFor("minecraft:charcoal"));
        assertEquals(List.of("immersiveengineering:slag"), packs().supportFor("immersiveengineering:blast_furnace").byproducts());
        assertTrue(packs().supportFor("immersiveengineering:coke_oven").waitSeconds() > 90);
        assertTrue(packs().supportFor("immersiveengineering:blast_furnace").waitSeconds() > 60);
        var ender = parse("enderio:sag_milling", "{\"input\":{\"tag\":\"forge:gems/quartz\"},\"outputs\":[{\"chance\":1.0,\"item\":{\"item\":\"enderio:powdered_quartz\"},\"optional\":false}]}").orElseThrow();
        assertEquals("enderio:powdered_quartz", ender.output());
        var ars = parse("ars_nouveau:imbuement", "{\"count\":2,\"input\":{\"tag\":\"forge:gems/source\"},\"output\":\"ars_nouveau:air_essence\",\"pedestalItems\":[{\"item\":{\"item\":\"minecraft:feather\"}},{\"item\":{\"tag\":\"minecraft:arrows\"}}]}").orElseThrow();
        assertEquals(3, ars.inputs().size());
        assertEquals(List.of("#forge:gems/source"), ars.inputs().get(2).alternatives());
        assertEquals(2, ars.outputCount());
        var slime = parse("industrialforegoing:dissolution_chamber", "{\"input\":[{\"tag\":\"forge:glass\"}],\"inputFluid\":\"{Amount:500,FluidName:\\\"industrialforegoing:latex\\\"}\",\"output\":{\"count\":1,\"item\":\"a:b\"}}").orElseThrow();
        assertEquals(new RecipeJson.Fluid("industrialforegoing:latex", 500), slime.fluid());
        var diorite = parse("create:compacting", "{\"ingredients\":[{\"item\":\"minecraft:calcite\"},{\"item\":\"minecraft:flint\"},{\"amount\":100,\"fluid\":\"minecraft:lava\"}],\"results\":[{\"item\":\"minecraft:diorite\"}]}").orElseThrow();
        assertEquals(List.of(new RecipeJson.Slot(List.of("minecraft:calcite"), 1), new RecipeJson.Slot(List.of("minecraft:flint"), 1)), diorite.inputs());
        assertEquals(new RecipeJson.Fluid("minecraft:lava", 100), diorite.fluid());
        assertEquals("minecraft:diorite", diorite.output());
        var cast = parse("tconstruct:casting_table", "{\"cast\":{\"tag\":\"tconstruct:casts/multi_use/ingot\"},\"fluid\":{\"amount\":90,\"tag\":\"forge:molten_iron\"},\"result\":\"minecraft:iron_ingot\"}").orElseThrow();
        assertEquals(new RecipeJson.Fluid("#forge:molten_iron", 90), cast.fluid());
        // Superheated mixing is fluid out: no item result, 50 mB of lava a cobblestone.
        var lava = parse("create:mixing", "{\"heatRequirement\":\"superheated\",\"ingredients\":[{\"tag\":\"forge:cobblestone\"}],\"results\":[{\"amount\":50,\"fluid\":\"minecraft:lava\"}]}").orElseThrow();
        assertNull(lava.output());
        assertEquals(new RecipeJson.Fluid("minecraft:lava", 50), lava.fluidOutput());
        assertEquals(2, lava.level(), "superheated is heat level 2");
        var brass = parse("create:mixing", "{\"heatRequirement\":\"heated\",\"ingredients\":[{\"item\":\"minecraft:copper_ingot\"},{\"item\":\"create:zinc_ingot\"}],\"results\":[{\"item\":\"create:brass_ingot\",\"count\":2}]}").orElseThrow();
        assertEquals(1, brass.level(), "heated is heat level 1");
        var alloy = parse("create:mixing", "{\"ingredients\":[{\"item\":\"minecraft:andesite\"},{\"item\":\"minecraft:iron_nugget\"}],\"results\":[{\"item\":\"create:andesite_alloy\"}]}").orElseThrow();
        assertEquals(0, alloy.level(), "no heatRequirement is cold");
        // Bucket arithmetic in both units: Forge millibuckets (unit 1) and Fabric droplets
        // (unit 81) must agree — 20 cobblestone to a lava bucket, one lava bucket into
        // diorite. Reading droplets as millibuckets gave 1 and 9 (nightly #114).
        assertEquals(20, RecipeJson.runsToFillBucket(50, 1));
        assertEquals(20, RecipeJson.runsToFillBucket(4050, 81));
        assertEquals(1, RecipeJson.bucketsNeeded(100, 1));
        assertEquals(1, RecipeJson.bucketsNeeded(8100, 81));
        assertEquals(2, RecipeJson.runsToFillBucket(500, 1));
        assertEquals(2, RecipeJson.bucketsNeeded(1500, 1));
        // A coke oven leaves creosote beside its item result; the pack names the fluid.
        var cokeCreosote = parse("immersiveengineering:coke_oven",
                "{\"creosote\":500,\"input\":{\"item\":\"minecraft:coal\"},\"result\":{\"tag\":\"forge:coal_coke\"},\"time\":1800}").orElseThrow();
        assertEquals("#forge:coal_coke", cokeCreosote.output());
        assertEquals(new RecipeJson.Fluid("immersiveengineering:creosote", 500), cokeCreosote.fluidOutput());
        // The alloy kiln burns furnace fuel, and an improved blast furnace counts as the
        // blast-furnace station standing.
        assertEquals(List.of("minecraft:charcoal", "minecraft:coal"),
                packs().supportFor("immersiveengineering:alloy").fuel());
        assertEquals("immersiveengineering:blast_furnace",
                packs().stationAliases().get("immersiveengineering:advanced_blast_furnace"));
        // Blood Magic states the station level each recipe needs as upgradeLevel: an altar
        // recipe's is tier-1 (demonic slate: 3, so a tier 4 altar), an alchemy recipe's is
        // the orb tier itself (arcane ashes: a tier 1 orb).
        var demonic = parse("bloodmagic:altar",
                "{\"input\":{\"item\":\"bloodmagic:infusedslate\"},\"output\":{\"item\":\"bloodmagic:demonslate\"},\"upgradeLevel\":3,\"altarSyphon\":15000}").orElseThrow();
        assertEquals(4, demonic.level());
        var ashes = parse("bloodmagic:alchemytable",
                "{\"input\":[{\"item\":\"minecraft:redstone\"}],\"output\":{\"item\":\"bloodmagic:arcaneashes\"},\"upgradeLevel\":1,\"syphon\":500}").orElseThrow();
        assertEquals(1, ashes.level());
        // Thermal alloy recipes wrap each slot as {"value":[...],"count":n}: bronze is
        // three copper and one tin for four ingots, and must read or the smelter has no alloys.
        var bronze = parse("thermal:smelter", "{\"ingredients\":[{\"value\":[{\"tag\":\"forge:ingots/copper\"},{\"tag\":\"forge:dusts/copper\"}],\"count\":3},"
                + "{\"value\":[{\"tag\":\"forge:ingots/tin\"},{\"tag\":\"forge:dusts/tin\"}],\"count\":1}],"
                + "\"result\":[{\"item\":\"thermal:bronze_ingot\",\"count\":4}]}").orElseThrow();
        assertEquals("thermal:bronze_ingot", bronze.output());
        assertEquals(4, bronze.outputCount());
        assertEquals(List.of(3, 1), bronze.inputs().stream().map(RecipeJson.Slot::count).toList());
        var blazing = parse("powah:energizing", "{\"ingredients\":[{\"item\":\"minecraft:blaze_rod\"}],\"result\":{\"item\":\"powah:crystal_blazing\"},\"energy\":120000}").orElseThrow();
        assertEquals(120000, blazing.level(), "energizing energy lands as the recipe level for tier choice");
        assertTrue(parse("thermal:pulverizer", "{\"ingredient\":{\"item\":\"a:b\"},\"inputFluid\":{},\"result\":{\"item\":\"a:c\"}}").isEmpty());
    }

    @Test
    void shapedGridReadsNestedAndTopLevelLayouts() {
        // Tech Reborn 1.20.1 nests pattern/key under "shaped"; 1.21.1 puts them at the top
        // level. Reading only the top level left every 1.20.1 rolling recipe gridless, so
        // the inputs went in as plain stacks and the machine never started (nightly #115).
        String key = "\"key\":{\"N\":{\"tag\":\"c:nickel_ingots\"},\"C\":{\"item\":\"minecraft:copper_ingot\"}}";
        String pattern = "\"pattern\":[\"NCN\",\"C C\",\"NCN\"]";
        var nested = RecipeJson.shapedGrid(JsonParser.parseString(
                "{\"type\":\"techreborn:rolling_machine\",\"shaped\":{" + pattern + "," + key + "}}").getAsJsonObject());
        var top = RecipeJson.shapedGrid(JsonParser.parseString(
                "{\"type\":\"techreborn:rolling_machine\"," + pattern + "," + key + "}").getAsJsonObject());
        assertEquals(9, nested.size());
        assertEquals(nested, top);
        assertEquals(List.of("#c:nickel_ingots"), nested.get(0).alternatives());
        assertEquals(List.of("minecraft:copper_ingot"), nested.get(1).alternatives());
        assertNull(nested.get(4));
        assertTrue(RecipeJson.shapedGrid(JsonParser.parseString("{\"ingredients\":[]}").getAsJsonObject()).isEmpty());
    }

    /** Against real mod jars: set PLAYERTWO_JARS to a folder of them to see how many recipes of each type can be read. */
    @Test
    void coverageOfRealMods() throws IOException {
        String dir = System.getenv("PLAYERTWO_JARS");
        assumeTrue(dir != null);
        AdapterRegistry ad = packs();
        Map<String, int[]> seen = new TreeMap<>();
        try (var jars = Files.newDirectoryStream(Path.of(dir), "*.jar")) {
            for (Path jar : jars) try (ZipFile z = new ZipFile(jar.toFile())) {
                for (var e : Collections.list(z.entries())) {
                    if (!e.getName().matches("data/[^/]+/recipes/.*\\.json")) continue;
                    JsonObject o;
                    try { o = JsonParser.parseString(new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject(); } catch (RuntimeException x) { continue; }
                    if (!o.has("type")) continue;
                    var shape = ad.shape(o.get("type").getAsString());
                    if (shape.isEmpty()) continue;
                    int[] n = seen.computeIfAbsent(o.get("type").getAsString(), k -> new int[2]);
                    n[1]++;
                    if (RecipeJson.parse(o, shape.get()).isPresent()) n[0]++;
                }
            }
        }
        seen.forEach((k, v) -> System.out.println("COVERAGE " + k + " " + v[0] + "/" + v[1]));
    }
}
