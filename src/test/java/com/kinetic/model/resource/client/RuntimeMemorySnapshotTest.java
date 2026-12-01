package com.kinetic.model.resource.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeMemorySnapshotTest {
    @Test
    void capturesJvmHeapBuffersAndGcCountersWithoutNegativeValues() {
        var snapshot = RuntimeMemorySnapshot.capture();

        assertTrue(snapshot.heapUsedMb() >= 0);
        assertTrue(snapshot.heapCommittedMb() >= snapshot.heapUsedMb());
        assertTrue(snapshot.heapMaxMb() >= snapshot.heapCommittedMb());
        assertTrue(snapshot.directBufferUsedMb() >= 0);
        assertTrue(snapshot.mappedBufferUsedMb() >= 0);
        assertTrue(snapshot.gcCollections() >= 0);
        assertTrue(snapshot.gcTimeMs() >= 0);
    }
}
