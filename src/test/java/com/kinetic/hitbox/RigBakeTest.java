package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 烘焙的命中形状必须与模型几何逐块重合。
 *
 * <p>这是"贴合"的第一层保证：不是拟合出来的近似，而是取每根骨骼**自己的立方体并集**。
 * 只要这条成立，任何姿态下的偏差就只来自"关节角与我们用的姿态描述是否一致"，与形状本身无关。
 */
class RigBakeTest {

    private static final double EPS = 1e-6;

    @Test
    void headBoxIsExactlyTheHeadCubeOfBothBuiltinModels() {
        for (String variant : List.of(BuiltinHitboxFixture.STEVE, BuiltinHitboxFixture.ALEX)) {
            RigTemplate template = BuiltinHitboxFixture.template(variant);
            RigBox head = null;
            for (RigBox box : template.boxes()) {
                if (box.part() == HitPart.HEAD) {
                    head = box;
                }
            }
            if (head == null) {
                throw new AssertionError("missing head box: " + variant);
            }

            // 模板里的原语写在模型单位里：头部立方体 [-4,24,-4] 尺寸 [8,8,8]，
            // 中心 (0,28,0)、半长 (4,4,4)，与渲染用的几何逐位相同。
            assertEquals(0.0, head.cx(), EPS, variant);
            assertEquals(28.0, head.cy(), EPS, variant);
            assertEquals(0.0, head.cz(), EPS, variant);
            assertEquals(4.0, head.hx(), EPS, variant);
            assertEquals(4.0, head.hy(), EPS, variant);
            assertEquals(4.0, head.hz(), EPS, variant);
        }
    }

    @Test
    void bodyIsCoveredByOneBoxPerAnimatedSegment() {
        for (String variant : List.of(BuiltinHitboxFixture.STEVE, BuiltinHitboxFixture.ALEX)) {
            RigTemplate template = BuiltinHitboxFixture.template(variant);
            // 头 + 腰 + 胸 + 左右大腿/小腿 + 左右上臂/前臂 = 11 段。
            assertEquals(11, template.boxCount(), variant);
            assertEquals(1, template.countPart(HitPart.HEAD), variant);
            assertEquals(10, template.countPart(HitPart.BODY), variant);
        }
    }

    @Test
    void armBoxesFollowEachModelsOwnThickness() {
        // 细手臂模型（alex）与粗手臂模型（steve）各用自己的立方体，不能共用一套比例。
        double steveArm = armHalfWidth(BuiltinHitboxFixture.template(BuiltinHitboxFixture.STEVE));
        double alexArm = armHalfWidth(BuiltinHitboxFixture.template(BuiltinHitboxFixture.ALEX));
        assertTrue(alexArm < steveArm, "alex=" + alexArm + " steve=" + steveArm);
        assertEquals(0.1250, steveArm, 1e-6);   // 2 单位
        assertEquals(0.09375, alexArm, 1e-9);   // 1.5 单位
    }

    @Test
    void heldItemsAndLocatorBonesNeverBecomeHitBoxes() {
        // 守的是部件表本身：一旦有人往 PARTS 里加了 hand/item/locator 这类附件骨骼，
        // 命中形状就会长出"打得中枪管却打不中人"的盒。
        for (String variant : List.of(BuiltinHitboxFixture.STEVE, BuiltinHitboxFixture.ALEX)) {
            RigTemplate template = BuiltinHitboxFixture.template(variant);
            RigBone[] bones = template.bones();
            for (RigBox box : template.boxes()) {
                String bone = HumanoidRigBake.normalize(bones[box.bone()].name());
                for (String forbidden : List.of("hand", "item", "locator", "blade", "sheath",
                        "rifle", "pistol", "backpack", "elytra")) {
                    assertTrue(!bone.contains(forbidden), variant + " 命中了附件骨骼: " + bone);
                }
            }
        }
    }

    @Test
    void headAndTorsoMatchTheRenderedEnvelope() {
        for (String variant : List.of(BuiltinHitboxFixture.STEVE, BuiltinHitboxFixture.ALEX)) {
            RigTemplate template = BuiltinHitboxFixture.template(variant);
            double scale = template.unitsToBlocks();
            RigBone[] bones = template.bones();
            for (RigBox box : template.boxes()) {
                String bone = bones[box.bone()].name();
                if (!bone.equals("Head") && !bone.equals("UpBody") && !bone.equals("UpperBody")) {
                    continue;
                }
                // 头部与躯干都必须落在 0.6×0.6 的俯视投影内。
                assertTrue(Math.abs(box.cx()) + box.hx() <= 0.3 / scale + EPS, variant + " " + bone);
                assertTrue(Math.abs(box.cz()) + box.hz() <= 0.3 / scale + EPS, variant + " " + bone);
            }
            HitRig rig = new HitRigBuilder(template).rebuild();
            assertTrue(rig.minX() >= -0.5 - EPS, variant + " minX=" + rig.minX());
            assertTrue(rig.maxX() <= 0.5 + EPS, variant + " maxX=" + rig.maxX());
            assertTrue(rig.minY() >= -EPS, variant + " minY=" + rig.minY());
            // KINETIC 取消原版绘制后不再乘 0.9375：模型 32 单位即 2.0 格。
            // 原版渲染是 32*0.9375/16 = 1.875，所以 KINETIC 的玩家模型比原版高 6.67%。
            assertEquals(2.0, rig.maxY(), 1e-6, variant);
        }
    }

    private static double armHalfWidth(RigTemplate template) {
        RigBone[] bones = template.bones();
        for (RigBox box : template.boxes()) {
            if (HumanoidRigBake.normalize(bones[box.bone()].name()).equals("rightarm")) {
                return box.hx() * template.unitsToBlocks();
            }
        }
        throw new AssertionError("no right arm box");
    }
}
