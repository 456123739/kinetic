#!/usr/bin/env python3
"""阶段 4 的"轮廓误差"测量：把单根骨骼的原几何与它的粗体素替换分别渲染，比较像素。

轮廓误差 = 替换后多出来的像素 / 该骨骼自身的像素面积。越小说明越"只有轮廓"。
只测用户点名的 8 根导轨/弹匣 + 2 根非凸对照，3 档分辨率 + 逐方块 AABB 下界。

性能：numpy 掩码 + 裁剪到两图的并集包围盒；27 骨骼 × 7 档的旧写法要 11 分钟，这里 <10 秒。
用 `python3 -u` 跑，每根骨骼一行进度。
"""
from __future__ import annotations

import copy
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402

BG = np.array(G.BG, dtype=np.uint8)

# 用户点名的零件 + 两个"非凸对照"（它们本来就不该折叠）。
TARGETS = [
    ("hk416d_geo.json", "rail"),
    ("hk416d_geo.json", "body_rail"),
    ("hk416d_geo.json", "lower_rail"),
    ("hk416d_geo.json", "mag"),
    ("hk416d_geo.json", "mag3"),
    ("hk416d_geo.json", "mag4"),
    ("ak47_geo.json", "extd_mag"),
    ("eos_helenas_nail_geo.json", "Right_magazine_1"),
    # 对照：真正非凸的零件（fill 低于阈值，本来就不折叠）。
    ("ak47_geo.json", "mount"),
    ("hk416d_geo.json", "base"),
]

RESOLUTIONS = [(5, 3), (3, 2), (1, 1)]

# 单骨骼取景时三角形会占满整个画面，软件光栅化是纯 Python 的双重循环——800x500 加 2x 超采样
# 会把一根骨骼的渲染拖到几十秒。轮廓误差是比例量，用小画布 + 1x 采样完全够用，也快两个数量级。
W, H, SS = 320, 240, 1


def _mask(rgb, w, h):
    arr = np.frombuffer(rgb, dtype=np.uint8).reshape(h, w, 3)
    return np.any(arr != BG, axis=2)


def _render(bones, name, collapse=None, camera=None):
    bs = copy.deepcopy(bones)
    for b in bs:
        if b.name != name:
            b.cubes = []
    if collapse is not None:
        for b in bs:
            if b.name == name:
                b.cubes = collapse
    tris, verts = G.build_triangles(bs)
    if not verts:
        return None, None
    if camera is None:
        camera = G.Camera(verts, W, H, G.YAW, G.PITCH, G.MARGIN)
    rgb, w, h, _ = G.render(tris, camera, ss=SS)
    return _mask(rgb, w, h), camera


def measure(fixture, name):
    path = os.path.join(G.TACZ_DIR, fixture)
    bones, _, _ = G.load_geo(path)
    bone_inflate = G.load_bone_inflate(path)
    inflate = float(bone_inflate.get(name, 0.0) or 0.0)
    bone = next((b for b in bones if b.name == name), None)
    if bone is None or not bone.cubes:
        return None
    fill, _bv, _vol, lo, hi = G.bone_fill(bone, inflate)
    total_faces = sum(G.face_count(c) for c in bone.cubes)

    mask_o, camera = _render(bones, name)
    ys, xs = np.nonzero(mask_o)
    if len(xs) == 0:
        return None
    # 裁到原图包围盒外扩 4 px，两个渲染用同一个矩形。
    box = (max(0, xs.min() - 4), max(0, ys.min() - 4),
           min(mask_o.shape[1], xs.max() + 5), min(mask_o.shape[0], ys.max() + 5))
    x0, y0, x1, y1 = box
    ref = mask_o[y0:y1, x0:x1]
    area = int(np.count_nonzero(ref))

    variants = []
    for long_count, short_count in RESOLUTIONS:
        eps = G.SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
        boxes = G._grid_boxes(bone.cubes, inflate, lo, hi, long_count, short_count, eps)
        if not boxes:
            continue
        boxes = G._merge_boxes(boxes, eps)
        cubes = [G._box_cube(blo, bhi, donor) for blo, bhi, donor in boxes]
        faces = sum(G.face_count(c) for c in cubes)
        mask_c, _ = _render(bones, name, collapse=cubes, camera=camera)
        added = int(np.count_nonzero(mask_c[y0:y1, x0:x1] & ~ref))
        variants.append((f"grid{long_count}x{short_count}", added, faces, len(cubes)))

    # 下界：每个方块各自换成自己的紧 AABB（分辨率无限细）。
    per_cube = []
    for c in bone.cubes:
        clo, chi = G.true_aabb(c, inflate)
        per_cube.append(G._box_cube(clo, chi, c))
    mask_p, _ = _render(bones, name, collapse=per_cube, camera=camera)
    added_p = int(np.count_nonzero(mask_p[y0:y1, x0:x1] & ~ref))
    faces_p = sum(G.face_count(c) for c in per_cube)
    variants.append(("per-cube-AABB", added_p, faces_p, len(per_cube)))

    return dict(fixture=fixture, name=name, fill=fill, cubes=len(bone.cubes),
                faces=total_faces, area=area, variants=variants)


def main():
    print(f"{'fixture':16s} {'bone':22s} {'fill':>5s} {'cubes':>5s} {'faces':>5s} {'area':>6s}  "
          f"{'variant':16s} {'+px':>6s} {'err%':>6s} {'faces':>5s} {'boxes':>5s}")
    for fixture, name in TARGETS:
        r = measure(fixture, name)
        if r is None:
            print(f"{fixture:16s} {name:22s}  (missing)")
            continue
        for label, added, faces, boxes in r["variants"]:
            err = 100.0 * added / r["area"] if r["area"] else 0.0
            print(f"{r['fixture']:16s} {r['name']:22s} {r['fill']:5.3f} {r['cubes']:5d} "
                  f"{r['faces']:5d} {r['area']:6d}  {label:16s} {added:6d} {err:6.2f} "
                  f"{faces:5d} {boxes:5d}", flush=True)


if __name__ == "__main__":
    main()
