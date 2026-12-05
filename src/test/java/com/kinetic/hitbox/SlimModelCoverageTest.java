package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 细手臂模型（1_alex）与宽手臂模型（2_steve）共用同一副受击形状。
 *
 * <p>依据：项目没有给玩家导入自定义模型的入口，玩家只可能是这两个内置模型之一。
 * 二者躯干/头/腿完全一致，只有手臂粗细不同（3px vs 4px，即 0.1875 vs 0.25 格）。
 *
 * <p>本测试把差异量钉住：一旦有人改了模型资源导致差异变大，它就会红。
 */
class SlimModelCoverageTest {

    private static final String STEVE = "/assets/kinetic/builtin/misc/2_steve/models/main.json";
    private static final String ALEX = "/assets/kinetic/builtin/misc/1_alex/models/main.json";

    /**
     * 允许的最大单向偏差（格）。实测细手臂比宽手臂窄 1 像素 = 1/16 = 0.0625。
     *
     * <p>为什么可以接受：形状用的是 2_steve（宽臂），对 alex 玩家来说手臂外侧多出
     * 最多 0.0625 格的判定；而原版 AABB 半宽是 0.3，本形状半宽 0.25——即便按宽臂算，
     * 仍比原版紧 0.05。也就是说 alex 玩家拿到的仍是比原版更贴合的形状，只是没到最精确。
     */
    private static final double MAX_DEVIATION = 0.0625 + 1.0e-9;

    @Test
    void slimAndWideShareOneShapeWithinTolerance() {
        RigTemplate steve = BuiltinRig.baked();
        RigTemplate alex = PerBoneBoxes.bakePerCube("1_alex", BuiltinRig.bones(ALEX));
        assertTrue(steve != null, "2_steve 必须能烘焙");
        assertTrue(alex != null, "1_alex 必须能烘焙");

        double[] s = bounds(steve);
        double[] a = bounds(alex);
        StringBuilder report = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            report.append(String.format("%s=%.4f ", "xyzxyz".charAt(i), Math.abs(s[i] - a[i])));
            assertTrue(Math.abs(s[i] - a[i]) <= MAX_DEVIATION,
                    "第 " + i + " 个包围盒坐标偏差 " + Math.abs(s[i] - a[i])
                            + " 超过 " + MAX_DEVIATION + "；说明两个模型差异已超出'仅手臂粗细'");
        }
        System.out.println("[slim-coverage] 盒数 steve=" + count(steve) + " alex=" + count(alex)
                + "；包围盒偏差 " + report);
    }

    private static int count(RigTemplate t) {
        return new HitRigBuilder(t).rebuild().boxCount();
    }

    /** @return {minX,minY,minZ,maxX,maxY,maxZ} */
    private static double[] bounds(RigTemplate template) {
        HitRig rig = new HitRigBuilder(template).rebuild();
        double[] out = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE,
                -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i < rig.boxCount(); i++) {
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        double[] c = rig.boxCorner(i, sx, sy, sz);
                        for (int k = 0; k < 3; k++) {
                            out[k] = Math.min(out[k], c[k]);
                            out[k + 3] = Math.max(out[k + 3], c[k]);
                        }
                    }
                }
            }
        }
        return out;
    }
}
