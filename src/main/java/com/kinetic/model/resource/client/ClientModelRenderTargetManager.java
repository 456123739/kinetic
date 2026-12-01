package com.kinetic.model.resource.client;

import com.kinetic.Kinetic;
import com.kinetic.format.AssetLoadException;
import com.kinetic.format.schema.model.ModelManifestLookup;
import com.kinetic.model.catalog.client.ClientCatalogManager;
import com.kinetic.model.catalog.client.entry.ClientCatalogEntry;
import com.kinetic.model.catalog.content.DefaultAnimationKey;
import com.kinetic.model.catalog.content.ModelContent;
import com.kinetic.model.catalog.source.CatalogRootKind;
import com.kinetic.model.domain.Hash256;
import com.kinetic.model.domain.ModelFileIdentity;
import com.kinetic.model.domain.RenderTargetIds;
import com.kinetic.model.resource.RuntimeContentStore;
import com.kinetic.model.resource.client.audio.ClientAudioRuntime;
import com.kinetic.model.resource.client.failure.ModelFailureNotificationAggregator;
import com.kinetic.model.resource.client.failure.ModelFailureRegistry;
import com.kinetic.model.resource.client.remote.RemoteChunkFetcher;
import com.kinetic.model.resource.client.remote.RemoteModelContent;
import com.kinetic.model.resource.client.render.DefaultAnimationRuntime;
import com.kinetic.model.resource.client.render.ModelRenderTargetCache;
import com.kinetic.model.resource.client.render.ModelRenderTargetLoader;
import com.kinetic.model.resource.client.render.RenderTargetKey;
import com.kinetic.model.resource.client.render.RenderTargetLeaseOwnership;
import com.kinetic.model.storage.ManagedContainer;
import com.kinetic.proto.mixel.manifest.Manifest;
import com.kinetic.proto.mixel.manifest.asset.RenderTarget;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.BooleanSupplier;
import com.kinetic.model.catalog.builtin.BuiltinModelIndex;

/** Owns render-target loading, lease retention, builtin initialization and catalog invalidation. */
public final class ClientModelRenderTargetManager implements AutoCloseable {
    private static final List<String> DEFAULT_ANIMATION_PREWARM = List.of(
            "idle", "walk", "run", "sneak", "sneaking",
            "jump", "walking_jump", "sprint_jump", "swim", "climb", "climbing", "death");
    private static final List<String> FIRST_PERSON_ANIMATION_PREWARM = List.of("parallel0");
    private static final Duration ANIMATION_PREWARM_DELAY = Duration.ofSeconds(3);

    private final ClientCatalogManager catalogs;
    private final ModelRenderTargetLoader loader;
    private final DefaultAnimationRuntime defaultAnimations;
    private final ScheduledExecutorService workers;
    private final Executor hostExecutor;
    private final ModelFailureRegistry failures = new ModelFailureRegistry();
    private final ModelRenderTargetCache renderTargets;
    private final BakeProfile bakeProfile;
    private final ModelFailureNotificationAggregator notifications;
    private final RenderTargetLeaseOwnership leaseOwnership =
            new RenderTargetLeaseOwnership();
    private final RuntimeContentStore contentStore;

    private volatile CompletableFuture<Void> defaultInitialization;
    private volatile ModelRenderTarget defaultRenderTarget;
    private volatile StartupMemorySampler startupMemorySampler;
    private volatile java.util.concurrent.ScheduledFuture<?> defaultAnimationPrewarm;
    private SessionOwner sessionOwner;
    private volatile boolean closed;

    public ClientModelRenderTargetManager(ClientCatalogManager catalogs,
                         ModelRenderTargetLoader loader,
                         DefaultAnimationRuntime defaultAnimations,
                         ScheduledExecutorService scheduler,
                         Executor hostExecutor) {
        this(catalogs, loader, defaultAnimations, scheduler, hostExecutor,
                new RuntimeContentStore(error -> Kinetic.LOGGER.warn(
                        "Model source instance became corrupted", error)));
    }

    public ClientModelRenderTargetManager(ClientCatalogManager catalogs,
                         ModelRenderTargetLoader loader,
                         DefaultAnimationRuntime defaultAnimations,
                         ScheduledExecutorService scheduler,
                         Executor hostExecutor,
                         RuntimeContentStore contentStore) {
        this.catalogs = catalogs;
        this.loader = loader;
        this.bakeProfile = loader.bakeProfile();
        this.defaultAnimations = defaultAnimations;
        this.workers = scheduler;
        this.hostExecutor = Objects.requireNonNull(hostExecutor, "hostExecutor");
        this.contentStore = Objects.requireNonNull(contentStore, "contentStore");
        renderTargets = new ModelRenderTargetCache();
        notifications = new ModelFailureNotificationAggregator(scheduler);
    }

    public synchronized CompletableFuture<Void> startRequired(
            CompletableFuture<ClientCatalogManager.LocalCatalogState> localInitialization) {
        if (closed) {
            throw new CancellationException("Render-target manager was closed");
        }
        if (defaultInitialization != null) {
            throw new IllegalStateException("Builtin initialization has already started");
        }
        var sampler = StartupMemorySampler.start();
        startupMemorySampler = sampler;
        var defaultAndCatalog = localInitialization.thenComposeAsync(state ->
                initializeDefault(state).thenApply(ignored -> state), workers);
        defaultInitialization = defaultAndCatalog.thenAccept(ignored -> { });
        defaultInitialization.whenComplete((ignored, error) -> {
            sampler.close();
            startupMemorySampler = null;
            if (error != null) {
                Kinetic.LOGGER.error(
                        "Failed to initialize the builtin default model", unwrap(error));
            }
        });
        return defaultInitialization;
    }

    public ModelRenderTarget defaultRenderTarget() {
        if (defaultRenderTarget == null) {
            throw new IllegalStateException("The builtin default model is not ready");
        }
        return defaultRenderTarget;
    }

    public BakeProfile bakeProfile() {
        return bakeProfile;
    }

    public synchronized Object beginSession() {
        if (sessionOwner != null) {
            throw new IllegalStateException("Client model session is already active");
        }
        sessionOwner = new SessionOwner();
        return sessionOwner;
    }

    public synchronized void bindRemoteFetcher(
            Object owner, RemoteChunkFetcher fetcher) {
        if (sessionOwner != owner) {
            throw new IllegalStateException("Client model session is not current");
        }
        sessionOwner.remoteFetcher = Objects.requireNonNull(fetcher, "fetcher");
    }

    public ResourceRequest request(Hash256 modelId, String targetId, String textureName) {
        return new ResourceRequest(modelId, targetId, textureName, bakeProfile);
    }

    public ResourceRequest defaultRequest(String targetId) {
        var renderTarget = defaultRenderTarget();
        var entry = catalogs.snapshot().find(renderTarget.modelHash()).orElseThrow();
        var resolvedTarget = entry.displayRepresentation().view().getRenderTarget(targetId) == null
                ? RenderTargetIds.PLAYER : targetId;
        return request(renderTarget.modelHash(), resolvedTarget, "");
    }

    public ResourceLease getOrStart(ResourceRequest request) {
        requireAvailable();
        var resolved = resolve(request);
        var context = currentWorkContext();
        return getOrStart(request, resolved, context.owner(), context.fetcher());
    }

    public ReadyAcquisition getOrStartReady(ResourceRequest request) {
        var lease = getOrStart(request);
        return new ReadyAcquisition(request, lease, renderTargets.terminal(lease));
    }

    public Optional<ResourceLease> findReady(ResourceRequest request) {
        requireAvailable();
        var resolved = resolve(request);
        return renderTargets.findReady(request, contentStore.exact(resolved.entry().content()),
                resolved.key(), this::isCurrent);
    }

    public CompletableFuture<Optional<ResourceLease>> getOrStartOffline(
            ResourceRequest request) {
        requireAvailable();
        var resolved = resolve(request);
        var context = currentWorkContext();
        var workOwner = context.owner();
        var entry = resolved.entry();
        if (entry.hasLocalSource()) {
            var lease = getOrStart(
                    request, resolved, workOwner, context.fetcher());
            return CompletableFuture.completedFuture(Optional.of(lease));
        }
        if (!(entry.content() instanceof RemoteModelContent remote)) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Remote catalog entry has no remote model content"));
        }
        return renderTargets.getOrStartOffline(request, entry.content(),
                resolved.key(),
                cancelled -> loadOffline(cancelled, resolved, remote, workers),
                this::isCurrent, workOwner);
    }

    public void catalogChanged(ClientCatalogManager.CatalogChange change) {
        change.previous().models().forEach((hash, previous) -> {
            var current = change.current().models().get(hash);
            if (current == null || !previous.content().representation().identity().equals(
                    current.content().representation().identity())) {
                failures.clear(previous.content());
                notifications.recovered(previous.content());
            }
        });
    }

    public CompletableFuture<Optional<ResourceLease>> getOrStartCached(
            ResourceRequest request) {
        requireAvailable();
        var resolved = resolve(request);
        var context = currentWorkContext();
        var entry = resolved.entry();
        var content = contentStore.exact(entry.content());
        ModelRenderTargetCache.Loader cachedLoader;
        if (entry.content() instanceof RemoteModelContent remote) {
            cachedLoader = cancelled -> loadOffline(
                    cancelled, resolved, remote, workers, true);
        } else {
            var startedAt = System.nanoTime();
            cachedLoader = cancelled -> CompletableFuture.supplyAsync(() -> traceLoad(
                    loader.load(cancelled, content, resolved.key(), false, true,
                            resourceFailures(entry.content(), entry)),
                    startedAt, entry.modelHash(),
                    catalogs.displayPath(entry.modelHash()),
                    resolved.key().targetId(), resolved.key().selectedTexture(),
                    entry.origin().name().toLowerCase(Locale.ROOT)), workers);
        }
        return renderTargets.getOrStartCached(request, content, resolved.key(),
                cachedLoader, this::isCurrent, context.owner());
    }

    public void disconnect(Object owner) {
        synchronized (this) {
            if (sessionOwner != owner) {
                throw new IllegalStateException("Client model epoch is not current");
            }
            sessionOwner = null;
        }
        renderTargets.clearSession(owner);
    }

    public void tick() {
        contentStore.tick();
        renderTargets.tick();
    }

    public int loadingCount() {
        return renderTargets.loadingCount();
    }

    public void reportActiveFailure(ModelContent version, boolean fallbackAvailable) {
        notifications.report(version, fallbackAvailable
                ? ModelFailureNotificationAggregator.Outcome.FALLBACK
                : ModelFailureNotificationAggregator.Outcome.STOPPED);
    }

    public void reportActiveUse(ResourceRequest request) {
        var resolved = resolve(request);
        var texturePrefix = resolved.key().targetId() + "/"
                + resolved.key().selectedTexture() + "/";
        var animationPrefix = resolved.key().targetId() + "/";
        if (failures.hasMatching(resolved.entry().content(), ModelFailureRegistry.Stage.TEXTURE,
                resource -> resource.startsWith(texturePrefix))
                || failures.hasMatching(resolved.entry().content(), ModelFailureRegistry.Stage.ANIMATION,
                resource -> resource.startsWith(animationPrefix))) {
            notifications.report(resolved.entry().content(),
                    ModelFailureNotificationAggregator.Outcome.PARTIAL);
        }
    }

    public ClientAudioRuntime.SoundAccess resolveSound(SoundSource source)
            throws AssetLoadException {
        Objects.requireNonNull(source, "source");
        requireAvailable();
        var entry = catalogs.snapshot().find(
                source.representation().modelId()).orElseThrow(() ->
                AssetLoadException.access("Model audio is no longer accessible"));
        if (!entry.content().representation().identity().equals(
                source.representation())) {
            throw AssetLoadException.access(
                    "Model audio representation is no longer current");
        }
        var context = currentWorkContext();
        return new ClientAudioRuntime.SoundAccess(
                contentStore.exact(entry.content()), context.fetcher());
    }

    private CompletableFuture<ModelRenderTargetLoader.LoadResult> load(
            BooleanSupplier cancelled, ResolvedResource resolved,
            RemoteChunkFetcher fetcher, Executor executor) {
        var entry = resolved.entry();
        var key = resolved.key();
        var content = contentStore.exact(entry.content());
        var startedAt = System.nanoTime();
        if (content instanceof RemoteModelContent remote) {
            return remote.loadRenderTarget(
                    cancelled, key.targetId(), key.selectedTexture(), fetcher, executor,
                    prepared -> traceLoad(loader.load(cancelled, prepared, key, false,
                                    resourceFailures(entry.content(), entry)), startedAt,
                            entry.modelHash(), catalogs.displayPath(entry.modelHash()),
                            key.targetId(), key.selectedTexture(),
                            entry.origin().name().toLowerCase(Locale.ROOT)))
                    .handle((outcome, failure) -> {
                if (failure != null) {
                    var cause = unwrap(failure);
                    if (cause instanceof Error fatal) throw fatal;
                    if (!(cause instanceof AssetLoadException)
                            && !(cause instanceof CancellationException)) {
                        cause = AssetLoadException.content(
                                "Failed to prepare remote model activation", cause);
                    }
                    return ModelRenderTargetLoader.failure(cause);
                }
                return outcome;
            });
        }
        return CompletableFuture.supplyAsync(() -> traceLoad(
                loader.load(cancelled, content, key, false,
                        resourceFailures(entry.content(), entry)),
                startedAt,
                entry.modelHash(), catalogs.displayPath(entry.modelHash()),
                key.targetId(), key.selectedTexture(),
                entry.origin().name().toLowerCase(Locale.ROOT)), executor);
    }

    private CompletableFuture<ModelRenderTargetLoader.LoadResult> loadOffline(
            BooleanSupplier cancelled, ResolvedResource resolved,
            RemoteModelContent remote, Executor executor) {
        return loadOffline(cancelled, resolved, remote, executor, false);
    }

    private CompletableFuture<ModelRenderTargetLoader.LoadResult> loadOffline(
            BooleanSupplier cancelled, ResolvedResource resolved,
            RemoteModelContent remote, Executor executor, boolean cacheOnly) {
        return CompletableFuture.supplyAsync(() -> {
            var cached = remote.openCached(cancelled);
            if (cached.isEmpty()) {
                var unavailable = cancelled.getAsBoolean()
                        ? new CancellationException("Offline model load was cancelled")
                        : AssetLoadException.access(
                                "Remote model is not fully cached");
                return new ModelRenderTargetLoader.LoadResult.Failed(
                        new ResourceFailure(ResourceFailure.Kind.TRANSIENT, unavailable));
            }
            var outcome = loader.load(cancelled, cached.orElseThrow(), resolved.key(), false,
                    cacheOnly,
                    ModelResourceFailures.none());
            return outcome instanceof ModelRenderTargetLoader.LoadResult.Failed failed
                    ? new ModelRenderTargetLoader.LoadResult.Failed(new ResourceFailure(
                    ResourceFailure.Kind.TRANSIENT, failed.failure().cause()))
                    : outcome;
        }, executor);
    }

    private CompletableFuture<Void> initializeDefault(
            ClientCatalogManager.LocalCatalogState state) {
        var startedAt = System.nanoTime();
        var defaultHandle = state.models().values().stream().filter(this::isDefault).findFirst()
                .orElseThrow(() -> new IllegalStateException("Builtin default model was not found"));
        var defaultLoads = defaultHandle.view().getRenderTargets().stream()
                .flatMap(target -> target.getTextureNames().stream()
                        .map(texture -> loadDefaultTarget(defaultHandle, target.id(), texture)))
                .toList();
        return CompletableFuture.allOf(defaultLoads.toArray(CompletableFuture[]::new))
                .thenRun(() -> {
                    var loaded = defaultLoads.stream()
                            .map(CompletableFuture::join)
                            .toList();
                    var publication = requiredDefaultPublication(defaultHandle, loaded);
                    publishRequiredDefault(publication);
                    var elapsed = Duration.ofNanos(
                            System.nanoTime() - startedAt).toMillis();
                    var memory = RuntimeMemorySnapshot.capture();
                    Kinetic.LOGGER.info(
                            "Finished builtin default model initialization targets={} elapsedMs={} "
                                    + "heapUsedMb={} heapCommittedMb={} heapMaxMb={} "
                                    + "directBufferUsedMb={} mappedBufferUsedMb={} "
                                    + "gcCollections={} gcTimeMs={}",
                            loaded.size(), elapsed, memory.heapUsedMb(), memory.heapCommittedMb(),
                            memory.heapMaxMb(), memory.directBufferUsedMb(), memory.mappedBufferUsedMb(),
                            memory.gcCollections(), memory.gcTimeMs());
                    scheduleDefaultAnimationPrewarm(publication.animations());
                });
    }

    private RequiredDefaultPublication requiredDefaultPublication(
            ManagedContainer handle, List<DefaultTargetLoad> loaded) {
        var selected = loaded.stream()
                .filter(load -> load.targetId().equals(RenderTargetIds.PLAYER))
                .filter(load -> load.texture().equals(resolveEffectiveKey(
                        handle.representation().view().getManifest(),
                        request(handle.representation().modelId(),
                                load.targetId(), "")).selectedTexture()))
                .findFirst().orElseThrow(() -> new IllegalStateException(
                        "Builtin default model contains no player render target"));
        var animations = new LinkedHashMap<String, AnimationStore>();
        for (var load : loaded) {
            collectDefaultAnimations(handle, load.targetId(), load.renderTarget(), animations);
        }
        return new RequiredDefaultPublication(selected.renderTarget(), Map.copyOf(animations));
    }

    private synchronized void publishRequiredDefault(RequiredDefaultPublication publication) {
        if (closed) {
            throw new CancellationException("Render-target manager was closed");
        }
        defaultAnimations.publishAll(publication.animations());
        defaultRenderTarget = publication.selectedTarget();
    }

    private void scheduleDefaultAnimationPrewarm(Map<String, AnimationStore> animations) {
        var main = animations.get("player/main");
        var firstPerson = animations.get("player/first-person");
        try {
            var scheduled = workers.schedule(() -> {
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    defaultAnimationPrewarm = null;
                }
                try {
                    if (main != null) {
                        main.prewarm(DEFAULT_ANIMATION_PREWARM);
                    }
                    if (firstPerson != null) {
                        firstPerson.prewarm(FIRST_PERSON_ANIMATION_PREWARM);
                    }
                } catch (IllegalStateException closedStore) {
                    // Target teardown may race the delayed task after the synchronized gate.
                    Kinetic.LOGGER.debug("Default animation prewarm skipped after target close", closedStore);
                }
            }, ANIMATION_PREWARM_DELAY.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            synchronized (this) {
                if (closed) {
                    scheduled.cancel(false);
                } else {
                    defaultAnimationPrewarm = scheduled;
                }
            }
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            Kinetic.LOGGER.debug("Default animation prewarm was rejected", rejected);
        }
    }

    private CompletableFuture<DefaultTargetLoad> loadDefaultTarget(
            ManagedContainer handle, String targetId, String texture) {
        return loadRequiredBuiltinTarget(handle, targetId, texture)
                .thenApply(lease -> new DefaultTargetLoad(
                        targetId, texture, readyTarget(lease), lease));
    }

    private CompletableFuture<ResourceLease> loadRequiredBuiltinTarget(
            ManagedContainer handle, String targetId, String texture) {
        var entry = catalogs.snapshot().find(handle.representation().modelId()).orElseThrow();
        var request = request(handle.representation().modelId(), targetId, texture);
        var key = resolveEffectiveKey(handle.representation().view().getManifest(), request);
        var content = contentStore.exact(entry.content());
        var startedAt = System.nanoTime();
        var lease = renderTargets.getOrStartRequired(request, content, key,
                cancelled -> traceLoad(loader.load(
                                cancelled, content, key, true,
                                ModelResourceFailures.none()),
                        startedAt, handle.representation().modelId(),
                        handle.location().path().value(), targetId, texture,
                        CatalogRootKind.BUILTIN.namespace()),
                this::isCurrent, workers, hostExecutor);
        leaseOwnership.addRequired(lease);
        return renderTargets.terminal(lease).thenApply(result -> {
            if (result instanceof AcquireResult.Ready) {
                return lease;
            }
            leaseOwnership.removeRequired(lease);
            if (result instanceof AcquireResult.Failed failed) {
                throw new CompletionException(failed.failure().cause());
            }
            throw new IllegalStateException(
                    "Required resource load completed without a terminal result");
        });
    }

    private static void collectDefaultAnimations(
            ManagedContainer handle, String targetId, ModelRenderTarget renderTarget,
            Map<String, AnimationStore> animations) {
        var target = handle.view().requireRenderTarget(targetId).descriptor();
        var player = renderTarget.playerResources();
        if (player != null) {
            collectDefaultAnimation(animations, DefaultAnimationKey.domain(target, "main"),
                    player.animations());
            collectDefaultAnimation(animations, DefaultAnimationKey.domain(target, "fp_arm"),
                    player.fpArmAnimations());
            return;
        }
        var projectile = renderTarget.projectileResources();
        if (projectile != null) {
            collectDefaultAnimation(animations, DefaultAnimationKey.domain(target, "main"),
                    projectile.animations());
            return;
        }
        var vehicle = renderTarget.vehicleResources();
        if (vehicle != null) {
            collectDefaultAnimation(animations, DefaultAnimationKey.domain(target, "main"),
                    vehicle.animations());
        }
    }

    private static void collectDefaultAnimation(
            Map<String, AnimationStore> animations, String domain, AnimationStore store) {
        var previous = animations.putIfAbsent(domain, store);
        if (previous != null && previous != store
                && !previous.keySet().equals(store.keySet())) {
            throw new IllegalStateException("Conflicting default animation domain: " + domain);
        }
    }

    private static ModelRenderTargetLoader.LoadResult traceLoad(
            ModelRenderTargetLoader.LoadResult result, long startedAt,
            Hash256 hash, String path,
            String targetId, String texture, String source) {
        var elapsed = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
        if (result instanceof ModelRenderTargetLoader.LoadResult.Ready) {
            Kinetic.LOGGER.debug(
                    "Loaded model render target hash={} path={} target={} texture={} source={} elapsedMs={}",
                    hash, path, targetId, texture, source, elapsed);
        } else if (result instanceof ModelRenderTargetLoader.LoadResult.Failed failed) {
            var cause = failed.failure().cause();
            if (!(cause instanceof CancellationException)) {
                Kinetic.LOGGER.debug(
                        "Failed to load model render target hash={} path={} target={} texture={} source={} elapsedMs={}",
                        hash, path, targetId, texture, source, elapsed, cause);
            }
        }
        return result;
    }

    private record DefaultTargetLoad(String targetId, String texture,
                                     ModelRenderTarget renderTarget,
                                     ResourceLease lease) {
    }

    private record RequiredDefaultPublication(
            ModelRenderTarget selectedTarget, Map<String, AnimationStore> animations) {
    }

    private static Throwable unwrap(Throwable error) {
        var current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private ModelResourceFailures resourceFailures(ModelContent content,
                                                    ClientCatalogEntry entry) {
        return new ModelResourceFailures() {
            @Override
            public ModelResourceFailureGate texture(
                    String resource) {
                return gate(ModelFailureRegistry.Stage.TEXTURE, resource);
            }

            @Override
            public ModelResourceFailureGate animation(
                    String resource) {
                return gate(ModelFailureRegistry.Stage.ANIMATION, resource);
            }

            private ModelResourceFailureGate gate(
                    ModelFailureRegistry.Stage stage, String resource) {
                return failures.gate(content, stage, resource,
                        error -> resourceFailed(entry, stage, resource, error));
            }
        };
    }

    private void resourceFailed(ClientCatalogEntry entry,
                                ModelFailureRegistry.Stage stage, String resource,
                                Throwable error) {
        Kinetic.LOGGER.debug(
                "Model lazy resource failed hash={} path={} stage={} resource={}",
                entry.modelHash(), catalogs.displayPath(entry.modelHash()), stage, resource, error);
    }

    private ResourceLease getOrStart(ResourceRequest request, ResolvedResource resolved,
                                     Object workOwner, RemoteChunkFetcher fetcher) {
        var content = contentStore.exact(resolved.entry().content());
        return renderTargets.getOrStart(request, content,
                resolved.key(),
                cancelled -> load(cancelled, resolved, fetcher, workers),
                this::isCurrent, workOwner);
    }

    private synchronized WorkContext currentWorkContext() {
        return sessionOwner == null
                ? new WorkContext(workers, null)
                : new WorkContext(sessionOwner, sessionOwner.remoteFetcher);
    }

    private ResolvedResource resolve(ResourceRequest request) {
        if (!bakeProfile.equals(request.bakeProfile())) {
            throw new IllegalArgumentException("Unsupported bake profile: " + request.bakeProfile().key());
        }
        var entry = catalogs.snapshot().find(request.modelId()).orElseThrow(() ->
                new IllegalArgumentException("Unknown model id: " + request.modelId()));
        return new ResolvedResource(entry, resolveEffectiveKey(
                entry.displayRepresentation().view().getManifest(), request));
    }

    private boolean isCurrent(ModelFileIdentity identity, RenderTargetKey key,
                              ResourceRequest request) {
        if (!bakeProfile.equals(request.bakeProfile())) {
            return false;
        }
        var entry = catalogs.snapshot().find(request.modelId()).orElse(null);
        if (entry == null
                || !entry.content().representation().identity().equals(identity)) {
            return false;
        }
        try {
            return key.equals(resolveEffectiveKey(
                    entry.displayRepresentation().view().getManifest(), request));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static ModelRenderTarget readyTarget(ResourceLease lease) {
        if (lease.poll() instanceof AcquireResult.Ready ready) {
            return ready.target();
        }
        throw new IllegalStateException("Resource lease is not ready");
    }

    public static RenderTargetKey resolveEffectiveKey(
            Manifest manifest, ResourceRequest request) {
        var target = ModelManifestLookup.target(manifest, request.targetId());
        var requested = request.requestedTexture();
        if (requested != null && !requested.isBlank()
                && containsTexture(target, requested)) {
            return new RenderTargetKey(request.targetId(), requested, request.bakeProfile());
        }
        var configured = manifest.info().settings().defaultTexture()
                .orElse("");
        if (!configured.isBlank() && containsTexture(target, configured)) {
            return new RenderTargetKey(request.targetId(), configured,
                    request.bakeProfile());
        }
        for (var texture : target.textures().object2ObjectEntrySet()) {
            return new RenderTargetKey(request.targetId(), texture.getKey(),
                    request.bakeProfile());
        }
        throw new IllegalArgumentException(
                "Render target has no texture: " + request.targetId());
    }

    private static boolean containsTexture(
            RenderTarget target, String name) {
        for (var texture : target.textures().object2ObjectEntrySet()) {
            if (texture.getKey().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private boolean isDefault(ManagedContainer handle) {
        return handle.location().rootKind() == CatalogRootKind.BUILTIN
                && handle.location().path().equals(BuiltinModelIndex.INTRINSIC_DEFAULT_PATH);
    }

    private void requireAvailable() {
        var initialization = defaultInitialization;
        if (initialization == null || !initialization.isDone()
                || initialization.isCompletedExceptionally()) {
            throw new IllegalStateException("Builtin default resources are not ready");
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            defaultRenderTarget = null;
        }
        java.util.concurrent.ScheduledFuture<?> prewarm;
        synchronized (this) {
            prewarm = defaultAnimationPrewarm;
            defaultAnimationPrewarm = null;
        }
        if (prewarm != null) {
            prewarm.cancel(false);
        }
        var sampler = startupMemorySampler;
        startupMemorySampler = null;
        if (sampler != null) {
            sampler.close();
        }
        leaseOwnership.close();
        defaultAnimations.clear();
        notifications.close();
        renderTargets.close();
        failures.clear();
    }

    private record ResolvedResource(ClientCatalogEntry entry, RenderTargetKey key) {
    }

    private record WorkContext(Object owner, RemoteChunkFetcher fetcher) {
    }

    /** Linearizes cancellation, terminal disposition and lease ownership transfer. */
    public static final class ReadyAcquisition {
        private final ResourceRequest request;
        private final ResourceLease lease;
        private final CompletableFuture<ResourceLease> result = new CompletableFuture<>();
        private boolean ownsLease = true;

        public ReadyAcquisition(ResourceRequest request, ResourceLease lease,
                         CompletableFuture<AcquireResult> terminal) {
            this.request = Objects.requireNonNull(request, "request");
            this.lease = Objects.requireNonNull(lease, "lease");
            Objects.requireNonNull(terminal, "terminal");
            terminal.whenComplete(this::settle);
        }

        public CompletionStage<ResourceLease> result() {
            return result.minimalCompletionStage();
        }

        public synchronized void cancel() {
            if (!ownsLease) {
                return;
            }
            ownsLease = false;
            var failure = cancelLease(new CancellationException(
                    "Render-target acquisition was cancelled"));
            result.completeExceptionally(failure);
        }

        private synchronized void settle(AcquireResult outcome, Throwable failure) {
            if (!ownsLease) {
                return;
            }
            ownsLease = false;
            if (failure != null) {
                result.completeExceptionally(closeLease(unwrap(failure)));
                return;
            }
            if (outcome instanceof AcquireResult.Ready) {
                try {
                    if (lease.isCurrent(request)) {
                        if (!result.complete(lease)) {
                            var rejection = closeLease(null);
                            if (rejection != null) {
                                Kinetic.LOGGER.warn(
                                        "Failed to close a rejected render-target lease",
                                        rejection);
                            }
                        }
                        return;
                    }
                } catch (Throwable currentFailure) {
                    result.completeExceptionally(closeLease(currentFailure));
                    return;
                }
            }
            var cause = outcome instanceof AcquireResult.Failed failed
                    ? failed.failure().cause()
                    : new CancellationException("Model render target was no longer current");
            result.completeExceptionally(closeLease(cause));
        }

        private Throwable cancelLease(Throwable failure) {
            try {
                lease.cancelPending();
            } catch (Throwable closeFailure) {
                return append(failure, closeFailure);
            }
            return failure;
        }

        private Throwable closeLease(Throwable failure) {
            try {
                lease.close();
            } catch (Throwable closeFailure) {
                return append(failure, closeFailure);
            }
            return failure;
        }

        private static Throwable append(Throwable failure, Throwable next) {
            if (failure == null) {
                return next;
            }
            if (failure != next) {
                failure.addSuppressed(next);
            }
            return failure;
        }
    }

    private static final class SessionOwner {
        private RemoteChunkFetcher remoteFetcher;
    }
}
