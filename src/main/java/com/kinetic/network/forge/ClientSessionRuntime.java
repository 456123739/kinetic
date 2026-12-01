package com.kinetic.network.forge;

import com.kinetic.Kinetic;
import com.kinetic.buffer.UniBuffer;
import com.kinetic.config.ClientConfig;
import com.kinetic.model.domain.Hash256;
import com.kinetic.model.resource.client.remote.RemotePresentationFetcher;
import com.kinetic.model.service.ClientModelService;
import com.kinetic.model.session.client.ClientModelSession;
import com.kinetic.model.session.client.RemoteCatalogActivation;
import com.kinetic.model.session.client.state.ActivationSnapshot;
import com.kinetic.model.session.client.state.PublicationEntry;
import com.kinetic.model.session.client.state.RemotePublicationSnapshot;
import com.kinetic.network.NetworkHandler;
import com.kinetic.network.protocol.NegotiatedSessionPolicy;
import com.kinetic.proto.network.ChunkFragment;
import com.kinetic.proto.network.MetadataPrefixFragment;
import com.kinetic.proto.network.ResourceTransferFailure;
import com.kinetic.proto.network.SessionDeltaFragment;
import com.kinetic.proto.network.SessionFullFragment;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

/** Connection-scoped owner of the one current client model session. */
public final class ClientSessionRuntime {
    private static ConnectionState current;

    private ClientSessionRuntime() {
    }

    public static synchronized ClientModelSession beginConnection(Connection connection) {
        Objects.requireNonNull(connection, "connection");
        closeCurrent();

        var models = ClientModelService.instance();
        var sessionOwner = models.beginConnection();
        final ClientModelSession session;
        try {
            var requestedMode = ClientConfig.NETWORK_SESSION_MODE.get();
            session = new ClientModelSession(requestedMode,
                    NetworkHandler.isChannelPresent(connection), models.catalog().catalog());
        } catch (Throwable failure) {
            models.disconnect(sessionOwner);
            throw failure;
        }
        var owner = new ConnectionState(
                connection, session, ClientSessionRuntime::sendCatalogDeltaFailureNotice,
                sessionOwner);
        current = owner;
        if (session.state() == ClientModelSession.State.NEGOTIATING) {
            owner.collectionPublication = new SessionCollectionPublication.Receiver(
                    SessionCollectionPublication.defaultAnimations());
            owner.assetTransfer = new ClientAssetTransfer(session);
            try {
                owner.activation = models.beginRemoteActivation(
                        owner.assetTransfer, owner.assetTransfer, sessionOwner);
            } catch (IOException | RuntimeException failure) {
                closeCurrent();
                throw new IllegalStateException("Failed to open remote model store", failure);
            }
        }
        if (!Minecraft.getInstance().isLocalServer()) {
            owner.startMissingServerNotice();
        }
        return session;
    }

    public static synchronized ClientModelSession session() {
        if (current == null) {
            throw new IllegalStateException("No client model session");
        }
        return current.session;
    }

    static synchronized Optional<BusinessSession> businessSession() {
        return current == null ? Optional.empty() : Optional.ofNullable(current.businessSession);
    }

    public static synchronized Optional<ClientModelSession.State> state() {
        return current == null ? Optional.empty() : Optional.of(current.session.state());
    }

    public static synchronized Optional<Set<Hash256>>
    authoritativeGrants() {
        if (current == null || current.session.state() == ClientModelSession.State.LOCAL
                || current.session.state() == ClientModelSession.State.CLOSED) {
            return Optional.empty();
        }
        return Optional.of(current.session.remoteSnapshot()
                .map(RemotePublicationSnapshot::grants)
                .orElseGet(Set::of));
    }

    public static synchronized boolean runIfCurrent(Connection connection, Runnable action) {
        Objects.requireNonNull(action, "action");
        if (current == null || current.connection != connection || current.closed) {
            return false;
        }
        action.run();
        return true;
    }

    static synchronized Optional<ClientModelSession.Response> onServerHello(
            Connection connection, String transportVersion, boolean syncRoaming) {
        var owner = owner(connection);
        if (owner == null) {
            return Optional.empty();
        }
        var response = owner.session.onServerHello(transportVersion, syncRoaming);
        if (owner.session.state() == ClientModelSession.State.INTRINSIC_DEFAULT_ONLY) {
            failProtocolSession(owner);
            return response;
        }
        return response;
    }

    static synchronized void commitAcceptedSession(
            Connection connection, boolean syncRoaming) {
        var owner = owner(connection);
        if (owner == null || owner.businessSession != null) {
            return;
        }
        owner.businessSession = new BusinessSession(
                connection, PlayerStateSessionPolicy.create(syncRoaming));
    }

    static synchronized void acceptSessionFullFragment(
            Connection connection, SessionFullFragment message) {
        var owner = owner(connection);
        if (owner == null || owner.collectionPublication == null) {
            return;
        }
        applyCollectionResult(owner, message.transferId(),
                owner.collectionPublication.acceptFull(message,
                        owner.session.remoteSnapshot().orElse(null)));
    }

    static synchronized void acceptSessionDeltaFragment(
            Connection connection, SessionDeltaFragment message) {
        var owner = owner(connection);
        if (owner == null || owner.collectionPublication == null) {
            return;
        }
        applyCollectionResult(owner, message.transferId(),
                owner.collectionPublication.acceptDelta(message,
                        owner.session.remoteSnapshot().orElse(null)));
    }

    static synchronized void acceptMetadataPrefixFragment(
            Connection connection, MetadataPrefixFragment message) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.acceptMetadata(message);
        }
    }

    static synchronized void acceptChunkFragment(
            Connection connection, ChunkFragment message,
            UniBuffer data) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.acceptChunk(message, data);
        }
    }

    private static void applyCollectionResult(
            ConnectionState owner, long transferId,
            SessionCollectionPublication.Result result) {
        if (result.status() == SessionCollectionPublication.Status.PENDING) {
            return;
        }
        if (result.status() == SessionCollectionPublication.Status.INTRINSIC_INVALID) {
            Kinetic.LOGGER.warn(
                    "Rejecting intrinsically invalid model-session publication transfer={}",
                    transferId, result.cause());
            failCatalogSession(owner);
            notifyCatalogDeltaFailure(owner.connection, result.status());
            return;
        }
        if (result.status() == SessionCollectionPublication.Status.BASELINE_DRIFT) {
            Kinetic.LOGGER.warn(
                    "Discarding model-session delta for stale baseline transfer={}",
                    transferId, result.cause());
            notifyCatalogDeltaFailure(owner.connection, result.status());
            return;
        }
        try {
            if (result.status() == SessionCollectionPublication.Status.FULL) {
                owner.session.publishFull(result.publication(),
                        owner.activation == null ? Set.of()
                                : owner.activation.locallyAvailable(result.publication()));
            } else {
                if (result.missingRemovals() != 0) {
                    Kinetic.LOGGER.debug(
                            "Applied model-session delta with {} already-absent removal(s) transfer={}",
                            result.missingRemovals(), transferId);
                }
                owner.session.publishPublication(result.publication());
            }
            if (owner.activation == null) {
                throw new IllegalStateException("No remote activation owner");
            }
            activateCurrent(owner, owner.activation);
        } catch (RuntimeException invalid) {
            Kinetic.LOGGER.warn(
                    "Failed to publish model-session collection transfer={}",
                    transferId, invalid);
            failCatalogSession(owner);
        }
    }

    static synchronized void notifyCatalogDeltaFailure(
            Connection connection, SessionCollectionPublication.Status status) {
        Objects.requireNonNull(status, "status");
        var owner = owner(connection);
        if (owner == null || owner.catalogDeltaFailureNotified
                || status != SessionCollectionPublication.Status.BASELINE_DRIFT
                && status != SessionCollectionPublication.Status.INTRINSIC_INVALID) {
            return;
        }
        var translationKey = switch (status) {
            case BASELINE_DRIFT ->
                    "message.kinetic.client.catalog_delta_drift";
            case INTRINSIC_INVALID ->
                    "message.kinetic.client.catalog_delta_invalid";
            default -> throw new AssertionError("handled above");
        };
        owner.catalogDeltaFailureNotified = true;
        try {
            owner.catalogDeltaFailureNotice.accept(translationKey);
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.warn(
                    "Failed to show model-session delta failure notice", failure);
        }
    }

    private static void sendCatalogDeltaFailureNotice(String translationKey) {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendSystemMessage(Component.translatable(translationKey));
        }
    }

    static synchronized void acceptResourceTransferFailure(
            Connection connection, ResourceTransferFailure failure) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.fail(failure);
        }
    }

    private static void activateCurrent(
            ConnectionState connection, RemoteCatalogActivation activation) {
        var snapshot = connection.session.activationSnapshot().orElseThrow();
        ClientModelService.instance().publishSessionActivation(snapshot);
        var expectedEntries = snapshot.publication().entries();
        activation.activate(snapshot).whenComplete((result, failure) ->
                Minecraft.getInstance().execute(() ->
                        completeActivation(connection, activation,
                                expectedEntries, result, failure)));
    }

    private static synchronized void completeActivation(
            ConnectionState connection, RemoteCatalogActivation activation,
            Map<Hash256,
                    PublicationEntry> expectedEntries,
            ActivationSnapshot snapshot,
            Throwable failure) {
        if (current != connection || connection.closed
                || connection.activation != activation
                || connection.session.state() != ClientModelSession.State.ACTIVE
                || !connection.session.remoteSnapshot().map(value ->
                value.entries().equals(expectedEntries)).orElse(false)) {
            return;
        }
        if (failure != null) {
            if (!superseded(connection, activation, failure)) {
                failCatalogSession(connection);
            }
            return;
        }
        try {
            connection.session.publishActivation(snapshot);
            ClientModelService.instance().publishSessionActivation(
                    connection.session.activationSnapshot().orElseThrow());
        } catch (RuntimeException invalid) {
            failCatalogSession(connection);
        }
    }

    /** Requests activation of one deferred model (selection, forced selection, or visible entity). */
    static synchronized void ensureActivated(Hash256 modelId) {
        var connection = current;
        if (connection == null || connection.activation == null || connection.closed
                || connection.session.state() != ClientModelSession.State.ACTIVE) {
            return;
        }
        var next = connection.session.ensureActivated(modelId);
        if (next.isEmpty()) {
            return;
        }
        var expectedEntries = next.get().publication().entries();
        var activation = connection.activation;
        activation.activate(next.get()).whenComplete((result, failure) ->
                Minecraft.getInstance().execute(() ->
                        completeActivation(connection, activation,
                                expectedEntries, result, failure)));
    }

    static boolean superseded(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (current instanceof CancellationException) {
                return true;
            }
        }
        return false;
    }

    /** Late completion of an older connection must never retire the replacement connection. */
    static boolean superseded(ConnectionState connection, RemoteCatalogActivation activation,
                              Throwable failure) {
        return current != connection || connection.closed
                || connection.activation != activation || superseded(failure);
    }

    public static synchronized void reopenCatalog() {
        retryTransient(null);
    }

    private static void retryTransient(Hash256 modelId) {
        if (current == null || current.activation == null
                || current.session.state() != ClientModelSession.State.ACTIVE) {
            return;
        }
        var retries = current.session.retryTransient(modelId);
        if (retries.isEmpty()) {
            return;
        }
        current.activation.restart(retries);
        activateCurrent(current, current.activation);
    }

    public static synchronized CompletableFuture<Void> fetchPresentation(
            List<RemotePresentationFetcher.Member> members,
            RemotePresentationFetcher.PresentationReceiver receiver) {
        if (current == null || current.session.state() != ClientModelSession.State.ACTIVE
                || current.assetTransfer == null) {
            return CompletableFuture.failedFuture(
                    new IOException("No active remote model session"));
        }
        return current.assetTransfer.fetch(members, receiver);
    }

    public static synchronized void failProtocolSession(Connection connection) {
        var owner = owner(connection);
        if (owner != null) {
            failProtocolSession(owner);
        }
    }

    static synchronized void failCatalogSession(Connection connection) {
        var owner = owner(connection);
        if (owner != null) {
            failCatalogSession(owner);
        }
    }

    public static synchronized void disconnect(Connection connection) {
        if (current != null && current.connection == connection) {
            closeCurrent();
        }
    }

    private static ConnectionState owner(Connection connection) {
        return current != null && current.connection == connection && !current.closed
                ? current : null;
    }

    private static void failProtocolSession(ConnectionState owner) {
        owner.businessSession = null;
        failCatalogSession(owner);
    }

    private static void failCatalogSession(ConnectionState owner) {
        if (current != owner || owner.closed) {
            return;
        }
        owner.session.failCompleteTransfer();
        ClientModelService.current().ifPresent(ClientModelService::failRemoteCatalog);
        owner.closeCatalogOwners();
    }

    private static boolean closeCurrent() {
        var owner = current;
        current = null;
        if (owner == null) {
            return false;
        }
        try {
            owner.close();
        } finally {
            try {
                ClientProtocolGateway.resetWorld();
            } finally {
                ClientModelService.instance().disconnect(owner.sessionOwner);
            }
        }
        return true;
    }

    private static final class ConnectionState implements AutoCloseable {
        private final Connection connection;
        private final ClientModelSession session;
        private final Consumer<String> catalogDeltaFailureNotice;
        private final Object sessionOwner;
        private BusinessSession businessSession;
        private SessionCollectionPublication.Receiver collectionPublication;
        private ClientAssetTransfer assetTransfer;
        private RemoteCatalogActivation activation;
        private Thread missingServerNotice;
        private boolean catalogDeltaFailureNotified;
        private volatile boolean closed;

        private ConnectionState(Connection connection, ClientModelSession session,
                                Consumer<String> catalogDeltaFailureNotice,
                                Object sessionOwner) {
            this.connection = connection;
            this.session = session;
            this.catalogDeltaFailureNotice = Objects.requireNonNull(
                    catalogDeltaFailureNotice, "catalogDeltaFailureNotice");
            this.sessionOwner = Objects.requireNonNull(sessionOwner, "sessionOwner");
        }

        private void startMissingServerNotice() {
            missingServerNotice = new Thread(() -> {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException ignored) {
                    return;
                }
                if (closed) {
                    return;
                }
                Minecraft.getInstance().execute(() -> runIfCurrent(connection, () -> {
                    var player = Minecraft.getInstance().player;
                    if (player != null && player.connection.isAcceptingMessages()
                            && session.state() == ClientModelSession.State.LOCAL
                            && !NetworkHandler.isChannelPresent(connection)) {
                        player.sendSystemMessage(Component.translatable(
                                "message.kinetic.client.server_not_found"));
                    }
                }));
            }, "KINETIC Missing Server Notice");
            missingServerNotice.setDaemon(true);
            missingServerNotice.start();
        }

        private void closeMissingServerNotice() {
            var producer = missingServerNotice;
            missingServerNotice = null;
            if (producer == null) {
                return;
            }
            producer.interrupt();
            var interrupted = false;
            while (producer.isAlive()) {
                try {
                    producer.join();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private void closeCatalogOwners() {
            var transfer = assetTransfer;
            var owner = activation;
            var publication = collectionPublication;
            assetTransfer = null;
            activation = null;
            collectionPublication = null;
            if (transfer != null) {
                transfer.close();
            }
            if (owner != null) {
                owner.close();
            }
            if (publication != null) {
                publication.clear();
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            businessSession = null;
            try {
                closeMissingServerNotice();
            } finally {
                try {
                    closeCatalogOwners();
                } finally {
                    session.close();
                }
            }
        }
    }

    record BusinessSession(Connection connection, NegotiatedSessionPolicy policy) {
        BusinessSession {
            Objects.requireNonNull(connection, "connection");
            Objects.requireNonNull(policy, "policy");
        }
    }
}
