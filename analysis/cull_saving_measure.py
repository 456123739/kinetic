#!/usr/bin/env python3
"""Item 2a 的省量估算：native 烘焙已经剔掉了多少、GPU 背面裁剪还能再剔多少。

native 烘焙（baked_model.cc:685-735）把「6 个面都存在」的方块放进 culling 分区
（每个方块最多发 3 个面），其余方块（缺面 / 带 alpha 裁剪）整块发全部面。
所以：
  native_submitted = 3 * closed_cubes + partial_faces
  gpu_cullable     ≈ partial_faces / 2      （朝后的那半边）
对完整模型与 LOD 模型各算一遍。
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402

FIXTURES = ["ak47_geo.json", "hk416d_geo.json",
            "eos_helenas_nail_geo.json", "eos_bayonet_eternity_geo.json"]


def face_stats(bones):
    """返回 (cubes, faces, closed_cubes, partial_cubes, partial_faces)。"""
    cubes = faces = closed = partial = partial_faces = 0
    for b in bones:
        for c in (b.cubes or []):
            f = G.face_count(c)
            cubes += 1
            faces += f
            if f == 6:
                closed += 1
            else:
                partial += 1
                partial_faces += f
    return cubes, faces, closed, partial, partial_faces


def build_lod(path):
    bones, _, _ = G.load_geo(path)
    bone_inflate = G.load_bone_inflate(path)
    for b in bones:
        if b.cubes and G.is_replaced_by_functional_renderer(b.name):
            b.cubes = []
    total = sum(G.face_count(c) for b in bones for c in (b.cubes or []))
    G.collapse_bones(bones, bone_inflate)
    G.cull_occluded_faces(bones, bone_inflate)
    thr = G.adaptive_threshold(bones, total, G.THRESHOLD, False)
    kept = {b.name for b in bones if b.cubes and G.bone_metric(b) >= thr}
    for b in bones:
        if b.cubes and b.name not in kept:
            b.cubes = []
    return bones


def report(label, bones):
    cubes, faces, closed, partial, partial_faces = face_stats(bones)
    native_submitted = 3 * closed + partial_faces
    gpu_cullable = partial_faces / 2.0
    frac = gpu_cullable / native_submitted if native_submitted else 0.0
    print(f"{label:28s} cubes={cubes:5d} faces={faces:5d} "
          f"closed={closed:5d} partial={partial:5d} "
          f"native_submitted_quads={native_submitted:6.0f} "
          f"gpu_cullable_quads~{gpu_cullable:7.1f} ({100.0*frac:5.1f}%)")
    return dict(cubes=cubes, faces=faces, closed=closed, partial=partial,
                native=native_submitted, gpu=gpu_cullable, frac=frac)


def main():
    print("=== full geometry (all four fixtures) ===")
    totals = dict(native=0.0, gpu=0.0)
    for fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        bones, _, _ = G.load_geo(path)
        r = report("full " + fixture.replace("_geo.json", ""), bones)
        totals["native"] += r["native"]
        totals["gpu"] += r["gpu"]
    print(f"  TOTAL native_submitted={totals['native']:.0f} "
          f"gpu_cullable~{totals['gpu']:.0f} "
          f"({100.0*totals['gpu']/totals['native']:.1f}%)")

    print()
    print("=== gun LOD geometry (what GunLodHandle actually renders) ===")
    totals = dict(native=0.0, gpu=0.0)
    for fixture in FIXTURES:
        path = os.path.join(G.TACZ_DIR, fixture)
        r = report("lod  " + fixture.replace("_geo.json", ""), build_lod(path))
        totals["native"] += r["native"]
        totals["gpu"] += r["gpu"]
    print(f"  TOTAL native_submitted={totals['native']:.0f} "
          f"gpu_cullable~{totals['gpu']:.0f} "
          f"({100.0*totals['gpu']/totals['native']:.1f}%)")

    print()
    print("=== typical player model (61 bones / 46 full boxes, from "
          "NativeExtractCostBenchmarkTest.ModelSpec.player) ===")
    cubes = 46
    native_submitted = 3 * cubes
    print(f"player closed boxes={cubes} native_submitted_quads={native_submitted} "
          f"gpu_cullable=0 (native already emits only the 3 front faces per box)")


if __name__ == "__main__":
    main()
