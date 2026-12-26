package com.blackjack.engine;

/** payout — сколько фишек вернуть игроку, включая саму ставку. */
public record Result(long playerId, int handIndex, Outcome outcome, int payout) {}
