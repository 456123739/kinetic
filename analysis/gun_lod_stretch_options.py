#!/usr/bin/env python3
"""Part C 的量化评估：换供体能不能显著降低 texel 拉伸？

对每个最终发出的盒子，比较三种供体策略下的"最坏面拉伸"（模型单位/声明 texel）：
  current      生产路径：格子里体积最大的有面方块；合并时取体积最大者。
  oracle_cell  该盒子覆盖的格子里，所有有面候选里最优的那个（下界，不可实现但可参考）。
  oracle_bone  整根骨骼里所有有面方块里最优的那个（更强的下界）。

以及两种"缺面补齐模板"策略：
  first        collapseUv 现在的规则：按 west/east/north/south/up/down 取第一个非空面。
  best         缺的面从供体已有面里挑"拉伸最小"的那个。
"""
from __future__ import annotations

import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402
import gun_lod_textured as T  # noqa: E402

TACZ_DIR = os.path.join(HERE, "..", "src", "test", "resources", "tacz")


OPPOSITE = {"west": "east", "east": "west", "north": "south",
            "south": "north", "up": "down", "down": "up"}


def pick_template(present, face, fill):
    """为缺面 face 选模板；present 是 {face: rect}。返回 rect 或 None。"""
    order = [f for f in G.FACE_ORDER if f in present]
    if fill == "first":
        return present[order[0]]
    if fill == "area":
        def area(r):
            s = r.get("uv_size") or [0, 0]
            return abs(float(s[0])) * abs(float(s[1]))
        return present[max(order, key=lambda f: area(present[f]))]
    if fill == "opposite":
        opp = OPPOSITE[face]
        return present.get(opp) if opp in present else present[order[0]]
    if fill == "longest":
        def longest(r):
            s = r.get("uv_size") or [0, 0]
            return max(abs(float(s[0])), abs(float(s[1])))
        return present[max(order, key=lambda f: longest(present[f]))]
    return None


def box_stretch(blo, bhi, cube, fill="first"):
    """盒子用 cube 当供体时的最坏面拉伸；返回 (worst, worst_face)。

    fill 决定缺面补齐用哪块贴图：
      first    当前 collapseUv 的规则（FACE_ORDER 里第一个非空面）
      area     已有面里贴图面积最大的
      longest  已有面里最长边最大的
      opposite 用对面（west<->east ...），没有就用 first
      best     逐面挑拉伸最小的（oracle，需要盒子尺寸，当前不可实现）
    """
    uv = cube.get("uv")
    if not isinstance(uv, dict):
        return float("inf"), None
    present = {f: uv[f] for f in G.FACE_ORDER if uv.get(f) is not None}
    if not present:
        return float("inf"), None
    worst = 0.0
    wf = None
    for face in G.FACE_ORDER:
        ua, va = T.FACE_AXES[face]
        a = abs(bhi[ua] - blo[ua])
        b = abs(bhi[va] - blo[va])

        def s(rect):
            base = rect.get("uv")
            size = rect.get("uv_size")
            if not base or not size:
                return 0.0
            pu = max(abs(float(size[0])), 1e-6)
            pv = max(abs(float(size[1])), 1e-6)
            return max(a / pu, b / pv)

        if face in present:
            val = s(present[face])
        elif fill == "best":
            val = min(s(r) for r in present.values())
        else:
            tmpl = pick_template(present, face, fill)
            val = s(tmpl) if tmpl else 0.0
        if val > worst:
            worst = val
            wf = face
    return worst, wf


def collapse_with_cells(bones, bone_inflate):
    """折叠，但额外保留每个盒子的候选集合（所有相交的有面方块）。"""
    out = []
    for b in bones:
        cubes = b.cubes or []
        if len(cubes) < 2:
            continue
        inflate = float(bone_inflate.get(b.name, 0.0) or 0.0)
        fill, bbox_vol, vol, lo, hi = G.bone_fill(b, inflate)
        if bbox_vol <= 0.0 or fill < G.FILL_THRESHOLD:
            continue
        total_faces = sum(G.face_count(c) for c in cubes)
        eps = G.SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
        faced = [c for c in cubes if G.face_count(c) > 0]
        chosen = None
        for lc, sc in G.GRID_LADDER:
            boxes = G._grid_boxes(cubes, inflate, lo, hi, lc, sc, eps)
            if not boxes:
                continue
            boxes = G._merge_boxes(boxes, eps)
            nf = sum(G._collapsed_face_count(G._collapse_uv(d)) for _b0, _b1, d in boxes)
            if nf <= total_faces * G.COLLAPSE_FACE_TARGET:
                chosen = boxes
                break
        if chosen is None:
            continue
        # 合并后的盒子覆盖了哪些原始候选：用"与盒子相交"的原始有面方块近似
        for blo, bhi, donor in chosen:
            cells = [c for c in faced if _intersects(blo, bhi, c, inflate, eps)]
            out.append(dict(bone=b.name, blo=list(blo), bhi=list(bhi),
                            donor=donor, cells=cells, all_faced=faced))
        b.cubes = [G._box_cube(*x) for x in chosen]
    return out


def _intersects(blo, bhi, cube, inflate, eps):
    clo, chi = G.true_aabb(cube, inflate)
    return all(chi[k] > blo[k] + eps and clo[k] < bhi[k] - eps for k in range(3))


def pcts(vals):
    vals = sorted(vals)
    if not vals:
        return (float("nan"),) * 4
    def p(q):
        k = (len(vals) - 1) * q
        f = int(math.floor(k))
        c = min(f + 1, len(vals) - 1)
        return vals[f] + (vals[c] - vals[f]) * (k - f)
    return p(0.5), p(0.9), p(0.99), vals[-1]


def main():
    for key, file in (("ak47", "ak47_geo.json"), ("hk416d", "hk416d_geo.json")):
        path = os.path.join(TACZ_DIR, file)
        bones, _, _ = G.load_geo(path)
        bi = G.load_bone_inflate(path)
        for b in bones:
            if b.cubes and G.is_replaced_by_functional_renderer(b.name):
                b.cubes = []
        cells = collapse_with_cells(bones, bi)
        variants = {k: [] for k in ("OLD first-template", "NEW opposite-template",
                                    "area-template", "longest-template",
                                    "opposite + per-face oracle",
                                    "opposite + best donor in cell",
                                    "opposite + best donor in bone")}
        for d in cells:
            variants["OLD first-template"].append(box_stretch(d["blo"], d["bhi"], d["donor"], "first")[0])
            variants["NEW opposite-template"].append(box_stretch(d["blo"], d["bhi"], d["donor"], "opposite")[0])
            variants["area-template"].append(box_stretch(d["blo"], d["bhi"], d["donor"], "area")[0])
            variants["longest-template"].append(box_stretch(d["blo"], d["bhi"], d["donor"], "longest")[0])
            variants["opposite + per-face oracle"].append(
                box_stretch(d["blo"], d["bhi"], d["donor"], "best")[0])
            pool = d["cells"] or [d["donor"]]
            variants["opposite + best donor in cell"].append(
                min(box_stretch(d["blo"], d["bhi"], c, "opposite")[0] for c in pool))
            pool2 = d["all_faced"] or [d["donor"]]
            variants["opposite + best donor in bone"].append(
                min(box_stretch(d["blo"], d["bhi"], c, "opposite")[0] for c in pool2))
        print("=" * 78)
        print(f"### {key}: {len(cells)} emitted boxes")
        for name, vals in variants.items():
            p50, p90, p99, mx = pcts(vals)
            print(f"  {name:30s} p50={p50:7.2f} p90={p90:7.2f} p99={p99:7.2f} max={mx:7.2f}")
        worst = sorted(zip(variants["OLD first-template"], [d["bone"] for d in cells]),
                       key=lambda x: -x[0])[:6]
        print(f"  worst (OLD first-template): {[(round(v,1), n) for v, n in worst]}")


if __name__ == "__main__":
    main()
