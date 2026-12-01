package com.kinetic.taczaddon.mesh;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class MeshEntryCleanupTest {
    @Test
    void continuesAfterFailureAndReturnsAggregatedError() {
        var released = new ArrayList<String>();
        var failure = MeshEntryCleanup.releaseAll(List.of("first", "bad", "last"), entry -> {
            released.add(entry);
            if (entry.equals("bad")) {
                throw new IllegalStateException("close failed");
            }
        });

        assertEquals(List.of("first", "bad", "last"), released);
        assertNotNull(failure);
        assertEquals(1, failure.getSuppressed().length);
    }

    @Test
    void successfulBatchReturnsNoFailure() {
        var released = new ArrayList<String>();
        var failure = MeshEntryCleanup.releaseAll(List.of("one", "two"), released::add);

        assertEquals(List.of("one", "two"), released);
        assertNull(failure);
    }
}
