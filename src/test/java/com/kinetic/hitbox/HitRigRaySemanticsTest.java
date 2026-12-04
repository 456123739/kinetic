package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命中语义的硬约束：这些不是"顺手测一下"，每一条都对应一种会让玩法出错的真实情形。
 *
 * <p>基准是 TaCZ 使用的 {@code AABB.clip}：它只接受**开区间**内的入射点（{@code 0 < d0 < 射程}）。
 * 起点已经在盒内、或终点正好贴在面上，都返回空。模型形状如果与这条不一致，就会出现
 * "一颗穿甲弹在目标体内连续命中多个 tick"这类重复扣血。
 */
class HitRigRaySemanticsTest {

    /** 一个 1×1×1 的盒，中心在 (0, 0.5, 0)：便于把"贴面"写成精确的整数。 */
    private static RigTemplate unitBox(HitPart part) {
        return new RigTemplate("unit",
                List.of(new RigBone("Root", -1, 0, 0, 0, 0, 0, 0)),
                List.of(new RigBox(0, 0, 0.5, 0, 0.5, 0.5, 0.5, part)), 1, 1, 1);
    }

    @Test
    void originInsideTheBoxIsAMiss() {
        HitRig rig = new HitRigBuilder(unitBox(HitPart.HEAD)).rebuild();
        assertFalse(rig.raycast(0, 0.5, 0, 0, 0, 1, 5), "起点在盒内必须判未命中");
        assertTrue(Double.isNaN(rig.hitT()));
        assertEquals(-1, rig.hitBox());
    }

    @Test
    void endpointExactlyOnTheFaceIsAMiss() {
        HitRig rig = new HitRigBuilder(unitBox(HitPart.HEAD)).rebuild();
        // 盒面在 z=-0.5；从 z=-2 打到 z=-0.5 正好贴面。
        assertFalse(rig.raycast(0, 0.5, -2, 0, 0, 1, 1.5), "终点贴面必须判未命中");
        // 多走一点点就该命中，且距离等于 1.5。
        assertTrue(rig.raycast(0, 0.5, -2, 0, 0, 1, 1.5 + 1e-6));
        assertEquals(1.5, rig.hitT(), 1e-6);
        assertEquals(1.5 / (1.5 + 1e-6), rig.hitFraction(), 1e-6);
        assertTrue(rig.raycastSegment(0, 0.5, -2, 0, 0.5, 2));
        assertEquals(0.375, rig.hitFraction(), 1e-6);
    }

    @Test
    void originInsideInflatedBoxIsAMiss() {
        HitRig rig = new HitRigBuilder(unitBox(HitPart.BODY)).rebuild();
        assertFalse(rig.raycastSegment(0, 0.5, -0.6, 0, 0.5, 2, 0.3),
                "起点在膨胀后的形状内必须沿用 clip 的空结果");
        assertTrue(Double.isNaN(rig.hitT()));
    }

    @Test
    void negativeInflateShrinksRotatedBoxesAndKeepsTheirBoundsConservative() {
        HitRigBuilder builder = new HitRigBuilder(unitBox(HitPart.BODY));
        builder.rotate(0, 0, 45, 0);
        HitRig rig = builder.rebuild();

        assertTrue(rig.raycastSegment(0.55, 0.5, -1, 0.55, 0.5, 1, -0.1),
                "负 inflate 收窄旋转盒时，bounds 粗筛仍需包含剩余的射线交点");
        assertFalse(rig.raycastSegment(0.6, 0.5, -1, 0.6, 0.5, 1, -0.1),
                "负 inflate 应收窄旋转盒，不应按零膨胀处理");
    }

    @Test
    void rayStartingExactlyOnTheFaceIsAMiss() {
        HitRig rig = new HitRigBuilder(unitBox(HitPart.BODY)).rebuild();
        assertFalse(rig.raycast(0, 0.5, -0.5, 0, 0, 1, 5), "从面上出发没有入射点");
    }

    @Test
    void zeroLengthSegmentIsAMiss() {
        HitRig rig = new HitRigBuilder(unitBox(HitPart.BODY)).rebuild();
        // 起点在形状内部、终点与起点重合：这是"点在形状内"，不是命中，不能让调用方混用。
        assertFalse(rig.raycastSegment(0, 0.5, 0, 0, 0.5, 0));
        assertTrue(rig.contains(0, 0.5, 0), "contains 负责回答点是否在形状内");
    }

    @Test
    void unbuiltRigNeverReportsHits() {
        HitRigBuilder builder = new HitRigBuilder(unitBox(HitPart.HEAD));
        HitRig unbuilt = builder.rig();
        assertFalse(unbuilt.isBuilt());
        // 未构建时内部数组全是零，原点处有一个退化盒；任何查询都必须判未命中。
        assertFalse(unbuilt.raycast(0, 0, -2, 0, 0, 1, 5));
        assertFalse(unbuilt.raycastSegment(0, 0, -2, 0, 0, 2));
        assertFalse(unbuilt.contains(0, 0, 0));
        assertTrue(Double.isNaN(unbuilt.hitT()));

        HitRig built = builder.rebuild();
        assertTrue(built.isBuilt());
        assertTrue(built.raycastSegment(0, 0.5, -2, 0, 0.5, 2));
    }

    @Test
    void nonUniformModelScaleIsRejectedInsteadOfGuessed() {
        // 非均匀缩放时真实形状是 S·R，构建器给的是 R·S；角点不同，只能整组判不可用。
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> HumanoidRigBake.bake("mixed", BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE), 1.0, 1.2));
        assertTrue(error.getMessage().contains("non-uniform"), error.getMessage());
    }

    @Test
    void uniformModelScaleIsAccepted() {
        RigTemplate template = HumanoidRigBake.bake("uniform",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE), 0.7, 0.7);
        HitRig rig = new HitRigBuilder(template).rebuild();
        // 0.7 倍缩放后头顶在 2.0 × 0.7 = 1.4 格。
        assertEquals(1.4, rig.maxY(), 1e-6);
    }
}
