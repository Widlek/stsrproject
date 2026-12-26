package com.blackjack.bot;

import com.blackjack.game.DailyBonusService;
import com.blackjack.game.DuelService;
import com.blackjack.game.LeaderboardService;
import com.blackjack.game.Outbound;
import com.blackjack.game.RoomService;
import com.blackjack.game.SoloService;
import com.blackjack.game.View;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.GetMe;
import java.util.concurrent.ConcurrentHashMap;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.KeyboardRow;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer;
import org.telegram.telegrambots.longpolling.starter.SpringLongPollingBot;
import org.telegram.telegrambots.longpolling.util.LongPollingSingleThreadUpdateConsumer;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

@Component
public class BlackjackBot implements SpringLongPollingBot, LongPollingSingleThreadUpdateConsumer {
    private static final Logger log = LoggerFactory.getLogger(BlackjackBot.class);

    private final String token;
    private final TelegramClient client;
    private final SoloService solo;

    private final RoomService rooms;
    private final DuelService duels;
    private final LeaderboardService leaderboard;
    private final DailyBonusService bonus;
    private record Posted(String tableKey, int messageId) {}
    private final Map<Long, Posted> tables = new ConcurrentHashMap<>();
    private enum Menu { MAIN, ROOM, WAITING }
    private final Map<Long, Menu> menus = new ConcurrentHashMap<>();
    private final ChatQueue queue = new ChatQueue();
    private String botName;
    /** Тексты кнопок меню и соответствующие им команды. */
    private static final Map<String, String> BUTTONS = Map.of(
            "Играть", "/games", "Профиль", "/profile", "Ставка", "/bets",
            "Готов", "/ready", "Выйти", "/leave", "Отмена", "/cancel");

    public BlackjackBot(@Value("${telegram.token}") String token, SoloService solo, RoomService rooms, DuelService duels,
                        LeaderboardService leaderboard, DailyBonusService bonus) {
        this.bonus = bonus;
        this.leaderboard = leaderboard;
        this.duels = duels;
        this.rooms = rooms;
        this.token = token;
        this.client = new OkHttpTelegramClient(token);
        this.solo = solo;
    }

    @Override
    public String getBotToken() { return token; }

    @Override
    public LongPollingUpdateConsumer getUpdatesConsumer() { return this; }

    @Override
    public synchronized void consume(Update update) {
        try {
            if (update.hasCallbackQuery()) onButton(update.getCallbackQuery());
            else if (update.hasMessage() && update.getMessage().hasText() && update.getMessage().isUserMessage())
                onCommand(update.getMessage().getChatId(), update.getMessage().getFrom().getFirstName(),
                        update.getMessage().getText().trim());
        } catch (Exception e) {
            log.error("Ошибка обработки апдейта", e);
        }
    }

    // В личном чате chatId совпадает с id пользователя
    private void onCommand(long userId, String name, String text) throws TelegramApiException {
        String[] parts = text.split("\\s+");
        parts[0] = BUTTONS.getOrDefault(parts[0], parts[0]);
        if (parts[0].equals("/start")) menus.remove(userId); // показать меню заново
        solo.start(userId); // регистрирует нового игрока
        leaderboard.remember(userId, name);
        leaderboard.refresh(userId);
        if (parts[0].equals("/top")) {
            String top = leaderboard.top(userId);
            queue.submit(userId, () -> client.execute(SendMessage.builder().chatId(userId).text(top).build()));
            afterChange(userId);
            return;
        }
        String arg = parts.length > 1 ? parts[1] : "";
        int bet = arg.matches("\\d{1,6}") ? Integer.parseInt(arg) : 0;
        List<Outbound> room = switch (parts[0]) {
            case "/start" -> arg.startsWith("room_") ? rooms.join(userId, name, arg.substring(5))
                    : arg.startsWith("duel_") ? duels.accept(userId, name, arg.substring(5)) : null;
            case "/duel" -> duels.invite(userId, name, bet, botName());
            case "/find" -> duels.find(userId, name, bet);
            case "/cancel" -> duels.cancel(userId);
            case "/room" -> rooms.create(userId, name, botName());
            case "/bet" -> rooms.bet(userId, bet);
            case "/ready" -> rooms.ready(userId);
            case "/leave" -> rooms.leave(userId);
            default -> null;
        };
        if (room != null) {
            deliver(room);
            afterChange(userId);
            return;
        }
        View view = switch (parts[0]) {
            case "/start" -> new View(solo.start(userId).text() + "\nНажмите «Играть»", List.of());
            case "/profile" -> new View(solo.start(userId).text(),
                    List.of(new View.Button("Топ игроков", "M:/top")));
            case "/games" -> menu("games");
            case "/bets" -> menu("bet");
            case "/play" -> {
                yield parts.length == 2 && parts[1].matches("\\d{1,6}")
                        ? solo.play(userId, Integer.parseInt(parts[1]))
                        : new View("Пример: /play 100", java.util.List.of());
            }
            default -> new View("Пользуйтесь кнопками меню ниже", List.of());
        };
        queue.submit(userId, () -> client.execute(SendMessage.builder().chatId(userId).text(view.text())
                .replyMarkup(keyboard(view)).build()));
        afterChange(userId);
    }

    private void onButton(CallbackQuery query) throws TelegramApiException {
        long userId = query.getFrom().getId();
        if (query.getData().startsWith("M:")) {
            onMenu(query, userId, query.getData().substring(2));
            return;
        }
        if (query.getData().startsWith("R:") || query.getData().startsWith("D:")) {
            List<Outbound> out = query.getData().startsWith("R:")
                    ? rooms.act(userId, query.getData()) : duels.act(userId, query.getData());
            answer(query, out == null);
            if (out != null) deliver(out);
            return;
        }
        View view = solo.act(userId, query.getData());
        answer(query, view == null);
        if (view == null) return;
        // Если текст не изменился (не хватило фишек), Telegram вернёт ошибку, она уйдёт в лог
        leaderboard.refresh(userId);
        int messageId = query.getMessage().getMessageId();
        queue.submit(userId, () -> client.execute(EditMessageText.builder().chatId(userId).messageId(messageId)
                .text(view.text()).replyMarkup(keyboard(view)).build()));
    }

    private void onMenu(CallbackQuery query, long userId, String item) throws TelegramApiException {
        answer(query, false);
        boolean command = item.startsWith("/");
        View view = command ? new View("Выбрано", List.of()) : menu(item);
        int messageId = query.getMessage().getMessageId();
        // Подменю открывается в том же сообщении; после выбора действия кнопки убираются
        queue.submit(userId, () -> client.execute(EditMessageText.builder().chatId(userId).messageId(messageId)
                .text(view.text()).replyMarkup(keyboard(view)).build()));
        if (command) onCommand(userId, query.getFrom().getFirstName(), item);
    }

    private View menu(String name) {
        return switch (name) {
            case "games" -> new View("Во что играем?", List.of(new View.Button("Соло", "M:solo"),
                    new View.Button("Дуэль", "M:duel"), new View.Button("Комната", "M:/room")));
            case "duel" -> new View("Дуэль 1 на 1", List.of(new View.Button("Пригласить друга", "M:invite"),
                    new View.Button("Найти соперника", "M:find")));
            case "solo" -> bets("/play");
            case "invite" -> bets("/duel");
            case "find" -> bets("/find");
            default -> bets("/bet");
        };
    }

    private View bets(String command) {
        return new View("Выберите ставку", java.util.stream.Stream.of(10, 50, 100, 500)
                .map(n -> new View.Button(String.valueOf(n), "M:" + command + " " + n)).toList());
    }

    @Scheduled(fixedDelay = 1000)
    public synchronized void tick() {
        deliver(rooms.expire());
        deliver(duels.expire());
    }

    /** Только ставит сообщения в очереди чатов, сети не ждёт. */
    private void deliver(List<Outbound> messages) {
        for (Outbound m : messages) {
            queue.submit(m.userId(), () -> send(m));
            afterChange(m.userId());
        }
    }


    private void send(Outbound m) throws TelegramApiException {
        Posted posted = tables.get(m.userId());
        if (m.tableKey() != null && posted != null && posted.tableKey().equals(m.tableKey())) {
            client.execute(EditMessageText.builder().chatId(m.userId()).messageId(posted.messageId())
                    .text(m.view().text()).replyMarkup(keyboard(m.view())).build());
        } else {
            var sent = client.execute(SendMessage.builder().chatId(m.userId()).text(m.view().text())
                    .replyMarkup(keyboard(m.view())).build());
            if (m.tableKey() != null) tables.put(m.userId(), new Posted(m.tableKey(), sent.getMessageId()));
        }
    }

    private void answer(CallbackQuery query, boolean stale) {
        queue.now(() -> client.execute(AnswerCallbackQuery.builder().callbackQueryId(query.getId())
                .text(stale ? "Кнопка устарела" : null).build()));
    }

    private String botName() throws TelegramApiException {
        if (botName == null) botName = client.execute(new GetMe()).getUserName();
        return botName;
    }

    @PreDestroy
    void shutdown() { queue.close(); }

    @Scheduled(fixedDelay = 60_000)
    public synchronized void dailyBonus() {
        deliver(bonus.grant());
    }

    private void afterChange(long userId) {
        leaderboard.refresh(userId);
        syncMenu(userId);
    }

    /** Отправляет нижнее меню, только когда состояние игрока изменилось. */
    private void syncMenu(long userId) {
        Menu menu = rooms.contains(userId) ? Menu.ROOM : duels.isWaiting(userId) ? Menu.WAITING : Menu.MAIN;
        if (menus.get(userId) == menu) return;
        List<KeyboardRow> rows = switch (menu) {
            case MAIN -> List.of(row("Играть", "Профиль"));
            case ROOM -> List.of(row("Ставка", "Готов", "Выйти"));
            case WAITING -> List.of(row("Отмена"));
        };
        menus.put(userId, menu);
        queue.submit(userId, () -> {
            try {
                client.execute(SendMessage.builder().chatId(userId).text("Меню")
                        .replyMarkup(ReplyKeyboardMarkup.builder().keyboard(rows).resizeKeyboard(true).build())
                        .build());
            } catch (TelegramApiException e) {
                menus.remove(userId, menu); // отправим при следующем изменении
                throw e;
            }
        });
    }

    private KeyboardRow row(String... labels) {
        KeyboardRow row = new KeyboardRow();
        for (String label : labels) row.add(label);
        return row;
    }

    private InlineKeyboardMarkup keyboard(View view) {
        if (view.buttons().isEmpty()) return null;
        List<InlineKeyboardRow> rows = new java.util.ArrayList<>();
        for (int i = 0; i < view.buttons().size(); i++) {
            if (i % 3 == 0) rows.add(new InlineKeyboardRow());
            View.Button b = view.buttons().get(i);
            rows.getLast().add(InlineKeyboardButton.builder().text(b.label()).callbackData(b.data()).build());
        }
        return InlineKeyboardMarkup.builder().keyboard(rows).build();
    }
}
