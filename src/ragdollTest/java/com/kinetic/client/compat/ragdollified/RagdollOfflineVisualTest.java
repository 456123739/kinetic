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
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real JBullet transforms rendered by a deterministic CPU depth rasterizer; no Minecraft client. */
class RagdollOfflineVisualTest {
    private static final int BLAST_TICK = 100;
    private static final int END_TICK = 240;
    private static final Set<Integer> CONTROL_FRAMES = Set.of(0, 10, 20, 35, 60, 120, 200, 240);
    private static final Set<Integer> BLAST_FRAMES = Set.of(100, 103, 106, 110, 115, 121, 140, 200);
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

    /**
     * Control: without an impulse, the death pose falls and then stays grounded. The earlier
     * combined sheet showed the post-blast airborne frame without a control, which made a
     * deliberate blast trajectory look like unexplained hovering.
     */
    @Test
    void ordinaryDeathLandsAndNeverLiftsAgain() throws Exception {
        var fixture = fullPoseFixture();
        List<Frame> frames = new ArrayList<>();
        float restY = Float.NaN;
        for (int tick = 0; tick <= END_TICK; tick++) {
            if (CONTROL_FRAMES.contains(tick)) {
                Frame frame = capture(tick, fixture);
                assertTrue(frame.sample().lowestY() > -0.06f,
                        "visible floor penetration at tick " + tick + ": " + frame.sample().lowestY());
                frames.add(frame);
            }
            if (tick >= 60) {
                var sample = fixture.sample();
                if (Float.isNaN(restY)) {
                    restY = sample.torsoY();
                }
                assertTrue(sample.torsoY() < 0.30f,
                        "unexplained lift without an impulse at tick " + tick + ": torsoY=" + sample.torsoY());
                assertTrue(sample.torsoY() <= restY + 0.04f,
                        "corpse re-launched after landing at tick " + tick
                                + ": " + restY + " -> " + sample.torsoY());
                assertTrue(sample.torsoUpY() < 0.35f,
                        "torso not lying down at tick " + tick + ": upY=" + sample.torsoUpY());
            }
            fixture.step();
        }
        assertTrue(frames.get(0).sample().torsoUpY() > 0.75f,
                "the first frame must retain the authored leaning death pose");
        assertTrue(frame(frames, 20).sample().torsoUpY() < 0.35f,
                "normal death must be grounded by one second");
        writeSheets(frames, -1, "NO IMPULSE", "ragdoll-control", 32);
    }

    /**
     * Blast: the only airborne phase comes after an explicitly injected velocity kick. Verify
     * a finite upward arc, a bounded flight time, a landing, and no second lift afterwards.
     */
    @Test
    void blastLaunchesThenLandsWithinABoundedFlight() throws Exception {
        var fixture = fullPoseFixture();
        List<Frame> frames = new ArrayList<>();
        float preBlastY = Float.NaN;
        float peakY = Float.NaN;
        int peakTick = -1;
        int landedTick = -1;
        float postLandMaxY = Float.NEGATIVE_INFINITY;

        for (int tick = 0; tick <= END_TICK; tick++) {
            if (BLAST_FRAMES.contains(tick)) {
                Frame frame = capture(tick, fixture);
                assertTrue(frame.sample().lowestY() > -0.06f,
                        "visible floor penetration at tick " + tick + ": " + frame.sample().lowestY());
                frames.add(frame);
            }
            if (tick == BLAST_TICK) {
                preBlastY = fixture.sample().torsoY();
                peakY = preBlastY;
                assertTrue(fixture.sample().torsoUpY() < 0.35f,
                        "body must be lying down before the test applies its impulse");
                Vector3f centre = fixture.torsoPosition();
                centre.y -= 0.2f;
                Vector3f dir = new Vector3f(0.4f, 0.8f, 0.4f);
                dir.normalize();
                dir.scale(6f);
                RagdollifiedPhysicsFixtureTest.applyBlastKick(fixture, dir, centre);
            }
            if (tick > BLAST_TICK) {
                var sample = fixture.sample();
                if (sample.torsoY() > peakY) {
                    peakY = sample.torsoY();
                    peakTick = tick;
                    landedTick = -1;
                }
                if (peakTick >= 0 && tick > peakTick && landedTick < 0
                        && sample.torsoY() < 0.25f && sample.torsoUpY() < 0.40f) {
                    landedTick = tick;
                }
                if (landedTick >= 0 && tick >= landedTick + 20) {
                    postLandMaxY = Math.max(postLandMaxY, sample.torsoY());
                    assertTrue(sample.torsoY() < 0.30f,
                            "unexplained hovering after landing at tick " + tick + ": " + sample.torsoY());
                }
            }
            fixture.step();
        }

        var finalSample = fixture.sample();
        assertTrue(peakY - preBlastY > 0.5f,
                "the injected blast must visibly launch the body: " + (peakY - preBlastY));
        assertTrue(landedTick > peakTick && landedTick - peakTick <= 30,
                "flight must end within 1.5 seconds of the apex: peak=" + peakTick + " landed=" + landedTick);
        assertTrue(finalSample.torsoUpY() < 0.35f && finalSample.torsoY() < 0.25f,
                "body must rest back on the ground: " + finalSample);
        assertTrue(postLandMaxY < 0.30f,
                "body must not hover after landing: " + postLandMaxY);
        Vector3f finalVelocity = new Vector3f();
        fixture.parts.get(RagdollPart.TORSO.index).getLinearVelocity(finalVelocity);
        assertTrue(finalVelocity.length() < 0.25f,
                "corpse must be at rest after the blast: " + finalVelocity);
        writeSheets(frames, BLAST_TICK, "BLAST +6 m/s up at 5.00s", "ragdoll-blast", 32);
    }

    /** A corpse dying beside a wall must stop on its near face, not tunnel or hover. */
    @Test
    void deathBesideWallLeansOnItWithoutPassingThrough() throws Exception {
        var fixture = fullPoseFixture(true, 1.20f);
        List<Frame> frames = new ArrayList<>();
        float maxZ = Float.NEGATIVE_INFINITY;
        float nearest = Float.POSITIVE_INFINITY;
        for (int tick = 0; tick <= END_TICK; tick++) {
            if (CONTROL_FRAMES.contains(tick)) {
                Frame frame = capture(tick, fixture);
                assertTrue(frame.sample().lowestY() > -0.06f,
                        "wall case floor penetration at tick " + tick + ": " + frame.sample().lowestY());
                frames.add(frame);
            }
            Vector3f min = new Vector3f();
            Vector3f max = new Vector3f();
            for (PhysicsBody part : fixture.parts) {
                part.getWorldAabb(min, max);
                maxZ = Math.max(maxZ, max.z);
                nearest = Math.min(nearest, Math.abs(max.z - fixture.wallNearZ()));
            }
            assertTrue(maxZ <= fixture.wallNearZ() + 0.06f,
                    "wall penetration at tick " + tick + ": maxZ=" + maxZ
                            + " nearZ=" + fixture.wallNearZ());
            fixture.step();
        }
        writeSheets(frames, -1, "WALL z=+1.20 | NO IMPULSE", "ragdoll-wall", 148);
        var finalSample = fixture.sample();
        Vector3f velocity = new Vector3f();
        fixture.parts.get(RagdollPart.TORSO.index).getLinearVelocity(velocity);
        assertTrue(maxZ >= fixture.wallNearZ() - 0.06f && nearest <= 0.06f,
                "wall contact must be visible: maxZ=" + maxZ + " nearest=" + nearest);
        assertTrue(finalSample.lowestY() > -0.06f,
                "wall-leaning body must stay above the floor: " + finalSample.lowestY());
        assertTrue(finalSample.torsoY() < 1.0f,
                "wall-leaning body must slump well below standing height: " + finalSample.torsoY());
        assertTrue(finalSample.torsoUpY() < 0.85f,
                "wall-settled body must remain visibly tilted, not upright: " + finalSample.torsoUpY());
        assertTrue(velocity.length() < 0.2f,
                "wall-leaning body must come to rest: " + velocity);
    }

    private static RagdollifiedPhysicsFixtureTest.Fixture fullPoseFixture() {
        return fullPoseFixture(false);
    }

    private static RagdollifiedPhysicsFixtureTest.Fixture fullPoseFixture(boolean withWall) {
        return fullPoseFixture(withWall, 0.70f);
    }

    private static RagdollifiedPhysicsFixtureTest.Fixture fullPoseFixture(boolean withWall, float wallNearZ) {
        RagdollifiedPhysicsFixtureTest.Fixture captured = new RagdollifiedPhysicsFixtureTest.Fixture(
                RagdollifiedPhysicsFixtureTest.pose(32f, -18f, 9f, 6f), new Vector3f());
        return new RagdollifiedPhysicsFixtureTest.Fixture(
                RagdollifiedPhysicsFixtureTest.fullPoseOf(captured), new Vector3f(), withWall, wallNearZ);
    }

    private static void writeSheets(List<Frame> frames, int blastTick, String title, String stem,
                                    double frontYaw) throws Exception {
        Path directory = Path.of("build", "figures");
        Files.createDirectories(directory);
        ImageIO.write(sheet(frames, new OrthoView(90, 14), title + " | SIDE", blastTick),
                "png", directory.resolve(stem + "-side.png").toFile());
        ImageIO.write(sheet(frames, new OrthoView(frontYaw, 24), title + " | FRONT 3/4", blastTick),
                "png", directory.resolve(stem + "-front.png").toFile());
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
        VisualPart wallPart = null;
        if (fixture.wall != null) {
            fixture.wall.getWorldTransform(transform);
            Vector3f half = new Vector3f();
            fixture.wall.getShape().getHalfExtents(half);
            wallPart = new VisualPart(new Vector3f(transform.origin),
                    transform.getRotation(new Quat4f()), half);
        }
        return new Frame(tick, fixture.torsoPosition(), fixture.sample(), List.copyOf(parts), wallPart);
    }

    private static Frame frame(List<Frame> frames, int tick) {
        return frames.stream().filter(frame -> frame.tick() == tick).findFirst().orElseThrow();
    }

    private static String phase(Frame frame, int blastTick) {
        if (blastTick < 0) {
            if (frame.tick() == 0) return "death pose";
            if (frame.tick() < 30) return "falling";
            if (frame.tick() < 60) return "landing";
            return "grounded / still";
        }
        if (frame.tick() < blastTick) return "lying still";
        if (frame.tick() == blastTick) return "pre-impulse";
        if (frame.sample().torsoY() > 0.30f) return "airborne (after impulse)";
        return "landed";
    }

    private static BufferedImage sheet(List<Frame> frames, OrthoView view, String title, int blastTick) {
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
            graphics.drawString("t=" + String.format("%.2f", frames.get(i).tick() / 20.0)
                    + "s  " + phase(frames.get(i), blastTick), x + 12, y + CELL_H + 18);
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
        worldLine(raster, camera, new Vector3f(0f, 0f, 0f),
                new Vector3f(0f, 0.45f, 0f), new Color(224, 92, 92));
        if (frame.wall() != null) {
            drawBox(raster, camera, frame.wall(), new Color(104, 117, 129));
        }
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
                         RagdollifiedPhysicsFixtureTest.Sample sample, List<VisualPart> parts,
                         VisualPart wall) {}
}
