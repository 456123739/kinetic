package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.LazyRigs;
import com.kinetic.hitbox.PerBoneBoxes;
import com.kinetic.hitbox.RigTemplate;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * 性能矩阵：服务端 tick、客户端每帧、内存、以及与原生 AABB 的对照。
 *
 * <p>口径统一为"预热后中位数"。冷代码会高 4 倍（JIT 未编译），这一点本轮踩过。
 */
public final class PerfMatrix {

    private static final int WARMUP = 200_000;
    private static final int ROUNDS = 9;
    private static final int ITER = 20_000;

    private static long sink;

    private PerfMatrix() {
    }

    public static void main(String[] args) {
        RigTemplate template = template();
        HitRigBuilder builder = new HitRigBuilder(template);
        builder.reset();
        HitRig rig = builder.rebuild();

        System.out.printf("模板：%d 盒 / %d 骨骼%n%n", template.boxCount(), template.boneCount());

        long rebuild = time(() -> {
            builder.reset();
            builder.rotate("Head", 12, 0, 0);
            return builder.rebuild().boxCount();
        });
        long hit = time(() -> rig.raycast(0.05, 1.7, -4, 0, 0, 1, 8) ? 1 : 0);
        long miss = time(() -> rig.raycast(6, 1.7, -4, 0, 0, 1, 8) ? 1 : 0);
        AABB box = new AABB(-0.3, 0, -0.3, 0.3, 1.8, 0.3);
        Vec3 from = new Vec3(0.05, 1.7, -4);
    Vec3 to = new Vec3(0.05, 1.7, 4);
    long aabb = time(() -> box.clip(from, to).isPresent() ? 1 : 0);

        System.out.printf("%-22s %10s%n", "操作", "ns");
        System.out.printf("%-22s %10d%n", "原生 AABB.clip（对照）", aabb);
        System.out.printf("%-22s %10d%n", "重建（reset+rotate+FK）", rebuild);
        System.out.printf("%-22s %10d%n", "射线命中", hit);
        System.out.printf("%-22s %10d%n", "射线未命中", miss);

        System.out.printf("%n%-34s %10s %10s%n", "场景（64 人 / 8 发 / 每发 2 候选）", "µs/tick", "占 50ms");
        double lazy = 16.0 * rebuild + 16.0 * hit;
        System.out.printf("%-34s %10.2f %9.4f%%%n", "惰性重建 + 求交", lazy / 1000, lazy / 500_000.0);
        double eager = 64.0 * rebuild + 16.0 * hit;
        System.out.printf("%-34s %10.2f %9.4f%%%n", "全员重建（对照，不采用）", eager / 1000, eager / 500_000.0);
        double aabbOnly = 16.0 * aabb;
        System.out.printf("%-34s %10.2f %9.4f%%%n", "原生 AABB（当前实现，对照）", aabbOnly / 1000, aabbOnly / 500_000.0);

        // 客户端：本地玩家 144 FPS，每帧 1 次重建 + 2 次求交
        double perFrame = rebuild + 2.0 * hit;
        System.out.printf("%n%-34s %10s %10s%n", "客户端（144 FPS，本地玩家）", "µs/帧", "占 6.94ms");
        System.out.printf("%-34s %10.2f %9.4f%%%n", "每帧重建 + 2 次求交", perFrame / 1000, perFrame / 694_000.0);

        System.out.printf("%n%-34s %10s%n", "内存（每玩家）", "字节");
        System.out.printf("%-34s %10d%n", "HitRigBuilder 数组", builderBytes(template));
        System.out.printf("%-34s %10d%n", "HitRig 结果", rigBytes(rig));
        long perPlayer = builderBytes(template) + rigBytes(rig);
        System.out.printf("%-34s %10d%n", "每玩家合计", perPlayer);
        System.out.printf("%-34s %10d%n", "×64 人", 64 * perPlayer);
        System.out.printf("%n校验和 %d%n", sink);
    }

    private static long builderBytes(RigTemplate template) {
        int bones = template.boneCount();
        return (long) bones * 12 * 8 + (long) bones * 3 * 8 * 2 + (long) template.boxCount() * 15 * 8;
    }

    private static long rigBytes(HitRig rig) {
        return (long) rig.boxCount() * 15 * 8;
    }

    private static long time(IntSupplier task) {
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

    private static RigTemplate template() {
        JsonObject root = read("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        List<Bone> bones = new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
        return PerBoneBoxes.bakePerCube("2_steve", bones);
    }

    private static JsonObject read(String path) {
        try (Reader reader = new InputStreamReader(
                PerfMatrix.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
