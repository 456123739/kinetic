package com.kinetic.hitbox;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 包含性验收（计划里的 G1）：**动画在任意相位、任意侧滚下产生的真实盒，都必须落在基形包络内。**
 *
 * <p>这条决定了"会不会出现打到模型却没有伤害"。包络是保守的并集，所以只要采样密度足够，
 * 包含关系就恒成立；测例的作用正是守住"足够"二字——用远高于烘焙密度的相位与侧滚细网格重算真实盒，
 * 再逐顶点检查是否仍在包络里。
 *
 * <p>反过来，包络也不能大到离谱：同时输出相对静止姿态的体积增长，作为"贴合度"的诊断。
 * 这两个方向必须一起看，只报"全包含"会把一个罩住半个房间的形状也说成合格。
 */
class ContainmentTest {

    /** 明显高于烘焙密度（烘焙用 24 相位 × 5 档侧滚），用来发现采样遗漏。 */
    private static final int FINE_PHASES = 240;
    private static final int FINE_ROLLS = 41;

    private static final double[] CORNER = {-1, 1};

    @Test
    void everySampledPoseIsInsideItsBaseShape() {
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject animations = BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);

        List<RigTemplate> shapes = BaseShapes.bakeAll(animated, animations);
        BaseShapes.Kind[] kinds = BaseShapes.Kind.values();

        for (int k = 0; k < kinds.length; k++) {
            RigTemplate envelopeTemplate = shapes.get(k);
            assertNotNull(envelopeTemplate, kinds[k] + " 基形烘焙失败");
            HitRig envelope = new HitRigBuilder(envelopeTemplate).rebuild();

            int checked = 0;
            int outside = 0;
            double worst = 0;
            for (double[] sample : samples(animations, kinds[k])) {
                HitRig actual = actualRig(animated, animations, kinds[k], sample[0], sample[1]);
                for (int box = 0; box < actual.boxCount(); box++) {
                    for (double sx : CORNER) {
                        for (double sy : CORNER) {
                            for (double sz : CORNER) {
                                double[] corner = actual.boxCorner(box, (int) sx, (int) sy, (int) sz);
                                double x = corner[0];
                                double y = corner[1];
                                double z = corner[2];
                                checked++;
                                double depth = distanceOutside(envelope, x, y, z);
                                if (depth > 1e-6) {
                                    outside++;
                                    worst = Math.max(worst, depth);
                                }
                            }
                        }
                    }
                }
            }
            assertTrue(checked > 0, kinds[k] + " 没有采到任何样本");
            assertEquals(0, outside, kinds[k] + " 有 " + outside + "/" + checked
                    + " 个顶点落在包络外，最远 " + String.format("%.4f", worst) + " 格");
        }
    }

    @Test
    void envelopeIsNotAbsurdlyLargerThanTheRestPose() {
        // 只证明"全包含"是不够的：一个罩住整个身体的盒子也能全包含。
        // 这里用体积比做上界诊断，数值超预期就说明包络正在退化成"大盒子"。
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject animations = BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);
        List<RigTemplate> shapes = BaseShapes.bakeAll(animated, animations);

        double rest = volume(new HitRigBuilder(animated));
        for (int i = 0; i < shapes.size(); i++) {
            double grown = volume(new HitRigBuilder(shapes.get(i)));
            double ratio = grown / rest;
            System.out.printf("  基形 %-9s 体积 %.4f m³（静止 %.4f，×%.2f）%n",
                    BaseShapes.Kind.values()[i], grown, rest, ratio);
            // 上界是"不能退化成大盒子"的告警线，不是贴合目标。
            // 匍匐最接近上限：它的包络覆盖 prone_roll 从 0 到 1 的整个侧滚区间（平躺→侧躺），
            // 体积自然最大。要收紧只能按侧滚分档成多副形状，那是明确的下一步交易。
            assertTrue(ratio < 7.5, BaseShapes.Kind.values()[i] + " 体积膨胀 " + ratio + " 倍，包络已失去意义");
        }
    }

    private static double volume(HitRigBuilder builder) {
        HitRig rig = builder.rebuild();
        double sum = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            sum += 8 * rig.boxHalfX(i) * rig.boxHalfY(i) * rig.boxHalfZ(i);
        }
        return sum;
    }

    /** 一个盒落在外面时，用它与包络某个盒的最大重叠量粗略表示越界深度。 */
    private static double distanceOutside(HitRig envelope, double x, double y, double z) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < envelope.boxCount(); i++) {
            double dx = Math.max(0, Math.abs(x - envelope.boxCenterX(i)) - envelope.boxHalfX(i));
            double dy = Math.max(0, Math.abs(y - envelope.boxCenterY(i)) - envelope.boxHalfY(i));
            double dz = Math.max(0, Math.abs(z - envelope.boxCenterZ(i)) - envelope.boxHalfZ(i));
            best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz));
        }
        return best;
    }

    /** 细网格采样：{相位比例, 侧滚比例}。非匍匐基形只用一行（侧滚不参与）。 */
    private static double[][] samples(JsonObject animations, BaseShapes.Kind kind) {
        boolean rolled = kind == BaseShapes.Kind.PRONE;
        if (!rolled) {
            double[][] result = new double[FINE_PHASES][2];
            for (int i = 0; i < FINE_PHASES; i++) {
                result[i] = new double[]{(double) i / FINE_PHASES, 0};
            }
            return result;
        }
        double[][] result = new double[FINE_PHASES * FINE_ROLLS][2];
        int at = 0;
        for (int i = 0; i < FINE_PHASES; i++) {
            for (int r = 0; r < FINE_ROLLS; r++) {
                result[at++] = new double[]{(double) i / FINE_PHASES, (double) r / (FINE_ROLLS - 1)};
            }
        }
        return result;
    }

    /** 用与烘焙时相同的层叠方式，重算某一相位下的真实盒。 */
    private static HitRig actualRig(RigTemplate animated, JsonObject animations,
                                    BaseShapes.Kind kind, double phase, double roll) {
        String base = switch (kind) {
            case STANDING -> "walk";
            case SNEAKING -> "sneak";
            case PRONE -> "climbing";
            case RIDING -> "ride";
        };
        double length = length(animations, base);
        double time = length * phase;
        HitRigBuilder builder = new HitRigBuilder(animated);
        builder.reset();
        new AnimationPoseSampler(animations).apply(builder, base, time, null);
        if (kind == BaseShapes.Kind.PRONE) {
            HitRigBuilder upstreamBuilder = new HitRigBuilder(animated);
            upstreamBuilder.reset();
            new AnimationPoseSampler(animations).apply(upstreamBuilder, base, time, null);
            AnimationPoseSampler upstream = new AnimationPoseSampler(animations);
            upstream.snapshot(upstreamBuilder);
            AnimationPoseSampler overlay = new AnimationPoseSampler(animations);
            overlay.progress(roll);
            overlay.apply(builder, "prone:action:idle", time, upstream);
        }
        return builder.rebuild();
    }

    private static double length(JsonObject animations, String animation) {
        JsonObject all = animations.getAsJsonObject("animations");
        JsonObject node = all.getAsJsonObject(animation);
        return node.has("animation_length") ? node.get("animation_length").getAsDouble() : 1.0;
    }
}
