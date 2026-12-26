package com.blackjack.game;

public record Outbound(long userId, View view, String tableKey) {}
