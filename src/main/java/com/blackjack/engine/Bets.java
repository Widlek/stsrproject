package com.blackjack.engine;

final class Bets {
    /** Чётная ставка, чтобы выплата 3:2 всегда была целым числом. */
    static void check(int bet) {
        if (bet <= 0 || bet % 2 != 0) throw new IllegalArgumentException("Ставка должна быть чётной и положительной");
    }
}
