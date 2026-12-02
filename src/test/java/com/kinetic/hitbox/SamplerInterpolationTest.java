package com.kinetic.hitbox;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 采样器必须在关键帧之间**插值**。
 *
 * <p>早先取"最近关键帧"，采样器在时间上就是分段常数：相位网格加密到 96 或 960 都只访问同一批
 * 关键帧（实测 walk 去重后都是 20 个姿态）。后果是"包络包含所有相位"变成空话——真实动画在
 * 关键帧之间是连续的，而包含性测试再怎么加密也只在同一批离散姿态上打转。
 *
 * <p>这一条直接测"不同时刻给出不同姿态"，是那条缺陷的最小反例。
 */
class SamplerInterpolationTest {

    @Test
    void distinctPhasesProduceDistinctPoses() {
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject animations = BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);

        // walk 是 1 秒循环、关键帧间隔 1/12 秒；取关键帧之间的四点，它们必须互不相同。
        Set<String> poses = new LinkedHashSet<>();
        for (int i = 0; i < 96; i++) {
            poses.add(signature(animated, animations, "walk", i / 96.0));
        }
        assertTrue(poses.size() > 30,
                "96 个相位只产生 " + poses.size() + " 个不同姿态，采样器仍在取最近关键帧");
    }

    @Test
    void interpolationStaysInsideTheBakedEnvelope() {
        // 插值帧是真实动画的一部分，包络必须罩住它们——这正是"加密相位"要验证的东西。
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject animations = BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);
        HitRig envelope = new HitRigBuilder(
                BaseShapes.bake(animated, animations, BaseShapes.Kind.STANDING)).rebuild();

        for (int i = 0; i < 480; i++) {
            HitRig actual = actualRig(animated, animations, "walk", i / 480.0);
            for (int box = 0; box < actual.boxCount(); box++) {
                for (int sx = -1; sx <= 1; sx += 2) {
                    for (int sy = -1; sy <= 1; sy += 2) {
                        for (int sz = -1; sz <= 1; sz += 2) {
                            double[] c = actual.boxCorner(box, sx, sy, sz);
                            assertTrue(envelope.contains(c[0], c[1], c[2]),
                                    "插值帧越界: phase=" + (i / 480.0));
                        }
                    }
                }
            }
        }
    }

    private static String signature(RigTemplate animated, JsonObject animations,
                                    String animation, double phase) {
        HitRig rig = actualRig(animated, animations, animation, phase);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < rig.boxCount(); i++) {
            out.append(String.format("%.4f,%.4f,%.4f;",
                    rig.boxCenterX(i), rig.boxCenterY(i), rig.boxCenterZ(i)));
        }
        return out.toString();
    }

    private static HitRig actualRig(RigTemplate animated, JsonObject animations,
                                    String animation, double phase) {
        HitRigBuilder builder = new HitRigBuilder(animated);
        builder.reset();
        new AnimationPoseSampler(animations).apply(builder, animation, phase, null);
        return builder.rebuild();
    }
}
