package com.kinetic.network.compat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraftforge.fml.ModList;

/**
 * Common-side optional bridge for Touhou Little Maid server integration.
 *
 * <p>The adapter class is resolved only when the optional mod is present. This keeps the common
 * mixin and network classes free of hard links to the optional API.</p>
 */
public final class TlmServerHooks {
    private static final String MOD_ID = "touhou_little_maid";
    private static final String ADAPTER =
            "com.kinetic.network.compat.TlmServerCompat";
    private static volatile Bridge bridge = Bridge.EMPTY;

    private TlmServerHooks() {
    }

    public static void install() {
        if (!ModList.get().isLoaded(MOD_ID) || bridge != Bridge.EMPTY) {
            return;
        }
        synchronized (TlmServerHooks.class) {
            if (bridge != Bridge.EMPTY) {
                return;
            }
            try {
                var type = Class.forName(ADAPTER, true, TlmServerHooks.class.getClassLoader());
                var installed = new Bridge(
                        type.getMethod("isMaid", Entity.class),
                        type.getMethod("onProjectileSetOwner", Projectile.class, Entity.class),
                        type.getMethod("canControlMaid", Entity.class, ServerPlayer.class),
                        type.getMethod("setRouletteAnim", Entity.class, String.class, int.class),
                        type.getMethod("registerServerEvent"));
                bridge = installed;
                installed.invoke(installed.registerServerEvent);
            } catch (ReflectiveOperationException | LinkageError failure) {
                bridge = Bridge.EMPTY;
            }
        }
    }

    public static boolean isMaid(Entity entity) {
        install();
        return bridge.invokeBoolean(bridge.isMaid, entity);
    }

    public static void onProjectileSetOwner(Projectile projectile, Entity owner) {
        install();
        bridge.invoke(bridge.onProjectileSetOwner, projectile, owner);
    }

    public static boolean canControlMaid(Entity entity, ServerPlayer player) {
        install();
        return bridge.invokeBoolean(bridge.canControlMaid, entity, player);
    }

    public static void setRouletteAnim(Entity entity, String classification, int index) {
        install();
        bridge.invoke(bridge.setRouletteAnim, entity, classification, index);
    }

    private static final class Bridge {
        private static final Bridge EMPTY = new Bridge(null, null, null, null, null);
        private final Method isMaid;
        private final Method onProjectileSetOwner;
        private final Method canControlMaid;
        private final Method setRouletteAnim;
        private final Method registerServerEvent;

        private Bridge(Method isMaid, Method onProjectileSetOwner,
                       Method canControlMaid, Method setRouletteAnim,
                       Method registerServerEvent) {
            this.isMaid = isMaid;
            this.onProjectileSetOwner = onProjectileSetOwner;
            this.canControlMaid = canControlMaid;
            this.setRouletteAnim = setRouletteAnim;
            this.registerServerEvent = registerServerEvent;
        }

        private boolean invokeBoolean(Method method, Object... args) {
            if (method == null) {
                return false;
            }
            try {
                return (Boolean) method.invoke(null, args);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                return false;
            }
        }

        private void invoke(Method method, Object... args) {
            if (method == null) {
                return;
            }
            try {
                method.invoke(null, args);
            } catch (InvocationTargetException failure) {
                // Optional integration failures must not break the game/network owner.
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                // Treat an unavailable optional adapter as a no-op.
            }
        }
    }
}
