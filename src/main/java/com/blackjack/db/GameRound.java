package com.blackjack.db;

import jakarta.persistence.*;

@Entity
@Table(name = "game_round")
public class GameRound {
    public enum Status { ACTIVE, FINISHED, REFUNDED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Long playerId;
    private int stake;
    private int payout;
    @Enumerated(EnumType.STRING)
    private Status status = Status.ACTIVE;

    protected GameRound() {}

    public GameRound(Long playerId, int stake) {
        this.playerId = playerId;
        this.stake = stake;
    }

    public Long getId() { return id; }
    public Long getPlayerId() { return playerId; }
    public int getStake() { return stake; }
    public boolean isActive() { return status == Status.ACTIVE; }
    public void addStake(int amount) { stake += amount; }

    public void close(Status status, int payout) {
        this.status = status;
        this.payout = payout;
    }
}
