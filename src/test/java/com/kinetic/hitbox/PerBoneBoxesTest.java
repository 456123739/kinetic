package com.kinetic.hitbox;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import com.kinetic.format.parser.pojo.model.Geometry;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 每骨骼一盒的核心契约：覆盖是**完整**的（每根带立方体的骨骼都有盒，且盒罩住它的全部立方体），
 * 并且盒在骨骼空间里定义——骨骼一转，盒跟着转。
 */
class PerBoneBoxesTest {

    private static List<Bone> bones() {
        JsonObject root = read("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
    }

    private static JsonObject read(String path) {
        try (Reader reader = new InputStreamReader(
                PerBoneBoxesTest.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }

    @Test
    void everyBoneWithGeometryGetsExactlyOneBox() {
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bake("2_steve", bones);
        assertNotNull(template, "烘焙不应失败");

        int expected = 0;
        for (Bone bone : bones) {
            if (hasUsableCube(bone)) {
                expected++;
            }
        }
        assertEquals(expected, template.boxCount(),
                "盒数必须等于带可用立方体的骨骼数；少一根就有一段看得见却打不到的几何");

        // 反向锁：不能退化成"只覆盖 11 个身体部件"。
        assertTrue(template.boxCount() > 11,
                "每骨骼一盒必须覆盖超过 11 个部件，实际 " + template.boxCount());
    }

    @Test
    void everyCubeCornerIsInsideTheUnion() {
        // 注意覆盖范围：这里测的是**每骨骼一盒**那一副形状（bake），不是逐立方体那一副。
        // 变异验证时若把这条当成"盒清单"锁会误判——它只回答"并集有没有洞"，
        // "有没有漏建盒"由两个盒数用例负责。逐立方体那副的覆盖性由
        // perCubeBoxesAreExactlyTheCubes 传递保证（盒 == 立方体）。
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bake("2_steve", bones);
        HitRig rig = new HitRigBuilder(template).rebuild();

        int corners = 0;
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                double[] range = PerBoneBoxes.range(cube, bone);
                if (range == null) {
                    continue;
                }
                for (int corner = 0; corner < 8; corner++) {
                    double x = (corner & 1) == 0 ? range[0] : range[3];
                    double y = (corner & 2) == 0 ? range[1] : range[4];
                    double z = (corner & 4) == 0 ? range[2] : range[5];
                    double u = HumanoidRigBake.MODEL_UNITS_TO_BLOCKS;
                    assertTrue(rig.contains(x * u, y * u, z * u),
                            bone.name + " 的立方体角点落在形状外：这是一处漏判");
                    corners++;
                }
            }
        }
        assertTrue(corners > 300, "样本量太小，锁不住：只有 " + corners + " 个角点");
    }

    @Test
    void headPartCoversTheWholeHeadSubtree() {
        // 头部分区 = Head 骨骼**及其所有后代**（Hat、头发等）。
        // 只认精确名 "Head" 会让爆头永远落在被 Hat 包住的那一层上，见 headshotResolvesToHeadNotHat。
        List<Bone> bones = bones();
        java.util.Map<String, String> parents = new java.util.HashMap<>();
        for (Bone bone : bones) {
            parents.put(bone.name, bone.parent);
        }
        RigTemplate template = PerBoneBoxes.bakePerCube("2_steve", bones);
        HitRig rig = new HitRigBuilder(template).rebuild();

        int head = 0;
        int body = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            String bone = rig.boxBoneName(i);
            boolean inSubtree = false;
            String current = bone;
            for (int depth = 0; depth < 16 && current != null; depth++) {
                if ("Head".equals(current)) {
                    inSubtree = true;
                    break;
                }
                current = parents.get(current);
            }
            if (inSubtree) {
                assertEquals(HitPart.HEAD, rig.boxPart(i),
                        bone + " 属于 Head 子树，必须是 HEAD 分区");
                head++;
            } else {
                assertEquals(HitPart.BODY, rig.boxPart(i),
                        bone + " 不在 Head 子树里，不能算 HEAD");
                body++;
            }
        }
        assertTrue(head > 1, "Head 子树应当有不止一个盒（Head 本体 + Hat 等），实际 " + head);
        assertTrue(body > 0, "必须还有躯干/四肢的 BODY 盒");
    }

    @Test
    void headBoxFollowsHeadRotation() {
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bake("2_steve", bones);
        // 必须用两个 builder：一个 builder 只持有一个 HitRig，连续 rebuild 会让"静止"覆盖"转头"。
        HitRigBuilder turnedBuilder = new HitRigBuilder(template);
        turnedBuilder.reset();
        turnedBuilder.rotate("Head", 70, 0, 0);
        HitRig turned = turnedBuilder.rebuild();

        int headIndex = -1;
        for (int i = 0; i < turned.boxCount(); i++) {
            if (turned.boxPart(i) == HitPart.HEAD) {
                headIndex = i;
                break;
            }
        }
        assertTrue(headIndex >= 0, "必须有头部盒");

        HitRigBuilder restBuilder = new HitRigBuilder(template);
        restBuilder.reset();
        HitRig rest = restBuilder.rebuild();
        int restIndex = -1;
        for (int i = 0; i < rest.boxCount(); i++) {
            if (rest.boxPart(i) == HitPart.HEAD) {
                restIndex = i;
                break;
            }
        }

        double moved = Math.abs(turned.boxCenterY(headIndex) - rest.boxCenterY(restIndex))
                + Math.abs(turned.boxCenterZ(headIndex) - rest.boxCenterZ(restIndex));
        assertTrue(moved > 0.05, "头转 70° 后头盒必须跟着动，实际位移 " + moved);
    }

    @Test
    void perCubeShapeHasOneBoxPerCube() {
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bakePerCube("2_steve", bones);
        assertNotNull(template, "烘焙不应失败");

        int cubes = 0;
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                if (PerBoneBoxes.range(cube, bone) != null) {
                    cubes++;
                }
            }
        }
        assertEquals(cubes, template.boxCount(), "逐立方体方案必须每个立方体一个盒");
        assertTrue(template.boxCount() > 35,
                "必须比每骨骼一盒更多，实际 " + template.boxCount());
    }

    @Test
    void perCubeBoxesAreExactlyTheCubes() {
        // 逐立方体的意义就是"形状 == 网格"，所以每个盒的中心与半长必须与对应立方体一致。
        // 只锁盒数不够：把两个立方体并成一个盒，盒数会少，但如果并完后仍凑够盒数（重复一个）就漏检。
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bakePerCube("2_steve", bones);
        HitRig rig = new HitRigBuilder(template).rebuild();

        java.util.Set<String> expected = new java.util.HashSet<>();
        double unit = HumanoidRigBake.MODEL_UNITS_TO_BLOCKS;
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                double[] r = PerBoneBoxes.range(cube, bone);
                if (r == null) {
                    continue;
                }
                expected.add(String.format("%s|%.5f|%.5f|%.5f|%.5f|%.5f|%.5f",
                        bone.name, (r[0] + r[3]) / 2 * unit, (r[1] + r[4]) / 2 * unit,
                        (r[2] + r[5]) / 2 * unit, (r[3] - r[0]) / 2 * unit,
                        (r[4] - r[1]) / 2 * unit, (r[5] - r[2]) / 2 * unit));
            }
        }

        int matched = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            String key = String.format("%s|%.5f|%.5f|%.5f|%.5f|%.5f|%.5f",
                    rig.boxBoneName(i), rig.boxCenterX(i), rig.boxCenterY(i), rig.boxCenterZ(i),
                    rig.boxHalfX(i), rig.boxHalfY(i), rig.boxHalfZ(i));
            assertTrue(expected.contains(key),
                    "盒与任何立方体都不吻合，说明发生了并集：" + key);
            matched++;
        }
        assertEquals(expected.size(), matched, "盒数与立方体数必须一一对应");
    }

    @Test
    void headBoxesFollowHeadRotationInPerCubeShape() {
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bakePerCube("2_steve", bones);

        HitRigBuilder turned = new HitRigBuilder(template);
        turned.reset();
        turned.rotate("Head", 70, 0, 0);
        HitRig turnedRig = turned.rebuild();

        HitRigBuilder rest = new HitRigBuilder(template);
        rest.reset();
        HitRig restRig = rest.rebuild();

        double moved = 0;
        int heads = 0;
        for (int i = 0; i < turnedRig.boxCount(); i++) {
            if (turnedRig.boxPart(i) != HitPart.HEAD) {
                continue;
            }
            heads++;
            double best = Double.MAX_VALUE;
            for (int j = 0; j < restRig.boxCount(); j++) {
                if (restRig.boxPart(j) != HitPart.HEAD) {
                    continue;
                }
                double d = Math.abs(turnedRig.boxCenterY(i) - restRig.boxCenterY(j))
                        + Math.abs(turnedRig.boxCenterZ(i) - restRig.boxCenterZ(j));
                best = Math.min(best, d);
            }
            moved = Math.max(moved, best);
        }
        assertTrue(heads > 0, "逐立方体方案里必须有头部盒");
        assertTrue(moved > 0.05, "头转 70° 后至少一个头盒必须明显位移，实际 " + moved);
    }

    @Test
    void perCubeUnionCoversEveryCubeCorner() {
        // 补上审查轮次里发现的洞：逐立方体那副此前只有"盒 == 立方体"的传递保证，
        // 没有独立覆盖用例。这里直接验角点，避免将来改坏 bakePerCube 时无人报警。
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bakePerCube("2_steve", bones);
        HitRig rig = new HitRigBuilder(template).rebuild();
        double unit = HumanoidRigBake.MODEL_UNITS_TO_BLOCKS;

        int corners = 0;
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                double[] r = PerBoneBoxes.range(cube, bone);
                if (r == null) {
                    continue;
                }
                for (int corner = 0; corner < 8; corner++) {
                    double x = (corner & 1) == 0 ? r[0] : r[3];
                    double y = (corner & 2) == 0 ? r[1] : r[4];
                    double z = (corner & 4) == 0 ? r[2] : r[5];
                    assertTrue(rig.contains(x * unit, y * unit, z * unit),
                            bone.name + " 的立方体角点落在逐立方体形状外");
                    corners++;
                }
            }
        }
        assertTrue(corners > 300, "样本量太小：只有 " + corners + " 个角点");
    }

    @Test
    void headshotResolvesToHeadNotHat() {
        // 审查发现的真 bug：Hat 是 Head 的子骨骼，inflate 0.5 后严格包住 Head 的盒；
        // 求交取最近入射盒，于是任何方向打头都命中 Hat。若只认精确名 "Head" 判分区，
        // 爆头永远不生效。本用例断言的是**求交结局**，不是盒数。
        for (java.util.function.Function<java.util.List<Bone>, RigTemplate> bake
                : java.util.List.<java.util.function.Function<java.util.List<Bone>, RigTemplate>>of(
                        b -> PerBoneBoxes.bake("2_steve", b),
                        b -> PerBoneBoxes.bakeClustered("2_steve", b, 1.0, 1.0),
                        b -> PerBoneBoxes.bakePerCube("2_steve", b))) {
            HitRig rig = new HitRigBuilder(bake.apply(bones())).rebuild();
            double[][] rays = {
                    {0, 1.75, -3, 0, 0, 1},   // 正面
                    {0, 1.75, 3, 0, 0, -1},   // 背面
                    {0, 3, 0, 0, -1, 0},      // 上方
                    {3, 1.75, 0, -1, 0, 0}};  // 侧面
            for (double[] r : rays) {
                boolean hit = rig.raycast(r[0], r[1], r[2], r[3], r[4], r[5], 10);
                assertTrue(hit, "头部区域必须有命中");
                assertEquals(HitPart.HEAD, rig.hitPart(),
                        "打头必须判成 HEAD，实际命中盒 " + rig.boxBoneName(rig.hitBox()));
            }
        }
    }

    @Test
    void nonUniformScaleIsRejected() {
        // 与 HumanoidRigBake 一致：非均匀缩放下 R·S 与 S·R 不同，静默接受会让形状偏 0.075 格。
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> PerBoneBoxes.bake("2_steve", bones(), 0.7, 1.0));
    }

    @Test
    void duplicateBoneNamesAreRejected() {
        // 重名会让 index 互相覆盖、盒挂到错误枢轴，而且不会抛异常——必须显式拒绝。
        List<Bone> bones = new java.util.ArrayList<>(bones());
        Bone copy = new Bone();
        copy.name = "Head";
        copy.pivot = new float[]{0, 24, 0};
        copy.cubes = new java.util.ArrayList<>();
        bones.add(copy);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> PerBoneBoxes.bakePerCube("2_steve", bones));
    }

    @Test
    void childBeforeParentIsRejected() {
        // 非拓扑序会让父索引取到 null → NPE。要的是明确报错，而不是空指针。
        List<Bone> bones = new java.util.ArrayList<>(bones());
        java.util.Collections.reverse(bones);
        // 必须断言**消息**：只断言异常类型会被别的 IllegalArgumentException 蒙混过去
        // （RigBone 的 "bone must be >= 0" 也是 IAE），变异验证时这条就变成了假锁。
        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> PerBoneBoxes.bakePerCube("2_steve", bones));
        assertTrue(error.getMessage() != null && error.getMessage().contains("父骨骼"),
                "报错必须指出是父骨骼顺序问题，实际：" + error.getMessage());
    }

    @Test
    void flattenedCubeIsSkippedNotFatal() {
        // 负 inflate 把某轴精确压平时，该立方体在画面上是平面、不占体积：
        // 应跳过它，而不是让 RigBox 抛 "half extents must be positive" 废掉整次烘焙。
        List<Bone> bones = new java.util.ArrayList<>(bones());
        Bone thin = new Bone();
        thin.name = "Thin";
        thin.pivot = new float[]{0, 0, 0};
        com.kinetic.format.parser.pojo.model.Cube cube = new com.kinetic.format.parser.pojo.model.Cube();
        cube.origin = new float[]{0, 0, 0};
        cube.size = new float[]{2, 2, 2};
        cube.inflate = -1.0f;
        thin.cubes = new java.util.ArrayList<>();
        thin.cubes.add(cube);
        bones.add(thin);
        RigTemplate template = PerBoneBoxes.bakePerCube("2_steve", bones);
        assertNotNull(template, "压平的立方体不该让整次烘焙失败");
        HitRig rig = new HitRigBuilder(template).rebuild();
        for (int i = 0; i < rig.boxCount(); i++) {
            assertEquals(false, "Thin".equals(rig.boxBoneName(i)),
                    "零厚度立方体不该产生盒");
        }
    }

    @Test
    void emptyStringParentIsTreatedAsRoot() {
        // Bedrock 导出工具会写 "parent": ""。校验若把它当"没有父骨骼"而索引仍拿 "" 去查，
        // 就会 Integer 拆箱 NPE（审查 B1）。必须归一成 null 并正常烘焙。
        List<Bone> bones = new java.util.ArrayList<>(bones());
        Bone extra = new Bone();
        extra.name = "ExtraChild";
        extra.parent = "";
        extra.pivot = new float[]{0, 0, 0};
        com.kinetic.format.parser.pojo.model.Cube cube = new com.kinetic.format.parser.pojo.model.Cube();
        cube.origin = new float[]{0, 0, 0};
        cube.size = new float[]{2, 2, 2};
        extra.cubes = new java.util.ArrayList<>();
        extra.cubes.add(cube);
        bones.add(extra);
        RigTemplate template = PerBoneBoxes.bakePerCube("2_steve", bones);
        assertNotNull(template, "空字符串 parent 应当被当成根骨骼，而不是抛异常");
    }

    private static boolean hasUsableCube(Bone bone) {
        if (bone.cubes == null) {
            return false;
        }
        for (Cube cube : bone.cubes) {
            if (PerBoneBoxes.range(cube, bone) != null) {
                return true;
            }
        }
        return false;
    }

}
