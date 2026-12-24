package dev.playertwo.core;

import dev.playertwo.core.nav.ApproachPath;
import dev.playertwo.core.nav.Navigate;
import dev.playertwo.core.category.state.Hunger;
import dev.playertwo.core.survival.Instinct;
import dev.playertwo.core.survival.Sustenance;
import dev.playertwo.core.survival.UseHeldItem;
import dev.playertwo.core.survival.Vitals;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Varied falsifiers for the use-held-item / own-hunger / Navigate-legs
 * primitives: food, drinkable potion, milk cure, totem offhand; hunger
 * depleting, regenerating, starving, planner need; swim and portal moves
 * priced in one route plan, follow intent as Navigate legs.
 */
class PrimitivesUseHungerNavTest {

    // ---- use held item derivation ----

    private static UseHeldItem.Facts facts(String item, String anim, int nutrition,
                                           double heal, boolean harmful, boolean cure, boolean deathSave) {
        return new UseHeldItem.Facts(item, anim, nutrition, 0, heal, harmful, cure, deathSave, 32);
    }

    @Test void useDerivedFromAnimationNotId() {
        // Same derivation for vanilla and invented modded items: animation decides.
        assertEquals(UseHeldItem.Kind.EAT,
                UseHeldItem.derive(facts("minecraft:bread", "eat", 5, 0, false, false, false)).kind());
        assertEquals(UseHeldItem.Kind.EAT,
                UseHeldItem.derive(facts("somemod:space_bar", "eat", 9, 0, false, false, false)).kind());
        assertEquals(UseHeldItem.Kind.DRINK,
                UseHeldItem.derive(facts("minecraft:potion", "drink", 0, 4, false, false, false)).kind());
        assertEquals(UseHeldItem.Kind.DRINK,
                UseHeldItem.derive(facts("minecraft:milk_bucket", "drink", 0, 0, false, true, false)).kind());
        var totem = UseHeldItem.derive(facts("minecraft:totem_of_undying", "none", 0, 0, false, false, true));
        assertEquals(UseHeldItem.Kind.HOLD, totem.kind());
        assertEquals(UseHeldItem.Hand.OFF, totem.hand(), "death-save held in offhand");
        assertEquals(UseHeldItem.Kind.NONE,
                UseHeldItem.derive(facts("minecraft:stick", "none", 0, 0, false, false, false)).kind());
        assertEquals(UseHeldItem.Kind.NONE,
                UseHeldItem.derive(facts("minecraft:bow", "bow", 0, 0, false, false, false)).kind());
    }

    @Test void sustenanceDrinksPotionCuresMilkHoldsTotem() {
        var potion = Sustenance.Option.of(facts("minecraft:potion", "drink", 0, 6, false, false, false));
        var milk = Sustenance.Option.of(facts("minecraft:milk_bucket", "drink", 0, 0, false, true, false));
        var totem = Sustenance.Option.of(facts("somemod:phoenix_charm", "none", 0, 0, false, false, true));
        var bread = Sustenance.Option.of(facts("minecraft:bread", "eat", 5, 0, false, false, false));
        assertEquals(Sustenance.Action.DRINK,
                Sustenance.decide(0.4, 20, false, false, List.of(potion, bread)).action(),
                "hurt at full hunger: drink the healing potion, not eat");
        assertEquals(Sustenance.Action.CURE,
                Sustenance.decide(0.9, 20, true, false, List.of(milk, bread)).action());
        assertEquals(Sustenance.Action.HOLD_DEATH_SAVE,
                Sustenance.decide(0.1, 20, false, true, List.of(totem, bread)).action());
        assertEquals(Sustenance.Action.EAT,
                Sustenance.decide(1.0, 10, false, false, List.of(bread, potion)).action(),
                "hungry and unhurt: eat own food");
        assertEquals(Sustenance.Action.NONE,
                Sustenance.decide(1.0, 20, false, false, List.of(bread, potion, milk)).action());
    }

    // ---- own hunger ----

    @Test void hungerDepletesWithActivitySaturationFirst() {
        Hunger h = new Hunger(20, 5.0f, 0);
        h.exhaust(4.0f * 5);
        assertEquals(20, h.food(), "saturation spent before food");
        assertEquals(0.0f, h.saturation(), 0.01);
        h.exhaust(4.0f * 6);
        assertEquals(14, h.food());
        assertTrue(h.hungry());
    }

    @Test void eatingRestoresOwnHungerCapped() {
        Hunger h = new Hunger(10, 0, 0);
        h.eat(8, 0.8f); // cooked beef-like
        assertEquals(18, h.food());
        assertTrue(h.saturation() > 0 && h.saturation() <= h.food());
        h.eat(8, 0.8f);
        assertEquals(20, h.food(), "capped at full");
    }

    @Test void wellFedRegeneratesAndEmptyStarvesToOne() {
        Hunger fed = new Hunger(19, 0, 0);
        float healed = 0;
        for (int i = 0; i < 200; i++) healed += fed.tick(10, 20, true).heal();
        assertTrue(healed >= 2, "food>=18 regenerates, healed=" + healed);
        Hunger empty = new Hunger(0, 0, 0);
        float damage = 0;
        for (int i = 0; i < 400; i++) damage += empty.tick(5, 20, true).starveDamage();
        assertTrue(damage >= 2, "starving damages, damage=" + damage);
        float floor = 0;
        for (int i = 0; i < 400; i++) floor += empty.tick(1, 20, true).starveDamage();
        assertEquals(0, floor, "starvation floor at 1 health");
        Hunger mid = new Hunger(10, 0, 0);
        for (int i = 0; i < 200; i++) assertEquals(Hunger.Tick.NONE, mid.tick(10, 20, true));
    }

    @Test void plannerNeedIsQuantifiedAndCountsCarried() {
        Hunger h = new Hunger(8, 0, 0);
        assertEquals(12, h.nutritionToObtain(0));
        assertEquals(7, h.nutritionToObtain(5), "carried nutrition counts toward the need");
        assertEquals(0, h.nutritionToObtain(20));
        assertEquals(0, new Hunger(20, 5, 0).nutritionToObtain(0), "full: obtain nothing");
        var carried = List.of(
                Sustenance.Option.of(facts("minecraft:bread", "eat", 5, 0, false, false, false)),
                Sustenance.Option.of(facts("minecraft:rotten_flesh", "eat", 4, 0, true, false, false)),
                Sustenance.Option.of(facts("minecraft:potion", "drink", 0, 6, false, false, false)));
        assertEquals(5, Sustenance.carriedNutrition(carried),
                "only non-harmful eat-animation nutrition counts");
    }

    @Test void instinctReadsOwnHungerNotOwners() {
        // Owner starving, companion full: sharing is allowed.
        var share = new Vitals(1, false, -1, 0, true, false, 8, false, false, false, false, 20, false);
        assertEquals(Instinct.Reflex.FEED_OWNER, Instinct.decide(share, true));
        // Companion hungry, owner full: it eats its own food (old code fed the owner / did nothing).
        var hungry = new Vitals(1, false, -1, 0, true, false, 20, false, false, false, false, 10, false);
        assertEquals(Instinct.Reflex.EAT, Instinct.decide(hungry, true));
        // Both hungry: own hunger first, never give away food it needs.
        var both = new Vitals(1, false, -1, 0, true, false, 8, false, false, false, false, 10, false);
        assertEquals(Instinct.Reflex.EAT, Instinct.decide(both, true));
        // Harmful effect with a cure carried: consume (Sustenance picks the cure).
        var poisoned = new Vitals(0.9, false, -1, 0, true, false, 20, false, false, false, false, 20, true);
        assertEquals(Instinct.Reflex.EAT, Instinct.decide(poisoned, true));
    }

    // ---- Navigate legs: swim + portal priced in one plan ----

    /** Flat world: open air over solid floor, optional water strip and portal cells. */
    private static final class World implements ApproachPath.VoxelWorld {
        final Set<String> water = new HashSet<>(), portal = new HashSet<>();
        static String key(int x, int y, int z) { return x + "," + y + "," + z; }
        @Override public double clearCost(int x, int y, int z) {
            if (y < 64) return INF; // floor
            return 0;
        }
        @Override public double supportCost(int x, int y, int z) {
            return y - 1 < 64 || swimAt(x, y, z) ? 0 : 4;
        }
        @Override public boolean needsPlacement(int x, int y, int z) { return supportCost(x, y, z) > 0; }
        @Override public boolean swimAt(int x, int y, int z) { return water.contains(key(x, y, z)); }
        @Override public boolean portalAt(int x, int y, int z) { return portal.contains(key(x, y, z)); }
    }

    @Test void swimLegPricedInSamePlan() {
        World dry = new World();
        var walk = ApproachPath.planExact(dry, new int[]{0, 64, 0}, new int[]{10, 64, 0}, 4, true);
        assertNotNull(walk);
        World wet = new World();
        for (int x = 3; x <= 7; x++) for (int z = -8; z <= 8; z++) { wet.water.add(World.key(x, 64, z)); wet.water.add(World.key(x, 65, z)); }
        var swim = ApproachPath.planExact(wet, new int[]{0, 64, 0}, new int[]{10, 64, 0}, 4, true);
        assertNotNull(swim, "route across water exists in the one planner");
        assertTrue(swim.cost() > walk.cost(), "swim cells priced above walking: "
                + swim.cost() + " vs " + walk.cost());
        assertTrue(swim.nodes().stream().anyMatch(n -> wet.swimAt(n[0], n[1], n[2])),
                "route actually swims the strip");
    }

    @Test void portalMovePricedAndTerminal() {
        World w = new World();
        w.portal.add(World.key(5, 64, 0)); w.portal.add(World.key(5, 65, 0));
        // Same-dimension route to beyond the portal: never through it.
        var same = ApproachPath.planExact(w, new int[]{0, 64, 0}, new int[]{10, 64, 0}, 4, true);
        assertNotNull(same);
        assertFalse(same.portalTransit());
        assertTrue(same.nodes().stream().noneMatch(n -> w.portalAt(n[0], n[1], n[2])),
                "same-dimension route does not cross a portal it passes");
        // Transit leg ending in the portal cell: priced, flagged.
        var leg = ApproachPath.planSegmentViaPortal(w, new int[]{0, 64, 0}, new int[]{5, 64, 0}, 4, true, 25_000);
        assertNotNull(leg);
        assertTrue(leg.portalTransit(), "leg ends standing in the portal cell");
        assertTrue(leg.cost() >= ApproachPath.PORTAL_COST,
                "portal move priced by consequence, cost=" + leg.cost());
        int[] end = leg.nodes().get(leg.nodes().size() - 1);
        assertArrayEquals(new int[]{5, 64, 0}, end);
    }

    @Test void navigateLegsFollowIntent() {
        // Follow owner in same dimension across water: one leg, swim priced inside it.
        var same = Navigate.plan("minecraft:overworld", new int[]{0, 64, 0},
                "minecraft:overworld", new int[]{10, 64, 0}, 30, List.of(), 0);
        assertTrue(same.feasible());
        assertEquals(1, same.legs().size());
        assertEquals(Navigate.LegKind.SAME_DIMENSION, same.legs().get(0).kind());
        // Follow owner through a portal: transit leg + onward leg, cheapest portal chosen.
        var cross = Navigate.plan("minecraft:overworld", new int[]{0, 64, 0},
                "minecraft:the_nether", new int[]{2, 64, 0}, Double.POSITIVE_INFINITY,
                List.of(new Navigate.PortalCandidate(new int[]{40, 64, 0}, 90),
                        new Navigate.PortalCandidate(new int[]{5, 64, 0}, 12)), 20);
        assertTrue(cross.feasible());
        assertEquals(2, cross.legs().size());
        assertEquals(Navigate.LegKind.PORTAL_TRANSIT, cross.legs().get(0).kind());
        assertArrayEquals(new int[]{5, 64, 0}, cross.legs().get(0).cell());
        assertEquals(12 + ApproachPath.PORTAL_COST + 20, cross.totalCost(), 0.01);
        // No portal known: infeasible with reason, never teleport.
        var none = Navigate.plan("minecraft:overworld", new int[]{0, 64, 0},
                "minecraft:the_nether", new int[]{2, 64, 0}, Double.POSITIVE_INFINITY, List.of(), 0);
        assertFalse(none.feasible());
        assertTrue(none.reason().contains("no portal route"));
    }
}
