package com.kinetic.model.resource.client;

import com.kinetic.Kinetic;
import com.kinetic.client.lang.LanguageManager;
import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.format.schema.model.views.ModelInfoView;
import com.kinetic.model.domain.Hash256;
import com.kinetic.util.CleanerUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

import java.lang.ref.Cleaner;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class ModelRenderTarget implements AutoCloseable {
    private final Hash256 modelHash;
    private final String renderTargetId;
    private final RenderTargetResources targetResources;
    private final CommonAsset assets;

    private final ModelInfoView modelInfo;
    private final CleanupState cleanupState;
    private final Cleaner.Cleanable cleanable;
    private volatile ResourceLocation textureId;

    public ModelRenderTarget(Hash256 modelHash, String renderTargetId, RenderTargetResources targetResources,
                             CommonAsset assets, ModelInfoView modelInfo) {
        this.modelHash = Objects.requireNonNull(modelHash, "modelHash");
        this.renderTargetId = Objects.requireNonNull(renderTargetId, "renderTargetId");
        this.targetResources = Objects.requireNonNull(targetResources, "targetResources");
        this.assets = Objects.requireNonNull(assets, "assets");
        this.modelInfo = Objects.requireNonNull(modelInfo, "modelInfo");
        cleanupState = new CleanupState(targetResources);
        cleanable = CleanerUtil.ref(this, cleanupState, CleanupState::clean);
    }

    public Hash256 modelHash() {
        return modelHash;
    }

    public String renderTargetId() {
        return renderTargetId;
    }

    public PlayerModelResources playerResources() {
        return targetResources instanceof PlayerModelResources player ? player : null;
    }

    public CommonAsset assets() {
        return assets;
    }

    public ProjectileModelResources projectileResources() {
        return targetResources instanceof ProjectileModelResources projectile ? projectile : null;
    }

    public VehicleModelResources vehicleResources() {
        return targetResources instanceof VehicleModelResources vehicle ? vehicle : null;
    }

    public ModelInfoView info() {
        return modelInfo;
    }

    public ResourceLocation textureId() {
        var current = textureId;
        if (current == null) {
            throw new IllegalStateException("Model render target is not published");
        }
        return current;
    }

    public void adoptTexture(ResourceLocation textureId, AutoCloseable binding) {
        Objects.requireNonNull(textureId, "textureId");
        synchronized (cleanupState) {
            cleanupState.adopt(binding);
            this.textureId = textureId;
        }
    }

    public String getDisplayName(String defaultName) {
        var info = modelInfo.getMetadata();
        if (info != null) {
            return LanguageManager.getI18n(this, "metadata.name", info.name());
        }
        return defaultName;
    }

    @Override
    public void close() {
        // Invoke the state directly so a rejected Minecraft executor remains retryable. The
        // Cleaner callback still observes the same state and becomes a no-op after success.
        cleanupState.clean();
    }

    private static final class CleanupState {
        private final RenderTargetResources targetResources;
        private final AtomicBoolean cleaned = new AtomicBoolean();
        private final AtomicReference<AutoCloseable> textureBinding = new AtomicReference<>();

        private CleanupState(RenderTargetResources targetResources) {
            this.targetResources = targetResources;
        }

        private synchronized void adopt(AutoCloseable binding) {
            Objects.requireNonNull(binding, "binding");
            if (cleaned.get() || !textureBinding.compareAndSet(null, binding)) {
                try {
                    binding.close();
                } catch (Exception closeError) {
                    Kinetic.LOGGER.debug("Failed to close rejected model texture binding", closeError);
                }
                throw new IllegalStateException("Model render target cannot adopt a texture binding");
            }
        }

        private synchronized void clean() {
            if (!cleaned.compareAndSet(false, true)) {
                return;
            }
            var minecraft = Minecraft.getInstance();
            if (minecraft != null && !minecraft.isSameThread()) {
                try {
                    minecraft.execute(this::destroyAndResetOnFailure);
                } catch (java.util.concurrent.RejectedExecutionException rejected) {
                    // Keep the state retryable. Cleaner.clean() is one-shot, so the owner must
                    // call close again after the client executor is available.
                    cleaned.set(false);
                    Kinetic.LOGGER.warn("Minecraft rejected model render-target cleanup", rejected);
                }
            } else {
                destroyAndResetOnFailure();
            }
        }

        private void destroyAndResetOnFailure() {
            try {
                destroy();
            } catch (RuntimeException failure) {
                cleaned.set(false);
                throw failure;
            }
        }

        private static RuntimeException releaseAnimations(AnimationStore store,
                                                          RuntimeException failure) {
            try {
                store.closeForRenderThread();
            } catch (RuntimeException error) {
                failure = mergeFailure(failure, error);
            }
            return failure;
        }

        private static RuntimeException mergeFailure(RuntimeException current,
                                                     RuntimeException next) {
            if (current == null) {
                return next;
            }
            current.addSuppressed(next);
            return current;
        }

        private synchronized void destroy() {
            RenderSystem.assertOnRenderThread();
            RuntimeException releaseFailure = null;
            var binding = textureBinding.get();
            if (binding != null) {
                try {
                    binding.close();
                    textureBinding.compareAndSet(binding, null);
                } catch (Exception error) {
                    releaseFailure = new IllegalStateException(
                            "Failed to release model texture binding", error);
                }
            }
            if (targetResources instanceof PlayerModelResources player) {
                releaseFailure = releaseAnimations(player.animations(), releaseFailure);
                releaseFailure = releaseAnimations(player.fpArmAnimations(), releaseFailure);
            } else if (targetResources instanceof ProjectileModelResources projectile) {
                releaseFailure = releaseAnimations(projectile.animations(), releaseFailure);
            } else if (targetResources instanceof VehicleModelResources vehicle) {
                releaseFailure = releaseAnimations(vehicle.animations(), releaseFailure);
            }
            var models = Collections.newSetFromMap(new IdentityHashMap<GeoModel, Boolean>());
            if (targetResources instanceof PlayerModelResources player) {
                for (var variant : player.variants().values()) {
                    models.add(variant.mainModel());
                    models.add(variant.armModel());
                }
            } else if (targetResources instanceof ProjectileModelResources projectile) {
                models.add(projectile.model());
            } else if (targetResources instanceof VehicleModelResources vehicle) {
                models.add(vehicle.model());
            }
            models.forEach(GeoModel::close);
            if (releaseFailure != null) {
                throw releaseFailure;
            }
        }
    }
}
