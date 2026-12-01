package com.kinetic.taczaddon.mixin;

import com.kinetic.taczaddon.mesh.TaczPartMesh;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.ItemDisplayContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Geometry-only replacement around TaCZ's BedrockPart render call. */
@Mixin(value = com.tacz.guns.client.model.bedrock.BedrockModel.class, remap = false)
public class BedrockModelPartGeometryMixin {
    private static final String RENDER =
            "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemDisplayContext;"
                    + "Lnet/minecraft/client/renderer/RenderType;IIFFFFLnet/minecraft/client/renderer/MultiBufferSource;)V";

    @Inject(method = RENDER, at = @At("HEAD"), remap = false)
    private void kinetic$beginModel(CallbackInfo callback) {
        TaczPartMesh.beginModel(this,
                ((com.tacz.guns.client.model.bedrock.BedrockModel) (Object) this).getShouldRender());
    }

    @WrapWithCondition(method = RENDER, remap = false,
            at = @At(value = "INVOKE",
                    target = "Lcom/tacz/guns/client/model/bedrock/BedrockPart;render("
                            + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                            + "Lnet/minecraft/world/item/ItemDisplayContext;"
                            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;IIFFFF"
                            + "Lnet/minecraft/client/renderer/MultiBufferSource;)V"))
    private boolean kinetic$geometryOnly(com.tacz.guns.client.model.bedrock.BedrockPart part,
                                         PoseStack pose, ItemDisplayContext context,
                                         VertexConsumer sink, int light, int overlay,
                                         float red, float green, float blue, float alpha,
                                         MultiBufferSource buffers,
                                         @Local(argsOnly = true) RenderType renderType) {
        return !TaczPartMesh.tryReplace(this, part, pose, context, sink, light, overlay,
                red, green, blue, alpha, renderType, buffers);
    }
}
