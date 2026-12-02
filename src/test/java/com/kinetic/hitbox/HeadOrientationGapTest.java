package com.kinetic.hitbox;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 头部朝向的**已知缺口**回归锁。
 *
 * <p>模型里 {@code Head.rotation} 由 {@code kinetic.head_yaw}/{@code head_pitch} 驱动（限幅 ±85°），
 * 而基形包络按头部朝向为 0 烘焙。头一偏，头部盒就会有一部分落在包络外——这正是"爆头打不中"的来源。
 *
 * <p>正确做法是把头部朝向做成第三个运行期旋转（服务端可由 {@code yHeadRot − yBodyRot} 得到）。
 * 在那之前，这条测例把缺口**量出来并锁住**：一旦某次改动让它变大就红，改小则要求同步更新数值。
 * 允许缺口存在是明确的取舍，不是遗忘。
 */
class HeadOrientationGapTest {

    /** 各基形允许的最大缺口（格），来自当前实测值向上取整。 */
    private static final double CEILING = 0.40;

    @Test
    void headYawGapStaysWithinRecordedBound() {
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject animations = BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);
        List<RigTemplate> shapes = BaseShapes.bakeAll(animated, animations);

        for (int k = 0; k < shapes.size(); k++) {
            BaseShapes.Kind kind = BaseShapes.Kind.values()[k];
            HitRig envelope = new HitRigBuilder(shapes.get(k)).rebuild();
            double worst = 0;
            for (int yaw = -85; yaw <= 85; yaw += 17) {
                for (int pitch = -60; pitch <= 60; pitch += 30) {
                    HitRig actual = headTurned(animated, animations, kind, yaw, pitch);
                    for (int box = 0; box < actual.boxCount(); box++) {
                        if (actual.boxPart(box) != HitPart.HEAD) {
                            continue;
                        }
                        for (int sx = -1; sx <= 1; sx += 2) {
                            for (int sy = -1; sy <= 1; sy += 2) {
                                for (int sz = -1; sz <= 1; sz += 2) {
                                    double[] c = actual.boxCorner(box, sx, sy, sz);
                                    worst = Math.max(worst, distanceOutside(envelope, c));
                                }
                            }
                        }
                    }
                }
            }
            System.out.printf("  头部朝向缺口 %-9s %.4f 格%n", kind, worst);
            assertTrue(worst <= CEILING,
                    kind + " 的头部朝向缺口涨到 " + worst + " 格（上限 " + CEILING + "），需要重新裁决");
        }
    }

    @Test
    void gapIsActuallyPresentSoTheBoundIsNotVacuous() {
        // 反向对照：如果哪天头部朝向不再影响形状（例如被接入第三个旋转），
        // 这条会红，提醒把 CEILING 与验收口径一起更新，而不是让上一条悄悄变成恒真。
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject animations = BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);
        HitRig envelope = new HitRigBuilder(
                BaseShapes.bake(animated, animations, BaseShapes.Kind.STANDING)).rebuild();
        HitRig turned = headTurned(animated, animations, BaseShapes.Kind.STANDING, 85, 0);
        double worst = 0;
        for (int box = 0; box < turned.boxCount(); box++) {
            if (turned.boxPart(box) != HitPart.HEAD) {
                continue;
            }
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        worst = Math.max(worst, distanceOutside(envelope, turned.boxCorner(box, sx, sy, sz)));
                    }
                }
            }
        }
        assertEquals(true, worst > 0.01, "头部转向 85° 却没有产生任何缺口，测例已失效: " + worst);
    }

    private static HitRig headTurned(RigTemplate animated, JsonObject animations,
                                     BaseShapes.Kind kind, double yaw, double pitch) {
        String base = switch (kind) {
            case STANDING -> "walk";
            case SNEAKING -> "sneak";
            case PRONE -> "climbing";
            case RIDING -> "ride";
        };
        HitRigBuilder builder = new HitRigBuilder(animated);
        builder.reset();
        new AnimationPoseSampler(animations).apply(builder, base, 0.0, null);
        // 头部相对身体再转一次：这是 kinetic.head_yaw / head_pitch 在渲染侧的效果。
        builder.rotate("Head", pitch, yaw, 0);
        return builder.rebuild();
    }

    private static double distanceOutside(HitRig envelope, double[] p) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < envelope.boxCount(); i++) {
            double dx = Math.max(0, Math.abs(p[0] - envelope.boxCenterX(i)) - envelope.boxHalfX(i));
            double dy = Math.max(0, Math.abs(p[1] - envelope.boxCenterY(i)) - envelope.boxHalfY(i));
            double dz = Math.max(0, Math.abs(p[2] - envelope.boxCenterZ(i)) - envelope.boxHalfZ(i));
            best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz));
        }
        return best;
    }
}
