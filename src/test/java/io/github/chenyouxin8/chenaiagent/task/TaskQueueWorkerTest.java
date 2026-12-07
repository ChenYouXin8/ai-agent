package io.github.chenyouxin8.chenaiagent.task;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskQueueWorkerTest {

    @Test
    void lockContentionRequeuesTaskWithOriginalPriority() {
        TaskQueueService queue = mock(TaskQueueService.class);
        RedisDistributedLockService lockService = mock(RedisDistributedLockService.class);
        TaskRuntimeService runtime = mock(TaskRuntimeService.class);
        TaskManager taskManager = mock(TaskManager.class);

        ChenTask task = new ChenTask("task-lock", "锁竞争");
        task.setStatus(TaskStatus.QUEUED);
        task.setPriority(TaskPriority.HIGH);

        when(queue.poll()).thenReturn("task-lock");
        when(taskManager.get("task-lock")).thenReturn(task);
        when(lockService.tryLock("task-lock", Duration.ofMinutes(15))).thenReturn(false);

        TaskQueueWorker worker = new TaskQueueWorker(queue, lockService, runtime, taskManager, 1);
        try {
            worker.poll();
        } finally {
            worker.shutdown();
        }

        verify(queue).enqueue("task-lock", TaskPriority.HIGH);
        verify(runtime, never()).runNow("task-lock");
        verify(queue, never()).deadLetter(any(), any());
        verify(lockService, never()).unlock("task-lock");
    }

    @Test
    void multipleQueuedTasksShouldRunConcurrently() throws Exception {
        TaskQueueService queue = mock(TaskQueueService.class);
        RedisDistributedLockService lockService = mock(RedisDistributedLockService.class);
        TaskRuntimeService runtime = mock(TaskRuntimeService.class);
        TaskManager taskManager = mock(TaskManager.class);

        int concurrency = 3;
        ChenTask taskA = queuedTask("task-a");
        ChenTask taskB = queuedTask("task-b");
        ChenTask taskC = queuedTask("task-c");

        when(queue.poll()).thenReturn("task-a", "task-b", "task-c", (String) null);
        when(taskManager.get(anyString())).thenAnswer(invocation -> switch (invocation.<String>getArgument(0)) {
            case "task-a" -> taskA;
            case "task-b" -> taskB;
            case "task-c" -> taskC;
            default -> throw new IllegalStateException("unexpected task");
        });
        when(lockService.tryLock(anyString(), any(Duration.class))).thenReturn(true);

        CountDownLatch started = new CountDownLatch(concurrency);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runCount = new AtomicInteger();
        doAnswer(invocation -> {
            runCount.incrementAndGet();
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(runtime).runNow(anyString());

        TaskQueueWorker worker = new TaskQueueWorker(queue, lockService, runtime, taskManager, concurrency);
        try {
            worker.poll();
            assertTrue(started.await(5, TimeUnit.SECONDS), "多个任务应同时在 worker 线程池中执行");
            assertEquals(concurrency, runCount.get());
        } finally {
            release.countDown();
            worker.shutdown();
        }

        verify(runtime, times(concurrency)).runNow(anyString());
    }

    @Test
    void duplicateQueueEntryMustNotRunSameTaskConcurrently() throws Exception {
        TaskQueueService queue = mock(TaskQueueService.class);
        RedisDistributedLockService lockService = mock(RedisDistributedLockService.class);
        TaskRuntimeService runtime = mock(TaskRuntimeService.class);
        TaskManager taskManager = mock(TaskManager.class);

        ChenTask task = queuedTask("task-dup");
        when(queue.poll()).thenReturn("task-dup", "task-dup", (String) null);
        when(taskManager.get("task-dup")).thenReturn(task);
        when(lockService.tryLock(anyString(), any(Duration.class))).thenReturn(true);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runCount = new AtomicInteger();
        doAnswer(invocation -> {
            runCount.incrementAndGet();
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(runtime).runNow("task-dup");

        TaskQueueWorker worker = new TaskQueueWorker(queue, lockService, runtime, taskManager, 2);
        try {
            worker.poll();
            assertTrue(started.await(5, TimeUnit.SECONDS), "首个任务应已开始执行");
            assertEquals(1, runCount.get(), "同一任务在运行中不能被重复拉起");
        } finally {
            release.countDown();
            worker.shutdown();
        }

        verify(runtime, times(1)).runNow("task-dup");
    }

    @Test
    void finishedTaskShouldNotBeExecutedAgain() {
        TaskQueueService queue = mock(TaskQueueService.class);
        RedisDistributedLockService lockService = mock(RedisDistributedLockService.class);
        TaskRuntimeService runtime = mock(TaskRuntimeService.class);
        TaskManager taskManager = mock(TaskManager.class);

        ChenTask task = queuedTask("task-done");
        task.setStatus(TaskStatus.COMPLETED);
        when(queue.poll()).thenReturn("task-done", (String) null);
        when(taskManager.get("task-done")).thenReturn(task);

        TaskQueueWorker worker = new TaskQueueWorker(queue, lockService, runtime, taskManager, 2);
        try {
            worker.poll();
        } finally {
            worker.shutdown();
        }

        verify(runtime, never()).runNow(anyString());
        verify(lockService, never()).tryLock(anyString(), any(Duration.class));
    }

    @Test
    void shutdownShouldWaitForRunningTask() throws Exception {
        TaskQueueService queue = mock(TaskQueueService.class);
        RedisDistributedLockService lockService = mock(RedisDistributedLockService.class);
        TaskRuntimeService runtime = mock(TaskRuntimeService.class);
        TaskManager taskManager = mock(TaskManager.class);

        ChenTask task = queuedTask("task-slow");
        when(queue.poll()).thenReturn("task-slow", (String) null);
        when(taskManager.get("task-slow")).thenReturn(task);
        when(lockService.tryLock(anyString(), any(Duration.class))).thenReturn(true);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(runtime).runNow("task-slow");

        TaskQueueWorker worker = new TaskQueueWorker(queue, lockService, runtime, taskManager, 1);
        Thread shutdownThread = new Thread(worker::shutdown);
        try {
            worker.poll();
            assertTrue(started.await(5, TimeUnit.SECONDS), "任务应已开始执行");

            shutdownThread.start();
            shutdownThread.join(300);
            assertTrue(shutdownThread.isAlive(), "shutdown 应等待运行中的任务结束");
        } finally {
            release.countDown();
        }

        shutdownThread.join(5000);
        assertFalse(shutdownThread.isAlive(), "任务结束后 shutdown 应正常返回");
    }

    private ChenTask queuedTask(String taskId) {
        ChenTask task = new ChenTask(taskId, "并发任务");
        task.setStatus(TaskStatus.QUEUED);
        return task;
    }
}
