#!/usr/bin/env python3
"""在"不穿模"的约束下摆手臂：目标点 + 惩罚穿模/穿地，网格搜索。

与 prone_solve 的区别：prone_solve 只求解到达目标点，不检查手臂与头/躯干的
真实相交；这里把 OBB 相交深度作为代价，因此能给出"够得着且不穿模"的姿势。

用法：
  python3 analysis/prone_fit.py --pose analysis/prone/medical.json --side R \
      --target 6.5,6.5,0.5 --weight-target 1.0
"""
from __future__ import annotations
import argparse, itertools, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import prone_author as A
import prone_pose as P
import obb_overlap as OB

HEAD = {'Head', 'Hat', 'Face'}
TORSO = {'UpBody', 'UpperBody', 'Jacket'}
GROUP = {
    'L': {'LeftArm', 'LeftSleeve', 'LeftForeArm', 'LeftForeSleeve', 'LeftHand'},
    'R': {'RightArm', 'RightSleeve', 'RightForeArm', 'rightForeSleeve', 'RightHand'},
}


def build(pose_file, side, arm, fore):
    pf = A.load_pose(pose_file) if isinstance(pose_file, str) else pose_file
    bones, pose, world, roll, comp = A.build_world(pf)
    pose = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in pose.items()}
    pose[side + 'Arm'] = {'rotation': list(arm)}
    pose[side + 'ForeArm'] = {'rotation': [0.0, 0.0, fore]}
    world = P.world_matrices(bones, pose)
    return bones, world, pose


def cost(pose_file, side, arm, fore, target, w_target, w_clip):
    bones, world, _pose = build(pose_file, side, arm, fore)
    m = P.metrics(bones, world)
    hand = m['right_hand'] if side == 'R' else m['left_hand']
    d = sum((hand[i] - target[i]) ** 2 for i in range(3)) ** 0.5
    clip = 0.0
    for other in (HEAD, TORSO):
        for depth, _a, _b in OB.report(bones, world, GROUP[side], other):
            if depth > 0:
                clip += depth
    ground = max(0.0, -(m['min_y']))
    return w_target * d + w_clip * clip + 3.0 * ground, hand, round(m['min_y'], 2), round(clip, 1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--pose', required=True)
    ap.add_argument('--side', required=True, choices=('L', 'R'))
    ap.add_argument('--target', required=True, help='x,y,z')
    ap.add_argument('--weight-target', type=float, default=1.0)
    ap.add_argument('--weight-clip', type=float, default=6.0)
    ap.add_argument('--step', type=int, default=20)
    args = ap.parse_args()
    target = [float(v) for v in args.target.split(',')]

    best = None
    for ax in range(-360, 181, args.step):
        for ay in (0, 40, -40):
            for az in range(-180, 121, args.step):
                for fore in (-160, -120, -80, -40, 0):
                    c, hand, my, clip = cost(args.pose, args.side, (ax, ay, az), fore,
                                             target, args.weight_target, args.weight_clip)
                    if best is None or c < best[0]:
                        best = (c, (ax, ay, az), fore, hand, my, clip)
    c, arm, fore, hand, my, clip = best
    print(f"最佳 arm={arm} fore={fore}")
    print(f"  手 {tuple(round(v, 1) for v in hand)}  目标 {tuple(target)}  最低 {my}  穿模合计 {clip}")
    # 局部细化
    a0, f0 = arm, fore
    for _ in range(2):
        for dx in (-10, -5, 0, 5, 10):
            for dy in (-10, 0, 10):
                for dz in (-10, -5, 0, 5, 10):
                    for df in (-20, -10, 0, 10, 20):
                        arm2 = (a0[0] + dx, a0[1] + dy, a0[2] + dz)
                        f2 = f0 + df
                        c2, hand2, my2, clip2 = cost(args.pose, args.side, arm2, f2, target,
                                                     args.weight_target, args.weight_clip)
                        if c2 < c:
                            c, a0, f0, hand, my, clip = c2, arm2, f2, hand2, my2, clip2
    print(f"细化 arm={a0} fore={f0}")
    print(f"  手 {tuple(round(v, 1) for v in hand)}  最低 {my}  穿模合计 {clip}")


if __name__ == '__main__':
    main()
