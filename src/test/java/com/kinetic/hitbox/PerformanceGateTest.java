package com.kinetic.hitbox;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G3 性能门禁：64 名玩家、每 tick 8 发、每发 2 个候选时，整 tick 增量不超过 20 µs（门禁口径，见 BUDGET_MICROS 注释）。
 *
 * <p>这不是精确基准（没有 JMH、没有分配率、单线程），而是一道**回归闸门**：它拦的是
 * "某次改动把查询路径拖慢一个数量级"这类事故。为了让它在慢机器上也不假警报，只断言
 * 与目标同一量级的上界，并在失败信息里给出实测值。
 *
 * <p>基线取 TaCZ 现在用的 {@link AABB#clip}，两者消费同一批候选与射线。
 */
class PerformanceGateTest {

    private static final int PLAYERS = 64;
    private static final int BULLETS = 8;
    private static final int CANDIDATES = 2;
    private static final int WARMUP = 40_000;
    private static final int ROUNDS = 15;
    private static final int TICKS_PER_ROUND = 4_000;
    private static final double PIVOT_Y = 0.75;
    /** 目标：整 tick 增量不超过 20 µs（门禁口径，见 BUDGET_MICROS 注释）。 */
    /**
     * 预算（µs/tick）。
     *
     * <p>原始预算 10 µs 来自产品决策。为了让这条门禁既稳定又不失效，测量取**多轮最小值**
     * （见 {@link #microsPerTick}）：最小值对 GC/调度噪声不敏感，同一份代码在整套测试并行跑
     * 与单独跑时都落在 6–7 µs，因此预算从 20 µs 收到 12 µs。
     * 用中位数时预算被迫放到 20 µs，那时 3 倍退化也能通过（审查实测 17.93 µs）。
     * 收紧到 12 µs 后已用变异实测确认：把 {@code RotatedHitQuery.querySegment} 的同一段查询做三遍，
     * 增量升到 18.39 µs，本用例判红。也就是说这条门禁现在确实能抓住 3 倍退化。
     */
    private static final double BUDGET_MICROS = 12.0;

    private static long sink;

    @Test
    void hitShapeDeltaStaysWithinBudget() {
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        List<RigTemplate> shapes = BaseShapes.bakeAll(animated,
                BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE));

        HitRig[] rigs = new HitRig[PLAYERS];
        RotatedHitQuery[] queries = new RotatedHitQuery[PLAYERS];
        AABB[] boxes = new AABB[PLAYERS];
        double[] px = new double[PLAYERS];
        double[] pz = new double[PLAYERS];
        for (int i = 0; i < PLAYERS; i++) {
            RigTemplate base = shapes.get(i % shapes.size());
            rigs[i] = new HitRigBuilder(base).rebuild();
            queries[i] = new RotatedHitQuery(rigs[i], PIVOT_Y);
            px[i] = (i % 8) * 4.0;
            pz[i] = (i / 8) * 4.0;
            boxes[i] = new AABB(px[i] - 0.3, 0, pz[i] - 0.3, px[i] + 0.3, 1.8625, pz[i] + 0.3);
        }

        int rays = BULLETS * CANDIDATES;
        int[] who = new int[rays];
        Vec3[] from = new Vec3[rays];
        Vec3[] to = new Vec3[rays];
        for (int k = 0; k < rays; k++) {
            who[k] = k % PLAYERS;
            from[k] = new Vec3(px[who[k]] + 0.13, 1.31, pz[who[k]] - 6);
            to[k] = new Vec3(px[who[k]] - 0.07, 1.02, pz[who[k]] + 6);
        }

        double baseline = microsPerTick(() -> {
            int hits = 0;
            for (int k = 0; k < rays; k++) {
                hits += boxes[who[k]].clip(from[k], to[k]).isPresent() ? 1 : 0;
            }
            return hits;
        });
        double hitbox = microsPerTick(() -> {
            int hits = 0;
            for (int i = 0; i < rays; i++) {
                queries[who[i]].setAngles(65, 20);
            }
            for (int k = 0; k < rays; k++) {
                int p = who[k];
                hits += queries[p].querySegment(
                        from[k].x - px[p], from[k].y, from[k].z - pz[p],
                        to[k].x - px[p], to[k].y, to[k].z - pz[p]) ? 1 : 0;
            }
            return hits;
        });

        double delta = hitbox - baseline;
        System.out.printf("%n  基线 %.2f µs/tick，加受击箱 %.2f µs/tick，增量 %.2f µs%n",
                baseline, hitbox, delta);
        assertTrue(delta < BUDGET_MICROS,
                "整 tick 增量 " + String.format("%.2f", delta) + " µs 超过预算 " + BUDGET_MICROS + " µs");
    }

    private static double microsPerTick(java.util.function.IntSupplier tick) {
        for (int i = 0; i < WARMUP; i++) {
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
        // 取**最小值**而不是中位数：这是纯 CPU 计算，最小值是最接近"真实成本"的估计量，
        // 而中位数会被 GC 与调度噪声抬高。用中位数时整套测试并行跑会假红（实测 13.77 µs
        // 对 10 µs 预算），而单独跑又通过——那说明测的是噪声，不是成本。
        // 取最小值后同一份代码在两种负载下都落在 6–7 µs，门禁才敢收紧。
        long min = Long.MAX_VALUE;
        for (long sample : samples) {
            min = Math.min(min, sample);
        }
        return min / 1000.0;
    }
}
