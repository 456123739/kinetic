package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 趴姿变换必须严格自洽，且头/脚落在预期位置。 */
class ProneTransformTest {

    @Test
    void roundTripIsIdentity() {
        double[][] points = {
                {0, 0, 0}, {0, 1.8, 0}, {0.25, 1.5, 0.125},
                {-0.3, 0.9, -0.125}, {0.1, 2.0, 0}, {0, 0.05, 0.1}
        };
        double[] p = new double[3];
        double[] s = new double[3];
        for (double[] pt : points) {
            ProneTransform.standingToProne(pt[0], pt[1], pt[2], p);
            ProneTransform.proneToStanding(p[0], p[1], p[2], s);
            for (int i = 0; i < 3; i++) {
                assertEquals(pt[i], s[i], 1e-9,
                        "往返不一致：点 " + java.util.Arrays.toString(pt) + " 轴 " + i);
            }
        }
    }

    @Test
    void headAndFeetLandWhereExpected() {
        double[] p = new double[3];
        // 头顶 (y=1.8) 放平后应在 +Z 约 0.9、高度 0.25
        ProneTransform.standingToProne(0, 1.8, 0, p);
        assertEquals(0.9, p[2], 1e-9, "头应在 +Z 0.9");
        assertEquals(0.25, p[1], 1e-9, "头高度应为 0.25");
        // 脚 (y=0) 放平后应在 -Z 约 0.9
        ProneTransform.standingToProne(0, 0, 0, p);
        assertEquals(-0.9, p[2], 1e-9, "脚应在 -Z 0.9");
        // 放平后身体总长应约等于站立身高
        double[] head = new double[3];
        double[] feet = new double[3];
        ProneTransform.standingToProne(0, 1.8, 0, head);
        ProneTransform.standingToProne(0, 0, 0, feet);
        assertEquals(1.8, head[2] - feet[2], 1e-9, "放平后长度应等于身高");
    }

    @Test
    void bodyThicknessBecomesHeight() {
        double[] p = new double[3];
        // 站立时 z ∈ [-0.125, 0.125]（身体厚 0.25）→ 趴姿 y ∈ [0.125, 0.375]
        ProneTransform.standingToProne(0, 1.0, -0.125, p);
        assertEquals(0.375, p[1], 1e-9);
        ProneTransform.standingToProne(0, 1.0, 0.125, p);
        assertEquals(0.125, p[1], 1e-9);
        assertTrue(p[1] > 0, "趴姿高度必须在地面以上");
    }
}
