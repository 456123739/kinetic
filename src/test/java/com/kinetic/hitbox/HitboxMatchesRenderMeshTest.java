package com.kinetic.hitbox;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.GeoBuilder;
import com.kinetic.format.parser.pojo.model.GeoModel;
import com.kinetic.proto.mixel.asset.model.data.CubeLegacy;
import com.kinetic.proto.mixel.asset.model.data.Cubes;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命中盒必须与**渲染管线真实顶点**一致。
 *
 * <p>为什么要有这条：先前所有"贴合度"验证（{@code FitProbe}、{@code MeshErrorFigure}、
 * {@code PerBoneBoxesTest.cubeRange}）都是 {@code PerBoneBoxes.range()} 的副本，
 * 拿同一份公式算出来的"网格"去比同一份公式算出来的"形状"，等于 A 对 A 自证——
 * 立方体旋转缺失、X 镜像写反、inflate 约定搞错，**没有一个能被发现**。
 *
 * <p>这里改拿 {@link GeoBuilder} 输出的顶点位置（就是送去渲染的那批 float）当参照，
 * 逐立方体取包围盒，与烘焙出的盒比对。参照与被测来自两条不同的代码路径，
 * 这才算真的验过。
 */
class HitboxMatchesRenderMeshTest {

    /** 允许误差（格）：浮点与模型单位换算的噪声，远小于 1/16。 */
    private static final double EPS = 1.0 / 1024.0;

    @Test
    void everyBoxEqualsTheRenderMeshCubeItCovers() throws Exception {
        double unit = HumanoidRigBake.MODEL_UNITS_TO_BLOCKS;
        int checked = 0;

        // 只列真实存在的模型。之前写了不存在的 "main_wide"，readModel 吞异常返回 null、
        // 循环 continue，等于"声称测两个模型实际只测一个"（审查 B4）。
        for (String model : new String[]{"main"}) {
            GeoModel raw = readModel(model);
            assertTrue(raw != null, "模型资源不存在：" + model + "（不能静默跳过）");
            GeoBuilder.Result result = GeoBuilder.build(raw);
            List<com.kinetic.proto.mixel.asset.model.data.Bone> bones =
                    result.model().bones();
            Cubes cubes = Cubes.parseFrom(toBytes(result.model().cubes()));
            List<CubeLegacy> all = cubes.cubesLegacy();

            int cursor = 0;
            for (com.kinetic.proto.mixel.asset.model.data.Bone bone : bones) {
                int count = bone.cubeCount().orElse(0);
                for (int c = 0; c < count; c++) {
                    CubeLegacy cube = all.get(cursor++);
                    double[] mesh = aabb(cube.pos());
                    double[] box = hitboxOf(model, bone.name(), c, unit);
                    if (box == null) {
                        continue;
                    }

                    for (int axis = 0; axis < 3; axis++) {
                        assertTrue(Math.abs(mesh[axis] - box[axis]) < EPS,
                                String.format("%s/%s 立方体%d 第%d轴 min 不符：网格 %.5f vs 命中盒 %.5f",
                                        model, bone.name(), c, axis, mesh[axis], box[axis]));
                        assertTrue(Math.abs(mesh[axis + 3] - box[axis + 3]) < EPS,
                                String.format("%s/%s 立方体%d 第%d轴 max 不符：网格 %.5f vs 命中盒 %.5f",
                                        model, bone.name(), c, axis, mesh[axis + 3], box[axis + 3]));
                    }
                    checked++;
                }
            }
        }
        assertTrue(checked >= 40, "样本太少：只比了 " + checked + " 个立方体");
        // 必须真的覆盖到带自身旋转的立方体，否则这条锁对"旋转被忽略"无感。
        int rotated = 0;
        for (com.kinetic.format.parser.pojo.model.Bone bone : bones("main")) {
            if (bone.cubes == null) {
                continue;
            }
            for (com.kinetic.format.parser.pojo.model.Cube cube : bone.cubes) {
                if (cube.rotation != null
                        && (cube.rotation[0] != 0 || cube.rotation[1] != 0 || cube.rotation[2] != 0)) {
                    rotated++;
                }
            }
        }
        assertTrue(rotated > 0, "模型里应当有带自身旋转的立方体，否则这条锁测不到旋转");
    }

    /** 从烘焙出的形状里取某骨骼第 index 个盒（模型单位 → 格）。 */
    private static double[] hitboxOf(String model, String boneName, int index, double unit) {
        RigTemplate template = PerBoneBoxes.bakePerCube(model, bones(model));
        HitRig rig = new HitRigBuilder(template).rebuild();
        int seen = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            if (!boneName.equals(rig.boxBoneName(i))) {
                continue;
            }
            if (seen++ != index) {
                continue;
            }
            return new double[]{
                    (rig.boxCenterX(i) - rig.boxHalfX(i)),
                    (rig.boxCenterY(i) - rig.boxHalfY(i)),
                    (rig.boxCenterZ(i) - rig.boxHalfZ(i)),
                    (rig.boxCenterX(i) + rig.boxHalfX(i)),
                    (rig.boxCenterY(i) + rig.boxHalfY(i)),
                    (rig.boxCenterZ(i) + rig.boxHalfZ(i))};
        }
        return null;
    }

    private static double[] aabb(List<Float> pos) {
        double[] out = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE,
                -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i + 2 < pos.size(); i += 3) {
            for (int axis = 0; axis < 3; axis++) {
                out[axis] = Math.min(out[axis], pos.get(i + axis));
                out[axis + 3] = Math.max(out[axis + 3], pos.get(i + axis));
            }
        }
        return out;
    }

    private static GeoModel readModel(String model) {
        try (Reader reader = new InputStreamReader(
                HitboxMatchesRenderMeshTest.class.getResourceAsStream(
                        "/assets/kinetic/builtin/misc/2_steve/models/" + model + ".json"),
                StandardCharsets.UTF_8)) {
            return new Gson().fromJson(JsonParser.parseReader(reader), GeoModel.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] toBytes(java.nio.ByteBuffer buffer) {
        java.nio.ByteBuffer copy = buffer.duplicate();
        byte[] out = new byte[copy.remaining()];
        copy.get(out);
        return out;
    }

    private static List<com.kinetic.format.parser.pojo.model.Bone> bones(String model) {
        GeoModel raw = readModel(model);
        return raw == null ? java.util.List.of() : raw.minecraftGeometry.get(0).bones;
    }
}
