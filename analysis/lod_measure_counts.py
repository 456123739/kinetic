#!/usr/bin/env python3
"""打印新管线的实测计数（用于回填 WEAPONS.expect_lod 与 Java 测试期望值）。"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402

FIXTURES = ["ak47_geo.json", "hk416d_geo.json", "eos_helenas_nail_geo.json",
            "eos_bayonet_eternity_geo.json"]


def main():
    for fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        bones, _, _ = G.load_geo(path)
        full_c, full_f, _ = G.counts(bones)
        real, _, _ = G.load_geo(path)
        G.decimate_bones_only(real, 0.0)
        real_c, real_f, _ = G.counts(real)

        bones, _, _ = G.load_geo(path)
        bone_inflate = G.load_bone_inflate(path)
        markers = [b.name for b in bones if b.cubes and G.is_replaced_by_functional_renderer(b.name)]
        for b in bones:
            if b.cubes and G.is_replaced_by_functional_renderer(b.name):
                b.cubes = []
        total = sum(G.face_count(c) for b in bones for c in (b.cubes or []))
        collapsed = G.collapse_bones(bones, bone_inflate)
        culled, nulled = G.cull_occluded_faces(bones, bone_inflate)
        thr = G.adaptive_threshold(bones, total, G.THRESHOLD, False)
        kept = [b.name for b in bones if b.cubes and G.bone_metric(b) >= thr]
        for b in bones:
            if b.cubes and b.name not in kept:
                b.cubes = []
        lod_c, lod_f, lod_b = G.counts(bones)
        print(f"{fixture:34s} full {full_c:5d}/{full_f:5d}  real {real_c:5d}/{real_f:5d}  "
              f"LOD {lod_c:5d}/{lod_f:5d}  kept={100.0*lod_f/full_f:5.1f}%  "
              f"thr={thr:6.3f}  collapsed={len(collapsed):3d}  keptBones={len(kept):3d}  "
              f"markers={len(markers)}")


if __name__ == "__main__":
    main()
