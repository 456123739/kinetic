#!/usr/bin/env python3
"""测试用的长刀（手持件）：按游戏内的挂载方式挂到 RightHandLocator 上。

游戏里的链路见 `CustomPlayerItemInHandLayer.renderArmWithItem`：
    locatorPos.translate(0, -0.0625, -0.1);
    locatorPos.mulPose(Axis.XP.rotationDegrees(-90.0F));
    itemInHandRenderer.renderItem(..., displayContext = THIRD_PERSON_RIGHT_HAND, ...)

`renderItem` 再套一层物品模型自己的 display 变换。长刀用的是原版 `item/handheld` 那一套：
    thirdperson_righthand: rotation [0, -90, 55], translation [0, 4, 0.5], scale 0.85

坐标单位：我们的渲染全程用**模型像素**（16 = 1 格）。所以：
    · `-0.0625` 格 = -1 px，`-0.1` 格 = -1.6 px；
    · 物品 display 的 translation 本来就是 1/16 格的整数倍（[0,4,0.5] 即 0 / 0.25 / 0.031 格），
      直接当像素用即可。

刀身几何（物品局部，原点在刀柄底部、+Y 指向刀尖，与生成的物品模型一致）：

        y=19 ┐  ▲ 刀尖
             │  █
        y= 4 ┤  █ 刀身（2 px 宽、1 px 厚）
        y= 3 ┤ ███ 刀镡
        y=-5 ┘  █  刀柄

这是"长刀"而不是短剑：刃长 15 px（原版剑约 11 px），宽度只有 2 px，刀镡窄。

用法（渲染某一段动画的若干帧，刀会出现在手里）：
  python3 analysis/prone_sword_view.py --pose analysis/prone/swing.json --at "0.10 0.20" --out /tmp/a.png
"""
from __future__ import annotations

import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_pose as P

# ---- 手持挂点（与 CustomPlayerItemInHandLayer 一致，单位换成 px）----
HAND_TRA = (0.0, -1.0, -1.6)          # (0, -0.0625, -0.1) 格

# 刀身相对手的朝向（绕 Z→Y→X 依次施加）。
# 取"绕 Z 转 180°"= 把物品的 +Y 翻到手的 **局部 −Y**。实测 RightHand 的局部 −Y 与前臂延长线
# 只差 5.7°，所以刀身正好落在小臂的延长线上——用户要的就是这个。
#
# 不能简单让刀沿前臂延长：实测 `hold_mainhand:sword` 这一帧的前臂方向是 (−0.18, −0.98, −0.10)
# ——几乎垂直向下，刀顺着手臂就必然戳进地里（实测刀尖 y = −11.4，在地面以下 12 格）。
# 所以按"握刀"的物理取向解一个固定旋转：约束是**刀尖比手高、比手靠前**，
# 在 6×6×6 的欧拉网格里筛出 301 个解，取刀尖 (3.6, 16.0, −12.7)（比手高 11.3、靠前 11.3）这一支。
# 这只是审查用的近似：真正的朝向由物品模型自己的 display 变换决定。
GRIP_ROT = (0.0, 0.0, 180.0)
SCALE = 1.0

# ---- 刀的各段：(y0, y1, 半宽, 半厚, 颜色) ----
PARTS = [
    (-4.0, 0.0, 0.75, 0.5, (58, 40, 30)),      # 刀柄（深褐）
    (0.0, 1.0, 1.8, 0.7, (196, 158, 62)),      # 刀镡（黄铜）
    (1.0, 16.0, 1.0, 0.4, (214, 220, 230)),    # 刀身（亮钢）
    (14.6, 16.0, 1.0, 0.4, (246, 249, 255)),   # 刀尖（更亮）
]


def _box(y0, y1, hx, hz, col):
    """物品局部坐标里的一个长方体，返回 6 个面（每面 4 顶点）。"""
    pts = {}
    for x in (-hx, hx):
        for y in (y0, y1):
            for z in (-hz, hz):
                pts[(x, y, z)] = (x, y, z)
    def q(a, b, c, d):
        return [pts[a], pts[b], pts[c], pts[d]]
    lo, hi = -hx, hx
    zlo, zhi = -hz, hz
    faces = [
        q((lo, y0, zlo), (hi, y0, zlo), (hi, y1, zlo), (lo, y1, zlo)),
        q((hi, y0, zhi), (lo, y0, zhi), (lo, y1, zhi), (hi, y1, zhi)),
        q((lo, y0, zhi), (hi, y0, zhi), (hi, y0, zlo), (lo, y0, zlo)),
        q((lo, y1, zlo), (hi, y1, zlo), (hi, y1, zhi), (lo, y1, zhi)),
        q((lo, y0, zlo), (lo, y0, zhi), (lo, y1, zhi), (lo, y1, zlo)),
        q((hi, y0, zhi), (hi, y0, zlo), (hi, y1, zlo), (hi, y1, zhi)),
    ]
    return [(f, col) for f in faces]


def item_quads():
    out = []
    for y0, y1, hx, hz, col in PARTS:
        out.extend(_box(y0, y1, hx, hz, col))
    return out


def hand_matrix(world, bones, bone="RightHandLocator"):
    """以挂点**枢轴**为原点的世界矩阵（模型 px）。

    注意：`world[bone]` 的平移分量不是枢轴位置——骨骼的局部矩阵是
    ``T(p)·R·T(-p)``，所以要用 ``pivot_world`` 取枢轴点，再从同一个矩阵里取出旋转。
    """
    loc = P.pivot_world(world, bones, bone)
    if loc is None:
        raise SystemExit(f"模型里没有 {bone}")
    m = world[bone]
    rot = [m[0], m[1], m[2], 0.0,
           m[4], m[5], m[6], 0.0,
           m[8], m[9], m[10], 0.0,
           0.0, 0.0, 0.0, 1.0]
    return R.mat_mul(R.mat_translate(*loc), rot)


def transform(world, bones, bone="RightHandLocator"):
    """挂点枢轴 → 挂点旋转 → 手内偏移 → 刀身朝向。"""
    m = hand_matrix(world, bones, bone)
    m = R.mat_mul(m, R.mat_translate(*HAND_TRA))
    m = R.mat_mul(m, R.mat_rot_z(math.radians(GRIP_ROT[2])))
    m = R.mat_mul(m, R.mat_rot_y(math.radians(GRIP_ROT[1])))
    m = R.mat_mul(m, R.mat_rot_x(math.radians(GRIP_ROT[0])))
    m = R.mat_mul(m, R.mat_scale(SCALE, SCALE, SCALE))
    return m


def world_quads(world, bones, bone="RightHandLocator"):
    """刀在世界坐标里的四边形列表，交给 render_fixed(extras=...)。"""
    m = transform(world, bones, bone)
    out = []
    for quad, col in item_quads():
        out.append(([R.mat_apply(m, p) for p in quad], col))
    return out


def tip_world(world, bones, bone="RightHandLocator"):
    """刀尖的世界坐标，用来判断有没有戳进地里。"""
    m = transform(world, bones, bone)
    return R.mat_apply(m, (0.0, 16.0, 0.0))


if __name__ == "__main__":
    import argparse
    import prone_author as A
    import prone_probe as PR

    ap = argparse.ArgumentParser()
    ap.add_argument("--pose", required=True)
    ap.add_argument("--at", default="0.0")
    ap.add_argument("--size", type=int, default=560)
    ap.add_argument("--yaw", type=float, default=105.0)
    ap.add_argument("--pitch", type=float, default=16.0)
    ap.add_argument("--zoom", type=float, default=1.4)
    ap.add_argument("--cx", type=float, default=1.5)
    ap.add_argument("--cy", type=float, default=8.0)
    ap.add_argument("--cz", type=float, default=0.0)
    ap.add_argument("--texture", default=None)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    tex = R.Texture(args.texture) if args.texture else None
    pose_file = A.load_pose(args.pose)
    cells = []
    for spec in args.at.replace(",", " ").split():
        t = float(spec)
        bones, _p, world = PR.build_at(pose_file, t)
        rgb, w, h = P.render_fixed(bones, world, size=args.size, yaw=args.yaw,
                                   pitch=args.pitch, dist=300, zoom=args.zoom,
                                   center=(args.cx, args.cy, args.cz), texture=tex,
                                   extras=world_quads(world, bones))
        cells.append((rgb, w, h))
        print(f"t={t:5.3f} 刀尖 {P.fmt(tip_world(world, bones))}")
    rgb, w, h = R.compose([cells], args.size, args.size)
    R.write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h})")
