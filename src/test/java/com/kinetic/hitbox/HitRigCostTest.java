package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命中检测不得产生垃圾。
 *
 * <p>这条比"跑得快"更要紧：射线检测发生在每个 tick 的每颗子弹上，一旦每次求交都分配对象，
 * 服务端的年轻代回收就会随对战强度线性上涨，表现为"人一多就卡一下"。
 * 这里直接读 HotSpot 的线程分配计数来断言，不靠肉眼审查代码。
 */
class HitRigCostTest {

    @Test
    void raycastAndBuildAllocateNothing() {
        HitRigBuilder builder = new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE));
        HitRig rig = builder.rebuild();

        // 先热一遍，避免把类加载与首次分配的字节算进差值。
        for (int i = 0; i < 10_000; i++) {
            rig.raycast(0, 1.62, -6, 0, 0, 1, 12);
            rig.raycast(3, 3, 3, 0, 1, 0, 12);
        }

        long before = allocatedBytes();
        int hits = 0;
        for (int i = 0; i < 200_000; i++) {
            if (rig.raycast(0, 1.62, -6, 0, 0, 1, 12)) {
                hits++;
            }
            if (rig.raycast(0.0, 2.6, -6, 0, 0, 1, 12)) {
                hits++;
            }
            builder.rebuild();
        }
        long delta = allocatedBytes() - before;

        assertTrue(hits >= 200_000, "命中的次数不对: " + hits);
        // 允许极少量噪声（JIT/去优化），但一次求交都不许分配对象。
        assertTrue(delta < 8_192, "分配了 " + delta + " 字节");
    }

    private static long allocatedBytes() {
        var bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean sun) {
            return sun.getCurrentThreadAllocatedBytes();
        }
        throw new IllegalStateException("需要 HotSpot 的线程分配计数");
    }
}
