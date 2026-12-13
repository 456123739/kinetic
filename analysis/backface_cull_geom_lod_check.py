#!/usr/bin/env python3
"""Item 2a 验证（LOD 版）：对 GunLodHandle 真正渲染的减面模型做背面裁剪像素对比。

与 backface_cull_geom_check 相同的几何外法线判据，只是几何换成 LOD 管线的输出。
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402
import cull_saving_measure as M  # noqa: E402
from backface_cull_geom_check import (build_triangles_with_outward, back_facing,
                                      fg_set, components, FIXTURES)  # noqa: E402

OUT_DIR = os.path.join(HERE, "out")


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    all_identical = True
    for fixture in FIXTURES:
        key = fixture.replace("_geo.json", "")
        path = os.path.join(G.TACZ_DIR, fixture)
        bones = M.build_lod(path)
        tris, outward, verts = build_triangles_with_outward(bones)
        camera = G.Camera(verts, G.W, G.H, G.YAW, G.PITCH, G.MARGIN)
        eye = camera.eye
        kept = [t for t, o in zip(tris, outward) if not back_facing(t, o, eye)]

        rgb_nc, w, h, _ = G.render(tris, camera, edges=False)
        rgb_c, _, _, _ = G.render(kept, camera, edges=False)
        fg_nc, fg_c = fg_set(rgb_nc), fg_set(rgb_c)
        lost = len(fg_nc - fg_c)
        gained = len(fg_c - fg_nc)
        diff_bytes = sum(1 for i in range(len(rgb_nc)) if rgb_nc[i] != rgb_c[i])
        mask = bytearray(w * h)
        for i in range(w * h):
            j = i * 3
            if (rgb_nc[j], rgb_nc[j + 1], rgb_nc[j + 2]) != (rgb_c[j], rgb_c[j + 1], rgb_c[j + 2]):
                mask[i] = 1
        sizes = components(mask, w, h)

        print(f"[LOD {key}] quads={len(tris)//2} culled_quads={len(tris)-len(kept)} "
              f"({100.0*(len(tris)-len(kept))/max(1,len(tris)):.1f}%) | "
              f"fill_diff_bytes={diff_bytes} fg_lost={lost} fg_gained={gained} "
              f"(fg {len(fg_nc)} -> {len(fg_c)}) | max_region={sizes[0] if sizes else 0}")
        if diff_bytes:
            all_identical = False
            p = os.path.join(OUT_DIR, f"cull_loddiff_{key}.png")
            out = bytearray(len(mask) * 3)
            for i, v in enumerate(mask):
                if v:
                    out[i * 3] = out[i * 3 + 1] = out[i * 3 + 2] = 255
            G.R.write_png(p, out, w, h)
            print(f"        wrote {p}")

    print("=" * 70)
    print(f"LOD PIXEL-IDENTICAL (geometric outward cull, filled) on all fixtures: {all_identical}")
    return 0 if all_identical else 1


if __name__ == "__main__":
    sys.exit(main())
