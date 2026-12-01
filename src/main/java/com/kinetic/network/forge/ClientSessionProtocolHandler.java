package com.kinetic.network.forge;

import com.kinetic.network.NetworkHandler;
import com.kinetic.network.NetworkPayload;
import com.kinetic.proto.network.ChunkFragment;
import com.kinetic.proto.network.MetadataPrefixFragment;
import com.kinetic.proto.network.ResourceTransferFailure;
import com.kinetic.proto.network.SelectModelResult;
import com.kinetic.proto.network.SelectionStatus;
import com.kinetic.proto.network.ServerHello;
import com.kinetic.proto.network.SessionDeltaFragment;
import com.kinetic.proto.network.SessionFullFragment;
import com.kinetic.proto.network.SessionResponse;
import java.util.function.Supplier;
import net.minecraft.network.Connection;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;
import us.hebi.quickbuf.ProtoMessage;

/** Receives server-to-client session and resource messages. */
@OnlyIn(Dist.CLIENT)
public final class ClientSessionProtocolHandler {
    private ClientSessionProtocolHandler() {
    }

    public static void handleServerHello(NetworkPayload<ServerHello> payload,
                                         Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "ServerHello");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection, () -> {
                var response = ClientSessionRuntime.onServerHello(
                        connection, message.protocolVersion(), message.syncRoaming()).orElse(null);
                if (response == null) {
                    return;
                }
                NetworkHandler.sendToServer(SessionResponse.newBuilder()
                        .setDecision(response.accepted()
                                ? com.kinetic.proto.network.SessionDecision.SESSION_DECISION_ACCEPT
                                : com.kinetic.proto.network.SessionDecision.SESSION_DECISION_DECLINE)
                        .build());
                if (response.accepted()) {
                    ClientSessionRuntime.commitAcceptedSession(connection, message.syncRoaming());
                }
            }));
        }
    }

    public static void handleSessionFullFragment(NetworkPayload<SessionFullFragment> payload,
                                                 Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SessionFullFragment");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptSessionFullFragment(connection, message));
        }
    }

    public static void handleSessionDeltaFragment(NetworkPayload<SessionDeltaFragment> payload,
                                                  Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SessionDeltaFragment");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptSessionDeltaFragment(connection, message));
        }
    }

    public static void handleResourceTransferFailure(NetworkPayload<ResourceTransferFailure> payload,
                                                      Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "ResourceTransferFailure");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptResourceTransferFailure(connection, message));
        }
    }

    public static void handleMetadataPrefixFragment(NetworkPayload<MetadataPrefixFragment> payload,
                                                     Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "MetadataPrefixFragment");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptMetadataPrefixFragment(connection, message));
        }
    }

    public static void handleChunkFragment(NetworkPayload<ChunkFragment> payload,
                                           Supplier<NetworkEvent.Context> contextSupplier) {
        var message = payload.protobuf();
        var context = contextSupplier.get();
        var connection = context.getNetworkManager();
        var data = payload.raw().orElseThrow(() ->
                new IllegalArgumentException("ChunkFragment requires an attachment")).acquire();
        payload.close();
        context.enqueueWork(() -> {
            try (data) {
                ClientSessionRuntime.acceptChunkFragment(connection, message, data);
            }
        });
    }

    public static void handleSelectModelResult(NetworkPayload<SelectModelResult> payload,
                                               Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SelectModelResult");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection, () -> {
                if (message.status() == SelectionStatus.SELECTION_STATUS_UNSPECIFIED) {
                    com.kinetic.Kinetic.LOGGER.warn("Ignoring model selection result with unspecified status");
                }
            }));
        }
    }

    private static <T extends ProtoMessage<T>> void requireNoAttachment(
            NetworkPayload<T> payload, String messageName) {
        if (payload.raw().isPresent()) {
            throw new IllegalArgumentException(messageName + " cannot have an attachment");
        }
    }

}
