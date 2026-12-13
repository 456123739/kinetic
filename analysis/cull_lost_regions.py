#!/usr/bin/env python3
"""把「背面剔除后消失的像素」按连通域大小分类，区分真实几何缺失与亚像素噪声。

只渲染填充（不加诊断描边），逐 fixture 输出：
  lost 像素总数 / 最大连通域 / >=4px 的连通域数量
真实单面几何会给出成片的连通域；纯亚像素抖动只会给 1px 的碎点。
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402
import backface_cull_check as C  # noqa: E402

OUT_DIR = os.path.join(HERE, "out")


def lost_mask_components(rgb_nc, rgb_c, w, h):
    mask = bytearray(w * h)
    for i in range(w * h):
        j = i * 3
        a = (rgb_nc[j], rgb_nc[j + 1], rgb_nc[j + 2])
        b = (rgb_c[j], rgb_c[j + 1], rgb_c[j + 2])
        if a != b:
            mask[i] = 1
    seen = bytearray(w * h)
    sizes = []
    for start in range(w * h):
        if not mask[start] or seen[start]:
            continue
        stack = [start]
        seen[start] = 1
        size = 0
        while stack:
            cur = stack.pop()
            size += 1
            x, y = cur % w, cur // w
            for nx, ny in ((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)):
                if 0 <= nx < w and 0 <= ny < h:
                    n = ny * w + nx
                    if mask[n] and not seen[n]:
                        seen[n] = 1
                        stack.append(n)
        sizes.append(size)
    sizes.sort(reverse=True)
    return sizes, mask


def main():
    for fixture in C.FIXTURES:
        key = fixture.replace("_geo.json", "")
        path = os.path.join(G.TACZ_DIR, fixture)
        bones, _, _ = G.load_geo(path)
        tris, verts = G.build_triangles(bones)
        camera = G.Camera(verts, G.W, G.H, G.YAW, G.PITCH, G.MARGIN)
        rgb_nc, w, h, _ = G.render(tris, camera, edges=False)
        kept = [t for t in tris if not C.back_facing_normal(t, camera.eye)]
        rgb_c, _, _, _ = G.render(kept, camera, edges=False)

        sizes, mask = lost_mask_components(rgb_nc, rgb_c, w, h)
        big = [s for s in sizes if s >= 4]
        huge = [s for s in sizes if s >= 25]
        print(f"[{key}] lost_px={len(sizes)} components={len(sizes)} "
              f">=4px:{len(big)} (sum {sum(big)}) >=25px:{len(huge)} (sum {sum(huge)}) "
              f"max={sizes[0] if sizes else 0}")
        if mask:
            p = os.path.join(OUT_DIR, f"cull_lost_fill_{key}.png")
            out = bytearray(len(mask) * 3)
            for i, v in enumerate(mask):
                if v:
                    out[i * 3] = out[i * 3 + 1] = out[i * 3 + 2] = 255
            G.R.write_png(p, out, w, h)
            print(f"        wrote {p}")


if __name__ == "__main__":
    main()
