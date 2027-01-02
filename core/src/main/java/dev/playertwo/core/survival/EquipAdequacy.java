package dev.playertwo.core.survival;

import java.util.List;

/**
 * Equip adequacy derived from item data the platform reports (damage,
 * armour, toughness, blocking, enchantment protection), not a tier table:
 * a shield or a protection enchantment counts toward surviving a threat
 * exactly as its numbers say, whatever the item is called.
 */
public final class EquipAdequacy {
    /** One carried/worn gear piece, derived by the platform. */
    public record Piece(String item, String slot, double damage, double armour, double toughness,
                        double enchantProtection, boolean blocks, double durabilityLeft) {}

    private EquipAdequacy() {}

    /** Effective protection of a set: armour + toughness + enchantments + shield block. */
    public static double protection(List<Piece> worn) {
        double armour = 0, toughness = 0, ench = 0;
        boolean shield = false;
        for (Piece p : worn) {
            armour += p.armour();
            toughness += p.toughness();
            ench += p.enchantProtection();
            shield |= p.blocks();
        }
        // Vanilla-shaped diminishing returns, inputs derived not tabled.
        double reduced = Math.min(20, Math.max(armour / 5, armour - 4 / (2 + toughness / 4)));
        return reduced + ench * 0.5 + (shield ? 6 : 0);
    }

    /** Adequate for a threat dealing {@code threatDamage} per hit at {@code health} points. */
    public static boolean adequate(List<Piece> worn, double threatDamage, double health) {
        if (threatDamage <= 0) return true;
        double perHit = threatDamage * (1 - protection(worn) / 25.0);
        if (perHit <= 0) return health > 0;
        return health / perHit >= 4; // survive at least four hits: time to eat/flee
    }

    /**
     * Best piece per slot by protection contribution (armour, toughness,
     * enchant protection, shield block), durability tiebreak. Slot names are
     * the platform's equipment slots; one winner per slot, in slot order seen.
     */
    public static java.util.Map<String, Piece> chooseLoadout(List<Piece> carried) {
        java.util.Map<String, Piece> best = new java.util.LinkedHashMap<>();
        for (Piece p : carried) {
            if (p.slot() == null || p.slot().isEmpty()) continue;
            Piece cur = best.get(p.slot());
            if (cur == null || contribution(p) > contribution(cur) + 1e-9
                    || Math.abs(contribution(p) - contribution(cur)) <= 1e-9
                            && p.durabilityLeft() > cur.durabilityLeft())
                best.put(p.slot(), p);
        }
        return best;
    }

    private static double contribution(Piece p) {
        return p.armour() + p.toughness() * 0.5 + p.enchantProtection() * 0.5 + (p.blocks() ? 6 : 0);
    }

    /** Best weapon carried by damage, durability-weighted; null if none. */
    public static Piece bestWeapon(List<Piece> carried) {
        Piece best = null;
        for (Piece p : carried) {
            if (p.damage() <= 0) continue;
            if (best == null || p.damage() * Math.min(1, p.durabilityLeft() * 4)
                    > best.damage() * Math.min(1, best.durabilityLeft() * 4)) best = p;
        }
        return best;
    }
}
