package com.kinetic.network.forge;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ServerProtocolOwnerBoundaryTest {
    @Test
    void commonServerOwnersHaveNoClientOrOptionalTlmTypeLinks() throws Exception {
        var owners = List.of(
                "com.kinetic.network.forge.SessionProtocolHandler",
                "com.kinetic.network.forge.PlayerStateHandler",
                "com.kinetic.network.forge.ControlHandler",
                "com.kinetic.network.forge.MinecraftStateHandler",
                "com.kinetic.network.compat.TlmServerHooks",
                "com.kinetic.mixin.ProjectileEntityMixin");

        for (var owner : owners) {
            var resource = "/" + owner.replace('.', '/') + ".class";
            try (InputStream bytes = getClass().getResourceAsStream(resource)) {
                assertNotNull(bytes, "missing compiled class " + owner);
                var constantPool = new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
                assertFalse(constantPool.contains("net/minecraft/client/"),
                        owner + " must not link Minecraft client classes");
                assertFalse(constantPool.contains("com/kinetic/client/"),
                        owner + " must not link Kinetic client classes");
                assertFalse(constantPool.contains("com/github/tartaricacid/touhoulittlemaid/"),
                        owner + " must not link the optional TLM API directly");
            }
        }
    }
}
