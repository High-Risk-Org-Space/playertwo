package dev.playertwo.core;

import dev.playertwo.core.work.Jobs;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class JobsTest {
    @Test
    void resolvesCanonicalNamesAndSynonyms() {
        for (String job : Jobs.ALL) {
            assertEquals(Optional.of(job), Jobs.named(job), job);
        }
        assertEquals(Optional.of("trees"), Jobs.named("  Chop Trees  "));
        assertEquals(Optional.of("sort"), Jobs.named("ORGANIZE"));
        assertEquals(Optional.of("extinguish"), Jobs.named("put out fire"));
        assertEquals(Optional.of("sugarcane"), Jobs.named("sugar cane"));
        assertEquals(Optional.empty(), Jobs.named("unknown_job"));
        assertEquals(Optional.empty(), Jobs.named(""));
    }

    @Test
    void classifiesSkillsAndSubsets() {
        assertTrue(Jobs.ALL.containsAll(Jobs.PRODUCTION));
        assertTrue(Jobs.ALL.containsAll(Jobs.LINKED));
        assertTrue(Jobs.ALL.containsAll(Jobs.FILTERED));

        assertEquals("farming", Jobs.skillOf("farm"));
        assertEquals("mining", Jobs.skillOf("trees"));
        assertEquals("husbandry", Jobs.skillOf("shear"));
        assertEquals("combat", Jobs.skillOf("guard"));
        assertEquals("fishing", Jobs.skillOf("fish"));
        assertEquals("crafting", Jobs.skillOf("brew"));
        assertEquals("hauling", Jobs.skillOf("sort"));
        assertEquals("hauling", Jobs.skillOf("other"));
    }
}
