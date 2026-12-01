package com.kinetic.model.resource.client.render;

import com.kinetic.model.domain.Hash256;
import com.kinetic.model.resource.client.AnimationStore;
import com.kinetic.model.resource.client.ModelResourceFailureGate;
import com.kinetic.model.storage.AtomicSharedCache;
import com.kinetic.proto.mixel.asset.model.data.Animation;
import com.kinetic.proto.mixel.asset.model.data.AnimationFile;
import com.kinetic.proto.mixel.asset.model.data.LoopType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BakedAnimationCacheTest {
    @Test
    void allowsSameAnimationNameInDifferentAnimationSets() {
        var main = animationFile("main");
        var firstPerson = animationFile("fp_arm");

        assertEquals("parallel0", assertDoesNotThrow(() -> BakedAnimationCache.flatten(List.of(main)))
                .get(0).name());
        assertEquals("parallel0", assertDoesNotThrow(() -> BakedAnimationCache.flatten(List.of(firstPerson)))
                .get(0).name());
    }

    @Test
    void loadsDuplicateAnimationNameWithinOneAnimationSet(@TempDir Path temp) {
        var cacheRoot = temp.resolve("cache");
        var cache = new BakedAnimationCache(cacheRoot, new AtomicSharedCache(cacheRoot));

        try (var store = assertDoesNotThrow(() -> cache.loadOrBake(
                container(1), "player", "main", hash(2),
                List.of(animationFile("main"), animationFile("extra")), null,
                ignored -> ModelResourceFailureGate.none()))) {
            assertEquals(1, store.size());
            assertTrue(store.containsKey("parallel0"));
        }
    }

    @Test
    void residentBindingRetainsAllNamesAndBindsPayloadOnlyOnDemand() throws Exception {
        var original = Animation.newBuilder().setName("walk").setLength(1.0f)
                .setLoop(LoopType.LOOP_TYPE_LOOP).build();
        var animations = List.of(Map.entry("main", AnimationFile.newBuilder()
                .addAnimations(original).build()));
        var observed = new java.util.ArrayList<Animation>();
        var store = BakedAnimationCache.bindResident(animations,
                (source, bound) -> observed.add(source));
        try {
            assertEquals(List.of("walk"), store.keySet().stream().sorted().toList());
            assertEquals(AnimationStore.State.UNLOADED, store.state("walk"));
            assertTrue(observed.isEmpty());

            var bound = store.get("walk");

            assertEquals("walk", bound.name);
            assertEquals(AnimationStore.State.READY, store.state("walk"));
            assertEquals(1, observed.size());
            assertEquals("walk", observed.get(0).name());
            assertEquals(original.length(), observed.get(0).length(), 0.0001f);
        } finally {
            store.close();
        }
    }

    @Test
    void usesUnstableBakeCacheSuffixes() {
        assertEquals(".geo.kinetic-cache", BakedModelCache.CACHE_SUFFIX);
        assertEquals(".anim.kinetic-cache", BakedAnimationCache.CACHE_SUFFIX);
        assertEquals("renderer-0.2.0-unstable", BakedModelCache.CACHE_ABI);
        assertEquals("animation-0.3.0-unstable", BakedAnimationCache.CACHE_ABI);
    }

    @Test
    void preservesSourceOrderAndIncludesTargetAndSetInBakeInputHash(@TempDir Path temp)
            throws Exception {
        var first = animationFile("first", "walk", "idle");
        var second = animationFile("second", "jump");

        assertEquals(List.of("walk", "idle", "jump"),
                BakedAnimationCache.flatten(List.of(first, second)).stream()
                        .map(Animation::name).toList());

        var definitionHash = hash(1);
        var containerId = container(2);
        var main = BakedAnimationCache.bakeInputHash(
                containerId, definitionHash, "player", "main");
        assertNotEquals(main,
                BakedAnimationCache.bakeInputHash(
                        container(3), definitionHash, "player", "main"));
        assertNotEquals(main,
                BakedAnimationCache.bakeInputHash(
                        containerId, definitionHash, "vehicle", "main"));
        assertNotEquals(main,
                BakedAnimationCache.bakeInputHash(
                        containerId, definitionHash, "player", "fp_arm"));

        var cacheRoot = temp.resolve("cache");
        var cache = new BakedAnimationCache(cacheRoot, new AtomicSharedCache(cacheRoot));
        assertEquals(cacheRoot.resolve(BakedAnimationCache.CACHE_ABI)
                        .resolve(containerId.toString())
                        .resolve(main + BakedAnimationCache.CACHE_SUFFIX),
                cache.path(containerId, main));

        var emptyHash = BakedAnimationCache.bakeInputHash(
                containerId, definitionHash, "player", "empty");
        var empty = cache.loadOrBake(containerId, "player", "empty",
                definitionHash, List.of(), null,
                ignored -> ModelResourceFailureGate.none());
        assertTrue(empty.keySet().isEmpty());
        assertTrue(Files.isRegularFile(
                cache.path(containerId, emptyHash)));
    }

    @Test
    void geometryBakeHashAndPathIncludeContainerResourceTextureAndOptions(
            @TempDir Path temp) {
        var containerId = container(1);
        var textureHash = hash(2).bytes();
        var base = BakedModelCache.bakeHash(
                containerId, "player/main", textureHash);

        assertEquals(base, BakedModelCache.bakeHash(
                containerId, "player/main", textureHash));
        assertNotEquals(base, BakedModelCache.bakeHash(
                container(3), "player/main", textureHash));
        assertNotEquals(base, BakedModelCache.bakeHash(
                containerId, "player/arm", textureHash));
        assertNotEquals(base, BakedModelCache.bakeHash(
                containerId, "player/main", hash(4).bytes()));
        assertNotEquals(base, BakedModelCache.bakeHash(
                containerId, "player/main", textureHash,
                BakeConstants.CURRENT_RAW_UV_VERSION + 1, false, false, false));
        assertNotEquals(base, BakedModelCache.bakeHash(
                containerId, "player/main", textureHash,
                BakeConstants.CURRENT_RAW_UV_VERSION, true, false, false));
        assertNotEquals(base, BakedModelCache.bakeHash(
                containerId, "player/main", textureHash,
                BakeConstants.CURRENT_RAW_UV_VERSION, false, true, false));
        assertNotEquals(base, BakedModelCache.bakeHash(
                containerId, "player/main", textureHash,
                BakeConstants.CURRENT_RAW_UV_VERSION, false, false, true));

        var cacheRoot = temp.resolve("cache");
        var cache = new BakedModelCache(cacheRoot, new AtomicSharedCache(cacheRoot));
        assertEquals(containerId.toString(),
                cache.path(containerId, base).getParent().getFileName().toString());
        assertNotEquals(cache.path(containerId, base),
                cache.path(container(3), BakedModelCache.bakeHash(
                        container(3), "player/main", textureHash)));
    }

    private static Map.Entry<String, AnimationFile> animationFile(String key) {
        return animationFile(key, "parallel0");
    }

    private static Map.Entry<String, AnimationFile> animationFile(
            String key, String... names) {
        var file = AnimationFile.newBuilder();
        for (var name : names) {
            file.addAnimations(Animation.newBuilder()
                    .setName(name)
                    .setLength(0)
                    .setLoop(LoopType.LOOP_TYPE_PLAY_ONCE)
                    .build());
        }
        return Map.entry(key, file.build());
    }

    private static Hash256 hash(int value) {
        var bytes = new byte[Hash256.SIZE];
        Arrays.fill(bytes, (byte) value);
        return new Hash256(bytes);
    }

    private static Hash256 container(int value) {
        return hash(value);
    }
}
