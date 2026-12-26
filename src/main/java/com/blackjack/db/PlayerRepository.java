package com.blackjack.db;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PlayerRepository extends JpaRepository<Player, Long> {
    /** Атомарное списание: 0 строк, если фишек не хватает. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Player p set p.chips = p.chips - :amount where p.id = :id and p.chips >= :amount")
    int debit(Long id, int amount);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Player p set p.chips = p.chips + :amount where p.id = :id")
    void credit(Long id, int amount);

    @Query(value = "select id from player where last_bonus is null or last_bonus < :today", nativeQuery = true)
    List<Long> withoutBonus(LocalDate today);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "update player set chips = chips + :amount, last_bonus = :today "
            + "where id = :id and (last_bonus is null or last_bonus < :today)", nativeQuery = true)
    int addBonus(Long id, int amount, LocalDate today);
}
