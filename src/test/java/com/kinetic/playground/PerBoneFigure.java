package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.BaseShapes;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.PerBoneBoxes;
import com.kinetic.hitbox.RigBox;
import com.kinetic.hitbox.RigBone;
import com.kinetic.hitbox.RigTemplate;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 「每骨骼一盒」相对真实网格的贴合：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.PerBoneFigure}。
 *
 * <p>灰＝盒盖到空气（多判，按形状轮廓面积归一）、洋红＝网格伸出盒外（漏判，按网格轮廓面积归一）。
 * 归一化分母改成各自轮廓面积：早先用取景框面积，同一副形状换个窗口就能从 1% 变成 25%，不可比。
 */
public final class PerBoneFigure {

    private static final int CELL_W = 380;
    private static final int CELL_H = 400;
    private static final int PAD = 18;
    private static final Font SMALL = new Font("SansSerif", Font.PLAIN, 11);
    private static final Font TINY = new Font("SansSerif", Font.PLAIN, 10);
    private static final double SCALE = 1.0 / 16.0;

    private PerBoneFigure() {
    }

    public static void main(String[] args) {
        List<Bone> bones = loadBones();
        RigTemplate parts = PerBoneBoxes.bakeClustered("2_steve", bones, 1.0, 1.0);
        RigTemplate perBone = PerBoneBoxes.bake("2_steve", bones);
        RigTemplate mesh = meshTemplate(bones);
        JsonObject animations = loadAnimations();
        System.out.printf("形状（按簇拆）%d 盒，形状（每骨骼一盒）%d 盒，网格 %d 盒%n",
                parts.boxCount(), perBone.boxCount(), mesh.boxCount());

        String[][] rows = {
                {"walk", "站立"},
                {"sneak", "蹲伏"},
                {"climbing", "匍匐"}};

        BufferedImage image = new BufferedImage(CELL_W * 2, CELL_H * rows.length + 30,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x10, 0x12, 0x16));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setFont(SMALL);
        g.setColor(new Color(0xd0, 0xd6, 0xe0));
        g.drawString("顶视：灰＝多判（按形状面积归一）  洋红＝漏判（按网格面积归一）", 14, 18);
        g.drawString("侧视", CELL_W + 14, 18);

        System.out.printf("%-4s %-8s %8s %8s %8s %8s%n",
                "姿态", "方案", "顶多判", "顶漏判", "侧多判", "侧漏判");
        for (int row = 0; row < rows.length; row++) {
            HitRig plain = BaseShapes.poseRig(perBone, animations, rows[row][0], 0.25);
            HitRig gridPlain = BaseShapes.poseRig(mesh, animations, rows[row][0], 0.25);
            double[] pt = measure(plain, gridPlain, 2);
            double[] ps = measure(plain, gridPlain, 1);
            System.out.printf("%-4s %-8s %7.2f%% %7.2f%% %7.2f%% %7.2f%%%n",
                    rows[row][1], "每骨骼", pt[0], pt[1], ps[0], ps[1]);
        }
        for (int row = 0; row < rows.length; row++) {
            HitRig shape = BaseShapes.poseRig(parts, animations, rows[row][0], 0.25);
            HitRig grid = BaseShapes.poseRig(mesh, animations, rows[row][0], 0.25);
            double[] top = drawCell(g, 0, row, rows[row][1] + " · 顶视", shape, grid, 2);
            double[] side = drawCell(g, 1, row, rows[row][1] + " · 侧视", shape, grid, 1);
            System.out.printf("%-4s %-8s %7.2f%% %7.2f%% %7.2f%% %7.2f%%%n",
                    rows[row][1], "按簇拆", top[0], top[1], side[0], side[1]);
        }
        g.dispose();

        File out = new File("build/figures/per-bone-clustered.png");
        out.getParentFile().mkdirs();
        try {
            javax.imageio.ImageIO.write(image, "png", out);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        System.out.println("wrote " + out.getAbsolutePath());
    }

    /** 只算误差不画图。 */
    private static double[] measure(HitRig shape, HitRig mesh, int axis) {
        return drawCell(null, 0, 0, "", shape, mesh, axis);
    }

    /** 返回 {多判%, 漏判%}，分母分别是形状/网格的轮廓面积。 */
    private static double[] drawCell(Graphics2D g, int col, int row, String title,
                                     HitRig shape, HitRig mesh, int axis) {
        int ox = col * CELL_W;
        int oy = 26 + row * CELL_H;
        if (g != null) {
            g.setColor(new Color(0x18, 0x1c, 0x22));
            g.fillRect(ox + 5, oy + 5, CELL_W - 10, CELL_H - 10);
            g.setColor(new Color(0xc8, 0xd2, 0xe0));
            g.drawString(title, ox + 14, oy + 20);
        }

        double uMin;
        double uMax;
        double vMin;
        double vMax;
        if (axis == 2) {
            uMin = Math.min(shape.minX(), mesh.minX()) - 0.1;
            uMax = Math.max(shape.maxX(), mesh.maxX()) + 0.1;
            vMin = Math.min(shape.minZ(), mesh.minZ()) - 0.1;
            vMax = Math.max(shape.maxZ(), mesh.maxZ()) + 0.1;
        } else {
            uMin = Math.min(shape.minZ(), mesh.minZ()) - 0.1;
            uMax = Math.max(shape.maxZ(), mesh.maxZ()) + 0.1;
            vMin = Math.min(shape.minY(), mesh.minY()) - 0.1;
            vMax = Math.max(shape.maxY(), mesh.maxY()) + 0.1;
        }
        int availW = CELL_W - 2 * PAD;
        int availH = CELL_H - 2 * PAD - 40;
        double scale = Math.min(availW / (uMax - uMin), availH / (vMax - vMin));
        int gridW = (int) Math.round((uMax - uMin) * scale);
        int gridH = (int) Math.round((vMax - vMin) * scale);
        int gx0 = ox + (CELL_W - gridW) / 2;
        int gy0 = oy + PAD + 14 + (availH - gridH) / 2;

        boolean[][] s = new boolean[gridH][gridW];
        boolean[][] m = new boolean[gridH][gridW];
        for (int py = 0; py < gridH; py++) {
            double v = vMin + (py + 0.5) / scale;
            for (int px = 0; px < gridW; px++) {
                double u = uMin + (px + 0.5) / scale;
                s[py][px] = axis == 2
                        ? shape.raycast(u, -8, v, 0, 1, 0, 16)
                        : shape.raycast(-8, v, u, 1, 0, 0, 16);
                m[py][px] = axis == 2
                        ? mesh.raycast(u, -8, v, 0, 1, 0, 16)
                        : mesh.raycast(-8, v, u, 1, 0, 0, 16);
            }
        }

        int over = 0;
        int miss = 0;
        int shapeArea = 0;
        int meshArea = 0;
        for (int py = 0; py < gridH; py++) {
            for (int px = 0; px < gridW; px++) {
                boolean inShape = s[py][px];
                boolean inMesh = m[py][px];
                if (inShape) {
                    shapeArea++;
                }
                if (inMesh) {
                    meshArea++;
                }
                if (!inShape && !inMesh) {
                    continue;
                }
                boolean boundary = false;
                for (int dy = -1; dy <= 1 && !boundary; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int y = py + dy;
                        int x = px + dx;
                        if (y < 0 || x < 0 || y >= gridH || x >= gridW) {
                            continue;
                        }
                        if (s[y][x] != inShape || m[y][x] != inMesh) {
                            boundary = true;
                            break;
                        }
                    }
                }
                if (!inShape) {
                    if (!boundary) {
                        miss++;
                    }
                    if (g != null) {
                        g.setColor(new Color(0xe0, 0x4a, 0xc0));
                    }
                } else if (!inMesh) {
                    if (!boundary) {
                        over++;
                    }
                    if (g != null) {
                        g.setColor(new Color(0x78, 0x84, 0x96));
                    }
                } else if (g != null) {
                    g.setColor(new Color(0x4f, 0x9d, 0xff));
                }
                if (g != null) {
                    g.fillRect(gx0 + px, gy0 + py, 1, 1);
                }
            }
        }

        double overPct = shapeArea == 0 ? 0 : 100.0 * over / shapeArea;
        double missPct = meshArea == 0 ? 0 : 100.0 * miss / meshArea;
        if (g != null) {
            g.setFont(TINY);
            g.setColor(new Color(0x9a, 0xa4, 0xb4));
            g.drawString(String.format("多判 %.2f%%（占形状）   漏判 %.2f%%（占网格）", overPct, missPct),
                    ox + 14, oy + CELL_H - 12);
            g.setFont(SMALL);
        }
        return new double[]{overPct, missPct};
    }

    private static RigTemplate meshTemplate(List<Bone> bones) {
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        List<RigBox> boxes = new ArrayList<>();
        for (Bone bone : bones) {
            int parent = bone.parent == null ? RigBone.ROOT : index.get(bone.parent);
            float[] p = bone.pivot == null ? new float[]{0, 0, 0} : bone.pivot;
            float[] r = bone.rotation == null ? new float[]{0, 0, 0} : bone.rotation;
            index.put(bone.name, rigBones.size());
            rigBones.add(new RigBone(bone.name, parent, -p[0], p[1], p[2],
                    -Math.toRadians(r[0]), -Math.toRadians(r[1]), Math.toRadians(r[2])));
        }
        for (Bone bone : bones) {
            if (bone.cubes == null) {
                continue;
            }
            for (Cube cube : bone.cubes) {
                if (cube.origin == null || cube.size == null
                        || cube.size[0] <= 0 || cube.size[1] <= 0 || cube.size[2] <= 0) {
                    continue;
                }
                double inflate = cube.inflate != null ? cube.inflate
                        : (bone.inflate != 0 ? bone.inflate : 0);
                double x0 = -(cube.origin[0] + cube.size[0]) - inflate;
                double x1 = -cube.origin[0] + inflate;
                double y0 = cube.origin[1] - inflate;
                double y1 = cube.origin[1] + cube.size[1] + inflate;
                double z0 = cube.origin[2] - inflate;
                double z1 = cube.origin[2] + cube.size[2] + inflate;
                boxes.add(new RigBox(index.get(bone.name), (x0 + x1) / 2, (y0 + y1) / 2,
                        (z0 + z1) / 2, Math.max((x1 - x0) / 2, 1e-4),
                        Math.max((y1 - y0) / 2, 1e-4), Math.max((z1 - z0) / 2, 1e-4),
                        HitPart.BODY));
            }
        }
        return new RigTemplate("mesh", rigBones, boxes, SCALE, SCALE, SCALE);
    }

    private static List<Bone> loadBones() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
    }

    private static JsonObject loadAnimations() {
        return readJson("/assets/kinetic/builtin/misc/2_steve/animations/main.animation.json");
    }

    private static JsonObject readJson(String path) {
        try (Reader reader = new InputStreamReader(
                PerBoneFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
