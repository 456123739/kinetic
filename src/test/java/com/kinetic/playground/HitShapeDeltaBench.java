package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigPoses;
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
 * 「加受击箱 vs 不加受击箱」的每 tick 增量开销：跑
 * {@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.HitShapeDeltaBench}。
 *
 * <p>要和 {@link HitRigBench} 分开看：那边测单次求交，这里测一整 tick 的账——重建、候选求交、
 * 以及最重要的差别「基线每 tick 零维护，新方案要么全量重建要么按需重建」。
 *
 * <p>四种口径：
 * <ul>
 *   <li>基线：TaCZ 现在的路径，每名候选一次 {@link AABB#clip}，没有维护成本；</li>
 *   <li>旋转基形：形状是常量，姿态只把射线逆变换进身体坐标系，<b>没有重建</b>；</li>
 *   <li>按需：只重建真正被射线查到的玩家（每 tick 至多一次），再求交；</li>
 *   <li>全量：每 tick 重建全部玩家，再求交。</li>
 * </ul>
 * 后两种是上一版设计的参照；当前设计是第二种。四个口径的候选集与射线完全相同，
 * 所以差值就是「贴模型」本身的代价。
 */
public final class HitShapeDeltaBench {

    /** 一台典型服务器在线玩家数。 */
    private static final int PLAYERS = 64;
    /** 每 tick 有子弹在飞的发数。 */
    private static final int BULLETS_PER_TICK = 8;
    /** 每发子弹进入窄相的候选数。 */
    private static final int CANDIDATES_PER_BULLET = 2;
    /** 按需重建时被查到的不同玩家数上限。 */
    private static final int TOUCHED_PLAYERS = BULLETS_PER_TICK * CANDIDATES_PER_BULLET;

    /** 旋转枢轴：髋部高度，模型单位下 12/16 格。 */
    private static final double PIVOT_Y = 0.75;

    private static final int WARMUP_TICKS = 2_000;
    private static final int ROUNDS = 9;
    private static final int TICKS_PER_ROUND = 20_000;

    private static long sink;

    private HitShapeDeltaBench() {
    }

    public static void main(String[] args) throws Exception {
        RigTemplate template = HumanoidRigBake.bake("2_steve", loadBones());
        System.out.printf("骨架：%d 根骨骼，%d 个命中盒；%d 名玩家，%d 发/ tick，每发 %d 个候选%n",
                template.boneCount(), template.boxCount(), PLAYERS, BULLETS_PER_TICK, CANDIDATES_PER_BULLET);

        HitRigBuilder[] builders = new HitRigBuilder[PLAYERS];
        HitRig[] rigs = new HitRig[PLAYERS];
        AABB[] boxes = new AABB[PLAYERS];
        double[][] rotations = new double[PLAYERS][9];
        double[] playerX = new double[PLAYERS];
        double[] playerZ = new double[PLAYERS];
        for (int i = 0; i < PLAYERS; i++) {
            // 每个玩家一个构建器：构建器复用同一个 HitRig，共用会让所有玩家指向同一份形状。
            builders[i] = new HitRigBuilder(template);
            rigs[i] = RigPoses.standing(builders[i]);
            double x = (i % 8) * 4.0;
            double z = (i / 8) * 4.0;
            // TaCZ 的补偿箱：站立时 0.6 宽、1.8 高，向上扩 1/16。
            boxes[i] = new AABB(x - 0.3, 0, z - 0.3, x + 0.3, 1.8625, z + 0.3);
            playerX[i] = x;
            playerZ[i] = z;
        }

        // 固定"这一 tick 里谁被查"，避免每轮重新抽签掩盖抖动。
        int[] candidatePlayer = new int[BULLETS_PER_TICK * CANDIDATES_PER_BULLET];
        Vec3[] from = new Vec3[candidatePlayer.length];
        Vec3[] to = new Vec3[candidatePlayer.length];
        for (int b = 0; b < BULLETS_PER_TICK; b++) {
            for (int c = 0; c < CANDIDATES_PER_BULLET; c++) {
                int k = b * CANDIDATES_PER_BULLET + c;
                candidatePlayer[k] = k % PLAYERS;
                double x = (candidatePlayer[k] % 8) * 4.0;
                double z = (candidatePlayer[k] / 8) * 4.0;
                from[k] = new Vec3(x + 0.13, 1.31, z - 6.0);
                to[k] = new Vec3(x - 0.07, 1.02, z + 6.0);
            }
        }

        long rotated = measure(() -> {
            // 当前设计：形状是常量。每名被查玩家每 tick 最多建一次旋转矩阵（此处按需、含 sin/cos），
            // 每次查询只把射线逆变换进身体坐标系，不重建任何盒。
            int hits = 0;
            for (int i = 0; i < TOUCHED_PLAYERS; i++) {
                buildRot(rotations[candidatePlayer[i]], 1.15, 0.35);
            }
            for (int k = 0; k < candidatePlayer.length; k++) {
                int p = candidatePlayer[k];
                double[] m = rotations[p];
                double ox = from[k].x - playerX[p];
                double oy = from[k].y - PIVOT_Y;
                double oz = from[k].z - playerZ[p];
                double ex = to[k].x - playerX[p];
                double ey = to[k].y - PIVOT_Y;
                double ez = to[k].z - playerZ[p];
                double lox = m[0] * ox + m[3] * oy + m[6] * oz;
                double loy = m[1] * ox + m[4] * oy + m[7] * oz;
                double loz = m[2] * ox + m[5] * oy + m[8] * oz;
                double lex = m[0] * ex + m[3] * ey + m[6] * ez;
                double ley = m[1] * ex + m[4] * ey + m[7] * ez;
                double lez = m[2] * ex + m[5] * ey + m[8] * ez;
                hits += rigs[p].raycastSegment(lox, loy + PIVOT_Y, loz,
                        lex, ley + PIVOT_Y, lez) ? 1 : 0;
            }
            return hits;
        });

        long baseline = measure(() -> {
            int hits = 0;
            for (int k = 0; k < candidatePlayer.length; k++) {
                hits += boxes[candidatePlayer[k]].clip(from[k], to[k]).isPresent() ? 1 : 0;
            }
            return hits;
        });

        long full = measure(() -> {
            for (int i = 0; i < PLAYERS; i++) {
                RigPoses.standing(builders[i]);
            }
            int hits = 0;
            for (int k = 0; k < candidatePlayer.length; k++) {
                hits += rigs[candidatePlayer[k]].raycastSegment(
                        from[k].x, from[k].y, from[k].z, to[k].x, to[k].y, to[k].z) ? 1 : 0;
            }
            return hits;
        });

        long lazy = measure(() -> {
            for (int i = 0; i < TOUCHED_PLAYERS; i++) {
                RigPoses.standing(builders[candidatePlayer[i]]);
            }
            int hits = 0;
            for (int k = 0; k < candidatePlayer.length; k++) {
                hits += rigs[candidatePlayer[k]].raycastSegment(
                        from[k].x, from[k].y, from[k].z, to[k].x, to[k].y, to[k].z) ? 1 : 0;
            }
            return hits;
        });

        print("不加受击箱（TaCZ 原路径）", baseline);
        print("加受击箱 · 旋转基形（当前设计）", rotated);
        print("加受击箱 · 每 tick 全量重建", full);
        print("加受击箱 · 按需重建被查玩家", lazy);

        System.out.println();
        System.out.printf("旋转增量：%+.1f µs / tick（相对基线 %+.1f%%，占 50 ms 的 %+.4f%%）%n",
                (rotated - baseline) / 1000.0, 100.0 * (rotated - baseline) / baseline,
                100.0 * (rotated - baseline) / 50_000_000.0);
        System.out.printf("全量增量：%+.1f µs / tick（相对基线 %+.1f%%，占 50 ms 的 %+.4f%%）%n",
                (full - baseline) / 1000.0, 100.0 * (full - baseline) / baseline,
                100.0 * (full - baseline) / 50_000_000.0);
        System.out.printf("按需增量：%+.1f µs / tick（相对基线 %+.1f%%，占 50 ms 的 %+.4f%%）%n",
                (lazy - baseline) / 1000.0, 100.0 * (lazy - baseline) / baseline,
                100.0 * (lazy - baseline) / 50_000_000.0);
        System.out.printf("（校验和 %d，防止死代码消除）%n", sink);
    }

    /** R = Rx(pitch)·Ry(roll)，列主序存转置，供把世界射线搬进身体坐标系。 */
    private static void buildRot(double[] m, double pitch, double roll) {
        double cp = Math.cos(pitch), sp = Math.sin(pitch);
        double cr = Math.cos(roll), sr = Math.sin(roll);
        m[0] = cr;      m[1] = 0;   m[2] = -sr;
        m[3] = sp * sr; m[4] = cp;  m[5] = sp * cr;
        m[6] = cp * sr; m[7] = -sp; m[8] = cp * cr;
    }

    private static void print(String label, long nanosPerTick) {
        System.out.printf("%-32s %8.2f µs/tick%n", label, nanosPerTick / 1000.0);
    }

    private static long measure(IntSupplier tick) {
        for (int i = 0; i < WARMUP_TICKS; i++) {
            sink += tick.getAsInt();
        }
        long[] samples = new long[ROUNDS];
        for (int round = 0; round < ROUNDS; round++) {
            long start = System.nanoTime();
            int local = 0;
            for (int i = 0; i < TICKS_PER_ROUND; i++) {
                local += tick.getAsInt();
            }
            samples[round] = (System.nanoTime() - start) / TICKS_PER_ROUND;
            sink += local;
        }
        java.util.Arrays.sort(samples);
        return samples[ROUNDS / 2];
    }

    private static List<Bone> loadBones() throws Exception {
        String path = "/assets/kinetic/builtin/misc/2_steve/models/main.json";
        try (Reader reader = new InputStreamReader(
                HitShapeDeltaBench.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            Geometry geometry = new Gson().fromJson(
                    root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class);
            return new ArrayList<>(geometry.bones);
        }
    }
}
