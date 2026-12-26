package com.blackjack.bot;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

class ChatQueue implements AutoCloseable {
    interface Task {
        void run() throws Exception;
    }

    private static final System.Logger log = System.getLogger(ChatQueue.class.getName());

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentHashMap<Long, CompletableFuture<Void>> tails = new ConcurrentHashMap<>();

    void submit(long chatId, Task task) {
        CompletableFuture<Void> next = tails.compute(chatId, (id, tail) ->
                (tail == null ? CompletableFuture.<Void>completedFuture(null) : tail)
                        .thenRunAsync(() -> execute(task), executor));
        next.whenComplete((r, e) -> tails.remove(chatId, next));
    }

    void now(Task task) {
        executor.execute(() -> execute(task));
    }

    private void execute(Task task) {
        try {
            task.run();
        } catch (Exception e) {
            // ошибка не должна обрывать цепочку следующих сообщений
            log.log(System.Logger.Level.WARNING, "Не удалось отправить: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        tails.values().forEach(CompletableFuture::join); // дослать то, что в очереди
        executor.close();
    }
}
