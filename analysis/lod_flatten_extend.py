#!/usr/bin/env python3
"""评估"把抹平纹路的粗体素化推广到机匣/枪身/握把"的收益与代价。

只读、只打印，不改任何生产代码。三个部分：

1. 阈值扫描：把 stage 4 的实心度阈值从 0.63 逐级降到 0，跑完整管线（标记 → 折叠 →
   面级剔除 → 自适应取舍），报告最终 LOD 面数占完整模型的比例。这是"省多少面"。
2. 逐骨骼保真度：对当前**没有**被折叠的骨骼（2 方块以上、fill < 0.63），在同样的
   粗体素网格下算出折叠前后的体积 IoU 与三个轴投影 IoU。投影 IoU 最接近"外形看得出
   变形没有"，因为枪基本是侧视。
3. 性价比排序：把骨骼按 (省下的面数, 保真度) 排列，看"机匣/枪身/握把"这一类落在哪。

IoU 用细体素采样：把骨骼包围盒最长轴切 N 格，逐格中心点做"是否在真实几何内"的判定
（旋转方块按 GeoBuilder 的变换求逆后判定）。
"""
from __future__ import annotations

import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import anim_render as R  # noqa: E402
import gun_lod_compare as G  # noqa: E402

FIXTURES = [
    ("ak47", "ak47_geo.json"),
    ("hk416d", "hk416d_geo.json"),
    ("eos_nail", "eos_helenas_nail_geo.json"),
    ("eos_bayonet", "eos_bayonet_eternity_geo.json"),
]

VOXELS = 44  # 最长轴格数


# --------------------------------------------------------------------------- 几何

def _inv_transform(cube):
    """返回把世界点送回方块局部坐标的 4x4 矩阵；未旋转时是单位阵。"""
    rot = cube.get("rotation")
    if not rot or not any(abs(float(a)) > 1e-6 for a in rot):
        return None
    p = cube.get("pivot") or (0.0, 0.0, 0.0)
    pivot = (-float(p[0]), float(p[1]), float(p[2]))
    rx, ry, rz = -math.radians(float(rot[0])), -math.radians(float(rot[1])), math.radians(float(rot[2]))
    # R = Rz(rz)·Ry(ry)·Rx(rx)  =>  R^T = Rx(-rx)·Ry(-ry)·Rz(-rz)
    rt = R.mat_mul(R.mat_rot_x(-rx), R.mat_mul(R.mat_rot_y(-ry), R.mat_rot_z(-rz)))
    return R.mat_mul(R.mat_translate(*pivot),
                     R.mat_mul(rt, R.mat_translate(-pivot[0], -pivot[1], -pivot[2])))


def _local_box(cube, bone_inflate):
    o = [float(v) for v in (cube.get("origin") or (0.0, 0.0, 0.0))]
    s = [float(v) for v in (cube.get("size") or (1.0, 1.0, 1.0))]
    inf = float(cube["inflate"]) if cube.get("inflate") is not None else float(bone_inflate)
    ox = -(o[0] + s[0])
    return ((ox - inf, ox + s[0] + inf),
            (o[1] - inf, o[1] + s[1] + inf),
            (o[2] - inf, o[2] + s[2] + inf))


def _inside(cube, bone_inflate, inv, x, y, z):
    (x0, x1), (y0, y1), (z0, z1) = _local_box(cube, bone_inflate)
    if inv is not None:
        x, y, z = R.mat_apply(inv, (x, y, z))
    return x0 <= x <= x1 and y0 <= y <= y1 and z0 <= z <= z1


def _grid(lo, hi, n=VOXELS):
    span = [max(0.0, hi[k] - lo[k]) for k in range(3)]
    longest = max(span)
    if longest <= 0.0:
        return None
    counts = [max(1, int(round(n * s / longest))) for s in span]
    edges = []
    for k in range(3):
        c = counts[k]
        edges.append([lo[k] + span[k] * i / c for i in range(c + 1)])
    return counts, edges


def _centers(edges, counts):
    return [[(edges[k][i] + edges[k][i + 1]) / 2 for i in range(counts[k])] for k in range(3)]


def occupancy_from_cubes(cubes, bone_inflate, counts, centers, boxes=None):
    """占用网格。boxes 为 None 时按真实方块判定，否则按轴对齐盒子判定。"""
    occ = set()
    prepped = []
    if boxes is None:
        for c in cubes:
            lo, hi = G.true_aabb(c, bone_inflate)
            prepped.append((c, _inv_transform(c), lo, hi))
    for i in range(counts[0]):
        x = centers[0][i]
        for j in range(counts[1]):
            y = centers[1][j]
            for k in range(counts[2]):
                z = centers[2][k]
                hit = False
                if boxes is None:
                    for c, inv, lo, hi in prepped:
                        if x < lo[0] or x > hi[0] or y < lo[1] or y > hi[1] or z < lo[2] or z > hi[2]:
                            continue
                        if _inside(c, bone_inflate, inv, x, y, z):
                            hit = True
                            break
                else:
                    for blo, bhi in boxes:
                        if (blo[0] <= x <= bhi[0] and blo[1] <= y <= bhi[1]
                                and blo[2] <= z <= bhi[2]):
                            hit = True
                            break
                if hit:
                    occ.add((i, j, k))
    return occ


def _iou(a, b):
    if not a and not b:
        return 1.0
    return len(a & b) / len(a | b)


def _projections(occ):
    """三个轴各自的二维投影占用集合。"""
    proj = [set(), set(), set()]
    for (i, j, k) in occ:
        proj[0].add((j, k))
        proj[1].add((i, k))
        proj[2].add((i, j))
    return proj


def fidelity(cubes, bone_inflate, boxes, lo, hi):
    g = _grid(lo, hi)
    if g is None:
        return 1.0, 1.0
    counts, edges = g
    centers = _centers(edges, counts)
    a = occupancy_from_cubes(cubes, bone_inflate, counts, centers)
    b = occupancy_from_cubes(None, 0.0, counts, centers, boxes=boxes)
    vol = _iou(a, b)
    pa, pb = _projections(a), _projections(b)
    proj = min(_iou(pa[k], pb[k]) for k in range(3))
    return vol, proj


# --------------------------------------------------------------------------- 扫描

def run_pipeline(bones, bone_inflate, fill_threshold, min_metric=G.THRESHOLD):
    """完整四阶段，返回 (面数, 保留骨骼数, 折叠列表)。就地修改 bones。"""
    for b in bones:
        if b.cubes and G.is_replaced_by_functional_renderer(b.name):
            b.cubes = []
    total = sum(G.face_count(c) for b in bones for c in (b.cubes or []))
    collapsed = G.collapse_bones(bones, bone_inflate, fill_threshold=fill_threshold)
    G.cull_occluded_faces(bones, bone_inflate)
    thr = G.adaptive_threshold(bones, total, min_metric, False)
    kept = 0
    for b in bones:
        if b.cubes and G.bone_metric(b) >= thr:
            kept += 1
        elif b.cubes:
            b.cubes = []
    _c, faces, _n = G.counts(bones)
    return faces, kept, collapsed, total, thr


def main():
    print("=" * 100)
    print("### 1. stage 4 阈值扫描：最终 LOD 面数（完整管线，含面级剔除 + 自适应取舍）")
    print("=" * 100)
    ladder = [0.63, 0.60, 0.55, 0.50, 0.45, 0.40, 0.35, 0.30, 0.25, 0.20, 0.10, 0.0]
    for key, fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        bone_inflate = G.load_bone_inflate(path)
        bones0, _, _ = G.load_geo(path)
        full_f = sum(G.face_count(c) for b in bones0 for c in (b.cubes or []))
        row = []
        for t in ladder:
            bones, _, _ = G.load_geo(path)
            faces, kept, collapsed, total, thr = run_pipeline(bones, bone_inflate, t)
            row.append((t, faces, 100.0 * faces / full_f, len(collapsed), kept, thr))
        print(f"\n--- {key}  完整 {full_f} 面")
        for t, faces, pct, nc, kept, thr in row:
            print(f"    fill>={t:4.2f}   LOD {faces:5d} 面  {pct:5.1f}%   折叠 {nc:3d} 根   "
                  f"保留 {kept:3d} 根  thr={thr:6.3f}")

    print()
    print("=" * 100)
    print("### 2. 逐骨骼保真度：当前未被折叠的骨骼（fill < 0.63，方块数 >= 2）")
    print("    IoU 体积 = 折叠盒并集 与 原几何 的体素重合度；proj = 三个轴投影 IoU 的最小值")
    print("=" * 100)
    for key, fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        bone_inflate = G.load_bone_inflate(path)
        bones, _, _ = G.load_geo(path)
        for b in bones:
            if b.cubes and G.is_replaced_by_functional_renderer(b.name):
                b.cubes = []
        print(f"\n--- {key}")
        print(f"    {'bone':24s} {'fill':>6s} {'cubes':>5s} {'faces':>5s} {'->':>4s} "
              f"{'save':>6s} {'volIoU':>7s} {'projIoU':>7s}  ladder")
        rows = []
        for b in bones:
            cubes = b.cubes or []
            if len(cubes) < 2:
                continue
            inflate = float(bone_inflate.get(b.name, 0.0) or 0.0)
            fill, _bv, _v, lo, hi = G.bone_fill(b, inflate)
            if fill >= 0.63:
                continue
            total_faces = sum(G.face_count(c) for c in cubes)
            if total_faces <= 0:
                continue
            eps = G.SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
            best = None
            # 与生产代码同一条规则：从最细的档位开始，取**第一个**满足面数目标的那一档；
            # 一档都不满足就放弃折叠（不退回单个包围盒）。
            for level, (lc, sc) in enumerate(G.GRID_LADDER):
                boxes = G._grid_boxes(cubes, inflate, lo, hi, lc, sc, eps)
                if not boxes:
                    continue
                boxes = G._merge_boxes(boxes, eps)
                new_faces = sum(G._collapsed_face_count(G._collapse_uv(d))
                                for _blo, _bhi, d in boxes)
                if new_faces <= total_faces * G.COLLAPSE_FACE_TARGET:
                    best = (new_faces, boxes, (lc, sc))
                    break
            if best is None:
                continue
            new_faces, boxes, level = best
            vol, proj = fidelity(cubes, inflate, [(blo, bhi) for blo, bhi, _d in boxes], lo, hi)
            rows.append((fill, b.name, len(cubes), total_faces, new_faces, vol, proj, level))
        rows.sort(key=lambda r: -(r[3] - r[4]))
        for fill, name, nc, tf, nf, vol, proj, level in rows:
            save = 100.0 * (tf - nf) / tf if tf else 0.0
            print(f"    {name:24s} {fill:6.3f} {nc:5d} {tf:5d} {nf:4d} "
                  f"{save:5.1f}% {vol:7.3f} {proj:7.3f}  {level}")


if __name__ == "__main__":
    main()
