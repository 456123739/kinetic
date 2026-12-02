package com.kinetic.hitbox;

import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 坐标系一致性：命中骨架必须与渲染管线在同一个空间里。
 *
 * <p>渲染侧对 Bedrock 数据做了三件事，缺一件命中形状就和画面对不上：
 * X 镜像（枢轴 {@code -x}、立方体 {@code x ∈ [-(origin+size), -origin]}）、
 * 骨骼旋转 {@code rx/ry} 取反而 {@code rz} 不变、绕枢轴旋转后叠加父空间平移。
 *
 * <p>这里不调用生产代码的烘焙，而是另写一份按上述规则实现的参考变换，把同一姿态下同一块立方体
 * 的盒中心与半长算出来逐项对比。生产代码一旦在符号、镜像或旋转顺序上走样，这条测试就会红。
 */
class RenderFrameConformanceTest {

    private static final double SCALE = HumanoidRigBake.MODEL_UNITS_TO_BLOCKS;
    private static final double EPS = 1e-6;

    @Test
    void restPoseMatchesTheRenderSpaceBoxes() {
        assertConforms(Map.of());
    }

    @Test
    void headPitchMatchesTheRenderSpaceBoxes() {
        assertConforms(Map.of("Head", new double[]{30, 0, 0}));
    }

    @Test
    void wholeBodyYawMatchesTheRenderSpaceBoxes() {
        assertConforms(Map.of("Root", new double[]{0, 45, 0}));
    }

    @Test
    void composedPoseMatchesTheRenderSpaceBoxes() {
        Map<String, double[]> pose = new LinkedHashMap<>();
        pose.put("Root", new double[]{0, 25, 0});
        pose.put("UpBody", new double[]{10, 0, 0});
        pose.put("Head", new double[]{20, 0, 0});
        assertConforms(pose);
    }

    @Test
    void limbRotationsMatchTheRenderSpaceBoxes() {
        Map<String, double[]> pose = new LinkedHashMap<>();
        pose.put("LeftArm", new double[]{-40, 10, 0});
        pose.put("LeftLeg", new double[]{25, 0, 0});
        pose.put("RightLowerLeg", new double[]{-30, 0, 0});
        assertConforms(pose);
    }

    private void assertConforms(Map<String, double[]> pose) {
        List<Bone> bones = BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE);
        RigTemplate template = HumanoidRigBake.bake("conformance", bones);
        HitRigBuilder builder = new HitRigBuilder(template);
        builder.reset();
        for (Map.Entry<String, double[]> entry : pose.entrySet()) {
            double[] angles = entry.getValue();
            if (!builder.rotate(entry.getKey(), angles[0], angles[1], angles[2])) {
                throw new AssertionError("template is missing bone " + entry.getKey());
            }
        }
        HitRig rig = builder.rebuild();

        Reference reference = new Reference(bones, pose);
        RigBox[] boxes = template.boxes();
        for (int i = 0; i < boxes.length; i++) {
            String name = template.bones()[boxes[i].bone()].name();
            double[] expected = reference.worldBox(name);
            assertEquals(expected[0] * SCALE, rig.boxCenterX(i), EPS, name + " cx");
            assertEquals(expected[1] * SCALE, rig.boxCenterY(i), EPS, name + " cy");
            assertEquals(expected[2] * SCALE, rig.boxCenterZ(i), EPS, name + " cz");
            assertEquals(expected[3] * SCALE, rig.boxHalfX(i), EPS, name + " hx");
            assertEquals(expected[4] * SCALE, rig.boxHalfY(i), EPS, name + " hy");
            assertEquals(expected[5] * SCALE, rig.boxHalfZ(i), EPS, name + " hz");
        }
    }

    /** 按渲染侧规则独立实现的变换。 */
    private static final class Reference {

        private final List<Bone> bones;
        private final Map<String, double[]> pose;
        private final Map<String, double[]> world = new LinkedHashMap<>();

        Reference(List<Bone> bones, Map<String, double[]> pose) {
            this.bones = bones;
            this.pose = pose;
        }

        double[] worldBox(String name) {
            int index = indexOf(name);
            if (index < 0) {
                throw new IllegalStateException("no bone " + name);
            }
            double[] box = unionOfUnrotatedCubes(bones.get(index));
            if (box == null) {
                throw new IllegalStateException("no geometry on " + name);
            }
            double[] center = {(box[0] + box[3]) / 2, (box[1] + box[4]) / 2, (box[2] + box[5]) / 2};
            double[] half = {(box[3] - box[0]) / 2, (box[4] - box[1]) / 2, (box[5] - box[2]) / 2};
            double[] m = worldMatrix(index);
            return new double[]{
                    m[0] * center[0] + m[1] * center[1] + m[2] * center[2] + m[9],
                    m[3] * center[0] + m[4] * center[1] + m[5] * center[2] + m[10],
                    m[6] * center[0] + m[7] * center[1] + m[8] * center[2] + m[11],
                    Math.abs(m[0]) * half[0] + Math.abs(m[1]) * half[1] + Math.abs(m[2]) * half[2],
                    Math.abs(m[3]) * half[0] + Math.abs(m[4]) * half[1] + Math.abs(m[5]) * half[2],
                    Math.abs(m[6]) * half[0] + Math.abs(m[7]) * half[1] + Math.abs(m[8]) * half[2]};
        }

        private double[] worldMatrix(int index) {
            Bone bone = bones.get(index);
            String name = bone.name;
            if (world.containsKey(name)) {
                return world.get(name);
            }
            double[] angles = pose.get(name);
            double x = angles == null ? 0 : angles[0];
            double y = angles == null ? 0 : angles[1];
            double z = angles == null ? 0 : angles[2];
            // 渲染空间的角：rx/ry 取反、rz 不变。
            double[] r = zyx(-Math.toRadians(x), -Math.toRadians(y), Math.toRadians(z));
            float[] pivotIn = bone.pivot == null ? new float[3] : bone.pivot;
            double[] pivot = {-pivotIn[0], pivotIn[1], pivotIn[2]};
            double[] local = new double[]{
                    r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7], r[8],
                    pivot[0] - (r[0] * pivot[0] + r[1] * pivot[1] + r[2] * pivot[2]),
                    pivot[1] - (r[3] * pivot[0] + r[4] * pivot[1] + r[5] * pivot[2]),
                    pivot[2] - (r[6] * pivot[0] + r[7] * pivot[1] + r[8] * pivot[2])};
            double[] result;
            int parent = indexOf(bone.parent);
            result = parent < 0 ? local : multiply(worldMatrix(parent), local);
            world.put(name, result);
            return result;
        }

        private int indexOf(String name) {
            if (name == null) {
                return -1;
            }
            for (int i = 0; i < bones.size(); i++) {
                if (bones.get(i).name.equals(name)) {
                    return i;
                }
            }
            return -1;
        }

        private static double[] multiply(double[] a, double[] b) {
            double[] out = new double[12];
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    out[row * 3 + col] = a[row * 3] * b[col]
                            + a[row * 3 + 1] * b[3 + col]
                            + a[row * 3 + 2] * b[6 + col];
                }
                out[9 + row] = a[row * 3] * b[9] + a[row * 3 + 1] * b[10]
                        + a[row * 3 + 2] * b[11] + a[9 + row];
            }
            return out;
        }

        private static double[] unionOfUnrotatedCubes(Bone bone) {
            if (bone.cubes == null || bone.cubes.isEmpty()) {
                return null;
            }
            double[] box = null;
            for (Cube cube : bone.cubes) {
                if (isRotated(cube) || cube.origin == null || cube.size == null) {
                    continue;
                }
                double inflate = cube.inflate != null ? cube.inflate
                        : (bone.inflate != 0 ? bone.inflate : 0);
                double x0 = -(cube.origin[0] + cube.size[0]) - inflate;
                double x1 = -cube.origin[0] + inflate;
                double y0 = cube.origin[1] - inflate;
                double y1 = cube.origin[1] + cube.size[1] + inflate;
                double z0 = cube.origin[2] - inflate;
                double z1 = cube.origin[2] + cube.size[2] + inflate;
                if (box == null) {
                    box = new double[]{x0, y0, z0, x1, y1, z1};
                } else {
                    box[0] = Math.min(box[0], x0);
                    box[1] = Math.min(box[1], y0);
                    box[2] = Math.min(box[2], z0);
                    box[3] = Math.max(box[3], x1);
                    box[4] = Math.max(box[4], y1);
                    box[5] = Math.max(box[5], z1);
                }
            }
            return box;
        }

        private static boolean isRotated(Cube cube) {
            if (cube.rotation == null) {
                return false;
            }
            for (float value : cube.rotation) {
                if (Math.abs(value) > 1e-6f) {
                    return true;
                }
            }
            return false;
        }

        private static double[] zyx(double rx, double ry, double rz) {
            double cx = Math.cos(rx);
            double sx = Math.sin(rx);
            double cy = Math.cos(ry);
            double sy = Math.sin(ry);
            double cz = Math.cos(rz);
            double sz = Math.sin(rz);
            return new double[]{
                    cz * cy, cz * sy * sx - sz * cx, cz * sy * cx + sz * sx,
                    sz * cy, sz * sy * sx + cz * cx, sz * sy * cx - cz * sx,
                    -sy, cy * sx, cy * cx};
        }
    }
}
