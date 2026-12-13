#!/usr/bin/env python3
"""离线渲染"玩家模型 + 披风"，用于在没有客户端时确认披风的位置/朝向/摆动。

渲染的披风几何与 Java 端 `CustomPlayerCapeLayer` 的变换链**逐项一致**：

    bone(0,24,2) · T(0,0,2) · S(1,-1,1) · Rx(xRot) · Rz(zRot) · Ry(yRot) · T(0,0,2) · cloakBox

其中 cloakBox 是原版 `PlayerModel` 的 cloak 立方体（10×16×1，texOffs 0,0），
UV 按 `ModelPart.Cube` / `Polygon` 的实际展开公式逐面复算（不是凭印象摆的）。
`S(1,-1,1)` 是原版模型空间（y 向下）到骨骼空间（y 向上）的换算；少了它就会底朝上。

用法：
  python3 analysis/cape_preview.py --out /tmp/cape_preview.png
"""
from __future__ import annotations

import argparse
import importlib.util
import math
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import anim_render as AR  # noqa: E402

MODEL = HERE.parent / "src/main/resources/assets/kinetic/builtin/misc/2_steve/models/main.json"
SKIN = HERE.parent / "src/main/resources/assets/kinetic/builtin/misc/2_steve/textures/tartaric_acid.png"
CAPE = HERE / "cape_test_texture.png"

# 原版 cloak 立方体：origin (-5,0,-1)、size (10,16,1)、texOffs (0,0)、纹理 64x32
CLOAK_ORIGIN = (-5.0, 0.0, -1.0)
CLOAK_SIZE = (10.0, 16.0, 1.0)
TEX_W, TEX_H = 64.0, 32.0


def rot(axis, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    if axis == "x":
        return [[1, 0, 0], [0, c, -s], [0, s, c]]
    if axis == "y":
        return [[c, 0, s], [0, 1, 0], [-s, 0, c]]
    return [[c, -s, 0], [s, c, 0], [0, 0, 1]]


def mul(a, b):
    return [[sum(a[r][k] * b[k][c] for k in range(3)) for c in range(3)] for r in range(3)]


def apply(m, v):
    return [sum(m[r][k] * v[k] for k in range(3)) for r in range(3)]


def cloak_faces():
    """按 ModelPart.Cube + Polygon 的公式算出六个面的顶点与 UV（单位：模型单位/纹理像素）。"""
    ox, oy, oz = CLOAK_ORIGIN
    dx, dy, dz = CLOAK_SIZE
    x0, y0, z0 = ox, oy, oz
    x1, y1, z1 = ox + dx, oy + dy, oz + dz

    v = {
        7: (x0, y0, z0), "a": (x1, y0, z0), 1: (x1, y1, z0), 2: (x0, y1, z0),
        3: (x0, y0, z1), 4: (x1, y0, z1), 5: (x1, y1, z1), 6: (x0, y1, z1),
    }
    u, vt = 0.0, 0.0
    f4, f5 = u, u + dz
    f6, f7 = u + dz + dx, u + dz + dx + dx
    f8, f9 = u + dz + dx + dz, u + dz + dx + dz + dx
    f10, f11, f12 = vt, vt + dz, vt + dz + dy

    # (方向, 顶点顺序, u1, v1, u2, v2)；uv 映射规则见 Polygon：v0->(u2,v1) v1->(u1,v1) v2->(u1,v2) v3->(u2,v2)
    specs = [
        ("down", [4, 3, 7, "a"], f5, f10, f6, f11),
        ("up", [1, 2, 6, 5], f6, f11, f7, f10),
        ("west", [7, 3, 6, 2], f4, f11, f5, f12),
        ("north", ["a", 7, 2, 1], f5, f11, f6, f12),
        ("east", [4, "a", 1, 5], f6, f11, f8, f12),
        ("south", [3, 4, 5, 6], f8, f11, f9, f12),
    ]
    faces = []
    for name, order, u1, v1, u2, v2 in specs:
        pts = [v[k] for k in order]
        # 注意：anim_render 的 Texture.sample 吃的是**像素**坐标（不是归一化 UV），
        # 原版代码里那次 /textureSize 是喂 GPU 的，这里不能照抄。
        uvs = [(u2, v1), (u1, v1), (u1, v2), (u2, v2)]
        faces.append((name, pts, uvs))
    return faces


def cape_quads_vanilla(x_rot, z_rot, y_rot, texture):
    """原版参考：在**原版模型空间**里套同一条旋转链，最后按世界映射 (-x,-y,z) 输出。

    它与 `cape_quads`（KINETIC 变换）渲染出来的像素必须一致——这就是"位置/朝向与原版相同"的判据。
    """
    chain = mul(rot("x", x_rot), mul(rot("z", z_rot), rot("y", y_rot)))
    part_z = 2.0
    layer_z = 2.0
    quads = []
    for name, pts, uvs in cloak_faces():
        wp = []
        for p in pts:
            v = apply(chain, [p[0], p[1], p[2] + part_z])
            wx, wy, wz = v[0], -v[1], v[2] + layer_z   # 世界 = scale(-1,-1,1)
            wp.append((wx, wy, wz))
        e1 = [wp[1][i] - wp[0][i] for i in range(3)]
        e2 = [wp[3][i] - wp[0][i] for i in range(3)]
        n = [e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2],
             e1[0] * e2[1] - e1[1] * e2[0]]
        quads.append((wp, uvs, n, texture))
    return quads


def cape_quads(x_rot, z_rot, y_rot, texture):
    """与 Java 端一致：在骨骼空间里直接写内/外两张面（y 向上，无镜像）。

    外层用原版 south 面贴图区域（u 12..22，u 随 x 减小），内层用 north 面（u 1..11）。
    摆动角来自原版（y 向下），换算到 y 向上：x/z 取反、y 不变。
    """
    m = mul(rot("x", -x_rot), mul(rot("z", -z_rot), rot("y", y_rot)))
    bone = (0.0, 24.0, 2.0)
    half_w, height = 5.0, 16.0
    quads = []
    for inner, z_local, (u0, u1) in ((False, 1.5, (12.0, 22.0)), (True, 0.5, (1.0, 11.0))):
        u_left, u_right = (u0, u1) if inner else (u1, u0)
        corners = [(-half_w, 0.0), (half_w, 0.0), (half_w, -height), (-half_w, -height)]
        us = [u_left, u_right, u_right, u_left]
        vs = [1.0, 1.0, 17.0, 17.0]
        wp = []
        for (cx, cy) in corners:
            q = apply(m, [cx, cy, z_local])
            wp.append((-(q[0] + bone[0]), q[1] + bone[1], q[2] + bone[2]))
        e1 = [wp[1][i] - wp[0][i] for i in range(3)]
        e2 = [wp[3][i] - wp[0][i] for i in range(3)]
        n = [e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2],
             e1[0] * e2[1] - e1[1] * e2[0]]
        quads.append((wp, list(zip(us, vs)), n, texture))
    return quads


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="/tmp/cape_preview.png")
    ap.add_argument("--cols", type=int, default=4)
    args = ap.parse_args()

    bones, _, _ = AR.load_model(MODEL)
    skin = AR.Texture(SKIN)
    cape_tex = AR.Texture(CAPE)

    # 朝向判据用 analysis/cape_geometry_check.py（同一空间内的三面板对照）；
    # 这里只出图，跨模型比较像素没有意义：原版身体 24 单位、内置模型 32 单位，肩线高度不同。

    views = [
        ("背面/静止", 0.0, (0, 0, 0)),
        ("背面/跑动", 0.0, (55, 0, 0)),
        ("左侧/静止", 90.0, (0, 0, 0)),
        ("正面/静止", 180.0, (0, 0, 0)),
    ]
    imgs = []
    for label, yaw, (rx, rz, ry) in views:
        img, w, h = AR.render_pose(bones, {}, size=300, yaw=yaw, pitch=8.0,
                                   texture=skin,
                                   extra_textured_quads=cape_quads(rx, rz, ry, cape_tex))
        imgs.append((label, img, w, h))
        print(f"rendered {label}: yaw={yaw} swing=({rx},{rz},{ry})")

    # 横向拼接
    W = sum(w for _, _, w, _ in imgs)
    H = max(h for _, _, _, h in imgs)
    out = bytearray(b"\x18" * (W * H * 3))
    xoff = 0
    for _, img, w, h in imgs:
        for y in range(h):
            src = y * w * 3
            dst = (y * W + xoff) * 3
            out[dst:dst + w * 3] = img[src:src + w * 3]
        xoff += w
    write_png(args.out, W, H, out)
    print("wrote", args.out, f"{W}x{H}")


def write_png(path, w, h, rgb):
    import struct, zlib
    raw = b"".join(b"\x00" + bytes(rgb[y * w * 3:(y + 1) * w * 3]) for y in range(h))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))
    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(raw, 9))
    png += chunk(b"IEND", b"")
    open(path, "wb").write(png)


if __name__ == "__main__":
    main()
