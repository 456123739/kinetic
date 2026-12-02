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

    AnimationPoseSampler(JsonObject animationFile) {
        this.animations = animationFile;
    }

    void progress(double value) {
        this.progress = value;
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
        String nearest = null;
        double best = Double.MAX_VALUE;
        for (String key : keys.keySet()) {
            double t;
            try {
                t = Double.parseDouble(key);
            } catch (NumberFormatException e) {
                continue;
            }
            if (Math.abs(t - time) < best) {
                best = Math.abs(t - time);
                nearest = key;
            }
        }
        if (nearest == null) {
            return null;
        }
        JsonElement value = keys.get(nearest);
        if (value.isJsonObject() && value.getAsJsonObject().has("post")) {
            value = value.getAsJsonObject().get("post");
        }
        return value.isJsonArray() ? triple(value.getAsJsonArray(), upstream) : null;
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
        Matcher blend = BLEND.matcher(text.replace(" ", ""));
        if (blend.matches() && blend.group(2).equals(blend.group(4))) {
            double constant = Double.parseDouble(blend.group(3));
            return expression(blend.group(1), upstream) * (1 - progress) + constant * progress;
        }
        if (text.contains("kinetic.head_yaw") || text.contains("kinetic.head_pitch")) {
            return 0;
        }
        Matcher bone = BONE_ROT.matcher(text);
        if (bone.matches()) {
            return expression(text, upstream);
        }
        unsupported.put(text, text);
        return 0;
    }

    /** 解析 `kinetic.bone_rot('X').a` 这类基值；解析不了就记一笔并按 0。 */
    private double expression(String text, AnimationPoseSampler upstream) {
        Matcher bone = BONE_ROT.matcher(text.trim());
        if (bone.matches() && upstream != null) {
            double[] rot = upstream.pose(bone.group(1));
            if (rot != null) {
                return switch (bone.group(2)) {
                    case "x" -> rot[0];
                    case "y" -> rot[1];
                    default -> rot[2];
                };
            }
            return 0;
        }
        if (NUMBER.matcher(text.trim()).matches()) {
            return Double.parseDouble(text.trim());
        }
        unsupported.put(text, text);
        return 0;
    }

    /**
     * 上游姿态里某根骨骼的角度（模型 JSON 原始度数）。
     *
     * <p>这里不缓存：一次采样的骨骼数只有十几根，为它维护一张表反而容易忘记清空。
     * 需要时由 {@link #snapshot(HitRigBuilder)} 在应用整层之后取。
     */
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
