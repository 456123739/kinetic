#!/usr/bin/env python3
""""按外形保真度取舍" vs "按实心度取舍"的端到端对比。

实心度（fill）是当前 stage 4 的准入条件。本脚本把准入条件换成**实测的轮廓保真度**
（细体素采样下三个轴投影 IoU 的最小值），跑完整管线，比较两者省下的面数与放行的零件。

只读、只打印。
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402
import lod_flatten_extend as F  # noqa: E402

FIXTURES = F.FIXTURES


def candidate(bone, inflate):
    """生产规则下这根骨骼会被折叠成什么；返回 (新面数, 盒子, 档位, lo, hi, 原面数) 或 None。"""
    cubes = bone.cubes or []
    if len(cubes) < 2:
        return None
    fill, _bv, _v, lo, hi = G.bone_fill(bone, inflate)
    total_faces = sum(G.face_count(c) for c in cubes)
    if total_faces <= 0:
        return None
    eps = G.SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
    for lc, sc in G.GRID_LADDER:
        boxes = G._grid_boxes(cubes, inflate, lo, hi, lc, sc, eps)
        if not boxes:
            continue
        boxes = G._merge_boxes(boxes, eps)
        new_faces = sum(G._collapsed_face_count(G._collapse_uv(d))
                        for _blo, _bhi, d in boxes)
        if new_faces <= total_faces * G.COLLAPSE_FACE_TARGET:
            return new_faces, boxes, (lc, sc), lo, hi, total_faces, fill
    return None


def run_gated(bones, bone_inflate, gate):
    """gate(bone, fill, total_faces, new_faces, proj_iou) -> bool。就地修改。"""
    for b in bones:
        if b.cubes and G.is_replaced_by_functional_renderer(b.name):
            b.cubes = []
    total = sum(G.face_count(c) for b in bones for c in (b.cubes or []))
    collapsed = []
    for b in bones:
        inflate = float(bone_inflate.get(b.name, 0.0) or 0.0)
        cand = candidate(b, inflate)
        if cand is None:
            continue
        new_faces, boxes, level, lo, hi, total_faces, fill = cand
        if fill >= G.FILL_THRESHOLD:
            ok = True
        else:
            vol, proj = F.fidelity(b.cubes, inflate,
                                   [(blo, bhi) for blo, bhi, _d in boxes], lo, hi)
            ok = gate(b.name, fill, total_faces, new_faces, proj, vol)
        if not ok:
            continue
        b.cubes = [G._box_cube(blo, bhi, d) for blo, bhi, d in boxes]
        collapsed.append((b.name, total_faces, new_faces, fill, level))
    G.cull_occluded_faces(bones, bone_inflate)
    thr = G.adaptive_threshold(bones, total, G.THRESHOLD, False)
    kept = 0
    for b in bones:
        if b.cubes and G.bone_metric(b) >= thr:
            kept += 1
        elif b.cubes:
            b.cubes = []
    _c, faces, _n = G.counts(bones)
    return faces, kept, collapsed, total, thr


def main():
    print("=" * 104)
    print("### 端到端：把 stage 4 的准入条件从 fill>=0.63 换成实测轮廓保真度 projIoU>=Q")
    print("=" * 104)
    print(f"{'gun':12s} {'full':>5s} {'fill.63':>8s} " +
          " ".join(f"{'Q=%.2f' % q:>8s}" for q in (0.90, 0.85, 0.80, 0.75, 0.70, 0.60)) +
          f" {'all':>8s}")
    for key, fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        bone_inflate = G.load_bone_inflate(path)
        bones0, _, _ = G.load_geo(path)
        full_f = sum(G.face_count(c) for b in bones0 for c in (b.cubes or []))

        def baseline(bones):
            for b in bones:
                if b.cubes and G.is_replaced_by_functional_renderer(b.name):
                    b.cubes = []
            total = sum(G.face_count(c) for b in bones for c in (b.cubes or []))
            G.collapse_bones(bones, bone_inflate)
            G.cull_occluded_faces(bones, bone_inflate)
            thr = G.adaptive_threshold(bones, total, G.THRESHOLD, False)
            for b in bones:
                if b.cubes and G.bone_metric(b) < thr:
                    b.cubes = []
            _c, faces, _n = G.counts(bones)
            return faces

        bones, _, _ = G.load_geo(path)
        base_f = baseline(bones)
        cells = [f"{base_f:5d}({100.0*base_f/full_f:4.1f}%)"]
        for q in (0.90, 0.85, 0.80, 0.75, 0.70, 0.60):
            bones, _, _ = G.load_geo(path)
            faces, kept, collapsed, total, thr = run_gated(
                bones, bone_inflate, lambda n, f, tf, nf, p, v, q=q: p >= q)
            cells.append(f"{faces:5d}({100.0*faces/full_f:4.1f}%)")
        bones, _, _ = G.load_geo(path)
        faces, kept, collapsed, total, thr = run_gated(
            bones, bone_inflate, lambda n, f, tf, nf, p, v: True)
        cells.append(f"{faces:5d}({100.0*faces/full_f:4.1f}%)")
        print(f"{key:12s} {full_f:5d} " + " ".join(f"{c:>12s}" for c in cells))

    print()
    print("=" * 104)
    print("### 各门槛下新放行的零件（fill<0.63 且 projIoU>=Q），按省下的面数排序")
    print("=" * 104)
    for q in (0.90, 0.85, 0.80, 0.75):
        print(f"\n--- Q = {q:.2f}")
        for key, fixture in FIXTURES:
            path = os.path.join(G.TACZ_DIR, fixture)
            bone_inflate = G.load_bone_inflate(path)
            bones, _, _ = G.load_geo(path)
            for b in bones:
                if b.cubes and G.is_replaced_by_functional_renderer(b.name):
                    b.cubes = []
            rows = []
            for b in bones:
                inflate = float(bone_inflate.get(b.name, 0.0) or 0.0)
                cand = candidate(b, inflate)
                if cand is None:
                    continue
                new_faces, boxes, level, lo, hi, total_faces, fill = cand
                if fill >= G.FILL_THRESHOLD:
                    continue
                vol, proj = F.fidelity(b.cubes, inflate,
                                       [(blo, bhi) for blo, bhi, _d in boxes], lo, hi)
                if proj >= q:
                    rows.append((total_faces - new_faces, b.name, total_faces, new_faces,
                                 fill, proj, vol, level))
            rows.sort(reverse=True)
            saved = sum(r[0] for r in rows)
            print(f"  {key:12s} 放行 {len(rows):2d} 根，省 {saved:4d} 面: " +
                  ", ".join(f"{r[1]}({r[2]}->{r[3]},fill{r[4]:.2f},p{r[5]:.2f})"
                            for r in rows[:8]))


if __name__ == "__main__":
    main()
