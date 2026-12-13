#!/usr/bin/env python3
"""Item 2a 验证（修订版）：用「方块几何外法线」而不是声明法线做背面判定。

为什么不能用 gun_lod_compare.build_triangles 里那个被强制对齐到声明法线的 n：
  * 离线 cube_faces 的顶点绕序与声明法线本来就不一致（诊断里 28~50% 不一致）；
  * cube 自带的 rotation 只作用在角点上，没有作用到 build_triangles 的 ref 法线上；
所以那个 n 对"旋转过的 / 绕序反的"方块是错的。

这里改成和 native 烘焙同样的几何判据（baked_model.cc ProcessCube 的 inverted 检测）：
  方块中心 = 8 个角点的均值；某个面的向外方向 = 面中心 - 方块中心。
  back_face = dot(outward, eye - face_center) <= 0。
退化（零厚度）方块的外向长度≈0，直接保留（保守：不会造成假缺失）。

渲染时仍然复用 build_triangles 的颜色/法线，保证 no-cull 基准图与现有离线渲染器逐像素一致。
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402
import anim_render as R  # noqa: E402

OUT_DIR = os.path.join(HERE, "out")
BG = G.BG
FIXTURES = ["ak47_geo.json", "hk416d_geo.json",
            "eos_helenas_nail_geo.json", "eos_bayonet_eternity_geo.json"]


def build_triangles_with_outward(bones):
    """与 G.build_triangles 完全相同的颜色/法线/顶点，另带每个三角形的几何外法线。"""
    mats = G.bone_matrices(bones)
    tris = []      # (a,b,c,n,color,bi)
    outward = []   # 每个三角形的几何外法线（退化时为 None）
    verts = []
    for bi, bone in enumerate(bones):
        m = mats[bone.name]
        for cube in bone.cubes or []:
            uv = cube.get("uv")
            per_face = uv if isinstance(uv, dict) else None
            if uv is None:
                continue
            faces = R.cube_faces(G._mirror_rot(cube))
            corners = []
            for _face, pts, _b, _s in faces:
                for p in pts:
                    w = G.mirror_x(R.mat_apply(m, p))
                    if w not in corners:
                        corners.append(w)
            n_corners = len(corners)
            center = tuple(sum(c[k] for c in corners) / n_corners for k in range(3))
            for face, pts, _uvbase, _uvsize in faces:
                if per_face is not None and per_face.get(face) is None:
                    continue
                wp = [G.mirror_x(R.mat_apply(m, p)) for p in pts]
                verts.extend(wp)
                ref = G.mirror_x(R.mat_apply_dir(m, R.FACE_NORMALS[face]))
                n = R.cross(R.sub(wp[1], wp[0]), R.sub(wp[2], wp[0]))
                if R.dot(n, ref) < 0:
                    n = (-n[0], -n[1], -n[2])
                n = R.normalize(n)
                lam = (0.38
                       + 0.55 * max(0.0, R.dot(n, G.LIGHT_KEY))
                       + 0.15 * max(0.0, R.dot(n, G.LIGHT_FILL)))
                color = tuple(min(255, int(ch * lam)) for ch in G.BODY)
                fc = tuple(sum(p[k] for p in wp) / 4.0 for k in range(3))
                out = R.sub(fc, center)
                length = (out[0] ** 2 + out[1] ** 2 + out[2] ** 2) ** 0.5
                out = None if length < 1e-6 else (out[0] / length, out[1] / length, out[2] / length)
                tris.append((wp[0], wp[1], wp[2], n, color, bi))
                tris.append((wp[0], wp[2], wp[3], n, color, bi))
                outward.append(out)
                outward.append(out)
    return tris, outward, verts


def back_facing(tri, out, eye):
    if out is None:
        return False        # 退化方块：保守保留
    cx = (tri[0][0] + tri[1][0] + tri[2][0]) / 3.0
    cy = (tri[0][1] + tri[1][1] + tri[2][1]) / 3.0
    cz = (tri[0][2] + tri[1][2] + tri[2][2]) / 3.0
    return out[0] * (eye[0] - cx) + out[1] * (eye[1] - cy) + out[2] * (eye[2] - cz) <= 0.0


def fg_set(rgb):
    return {i for i in range(len(rgb) // 3)
            if (rgb[i * 3], rgb[i * 3 + 1], rgb[i * 3 + 2]) != BG}


def components(mask, w, h):
    seen = bytearray(len(mask))
    sizes = []
    for start in range(len(mask)):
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
    return sizes


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    all_identical = True
    for fixture in FIXTURES:
        key = fixture.replace("_geo.json", "")
        path = os.path.join(G.TACZ_DIR, fixture)
        bones, _, _ = G.load_geo(path)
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
        big = [s for s in sizes if s >= 4]

        print(f"[{key}] quads={len(tris)//2} culled_quads={len(tris)-len(kept)} "
              f"({100.0*(len(tris)-len(kept))/max(1,len(tris)):.1f}%) | "
              f"fill_diff_bytes={diff_bytes} fg_lost={lost} fg_gained={gained} "
              f"(fg {len(fg_nc)} -> {len(fg_c)}) | lost_regions>=4px={len(big)} "
              f"max_region={sizes[0] if sizes else 0}")
        if diff_bytes:
            all_identical = False
            p = os.path.join(OUT_DIR, f"cull_geomdiff_{key}.png")
            out = bytearray(len(mask) * 3)
            for i, v in enumerate(mask):
                if v:
                    out[i * 3] = out[i * 3 + 1] = out[i * 3 + 2] = 255
            G.R.write_png(p, out, w, h)
            print(f"        wrote {p}")

    print("=" * 70)
    print(f"PIXEL-IDENTICAL (geometric outward cull, filled) on all fixtures: {all_identical}")
    return 0 if all_identical else 1


if __name__ == "__main__":
    sys.exit(main())
