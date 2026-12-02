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
 * 匍匐受击箱两种方案的对比图：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.ProneOptionFigure}。
 *
 * <p>行＝侧滚状态（平躺 / 半侧躺 / 全侧躺），列＝方案：
 * <ul>
 *   <li>A 单副包络：一副形状覆盖 {@code prone_roll} 0→1（当前实现）；</li>
 *   <li>B 按侧滚分段：每段一副形状，按 {@code prone_roll} 选。</li>
 * </ul>
 * 每格都是"俯视投影"：灰＝形状比模型多判、蓝/橙＝二者一致、洋红＝模型有而形状无（漏判）。
 */
public final class ProneOptionFigure {

    private static final int CELL_W = 330;
    private static final int CELL_H = 430;
    private static final int PAD = 20;
    private static final Font SMALL = new Font("SansSerif", Font.PLAIN, 11);

    private ProneOptionFigure() {
    }

    public static void main(String[] args) {
        RigTemplate animated = HumanoidRigBake.bake("2_steve", loadBones());
        JsonObject animations = loadAnimations();

        RigTemplate optionA = BaseShapes.bakeProneBand(animated, animations, 0.0, 1.0);
        RigTemplate[] bands = {
                BaseShapes.bakeProneBand(animated, animations, 0.0, 0.333),
                BaseShapes.bakeProneBand(animated, animations, 0.333, 0.666),
                BaseShapes.bakeProneBand(animated, animations, 0.666, 1.0)};

        double rest = volume(animated);
        System.out.printf("静止体积 %.4f m³%n", rest);
        report("A 单副包络(0→1)", optionA, rest);
        for (int i = 0; i < bands.length; i++) {
            report(String.format("B%d 分段[%.2f,%.2f]", i + 1,
                    i / 3.0, (i + 1) / 3.0), bands[i], rest);
        }

        double[] rolls = {0.0, 0.5, 1.0};
        String[] rowNames = {"平躺 prone_roll=0", "半侧躺 =0.5", "全侧躺 =1"};

        BufferedImage image = new BufferedImage(CELL_W * 2, CELL_H * rolls.length + 46,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x10, 0x12, 0x16));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setFont(SMALL);
        g.setColor(new Color(0xd0, 0xd6, 0xe0));
        g.drawString("A 单副包络：一副形状覆盖 prone_roll 0→1", 16, 20);
        g.drawString("B 按侧滚分段：三段各一副，按 prone_roll 选", CELL_W + 16, 20);

        for (int row = 0; row < rolls.length; row++) {
            double roll = rolls[row];
            HitRig model = BaseShapes.sampleRig(animated, animations, BaseShapes.Kind.PRONE, 0.35, roll);
            HitRig shapeA = new HitRigBuilder(optionA).rebuild();
            int band = Math.min(2, (int) Math.floor(roll * 3));
            HitRig shapeB = new HitRigBuilder(bands[band]).rebuild();
            drawCell(g, 0, row + 1, rowNames[row] + " · A", model, shapeA);
            drawCell(g, 1, row + 1, rowNames[row] + " · B" + (band + 1), model, shapeB);
        }
        g.dispose();

        File out = new File("build/figures/prone-options.png");
        out.getParentFile().mkdirs();
        try {
            javax.imageio.ImageIO.write(image, "png", out);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        System.out.println("wrote " + out.getAbsolutePath());
    }

    private static void report(String label, RigTemplate template, double rest) {
        if (template == null) {
            System.out.printf("  %-22s 烘焙失败%n", label);
            return;
        }
        HitRig rig = new HitRigBuilder(template).rebuild();
        System.out.printf("  %-22s 盒=%2d 体积 %.4f m³（×%.2f） 宽=%.3f 高=%.3f 长=%.3f%n",
                label, rig.boxCount(), volume(template), volume(template) / rest,
                rig.maxX() - rig.minX(), rig.maxY() - rig.minY(), rig.maxZ() - rig.minZ());
    }

    private static double volume(RigTemplate template) {
        HitRig rig = new HitRigBuilder(template).rebuild();
        double sum = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            sum += 8 * rig.boxHalfX(i) * rig.boxHalfY(i) * rig.boxHalfZ(i);
        }
        return sum;
    }

    private static void drawCell(Graphics2D g, int col, int row, String title,
                                 HitRig model, HitRig shape) {
        int ox = col * CELL_W;
        int oy = 46 + (row - 1) * CELL_H;
        g.setColor(new Color(0x18, 0x1c, 0x22));
        g.fillRect(ox + 5, oy + 5, CELL_W - 10, CELL_H - 10);
        g.setColor(new Color(0xc8, 0xd2, 0xe0));
        g.drawString(title, ox + 14, oy + 22);

        // 俯视投影：u = x，v = z
        double uMin = -1.1, uMax = 1.1;
        double vMin = Math.min(model.minZ(), shape.minZ()) - 0.15;
        double vMax = Math.max(model.maxZ(), shape.maxZ()) + 0.15;
        int availW = CELL_W - 2 * PAD;
        int availH = CELL_H - 2 * PAD - 46;
        double scale = Math.min(availW / (uMax - uMin), availH / (vMax - vMin));
        int gridW = (int) Math.round((uMax - uMin) * scale);
        int gridH = (int) Math.round((vMax - vMin) * scale);
        int gx0 = ox + (CELL_W - gridW) / 2;
        int gy0 = oy + PAD + 20 + (availH - gridH) / 2;

        int extra = 0;
        for (int py = 0; py < gridH; py++) {
            double v = vMin + (py + 0.5) / scale;
            for (int px = 0; px < gridW; px++) {
                double u = uMin + (px + 0.5) / scale;
                boolean inShape = shape.raycast(u, -8, v, 0, 1, 0, 16);
                HitPart part = inShape ? shape.hitPart() : null;
                boolean inModel = model.raycast(u, -8, v, 0, 1, 0, 16);
                if (!inShape && !inModel) {
                    continue;
                }
                if (!inShape) {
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

        // 原版碰撞箱（趴姿 0.6×0.6×0.6）
        Stroke previous = g.getStroke();
        g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                new float[]{5f, 3f}, 0f));
        g.setColor(new Color(0xff, 0x4d, 0x4d));
        int bx0 = (int) Math.round(gx0 + (-0.3 - uMin) * scale);
        int bx1 = (int) Math.round(gx0 + (0.3 - uMin) * scale);
        int by0 = (int) Math.round(gy0 + (-0.3 - vMin) * scale);
        int by1 = (int) Math.round(gy0 + (0.3 - vMin) * scale);
        g.drawRect(bx0, by0, bx1 - bx0, by1 - by0);
        g.setStroke(previous);

        g.setColor(new Color(0x8a, 0x94, 0xa6));
        double gridArea = gridW * (double) gridH;
        g.drawString(String.format("多判面积 %.1f%% · 轮廓 %.2f×%.2f 格",
                100.0 * extra / gridArea,
                shape.maxX() - shape.minX(), shape.maxY() - shape.minY()),
                ox + 14, oy + CELL_H - 14);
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
                ProneOptionFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
