package com.blackjack.game;

import com.blackjack.db.*;
import com.blackjack.engine.*;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 1 на 1: приглашение по ссылке и матчмейкинг по одинаковой ставке. */
@Service
public class DuelService {
    private static final Duration TURN_TIME = Duration.ofSeconds(45);

    private record Waiting(long userId, String name, int bet, String code) {} // code == null — очередь матчмейкинга

    private static class Duel {
        long id;
        DuelRound round;
        final Map<Long, String> names = new LinkedHashMap<>();
        final Map<Long, Long> roundIds = new LinkedHashMap<>();
        final Map<Long, Instant> deadlines = new HashMap<>();
    }

    private final Map<Long, Waiting> waiting = new LinkedHashMap<>();
    private final Map<Long, Duel> duels = new HashMap<>(); // по id игрока
    private final SecureRandom random = new SecureRandom();
    private final PlayerRepository players;
    private final GameRoundRepository rounds;
    private final TransactionTemplate tx;

    public DuelService(PlayerRepository players, GameRoundRepository rounds, TransactionTemplate tx) {
        this.players = players;
        this.rounds = rounds;
        this.tx = tx;
    }

    public synchronized boolean isWaiting(long userId) { return waiting.containsKey(userId); }

    public synchronized List<Outbound> invite(long userId, String name, int bet, String botName) {
        String error = check(userId, bet);
        if (error != null) return reply(userId, error);
        String code;
        do code = String.format("%06d", random.nextInt(1_000_000));
        while (byCode(code) != null);
        waiting.put(userId, new Waiting(userId, name, bet, code));
        return reply(userId, "Дуэль на " + bet + ". Отправьте ссылку сопернику:\nhttps://t.me/" + botName
                + "?start=duel_" + code + "\nОтменить: /cancel");
    }

    public synchronized List<Outbound> accept(long userId, String name, String code) {
        Waiting host = byCode(code);
        if (host == null || host.userId() == userId) return reply(userId, "Приглашение недоступно");
        String error = check(userId, host.bet());
        if (error != null) return reply(userId, error);
        return begin(host, userId, name);
    }

    public synchronized List<Outbound> find(long userId, String name, int bet) {
        String error = check(userId, bet);
        if (error != null) return reply(userId, error);
        for (Waiting other : waiting.values()) {
            if (other.code() == null && other.bet() == bet) return begin(other, userId, name);
        }
        waiting.put(userId, new Waiting(userId, name, bet, null));
        return reply(userId, "Ищу соперника на ставку " + bet + "... Отменить: /cancel");
    }

    public synchronized List<Outbound> cancel(long userId) {
        return reply(userId, waiting.remove(userId) != null ? "Отменено" : "Отменять нечего");
    }


    public synchronized List<Outbound> act(long userId, String data) {
        String[] p = data.split(":");
        Duel duel = duels.get(userId);
        if (duel == null || duel.id != Long.parseLong(p[2])) return null;
        Hand hand = duel.round.hand(userId);
        if (hand.isFinished() || hand.cards().size() != Integer.parseInt(p[3])) return null;
        if (p[1].equals("h")) duel.round.hit(userId);
        else duel.round.stand(userId);
        duel.deadlines.put(userId, Instant.now().plus(TURN_TIME));
        return update(duel);
    }

    public synchronized List<Outbound> expire() {
        List<Outbound> out = new ArrayList<>();
        for (Duel duel : new HashSet<>(duels.values())) {
            boolean changed = false;
            for (long id : duel.names.keySet()) {
                if (!duel.round.hand(id).isFinished() && Instant.now().isAfter(duel.deadlines.get(id))) {
                    duel.round.stand(id);
                    changed = true;
                }
            }
            if (changed) out.addAll(update(duel));
        }
        return out;
    }

    private String check(long userId, int bet) {
        if (duels.containsKey(userId)) return "Вы уже в дуэли";
        if (waiting.containsKey(userId)) return "Вы уже ждёте соперника: /cancel";
        if (bet <= 0 || bet % 2 != 0) return "Ставка должна быть чётной и положительной";
        if (players.findById(userId).orElseThrow().getChips() < bet) return "Не хватает фишек";
        return null;
    }

    private Waiting byCode(String code) {
        return waiting.values().stream().filter(w -> code.equals(w.code())).findFirst().orElse(null);
    }

    private List<Outbound> begin(Waiting first, long secondId, String secondName) {
        waiting.remove(first.userId());
        Duel duel = new Duel();
        duel.names.put(first.userId(), first.name());
        duel.names.put(secondId, secondName);
        // Списываем у обоих в одной транзакции: либо платят оба, либо никто
        boolean paid = tx.execute(status -> {
            for (long id : duel.names.keySet()) {
                if (players.debit(id, first.bet()) == 0) {
                    status.setRollbackOnly();
                    return false;
                }
                duel.roundIds.put(id, rounds.save(new GameRound(id, first.bet())).getId());
            }
            return true;
        });
        if (!paid) {
            List<Outbound> out = reply(first.userId(), "Дуэль отменена: у одного из игроков не хватает фишек");
            out.addAll(reply(secondId, "Дуэль отменена: у одного из игроков не хватает фишек"));
            return out;
        }
        duel.id = duel.roundIds.get(first.userId());
        duel.round = new DuelRound(first.userId(), secondId, first.bet(), new Shoe(6));
        duel.names.keySet().forEach(id -> {
            duels.put(id, duel);
            duel.deadlines.put(id, Instant.now().plus(TURN_TIME));
        });
        return update(duel);
    }

    private List<Outbound> update(Duel duel) {
        boolean over = duel.round.isOver();
        Map<Long, String> totals = over ? settle(duel) : Map.of();
        List<Outbound> out = new ArrayList<>();
        for (long id : duel.names.keySet()) {
            long other = duel.names.keySet().stream().filter(x -> x != id).findFirst().orElseThrow();
            Hand mine = duel.round.hand(id);
            Hand theirs = duel.round.hand(other);
            String text = "Дуэль, ставка " + mine.bet() + "\nВы: " + mine.cards() + " = " + mine.value()
                    + "\n" + duel.names.get(other) + ": "
                    + (over ? theirs.cards() + " = " + theirs.value()
                            : theirs.isFinished() ? "закончил ход" : "думает")
                    + (over ? "\n" + totals.get(id) : "");
            List<View.Button> buttons = new ArrayList<>();
            if (!mine.isFinished()) {
                String suffix = ":" + duel.id + ":" + mine.cards().size();
                buttons.add(new View.Button("Взять", "D:h" + suffix));
                buttons.add(new View.Button("Стоп", "D:s" + suffix));
            }
            out.add(new Outbound(id, new View(text, buttons), "duel:" + duel.id));
        }
        if (over) duel.names.keySet().forEach(duels::remove);
        return out;
    }

    private Map<Long, String> settle(Duel duel) {
        Map<Long, String> totals = new HashMap<>();
        tx.executeWithoutResult(s -> duel.round.results().forEach(r -> {
            players.credit(r.playerId(), r.payout());
            rounds.findById(duel.roundIds.get(r.playerId())).orElseThrow()
                    .close(GameRound.Status.FINISHED, r.payout());
            String outcome = switch (r.outcome()) {
                case WIN, BLACKJACK -> "Победа!";
                case PUSH -> "Ничья";
                case LOSE, SURRENDER -> "Проигрыш";
            };
            totals.put(r.playerId(), outcome + " Фишки: "
                    + players.findById(r.playerId()).orElseThrow().getChips());
        }));
        return totals;
    }

    private List<Outbound> reply(long userId, String text) {
        return new ArrayList<>(List.of(new Outbound(userId, View.of(text), null)));
    }
}
