package com.kinetic.capability;

import com.kinetic.model.domain.Hash256;
import it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dedup must not change the existing live-reference contract: callers hand the roaming store map
 * over and later mutate it in place, so change detection has to compare content, not identity.
 */
class ModelInfoCapabilityDedupTest {
    @Test
    void projectileKeepsLiveMapAndDetectsInPlaceMutation() {
        var capability = new ProjectileModelInfoCapability();
        var variables = new Object2FloatOpenHashMap<String>();
        variables.put("a", 1F);

        assertTrue(capability.initIfChanged(hash(1), variables));
        assertSame(variables, capability.getMolangVarsServerBound());
        assertFalse(capability.initIfChanged(hash(1), variables));

        variables.put("a", 2F);
        assertTrue(capability.initIfChanged(hash(1), variables),
                "same map mutated in place must be detected");
        assertFalse(capability.initIfChanged(hash(1), variables));
    }

    @Test
    void vehicleKeepsLiveMapAndDetectsInPlaceMutation() {
        var capability = new VehicleModelInfoCapability();
        var variables = new Object2FloatOpenHashMap<String>();
        variables.put("b", 1F);

        assertTrue(capability.updateIfChanged(hash(2), variables));
        assertSame(variables, capability.getMolangVarsServerBound());
        assertFalse(capability.updateIfChanged(hash(2), variables));

        variables.put("b", 3F);
        assertTrue(capability.updateIfChanged(hash(2), variables));
        assertFalse(capability.updateIfChanged(hash(2), variables));
    }

    @Test
    void aDifferentModelHashAlwaysPublishes() {
        var capability = new ProjectileModelInfoCapability();
        var variables = new Object2FloatOpenHashMap<String>();

        assertTrue(capability.initIfChanged(hash(1), variables));
        assertTrue(capability.initIfChanged(hash(2), variables));
        assertFalse(capability.initIfChanged(hash(2), variables));
    }

    private static Hash256 hash(int seed) {
        var bytes = new byte[Hash256.SIZE];
        bytes[0] = (byte) seed;
        return new Hash256(bytes);
    }
}
