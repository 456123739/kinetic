package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.*;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.IntSupplier;

/**
 * 「每骨骼一盒」方案的成本实测：与当前 11 盒、逐立方体 46 盒对照。
 *
 * <p>模型是方块人：肢体本身就是长方体，所以**一根骨骼一个轴对齐盒在骨骼空间里就是精确形状**，
 * 不需要胶囊或凸包。需要做的是把"每骨骼一盒"的覆盖范围从 11 个部件扩到全部带几何的骨骼。
 */
public final class BoneBoxBench {

    private static final int PLAYERS = 64;
    private static final int RAYS = 16;
    private static final int WARMUP = 20_000;
    private static final int ROUNDS = 7;
    private static final int ITER = 50_000;
    private static final double SCALE = 1.0 / 16.0;

    private static long sink;

    private BoneBoxBench() {
    }

    public static void main(String[] args) {
        List<Bone> bones = loadBones();
        RigTemplate parts11 = HumanoidRigBake.bake("2_steve", bones);
        RigTemplate skin35 = build(bones, false);
        RigTemplate perCube = build(bones, true);

        System.out.printf("%-16s %5s %9s %9s %10s %9s%n",
                "方案", "盒数", "重建ns", "求交ns", "µs/tick", "占50ms");
        measure("部件盒 11", parts11);
        measure("每骨骼一盒 35", skin35);
        measure("逐立方体 46", perCube);
    }

    private static void measure(String label, RigTemplate template) {
        HitRigBuilder builder = new HitRigBuilder(template);
        builder.reset();
        HitRig rig = builder.rebuild();
        long rebuild = measure(() -> {
            builder.reset();
            return builder.rebuild().boxCount();
        });
        long ray = measure(() -> rig.raycast(0.13, 1.31, -6, 0, 0, 1, 12) ? 1 : 0);
        double micros = (PLAYERS * (double) rebuild + RAYS * (double) ray) / 1000.0;
        System.out.printf("%-16s %5d %9d %9d %10.2f %8.4f%%   (和 %d)%n",
                label, template.boxCount(), rebuild, ray, micros, 100.0 * micros / 50_000.0, sink);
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
        Arrays.sort(samples);
        return samples[ROUNDS / 2];
    }

    /** perCube=false：每根带几何的骨骼合并成一个盒（排除 inflate≠0 的衣物外层重复体）。 */
    private static RigTemplate build(List<Bone> bones, boolean perCube) {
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
        for (Bone bone : bones) {
            if (bone.cubes == null || bone.cubes.isEmpty()) {
                continue;
            }
            List<double[]> ranges = new ArrayList<>();
            for (Cube cube : bone.cubes) {
                double[] range = range(cube, bone);
                if (range == null) {
                    continue;
                }
                // 衣物外层与本体同心，并进同一个盒不会变肥，可以保留；这里只排除退化体。
                ranges.add(range);
            }
            if (ranges.isEmpty()) {
                continue;
            }
            HitPart part = bone.name.equalsIgnoreCase("Head") ? HitPart.HEAD : HitPart.BODY;
            if (perCube) {
                for (double[] r : ranges) {
                    boxes.add(box(index.get(bone.name), r, part));
                }
            } else {
                double[] merged = ranges.get(0).clone();
                for (double[] r : ranges) {
                    for (int a = 0; a < 3; a++) {
                        merged[a] = Math.min(merged[a], r[a]);
                        merged[a + 3] = Math.max(merged[a + 3], r[a + 3]);
                    }
                }
                boxes.add(box(index.get(bone.name), merged, part));
            }
        }
        return new RigTemplate("bonebox", rigBones, boxes, SCALE, SCALE, SCALE);
    }

    private static RigBox box(int bone, double[] r, HitPart part) {
        return new RigBox(bone, (r[0] + r[3]) / 2, (r[1] + r[4]) / 2, (r[2] + r[5]) / 2,
                Math.max((r[3] - r[0]) / 2, 1e-4), Math.max((r[4] - r[1]) / 2, 1e-4),
                Math.max((r[5] - r[2]) / 2, 1e-4), part);
    }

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

    private static List<Bone> loadBones() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        Geometry geometry = new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class);
        return new ArrayList<>(geometry.bones);
    }

    private static JsonObject readJson(String path) {
        try (Reader reader = new InputStreamReader(
                BoneBoxBench.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
