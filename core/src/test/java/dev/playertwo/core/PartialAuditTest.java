package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.Planner;
import dev.playertwo.core.survival.DigToolChoice;
import dev.playertwo.core.survival.EquipAdequacy;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

/** Varied falsifiers for the partial-audit mechanisms: dig tool yield, loadout
 *  choice, deep obtain chains, dynamic interact prerequisites. */
class PartialAuditTest {

    @Test
    void digToolPrefersYieldOverSpeedAndTier() {
        // Leaves: shears yield the block, a faster-tiered axe yields saplings only.
        var leaves = DigToolChoice.choose(List.of(
                new DigToolChoice.Candidate("", 0.05, 1, -1, 1),
                new DigToolChoice.Candidate("minecraft:wooden_axe", 0.05, 2, 0, 1),
                new DigToolChoice.Candidate("minecraft:shears", 1.0, 15, 0, 1)));
        assertEquals("minecraft:shears", leaves.item());
        // Ore: only the adequate pick yields; a diamond pick is not wasted when iron yields the same.
        var ore = DigToolChoice.choose(List.of(
                new DigToolChoice.Candidate("minecraft:wooden_pickaxe", 0, 2, 0, 1),
                new DigToolChoice.Candidate("minecraft:diamond_pickaxe", 1.0, 8, 3, 1),
                new DigToolChoice.Candidate("minecraft:iron_pickaxe", 1.0, 6, 2, 1)));
        assertEquals("minecraft:iron_pickaxe", ore.item());
        // Log: hand and axe yield the same; the cheap fast tool wins over the costly one.
        var log = DigToolChoice.choose(List.of(
                new DigToolChoice.Candidate("", 1.0, 1, -1, 1),
                new DigToolChoice.Candidate("minecraft:netherite_axe", 1.0, 9, 4, 1),
                new DigToolChoice.Candidate("minecraft:stone_axe", 1.0, 4, 1, 1)));
        assertEquals("minecraft:stone_axe", log.item());
        // Nothing yields: fastest cheap tool still clears passage.
        var passage = DigToolChoice.choose(List.of(
                new DigToolChoice.Candidate("", 0, 1, -1, 1),
                new DigToolChoice.Candidate("minecraft:iron_shovel", 0, 6, 2, 0.5)));
        assertEquals("minecraft:iron_shovel", passage.item());
        assertEquals(List.of("minecraft:shears"), new ToolCatalog().acceptable("shears"));
        // Same-tier/same-speed duplicates: finish the more-worn tool first.
        var worn = DigToolChoice.choose(List.of(
                new DigToolChoice.Candidate("minecraft:stone_pickaxe", 1.0, 4, 1, 1.0),
                new DigToolChoice.Candidate("minecraft:stone_pickaxe", 1.0, 4, 1, 0.35),
                new DigToolChoice.Candidate("minecraft:stone_pickaxe", 1.0, 4, 1, 0.80)));
        assertEquals(0.35, worn.durabilityLeft());
    }

    @Test
    void digToolSelectsDiamondPickaxeForObsidian() {
        // Obsidian with real expected yields: diamond pickaxe wins over stone pickaxe and hand.
        var realYield = DigToolChoice.choose(List.of(
                new DigToolChoice.Candidate("", 0.0, 1.0, -1, 1.0),
                new DigToolChoice.Candidate("minecraft:stone_pickaxe", 0.0, 4.0, 1, 1.0),
                new DigToolChoice.Candidate("minecraft:diamond_pickaxe", 1.0, 8.0, 3, 1.0)));
        assertEquals("minecraft:diamond_pickaxe", realYield.item());

        // When sampled yield ties (as documented in Inventory.equipBestTool), DigToolChoice's
        // cheaper-tier tiebreak picks stone_pickaxe; Inventory.equipBestTool guards that with
        // requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state).
        var tiedYield = DigToolChoice.choose(List.of(
                new DigToolChoice.Candidate("", 1.0, 1.0, -1, 1.0),
                new DigToolChoice.Candidate("minecraft:stone_pickaxe", 1.0, 4.0, 1, 1.0),
                new DigToolChoice.Candidate("minecraft:diamond_pickaxe", 1.0, 8.0, 3, 1.0)));
        assertEquals("minecraft:stone_pickaxe", tiedYield.item());
    }

    @Test
    void loadoutCountsEnchantAndShield() {
        var loadout = EquipAdequacy.chooseLoadout(List.of(
                new EquipAdequacy.Piece("minecraft:iron_chestplate", "chestplate", 0, 6, 0, 0, false, 1),
                new EquipAdequacy.Piece("minecraft:leather_chestplate", "chestplate", 0, 3, 0, 8, false, 1),
                new EquipAdequacy.Piece("minecraft:shield", "offhand", 0, 0, 0, 0, true, 0.8),
                new EquipAdequacy.Piece("minecraft:torch", "offhand", 0, 0, 0, 0, false, 1),
                new EquipAdequacy.Piece("minecraft:iron_helmet", "helmet", 0, 2, 0, 0, false, 0.2),
                new EquipAdequacy.Piece("minecraft:iron_helmet", "helmet", 0, 2, 0, 0, false, 0.9)));
        assertEquals("minecraft:leather_chestplate", loadout.get("chestplate").item(),
                "enchant protection beats raw defense");
        assertEquals("minecraft:shield", loadout.get("offhand").item());
        assertEquals(0.9, loadout.get("helmet").durabilityLeft(), 1e-9, "durability tiebreak");
    }

    @Test
    void obtainChainDeeperThanOldDepthTable() throws IOException {
        Knowledge k = new Knowledge();
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) {
            ad.load(r);
        }
        k.addSource("x:raw", new Source(Source.Kind.BLOCK, "x:raw", 1, 1));
        String prev = "x:raw";
        for (int i = 1; i <= 24; i++) {
            k.addRecipe(new Recipe("step" + i, "minecraft:crafting",
                    List.of(Ingredient.of(1, prev)), "x:step" + i, 1));
            prev = "x:step" + i;
        }
        var plan = new Planner(k, ad).plan("x:step24", 1, Map.of());
        assertTrue(plan.feasible(), "24-deep chain plans: " + plan.missing());
        // Cyclic production is still detected and named, not silently infeasible.
        k.addRecipe(new Recipe("loop_a", "minecraft:crafting",
                List.of(Ingredient.of(1, "x:loop_b")), "x:loop_a", 1));
        k.addRecipe(new Recipe("loop_b", "minecraft:crafting",
                List.of(Ingredient.of(1, "x:loop_a")), "x:loop_b", 1));
        var cyclic = new Planner(k, ad).plan("x:loop_a", 1, Map.of());
        assertFalse(cyclic.feasible());
        assertTrue(cyclic.missing().toString().contains("cyclic"), "cycle named: " + cyclic.missing());
    }

    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        final Map<String, Integer> stored = new HashMap<>();
        final Set<String> standing = new HashSet<>();
        final List<String> calls = new ArrayList<>();
        String problem = "";
        int level = 0, blocker = -1;
        public Map<String, Integer> inventory() { return inv; }
        public Map<String, Integer> stored() { return stored; }
        public Set<String> nearbyStations() { return standing; }
        public Status gather(String item, int n, Source s) {
            calls.add("gather " + item + " x" + n + " from " + s.kind());
            if (s.kind() == Source.Kind.CHEST) stored.merge(item, -n, Integer::sum);
            inv.merge(item, n, Integer::sum);
            return Status.SUCCESS;
        }
        public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
        public List<Need> interactionNeeds(String name, String item) {
            return name.equals("anvil")
                    ? List.of(new Need(List.of("minecraft:iron_ingot"), 2)) : List.of();
        }
        public Status anvil(String item, boolean combine) {
            calls.add("anvil iron=" + inv.getOrDefault("minecraft:iron_ingot", 0));
            if (inv.getOrDefault("minecraft:iron_ingot", 0) < 2) { problem = "nothing to repair with"; return Status.FAILED; }
            return Status.SUCCESS;
        }
        public Status enchant(String item, String wanted) {
            calls.add("enchant level=" + level);
            if (level < 3) { blocker = 3; problem = "that costs 3 levels; I'm level " + level; return Status.FAILED; }
            blocker = -1;
            return Status.SUCCESS;
        }
        public int levelBlocker() { return blocker; }
        public int experienceLevel() { return level; }
        public String experienceItem() { return "minecraft:experience_bottle"; }
        public Status gainLevels(int levels) {
            int bottles = inv.getOrDefault("minecraft:experience_bottle", 0);
            calls.add("gainLevels bottles=" + bottles);
            if (bottles == 0) return Status.FAILED;
            inv.put("minecraft:experience_bottle", 0);
            level = levels;
            return Status.SUCCESS;
        }
        public Status followOwner(double d) { return Status.RUNNING; }
        public Status stay() { return Status.RUNNING; }
        public void say(String m) { calls.add("say " + m); }
        public String problem() { return problem; }
    }

    private Companion companion(Fake f) throws IOException {
        Knowledge k = new Knowledge();
        AdapterRegistry ad = new AdapterRegistry();
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) {
            ad.load(r);
        }
        return new Companion(f, new Planner(k, ad), new dev.playertwo.core.plan.Preferences(), ad);
    }

    @Test
    void anvilRepairMaterialFetchedFromStorage() throws IOException {
        Fake f = new Fake();
        f.inv.put("minecraft:iron_sword", 1);
        f.stored.put("minecraft:iron_ingot", 4);
        f.standing.add("minecraft:anvil");
        var c = companion(f);
        c.setGoal(new Goal.Anvil("minecraft:iron_sword", false));
        for (int i = 0; i < 200 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertTrue(f.calls.stream().anyMatch(x -> x.startsWith("gather minecraft:iron_ingot") && x.contains("CHEST")),
                "repair material fetched storage-first, calls=" + f.calls);
        assertTrue(f.calls.contains("anvil iron=2"), "anvil ran with material, calls=" + f.calls);
    }

    @Test
    void enchantLevelBlockerObtainsExperienceAndRetries() throws IOException {
        Fake f = new Fake();
        f.inv.put("minecraft:diamond_sword", 1);
        f.inv.put("minecraft:lapis_lazuli", 3);
        f.stored.put("minecraft:experience_bottle", 16);
        f.standing.add("minecraft:enchanting_table");
        var c = companion(f);
        c.setGoal(new Goal.Enchant("minecraft:diamond_sword", ""));
        for (int i = 0; i < 300 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertTrue(f.calls.stream().anyMatch(x -> x.startsWith("gather minecraft:experience_bottle") && x.contains("CHEST")),
                "bottles fetched storage-first, calls=" + f.calls);
        assertTrue(f.calls.contains("enchant level=3"), "enchant retried at level, calls=" + f.calls);
    }
}
