package com.kinetic.natives;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Shared native wrappers must not link Minecraft client image classes on a dedicated server. */
class DedicatedServerLinkageBoundaryTest {
    private static final List<String> SHARED_WRAPPERS = List.of(
            "com/kinetic/natives/image/Image.class",
            "com/kinetic/natives/image/ImageEncoder.class",
            "com/kinetic/natives/render/NativeBakedModel.class");

    @Test
    void sharedWrappersContainNoClientImageLinkage() throws IOException {
        for (var resource : SHARED_WRAPPERS) {
            byte[] bytes;
            try (InputStream stream = getClass().getClassLoader().getResourceAsStream(resource)) {
                assertNotNull(stream, resource);
                bytes = stream.readAllBytes();
            }
            var constants = new String(bytes, StandardCharsets.ISO_8859_1);
            assertFalse(constants.contains("com/mojang/blaze3d/platform/NativeImage"), resource);
            assertFalse(constants.contains("com/kinetic/mixin/client/NativeImageAccessor"), resource);
        }
    }
}
