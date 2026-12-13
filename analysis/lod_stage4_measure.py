#!/usr/bin/env python3
"""常量标定报告：stage 4 的实心度分布 + stage 2 的自适应阈值。

直接调用 gun_lod_compare 里的实现，保证与 Java / 渲染脚本用的是同一套公式。
只读、只打印。
"""
from __future__ import annotations

import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402

FIXTURES = ["ak47_geo.json", "hk416d_geo.json", "eos_helenas_nail_geo.json",
            "eos_bayonet_eternity_geo.json"]


def percentile(values, p):
    return G._percentile(values, p)


def main():
    all_fills = []
    print("### stage 4：每根 >=2 方块骨骼的实心度（fill = 方块体积和 / 真实包围盒体积）")
    for fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        bones, _, _ = G.load_geo(path)
        bone_inflate = G.load_bone_inflate(path)
        rows = []
        for b in bones:
            if len(b.cubes or []) < 2:
                continue
            fill, bbox_vol, vol, _lo, _hi = G.bone_fill(
                b, float(bone_inflate.get(b.name, 0.0) or 0.0))
            rows.append((fill, b.name, len(b.cubes),
                         sum(G.face_count(c) for c in b.cubes)))
            all_fills.append(fill)
        rows.sort()
        print("=" * 96)
        print(f"### {fixture}  骨骼(>=2方块)={len(rows)}")
        for fill, name, cubes, faces in rows:
            low = name.lower()
            tag = "RAIL" if "rail" in low else ("MAG" if "mag" in low else "")
            mark = "  <== COLLAPSED" if fill >= G.FILL_THRESHOLD else ""
            print(f"   fill={fill:7.3f} {name:26s} cubes={cubes:4d} faces={faces:4d} "
                  f"{tag}{mark}")

    print("=" * 96)
    print(f"### 全体分布（{len(all_fills)} 根骨骼），FILL_THRESHOLD = {G.FILL_THRESHOLD}")
    for p in (0.0, 0.25, 0.5, 0.75, 0.9, 1.0):
        print(f"   p{int(p*100):3d} = {percentile(all_fills, p):.3f}")
    below = [v for v in all_fills if v < G.FILL_THRESHOLD]
    above = [v for v in all_fills if v >= G.FILL_THRESHOLD]
    print(f"   阈值下侧最近的邻居: {max(below):.3f}   "
          f"上侧最近的邻居: {min(above):.3f}   "
          f"两侧余量: {G.FILL_THRESHOLD - max(below):.3f} / {min(above) - G.FILL_THRESHOLD:.3f}")

    print()
    print("### stage 2：自适应阈值（max(下限, min(0.55×p95, 面数预算))）")
    for fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        bones, _, _ = G.load_geo(path)
        bone_inflate = G.load_bone_inflate(path)
        for b in bones:
            if b.cubes and G.is_replaced_by_functional_renderer(b.name):
                b.cubes = []
        total = sum(G.face_count(c) for b in bones for c in (b.cubes or []))
        # 阈值是在"折叠 + 面级剔除之后"的模型上算的，必须按同样的顺序。
        G.collapse_bones(bones, bone_inflate)
        G.cull_occluded_faces(bones, bone_inflate)
        metrics = [G.bone_metric(b) for b in bones if b.cubes]
        thr = G.adaptive_threshold(bones, total, G.THRESHOLD, False)
        print(f"   {fixture:34s} p95={percentile(metrics, 0.95):7.3f}  "
              f"0.55×p95={G.RELATIVE_FRACTION * percentile(metrics, 0.95):7.3f}  "
              f"-> threshold={thr:7.3f}")


if __name__ == "__main__":
    main()
