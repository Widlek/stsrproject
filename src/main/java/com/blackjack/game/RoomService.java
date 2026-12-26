package com.blackjack.game;

import com.blackjack.db.*;
import com.blackjack.engine.*;
import java.io.*;
import java.security.SecureRandom;
import jakarta.annotation.PostConstruct;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Комнаты против дилера. Копия каждой комнаты хранится в Redis и восстанавливается после перезапуска. */
@Service
public class RoomService {
    private static final int MAX_PLAYERS = 5;
    private static final Duration TURN_TIME = Duration.ofSeconds(45);

    private static class Room implements Serializable {
        final String code;
        final Map<Long, String> members = new LinkedHashMap<>(); // первый в списке — владелец
        final Map<Long, Integer> bets = new HashMap<>();
        final Set<Long> ready = new HashSet<>();
        final Map<Long, Long> roundIds = new LinkedHashMap<>();  // участники текущего раунда
        DealerRound round;
        int number;
        Instant deadline;

        Room(String code) { this.code = code; }
        boolean playing() { return round != null && !round.isOver(); }
        String key() { return code + ":" + number; }
    }

    private final Map<String, Room> rooms = new HashMap<>();
    private final Map<Long, Room> byUser = new HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final PlayerRepository players;
    private final GameRoundRepository rounds;
    private final TransactionTemplate tx;
    private final StringRedisTemplate redis;
    private static final String KEY = "rooms";

    public RoomService(PlayerRepository players, GameRoundRepository rounds, TransactionTemplate tx,
                       StringRedisTemplate redis) {
        this.redis = redis;
        this.players = players;
        this.rounds = rounds;
        this.tx = tx;
    }

    @PostConstruct
    void restore() {
        try {
            for (var entry : redis.opsForHash().entries(KEY).entrySet()) {
                Object value = entry.getValue();
                var bytes = Base64.getDecoder().decode((String) value);
                try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
                    Room room = (Room) in.readObject();
                    // Копия могла отстать от БД: такой раунд отменяем, ставки вернутся
                    if (room.playing() && !matchesDatabase(room)) room.round = null;
                    room.deadline = Instant.now().plus(TURN_TIME);
                    rooms.put(room.code, room);
                    room.members.keySet().forEach(id -> byUser.put(id, room));
                } catch (InvalidClassException e) {
                    redis.opsForHash().delete(KEY, entry.getKey()); // копия от старой версии кода
                }
            }
        } catch (Exception e) {
            LoggerFactory.getLogger(RoomService.class).warn("Комнаты не восстановлены: {}", e.getMessage());
        }
    }

    private boolean matchesDatabase(Room room) {
        return room.roundIds.entrySet().stream().allMatch(entry -> {
            int stake = room.round.handsOf(entry.getKey()).stream().mapToInt(Hand::bet).sum();
            return rounds.findById(entry.getValue())
                    .map(r -> r.isActive() && r.getStake() == stake).orElse(false);
        });
    }

    private void save(Room room) {
        try {
            if (room.members.isEmpty()) {
                redis.opsForHash().delete(KEY, room.code);
                return;
            }
            var bytes = new ByteArrayOutputStream();
            try (var out = new ObjectOutputStream(bytes)) {
                out.writeObject(room);
            }
            redis.opsForHash().put(KEY, room.code, Base64.getEncoder().encodeToString(bytes.toByteArray()));
        } catch (Exception e) {
            LoggerFactory.getLogger(RoomService.class).warn("Комната не сохранена: {}", e.getMessage());
        }
    }

    /** Раунды, которые продолжаются после перезапуска: их ставки возвращать не нужно. */
    public synchronized Set<Long> activeRoundIds() {
        Set<Long> ids = new HashSet<>();
        rooms.values().stream().filter(Room::playing).forEach(r -> ids.addAll(r.roundIds.values()));
        return ids;
    }

    public synchronized boolean contains(long userId) { return byUser.containsKey(userId); }

    public synchronized List<Outbound> create(long userId, String name, String botName) {
        if (byUser.containsKey(userId)) return reply(userId, "Вы уже в комнате. Выйти: /leave");
        String code;
        do code = String.format("%06d", random.nextInt(1_000_000));
        while (rooms.containsKey(code));
        Room room = new Room(code);
        rooms.put(code, room);
        add(room, userId, name);
        save(room);
        return reply(userId, "Комната создана. Ссылка для друзей:\nhttps://t.me/" + botName + "?start=room_" + code
                + "\nВыберите «Ставка», затем «Готов».");
    }

    public synchronized List<Outbound> join(long userId, String name, String code) {
        Room room = rooms.get(code);
        if (room == null) return reply(userId, "Комната не найдена");
        if (byUser.containsKey(userId)) return reply(userId, "Вы уже в комнате. Выйти: /leave");
        if (room.members.size() >= MAX_PLAYERS) return reply(userId, "Комната заполнена");
        add(room, userId, name);
        return broadcast(room, name + " в комнате. Выберите «Ставка», затем «Готов».");
    }

    public synchronized List<Outbound> leave(long userId) {
        Room room = byUser.get(userId);
        if (room == null) return reply(userId, "Вы не в комнате");
        if (room.playing() && room.roundIds.containsKey(userId)) return reply(userId, "Дождитесь конца раунда");
        String name = room.members.remove(userId);
        room.bets.remove(userId);
        room.ready.remove(userId);
        byUser.remove(userId);
        if (room.members.isEmpty()) rooms.remove(room.code);
        List<Outbound> out = broadcast(room, name + " вышел из комнаты");
        out.addAll(reply(userId, "Вы вышли из комнаты"));
        if (!room.members.isEmpty() && !room.playing() && room.ready.containsAll(room.members.keySet()))
            out.addAll(startRound(room)); // ждали только вышедшего
        return out;
    }

    public synchronized List<Outbound> bet(long userId, int amount) {
        Room room = byUser.get(userId);
        if (room == null) return reply(userId, "Сначала /room или ссылка-приглашение");
        if (room.playing()) return reply(userId, "Раунд уже идёт, поставьте после него");
        if (amount <= 0 || amount % 2 != 0) return reply(userId, "Ставка должна быть чётной и положительной");
        room.bets.put(userId, amount);
        room.ready.remove(userId);
        return broadcast(room, room.members.get(userId) + " ставит " + amount);
    }

    /** Дилер раздаёт, когда готовы все в комнате. Ставка сохраняется на следующие раунды. */
    public synchronized List<Outbound> ready(long userId) {
        Room room = byUser.get(userId);
        if (room == null) return reply(userId, "Вы не в комнате");
        if (room.playing()) return reply(userId, "Раунд уже идёт");
        if (!room.bets.containsKey(userId)) return reply(userId, "Сначала выберите ставку");
        room.ready.add(userId);
        if (room.ready.containsAll(room.members.keySet())) return startRound(room);
        return broadcast(room, room.members.get(userId) + " готов (" + room.ready.size()
                + " из " + room.members.size() + ")");
    }

    private List<Outbound> startRound(Room room) {
        room.ready.clear();
        Map<Long, Integer> paid = new LinkedHashMap<>();
        room.roundIds.clear();
        tx.executeWithoutResult(s -> room.members.keySet().forEach(id -> {
            Integer bet = room.bets.get(id);
            if (bet == null || players.debit(id, bet) == 0) return;
            paid.put(id, bet);
            room.roundIds.put(id, rounds.save(new GameRound(id, bet)).getId());
        }));
        if (paid.isEmpty()) return broadcast(room, "Ни у кого не хватает фишек, уменьшите ставку");
        room.number++;
        room.round = new DealerRound(paid, new Shoe(6));
        return update(room);
    }

    /** data: R:действие:код:раунд:ход. null — кнопка устарела. */
    public synchronized List<Outbound> act(long userId, String data) {
        String[] p = data.split(":");
        Room room = byUser.get(userId);
        if (room == null || !room.playing() || !room.key().equals(p[2] + ":" + p[3])) return null;
        DealerRound round = room.round;
        int turn = Integer.parseInt(p[4]);
        if (turn != round.turn() || round.currentPlayer() != userId) return null;
        switch (p[1]) {
            case "h" -> round.hit(userId, turn);
            case "s" -> round.stand(userId, turn);
            case "u" -> {
                if (!round.canSurrender()) return null;
                round.surrender(userId, turn);
            }
            case "d", "p" -> {
                Hand hand = round.handsOf(userId).get(round.currentHandIndex());
                boolean split = p[1].equals("p");
                if (split ? !round.canSplit() : hand.cards().size() != 2) return null;
                int extra = hand.bet();
                long roundId = room.roundIds.get(userId);
                boolean paid = tx.execute(s -> {
                    if (players.debit(userId, extra) == 0) return false;
                    rounds.findById(roundId).orElseThrow().addStake(extra);
                    return true;
                });
                if (!paid) return reply(userId, "Не хватает фишек");
                if (split) round.split(userId, turn);
                else round.doubleDown(userId, turn);
            }
            default -> { return null; }
        }
        return update(room);
    }

    /** Авто-стоп для тех, кто не сходил вовремя. */
    public synchronized List<Outbound> expire() {
        List<Outbound> out = new ArrayList<>();
        for (Room room : rooms.values()) {
            if (room.playing() && Instant.now().isAfter(room.deadline)) {
                room.round.stand(room.round.currentPlayer(), room.round.turn());
                out.addAll(update(room));
            }
        }
        return out;
    }

    private List<Outbound> update(Room room) {
        DealerRound round = room.round;
        room.deadline = Instant.now().plus(TURN_TIME);
        Map<Long, String> totals = new HashMap<>();
        if (round.isOver()) settle(room, totals);
        StringBuilder table = new StringBuilder("Дилер: " + round.dealerCards());
        for (long id : room.roundIds.keySet()) {
            table.append("\n\n").append(room.members.get(id));
            List<Hand> hands = round.handsOf(id);
            for (int i = 0; i < hands.size(); i++) {
                Hand h = hands.get(i);
                boolean active = !round.isOver() && round.currentPlayer() == id && round.currentHandIndex() == i;
                table.append('\n').append(active ? "▶ " : "").append(h.cards()).append(" = ")
                        .append(h.value()).append(", ставка ").append(h.bet())
                        .append(h.isSurrendered() ? " (сдался)" : "");
            }
            if (round.isOver()) table.append('\n').append(totals.get(id));
        }
        if (round.isOver()) table.append("\n\nСледующий раунд: «Готов» (ставка сохранена) или сначала «Ставка»");

        List<Outbound> out = new ArrayList<>();
        for (long id : room.members.keySet()) {
            List<View.Button> buttons = new ArrayList<>();
            if (!round.isOver() && round.currentPlayer() == id) {
                String suffix = ":" + room.key() + ":" + round.turn();
                buttons.add(new View.Button("Взять", "R:h" + suffix));
                buttons.add(new View.Button("Стоп", "R:s" + suffix));
                if (round.handsOf(id).get(round.currentHandIndex()).cards().size() == 2)
                    buttons.add(new View.Button("Удвоить", "R:d" + suffix));
                if (round.canSurrender()) buttons.add(new View.Button("Сдаться", "R:u" + suffix));
                if (round.canSplit()) buttons.add(new View.Button("Сплит", "R:p" + suffix));
            }
            out.add(new Outbound(id, new View(table.toString(), buttons), room.key()));
        }
        save(room);
        return out;
    }

    private void settle(Room room, Map<Long, String> totals) {
        List<Result> results = room.round.results();
        tx.executeWithoutResult(s -> room.roundIds.forEach((id, roundId) -> {
            int payout = results.stream().filter(r -> r.playerId() == id).mapToInt(Result::payout).sum();
            players.credit(id, payout);
            rounds.findById(roundId).orElseThrow().close(GameRound.Status.FINISHED, payout);
            totals.put(id, "Выплата: " + payout + ", фишки: " + players.findById(id).orElseThrow().getChips());
        }));
    }

    private void add(Room room, long userId, String name) {
        room.members.put(userId, name);
        byUser.put(userId, room);
    }

    private List<Outbound> reply(long userId, String text) {
        return new ArrayList<>(List.of(new Outbound(userId, View.of(text), null)));
    }

    private List<Outbound> broadcast(Room room, String text) {
        save(room);
        List<Outbound> out = new ArrayList<>();
        room.members.keySet().forEach(id -> out.add(new Outbound(id, View.of(text), null)));
        return out;
    }
}
