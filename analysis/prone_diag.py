#!/usr/bin/env python3
"""趴姿动画的关节体检。

对每个动作逐帧算：肘关节带符号弯曲角、肘部屈曲方向、上臂相对躯干的张角、
腕到肩距离、双手离头/离地距离、相邻帧最大骨角速度。

肘部符号角是关键：前臂绕 ``*Arm`` 的局部 Z 铰链旋转，
``atan2(dot(cross(u,f), h), dot(u,f))`` 恰好还原这个铰链角。

符号约定左右相反（模型左半身按 X 镜像，但局部坐标轴不镜像）：
**右臂屈曲为负、左臂屈曲为正**。实测：右手前臂 z=-45 手腕向内收，左手前臂 z=+45 才向内收。
所以"反折"的判据是——右臂 >0、左臂 <0。

用法：
  python3 analysis/prone_diag.py                       # 全部动作
  python3 analysis/prone_diag.py --pose analysis/prone/swing.json --steps 13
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
import prone_probe as PR
import obb_overlap as O

POSES = ["generic", "medical", "reload", "grenade", "swing", "throw"]


def _sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def _dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def _norm(v):
    n = math.sqrt(_dot(v, v)) or 1.0
    return (v[0] / n, v[1] / n, v[2] / n)


def joint(bones, world, arm, fore, hand):
    """返回 (肩, 肘, 腕, 带符号肘角°, 上臂相对躯干下轴夹角°, 腕到肩距离)。"""
    sh = P.pivot_world(world, bones, arm)
    el = P.pivot_world(world, bones, fore)
    wr = P.pivot_world(world, bones, hand)
    if sh is None or el is None or wr is None:
        return None
    u = _norm(_sub(el, sh))
    f = _norm(_sub(wr, el))
    h = _norm(R.mat_apply_dir(world[arm], (0.0, 0.0, 1.0)))
    signed = math.degrees(math.atan2(_dot(_cross(u, f), h), _dot(u, f)))
    down = _norm(_norm(R.mat_apply_dir(world["UpperBody"], (0.0, -1.0, 0.0))))
    spread = math.degrees(math.acos(max(-1.0, min(1.0, _dot(u, down)))))
    return sh, el, wr, signed, spread, math.sqrt(_dot(_sub(wr, sh), _sub(wr, sh)))


def frames(pose_file, steps):
    duration = float(pose_file.get("duration") or 0.0)
    if duration <= 0:
        return [0.0]
    return [duration * i / (steps - 1) for i in range(steps)]


def report(name, steps):
    pose_file = A.load_pose(os.path.join(os.path.dirname(os.path.abspath(__file__)), "prone", f"{name}.json"))
    times = frames(pose_file, steps)
    prev = {}
    print(f"\n=== {name}  roll={pose_file.get('roll', 'default')}  duration={pose_file.get('duration')} ===")
    print(f"{'t':>6} {'肘R':>7} {'张R':>6} {'肘L':>7} {'张L':>6} {'低点':>6} "
          f"{'手∩头':>6} {'手∩躯干':>7} {'腕R-头':>7} {'最大帧间角速度':>8}")
    worst = {"elbow": 0.0, "vel": 0.0, "head": 0.0, "torso": 0.0}
    for t in times:
        bones, _pose, world = PR.build_at(pose_file, t)
        m = P.metrics(bones, world)
        r = joint(bones, world, "RightArm", "RightForeArm", "RightHand")
        l = joint(bones, world, "LeftArm", "LeftForeArm", "LeftHand")
        head = O.report(bones, world, ["RightArm", "RightForeArm"], ["Head", "AllHead"])
        torso = O.report(bones, world, ["RightArm", "RightForeArm"],
                         ["UpBody", "UpperBody", "MAllBody"])
        hd = head[0][0] if head else 0.0
        td = torso[0][0] if torso else 0.0
        hw = P.pivot_world(world, bones, "Head")
        dist = math.sqrt(_dot(_sub(r[2], hw), _sub(r[2], hw))) if r and hw else 0.0
        # 帧间最大骨角速度（度/秒）
        vel = 0.0
        if prev:
            dt = max(1e-4, t - prev["t"])
            for bone, rot in prev["rot"].items():
                now = P.R.pose_channels(_pose.get(bone), [b for b in bones if b.name == bone][0])[0] \
                    if any(b.name == bone for b in bones) else None
                if now is None:
                    continue
                for a, b in zip(rot, now):
                    d = abs((b - a + 180.0) % 360.0 - 180.0)
                    vel = max(vel, d / dt)
        prev = {"t": t,
                "rot": {b: P.R.pose_channels(_pose.get(b), [x for x in bones if x.name == b][0])[0]
                        for b in _pose if any(x.name == b for x in bones)}}
        worst["elbow"] = max(worst["elbow"], r[3] if r else 0.0)
        worst["vel"] = max(worst["vel"], vel)
        worst["head"] = max(worst["head"], hd)
        worst["torso"] = max(worst["torso"], td)
        print(f"{t:6.3f} {r[3]:7.1f} {r[4]:6.1f} {l[3]:7.1f} {l[4]:6.1f} "
              f"{m['min_y']:6.2f} {hd:6.2f} {td:7.2f} {dist:7.2f} {vel:8.0f}")
    print(f"  最差：肘符号角 {worst['elbow']:.1f}°（右臂 >0 或左臂 <0 即反折）｜帧间角速度 {worst['vel']:.0f}°/s"
          f"｜手∩头 {worst['head']:.2f}｜手∩躯干 {worst['torso']:.2f}")
    return worst


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pose", default=None)
    ap.add_argument("--steps", type=int, default=7)
    args = ap.parse_args()
    if args.pose:
        name = os.path.splitext(os.path.basename(args.pose))[0]
        report(name, args.steps)
    else:
        for name in POSES:
            report(name, args.steps)


if __name__ == "__main__":
    main()
