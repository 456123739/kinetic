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
import com.kinetic.playground.diag.Compare;
import com.kinetic.playground.diag.DiagFilter;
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
        RigTemplate meshTemplate = renderMesh(bones);
        JsonObject animations = loadAnimations();

        String[][] poses = {{"walk", "站立"}, {"sneak", "蹲伏"}, {"climbing", "匍匐"}};
        int cols = YAW.length + 2;
        DiagCanvas canvas = new DiagCanvas(cols, poses.length, CELL_W, CELL_H,
                "每骨骼一色 · 灰线=渲染网格 · 白×=漏判 黄○=多判 · 9 视角 · 已隐去完全包含的冗余盒 ｜ 统计：角点漏/多，体积多判%/漏判%，采样格边长（小于它的特征看不见）");

        // 图例取三副姿态可见盒的并集：只按 walk 建会漏掉只在蹲伏/匍匐里可见的骨骼
        // （例如 LeftFoot 在 sneak 里出现但 walk 里被小腿盒盖住），图上就成了查不到名字的孤色。
        for (String[] pose : poses) {
            HitRig reference = BaseShapes.poseRig(shapeTemplate, animations, pose[0], 0.25);
            for (int i : DiagFilter.visible(reference)) {
                canvas.legend(reference.boxBoneName(i));
            }
        }

        for (int row = 0; row < poses.length; row++) {
            HitRig shape = BaseShapes.poseRig(shapeTemplate, animations, poses[row][0], 0.25);
            HitRig mesh = BaseShapes.poseRig(meshTemplate, animations, poses[row][0], 0.25);

            Compare.Result diff = Compare.of(shape, mesh, EPS);
            List<double[]> miss = diff.missed();
            List<double[]> extra = diff.extra();
            Compare.Volume volume = Compare.volumes(shape, mesh, 64);
            System.out.printf("%s 角点 %d/%d；体积 %.2f%%/%.2f%%；采样格 %.3f 格%n",
                    poses[row][1], miss.size(), extra.size(),
                    volume.extraRatio() * 100, volume.missingRatio() * 100, volume.cellSize());

            // 最后一列是**对照面板**：把形状整体平移 0.06 格，强制产生漏判/多判。
            // 没有它，交付图上永远是 0 个标记（形状与网格同源），标记层等于没被端到端验证过。
            for (int c = 0; c < cols; c++) {
                boolean control = c == YAW.length + 1;
                boolean top = c == YAW.length;
                HitRig shown = control ? offset(shape, 0.06) : shape;
                Compare.Result shownDiff = control ? Compare.of(shown, mesh, EPS) : new Compare.Result(miss, extra);
                Compare.Volume shownDiffVolume = control ? Compare.volumes(shown, mesh, 64) : volume;
                String title2 = control ? poses[row][1] + " 对照(偏移0.06)"
                        : poses[row][1] + (top ? " 俯视" : " " + (int) YAW[c] + "°");
                // 8 个 yaw 列必须各自用自己的角度。曾经写成 YAW[0]，结果 8 列全是 0°，
                // 标题却写着 45/90/…/315°——"9 视角"是假的（审查实测 8 列几何区哈希唯一值 = 1）。
                double[] yawElev = {control ? YAW[1] : YAW[c < YAW.length ? c : 0], ELEVATION};
                OrthoView view = new OrthoView(yawElev[0], top ? 90 : yawElev[1]);
                DiagCanvas.Cell cell = canvas.cell(c, row, title2).view(view)
                        // 对照列必须用**它自己的**差异体积：原先错用了基线那一份，
                        // 于是格内印"体积 0.00%/0.00%"而实际是 24–52%（审查指出会误导读者）。
                        .stats(String.format("角点 %d/%d  体积 %.2f%%/%.2f%%  格 %.3f",
                                shownDiff.missed().size(), shownDiff.extra().size(),
                                shownDiffVolume.extraRatio() * 100,
                                shownDiffVolume.missingRatio() * 100,
                                volume.cellSize()));
                // 只画外壳盒：被同分区盒完全包住的盒（瞳孔、眼睑、眉毛）对判定无影响，
                // 画出来只是一堆重叠小方框，纯噪声。过滤的可证明无害性由 DiagFilterTest 锁住。
                for (int i : DiagFilter.visible(mesh)) {
                    cell.mesh(edges(corners(mesh, i)));
                }
                // 先做一遍**只写深度**的填充：线框图没有实体面时深度缓冲全是 -inf，
                // 标记的深度测试就成了空操作，背面的标记会画在最前面。
                for (int i : DiagFilter.visible(shown)) {
                    cell.depthOnly(faces(corners(shown, i)), view);
                }
                for (int i : DiagFilter.visible(shown)) {
                    cell.shape(edges(corners(shown, i)), shown.boxBoneName(i));
                }
                for (double[] p : shownDiff.missed()) {
                    cell.miss(p);
                }
                for (double[] p : shownDiff.extra()) {
                    cell.extra(p);
                }
            }
        }
        canvas.write("build/figures/hitbox-diagnostic.png");
    }

    /** 整副形状平移（对照面板用）。 */
    private static HitRig offset(HitRig source, double dx) {
        RigTemplate t = PerBoneBoxes.bakePerCube("2_steve", loadBones());
        return Shifted.of(source, dx);
    }

    /** 一个盒的 6 个面（每面 4 点，12 个 double）。 */
    private static double[][] faces(double[][] c) {
        int[][] quads = {{0, 1, 3, 2}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 3, 7, 6},
                {0, 2, 6, 4}, {1, 3, 7, 5}};
        double[][] out = new double[6][12];
        for (int i = 0; i < 6; i++) {
            for (int k = 0; k < 4; k++) {
                System.arraycopy(c[quads[i][k]], 0, out[i], k * 3, 3);
            }
        }
        return out;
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
    public static RigTemplate renderMesh(List<Bone> bones) {
        GeoModel raw = readGeoModel();
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        for (Bone bone : bones) {
            // 空字符串必须归一成 null：Bedrock 导出工具会写 "parent": ""。
            // 生产侧三个 bake 方法已归一化，这里是第四处（诊断路径），漏改会 NPE。
            String parentName = bone.parent == null || bone.parent.isEmpty() ? null : bone.parent;
            int parent = parentName == null ? RigBone.ROOT : index.get(parentName);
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

    public static List<Bone> loadBones() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
    }

    public static JsonObject loadAnimations() {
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
