package com.blackjack.bot;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ChatQueueTest {
    @Test
    void keepsOrderInChatAndDoesNotBlockOthers() throws Exception {
        List<String> sent = new CopyOnWriteArrayList<>();
        var otherChatDone = new CountDownLatch(1);
        try (var queue = new ChatQueue()) {
            queue.submit(1, () -> {
                assertTrue(otherChatDone.await(5, TimeUnit.SECONDS));
                sent.add("a1");
            });
            queue.submit(1, () -> sent.add("a2"));
            queue.submit(2, () -> {
                sent.add("b1");
                otherChatDone.countDown();
            });
        }
        assertEquals(List.of("b1", "a1", "a2"), sent);
    }
}
