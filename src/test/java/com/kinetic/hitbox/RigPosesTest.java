package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 参考姿态：躺平的摆放、侧躺进度的效果。
 *
 * <p>侧躺是"趴着换弹/打药"的姿势，也是玩家实际会看到的样子；它必须能被同一套骨架表达，
 * 否则"实时贴合"就不成立。
 */
class RigPosesTest {

    @Test
    void lyingPoseIsCentredOnTheOriginAndSitsOnTheGround() {
        HitRig rig = RigPoses.lying(new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE)));

        // 平移量由实测包围盒反推：身体中点应在原点上方，脚底贴地。
        assertEquals(0.0, (rig.minZ() + rig.maxZ()) * 0.5, 0.02);
        assertEquals(0.0, (rig.minX() + rig.maxX()) * 0.5, 0.02);
        assertEquals(0.0, rig.minY(), 0.02);
        // 躺下后总高就是身体厚度，远低于站立的 1.875。
        assertTrue(rig.maxY() < 0.6, "maxY=" + rig.maxY());
        // 但长度接近 1.9 格，箱子只有 0.6。
        assertTrue(rig.maxZ() - rig.minZ() > 1.8, "length=" + (rig.maxZ() - rig.minZ()));
    }

    @Test
    void sideLyingRollsTheBodyOntoItsSideWithoutMovingTheHead() {
        RigTemplate template = BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE);
        HitRig flat = RigPoses.lying(new HitRigBuilder(template));
        HitRig side = RigPoses.lying(new HitRigBuilder(template), 1.0);

        // 侧躺把躯干立起来：同一个人躺着比侧躺着矮。
        assertTrue(side.maxY() > flat.maxY() + 0.02,
                "flat=" + flat.maxY() + " side=" + side.maxY());

        // 侧滚的轴穿过身体长轴，头部位置只该有很小的偏移。
        int flatHead = headBox(flat);
        int sideHead = headBox(side);
        assertEquals(flat.boxCenterX(flatHead), side.boxCenterX(sideHead), 0.02);
        assertEquals(flat.boxCenterZ(flatHead), side.boxCenterZ(sideHead), 0.12);
    }

    @Test
    void sideRollBanksTheBodyInsteadOfJustShrinkingTheBox() {
        RigTemplate template = BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE);
        HitRig flat = RigPoses.lying(new HitRigBuilder(template));
        HitRig side = RigPoses.lying(new HitRigBuilder(template), 1.0);

        double flatGap = Math.abs(armY(flat, "LeftArm") - armY(flat, "RightArm"));
        double sideGap = Math.abs(armY(side, "LeftArm") - armY(side, "RightArm"));
        // 平躺时两条手臂同高；侧躺 70° 之后一条被抬上去，高度差必须明显。
        assertTrue(flatGap < 0.01, "flat gap=" + flatGap);
        assertTrue(sideGap > 0.15, "side gap=" + sideGap);
    }

    @Test
    void sideRollIsRejectedOutsideItsRange() {
        HitRigBuilder builder = new HitRigBuilder(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE));
        assertThrows(IllegalArgumentException.class, () -> RigPoses.lying(builder, -0.1));
        assertThrows(IllegalArgumentException.class, () -> RigPoses.lying(builder, 1.1));
    }

    @Test
    void twoPosesNeedTwoBuilders() {
        // 同一个构建器的两次重建是同一份对象：这是零分配的代价，也是必须写下来的约束。
        RigTemplate template = BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE);
        HitRigBuilder shared = new HitRigBuilder(template);
        HitRig first = RigPoses.standing(shared);
        HitRig second = RigPoses.lying(shared);
        assertTrue(first == second, "同一个构建器只产出一个结果对象");
        assertTrue(second.maxY() < 0.6, "后一次姿态覆盖了前一次");
    }

    private static double armY(HitRig rig, String bone) {
        for (int i = 0; i < rig.boxCount(); i++) {
            if (bone.equals(rig.boxBoneName(i))) {
                return rig.boxCenterY(i);
            }
        }
        throw new AssertionError("no box on " + bone);
    }

    private static int headBox(HitRig rig) {
        for (int i = 0; i < rig.boxCount(); i++) {
            if (rig.boxPart(i) == HitPart.HEAD) {
                return i;
            }
        }
        throw new AssertionError("no head box");
    }
}
