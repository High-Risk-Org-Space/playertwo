package dev.playertwo.core.game;

/** Five in a row on a 9 x 5 board: the board game a companion will play with its owner. */
public final class FiveInRow {
    public static final int WIDTH = 9, HEIGHT = 5, EMPTY = 0, PLAYER = 1, COMPANION = 2;
    private final int[] cells = new int[WIDTH * HEIGHT];
    private int winner;

    public int at(int i) { return cells[i]; }
    /** PLAYER, COMPANION, or EMPTY while undecided. */
    public int winner() { return winner; }

    public boolean over() {
        if (winner != EMPTY) return true;
        for (int c : cells) if (c == EMPTY) return false;
        return true;
    }

    /** The player's move; the companion answers at once. False if the move isn't possible. */
    public boolean play(int i) {
        if (over() || i < 0 || i >= cells.length || cells[i] != EMPTY) return false;
        place(i, PLAYER);
        if (!over()) place(choose(), COMPANION);
        return true;
    }

    private void place(int i, int who) {
        cells[i] = who;
        if (run(i, who) >= 5) winner = who;
    }

    /** Longest line through {@code i} if {@code who} holds it. */
    private int run(int i, int who) {
        int x = i % WIDTH, y = i / WIDTH, best = 1;
        for (int[] d : new int[][] {{1, 0}, {0, 1}, {1, 1}, {1, -1}}) {
            int n = 1;
            for (int sign = -1; sign <= 1; sign += 2)
                for (int k = 1; k < 5; k++) {
                    int a = x + d[0] * k * sign, b = y + d[1] * k * sign;
                    if (a < 0 || a >= WIDTH || b < 0 || b >= HEIGHT || cells[b * WIDTH + a] != who) break;
                    n++;
                }
            best = Math.max(best, n);
        }
        return best;
    }

    /** Win if it can, block if it must, otherwise extend its longest line near the middle. */
    private int choose() {
        int best = -1, score = Integer.MIN_VALUE;
        for (int i = 0; i < cells.length; i++) {
            if (cells[i] != EMPTY) continue;
            int mine = run(i, COMPANION), theirs = run(i, PLAYER);
            int s = (mine >= 5 ? 10_000 : 0) + (theirs >= 5 ? 5_000 : 0) + mine * mine * 11 + theirs * theirs * 10
                    - Math.abs(i % WIDTH - WIDTH / 2) - Math.abs(i / WIDTH - HEIGHT / 2);
            if (s > score) { score = s; best = i; }
        }
        return best;
    }
}
