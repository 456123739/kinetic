package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 世界↔局部变换必须严格互逆，且姿势/朝向组合不能破坏它。 */
class HitFrameTransformTest {

    @Test
    void roundTripHoldsForAllYawsAndPoses() {
        double[] local = new double[3];
        double[] world = new double[3];
        double[] back = new double[3];
        float[] yaws = {0f, 45f, 90f, 135f, 180f, 270f, -30f};
        boolean[] poses = {false, true};
        double[][] points = {{0, 0, 0}, {0, 1.8, 0}, {0.25, 1.0, 0.1}, {-0.2, 0.4, -0.125}};

        for (float yaw : yaws) {
            for (boolean prone : poses) {
                for (double[] p : points) {
                    HitFrameTransform.toWorld(0.5, 100.0, 0.5, yaw, prone, p[0], p[1], p[2], world);
                    HitFrameTransform.toLocal(0.5, 100.0, 0.5, yaw, prone,
                            world[0], world[1], world[2], back);
                    for (int i = 0; i < 3; i++) {
                        assertEquals(p[i], back[i], 1e-9,
                                "yaw=" + yaw + " prone=" + prone + " 点=" + java.util.Arrays.toString(p)
                                        + " 轴=" + i + "  world=" + java.util.Arrays.toString(world));
                    }
                }
            }
        }
    }

    @Test
    void proneHeadEndsUpInFrontOfBody() {
        // 头顶 (0,1.8,0) 在趴姿下应落在 y≈0.25、并沿朝向方向前伸 0.9
        double[] w = new double[3];
        HitFrameTransform.toWorld(0.5, 100.0, 0.5, 0f, true, 0, 1.8, 0, w);
        assertEquals(100.25, w[1], 1e-9, "趴姿头部高度应为 0.25");
        // yaw=0 时 yaw=180°，朝向 -Z，所以头在 z = 0.5 - 0.9
        assertEquals(0.5 - 0.9, w[2], 1e-9, "趴姿头部应在朝向侧 0.9 处");
    }
}
