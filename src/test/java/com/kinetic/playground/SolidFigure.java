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
import com.kinetic.playground.diag.Compare;
import com.kinetic.playground.diag.DiagFilter;
import com.kinetic.playground.diag.FaceSelect;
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
 * 实体版：模型按骨骼上色做实体渲染（背面剔除 + 明暗 + 画家算法），受击箱以线框叠在上面。
 *
 * <p>与线框版分工：线框版看**结构**（哪根骨骼的盒、盒之间有没有缝），
 * 实体版看**覆盖**（盒是否贴着身体表面、有没有明显鼓出来）。
 * 只有线框时背面的线会画到前面，容易把"后面的盒"看成"前面的盒"——这是实体版存在的理由。
 */
public final class SolidFigure {

    private static final double SCALE = 1.0 / 16.0;
    private static final double EPS = 1e-6;

    private SolidFigure() {
    }

    public static void main(String[] args) {
        List<Bone> bones = loadBones();
        RigTemplate shapeTemplate = PerBoneBoxes.bakePerCube("2_steve", bones);
        RigTemplate meshTemplate = DiagnosticFigure.renderMesh(bones);
        JsonObject animations = loadAnimations();

        String[][] poses = {{"walk", "站立"}, {"sneak", "蹲伏"}, {"climbing", "匍匐"}};
        double[] yaws = {0, 90, 180, 270};
        DiagCanvas canvas = new DiagCanvas(yaws.length, poses.length, 300, 340,
                "实体版：暗色填充=模型（按骨骼分色） · 亮色轮廓=受击箱 · 4 视角 · 轮廓贴身边界=贴合，离体=多判");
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

            for (int c = 0; c < yaws.length; c++) {
                OrthoView view = new OrthoView(yaws[c], 15);
                DiagCanvas.Cell cell = canvas.cell(c, row, poses[row][1] + " " + (int) yaws[c] + "°")
                        .view(view)
                        .stats(String.format("漏判 %d · 多判 %d", diff.missed().size(),
                                diff.extra().size()));
                // 画全部 6 个面（不做内壁剔除）。
                // 试过剔除"外移一点点仍在形状内"的面来消除共面抢深度，但本模型里
                // 袖子与手臂、衣物与本体是**互相穿插**而非贴合，外移探测会把大量真实表面误剔，
                // 画面碎成一块块，比原来的轻微色带更难读。所以保留全表面 + 画家算法。
                for (int i : DiagFilter.visible(mesh)) {
                    cell.solid(Compare.corners(mesh, i), mesh.boxBoneName(i), view);
                }
                for (int i : DiagFilter.visible(shape)) {
                    // 只画**朝向相机**那三个面的边：12 条边全画的话，46 个盒会把画面糊满，
                    // 密度太高反而看不出结构。背面边在 z-buffer 下本来也会被挡住。
                    cell.outline(FaceSelect.frontEdges(Compare.corners(shape, i), view),
                            shape.boxBoneName(i), 1.5f);
                }
            }
        }
        canvas.write("build/figures/hitbox-solid.png");
    }

    /** 一个四边形面的 4 条边。 */
    private static double[][] edgesOf(double[] quad) {
        double[][] out = new double[4][6];
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            out[i] = new double[]{quad[i * 3], quad[i * 3 + 1], quad[i * 3 + 2],
                    quad[j * 3], quad[j * 3 + 1], quad[j * 3 + 2]};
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
                SolidFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
