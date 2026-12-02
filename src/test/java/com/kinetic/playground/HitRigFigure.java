package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigPoses;
import com.kinetic.hitbox.RigTemplate;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.BasicStroke;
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
 * 把"原版碰撞箱"与"命中骨架"画在同一张图上：每格一条射线，命中就上色。
 *
 * <p>跑法：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.HitRigFigure}，
 * 输出在 {@code build/figures/hit-shape-views.png}。用于说明站立时"箱子并没有贴着人"。
 */
public final class HitRigFigure {

    private static final int CELL_W = 360;
    private static final int CELL_H = 400;
    private static final double PX_PER_M = 160;
    private static final int PAD = 24;

    private HitRigFigure() {
    }

    public static void main(String[] args) throws Exception {
        RigTemplate template = HumanoidRigBake.bake("2_steve", loadBones());
        HitRigBuilder builder = new HitRigBuilder(template);

        // 构建器复用同一个 HitRig：两条姿态必须各用一个构建器，否则后一次会覆盖前一次。
        HitRig stand = RigPoses.standing(new HitRigBuilder(template));
        HitRig prone = RigPoses.lying(new HitRigBuilder(template));

        BufferedImage image = new BufferedImage(CELL_W * 3, CELL_H * 2, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x10, 0x12, 0x16));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());

        // 第一行：站立（正面 / 侧面 / 顶视）
        drawCell(g, 0, 0, "站立 正面", stand, 0, -0.6, 0.6, -0.15, 2.15, 0.6, 1.8, "0.6×1.8×0.6");
        drawCell(g, 1, 0, "站立 侧面", stand, 1, -0.6, 0.6, -0.15, 2.15, 0.6, 1.8, "0.6×1.8×0.6");
        drawCell(g, 2, 0, "站立 顶视", stand, 2, -0.6, 0.6, -0.6, 0.6, 0.6, 0.6, "0.6×1.8×0.6");

        // 第二行：趴下（迎面 / 侧面 / 顶视）
        drawCell(g, 0, 1, "趴下 迎面", prone, 0, -0.6, 0.6, -0.15, 0.8, 0.6, 0.6, "0.6×0.6×0.6");
        drawCell(g, 1, 1, "趴下 侧面", prone, 1, -1.0, 1.0, -0.15, 0.8, 0.6, 0.6, "0.6×0.6×0.6");
        drawCell(g, 2, 1, "趴下 顶视", prone, 2, -0.6, 0.6, -1.0, 1.0, 0.6, 0.6, "0.6×0.6×0.6");

        g.dispose();
        File out = new File("build/figures/hit-shape-views.png");
        out.getParentFile().mkdirs();
        ImageIO.write(image, "png", out);
        System.out.println("wrote " + out.getAbsolutePath());
    }

    private static void drawCell(Graphics2D g, int col, int row, String title, HitRig rig, int axis,
                                 double uMin, double uMax, double vMin, double vMax,
                                 double boxWidth, double boxHeight, String boxLabel) {
        int ox = col * CELL_W;
        int oy = row * CELL_H;

        g.setColor(new Color(0x18, 0x1c, 0x22));
        g.fillRect(ox + 6, oy + 6, CELL_W - 12, CELL_H - 12);
        g.setColor(new Color(0xc8, 0xd2, 0xe0));
        g.drawString(title, ox + 16, oy + 26);

        double spanU = uMax - uMin;
        double spanV = vMax - vMin;
        int availW = CELL_W - 2 * PAD;
        int availH = CELL_H - 2 * PAD - 20;
        double scale = Math.min(availW / spanU, availH / spanV);
        int gridW = (int) Math.round(spanU * scale);
        int gridH = (int) Math.round(spanV * scale);
        int gx0 = ox + (CELL_W - gridW) / 2;
        int gy0 = oy + PAD + (availH - gridH) / 2 + 10;

        for (int py = 0; py < gridH; py++) {
            // v 轴向上：像素行越往下世界坐标越小。
            double worldV = vMax - (py + 0.5) / scale;
            for (int px = 0; px < gridW; px++) {
                double worldU = uMin + (px + 0.5) / scale;
                double depth = 8;
                boolean hit;
                switch (axis) {
                    case 0 -> hit = rig.raycast(worldU, worldV, -depth, 0, 0, 1, depth * 2);
                    case 1 -> hit = rig.raycast(-depth, worldV, worldU, 1, 0, 0, depth * 2);
                    default -> hit = rig.raycast(worldU, depth, worldV, 0, -1, 0, depth * 2);
                }
                if (!hit) {
                    continue;
                }
                g.setColor(rig.hitPart() == HitPart.HEAD
                        ? new Color(0xf2, 0xb3, 0x3d)
                        : new Color(0x4f, 0x9d, 0xff));
                g.fillRect(gx0 + px, gy0 + py, 1, 1);
            }
        }

        // 原版碰撞箱轮廓：水平居中于脚底，尺寸由调用方给出（站立 0.6×1.8×0.6，趴下 0.6×0.6×0.6）。
        // 必须画在填充之后，否则会被实心像素整片盖掉。
        double[] frame = switch (axis) {
            case 0, 1 -> new double[]{-boxWidth / 2, 0, boxWidth / 2, boxHeight};
            default -> new double[]{-boxWidth / 2, -boxWidth / 2, boxWidth / 2, boxWidth / 2};
        };
        int bx0 = (int) Math.round(gx0 + (frame[0] - uMin) * scale);
        int bx1 = (int) Math.round(gx0 + (frame[2] - uMin) * scale);
        int by0 = (int) Math.round(gy0 + (vMax - frame[3]) * scale);
        int by1 = (int) Math.round(gy0 + (vMax - frame[1]) * scale);
        Stroke previous = g.getStroke();
        g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                10f, new float[]{5f, 3f}, 0f));
        g.setColor(new Color(0xff, 0x4d, 0x4d));
        g.drawRect(bx0, by0, bx1 - bx0, by1 - by0);
        g.setStroke(previous);

        g.setColor(new Color(0xf2, 0xb3, 0x3d));
        g.drawString("■ 头部", ox + 16, oy + CELL_H - 40);
        g.setColor(new Color(0x4f, 0x9d, 0xff));
        g.drawString("■ 躯体", ox + 76, oy + CELL_H - 40);
        g.setColor(new Color(0xff, 0x4d, 0x4d));
        g.drawString("┅ 原版碰撞箱 " + boxLabel, ox + 16, oy + CELL_H - 26);
        g.setColor(new Color(0x8a, 0x94, 0xa6));
        // 关键前提：KINETIC 取消原版绘制后不再乘 PlayerRenderer 的 0.9375，模型按 1/16 画，
        // 32 单位 = 2.0 格（原版渲染 1.875）。所以站立时头顶超出 1.8 的箱子 0.2 格是真实结果。
        g.drawString("模型 y 跨度 " + fmt2(rig.maxY() - rig.minY()) + " 格，未乘 0.9375",
                ox + 16, oy + CELL_H - 12);
    }

    private static String fmt2(double v) {
        return String.valueOf(Math.round(v * 100) / 100.0);
    }

    private static List<Bone> loadBones() throws Exception {
        String path = "/assets/kinetic/builtin/misc/2_steve/models/main.json";
        try (Reader reader = new InputStreamReader(
                HitRigFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray geometries = root.getAsJsonArray("minecraft:geometry");
            Geometry geometry = new Gson().fromJson(geometries.get(0), Geometry.class);
            return new ArrayList<>(geometry.bones);
        }
    }
}
