package com.blackjack.engine;

import java.util.ArrayList;
import java.util.List;

public class Hand implements java.io.Serializable {
    private final List<Card> cards = new ArrayList<>();
    private final boolean fromSplit;
    private int bet;
    private boolean finished;
    private boolean surrendered;

    Hand(int bet, boolean fromSplit) {
        this.bet = bet;
        this.fromSplit = fromSplit;
    }

    public List<Card> cards() { return List.copyOf(cards); }
    public int bet() { return bet; }
    public boolean isFinished() { return finished; }
    public boolean isFromSplit() { return fromSplit; }

    private int hardValue() { return cards.stream().mapToInt(c -> c.rank().points).sum(); }

    public boolean isSoft() {
        return hardValue() <= 11 && cards.stream().anyMatch(c -> c.rank() == Rank.ACE);
    }

    public int value() { return isSoft() ? hardValue() + 10 : hardValue(); }
    public boolean isBust() { return value() > 21; }
    public boolean isBlackjack() { return !fromSplit && cards.size() == 2 && value() == 21; }

    void add(Card card) {
        cards.add(card);
        if (value() >= 21) finished = true;
    }

    public boolean isSurrendered() { return surrendered; }
    void surrender() { surrendered = true; finished = true; }
    void finish() { finished = true; }
    void doubleBet() { bet *= 2; }
    Card removeSecond() { return cards.remove(1); }
}
