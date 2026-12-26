package com.blackjack.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Map;

import static com.blackjack.engine.Rank.*;
import static org.junit.jupiter.api.Assertions.*;

class EngineTest {
    private static CardSource deck(Rank... ranks) {
        var queue = new ArrayDeque<>(Arrays.asList(ranks));
        return () -> new Card(queue.remove(), Suit.SPADES);
    }

    // Порядок раздачи в соло: игрок, дилер, игрок, дилер, далее добор

    @Test
    void blackjackPaysThreeToTwo() {
        var r = new DealerRound(Map.of(1L, 100), deck(ACE, NINE, KING, SEVEN));
        assertTrue(r.isOver());
        assertEquals(250, r.results().getFirst().payout());
    }

    @Test
    void dealerStandsOnSoft17() {
        var r = new DealerRound(Map.of(1L, 10), deck(TEN, ACE, EIGHT, SIX));
        r.stand(1, 0);
        assertEquals(2, r.dealerCards().size());
        assertEquals(Outcome.WIN, r.results().getFirst().outcome());
    }

    @Test
    void splitMakesTwoHands() {
        var r = new DealerRound(Map.of(1L, 10), deck(EIGHT, TEN, EIGHT, SEVEN, THREE, TEN, TEN));
        r.split(1, 0);
        r.doubleDown(1, 1); // 8+3, удвоение -> 21
        r.stand(1, 2);      // 8+10
        assertEquals(40, r.results().get(0).payout());
        assertEquals(20, r.results().get(1).payout());
    }

    @Test
    void splitAcesGetOneCardAndAreNotBlackjack() {
        var r = new DealerRound(Map.of(1L, 10), deck(ACE, TEN, ACE, NINE, KING, FIVE));
        r.split(1, 0);
        assertTrue(r.isOver());
        assertEquals(Outcome.WIN, r.results().getFirst().outcome());
    }

    @Test
    void staleButtonAndWrongPlayerRejected() {
        var r = new DealerRound(Map.of(1L, 10), deck(TWO, TEN, THREE, SEVEN, FOUR));
        r.hit(1, 0);
        assertThrows(IllegalStateException.class, () -> r.hit(1, 0));
        assertThrows(IllegalStateException.class, () -> r.hit(2, 1));
    }

    @Test
    void duelBothBustIsPush() {
        var r = new DuelRound(1, 2, 10, deck(TEN, TEN, SIX, SIX, KING, KING));
        r.hit(1);
        r.hit(2);
        assertTrue(r.results().stream().allMatch(x -> x.outcome() == Outcome.PUSH));
    }

    @Test
    void roomPlayersActInOrder() {
        var bets = new java.util.LinkedHashMap<Long, Integer>();
        bets.put(1L, 10);
        bets.put(2L, 10);
        var r = new DealerRound(bets, deck(TEN, NINE, TEN, EIGHT, SEVEN, SEVEN));
        assertEquals(1L, r.currentPlayer());
        r.stand(1, 0);
        assertEquals(2L, r.currentPlayer());
        r.stand(2, 1);
        assertTrue(r.isOver());
    }

    @Test
    void duelNaturalBeatsThreeCardTwentyOne() {
        var r = new DuelRound(1, 2, 10, deck(ACE, TEN, KING, FIVE, SIX));
        r.hit(2);
        assertEquals(20, r.results().getFirst().payout());
        assertEquals(0, r.results().get(1).payout());
    }

    @Test
    void duelRejectsMoveAfterStand() {
        var r = new DuelRound(1, 2, 10, deck(TEN, TEN, SEVEN, EIGHT));
        r.stand(1);
        assertThrows(IllegalStateException.class, () -> r.hit(1));
    }

    @Test
    void surrenderReturnsHalf() {
        var r = new DealerRound(Map.of(1L, 10), deck(TEN, TEN, SIX, SIX));
        r.surrender(1, 0);
        assertEquals(5, r.results().getFirst().payout());
        assertEquals(2, r.dealerCards().size());
    }

    @Test
    void roundSurvivesSerialization() throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.ObjectOutputStream(bytes)) {
            out.writeObject(new DealerRound(Map.of(1L, 10), new Shoe(6)));
        }
        var in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(1, ((DealerRound) in.readObject()).handsOf(1).size());
    }
}
