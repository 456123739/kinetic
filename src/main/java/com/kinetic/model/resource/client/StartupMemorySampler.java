package com.kinetic.model.resource.client;

import com.kinetic.Kinetic;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Optional one-second JVM memory sampling during builtin client resource initialization. */
final class StartupMemorySampler implements AutoCloseable {
    private static final String PROPERTY = "kinetic.debug.startupMemory";
    private static final long INTERVAL_SECONDS = 1L;

    private final ScheduledThreadPoolExecutor scheduler;

    private StartupMemorySampler(ScheduledThreadPoolExecutor scheduler) {
        this.scheduler = scheduler;
    }

    static StartupMemorySampler start() {
        if (!Boolean.getBoolean(PROPERTY)) {
            return new StartupMemorySampler(null);
        }
        ThreadFactory factory = runnable -> {
            var thread = new Thread(runnable, "Kinetic Startup Memory Sampler");
            thread.setDaemon(true);
            return thread;
        };
        var scheduler = new ScheduledThreadPoolExecutor(1, factory);
        scheduler.setRemoveOnCancelPolicy(true);
        var sequence = new AtomicLong();
        scheduler.scheduleAtFixedRate(() -> {
            try {
                log(sequence.incrementAndGet(), RuntimeMemorySnapshot.capture());
            } catch (RuntimeException failure) {
                Kinetic.LOGGER.debug("Startup memory sample failed", failure);
            }
        }, 0L, INTERVAL_SECONDS, TimeUnit.SECONDS);
        return new StartupMemorySampler(scheduler);
    }

    boolean isEnabled() {
        return scheduler != null;
    }

    boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return scheduler == null || scheduler.awaitTermination(timeout, unit);
    }

    private static void log(long sequence, RuntimeMemorySnapshot memory) {
        Kinetic.LOGGER.info(
                "Startup memory sample sequence={} heapUsedMb={} heapCommittedMb={} heapMaxMb={} "
                        + "directBufferUsedMb={} mappedBufferUsedMb={} gcCollections={} gcTimeMs={}",
                sequence, memory.heapUsedMb(), memory.heapCommittedMb(), memory.heapMaxMb(),
                memory.directBufferUsedMb(), memory.mappedBufferUsedMb(),
                memory.gcCollections(), memory.gcTimeMs());
    }

    @Override
    public void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
