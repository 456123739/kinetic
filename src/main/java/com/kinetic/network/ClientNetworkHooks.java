package com.kinetic.network;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.network.Connection;

/**
 * Client-only network behavior installed by the client event subscriber.
 *
 * <p>The common Forge transport calls this bridge without linking Minecraft client classes. On a
 * dedicated server the default implementation reports no client connection and ignores client
 * protocol-failure notifications.</p>
 */
public final class ClientNetworkHooks {
    private static final BooleanSupplier NO_REMOTE_CHANNEL = () -> false;
    private static final Consumer<Connection> IGNORE_PROTOCOL_FAILURE = ignored -> {
    };

    private static volatile BooleanSupplier remoteChannelPresent = NO_REMOTE_CHANNEL;
    private static volatile Consumer<Connection> protocolFailure = IGNORE_PROTOCOL_FAILURE;

    private ClientNetworkHooks() {
    }

    public static void install(BooleanSupplier remoteChannelPresent,
                               Consumer<Connection> protocolFailure) {
        ClientNetworkHooks.remoteChannelPresent = Objects.requireNonNull(
                remoteChannelPresent, "remoteChannelPresent");
        ClientNetworkHooks.protocolFailure = Objects.requireNonNull(
                protocolFailure, "protocolFailure");
    }

    public static boolean isRemoteChannelPresent() {
        return remoteChannelPresent.getAsBoolean();
    }

    public static void failProtocolSession(Connection connection) {
        protocolFailure.accept(Objects.requireNonNull(connection, "connection"));
    }
}
