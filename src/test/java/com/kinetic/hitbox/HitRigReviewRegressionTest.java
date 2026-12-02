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

        // 起点必须**只**在 BODY 内、在 HEAD 外：射线朝 +Z 会从外面进入 HEAD。
        // 若起点同时落在两个盒内，逐盒 tmin>0 规则本来就会拒绝，测例就变成恒真（踩过）。
        assertTrue(rig.contains(0, 1.0, -0.45), "前提：起点落在形状内");
        assertFalse(rig.containsPart(HitPart.HEAD, 0, 1.0, -0.45), "前提：起点不在 HEAD 盒内");
        assertFalse(rig.raycast(0, 1.0, -0.45, 0, 0, 1, 3), "起点在形状内必须整组判未命中");
        assertTrue(Double.isNaN(rig.hitT()));
    }

    /**
     * P2-1：起点落在两个盒之间的**缝隙**里，也要按"在体内"判空。
     *
     * <p>形状是盒的并集，盒与盒之间存在真实缝隙（腿间、臂与躯干之间）。只按并集判空时，
     * 实测仍有约 21.8% 的实体 AABB 内体积落在缝隙中——起点在那里的穿甲弹会连续多个 tick
     * 各命中一次。守卫盒按目标当前的实体 AABB 传入后，这条缝隙不再有特殊待遇，
     * 判据与 TaCZ 的单 AABB 一致。
     */
    @Test
    void originInTheGapBetweenBoxesStillMissesWhenGuardBoxIsGiven() {
        RigTemplate split = new RigTemplate("split",
                List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(
                        new RigBox(0, -0.35, 1.0, 0, 0.2, 0.4, 0.2, HitPart.BODY),
                        new RigBox(0, 0.35, 1.0, 0, 0.2, 0.4, 0.2, HitPart.BODY)),
                1, 1, 1);
        HitRig rig = new HitRigBuilder(split).rebuild();

        // 起点在两盒之间的缝里：并集判定说"不在形状内"，于是会正常求交。
        assertFalse(rig.contains(0, 1.0, 0), "前提：起点确实在缝里");
        // 沿 +X 走会穿过后一个盒，所以"不判空就能命中"。
        assertTrue(rig.raycast(0, 1.0, 0, 1, 0, 0, 6), "不给守卫盒时，缝里的起点仍能命中");

        // 给出实体 AABB（-0.6..0.6）后，缝里也算"在体内"，与 TaCZ 一致。
        assertFalse(rig.raycast(0, 1.0, 0, 1, 0, 0, 6, -0.6, 0, -0.6, 0.6, 1.8, 0.6),
                "守卫盒内的起点必须判空");
        // 起点在守卫盒外时不受影响。
        assertTrue(rig.raycast(-2, 1.0, 0, 1, 0, 0, 6, -0.6, 0, -0.6, 0.6, 1.8, 0.6),
                "起点在守卫盒外时应正常求交");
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

    /**
     * S4 的第二半：**曾经可用的形状**在重建失败后必须失效。
     *
     * <p>只测"新建就是 NaN"抓不到这条：新对象的 built 初值本来就是 false，
     * 把 {@code rebuild()} 开头的 {@code invalidate()} 删掉，那种测例依然全绿。
     * 真正危险的是先成功、再失败——旧的 built=true 会留着，上层据此跳过回退，
     * 而形状已经全是 NaN（打中没伤害）。
     *
     * <p>用姿态注入 NaN：{@code rotate(∞)} 让弧度溢出成 Inf，三角函数给出 NaN，
     * 于是同一副模板、同一个构建器、同一个 HitRig 上出现"上一次可用、这一次失败"。
     */
    @Test
    void previouslyPublishedShapeIsInvalidatedWhenARebuildFails() {
        RigTemplate good = new RigTemplate("good",
                List.of(new RigBone("Base", RigBone.ROOT, 0, 1.0, 0, 0, 0, 0)),
                List.of(new RigBox(0, 0, 1.0, 0, 0.3, 0.3, 0.3, HitPart.BODY)), 1, 1, 1);
        HitRigBuilder builder = new HitRigBuilder(good);
        builder.reset();
        HitRig rig = builder.rebuild();
        assertTrue(rig.isBuilt(), "前提：先要有一副可用形状");
        assertTrue(rig.raycast(0, 1, -3, 0, 0, 1, 6), "前提：这副形状真的能命中");

        builder.rotate(0, Double.POSITIVE_INFINITY, 0, 0);
        rig = builder.rebuild();
        assertFalse(rig.isBuilt(), "重建失败必须让上一次的可用标记失效");
        assertFalse(rig.raycast(0, 1, -3, 0, 0, 1, 6), "失效后不得再给出命中");
    }
}