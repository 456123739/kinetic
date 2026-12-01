package com.kinetic.model.resource.client;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;

/** One low-frequency JVM memory sample for correlating client initialization stages. */
record RuntimeMemorySnapshot(long heapUsedMb, long heapCommittedMb, long heapMaxMb,
                              long directBufferUsedMb, long mappedBufferUsedMb,
                              long gcCollections, long gcTimeMs) {
    private static final long UNKNOWN = -1L;

    static RuntimeMemorySnapshot capture() {
        var runtime = Runtime.getRuntime();
        long direct = 0;
        long mapped = 0;
        List<BufferPoolMXBean> pools = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);
        for (var pool : pools) {
            long used = bytesToMb(pool.getMemoryUsed());
            if ("direct".equals(pool.getName())) {
                direct = Math.max(0L, used);
            } else if ("mapped".equals(pool.getName())) {
                mapped = Math.max(0L, used);
            }
        }
        long collections = 0;
        long gcTime = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc.getCollectionCount() >= 0) {
                collections += gc.getCollectionCount();
            }
            if (gc.getCollectionTime() >= 0) {
                gcTime += gc.getCollectionTime();
            }
        }
        return new RuntimeMemorySnapshot(
                bytesToMb(runtime.totalMemory() - runtime.freeMemory()),
                bytesToMb(runtime.totalMemory()),
                bytesToMb(runtime.maxMemory()),
                direct,
                mapped,
                collections,
                gcTime);
    }

    private static long bytesToMb(long bytes) {
        return bytes < 0 ? UNKNOWN : bytes / (1024L * 1024L);
    }
}
