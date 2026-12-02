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
 * 四组基形的三视图叠加：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.BaseShapeFigure}。
 *
 * <p>每行一副基形，三列分别是正面、侧面、顶视；红色虚线是原版碰撞箱的对应投影。
 * 判读重点只有两条：**形状边缘有没有漏掉身体**（漏 = 打到却没伤害），
 * **有没有大片空气被判成命中**（多 = 打空也算中）。这两条都只能靠眼睛看。
 */
public final class BaseShapeFigure {

    private static final int CELL_W = 340;
    private static final int CELL_H = 380;
    private static final int PAD = 22;

    private BaseShapeFigure() {
    }

    public static void main(String[] args) throws Exception {
        RigTemplate animated = HumanoidRigBake.bake("2_steve", loadBones());
        JsonObject animations = loadAnimations();
        List<RigTemplate> shapes = BaseShapes.bakeAll(animated, animations);
        BaseShapes.Kind[] kinds = BaseShapes.Kind.values();

        BufferedImage image = new BufferedImage(CELL_W * 3, CELL_H * kinds.length,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x10, 0x12, 0x16));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());

        for (int row = 0; row < kinds.length; row++) {
            RigTemplate template = shapes.get(row);
            if (template == null) {
                continue;
            }
            HitRig rig = new HitRigBuilder(template).rebuild();
            // 模型侧：动画在代表相位下的真实盒，用来和形状叠在一起判读漏判/多判。
            HitRig model = BaseShapes.sampleRig(animated, animations, kinds[row], 0.25, 1.0);
            boolean horizontal = rig.maxY() - rig.minY() < 1.2;
            double height = horizontal ? 0.6 : 1.8;
            double zMin = Math.floor(rig.minZ() * 10) / 10 - 0.2;
            double zMax = Math.ceil(rig.maxZ() * 10) / 10 + 0.2;
            String name = kinds[row].name();
            drawCell(g, 0, row, name + " 正面", rig, model, 0, -1.0, 1.0, -0.2, 2.2, height);
            drawCell(g, 1, row, name + " 侧面", rig, model, 1, zMin, zMax, -0.2, 2.2, height);
            drawCell(g, 2, row, name + " 顶视", rig, model, 2, -1.2, 1.2, zMin, zMax, height);
        }
        g.dispose();

        // 数值自检：正面沿 X 扫过若干高度，打印命中区间。图上有洞到底是"空气"还是"漏盒"，
        // 只能靠这种扫描定，不能凭眼睛猜。
        for (int row = 0; row < kinds.length; row++) {
            RigTemplate template = shapes.get(row);
            if (template == null) {
                continue;
            }
            HitRig rig = new HitRigBuilder(template).rebuild();
            // 模型侧：动画在代表相位下的真实盒，用来和形状叠在一起判读漏判/多判。
            HitRig model = BaseShapes.sampleRig(animated, animations, kinds[row], 0.25, 1.0);
            StringBuilder line = new StringBuilder("  " + kinds[row] + " 正面扫描: ");
            for (double y : new double[]{0.2, 0.6, 1.0, 1.4, 1.8}) {
                int hit = 0;
                for (int i = 0; i <= 40; i++) {
                    double x = -1.0 + i * 0.05;
                    if (rig.raycast(x, y, -8, 0, 0, 1, 16)) {
                        hit++;
                    }
                }
                line.append(String.format("y=%.1f:%2d/41 ", y, hit));
            }
            System.out.println(line);
        }

        File out = new File("build/figures/hit-shape-bases.png");
        out.getParentFile().mkdirs();
        javax.imageio.ImageIO.write(image, "png", out);
        System.out.println("wrote " + out.getAbsolutePath());
    }

    private static void drawCell(Graphics2D g, int col, int row, String title, HitRig rig, HitRig model,
                                 int axis,
                                 double uMin, double uMax, double vMin, double vMax, double boxHeight) {
        int ox = col * CELL_W;
        int oy = row * CELL_H;
        g.setColor(new Color(0x18, 0x1c, 0x22));
        g.fillRect(ox + 6, oy + 6, CELL_W - 12, CELL_H - 12);
        g.setColor(new Color(0xc8, 0xd2, 0xe0));
        g.drawString(title, ox + 16, oy + 26);

        double spanU = uMax - uMin;
        double spanV = vMax - vMin;
        int availW = CELL_W - 2 * PAD;
        int availH = CELL_H - 2 * PAD - 40;
        double scale = Math.min(availW / spanU, availH / spanV);
        int gridW = (int) Math.round(spanU * scale);
        int gridH = (int) Math.round(spanV * scale);
        int gx0 = ox + (CELL_W - gridW) / 2;
        int gy0 = oy + PAD + 8 + (availH - gridH) / 2;

        int redPixels = 0;
        double redU0 = Double.MAX_VALUE, redU1 = -Double.MAX_VALUE;
        double redV0 = Double.MAX_VALUE, redV1 = -Double.MAX_VALUE;
        for (int py = 0; py < gridH; py++) {
            double v = vMax - (py + 0.5) / scale;
            for (int px = 0; px < gridW; px++) {
                double u = uMin + (px + 0.5) / scale;
                boolean hit = switch (axis) {
                    case 0 -> rig.raycast(u, v, -8, 0, 0, 1, 16);
                    case 1 -> rig.raycast(-8, v, u, 1, 0, 0, 16);
                    default -> rig.raycast(u, 8, v, 0, -1, 0, 16);
                };
                HitPart shapePart = hit ? rig.hitPart() : null;
                boolean body = switch (axis) {
                    case 0 -> model.raycast(u, v, -8, 0, 0, 1, 16);
                    case 1 -> model.raycast(-8, v, u, 1, 0, 0, 16);
                    default -> model.raycast(u, 8, v, 0, -1, 0, 16);
                };
                if (!hit && !body) {
                    continue;
                }
                // 三种语义一眼可分：命中且模型也在＝正常；只有形状＝多判；只有模型＝漏判（最危险）。
                if (!hit) {
                    redPixels++;
                    redU0 = Math.min(redU0, u);
                    redU1 = Math.max(redU1, u);
                    redV0 = Math.min(redV0, v);
                    redV1 = Math.max(redV1, v);
                }
                g.setColor(!hit
                        ? new Color(0xe0, 0x4a, 0xc0)
                        : (body
                            ? (shapePart == HitPart.HEAD
                                ? new Color(0xf2, 0xb3, 0x3d) : new Color(0x4f, 0x9d, 0xff))
                            : new Color(0x7a, 0x86, 0x99)));
                g.fillRect(gx0 + px, gy0 + py, 1, 1);
            }
        }

        double[] frame = axis == 2
                ? new double[]{-0.3, -0.3, 0.3, 0.3}
                : new double[]{-0.3, 0, 0.3, boxHeight};
        int bx0 = (int) Math.round(gx0 + (frame[0] - uMin) * scale);
        int bx1 = (int) Math.round(gx0 + (frame[2] - uMin) * scale);
        int by0 = (int) Math.round(gy0 + (vMax - frame[3]) * scale);
        int by1 = (int) Math.round(gy0 + (vMax - frame[1]) * scale);
        Stroke previous = g.getStroke();
        g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                new float[]{5f, 3f}, 0f));
        g.setColor(new Color(0xff, 0x4d, 0x4d));
        g.drawRect(bx0, by0, bx1 - bx0, by1 - by0);
        g.setStroke(previous);

        g.setColor(new Color(0x6b, 0x74, 0x84));
        if (redPixels > 0) {
            System.out.printf("  红像素 %s: %d 个，u∈[%.3f,%.3f] v∈[%.3f,%.3f]%n",
                    title, redPixels, redU0, redU1, redV0, redV1);
        }
        g.setColor(new Color(0xe0, 0x4a, 0xc0));
        g.drawString("■ 漏判(模型有/形状无)", ox + 16, oy + CELL_H - 40);
        g.setColor(new Color(0x7a, 0x86, 0x99));
        g.drawString("■ 多判(形状有/模型无)", ox + 170, oy + CELL_H - 40);
        g.setColor(new Color(0x8a, 0x94, 0xa6));
        g.drawString(String.format("形状 %.2f×%.2f×%.2f 格",
                        rig.maxX() - rig.minX(), rig.maxY() - rig.minY(), rig.maxZ() - rig.minZ()),
                ox + 16, oy + CELL_H - 12);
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
                BaseShapeFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
