package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 趴下命中：把"打头没伤害、打中间是爆头"这条玩家反馈变成可执行断言。
 *
 * <p>原版把趴下实现为 {@code Pose.SWIMMING}：碰撞箱 0.6×0.6×0.6（{@code Player.POSES}），
 * 眼高 0.4（{@code Player#getStandingEyeHeight}）。TaCZ 1.2.0 的爆头判定是
 * {@code |hitY_local - eyeHeight| < 0.25}（{@code EntityUtil#getHitResult}），
 * 而它用的箱子是 {@code getFixedBoundingBox} 的结果——趴下不是蹲伏，会再加 1/16 抬升，
 * 实际高 0.6625。爆头带 y∈(0.15,0.65) 因此覆盖箱高的 77%。
 *
 * <p>姿态取自 {@link RigPoses#lying}：身体居中铺开（与原版爬行画面一致），不是从脚底往前伸。
 */
class ProneHitboxRegressionTest {

    /** 原版趴下碰撞箱半宽。 */
    private static final double PRONE_HALF = 0.3;
    /**
     * TaCZ 实际用的趴下碰撞箱高度：0.6 再叠加 {@code expandTowards(0, 1/16, 0)}
     * （趴下不算蹲伏，所以会加这一格抬升）。
     */
    private static final double PRONE_HEIGHT = 0.6 + 0.0625;
    /** 原版趴下眼高。 */
    private static final double PRONE_EYE = 0.4;
    /** TaCZ 的爆头带半宽。 */
    private static final double TACZ_BAND = 0.25;

    @Test
    void vanillaProneBoxScoresThreeQuartersOfEveryHitAsHeadshot() {
        int total = 0;
        int inBand = 0;
        double step = 0.01;
        for (double x = -PRONE_HALF; x <= PRONE_HALF; x += step) {
            for (double y = 0; y <= PRONE_HEIGHT; y += step) {
                for (double z = -PRONE_HALF; z <= PRONE_HALF; z += step) {
                    total++;
                    if (Math.abs(y - PRONE_EYE) < TACZ_BAND) {
                        inBand++;
                    }
                }
            }
        }
        // 解析值 (0.65-0.15)/0.6625 = 0.755；按 0.6 高的裸箱算是 0.75。
        // 采样用的是 1 cm 网格、爆头带开区间，实测会低 2 个百分点，容差留 0.03。
        assertEquals(0.755, (double) inBand / total, 0.03);
    }

    @Test
    void lyingBodyExtendsFarOutsideTheVanillaProneBox() {
        HitRig rig = proneRig();
        // 躺平后身体长约 1.875 格，箱子只有 0.6 格深。
        assertTrue(rig.maxZ() - rig.minZ() > 1.8, "length=" + (rig.maxZ() - rig.minZ()));

        int head = headBoxIndex(rig);
        assertEquals(HitPart.HEAD, rig.boxPart(head));
        // 头部整体落在箱子之外：箱 z∈[-0.3,0.3]，头的最近一面也在 -0.3 之外。
        assertTrue(rig.boxCenterZ(head) + rig.boxHalfZ(head) < -PRONE_HALF,
                "head z=" + rig.boxCenterZ(head) + " half=" + rig.boxHalfZ(head));
        assertTrue(rig.boxCenterY(head) < PRONE_HEIGHT);
    }

    @Test
    void proneHeadShotHitsTheHeadAndFeetShotHitsTheBody() {
        HitRig rig = proneRig();
        int head = headBoxIndex(rig);
        double headZ = rig.boxCenterZ(head);
        // 从正前方（更远的 -Z）平射头高：命中头部。
        assertTrue(rig.raycast(0, rig.boxCenterY(head), headZ - 3, 0, 0, 1, 8));
        assertTrue(rig.hitPart() == HitPart.HEAD, "part=" + rig.hitPart());

        // 从背后平射小腿（躺下后腿部只占 0.125~0.375 的高度）：属躯体。
        assertTrue(rig.raycast(0, 0.2, 3, 0, 0, -1, 8));
        assertTrue(rig.hitPart() == HitPart.BODY, "part=" + rig.hitPart());
    }

    @Test
    void theVanillaBoxScoresTheBellyAsAHeadshotAndMissesTheVisibleHead() {
        HitRig rig = proneRig();
        int head = headBoxIndex(rig);
        double headY = rig.boxCenterY(head);
        double headZ = rig.boxCenterZ(head);

        // 我们的形状：子弹在头的位置停下。
        assertTrue(rig.raycast(0, headY, headZ - 3, 0, 0, 1, 8));
        assertEquals(HitPart.HEAD, rig.hitPart());
        double rigT = rig.hitT();

        // 原版碰撞箱：同一发子弹既没打在头上，也没停下——它一路穿到 z=-0.3 的箱体。
        double boxT = proneBoxHitT(0, headY, headZ - 3, 0, 0, 1);
        assertTrue(Double.isFinite(boxT), "碰撞箱应该被命中");
        assertTrue(boxT > rigT + 0.1, "rigT=" + rigT + " boxT=" + boxT);

        // 而那个命中点落在 TaCZ 的爆头带里，被判成爆头。
        assertTrue(Math.abs(headY - PRONE_EYE) < TACZ_BAND,
                "headY=" + headY + " 应落在爆头带内");
    }

    // ------------------------------------------------------------------ 工具

    private static HitRig proneRig() {
        return RigPoses.lying(
                new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE)));
    }

    private static int headBoxIndex(HitRig rig) {
        for (int i = 0; i < rig.boxCount(); i++) {
            if (rig.boxPart(i) == HitPart.HEAD) {
                return i;
            }
        }
        throw new AssertionError("no head box");
    }

    /** 原版趴下碰撞箱（0.6×0.6×0.6，水平居中于脚底）的射线求交，返回命中距离。 */
    private static double proneBoxHitT(double ox, double oy, double oz,
                                       double dx, double dy, double dz) {
        double tmin = 0;
        double tmax = Double.MAX_VALUE;
        double[] o = {ox, oy, oz};
        double[] d = {dx, dy, dz};
        double[] box = {-PRONE_HALF, 0, -PRONE_HALF, PRONE_HALF, PRONE_HEIGHT, PRONE_HALF};
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(d[axis]) < 1e-12) {
                if (o[axis] < box[axis] || o[axis] > box[axis + 3]) {
                    return Double.NaN;
                }
                continue;
            }
            double t1 = (box[axis] - o[axis]) / d[axis];
            double t2 = (box[axis + 3] - o[axis]) / d[axis];
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) {
                return Double.NaN;
            }
        }
        return tmin;
    }
}
