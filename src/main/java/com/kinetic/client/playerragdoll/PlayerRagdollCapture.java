package com.kinetic.client.playerragdoll;

import com.kinetic.Kinetic;
import com.kinetic.capability.PlayerAnimatableCapabilityProvider;
import com.kinetic.client.skin.DefaultPlayerSkins;
import com.kinetic.event.api.SpecialPlayerRenderEvent;
import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.model.catalog.builtin.BuiltinModelIndex;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.MinecraftForge;
import org.jetbrains.annotations.Nullable;

/**
 * 死亡瞬间的 KINETIC 绘制输入快照：模型来源、骨骼属性、宽高缩放、贴图与模型身份。
 *
 * <p>客户端玩家实体死亡 20 tick 后会被移除，KINETIC 也随之卸载该玩家的能力（模型被回收）。
 * 自己的布娃娃若还要继续画，就必须自带这份快照——和旧 Ragdollified 接管路径是同一个原因。
 */
final class PlayerRagdollCapture {
    private PlayerRagdollCapture() {
    }

    record Captured(GeoModel source, float[] attributes, float widthScale, float heightScale,
                    @Nullable ResourceLocation texture, String modelId) {
    }

    @Nullable
    static Captured capture(AbstractClientPlayer player) {
        var cap = player.getCapability(PlayerAnimatableCapabilityProvider.CAP).orElse(null);
        if (cap == null || !cap.hasRenderableModel()) {
            return null;
        }
        try {
            var source = cap.getKineticGeoModel();
            var model = cap.getLoadedGeoModel();
            if (source == null || model == null) {
                return null;
            }
            return new Captured(source, model.getBoneAttributes().clone(), cap.getWidthScale(),
                    cap.getHeightScale(), resolveTexture(player, cap), cap.getModelId());
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.warn("Failed to capture the KINETIC death pose of {} for player ragdoll physics",
                    player.getName().getString(), failure);
            return null;
        }
    }

    /**
     * 取与实时渲染一致的贴图（复制旧布娃娃接管路径的同一套优先级）：
     * 皮肤链覆盖值 → 内置玩家模型的玩家皮肤 → 能力自身贴图。
     */
    @Nullable
    private static ResourceLocation resolveTexture(AbstractClientPlayer player,
                                                   com.kinetic.capability.PlayerAnimatableCapability cap) {
        ResourceLocation override = null;
        try {
            var event = new SpecialPlayerRenderEvent(player, cap, cap.getModelId());
            if (!MinecraftForge.EVENT_BUS.post(event)) {
                override = event.getTextureLocationOverride();
            }
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.debug("[player ragdoll] the skin chain failed for {}; "
                    + "using the capability texture instead", player.getName().getString(), failure);
        }
        ResourceLocation capabilityTexture;
        try {
            capabilityTexture = cap.getTextureLocation();
        } catch (RuntimeException ignored) {
            capabilityTexture = null;
        }
        return chooseTexture(override, BuiltinModelIndex.isBuiltinPlayerModel(cap.getModelId()),
                DefaultPlayerSkins.loadedSkinOf(player), capabilityTexture);
    }

    @Nullable
    static ResourceLocation chooseTexture(@Nullable ResourceLocation skinChainOverride,
                                          boolean builtinPlayerModel,
                                          @Nullable ResourceLocation playerSkin,
                                          @Nullable ResourceLocation capabilityTexture) {
        if (skinChainOverride != null) {
            return skinChainOverride;
        }
        if (builtinPlayerModel && playerSkin != null) {
            return playerSkin;
        }
        return capabilityTexture;
    }
}
