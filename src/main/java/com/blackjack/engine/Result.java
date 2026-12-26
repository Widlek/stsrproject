package com.blackjack.engine;

public record Result(long playerId, int handIndex, Outcome outcome, int payout) {}
