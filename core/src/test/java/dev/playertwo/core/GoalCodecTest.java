package dev.playertwo.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.GoalCodec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class GoalCodecTest {
    @Test
    void roundTripsAllGoalVariants() {
        List<Goal> goals = List.of(
                new Goal.Obtain("minecraft:iron_ingot", 4),
                new Goal.Deliver("minecraft:bread", 8, "home"),
                new Goal.GoTo("quarry"),
                new Goal.Job("torch", 12),
                new Goal.Follow(),
                new Goal.Come(),
                new Goal.Sleep(),
                new Goal.Stay(),
                new Goal.Farm(),
                new Goal.Flatten(),
                new Goal.Refuel(),
                new Goal.Sacrifice(2500),
                new Goal.ChargeOrb(1500),
                new Goal.Smeltery(true),
                new Goal.Smeltery(false),
                new Goal.Unload(),
                new Goal.Duty(),
                new Goal.Scan(),
                new Goal.DragonFight(),
                new Goal.RespawnDragon(),
                new Goal.Enchant("minecraft:diamond_sword", "sharpness"),
                new Goal.Anvil("minecraft:iron_pickaxe", true),
                new Goal.Anvil("", false),
                new Goal.Grindstone("minecraft:bow"),
                new Goal.EncodePattern("minecraft:furnace"),
                new Goal.Explore("stronghold", 200),
                new Goal.Build("oven",
                        List.of(new Goal.Placement(0, 0, 0, "minecraft:stone", true, "facing=north")),
                        new Goal.Finish("minecraft:iron_pickaxe", 0, 0, 0, "north", "minecraft:furnace"),
                        List.of(new Goal.Placement(0, 0, 0, "minecraft:furnace", true, "lit=false"))),
                new Goal.Retrieve("minecraft:the_nether", 10, 64, -5, new Goal.Obtain("minecraft:blaze_rod", 3))
        );
        for (Goal goal : goals) {
            assertEquals(goal, GoalCodec.fromJson(GoalCodec.toJson(goal)).orElseThrow(), goal.getClass().getSimpleName());
        }
    }

    @Test
    void appliesDefaultsAndLegacyFacingField() {
        JsonObject sacrifice = new JsonObject();
        sacrifice.addProperty("goal", "Sacrifice");
        assertEquals(new Goal.Sacrifice(1000), GoalCodec.fromJson(sacrifice).orElseThrow());

        JsonObject charge = new JsonObject();
        charge.addProperty("goal", "ChargeOrb");
        assertEquals(new Goal.ChargeOrb(1000), GoalCodec.fromJson(charge).orElseThrow());

        JsonObject enchant = new JsonObject();
        enchant.addProperty("goal", "Enchant");
        enchant.addProperty("item", "minecraft:bow");
        assertEquals(new Goal.Enchant("minecraft:bow", ""), GoalCodec.fromJson(enchant).orElseThrow());

        JsonObject explore = new JsonObject();
        explore.addProperty("goal", "Explore");
        explore.addProperty("kind", "north");
        assertEquals(new Goal.Explore("north", 0), GoalCodec.fromJson(explore).orElseThrow());

        JsonObject anvil = new JsonObject();
        anvil.addProperty("goal", "Anvil");
        anvil.addProperty("item", "minecraft:shield");
        assertEquals(new Goal.Anvil("minecraft:shield", false), GoalCodec.fromJson(anvil).orElseThrow());

        JsonObject build = new JsonObject();
        build.addProperty("goal", "Build");
        build.addProperty("name", "legacy");
        JsonArray placements = new JsonArray();
        JsonObject cell = new JsonObject();
        cell.addProperty("x", 1);
        cell.addProperty("y", 2);
        cell.addProperty("z", 3);
        cell.addProperty("item", "minecraft:furnace");
        cell.addProperty("facing", "west");
        placements.add(cell);
        build.add("placements", placements);
        Goal.Build decoded = (Goal.Build) GoalCodec.fromJson(build).orElseThrow();
        assertEquals("facing=west", decoded.placements().get(0).state());
        assertFalse(decoded.placements().get(0).exact());
        assertNull(decoded.finish());
        assertTrue(decoded.formed().isEmpty());
    }

    @Test
    void handlesUnknownAndMalformedGoals() {
        JsonObject unknown = new JsonObject();
        unknown.addProperty("goal", "FutureGoal");
        assertEquals(Optional.empty(), GoalCodec.fromJson(unknown));

        JsonObject empty = new JsonObject();
        assertEquals(Optional.empty(), GoalCodec.fromJson(empty));

        JsonObject missingItem = new JsonObject();
        missingItem.addProperty("goal", "Obtain");
        assertEquals(Optional.empty(), GoalCodec.fromJson(missingItem));

        JsonObject retrieve = new JsonObject();
        retrieve.addProperty("goal", "Retrieve");
        retrieve.addProperty("dim", "minecraft:overworld");
        retrieve.addProperty("x", 1);
        retrieve.addProperty("y", 2);
        retrieve.addProperty("z", 3);
        retrieve.add("then", unknown);
        assertEquals(new Goal.Retrieve("minecraft:overworld", 1, 2, 3, new Goal.Follow()),
                GoalCodec.fromJson(retrieve).orElseThrow());
    }
}
