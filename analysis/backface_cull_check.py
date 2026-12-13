#!/usr/bin/env python3
"""Item 2a 验证：四个 tacz fixture 的「背面剔除 vs 不剔除」逐像素对比。

- 复用 gun_lod_compare.py 的解析 / 建三角 / 相机 / 软件光栅化（与 KINETIC 的 GeoBuilder 同一套坐标约定）。
- 剔除判据与 native 渲染器一致：用声明法线判断正反面，
  backface = dot(n, eye - centroid) <= 0（n 已由 build_triangles 对齐到面法线）。
- 同时统计「GL 风格」的屏幕空间绕序与法线判据是否一致：
  若一致，则 GPU 的 glCullFace 行为与这里的法线判据等价；若不一致，
  说明该 fixture 有绕序/法线打架的几何（例如 mirror），GPU 裁剪会裁错面。
- 只写仓库根下 analysis/out/ 里的诊断 png。
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402

OUT_DIR = os.path.join(HERE, "out")
BG = G.BG

FIXTURES = ["ak47_geo.json", "hk416d_geo.json",
            "eos_helenas_nail_geo.json", "eos_bayonet_eternity_geo.json"]


def centroid(tri):
    a, b, c = tri[0], tri[1], tri[2]
    return ((a[0] + b[0] + c[0]) / 3.0,
            (a[1] + b[1] + c[1]) / 3.0,
            (a[2] + b[2] + c[2]) / 3.0)


def back_facing_normal(tri, eye):
    """声明法线判据：法线背离相机 = 背面。"""
    n = tri[3]
    cx, cy, cz = centroid(tri)
    return n[0] * (eye[0] - cx) + n[1] * (eye[1] - cy) + n[2] * (eye[2] - cz) <= 0.0


def screen_winding_sign(tri, camera):
    """投影后三角形的有向面积符号（y 向下）。用于和法线判据交叉验证。"""
    pa, pb, pc = camera.project(tri[0]), camera.project(tri[1]), camera.project(tri[2])
    if pa is None or pb is None or pc is None:
        return 0
    area = ((pb[0] - pa[0]) * (pc[1] - pa[1])
            - (pc[0] - pa[0]) * (pb[1] - pa[1]))
    if area > 1e-9:
        return 1
    if area < -1e-9:
        return -1
    return 0


def fg_set(rgb):
    return {i for i in range(len(rgb) // 3)
            if (rgb[i * 3], rgb[i * 3 + 1], rgb[i * 3 + 2]) != BG}


def render_and_compare(tris, camera, label):
    eye = camera.eye
    kept_normal = [t for t in tris if not back_facing_normal(t, eye)]

    out = {}
    for edges in (False, True):
        tag = "fill" if not edges else "fill+edges"
        rgb_nc, w, h, _ = G.render(tris, camera, edges=edges)
        rgb_n, _, _, _ = G.render(kept_normal, camera, edges=edges)
        exact = sum(1 for i in range(len(rgb_nc)) if rgb_nc[i] != rgb_n[i])
        fg_nc, fg_n = fg_set(rgb_nc), fg_set(rgb_n)
        lost = len(fg_nc - fg_n)
        gained = len(fg_n - fg_nc)
        out[tag] = dict(diff=exact, lost=lost, gained=gained, fg=len(fg_nc))
        print(f"[{label}] {tag:10s} NO-CULL vs NORMAL-CULL : differing bytes={exact:7d} "
              f"foreground lost={lost:6d} gained={gained:5d} (fg {len(fg_nc)} -> {len(fg_n)})")
        if edges and exact:
            p = os.path.join(OUT_DIR, f"cull_diff_{label}.png")
            diff = bytearray(len(rgb_nc))
            for i in range(len(rgb_nc)):
                diff[i] = 255 if rgb_nc[i] != rgb_n[i] else 0
            G.R.write_png(p, diff, w, h)
            print(f"[{label}] wrote {p}")

    # 法线判据 vs 绕序判据的一致性（仅诊断：离线 cube_faces 的绕序与声明法线并不一致，
    # 真正的 GeoBuilder 绕序是"向外 = 逆时针"，因此 GPU 裁剪等价于法线判据）。
    front_signs = {}
    for t in tris:
        if not back_facing_normal(t, eye):
            s = screen_winding_sign(t, camera)
            front_signs[s] = front_signs.get(s, 0) + 1
    front_sign = max(front_signs.items(), key=lambda kv: kv[1])[0] if front_signs else 1
    disagree = 0
    for t in tris:
        bn = back_facing_normal(t, eye)
        s = screen_winding_sign(t, camera)
        bw = (s != front_sign) if s != 0 else bn
        if bn != bw:
            disagree += 1

    print(f"[{label}] tris={len(tris)} quads={len(tris)//2} "
          f"culled_by_normal={len(tris)-len(kept_normal)} "
          f"({100.0*(len(tris)-len(kept_normal))/max(1,len(tris)):.1f}%) "
          f"| offline-winding vs declared-normal disagreement={disagree} (diagnostic only)")

    r = out["fill"]
    r.update(tris=len(tris), quads=len(tris) // 2,
             culled=len(tris) - len(kept_normal),
             diff_edges=out["fill+edges"]["diff"],
             lost_edges=out["fill+edges"]["lost"])
    return r


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    results = {}
    for fixture in FIXTURES:
        key = fixture.replace("_geo.json", "")
        path = os.path.join(G.TACZ_DIR, fixture)
        bones, _, _ = G.load_geo(path)
        tris, verts = G.build_triangles(bones)
        camera = G.Camera(verts, G.W, G.H, G.YAW, G.PITCH, G.MARGIN)
        results[key] = render_and_compare(tris, camera, key)
        print("-" * 70)

    print("=" * 70)
    print("SUMMARY (silhouette = filled geometry, no diagnostic edge overlay)")
    total_tris = sum(r["tris"] for r in results.values())
    total_culled = sum(r["culled"] for r in results.values())
    all_identical = all(r["diff"] == 0 for r in results.values())
    for key, r in results.items():
        print(f"  {key:20s} quads={r['quads']:6d} backfaces={r['culled']:6d} "
              f"({100.0*r['culled']/max(1,r['tris']):5.1f}% of tris) "
              f"fill_diff_bytes={r['diff']:6d} fill_lost_px={r['lost']:5d} "
              f"| fill+edges_diff={r['diff_edges']:6d}")
    print(f"  TOTAL quads={total_tris//2} backface tris={total_culled} "
          f"({100.0*total_culled/max(1,total_tris):.1f}%)")
    print(f"  PIXEL-IDENTICAL (normal cull, filled geometry) on all fixtures: {all_identical}")
    return 0 if all_identical else 1


if __name__ == "__main__":
    sys.exit(main())
