package com.kinetic.client.compat.ragdollified;

import com.kinetic.playground.diag.DepthRaster;
import com.kinetic.playground.diag.OrthoView;
import com.raiiiden.ragdollified.RagdollPart;
import com.raiiiden.ragdollified.physics.PhysTransform;
import com.raiiiden.ragdollified.physics.PhysicsBody;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.vecmath.Quat4f;
import javax.vecmath.Vector3f;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real JBullet transforms rendered by a deterministic CPU depth rasterizer; no Minecraft client. */
class RagdollOfflineVisualTest {
    private static final Set<Integer> FRAMES = Set.of(0, 10, 20, 35, 60, 100, 106, 140);
    private static final int CELL_W = 400;
    private static final int CELL_H = 420;
    private static final int LABEL_H = 54;
    private static final double SCALE = 142.0;
    private static final Color[] PART_COLOURS = {
            new Color(65, 139, 190), new Color(224, 174, 107),
            new Color(86, 158, 112), new Color(69, 139, 96),
            new Color(91, 117, 183), new Color(74, 96, 160)
    };
    private static final int[][] BOX_FACES = {
            {0, 4, 6, 2}, {1, 3, 7, 5}, {0, 1, 5, 4},
            {2, 6, 7, 3}, {0, 2, 3, 1}, {4, 5, 7, 6}
    };

    @Test
    void deathFallAndBlastAreVisuallyGroundedFromTwoViews() throws Exception {
        RagdollifiedPhysicsFixtureTest.Fixture captured = new RagdollifiedPhysicsFixtureTest.Fixture(
                RagdollifiedPhysicsFixtureTest.pose(32f, -18f, 9f, 6f), new Vector3f());
        var fixture = new RagdollifiedPhysicsFixtureTest.Fixture(
                RagdollifiedPhysicsFixtureTest.fullPoseOf(captured), new Vector3f());
        List<Frame> frames = new ArrayList<>();
        for (int tick = 0; tick <= 140; tick++) {
            if (FRAMES.contains(tick)) {
                Frame frame = capture(tick, fixture);
                assertTrue(Float.isFinite(frame.sample().lowestY()));
                assertTrue(frame.sample().lowestY() > -0.08f,
                        "visible floor penetration at tick " + tick + ": " + frame.sample().lowestY());
                frames.add(frame);
            }
            if (tick == 100) {
                blast(fixture);
            }
            fixture.step();
        }
        assertTrue(frames.get(0).sample().torsoUpY() > 0.75f,
                "the first frame must retain the authored leaning death pose");
        assertTrue(frame(frames, 60).sample().torsoUpY() < 0.35f,
                "the body must be lying down before the blast");
        Vector3f blastDelta = new Vector3f(frame(frames, 140).centre());
        blastDelta.sub(frame(frames, 100).centre());
        assertTrue(blastDelta.length() > 1.0f, "blast motion must be plainly visible: " + blastDelta.length());

        Path directory = Path.of("build", "figures");
        Files.createDirectories(directory);
        ImageIO.write(sheet(frames, new OrthoView(90, 14), "SIDE | real JBullet transforms"),
                "png", directory.resolve("ragdoll-round2-side.png").toFile());
        ImageIO.write(sheet(frames, new OrthoView(32, 24), "FRONT 3/4 | real JBullet transforms"),
                "png", directory.resolve("ragdoll-round2-front.png").toFile());
    }

    private static void blast(RagdollifiedPhysicsFixtureTest.Fixture fixture) {
        for (PhysicsBody part : fixture.parts) {
            Vector3f velocity = new Vector3f();
            part.getLinearVelocity(velocity);
            velocity.add(new Vector3f(4f, 6f, 4f));
            part.setLinearVelocity(velocity);
            part.activate();
        }
    }

    private static Frame capture(int tick, RagdollifiedPhysicsFixtureTest.Fixture fixture) {
        List<VisualPart> parts = new ArrayList<>(6);
        PhysTransform transform = new PhysTransform();
        for (PhysicsBody body : fixture.parts) {
            body.getWorldTransform(transform);
            Vector3f half = new Vector3f();
            body.getShape().getHalfExtents(half);
            parts.add(new VisualPart(new Vector3f(transform.origin),
                    transform.getRotation(new Quat4f()), half));
        }
        return new Frame(tick, fixture.torsoPosition(), fixture.sample(), List.copyOf(parts));
    }

    private static Frame frame(List<Frame> frames, int tick) {
        return frames.stream().filter(frame -> frame.tick() == tick).findFirst().orElseThrow();
    }

    private static BufferedImage sheet(List<Frame> frames, OrthoView view, String title) {
        BufferedImage sheet = new BufferedImage(CELL_W * 4, (CELL_H + LABEL_H) * 2 + 42,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = sheet.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setColor(new Color(19, 24, 31));
        graphics.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
        graphics.setColor(new Color(228, 234, 240));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 17));
        graphics.drawString(title + "  |  ground y=0  |  metres", 16, 26);
        for (int i = 0; i < frames.size(); i++) {
            int x = (i % 4) * CELL_W;
            int y = 42 + (i / 4) * (CELL_H + LABEL_H);
            BufferedImage cell = cell(frames.get(i), view);
            graphics.drawImage(cell, x, y, null);
            graphics.setColor(new Color(228, 234, 240));
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            String phase = frames.get(i).tick() > 100 ? "after blast" :
                    frames.get(i).tick() == 100 ? "pre-blast" : "death fall";
            graphics.drawString("t=" + String.format("%.2f", frames.get(i).tick() / 20.0)
                    + "s  " + phase, x + 12, y + CELL_H + 18);
            graphics.setColor(new Color(157, 171, 185));
            graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            var sample = frames.get(i).sample();
            graphics.drawString(String.format("upY=%+.3f  torsoY=%.3f  minY=%+.4f",
                    sample.torsoUpY(), sample.torsoY(), sample.lowestY()),
                    x + 12, y + CELL_H + 39);
            graphics.setColor(new Color(54, 64, 75));
            graphics.drawRect(x, y, CELL_W - 1, CELL_H + LABEL_H - 1);
        }
        graphics.dispose();
        return sheet;
    }

    private static BufferedImage cell(Frame frame, OrthoView view) {
        DepthRaster raster = new DepthRaster(CELL_W, CELL_H);
        Camera camera = new Camera(view, frame.centre().x, frame.centre().z);
        // Real ground plane and metre grid. Depth testing makes floor occlusion visible.
        int groundX = (int) Math.round(camera.x());
        int groundZ = (int) Math.round(camera.z());
        quad(raster, camera, new Vector3f[]{
                new Vector3f(groundX - 3f, 0f, groundZ - 3f), new Vector3f(groundX + 3f, 0f, groundZ - 3f),
                new Vector3f(groundX + 3f, 0f, groundZ + 3f), new Vector3f(groundX - 3f, 0f, groundZ + 3f)},
                new Color(58, 67, 75));
        for (int line = -3; line <= 3; line++) {
            worldLine(raster, camera, new Vector3f(groundX + line, 0.002f, groundZ - 3f),
                    new Vector3f(groundX + line, 0.002f, groundZ + 3f), new Color(83, 94, 103));
            worldLine(raster, camera, new Vector3f(groundX - 3f, 0.002f, groundZ + line),
                    new Vector3f(groundX + 3f, 0.002f, groundZ + line), new Color(83, 94, 103));
        }
        // A fixed death-origin marker makes motion readable while the camera follows the torso.
        worldLine(raster, camera, new Vector3f(0f, 0f, 0f),
                new Vector3f(0f, 0.45f, 0f), new Color(224, 92, 92));
        for (int i = 0; i < frame.parts().size(); i++) {
            drawBox(raster, camera, frame.parts().get(i), PART_COLOURS[i]);
        }
        BufferedImage image = new BufferedImage(CELL_W, CELL_H, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(25, 31, 39));
        graphics.fillRect(0, 0, CELL_W, CELL_H);
        graphics.drawImage(raster.toImage(), 0, 0, null);
        graphics.setColor(new Color(181, 195, 207));
        graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        graphics.drawString("torso", 12, 18);
        graphics.setColor(PART_COLOURS[RagdollPart.TORSO.index]);
        graphics.fillRect(76, 10, 12, 8);
        graphics.setColor(PART_COLOURS[RagdollPart.HEAD.index]);
        graphics.fillRect(104, 10, 12, 8);
        graphics.setColor(new Color(181, 195, 207));
        graphics.drawString("head", 122, 18);
        graphics.dispose();
        return image;
    }

    private static void drawBox(DepthRaster raster, Camera camera, VisualPart part, Color colour) {
        PhysTransform transform = new PhysTransform();
        transform.set(part.centre(), part.rotation());
        Vector3f[] vertices = new Vector3f[8];
        for (int i = 0; i < 8; i++) {
            vertices[i] = new Vector3f(
                    (i & 1) == 0 ? -part.half().x : part.half().x,
                    (i & 2) == 0 ? -part.half().y : part.half().y,
                    (i & 4) == 0 ? -part.half().z : part.half().z);
            transform.transform(vertices[i]);
        }
        for (int face = 0; face < BOX_FACES.length; face++) {
            int[] indices = BOX_FACES[face];
            float light = switch (face) {
                case 3 -> 1.13f;
                case 0, 4 -> 0.77f;
                case 1, 5 -> 0.91f;
                default -> 0.62f;
            };
            Color shaded = new Color(Math.min(255, (int) (colour.getRed() * light)),
                    Math.min(255, (int) (colour.getGreen() * light)),
                    Math.min(255, (int) (colour.getBlue() * light)));
            quad(raster, camera, new Vector3f[]{vertices[indices[0]], vertices[indices[1]],
                    vertices[indices[2]], vertices[indices[3]]}, shaded);
            for (int edge = 0; edge < 4; edge++) {
                worldLine(raster, camera, vertices[indices[edge]], vertices[indices[(edge + 1) & 3]],
                        new Color(24, 32, 42));
            }
        }
    }

    private static void quad(DepthRaster raster, Camera camera, Vector3f[] vertices, Color colour) {
        double[][] screen = new double[4][2];
        double[] depth = new double[4];
        for (int i = 0; i < 4; i++) {
            double x = vertices[i].x - camera.x();
            double z = vertices[i].z - camera.z();
            double[] projected = camera.view().project(x, vertices[i].y, z);
            screen[i][0] = CELL_W * 0.5 + projected[0] * SCALE;
            screen[i][1] = CELL_H * 0.76 - projected[1] * SCALE;
            depth[i] = camera.view().depth(x, vertices[i].y, z);
        }
        raster.quad(screen, depth, colour);
    }

    private static void worldLine(DepthRaster raster, Camera camera,
                                  Vector3f from, Vector3f to, Color colour) {
        double[] a = camera.view().project(from.x - camera.x(), from.y, from.z - camera.z());
        double[] b = camera.view().project(to.x - camera.x(), to.y, to.z - camera.z());
        raster.line(CELL_W * 0.5 + a[0] * SCALE, CELL_H * 0.76 - a[1] * SCALE,
                camera.view().depth(from.x - camera.x(), from.y, from.z - camera.z()),
                CELL_W * 0.5 + b[0] * SCALE, CELL_H * 0.76 - b[1] * SCALE,
                camera.view().depth(to.x - camera.x(), to.y, to.z - camera.z()), colour, 0.005);
    }

    private record Camera(OrthoView view, double x, double z) {}

    private record VisualPart(Vector3f centre, Quat4f rotation, Vector3f half) {}
    private record Frame(int tick, Vector3f centre,
                         RagdollifiedPhysicsFixtureTest.Sample sample, List<VisualPart> parts) {}
}
