package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.BaseShapes;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigBox;
import com.kinetic.hitbox.RigTemplate;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 验证一个假设：T3 的"肥"不是形状种类的问题，而是**拟合把装饰立方体并进了肢体盒**。
 *
 * <p>三种拟合各建一副 11 盒的模板，同一姿态下与网格（每立方体一盒）做光栅对比：
 * <ul>
 *   <li>ALL：把该骨骼上所有立方体的并集（当前做法）；</li>
 *   <li>SKIN：只并 `inflate == 0` 的立方体（排除衣物外层）；</li>
 *   <li>LARGEST：每个部件只取体积最大的那个立方体（模拟手工 fit 到肢体本身）。</li>
 * </ul>
 * 若 LARGEST 的多判显著低于 ALL，说明"手工 fit"能救回大部分贴合度，而不必走到逐立方体。
 */
public final class FitProbe {

    private static final double SCALE = 1.0 / 16.0;
    private static final double[] GRID_U = {-1.0, 1.0};
    private static final double[] GRID_V = {-1.0, 1.0};

    private FitProbe() {
    }

    public static void main(String[] args) {
        List<Bone> bones = loadBones();
        RigTemplate mesh = build(bones, Mode.ALL, true);
        JsonObject animations = loadAnimations();

        String[] animationsToTest = {"walk", "climbing"};
        String[] names = {"站立", "匍匐"};
        System.out.printf("%-10s %-8s %8s %8s %8s%n", "姿态", "拟合", "多判%", "漏判%", "盒数");
        for (int i = 0; i < animationsToTest.length; i++) {
            HitRig meshRig = BaseShapes.poseRig(mesh, animations, animationsToTest[i], 0.25);
            for (Mode mode : new Mode[]{Mode.ALL, Mode.SKIN, Mode.LARGEST}) {
                RigTemplate parts = mode == Mode.ALL
                        ? HumanoidRigBake.bake("2_steve", bones)
                        : build(bones, mode, false);
                HitRig partRig = BaseShapes.poseRig(parts, animations, animationsToTest[i], 0.25);
                double[] err = compare(partRig, meshRig);
                System.out.printf("%-10s %-8s %7.2f%% %7.2f%% %8d%n",
                        names[i], mode, err[0], err[1], parts.boxCount());
            }
        }
    }

    private enum Mode { ALL, SKIN, LARGEST }

    /** 用给定策略为每个"部件骨骼"拟合一个盒；网格模式下每个立方体一盒。 */
    private static RigTemplate build(List<Bone> bones, Mode mode, boolean perCube) {
        Map<String, Integer> index = new HashMap<>();
        List<com.kinetic.hitbox.RigBone> rigBones = new ArrayList<>();
        List<RigBox> boxes = new ArrayList<>();
        for (Bone bone : bones) {
            int parent = bone.parent == null
                    ? com.kinetic.hitbox.RigBone.ROOT : index.get(bone.parent);
            float[] p = bone.pivot == null ? new float[]{0, 0, 0} : bone.pivot;
            float[] r = bone.rotation == null ? new float[]{0, 0, 0} : bone.rotation;
            index.put(bone.name, rigBones.size());
            rigBones.add(new com.kinetic.hitbox.RigBone(bone.name, parent, -p[0], p[1], p[2],
                    -Math.toRadians(r[0]), -Math.toRadians(r[1]), Math.toRadians(r[2])));
        }
        for (Bone bone : bones) {
            if (bone.cubes == null || bone.cubes.isEmpty()) {
                continue;
            }
            List<double[]> ranges = new ArrayList<>();
            for (Cube cube : bone.cubes) {
                double[] range = range(cube, bone);
                if (range != null) {
                    ranges.add(range);
                }
            }
            if (ranges.isEmpty()) {
                continue;
            }
            if (perCube) {
                for (double[] r : ranges) {
                    boxes.add(new RigBox(index.get(bone.name), (r[0] + r[3]) / 2, (r[1] + r[4]) / 2,
                            (r[2] + r[5]) / 2, (r[3] - r[0]) / 2, (r[4] - r[1]) / 2,
                            (r[5] - r[2]) / 2, HitPart.BODY));
                }
                continue;
            }
            double[] merged = merge(ranges, mode, bone);
            if (merged == null) {
                continue;
            }
            HitPart part = bone.name.equalsIgnoreCase("Head") ? HitPart.HEAD : HitPart.BODY;
            boxes.add(new RigBox(index.get(bone.name), (merged[0] + merged[3]) / 2,
                    (merged[1] + merged[4]) / 2, (merged[2] + merged[5]) / 2,
                    (merged[3] - merged[0]) / 2, (merged[4] - merged[1]) / 2,
                    (merged[5] - merged[2]) / 2, part));
        }
        return new RigTemplate("fit", rigBones, boxes, SCALE, SCALE, SCALE);
    }

    private static double[] merge(List<double[]> ranges, Mode mode, Bone bone) {
        if (mode == Mode.LARGEST) {
            double[] best = null;
            double bestVolume = -1;
            for (double[] r : ranges) {
                double v = (r[3] - r[0]) * (r[4] - r[1]) * (r[5] - r[2]);
                if (v > bestVolume) {
                    bestVolume = v;
                    best = r;
                }
            }
            return best;
        }
        if (mode == Mode.SKIN) {
            List<double[]> skin = new ArrayList<>();
            for (int i = 0; i < ranges.size(); i++) {
                Cube cube = cubeOf(bone, i);
                if (cube != null && cube.inflate != null && cube.inflate != 0) {
                    continue;
                }
                skin.add(ranges.get(i));
            }
            if (skin.isEmpty()) {
                skin = ranges;
            }
            ranges = skin;
        }
        double[] out = ranges.get(0).clone();
        for (double[] r : ranges) {
            for (int a = 0; a < 3; a++) {
                out[a] = Math.min(out[a], r[a]);
                out[a + 3] = Math.max(out[a + 3], r[a + 3]);
            }
        }
        return out;
    }

    private static Cube cubeOf(Bone bone, int index) {
        int at = 0;
        for (Cube cube : bone.cubes) {
            if (range(cube, bone) == null) {
                continue;
            }
            if (at++ == index) {
                return cube;
            }
        }
        return null;
    }

    /** 渲染空间的轴对齐区间 [x0,y0,z0,x1,y1,z1]；退化立方体返回 null。 */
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
        return new double[]{Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1),
                Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)};
    }

    /** 顶视光栅对比，返回 {多判%, 漏判%}；边界像素不计。 */
    private static double[] compare(HitRig shape, HitRig mesh) {
        int n = 260;
        boolean[][] s = new boolean[n][n];
        boolean[][] m = new boolean[n][n];
        double u0 = GRID_U[0], u1 = GRID_U[1], v0 = GRID_V[0], v1 = GRID_V[1];
        for (int iy = 0; iy < n; iy++) {
            double v = v0 + (v1 - v0) * (iy + 0.5) / n;
            for (int ix = 0; ix < n; ix++) {
                double u = u0 + (u1 - u0) * (ix + 0.5) / n;
                s[iy][ix] = shape.raycast(u, -8, v, 0, 1, 0, 16);
                m[iy][ix] = mesh.raycast(u, -8, v, 0, 1, 0, 16);
            }
        }
        int over = 0;
        int miss = 0;
        for (int iy = 0; iy < n; iy++) {
            for (int ix = 0; ix < n; ix++) {
                if (!s[iy][ix] && !m[iy][ix]) {
                    continue;
                }
                boolean boundary = false;
                for (int dy = -1; dy <= 1 && !boundary; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int y = iy + dy;
                        int x = ix + dx;
                        if (y < 0 || x < 0 || y >= n || x >= n) {
                            continue;
                        }
                        if (s[y][x] != s[iy][ix] || m[y][x] != m[iy][ix]) {
                            boundary = true;
                            break;
                        }
                    }
                }
                if (boundary) {
                    continue;
                }
                if (s[iy][ix] && !m[iy][ix]) {
                    over++;
                } else if (!s[iy][ix] && m[iy][ix]) {
                    miss++;
                }
            }
        }
        // 用**形状/网格各自的轮廓面积**做分母：百分比不再依赖采样窗口的大小，
        // 否则同一副形状换个取景框就能从 1% 变成 25%（这个坑在上一版图里踩过）。
        int shapeArea = 0;
        int meshArea = 0;
        for (int iy = 0; iy < n; iy++) {
            for (int ix = 0; ix < n; ix++) {
                if (s[iy][ix]) {
                    shapeArea++;
                }
                if (m[iy][ix]) {
                    meshArea++;
                }
            }
        }
        return new double[]{
                shapeArea == 0 ? 0 : 100.0 * over / shapeArea,
                meshArea == 0 ? 0 : 100.0 * miss / meshArea};
    }

    private static List<Bone> loadBones() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        Geometry geometry = new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class);
        return new ArrayList<>(geometry.bones);
    }

    private static JsonObject loadAnimations() {
        return readJson("/assets/kinetic/builtin/misc/2_steve/animations/main.animation.json");
    }

    private static JsonObject readJson(String path) {
        try (Reader reader = new InputStreamReader(
                FitProbe.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
