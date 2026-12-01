package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigPoses;
import com.kinetic.hitbox.RigTemplate;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 投影面积探针：从某个方向看过去"能被打到的面积"。
 *
 * <p>体积比不是合适的指标——原版碰撞箱是长方体、人是十字形。决定手感的是投影面积，
 * 而**单个方向会骗人**：箱子在正面最宽、在 45° 最窄。所以这里同时给三个正交方向和
 * 绕 Y 轴一圈的平均值，后者才是"随机朝向的对手"的期望值。
 *
 * <p>跑法：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.HitRigSilhouetteProbe}。
 */
public final class HitRigSilhouetteProbe {

    private static final double CELL = 1.0 / 256;

    private static final double[] STAND_BOX = {-0.3, 0, -0.3, 0.3, 1.8, 0.3};
    private static final double[] PRONE_BOX = {-0.3, 0, -0.3, 0.3, 0.6, 0.3};

    private HitRigSilhouetteProbe() {
    }

    public static void main(String[] args) {
        RigTemplate template = HumanoidRigBake.bake("2_steve", loadBones());
        HitRig stand = RigPoses.standing(new HitRigBuilder(template));
        HitRig prone = RigPoses.lying(new HitRigBuilder(template));

        report("站立", stand, STAND_BOX);
        System.out.println();
        report("趴下", prone, PRONE_BOX);
    }

    private static void report(String label, HitRig rig, double[] box) {
        System.out.printf("== %s ==%n", label);
        System.out.printf("%-16s %10s %10s %8s%n", "视角", "碰撞箱", "命中骨架", "比值");
        double[][] dirs = {{0, 0, 1}, {1, 0, 0}, {0, -1, 0}};
        String[] names = {"正面", "侧面", "顶视"};
        for (int i = 0; i < dirs.length; i++) {
            double b = boxArea(box, dirs[i]);
            double r = rigArea(rig, dirs[i]);
            System.out.printf("%-16s %9.3f m² %9.3f m² %7.0f%%%n", names[i], b, r, 100 * r / b);
        }
        double boxSum = 0;
        double rigSum = 0;
        int steps = 36;
        for (int i = 0; i < steps; i++) {
            double angle = 2 * Math.PI * i / steps;
            double[] dir = {Math.sin(angle), 0, Math.cos(angle)};
            boxSum += boxArea(box, dir);
            rigSum += rigArea(rig, dir);
        }
        System.out.printf("%-16s %9.3f m² %9.3f m² %7.0f%%%n", "绕 Y 一圈平均",
                boxSum / steps, rigSum / steps, 100 * rigSum / boxSum);
    }

    /** 轴对齐盒在任意水平方向上的投影面积。 */
    private static double boxArea(double[] box, double[] dir) {
        double dx = box[3] - box[0];
        double dy = box[4] - box[1];
        double dz = box[5] - box[2];
        if (Math.abs(dir[1]) > 0.5) {
            return dx * dz;
        }
        double horizontal = Math.abs(dir[0]) * dz + Math.abs(dir[2]) * dx;
        return horizontal * dy;
    }

    /**
     * 命中骨架在给定方向上的投影面积：把垂直该方向的平面切成 1/256 格的格子，每格打一条射线。
     */
    private static double rigArea(HitRig rig, double[] dir) {
        double[] u;
        double[] v;
        if (Math.abs(dir[1]) > 0.5) {
            u = new double[]{1, 0, 0};
            v = new double[]{0, 0, 1};
        } else {
            u = new double[]{-dir[2], 0, dir[0]};
            v = new double[]{0, 1, 0};
        }
        double[] center = {(rig.minX() + rig.maxX()) / 2, (rig.minY() + rig.maxY()) / 2,
                (rig.minZ() + rig.maxZ()) / 2};
        double radius = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            radius = Math.max(radius, Math.hypot(Math.hypot(rig.boxCenterX(i) - center[0],
                    rig.boxCenterY(i) - center[1]), rig.boxCenterZ(i) - center[2])
                    + Math.hypot(Math.hypot(rig.boxHalfX(i), rig.boxHalfY(i)), rig.boxHalfZ(i)));
        }
        double extent = radius * 1.05 + 0.1;
        double depth = radius * 2 + 1;
        long cells = 0;
        for (double a = -extent; a < extent; a += CELL) {
            for (double b = -extent; b < extent; b += CELL) {
                double ox = center[0] + u[0] * a + v[0] * b - dir[0] * depth;
                double oy = center[1] + u[1] * a + v[1] * b - dir[1] * depth;
                double oz = center[2] + u[2] * a + v[2] * b - dir[2] * depth;
                if (rig.raycast(ox, oy, oz, dir[0], dir[1], dir[2], depth * 2)) {
                    cells++;
                }
            }
        }
        return cells * CELL * CELL;
    }

    private static List<Bone> loadBones() {
        String path = "/assets/kinetic/builtin/misc/2_steve/models/main.json";
        try (Reader reader = new InputStreamReader(
                HitRigSilhouetteProbe.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray geometries = root.getAsJsonArray("minecraft:geometry");
            Geometry geometry = new Gson().fromJson(geometries.get(0), Geometry.class);
            return new ArrayList<>(geometry.bones);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
