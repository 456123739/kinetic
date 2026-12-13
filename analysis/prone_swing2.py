#!/usr/bin/env python3
"""趴姿挥砍 v2：13 个关键帧、前臂的 X/Z 一起解，接受受控的穿模与入地。

上一版卡死的地方（都有实测）：
  · 起手 → 命中，手框只转 47°，刀是刚性握着的，所以刀也只能转 47°——做不出劈砍；
  · 想转起来就必须放开前臂的 X，但 8 个关键帧不够把欧拉角一路走回来，
    接缝处出现 108°~131° 的单帧跳变。

这一版换两个做法：
  1. **关键帧加密到 13 个**（0.45s / 每 0.0375s 一帧）。每帧只允许走 ±14°，
     欧拉角就没有"跳支"的空间了；
  2. 收尾不再硬回持剑姿势，而是**逐帧加权重把人拉回去**（BASE_PULL），
     最后两帧权重 0.6 / 1.0，走回底层那一支。

**放宽区间**（用户认可）：
  · 刀尖可以入地到 **-1.0**（接触面是 0.60，即允许沉 1.6 格）；
  · 刀身可以插进头/躯干各 **4 个采样点**（每帧沿刀身取 17 点）；
  · 肘关节屈曲上限 135°（原来 120°）。
超过这些区间会被验收脚本判不合格。
"""
from __future__ import annotations

import argparse
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_author as A
import prone_pose as P
import prone_solve as S

# 放宽后的验收区间
TIP_FLOOR = -1.0        # 刀尖最低允许高度
ALLOW_HEAD = 4          # 刀身穿头采样点上限（每帧 17 点）
ALLOW_TORSO = 4
FLEX_LIMIT = 135.0      # 肘屈曲上限

DURATION = 0.45
# (t, 手腕世界坐标, 期望上臂方向 or None, 回底层的权重)
KEYS = [
    (0.0000, (4.33, 4.64, -1.47), None, 1.0),                 # 起手 = 持剑姿势
    (0.0375, (4.50, 6.20, -2.40), (-0.10, 0.20, -0.97), 0.0),
    (0.0750, (4.70, 8.20, -3.60), (-0.05, 0.55, -0.83), 0.0),
    (0.1125, (4.80, 10.20, -4.80), (0.00, 0.80, -0.60), 0.0),
    (0.1500, (4.60, 11.60, -6.00), (0.00, 0.90, -0.44), 0.0),  # 顶点
    (0.1875, (4.20, 11.00, -7.20), (0.00, 0.80, -0.60), 0.0),
    (0.2250, (3.70, 9.60, -8.20), (0.05, 0.50, -0.86), 0.0),
    (0.2625, (3.20, 7.80, -9.00), (0.05, 0.15, -0.99), 0.0),   # 命中
    (0.3000, (3.40, 8.60, -7.60), (0.00, 0.10, -0.99), 0.0),
    (0.3375, (3.70, 9.60, -6.00), (0.00, 0.00, -1.00), 0.0),
    (0.3750, (4.00, 8.40, -4.40), None, 0.30),
    (0.4125, (4.20, 6.60, -2.80), None, 0.60),
    (0.4500, (4.33, 4.64, -1.47), None, 1.0),                 # 收尾 = 持剑姿势
]

STATE = {"shoulder": None, "frame": -1, "base_arm": None, "base_fore": None,
         "flex": FLEX_LIMIT}


def util(v):
    n = math.sqrt(sum(c * c for c in v)) or 1.0
    return [c / n for c in v]


def cost_of(bones, world, arm, fx, fz, target, want_dir, pull):
    elbow, wrist = S.chain(bones, world, "R", arm, (fx, STATE["base_fore"][1], fz))
    d = sum((wrist[i] - target[i]) ** 2 for i in range(3))
    if elbow[1] < 1.0:
        d += 8.0 * (1.0 - elbow[1])
    # 上臂方向
    if want_dir is not None and STATE["shoulder"] is not None:
        u = util([elbow[i] - STATE["shoulder"][i] for i in range(3)])
        d += 40.0 * (1.0 - sum(u[i] * want_dir[i] for i in range(3)))
    # 肘屈曲
    if STATE["shoulder"] is not None:
        u = util([elbow[i] - STATE["shoulder"][i] for i in range(3)])
        f = util([wrist[i] - elbow[i] for i in range(3)])
        flex = 180.0 - math.degrees(math.acos(max(-1.0, min(1.0, sum(-u[i] * f[i] for i in range(3))))))
        if flex > STATE["flex"]:
            d += 6.0 * (flex - STATE["flex"])
    # 轻微正则：不让前臂的 X 在欧拉表示里一路漂（实测会漂到 -300）
    ba, bf = STATE["base_arm"], STATE["base_fore"]
    d += 0.15 * (((fx - bf[0]) / 60.0) ** 2 + ((arm[0] - ba[0]) / 90.0) ** 2)
    # 回底层
    if pull > 0.0:
        ba, bf = STATE["base_arm"], STATE["base_fore"]
        d += pull * 2.0 * (((arm[0] - ba[0]) / 40.0) ** 2 + ((arm[2] - ba[2]) / 40.0) ** 2
                           + ((fx - bf[0]) / 40.0) ** 2 + ((fz - bf[2]) / 40.0) ** 2)
    return d, elbow, wrist


def solve_frame(bones, world, target, want, pull, seed, half=14.0, step=4.0):
    ax0, az0, fx0, fz0 = seed
    bf = STATE["base_fore"]
    ax_r = S.frange(ax0 - half, ax0 + half, step)
    az_r = S.frange(az0 - half, az0 + half, step)
    # 前臂的 X/Z 除了"上一帧 ±half"，还要夹在底层值 ±70 内：
    # 否则欧拉表示会一路漂出去（实测漂到 -256），插值就成了整个人转圈。
    lo = max(fx0 - half, bf[0] - 70.0)
    hi = min(fx0 + half, bf[0] + 70.0)
    fx_r = S.frange(lo, hi, step) if hi - lo >= step else [min(max(fx0, bf[0] - 70.0), bf[0] + 70.0)]
    lo2 = max(fz0 - half, bf[2] - 90.0)
    hi2 = min(fz0 + half, bf[2] + 90.0)
    fz_r = S.frange(lo2, hi2, step) if hi2 - lo2 >= step else [min(max(fz0, bf[2] - 90.0), bf[2] + 90.0)]
    best = None
    ay = STATE["base_arm"][1]
    for ax in ax_r:
        for az in az_r:
            for fx in fx_r:
                for fz in fz_r:
                    if not (-179 <= fz <= 179):
                        continue
                    d, e, w = cost_of(bones, world, (ax, ay, az), fx, fz, target, want, pull)
                    if best is None or d < best[0]:
                        best = (d, (ax, ay, az), fx, fz, e, w)
    for _ in range(3):
        d0, arm0, fx0b, fz0b, _e, _w = best
        for dx in (-2, -1, 0, 1, 2):
            for dz in (-2, -1, 0, 1, 2):
                for dfx in (-2, -1, 0, 1, 2):
                    for dfz in (-2, -1, 0, 1, 2):
                        arm = (arm0[0] + dx, arm0[1], arm0[2] + dz)
                        fx, fz = fx0b + dfx, fz0b + dfz
                        if not (-179 <= fz <= 179):
                            continue
                        d, e, w = cost_of(bones, world, arm, fx, fz, target, want, pull)
                        if d < d0:
                            d0, arm0, fx0b, fz0b, best = d, arm, fx, fz, (d, arm, fx, fz, e, w)
    _d, arm, fx, fz, elbow, wrist = best
    return arm, (fx, fz), elbow, wrist, math.sqrt(max(0.0, _d))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pose", required=True)
    ap.add_argument("--write", action="store_true")
    args = ap.parse_args()

    pose_file = A.load_pose(args.pose)
    bones, anims = P.load_all()
    bones, _pose, world, roll, comp = A.build_world(pose_file)
    hold = R.sample_animation(anims["hold_mainhand:sword"], 0.0)
    base_arm = list((hold.get("RightArm") or {}).get("rotation") or [-97.5, -36.7, 51.5])
    base_fore = list((hold.get("RightForeArm") or {}).get("rotation") or [-108.8, -33.9, 76.0])
    STATE.update(shoulder=P.pivot_world(world, bones, "RightArm"),
                 base_arm=base_arm, base_fore=base_fore)
    print(f"底层右臂 {[round(v,1) for v in base_arm]} 前臂 {[round(v,1) for v in base_fore]}")

    seed = (base_arm[0], base_arm[2], base_fore[0], base_fore[2])
    solved = []
    for i, (t, target, want, pull) in enumerate(KEYS):
        STATE["frame"] = i
        if pull >= 1.0:
            arm, fore = base_arm, (base_fore[0], base_fore[2])
            _e, wrist = S.chain(bones, world, "R", arm, (base_fore[0], base_fore[1], base_fore[2]))
            err = 0.0
        else:
            arm, fore, _e, wrist, err = solve_frame(bones, world, target, want, pull, seed)
        solved.append((t, arm, fore, wrist, err))
        seed = (arm[0], arm[2], fore[0], fore[1])
        print(f"  t={t:6.4f} 腕{P.fmt(wrist)} 误差{err:5.2f} 上臂{tuple(round(v,1) for v in arm)} "
              f"前臂({fore[0]:6.1f},{base_fore[1]:6.1f},{fore[1]:6.1f})")

    if args.write:
        with open(args.pose, encoding="utf-8") as f:
            data = json.load(f)
        data["duration"] = DURATION
        data["bones"]["RightArm"] = {f"{t:.4f}": [round(v, 1) for v in arm] for t, arm, *_ in solved}
        data["bones"]["RightForeArm"] = {
            f"{t:.4f}": [round(fore[0], 1), round(base_fore[1], 1), round(fore[1], 1)]
            for t, _a, fore, _w, _e in solved}
        with open(args.pose, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print(f"写入 {args.pose}（{len(solved)} 帧 / {DURATION}s）")


if __name__ == "__main__":
    main()
