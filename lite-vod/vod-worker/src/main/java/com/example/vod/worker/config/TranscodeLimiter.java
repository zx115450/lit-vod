package com.example.vod.worker.config;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 转码并行上限。与 {@code worker.concurrency} 对齐，防止同机被长视频打满。
 * 停机时拒绝新任务，由消费者 nack 重回队列。
 */
@Component
public class TranscodeLimiter {

    private final Semaphore semaphore;
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public TranscodeLimiter(WorkerProperties props) {
        this.semaphore = new Semaphore(props.concurrency());
    }

    public boolean tryEnter(long timeoutMs) throws InterruptedException {
        if (shuttingDown.get()) {
            return false;
        }
        return semaphore.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS);
    }

    public void leave() {
        semaphore.release();
    }

    public boolean shuttingDown() {
        return shuttingDown.get();
    }

    @PreDestroy
    public void beginShutdown() {
        shuttingDown.set(true);
    }
}
