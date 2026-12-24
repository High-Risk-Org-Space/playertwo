package dev.playertwo.core.adapter;

import org.junit.jupiter.api.Test;
import java.io.StringReader;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Recipe-type derivation falsifiers, varied: exact station name, stemmed token
 * containment, ambiguous process names, cross-namespace lookalikes, and a
 * declared pack entry that must win over derivation.
 */
class AdapterRegistryDerivationTest {
    @Test void derivesStationFromRegistryData() throws Exception {
        var reg = new AdapterRegistry();
        reg.load(new StringReader("""
            {"mod":"somemod","recipe_types":{"somemod:declared":{"mode":"hand","cost":1}}}"""));
        var derived = reg.deriveRecipeTypes(
                List.of("somemod:pressing", "somemod:cutting", "somemod:crushing",
                        "somemod:declared", "somemod:smelting", "othermod:pressing"),
                List.of("somemod:mechanical_press", "somemod:cutting_board",
                        "somemod:crushing_wheel", "somemod:crusher",
                        "somemod:declared", "othermod:press"));
        // Stemmed containment: pressing -> mechanical_press, cutting -> cutting_board.
        assertEquals("somemod:mechanical_press", derived.get("somemod:pressing"));
        assertEquals("somemod:cutting_board", derived.get("somemod:cutting"));
        assertEquals(RecipeSupport.Mode.MACHINE, reg.supportFor("somemod:pressing").mode());
        assertTrue(reg.supportFor("somemod:pressing").standingOnly(),
                "derived support is standing-only: never crafted for free");
        assertTrue(reg.derived("somemod:pressing"));
        // Ambiguous: crushing_wheel and crusher name the process equally well.
        assertFalse(derived.containsKey("somemod:crushing"));
        assertFalse(reg.supportFor("somemod:crushing").supported());
        // Declared pack support wins, even with an exact-name block present.
        assertEquals(RecipeSupport.Mode.HAND, reg.supportFor("somemod:declared").mode());
        assertFalse(reg.derived("somemod:declared"));
        // No block names smelting in this namespace: unsupported, named by explain.
        assertFalse(reg.supportFor("somemod:smelting").supported());
        // A press in another namespace does not run othermod's type by name alone
        // unless it is in that namespace: othermod:press does name pressing.
        assertEquals("othermod:press", derived.get("othermod:pressing"));
    }

    @Test void exactPathBeatsContainment() {
        var reg = new AdapterRegistry();
        var derived = reg.deriveRecipeTypes(List.of("somemod:cooking"),
                List.of("somemod:cooking_pot", "somemod:cooking"));
        assertEquals("somemod:cooking", derived.get("somemod:cooking"));
    }

    @Test void interactionPrerequisitesLoadFromPack() throws Exception {
        var reg = new AdapterRegistry();
        try (var r = new java.io.InputStreamReader(
                getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) {
            reg.load(r);
        }
        var enchant = reg.interaction("enchant");
        assertNotNull(enchant);
        assertEquals(List.of("minecraft:enchanting_table"), enchant.station());
        assertEquals(3, enchant.consumes().get("minecraft:lapis_lazuli"));
        assertTrue(reg.interaction("anvil").station().contains("minecraft:chipped_anvil"));
        assertTrue(reg.interactionStations().contains("minecraft:grindstone"));
        assertTrue(reg.interactionStations().contains("minecraft:brewing_stand"));
    }
}
