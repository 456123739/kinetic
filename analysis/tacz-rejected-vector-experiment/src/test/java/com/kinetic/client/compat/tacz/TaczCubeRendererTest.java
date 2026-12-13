package com.kinetic.client.compat.tacz;

import com.kinetic.util.UnsafeUtil;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tacz.guns.client.model.bedrock.BedrockCube;
import com.tacz.guns.client.model.bedrock.BedrockCubeBox;
import com.tacz.guns.client.model.bedrock.BedrockCubePerFace;
import com.tacz.guns.client.model.bedrock.BedrockPolygon;
import com.tacz.guns.client.model.bedrock.BedrockVertex;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TaczCubeRendererTest {
    static BedrockPolygon[] geometry() throws Exception {
        var random = new Random(123);
        var polygons = new BedrockPolygon[6];
        for (int i = 0; i < polygons.length; i++) {
            var polygon = (BedrockPolygon) UnsafeUtil.getUnsafe().allocateInstance(BedrockPolygon.class);
            var vertices = new BedrockVertex[4];
            for (int j = 0; j < vertices.length; j++) {
                vertices[j] = new BedrockVertex(random.nextFloat() * 64 - 32,
                        random.nextFloat() * 64 - 32, random.nextFloat() * 64 - 32,
                        random.nextFloat(), random.nextFloat());
            }
            put(polygon, BedrockPolygon.class, "vertices", vertices);
            put(polygon, BedrockPolygon.class, "normal", new Vector3f(.2f, -.3f, .7f));
            polygons[i] = polygon;
        }
        return polygons;
    }

    static BedrockCube cube(Class<? extends BedrockCube> type, BedrockPolygon[] geometry) throws Exception {
        var mapped = mappedCube(type);
        var cube = (BedrockCube) UnsafeUtil.getUnsafe().allocateInstance(mapped);
        put(cube, mapped, "polygons", geometry);
        return cube;
    }

    // Unit tests run named Minecraft classes, while the published TaCZ jar references SRG names.
    // Remap only the three Minecraft calls in the original compile loop; leave its code intact.
    private static Class<?> mappedCube(Class<?> type) throws Exception {
        byte[] bytes;
        try (var input = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            bytes = input.readAllBytes();
        }
        var writer = new org.objectweb.asm.ClassWriter(0);
        new org.objectweb.asm.ClassReader(bytes).accept(new org.objectweb.asm.ClassVisitor(
                org.objectweb.asm.Opcodes.ASM9, writer) {
            @Override public org.objectweb.asm.MethodVisitor visitMethod(int access, String name,
                    String descriptor, String signature, String[] exceptions) {
                return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9,
                        super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    @Override public void visitMethodInsn(int opcode, String owner, String method,
                                                          String desc, boolean itf) {
                        if (owner.equals("com/mojang/blaze3d/vertex/PoseStack$Pose")) {
                            if (method.equals("m_252922_")) method = "pose";
                            if (method.equals("m_252943_")) method = "normal";
                        } else if (owner.equals("com/mojang/blaze3d/vertex/VertexConsumer")
                                && method.equals("m_5954_")) method = "vertex";
                        super.visitMethodInsn(opcode, owner, method, desc, itf);
                    }
                };
            }
        }, 0);
        return new ClassLoader(type.getClassLoader()) {
            Class<?> define() {
                var code = writer.toByteArray();
                return defineClass(type.getName(), code, 0, code.length);
            }
        }.define();
    }

    private static void put(Object target, Class<?> type, String name, Object value) throws Exception {
        var field = type.getDeclaredField(name);
        UnsafeUtil.getUnsafe().putObject(target, UnsafeUtil.getUnsafe().objectFieldOffset(field), value);
    }

    static VertexConsumer sink(java.util.function.Consumer<Object[]> consumer) {
        return (VertexConsumer) Proxy.newProxyInstance(VertexConsumer.class.getClassLoader(),
                new Class<?>[]{VertexConsumer.class}, (proxy, method, args) -> {
                    if (args != null && args.length == 14) consumer.accept(args);
                    return method.getReturnType() == VertexConsumer.class ? proxy : null;
                });
    }

    @Test
    void outputMatchesBothActualTaczCubeImplementationsBitForBit() throws Exception {
        var polygons = geometry();
        var renderer = new TaczCubeRenderer();
        var random = new Random(987);
        for (var type : List.of(BedrockCubeBox.class, BedrockCubePerFace.class)) {
            var cube = cube(type, polygons);
            for (int i = 0; i < 100; i++) {
                var pose = new PoseStack();
                pose.translate(random.nextFloat(), random.nextFloat(), random.nextFloat());
                pose.mulPose(new org.joml.Quaternionf().rotationXYZ(
                        random.nextFloat(), random.nextFloat(), random.nextFloat()));
                pose.scale(i % 2 == 0 ? -.3f : .9f, 1.3f, .7f);
                var reference = new ArrayList<List<Object>>();
                var actual = new ArrayList<List<Object>>();
                cube.compile(pose.last(), sink(a -> reference.add(List.of(a))),
                        0xf000f0, 123, .3f, .7f, .9f, .4f);
                assertTrue(renderer.render(polygons, pose.last(), sink(a -> actual.add(List.of(a))),
                        0xf000f0, 123, .3f, .7f, .9f, .4f));
                assertEquals(24, actual.size());
                assertEquals(reference, actual);
            }
        }
    }

    @Test
    void reentrancyFallsBackAndConsumerFailureReleasesScratch() throws Exception {
        var polygons = geometry();
        var renderer = new TaczCubeRenderer();
        var pose = new PoseStack().last();
        var noop = sink(a -> {});
        assertTrue(renderer.render(polygons, pose, sink(a -> assertFalse(
                renderer.render(polygons, pose, noop, 1, 2, 1, 1, 1, 1))), 1, 2, 1, 1, 1, 1));
        assertThrows(IllegalStateException.class, () -> renderer.render(polygons, pose,
                sink(a -> { throw new IllegalStateException("consumer"); }), 1, 2, 1, 1, 1, 1));
        assertTrue(renderer.render(polygons, pose, noop, 1, 2, 1, 1, 1, 1));
    }
}
