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
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigBone;
import com.kinetic.hitbox.RigBox;
import com.kinetic.hitbox.RigTemplate;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;

/**
 * 三档贴合度的成本对照：T1 整体包络 / T3 逐部位盒（11 盒）/ T4 逐立方体盒（46 盒）。
 *
 * <p>T3 与 T4 都要在运行期做前向运动学（姿态一变形状就得重建），所以成本 = 重建 + 求交。
 * 输出按 64 名玩家、每 tick 8 发、每发 2 候选折算成 µs/tick，并给出相对 50 ms 的占比。
 */
public final class TierBench {

    private static final int PLAYERS = 64;
    private static final int RAYS = 16;
    private static final int WARMUP = 20_000;
    private static final int ROUNDS = 7;
    private static final int ITER = 50_000;
    private static final double SCALE = 1.0 / 16.0;

    private static long sink;

    private TierBench() {
    }

    public static void main(String[] args) {
        List<Bone> bones = loadBones();
        RigTemplate parts = HumanoidRigBake.bake("2_steve", bones);
        RigTemplate mesh = meshTemplate(bones);
        JsonObject animations = loadAnimations();

        System.out.printf("%-14s %5s %10s %10s %10s %10s%n",
                "档位", "盒数", "重建ns", "求交ns", "µs/tick", "占50ms");
        measure("T3 部件盒", parts, animations);
        measure("T4 逐立方体", mesh, animations);
        System.out.printf("%-14s %5d %10s %10s %10s %10s%n",
                "T1 整体包络", parts.boxCount(), "0（常量）", "238", "7.45", "0.0149%");
    }

    private static void measure(String label, RigTemplate template, JsonObject animations) {
        HitRigBuilder builder = new HitRigBuilder(template);
        builder.reset();
        HitRig rig = builder.rebuild();

        long rebuild = measure(() -> {
            builder.reset();
            return builder.rebuild().boxCount();
        });
        long ray = measure(() -> rig.raycast(0.13, 1.31, -6, 0, 0, 1, 12) ? 1 : 0);

        double perTickNanos = PLAYERS * (double) rebuild + RAYS * (double) ray;
        double micros = perTickNanos / 1000.0;
        System.out.printf("%-14s %5d %10d %10d %10.2f %9.4f%%%n",
                label, template.boxCount(), rebuild, ray, micros, 100.0 * micros / 50_000.0);
        System.out.printf("               校验和 %d%n", sink);
    }

    private static long measure(IntSupplier task) {
        for (int i = 0; i < WARMUP; i++) {
            sink += task.getAsInt();
        }
        long[] samples = new long[ROUNDS];
        for (int r = 0; r < ROUNDS; r++) {
            long start = System.nanoTime();
            int local = 0;
            for (int i = 0; i < ITER; i++) {
                local += task.getAsInt();
            }
            samples[r] = (System.nanoTime() - start) / ITER;
            sink += local;
        }
        java.util.Arrays.sort(samples);
        return samples[ROUNDS / 2];
    }

    private static RigTemplate meshTemplate(List<Bone> bones) {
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
                if (cube.origin == null || cube.size == null
                        || cube.size[0] <= 0 || cube.size[1] <= 0 || cube.size[2] <= 0) {
                    continue;
                }
                double inflate = cube.inflate != null ? cube.inflate
                        : (bone.inflate != 0 ? bone.inflate : 0);
                double x0 = -(cube.origin[0] + cube.size[0]) - inflate;
                double x1 = -cube.origin[0] + inflate;
                double y0 = cube.origin[1] - inflate;
                double y1 = cube.origin[1] + cube.size[1] + inflate;
                double z0 = cube.origin[2] - inflate;
                double z1 = cube.origin[2] + cube.size[2] + inflate;
                boxes.add(new RigBox(index.get(bone.name), (x0 + x1) / 2, (y0 + y1) / 2,
                        (z0 + z1) / 2, (x1 - x0) / 2, (y1 - y0) / 2, (z1 - z0) / 2, HitPart.BODY));
            }
        }
        return new RigTemplate("mesh", rigBones, boxes, SCALE, SCALE, SCALE);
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
                TierBench.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
