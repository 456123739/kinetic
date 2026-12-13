#!/usr/bin/env python3
"""阶段 4 折叠的结构审计：发出的盒子有没有"永远不可见"的 UV。

背景（本次要回答的问题）：折叠盒子的 UV 复制自"供体方块"。如果供体方块的 UV 是
"逐面对象但六个面全缺"（faceCount == 0），collapseUv 会原样返回它，GeoBuilder 于是
一个四边形都不生成 —— 那个盒子就是**隐形**的（轮廓上出现一个洞），而不是"白色"。

本脚本对四个夹具跑生产路径的折叠，逐级统计：
  - 发出的盒子（grid 层，未合并）里 uv == null / 逐面 0 面的数量；
  - 合并之后的盒子（mergeBoxes 层）里同样的数量；
  - 真正被选中的**无面供体**数量（不是"文件里存在无面方块"）；
  - 无面格子是否本来就有"同骨骼里存在的有面方块"可以兜底。

只读，不写文件；输出到 stdout。
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gun_lod_compare as G  # noqa: E402

TACZ_DIR = os.path.join(HERE, "..", "src", "test", "resources", "tacz")


def _grid_boxes_audited(cubes, inflate, lo, hi, long_count, short_count, eps):
    """G._grid_boxes 的插桩版：额外记录每个格子的供体、候选、是否有兜底。

    返回 [(blo, bhi, donor, info)]，info 是 dict：
      candidates    : 与该格子相交的方块数
      faceless      : 其中无面（faceCount == 0）的方块数
      donor_faces   : 被选中供体的面数
      fallback      : 该骨骼里存在有面方块吗（用于判断"无面格子本可兜底"）
    """
    axis = G._slice_axis(lo, hi)
    counts = [short_count, short_count, short_count]
    counts[axis] = long_count
    edges = []
    for k in range(3):
        count = max(1, int(counts[k]))
        span = hi[k] - lo[k]
        if span <= 0.0:
            edges.append([lo[k], hi[k]])
        else:
            edges.append([lo[k] + span * i / count for i in range(count + 1)])

    bone_has_faced = any(G.face_count(c) > 0 for c in cubes)
    boxes = []
    for i in range(len(edges[0]) - 1):
        for j in range(len(edges[1]) - 1):
            for m in range(len(edges[2]) - 1):
                slabs = ((0, i), (1, j), (2, m))
                blo = [float("inf")] * 3
                bhi = [float("-inf")] * 3
                donor = None
                donor_vol = -1.0
                cand = faceless = 0
                for c in cubes:
                    clo, chi = G.true_aabb(c, inflate)
                    if any(chi[k] <= edges[k][idx] + eps or clo[k] >= edges[k][idx + 1] - eps
                           for k, idx in slabs):
                        continue
                    cand += 1
                    if G.face_count(c) <= 0:
                        faceless += 1
                    for k, idx in slabs:
                        blo[k] = min(blo[k], max(clo[k], edges[k][idx]))
                        bhi[k] = max(bhi[k], min(chi[k], edges[k][idx + 1]))
                    vol = G.cube_volume(c)
                    cand_faces = G.face_count(c) > 0
                    cur_faces = donor is not None and G.face_count(donor) > 0
                    if donor is None or (cand_faces and not cur_faces) \
                            or (cand_faces == cur_faces and vol > donor_vol):
                        donor = c
                        donor_vol = vol
                if donor is not None:
                    boxes.append((blo, bhi, donor,
                                  dict(candidates=cand, faceless=faceless,
                                       donor_faces=G.face_count(donor),
                                       fallback=bone_has_faced and faceless < cand)))
    return boxes


def audit_collapse(bones, bone_inflate=None, fill_threshold=G.FILL_THRESHOLD):
    """G.collapse_bones 的插桩版：返回每个被折叠骨骼的逐级审计。"""
    bone_inflate = bone_inflate or {}
    out = []
    for b in bones:
        cubes = b.cubes or []
        if len(cubes) < 2:
            continue
        inflate = float(bone_inflate.get(b.name, 0.0) or 0.0)
        fill, bbox_vol, vol, lo, hi = G.bone_fill(b, inflate)
        if bbox_vol <= 0.0 or fill < fill_threshold:
            continue
        total_faces = sum(G.face_count(c) for c in cubes)
        eps = G.SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
        chosen = None
        chosen_level = None
        levels = []
        for level, (long_count, short_count) in enumerate(G.GRID_LADDER):
            raw = _grid_boxes_audited(cubes, inflate, lo, hi, long_count, short_count, eps)
            if not raw:
                continue
            merged = G._merge_boxes([(blo, bhi, donor) for blo, bhi, donor, _ in raw], eps)
            new_faces = sum(G._collapsed_face_count(G._collapse_uv(d))
                            for _blo, _bhi, d in merged)
            levels.append(dict(
                level=(long_count, short_count),
                raw_boxes=len(raw),
                merged_boxes=len(merged),
                raw_faceless_donors=sum(1 for *_x, info in raw if info["donor_faces"] == 0),
                raw_null_uv=sum(1 for _b0, _b1, d, _i in raw if d.get("uv") is None),
                merged_faceless_donors=sum(1 for _b0, _b1, d in merged
                                           if G.face_count(d) == 0),
                # 无面格子里"本骨骼存在有面方块"的数量 = 本可兜底却没兜底
                no_fallback_cells=sum(1 for *_x, info in raw
                                      if info["donor_faces"] == 0 and not info["fallback"]),
                new_faces=new_faces,
            ))
            if new_faces <= total_faces * G.COLLAPSE_FACE_TARGET:
                chosen = merged
                chosen_level = (long_count, short_count)
                break
        if chosen is None:
            continue
        final_boxes = [G._box_cube(blo, bhi, donor) for blo, bhi, donor in chosen]
        out.append(dict(
            name=b.name, cubes=len(cubes), level=chosen_level,
            final_boxes=len(final_boxes),
            final_null_uv=sum(1 for c in final_boxes if c.get("uv") is None),
            final_zero_faces=sum(1 for c in final_boxes if G.face_count(c) == 0),
            levels=levels,
            bone_has_faced_cube=any(G.face_count(c) > 0 for c in cubes),
            bone_faceless_cubes=sum(1 for c in cubes if G.face_count(c) == 0),
        ))
        b.cubes = final_boxes
    return out


def main():
    grand = dict(faceless_cubes=0, raw_faceless_donors=0, merged_faceless_donors=0,
                 final_null_uv=0, final_zero_faces=0, no_fallback_cells=0,
                 bones_with_faceless=0, bones_with_faceless_but_faced=0)
    for w in G.WEAPONS:
        path = os.path.join(TACZ_DIR, w["file"])
        bones, tw, th = G.load_geo(path)
        bone_inflate = G.load_bone_inflate(path)
        # 生产路径的阶段 1：先清标记骨骼（它们不参与折叠）
        for b in bones:
            if b.cubes and G.is_replaced_by_functional_renderer(b.name):
                b.cubes = []
        n_faceless = sum(1 for b in bones for c in (b.cubes or []) if G.face_count(c) == 0)
        n_faceless_bones = sum(1 for b in bones if any(G.face_count(c) == 0 for c in (b.cubes or [])))
        n_faceless_bones_faced = sum(
            1 for b in bones
            if any(G.face_count(c) == 0 for c in (b.cubes or []))
            and any(G.face_count(c) > 0 for c in (b.cubes or [])))
        print("=" * 78)
        print(f"### {w['key']}  texture {tw}x{th}  faceless cubes in file: {n_faceless} "
              f"(in {n_faceless_bones} bones, {n_faceless_bones_faced} of which also have faced cubes)")
        audits = audit_collapse(bones, bone_inflate)
        raw_fd = sum(lv["raw_faceless_donors"] for a in audits for lv in a["levels"]
                     if lv["level"] == a["level"])
        raw_null = sum(lv["raw_null_uv"] for a in audits for lv in a["levels"]
                       if lv["level"] == a["level"])
        mrg_fd = sum(a["final_zero_faces"] for a in audits)
        nfb = sum(lv["no_fallback_cells"] for a in audits for lv in a["levels"]
                  if lv["level"] == a["level"])
        print(f"  collapsed bones: {len(audits)}")
        print(f"  [grid level]  emitted boxes with uv==null: {raw_null}")
        print(f"  [grid level]  emitted boxes with faceless donor (0 faces -> invisible): {raw_fd}")
        print(f"  [grid level]  cells whose ONLY candidates are faceless and the bone has "
              f"a face-bearing cube to fall back to: {nfb}")
        print(f"  [merged level] boxes with 0 faces (invisible holes): {mrg_fd}")
        print(f"  [final] boxes with uv==null: {sum(a['final_null_uv'] for a in audits)}")
        print(f"  [final] boxes with 0 faces: {sum(a['final_zero_faces'] for a in audits)}")
        for a in audits:
            lv = next(l for l in a["levels"] if l["level"] == a["level"])
            flag = "  <== HOLE" if (lv["raw_faceless_donors"] or a["final_zero_faces"]) else ""
            print(f"     {a['name']:26s} cubes {a['cubes']:4d} -> {a['final_boxes']:3d} boxes "
                  f"grid={a['level']}  faceless_donors={lv['raw_faceless_donors']:2d} "
                  f"no_fallback={lv['no_fallback_cells']:2d} "
                  f"final0face={a['final_zero_faces']:2d} "
                  f"(bone faceless={a['bone_faceless_cubes']}){flag}")
        grand["faceless_cubes"] += n_faceless
        grand["raw_faceless_donors"] += raw_fd
        grand["merged_faceless_donors"] += mrg_fd
        grand["final_null_uv"] += sum(a["final_null_uv"] for a in audits)
        grand["final_zero_faces"] += sum(a["final_zero_faces"] for a in audits)
        grand["no_fallback_cells"] += nfb
        grand["bones_with_faceless"] += n_faceless_bones
        grand["bones_with_faceless_but_faced"] += n_faceless_bones_faced
    print("=" * 78)
    print("TOTAL", grand)
    print("OK")


if __name__ == "__main__":
    main()
