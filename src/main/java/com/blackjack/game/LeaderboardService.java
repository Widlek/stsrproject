package com.blackjack.game;

import com.blackjack.db.PlayerRepository;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** Топ по фишкам в Redis Sorted Set. Источник правды — PostgreSQL. */
@Service
public class LeaderboardService {
    private static final Logger log = LoggerFactory.getLogger(LeaderboardService.class);
    private static final String TOP = "leaderboard";
    private static final String NAMES = "player-names";

    private final StringRedisTemplate redis;
    private final PlayerRepository players;

    public LeaderboardService(StringRedisTemplate redis, PlayerRepository players) {
        this.redis = redis;
        this.players = players;
    }

    /** Выполняется после возврата ставок прерванных раундов. */
    @EventListener(ApplicationReadyEvent.class)
    public void rebuild() {
        safely(() -> {
            redis.delete(TOP);
            players.findAll().forEach(p -> redis.opsForZSet().add(TOP, p.getId().toString(), p.getChips()));
        });
    }

    public void remember(long userId, String name) {
        safely(() -> redis.opsForHash().put(NAMES, Long.toString(userId), name));
    }

    public void refresh(long userId) {
        safely(() -> players.findById(userId).ifPresent(
                p -> redis.opsForZSet().add(TOP, Long.toString(userId), p.getChips())));
    }

    public String top(long userId) {
        try {
            Map<Object, Object> names = redis.opsForHash().entries(NAMES);
            StringBuilder text = new StringBuilder("Топ-10 по фишкам:");
            int place = 1;
            var best = redis.opsForZSet().reverseRangeWithScores(TOP, 0, 9);
            for (var entry : best) {
                text.append('\n').append(place++).append(". ")
                        .append(names.getOrDefault(entry.getValue(), "Игрок"))
                        .append(" — ").append(entry.getScore().intValue());
            }
            Long rank = redis.opsForZSet().reverseRank(TOP, Long.toString(userId));
            if (rank != null) text.append("\n\nВаше место: ").append(rank + 1);
            return text.toString();
        } catch (Exception e) {
            log.warn("Redis недоступен: {}", e.getMessage());
            return "Таблица лидеров временно недоступна";
        }
    }

    /** Сбой Redis не должен ломать игру. */
    private void safely(Runnable action) {
        try {
            action.run();
        } catch (Exception e) {
            log.warn("Redis недоступен: {}", e.getMessage());
        }
    }
}
