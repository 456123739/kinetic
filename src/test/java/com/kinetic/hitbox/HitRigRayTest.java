package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命中形状求交的几何正确性：坐标系、朝向、分段归属、距离上限。
 *
 * <p>约定：实体局部空间原点在脚底，Y 向上，**-Z 为正面**（与模型静止空间一致）。
 * 换算比例取原版玩家模型渲染缩放 0.9375/16，因此 32 单位的模型高 1.875 格。
 */
class HitRigRayTest {

    private static final double EPS = 1e-9;

    private static HitRig steve() {
        return new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE)).rebuild();
    }

    @Test
    void headShotFromTheFrontIsHead() {
        HitRig rig = steve();
        // 眼高约 1.62，正前方射向身体。
        assertTrue(rig.raycast(0, 1.62, -5, 0, 0, 1, 10));
        assertTrue(rig.hitPart() == HitPart.HEAD, "part=" + rig.hitPart());
        // 头部盒前表面在 z = -0.25（半格宽 0.25），从 -5 打过来命中距离约 4.75。
        assertTrue(Math.abs(rig.hitT() - 4.75) < 0.02, "t=" + rig.hitT());
    }

    @Test
    void chestShotIsBody() {
        HitRig rig = steve();
        assertTrue(rig.raycast(0, 1.0, -5, 0, 0, 1, 10));
        assertTrue(rig.hitPart() == HitPart.BODY, "part=" + rig.hitPart());
    }

    @Test
    void legsAreBodyNotHead() {
        HitRig rig = steve();
        assertTrue(rig.raycast(0.1, 0.3, -5, 0, 0, 1, 10));
        assertTrue(rig.hitPart() == HitPart.BODY, "part=" + rig.hitPart());
    }

    @Test
    void shotAboveTheHeadMisses() {
        HitRig rig = steve();
        // 头顶 1.875，这里从 2.5 平行射过。
        assertFalse(rig.raycast(0, 2.5, -5, 0, 0, 1, 10));
    }

    @Test
    void rayThatStopsShortDoesNotHit() {
        HitRig rig = steve();
        assertFalse(rig.raycast(0, 1.62, -5, 0, 0, 1, 4.0));
        assertTrue(rig.raycast(0, 1.62, -5, 0, 0, 1, 5.0));
    }

    @Test
    void raycasterRespectsSidewaysOffset() {
        HitRig rig = steve();
        // 头部宽 0.5，x=0.45 在头侧穿过应当打空。
        assertFalse(rig.raycast(0.45, 1.5, -5, 0, 0, 1, 10));
        assertTrue(rig.raycast(0.2, 1.5, -5, 0, 0, 1, 10));
        // 手臂让 1.0~1.4 高度的轮廓变宽（模型宽 1.0，原版碰撞箱只有 0.6）：
        // 这是"看得见就打得中"的取舍，见命中形状决策文档。
        assertTrue(rig.raycast(0.45, 1.2, -5, 0, 0, 1, 10));
    }

    @Test
    void yawingTheBodySwingsTheSquareHeadFootprint() {
        HitRig upright = steve();
        // 头部俯视是 0.5×0.5 的方块：正面朝向时 x=0.32 在头侧穿过，打空。
        assertFalse(upright.raycast(0.32, 1.62, -5, 0, 0, 1, 10));

        HitRigBuilder builder = new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE));
        // 绕 Y 轴转 45°：方形投影涨到半对角 0.354，同一条射线就打到了。
        assertTrue(builder.rotate("Root", 0, 45, 0));
        HitRig turned = builder.rebuild();
        assertTrue(turned.raycast(0.32, 1.62, -5, 0, 0, 1, 10));
        assertTrue(turned.hitPart() == HitPart.HEAD, "part=" + turned.hitPart());
    }

    @Test
    void translatingTheRootLowersTheWholeBody() {
        HitRigBuilder builder = new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE));
        // 下沉 8 个模型单位 = 0.5 格（1/16 换算）：原本 1.62 的眼高落到 1.12，落在头部与躯干之间。
        assertTrue(builder.translate("Root", 0, -8, 0));
        HitRig lowered = builder.rebuild();
        assertTrue(lowered.maxY() < 2.0 - 0.4);
        assertTrue(lowered.raycast(0, 1.62 - 0.5, -5, 0, 0, 1, 10));
    }

    @Test
    void bowingTheHeadMovesTheHeadBoxForward() {
        HitRigBuilder builder = new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE));
        // 头骨绕 (0,24,0) 前倾 90°：中心从 (0,28,0) 移到 (0,24,-4)，即 z=-0.234 格。
        builder.rotate("Head", 90, 0, 0);
        HitRig rig = builder.rebuild();
        assertTrue(rig.raycast(0, 1.45, -5, 0, 0, 1, 10));
        assertTrue(rig.hitPart() == HitPart.HEAD, "part=" + rig.hitPart());
    }

    @Test
    void containsMatchesRaycastOnTheAxis() {
        HitRig rig = steve();
        assertTrue(rig.contains(0, 1.62, 0));
        assertFalse(rig.contains(0, 1.62, -0.4));
        assertFalse(rig.contains(0, 2.2, 0));
        // 头与躯干之间没有缝：1.41 附近仍属命中形状。
        assertTrue(rig.raycast(0, 1.41, -5, 0, 0, 1, 10));
    }

    @Test
    void segmentFormMatchesTheRayFormAndNeverTunnels() {
        HitRig rig = steve();
        // 一步从 -6 走到 +6：命中距离与射线式一致。
        assertTrue(rig.raycastSegment(0, 1.62, -6, 0, 1.62, 6));
        double t = rig.hitT();
        assertTrue(rig.raycast(0, 1.62, -6, 0, 0, 1, 12));
        assertTrue(Math.abs(t - rig.hitT()) < 1e-9, "segment=" + t + " ray=" + rig.hitT());

        // 高速弹丸：单步 8 格也不会穿过 0.234 厚的身体。
        assertTrue(rig.raycastSegment(0, 1.62, -4, 0, 1.62, 4));
        assertTrue(rig.hitPart() == HitPart.HEAD);

        // 短于目标的线段不命中。
        assertFalse(rig.raycastSegment(0, 1.62, -6, 0, 1.62, -5.5));
    }

    @Test
    void degenerateRayDirectionDoesNotProduceHits() {
        HitRig rig = steve();
        // 归一化方向为零向量属于调用方错误，这里只要求不抛异常、不产生假命中。
        assertFalse(rig.raycast(0, 1.62, -5, 0, 0, 0, 10));
        assertTrue(Double.isNaN(rig.hitT()), "没命中时距离必须是 NaN");
        assertTrue(rig.hitPart() == null, "没命中时分区必须失效");
        assertEquals(-1, rig.hitBox());
    }
}
