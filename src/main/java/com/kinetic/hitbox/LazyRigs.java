package com.kinetic.hitbox;

/**
 * 惰性重建：同一个 tick 内，只给**真的被查询到**的玩家重建形状。
 *
 * <p>为什么值得单独做一个组件：每 tick 全员重建的成本随玩家数线性增长（64 人约 195 µs），
 * 而一 tick 里真正被子弹擦到的玩家通常只有个位数。按"第一次查询时重建、同 tick 复用"，
 * 重建次数从玩家数降到候选数（8 发 × 2 候选 = 16），35 盒与 46 盒的差价也随之降到可以忽略——
 * 这正是最终选逐立方体（46 盒、多判 0.00%）而不是每骨骼一盒（35 盒、侧视多判 0.95%）的理由。
 *
 * <p>线程约定：只在服务端 tick 线程使用；不做同步，也不假设可重入。
 */
public final class LazyRigs {

    private final HitRigBuilder[] builders;
    private final long[] builtTick;
    private final HitRig[] rigs;
    private int rebuilds;

    public LazyRigs(int slots, RigTemplate template) {
        builders = new HitRigBuilder[slots];
        builtTick = new long[slots];
        rigs = new HitRig[slots];
        for (int i = 0; i < slots; i++) {
            builders[i] = new HitRigBuilder(template);
            builtTick[i] = Long.MIN_VALUE;
        }
    }

    /**
     * 取某个槽位在当前 tick 的形状；同 tick 内重复调用只重建一次。
     *
     * @param poser 姿态施加动作（重置 + 骨骼角度），只有真正需要重建时才调用
     */
    public HitRig rig(int slot, long tick, java.util.function.Consumer<HitRigBuilder> poser) {
        if (builtTick[slot] != tick) {
            rebuilds++;
            builders[slot].reset();
            poser.accept(builders[slot]);
            rigs[slot] = builders[slot].rebuild();
            builtTick[slot] = tick;
        }
        return rigs[slot];
    }

    /** 已建好的形状数量（同一 tick 内），给测试与性能门禁用。 */
    public int builtThisTick(long tick) {
        int count = 0;
        for (int i = 0; i < builtTick.length; i++) {
            if (builtTick[i] == tick) {
                count++;
            }
        }
        return count;
    }

    /** 累计重建次数：判断换 tick 是否重建不能只看 builtThisTick（它只记最后一个 tick）。 */
    public int rebuilds() {
        return rebuilds;
    }

    public int slots() {
        return builders.length;
    }
}
