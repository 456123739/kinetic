package com.kinetic.hitbox;

import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 锁定"盒 = 立方体旋转后的 AABB"这一近似到底有多大。
 *
 * <p>这不是缺陷测试，是**口径测试**：产品接受 AABB 近似（与 Source 的 `mstudiobbox_t` 一致），
 * 但近似幅度必须是已知的、有界的、可核对的。将来若有人改了旋转数学或加了新模型，
 * 这个数字变了就必须重新评估——而不是让它在文档里悄悄过时。
 *
 * <p>计算是解析的：立方体体积 = size 三轴相乘；AABB 体积 = 旋转后三轴投影长度相乘。
 * 不采样、不涉骨架，因此可以手算核对。
 */
class AabbApproximationTest {

    /** 已知毛值：2_steve 四个旋转立方体的 AABB 比立方体多出的体积（模型单位³）。 */
    private static final double EXPECTED_EXTRA_UNITS = 102.0;
    private static final double TOLERANCE_UNITS = 0.5;

    @Test
    void rotatedCubeInflationStaysAtTheKnownValue() {
        double extra = 0;
        int rotatedCubes = 0;
        for (Bone bone : PerBoneBoxesTestSupport.bones()) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                if (cube.rotation == null
                        || (cube.rotation[0] == 0 && cube.rotation[1] == 0 && cube.rotation[2] == 0)
                        || cube.size == null || cube.origin == null) {
                    continue;
                }
                rotatedCubes++;
                // AABB 取自**生产代码** range()，真实体积直接由 size 相乘得到——
                // 这样不需要在测试里再写一遍旋转公式（抄一份会漂移，本项目已经因此栽过）。
                double[] r = PerBoneBoxes.range(cube, bone);
                double aabbVolume = (r[3] - r[0]) * (r[4] - r[1]) * (r[5] - r[2]);
                double trueVolume = cube.size[0] * cube.size[1] * cube.size[2];
                extra += aabbVolume - trueVolume;
            }
        }
        assertEquals(4, rotatedCubes, "2_steve 应当有 4 个带自身旋转的立方体");
        assertEquals(EXPECTED_EXTRA_UNITS, extra, TOLERANCE_UNITS,
                "AABB 近似的毛值变了（实测 " + extra + " 模型单位³），"
                        + "要么旋转数学改了，要么模型改了——都必须重新评估口径");
    }

    @Test
    void inflationIsBoundedToAFewThousandthsOfABlock() {
        // 净值（扣掉相邻立方体已覆盖的部分）约 24.3 单位³；即使按毛值 102 单位³ 折算也只有
        // 0.0249 格³。用一个宽松上界锁住"它不会变成数量级问题"。
        double blocks = EXPECTED_EXTRA_UNITS / (16.0 * 16 * 16);
        assertTrue(blocks < 0.05,
                "AABB 近似不该超过 0.05 格³，实际 " + blocks);
    }

}
