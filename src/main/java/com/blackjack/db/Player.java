package com.blackjack.db;

import jakarta.persistence.*;

@Entity
@Table(name = "player")
public class Player {
    @Id
    private Long id;
    private int chips;

    protected Player() {}

    public Player(Long id, int chips) {
        this.id = id;
        this.chips = chips;
    }

    public Long getId() { return id; }
    public int getChips() { return chips; }
    public void setChips(int chips) { this.chips = chips; }
}
