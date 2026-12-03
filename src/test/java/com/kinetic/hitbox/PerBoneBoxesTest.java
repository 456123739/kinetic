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
        // 盒数已由上一个用例锁成"每带几何骨骼一个"，所以只要并集罩住全部立方体角点，
        // 就不存在"看得见却打不到"的几何。
        List<Bone> bones = bones();
        RigTemplate template = PerBoneBoxes.bake("2_steve", bones);
        HitRig rig = new HitRigBuilder(template).rebuild();

        int corners = 0;
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                double[] range = cubeRange(cube, bone);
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
    void headBoneIsTheOnlyHeadPart() {
        RigTemplate template = PerBoneBoxes.bake("2_steve", bones());
        HitRig rig = new HitRigBuilder(template).rebuild();
        int head = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            if (rig.boxPart(i) == HitPart.HEAD) {
                head++;
                assertEquals("Head", rig.boxBoneName(i), "只有 Head 骨骼能算作 HEAD 分区");
            }
        }
        assertEquals(1, head, "头部盒应当有且只有一个");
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

    private static boolean hasUsableCube(Bone bone) {
        if (bone.cubes == null) {
            return false;
        }
        for (Cube cube : bone.cubes) {
            if (cubeRange(cube, bone) != null) {
                return true;
            }
        }
        return false;
    }

    private static double[] cubeRange(Cube cube, Bone bone) {
        if (cube.origin == null || cube.size == null
                || cube.size[0] <= 0 || cube.size[1] <= 0 || cube.size[2] <= 0) {
            return null;
        }
        double inflate = cube.inflate != null ? cube.inflate
                : (bone.inflate != 0 ? bone.inflate : 0);
        double x0 = -(cube.origin[0] + cube.size[0]) - inflate;
        double x1 = -cube.origin[0] + inflate;
        double y0 = cube.origin[1] - inflate;
        double y1 = cube.origin[1] + cube.size[1] + inflate;
        double z0 = cube.origin[2] - inflate;
        double z1 = cube.origin[2] + cube.size[2] + inflate;
        return new double[]{Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1),
                Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)};
    }
}
