package com.blackjack.game;

import com.blackjack.db.*;
import com.blackjack.engine.*;
import java.util.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;


@Service
public class SoloService implements ApplicationRunner {
    private static final int START_CHIPS = 1000;

    private record Session(DealerRound round, long roundId) {}

    private final Map<Long, Session> sessions = new HashMap<>();
    private final PlayerRepository players;
    private final GameRoundRepository rounds;
    private final TransactionTemplate tx;
    private final RoomService rooms;

    public SoloService(PlayerRepository players, GameRoundRepository rounds, TransactionTemplate tx,
                       RoomService rooms) {
        this.rooms = rooms;
        this.players = players;
        this.rounds = rounds;
        this.tx = tx;
    }

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(s -> rounds.findByStatus(GameRound.Status.ACTIVE).forEach(r -> {
            if (rooms.activeRoundIds().contains(r.getId())) return;

            r.close(GameRound.Status.REFUNDED, r.getStake());
            rounds.save(r);
            players.credit(r.getPlayerId(), r.getStake());
        }));
    }

    public synchronized View start(long userId) {
        int chips = tx.execute(s -> {
            Player p = players.findById(userId).orElseGet(() -> players.save(new Player(userId, START_CHIPS)));
            if (p.getChips() < 10 && !sessions.containsKey(userId)) p.setChips(START_CHIPS);
            return p.getChips();
        });
        return View.of("Фишки: " + chips + "");
    }

    public synchronized View play(long userId, int bet) {
        if (sessions.containsKey(userId)) return render(userId, sessions.get(userId));
        if (bet <= 0 || bet % 2 != 0) return View.of("Ставка должна быть чётной и положительной");
        Long roundId = tx.execute(s -> players.debit(userId, bet) == 0
                ? null : rounds.save(new GameRound(userId, bet)).getId());
        if (roundId == null) return View.of("Не хватает фишек. Проверьте баланс: /start");
        Session session = new Session(new DealerRound(Map.of(userId, bet), new Shoe(6)), roundId);
        sessions.put(userId, session);
        return finishIfOver(userId, session);
    }

    public synchronized View act(long userId, String data) {
        String[] p = data.split(":");
        Session session = sessions.get(userId);
        if (session == null || session.roundId() != Long.parseLong(p[1])) return null;
        DealerRound round = session.round();
        int turn = Integer.parseInt(p[2]);
        if (turn != round.turn()) return null;
        switch (p[0]) {
            case "h" -> round.hit(userId, turn);
            case "s" -> round.stand(userId, turn);
            case "u" -> {
                if (!round.canSurrender()) return null;
                round.surrender(userId, turn);
            }
            case "d", "p" -> {
                Hand hand = round.handsOf(userId).get(round.currentHandIndex());
                boolean split = p[0].equals("p");
                if (split ? !round.canSplit() : hand.cards().size() != 2) return null;
                int extra = hand.bet();
                boolean paid = tx.execute(s -> {
                    if (players.debit(userId, extra) == 0) return false;
                    rounds.findById(session.roundId()).orElseThrow().addStake(extra);
                    return true;
                });
                if (!paid) return render(userId, session);
                if (split) round.split(userId, turn);
                else round.doubleDown(userId, turn);
            }
            default -> { return null; }
        }
        return finishIfOver(userId, session);
    }

    private View finishIfOver(long userId, Session session) {
        DealerRound round = session.round();
        if (!round.isOver()) return render(userId, session);
        List<Result> results = round.results();
        int payout = results.stream().mapToInt(Result::payout).sum();
        int chips = tx.execute(s -> {
            players.credit(userId, payout);
            rounds.findById(session.roundId()).orElseThrow().close(GameRound.Status.FINISHED, payout);
            return players.findById(userId).orElseThrow().getChips();
        });
        sessions.remove(userId);
        StringBuilder text = new StringBuilder(table(userId, round));
        for (Result r : results) {
            text.append("\nРука ").append(r.handIndex() + 1).append(": ").append(switch (r.outcome()) {
                case BLACKJACK -> "блекджек!";
                case WIN -> "победа";
                case PUSH -> "ничья";
                case LOSE -> "проигрыш";
                case SURRENDER -> "сдача";
            });
        }
        text.append("\nВыплата: ").append(payout).append(", фишки: ").append(chips);
        return View.of(text.toString());
    }

    private View render(long userId, Session session) {
        DealerRound round = session.round();
        String suffix = ":" + session.roundId() + ":" + round.turn();
        List<View.Button> buttons = new ArrayList<>();
        buttons.add(new View.Button("Взять", "h" + suffix));
        buttons.add(new View.Button("Стоп", "s" + suffix));
        if (round.handsOf(userId).get(round.currentHandIndex()).cards().size() == 2)
            buttons.add(new View.Button("Удвоить", "d" + suffix));
        if (round.canSplit()) buttons.add(new View.Button("Сплит", "p" + suffix));
        if (round.canSurrender()) buttons.add(new View.Button("Сдаться", "u" + suffix));
        return new View(table(userId, round), buttons);
    }

    private String table(long userId, DealerRound round) {
        StringBuilder text = new StringBuilder("Дилер: ").append(round.dealerCards());
        List<Hand> hands = round.handsOf(userId);
        for (int i = 0; i < hands.size(); i++) {
            Hand h = hands.get(i);
            boolean active = !round.isOver() && i == round.currentHandIndex();
            text.append('\n').append(active ? "▶ " : "").append("Рука ").append(i + 1).append(": ")
                    .append(h.cards()).append(" = ").append(h.value()).append(", ставка ").append(h.bet());
        }
        return text.toString();
    }
}
