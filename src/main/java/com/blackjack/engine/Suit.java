package com.blackjack.engine;

public enum Suit {
    SPADES("♠"), HEARTS("♥"), DIAMONDS("♦"), CLUBS("♣");

    public final String symbol;

    Suit(String symbol) { this.symbol = symbol; }
}
