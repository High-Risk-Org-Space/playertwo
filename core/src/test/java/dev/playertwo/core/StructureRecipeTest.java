package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.GoalCodec;
import dev.playertwo.core.blueprint.Blueprints;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Build capability derivation: a modded multi-block structure follows its declared recipe
 * (required blocks, positions, orientation, forming finish, formed validation), derived by
 * one generic path. Regular building (shelter, a stated layout) declares no formed pattern
 * and is not a structure. Denominator: 3 declared structures across 3 mods/shapes
 * (Tinkers' smeltery, Botania terra plate, IE coke oven) plus 1 invented declaration no
 * code knows, and 3 refused declarations.
 */
class StructureRecipeTest {
    private AdapterRegistry load(String pack) throws IOException {
        var ad = new AdapterRegistry();
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/" + pack + ".json"))) {
            ad.load(r);
        }
        return ad;
    }

    @Test
    void declaredStructuresDeriveCellsOrientationAndFormedPattern() throws IOException {
        // Tinkers' smeltery: oriented controller/drains/faucets, formed pattern is the
        // pattern the mod requires (floor, controller, tank, drains facing out).
        var smeltery = load("tconstruct").structure("tconstruct:smeltery_controller");
        assertNotNull(smeltery);
        assertEquals(9, smeltery.cells().size());
        assertEquals(5, smeltery.formed().size());
        assertNull(smeltery.finish(), "a smeltery forms itself once complete");
        assertEquals(Map.of("tconstruct:seared_bricks", 1, "tconstruct:seared_table", 1,
                "tconstruct:seared_basin", 1, "tconstruct:smeltery_controller", 1,
                "tconstruct:seared_fuel_tank", 1, "tconstruct:seared_drain", 2,
                "tconstruct:seared_faucet", 2), smeltery.materials());
        assertTrue(smeltery.formed().stream().anyMatch(c -> c.item().equals("tconstruct:smeltery_controller")
                && c.state().equals("facing=north")), "controller orientation is part of the recipe");
        assertEquals(smeltery.toBuild(), Blueprints.smeltery(), "named build is the declaration, no Java cell table");
        assertTrue(Blueprints.smeltery().structure());

        // Botania terra plate: flat 3x3 pattern sunk one block, plate on top; the whole
        // pattern is the formed validation.
        var terra = load("botania").structure("botania:terra_plate");
        assertNotNull(terra);
        assertEquals(10, terra.cells().size());
        assertEquals(terra.cells(), terra.formed());
        assertEquals(Map.of("botania:livingrock", 5, "minecraft:lapis_block", 4, "botania:terra_plate", 1),
                terra.materials());
        assertEquals(terra.toBuild(), Blueprints.terraPlate());
        // The planner-built powered variant keeps the structure's formed pattern.
        var powered = Blueprints.forStation("botania:terra_plate").orElseThrow();
        assertEquals(terra.formed(), powered.formed());
        assertTrue(powered.placements().size() > terra.cells().size(), "supply line composed around the structure");

        // IE coke oven: 27-brick cube, hammer finish, formed block read back.
        var coke = load("immersiveengineering").structure("immersiveengineering:coke_oven");
        assertNotNull(coke);
        assertEquals(27, coke.cells().size());
        assertEquals(Map.of("immersiveengineering:cokebrick", 27), coke.materials());
        assertEquals("immersiveengineering:hammer", coke.finish().tool());
        assertEquals("immersiveengineering:coke_oven", coke.finish().formed());
        assertEquals(1, coke.formed().size());
        assertEquals(coke.toBuild(), Blueprints.cokeOven());
        assertEquals(coke.toBuild(), Blueprints.forStation("immersiveengineering:coke_oven").orElseThrow());
    }

    @Test
    void regularBuildingIsNotAStructure() {
        assertFalse(Blueprints.shelter().structure(), "a shelter is repeated Place, not a structure recipe");
        assertTrue(Blueprints.shelter().formed().isEmpty());
        var layout = new Goal.Build("layout", java.util.List.of(
                new Goal.Placement(0, 0, 0, "minecraft:stone_bricks", true),
                new Goal.Placement(1, 0, 0, "minecraft:oak_stairs", true, "facing=north")));
        assertFalse(layout.structure(), "a stated layout order is regular building, however exact");
    }

    @Test
    void anInventedDeclarationDerivesWithNoCodeKnowingIt() {
        // A structure no Java table names: derivation is from the declaration alone.
        var ad = new AdapterRegistry();
        ad.load(new StringReader("""
                {"mod":"invented","structures":{"invented:kiln":{"name":"invented kiln",
                  "cells":[{"block":"invented:brick","at":[[0,0,0],[1,0,0],[0,1,0],[1,1,0]]},
                           {"block":"invented:door","at":[0,0,1],"state":"facing=south"}],
                  "finish":{"tool":"invented:wrench","at":[0,1,0],"face":"south","formed":"invented:kiln"},
                  "formed":[{"block":"invented:kiln","at":[0,1,0]},
                            {"block":"invented:door","at":[0,0,1],"state":"facing=south"}]}}}
                """));
        var kiln = ad.structure("invented:kiln");
        assertNotNull(kiln);
        assertEquals(Map.of("invented:brick", 4, "invented:door", 1), kiln.materials());
        Goal.Build build = kiln.toBuild();
        assertTrue(build.structure());
        assertEquals(5, build.placements().size());
        assertEquals("invented:wrench", build.finish().tool());
        // Formed pattern survives a restart through the goal codec.
        assertEquals(build, GoalCodec.fromJson(GoalCodec.toJson(build)).orElseThrow());
    }

    @Test
    void declarationsWithoutAFormedPatternAreRefused() {
        // No formed pattern: regular building dressed as a structure.
        assertThrows(IllegalArgumentException.class, () -> new AdapterRegistry().load(new StringReader("""
                {"mod":"x","structures":{"x:thing":{"name":"thing",
                  "cells":[{"block":"x:brick","at":[0,0,0]}]}}}
                """)));
        // Two required cells in one position.
        assertThrows(IllegalArgumentException.class, () -> new AdapterRegistry().load(new StringReader("""
                {"mod":"x","structures":{"x:thing":{"name":"thing",
                  "cells":[{"block":"x:brick","at":[0,0,0]},{"block":"x:stone","at":[0,0,0]}],
                  "formed":[{"block":"x:brick","at":[0,0,0]}]}}}
                """)));
        // A finish whose formed block is not in the validation pattern.
        assertThrows(IllegalArgumentException.class, () -> new AdapterRegistry().load(new StringReader("""
                {"mod":"x","structures":{"x:thing":{"name":"thing",
                  "cells":[{"block":"x:brick","at":[0,0,0]}],
                  "finish":{"tool":"x:hammer","at":[0,0,0],"face":"south","formed":"x:thing"},
                  "formed":[{"block":"x:brick","at":[0,0,0]}]}}}
                """)));
    }
}
