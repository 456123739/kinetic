package com.kinetic.taczaddon.mesh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingUploadQueueTest {
    @Test
    void invalidatedPendingEntryIsNeverPolledForUpload() {
        var queue = new PendingUploadQueue<String>();
        queue.add("older");
        queue.add("replacement");

        assertTrue(queue.remove("older"));
        assertEquals("replacement", queue.poll());
        assertTrue(queue.isEmpty());
        assertNull(queue.poll());
    }

    @Test
    void removalOfUnknownEntryLeavesFifoOrderIntact() {
        var queue = new PendingUploadQueue<String>();
        queue.add("first");
        queue.add("second");

        assertFalse(queue.remove("missing"));
        assertEquals("first", queue.poll());
        assertEquals("second", queue.poll());
    }

    @Test
    void clearDiscardsAllPendingEntries() {
        var queue = new PendingUploadQueue<String>();
        queue.add("first");
        queue.add("second");

        queue.clear();

        assertTrue(queue.isEmpty());
        assertNull(queue.poll());
    }
}
