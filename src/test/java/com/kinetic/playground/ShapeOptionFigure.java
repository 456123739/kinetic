package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.BaseShapes;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigTemplate;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Stroke;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 「当前整体包络」与「逐部位旋转」的贴合对比：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.ShapeOptionFigure}。
 *
 * <p>每行一副基形，列依次是：A 顶视 / A 侧视 / B 顶视 / B 侧视。
 * A＝现在的做法（把摆动周期压成一个轴对齐包络）；B＝逐部位旋转时该姿态真正占的位置
 * （即运行期按骨骼角度求出来的 11 个带朝向盒，也就是重构的目标准）。
 *
 * <p>三色语义：蓝/橙＝形状与模型一致；灰＝**多判**（打得到但人不在，正是要减少的）；
 * 洋红＝漏判（模型有而形状无，最危险）。
 */
public final class ShapeOptionFigure {

    private static final int CELL_W = 340;
    private static final int CELL_H = 400;
    private static final int PAD = 18;
    private static final Font SMALL = new Font("SansSerif", Font.PLAIN, 11);
    private static final Font TINY = new Font("SansSerif", Font.PLAIN, 10);

    private ShapeOptionFigure() {
    }

    public static void main(String[] args) {
        RigTemplate animated = HumanoidRigBake.bake("2_steve", loadBones());
        JsonObject animations = loadAnimations();
        BaseShapes.Kind[] kinds = BaseShapes.Kind.values();

        BufferedImage image = new BufferedImage(CELL_W * 4, CELL_H * kinds.length + 40,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x10, 0x12, 0x16));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setFont(SMALL);
        g.setColor(new Color(0xd0, 0xd6, 0xe0));
        String[] headers = {"A 顶视（当前：整体包络）", "A 侧视", "B 顶视（逐部位旋转）", "B 侧视"};
        for (int c = 0; c < 4; c++) {
            g.drawString(headers[c], c * CELL_W + 14, 20);
        }

        double rest = volume(new HitRigBuilder(animated).rebuild());
        for (int row = 0; row < kinds.length; row++) {
            BaseShapes.Kind kind = kinds[row];
            double roll = kind == BaseShapes.Kind.PRONE ? 1.0 : 0.0;
            HitRig envelope = new HitRigBuilder(BaseShapes.bake(animated, animations, kind)).rebuild();
            HitRig tight = BaseShapes.sampleRig(animated, animations, kind, 0.25, roll);

            double envVol = volume(envelope) / rest;
            double tightVol = volume(tight) / rest;
            System.out.printf("%-9s 包络 %.2f× / 逐部位 %.2f×%n", kind, envVol, tightVol);

            drawCell(g, 0, row, kind + " 顶视 · A 包络", envelope, tight, 2, envVol);
            drawCell(g, 1, row, kind + " 侧视 · A 包络", envelope, tight, 1, envVol);
            drawCell(g, 2, row, kind + " 顶视 · B 目标口径", tight, tight, 2, tightVol);
            drawCell(g, 3, row, kind + " 侧视 · B 目标口径", tight, tight, 1, tightVol);
        }
        g.dispose();

        File out = new File("build/figures/shape-options.png");
        out.getParentFile().mkdirs();
        try {
            javax.imageio.ImageIO.write(image, "png", out);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        System.out.println("wrote " + out.getAbsolutePath());
    }

    private static void drawCell(Graphics2D g, int col, int row, String title,
                                 HitRig shape, HitRig model, int axis, double volumeRatio) {
        int ox = col * CELL_W;
        int oy = 34 + row * CELL_H;
        g.setColor(new Color(0x18, 0x1c, 0x22));
        g.fillRect(ox + 5, oy + 5, CELL_W - 10, CELL_H - 10);
        g.setFont(SMALL);
        g.setColor(new Color(0xc8, 0xd2, 0xe0));
        g.drawString(title, ox + 14, oy + 20);

        double uMin, uMax, vMin, vMax;
        if (axis == 2) {
            uMin = Math.min(shape.minX(), model.minX()) - 0.1;
            uMax = Math.max(shape.maxX(), model.maxX()) + 0.1;
            vMin = Math.min(shape.minZ(), model.minZ()) - 0.1;
            vMax = Math.max(shape.maxZ(), model.maxZ()) + 0.1;
        } else {
            uMin = Math.min(shape.minZ(), model.minZ()) - 0.1;
            uMax = Math.max(shape.maxZ(), model.maxZ()) + 0.1;
            vMin = Math.min(shape.minY(), model.minY()) - 0.1;
            vMax = Math.max(shape.maxY(), model.maxY()) + 0.1;
        }
        int availW = CELL_W - 2 * PAD;
        int availH = CELL_H - 2 * PAD - 40;
        double scale = Math.min(availW / (uMax - uMin), availH / (vMax - vMin));
        int gridW = (int) Math.round((uMax - uMin) * scale);
        int gridH = (int) Math.round((vMax - vMin) * scale);
        int gx0 = ox + (CELL_W - gridW) / 2;
        int gy0 = oy + PAD + 14 + (availH - gridH) / 2;

        int extra = 0;
        int miss = 0;
        for (int py = 0; py < gridH; py++) {
            double v = vMin + (py + 0.5) / scale;
            for (int px = 0; px < gridW; px++) {
                double u = uMin + (px + 0.5) / scale;
                boolean inShape = axis == 2
                        ? shape.raycast(u, -8, v, 0, 1, 0, 16)
                        : shape.raycast(-8, v, u, 1, 0, 0, 16);
                HitPart part = inShape ? shape.hitPart() : null;
                boolean inModel = axis == 2
                        ? model.raycast(u, -8, v, 0, 1, 0, 16)
                        : model.raycast(-8, v, u, 1, 0, 0, 16);
                if (!inShape && !inModel) {
                    continue;
                }
                if (!inShape) {
                    miss++;
                    g.setColor(new Color(0xe0, 0x4a, 0xc0));
                } else if (!inModel) {
                    extra++;
                    g.setColor(new Color(0x78, 0x84, 0x96));
                } else {
                    g.setColor(part == HitPart.HEAD
                            ? new Color(0xf2, 0xb3, 0x3d) : new Color(0x4f, 0x9d, 0xff));
                }
                g.fillRect(gx0 + px, gy0 + py, 1, 1);
            }
        }

        Stroke previous = g.getStroke();
        g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                new float[]{5f, 3f}, 0f));
        g.setColor(new Color(0xff, 0x4d, 0x4d));
        double boxH = 1.8;
        double bx0 = gx0 + (int) Math.round(axis == 2 ? (-0.3 - uMin) * scale : (-0.3 - uMin) * scale);
        double bx1 = gx0 + (int) Math.round(axis == 2 ? (0.3 - uMin) * scale : (0.3 - uMin) * scale);
        double by0 = axis == 2
                ? gy0 + (int) Math.round((-0.3 - vMin) * scale)
                : gy0 + (int) Math.round((vMax - boxH) * scale);
        double by1 = axis == 2
                ? gy0 + (int) Math.round((0.3 - vMin) * scale)
                : gy0 + (int) Math.round((vMax - 0) * scale);
        g.drawRect((int) bx0, (int) by0, (int) (bx1 - bx0), (int) (by1 - by0));
        g.setStroke(previous);

        double area = gridW * (double) gridH;
        g.setFont(TINY);
        g.setColor(new Color(0x9a, 0xa4, 0xb4));
        // B 列画的是"模型自身的盒"，多判按定义必然是 0——那是目标形态，不是测量结果。
        // 真正的对比在 A 列的灰色面积：同样的姿态下，包络多出来多少。
        boolean target = col >= 2;
        g.drawString(target
                ? String.format("目标形态：盒即模型（多判 0%% 为定义）   体积 %.2f×", volumeRatio)
                : String.format("多判 %.1f%%   漏判 %.2f%%   体积 %.2f×",
                        100.0 * extra / area, 100.0 * miss / area, volumeRatio),
                ox + 14, oy + CELL_H - 12);
        g.setFont(SMALL);
    }

    private static double volume(HitRig rig) {
        double sum = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            sum += 8 * rig.boxHalfX(i) * rig.boxHalfY(i) * rig.boxHalfZ(i);
        }
        return sum;
    }

    private static List<Bone> loadBones() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        Geometry geometry = new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class);
        return new ArrayList<>(geometry.bones);
    }

    private static JsonObject loadAnimations() {
        return readJson("/assets/kinetic/builtin/misc/2_steve/animations/main.animation.json");
    }

    private static JsonObject readJson(String path) {
        try (Reader reader = new InputStreamReader(
                ShapeOptionFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
