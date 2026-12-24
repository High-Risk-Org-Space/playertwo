package dev.playertwo.core.plan;

import dev.playertwo.core.work.AreaHarvest;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HabitatRarityTest {
    @Test void priorStrictlyDecreasesAsHabitatWidens() {
        double[] fractions = {0.0, 1.0/60, 0.05, 0.1, 0.25, 0.5, 1.0};
        for (int i = 1; i < fractions.length; i++)
            assertTrue(HabitatRarity.prior(fractions[i]) < HabitatRarity.prior(fractions[i-1]),
                    fractions[i-1] + " vs " + fractions[i]);
        // Badlands-only class (few biomes) prices far above common sand class.
        assertTrue(HabitatRarity.prior(0.05) > 3 * HabitatRarity.prior(0.5));
        // Mooshroom class (one biome) prices far above cow class (half the biomes).
        assertTrue(HabitatRarity.prior(1.0/60) > 4 * HabitatRarity.prior(0.5));
        assertEquals(10.0, HabitatRarity.prior(-1)); // unknown habitat: flat default
    }

    @Test void ringBudgetDerivedFromRarity() {
        assertTrue(HabitatRarity.maxRadius(1.0) < HabitatRarity.maxRadius(0.25));
        assertTrue(HabitatRarity.maxRadius(0.25) < HabitatRarity.maxRadius(0.05));
        assertTrue(HabitatRarity.maxRadius(0.05) < HabitatRarity.maxRadius(0.01));
        assertEquals(264, HabitatRarity.maxRadius(-1)); // unknown keeps historical bound
        assertEquals(264, HabitatRarity.maxRadius(0));  // no habitat: blocked, not searched farther
        // Common source exhausts in fewer legs than rare, coverage order unchanged.
        SearchPlan common = new SearchPlan(0, 0, (x, z) -> 0, HabitatRarity.maxRadius(1.0));
        int legs = 0; while (!common.exhausted() && legs < 1000) { common.advance("expired"); legs++; }
        SearchPlan rare = new SearchPlan(0, 0, (x, z) -> 0, HabitatRarity.maxRadius(0.02));
        int rareLegs = 0; while (!rare.exhausted() && rareLegs < 1000) { rare.advance("expired"); rareLegs++; }
        assertTrue(legs < rareLegs, legs + " vs " + rareLegs);
    }

    @Test void areaHarvestFactMatrix() {
        // column crop: above base harvest, base left
        assertTrue(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,true,true,false,false,false,false,false,true)).harvest());
        assertFalse(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,true,false,false,false,false,false,false,true)).harvest());
        // stem fruit: beside stem harvest, placed fruit left, unripe left
        assertTrue(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,false,false,true,true,false,false,true,true)).harvest());
        assertFalse(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,false,false,true,false,false,false,true,true)).harvest());
        assertFalse(AreaHarvest.decide(new AreaHarvest.Facts(true,true,false,false,false,true,true,false,false,true,true)).harvest());
        // replaceable plant and layered block harvest; full cube left
        assertTrue(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,false,false,false,false,true,false,false,true)).harvest());
        assertTrue(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,false,false,false,false,false,true,false,true)).harvest());
        assertFalse(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,false,false,false,false,false,false,true,true)).harvest());
        // cluster: max-yield variant harvest, bud left; no drops / wrong family left
        assertTrue(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,false,false,false,false,false,false,false,true)).harvest());
        assertFalse(AreaHarvest.decide(new AreaHarvest.Facts(true,true,true,false,false,false,false,false,false,false,false)).harvest());
        assertFalse(AreaHarvest.decide(new AreaHarvest.Facts(true,false,true,false,false,false,false,true,false,false,true)).harvest());
        assertFalse(AreaHarvest.decide(new AreaHarvest.Facts(false,true,true,false,false,false,false,true,false,false,true)).harvest());
    }

    @Test void structureOnlyGeneratesSeenOnly() {
        assertEquals(dev.playertwo.core.knowledge.Source.Search.SEEN,
                SearchDerivation.derive(new SearchDerivation.Facts(false,false,false,true,false,true)).search());
        assertEquals(dev.playertwo.core.knowledge.Source.Search.SURFACE,
                SearchDerivation.derive(new SearchDerivation.Facts(false,false,false,true,true,false)).search());
    }
}
