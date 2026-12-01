package com.kinetic.taczaddon;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TaczAddonConfigTest {
    @Test
    void staticMeshOptimizationIsEnabledByDefault() {
        var config = new TaczAddonConfig();
        assertEquals(List.of("rendering", "staticGunMesh"), config.staticMesh.getPath());
        assertEquals(Boolean.TRUE, config.staticMesh.getDefault());
    }
}
