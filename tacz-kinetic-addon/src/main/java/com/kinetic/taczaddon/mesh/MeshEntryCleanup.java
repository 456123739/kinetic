package com.kinetic.taczaddon.mesh;

import java.util.function.Consumer;

/** Runs every cache-entry cleanup and reports failures only after the whole batch was attempted. */
final class MeshEntryCleanup {
    private MeshEntryCleanup() {
    }

    static <T> RuntimeException releaseAll(Iterable<T> entries, Consumer<T> release) {
        RuntimeException failures = null;
        for (var entry : entries) {
            try {
                release.accept(entry);
            } catch (RuntimeException failure) {
                if (failures == null) {
                    failures = new IllegalStateException("One or more cached mesh entries failed to release");
                }
                failures.addSuppressed(failure);
            }
        }
        return failures;
    }
}
