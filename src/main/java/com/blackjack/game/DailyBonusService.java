package com.blackjack.game;

import com.blackjack.db.PlayerRepository;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Ежедневный бонус. Дата выдачи в БД, поэтому дважды за день он не начисляется. */
@Service
public class DailyBonusService {
    private static final int BONUS = 200;
    private static final ZoneId ZONE = ZoneId.of("Europe/Minsk");

    private final PlayerRepository players;
    private final TransactionTemplate tx;
    private final LocalTime time;

    public DailyBonusService(PlayerRepository players, TransactionTemplate tx,
                             @Value("${bonus.time}") String time) {
        this.players = players;
        this.tx = tx;
        this.time = LocalTime.parse(time);
    }

    public List<Outbound> grant() {
        ZonedDateTime now = ZonedDateTime.now(ZONE);
        List<Outbound> out = new ArrayList<>();
        if (now.toLocalTime().isBefore(time)) return out;
        LocalDate today = now.toLocalDate();
        for (Long id : players.withoutBonus(today)) {
            if (tx.execute(s -> players.addBonus(id, BONUS, today)) == 1) {
                out.add(new Outbound(id, View.of("Ежедневный бонус: +" + BONUS + " фишек"), null));
            }
        }
        return out;
    }
}
