package com.kinetic.model.resource.client.render;

import com.kinetic.model.catalog.builtin.BuiltinModelIndex;
import com.kinetic.model.domain.Hash256;
import com.kinetic.model.resource.client.AnimationStore;
import com.kinetic.proto.mixel.asset.model.data.Animation;
import com.kinetic.proto.mixel.manifest.asset.RenderTarget;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Published only after a default target has fully bound its animations. */
public final class DefaultAnimationRuntime {
    private volatile Map<String, AnimationStore> stores = Map.of();
    private final CurrentAnimationValidator validator;
    private final PayloadCurrentAnimationValidator payloadValidator;

    public DefaultAnimationRuntime(BuiltinModelIndex contract) {
        this.validator = contract::requireCurrent;
        this.payloadValidator = contract::requireCurrent;
    }

    DefaultAnimationRuntime() {
        validator = (target, animationSet, animation) -> { };
        payloadValidator = (target, animationSet, name, hash) -> { };
    }

    public synchronized void publish(String domain, AnimationStore store) {
        publishAll(Map.of(domain, store));
    }

    public synchronized void publishAll(Map<String, AnimationStore> additions) {
        Objects.requireNonNull(additions, "additions");
        var next = new LinkedHashMap<>(stores);
        for (var entry : additions.entrySet()) {
            var domain = Objects.requireNonNull(entry.getKey(), "domain");
            var store = Objects.requireNonNull(entry.getValue(), "store");
            var previous = next.putIfAbsent(domain, store);
            if (previous != null && previous != store
                    && !previous.keySet().equals(store.keySet())) {
                throw new IllegalStateException(
                        "Conflicting default animation domain: " + domain);
            }
        }
        stores = Map.copyOf(next);
    }

    public AnimationStore fallback(String domain) {
        return stores.get(domain);
    }

    public void requireCurrent(RenderTarget target,
                               String animationSet,
                               Animation animation) throws IOException {
        validator.requireCurrent(target, animationSet, animation);
    }

    public void requireCurrent(RenderTarget target, String animationSet,
                               String animationName, byte[] serializedPayload) throws IOException {
        payloadValidator.requireCurrent(target, animationSet, animationName,
                com.kinetic.model.storage.ModelHashing.blake3(serializedPayload));
    }

    public synchronized void clear() {
        stores = Map.of();
    }

    @FunctionalInterface
    private interface CurrentAnimationValidator {
        void requireCurrent(RenderTarget target,
                            String animationSet,
                            Animation animation) throws IOException;
    }

    @FunctionalInterface
    private interface PayloadCurrentAnimationValidator {
        void requireCurrent(RenderTarget target, String animationSet,
                            String animationName, Hash256 payloadHash) throws IOException;
    }
}
