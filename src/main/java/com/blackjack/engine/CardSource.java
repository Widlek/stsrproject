package com.blackjack.engine;

/** Источник карт. В тестах подменяется заранее заданной последовательностью. */
public interface CardSource {
    Card draw();
}
