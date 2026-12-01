package com.kinetic.taczaddon.mesh;

import java.util.ArrayDeque;
import java.util.Deque;

/** FIFO for not-yet-uploaded entries; supports invalidation before an entry reaches GL. */
final class PendingUploadQueue<T> {
    private final Deque<T> entries = new ArrayDeque<>();

    void add(T entry) {
        entries.addLast(entry);
    }

    boolean remove(T entry) {
        return entries.remove(entry);
    }

    T poll() {
        return entries.pollFirst();
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    void clear() {
        entries.clear();
    }
}
