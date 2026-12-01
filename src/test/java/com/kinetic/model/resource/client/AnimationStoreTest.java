package com.kinetic.model.resource.client;

import com.kinetic.geckolib3.core.builder.Animation;
import com.kinetic.geckolib3.core.builder.LoopType;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnimationStoreTest {
    @Test
    void loadsAndBindsOnlyTheFirstRequestedAnimation() {
        var loads = new HashMap<String, Integer>();
        var binds = new HashMap<String, Integer>();
        var store = AnimationStore.lazy(List.of("walk", "idle"), name -> {
            loads.merge(name, 1, Integer::sum);
            return com.kinetic.proto.mixel.asset.model.data.Animation
                    .newBuilder()
                    .setName(name)
                    .setLength(0)
                    .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_PLAY_ONCE)
                    .build();
        }, source -> {
            binds.merge(source.name(), 1, Integer::sum);
            return animation(source.name());
        });

        assertEquals(AnimationStore.State.UNLOADED, store.state("walk"));
        assertEquals(AnimationStore.State.UNLOADED, store.state("idle"));
        assertFalse(store.hasFailures());

        var walk = store.get("walk");

        assertEquals("walk", walk.name);
        assertEquals(1, loads.get("walk"));
        assertEquals(1, binds.get("walk"));
        assertNull(loads.get("idle"));
        assertNull(binds.get("idle"));
        assertEquals(AnimationStore.State.READY, store.state("walk"));
        assertEquals(AnimationStore.State.UNLOADED, store.state("idle"));
        assertSame(walk, store.get("walk"));
        assertEquals(1, loads.get("walk"));
    }

    @Test
    void releasedSourceDropsBoundProtosAndKeepsTheRestLoadable() {
        // 默认动画以 proto 常驻；绑定成功后必须能把对应原文丢掉，
        // 否则"惰性绑定"省下的内存会以另一份形式继续占着。未请求条目由 close() 清理。
        var protos = new java.util.LinkedHashMap<String,
                com.kinetic.proto.mixel.asset.model.data.Animation>();
        for (var name : List.of("walk", "idle")) {
            protos.put(name, com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                    .setName(name).setLength(0)
                    .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                    .build());
        }
        var store = AnimationStore.lazy(protos.keySet(), new AnimationStore.AnimationSource() {
            @Override
            public com.kinetic.proto.mixel.asset.model.data.Animation load(String name) {
                return protos.get(name);
            }

            @Override
            public void release(String name) {
                protos.remove(name);
            }
        }, source -> animation(source.name()));

        assertEquals("walk", store.get("walk").name);
        assertEquals(List.of("idle"), List.copyOf(protos.keySet()),
                "绑定完成后只剩还没被取用的动画");
        assertEquals("idle", store.get("idle").name);
        assertTrue(protos.isEmpty(), "全部绑定后不应再保留任何 proto");
        assertEquals(AnimationStore.State.READY, store.state("walk"));
        assertSame(store.get("walk"), store.get("walk"), "释放原文不影响已绑定结果");
    }

    @Test
    void closeReleasesUnrequestedProtosAndIsIdempotent() {
        var protos = new java.util.LinkedHashMap<String,
                com.kinetic.proto.mixel.asset.model.data.Animation>();
        for (var name : List.of("walk", "idle")) {
            protos.put(name, com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                    .setName(name).setLength(0)
                    .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                    .build());
        }
        var releases = new java.util.ArrayList<String>();
        var store = AnimationStore.lazy(protos.keySet(), new AnimationStore.AnimationSource() {
            @Override
            public com.kinetic.proto.mixel.asset.model.data.Animation load(String name) {
                return protos.get(name);
            }

            @Override
            public void release(String name) {
                releases.add(name);
                protos.remove(name);
            }
        }, source -> animation(source.name()));

        store.get("walk");
        store.close();
        store.close();

        assertTrue(protos.isEmpty(), "关闭 store 必须释放未请求的 proto");
        assertEquals(Set.of("walk", "idle"), Set.copyOf(releases),
                "已绑定和未请求条目各释放一次");
        assertEquals(2, releases.size(), "close 必须幂等，不得重复释放");
        assertThrows(IllegalStateException.class, () -> store.get("idle"));
    }

    @Test
    void sourceReleaseFailureKeepsBoundAnimationReadyAndCloseRetriesIt() {
        var proto = com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                .setName("walk").setLength(0)
                .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                .build();
        var releases = new AtomicInteger();
        var source = new AnimationStore.AnimationSource() {
            @Override
            public com.kinetic.proto.mixel.asset.model.data.Animation load(String name) {
                return proto;
            }

            @Override
            public void release(String name) {
                if (releases.incrementAndGet() == 1) {
                    throw new IllegalStateException("temporary release failure");
                }
            }
        };
        var store = AnimationStore.lazy(List.of("walk"), source,
                value -> animation(value.name()));

        var bound = store.get("walk");
        assertSame(bound, store.get("walk"));
        assertEquals(AnimationStore.State.READY, store.state("walk"));
        assertEquals(1, releases.get());

        store.close();
        assertEquals(2, releases.get(), "close 应重试未确认释放的 source entry");
    }

    @Test
    void closeAttemptsEveryReleaseAndClearsStoreWhenOneReleaseFails() {
        var releases = new java.util.ArrayList<String>();
        var brokenReleaseAttempts = new AtomicInteger();
        var source = new AnimationStore.AnimationSource() {
            @Override
            public com.kinetic.proto.mixel.asset.model.data.Animation load(String name) {
                return com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                        .setName(name).setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                        .build();
            }

            @Override
            public void release(String name) {
                releases.add(name);
                if (name.equals("broken") && brokenReleaseAttempts.incrementAndGet() == 1) {
                    throw new IllegalStateException("release failed");
                }
            }
        };
        var store = AnimationStore.lazy(List.of("broken", "idle"), source,
                value -> animation(value.name()));

        var error = assertThrows(IllegalStateException.class, store::close);
        assertEquals("Failed to release animation source entries", error.getMessage());
        assertEquals(Set.of("broken", "idle"), Set.copyOf(releases));
        assertThrows(IllegalStateException.class, () -> store.get("idle"));
        store.close();
        assertEquals(3, releases.size(), "第二次 close 只重试未释放项");
    }

    @Test
    void repeatedCloseRetriesOnlyPendingReleaseUntilItSucceeds() {
        var releases = new java.util.ArrayList<String>();
        var attempts = new AtomicInteger();
        var tracked = AnimationStore.lazy(List.of("broken", "healthy"),
                new AnimationStore.AnimationSource() {
                    @Override
                    public com.kinetic.proto.mixel.asset.model.data.Animation load(String name) {
                        return com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                                .setName(name).setLength(0)
                                .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                                .build();
                    }

                    @Override
                    public void release(String name) {
                        releases.add(name);
                        if (name.equals("broken") && attempts.incrementAndGet() < 3) {
                            throw new IllegalStateException("transient release failure");
                        }
                    }
                }, source -> animation(source.name()));

        assertThrows(IllegalStateException.class, tracked::close);
        assertThrows(IllegalStateException.class, tracked::close);
        tracked.close();

        assertEquals(4, releases.size());
        assertEquals(3, releases.stream().filter("broken"::equals).count());
        assertEquals(1, releases.stream().filter("healthy"::equals).count());
    }

    @Test
    void prewarmDeduplicatesNamesAndDoesNotExpandBeyondRequestedSet() {
        var binds = new HashMap<String, Integer>();
        var store = AnimationStore.lazy(List.of("walk", "idle", "run"),
                name -> com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                        .setName(name).setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                        .build(),
                source -> {
                    binds.merge(source.name(), 1, Integer::sum);
                    return animation(source.name());
                });
        var tasks = new java.util.ArrayList<Runnable>();
        store.prewarm(List.of("walk", "walk", "idle", "unknown"), tasks::add);

        assertEquals(2, tasks.size(), "Prewarm should schedule known names once and skip unknown names");
        tasks.forEach(Runnable::run);
        assertEquals(Map.of("walk", 1, "idle", 1), binds);
        assertEquals(AnimationStore.State.UNLOADED, store.state("run"));
        store.close();
    }

    @Test
    void asyncRequestIsSingleFlightAndDoesNotBindTheCaller() {
        var binds = new AtomicInteger();
        var store = AnimationStore.lazy(List.of("walk"),
                name -> com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                        .setName(name).setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                        .build(),
                source -> {
                    binds.incrementAndGet();
                    return animation(source.name());
                });
        var tasks = new java.util.ArrayList<Runnable>();

        assertNull(store.request("walk", tasks::add));
        assertTrue(store.isRequestPending("walk"));
        assertEquals(1, tasks.size());
        assertNull(store.request("walk", tasks::add));
        assertEquals(1, tasks.size(), "same animation must have one in-flight bind");

        tasks.remove(0).run();
        assertEquals(AnimationStore.State.READY, store.state("walk"));
        assertFalse(store.isRequestPending("walk"));
        assertSame(store.get("walk"), store.request("walk", tasks::add));
        assertEquals(1, binds.get());
        store.close();
    }

    @Test
    void failedLocalNameIsNotReportedAsPlayableWithoutFallback() {
        var store = AnimationStore.lazy(List.of("broken"),
                name -> com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                        .setName(name).setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                        .build(),
                ignored -> {
                    throw new IOException("bind failed");
                });

        assertNull(store.get("broken"));
        assertEquals(AnimationStore.State.FAILED, store.state("broken"));
        assertFalse(store.hasName("broken"));
        assertFalse(store.containsKey("broken"));
        store.close();
    }

    @Test
    void renderThreadCloseRetriesAReleaseFailureAsynchronously() throws Exception {
        var attempts = new AtomicInteger();
        var retryCompleted = new CountDownLatch(1);
        var source = new AnimationStore.AnimationSource() {
            @Override
            public com.kinetic.proto.mixel.asset.model.data.Animation load(String name) {
                return com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                        .setName(name).setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                        .build();
            }

            @Override
            public void release(String name) {
                if (attempts.incrementAndGet() == 1) {
                    throw new IllegalStateException("temporary release failure");
                }
                retryCompleted.countDown();
            }
        };
        var store = AnimationStore.lazy(List.of("walk"), source, ignored -> animation("walk"));

        assertThrows(IllegalStateException.class, store::closeForRenderThread);
        assertTrue(retryCompleted.await(2, TimeUnit.SECONDS));
        assertEquals(2, attempts.get());
    }

    @Test
    void synchronousCloseWaitsForActiveAsyncLoadWithoutDeadlocking() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = AnimationStore.lazy(List.of("walk"), name -> {
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("test timed out waiting for close");
                }
            } catch (InterruptedException interruption) {
                Thread.currentThread().interrupt();
                throw new IOException("test load interrupted", interruption);
            }
            return com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                    .setName(name).setLength(0)
                    .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                    .build();
        }, source -> animation(source.name()));
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            assertNull(store.request("walk", executor));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var closing = java.util.concurrent.CompletableFuture.runAsync(store::close);
            Thread.sleep(50L);
            assertFalse(closing.isDone(), "close must wait while the source load is active");
            release.countDown();
            closing.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.shutdownNow();
            store.closeAsync();
        }
    }

    @Test
    void concurrentReadersBindEachAnimationExactlyOnce() throws Exception {
        var binds = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        var store = AnimationStore.lazy(List.of("walk", "idle", "run", "jump"),
                name -> com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                        .setName(name).setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                        .build(),
                source -> {
                    binds.computeIfAbsent(source.name(), ignored -> new AtomicInteger())
                            .incrementAndGet();
                    return animation(source.name());
                });
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Callable<Animation>>();
            for (int i = 0; i < 200; i++) {
                var name = List.of("walk", "idle", "run", "jump").get(i % 4);
                tasks.add(() -> store.get(name));
            }
            var results = pool.invokeAll(tasks);
            for (var result : results) {
                assertNotNull(result.get());
            }
        } finally {
            pool.shutdownNow();
        }
        for (var entry : binds.entrySet()) {
            assertEquals(1, entry.getValue().get(),
                    entry.getKey() + " 只能绑定一次");
        }
    }

    @Test
    void loadingOneAnimationDoesNotBlockAnUnrelatedName() throws Exception {
        var blocked = new CountDownLatch(1);
        var continueBlocked = new CountDownLatch(1);
        var store = AnimationStore.lazy(List.of("slow", "fast"), name ->
                com.kinetic.proto.mixel.asset.model.data.Animation.newBuilder()
                        .setName(name).setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_LOOP)
                        .build(), source -> {
                    if (source.name().equals("slow")) {
                        blocked.countDown();
                        if (!continueBlocked.await(5, TimeUnit.SECONDS)) {
                            throw new IOException("test timed out waiting to release slow animation");
                        }
                    }
                    return animation(source.name());
                });
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var slow = pool.submit(() -> store.get("slow"));
            assertTrue(blocked.await(5, TimeUnit.SECONDS));

            var fast = pool.submit(() -> store.get("fast"));
            assertNotNull(fast.get(1, TimeUnit.SECONDS),
                    "Unrelated first-use binding must not wait behind another animation");
            continueBlocked.countDown();
            assertNotNull(slow.get(5, TimeUnit.SECONDS));
        } finally {
            continueBlocked.countDown();
            pool.shutdownNow();
            store.close();
        }
    }

    @Test
    void bindFailureIsIsolatedToOneAnimation() {
        var loads = new HashMap<String, Integer>();
        var ready = animation("ready");
        var store = AnimationStore.lazy(List.of("ready", "broken"), name -> {
            loads.merge(name, 1, Integer::sum);
            return com.kinetic.proto.mixel.asset.model.data.Animation
                    .newBuilder()
                    .setName(name)
                    .setLength(0)
                    .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_PLAY_ONCE)
                    .build();
        }, source -> {
            if (source.name().equals("broken")) {
                throw new IOException("bind failed");
            }
            return ready;
        });

        assertSame(ready, store.get("ready"));
        assertNull(store.get("broken"));
        assertEquals(AnimationStore.State.READY, store.state("ready"));
        assertEquals(AnimationStore.State.FAILED, store.state("broken"));
        assertTrue(store.hasFailures());
        assertSame(ready, store.get("ready"));
        assertNull(store.get("broken"));
        assertEquals(1, loads.get("ready"));
        assertEquals(1, loads.get("broken"));
    }

    @Test
    void fallsBackWhenLocalNameIsAbsentOrPayloadIsMissing() {
        var fallbackAnimation = animation("shared");
        var fallbackOnly = animation("fallback-only");
        var fallback = AnimationStore.eager(Map.of(
                "shared", fallbackAnimation,
                "fallback-only", fallbackOnly));
        var store = AnimationStore.lazy(List.of("shared"),
                name -> null, ignored -> animation("unused"), fallback);

        assertSame(fallbackAnimation, store.get("shared"));
        assertSame(fallbackOnly, store.get("fallback-only"));
    }

    @Test
    void bindsPresentLocalAnimationBeforeUsingFallback() {
        var fallbackAnimation = animation("shared");
        var localAnimation = animation("shared");
        var fallback = AnimationStore.eager(Map.of("shared", fallbackAnimation));
        var store = AnimationStore.lazy(List.of("shared"),
                name -> com.kinetic.proto.mixel.asset.model.data.Animation
                        .newBuilder()
                        .setName(name)
                        .setLength(0)
                        .setLoop(com.kinetic.proto.mixel.asset.model.data.LoopType.LOOP_TYPE_PLAY_ONCE)
                        .build(),
                ignored -> localAnimation, fallback);

        assertSame(localAnimation, store.get("shared"));
    }

    @Test
    void failedAnimationFallsBackAndDoesNotRetry() {
        var fallbackAnimation = animation("shared");
        var fallback = AnimationStore.eager(Map.of("shared", fallbackAnimation));
        var loads = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var gate = new ModelResourceFailureGate() {
            @Override
            public Optional<Throwable> failure() {
                return Optional.ofNullable(failure.get());
            }

            @Override
            public void fail(Throwable cause) {
                failure.compareAndSet(null, cause);
            }
        };
        var store = AnimationStore.lazy(List.of("shared"), name -> {
            loads.incrementAndGet();
            throw new IOException("broken");
        }, ignored -> animation("unused"), fallback, ignored -> gate);

        assertSame(fallbackAnimation, store.get("shared"));
        assertSame(fallbackAnimation, store.get("shared"));
        assertEquals(1, loads.get());
        assertEquals(AnimationStore.State.FAILED, store.state("shared"));

        var reconstructed = AnimationStore.lazy(List.of("shared"), name -> {
            loads.incrementAndGet();
            return null;
        }, ignored -> animation("unused"), fallback, ignored -> gate);
        assertSame(fallbackAnimation, reconstructed.get("shared"));
        assertEquals(1, loads.get());
    }

    private static Animation animation(String name) {
        return new Animation(name, 0, LoopType.PLAY_ONCE, null,
                List.of(), List.of(), List.of());
    }
}
