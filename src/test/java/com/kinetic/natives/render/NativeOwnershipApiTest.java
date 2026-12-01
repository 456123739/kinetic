package com.kinetic.natives.render;

import com.kinetic.buffer.NativeBuffer;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeOwnershipApiTest {
    @Test
    void bakedModelTextureEntryPointsRequireAnOwner() {
        var entryPoints = Arrays.stream(NativeBakedModel.class.getMethods())
                .filter(method -> method.getName().equals("bake")
                        || method.getName().equals("tryBake"))
                .toList();

        assertTrue(entryPoints.stream()
                .filter(method -> Arrays.stream(method.getParameterTypes())
                        .anyMatch(type -> type == long.class))
                .allMatch(method -> Arrays.stream(method.getParameterTypes())
                        .anyMatch(type -> type == Object.class)),
                "raw texture pointers must carry an explicit owner");
        assertTrue(entryPoints.stream().anyMatch(method ->
                Arrays.stream(method.getParameterTypes())
                        .anyMatch(type -> type == NativeBuffer.class)));
    }
}
