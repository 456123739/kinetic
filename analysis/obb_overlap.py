#!/usr/bin/env python3
"""骨骼甲/乙之间"真实"的立方体相交检测（OBB-OBB SAT），用来判断有没有大面积穿模。

prone_pose 的 AABB 粗判会把旋转过的立方体放大成很大的包围盒，几乎必然"重叠"，
不能用来判断穿模。这里把每个立方体当成带朝向的盒子，用分离轴定理逐对判相交，
并给出交叠体积的粗略估计。
"""
from __future__ import annotations
import os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import anim_render as R
import prone_pose as P


def obb_of(bone, matrix, cube):
    ox, oy, oz = [float(v) for v in cube["origin"]]
    sx, sy, sz = [float(v) for v in cube.get("size", (0, 0, 0))]
    inflate = float(cube.get("inflate", 0.0))
    # GeoBuilder 把立方体沿 X 镜像：x0 = -(ox+sx)
    x0, y0, z0 = -(ox + sx + inflate), oy - inflate, oz - inflate
    x1, y1, z1 = -(ox - inflate), oy + sy + inflate, oz + sz + inflate
    center_local = ((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2)
    half = ((x1 - x0) / 2, (y1 - y0) / 2, (z1 - z0) / 2)
    center = R.mat_apply(matrix, center_local)
    axes = [R.mat_apply_dir(matrix, v) for v in ((1, 0, 0), (0, 1, 0), (0, 0, 1))]
    axes = [tuple(c / (sum(x * x for x in a) ** 0.5 or 1.0) for c in a) for a in axes]
    return center, axes, half


def boxes(bones, world, names):
    out = []
    for b in bones:
        if b.name not in names:
            continue
        m = world.get(b.name)
        if m is None:
            continue
        for cube in b.cubes:
            out.append((b.name, obb_of(b, m, cube)))
    return out


def separated(box_a, box_b, eps=0.05):
    (ca, axa, ha), (cb, axb, hb) = box_a, box_b
    d = [cb[i] - ca[i] for i in range(3)]
    for axis in _axes(box_a, box_b):
        proj_d = abs(sum(d[i] * axis[i] for i in range(3)))
        ra = sum(ha[i] * abs(sum(axa[i][k] * axis[k] for k in range(3))) for i in range(3))
        rb = sum(hb[i] * abs(sum(axb[i][k] * axis[k] for k in range(3))) for i in range(3))
        if proj_d > ra + rb - eps:
            return True
    return False


def _axes(box_a, box_b):
    """两组盒子轴 + 两两叉积，作为 SAT 的候选分离轴。"""
    (ca, axa, ha), (cb, axb, hb) = box_a, box_b
    axes = list(axa) + list(axb)
    for i in range(3):
        for j in range(3):
            a, b = axa[i], axb[j]
            cross = (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
            ln = sum(c * c for c in cross) ** 0.5
            if ln > 1e-4:
                axes.append(tuple(c / ln for c in cross))
    return axes


def penetration(box_a, box_b):
    """真实穿透深度：在 SAT 的各个候选轴上取"投影重叠量"的最小值。

    早先的版本用的是世界轴投影，对旋转过的立方体会明显夸大（曾把浅接触报成 3.5 单位）。
    """
    (ca, axa, ha), (cb, axb, hb) = box_a, box_b
    d = [cb[i] - ca[i] for i in range(3)]
    best = float("inf")
    for axis in _axes(box_a, box_b):
        proj_d = abs(sum(d[i] * axis[i] for i in range(3)))
        ra = sum(ha[i] * abs(sum(axa[i][k] * axis[k] for k in range(3))) for i in range(3))
        rb = sum(hb[i] * abs(sum(axb[i][k] * axis[k] for k in range(3))) for i in range(3))
        overlap = ra + rb - proj_d
        if overlap <= 0:
            return 0.0
        best = min(best, overlap)
    return best if best != float("inf") else 0.0


def report(bones, world, group_a, group_b):
    a = boxes(bones, world, group_a)
    b = boxes(bones, world, group_b)
    hits = []
    for na, ba in a:
        for nb, bb in b:
            if not separated(ba, bb):
                hits.append((penetration(ba, bb), na, nb))
    hits.sort(reverse=True)
    return hits[:5]
