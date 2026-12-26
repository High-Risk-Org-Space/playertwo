package dev.playertwo.core.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class OrderTest {
    private static final Spot ORIGIN = new Spot("minecraft:overworld", 10, 64, -5);

    @Test
    void constructorClampsRadiusHeightAndPriority() {
        Order low = new Order(1, "farm", ORIGIN, -4, -2, List.of(), false, -99, false, 0, null, 1);
        assertEquals(0, low.radius());
        assertEquals(0, low.height());
        assertEquals(Order.MIN_PRIORITY, low.priority());

        Order high = new Order(2, "farm", ORIGIN, 999, 99, List.of(), false, 99, false, 0, null, 1);
        assertEquals(Order.MAX_RADIUS, high.radius());
        assertEquals(16, high.height());
        assertEquals(Order.MAX_PRIORITY, high.priority());
    }

    @Test
    void allowsHandlesEmptyAllowlistDenylistAndWildcards() {
        Order open = Order.of(1, "break", ORIGIN, 4);
        assertTrue(open.allows("minecraft:stone"));
        assertTrue(open.allows("plain_id"));

        Order allow = open.withFilter(List.of("minecraft:stone", "create:*"), false);
        assertTrue(allow.allows("minecraft:stone"));
        assertTrue(allow.allows("create:andesite_alloy"));
        assertFalse(allow.allows("minecraft:dirt"));
        assertFalse(allow.allows("plain_id"));

        Order deny = open.withFilter(List.of("minecraft:bedrock", "ae2:*"), true);
        assertFalse(deny.allows("minecraft:bedrock"));
        assertFalse(deny.allows("ae2:controller"));
        assertTrue(deny.allows("minecraft:stone"));
        assertTrue(deny.allows("plain_id"));
    }

    @Test
    void coversChecksInclusiveBoundsOnAllAxes() {
        Order o = new Order(1, "mine", ORIGIN, 5, 2, List.of(), false, 0, false, 0, null, 64);
        assertTrue(o.covers(15, 66, 0));
        assertTrue(o.covers(5, 62, -10));
        assertFalse(o.covers(16, 64, -5));
        assertFalse(o.covers(10, 67, -5));
        assertFalse(o.covers(10, 61, -5));
        assertFalse(o.covers(10, 64, -11));
    }

    @Test
    void jsonRoundTripPreservesFieldsWithAndWithoutLink() {
        Spot link = new Spot("minecraft:overworld", 20, 64, -5);
        Order withLink = Order.of(7, "move", ORIGIN, 8)
                .withFilter(List.of("minecraft:iron_ingot"), true)
                .withPriority(3)
                .withRedstone(true)
                .withCompanion(2)
                .withLink(link)
                .withCount(16);

        assertEquals(withLink, Order.fromJson(withLink.toJson()));
        String desc = withLink.describe();
        assertTrue(desc.contains("#7 move"));
        assertTrue(desc.contains("except minecraft:iron_ingot"));
        assertTrue(desc.contains("priority 3"));
        assertTrue(desc.contains("redstone-pausable"));
        assertTrue(desc.contains("for p2"));

        Order noLink = Order.of(8, "farm", ORIGIN, 4);
        Order restored = Order.fromJson(noLink.toJson());
        assertEquals(noLink, restored);
        assertNull(restored.link());
    }
}
