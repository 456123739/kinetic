#!/usr/bin/env python3
"""匍匐姿态/动画的逐帧可视化。

两个用途：
  strip  —— 把一个 pose 文件按时间采样，横排成一条图带，用来判断动作是否连贯；
  probe  —— 固定底座（shared.json），只改右臂三元组，横排标定欧拉轴的实际指向。

渲染语义与 prone_author.build_world 一致（roll 侧滚 + 按最低点贴地）。

用法：
  python3 analysis/prone_probe.py strip --pose analysis/prone/swing.json --steps 7 --out /tmp/a.png
  python3 analysis/prone_probe.py probe --angles "-40,0,0" "-40,0,40" --out /tmp/b.png
"""
from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_author as A
import prone_pose as P

SHARED = os.path.join(os.path.dirname(os.path.abspath(__file__)), "prone", "shared.json")


def build_at(pose_file, t, roll=None, comp=None):
    """(bones, pose, world)。按时间 t 采样所有通道；roll/comp 缺省时用 pose 文件的。"""
    bones, anims = P.load_all()
    use_roll = pose_file.get("roll", 0.0) if roll is None else roll
    live = A.live_pose_of(pose_file, bones, anims)
    pose = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in live.items()}
    for name, chans in A.resolved_targets(pose_file).items():
        pose[name] = {"rotation": A.sample(chans, t)}
    if use_roll:
        pose["MAllBody"] = {"rotation": [0.0, -use_roll, 0.0], "position": [0.0, 0.0, 0.0]}
        world = P.world_matrices(bones, pose)
        low = min(min(p[1] for p in pts) for n, pts in P.all_vertices(bones, world)
                  if n not in P.EXCLUDE_BODY)
        use_comp = (A.GROUND_FLOAT - low) if comp is None else comp
        pose["MAllBody"]["position"] = [0.0, 0.0, use_comp]
    return bones, pose, P.world_matrices(bones, pose)


def frame(bones, world, size, yaw, pitch, dist, zoom, texture=None, ground=True):
    return P.render_fixed(bones, world, size=size, yaw=yaw, pitch=pitch,
                          dist=dist, zoom=zoom, center=(0, 6, 6), texture=texture,
                          ground=ground)


def cmd_strip(args):
    texture = R.Texture(args.texture) if args.texture else None
    pose_file = A.load_pose(args.pose)
    duration = float(pose_file.get("duration") or 0.0)
    if args.at:
        times = [float(v) for v in args.at.replace(",", " ").split()]
    else:
        if duration <= 0:
            raise SystemExit("pose 文件没有 duration")
        steps = max(2, args.steps)
        times = [duration * i / (steps - 1) for i in range(steps)]
    cells = []
    for t in times:
        bones, _pose, world = build_at(pose_file, t, roll=args.roll, comp=args.comp)
        cells.append(frame(bones, world, args.size, args.yaw, args.pitch, args.dist, args.zoom,
                           texture=texture, ground=not args.no_ground))
        print(f"t={t:5.3f}s 渲染完成")
    rgb, w, h = R.compose([cells], args.size, args.size)
    R.write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h}) 时间点 {[round(t, 3) for t in times]}")


def cmd_metrics(args):
    import obb_overlap as O
    pose_file = A.load_pose(args.pose)
    duration = float(pose_file.get("duration") or 0.0)
    steps = max(2, args.steps)
    times = [duration * i / (steps - 1) for i in range(steps)] if duration > 0 else [0.0]
    for t in times:
        bones, _pose, world = build_at(pose_file, t, roll=args.roll, comp=args.comp)
        m = P.metrics(bones, world)
        head = O.report(bones, world, ["RightArm", "RightForeArm"], ["Head", "AllHead"])
        torso = O.report(bones, world, ["RightArm", "RightForeArm"],
                         ["UpBody", "UpperBody", "MAllBody"])
        hd = head[0][0] if head else 0.0
        td = torso[0][0] if torso else 0.0
        hpair = f"{head[0][1]}/{head[0][2]}" if head else "-"
        tpair = f"{torso[0][1]}/{torso[0][2]}" if torso else "-"
        print(f"t={t:5.3f} 最低 {m['min_y']:6.2f} 右手 {P.fmt(m['right_hand'])} "
              f"臂∩头 {hd:5.2f} ({hpair}) 臂∩躯干 {td:5.2f} ({tpair})")


def cmd_probe(args):
    base = A.load_pose(SHARED)
    cells = []
    for spec in [a for a in args.angles.replace(";", " ").split() if a]:
        x, y, z = (float(v) for v in spec.split(","))
        pose_file = dict(base)
        bones_override = dict(base.get("bones") or {})
        bones_override["RightArm"] = [x, y, z]
        bones_override["RightForeArm"] = [0.0, 0.0, -40.0]
        pose_file["bones"] = bones_override
        pose_file["legs"] = True
        bones, _pose, world = build_at(pose_file, 0.0, roll=args.roll, comp=args.comp)
        cells.append(frame(bones, world, args.size, args.yaw, args.pitch, args.dist, args.zoom))
        print(f"右臂 {spec} 渲染完成")
    rgb, w, h = R.compose([cells], args.size, args.size)
    R.write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h}) 角度 {args.angles}")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)

    def common(p):
        p.add_argument("--out", required=True)
        p.add_argument("--size", type=int, default=220)
        p.add_argument("--yaw", type=float, default=90.0)
        p.add_argument("--pitch", type=float, default=18.0)
        p.add_argument("--dist", type=float, default=300.0)
        p.add_argument("--zoom", type=float, default=1.0)
        p.add_argument("--roll", type=float, default=None)
        p.add_argument("--comp", type=float, default=None)
        p.add_argument("--texture", default=None, help="皮肤 PNG 路径；不给则按骨骼分色")

    strip = sub.add_parser("strip")
    strip.add_argument("--pose", required=True)
    strip.add_argument("--steps", type=int, default=7)
    strip.add_argument("--at", default=None, help="只渲染这些时刻，逗号或空格分隔，例如 \"0.06 0.12\"")
    strip.add_argument("--no-ground", action="store_true", help="不画地面棋盘格")
    common(strip)
    strip.set_defaults(func=cmd_strip)

    metrics = sub.add_parser("metrics")
    metrics.add_argument("--pose", required=True)
    metrics.add_argument("--steps", type=int, default=7)
    common(metrics)
    metrics.set_defaults(func=cmd_metrics)

    probe = sub.add_parser("probe")
    probe.add_argument("--angles", required=True,
                        help="用分号或空格分隔的 x,y,z 三元组，例如 \"0,0,0;-45,0,0\"")
    common(probe)
    probe.set_defaults(func=cmd_probe)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
