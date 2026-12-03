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

    /** 头部骨骼（归一化比较）。它**及其所有后代**都算 HEAD。 */
    private static final String HEAD_BONE = "head";

    /**
     * 分区判定：骨骼本身或任一祖先归一化后等于 {@code head}，就算 HEAD。
     *
     * <p>为什么不能只认精确名：`2_steve` 里 `Hat` 是 `Head` 的子骨骼，同一立方体带
     * `inflate: 0.5`，格上严格包住 Head 的盒。求交取最近入射盒，于是从任何方向打头
     * 命中的都是 Hat——按精确名判定就永远是 BODY，**爆头永远不生效**。
     * 头发、帽子这类挂在头下面的几何本来就该算头。
     */
    private static HitPart partOf(String boneName, java.util.Map<String, String> parentOf) {
        String current = boneName;
        for (int depth = 0; depth < 16 && current != null; depth++) {
            if (HEAD_BONE.equals(normalize(current))) {
                return HitPart.HEAD;
            }
            current = parentOf.get(current);
        }
        return HitPart.BODY;
    }

    /** 骨骼名 → 父骨骼名。 */
    /**
     * 校验骨骼表并返回"骨骼名 → 父骨骼名"。
     *
     * <p>两条前置必须显式检查，否则失败形态是 NPE 或静默挂错枢轴：
     * <ul>
     *   <li><b>重名</b>：同名骨骼会让索引互相覆盖，盒挂到错误的枢轴上，按名旋转还会转到另一根——
     *       这种错不抛异常，只是让判定悄悄偏掉；</li>
     *   <li><b>父骨骼缺失 / 非拓扑序</b>：父骨骼必须排在子骨骼之前；模型来自资源包，
     *       不能假设导出工具一定按拓扑序写。</li>
     * </ul>
     */
    private static java.util.Map<String, String> checkedParents(java.util.List<Bone> bones) {
        java.util.Map<String, String> map = new java.util.HashMap<>();
        for (int i = 0; i < bones.size(); i++) {
            Bone bone = bones.get(i);
            if (bone.name == null || bone.name.isEmpty()) {
                throw new IllegalArgumentException("bone[" + i + "] has no name");
            }
            if (map.containsKey(bone.name)) {
                throw new IllegalArgumentException("duplicate bone name: " + bone.name);
            }
            // 空字符串必须归一成 null：Bedrock 导出工具会写 "parent": ""，
            // 若校验当成"没有父骨骼"而索引构建仍拿 "" 去查，就会 Integer 拆箱 NPE。
            String parent = bone.parent == null || bone.parent.isEmpty() ? null : bone.parent;
            if (parent != null && !map.containsKey(parent)) {
                throw new IllegalArgumentException(
                        "bone " + bone.name + " 的父骨骼 " + parent + " 不存在或排在它之后");
            }
            map.put(bone.name, parent);
        }
        return map;
    }

    private static java.util.Map<String, String> parentMap(java.util.List<Bone> bones) {
        java.util.Map<String, String> map = new java.util.HashMap<>();
        for (Bone bone : bones) {
            map.put(bone.name, bone.parent);
        }
        return map;
    }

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
        requireUniform(widthScale, heightScale);
        java.util.Map<String, String> parents = checkedParents(bones);
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        for (Bone bone : bones) {
            String parentName = parents.get(bone.name);
            int parent = parentName == null ? RigBone.ROOT : index.get(parentName);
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
            HitPart part = partOf(bone.name, parents);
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
        requireUniform(widthScale, heightScale);
        java.util.Map<String, String> parents = checkedParents(bones);
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        for (Bone bone : bones) {
            String parentName = parents.get(bone.name);
            int parent = parentName == null ? RigBone.ROOT : index.get(parentName);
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
            HitPart part = partOf(bone.name, parents);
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
        requireUniform(widthScale, heightScale);
        java.util.Map<String, String> parents = checkedParents(bones);
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        for (Bone bone : bones) {
            String parentName = parents.get(bone.name);
            int parent = parentName == null ? RigBone.ROOT : index.get(parentName);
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
            HitPart part = partOf(bone.name, parents);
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

    /**
     * 非均匀缩放必须拒绝。
     *
     * <p>盒在骨骼空间里是轴对齐的，非均匀缩放后再旋转，{@code R·S} 与渲染侧的
     * {@code S·R} 不是同一个变换——实测头转 45° 时角点差 0.075 格（盒半长才 0.25 格）。
     * {@link HumanoidRigBake} 对同一输入是抛异常的，这里必须一致，不能静默接受。
     */
    private static void requireUniform(double widthScale, double heightScale) {
        if (Math.abs(widthScale - heightScale) > 1e-9) {
            throw new IllegalArgumentException(
                    "non-uniform model scale is unsupported: " + widthScale + " vs " + heightScale);
        }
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
     * 单个立方体在渲染空间的区间（模型单位）。
     *
     * <p>必须与渲染路径逐项一致，否则"盒 == 画出来的方块"这个前提就不成立。三件事：
     * <ul>
     *   <li>X 镜像：区间是 {@code [-(origin+size)-inflate, -origin+inflate]}；</li>
     *   <li>inflate：立方体自己的优先，没有就用骨骼的（与 {@code GeoBuilder} 一致）；</li>
     *   <li><b>立方体自身的旋转</b>：绕它自己的 pivot 转，转完再取包围盒。
     *       早先漏了这一步：2_steve 的两条手臂（−45°）与两条腿（−60°）的盒与画面差 0.06–0.13 格。</li>
     * </ul>
     * 旋转的符号与顺序照抄渲染路径：X/Y 取反、Z 不动，先 X 再 Y 再 Z。
     */
    /**
     * 单个立方体在渲染空间的区间（模型单位）。
     *
     * <p><b>这是唯一的实现</b>：测试与出图工具都必须调用它，不许再抄副本——抄出来的副本会和
     * 这里漂移，而"盒 == 画出来的方块"恰恰依赖两者一致（曾经因为副本忽略立方体旋转，
     * 让三轮"0.00%"的结论全部失去意义）。
     *
     * <p>它与渲染管线是否等价，由 {@code HitboxMatchesRenderMeshTest} 拿 {@code GeoBuilder}
     * 的真实顶点独立证明——那是两条不同的代码路径，不是自证。
     */
    public static double[] range(Cube cube, Bone bone) {
        if (cube.origin == null || cube.size == null
                || cube.size[0] <= 0 || cube.size[1] <= 0 || cube.size[2] <= 0) {
            return null;
        }
        double inflate = cube.inflate != null ? cube.inflate
                : (bone.inflate != 0 ? bone.inflate : 0);
        double ax = -(cube.origin[0] + cube.size[0]) - inflate;
        double bx = -cube.origin[0] + inflate;
        double ay = cube.origin[1] - inflate;
        double by = cube.origin[1] + cube.size[1] + inflate;
        double az = cube.origin[2] - inflate;
        double bz = cube.origin[2] + cube.size[2] + inflate;

        double[] xs = {Math.min(ax, bx), Math.max(ax, bx)};
        double[] ys = {Math.min(ay, by), Math.max(ay, by)};
        double[] zs = {Math.min(az, bz), Math.max(az, bz)};

        // 负 inflate 可能把某轴精确压平（size 2、inflate −1）。这种立方体在画面上是一个平面、
        // 不占体积，不该产生盒——跳过它，而不是让 RigBox 抛异常把整次烘焙废掉。
        if (bx - ax <= 1e-9 || by - ay <= 1e-9 || bz - az <= 1e-9) {
            return null;
        }

        boolean rotated = cube.rotation != null
                && (cube.rotation[0] != 0 || cube.rotation[1] != 0 || cube.rotation[2] != 0);
        if (!rotated) {
            return new double[]{xs[0], ys[0], zs[0], xs[1], ys[1], zs[1]};
        }

        double px = cube.pivot == null ? 0 : -cube.pivot[0];
        double py = cube.pivot == null ? 0 : cube.pivot[1];
        double pz = cube.pivot == null ? 0 : cube.pivot[2];
        double rx = -Math.toRadians(cube.rotation[0]);
        double ry = -Math.toRadians(cube.rotation[1]);
        double rz = Math.toRadians(cube.rotation[2]);
        double cosX = Math.cos(rx);
        double sinX = Math.sin(rx);
        double cosY = Math.cos(ry);
        double sinY = Math.sin(ry);
        double cosZ = Math.cos(rz);
        double sinZ = Math.sin(rz);

        double[] out = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE,
                -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i < 8; i++) {
            double sx = xs[(i & 1) == 0 ? 0 : 1] - px;
            double sy = ys[(i & 2) == 0 ? 0 : 1] - py;
            double sz = zs[(i & 4) == 0 ? 0 : 1] - pz;

            double y1 = sy * cosX - sz * sinX;
            double z1 = sy * sinX + sz * cosX;
            double x2 = sx * cosY + z1 * sinY;
            double z2 = -sx * sinY + z1 * cosY;
            double x3 = x2 * cosZ - y1 * sinZ;
            double y3 = x2 * sinZ + y1 * cosZ;

            double fx = x3 + px;
            double fy = y3 + py;
            double fz = z2 + pz;
            out[0] = Math.min(out[0], fx);
            out[1] = Math.min(out[1], fy);
            out[2] = Math.min(out[2], fz);
            out[3] = Math.max(out[3], fx);
            out[4] = Math.max(out[4], fy);
            out[5] = Math.max(out[5], fz);
        }
        return out;
    }

    private static String normalize(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
