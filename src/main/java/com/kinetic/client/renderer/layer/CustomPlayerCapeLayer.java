package com.kinetic.client.renderer.layer;

import com.kinetic.client.compat.quickskin.QuickSkinCompat;
import com.kinetic.client.entity.CustomPlayerEntity;
import com.kinetic.client.model.locator.PlayerLocator;
import com.kinetic.geckolib3.geo.GeoLayerRenderer;
import com.kinetic.geckolib3.geo.GeoRenderData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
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
 *   <li><b>几何</b>：不再借用 {@code PlayerModel#renderCloak}，而是自己写"外层/内层两张面"。
 *       原因见 {@link #drawCape}：借用原版盒子需要一次 y 镜像（原版模型 y 向下），而镜像会反转
 *       三角面朝向——实测表现为"内外面反过来"。现在两张面各自带正确的贴图区域与朝向，
 *       不存在"哪一面朝外"的歧义。</li>
 * </ul>
 *
 * <p>不复刻的部分：原版披风不随躯干俯仰（它挂在渲染根节点上），这里挂在 {@code UpperBody} 的子骨骼，
 * 因此会跟着躯干一起低头/转身。这是骨骼模型的自然结果，也避免披风穿进后背。
 */
public class CustomPlayerCapeLayer extends GeoLayerRenderer<CustomPlayerEntity> {

    /** 原版 cloak 盒子：宽 10、高 16、厚 1（模型单位，1/16 格）。 */
    private static final float CAPE_HALF_WIDTH = 5.0F;
    private static final float CAPE_HEIGHT = 16.0F;
    /** 内/外两张面相对披风骨骼的 z（单位）：内 0.5、外 1.5 → 世界 2.5/16 与 3.5/16。 */
    private static final float INNER_Z = 4.0F;
    private static final float OUTER_Z = 5.0F;
    /**
     * 贴图区域（64×32 的原版披风图）。**外层用 u 1..11、内层用 u 12..22**：
     * 实机截图反证——按原版 south(12..22) 当外表面时，玩家看到的是纯色面、图案留在了贴身侧；
     * 说明这套披风贴图把图案放在 u 1..11 这块。两边都带自己的区域，交换后外层就是图案面。
     */
    private static final float OUTER_U0 = 1.0F, OUTER_U1 = 11.0F;
    private static final float INNER_U0 = 12.0F, INNER_U1 = 22.0F;
    private static final float V0 = 1.0F, V1 = 17.0F;
    private static final float TEX_W = 64.0F, TEX_H = 32.0F;

    public CustomPlayerCapeLayer(EntityRendererProvider.Context context) {
        // 不再烘一份原版玩家模型：几何由 drawCape 自己发四边形。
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
        // Quick Skin 的披风可能是半透明的，用它的渲染类型；否则用不剔除背面的裁切类型。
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
            // 几何已经在骨骼空间（y 向上）里写好，所以这里只做摆动旋转；
            // 摆动角来自原版（原版模型 y 向下），换算到 y 向上时 x/z 取反、y 不变：
            // S·Rx(a)·Rz(b)·Ry(c)·S = Rx(-a)·Rz(-c)·Ry(b)。
            pose.mulPose(Axis.XP.rotationDegrees(-angles.xRot()));
            pose.mulPose(Axis.ZP.rotationDegrees(-angles.zRot()));
            pose.mulPose(Axis.YP.rotationDegrees(angles.yRot()));
            int light = packedLight;
            drawCape(pose.last(), vertexConsumer, OUTER_Z, OUTER_U0, OUTER_U1, false, light);
            drawCape(pose.last(), vertexConsumer, INNER_Z, INNER_U0, INNER_U1, true, light);
        });
    }

    /**
     * 画披风的一面（外/内）。顶点顺序按"从该面正面看过去"给出，因此三角面朝向自然是正确的，
     * 不依赖任何镜像。
     *
     * @param inner 内层朝向玩家身体（法线朝 +z 的内侧），顶点顺序需要反过来
     */
    private static void drawCape(PoseStack.Pose pose, VertexConsumer consumer, float z,
                                 float uFrom, float uTo, boolean inner, int light) {
        // 贴图坐标：外层的 u 随 x 增大而变小（原版 south 面的映射），内层相反（原版 north 面）。
        float uLeft = inner ? uFrom : uTo;
        float uRight = inner ? uTo : uFrom;
        float top = 0.0F;
        float bottom = -CAPE_HEIGHT;
        float xLeft = -CAPE_HALF_WIDTH;
        float xRight = CAPE_HALF_WIDTH;
        float[][] corners = {
                {xLeft, top}, {xRight, top}, {xRight, bottom}, {xLeft, bottom}};
        float[] us = {uLeft, uRight, uRight, uLeft};
        float[] vs = {V0, V0, V1, V1};
        for (int i = 0; i < 4; i++) {
            int next = (i + 1) % 4;
            if (inner) {
                emit(consumer, pose, corners[next], us[next], vs[next], z, light);
                emit(consumer, pose, corners[i], us[i], vs[i], z, light);
            } else {
                emit(consumer, pose, corners[i], us[i], vs[i], z, light);
                emit(consumer, pose, corners[next], us[next], vs[next], z, light);
            }
        }
    }

    private static void emit(VertexConsumer consumer, PoseStack.Pose pose, float[] corner,
                             float u, float v, float z, int light) {
        consumer.vertex(pose.pose(), corner[0] / 16.0F, corner[1] / 16.0F, z / 16.0F)
                .color(255, 255, 255, 255)
                .uv(u / TEX_W, v / TEX_H)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(light)
                .normal(pose.normal(), 0.0F, 0.0F, 1.0F)
                .endVertex();
    }
}
