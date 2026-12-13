#!/usr/bin/env python3
"""披风变换的几何核对 + 可视化审查图。

背景：披风层把原版 `PlayerModel.renderCloak` 画进 KINETIC 的骨骼空间，两套空间的
**y 方向相反、x 还差一次镜像**（原版模型 y 向下，且渲染时整体 scale(-1,-1,1)；
KINETIC 的基岩空间 y 向上，并在 GeoBuilder 里做 (-x, y, z)）。少了换算就会
"整块上下颠倒、左右反、摆动方向也反"——这正是实机报上来的现象。

本脚本不依赖游戏客户端：它把原版披风盒（10x16x1，texOffs 0,0）的八个角按
"原版空间 -> KINETIC 空间"的候选变换走一遍，打印关键点坐标，并渲染三视图
（背面 / 侧面 / 正面）以便肉眼确认上下、左右与摆动方向。

用法：python3 analysis/cape_geometry_check.py --out /tmp/cape_check.png
"""
from __future__ import annotations

import argparse
import math
import struct
import zlib

# 原版 cloak 盒：x∈[-5,5], y∈[0,16]（y 向下）, z∈[-1,0]；部件自身偏移 (0,0,2)
CAPE_W, CAPE_H = 10, 16
PART_Z = 2.0
LAYER_Z = 0.125 * 16  # 原版 CapeLayer 的 translate(0,0,0.125)，换成模型单位


def rot_x(deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return [[1, 0, 0], [0, c, -s], [0, s, c]]


def rot_y(deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return [[c, 0, s], [0, 1, 0], [-s, 0, c]]


def rot_z(deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return [[c, -s, 0], [s, c, 0], [0, 0, 1]]


def mul3(a, b):
    return [[sum(a[r][k] * b[k][c] for k in range(3)) for c in range(3)] for r in range(3)]


def apply3(m, v):
    return [sum(m[r][k] * v[k] for k in range(3)) for r in range(3)]


def chain(x_rot, z_rot, y_rot, convert):
    """原版 CapeLayer 的旋转链，可选在**最外层**插入空间换算。"""
    m = rot_y(y_rot)
    m = mul3(rot_z(z_rot), m)
    m = mul3(rot_x(x_rot), m)
    if convert:
        # KINETIC 空间相对原版：y 相反（原版 y 向下、渲染时 scale(-1,-1,1)），x/z 相同。
        # 判据来自同一模型里成对的身体部位：原版 rightLeg 在模型 x=+1.9 落到世界 -1.9，
        # KINETIC 的 RightLeg 在模型 x=+1.9 也落到世界 -1.9 —— 所以 x **不需要**翻身。
        m = mul3([[1, 0, 0], [0, -1, 0], [0, 0, 1]], m)
    return m


def cape_corners(x_rot, z_rot, y_rot, convert):
    """返回原版空间 8 个角在当前变换下、相对披风骨骼的 KINETIC 坐标（模型单位）。"""
    m = chain(x_rot, z_rot, y_rot, convert)
    out = {}
    for lx in (-CAPE_W / 2, CAPE_W / 2):
        for ly in (0.0, CAPE_H):
            for lz in (PART_Z - 1.0, PART_Z):
                p = [lx, ly, lz + (LAYER_Z if convert else 0.0)]
                q = apply3(m, p)
                out[(lx, ly, lz)] = q
    return out


def report(name, convert):
    print(f"--- {name} (convert={convert})")
    rest = cape_corners(0, 0, 0, convert)
    top = [v for k, v in rest.items() if k[1] == 0.0]
    bottom = [v for k, v in rest.items() if k[1] == CAPE_H]
    print("  上边缘 y = %.2f（应为 0，即两肩高度）" % (sum(v[1] for v in top) / len(top)))
    print("  下边缘 y = %.2f（应为 -16，即垂到腰下）" % (sum(v[1] for v in bottom) / len(bottom)))
    print("  z 范围 = %.2f .. %.2f（应全为正=身后）"
          % (min(v[2] for v in rest.values()), max(v[2] for v in rest.values())))
    plus_x = rest[(CAPE_W / 2, 0.0, PART_Z)]
    print("  原版 +x 角 -> x = %.2f（应保持 +5：x 不参与换算）" % plus_x[0])
    run = cape_corners(70, 0, 0, convert)
    run_bottom_z = sum(v[2] for k, v in run.items() if k[1] == CAPE_H) / 4
    print("  xRot=70° 时下边缘 z = %.2f（应为正=向后飘）" % run_bottom_z)


# ---------------------------------------------------------------- 画图

VIEW_YAW = math.radians(0)   # 从 +z 方向看：玩家背面正对镜头


def to_world(convert, x_rot=0.0, z_rot=0.0, y_rot=0.0):
    """把原版 cloak 盒的角点映射到**世界**坐标（模型单位），用于对照。"""
    m = chain(x_rot, z_rot, y_rot, convert)
    pts = {}
    for sx in (-1, 1):
        for ly in (0.0, CAPE_H):
            for lz in (PART_Z - 1.0, PART_Z):
                local = [sx * CAPE_W / 2, ly, lz + LAYER_Z]
                pts[(sx, ly, lz)] = apply3(m, local)
    return pts


def panels():
    """(标签, 角点映射)：原版参考 / 当前实现 / 修复后。"""
    # 原版：模型空间 V 经渲染矩阵 scale(-1,-1,1) 落到世界
    def vanilla(x_rot=0.0, z_rot=0.0, y_rot=0.0):
        m = chain(x_rot, z_rot, y_rot, False)
        out = {}
        for sx in (-1, 1):
            for ly in (0.0, CAPE_H):
                for lz in (PART_Z - 1.0, PART_Z):
                    v = apply3(m, [sx * CAPE_W / 2, ly, lz + LAYER_Z])
                    out[(sx, ly, lz)] = [v[0], -v[1], v[2]]   # 世界 = (-x,-y,z)
        return out
    return [
        ("vanilla", vanilla()),
        ("current", to_world(False)),
        ("fixed", to_world(True)),
    ]


def project(p, size=260, scale=6.0):
    x, y, z = p
    return (size / 2 + x * scale, size / 2 - (y + 8) * scale)


def draw_quad(img, W, H, ox, quad_pts, rgb):
    ys = [p[1] for p in quad_pts]
    for yy in range(int(min(ys)), int(max(ys)) + 1):
        xs = []
        n = len(quad_pts)
        for i in range(n):
            x1, y1 = quad_pts[i]
            x2, y2 = quad_pts[(i + 1) % n]
            if (y1 <= yy < y2) or (y2 <= yy < y1):
                t = (yy - y1) / (y2 - y1)
                xs.append(x1 + t * (x2 - x1))
        if len(xs) < 2:
            continue
        for xx in range(int(min(xs)), int(max(xs)) + 1):
            px = ox + xx
            if 0 <= px < W and 0 <= yy < H:
                o = (yy * W + px) * 3
                img[o:o + 3] = bytes(rgb)


def dot(img, W, H, ox, sx, sy, rgb, r=4):
    for dy in range(-r, r + 1):
        for dx in range(-r, r + 1):
            px, py = ox + int(sx) + dx, int(sy) + dy
            if 0 <= px < W and 0 <= py < H:
                o = (py * W + px) * 3
                img[o:o + 3] = bytes(rgb)


def write_png(path, w, h, rgb):
    raw = b"".join(b"\x00" + bytes(rgb[y * w * 3:(y + 1) * w * 3]) for y in range(h))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(raw, 9))
    png += chunk(b"IEND", b"")
    open(path, "wb").write(png)


def render(path, swing=0.0):
    size = 260
    items = panels()
    W, H = size * len(items), size
    img = bytearray(b"\x20" * (W * H * 3))
    # 四个角点的颜色标记：与原版纹理里的四个象限一一对应
    marks = {
        (-1, 0.0, PART_Z): (40, 220, 40),      # 左上（x-, 顶）
        (1, 0.0, PART_Z): (240, 220, 40),      # 右上（x+, 顶）
        (-1, CAPE_H, PART_Z): (40, 200, 240),  # 左下
        (1, CAPE_H, PART_Z): (240, 40, 240),   # 右下
    }
    for i, (label, pts) in enumerate(items):
        ox = i * size
        quad = [project(pts[(-1, 0.0, PART_Z)])[0:2],
                project(pts[(1, 0.0, PART_Z)])[0:2],
                project(pts[(1, CAPE_H, PART_Z)])[0:2],
                project(pts[(-1, CAPE_H, PART_Z)])[0:2]]
        draw_quad(img, W, H, ox, quad, (200, 90, 90))
        for key, rgb in marks.items():
            sx, sy = project(pts[key])
            dot(img, W, H, ox, sx, sy, rgb)
    write_png(path, W, H, img)
    print("wrote", path, "| panels:", ", ".join(l for l, _ in items))


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="/tmp/cape_compare.png")
    args = ap.parse_args()
    report("当前实现（无换算）", False)
    report("修复方案：y 翻转 + layerZ", True)
    render(args.out)
