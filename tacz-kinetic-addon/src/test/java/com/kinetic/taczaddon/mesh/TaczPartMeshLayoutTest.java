package com.kinetic.taczaddon.mesh;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 用真实的 {@link BufferBuilder} 验证 NEW_ENTITY 的顶点必须写满。
 *
 * <p>这条测试对应线上真实崩溃：旧的烘焙上传漏了 {@code overlayCoords}，
 * {@code endVertex()} 抛 {@code IllegalStateException: Not filled all elements of the vertex}，
 * 上传失败后全局 builder 停在未完成状态，随后渲染区块时抛 {@code Already building!} 整个客户端崩掉。
 */
class TaczPartMeshLayoutTest {

    /** 写满 6 组元素（position/color/uv/uv2/overlay/normal）后必须能正常结束。 */
    @Test
    void completeNewEntityVertexCanBeEnded() {
        var builder = new BufferBuilder(4096);
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        for (int i = 0; i < 4; i++) {
            builder.vertex(0.0, 0.0, 0.0)
                    .color(255, 255, 255, 255)
                    .uv(0f, 0f)
                    .overlayCoords(0, 10)
                    .uv2(0xF000F0)
                    .normal(0f, 1f, 0f)
                    .endVertex();
        }
        var rendered = builder.end();
        assertEquals(4, rendered.drawState().vertexCount(), "四个顶点都应被写入");
        rendered.release();
    }

    /** 漏掉 overlay 必须立刻失败——这条锁死"不得再漏 overlay"的回归。 */
    @Test
    void missingOverlayFailsFast() {
        var builder = new BufferBuilder(4096);
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        builder.vertex(0.0, 0.0, 0.0)
                .color(255, 255, 255, 255)
                .uv(0f, 0f)
                .normal(0f, 1f, 0f);
        assertThrows(IllegalStateException.class, builder::endVertex,
                "NEW_ENTITY 缺少 overlay 时 endVertex 必须抛异常，而不是静默产生坏顶点");
    }

    /** 顺序错误（uv2 在 overlay 之前）同样必须失败——元素必须按格式顺序写入。 */
    @Test
    void wrongElementOrderFails() {
        var builder = new BufferBuilder(4096);
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        builder.vertex(0.0, 0.0, 0.0)
                .color(255, 255, 255, 255)
                .uv(0f, 0f)
                .uv2(0xF000F0)
                .overlayCoords(0, 10)
                .normal(0f, 1f, 0f);
        assertThrows(IllegalStateException.class, builder::endVertex,
                "先 uv2 后 overlay 会写错槽位，endVertex 必须抛异常");
    }
}
