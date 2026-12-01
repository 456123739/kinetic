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
import com.kinetic.hitbox.RigTemplate;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * 命中检测开销探针：跑 {@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.HitRigBench}。
 *
 * <p>对比三件事：原版 {@link AABB#clip} 一条射线、本方案的整副命中形状求交、以及一次前向运动学重建。
 * 输出单位是纳秒/次，取多轮中位数。
 *
 * <p>所有被测任务都返回一个整数并累加到 {@link #sink}：不这样做的话，JIT 可以判定"结果没人用"
 * 而把整段计算消掉，测出来的就是空循环。这个坑在这类手写探针里非常常见。
 */
public final class HitRigBench {

    private static final int WARMUP = 200_000;
    private static final int ROUNDS = 7;
    private static final int ITERATIONS = 1_000_000;

    /** 防止死代码消除的汇点。 */
    private static long sink;

    private HitRigBench() {
    }

    public static void main(String[] args) throws Exception {
        RigTemplate template = HumanoidRigBake.bake("2_steve", loadBones());
        HitRigBuilder builder = new HitRigBuilder(template);
        builder.reset();
        HitRig rig = builder.rebuild();

        AABB box = new AABB(-0.3, 0, -0.3, 0.3, 1.8, 0.3);
        Vec3 from = new Vec3(0, 1.62, -6);
        Vec3 to = new Vec3(0, 1.62, 6);

        System.out.printf("骨架：%d 根骨骼，%d 个命中盒%n", template.boneCount(), template.boxCount());
        System.out.printf("形状包围盒：x[%.3f, %.3f] y[%.3f, %.3f] z[%.3f, %.3f]%n",
                rig.minX(), rig.maxX(), rig.minY(), rig.maxY(), rig.minZ(), rig.maxZ());

        // 真实弹道很少正对轴向：混入随机方向，避免只测到"两个分量为零"的短路分支。
        java.util.Random random = new java.util.Random(20261201L);
        int count = 4096;
        double[][] dirs = new double[count][];
        for (int i = 0; i < count; i++) {
            double yaw = random.nextDouble() * Math.PI * 2;
            double pitch = (random.nextDouble() - 0.5) * 1.2;
            double cy = Math.cos(pitch);
            dirs[i] = new double[]{Math.sin(yaw) * cy, Math.sin(pitch), Math.cos(yaw) * cy};
        }
        int[] cursor = {0};
        IntSupplier aim = () -> {
            double[] dir = dirs[(cursor[0]++ & (count - 1))];
            // 从身体正面 6 格外朝原点打，尽量命中。
            double ox = -dir[0] * 6;
            double oy = 1.2 - dir[1] * 6;
            double oz = -dir[2] * 6;
            return rig.raycast(ox, oy, oz, dir[0], dir[1], dir[2], 12) ? 1 : 0;
        };

        long aabb = measure(() -> box.clip(from, to).isPresent() ? 1 : 0);
        long hit = measure(() -> rig.raycast(0, 1.62, -6, 0, 0, 1, 12) ? 1 : 0);
        long angled = measure(aim);
        long miss = measure(() -> rig.raycast(0, 3.0, -6, 0, 0, 1, 12) ? 1 : 0);
        long swept = measure(() -> (rig.raycast(0, 1.62, -6, 0, 0, 1, 12)
                | rig.raycast(0, 1.62, -5.7, 0, 0, 1, 12)
                | rig.raycast(0, 1.62, -5.4, 0, 0, 1, 12)) ? 1 : 0);
        long rebuild = measure(() -> builder.rebuild().boxCount());

        System.out.printf("%-40s %8.1f ns/次%n", "原版 AABB.clip（含 Optional 分配）", (double) aabb);
        System.out.printf("%-40s %8.1f ns/次%n", "本方案 射线求交（轴向命中）", (double) hit);
        System.out.printf("%-40s %8.1f ns/次%n", "本方案 射线求交（随机方向）", (double) angled);
        System.out.printf("%-40s %8.1f ns/次%n", "本方案 射线求交（打空，仅包围盒剔除）", (double) miss);
        System.out.printf("%-40s %8.1f ns/次%n", "本方案 3 采样扫掠", (double) swept);
        System.out.printf("%-40s %8.1f ns/次%n", "本方案 前向运动学重建（站立姿态）", (double) rebuild);

        System.out.println();
        System.out.printf("每 tick 64 名玩家全量重建：%.1f µs（50 ms tick 的 %.3f%%）%n",
                64 * rebuild / 1000.0, 100.0 * 64 * rebuild / 50_000_000.0);
        System.out.printf("单次命中判定／AABB.clip：%.2f×%n", (double) hit / aabb);
        System.out.printf("（校验和 %d，防止死代码消除）%n", sink);
    }

    private static long measure(IntSupplier task) {
        for (int i = 0; i < WARMUP; i++) {
            sink += task.getAsInt();
        }
        long[] samples = new long[ROUNDS];
        for (int round = 0; round < ROUNDS; round++) {
            long start = System.nanoTime();
            long local = 0;
            for (int i = 0; i < ITERATIONS; i++) {
                local += task.getAsInt();
            }
            samples[round] = (System.nanoTime() - start) / ITERATIONS;
            sink += local;
        }
        java.util.Arrays.sort(samples);
        return samples[ROUNDS / 2];
    }

    private static List<Bone> loadBones() throws Exception {
        String path = "/assets/kinetic/builtin/misc/2_steve/models/main.json";
        try (Reader reader = new InputStreamReader(
                HitRigBench.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray geometries = root.getAsJsonArray("minecraft:geometry");
            Geometry geometry = new Gson().fromJson(geometries.get(0), Geometry.class);
            return new ArrayList<>(geometry.bones);
        }
    }
}
