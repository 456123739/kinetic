package com.kinetic.model.resource.client;

import com.kinetic.Kinetic;
import com.kinetic.geckolib3.core.builder.Animation;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectSets;
import java.io.FileNotFoundException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Per-render-target animation ownership with local-first default fallback. */
public final class AnimationStore extends Object2ReferenceOpenHashMap<String, Animation>
        implements AutoCloseable {
    private static final ExecutorService REQUEST_EXECUTOR = new ThreadPoolExecutor(
            1, 2, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64), runnable -> {
                var thread = new Thread(runnable, "KINETIC Animation Loader");
                thread.setDaemon(true);
                thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private static final ExecutorService CLEANUP_EXECUTOR = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(), runnable -> {
                var thread = new Thread(runnable, "KINETIC Animation Cleanup");
                thread.setDaemon(true);
                thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    private final AnimationSource source;
    private final AnimationBinder binder;
    private final AnimationStore fallback;
    private final Function<String, ModelResourceFailureGate> failureGates;
    // 读路径（每帧每控制器一次）只看无锁的 slot；同一个动画名只允许一个绑定，
    // 不同动画名可以并行，避免后台预热一个动作时阻塞另一个动作的首次触发。
    private final Map<String, Slot> slots = new ConcurrentHashMap<>();
    private final Map<String, Object> loadLocks = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Animation>> asyncLoads = new ConcurrentHashMap<>();
    private final Map<String, Long> requestRetryAfterNanos = new ConcurrentHashMap<>();
    private final java.util.Set<String> pendingPrewarm =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> pendingSourceReleases = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> releasedSources = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> cleanupSourceNames =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Object sourceReleaseLock = new Object();
    private final java.util.concurrent.atomic.AtomicBoolean cleanupScheduled =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final Object lifecycleLock = new Object();
    private final Object mapLock = new Object();
    private int activeLoads;
    private volatile boolean closed;

    public AnimationStore() {
        this(null, null, null, ignored -> ModelResourceFailureGate.none());
    }

    private AnimationStore(AnimationSource source, AnimationBinder binder,
                           AnimationStore fallback,
                           Function<String, ModelResourceFailureGate> failureGates) {
        this.source = source;
        this.binder = binder;
        this.fallback = fallback;
        this.failureGates = failureGates;
    }

    public static AnimationStore lazy(Iterable<String> names,
                                      AnimationSource source,
                                      AnimationBinder binder) {
        return lazy(names, source, binder, null);
    }

    public static AnimationStore lazy(Iterable<String> names,
                                      AnimationSource source,
                                      AnimationBinder binder,
                                      AnimationStore fallback) {
        return lazy(names, source, binder, fallback,
                ignored -> ModelResourceFailureGate.none());
    }

    public static AnimationStore lazy(Iterable<String> names,
                                      AnimationSource source,
                                      AnimationBinder binder,
                                      AnimationStore fallback,
                                      Function<String, ModelResourceFailureGate> failureGates) {
        var result = new AnimationStore(Objects.requireNonNull(source, "source"),
                Objects.requireNonNull(binder, "binder"), fallback,
                Objects.requireNonNull(failureGates, "failureGates"));
        for (var name : names) {
            Objects.requireNonNull(name, "animation name");
            if (result.containsLocal(name)) {
                throw new IllegalArgumentException("Duplicate animation name: " + name);
            }
            result.put(name, null);
            result.slots.put(name, new Slot(State.UNLOADED, null));
        }
        return result;
    }

    public static AnimationStore eager(Map<String, Animation> animations) {
        var result = new AnimationStore();
        animations.forEach((name, animation) -> {
            var checkedName = Objects.requireNonNull(name, "animation name");
            var checkedAnimation = Objects.requireNonNull(animation, "animation");
            result.put(checkedName, checkedAnimation);
            result.slots.put(checkedName, new Slot(State.READY, checkedAnimation));
        });
        return result;
    }

    @Override
    public Animation get(Object key) {
        requireOpen();
        if (!(key instanceof String name)) {
            return fallback == null ? null : fallback.get(key);
        }
        var slot = slots.get(name);
        if (slot == null) {
            return fallback == null ? null : fallback.get(key);
        }
        // 已就绪（或本来就没有加载源）时完全无锁，避免所有玩家共享默认动画集时
        // 每帧每控制器都在同一个监视器上排队。兼容旧调用者，仍提供同步读取。
        if (slot.state() == State.READY || source == null) {
            return slot.animation();
        }
        return load(name);
    }

    /** Uses the bounded process-wide animation loader for render-path requests. */
    public Animation request(String name) {
        return request(name, REQUEST_EXECUTOR);
    }

    /**
     * Non-blocking render-path lookup. It starts at most one background load and returns
     * {@code null} while the animation is pending. Callers that use this method must retry
     * the same requested name on a later frame; it never treats pending as permanently absent.
     */
    public Animation request(String name, Executor executor) {
        Objects.requireNonNull(name, "animation name");
        Objects.requireNonNull(executor, "executor");
        requireOpen();
        var slot = slots.get(name);
        if (slot == null) {
            return fallback == null ? null : fallback.request(name, executor);
        }
        if (slot.state() == State.READY || source == null) {
            return slot.animation();
        }
        if (slot.state() == State.FAILED) {
            return fallback == null ? null : fallback.request(name, executor);
        }
        var retryAfter = requestRetryAfterNanos.get(name);
        if (retryAfter != null) {
            if (System.nanoTime() < retryAfter) {
                return null;
            }
            requestRetryAfterNanos.remove(name, retryAfter);
        }
        scheduleAsyncLoad(name, executor);
        return null;
    }

    /** Name-index lookup that never loads or binds an animation. */
    public boolean hasName(String name) {
        requireOpen();
        var slot = slots.get(name);
        if (slot != null) {
            return slot.state() != State.FAILED
                    || fallback != null && fallback.hasName(name);
        }
        return fallback != null && fallback.hasName(name);
    }

    /** Returns true while this name may still resolve through an asynchronous store. */
    public boolean isRequestPending(String name) {
        requireOpen();
        var slot = slots.get(name);
        if (slot != null) {
            return switch (slot.state()) {
                case UNLOADED -> true;
                case READY -> false;
                case FAILED -> fallback != null && fallback.isRequestPending(name);
            };
        }
        return fallback != null && fallback.isRequestPending(name);
    }

    private void scheduleAsyncLoad(String name, Executor executor) {
        if (asyncLoads.containsKey(name) || !pendingPrewarm.add(name)) {
            return;
        }
        var future = new CompletableFuture<Animation>();
        var prior = asyncLoads.putIfAbsent(name, future);
        if (prior != null) {
            pendingPrewarm.remove(name);
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    var value = load(name);
                    future.complete(value);
                } catch (Throwable failure) {
                    future.completeExceptionally(failure);
                } finally {
                    asyncLoads.remove(name, future);
                    pendingPrewarm.remove(name);
                }
            });
        } catch (RejectedExecutionException rejected) {
            asyncLoads.remove(name, future);
            pendingPrewarm.remove(name);
            requestRetryAfterNanos.put(name, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(100));
            Kinetic.LOGGER.debug("Animation request was rejected for {}", name, rejected);
        }
    }

    private Animation load(String name) {
        beginLoad();
        try {
            var lock = loadLocks.computeIfAbsent(name, ignored -> new Object());
            synchronized (lock) {
                if (closed) {
                    throw new IllegalStateException("Animation store is closed");
                }
                var slot = slots.get(name);
                if (slot == null) {
                    return fallback == null ? null : fallback.get(name);
                }
                if (slot.state() == State.READY || source == null) {
                    return slot.animation();
                }
                if (slot.state() == State.FAILED) {
                    return fallback == null ? null : fallback.get(name);
                }

                ModelResourceFailureGate failureGate = null;
                try {
                    failureGate = Objects.requireNonNull(failureGates.apply(name), "failure gate");
                    if (failureGate.failure().isPresent()) {
                        setFailed(name);
                        releaseSource(name);
                        return fallback == null ? null : fallback.get(name);
                    }
                    var proto = source.load(name);
                    if (proto == null) {
                        var missing = new FileNotFoundException(
                                "Baked animation payload is missing: " + name);
                        recordFailure(failureGate, missing);
                        markFailed(name, missing);
                        return fallback == null ? null : fallback.get(name);
                    }
                    var value = Objects.requireNonNull(binder.bind(proto), "bound animation");
                    synchronized (lifecycleLock) {
                        if (closed) {
                            throw new CancellationException("Animation store was closed");
                        }
                        synchronized (mapLock) {
                            super.put(name, value);
                        }
                        slots.put(name, new Slot(State.READY, value));
                    }
                    releaseSource(name);
                    return value;
                } catch (CancellationException cancellation) {
                    throw cancellation;
                } catch (Exception error) {
                    recordFailure(failureGate, error);
                    markFailed(name, error);
                    return fallback == null ? null : fallback.get(name);
                }
            }
        } finally {
            endLoad();
        }
    }

    private void markFailed(String name, Exception error) {
        setFailed(name);
        Kinetic.LOGGER.warn("Failed to load or bind animation {}; using fallback", name, error);
        releaseSource(name);
    }

    private void setFailed(String name) {
        synchronized (lifecycleLock) {
            if (!closed) {
                slots.put(name, new Slot(State.FAILED, null));
            }
        }
    }

    private static void recordFailure(ModelResourceFailureGate gate, Exception error) {
        if (gate == null) {
            return;
        }
        try {
            gate.fail(error);
        } catch (RuntimeException observerFailure) {
            error.addSuppressed(observerFailure);
        }
    }

    private void beginLoad() {
        synchronized (lifecycleLock) {
            if (closed) {
                throw new IllegalStateException("Animation store is closed");
            }
            activeLoads++;
        }
    }

    private void endLoad() {
        synchronized (lifecycleLock) {
            activeLoads--;
            if (activeLoads == 0) {
                lifecycleLock.notifyAll();
            }
        }
    }

    @Override
    public Animation getOrDefault(Object key, Animation defaultValue) {
        var value = get(key);
        return value == null ? defaultValue : value;
    }

    @Override
    public synchronized boolean containsKey(Object key) {
        requireOpen();
        if (!(key instanceof String name)) {
            return false;
        }
        return hasName(name);
    }

    private boolean containsLocal(Object key) {
        return slots.containsKey(key);
    }

    @Override
    public synchronized ObjectSet<String> keySet() {
        requireOpen();
        synchronized (mapLock) {
            if (fallback == null) {
                return ObjectSets.unmodifiable(new ObjectOpenHashSet<>(super.keySet()));
            }
            var names = new ObjectOpenHashSet<>(super.keySet());
            names.addAll(fallback.keySet());
            return ObjectSets.unmodifiable(names);
        }
    }

    public synchronized State state(String name) {
        requireOpen();
        var slot = slots.get(name);
        return slot == null ? null : slot.state();
    }

    public synchronized boolean hasFailures() {
        requireOpen();
        return slots.values().stream().anyMatch(slot -> slot.state() == State.FAILED);
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Animation store is closed");
        }
    }

    /** Loads a bounded hot set without blocking the caller or serializing unrelated animation names. */
    public void prewarm(Iterable<String> names, Executor executor) {
        Objects.requireNonNull(names, "names");
        Objects.requireNonNull(executor, "executor");
        var scheduled = new java.util.HashSet<String>();
        for (var name : names) {
            if (name == null || !scheduled.add(name) || !hasName(name)) {
                continue;
            }
            request(name, executor);
        }
    }

    /** Uses the bounded animation loader and never performs source I/O on the caller. */
    public void prewarm(Iterable<String> names) {
        prewarm(names, REQUEST_EXECUTOR);
    }

    private RuntimeException releaseSource(String name) {
        synchronized (sourceReleaseLock) {
            if (source == null || releasedSources.contains(name)) {
                return null;
            }
            pendingSourceReleases.add(name);
            try {
                source.release(name);
                pendingSourceReleases.remove(name);
                releasedSources.add(name);
                return null;
            } catch (RuntimeException error) {
                Kinetic.LOGGER.warn("Failed to release animation source entry {}", name, error);
                return error;
            }
        }
    }

    /** Detaches the store without waiting for an active source read or bind. */
    public void closeAsync() {
        closeInternal(false, false);
    }

    /**
     * Render-target destruction uses this mode on the render thread. It releases sources
     * synchronously when no bind is active (preserving the close contract), but defers cleanup
     * as soon as an active load could block the render thread.
     */
    public void closeForRenderThread() {
        closeInternal(false, true);
    }

    private void closeInternal(boolean waitForActiveLoads, boolean propagateImmediateFailure) {
        boolean interrupted = false;
        synchronized (lifecycleLock) {
            closed = true;
            cleanupSourceNames.addAll(slots.keySet());
            cleanupSourceNames.addAll(pendingSourceReleases);
            requestRetryAfterNanos.clear();
            slots.clear();
            loadLocks.clear();
        }
        asyncLoads.values().forEach(future -> future.completeExceptionally(
                new CancellationException("Animation store was closed")));
        synchronized (mapLock) {
            super.clear();
        }
        if (waitForActiveLoads) {
            synchronized (lifecycleLock) {
                while (activeLoads > 0) {
                    try {
                        lifecycleLock.wait();
                    } catch (InterruptedException interruption) {
                        interrupted = true;
                        break;
                    }
                }
            }
        }
        final boolean deferRelease;
        synchronized (lifecycleLock) {
            deferRelease = activeLoads > 0;
        }
        if (deferRelease) {
            scheduleCleanup();
        } else {
            var failure = releaseAllSources();
            if (failure != null) {
                if (waitForActiveLoads || propagateImmediateFailure) {
                    if (propagateImmediateFailure && !waitForActiveLoads) {
                        scheduleCleanup();
                    }
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    throw failure;
                }
                Kinetic.LOGGER.warn("Animation source release failed during nonblocking close", failure);
                scheduleCleanup();
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void scheduleCleanup() {
        if (!cleanupScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            CLEANUP_EXECUTOR.execute(() -> {
                boolean interrupted = false;
                synchronized (lifecycleLock) {
                    while (activeLoads > 0) {
                        try {
                            lifecycleLock.wait();
                        } catch (InterruptedException interruption) {
                            interrupted = true;
                            break;
                        }
                    }
                }
                if (interrupted) {
                    cleanupScheduled.set(false);
                    Thread.currentThread().interrupt();
                    Kinetic.LOGGER.debug("Animation cleanup interrupted before active loads finished");
                    return;
                }
                RuntimeException failure = null;
                for (var attempt = 0; attempt < 3; attempt++) {
                    failure = releaseAllSources();
                    if (failure == null) {
                        return;
                    }
                    try {
                        Thread.sleep(50L << attempt);
                    } catch (InterruptedException interruption) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                cleanupScheduled.set(false);
                Kinetic.LOGGER.warn("Could not release all closed animation source entries", failure);
            });
        } catch (RejectedExecutionException rejected) {
            // The store is already detached; a later owner shutdown can retry release.
            cleanupScheduled.set(false);
            Kinetic.LOGGER.debug("Animation cleanup was rejected", rejected);
        }
    }

    private RuntimeException releaseAllSources() {
        if (source == null) {
            return null;
        }
        var names = new java.util.HashSet<>(cleanupSourceNames);
        names.addAll(pendingSourceReleases);
        names.addAll(slots.keySet());
        RuntimeException failure = null;
        for (var name : names) {
            var error = releaseSource(name);
            if (error != null) {
                if (failure == null) {
                    failure = new IllegalStateException("Failed to release animation source entries");
                }
                failure.addSuppressed(error);
            }
        }
        if (failure == null) {
            cleanupSourceNames.clear();
            pendingSourceReleases.clear();
            releasedSources.clear();
        }
        return failure;
    }

    @Override
    public void close() {
        closeInternal(true, true);
    }

    @FunctionalInterface
    public interface AnimationSource {
        com.kinetic.proto.mixel.asset.model.data.Animation load(String animationName) throws Exception;

        /**
         * 绑定成功后释放该动画的原始 proto。
         *
         * <p>默认模型的 source 持有每条动画的紧凑 payload；只有真正绑定过的条目才会留下解析结果。
         * 成功绑定后就不再需要该条原文，可以整条丢掉。尚未请求的条目继续由 source 持有，直到
         * 所属 store 关闭；落盘缓存那种按需读文件的 source 是空实现。
         */
        default void release(String animationName) {
        }
    }

    @FunctionalInterface
    public interface AnimationBinder {
        Animation bind(com.kinetic.proto.mixel.asset.model.data.Animation animation) throws Exception;
    }

    public enum State {
        UNLOADED,
        READY,
        FAILED
    }

    private record Slot(State state, Animation animation) {
    }
}
