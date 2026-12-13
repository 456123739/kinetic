package com.kinetic.client.compat.tacz;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tacz.guns.client.model.bedrock.BedrockCubeBox;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** CPU-loop benchmark, not an FPS benchmark. Run separately on an idle JVM. */
class TaczRenderBenchmarkTest {
    @Test
    void compareActualTaczLoopWithReusableScratch() throws Exception {
        var geometry = TaczCubeRendererTest.geometry();
        var cube = TaczCubeRendererTest.cube(BedrockCubeBox.class, geometry);
        var renderer = new TaczCubeRenderer();
        var stack = new PoseStack();
        stack.translate(.1, .2, .3);
        stack.scale(-.7f, 1.3f, .9f);
        var pose = stack.last();
        var sink = new Sink();
        Runnable baseline = () -> cube.compile(pose, sink, 123, 456, .3f, .5f, .7f, 1f);
        Runnable patched = () -> renderer.render(geometry, pose, sink, 123, 456, .3f, .5f, .7f, 1f);
        for (int i = 0; i < 100_000; i++) { baseline.run(); patched.run(); }
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        bean.setThreadAllocatedMemoryEnabled(true);
        long[] oldTimes = new long[7], newTimes = new long[7];
        long[] oldBytes = new long[7], newBytes = new long[7];
        int count = 200_000;
        for (int round = 0; round < 7; round++) {
            if ((round & 1) == 0) {
                measure(baseline, sink, bean, count, oldTimes, oldBytes, round);
                measure(patched, sink, bean, count, newTimes, newBytes, round);
            } else {
                measure(patched, sink, bean, count, newTimes, newBytes, round);
                measure(baseline, sink, bean, count, oldTimes, oldBytes, round);
            }
        }
        Arrays.sort(oldTimes); Arrays.sort(newTimes); Arrays.sort(oldBytes); Arrays.sort(newBytes);
        System.out.printf("[tacz-cpu] 24 vertices/cube; %d cubes/sample; 7 samples%n", count);
        System.out.printf("[tacz-cpu] baseline median %.2f ns/cube, %.2f B/cube%n",
                oldTimes[3] / (double) count, oldBytes[3] / (double) count);
        System.out.printf("[tacz-cpu] patched median %.2f ns/cube, %.2f B/cube%n",
                newTimes[3] / (double) count, newBytes[3] / (double) count);
    }

    private static void measure(Runnable render, Sink sink, com.sun.management.ThreadMXBean bean,
                                int count, long[] times, long[] bytes, int index) {
        long thread = Thread.currentThread().getId();
        long beforeBytes = bean.getThreadAllocatedBytes(thread);
        long before = System.nanoTime();
        for (int i = 0; i < count; i++) render.run();
        times[index] = System.nanoTime() - before;
        bytes[index] = bean.getThreadAllocatedBytes(thread) - beforeBytes;
        assertEquals(true, Float.isFinite(sink.value));
    }

    static final class Sink implements VertexConsumer {
        volatile float value;
        @Override public void vertex(float x, float y, float z, float r, float g, float b, float a,
                                     float u, float v, int overlay, int light, float nx, float ny, float nz) {
            value = x + y + z + r + g + b + a + u + v + overlay + light + nx + ny + nz;
        }
        @Override public VertexConsumer vertex(double x, double y, double z) {return this;}
        @Override public VertexConsumer color(int r, int g, int b, int a) {return this;}
        @Override public VertexConsumer uv(float u, float v) {return this;}
        @Override public VertexConsumer overlayCoords(int u, int v) {return this;}
        @Override public VertexConsumer uv2(int u, int v) {return this;}
        @Override public VertexConsumer normal(float x, float y, float z) {return this;}
        @Override public void endVertex() {}
        @Override public void defaultColor(int r, int g, int b, int a) {}
        @Override public void unsetDefaultColor() {}
    }
}
