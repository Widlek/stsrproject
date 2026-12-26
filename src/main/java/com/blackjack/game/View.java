package com.blackjack.game;

import java.util.List;

public record View(String text, List<Button> buttons) {
    public record Button(String label, String data) {}

    static View of(String text) { return new View(text, List.of()); }
}
