package com.kinetic.hitbox;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 四组基形：站立（含步态摆幅）、蹲伏、匍匐、骑乘。
 *
 * <p>每组基形是**一组固定在模型空间里的盒**，不是一段骨骼姿态。原因很实在：蹲伏与骑乘都是
 * 循环动画，左右腿反相摆动，取任何一帧都只是半个循环；而盒包络把所有相位一次性包住，
 * 运行期也就不再需要骨架——只做"取基形 + 刚体旋转射线"。
 *
 * <p>包络是**从源模型的骨架采样出来的**：按相位把动画角度施加到 {@link HitRigBuilder}，
 * 逐盒取并集。这样形状与资源始终一致；资源改动会让包络自己跟着变，不存在手工抄常量的漂移。
 *
 * <p>包络只会变大不会变小：某相位下盒的真实朝向被它自己的轴对齐包围盒替代，取并集后仍包含
 * 全部相位。宁可外凸也不漏判，这与计划里的单向包含口径一致。
 */
public final class BaseShapes {

    /** 每副基形采样多少个相位。24 相位曾漏掉关键帧之间的极值（实测越界 0.005 格），现在加密。 */
    private static final int PHASES = 96;

    /**
     * 每个肢体盒沿最长轴切成几段再做包络。
     *
     * <p>实测过 3 段：体积反而从 2.3 倍涨到 3.1 倍。原因是膨胀的主因不是盒太长，而是**摆幅**——
     * 每段的轴对齐包络仍然罩住各自的扇形，三段相加自然更胖。所以保持不分段；
     * 要真正收紧只能把扇形拆成多簇盒（更多盒、更贵），那是另一笔交易。
     */
    private static final int SEGMENTS = 1;

    /** 侧滚参数离散成几档；匍匐的 {@code prone_roll} 从 0 到 1，取 10 档（4 档时实测会漏 0.01 格）。 */
    private static final int ROLL_STEPS = 10;

    /**
     * 包络在每根轴上额外放宽的量（格）。
     *
     * <p>两件事都靠它兜住：一是采样极值角点正好落在包络面上，而运行期还要经过一次旋转与一次
     * 逆变换，浮点误差足以把它推到面外一个 ulp；二是侧滚这类连续参数只能离散采样，两个采样点
     * 之间的真实姿态会略微越过包络——实测 11 档侧滚时最远 0.0062 格。
     *
     * <p>取 `0.008` 格（约 1/125 格，0.5% 个方块）同时覆盖两者，肉眼与手感上都不可见。
     * 这是**代价明确**的保守：宁可每个盒大一点，也不要出现偶发的"打中却没伤害"。
     */
    private static final double SLACK = 0.008;

    private BaseShapes() {
    }

    /** 一组基形对应的资源动作与层叠方式。 */
    public enum Kind {
        /** 站立：静止姿态叠加 {@code walk} 循环的摆幅。 */
        STANDING("walk", null),
        /** 蹲伏：{@code sneak} 循环；身体在整段里持续起伏，必须取包络。 */
        SNEAKING("sneak", null),
        /** 匍匐：{@code climbing} 打底，再叠 {@code prone:action:idle} 的侧滚混合。 */
        PRONE("climbing", "prone:action:idle"),
        /** 骑乘：{@code ride} 循环。 */
        RIDING("ride", null);

        private final String base;
        private final String overlay;

        Kind(String base, String overlay) {
            this.base = base;
            this.overlay = overlay;
        }
    }

    /**
     * 烘焙四组基形。
     *
     * @param animated 由模型几何烘焙出的骨架模板（11 盒）
     * @param animations 模型的 {@code animations} 资源对象
     * @return 顺序与 {@link Kind} 一致；任一基形无法确定求值时对应位置为 {@code null}
     */
    public static List<RigTemplate> bakeAll(RigTemplate animated, JsonObject animations) {
        List<RigTemplate> result = new ArrayList<>(Kind.values().length);
        for (Kind kind : Kind.values()) {
            result.add(bake(animated, animations, kind));
        }
        return result;
    }

    /** 烘焙单副基形；资源缺少对应动作时返回 {@code null}。 */
    public static RigTemplate bake(RigTemplate animated, JsonObject animations, Kind kind) {
        return bake(animated, animations, kind, animated);
    }

    /**
     * 只覆盖侧滚区间 {@code [rollFrom, rollTo]} 的匍匐包络。
     *
     * <p>为什么需要它：把 {@code prone_roll} 从平躺到侧躺整段并成一副形状时，体积会涨到静止姿态的
     * 6.7 倍——腿、臂、头在这两个极端位置各扫一遍，并集自然肥。按侧滚分段后，每段只覆盖
     * 一小段摆幅，形状能贴着身体走，代价是要多副形状并按 {@code prone_roll} 选。
     *
     * <p>当前不接入运行期，只用于对比出图与评审。
     */
    public static RigTemplate bakeProneBand(RigTemplate animated, JsonObject animations,
                                            double rollFrom, double rollTo) {
        return bake(animated, animations, Kind.PRONE, animated, rollFrom, rollTo);
    }

    private static RigTemplate bake(RigTemplate source, JsonObject animations, Kind kind,
                                    RigTemplate animated) {
        return bake(animated, animations, kind, animated, 0.0, 1.0);
    }

    private static RigTemplate bake(RigTemplate source, JsonObject animations, Kind kind,
                                    RigTemplate animated, double rollFrom, double rollTo) {
        AnimationPoseSampler sampler = new AnimationPoseSampler(animations);
        if (!sampler.has(kind.base)) {
            return null;
        }
        AnimationPoseSampler overlay = kind.overlay == null
                ? null : new AnimationPoseSampler(animations);
        if (overlay != null && !overlay.has(kind.overlay)) {
            return null;
        }

        double length = length(animations, kind.base);
        RigTemplate sampledForSize = split(animated);
        int boxes = sampledForSize.boxCount();
        double[] min = new double[boxes * 3];
        double[] max = new double[boxes * 3];
        java.util.Arrays.fill(min, Double.MAX_VALUE);
        java.util.Arrays.fill(max, -Double.MAX_VALUE);

        RigTemplate sampled = sampledForSize;
        HitRigBuilder builder = new HitRigBuilder(sampled);
        boolean any = false;
        for (int phase = 0; phase < PHASES; phase++) {
            double t = length * phase / PHASES;
            if (overlay == null) {
                builder.reset();
                sampler.apply(builder, kind.base, t, null);
                if (!absorb(builder, min, max)) {
                    return null;
                }
                any = true;
                continue;
            }
            // 覆盖层里的 `bone_rot('X')` 读的是**上游层**在同一时刻留下的角度，
            // 所以先单独把上游层算一遍，做成只读快照，再逐档侧滚叠加。
            HitRigBuilder upstreamBuilder = new HitRigBuilder(sampled);
            upstreamBuilder.reset();
            sampler.apply(upstreamBuilder, kind.base, t, null);
            AnimationPoseSampler upstream = new AnimationPoseSampler(animations);
            upstream.snapshot(upstreamBuilder);
            for (int step = 0; step <= ROLL_STEPS; step++) {
                double roll = rollFrom + (rollTo - rollFrom) * step / ROLL_STEPS;
                overlay.progress(roll);
                builder.reset();
                sampler.apply(builder, kind.base, t, null);
                overlay.apply(builder, kind.overlay, t, upstream);
                if (!absorb(builder, min, max)) {
                    return null;
                }
                any = true;
            }
        }
        if (!any) {
            return null;
        }
        if (!sampler.unsupported().isEmpty()
                || (overlay != null && !overlay.unsupported().isEmpty())) {
            // 有表达式没法确定性求值：整组判不可用，绝不静默把它当成 0 继续。
            // 早先 prone 层的 70° 侧滚与侧移就是这样丢的，形状与画面对不上而测试全绿。
            return null;
        }
        return envelopeTemplate(animated, sampled, min, max);
    }

    /**
     * 按某副基形的层叠方式，算出**动画在给定相位／侧滚下的真实盒**。
     *
     * <p>供包含性校验与出图使用：图上要把"形状"和"模型"画在一起才能判读漏判与多判，
     * 而模型侧必须走与烘焙相同的采样路径，不能另写一套。
     */
    public static HitRig sampleRig(RigTemplate animated, JsonObject animations, Kind kind,
                                   double phase, double roll) {
        double length = length(animations, kind.base);
        double time = length * phase;
        HitRigBuilder builder = new HitRigBuilder(animated);
        builder.reset();
        AnimationPoseSampler sampler = new AnimationPoseSampler(animations);
        sampler.apply(builder, kind.base, time, null);
        if (kind.overlay != null) {
            HitRigBuilder upstreamBuilder = new HitRigBuilder(animated);
            upstreamBuilder.reset();
            new AnimationPoseSampler(animations).apply(upstreamBuilder, kind.base, time, null);
            AnimationPoseSampler upstream = new AnimationPoseSampler(animations);
            upstream.snapshot(upstreamBuilder);
            AnimationPoseSampler overlay = new AnimationPoseSampler(animations);
            overlay.progress(roll);
            overlay.apply(builder, kind.overlay, time, upstream);
        }
        return builder.rebuild();
    }

    /**
     * 把某个动画在给定相位下的姿态施加到任意模板上并重建。
     *
     * <p>给探针与出图用：网格模板（每立方体一盒）与部件模板（每部件一盒）必须走同一套姿态，
     * 否则两者的差异里会混进姿态差，看不出"盒拟合立方体"这一步本身的误差。
     */
    public static HitRig poseRig(RigTemplate template, JsonObject animations,
                                 String animation, double phase) {
        HitRigBuilder builder = new HitRigBuilder(template);
        builder.reset();
        new AnimationPoseSampler(animations).apply(builder, animation,
                length(animations, animation) * phase, null);
        return builder.rebuild();
    }

    private static boolean absorb(HitRigBuilder builder, double[] min, double[] max) {
        HitRig rig = builder.rebuild();
        if (!rig.isBuilt()) {
            // 重建因非有限值未发布：整组判不可用，别拿半份或 NaN 形状继续。
            return false;
        }
        for (int i = 0; i < rig.boxCount(); i++) {
            int b = i * 3;
            min[b] = Math.min(min[b], rig.boxCenterX(i) - rig.boxHalfX(i));
            min[b + 1] = Math.min(min[b + 1], rig.boxCenterY(i) - rig.boxHalfY(i));
            min[b + 2] = Math.min(min[b + 2], rig.boxCenterZ(i) - rig.boxHalfZ(i));
            max[b] = Math.max(max[b], rig.boxCenterX(i) + rig.boxHalfX(i));
            max[b + 1] = Math.max(max[b + 1], rig.boxCenterY(i) + rig.boxHalfY(i));
            max[b + 2] = Math.max(max[b + 2], rig.boxCenterZ(i) + rig.boxHalfZ(i));
        }
        return true;
    }

    /** 把每个盒沿最长轴切成若干段：段越小，摆幅下的轴对齐包络越贴合。 */
    private static RigTemplate split(RigTemplate source) {
        List<RigBox> boxes = new ArrayList<>(source.boxes().length * SEGMENTS);
        for (RigBox box : source.boxes()) {
            int axis = box.hx() >= box.hy() && box.hx() >= box.hz() ? 0
                    : (box.hy() >= box.hz() ? 1 : 2);
            double[] half = {box.hx(), box.hy(), box.hz()};
            double[] center = {box.cx(), box.cy(), box.cz()};
            double step = half[axis] * 2 / SEGMENTS;
            for (int i = 0; i < SEGMENTS; i++) {
                double[] c = center.clone();
                double[] h = half.clone();
                c[axis] = center[axis] - half[axis] + step * (i + 0.5);
                h[axis] = half[axis] / SEGMENTS;
                boxes.add(new RigBox(box.bone(), c[0], c[1], c[2], h[0], h[1], h[2], box.part()));
            }
        }
        return new RigTemplate(source.modelKey() + "/split", List.of(source.bones()),
                boxes, source.scaleX(), source.scaleY(), source.scaleZ());
    }

    /** 把格单位的包络换回模型单位，装成一副"单根骨骼、盒已固定"的模板。 */
    private static RigTemplate envelopeTemplate(RigTemplate animated, RigTemplate sampled,
                                                double[] min, double[] max) {
        double sx = animated.scaleX();
        double sy = animated.scaleY();
        double sz = animated.scaleZ();
        List<RigBone> bones = List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0));
        List<RigBox> boxes = new ArrayList<>(min.length / 3);
        for (int i = 0; i < min.length / 3; i++) {
            int b = i * 3;
            min[b] -= SLACK;
            max[b] += SLACK;
            min[b + 1] -= SLACK;
            max[b + 1] += SLACK;
            min[b + 2] -= SLACK;
            max[b + 2] += SLACK;
            double cx = (min[b] + max[b]) / 2 / sx;
            double cy = (min[b + 1] + max[b + 1]) / 2 / sy;
            double cz = (min[b + 2] + max[b + 2]) / 2 / sz;
            double hx = (max[b] - min[b]) / 2 / sx;
            double hy = (max[b + 1] - min[b + 1]) / 2 / sy;
            double hz = (max[b + 2] - min[b + 2]) / 2 / sz;
            HitPart part = sampled.boxes()[i].part();
            boxes.add(new RigBox(0, cx, cy, cz, Math.max(hx, 1e-4), Math.max(hy, 1e-4),
                    Math.max(hz, 1e-4), part));
        }
        return new RigTemplate(animated.modelKey() + "/base", bones, boxes, sx, sy, sz);
    }

    private static double length(JsonObject animations, String animation) {
        JsonObject all = animations.getAsJsonObject("animations");
        if (all == null || !all.has(animation)) {
            return 1.0;
        }
        JsonObject node = all.getAsJsonObject(animation);
        return node.has("animation_length") ? node.get("animation_length").getAsDouble() : 1.0;
    }

    /** 从模型资源读动画表；调用方负责关闭流与异常处理。 */
    public static JsonObject readAnimations(Reader reader) {
        return JsonParser.parseReader(reader).getAsJsonObject();
    }

    /** 便于测试：从 classpath 读取某个模型的动画表。 */
    public static JsonObject readAnimationsFromClasspath(String modelPath) {
        try (Reader reader = new InputStreamReader(
                BaseShapes.class.getResourceAsStream(modelPath), StandardCharsets.UTF_8)) {
            return readAnimations(reader);
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + modelPath, e);
        }
    }
}
