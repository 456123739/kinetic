#!/usr/bin/env python3
"""逐帧数值体检：接地、刀尖、头侧倾、手/头相交。

数值先过，再谈好不好看——肉眼在 300px 的格子里看不出"刀尖进地 1.2 格"。

用法：
  python3 analysis/prone_check.py swing
  python3 analysis/prone_check.py medical --frames 12
"""
from __future__ import annotations

import argparse
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import prone_author as A
import prone_pose as P
import prone_review as V

BLADE_LENGTH = 16.0   # 刀身从握点起的长度（像素单位，见 sword_model.py）


def pivot(bones, world, name):
    return P.pivot_world(world, bones, name)




HEAD_BONES = {"Head", "AllHead", "MHead", "Hat", "Face"}
RIGHT_ARM_PREFIXES = ("RightArm", "RightFore", "RightHand", "RightSleeve", "rightFore")


def bounds(verts, predicate):
    pts = [p for n, ps in verts if predicate(n) for p in ps]
    if not pts:
        return None
    return tuple((min(p[i] for p in pts), max(p[i] for p in pts)) for i in range(3))


def overlap(a, b):
    if a is None or b is None:
        return 0.0
    v = 1.0
    for i in range(3):
        v *= max(0.0, min(a[i][1], b[i][1]) - max(a[i][0], b[i][0]))
    return v


def head_tilt_deg(world):
    """头的右轴与水平面的夹角：0° = 直立，90° = 耳朵贴地。"""
    m = world.get("Head")
    if m is None:
        return float("nan")
    # 行主序 4x4：局部 +X（头的右方向）= 第 0 列
    rx = (m[0], m[1], m[2])
    n = math.sqrt(sum(c * c for c in rx)) or 1.0
    return math.degrees(math.asin(max(-1.0, min(1.0, rx[1] / n))))


def forearm_dir(bones, world):
    """右前臂朝手腕的单位方向（世界）——刀身沿小臂延长线。"""
    try:
        a = P.pivot_world(world, bones, "RightForeArm")
        b = P.pivot_world(world, bones, "RightHand")
    except Exception:
        return None
    v = (b[0] - a[0], b[1] - a[1], b[2] - a[2])
    n = math.sqrt(sum(c * c for c in v)) or 1.0
    return (v[0] / n, v[1] / n, v[2] / n)


def hand_pos(bones, world):
    try:
        return P.pivot_world(world, bones, "RightHand")
    except Exception:
        return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("pose")
    ap.add_argument("--frames", type=int, default=13)
    args = ap.parse_args()

    path = args.pose
    if not os.path.exists(path):
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "prone", path + ".json")
    pose_file = A.load_pose(path)
    duration = pose_file.get("duration") or 1.0

    has_sword = "swing" in os.path.basename(path) or "sword" in os.path.basename(path)
    import sword_model
    print(f"{'t':>6} {'接地':>7} {'刀尖y':>7} {'刀尖z':>7} {'头侧倾':>7} {'右手y':>7} {'右手z':>7}  手臂方向")
    # 动画里 comp 是一个常量（wrap 时按首帧算一次），所以体检也必须固定它，
    # 否则每帧重算会把"这一帧其实陷进地里"抹平。
    _, _, _, baked = V.world_at(pose_file, min(A.resolved_targets(pose_file).get('RightArm')
                                              or {'0.0': 0} and [0.0]) or 0.0)
    worst_ground = 1e9
    worst_tip = 1e9
    head_hits = []
    for i in range(args.frames):
        t = duration * i / (args.frames - 1)
        bones, world, roll, comp = V.world_at(pose_file, t, comp=baked)
        low = A.ground_min(bones, world, pose_file)
        hand = hand_pos(bones, world)
        d = forearm_dir(bones, world)
        tip = sword_model.tip_world(world, bones) if has_sword else None
        tilt = head_tilt_deg(world)
        verts = P.all_vertices(bones, world)
        hb = bounds(verts, lambda n: n in HEAD_BONES or n.startswith("Hair"))
        ab = bounds(verts, lambda n: n == "RightHand")
        ov = overlap(hb, ab)
        if ov > 0.01:
            head_hits.append((t, ov))
        worst_ground = min(worst_ground, low)
        if tip:
            worst_tip = min(worst_tip, tip[1])
        print(f"{t:6.3f} {low:7.2f} "
              f"{(tip[1] if tip else float('nan')):7.2f} {(tip[2] if tip else float('nan')):7.2f} "
              f"{tilt:7.1f} {(hand[1] if hand else float('nan')):7.2f} {(hand[2] if hand else float('nan')):7.2f}  "
              f"{'(%.2f,%.2f,%.2f)' % d if d else '-'}")
    print(f"\n最低接地 {worst_ground:.2f}（要求 ≥ 0），最低刀尖 {worst_tip:.2f}，"
          f"右手/头 AABB 相交 {len(head_hits)}/{args.frames}")
    if head_hits:
        print("  相交帧:", ", ".join(f"{t:.3f}({v:.1f})" for t, v in head_hits))
    if worst_ground < -0.01:
        print("!! 有骨骼穿地")
    if has_sword and worst_tip < 0:
        print("  刀尖进地：需要调整预备位/弧线")


if __name__ == "__main__":
    main()
