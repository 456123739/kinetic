package com.kinetic.taczaddon;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tacz.guns.client.resource.pojo.model.BedrockModelPOJO;
import com.tacz.guns.client.resource.pojo.model.BedrockVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 空间等价：几何-only 替换必须与原路径逐顶点一致。
 *
 * <p>契约：烘焙时用**空 PoseStack** 调 {@code part.render}，得到的是"父空间"顶点；
 * 绘制时只乘调用点的 {@code pose}。因此下面的两个流必须等价：
 * <ul>
 *   <li>S1（原路径）：push P → {@code part.render} → 捕获；</li>
 *   <li>S2（替换路径）：空栈烘焙 → 逐顶点乘 P。</li>
 * </ul>
 * 位置与法线容差 1e-4（浮点结合顺序不同），uv 与光照必须完全相等。
 */
class TaczPartSpaceEquivalenceTest {
    private static final Path FIXTURES = Path.of("gradle", "tacz-gun-fixtures");
    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(com.tacz.guns.client.resource.pojo.model.CubesItem.class,
                    new com.tacz.guns.client.resource.pojo.model.CubesItem.Deserializer())
            .create();

    @Test
    void bakedParentSpaceMatchesDirectRender() throws Exception {
        assumeTrue(Files.isDirectory(FIXTURES), "缺少真实枪械夹具");
        var files = new ArrayList<Path>();
        try (var stream = Files.list(FIXTURES)) {
            stream.filter(p -> p.getFileName().toString().endsWith("_geo.json")).sorted().forEach(files::add);
        }
        assumeTrue(!files.isEmpty(), "夹具目录里没有 *_geo.json");

        var loader = new TaczDevRemapper(TaczPartSpaceEquivalenceTest.class.getClassLoader());
        var modelClass = loader.loadClass("com.tacz.guns.client.model.bedrock.BedrockModel");
        for (var file : files) {
            var pojo = GSON.fromJson(Files.readString(file), BedrockModelPOJO.class);
            var model = modelClass.getConstructor(BedrockModelPOJO.class, BedrockVersion.class)
                    .newInstance(pojo, BedrockVersion.NEW);
            @SuppressWarnings("unchecked")
            var roots = (List<Object>) modelClass.getMethod("getShouldRender").invoke(model);
            var parts = new ArrayList<Object>();
            for (var root : roots) {
                clearIlluminated(root);
                Object children = root.getClass().getField("children").get(root);
                if (children instanceof List<?> list && !list.isEmpty()) {
                    parts.addAll(list);
                } else {
                    parts.add(root);
                }
            }
            var pose = pose();
            var matrix = new Matrix4f(pose.last().pose());
            var normalMatrix = new org.joml.Matrix3f(pose.last().normal());

            for (var part : parts) {
                String partName = String.valueOf(part.getClass().getField("name").get(part));
                var direct = new Capture();
                render(part, pose, direct);

                var baked = new Capture();
                render(part, new PoseStack(), baked);
                baked.transform(matrix, normalMatrix);

                assertEquals(direct.count, baked.count,
                        file.getFileName() + " / " + partName + " 顶点数必须一致");
                for (int i = 0; i < direct.data.size(); i++) {
                    float a = direct.data.get(i);
                    float b = baked.data.get(i);
                    if (i % 8 == 3 || i % 8 == 4) {
                        assertEquals(a, b, 0f, "uv 必须完全相等");
                    } else {
                        assertTrue(Math.abs(a - b) < 1e-4f,
                                file.getFileName() + " / " + partName + " 第 " + i
                                        + " 个分量不等：" + a + " vs " + b);
                    }
                }
            }
        }
    }

    private static void clearIlluminated(Object part) throws Exception {
        part.getClass().getField("illuminated").setBoolean(part, false);
        Object children = part.getClass().getField("children").get(part);
        if (children instanceof List<?> list) {
            for (var child : list) {
                clearIlluminated(child);
            }
        }
    }

    private static void render(Object part, PoseStack pose, Capture sink) throws Exception {
        part.getClass().getMethod("render", PoseStack.class, ItemDisplayContext.class, VertexConsumer.class,
                        int.class, int.class, float.class, float.class, float.class, float.class,
                        net.minecraft.client.renderer.MultiBufferSource.class)
                .invoke(part, pose, ItemDisplayContext.FIRST_PERSON_RIGHT_HAND, sink,
                        0xF000F0, 0, 1f, 1f, 1f, 1f, null);
    }

    private static PoseStack pose() {
        var pose = new PoseStack();
        pose.translate(0.35, -0.2, 0.5);
        pose.mulPose(new org.joml.Quaternionf().rotationXYZ(0.12f, 0.4f, -0.07f));
        return pose;
    }

    /** 每顶点 8 个 float：位置 3 + uv 2 + normal 3（够用于等价判定）。 */
    private static final class Capture implements VertexConsumer {
        private final List<Float> data = new ArrayList<>();
        private int count;
        private float x;
        private float y;
        private float z;
        private float u;
        private float v;
        private float nx;
        private float ny;
        private float nz;

        void transform(Matrix4f m, org.joml.Matrix3f normalMatrix) {
            for (int i = 0; i < data.size(); i += 8) {
                float px = data.get(i);
                float py = data.get(i + 1);
                float pz = data.get(i + 2);
                data.set(i, m.m00() * px + m.m10() * py + m.m20() * pz + m.m30());
                data.set(i + 1, m.m01() * px + m.m11() * py + m.m21() * pz + m.m31());
                data.set(i + 2, m.m02() * px + m.m12() * py + m.m22() * pz + m.m32());
                float nx = data.get(i + 5);
                float ny = data.get(i + 6);
                float nz = data.get(i + 7);
                data.set(i + 5, normalMatrix.m00() * nx + normalMatrix.m10() * ny + normalMatrix.m20() * nz);
                data.set(i + 6, normalMatrix.m01() * nx + normalMatrix.m11() * ny + normalMatrix.m21() * nz);
                data.set(i + 7, normalMatrix.m02() * nx + normalMatrix.m12() * ny + normalMatrix.m22() * nz);
            }
        }

        private void push() {
            data.add(x);
            data.add(y);
            data.add(z);
            data.add(u);
            data.add(v);
            data.add(nx);
            data.add(ny);
            data.add(nz);
            count++;
        }

        @Override
        public VertexConsumer vertex(double px, double py, double pz) {
            x = (float) px;
            y = (float) py;
            z = (float) pz;
            return this;
        }

        @Override
        public VertexConsumer color(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer uv(float uu, float vv) {
            u = uu;
            v = vv;
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int uu, int vv) {
            return this;
        }

        @Override
        public VertexConsumer uv2(int uu, int vv) {
            return this;
        }

        @Override
        public VertexConsumer normal(float ax, float ay, float az) {
            nx = ax;
            ny = ay;
            nz = az;
            return this;
        }

        @Override
        public void endVertex() {
            push();
        }

        @Override
        public void defaultColor(int r, int g, int b, int a) {
        }

        @Override
        public void unsetDefaultColor() {
        }
    }
}
