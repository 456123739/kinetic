package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查发现的三个缺陷各自的**回归锁**。
 *
 * <p>光把代码改对不算闭环：没有能区分修复的测例，下次重构会静默退化。这三条都是"改回去就红"
 * 的最小反例，形状刻意造成审查里触发问题的那些几何。
 */
class HitRigReviewRegressionTest {

    /**
     * S1：盒重叠时"起点在形状内"必须整组判空。
     *
     * <p>单盒判定（每盒 tmin>0）挡不住这条：起点在盒 A 内部，射线却从盒 B 外面进入 B。
     * 于是同一发穿甲弹在目标体内连续多个 tick 各命中一次。
     */
    @Test
    void originInsideOneBoxStillMissesWhenItEntersAnother() {
        RigTemplate overlapping = new RigTemplate("overlap",
                List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(
                        // 两个盒在 z∈[-0.1,0.1] 重叠；起点放在 A 内部、B 之外。
                        new RigBox(0, 0, 1.0, 0.0, 0.4, 0.4, 0.6, HitPart.BODY),
                        new RigBox(0, 0, 1.0, 0.0, 0.2, 0.2, 0.2, HitPart.HEAD)),
                1, 1, 1);
        HitRig rig = new HitRigBuilder(overlapping).rebuild();

        // 起点在 HEAD 盒内，射线朝 +Z 仍会进入 BODY 盒的"外面"那一侧。
        assertTrue(rig.contains(0, 1.0, 0), "前提：起点确实落在形状内");
        assertFalse(rig.raycast(0, 1.0, -0.05, 0, 0, 1, 3), "起点在形状内必须整组判未命中");
        assertTrue(Double.isNaN(rig.hitT()));
    }

    /** S3：完全同距且涉及 BODY 时取 BODY，不因盒顺序而变。 */
    @Test
    void equalDistancePrefersBody() {
        RigTemplate template = new RigTemplate("tie",
                List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(
                        // 两个盒的近端面都在 z=-0.5，距离完全相同。
                        new RigBox(0, 0, 1.4, 0, 0.2, 0.2, 0.5, HitPart.HEAD),
                        new RigBox(0, 0, 1.0, 0, 0.2, 0.2, 0.5, HitPart.BODY)),
                1, 1, 1);
        HitRig rig = new HitRigBuilder(template).rebuild();
        // 射线沿 +Z 从远处来，两个盒的入射距离都是 1.5；HEAD 排在前面，但结果必须是 BODY。
        assertTrue(rig.raycast(0, 1.2, -2, 0, 0, 1, 4));
        assertEquals(HitPart.BODY, rig.hitPart(), "同距时应取 BODY");
    }

    /** S4：非有限几何不得被标记为可用，否则上层会跳过 TaAFallback 继续用它。 */
    @Test
    void nonFiniteGeometryIsNotPublished() {
        RigTemplate broken = new RigTemplate("nan",
                List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(new RigBox(0, Double.NaN, 1.0, 0, 0.3, 0.3, 0.3, HitPart.BODY)),
                1, 1, 1);
        HitRigBuilder builder = new HitRigBuilder(broken);
        HitRig rig = builder.rebuild();
        assertFalse(rig.isBuilt(), "含 NaN 的形状不得标记为可用");
        assertFalse(rig.raycast(0, 1, -3, 0, 0, 1, 6));
    }
}
