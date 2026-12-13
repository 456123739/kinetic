#!/usr/bin/env python3
"""匍匐动画的验收图：把"侧滚过程"或"时间轴过程"逐帧拼成一张，供逐帧人工检查。

侧躺类（medical / reload / grenade）：
    python3 analysis/prone_qa.py analysis/prone/medical.json --live "use_mainhand:medical@0.62" --out /tmp/qa_med.png
    → 6 段 roll（0/20/40/60/80/100%）× 2 个视角（侧视 90、右前 145）

挥砍（absolute）：
    python3 analysis/prone_qa.py analysis/prone/swing.json --out /tmp/qa_swing.png
    → 6 个时间点 × 2 个视角
"""
from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_author as A
import prone_pose as P


def frame(bones, world, yaw, size, pitch=22.0, dist=300.0):
    return P.render_fixed(bones, world, size=size, yaw=yaw, pitch=pitch, dist=dist, center=(0, 6, 6))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("pose")
    ap.add_argument("--out", required=True)
    ap.add_argument("--live", action="append", default=[])
    ap.add_argument("--steps", type=int, default=6)
    ap.add_argument("--size", type=int, default=260)
    ap.add_argument("--comp", type=float, default=None)
    ap.add_argument("--pitch", type=float, default=22.0)
    ap.add_argument("--dist", type=float, default=300.0)
    ap.add_argument("--views", default="90,145", help="逗号分隔的相机 yaw")
    args = ap.parse_args()

    pose_file = A.load_pose(args.pose)
    absolute = bool(pose_file.get("absolute"))
    rows = []
    for i in range(args.steps):
        t = i / (args.steps - 1)
        bones, anims = P.load_all()
        if absolute:
            duration = float(pose_file.get("duration") or 0.7)
            bones, _p, world, _r, _c = A.build_world(pose_file, time=t * duration)
            label = f"t={t*duration:.2f}s"
        else:
            live = A.live_pose_of(pose_file, bones, anims)
            targets = A.resolved_targets(pose_file)
            roll = pose_file.get("roll", 0.0)
            comp = A.build_world(pose_file)[4]
            pose = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in live.items()}
            for name, chans in targets.items():
                value = A.sample(chans, min(chans))
                cur = pose.get(name, {}).get("rotation") or [0.0, 0.0, 0.0]
                pose[name] = {"rotation": [cur[a] * (1 - t) + value[a] * t for a in range(3)]}
            pose["MAllBody"] = {"rotation": [0.0, -roll * t, 0.0], "position": [0.0, 0.0, comp * t]}
            world = P.world_matrices(bones, pose)
            label = f"roll={t*100:.0f}%"
        row = []
        for yaw in [float(v) for v in args.views.split(",") if v.strip()]:
            rgb, w, h = frame(bones, world, yaw, args.size, args.pitch, args.dist)
            row.append((rgb, w, h))
        rows.append(row)
        print(label)
    rgb, w, h = R.compose(rows, args.size, args.size)
    R.write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h})")


if __name__ == "__main__":
    main()
