#!/usr/bin/env python3
"""匍匐姿态的手臂求解：给定世界坐标里的目标（手腕 / 肘），搜出上臂与前臂的角度。

姿态本身来自 prone_author 的候选姿势文件（含侧滚与落地补偿），因此搜出来的角度直接就是
动画里该写的数值。搜索是粗到细的网格，代价函数是到目标的距离，并可选地惩罚"肘低于地面"。

用法：
  python3 analysis/prone_solve.py --pose analysis/prone/medical.json --side L \
      --target -1,1.6,-8 --bend 0,-90 --elbow-floor 0.4
  python3 analysis/prone_solve.py --pose ... --side R --target ... --elbow-target 2,1.4,-2
"""
from __future__ import annotations

import argparse
import itertools
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_author as A
import prone_pose as P


def local_matrix(bone, rot_deg):
    p = R.bone_pivot(bone)
    return R.mat_mul(R.mat_translate(p[0], p[1], p[2]),
                     R.mat_mul(R.rotation_matrix(rot_deg),
                               R.mat_translate(-p[0], -p[1], -p[2])))


def chain(bones, world, side, arm_rot, fore_rot):
    by_name = {b.name: b for b in bones}
    prefix = "Left" if side == "L" else "Right"
    upper = by_name[prefix + "Arm"]
    fore = by_name[prefix + "ForeArm"]
    hand = by_name[prefix + "Hand"]
    parent = by_name[upper.parent]
    base = world[parent.name]
    w_upper = R.mat_mul(base, local_matrix(upper, arm_rot))
    w_fore = R.mat_mul(w_upper, local_matrix(fore, fore_rot))
    elbow = R.mat_apply(w_upper, R.bone_pivot(fore))
    wrist = R.mat_apply(w_fore, R.bone_pivot(hand))
    return elbow, wrist


def frange(lo, hi, step):
    step = abs(step) if hi >= lo else -abs(step)
    if step == 0:
        return [lo]
    out = []
    v = lo
    while (step > 0 and v <= hi + 1e-9) or (step < 0 and v >= hi - 1e-9):
        out.append(v)
        v += step
    return out


def solve(args):
    pose_file = A.load_pose(args.pose)
    bones, _pose, world, roll, comp = A.build_world(pose_file, roll=args.roll, comp=args.comp)
    target = [float(v) for v in args.target.split(",")]
    elbow_target = None
    if args.elbow_target:
        elbow_target = [float(v) for v in args.elbow_target.split(",")]
    bend_lo, bend_hi = [float(v) for v in args.bend.split(",")]

    def cost(arm_rot, fore_rot):
        elbow, wrist = chain(bones, world, args.side, arm_rot, fore_rot)
        d = sum((wrist[i] - target[i]) ** 2 for i in range(3))
        if elbow_target:
            d += 0.5 * sum((elbow[i] - elbow_target[i]) ** 2 for i in range(3))
        if elbow[1] < args.elbow_floor:
            d += 4.0 * (args.elbow_floor - elbow[1])
        return d, elbow, wrist

    best = None
    for step in (args.step,):
        if args.x_range:
            ax_lo, ax_hi = [int(v) for v in args.x_range.split(",")]
        else:
            ax_lo, ax_hi = -180, 180
        ax_r = range(ax_lo, ax_hi + 1, step)
        ay_r = range(-90, 91, step)
        az_r = range(-135, 136, step)
        for ax, ay, az in itertools.product(ax_r, ay_r, az_r):
            for bend in frange(bend_lo, bend_hi, max(step, 5)):
                fore = (0.0, 0.0, float(bend))
                d, elbow, wrist = cost((ax, ay, az), fore)
                if best is None or d < best[0]:
                    best = (d, (ax, ay, az), fore, elbow, wrist)
    # 局部细化（必须把前臂夹在 [bend_lo, bend_hi] 内：越界会让肘"反折"，见下方注释）
    d0, arm0, fore0, _e, _w = best
    lo, hi = min(bend_lo, bend_hi), max(bend_lo, bend_hi)
    for _ in range(3):
        for dx in (-3, -2, -1, 0, 1, 2, 3):
            for dy in (-3, -2, -1, 0, 1, 2, 3):
                for dz in (-3, -2, -1, 0, 1, 2, 3):
                    for db in (-8, -4, 0, 4, 8):
                        arm = (arm0[0] + dx, arm0[1] + dy, arm0[2] + dz)
                        bend = fore0[2] + db
                        if bend < lo or bend > hi:
                            # 肘只有一个弯折方向：这里不夹会得到"前臂反折"的姿势，
                            # 实测 swing/throw 因此在中段把前臂翻到 +12/+16，看起来像胳膊断了。
                            continue
                        fore = (0.0, 0.0, bend)
                        d, elbow, wrist = cost(arm, fore)
                        if d < d0:
                            d0, arm0, fore0, best = d, arm, fore, (d, arm, fore, elbow, wrist)
    d, arm, fore, elbow, wrist = best
    print(f"side={args.side} roll={roll:.1f} comp={comp:.2f}")
    print(f"上臂 {tuple(round(v, 1) for v in arm)}  前臂 z={fore[2]:.1f}")
    print(f"肘 {P.fmt(elbow)}  手腕 {P.fmt(wrist)}  目标 {P.fmt(target)}")
    print(f"误差 {math.sqrt(d):.2f}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pose", required=True)
    ap.add_argument("--side", required=True, choices=("L", "R"))
    ap.add_argument("--target", required=True, help="世界坐标 x,y,z")
    ap.add_argument("--elbow-target", default=None, help="可选：肘的目标 x,y,z")
    ap.add_argument("--elbow-floor", type=float, default=-4.0, help="肘低于此高度就惩罚")
    ap.add_argument("--bend", default="0,-120", help="前臂弯曲范围 lo,hi")
    ap.add_argument("--step", type=int, default=10)
    ap.add_argument("--x-range", default=None, help="上臂 X 的取值范围 lo,hi（避开 ±180 长弧）")
    ap.add_argument("--roll", type=float, default=None)
    ap.add_argument("--comp", type=float, default=None)
    args = ap.parse_args()
    solve(args)


if __name__ == "__main__":
    main()
