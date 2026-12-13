package com.kinetic.client.renderer.layer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 披风摆动必须和原版 {@code CapeLayer} 逐项一致。
 *
 * <p>这些期望值是按原版公式手算的常数（不是把实现再抄一遍），因此能真正抓出符号、顺序、
 * 截断范围上的偏差——例如把 {@code -cos} 写成 {@code cos}，或者漏掉蹲伏的 25°。
 */
class CapeSwingTest {

    /** 静止、不蹲、无摆动：只剩基础的 6° 后仰和 180° 翻转。 */
    @Test
    void standingStillUsesBaseAngles() {
        var a = CapeSwing.compute(1.0f,
                0, 0, 0, 0,
                0, 0, 0, 0,
                0, 0, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, false);
        assertEquals(6.0f, a.xRot(), 1.0e-4f);
        assertEquals(0.0f, a.zRot(), 1.0e-4f);
        assertEquals(180.0f, a.yRot(), 1.0e-4f);
    }

    /** 蹲伏额外加 25°，与原版一致。 */
    @Test
    void crouchingAddsTwentyFiveDegrees() {
        var a = CapeSwing.compute(1.0f,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, true);
        assertEquals(31.0f, a.xRot(), 1.0e-4f);
    }

    /** 下落时披风上飘：dy=-0.1 → d1*10 = -1（未截断）。 */
    @Test
    void fallingRaisesCape() {
        var a = CapeSwing.compute(1.0f,
                0, 0, 0, 0,
                -0.1, -0.1, 0, 0,
                0, 0, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, false);
        assertEquals(5.0f, a.xRot(), 1.0e-4f);
    }

    /** 水平位移按身体朝向分解：yaw=0 时 +z 位移由于 -cos 变负，被截到 0（原版就是这样）。 */
    @Test
    void backwardOffsetClampsToZero() {
        var a = CapeSwing.compute(1.0f,
                0, 0, 0, 0, 0, 0, 0, 0,
                0.2, 0.2, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, false);
        // dz=0.2, yaw=0 → d0*d3+d2*d4 = 0.2*(-1) = -0.2 → *100 = -20 → 截到 0
        assertEquals(6.0f, a.xRot(), 1.0e-4f, "后向分量被截到 0，只剩基础角");
        assertEquals(0.0f, a.zRot(), 1.0e-4f);
    }

    /** 侧向分量进入 zRot/yRot，并且两侧互为镜像（yRot = 180 - f3/2）。 */
    @Test
    void sidewaysIsMirroredIntoYaw() {
        var a = CapeSwing.compute(1.0f,
                0.1, 0.1, 0, 0,
                0, 0, 0, 0,
                0, 0, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, false);
        // dx*cos - dz*sin = 0.1*(-1) = -0.1 → *100 = -10 → zRot = -5, yRot = 185
        assertEquals(-5.0f, a.zRot(), 1.0e-4f);
        assertEquals(185.0f, a.yRot(), 1.0e-4f);
        assertEquals(6.0f, a.xRot(), 1.0e-4f);
    }

    /** 截断范围：竖直最多 32°，前后最多 150°。 */
    @Test
    void clampsMatchVanillaRanges() {
        var up = CapeSwing.compute(1.0f,
                0, 0, 0, 0,
                9.0, 9.0, 0, 0,
                0, 0, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, false);
        assertEquals(6.0f + 32.0f, up.xRot(), 1.0e-4f, "竖直上限 32°");

        var forward = CapeSwing.compute(1.0f,
                0, 0, 0, 0, 0, 0, 0, 0,
                -9.0, -9.0, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, false);
        assertEquals(6.0f + 75.0f, forward.xRot(), 1.0e-4f, "前向分量上限 150 → 一半 75");
    }

    /** 步行摆动按 walkDist 的正弦叠加，且量级不超过 32。 */
    @Test
    void walkingBobAddsSineSwing() {
        var a = CapeSwing.compute(1.0f,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0f, 0f, 0.1f, 0.1f, 0f, 0.1f, false);
        float expected = 6.0f + (float) (Math.sin(0.1f * 6.0f) * 32.0 * 0.1);
        assertEquals(expected, a.xRot(), 1.0e-3f);
        assertTrue(Math.abs(a.xRot() - 6.0f) <= 32.0f, "摆动幅度不得超过 32°");
    }

    /** 插值：partialTick=0.5 取两帧中点。 */
    @Test
    void partialTickLerpsBetweenFrames() {
        var a = CapeSwing.compute(0.5f,
                0, 0, 0, 0,
                0, -0.2, 0, 0,
                0, 0, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, false);
        // dy = lerp(0,-0.2,0.5) - 0 = -0.1 → -1°
        assertEquals(5.0f, a.xRot(), 1.0e-4f);
    }
}
