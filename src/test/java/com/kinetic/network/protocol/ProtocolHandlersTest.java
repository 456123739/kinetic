package com.kinetic.network.protocol;

import com.kinetic.buffer.ArrayBuffer;
import com.kinetic.network.NetworkPayload;
import com.kinetic.proto.network.ServerHello;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraftforge.network.NetworkEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ProtocolHandlersTest {
    private static final AtomicInteger PAYLOAD_CALLS = new AtomicInteger();
    private static final AtomicInteger MESSAGE_CALLS = new AtomicInteger();

    @Test
    void deferredHandlersBindBothSupportedMethodShapes() {
        PAYLOAD_CALLS.set(0);
        MESSAGE_CALLS.set(0);
        var message = ServerHello.newBuilder().setProtocolVersion("test").build();

        ProtocolHandlers.<ServerHello>deferred(
                ProtocolHandlersTest.class.getName(), "acceptPayload")
                .handle(NetworkPayload.protobuf(message), () -> null);
        ProtocolHandlers.<ServerHello>deferredMessage(
                ProtocolHandlersTest.class.getName(), "acceptMessage")
                .handle(NetworkPayload.protobuf(message), () -> null);

        assertEquals(1, PAYLOAD_CALLS.get());
        assertEquals(1, MESSAGE_CALLS.get());
    }

    @Test
    void deferredMessageClosesRejectedAttachment() {
        var attachment = ArrayBuffer.allocate(1);
        var payload = NetworkPayload.withRaw(ServerHello.newBuilder().build(), attachment);

        assertThrows(IllegalArgumentException.class, () ->
                ProtocolHandlers.<ServerHello>deferredMessage(
                        ProtocolHandlersTest.class.getName(), "acceptMessage")
                        .handle(payload, () -> null));
        assertTrue(payload.raw().isPresent());
        assertThrows(IllegalStateException.class, attachment::size);
    }

    public static void acceptPayload(NetworkPayload<ServerHello> payload,
                                      Supplier<NetworkEvent.Context> context) {
        try (payload) {
            PAYLOAD_CALLS.incrementAndGet();
        }
    }

    public static void acceptMessage(ServerHello message,
                                      Supplier<NetworkEvent.Context> context) {
        MESSAGE_CALLS.incrementAndGet();
    }
}
