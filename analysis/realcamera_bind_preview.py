
from pathlib import Path as _Path

REPO_ROOT = _Path(__file__).resolve().parents[1]
#!/usr/bin/env python3
"""真实相机绑定的离线示意与独立复核。

这个脚本做两件事：

1. **独立复核**：用 Python 按 `GeoBuilder` 的约定（位置除以 16、X 取负、UV 按贴图尺寸归一化）
   重建内置 Steve 的头部立方体，再按 `CameraBindGeometry` 的算法（UV 多边形包含 → 面内重心插值
   → 0/1/2 角点叉积法线）解出真实相机**默认绑定目标**落在哪。结果与 Java 侧原生测试
   `CameraBindGeometryNativeTest` 断言的值逐项比对，不一致就报错退出——这样这张图不会和真实
   实现悄悄分叉。

2. **出图**：左边是头骨六个面在贴图 UV 空间里的排布与三个绑定点的位置，右边是按贴图着色的头部
   立体视图，标出解出来的相机位置与「前方 / 上方」两个方向。

用法：
    python3 analysis/realcamera_bind_preview.py --out analysis/out/realcamera
"""
import argparse
import json
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFont

MODEL = (str(REPO_ROOT / "src/main/resources/assets/kinetic/builtin/misc/2_steve/models/main.json"),
         str(REPO_ROOT / "src/main/resources/assets/kinetic/builtin/misc/2_steve/textures/tartaric_acid.png"))

# 真实相机 BindTarget.vanillaTarget 的默认 UV（归一化贴图坐标）。
POS_UV = (0.1875, 0.2)
UP_UV = (0.1875, 0.075)
FORWARD_UV = POS_UV

# Java 侧 CameraBindGeometryNativeTest 断言的期望值：两边必须一致。
EXPECTED_POSITION = (0.0, 1.7, -0.25)
EXPECTED_FORWARD = (0.0, 0.0, -1.0)
EXPECTED_UPWARD = (0.0, 1.0, 0.0)
TOLERANCE = 1.0e-4

# 与 GeoBuilder.addPerFaceQuads 的角点顺序一致（非镜像分支）。
FACE_CORNERS = {
    "west":  ("p4", "p3", "p1", "p2"),
    "east":  ("p7", "p8", "p6", "p5"),
    "north": ("p3", "p7", "p5", "p1"),
    "south": ("p8", "p4", "p2", "p6"),
    "up":    ("p4", "p8", "p7", "p3"),
    "down":  ("p1", "p5", "p6", "p2"),
}
FACE_NORMALS = {
    "west": (-1, 0, 0), "east": (1, 0, 0), "north": (0, 0, -1),
    "south": (0, 0, 1), "up": (0, 1, 0), "down": (0, -1, 0),
}


# --------------------------------------------------------------------------- 模型

def head_cube(model_path, bone_name="Head"):
    """按 GeoBuilder 的约定还原该骨骼的立方体：位置（方块单位、X 镜像）与每面 UV。"""
    data = json.load(open(model_path))
    geometry = data["minecraft:geometry"][0]
    desc = geometry["description"]
    tex_w = float(desc["texture_width"])
    tex_h = float(desc["texture_height"])

    bone = next(b for b in geometry["bones"] if b.get("name") == bone_name)
    cube = bone["cubes"][0]
    size = cube["size"]
    origin = cube["origin"]
    inflate = cube.get("inflate", 0.0) / 16.0

    sx, sy, sz = (v / 16.0 for v in size)
    ox = -(origin[0] + size[0]) / 16.0
    oy = origin[1] / 16.0
    oz = origin[2] / 16.0
    p = {
        "p1": (ox - inflate, oy - inflate, oz - inflate),
        "p2": (ox - inflate, oy - inflate, oz + inflate + sz),
        "p3": (ox - inflate, oy + inflate + sy, oz - inflate),
        "p4": (ox - inflate, oy + inflate + sy, oz + inflate + sz),
        "p5": (ox + inflate + sx, oy - inflate, oz - inflate),
        "p6": (ox + inflate + sx, oy - inflate, oz + inflate + sz),
        "p7": (ox + inflate + sx, oy + inflate + sy, oz - inflate),
        "p8": (ox + inflate + sx, oy + inflate + sy, oz + inflate + sz),
    }

    quads = []
    for name, corners in FACE_CORNERS.items():
        face = cube["uv"][name]
        u1, v1 = face["uv"][0] / tex_w, face["uv"][1] / tex_h
        u2 = u1 + face["uv_size"][0] / tex_w
        v2 = v1 + face["uv_size"][1] / tex_h
        # CubeBuilder.addQuad 的非镜像分支：uv = [(u2,v1), (u1,v1), (u1,v2), (u2,v2)]
        uvs = [(u2, v1), (u1, v1), (u1, v2), (u2, v2)]
        quads.append({
            "name": name,
            "positions": [p[c] for c in corners],
            "uvs": uvs,
            "normal": FACE_NORMALS[name],
        })
    return quads


# ----------------------------------------------------------------- 与 Java 同构的解算

def contains_triangle(uv, a, b, c, u, v, eps=1.0e-5):
    ax, ay = uv[a]
    bx, by = uv[b]
    cx, cy = uv[c]
    area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
    if abs(area) <= eps * eps:
        return False
    sign = 1.0 if area > 0 else -1.0
    w0 = ((bx - u) * (cy - v) - (by - v) * (cx - u)) * sign
    w1 = ((cx - u) * (ay - v) - (cy - v) * (ax - u)) * sign
    w2 = ((ax - u) * (by - v) - (ay - v) * (bx - u)) * sign
    tol = abs(area) * eps
    return w0 >= -tol and w1 >= -tol and w2 >= -tol


def contains(quad, u, v):
    uv = quad["uvs"]
    return contains_triangle(uv, 0, 1, 2, u, v) or contains_triangle(uv, 0, 2, 3, u, v)


def find_quad(quads, u, v):
    for index, quad in enumerate(quads):
        if contains(quad, u, v):
            return index
    return -1


def weights(uv, a, b, c, u, v):
    ax, ay = uv[a]
    bx, by = uv[b]
    cx, cy = uv[c]
    den = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
    if abs(den) <= 1.0e-10:
        return None
    beta = ((u - ax) * (cy - ay) - (v - ay) * (cx - ax)) / den
    gamma = ((bx - ax) * (v - ay) - (by - ay) * (u - ax)) / den
    result = [0.0] * 4
    result[a] = 1.0 - beta - gamma
    result[b] = beta
    result[c] = gamma
    return result


def barycentric(uv, u, v):
    if contains_triangle(uv, 0, 1, 2, u, v):
        return weights(uv, 0, 1, 2, u, v)
    if contains_triangle(uv, 0, 2, 3, u, v):
        return weights(uv, 0, 2, 3, u, v)
    return weights(uv, 0, 1, 2, u, v)


def position_at(quad, u, v):
    w = barycentric(quad["uvs"], u, v)
    if w is None:
        return None
    out = [0.0, 0.0, 0.0]
    for corner, weight in enumerate(w):
        if weight == 0.0:
            continue
        for axis in range(3):
            out[axis] += quad["positions"][corner][axis] * weight
    return tuple(out)


def geometric_normal(quad):
    a, b, c = quad["positions"][0], quad["positions"][1], quad["positions"][2]
    ab = [b[i] - a[i] for i in range(3)]
    ac = [c[i] - a[i] for i in range(3)]
    n = [ab[1] * ac[2] - ab[2] * ac[1],
         ab[2] * ac[0] - ab[0] * ac[2],
         ab[0] * ac[1] - ab[1] * ac[0]]
    length = math.sqrt(sum(v * v for v in n))
    if length <= 1.0e-6:
        return None
    return tuple(v / length for v in n)


# --------------------------------------------------------------------------- 渲染

def rotate(point, yaw, pitch):
    x, y, z = point
    cy, sy = math.cos(yaw), math.sin(yaw)
    x, z = x * cy + z * sy, -x * sy + z * cy
    cp, sp = math.cos(pitch), math.sin(pitch)
    y, z = y * cp - z * sp, y * sp + z * cp
    return x, y, z


def render_head(quads, texture, size, yaw, pitch, center, scale, focus):
    """正交投影 + z-buffer 画头部；返回图像与「模型点 → 屏幕点」的投影函数。"""
    image = Image.new("RGBA", (size, size), (16, 18, 22, 255))
    zbuf = [[-1e30] * size for _ in range(size)]

    def project(point):
        x, y, z = rotate((point[0] - focus[0], point[1] - focus[1], point[2] - focus[2]), yaw, pitch)
        return center[0] + x * scale, center[1] - y * scale, z

    for quad in quads:
        projected = [project(p) for p in quad["positions"]]
        uvs = quad["uvs"]
        # 用 0/1/2 三点定出 (u,v) → (sx,sy,depth) 的仿射映射，再逐像素反解。
        (u0, v0), (u1, v1), (u2, v2) = uvs[0], uvs[1], uvs[2]
        den = (u1 - u0) * (v2 - v0) - (u2 - u0) * (v1 - v0)
        if abs(den) < 1.0e-12:
            continue
        p0, p1, p2 = projected[0], projected[1], projected[2]
        # screen = p0 + a*(u-u0) + b*(v-v0)
        au = ((p1[0] - p0[0]) * (v2 - v0) - (p2[0] - p0[0]) * (v1 - v0)) / den
        av = ((p2[0] - p0[0]) * (u1 - u0) - (p1[0] - p0[0]) * (u2 - u0)) / den
        bu = ((p1[1] - p0[1]) * (v2 - v0) - (p2[1] - p0[1]) * (v1 - v0)) / den
        bv = ((p2[1] - p0[1]) * (u1 - u0) - (p1[1] - p0[1]) * (u2 - u0)) / den
        du = ((p1[2] - p0[2]) * (v2 - v0) - (p2[2] - p0[2]) * (v1 - v0)) / den
        dv = ((p2[2] - p0[2]) * (u1 - u0) - (p1[2] - p0[2]) * (u2 - u0)) / den
        det = au * bv - av * bu
        if abs(det) < 1.0e-9:
            continue

        xs = [p[0] for p in projected]
        ys = [p[1] for p in projected]
        x0, x1 = max(0, int(min(xs)) - 1), min(size - 1, int(max(xs)) + 1)
        y0, y1 = max(0, int(min(ys)) - 1), min(size - 1, int(max(ys)) + 1)
        for py in range(y0, y1 + 1):
            for px in range(x0, x1 + 1):
                dx, dy = px + 0.5 - p0[0], py + 0.5 - p0[1]
                # 反解 (du, dv) 得到 (u - u0, v - v0)
                qa = (dx * bv - dy * bu) / det
                qb = (dy * au - dx * av) / det
                u, v = u0 + qa, v0 + qb
                if not contains(quad, u, v):
                    continue
                depth = p0[2] + qa * du + qb * dv
                if depth <= zbuf[py][px]:
                    continue
                tx = min(texture.width - 1, max(0, int(u * texture.width)))
                ty = min(texture.height - 1, max(0, int(v * texture.height)))
                r, g, b, a = texture.getpixel((tx, ty))
                if a < 8:
                    continue
                shade = 1.0 if quad["name"] in ("north", "up") else 0.72
                zbuf[py][px] = depth
                image.putpixel((px, py), (int(r * shade), int(g * shade), int(b * shade), 255))
    return image, project


def arrow(draw, project, origin, direction, length, color, label):
    end = tuple(origin[i] + direction[i] * length for i in range(3))
    x0, y0, _ = project(origin)
    x1, y1, _ = project(end)
    draw.line((x0, y0, x1, y1), fill=color, width=3)
    angle = math.atan2(y1 - y0, x1 - x0)
    for side in (+1, -1):
        draw.line((x1, y1,
                   x1 - 12 * math.cos(angle - side * 0.45),
                   y1 - 12 * math.sin(angle - side * 0.45)), fill=color, width=3)
    draw.text((x1 + 6, y1 - 6), label, fill=color)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(REPO_ROOT / "analysis/out/realcamera"))
    ap.add_argument("--size", type=int, default=460)
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)

    model_path, texture_path = MODEL
    quads = head_cube(model_path)

    # ---- 独立复核 -------------------------------------------------------
    position_quad = find_quad(quads, *POS_UV)
    forward_quad = find_quad(quads, *FORWARD_UV)
    upward_quad = find_quad(quads, *UP_UV)
    problems = []
    if position_quad < 0 or forward_quad < 0 or upward_quad < 0:
        problems.append(f"UV 未命中任何面：pos={position_quad} fwd={forward_quad} up={upward_quad}")
    position = position_at(quads[position_quad], *POS_UV)
    forward = geometric_normal(quads[forward_quad])
    upward = geometric_normal(quads[upward_quad])

    def close(a, b):
        return all(abs(x - y) <= TOLERANCE for x, y in zip(a, b))

    if not close(position, EXPECTED_POSITION):
        problems.append(f"位置不符：{position} != {EXPECTED_POSITION}")
    if not close(forward, EXPECTED_FORWARD):
        problems.append(f"前方不符：{forward} != {EXPECTED_FORWARD}")
    if not close(upward, EXPECTED_UPWARD):
        problems.append(f"上方不符：{upward} != {EXPECTED_UPWARD}")

    print(f"模型       = {model_path}")
    print(f"位置面     = {quads[position_quad]['name'] if position_quad >= 0 else 'MISS'}")
    print(f"前方面     = {quads[forward_quad]['name'] if forward_quad >= 0 else 'MISS'}")
    print(f"上方面     = {quads[upward_quad]['name'] if upward_quad >= 0 else 'MISS'}")
    print(f"绑定位置   = ({position[0]:.4f}, {position[1]:.4f}, {position[2]:.4f})")
    print(f"前方       = ({forward[0]:.4f}, {forward[1]:.4f}, {forward[2]:.4f})")
    print(f"上方       = ({upward[0]:.4f}, {upward[1]:.4f}, {upward[2]:.4f})")
    if problems:
        print("与 Java 侧断言不一致：")
        for problem in problems:
            print("  -", problem)
        sys.exit(1)
    print("与 Java 侧 CameraBindGeometryNativeTest 的断言一致。")

    # ---- 出图 -----------------------------------------------------------
    texture = Image.open(texture_path).convert("RGBA")
    size = args.size
    margin = 16
    title_h = 34
    canvas = Image.new("RGBA", (size * 2 + margin * 3, size + title_h + margin * 2),
                       (24, 26, 31, 255))
    draw = ImageDraw.Draw(canvas)
    # 系统里的 Droid Sans Fallback 只有 CJK 字形、DejaVu 只有拉丁字形，两者都不能单独覆盖全部
    # 文本，所以按字符串内容分别取字体。
    CJK_FONTS = ["/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
                 "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"]
    LATIN_FONTS = ["/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"]

    def load_font(paths, px):
        for path in paths:
            try:
                return ImageFont.truetype(path, px)
            except OSError:
                continue
        return ImageFont.load_default()

    font = load_font(CJK_FONTS, 15)
    small = load_font(CJK_FONTS, 13)
    latin = load_font(LATIN_FONTS, 15)
    latin_small = load_font(LATIN_FONTS, 13)

    def text(target, xy, value, fill, size="small"):
        table = {"small": small, "font": font, "latin": latin, "latin_small": latin_small}
        chosen = latin_small if value.isascii() else table[size]
        target.text(xy, value, fill=fill, font=chosen)

    text(draw, (margin, margin - 4), "头部贴图布局与绑定目标（贴图坐标）", (230, 232, 236), "font")
    text(draw, (size + margin * 2, margin - 4), "解出的相机位置与朝向（贴图着色）",
         (230, 232, 236), "font")

    # 左：UV 空间
    uv_panel = Image.new("RGBA", (size, size), (16, 18, 22, 255))
    uvp = uv_panel.load()
    uv_scale = size
    for y in range(size):
        for x in range(size):
            u = x / uv_scale
            v = y / uv_scale
            tx = min(texture.width - 1, int(u * texture.width))
            ty = min(texture.height - 1, int(v * texture.height))
            r, g, b, _ = texture.getpixel((tx, ty))
            uvp[x, y] = (r // 3, g // 3, b // 3, 255)
    uv_draw = ImageDraw.Draw(uv_panel)
    palette = {"west": (90, 150, 255), "east": (90, 220, 255), "north": (120, 255, 140),
               "south": (255, 200, 90), "up": (255, 120, 200), "down": (200, 160, 255)}
    for quad in quads:
        pts = [(u * uv_scale, v * uv_scale) for u, v in quad["uvs"]]
        uv_draw.polygon(pts, outline=palette[quad["name"]])
        # 面名放左上角：面中心常常正好被绑定目标标记占住。
        text(uv_draw, (min(p[0] for p in pts) + 3, min(p[1] for p in pts) + 3),
             quad["name"], palette[quad["name"]])
    for (u, v), color, label in ((POS_UV, (255, 80, 80), "pos / forward"),
                                 (UP_UV, (255, 220, 80), "upward")):
        x, y = u * uv_scale, v * uv_scale
        uv_draw.ellipse((x - 5, y - 5, x + 5, y + 5), outline=color, width=3)
        text(uv_draw, (x + 9, y - 7), label, color)
    canvas.paste(uv_panel, (margin, title_h + margin))

    # 右：立体视图
    focus = (0.0, 1.75, 0.0)
    scale = size / 1.6
    yaw, pitch = math.radians(-32.0), math.radians(-22.0)
    head, project = render_head(quads, texture, size, yaw, pitch,
                                (size / 2, size / 2), scale, focus)
    head_draw = ImageDraw.Draw(head)
    px, py, _ = project(position)
    head_draw.ellipse((px - 6, py - 6, px + 6, py + 6), outline=(255, 80, 80), width=3)
    head_draw.line((px - 12, py, px + 12, py), fill=(255, 80, 80), width=1)
    head_draw.line((px, py - 12, px, py + 12), fill=(255, 80, 80), width=1)
    text(head_draw, (px + 10, py + 8), "eye (0, 1.70, -0.25)", (255, 140, 140))
    arrow(head_draw, project, position, forward, 0.55, (255, 120, 120), "forward")
    arrow(head_draw, project, position, upward, 0.42, (255, 220, 80), "up")
    canvas.paste(head, (size + margin * 2, title_h + margin))

    out = os.path.join(args.out, "bind-point.png")
    canvas.convert("RGB").save(out)
    print(f"已写出 {out}")


if __name__ == "__main__":
    main()
