package com.blackjack.engine;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class Shoe implements CardSource, java.io.Serializable {
    private final List<Card> cards = new ArrayList<>();

    public Shoe(int decks) {
        for (int i = 0; i < decks; i++)
            for (Suit s : Suit.values())
                for (Rank r : Rank.values())
                    cards.add(new Card(r, s));
        Collections.shuffle(cards, new SecureRandom());
    }

    @Override
    public Card draw() { return cards.removeLast(); }
}
