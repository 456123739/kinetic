package com.kinetic.mixin.client.tacz;

import com.kinetic.client.compat.tacz.TaczCubeRenderer;
import com.kinetic.config.ClientConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tacz.guns.client.model.bedrock.BedrockCubeBox;
import com.tacz.guns.client.model.bedrock.BedrockCubePerFace;
import com.tacz.guns.client.model.bedrock.BedrockPolygon;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = {BedrockCubeBox.class, BedrockCubePerFace.class}, remap = false)
abstract class BedrockCubeMixin {
    @Shadow @Final private BedrockPolygon[] polygons;

    @Inject(method = "compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;IIFFFF)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void kinetic$reuseRenderVectors(PoseStack.Pose pose, VertexConsumer consumer,
                                            int light, int overlay, float red, float green,
                                            float blue, float alpha, CallbackInfo callback) {
        var option = ClientConfig.TACZ_REUSE_RENDER_VECTORS;
        if (option != null && option.get() && RenderSystem.isOnRenderThread()
                && TaczCubeRenderer.renderThreadInstance().render(
                        polygons, pose, consumer, light, overlay, red, green, blue, alpha)) {
            callback.cancel();
        }
    }
}
