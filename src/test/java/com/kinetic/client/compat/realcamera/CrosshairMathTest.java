package com.kinetic.client.compat.realcamera;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrosshairMathTest {
    private static final Vector3f FORWARD = new Vector3f(0f, 0f, -1f);
    private static final Vector3f UP = new Vector3f(0f, 1f, 0f);
    private static final Vector3f LEFT = new Vector3f(-1f, 0f, 0f);
    @Test
    void aimBelowTheCameraMovesTheCrosshairDown() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(70),
                16f / 9f, 0.05f, 256f);
        // 相机在眼睛上方 0.08，看向 -Z；弹道目标点在眼睛前方，因此投到屏幕中心下方。
        var offset = CrosshairMath.offset(
                new Vector3f(0f, 1.70f, -0.25f), FORWARD, UP, LEFT,
                new Vector3f(0f, 1.62f, -10f), projection, 1920f, 1080f);

        assertTrue(offset[0] == 0f, "no horizontal offset for a centred aim");
        assertTrue(offset[1] > 0f, "GUI +Y is down, the bullet line is below the camera");
    }

    @Test
    void aimToTheRightMovesTheCrosshairRight() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(70),
                16f / 9f, 0.05f, 256f);
        var offset = CrosshairMath.offset(new Vector3f(), FORWARD, UP, LEFT,
                new Vector3f(2f, 0f, -10f), projection, 1920f, 1080f);
        assertTrue(offset[0] > 0f, "GUI +X is right");
        assertTrue(Math.abs(offset[1]) < 1.0e-3f);
    }

    @Test
    void targetBehindTheCameraIsIgnored() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(70),
                16f / 9f, 0.05f, 256f);
        var offset = CrosshairMath.offset(new Vector3f(), FORWARD, UP, LEFT,
                new Vector3f(0f, 0f, 10f), projection, 1920f, 1080f);
        assertEquals(0f, offset[0]);
        assertEquals(0f, offset[1]);
    }

    @Test
    void invalidInputsNeverProduceNaN() {
        var offset = CrosshairMath.offset(null, null, null, null, null, null, 0f, 0f);
        assertEquals(0f, offset[0]);
        assertEquals(0f, offset[1]);

        var projection = new Matrix4f().perspective((float) Math.toRadians(70),
                16f / 9f, 0.05f, 256f);
        var edge = CrosshairMath.offset(new Vector3f(), FORWARD, UP, LEFT,
                new Vector3f(0f, 0f, -0.0001f), projection, 1920f, 1080f);
        assertTrue(Float.isFinite(edge[0]) && Float.isFinite(edge[1]));
        assertEquals(0f, edge[0]);
        assertEquals(0f, edge[1]);
    }
}
