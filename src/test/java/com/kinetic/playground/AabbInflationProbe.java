package com.kinetic.playground;

import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import com.kinetic.hitbox.PerBoneBoxes;

import java.util.List;

/**
 * 静态口径：每个**带自身旋转**的立方体，其 AABB 比立方体本身体积大多少。
 *
 * <p>这是"盒=旋转后 AABB"这一近似的直接代价，不需要摆姿态、不涉及骨架，
 * 因而可以手算核对。比例 = AABB 体积 / 立方体体积。
 */
public final class AabbInflationProbe {

    private AabbInflationProbe() {
    }

    public static void main(String[] args) {
        List<Bone> bones = DiagnosticFigure.loadBones();
        double airUnits = 0;
        System.out.printf("%-22s %10s %10s %8s%n", "骨骼/立方体", "立方体", "AABB", "倍率");
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            int index = 0;
            for (Cube cube : bone.cubes) {
                double[] r = PerBoneBoxes.range(cube, bone);
                if (r == null) {
                    continue;
                }
                double trueVolume = cube.size[0] * cube.size[1] * cube.size[2];
                double aabbVolume = (r[3] - r[0]) * (r[4] - r[1]) * (r[5] - r[2]);
                boolean rotated = cube.rotation != null
                        && (cube.rotation[0] != 0 || cube.rotation[1] != 0
                        || cube.rotation[2] != 0);
                if (!rotated) {
                    continue;
                }
                airUnits += aabbVolume - trueVolume;
                System.out.printf("%-22s %10.1f %10.1f %7.2fx%n",
                        bone.name + "#" + index, trueVolume, aabbVolume, aabbVolume / trueVolume);
                index++;
            }
        }
        System.out.printf("%n旋转立方体的 AABB 额外体积合计 %.1f 模型单位³（≈ %.4f 格³）%n",
                airUnits, airUnits / (16.0 * 16 * 16));
    }
}
