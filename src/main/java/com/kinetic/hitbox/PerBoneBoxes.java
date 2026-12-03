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

    /**
     * 每根骨骼按**连通簇**拆盒：该骨骼的立方体先按"相接或重叠"分簇，每簇一个盒。
     *
     * <p>为什么需要它：一根骨骼常带多块不相邻的几何——手臂本体与袖子之间有空隙、肩部饰件与
     * 躯干分离、头发与后脑分离。并成一个盒会把中间的缝填实，于是"打得到但人不在"。
     * 按簇拆开后每块几何各有一个盒，缝就消失了。代价是盒数上升。
     */
    public static RigTemplate bakeClustered(String key, List<Bone> bones,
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
            List<double[]> ranges = ranges(bone);
            if (ranges.isEmpty()) {
                continue;
            }
            HitPart part = HEAD_BONE.equals(normalize(bone.name)) ? HitPart.HEAD : HitPart.BODY;
            for (double[] cluster : clusters(ranges)) {
                boxes.add(new RigBox(index.get(bone.name),
                        (cluster[0] + cluster[3]) / 2, (cluster[1] + cluster[4]) / 2,
                        (cluster[2] + cluster[5]) / 2,
                        (cluster[3] - cluster[0]) / 2, (cluster[4] - cluster[1]) / 2,
                        (cluster[5] - cluster[2]) / 2, part));
            }
        }
        if (boxes.isEmpty()) {
            return null;
        }
        return new RigTemplate(key, rigBones, boxes,
                widthScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS,
                heightScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS,
                widthScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS);
    }

    /**
     * 每**立方体**一个盒：形状与渲染网格逐块重合，因此多判按定义为 0。
     *
     * <p>为什么不满足于每骨骼一盒：同一骨骼上几个立方体拼出的凹角会被并集填实，
     * 实测侧视多判 0.95%，按簇拆也压不下去（多出来的面积在簇内，不在簇间）。
     * 而惰性重建把每 tick 的重建次数从 64 降到 16 之后，35→46 盒只多 7.6 µs/tick，
     * 没有理由为省 11 个盒去换那 0.95%。
     */
    public static RigTemplate bakePerCube(String key, List<Bone> bones,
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
            HitPart part = HEAD_BONE.equals(normalize(bone.name)) ? HitPart.HEAD : HitPart.BODY;
            for (double[] range : ranges(bone)) {
                boxes.add(new RigBox(index.get(bone.name),
                        (range[0] + range[3]) / 2, (range[1] + range[4]) / 2,
                        (range[2] + range[5]) / 2,
                        (range[3] - range[0]) / 2, (range[4] - range[1]) / 2,
                        (range[5] - range[2]) / 2, part));
            }
        }
        if (boxes.isEmpty()) {
            return null;
        }
        return new RigTemplate(key, rigBones, boxes,
                widthScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS,
                heightScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS,
                widthScale * HumanoidRigBake.MODEL_UNITS_TO_BLOCKS);
    }

    public static RigTemplate bakePerCube(String key, List<Bone> bones) {
        return bakePerCube(key, bones, 1.0, 1.0);
    }

    /** 相接判定的容差（模型单位）：小于半个像素的缝隙视为同一簇。 */
    private static final double TOUCH = 0.01;

    /** 把区间按"相接或重叠"分簇，返回每簇的并集区间。 */
    private static List<double[]> clusters(List<double[]> ranges) {
        int n = ranges.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (touches(ranges.get(i), ranges.get(j))) {
                    union(parent, i, j);
                }
            }
        }
        List<double[]> out = new ArrayList<>();
        Map<Integer, double[]> merged = new java.util.LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            double[] box = merged.get(root);
            if (box == null) {
                merged.put(root, ranges.get(i).clone());
                continue;
            }
            for (int axis = 0; axis < 3; axis++) {
                box[axis] = Math.min(box[axis], ranges.get(i)[axis]);
                box[axis + 3] = Math.max(box[axis + 3], ranges.get(i)[axis + 3]);
            }
        }
        out.addAll(merged.values());
        return out;
    }

    private static boolean touches(double[] a, double[] b) {
        for (int axis = 0; axis < 3; axis++) {
            if (a[axis] > b[axis + 3] + TOUCH || b[axis] > a[axis + 3] + TOUCH) {
                return false;
            }
        }
        return true;
    }

    private static int find(int[] parent, int i) {
        int root = i;
        while (parent[root] != root) {
            root = parent[root];
        }
        while (parent[i] != root) {
            int next = parent[i];
            parent[i] = root;
            i = next;
        }
        return root;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
    }

    /** 该骨骼全部可用立方体的区间列表。 */
    private static List<double[]> ranges(Bone bone) {
        List<double[]> out = new ArrayList<>();
        if (bone.cubes == null) {
            return out;
        }
        for (Cube cube : bone.cubes) {
            double[] range = range(cube, bone);
            if (range != null) {
                out.add(range);
            }
        }
        return out;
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
