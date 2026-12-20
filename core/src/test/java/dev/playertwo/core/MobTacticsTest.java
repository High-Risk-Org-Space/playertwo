package dev.playertwo.core;

import dev.playertwo.core.survival.MobTactics;
import dev.playertwo.core.survival.MobTactics.Move;
import dev.playertwo.core.survival.MobTactics.Situation;
import dev.playertwo.core.survival.MobTactics.Species;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Species tactics: the decisions a generic chase-and-swing gets wrong. */
class MobTacticsTest {
    private static Situation.Builder at(Species s, double distance) {
        return Situation.of(s).distance(distance).food(true);
    }

    @Test void speciesAndDropsAreKnown() {
        assertEquals(Species.ENDERMAN, Species.of("minecraft:enderman"));
        assertEquals(Species.BLAZE, Species.of("minecraft:blaze"));
        assertEquals(Species.GHAST, Species.of("minecraft:ghast"));
        assertEquals(Species.OTHER, Species.of("minecraft:husk"));
        assertEquals("minecraft:ender_pearl", Species.ENDERMAN.drop());
        assertEquals("minecraft:blaze_rod", Species.BLAZE.drop());
        assertEquals("minecraft:ghast_tear", Species.GHAST.drop());
    }

    @Test void endermanIsNeverShot() {
        // A bow at perfect range is still wrong: it teleports away from every projectile.
        assertEquals(Move.MELEE, MobTactics.decide(at(Species.ENDERMAN, 12).bow(32).build()));
        assertEquals(Move.MELEE, MobTactics.decide(at(Species.ENDERMAN, 12).bow(32).snowballs(16).build()));
    }

    @Test void endermanIsFoughtUnderALowCeiling() {
        assertEquals(Move.SHELTER_MELEE, MobTactics.decide(at(Species.ENDERMAN, 2).blocks(true).build()));
        assertEquals(Move.SHELTER_MELEE, MobTactics.decide(at(Species.ENDERMAN, 3).lowCeiling(true).build()));
        // Far away (it just teleported): re-acquire it, don't swing at where it was.
        assertEquals(Move.MELEE, MobTactics.decide(at(Species.ENDERMAN, 20).blocks(true).build()));
        // No blocks and no ceiling: plain melee is all there is.
        assertEquals(Move.SWING, MobTactics.decide(at(Species.ENDERMAN, 2).build()));
    }

    @Test void endermanEyesAreAvoidedUnlessHuntingIt() {
        assertTrue(MobTactics.avertGaze(Species.ENDERMAN, false));
        assertFalse(MobTactics.avertGaze(Species.ENDERMAN, true));
        assertFalse(MobTactics.avertGaze(Species.BLAZE, false));
        assertTrue(MobTactics.aimHeight(Species.ENDERMAN) < MobTactics.aimHeight(Species.BLAZE));
    }

    @Test void blazePrefersSnowballsThenBowAtRange() {
        assertEquals(Move.SNOWBALL, MobTactics.decide(at(Species.BLAZE, 10).bow(32).snowballs(16).build()));
        assertEquals(Move.SHOOT, MobTactics.decide(at(Species.BLAZE, 10).bow(32).build()));
        // Too close is melee/fire range; too far is a wasted arrow.
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(Species.BLAZE, 3).bow(32).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(Species.BLAZE, 30).bow(32).build()));
    }

    @Test void blazeCrowdAtASpawnerBreaksLineOfSight() {
        assertEquals(Move.BREAK_LINE_OF_SIGHT,
                MobTactics.decide(at(Species.BLAZE, 10).bow(32).attackers(3).spawner(true).build()));
        // Already out of sight: no need to keep running from it.
        assertEquals(Move.KEEP_RANGE,
                MobTactics.decide(at(Species.BLAZE, 10).bow(32).attackers(3).lineOfSight(false).build()));
    }

    @Test void incomingFireballsAreStrafedOrDeflected() {
        assertEquals(Move.STRAFE, MobTactics.decide(at(Species.BLAZE, 10).bow(32).projectile(false).build()));
        assertEquals(Move.STRAFE, MobTactics.decide(at(Species.GHAST, 16).bow(32).projectile(false).build()));
        // A ghast fireball in swing reach gets hit back; a blaze's small ones just get dodged.
        assertEquals(Move.DEFLECT, MobTactics.decide(at(Species.GHAST, 16).bow(32).projectile(true).build()));
        assertEquals(Move.STRAFE, MobTactics.decide(at(Species.BLAZE, 10).bow(32).projectile(true).build()));
    }

    @Test void ghastIsShotFromTheSideNotFromUnderneath() {
        assertEquals(Move.SHOOT, MobTactics.decide(at(Species.GHAST, 16).heightAbove(10).bow(32).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(Species.GHAST, 2).heightAbove(12).bow(32).build()));
        assertEquals(Move.KEEP_RANGE, MobTactics.decide(at(Species.GHAST, 50).heightAbove(10).bow(32).build()));
        // No bow and it stays high: there is no fight to have.
        assertEquals(Move.HOLD, MobTactics.decide(at(Species.GHAST, 10).heightAbove(12).build()));
        assertEquals(Move.SWING, MobTactics.decide(at(Species.GHAST, 2).heightAbove(1).build()));
    }

    @Test void farmingBreaksOffToHealAndResumes() {
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(Species.BLAZE, 10).bow(32).health(0.3).build()));
        // A spawner crowd raises the bar: half health is already time to break off.
        assertEquals(Move.RETREAT_HEAL,
                MobTactics.decide(at(Species.BLAZE, 10).bow(32).health(0.45).attackers(2).spawner(true).build()));
        assertEquals(Move.SHOOT, MobTactics.decide(at(Species.BLAZE, 10).bow(32).health(0.6).build()));
        // Ranged species break off at half health even without a crowd: the next burst is the risk.
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(Species.BLAZE, 10).bow(32).health(0.4).build()));
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(Species.GHAST, 16).bow(32).health(0.4).build()));
        // No food and not yet desperate: keep fighting rather than retreat to starve.
        assertEquals(Move.SHOOT, MobTactics.decide(at(Species.BLAZE, 10).bow(32).health(0.3).food(false).build()));
        assertEquals(Move.RETREAT_HEAL, MobTactics.decide(at(Species.BLAZE, 10).bow(32).health(0.2).food(false).build()));
        assertFalse(MobTactics.healed(0.5));
        assertTrue(MobTactics.healed(0.8));
    }

    @Test void dropsAreRecoveredOnceTheFightIsOver() {
        assertEquals(Move.RECOVER_DROP,
                MobTactics.decide(at(Species.GHAST, 30).bow(32).attackers(0).dropNearby(true).build()));
        // Not while something is still attacking.
        assertNotEquals(Move.RECOVER_DROP,
                MobTactics.decide(at(Species.GHAST, 16).bow(32).attackers(1).dropNearby(true).build()));
    }

    @Test void genericMobsKeepTheOldBehaviour() {
        assertEquals(Move.SHOOT, MobTactics.decide(at(Species.OTHER, 10).bow(32).build()));
        assertEquals(Move.SWING, MobTactics.decide(at(Species.OTHER, 2).bow(32).build()));
        assertEquals(Move.MELEE, MobTactics.decide(at(Species.OTHER, 10).build()));
    }
}
