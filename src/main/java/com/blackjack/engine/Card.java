package com.blackjack.engine;

public record Card(Rank rank, Suit suit) implements java.io.Serializable {
    @Override
    public String toString() { return rank.label + suit.symbol; }
}
