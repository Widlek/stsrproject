package com.blackjack.game;

/** Сообщение игроку. Если tableKey не null, прежнее сообщение этого стола редактируется. */
public record Outbound(long userId, View view, String tableKey) {}
