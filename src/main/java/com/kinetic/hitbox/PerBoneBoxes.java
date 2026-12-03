package com.kinetic.hitbox;

import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 每根带几何的骨骼一个盒：形状在**骨骼空间**里定义，因此随骨骼旋转。
 *
 * <p>与 {@link HumanoidRigBake} 的区别是覆盖范围。后者只给 11 个"身体部件"建盒，
 * 脚、头发、衣物饰件等骨骼完全没有盒——那些几何看得见却打不到。实测（260×260 顶视、
 * 按网格轮廓面积归一）：站立漏判 9.06%、匍匐 3.67%。本类按"每根带立方体的骨骼一个盒"
 * 建形状，同一指标降到 0.00%，代价是盒数从 11 涨到 35 左右。
 *
 * <p>这也是 Source 系引擎的做法：{@code mstudiobbox_t} 是"某根骨骼空间里的轴对齐盒"，
 * 因此天然跟着骨骼动。本项目模型是方块人，肢体本身就是长方体，所以**一根骨骼一个盒在骨骼
 * 空间里就是精确形状**——不需要胶囊，也不需要凸包：胶囊内切于长方体，会在八个角上漏判。
 */
public final class PerBoneBoxes {

    /** 头部骨骼（归一化比较）。只有它算 HEAD，其余一律 BODY。 */
    private static final String HEAD_BONE = "head";

    private PerBoneBoxes() {
    }

    /**
     * 每根带立方体的骨骼 → 一个骨骼空间盒（该骨骼全部立方体在渲染空间的并集）。
     *
     * @param bones         模型骨骼（基岩 `minecraft:geometry.bones`）
     * @param widthScale    渲染侧宽度缩放，与 {@link HumanoidRigBake} 同义
     * @param heightScale   渲染侧高度缩放
     */
    public static RigTemplate bake(String key, List<Bone> bones,
                                   double widthScale, double heightScale) {
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        for (Bone bone : bones) {
            int parent = bone.parent == null ? RigBone.ROOT : index.get(bone.parent);
            float[] pivot = bone.pivot == null ? new float[]{0, 0, 0} : bone.pivot;
            float[] rotation = bone.rotation == null ? new float[]{0, 0, 0} : bone.rotation;
            index.put(bone.name, rigBones.size());
            rigBones.add(new RigBone(bone.name, parent,
                    -pivot[0], pivot[1], pivot[2],
                    -Math.toRadians(rotation[0]),
                    -Math.toRadians(rotation[1]),
                    Math.toRadians(rotation[2])));
        }

        List<RigBox> boxes = new ArrayList<>();
        for (Bone bone : bones) {
            double[] union = union(bone);
            if (union == null) {
                continue;
            }
            HitPart part = HEAD_BONE.equals(normalize(bone.name)) ? HitPart.HEAD : HitPart.BODY;
            boxes.add(new RigBox(index.get(bone.name),
                    (union[0] + union[3]) / 2, (union[1] + union[4]) / 2, (union[2] + union[5]) / 2,
                    (union[3] - union[0]) / 2, (union[4] - union[1]) / 2, (union[5] - union[2]) / 2,
                    part));
        }
        if (boxes.isEmpty()) {
            return null;
        }
        return new RigTemplate(key, rigBones, boxes,
                widthScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS,
                heightScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS,
                widthScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS);
    }

    public static RigTemplate bake(String key, List<Bone> bones) {
        return bake(key, bones, 1.0, 1.0);
    }

    /** 该骨骼全部立方体在渲染空间的并集；没有可用立方体返回 null。 */
    private static double[] union(Bone bone) {
        if (bone.cubes == null) {
            return null;
        }
        double[] box = null;
        for (Cube cube : bone.cubes) {
            double[] range = range(cube, bone);
            if (range == null) {
                continue;
            }
            if (box == null) {
                box = range;
                continue;
            }
            for (int axis = 0; axis < 3; axis++) {
                box[axis] = Math.min(box[axis], range[axis]);
                box[axis + 3] = Math.max(box[axis + 3], range[axis + 3]);
            }
        }
        return box;
    }

    /**
     * 单个立方体在渲染空间的区间。
     *
     * <p>渲染空间对 X 做镜像，所以 x 区间是 `[-(origin+size)-inflate, -origin+inflate]`；
     * inflate 立方体自己的优先，没有就用骨骼的（与渲染侧一致）。负 inflate 可能把区间压反，
     * 这里就地归一化，不把倒置交给后面的 min/max。
     */
    private static double[] range(Cube cube, Bone bone) {
        if (cube.origin == null || cube.size == null
                || cube.size[0] <= 0 || cube.size[1] <= 0 || cube.size[2] <= 0) {
            return null;
        }
        double inflate = cube.inflate != null ? cube.inflate
                : (bone.inflate != 0 ? bone.inflate : 0);
        double x0 = -(cube.origin[0] + cube.size[0]) - inflate;
        double x1 = -cube.origin[0] + inflate;
        double y0 = cube.origin[1] - inflate;
        double y1 = cube.origin[1] + cube.size[1] + inflate;
        double z0 = cube.origin[2] - inflate;
        double z1 = cube.origin[2] + cube.size[2] + inflate;
        return new double[]{
                Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1),
                Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)};
    }

    private static String normalize(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
