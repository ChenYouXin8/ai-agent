package io.github.chenyouxin8.chenaiagent.task;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Service
@Slf4j
public class TaskQueueWorker {

    private static final Duration LOCK_TTL = Duration.ofMinutes(15);
    private static final long SHUTDOWN_AWAIT_SECONDS = 30L;

    private final TaskQueueService queue;
    private final RedisDistributedLockService lockService;
    private final TaskRuntimeService runtime;
    private final TaskManager taskManager;

    // 拉取与执行解耦：调度线程只负责取任务并提交，任务在独立线程池中执行，单实例可并行处理多个任务
    private final ExecutorService executor;
    // 已提交但尚未结束的任务，防止队列中的重复条目把同一任务并发拉起
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    // 可用执行槽位，与线程池大小一致：限制一次性搬入线程池的任务数，保持队列优先级语义
    private final Semaphore slots;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public TaskQueueWorker(
            TaskQueueService queue,
            RedisDistributedLockService lockService,
            TaskRuntimeService runtime,
            TaskManager taskManager,
            @Value("${chenmanus.queue.worker-threads:4}") int workerThreads
    ) {
        this.queue = queue;
        this.lockService = lockService;
        this.runtime = runtime;
        this.taskManager = taskManager;
        int threads = Math.max(1, workerThreads);
        this.slots = new Semaphore(threads);
        AtomicInteger threadSequence = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "chenmanus-task-worker-" + threadSequence.incrementAndGet());
            // 守护线程：JVM 退出时不额外阻塞；正常停机由 shutdown() 等待任务完成
            thread.setDaemon(true);
            return thread;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverUnfinishedTasks() {
        taskManager.list().stream()
                .filter(task -> task.getStatus() == TaskStatus.QUEUED
                        || task.getStatus() == TaskStatus.PLANNING
                        || task.getStatus() == TaskStatus.RUNNING
                        || task.getStatus() == TaskStatus.REVIEWING)
                .forEach(task -> queue.enqueue(task.getTaskId(), task.getPriority()));
    }

    @Scheduled(fixedDelayString = "${chenmanus.queue.poll-ms:250}")
    public void poll() {
        // 每轮最多提交「空闲槽位数」个任务，提交后立即返回，执行在独立线程池中进行
        while (!closed.get() && slots.tryAcquire()) {
            String taskId = queue.poll();
            if (taskId == null) {
                slots.release();
                return;
            }
            if (!inFlight.add(taskId)) {
                // 同一任务已在执行（队列中存在重复条目），跳过重复拉起
                slots.release();
                continue;
            }
            if (!dispatch(taskId)) {
                inFlight.remove(taskId);
                slots.release();
                // 本轮未成功提交（锁竞争/任务已结束等），留待下一轮轮询，避免空转
                return;
            }
        }
    }

    // 调度线程内的轻量前置检查（状态机、分布式锁）；耗时执行交给线程池
    private boolean dispatch(String taskId) {
        ChenTask task;
        try {
            task = taskManager.get(taskId);
        } catch (RuntimeException e) {
            log.warn("Ignoring stale ChenManus queue item {}", taskId);
            return false;
        }
        if (!isRunnable(task.getStatus())) {
            return false;
        }

        if (!lockService.tryLock(taskId, LOCK_TTL)) {
            // queue.poll() 已经取走元素；抢锁失败时必须放回，否则锁竞争/Redis 短暂异常会让任务失去后续执行机会
            queue.enqueue(taskId, task.getPriority());
            return false;
        }
        try {
            executor.execute(() -> executeLocked(taskId));
            return true;
        } catch (RejectedExecutionException e) {
            // 停机过程中线程池已拒绝新任务：放回队列并释放锁，保证任务不丢失
            lockService.unlock(taskId);
            queue.enqueue(taskId, task.getPriority());
            return false;
        }
    }

    private void executeLocked(String taskId) {
        try {
            runtime.runNow(taskId);
            ChenTask finished = taskManager.get(taskId);
            if (finished.getStatus() == TaskStatus.FAILED) {
                queue.deadLetter(taskId, finished.getError());
                taskManager.publish(new TaskEvent(taskId, TaskEventType.TASK_DEAD_LETTERED, null,
                        "任务已进入死信队列，可由管理员重放"));
            }
        } catch (RuntimeException e) {
            log.error("ChenManus task worker failed for {}", taskId, e);
            queue.deadLetter(taskId, e.getMessage());
            taskManager.publish(new TaskEvent(taskId, TaskEventType.TASK_DEAD_LETTERED, null,
                    "Worker 异常，任务已进入死信队列"));
        } finally {
            lockService.unlock(taskId);
            inFlight.remove(taskId);
            slots.release();
        }
    }

    private boolean isRunnable(TaskStatus status) {
        return status == TaskStatus.QUEUED
                || status == TaskStatus.PLANNING
                || status == TaskStatus.RUNNING
                || status == TaskStatus.REVIEWING;
    }

    // 优雅退出：停止拉取，等待已提交任务执行完成；超时后强制中断
    @PreDestroy
    public void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_AWAIT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("ChenManus 任务线程池在 {}s 内未退出，强制中断剩余任务", SHUTDOWN_AWAIT_SECONDS);
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
