package com.kinetic.client.renderer.layer;

import com.kinetic.client.compat.quickskin.QuickSkinCompat;
import com.kinetic.client.entity.CustomPlayerEntity;
import com.kinetic.client.model.locator.PlayerLocator;
import com.kinetic.geckolib3.geo.GeoLayerRenderer;
import com.kinetic.geckolib3.geo.GeoRenderData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.Items;

/**
 * 自定义玩家模型的披风层：几何、贴图来源、摆动和位置都照原版 {@code CapeLayer}。
 *
 * <p>原版披风由 {@code PlayerRenderer} 的 {@code CapeLayer} 画，而 KINETIC 替换了整条玩家渲染链，
 * 那一层不会执行——于是装 Quick Skin 的玩家在自定义模型上根本没有披风。这里补回同一件事：
 *
 * <ul>
 *   <li><b>贴图</b>：{@code AbstractClientPlayer#getCloakTextureLocation()}。原版披风和 Quick Skin 的
 *       披风都从这条方法出来（Quick Skin 用 mixin 改写它），所以这里不需要另外分辨来源；只有
 *       "动画披风的当前帧"要多问一次 {@link QuickSkinCompat#capeFrame}。</li>
 *   <li><b>开关</b>：{@code isCapeLoaded()}、{@code isModelPartShown(CAPE)}、不可见、胸甲是鞘翅
 *       ——与原版逐条一致。</li>
 *   <li><b>摆动</b>：{@link CapeSwing}，逐项照抄原版公式。</li>
 *   <li><b>位置</b>：挂在模型 {@code cape} 骨骼（两肩之间、身后 {@code 2/16} 格），再让原版
 *       {@code cloak} 部件自带的 {@code (0,0,2)} 偏移补上另一半，合计与原版一致的身后 {@code 0.25} 格。</li>
 * </ul>
 *
 * <p>不复刻的部分：原版披风不随躯干俯仰（它挂在渲染根节点上），这里挂在 {@code UpperBody} 的子骨骼，
 * 因此会跟着躯干一起低头/转身。这是骨骼模型的自然结果，也避免披风穿进后背。
 */
public class CustomPlayerCapeLayer extends GeoLayerRenderer<CustomPlayerEntity> {

    /** 原版披风部件的贴图尺寸（{@code cloak} 用 {@code texOffs(0,0)}，盒子 10×16×1）。 */
    private final PlayerModel<AbstractClientPlayer> capeModel;

    public CustomPlayerCapeLayer(EntityRendererProvider.Context context) {
        this.capeModel = new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER), false);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffer, CustomPlayerEntity animatable,
                       GeoRenderData renderData, int packedLight, int overlay) {
        var player = animatable.getEntity();
        if (!(player instanceof AbstractClientPlayer clientPlayer)) {
            return;
        }
        if (!clientPlayer.isCapeLoaded()
                || clientPlayer.isInvisible()
                || !clientPlayer.isModelPartShown(PlayerModelPart.CAPE)
                || clientPlayer.getCloakTextureLocation() == null) {
            return;
        }
        // 穿鞘翅时原版披风让位给鞘翅（鞘翅层自己会借用披风贴图）。
        if (clientPlayer.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA)) {
            return;
        }
        if (!QuickSkinCompat.capeVisible(clientPlayer)) {
            return;
        }
        ResourceLocation animated = QuickSkinCompat.capeFrame(clientPlayer);
        ResourceLocation texture = animated != null ? animated : clientPlayer.getCloakTextureLocation();
        // Quick Skin 的披风可能是半透明的，用它的渲染类型；否则用**不剔除背面**的裁切类型：
        // 上面那次 y 镜像会反转面朝向，entitySolid 会把外表面剔掉、只剩下内表面。
        RenderType renderType = QuickSkinCompat.capeRenderType(texture);
        VertexConsumer vertexConsumer = buffer.getBuffer(
                renderType != null ? renderType : RenderType.entityCutoutNoCull(texture));
        CapeSwing.Angles angles = CapeSwing.compute(
                renderData.partialTicks,
                clientPlayer.xCloakO, clientPlayer.xCloak, clientPlayer.xo, clientPlayer.getX(),
                clientPlayer.yCloakO, clientPlayer.yCloak, clientPlayer.yo, clientPlayer.getY(),
                clientPlayer.zCloakO, clientPlayer.zCloak, clientPlayer.zo, clientPlayer.getZ(),
                clientPlayer.yBodyRotO, clientPlayer.yBodyRot,
                clientPlayer.oBob, clientPlayer.bob,
                clientPlayer.walkDistO, clientPlayer.walkDist,
                clientPlayer.isCrouching());
        renderData.modelState.visitLocatorGroup(PlayerLocator.get().cape, poseStack, pose -> {
            // 空间换算：原版玩家模型的 y 向下（渲染时整体 scale(-1,-1,1)），自定义模型的 y 向上，
            // 只有 y 需要翻一次；x/z 与模型同号（判据：两个模型的 RightLeg 都在模型 x=+1.9，
            // 落到世界都是 -1.9）。少了这一步，披风整块底朝上、摆动方向也反。
            // 翻 y 是镜像、会反转三角面朝向，所以下面用不剔除背面的渲染类型。
            // 贴背偏移：原版披风内表面正好压在躯干背面（身体半厚 4/16，披风 3/16~4/16）。
            // 内置模型躯干更薄（背面在 2.25/16），照抄原版常数会留下约 0.1 格的悬空；
            // 这里让内表面落在骨骼前 0.5/16 处，等于贴着躯干背面再留 1/32 格，避免 Z 冲突与穿模。
            pose.translate(0.0F, 0.0F, -0.5F / 16.0F);
            pose.scale(1.0F, -1.0F, 1.0F);
            pose.mulPose(Axis.XP.rotationDegrees(angles.xRot()));
            pose.mulPose(Axis.ZP.rotationDegrees(angles.zRot()));
            pose.mulPose(Axis.YP.rotationDegrees(angles.yRot()));
            capeModel.renderCloak(pose, vertexConsumer, packedLight, OverlayTexture.NO_OVERLAY);
        });
    }
}
