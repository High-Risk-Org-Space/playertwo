package dev.playertwo.core.survival;

/**
 * What the companion can feel this tick; all the survival decisions are made from this.
 *
 * @param health        0..1
 * @param burning       it is on fire or standing in something that hurts
 * @param threat        distance to the nearest mob attacking it or its owner, or a negative number for none
 * @param threats       how many such mobs
 * @param food          it carries something edible
 * @param weapon        it carries a melee or ranged weapon
 * @param ownerFood     the owner's food level 0..20, or 20 if the owner isn't within reach
 * @param fireNearby    something close by is on fire that shouldn't be
 * @param dark          where it stands is dark enough for monsters to appear
 * @param torches       it carries torches
 * @param drowning      its head is under water and its air is running out
 */
public record Vitals(double health, boolean burning, double threat, int threats, boolean food, boolean weapon,
                     int ownerFood, boolean fireNearby, boolean dark, boolean torches, boolean drowning) {
    public Vitals(double health, boolean burning, double threat, int threats, boolean food, boolean weapon,
                  int ownerFood, boolean fireNearby, boolean dark, boolean torches) {
        this(health, burning, threat, threats, food, weapon, ownerFood, fireNearby, dark, torches, false);
    }

    public static final Vitals CALM = new Vitals(1, false, -1, 0, false, false, 20, false, false, false);
}
