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

    /** 每副基形采样多少个相位。24 个相位对 1 秒循环约合每 42 ms 一个，够密。 */
    private static final int PHASES = 24;

    /** 侧滚参数离散成几档；匍匐的 {@code prone_roll} 从 0 到 1，取 4 档足够。 */
    private static final int ROLL_STEPS = 4;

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
        int boxes = animated.boxCount();
        double[] min = new double[boxes * 3];
        double[] max = new double[boxes * 3];
        java.util.Arrays.fill(min, Double.MAX_VALUE);
        java.util.Arrays.fill(max, -Double.MAX_VALUE);

        HitRigBuilder builder = new HitRigBuilder(animated);
        boolean any = false;
        for (int phase = 0; phase < PHASES; phase++) {
            double t = length * phase / PHASES;
            if (overlay == null) {
                builder.reset();
                sampler.apply(builder, kind.base, t, null);
                absorb(builder, min, max);
                any = true;
                continue;
            }
            // 覆盖层里的 `bone_rot('X')` 读的是**上游层**在同一时刻留下的角度，
            // 所以先单独把上游层算一遍，做成只读快照，再逐档侧滚叠加。
            HitRigBuilder upstreamBuilder = new HitRigBuilder(animated);
            upstreamBuilder.reset();
            sampler.apply(upstreamBuilder, kind.base, t, null);
            AnimationPoseSampler upstream = new AnimationPoseSampler(animations);
            upstream.snapshot(upstreamBuilder);
            for (int step = 0; step <= ROLL_STEPS; step++) {
                overlay.progress((double) step / ROLL_STEPS);
                builder.reset();
                sampler.apply(builder, kind.base, t, null);
                overlay.apply(builder, kind.overlay, t, upstream);
                absorb(builder, min, max);
                any = true;
            }
        }
        if (!any) {
            return null;
        }
        return envelopeTemplate(animated, min, max);
    }

    private static void absorb(HitRigBuilder builder, double[] min, double[] max) {
        HitRig rig = builder.rebuild();
        for (int i = 0; i < rig.boxCount(); i++) {
            int b = i * 3;
            min[b] = Math.min(min[b], rig.boxCenterX(i) - rig.boxHalfX(i));
            min[b + 1] = Math.min(min[b + 1], rig.boxCenterY(i) - rig.boxHalfY(i));
            min[b + 2] = Math.min(min[b + 2], rig.boxCenterZ(i) - rig.boxHalfZ(i));
            max[b] = Math.max(max[b], rig.boxCenterX(i) + rig.boxHalfX(i));
            max[b + 1] = Math.max(max[b + 1], rig.boxCenterY(i) + rig.boxHalfY(i));
            max[b + 2] = Math.max(max[b + 2], rig.boxCenterZ(i) + rig.boxHalfZ(i));
        }
    }

    /** 把格单位的包络换回模型单位，装成一副"单根骨骼、盒已固定"的模板。 */
    private static RigTemplate envelopeTemplate(RigTemplate animated, double[] min, double[] max) {
        double sx = animated.scaleX();
        double sy = animated.scaleY();
        double sz = animated.scaleZ();
        List<RigBone> bones = List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0));
        List<RigBox> boxes = new ArrayList<>(min.length / 3);
        for (int i = 0; i < min.length / 3; i++) {
            int b = i * 3;
            double cx = (min[b] + max[b]) / 2 / sx;
            double cy = (min[b + 1] + max[b + 1]) / 2 / sy;
            double cz = (min[b + 2] + max[b + 2]) / 2 / sz;
            double hx = (max[b] - min[b]) / 2 / sx;
            double hy = (max[b + 1] - min[b + 1]) / 2 / sy;
            double hz = (max[b + 2] - min[b + 2]) / 2 / sz;
            HitPart part = animated.boxes()[i].part();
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
