package com.kinetic.network.compat;

import com.kinetic.capability.ProjectileModelInfoCapabilityProvider;
import com.kinetic.capability.VehicleModelInfoCapabilityProvider;
import com.kinetic.model.service.ServerModelService;
import com.kinetic.network.NetworkHandler;
import com.kinetic.network.forge.MinecraftStateHandler;
import com.kinetic.proto.mixel.common.StringPair;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import org.apache.commons.lang3.StringUtils;

/** Optional server-only Touhou Little Maid integration, loaded through {@link TlmServerHooks}. */
public final class TlmServerCompat {
    private static final String MOD_ID = "touhou_little_maid";
    private static boolean serverEventRegistered;

    private TlmServerCompat() {
    }

    public static boolean isInstalled() {
        return ModList.get().isLoaded(MOD_ID);
    }

    public static void registerServerEvent() {
        if (!isInstalled()) {
            return;
        }
        synchronized (TlmServerCompat.class) {
            if (!serverEventRegistered) {
                MinecraftForge.EVENT_BUS.register(new CopyKineticModelEvent());
                serverEventRegistered = true;
            }
        }
    }

    public static void onProjectileSetOwner(Projectile projectile, Entity entity) {
        if (!isInstalled() || !(entity instanceof EntityMaid maid) || !maid.isYsmModel()) {
            return;
        }
        ServerModelService.instance().catalog()
                .flatMap(snapshot -> snapshot.findPath(maid.getYsmModelId()))
                .ifPresent(model -> projectile.getCapability(
                        ProjectileModelInfoCapabilityProvider.CAP).ifPresent(capability -> {
                    if (capability.initIfChanged(model.representation().modelId(), new Object2FloatOpenHashMap<>())) {
                        NetworkHandler.broadcastToVisiblePlayers(
                                MinecraftStateHandler.projectile(projectile.getId(), capability), projectile);
                    }
                }));
    }

    public static void onVehicleSetModel(Entity vehicle, Entity entity) {
        if (!isInstalled() || !(entity instanceof EntityMaid maid)
                || !maid.isYsmModel() || vehicle.getFirstPassenger() != entity) {
            return;
        }
        vehicle.getCapability(VehicleModelInfoCapabilityProvider.CAP).ifPresent(capability ->
                ServerModelService.instance().catalog()
                        .flatMap(snapshot -> snapshot.findPath(maid.getYsmModelId()))
                        .ifPresent(model -> {
                            if (capability.updateIfChanged(model.representation().modelId(),
                                    new Object2FloatOpenHashMap<>())) {
                                NetworkHandler.broadcastToVisiblePlayers(
                                        MinecraftStateHandler.vehicle(vehicle.getId(), capability), vehicle);
                            }
                        }));
    }

    public static boolean isMaid(Entity entity) {
        return isInstalled() && entity instanceof EntityMaid;
    }

    public static boolean canControlMaid(Entity entity, ServerPlayer player) {
        return isInstalled() && entity instanceof EntityMaid maid && maid.isOwnedBy(player)
                && maid.isAlive() && maid.level() == player.level()
                && maid.distanceToSqr(player) <= 64.0;
    }

    public static void setRouletteAnim(Entity entity, String classifyId, int extraAnimIndex) {
        if (!isInstalled() || !(entity instanceof EntityMaid maid) || !maid.isYsmModel()) {
            return;
        }
        if (extraAnimIndex == -1) {
            maid.stopRouletteAnim();
            return;
        }
        ServerModelService.instance().catalog().flatMap(snapshot ->
                snapshot.findPath(maid.getYsmModelId())).ifPresent(model -> {
            var settings = model.view().getManifest().info().settings();
            Iterable<StringPair> values = settings.extraAnimation();
            if (StringUtils.isNotBlank(classifyId) && !settings.extraAnimationClassify().isEmpty()) {
                for (var classify : settings.extraAnimationClassify()) {
                    if (classify.id().equals(classifyId)) {
                        values = classify.extraAnimation();
                        break;
                    }
                }
            }
            var index = 0;
            for (var value : values) {
                if (index++ == extraAnimIndex) {
                    maid.playRouletteAnim(value.key());
                    break;
                }
            }
        });
    }
}
