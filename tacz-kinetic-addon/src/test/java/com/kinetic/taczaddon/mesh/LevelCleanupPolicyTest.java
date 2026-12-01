package com.kinetic.taczaddon.mesh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LevelCleanupPolicyTest {
    @Test
    void clearsOnlyTheLevelThatOwnsTheCache() {
        var level = new Object();
        assertTrue(LevelCleanupPolicy.shouldClear(level, level));
        assertFalse(LevelCleanupPolicy.shouldClear(level, new Object()));
    }

    @Test
    void nullIsNotAValidUnloadOwner() {
        var level = new Object();
        assertFalse(LevelCleanupPolicy.shouldClear(level, null));
        assertFalse(LevelCleanupPolicy.shouldClear(null, level));
    }
}
