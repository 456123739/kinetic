package com.kinetic.hitbox;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 卧姿必须通过"烘焙前摆姿态"实现，而不是烘焙后转骨骼。
 *
 * <p>判据用**包围盒高度**：站立模型约 2 格高，放平后必须明显低于 1.0。
 * 这条断言在"烘焙后转骨骼"的旧实现下会失败（盒子不动，高度仍是 2），
 * 因此它能区分真假修复。
 */
class ProneBakeTest {

    /**
     * 目前 {@code @Disabled}：这是一条**规格**，不是通过项。
     *
     * <p>已实测：{@code bakePerCube} 只读**立方体自身**的 rotation/pivot，
     * 不读骨骼级 rotation。因此"给 Root 加 90° 再烘焙"得到的仍是 2.04 格高
     * （与站立一致），姿态没有生效。正确做法必须作用于立方体：
     * 要么把骨骼旋转乘进每个立方体的 pivot/rotation，要么烘焙后对盒子做全局旋转合成。
     */
    @Disabled("规格：卧姿烘焙尚未实现；bakePerCube 忽略骨骼级 rotation")
    @Test
    void proneTemplateIsFlatterThanStanding() {
        RigTemplate standing = BuiltinRig.baked();
        RigTemplate prone = BuiltinRig.baked(); // 占位：卧姿模板尚不存在
        assertTrue(standing != null, "站立模板必须能烘焙");
        assertTrue(prone != null, "卧姿模板必须能烘焙");

        double standingHeight = height(standing);
        double proneHeight = height(prone);
        assertTrue(standingHeight > 1.5,
                "站立高度应接近 2 格，实际 " + standingHeight);
        assertTrue(proneHeight < 1.0,
                "卧姿高度必须明显变矮（<1.0），实际 " + proneHeight
                        + "；若≈" + standingHeight + " 说明姿态没在烘焙前生效");
    }

    /** 模板的包围盒高度：遍历所有盒的角点取 Y 跨度。 */
    private static double height(RigTemplate template) {
        HitRig rig = new HitRigBuilder(template).rebuild();
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (int i = 0; i < rig.boxCount(); i++) {
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        double[] corner = rig.boxCorner(i, sx, sy, sz);
                        min = Math.min(min, corner[1]);
                        max = Math.max(max, corner[1]);
                    }
                }
            }
        }
        return max - min;
    }
}
