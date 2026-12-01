package com.kinetic.hitbox;

import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 烘焙对"非内置模型"的容错：自定义模型可能换骨骼名、加装饰立方体、缺部件。
 *
 * <p>这些不是测试数据的边角料，而是上传模型的真实形态——一个坏模型不能拖垮所有人的命中判定，
 * 也不能悄悄变成一副和画面对不上的形状。
 */
class HumanoidRigBakeTest {

    private static Bone bone(String name, String parent, float[] pivot, Cube... cubes) {
        Bone bone = new Bone();
        bone.name = name;
        bone.parent = parent;
        bone.pivot = pivot;
        bone.cubes = new ArrayList<>(List.of(cubes));
        return bone;
    }

    private static Cube cube(float x, float y, float z, float sx, float sy, float sz) {
        Cube cube = new Cube();
        cube.origin = new float[]{x, y, z};
        cube.size = new float[]{sx, sy, sz};
        return cube;
    }

    @Test
    void rotatedDecorativeCubesDoNotInflateTheBox() {
        Cube body = cube(-4, 12, -2, 8, 6, 4);
        Cube flap = cube(-8, 12, -2, 4, 4, 4);
        flap.rotation = new float[]{0, 45, 0};
        List<Bone> bones = List.of(
                bone("UpBody", null, new float[]{0, 12, 0}, body, flap),
                bone("Head", "UpBody", new float[]{0, 18, 0}, cube(-4, 18, -4, 8, 8, 8)),
                bone("LeftLeg", "UpBody", new float[]{2, 12, 0}, cube(0, 6, -2, 4, 6, 4)),
                bone("RightLeg", "UpBody", new float[]{-2, 12, 0}, cube(-4, 6, -2, 4, 6, 4)),
                bone("LeftArm", "UpBody", new float[]{5, 22, 0}, cube(4, 16, -2, 4, 6, 4)),
                bone("RightArm", "UpBody", new float[]{-5, 22, 0}, cube(-8, 16, -2, 4, 6, 4)));

        RigTemplate template = HumanoidRigBake.bake("synthetic", bones);
        RigBox torso = boxOn(template, "UpBody");
        // 带旋转的 4×4×4 装饰片不得把躯干撑到 12 宽：仍然只有身体自己的 8×6×4。
        assertEquals(4.0, torso.hx(), 1e-9);
        assertEquals(3.0, torso.hy(), 1e-9);
        assertEquals(2.0, torso.hz(), 1e-9);
    }

    @Test
    void cubeInflateIsHonoured() {
        Cube body = cube(-4, 12, -2, 8, 6, 4);
        body.inflate = 1.0f;
        List<Bone> bones = List.of(
                bone("UpBody", null, new float[]{0, 12, 0}, body),
                bone("Head", "UpBody", new float[]{0, 18, 0}, cube(-4, 18, -4, 8, 8, 8)),
                bone("LeftLeg", "UpBody", new float[]{2, 12, 0}, cube(0, 6, -2, 4, 6, 4)),
                bone("RightLeg", "UpBody", new float[]{-2, 12, 0}, cube(-4, 6, -2, 4, 6, 4)),
                bone("LeftArm", "UpBody", new float[]{5, 22, 0}, cube(4, 16, -2, 4, 6, 4)),
                bone("RightArm", "UpBody", new float[]{-5, 22, 0}, cube(-8, 16, -2, 4, 6, 4)));

        RigBox torso = boxOn(HumanoidRigBake.bake("synthetic", bones), "UpBody");
        assertEquals(5.0, torso.hx(), 1e-9);
    }

    @Test
    void modelWithoutHeadOrTorsoIsRejectedInsteadOfGuessed() {
        List<Bone> onlyLegs = List.of(
                bone("LeftLeg", null, new float[]{2, 12, 0}, cube(0, 6, -2, 4, 6, 4)),
                bone("RightLeg", null, new float[]{-2, 12, 0}, cube(-4, 6, -2, 4, 6, 4)));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> HumanoidRigBake.bake("legs-only", onlyLegs));
        assertTrue(error.getMessage().contains("legs-only"));
    }

    @Test
    void missingRootStillProducesAUsableRig() {
        // 有些模型把躯干直接挂在最外层，没有统一 Root；这不影响命中形状。
        List<Bone> bones = List.of(
                bone("Body", null, new float[]{0, 12, 0}, cube(-4, 12, -2, 8, 12, 4)),
                bone("Head", "Body", new float[]{0, 24, 0}, cube(-4, 24, -4, 8, 8, 8)),
                bone("LeftArm", "Body", new float[]{5, 22, 0}, cube(4, 16, -2, 4, 6, 4)),
                bone("RightArm", "Body", new float[]{-5, 22, 0}, cube(-8, 16, -2, 4, 6, 4)),
                bone("LeftLeg", "Body", new float[]{2, 12, 0}, cube(0, 6, -2, 4, 6, 4)),
                bone("RightLeg", "Body", new float[]{-2, 12, 0}, cube(-4, 6, -2, 4, 6, 4)));

        RigTemplate template = HumanoidRigBake.bake("flat", bones);
        assertTrue(template.boxCount() >= 3);
        HitRig rig = new HitRigBuilder(template).rebuild();
        assertTrue(rig.maxY() > 1.5);
        assertFalse(rig.contains(0, 3.0, 0));
    }

    @Test
    void boneNamesAreNormalizedBeforeMatching() {
        // 导出工具会写成 right_arm / RightArm / rightarm，都要能认出来。
        List<Bone> bones = List.of(
                bone("up_body", null, new float[]{0, 12, 0}, cube(-4, 12, -2, 8, 12, 4)),
                bone("HEAD", "up_body", new float[]{0, 24, 0}, cube(-4, 24, -4, 8, 8, 8)),
                bone("Right_Arm", "up_body", new float[]{-5, 22, 0}, cube(-8, 16, -2, 4, 6, 4)),
                bone("left.arm", "up_body", new float[]{5, 22, 0}, cube(4, 16, -2, 4, 6, 4)),
                bone("LeftLeg", "up_body", new float[]{2, 12, 0}, cube(0, 6, -2, 4, 6, 4)),
                bone("rightleg", "up_body", new float[]{-2, 12, 0}, cube(-4, 6, -2, 4, 6, 4)));

        RigTemplate template = HumanoidRigBake.bake("mixed-case", bones);
        assertEquals(1, template.countPart(HitPart.HEAD));
        assertEquals(5, template.countPart(HitPart.BODY));
    }

    private static RigBox boxOn(RigTemplate template, String boneName) {
        RigBone[] bones = template.bones();
        for (RigBox box : template.boxes()) {
            if (bones[box.bone()].name().equals(boneName)) {
                return box;
            }
        }
        throw new AssertionError("no box on " + boneName);
    }
}
