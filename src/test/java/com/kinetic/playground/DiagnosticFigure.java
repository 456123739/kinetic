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
import com.kinetic.hitbox.PerBoneBoxes;
import com.kinetic.hitbox.RigBox;
import com.kinetic.hitbox.RigBone;
import com.kinetic.hitbox.RigTemplate;
import com.kinetic.format.parser.GeoBuilder;
import com.kinetic.format.parser.pojo.model.GeoModel;
import com.kinetic.proto.mixel.asset.model.data.CubeLegacy;
import com.kinetic.proto.mixel.asset.model.data.Cubes;
import com.kinetic.playground.diag.DiagCanvas;
import com.kinetic.playground.diag.OrthoView;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 受击箱诊断图：多视角、每骨骼一色、网格叠加、漏判/多判标记。
 *
 * <p>渲染约定见 {@link DiagCanvas} 的类注释。这里只负责把几何喂进去。
 */
public final class DiagnosticFigure {

    private static final double SCALE = 1.0 / 16.0;
    /** 容差（格）：盒面压线的浮点误差。不加它会在无缺陷的形状上标出几十个假标记。 */
    private static final double EPS = 1e-6;
    private static final double[] YAW = {0, 45, 90, 135, 180, 225, 270, 315};
    private static final double ELEVATION = 15;
    private static final int CELL_W = 240;
    private static final int CELL_H = 280;

    private DiagnosticFigure() {
    }

    public static void main(String[] args) {
        List<Bone> bones = loadBones();
        RigTemplate shapeTemplate = PerBoneBoxes.bakePerCube("2_steve", bones);
        RigTemplate meshTemplate = renderMeshTemplate(bones);
        JsonObject animations = loadAnimations();

        String[][] poses = {{"walk", "站立"}, {"sneak", "蹲伏"}, {"climbing", "匍匐"}};
        int cols = YAW.length + 1;
        DiagCanvas canvas = new DiagCanvas(cols, poses.length, CELL_W, CELL_H,
                "每骨骼一色 · 细灰线=渲染网格 · 白×=漏判（网格角在所有盒外） · 黄○=多判（盒角在网格外） · 9 视角");

        for (int row = 0; row < poses.length; row++) {
            HitRig shape = BaseShapes.poseRig(shapeTemplate, animations, poses[row][0], 0.25);
            HitRig mesh = BaseShapes.poseRig(meshTemplate, animations, poses[row][0], 0.25);

            List<double[]> miss = new ArrayList<>();
            for (int i = 0; i < mesh.boxCount(); i++) {
                for (double[] p : corners(mesh, i)) {
                    if (!shape.contains(p[0], p[1], p[2], EPS)) {
                        miss.add(p);
                    }
                }
            }
            List<double[]> extra = new ArrayList<>();
            for (int i = 0; i < shape.boxCount(); i++) {
                for (double[] p : corners(shape, i)) {
                    if (!mesh.contains(p[0], p[1], p[2], EPS)) {
                        extra.add(p);
                    }
                }
            }
            System.out.printf("%s 漏判 %d / 多判 %d%n", poses[row][1], miss.size(), extra.size());

            for (int c = 0; c < cols; c++) {
                boolean top = c >= YAW.length;
                OrthoView view = new OrthoView(top ? 0 : YAW[c], top ? 90 : ELEVATION);
                String title = poses[row][1] + (top ? " 俯视" : " " + (int) YAW[c] + "°");
                DiagCanvas.Cell cell = canvas.cell(c, row, title).view(view)
                        .stats(String.format("漏判 %d · 多判 %d", miss.size(), extra.size()));
                for (int i = 0; i < mesh.boxCount(); i++) {
                    cell.mesh(edges(corners(mesh, i)));
                }
                for (int i = 0; i < shape.boxCount(); i++) {
                    cell.shape(edges(corners(shape, i)), shape.boxBoneName(i));
                }
                for (double[] p : miss) {
                    cell.miss(p);
                }
                for (double[] p : extra) {
                    cell.extra(p);
                }
            }
        }
        canvas.write("build/figures/hitbox-diagnostic.png");
    }

    private static double[][] edges(double[][] c) {
        int[][] e = {{0, 1}, {1, 3}, {3, 2}, {2, 0}, {4, 5}, {5, 7}, {7, 6}, {6, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        double[][] out = new double[e.length][6];
        for (int i = 0; i < e.length; i++) {
            out[i] = new double[]{c[e[i][0]][0], c[e[i][0]][1], c[e[i][0]][2],
                    c[e[i][1]][0], c[e[i][1]][1], c[e[i][1]][2]};
        }
        return out;
    }

    private static double[][] corners(HitRig rig, int box) {
        double[][] out = new double[8][3];
        int i = 0;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    out[i++] = rig.boxCorner(box, sx, sy, sz);
                }
            }
        }
        return out;
    }

    /**
     * 网格层用**渲染管线的真实顶点**（{@code GeoBuilder} 输出的 {@code CubeLegacy.pos}），
     * 而不是再按同一份公式算一遍。
     *
     * <p>这一条决定了整张图有没有诊断价值：如果网格层是由 `range()` 生成的，
     * 那它和形状层同源，任何公式错误都会同时体现在两边，图上永远"完全重合"——
     * 那是自证，不是审查。本项目已经在这一点上栽过三次。
     */
    private static RigTemplate renderMeshTemplate(List<Bone> bones) {
        GeoModel raw = readGeoModel();
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        for (Bone bone : bones) {
            int parent = bone.parent == null ? RigBone.ROOT : index.get(bone.parent);
            float[] p = bone.pivot == null ? new float[]{0, 0, 0} : bone.pivot;
            float[] r = bone.rotation == null ? new float[]{0, 0, 0} : bone.rotation;
            index.put(bone.name, rigBones.size());
            rigBones.add(new RigBone(bone.name, parent, -p[0], p[1], p[2],
                    -Math.toRadians(r[0]), -Math.toRadians(r[1]), Math.toRadians(r[2])));
        }

        List<RigBox> boxes = new ArrayList<>();
        try {
            GeoBuilder.Result result = GeoBuilder.build(raw);
            Cubes cubes = Cubes.parseFrom(toBytes(result.model().cubes()));
            List<CubeLegacy> all = cubes.cubesLegacy();
            int cursor = 0;
            for (com.kinetic.proto.mixel.asset.model.data.Bone protoBone : result.model().bones()) {
                int count = protoBone.cubeCount().orElse(0);
                for (int c = 0; c < count; c++) {
                    CubeLegacy cube = all.get(cursor++);
                    double[] aabb = aabb(cube.pos());
                    // 顶点是格；模板再乘 1/16，所以这里先换回模型单位。
                    boxes.add(new RigBox(index.get(protoBone.name()),
                            (aabb[0] + aabb[3]) / 2 * 16, (aabb[1] + aabb[4]) / 2 * 16,
                            (aabb[2] + aabb[5]) / 2 * 16,
                            Math.max((aabb[3] - aabb[0]) / 2 * 16, 1e-4),
                            Math.max((aabb[4] - aabb[1]) / 2 * 16, 1e-4),
                            Math.max((aabb[5] - aabb[2]) / 2 * 16, 1e-4), HitPart.BODY));
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("cannot build render mesh", e);
        }
        return new RigTemplate("mesh", rigBones, boxes, SCALE, SCALE, SCALE);
    }

    private static byte[] toBytes(java.nio.ByteBuffer buffer) {
        java.nio.ByteBuffer copy = buffer.duplicate();
        byte[] out = new byte[copy.remaining()];
        copy.get(out);
        return out;
    }

    private static double[] aabb(List<Float> pos) {
        double[] out = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE,
                -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i + 2 < pos.size(); i += 3) {
            for (int axis = 0; axis < 3; axis++) {
                out[axis] = Math.min(out[axis], pos.get(i + axis));
                out[axis + 3] = Math.max(out[axis + 3], pos.get(i + axis));
            }
        }
        return out;
    }

    private static GeoModel readGeoModel() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return new Gson().fromJson(root, GeoModel.class);
    }

    private static RigTemplate unusedMeshTemplate(List<Bone> bones) {
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        List<RigBox> boxes = new ArrayList<>();
        for (Bone bone : bones) {
            int parent = bone.parent == null ? RigBone.ROOT : index.get(bone.parent);
            float[] p = bone.pivot == null ? new float[]{0, 0, 0} : bone.pivot;
            float[] r = bone.rotation == null ? new float[]{0, 0, 0} : bone.rotation;
            index.put(bone.name, rigBones.size());
            rigBones.add(new RigBone(bone.name, parent, -p[0], p[1], p[2],
                    -Math.toRadians(r[0]), -Math.toRadians(r[1]), Math.toRadians(r[2])));
        }
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                double[] r = PerBoneBoxes.range(cube, bone);
                if (r == null) {
                    continue;
                }
                boxes.add(new RigBox(index.get(bone.name), (r[0] + r[3]) / 2, (r[1] + r[4]) / 2,
                        (r[2] + r[5]) / 2, (r[3] - r[0]) / 2, (r[4] - r[1]) / 2,
                        (r[5] - r[2]) / 2, HitPart.BODY));
            }
        }
        return new RigTemplate("mesh", rigBones, boxes, SCALE, SCALE, SCALE);
    }

    private static List<Bone> loadBones() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
    }

    private static JsonObject loadAnimations() {
        return readJson("/assets/kinetic/builtin/misc/2_steve/animations/main.animation.json");
    }

    private static JsonObject readJson(String path) {
        try (Reader reader = new InputStreamReader(
                DiagnosticFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
