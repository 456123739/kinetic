package com.kinetic.taczaddon.mesh;

import java.util.Set;

/** Conservative allow-list boundary for the geometry replacement's vanilla buffer ordering. */
final class PartMeshRenderModPolicy {
    private static final Set<String> BLOCKED_MODS = Set.of(
            "embeddium",
            "sodium",
            "oculus",
            "iris",
            "acceleratedrendering");

    private PartMeshRenderModPolicy() {
    }

    static boolean blocksGeometryReplacement(Set<String> loadedMods) {
        return loadedMods.stream().anyMatch(BLOCKED_MODS::contains);
    }
}
