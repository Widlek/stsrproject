package com.blackjack.db;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GameRoundRepository extends JpaRepository<GameRound, Long> {
    List<GameRound> findByStatus(GameRound.Status status);
}
