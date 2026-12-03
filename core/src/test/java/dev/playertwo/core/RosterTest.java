package dev.playertwo.core;

import dev.playertwo.core.brain.Address;
import dev.playertwo.core.brain.Roster;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RosterTest {
    @Test
    void chatLinesSayWhoTheyAreFor() {
        assertEquals(new Address(Address.Kind.NUMBER, 2, "farm"), Address.parse("p2 farm").orElseThrow());
        assertEquals(new Address(Address.Kind.NUMBER, 3, "get 10 cobblestone"), Address.parse("P3, get 10 cobblestone").orElseThrow());
        assertEquals(new Address(Address.Kind.NUMBER, 2, "stay"), Address.parse("Player Two: stay").orElseThrow());
        assertEquals(Address.Kind.EVERYONE, Address.parse("everyone follow").orElseThrow().kind());
        assertEquals(Address.Kind.NEAREST, Address.parse("companion follow").orElseThrow().kind());
        assertTrue(Address.parse("p3 where are you?").orElseThrow().asksWhere());
        assertTrue(Address.parse("p3").isEmpty());
        assertTrue(Address.parse("pickaxe please").isEmpty());
        assertTrue(Address.parse("companionship is nice").isEmpty());
    }

    @Test
    void numbersStayUniqueAndSurviveSaving() {
        Roster r = new Roster();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), owner = UUID.randomUUID();
        r.put(new Roster.Entry(a, 2, owner, "minecraft:overworld", 1, 2, 3));
        r.put(new Roster.Entry(b, 4, null, "minecraft:the_nether", -1, 70, 9));
        assertEquals(3, r.nextNumber(List.of()));
        assertEquals(5, r.nextNumber(List.of(3)));
        assertEquals(r.all(), Roster.fromJson(r.toJson()).all());
        r.remove(a);
        assertEquals(2, r.nextNumber(List.of()));
    }
}
