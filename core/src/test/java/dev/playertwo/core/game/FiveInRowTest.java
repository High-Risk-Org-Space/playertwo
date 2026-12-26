package dev.playertwo.core.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FiveInRowTest {
    @Test
    void startsEmptyAndUndecided() {
        FiveInRow game = new FiveInRow();
        assertEquals(FiveInRow.EMPTY, game.winner());
        assertFalse(game.over());
        for (int i = 0; i < FiveInRow.WIDTH * FiveInRow.HEIGHT; i++) {
            assertEquals(FiveInRow.EMPTY, game.at(i));
        }
    }

    @Test
    void rejectsOutOfBoundsMovesWithoutChangingBoard() {
        FiveInRow game = new FiveInRow();
        assertFalse(game.play(-1));
        assertFalse(game.play(FiveInRow.WIDTH * FiveInRow.HEIGHT));
        assertFalse(game.play(100));
        assertEquals(FiveInRow.EMPTY, game.winner());
        assertFalse(game.over());
        for (int i = 0; i < FiveInRow.WIDTH * FiveInRow.HEIGHT; i++) {
            assertEquals(FiveInRow.EMPTY, game.at(i));
        }
    }

    @Test
    void rejectsOccupiedCellForBothPlayerAndCompanion() {
        FiveInRow game = new FiveInRow();
        assertTrue(game.play(0));
        assertEquals(FiveInRow.PLAYER, game.at(0));
        assertEquals(FiveInRow.COMPANION, game.at(10));

        assertFalse(game.play(0));
        assertFalse(game.play(10));

        int occupied = 0;
        for (int i = 0; i < FiveInRow.WIDTH * FiveInRow.HEIGHT; i++) {
            if (game.at(i) != FiveInRow.EMPTY) occupied++;
        }
        assertEquals(2, occupied);
    }

    @Test
    void companionExtendsLineAndBlocksPlayerRow() {
        FiveInRow game = new FiveInRow();
        assertTrue(game.play(0));
        assertEquals(FiveInRow.COMPANION, game.at(10));
        assertTrue(game.play(1));
        assertEquals(FiveInRow.COMPANION, game.at(2));
        assertEquals(FiveInRow.EMPTY, game.winner());
        assertFalse(game.over());
    }

    @Test
    void companionWinEndsGameAndRejectsFurtherMoves() {
        FiveInRow game = new FiveInRow();
        int[] moves = {0, 9, 27, 36, 1, 3, 4, 8, 44};
        for (int m : moves) {
            assertTrue(game.play(m), "expected move " + m + " to be accepted");
        }
        assertTrue(game.over());
        assertEquals(FiveInRow.COMPANION, game.winner());
        assertEquals(FiveInRow.COMPANION, game.at(22));
        assertFalse(game.play(43));
        assertEquals(FiveInRow.EMPTY, game.at(43));
    }
}
