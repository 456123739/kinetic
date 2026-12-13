#!/usr/bin/env python3
"""按"头的侧倾角"反解 Head 的欧拉角。

侧倾角的定义：Head 的世界右轴（局部 +X）抬离水平面的角度。
  · 0°  = 头完全竖着
  · ±90° = 整个头侧躺在耳朵上（右轴指天/指地）

原来的求解器（prone_head.py）只约束"视线俯仰 + 肩部穿模"，没有约束侧倾，
结果六个动作的侧倾落在 56°~84°——用户看到的就是"头侧太多，都到 90 度了"。

这里的做法是加一条硬约束：|侧倾| = 目标值（默认 45°），同时视线仍要朝前、俯仰不变，
再做两段搜索（先按几何筛，对入围者才算 OBB 穿模，快得多）。

用法：
  python3 analysis/prone_head_tilt.py --pose analysis/prone/swing.json --tilt 45 --pitch 0.2
  python3 analysis/prone_head_tilt.py --all            # 六个动作一起，俯仰取各自当前值
"""
from __future__ import annotations

import argparse
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_author as A
import prone_pose as P
import obb_overlap as OB
import prone_solve as S

HEAD = {"Head", "Hat", "Face", "AllHead"}
RARM = {"RightArm", "RightSleeve", "RightForeArm", "rightForeSleeve", "RightHand"}
TORSO = {"UpBody", "UpperBody", "MAllBody", "Jacket"}

# 各动作期望的视线俯仰（沿用当前实测值，正=向下看）
PITCH = {"generic": 0.2, "medical": -2.7, "reload": 14.3,
         "grenade": 5.1, "swing": 0.2, "throw": 0.2}


def base_pose(pose_path):
    pf = A.load_pose(pose_path)
    bones, anims = P.load_all()
    live = A.live_pose_of(pf, bones, anims)
    targets = A.resolved_targets(pf)
    roll = pf["roll"]
    comp = A.build_world(pf)[4]
    base = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in live.items()}
    for n, ch in targets.items():
        if n != "Head":
            base[n] = {"rotation": list(A.sample(ch, min(ch)))}
    base["AllHead"] = {"rotation": [0.0, 0.0, 0.0]}
    base["MAllBody"] = {"rotation": [0.0, -roll, 0.0], "position": [0.0, 0.0, comp]}
    return pf, bones, base


def cached(bones, base):
    """把 Head 之外的一切冻结：Head 的父世界矩阵 + 头部立方体的局部顶点。

    ``world_matrices`` 每次都要重算整副骨架（60+ 根骨），一次搜索几万组根本跑不完。
    AllHead/MHead 在姿势里恒为 0，所以 world[Head] = world[MHead] @ L(Head)，
    只需要换最后一个矩阵。搜索因此快两个数量级。
    """
    w0 = P.world_matrices(bones, base)
    parent = {b.name: b.parent for b in bones}["Head"]
    by = {b.name: b for b in bones}
    group = []
    for name in HEAD:
        b = by.get(name)
        if b is None:
            continue
        for cube in b.cubes:
            for _f, pts, _u1, _u2 in R.cube_faces(cube):
                group.append((name, pts))
    return w0, w0[parent], by["Head"], group


def probe(cache, hx, hy, hz):
    w0, wp, head_bone, group = cache
    w = dict(w0)
    w["Head"] = R.mat_mul(wp, S.local_matrix(head_bone, [hx, hy, hz]))
    for name in HEAD:
        w[name] = w["Head"]
    rt = P.dir_world(w, "Head", (1, 0, 0))
    fw = P.dir_world(w, "Head", (0, 0, -1))
    tilt = math.degrees(math.asin(max(-1.0, min(1.0, rt[1]))))
    pitch = math.degrees(math.asin(max(-1.0, min(1.0, -fw[1]))))
    low = min(R.mat_apply(w["Head"], p)[1] for _n, pts in group for p in pts)
    return w, tilt, pitch, fw, low


def solve(pose_path, tilt_target, pitch_target, top=6, verbose=True):
    pf, bones, base = base_pose(pose_path)
    cache = cached(bones, base)
    cands = []
    for hy in range(-50, 41, 4):
        for hx in range(-170, 1, 4):
            for hz in range(-180, 181, 4):
                w, tilt, pitch, fw, low = probe(cache, hx, hy, hz)
                if fw[2] > -0.85:          # 必须真的朝前（fwd[2] 为正就是脸朝后）
                    continue
                if abs(pitch - pitch_target) > 3.0:
                    continue
                if abs(tilt - tilt_target) > 4.0:
                    continue
                cands.append((abs(fw[0]) * 5.0 + abs(tilt - tilt_target) * 0.3,
                              hx, hy, hz, tilt, pitch, fw[0]))
    if not cands:
        raise SystemExit(f"{os.path.basename(pose_path)}: 没有满足 侧倾{tilt_target}°/俯仰{pitch_target}° 的解")
    cands.sort()
    out = []
    for geo_cost, hx, hy, hz, tilt, pitch, lat in cands[:400]:
        w, tilt, pitch, fw, low = probe(cache, hx, hy, hz)
        ov_arm = max([x[0] for x in OB.report(bones, w, RARM, HEAD)], default=0.0)
        ov_torso = max([x[0] for x in OB.report(bones, w, HEAD, TORSO)], default=0.0)
        cost = ov_arm * 3.0 + ov_torso * 2.0 + abs(lat) * 5.0 + abs(tilt - tilt_target) * 0.3
        out.append((cost, hx, hy, hz, tilt, pitch, lat, ov_arm, ov_torso, low))
    out.sort(key=lambda c: c[0])
    out.sort()
    if verbose:
        print(f"{os.path.basename(pose_path):14s} 目标 侧倾{tilt_target}° 俯仰{pitch_target}°  "
              f"命中 {len(cands)} 个几何解")
        for c in out[:top]:
            print(f"   cost{c[0]:5.2f}  Head=[{c[1]}, {c[2]}, {c[3]}]  "
                  f"侧倾{c[4]:5.1f}° 俯仰{c[5]:5.1f}° 横偏{c[6]:+.2f} 臂∩头{c[7]:.2f} "
                  f"头∩躯干{c[8]:.2f} 头最低{c[9]:5.2f}")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pose")
    ap.add_argument("--all", action="store_true")
    ap.add_argument("--tilt", type=float, default=45.0)
    ap.add_argument("--pitch", type=float, default=0.2)
    ap.add_argument("--top", type=int, default=6)
    args = ap.parse_args()
    if args.all:
        for name in ("generic", "medical", "reload", "grenade", "swing", "throw"):
            solve(os.path.join(os.path.dirname(os.path.abspath(__file__)), "prone", f"{name}.json"),
                  args.tilt, PITCH[name], top=args.top)
            print()
    elif args.pose:
        solve(args.pose, args.tilt, args.pitch, top=args.top)
    else:
        raise SystemExit("要 --pose 或 --all")


if __name__ == "__main__":
    main()
