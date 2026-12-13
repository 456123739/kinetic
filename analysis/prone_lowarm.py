#!/usr/bin/env python3
"""支撑侧（左）手臂的姿态求解：让它平贴地面，而不是插进地里。

问题：贴地补偿原本把四条手臂全排除在外，只用躯干和腿找最低点。身体落位因此是对的，
但下侧那条手臂没人管——实测六个动作的左臂全部入地 1.09~2.17，在游戏里就是前臂整个
埋进方块。

做法：只把"动作侧"（右臂）和头排除在补偿之外，让左臂参与；再搜左臂的欧拉角，目标是
**左臂最低点 ≈ 躯干最低点**——两者同时着地，而不是靠一条下垂的手臂把身体顶起来。

用法：
  python3 analysis/prone_lowarm.py --pose analysis/prone/medical.json --top 8
"""
from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_author as A
import prone_pose as P
import prone_solve as S

BODY = {"UpBody", "UpperBody", "MAllBody", "AllBody", "Jacket", "cape",
        "LeftLeg", "RightLeg", "LeftLowerLeg", "RightLowerLeg",
        "LeftFoot", "RightFoot", "LeftPants", "RightPants",
        "LeftLowerPants", "RightLowerPants", "Pants", "LowerPants"}


def cube_verts(bone):
    out = []
    for cube in bone.cubes:
        for _f, pts, _u1, _u2 in R.cube_faces(cube):
            out.extend(pts)
    return out


def lowest(bones, world, names):
    lo = 1e9
    for b in bones:
        if b.name not in names:
            continue
        m = world.get(b.name)
        if m is None:
            continue
        for p in cube_verts(b):
            y = R.mat_apply(m, p)[1]
            if y < lo:
                lo = y
    return lo


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pose", required=True)
    ap.add_argument("--top", type=int, default=8)
    ap.add_argument("--y", default="-60,-40,-20,0,20")
    ap.add_argument("--fwd", type=float, default=7.0, help="手腕沿 −Z 前伸多远")
    ap.add_argument("--up", type=float, default=1.5, help="手腕离接触面的高度")
    ap.add_argument("--wdist", type=float, default=0.35)
    args = ap.parse_args()

    pose_file = A.load_pose(args.pose)
    bones, _pose, world, roll, _comp = A.build_world(pose_file, comp=0.0)
    by_name = {b.name: b for b in bones}
    body_low = lowest(bones, world, BODY)
    sh = P.pivot_world(world, bones, "LeftArm")
    print(f"roll={roll} 躯干+腿最低={body_low:6.2f} 左肩={P.fmt(sh)}")

    upper, fore, hand = by_name["LeftArm"], by_name["LeftForeArm"], by_name["LeftHand"]
    base = world[upper.parent]
    p_up, p_fo, p_ha = R.bone_pivot(upper), R.bone_pivot(fore), R.bone_pivot(hand)
    up_verts = cube_verts(by_name["LeftSleeve"]) + cube_verts(upper)
    fo_verts = cube_verts(by_name["LeftForeSleeve"]) + cube_verts(fore)
    ha_verts = cube_verts(hand)

    ys = [float(v) for v in args.y.split(",") if v.strip()]
    # 自然目标：腕沿身体前方（−Z）落在离地约 1.5 的位置，肘也要在地面之上
    target = (sh[0], body_low + args.up, sh[2] - args.fwd)
    wa, wb = 2.0, args.wdist
    cands = []
    for ay in ys:
        for ax in range(-180, 181, 12):
            for az in range(-180, 181, 12):
                w_up = R.mat_mul(base, S.local_matrix(upper, (ax, ay, az)))
                up_lo = min(R.mat_apply(w_up, p)[1] for p in up_verts)
                elbow = R.mat_apply(w_up, p_fo)
                for fz in range(-160, 41, 12):
                    w_fo = R.mat_mul(w_up, S.local_matrix(fore, (0.0, 0.0, fz)))
                    w_ha = R.mat_mul(w_fo, S.local_matrix(hand, (0.0, 0.0, 0.0)))
                    lo = min(up_lo,
                             min(R.mat_apply(w_fo, p)[1] for p in fo_verts),
                             min(R.mat_apply(w_ha, p)[1] for p in ha_verts))
                    if elbow[1] < body_low:
                        continue
                    wrist = R.mat_apply(w_fo, p_ha)
                    dist = sum((wrist[i] - target[i]) ** 2 for i in range(3)) ** 0.5
                    cost = wa * abs(lo - body_low) + wb * dist
                    cands.append((cost, (ax, ay, az), fz, lo, elbow, wrist))
    cands.sort(key=lambda c: c[0])
    print(f"目标腕 {P.fmt(target)}；共 {len(cands)} 个候选，前 {args.top}：")
    for cost, arm, fz, lo, elbow, wrist in cands[:args.top]:
        print(f"  代价{cost:5.2f} 上臂{str(arm):20s} 前臂{fz:6.1f} 最低{lo:6.2f} "
              f"肘{P.fmt(elbow)} 腕{P.fmt(wrist)}")


if __name__ == "__main__":
    main()
