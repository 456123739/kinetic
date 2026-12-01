package com.kinetic.network.protocol;

import com.kinetic.network.NetworkPayload;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.function.Supplier;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolHandlerBindingTest {
    @Test
    void allWireMessagesBindToTheirSideSpecificPublicStaticHandler() throws Exception {
        var expected = List.of(
                binding(0, "ClientSessionProtocolHandler", "handleServerHello", true),
                binding(1, "SessionProtocolHandler", "handleSessionResponse", true),
                binding(2, "ClientSessionProtocolHandler", "handleSessionFullFragment", true),
                binding(3, "ClientSessionProtocolHandler", "handleSessionDeltaFragment", true),
                binding(4, "SessionProtocolHandler", "handleMetadataPrefixRequest", true),
                binding(5, "SessionProtocolHandler", "handleModelChunkRequest", true),
                binding(7, "SessionProtocolHandler", "handleResourceTransferCancel", true),
                binding(8, "ClientSessionProtocolHandler", "handleResourceTransferFailure", true),
                binding(9, "SessionProtocolHandler", "handleSelectModelRequest", true),
                binding(10, "ClientSessionProtocolHandler", "handleSelectModelResult", true),
                binding(11, "ClientSessionProtocolHandler", "handleMetadataPrefixFragment", true),
                binding(12, "ClientSessionProtocolHandler", "handleChunkFragment", true),
                binding(16, "PlayerStateHandler", "handleReport", false),
                binding(17, "ClientPlayerStateHandler", "handleUpdate", false),
                binding(18, "ClientControlHandler", "handleStarredModels", false),
                binding(19, "ControlHandler", "handleUpdateStar", false),
                binding(20, "ControlHandler", "handleEntityAnimation", false),
                binding(21, "ClientControlHandler", "handleExecuteMolang", false),
                binding(22, "ControlHandler", "handleSubmitRoulette", false),
                binding(23, "ControlHandler", "handleEmitMolangSync", false),
                binding(24, "ClientControlHandler", "handleMolangSync", false),
                binding(25, "ControlHandler", "handleSwingHand", false),
                binding(26, "ClientMinecraftStateHandler", "handleProjectile", false),
                binding(27, "ClientMinecraftStateHandler", "handleVehicle", false));

        assertEquals(ProtocolMessages.REGISTRY.messages().size(), expected.size());
        for (var binding : expected) {
            var spec = ProtocolMessages.REGISTRY.find(binding.id()).orElseThrow();
            var handler = spec.handler();
            assertEquals("com.kinetic.network.forge." + binding.owner(),
                    readHandlerString(handler, "owner"), "owner for message " + binding.id());
            assertEquals(binding.method(), readHandlerString(handler, "methodName"),
                    "method for message " + binding.id());

            var owner = Class.forName(
                    "com.kinetic.network.forge." + binding.owner(), false,
                    ProtocolHandlers.class.getClassLoader());
            var method = binding.payloadHandler()
                    ? owner.getMethod(binding.method(), NetworkPayload.class, Supplier.class)
                    : owner.getMethod(binding.method(), spec.messageType(), Supplier.class);
            assertTrue(Modifier.isStatic(method.getModifiers()),
                    "handler must be static for message " + binding.id());
            if (binding.owner().startsWith("Client")) {
                var onlyIn = owner.getAnnotation(OnlyIn.class);
                assertEquals(Dist.CLIENT, onlyIn == null ? null : onlyIn.value(),
                        "client handlers must be side-annotated for message " + binding.id());
            }
            assertTrue(method.getParameterTypes()[method.getParameterCount() - 1]
                            == Supplier.class,
                    "handler context shape for message " + binding.id());
        }
    }

    private static Binding binding(int id, String owner, String method, boolean payloadHandler) {
        return new Binding(id, owner, method, payloadHandler);
    }

    private static String readHandlerString(Object handler, String fieldName)
            throws ReflectiveOperationException {
        var field = handler.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return (String) field.get(handler);
    }

    private record Binding(int id, String owner, String method, boolean payloadHandler) {
    }
}
