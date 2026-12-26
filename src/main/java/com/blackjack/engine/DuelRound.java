package com.blackjack.engine;

import java.util.List;
import java.util.Map;

/** 1 на 1 без дилера: игроки ходят независимо и не видят карт соперника до конца раунда. */
public class DuelRound {
    private final CardSource source;
    private final long firstId;
    private final long secondId;
    private final Map<Long, Hand> hands;

    public DuelRound(long firstId, long secondId, int bet, CardSource source) {
        if (firstId == secondId) throw new IllegalArgumentException("Нужны два разных игрока");
        Bets.check(bet);
        this.source = source;
        this.firstId = firstId;
        this.secondId = secondId;
        this.hands = Map.of(firstId, new Hand(bet, false), secondId, new Hand(bet, false));
        for (int i = 0; i < 2; i++) {
            hands.get(firstId).add(source.draw());
            hands.get(secondId).add(source.draw());
        }
    }

    public void hit(long playerId) { active(playerId).add(source.draw()); }
    public void stand(long playerId) { active(playerId).finish(); }

    private Hand active(long playerId) {
        Hand hand = hand(playerId);
        if (hand.isFinished()) throw new IllegalStateException("Вы уже закончили ход");
        return hand;
    }

    public Hand hand(long playerId) {
        Hand hand = hands.get(playerId);
        if (hand == null) throw new IllegalArgumentException("Вы не участвуете в этой игре");
        return hand;
    }

    public boolean isOver() { return hands.values().stream().allMatch(Hand::isFinished); }

    public List<Result> results() {
        if (!isOver()) throw new IllegalStateException("Раунд не окончен");
        int cmp = Integer.compare(score(hands.get(firstId)), score(hands.get(secondId)));
        return List.of(result(firstId, cmp), result(secondId, -cmp));
    }

    /** Перебор = 0, натуральный блекджек старше обычных 21. */
    private int score(Hand h) {
        if (h.isBust()) return 0;
        return h.isBlackjack() ? 22 : h.value();
    }

    private Result result(long id, int cmp) {
        int bet = hands.get(id).bet();
        if (cmp > 0) return new Result(id, 0, Outcome.WIN, bet * 2);
        if (cmp < 0) return new Result(id, 0, Outcome.LOSE, 0);
        return new Result(id, 0, Outcome.PUSH, bet);
    }
}
