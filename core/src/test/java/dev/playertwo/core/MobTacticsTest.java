package dev.playertwo.core;

import dev.playertwo.core.survival.MobTactics;
import dev.playertwo.core.survival.MobTactics.Move;
import dev.playertwo.core.survival.MobTactics.Situation;
import dev.playertwo.core.survival.MobTactics.Traits;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Trait tactics: decisions derived from mob traits, any species/mod. */
class MobTacticsTest {
    static final Traits TALL_TELEPORT = new Traits(true,false,false,false,true,false,false,true,false,false);
    static final Traits FLYING_FIRE_RANGED = new Traits(false,true,true,true,false,false,false,false,false,false);
    static final Traits FLYING_RANGED_DEFLECT = new Traits(false,true,true,false,false,true,false,false,false,false);
    static final Traits EXPLOSIVE = new Traits(false,false,false,false,false,false,true,false,false,false);
    // Boss-class and aquatic are derived traits (health/damage, underwater breathing),
    // varied across the shapes vanilla/modded bosses and water mobs take.
    static final Traits BOSS_FLYING = new Traits(false,true,false,true,false,false,false,false,true,false);
    static final Traits BOSS_MELEE = new Traits(true,false,false,false,false,false,false,false,true,false);
    static final Traits BOSS_ARMOURED = new Traits(false,true,false,true,true,false,false,false,true,false);
    static final Traits AQUATIC_RANGED = new Traits(false,false,true,false,false,false,false,false,false,true);
    static final Traits AQUATIC_MELEE = new Traits(false,false,false,false,false,false,false,false,false,true);
    static final Traits BOSS_AQUATIC = new Traits(false,false,true,false,false,false,false,false,true,true);
    private static Situation.Builder at(Traits s, double distance) {
        return Situation.of(s).distance(distance).food(true);
    }

    @Test void traitsDeriveTacticsNotSpecies() {
        assertTrue(TALL_TELEPORT.shelterMelee());
        assertTrue(FLYING_FIRE_RANGED.snowballVulnerable());
        assertTrue(FLYING_RANGED_DEFLECT.highThreat());
        assertFalse(Traits.GENERIC.highThreat());
    }

    @Test void endermanIsNeverShot() {
        // A bow at perfect range is still wrong: it teleports away from every projectile.
        assertEquals(Move.MELEE, MobTactics.decide(at(TALL_TELEPORT, 12).bow(32).build()));
        assertEquals(Move.MELEE, MobTactics.decide(at(TALL_TELEPORT, 12).bow(32).snowballs(16).build()));
    }

    @Test void endermanIsFoughtUnderALowCeiling() {
        assertEquals(Move.SHELTER_MELEE, MobTactics.decide(at(TALL_TELEPORT, 2).blocks(true).build()));
        assertEquals(Move.SHELTER_MELEE, MobTactics.decide(at(TALL_TELEPORT, 3).lowCeiling(true).build()));
        // Far away (it just teleported): re-acquire it, don't swing at where it was.
        assertEquals(Move.MELEE, MobTactics.decide(at(TALL_TELEPORT, 20).blocks(true).build()));
        // No blocks and no ceiling: plain melee is all there is.
        assertEquals(Move.SWING, MobTactics.decide(at(TALL_TELEPORT, 2).build()));
    }

    @Test void endermanEyesAreAvoidedUnlessHuntingIt() {
        assertTrue(MobTactics.avertGaze(TALL_TELEPORT, false));
        assertFalse(MobTactics.avertGaze(TALL_TELEPORT, true));
        assertFalse(MobTactics.avertGaze(FLYING_FIRE_RANGED, false));
        assertTrue(MobTactics.aimHeight(TALL_TELEPORT) < MobTactics.aimHeight(FLYING_FIRE_RANGED));
    }

    @Test void blazePrefersSnowballsThenBowAtRange() {
        assertEquals(Move.SNOWBALL, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).snowballs(16).build()));
        assertEquals(Move.SHOOT, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).build()));
        // Too close is melee/fire range; too far is a wasted arrow.
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(FLYING_FIRE_RANGED, 3).bow(32).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(FLYING_FIRE_RANGED, 30).bow(32).build()));
    }

    @Test void blazeCrowdAtASpawnerBreaksLineOfSight() {
        assertEquals(Move.BREAK_LINE_OF_SIGHT,
                MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).attackers(3).spawner(true).build()));
        // Already out of sight: no need to keep running from it.
        assertEquals(Move.KEEP_RANGE,
                MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).attackers(3).lineOfSight(false).build()));
    }

    @Test void incomingFireballsAreStrafedOrDeflected() {
        assertEquals(Move.STRAFE, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).projectile(false).build()));
        assertEquals(Move.STRAFE, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 16).bow(32).projectile(false).build()));
        // A ghast fireball in swing reach gets hit back; a blaze's small ones just get dodged.
        assertEquals(Move.DEFLECT, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 16).bow(32).projectile(true).build()));
        assertEquals(Move.STRAFE, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).projectile(true).build()));
    }

    @Test void ghastIsShotFromTheSideNotFromUnderneath() {
        assertEquals(Move.SHOOT, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 16).heightAbove(10).bow(32).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 2).heightAbove(12).bow(32).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 50).heightAbove(10).bow(32).build()));
        // No bow and it stays high: there is no fight to have.
        assertEquals(Move.HOLD, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 10).heightAbove(12).build()));
        assertEquals(Move.SWING, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 2).heightAbove(1).build()));
    }

    @Test void farmingBreaksOffToHealAndResumes() {
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).health(0.3).build()));
        // A spawner crowd raises the bar: half health is already time to break off.
        assertEquals(Move.RETREAT_HEAL,
                MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).health(0.45).attackers(2).spawner(true).build()));
        assertEquals(Move.SHOOT, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).health(0.6).build()));
        // Ranged species break off at half health even without a crowd: the next burst is the risk.
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).health(0.4).build()));
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(FLYING_RANGED_DEFLECT, 16).bow(32).health(0.4).build()));
        // No food and not yet desperate: keep fighting rather than retreat to starve.
        assertEquals(Move.SHOOT, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).health(0.3).food(false).build()));
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(FLYING_FIRE_RANGED, 10).bow(32).health(0.2).food(false).build()));
        assertFalse(MobTactics.healed(0.5));
        assertTrue(MobTactics.healed(0.8));
    }

    @Test void dropsAreRecoveredOnceTheFightIsOver() {
        assertEquals(Move.RECOVER_DROP,
                MobTactics.decide(at(FLYING_RANGED_DEFLECT, 30).bow(32).attackers(0).dropNearby(true).build()));
        // Not while something is still attacking.
        assertNotEquals(Move.RECOVER_DROP,
                MobTactics.decide(at(FLYING_RANGED_DEFLECT, 16).bow(32).attackers(1).dropNearby(true).build()));
    }

    @Test void genericMobsKeepTheOldBehaviour() {
        assertEquals(Move.SHOOT, MobTactics.decide(at(Traits.GENERIC, 10).bow(32).build()));
        assertEquals(Move.SWING, MobTactics.decide(at(Traits.GENERIC, 2).bow(32).build()));
        assertEquals(Move.MELEE, MobTactics.decide(at(Traits.GENERIC, 10).build()));
    }

    @Test void bossIsShotFromAStrafingBandNeverTradedInMelee() {
        assertTrue(BOSS_FLYING.highThreat());
        assertEquals(Move.SHOOT, MobTactics.decide(at(BOSS_FLYING, 16).bow(64).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(BOSS_FLYING, 4).bow(64).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(BOSS_MELEE, 40).bow(64).build()));
        assertEquals(Move.SHOOT, MobTactics.decide(at(BOSS_AQUATIC, 14).bow(64).build()));
        // No ranged weapon: melee is all there is, in reach swing, else close.
        assertEquals(Move.SWING, MobTactics.decide(at(BOSS_MELEE, 2).build()));
        assertEquals(Move.MELEE, MobTactics.decide(at(BOSS_MELEE, 10).build()));
        // Boss breaks off to heal at half health, like other high-threat fights.
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(BOSS_FLYING, 16).bow(64).health(0.45).build()));
    }

    @Test void armouredBossPhaseClosesToMelee() {
        // Projectiles observed not landing (armoured phase): bow stays away, melee closes.
        assertEquals(Move.MELEE, MobTactics.decide(at(BOSS_ARMOURED, 12).bow(64).build()));
        assertEquals(Move.SWING, MobTactics.decide(at(BOSS_ARMOURED, 2).bow(64).build()));
    }

    @Test void waterMobIsFoughtFromShoreNotChasedUnder() {
        assertEquals(Move.SHOOT, MobTactics.decide(at(AQUATIC_RANGED, 10).bow(32).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(AQUATIC_RANGED, 3).bow(32)).build());
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(AQUATIC_MELEE, 24).bow(32).build()));
        // No ranged option: swim-melee.
        assertEquals(Move.MELEE, MobTactics.decide(at(AQUATIC_MELEE, 8).build()));
        assertEquals(Move.SWING, MobTactics.decide(at(AQUATIC_MELEE, 2).build()));
        // Water fight breaks off earlier: air and health both run out under water.
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(AQUATIC_RANGED, 10).bow(32).health(0.45).build()));
    }

    @Test void explosiveNeverStoodNextTo() {
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(EXPLOSIVE, 2).build()));
        assertEquals(Move.SHOOT, MobTactics.decide(at(EXPLOSIVE, 10).bow(8).build()));
    }
}
