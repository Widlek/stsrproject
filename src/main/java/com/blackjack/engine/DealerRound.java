package com.blackjack.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Раунд против дилера: 1 игрок (соло) или несколько (комната). Игроки ходят по очереди.
 * Движок не знает о балансе: перед doubleDown и split вызывающий код списывает ещё одну ставку.
 */
public class DealerRound implements java.io.Serializable {
    private final CardSource source;
    private final Map<Long, List<Hand>> hands = new LinkedHashMap<>();
    private final Hand dealer = new Hand(0, false);
    private Long currentPlayer;
    private int currentHand;
    private int turn;

    /** @param bets ставки в порядке очереди ходов */
    public DealerRound(Map<Long, Integer> bets, CardSource source) {
        if (bets.isEmpty()) throw new IllegalArgumentException("Нет игроков");
        bets.values().forEach(Bets::check);
        this.source = source;
        bets.forEach((id, bet) -> hands.put(id, new ArrayList<>(List.of(new Hand(bet, false)))));
        for (int i = 0; i < 2; i++) {
            hands.values().forEach(h -> h.getFirst().add(source.draw()));
            dealer.add(source.draw());
        }
        // Дилер с блекджеком вскрывается сразу: дополнительные ставки не принимаются
        if (dealer.isBlackjack()) hands.values().forEach(h -> h.getFirst().finish());
        advance();
    }

    public void hit(long playerId, int turnId) {
        Hand hand = activeHand(playerId, turnId);
        hand.add(source.draw());
        next();
    }

    public void stand(long playerId, int turnId) {
        activeHand(playerId, turnId).finish();
        next();
    }

    public void doubleDown(long playerId, int turnId) {
        Hand hand = activeHand(playerId, turnId);
        if (hand.cards().size() != 2) throw new IllegalStateException("Удвоить можно только на двух картах");
        hand.doubleBet();
        hand.add(source.draw());
        hand.finish();
        next();
    }

    /** Один сплит за раунд, карты одного достоинства (K и Q не делятся). */
    public void split(long playerId, int turnId) {
        Hand first = activeHand(playerId, turnId);
        if (!canSplit()) throw new IllegalStateException("Сплит недоступен");
        Card moved = first.removeSecond();
        Hand left = new Hand(first.bet(), true);
        Hand right = new Hand(first.bet(), true);
        left.add(first.cards().getFirst());
        right.add(moved);
        left.add(source.draw());
        right.add(source.draw());
        if (moved.rank() == Rank.ACE) {
            left.finish();
            right.finish();
        }
        hands.put(playerId, new ArrayList<>(List.of(left, right)));
        next();
    }

    /** Сдача: только первые две карты без сплита, возвращается половина ставки. */
    public void surrender(long playerId, int turnId) {
        Hand hand = activeHand(playerId, turnId);
        if (!canSurrender()) throw new IllegalStateException("Сдаться уже нельзя");
        hand.surrender();
        next();
    }

    public boolean canSurrender() {
        if (isOver()) return false;
        List<Hand> own = hands.get(currentPlayer);
        return own.size() == 1 && own.getFirst().cards().size() == 2;
    }

    public boolean canSplit() {
        if (isOver()) return false;
        List<Hand> own = hands.get(currentPlayer);
        List<Card> cards = own.getFirst().cards();
        return own.size() == 1 && cards.size() == 2 && cards.get(0).rank() == cards.get(1).rank();
    }

    private Hand activeHand(long playerId, int turnId) {
        if (isOver() || playerId != currentPlayer) throw new IllegalStateException("Сейчас не ваш ход");
        if (turnId != turn) throw new IllegalStateException("Кнопка устарела");
        return hands.get(playerId).get(currentHand);
    }

    private void next() {
        turn++;
        advance();
    }

    private void advance() {
        for (var entry : hands.entrySet()) {
            for (int i = 0; i < entry.getValue().size(); i++) {
                if (!entry.getValue().get(i).isFinished()) {
                    currentPlayer = entry.getKey();
                    currentHand = i;
                    return;
                }
            }
        }
        currentPlayer = null;
        playDealer();
    }

    private void playDealer() {
        boolean someoneNeedsDealer = hands.values().stream().flatMap(List::stream)
                .anyMatch(h -> !h.isBust() && !h.isBlackjack() && !h.isSurrendered());
        // S17: дилер стоит на любых 17, включая мягкие
        while (someoneNeedsDealer && dealer.value() < 17) dealer.add(source.draw());
        dealer.finish();
    }

    public boolean isOver() { return currentPlayer == null; }
    public Long currentPlayer() { return currentPlayer; }
    public int currentHandIndex() { return currentHand; }
    public int turn() { return turn; }
    public List<Hand> handsOf(long playerId) { return List.copyOf(hands.get(playerId)); }

    /** Пока раунд идёт, видна только первая карта дилера. */
    public List<Card> dealerCards() {
        return isOver() ? dealer.cards() : dealer.cards().subList(0, 1);
    }

    public List<Result> results() {
        if (!isOver()) throw new IllegalStateException("Раунд не окончен");
        List<Result> results = new ArrayList<>();
        hands.forEach((id, own) -> {
            for (int i = 0; i < own.size(); i++) {
                Hand h = own.get(i);
                Outcome o = judge(h);
                int payout = switch (o) {
                    case BLACKJACK -> h.bet() + h.bet() * 3 / 2;
                    case WIN -> h.bet() * 2;
                    case PUSH -> h.bet();
                    case LOSE -> 0;
                    case SURRENDER -> h.bet() / 2;
                };
                results.add(new Result(id, i, o, payout));
            }
        });
        return results;
    }

    private Outcome judge(Hand h) {
        if (h.isSurrendered()) return Outcome.SURRENDER;
        if (h.isBust()) return Outcome.LOSE;
        if (h.isBlackjack()) return dealer.isBlackjack() ? Outcome.PUSH : Outcome.BLACKJACK;
        if (dealer.isBlackjack()) return Outcome.LOSE;
        if (dealer.isBust() || h.value() > dealer.value()) return Outcome.WIN;
        return h.value() == dealer.value() ? Outcome.PUSH : Outcome.LOSE;
    }
}
