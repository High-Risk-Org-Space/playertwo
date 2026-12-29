package dev.playertwo.core.survival;

/**
 * Species tactics for the mobs a generic chase-and-swing loses to, as a pure decision so it can be
 * unit-tested without a world. The body measures the situation; this says what a player would do:
 *
 * <ul>
 *   <li><b>Enderman</b> — never shoot it (projectiles just make it teleport); fight it in melee from
 *       under a two-block ceiling it is too tall to enter, aim at its legs rather than its eyes, and
 *       re-acquire it after a teleport instead of chasing the spot it left.</li>
 *   <li><b>Blaze</b> — keep out of melee/fire range, strafe across incoming fireballs, prefer snowballs
 *       (they hurt it and it is fire-immune), break line of sight when a spawner has produced a crowd.</li>
 *   <li><b>Ghast</b> — fight it at bow range from the side rather than underneath it (so the tear falls
 *       somewhere reachable), strafe or deflect its fireball, then go and recover the drop.</li>
 *   <li><b>Farming any of them</b> — retreat and eat before the fight is lost, collect the drop, then
 *       resume; a sustained farm is a loop, not one fight to the death.</li>
 * </ul>
 */
public final class MobTactics {
    private MobTactics() {}

    /** Traits derived from the mob itself (height, flight, ranged attack, fire immunity,
     *  projectile immunity, deflectable projectile, explosion) — never a species table.
     *  Any mob, vanilla or modded, with these traits gets these tactics. */
    public record Traits(boolean tall, boolean flying, boolean ranged, boolean fireImmune,
                         boolean projectileImmune, boolean deflectableProjectile, boolean explosive,
                         boolean gazeAngers, boolean boss, boolean aquatic) {
        public static final Traits GENERIC = new Traits(false,false,false,false,false,false,false,false,false,false);
        public boolean shelterMelee() { return tall && projectileImmune; }
        public boolean snowballVulnerable() { return fireImmune && ranged; }
        /** Boss-class is derived from the mob's own health/damage, aquatic from breathing
         *  underwater: a wither/warden/elder-guardian-class mob is high-threat without a
         *  species table, and a water mob is fought from shore/surface, not chased under. */
        public boolean highThreat() { return flying && ranged || explosive || boss; }
    }

    public enum Move {
        /** Close in and swing (also: re-acquire a teleported enderman). */
        MELEE,
        /** Already in reach: swing from here. */
        SWING,
        /** Build/stand under a two-block ceiling and swing at its legs from inside. */
        SHELTER_MELEE,
        SHOOT,
        SNOWBALL,
        /** Move to the species' fighting band (back off, or close a too-long shot). */
        KEEP_RANGE,
        /** Sidestep across an incoming fireball's line. */
        STRAFE,
        /** A ghast fireball close enough to hit back at it. */
        DEFLECT,
        /** Too many attackers with line of sight: get behind cover / out of sight, then re-engage. */
        BREAK_LINE_OF_SIGHT,
        /** Break off, get clear, eat, and only resume once healed. */
        RETREAT_HEAL,
        /** The fight is over and the drop is on the ground: go and get it before anything else. */
        RECOVER_DROP,
        HOLD
    }

    /**
     * What the body can measure about one fight.
     *
     * @param health      fraction of full health, 0..1
     * @param distance    flat distance to the target, blocks
     * @param heightAbove target's feet minus ours (a ghast overhead is large and positive)
     * @param attackers   hostiles currently targeting us or our owner, nearby
     * @param projectile  an enemy fireball is in flight toward us
     * @param projectileNear that fireball is close enough to swing at
     * @param lowCeiling  solid cover exactly two blocks up: we fit, an enderman does not
     * @param spawner     a mob spawner is near the fight
     * @param dropNearby  the farmed drop is lying on the ground within reach of a walk
     * @param lineOfSight we can see the target (and it can see us)
     */
    public record Situation(Traits traits, double health, boolean food, double distance, double heightAbove,
                            boolean meleeWeapon, boolean bow, int arrows, int snowballs, boolean blocks,
                            int attackers, boolean projectile, boolean projectileNear, boolean lowCeiling,
                            boolean spawner, boolean dropNearby, boolean lineOfSight) {
        public static Builder of(Traits traits) { return new Builder(traits); }

        /** Test-friendly construction with the common case filled in. */
        public static final class Builder {
            private final Traits traits;
            private double health = 1, distance = 8, heightAbove;
            private boolean food, meleeWeapon = true, bow, blocks, projectile, projectileNear, lowCeiling, spawner, dropNearby, lineOfSight = true;
            private int arrows, snowballs, attackers = 1;

            private Builder(Traits traits) { this.traits = traits; }
            public Builder health(double v) { health = v; return this; }
            public Builder food(boolean v) { food = v; return this; }
            public Builder distance(double v) { distance = v; return this; }
            public Builder heightAbove(double v) { heightAbove = v; return this; }
            public Builder meleeWeapon(boolean v) { meleeWeapon = v; return this; }
            public Builder bow(int arrows) { bow = true; this.arrows = arrows; return this; }
            public Builder snowballs(int v) { snowballs = v; return this; }
            public Builder blocks(boolean v) { blocks = v; return this; }
            public Builder attackers(int v) { attackers = v; return this; }
            public Builder projectile(boolean near) { projectile = true; projectileNear = near; return this; }
            public Builder lowCeiling(boolean v) { lowCeiling = v; return this; }
            public Builder spawner(boolean v) { spawner = v; return this; }
            public Builder dropNearby(boolean v) { dropNearby = v; return this; }
            public Builder lineOfSight(boolean v) { lineOfSight = v; return this; }
            public Situation build() {
                return new Situation(traits, health, food, distance, heightAbove, meleeWeapon, bow, arrows, snowballs,
                        blocks, attackers, projectile, projectileNear, lowCeiling, spawner, dropNearby, lineOfSight);
            }
        }
    }

    /** Below this a farm breaks off to heal; ranged species and crowds raise the bar. */
    public static double retreatHealth(Situation s) {
        return retreatHealth(s.traits(), s.attackers(), s.spawner());
    }

    public static double retreatHealth(Traits traits, int attackers, boolean spawner) {
        return traits.highThreat() || traits.aquatic() || attackers >= 3 || spawner && attackers >= 2 ? 0.5 : 0.35;
    }

    /** Healed enough to go back in. Hysteresis, so it does not yo-yo on the threshold. */
    public static boolean healed(double health) { return health >= 0.75; }

    public static Move decide(Situation s) {
        // A fireball already in flight outranks everything except being nearly dead.
        if (s.projectile() && s.health() >= 0.2) {
            if (s.traits().deflectableProjectile() && s.projectileNear() && s.meleeWeapon()) return Move.DEFLECT;
            return Move.STRAFE;
        }
        // The farming loop: break off and heal while there is still a fight to come back to.
        if (s.health() < retreatHealth(s) && (s.food() || s.health() < 0.25)) return Move.RETREAT_HEAL;
        if (s.dropNearby() && s.attackers() == 0) return Move.RECOVER_DROP;

        if (s.traits().shelterMelee()) return shelter(s);
        if (s.traits().boss()) return boss(s);
        if (s.traits().flying() && s.traits().ranged()) return s.traits().fireImmune() ? fireRanged(s) : flyingRanged(s);
        if (s.traits().explosive()) return explosive(s);
        if (s.traits().aquatic()) return aquatic(s);
        return generic(s);
    }

    private static Move shelter(Situation s) {
        // Projectiles never land on it, so the bow stays away however tempting the range looks.
        // Under (or able to build) a two-block ceiling: that is the whole fight.
        if (s.lowCeiling() || s.blocks()) return s.distance() <= 3.2 ? Move.SHELTER_MELEE : Move.MELEE;
        return s.distance() <= 2.6 ? Move.SWING : Move.MELEE;
    }

    private static Move fireRanged(Situation s) {
        // A spawner crowd in the open is how blaze farms end: get out of sight, pick them off singly.
        if (s.attackers() >= 3 && s.lineOfSight()) return Move.BREAK_LINE_OF_SIGHT;
        if (s.snowballs() > 0 && s.distance() >= 4 && s.distance() <= 18 && s.lineOfSight()) return Move.SNOWBALL;
        // Preserve a bow/arrow reserve for high flyers and ghasts when carrying a sword against a single low target.
        if (s.meleeWeapon() && s.attackers() <= 1 && s.heightAbove() <= 3.5 && s.arrows() <= 24 && s.snowballs() == 0) {
            return s.distance() <= 2.6 ? Move.SWING : Move.MELEE;
        }
        if (s.bow() && s.arrows() > 0 && s.lineOfSight()) {
            if (s.distance() < 5) return Move.KEEP_RANGE;   // too close: it sets us on fire in melee
            if (s.distance() > 24) return Move.KEEP_RANGE;  // too far to hit reliably
            return Move.SHOOT;
        }
        if (s.snowballs() > 0 && s.lineOfSight()) return Move.KEEP_RANGE;
        if (!s.lineOfSight() && (s.snowballs() > 0 || s.bow() && s.arrows() > 0)) return Move.KEEP_RANGE; // regain sight at range
        // No ranged option left and hovering out of sword reach: don't pillar into mid-air under fire.
        if (s.arrows() == 0 && s.snowballs() == 0 && s.heightAbove() > 4.0) {
            return s.attackers() >= 2 ? Move.BREAK_LINE_OF_SIGHT : Move.HOLD;
        }
        // No ranged option: only close in on a single blaze at good health.
        if (s.attackers() >= 2) return Move.BREAK_LINE_OF_SIGHT;
        return s.distance() <= 2.6 ? Move.SWING : Move.MELEE;
    }

    private static Move flyingRanged(Situation s) {
        boolean overhead = s.heightAbove() > 6 && s.distance() < 6;
        if (s.bow() && s.arrows() > 0) {
            // Not underneath it: its fireball splashes there and the tear falls wherever it dies.
            if (overhead || s.distance() < 8 || s.distance() > 28) return Move.KEEP_RANGE;
            return s.lineOfSight() ? Move.SHOOT : Move.KEEP_RANGE;
        }
        // No bow: only a ghast that has come down low can be reached at all.
        if (s.heightAbove() <= 3 && s.distance() <= 3) return Move.SWING;
        return Move.HOLD;
    }

    private static Move explosive(Situation s) {
        // Never stand in blast reach: shoot it, or hit-and-retreat band.
        if (s.bow() && s.arrows() > 0 && s.lineOfSight() && s.distance() > 4) return Move.SHOOT;
        return s.distance() <= 3.5 ? Move.KEEP_RANGE : Move.MELEE;
    }

    /** Boss-class (derived health/damage, any species): never trade melee blows standing
     *  still. Shoot from a strafing band while projectiles land; an armoured phase that
     *  stops taking projectile damage is observed by the body, which then closes to melee
     *  (projectileImmune in the situation). No ranged weapon: hit in reach, otherwise close. */
    private static Move boss(Situation s) {
        if (s.traits().projectileImmune()) return s.distance() <= 2.6 ? Move.SWING : Move.MELEE;
        if (s.bow() && s.arrows() > 0) {
            if (!s.lineOfSight() || s.distance() < 8 || s.distance() > 32) return Move.KEEP_RANGE;
            return Move.SHOOT;
        }
        if (s.snowballs() > 0 && s.traits().snowballVulnerable() && s.lineOfSight()
                && s.distance() >= 4 && s.distance() <= 18) return Move.SNOWBALL;
        return s.distance() <= 2.6 ? Move.SWING : Move.MELEE;
    }

    /** Water mob: fight from shore/surface at range when a ranged weapon is carried —
     *  chasing it under water trades air for nothing. Melee only when already in reach
     *  or no ranged option exists (then swim-melee, surfacing is survival's reflex). */
    private static Move aquatic(Situation s) {
        if (s.bow() && s.arrows() > 0 && !s.traits().projectileImmune()) {
            if (s.distance() <= 2.6 && s.meleeWeapon()) return Move.SWING;
            if (!s.lineOfSight() || s.distance() < 5 || s.distance() > 20) return Move.KEEP_RANGE;
            return Move.SHOOT;
        }
        return s.distance() <= 2.6 ? Move.SWING : Move.MELEE;
    }

    private static Move generic(Situation s) {
        if (s.bow() && s.arrows() > 0 && s.distance() > 5 && s.distance() <= 20 && s.lineOfSight()) return Move.SHOOT;
        return s.distance() <= 2.6 ? Move.SWING : Move.MELEE;
    }

    /**
     * Eye contact is what angers an enderman. While hunting one we look at its legs; while merely
     * passing one we look away entirely. (A carved pumpkin is the wearable version of the same trick.)
     */
    public static boolean avertGaze(Traits traits, boolean huntingIt) {
        return traits.gazeAngers() && !huntingIt;
    }

    /** Where on the target to aim the eyes: legs for an enderman, centre mass for the rest. */
    public static double aimHeight(Traits traits) {
        return traits.gazeAngers() ? 0.4 : 0.5;
    }
}
