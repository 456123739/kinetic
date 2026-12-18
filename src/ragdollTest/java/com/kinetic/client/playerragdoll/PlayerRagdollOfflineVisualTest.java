package com.kinetic.client.playerragdoll;

import com.kinetic.playground.diag.DepthRaster;
import com.kinetic.playground.diag.OrthoView;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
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

/**
 * 玩家自研布娃娃（15 刚体 Jolt）的离线 CPU 深度渲染：不启动 Minecraft。
 *
 * <p>读的是生产模拟读出来的真实刚体位姿（{@link PlayerRagdollInstance#bodyPositions()} 等），
 * 与线上同一套刚体尺寸。三条对照：无冲量 / 爆炸 / 靠墙。
 */
class PlayerRagdollOfflineVisualTest {
    @BeforeAll
    static void setUp() throws Exception {
        PlayerRagdollPhysicsTest.setUp();
    }

    private static final int END_TICK = 480;
    private static final Set<Integer> FRAMES = Set.of(0, 12, 24, 40, 60, 72, 84, 96, 108, 120, 240, 480);
    private static final int CELL_W = 400;
    private static final int CELL_H = 420;
    private static final int LABEL_H = 54;
    private static final double SCALE = 142.0;
    /** 当前格子用的缩放（爆炸图用更小的，避免把 5m 高的弹道裁掉）。 */
    private static double scale = SCALE;
    private static String legend = "";

    /** 按解剖分组着色：躯干、头、上肢、下肢。 */
    private static final Color[] BODY_COLOURS = new Color[PlayerRagdollRig.BODY_COUNT];

    static {
        Color torso = new Color(65, 139, 190);
        Color head = new Color(224, 174, 107);
        Color arm = new Color(91, 117, 183);
        Color leg = new Color(86, 158, 112);
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            if (i == 0 || i == 1) {
                BODY_COLOURS[i] = torso;
            } else if (i == 2) {
                BODY_COLOURS[i] = head;
            } else if (i < 9) {
                BODY_COLOURS[i] = arm;
            } else {
                BODY_COLOURS[i] = leg;
            }
        }
    }

    private static final int[][] BOX_FACES = {
            {0, 4, 6, 2}, {1, 3, 7, 5}, {0, 1, 5, 4},
            {2, 6, 7, 3}, {0, 2, 3, 1}, {4, 5, 7, 6}
    };

    @Test
    void controlSettlesWithoutLifting() throws Exception {
        var instance = PlayerRagdollPhysicsTest.grounded(PlayerRagdollPhysicsTest.deathPose());
        List<Frame> frames = new ArrayList<>();
        float restingY = Float.NaN;
        for (int tick = 0; tick <= END_TICK; tick++) {
            if (tick > 0) {
                instance.advance(1f / 60f);
            }
            if (FRAMES.contains(tick)) {
                frames.add(capture(tick, instance, null));
            }
            if (tick >= 120) {
                float pelvisY = instance.bodyPositions()[1];
                if (Float.isNaN(restingY)) {
                    restingY = pelvisY;
                }
                assertTrue(pelvisY <= restingY + 0.05f, "re-lift after landing at tick " + tick);
            }
        }
        writeSheets(frames, "NO IMPULSE", "player-ragdoll-control", 32);
        instance.close();
    }

    @Test
    void blastFlipsAndFoldsThenLands() throws Exception {
        var instance = PlayerRagdollPhysicsTest.grounded(PlayerRagdollPhysicsTest.deathPose());
        for (int i = 0; i < 480; i++) {
            instance.advance(1f / 60f);
        }
        List<Frame> frames = new ArrayList<>();
        frames.add(capture(480, instance, null));

        float restY = instance.bodyPositions()[1];
        float[] b = instance.bodyPositions();
        instance.applyBlast(b[0], b[1] - 0.2f, b[2], 10f);

        float peak = restY;
        for (int tick = 481; tick <= END_TICK + 300; tick++) {
            instance.advance(1f / 60f);
            peak = Math.max(peak, instance.bodyPositions()[1]);
            if (tick == 481 || tick == 500 || tick == 520 || tick == 535
                    || tick == 550 || tick == 565 || tick == 580 || tick == 592
                    || tick == 600 || tick == 604 || tick == 607 || tick == 610
                    || tick == 620 || tick == 630 || tick == 645 || tick == 660
                    || tick == 690 || tick == 720 || tick == 780) {
                frames.add(capture(tick, instance, null));
            }
        }
        assertTrue(peak > restY + 0.4f, "blast must visibly launch: " + restY + " -> " + peak);
        writeSheets(frames, "BLAST radial 10 m/s", "player-ragdoll-blast", 32, 60.0);
        instance.close();
    }

    @Test
    void explosionThrowsTheSettledCorpse() throws Exception {
        var instance = PlayerRagdollPhysicsTest.grounded(PlayerRagdollPhysicsTest.deathPose());
        for (int i = 0; i < 480; i++) {
            instance.advance(1f / 60f);
        }
        List<Frame> frames = new ArrayList<>();
        frames.add(capture(480, instance, null));

        float before = PlayerRagdollPhysicsTest.comY(instance);
        float[] p = instance.bodyPositions();
        instance.applyExplosion(p[0] + 0.4f, p[1] + 0.2f, p[2] + 0.6f, 4f);

        float peak = before;
        for (int tick = 481; tick <= 780; tick++) {
            instance.advance(1f / 60f);
            peak = Math.max(peak, PlayerRagdollPhysicsTest.comY(instance));
            if (tick == 481 || tick == 488 || tick == 496 || tick == 505
                    || tick == 520 || tick == 535 || tick == 550 || tick == 570
                    || tick == 590 || tick == 610 || tick == 640 || tick == 700 || tick == 780) {
                frames.add(capture(tick, instance, null));
            }
        }
        assertTrue(peak > before + 0.5f, "explosion must lift the corpse: " + before + " -> " + peak);
        assertTrue(instance.asleep(), "the exploded corpse must settle again");
        writeSheets(frames, "EXPLOSION power 4 (8s)", "player-ragdoll-explosion", 32, 60.0);
        instance.close();
    }

    @Test
    void wallStopsTheBody() throws Exception {
        var instance = PlayerRagdollPhysicsTest.instance(PlayerRagdollPhysicsTest.deathPose());
        instance.simulation().addStaticBox(0f, -0.5f, 0f, 30f, 0.5f, 30f);
        float wallNearZ = -1.3f;
        instance.simulation().addStaticBox(0f, 2f, wallNearZ - 0.5f, 8f, 3f, 0.5f);
        List<Frame> frames = new ArrayList<>();
        for (int tick = 0; tick <= END_TICK; tick++) {
            if (tick > 0) {
                instance.advance(1f / 60f);
            }
            if (FRAMES.contains(tick)) {
                frames.add(capture(tick, instance, wallNearZ));
            }
        }
        writeSheets(frames, "WALL z=-1.30", "player-ragdoll-wall", 32);
        instance.close();
    }

    // ------------------------------------------------------------------ rendering

    private record Frame(int tick, float[] positions, float[] rotations, float centreX, float centreZ,
                         float pelvisY, float pelvisUpY, float lowestY, float comY,
                         Float wallNearZ, Float wallGap) {
    }

    private static Frame capture(int tick, PlayerRagdollInstance instance, Float wallNearZ) {
        float[] p = instance.bodyPositions().clone();
        float[] r = instance.bodyRotations().clone();
        float lowest = Float.POSITIVE_INFINITY;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            lowest = Math.min(lowest, PlayerRagdollPhysicsTest.lowestCorner(instance, i));
        }
        var q = new org.joml.Quaternionf(r[0], r[1], r[2], r[3]);
        var up = new org.joml.Vector3f(0, 1, 0).rotate(q);
        double comY = 0;
        double totalMass = 0;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            comY += PlayerRagdollRig.BODIES[i].mass() * p[i * 3 + 1];
            totalMass += PlayerRagdollRig.BODIES[i].mass();
        }
        Float wallGap = null;
        if (wallNearZ != null) {
            float edge = Float.POSITIVE_INFINITY;
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                var bq = new org.joml.Quaternionf(r[i * 4], r[i * 4 + 1], r[i * 4 + 2], r[i * 4 + 3]);
                float hx = PlayerRagdollRig.halfX(i);
                float hy = PlayerRagdollRig.halfY(i);
                float hz = PlayerRagdollRig.halfZ(i);
                for (int corner = 0; corner < 8; corner++) {
                    var v = new org.joml.Vector3f((corner & 1) == 0 ? -hx : hx,
                            (corner & 2) == 0 ? -hy : hy, (corner & 4) == 0 ? -hz : hz).rotate(bq);
                    float z = p[i * 3 + 2] + v.z;
                    edge = Math.min(edge, wallNearZ >= 0 ? wallNearZ - z : z - wallNearZ);
                }
            }
            wallGap = edge;
        }
        return new Frame(tick, p, r, p[0], p[2], p[1], up.y, lowest, (float) (comY / totalMass), wallNearZ, wallGap);
    }

    private static void writeSheets(List<Frame> frames, String title, String stem, double frontYaw)
            throws Exception {
        writeSheets(frames, title, stem, frontYaw, SCALE);
    }

    private static void writeSheets(List<Frame> frames, String title, String stem, double frontYaw,
                                    double cellScale) throws Exception {
        Path directory = Path.of("build", "figures");
        Files.createDirectories(directory);
        double previous = scale;
        scale = cellScale;
        // 图例解释纵轴读数，避免把 up 误读成高度。
        legend = "pel=骨盆高 up=骨盆上轴·Y(1=直立) min=最低角点 com=质心  t=N/60s wall=OBB至墙面间隙(负=压入)";
        try {
            ImageIO.write(sheet(frames, new OrthoView(90, 14), title + " | SIDE"),
                    "png", directory.resolve(stem + "-side.png").toFile());
            ImageIO.write(sheet(frames, new OrthoView(frontYaw, 24), title + " | FRONT 3/4"),
                    "png", directory.resolve(stem + "-front.png").toFile());
        } finally {
            scale = previous;
            legend = "";
        }
    }

    private static BufferedImage sheet(List<Frame> frames, OrthoView view, String title) {
        int rows = (frames.size() + 3) / 4;
        int header = 58;
        BufferedImage sheet = new BufferedImage(CELL_W * 4, (CELL_H + LABEL_H) * rows + header,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = sheet.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setColor(new Color(19, 24, 31));
        graphics.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
        graphics.setColor(new Color(228, 234, 240));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 17));
        graphics.drawString(title + "  |  ground y=0  |  15 bodies / 14 joints", 16, 26);
        graphics.setColor(new Color(150, 164, 178));
        graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        graphics.drawString(legend, 16, 45);
        for (int i = 0; i < frames.size(); i++) {
            int x = (i % 4) * CELL_W;
            int y = header + (i / 4) * (CELL_H + LABEL_H);
            graphics.drawImage(cell(frames.get(i), view), x, y, null);
            graphics.setColor(new Color(228, 234, 240));
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            graphics.drawString("t=" + String.format("%.2f", frames.get(i).tick() / 60.0) + "s",
                    x + 12, y + CELL_H + 18);
            graphics.setColor(new Color(157, 171, 185));
            graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
            String metric = String.format("pel=%.3f up=%+.3f min=%+.3f com=%.3f",
                    frames.get(i).pelvisY(), frames.get(i).pelvisUpY(), frames.get(i).lowestY(),
                    frames.get(i).comY());
            if (frames.get(i).wallGap() != null) {
                metric += String.format(" wall=%+.3f", frames.get(i).wallGap());
            }
            graphics.drawString(metric, x + 12, y + CELL_H + 39);
            graphics.setColor(new Color(54, 64, 75));
            graphics.drawRect(x, y, CELL_W - 1, CELL_H + LABEL_H - 1);
        }
        graphics.dispose();
        return sheet;
    }

    private static BufferedImage cell(Frame frame, OrthoView view) {
        DepthRaster raster = new DepthRaster(CELL_W, CELL_H);
        Camera camera = new Camera(view, frame.centreX(), frame.centreZ());
        int groundX = (int) Math.round(camera.x());
        int groundZ = (int) Math.round(camera.z());
        quad(raster, camera, new float[][]{
                {groundX - 3f, 0f, groundZ - 3f}, {groundX + 3f, 0f, groundZ - 3f},
                {groundX + 3f, 0f, groundZ + 3f}, {groundX - 3f, 0f, groundZ + 3f}},
                new Color(58, 67, 75));
        for (int line = -3; line <= 3; line++) {
            worldLine(raster, camera, new float[]{groundX + line, 0.002f, groundZ - 3f},
                    new float[]{groundX + line, 0.002f, groundZ + 3f}, new Color(83, 94, 103));
            worldLine(raster, camera, new float[]{groundX - 3f, 0.002f, groundZ + line},
                    new float[]{groundX + 3f, 0.002f, groundZ + line}, new Color(83, 94, 103));
        }
        if (frame.wallNearZ() != null) {
            float away = frame.wallNearZ() >= 0 ? 0.5f : -0.5f;
            drawBox(raster, camera, new float[]{0f, 2f, frame.wallNearZ() + away},
                    new float[]{8f, 3f, 0.5f}, new Color(104, 117, 129));
        }
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            drawBox(raster, camera,
                    new float[]{frame.positions()[i * 3], frame.positions()[i * 3 + 1], frame.positions()[i * 3 + 2]},
                    new float[]{PlayerRagdollRig.halfX(i), PlayerRagdollRig.halfY(i), PlayerRagdollRig.halfZ(i)},
                    frame.rotations(), i, BODY_COLOURS[i]);
        }
        BufferedImage image = new BufferedImage(CELL_W, CELL_H, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(25, 31, 39));
        graphics.fillRect(0, 0, CELL_W, CELL_H);
        graphics.drawImage(raster.toImage(), 0, 0, null);
        graphics.setColor(new Color(181, 195, 207));
        graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        graphics.drawString("pelvis / chest / head / arms / legs", 12, 18);
        graphics.dispose();
        return image;
    }

    private static void drawBox(DepthRaster raster, Camera camera, float[] centre, float[] half,
                                Color colour) {
        drawBox(raster, camera, centre, half, new float[]{0, 0, 0, 1}, 0, colour);
    }

    private static void drawBox(DepthRaster raster, Camera camera, float[] centre, float[] half,
                                float[] rotations, int body, Color colour) {
        var q = new org.joml.Quaternionf(rotations[body * 4], rotations[body * 4 + 1],
                rotations[body * 4 + 2], rotations[body * 4 + 3]);
        float[][] vertices = new float[8][3];
        for (int i = 0; i < 8; i++) {
            var v = new org.joml.Vector3f((i & 1) == 0 ? -half[0] : half[0],
                    (i & 2) == 0 ? -half[1] : half[1], (i & 4) == 0 ? -half[2] : half[2]).rotate(q);
            vertices[i][0] = centre[0] + v.x;
            vertices[i][1] = centre[1] + v.y;
            vertices[i][2] = centre[2] + v.z;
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
            quad(raster, camera, new float[][]{vertices[indices[0]], vertices[indices[1]],
                    vertices[indices[2]], vertices[indices[3]]}, shaded);
            for (int edge = 0; edge < 4; edge++) {
                worldLine(raster, camera, vertices[indices[edge]], vertices[indices[(edge + 1) & 3]],
                        new Color(24, 32, 42));
            }
        }
    }

    private static void quad(DepthRaster raster, Camera camera, float[][] vertices, Color colour) {
        double[][] screen = new double[4][2];
        double[] depth = new double[4];
        for (int i = 0; i < 4; i++) {
            double x = vertices[i][0] - camera.x();
            double z = vertices[i][2] - camera.z();
            double[] projected = camera.view().project(x, vertices[i][1], z);
            screen[i][0] = CELL_W * 0.5 + projected[0] * scale;
            screen[i][1] = CELL_H * 0.76 - projected[1] * scale;
            depth[i] = camera.view().depth(x, vertices[i][1], z);
        }
        raster.quad(screen, depth, colour);
    }

    private static void worldLine(DepthRaster raster, Camera camera,
                                  float[] from, float[] to, Color colour) {
        double[] a = camera.view().project(from[0] - camera.x(), from[1], from[2] - camera.z());
        double[] b = camera.view().project(to[0] - camera.x(), to[1], to[2] - camera.z());
        raster.line(CELL_W * 0.5 + a[0] * scale, CELL_H * 0.76 - a[1] * scale,
                camera.view().depth(from[0] - camera.x(), from[1], from[2] - camera.z()),
                CELL_W * 0.5 + b[0] * scale, CELL_H * 0.76 - b[1] * scale,
                camera.view().depth(to[0] - camera.x(), to[1], to[2] - camera.z()), colour, 0.005);
    }

    private record Camera(OrthoView view, double x, double z) {
    }
}
