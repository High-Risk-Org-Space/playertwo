package dev.playertwo.core.adapter;

import org.junit.jupiter.api.Test;
import java.io.StringReader;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AdapterRegistryFuelTest {
    @Test void derivedFuelReplacesPackTable() throws Exception {
        var reg = new AdapterRegistry();
        reg.load(new StringReader("""
            {"mod":"minecraft","recipe_types":{"minecraft:smelting":
              {"mode":"station","station":"minecraft:furnace","cost":3,"fuel_derived":true}}}"""));
        assertTrue(reg.supportFor("minecraft:smelting").fuel().isEmpty());
        reg.deriveFuel(Map.of("minecraft:stick", 0.5, "minecraft:coal", 8.0, "minecraft:lava_bucket", 100.0));
        var sup = reg.supportFor("minecraft:smelting");
        assertEquals(java.util.List.of("minecraft:lava_bucket", "minecraft:coal", "minecraft:stick"), sup.fuel());
        assertEquals(0.5, sup.fuelPer("minecraft:stick"));
        assertEquals(100.0, sup.fuelPer("minecraft:lava_bucket"));
    }
}
