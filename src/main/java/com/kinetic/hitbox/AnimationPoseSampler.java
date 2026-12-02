package com.kinetic.hitbox;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从内置动画资源里采样骨骼姿态：只认**可确定性求值**的那一小部分语法。
 *
 * <p>为什么需要它：蹲伏、骑乘这类动作是循环动画，没有"静止帧"可取。要得到一副覆盖整个循环的
 * 基形，必须按相位采样再取包络。采样只在烘焙期发生，产物是一组固定的盒；运行期不碰动画数据。
 *
 * <p>刻意不实现完整 Molang：命中判定必须能在服务端确定复现，凡是依赖客户端状态的表达式
 * 本来就不该进入命中形状。这里只支持数值常量、关键帧表（取最近时间点）、
 * {@code kinetic.bone_rot('X').a}、以及 {@code base*(1-p) + c*p} 这种两项混合式。
 * 其它表达式按 0 处理并记入 {@link #unsupported()}，由调用方决定整组回退。
 */
final class AnimationPoseSampler {

    private static final Pattern BONE_ROT =
            Pattern.compile("kinetic\\.bone_rot\\('([^']+)'\\)\\.([xyz])");
    private static final Pattern BLEND = Pattern.compile(
            "(.+?)\\*\\(1-([A-Za-z0-9_.]+)\\)\\+\\(?(-?[0-9.]+)\\)?\\*([A-Za-z0-9_.]+)");
    private static final Pattern NUMBER = Pattern.compile("-?[0-9]+(\\.[0-9]+)?");

    private final JsonObject animations;
    private final Map<String, String> unsupported = new LinkedHashMap<>();
    /** 混合进度（{@code kinetic.prone_roll} 之类）。 */
    private double progress = 1.0;
    /** 头部朝向：烘焙包络时按区间扫过，避免把"头一转就漏 0.3 格"留成验收缺口。 */
    private double headYaw;
    private double headPitch;

    AnimationPoseSampler(JsonObject animationFile) {
        this.animations = animationFile;
    }

    void progress(double value) {
        this.progress = value;
    }

    /** 设定头部朝向（模型空间度数）。头部转动不属于身体轮廓，但会改变头部盒的占位。 */
    void head(double yaw, double pitch) {
        this.headYaw = yaw;
        this.headPitch = pitch;
    }

    boolean has(String animation) {
        JsonObject all = animations.getAsJsonObject("animations");
        return all != null && all.has(animation);
    }

    Map<String, String> unsupported() {
        return unsupported;
    }

    /**
     * 把某动作在 {@code time} 时刻的角度与位移写进 {@code builder}。
     *
     * @param upstream 解析 {@code bone_rot} 时读取的上游姿态；{@code null} 表示按 0 处理
     */
    void apply(HitRigBuilder builder, String animation, double time, AnimationPoseSampler upstream) {
        JsonObject all = animations.getAsJsonObject("animations");
        if (all == null || !all.has(animation)) {
            return;
        }
        JsonObject bones = all.getAsJsonObject(animation).getAsJsonObject("bones");
        if (bones == null) {
            return;
        }
        for (String bone : bones.keySet()) {
            JsonObject channels = bones.getAsJsonObject(bone);
            double[] rot = channel(channels, "rotation", time, upstream);
            double[] pos = channel(channels, "position", time, upstream);
            if (rot != null) {
                builder.rotate(bone, rot[0], rot[1], rot[2]);
            }
            if (pos != null) {
                // 动画位移是模型坐标：X 镜像，Y/Z 原样。
                builder.translate(bone, -pos[0], pos[1], pos[2]);
            }
        }
    }

    /**
     * 取某个通道在 {@code time} 时刻的值。
     *
     * <p>关键帧之间**线性插值**。这一点不能省：早先取"最近关键帧"，采样器在时间上就是分段常数，
     * 相位网格加密到 96 或 960 都只访问到同一批关键帧（实测 walk 三种密度去重后都是 20 个姿态），
     * 于是"包含所有相位"变成了空话——真实动画在关键帧之间是连续插值的，那些帧从未被覆盖。
     */
    private double[] channel(JsonObject channels, String name, double time, AnimationPoseSampler upstream) {
        if (!channels.has(name)) {
            return null;
        }
        JsonElement element = channels.get(name);
        if (element.isJsonArray()) {
            return triple(element.getAsJsonArray(), upstream);
        }
        if (!element.isJsonObject()) {
            return null;
        }
        JsonObject keys = element.getAsJsonObject();
        double best = Double.MAX_VALUE;
        double before = Double.NaN;
        double after = Double.NaN;
        for (String key : keys.keySet()) {
            double t;
            try {
                t = Double.parseDouble(key);
            } catch (NumberFormatException e) {
                continue;
            }
            double distance = Math.abs(t - time);
            if (distance < best) {
                best = distance;
            }
            if (t <= time && (Double.isNaN(before) || t > before)) {
                before = t;
            }
            if (t >= time && (Double.isNaN(after) || t < after)) {
                after = t;
            }
        }
        if (Double.isNaN(before) && Double.isNaN(after)) {
            return null;
        }
        if (Double.isNaN(before)) {
            return valueAt(keys, after, upstream);
        }
        if (Double.isNaN(after) || before == after) {
            return valueAt(keys, before, upstream);
        }
        double[] a = valueAt(keys, before, upstream);
        double[] b = valueAt(keys, after, upstream);
        if (a == null || b == null) {
            return a != null ? a : b;
        }
        double k = (time - before) / (after - before);
        return new double[]{
                a[0] + (b[0] - a[0]) * k,
                a[1] + (b[1] - a[1]) * k,
                a[2] + (b[2] - a[2]) * k};
    }

    private double[] valueAt(JsonObject keys, double key, AnimationPoseSampler upstream) {
        String name = formatKey(keys, key);
        if (name == null) {
            return null;
        }
        JsonElement value = keys.get(name);
        if (value.isJsonObject() && value.getAsJsonObject().has("post")) {
            value = value.getAsJsonObject().get("post");
        }
        return value.isJsonArray() ? triple(value.getAsJsonArray(), upstream) : null;
    }

    private static String formatKey(JsonObject keys, double key) {
        for (String candidate : keys.keySet()) {
            try {
                if (Double.compare(Double.parseDouble(candidate), key) == 0) {
                    return candidate;
                }
            } catch (NumberFormatException ignored) {
                // 非数值键（如元数据）直接跳过。
            }
        }
        return null;
    }

    private double[] triple(JsonArray array, AnimationPoseSampler upstream) {
        if (array.size() < 3) {
            return null;
        }
        return new double[]{
                scalar(array.get(0), upstream),
                scalar(array.get(1), upstream),
                scalar(array.get(2), upstream)};
    }

    private double scalar(JsonElement element, AnimationPoseSampler upstream) {
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            return element.getAsDouble();
        }
        if (!element.isJsonPrimitive()) {
            return 0;
        }
        String text = element.getAsString().trim();
        if (NUMBER.matcher(text).matches()) {
            return Double.parseDouble(text);
        }
        AnimationPoseSampler source = upstream == null ? this : upstream;
        try {
            double value = new PoseExpression(text, source::pose, progress, headYaw, headPitch)
                    .evaluate();
            if (!Double.isFinite(value)) {
                // `1/0`、`0/0` 语法合法但结果是 Inf/NaN：必须当作"求不出来"，
                // 否则它会一路流进盒尺寸，最后在 RigBox 的校验里抛异常而不是回退。
                unsupported.put(text, "non-finite: " + value);
                return 0;
            }
            return value;
        } catch (RuntimeException e) {
            // 不认识的写法一律记下来：上层据此整组回退，绝不静默当成 0。
            unsupported.put(text, e.getMessage() == null ? text : e.getMessage());
            return 0;
        }
    }

    private double[] pose(String bone) {
        return cached == null ? null : cached.get(bone);
    }

    private Map<String, double[]> cached;

    /** 记录"刚应用完的这一层"的骨骼角度，供下游层读 {@code bone_rot}。 */
    void snapshot(HitRigBuilder builder) {
        RigBone[] bones = builder.template().bones();
        Map<String, double[]> map = new LinkedHashMap<>();
        for (int i = 0; i < bones.length; i++) {
            map.put(bones[i].name(), builder.rotationOf(i));
        }
        cached = map;
    }
}
