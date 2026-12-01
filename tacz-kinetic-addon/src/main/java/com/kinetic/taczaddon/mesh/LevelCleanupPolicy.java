package com.kinetic.taczaddon.mesh;

/** Identity check preventing a delayed unload callback from clearing a replacement level's cache. */
final class LevelCleanupPolicy {
    private LevelCleanupPolicy() {
    }

    static boolean shouldClear(Object currentLevel, Object unloadingLevel) {
        return currentLevel == unloadingLevel;
    }
}
