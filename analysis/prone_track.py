#!/usr/bin/env python3
"""沿世界轨迹追踪右臂：全局粗搜首帧，之后每帧只在上帧邻域内局部搜索。

为什么需要它：prone_solve 每帧独立做全局搜索，同一末端位置有多个欧拉解，
相邻关键帧会落到差 200°+ 的分支上（实测 -71 → +161），逐分量插值就是"一闪到终点"。
这里把搜到的解当作下一帧的起点，欧拉角因此天然连续。

输出：每帧的 (上臂 xyz, 前臂 z) 与手腕/肘位置。
"""
from __future__ import annotations

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import prone_author as A
import prone_pose as P
import prone_solve as S


def track(pose_path, targets, y_fixed=-30.0, bend=(-110, 0), elbow_floor=1.5,
          window=30, step=5):
    pose_file = A.load_pose(pose_path)
    bones, _pose, world, roll, comp = A.build_world(pose_file)

    def cost(arm, b):
        elbow, wrist = S.chain(bones, world, "R", arm, (0.0, 0.0, float(b)))
        d = sum((wrist[i] - target[i]) ** 2 for i in range(3))
        if elbow[1] < elbow_floor:
            d += 4.0 * (elbow_floor - elbow[1])
        return d, elbow, wrist

    lo, hi = min(bend), max(bend)
    results = []
    prev = None
    for target in targets:
        best = None
        if prev is None:
            ax_r = range(-180, 181, 10)
            az_r = range(-135, 136, 10)
            b_r = S.frange(lo, hi, 10)
            for ax in ax_r:
                for az in az_r:
                    for b in b_r:
                        d, e, w = cost((ax, y_fixed, az), b)
                        if best is None or d < best[0]:
                            best = (d, (float(ax), y_fixed, float(az)), float(b), e, w)
        else:
            ax_r = S.frange(prev[0] - window, prev[0] + window, step)
            az_r = S.frange(prev[2] - window, prev[2] + window, step)
            b_r = S.frange(max(lo, prev[3] - window), min(hi, prev[3] + window), step)
            for ax in ax_r:
                for az in az_r:
                    for b in b_r:
                        d, e, w = cost((ax, y_fixed, az), b)
                        if best is None or d < best[0]:
                            best = (d, (ax, y_fixed, az), float(b), e, w)
        d0, arm0, b0, _e, _w = best
        for _ in range(2):  # 细化
            for dx in (-2, -1, 0, 1, 2):
                for dz in (-2, -1, 0, 1, 2):
                    for db in (-4, -2, 0, 2, 4):
                        arm = (arm0[0] + dx, arm0[1], arm0[2] + dz)
                        b = b0 + db
                        if b < lo or b > hi:
                            continue
                        d, e, w = cost(arm, b)
                        if d < d0:
                            d0, arm0, b0, best = d, arm, b, (d, arm, b, e, w)
        _d, arm, b, elbow, wrist = best
        results.append((arm, b, elbow, wrist))
        prev = (arm[0], arm[1], arm[2], b)
        print(f"目标 {P.fmt(target)} -> 上臂 {tuple(round(v,1) for v in arm)} 前臂 {b:6.1f} "
              f"肘 {P.fmt(elbow)} 手腕 {P.fmt(wrist)} 误差 {_d**0.5:.2f}")
    return results


if __name__ == "__main__":
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--pose", required=True)
    ap.add_argument("--targets", required=True, help="分号分隔的 x,y,z")
    ap.add_argument("--y", type=float, default=-30.0, help="固定的上臂 Y（刀身朝向）")
    ap.add_argument("--bend", default="-110,0")
    args = ap.parse_args()
    lo, hi = (float(v) for v in args.bend.split(","))
    targets = [[float(v) for v in part.split(",")]
               for part in args.targets.replace(";", " ").split() if part]
    track(args.pose, targets, y_fixed=args.y, bend=(lo, hi))
