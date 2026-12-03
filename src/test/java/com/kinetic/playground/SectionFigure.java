package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.BaseShapes;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.PerBoneBoxes;
import com.kinetic.hitbox.RigTemplate;
import com.kinetic.playground.diag.Compare;
import com.kinetic.playground.diag.DiagCanvas;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 剖切版：把身体按高度横切，逐层看"命中盒覆盖 vs 模型实际占据"。
 *
 * <p>为什么这张图最不容易出错：线框会透视、实体有遮挡，而剖切是**逐像素的集合比较**，
 * 每个像素的状态只有四种（都在、只有盒、只有模型、都不在），没有遮挡也没有歧义。
 * 用来看"打得到但人不在"（灰）与"人在这但打不到"（洋红）最直接。
 */
public final class SectionFigure {

    private static final Font TITLE = new Font("SansSerif", Font.PLAIN, 11);
    private static final Font SMALL = new Font("SansSerif", Font.PLAIN, 9);
    private static final Color BG = new Color(0x0e, 0x10, 0x14);
    private static final Color CELL_BG = new Color(0x16, 0x1a, 0x20);
    private static final Color TEXT = new Color(0xb8, 0xc4, 0xd4);
    private static final Color BOTH = new Color(0x4f, 0x9d, 0xff);
    private static final Color EXTRA = new Color(0x78, 0x84, 0x96);
    private static final Color MISS = new Color(0xe0, 0x4a, 0xc0);
    private static final int CELL = 300;
    private static final int GRID = 200;

    private SectionFigure() {
    }

    public static void main(String[] args) {
        List<Bone> bones = DiagnosticFigure.loadBones();
        RigTemplate shapeTemplate = PerBoneBoxes.bakePerCube("2_steve", bones);
        RigTemplate meshTemplate = DiagnosticFigure.renderMesh(bones);
        JsonObject animations = DiagnosticFigure.loadAnimations();

        String[][] poses = {{"walk", "站立"}, {"sneak", "蹲伏"}, {"climbing", "匍匐"}};
        // 横切（固定 y，画 XZ）4 层 + 竖直剖切（固定 z，画 XY）2 层。
        // 竖直层补的是横切看不见的错位：盒比模型高出一截、或头盒在竖直方向上偏移。
        double[] fractions = {0.15, 0.40, 0.70, 0.90};
        double[] vertical = {0.30, 0.60};

        int cols = fractions.length + vertical.length;
        BufferedImage image = new BufferedImage(CELL * cols, CELL * poses.length + 26,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(BG);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setFont(SMALL);
        g.setColor(TEXT);
        g.drawString("剖切：蓝=都有 · 灰=只有盒（多判）· 洋红=只有模型（漏判）｜前 4 列横切（固定 y），后 2 列竖直剖切（固定 z）", 10, 16);

        for (int row = 0; row < poses.length; row++) {
            HitRig shape = BaseShapes.poseRig(shapeTemplate, animations, poses[row][0], 0.25);
            HitRig mesh = BaseShapes.poseRig(meshTemplate, animations, poses[row][0], 0.25);
            double low = mesh.minY();
            double high = mesh.maxY();
            for (int c = 0; c < fractions.length; c++) {
                double y = low + (high - low) * fractions[c];
                drawSlice(g, c, row, poses[row][1], shape, mesh, y, false);
            }
            double zLow = Math.min(shape.minZ(), mesh.minZ());
            double zHigh = Math.max(shape.maxZ(), mesh.maxZ());
            for (int v = 0; v < vertical.length; v++) {
                double z = zLow + (zHigh - zLow) * vertical[v];
                drawSlice(g, fractions.length + v, row, poses[row][1], shape, mesh, z, true);
            }
        }
        g.dispose();

        File out = new File("build/figures/hitbox-sections.png");
        out.getParentFile().mkdirs();
        try {
            javax.imageio.ImageIO.write(image, "png", out);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        System.out.println("wrote " + out.getAbsolutePath());
    }

    private static void drawSlice(Graphics2D g, int col, int row, String pose,
                                  HitRig shape, HitRig mesh, double plane, boolean vertical) {
        int ox = col * CELL;
        int oy = 26 + row * CELL;
        g.setColor(CELL_BG);
        g.fillRect(ox + 3, oy + 3, CELL - 6, CELL - 6);
        g.setFont(TITLE);
        g.setColor(TEXT);
        g.drawString(String.format("%s  %s=%.2f", pose, vertical ? "z" : "y", plane), ox + 8, oy + 15);

        double aMin = vertical ? Math.min(shape.minX(), mesh.minX()) - 0.05
                : Math.min(shape.minZ(), mesh.minZ()) - 0.05;
        double aMax = vertical ? Math.max(shape.maxX(), mesh.maxX()) + 0.05
                : Math.max(shape.maxZ(), mesh.maxZ()) + 0.05;
        double bMin = vertical ? Math.min(shape.minY(), mesh.minY()) - 0.05
                : Math.min(shape.minX(), mesh.minX()) - 0.05;
        double bMax = vertical ? Math.max(shape.maxY(), mesh.maxY()) + 0.05
                : Math.max(shape.maxX(), mesh.maxX()) + 0.05;
        double minX = aMin;
        double maxX = aMax;
        double minZ = bMin;
        double maxZ = bMax;
        double span = Math.max(maxX - minX, maxZ - minZ);
        int size = CELL - 46;
        double scale = size / span;
        int gx = ox + (CELL - (int) Math.round((maxX - minX) * scale)) / 2;
        int gy = oy + 26 + (size - (int) Math.round((maxZ - minZ) * scale)) / 2;

        int both = 0;
        int extra = 0;
        int miss = 0;
        for (int py = 0; py < size; py++) {
            double b = minZ + (py + 0.5) / scale;
            for (int px = 0; px < size; px++) {
                double a = minX + (px + 0.5) / scale;
                double x = vertical ? a : b;
                double y = vertical ? b : plane;
                double z = vertical ? plane : a;
                boolean inShape = shape.contains(x, y, z, Compare.EPS);
                boolean inMesh = mesh.contains(x, y, z, Compare.EPS);
                if (!inShape && !inMesh) {
                    continue;
                }
                if (inShape && inMesh) {
                    g.setColor(BOTH);
                    both++;
                } else if (inShape) {
                    g.setColor(EXTRA);
                    extra++;
                } else {
                    g.setColor(MISS);
                    miss++;
                }
                g.fillRect(gx + px, gy + py, 1, 1);
            }
        }
        g.setFont(SMALL);
        g.setColor(new Color(0x8a, 0x94, 0xa6));
        int covered = both + extra;
        g.drawString(String.format("多判 %.1f%% · 漏判 %d px",
                covered == 0 ? 0 : 100.0 * extra / covered, miss), ox + 8, oy + CELL - 8);
    }
}
