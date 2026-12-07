package io.github.chenyouxin8.chenaiagent.task;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskQueueServiceTest {

    @Test
    void localQueueShouldPollHigherPriorityFirstAndKeepFifoWithinPriority() {
        StringRedisTemplate redis = null;
        TaskQueueService queue = new TaskQueueService(redis, false, "test:queue");

        queue.enqueue("low", TaskPriority.LOW);
        queue.enqueue("normal-1", TaskPriority.NORMAL);
        queue.enqueue("critical", TaskPriority.CRITICAL);
        queue.enqueue("high", TaskPriority.HIGH);
        queue.enqueue("normal-2", TaskPriority.NORMAL);

        assertEquals("critical", queue.poll());
        assertEquals("high", queue.poll());
        assertEquals("normal-1", queue.poll());
        assertEquals("normal-2", queue.poll());
        assertEquals("low", queue.poll());
        assertNull(queue.poll());
    }

    @Test
    void localDeadLetterQueueShouldRetainTaskAndReason() {
        TaskQueueService queue = new TaskQueueService(null, false, "test:queue");

        queue.deadLetter("task-1", "模型连续失败");
        assertEquals(1, queue.deadLetters(10).size());
        assertEquals("task-1|模型连续失败", queue.deadLetters(10).get(0));
        assertEquals("task-1|模型连续失败", queue.pollDeadLetter());
        assertNull(queue.pollDeadLetter());
    }

    @Test
    void concurrentEnqueueAndPollShouldKeepEveryTaskExactlyOnce() throws Exception {
        TaskQueueService queue = new TaskQueueService(null, false, "test:queue");
        int producers = 8;
        int perProducer = 50;
        int consumers = 4;

        ExecutorService pool = Executors.newFixedThreadPool(producers + consumers);
        try {
            List<Future<?>> producersDone = new ArrayList<>();
            for (int producer = 0; producer < producers; producer++) {
                final int producerId = producer;
                producersDone.add(pool.submit(() -> {
                    for (int i = 0; i < perProducer; i++) {
                        queue.enqueue("task-" + producerId + "-" + i, TaskPriority.NORMAL);
                    }
                }));
            }
            for (Future<?> future : producersDone) {
                future.get(5, TimeUnit.SECONDS);
            }

            Set<String> polled = ConcurrentHashMap.newKeySet();
            List<Future<?>> consumersDone = new ArrayList<>();
            for (int consumer = 0; consumer < consumers; consumer++) {
                consumersDone.add(pool.submit(() -> {
                    String taskId;
                    while ((taskId = queue.poll()) != null) {
                        assertTrue(polled.add(taskId), "同一任务被重复出队：" + taskId);
                    }
                }));
            }
            for (Future<?> future : consumersDone) {
                future.get(5, TimeUnit.SECONDS);
            }

            assertEquals(producers * perProducer, polled.size());
        } finally {
            pool.shutdownNow();
        }
    }
}
