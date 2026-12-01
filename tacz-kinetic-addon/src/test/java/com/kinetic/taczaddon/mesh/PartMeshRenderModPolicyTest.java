package com.kinetic.taczaddon.mesh;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartMeshRenderModPolicyTest {
    @Test
    void emptyOrVanillaRendererIsNotBlocked() {
        assertFalse(PartMeshRenderModPolicy.blocksGeometryReplacement(Set.of()));
        assertFalse(PartMeshRenderModPolicy.blocksGeometryReplacement(Set.of("tacz", "kinetic")));
    }

    @Test
    void acceleratedAndShaderRenderersAreBlocked() {
        for (var modId : Set.of("embeddium", "sodium", "oculus", "iris", "acceleratedrendering")) {
            assertTrue(PartMeshRenderModPolicy.blocksGeometryReplacement(Set.of(modId)), modId);
        }
    }

    @Test
    void unrelatedLoadedModsDoNotBlock() {
        assertFalse(PartMeshRenderModPolicy.blocksGeometryReplacement(
                Set.of("geckolib", "jei", "tacz")));
    }
}
