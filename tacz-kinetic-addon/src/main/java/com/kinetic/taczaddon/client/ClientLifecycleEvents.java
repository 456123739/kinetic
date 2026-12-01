package com.kinetic.taczaddon.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;

/** Owns client level/logout cleanup without linking TaCZ classes when TaCZ is absent. */
@Mod.EventBusSubscriber(modid = "kinetic_tacz", value = Dist.CLIENT)
public final class ClientLifecycleEvents {
    private static final String MESH_CLASS = "com.kinetic.taczaddon.mesh.TaczPartMesh";

    private ClientLifecycleEvents() {
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        scheduleClear(null);
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            scheduleClear(event.getLevel());
        }
    }

    private static void scheduleClear(Object unloadingLevel) {
        if (!ModList.get().isLoaded("tacz")) {
            return;
        }
        Runnable cleanup = () -> {
            try {
                var mesh = Class.forName(MESH_CLASS, false,
                        ClientLifecycleEvents.class.getClassLoader());
                if (unloadingLevel == null) {
                    mesh.getMethod("worldUnloaded").invoke(null);
                } else {
                    mesh.getMethod("levelUnloaded", Object.class).invoke(null, unloadingLevel);
                }
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // An absent or incompatible TaCZ path is already a no-op; never fail logout/world unload.
            }
        };
        if (RenderSystem.isOnRenderThread()) {
            cleanup.run();
        } else {
            RenderSystem.recordRenderCall(cleanup::run);
        }
    }
}
