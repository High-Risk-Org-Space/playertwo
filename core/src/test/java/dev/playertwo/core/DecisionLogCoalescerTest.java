package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.playertwo.core.report.DecisionLogCoalescer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DecisionLogCoalescerTest {
    @Test
    void alternatingLevelFactsLogOncePlusSummaryNotEveryTick() {
        // Falsifier for the 86%-duplicate scenario log: HUNGER_LOW/HEALTH_LOW
        // re-decided every tick for 1,700 ticks must not emit 3,400 lines.
        var coalescer = new DecisionLogCoalescer();
        List<String> emitted = new ArrayList<>();
        for (int t = 0; t < 1700; t++) {
            coalescer.tick(t, List.of(
                    new String[]{"event:HUNGER_LOW", "", "QUEUE EAT -- hunger low"},
                    new String[]{"event:HEALTH_LOW", "", "QUEUE HEAL -- health low"}),
                    line -> emitted.add(line[0] + " " + line[2]));
        }
        assertEquals(2, emitted.size(), emitted.toString());
        coalescer.tick(1700, List.of(), line -> emitted.add(line[0] + " " + line[2]));
        assertEquals(4, emitted.size(), emitted.toString());
        assertTrue(emitted.get(2).contains("repeated x1700, ticks 0..1699"), emitted.toString());
        assertTrue(emitted.get(3).contains("repeated x1700, ticks 0..1699"), emitted.toString());
    }

    @Test
    void changedReasonIsANewLineAndSingleOccurrenceHasNoSummary() {
        var coalescer = new DecisionLogCoalescer();
        List<String> emitted = new ArrayList<>();
        coalescer.tick(1, List.<String[]>of(new String[]{"event:THREAT_SEEN", "threat", "FIGHT -- 1 attacking"}),
                line -> emitted.add(line[2]));
        coalescer.tick(2, List.<String[]>of(new String[]{"event:THREAT_SEEN", "threat", "FLEE -- hopeless"}),
                line -> emitted.add(line[2]));
        coalescer.tick(3, List.of(), line -> emitted.add(line[2]));
        assertEquals(List.of("FIGHT -- 1 attacking", "FLEE -- hopeless"), emitted);
    }

    @Test
    void duplicateLinesOnFirstTickCoalesceAndKeepCount() {
        var coalescer = new DecisionLogCoalescer();
        List<String> emitted = new ArrayList<>();
        String[] dup = new String[]{"event:THREAT_SEEN", "threat", "FIGHT -- 1 attacking"};
        coalescer.tick(5, List.of(dup, dup), line -> emitted.add(line[2]));
        assertEquals(List.of("FIGHT -- 1 attacking"), emitted);
        coalescer.tick(6, List.of(), line -> emitted.add(line[2]));
        assertEquals(List.of(
                "FIGHT -- 1 attacking",
                "FIGHT -- 1 attacking (repeated x2, ticks 5..5)"), emitted);
    }
}
