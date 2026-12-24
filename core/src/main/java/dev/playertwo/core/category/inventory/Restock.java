package dev.playertwo.core.category.inventory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Restock marks on the companion's own backpack slots (GUI ctrl+click): slot index -> item + target count.
 * A marked slot is kept topped up to its target by the standing stock-rule idle chore: withdraw from
 * base chests first, else the planner gathers/crafts the shortfall. Low priority only; an active
 * player order is never pre-empted. Pure data/logic so it is unit-testable without Minecraft.
 */
public final class Restock {
    public record Mark(String item, int target) {}

    private final Map<Integer, Mark> marks = new LinkedHashMap<>();

    public Map<Integer, Mark> marks() { return Map.copyOf(marks); }
    public Mark at(int slot) { return marks.get(slot); }
    public boolean isEmpty() { return marks.isEmpty(); }

    /** Ctrl+click: mark an unmarked slot for {@code item} at {@code defaultTarget}, or unmark a marked slot. */
    public boolean toggle(int slot, String item, int defaultTarget) {
        if (marks.remove(slot) != null) return false;
        if (item == null || item.isEmpty()) return false;
        marks.put(slot, new Mark(item, clamp(defaultTarget)));
        return true;
    }

    public void set(int slot, String item, int target) {
        if (item == null || item.isEmpty() || target <= 0) marks.remove(slot);
        else marks.put(slot, new Mark(item, clamp(target)));
    }

    public void clear(int slot) { marks.remove(slot); }

    /** Ctrl+scroll: adjust a marked slot's target, clamped to 1..64. */
    public int adjust(int slot, int delta) {
        Mark m = marks.get(slot);
        if (m == null) return 0;
        int target = clamp(m.target() + delta);
        marks.put(slot, new Mark(m.item(), target));
        return target;
    }

    /** Ctrl+right-click fallback: cycle 16 -> 32 -> 64 -> 16 (1 stays 1 for tools). */
    public int cycle(int slot) {
        Mark m = marks.get(slot);
        if (m == null) return 0;
        int target = m.target() <= 1 ? 1 : m.target() < 32 ? 32 : m.target() < 64 ? 64 : 16;
        marks.put(slot, new Mark(m.item(), target));
        return target;
    }

    private static int clamp(int target) { return Math.max(1, Math.min(64, target)); }

    /**
     * What the stock-rule idle chore should aim for, item -> total count held. Several slots marked
     * for the same item sum their targets; an existing (larger) stock rule for the item wins.
     */
    public Map<String, Integer> stockRules(Map<String, Integer> existing) {
        Map<String, Integer> out = new LinkedHashMap<>(existing);
        Map<String, Integer> want = new LinkedHashMap<>();
        for (Mark m : marks.values()) want.merge(m.item(), m.target(), Integer::sum);
        want.forEach((item, n) -> out.merge(item, n, Math::max));
        return out;
    }

    /** Slots below target given what each marked slot currently holds (slot -> count of the marked item). */
    public Map<Integer, Integer> shortfalls(Map<Integer, Integer> heldInSlot) {
        Map<Integer, Integer> out = new LinkedHashMap<>();
        marks.forEach((slot, m) -> {
            int shortBy = m.target() - heldInSlot.getOrDefault(slot, 0);
            if (shortBy > 0) out.put(slot, shortBy);
        });
        return out;
    }

    public JsonArray toJson() {
        JsonArray a = new JsonArray();
        marks.forEach((slot, m) -> {
            JsonObject o = new JsonObject();
            o.addProperty("slot", slot);
            o.addProperty("item", m.item());
            o.addProperty("target", m.target());
            a.add(o);
        });
        return a;
    }

    public void load(JsonArray a) {
        marks.clear();
        if (a == null) return;
        a.forEach(e -> {
            JsonObject o = e.getAsJsonObject();
            set(o.get("slot").getAsInt(), o.get("item").getAsString(), o.get("target").getAsInt());
        });
    }
}
