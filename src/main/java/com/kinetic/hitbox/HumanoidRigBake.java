package com.kinetic.hitbox;

import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 从 Bedrock 几何烘焙命中骨架。
 *
 * <p>做法很简单，也是整套方案便宜的根本原因：**人形模型的部件本来就是盒子**。头部是 8×8×8 的立方体，
 * 躯干与四肢是长方体，因此不需要用凸包或逐骨骼 OBB 去"逼近"模型，直接把每个部件自己的立方体
 * 取并集得到盒，挂在同一根骨骼上即可——静止姿态下命中形状与画出来的几何**逐块重合**，
 * 不存在拟合误差，也不需要把任何逐骨骼数据放到网络上。
 *
 * <p>渲染用的装饰立方体（袖口斜切、帽子外层、头发）不进入命中形状：它们是可见的，但不是身体，
 * 按身体判定会在模型外面多出一圈"打得到但不该打"的判定；排除后命中形状严格落在身体几何内。
 */
public final class HumanoidRigBake {

    /**
     * 模型单位到格的换算：基岩几何是 `1/16` 格一个单位，**没有**额外系数。
     *
     * <p>原版玩家看起来矮一点，是因为 {@code PlayerRenderer.scale} 又乘了 {@code 0.9375}
     * （32 单位 × 0.9375 / 16 = 1.875 格）。KINETIC 在 {@code RenderPlayerEvent.Pre} 取消原版绘制后
     * 不再走那条路径，替换渲染只按 {@code width_scale}/{@code height_scale} 缩放，所以画出来是
     * `32 / 16 = 2.0` 格。命中形状必须跟画面对齐，因此这里**不带** `0.9375`；早先按它烘焙的
     * 结果整体小了 `6.25%`。
     *
     * <p>带 {@code height_scale}/{@code width_scale} 的模型另有一层缩放，见
     * {@link #bake(String, List, double, double)}。
     */
    public static final double MODEL_UNITS_TO_BLOCKS = 1.0 / 16.0;

    /** 一个部件：骨骼名候选、所属分区。骨骼名按归一化比较（忽略大小写与分隔符）。 */
    private record Part(String label, String[] boneNames, HitPart hitPart) {
    }

    private static final Part[] PARTS = {
            new Part("head", new String[]{"head"}, HitPart.HEAD),
            new Part("waist", new String[]{"upbody", "body", "torso"}, HitPart.BODY),
            new Part("chest", new String[]{"upperbody", "chest", "spine"}, HitPart.BODY),
            new Part("thigh_left", new String[]{"leftleg"}, HitPart.BODY),
            new Part("shin_left", new String[]{"leftlowerleg"}, HitPart.BODY),
            new Part("thigh_right", new String[]{"rightleg"}, HitPart.BODY),
            new Part("shin_right", new String[]{"rightlowerleg"}, HitPart.BODY),
            new Part("arm_left", new String[]{"leftarm"}, HitPart.BODY),
            new Part("forearm_left", new String[]{"leftforearm"}, HitPart.BODY),
            new Part("arm_right", new String[]{"rightarm"}, HitPart.BODY),
            new Part("forearm_right", new String[]{"rightforearm"}, HitPart.BODY)
    };

    private HumanoidRigBake() {
    }

    /** 用原版玩家缩放烘焙（宽高同比例）。 */
    public static RigTemplate bake(String modelKey, List<Bone> modelBones) {
        return bake(modelKey, modelBones, 1.0, 1.0);
    }

    /**
     * 用原版玩家缩放烘焙，并叠加模型自己的 {@code width_scale}/{@code height_scale}。
     *
     * @param widthScale  横向缩放（模型属性，未写时是 0.7）
     * @param heightScale 纵向缩放（同上）
     */
    public static RigTemplate bake(String modelKey, List<Bone> modelBones,
                                   double widthScale, double heightScale) {
        if (!(widthScale > 0) || !(heightScale > 0)) {
            throw new IllegalArgumentException("scale must be positive: "
                    + widthScale + "×" + heightScale);
        }
        if (Math.abs(widthScale - heightScale) > 1e-9) {
            // 非均匀缩放时，真实形状是 S·R 作用在静止形状上；构建器给的是 R·S（先缩放半长、
            // 再按未缩放的旋转基摆放）。两者在部件转过角度后角点不同，会同时出现漏判与误判。
            // 与其悄悄给出错形状，不如整组判不可用，交给调用方回退。
            throw new IllegalArgumentException("non-uniform model scale is unsupported: "
                    + widthScale + "×" + heightScale + " in " + modelKey);
        }
        return bakeScaled(modelKey, modelBones,
                MODEL_UNITS_TO_BLOCKS * widthScale,
                MODEL_UNITS_TO_BLOCKS * heightScale,
                MODEL_UNITS_TO_BLOCKS * widthScale);
    }

    /**
     * 烘焙一副命中骨架。
     *
     * @param modelKey    模型标识，用于诊断
     * @param modelBones  模型几何里的骨骼表（顺序任意）
     * @param unitsToBlocks 模型单位到格的换算
     * @throws IllegalArgumentException 缺少头部或躯干骨骼（无法构成有效命中形状）
     */
    private static RigTemplate bakeScaled(String modelKey, List<Bone> modelBones,
                                          double sx, double sy, double sz) {
        Map<String, Bone> byName = new LinkedHashMap<>();
        for (Bone bone : modelBones) {
            if (bone.name == null) {
                continue;
            }
            Bone previous = byName.put(normalize(bone.name), bone);
            if (previous != null) {
                // 归一化后同名会让部件挂到另一根骨骼的枢轴上，形状随错误枢轴摆动，重构不出来的错。
                throw new IllegalArgumentException("duplicate bone name after normalization: "
                        + previous.name + " / " + bone.name + " in " + modelKey);
            }
        }

        Map<String, Part> boneToPart = new LinkedHashMap<>();
        for (Part part : PARTS) {
            for (String candidate : part.boneNames()) {
                Bone bone = byName.get(candidate);
                if (bone != null && hasBodyGeometry(bone)) {
                    boneToPart.put(normalize(bone.name), part);
                    break;
                }
            }
        }
        if (!hasPart(boneToPart, HitPart.HEAD)) {
            throw new IllegalArgumentException("model has no head geometry: " + modelKey);
        }
        // 先要求躯干 + 四条肢体都在：少一条肢体会让"看得见却打不中"，
        // 这比多一圈判定更伤，所以宁可整具模型退回原版 AABB（由调用方处理）。
        requireAnyPart(boneToPart, new String[]{"waist", "chest"}, modelKey);
        for (String limb : new String[]{"arm_left", "arm_right", "thigh_left", "thigh_right"}) {
            requirePart(boneToPart, limb, modelKey);
        }

        // 骨骼表只需要"部件 + 它们的祖先"，其余装饰骨骼不进入命中骨架。
        Set<String> needed = new LinkedHashSet<>();
        for (String name : boneToPart.keySet()) {
            Bone bone = byName.get(name);
            int guard = 0;
            while (bone != null && guard++ < 64) {
                needed.add(normalize(bone.name));
                bone = bone.parent == null ? null : byName.get(normalize(bone.parent));
            }
        }

        List<RigBone> rigBones = new ArrayList<>(needed.size());
        Map<String, Integer> indexByName = new LinkedHashMap<>();
        // 几何里的骨骼顺序不保证父在子前，这里从每根需要的骨骼往上补齐，天然得到父先于子。
        for (Bone bone : modelBones) {
            if (bone.name == null || !needed.contains(normalize(bone.name))) {
                continue;
            }
            emitWithAncestors(bone, byName, indexByName, rigBones);
        }

        List<RigBox> primitives = new ArrayList<>();
        for (Map.Entry<String, Part> entry : boneToPart.entrySet()) {
            Integer index = indexByName.get(entry.getKey());
            if (index == null) {
                continue;
            }
            double[] box = bodyBounds(byName.get(entry.getKey()));
            if (box == null) {
                continue;
            }
            primitives.add(new RigBox(index,
                    (box[0] + box[3]) * 0.5, (box[1] + box[4]) * 0.5, (box[2] + box[5]) * 0.5,
                    (box[3] - box[0]) * 0.5, (box[4] - box[1]) * 0.5, (box[5] - box[2]) * 0.5,
                    entry.getValue().hitPart()));
        }

        return new RigTemplate(modelKey, rigBones, primitives, sx, sy, sz);
    }

    private static void emitWithAncestors(Bone bone, Map<String, Bone> byName,
                                          Map<String, Integer> indexByName, List<RigBone> out) {
        emitWithAncestors(bone, byName, indexByName, out, new LinkedHashSet<>());
    }

    private static void emitWithAncestors(Bone bone, Map<String, Bone> byName,
                                          Map<String, Integer> indexByName, List<RigBone> out,
                                          Set<String> visiting) {
        String key = normalize(bone.name);
        if (indexByName.containsKey(key)) {
            return;
        }
        if (!visiting.add(key)) {
            // 父链成环：模型是外部资产，这里必须给出可捕获的异常，而不是栈溢出。
            throw new IllegalArgumentException("cyclic bone parent chain at " + bone.name);
        }
        int parent = RigBone.ROOT;
        if (bone.parent != null) {
            Bone parentBone = byName.get(normalize(bone.parent));
            if (parentBone != null) {
                emitWithAncestors(parentBone, byName, indexByName, out, visiting);
                parent = indexByName.get(normalize(parentBone.name));
            }
        }
        visiting.remove(key);
        float[] pivot = bone.pivot == null ? new float[3] : bone.pivot;
        float[] rotation = bone.rotation == null ? new float[3] : bone.rotation;
        // 渲染空间：X 镜像、rx/ry 取反、rz 不变（与格式层的几何/关键帧构建一致）。
        indexByName.put(key, out.size());
        out.add(new RigBone(bone.name, parent,
                -pivot[0], pivot[1], pivot[2],
                -Math.toRadians(rotation[0]), -Math.toRadians(rotation[1]),
                Math.toRadians(rotation[2])));
    }

    private static void requireAnyPart(Map<String, Part> boneToPart, String[] labels,
                                       String modelKey) {
        for (String label : labels) {
            for (Part part : boneToPart.values()) {
                if (part.label().equals(label)) {
                    return;
                }
            }
        }
        throw new IllegalArgumentException(
                "model has no torso part (waist/chest): " + modelKey);
    }

    private static void requirePart(Map<String, Part> boneToPart, String label, String modelKey) {
        for (Part part : boneToPart.values()) {
            if (part.label().equals(label)) {
                return;
            }
        }
        throw new IllegalArgumentException(
                "model has no '" + label + "' part (unrecognized bone name): " + modelKey);
    }

    private static boolean hasPart(Map<String, Part> boneToPart, HitPart part) {
        for (Part value : boneToPart.values()) {
            if (value.hitPart() == part) {
                return true;
            }
        }
        return false;
    }

    private static int countParts(Map<String, Part> boneToPart, HitPart part) {
        int count = 0;
        for (Part value : boneToPart.values()) {
            if (value.hitPart() == part) {
                count++;
            }
        }
        return count;
    }

    private static boolean hasBodyGeometry(Bone bone) {
        return bodyBounds(bone) != null;
    }

    /**
     * 骨骼自身的身体几何包围盒（模型单位）。
     *
     * <p>只看**没有旋转**的立方体：带旋转的立方体在这两套内置模型里都是装饰（袖口斜切、眼白），
     * 把它们算进来会把命中形状撑到身体外面。
     */
    static double[] bodyBounds(Bone bone) {
        if (bone.cubes == null || bone.cubes.isEmpty()) {
            return null;
        }
        double[] box = null;
        for (Cube cube : bone.cubes) {
            if (isRotated(cube) || cube.origin == null || cube.size == null) {
                continue;
            }
            if (cube.size[0] <= 0 || cube.size[1] <= 0 || cube.size[2] <= 0) {
                // 退化立方体（导出工具的残留）不参与并集，否则会得到一个零体积的部件。
                continue;
            }
            // 立方体自己的 inflate 优先，没有就用骨骼的（与渲染侧一致）。
            double inflate = cube.inflate != null ? cube.inflate
                    : (bone.inflate != 0 ? bone.inflate : 0);
            // 渲染空间：X 镜像，所以 x 区间是 [-(origin+size)-inflate, -origin+inflate]。
            double x0 = -(cube.origin[0] + cube.size[0]) - inflate;
            double x1 = -cube.origin[0] + inflate;
            double y0 = cube.origin[1] - inflate;
            double y1 = cube.origin[1] + cube.size[1] + inflate;
            double z0 = cube.origin[2] - inflate;
            double z1 = cube.origin[2] + cube.size[2] + inflate;
            // 负 inflate 可能把单轴压成反向区间，先在这里归一化，别把倒置交给后面的 min/max。
            double tx = Math.min(x0, x1);
            x1 = Math.max(x0, x1);
            x0 = tx;
            double ty = Math.min(y0, y1);
            y1 = Math.max(y0, y1);
            y0 = ty;
            double tz = Math.min(z0, z1);
            z1 = Math.max(z0, z1);
            z0 = tz;
            if (box == null) {
                box = new double[]{x0, y0, z0, x1, y1, z1};
            } else {
                box[0] = Math.min(box[0], x0);
                box[1] = Math.min(box[1], y0);
                box[2] = Math.min(box[2], z0);
                box[3] = Math.max(box[3], x1);
                box[4] = Math.max(box[4], y1);
                box[5] = Math.max(box[5], z1);
            }
        }
        return box;
    }

    private static boolean isRotated(Cube cube) {
        if (cube.rotation == null) {
            return false;
        }
        for (float value : cube.rotation) {
            if (Math.abs(value) > 1e-6f) {
                return true;
            }
        }
        return false;
    }

    static String normalize(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }
}
