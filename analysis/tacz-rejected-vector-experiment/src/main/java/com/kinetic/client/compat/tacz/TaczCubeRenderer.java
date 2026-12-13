package com.kinetic.client.compat.tacz;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tacz.guns.client.model.bedrock.BedrockPolygon;

/** Scratch space for the TaCZ CPU renderer. The caller confines each instance to the render thread. */
public final class TaczCubeRenderer {
    public static TaczCubeRenderer renderThreadInstance() {
        return RenderThreadScratch.INSTANCE;
    }

    private static final class RenderThreadScratch {
        private static final TaczCubeRenderer INSTANCE = new TaczCubeRenderer();
    }

    private boolean busy;

    /** Returns false so a reentrant consumer can finish through TaCZ's own renderer. */
    public boolean render(BedrockPolygon[] polygons, PoseStack.Pose pose, VertexConsumer consumer,
                          int light, int overlay, float red, float green, float blue, float alpha) {
        if (busy) {
            return false;
        }
        busy = true;
        try {
            var poseMatrix = pose.pose();
            var normalMatrix = pose.normal();
            for (var polygon : polygons) {
                var n = polygon.normal;
                float nx = org.joml.Math.fma(normalMatrix.m00(), n.x(), org.joml.Math.fma(
                        normalMatrix.m10(), n.y(), normalMatrix.m20() * n.z()));
                float ny = org.joml.Math.fma(normalMatrix.m01(), n.x(), org.joml.Math.fma(
                        normalMatrix.m11(), n.y(), normalMatrix.m21() * n.z()));
                float nz = org.joml.Math.fma(normalMatrix.m02(), n.x(), org.joml.Math.fma(
                        normalMatrix.m12(), n.y(), normalMatrix.m22() * n.z()));
                for (var vertex : polygon.vertices) {
                    var source = vertex.pos;
                    float x = source.x() / 16.0f;
                    float y = source.y() / 16.0f;
                    float z = source.z() / 16.0f;
                    float tx = org.joml.Math.fma(poseMatrix.m00(), x, org.joml.Math.fma(
                            poseMatrix.m10(), y, org.joml.Math.fma(poseMatrix.m20(), z, poseMatrix.m30())));
                    float ty = org.joml.Math.fma(poseMatrix.m01(), x, org.joml.Math.fma(
                            poseMatrix.m11(), y, org.joml.Math.fma(poseMatrix.m21(), z, poseMatrix.m31())));
                    float tz = org.joml.Math.fma(poseMatrix.m02(), x, org.joml.Math.fma(
                            poseMatrix.m12(), y, org.joml.Math.fma(poseMatrix.m22(), z, poseMatrix.m32())));
                    consumer.vertex(tx, ty, tz, red, green, blue, alpha,
                            vertex.u, vertex.v, overlay, light, nx, ny, nz);
                }
            }
            return true;
        } finally {
            busy = false;
        }
    }
}
