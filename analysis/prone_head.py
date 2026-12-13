#!/usr/bin/env python3
"""解「侧躺时头朝哪」：给定想看的俯仰角，求 Head 的 (X, Y, Z)。

为什么不用 head_roll 那一套：侧躺时 Head 的 Y 通道（绕身体长轴）会把头**转到肩膀上**——
实测右臂与头部的穿模从 1.7（爬行基线）涨到 4.4，看起来就是"胳膊埋在脑袋里"。
人侧躺想看前方，是绕**世界竖直轴**转头（"回头看"），落到骨骼上就是 Head 的 X/Z 组合。
"""
from __future__ import annotations
import argparse, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import prone_author as A
import prone_pose as P
import obb_overlap as OB

HEAD = {'Head', 'Hat', 'Face', 'AllHead'}
RARM = {'RightArm', 'RightSleeve', 'RightForeArm', 'rightForeSleeve', 'RightHand'}


def solve(pose_path, pitch_deg, tol=0.12):
    """pitch_deg: 视线俯仰，正=向下看。返回 (x, y, z, 误差, 肩部穿模)。"""
    pf = A.load_pose(pose_path)
    bones, anims = P.load_all()
    live = A.live_pose_of(pf, bones, anims)
    targets = A.resolved_targets(pf)
    roll = pf['roll']
    comp = A.build_world(pf)[4]
    # 必须与 build_world 完全一致：底层是「爬行姿势 + 动作动画」，漏掉 Root 会让整条链错位
    base = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in live.items()}
    for n, ch in targets.items():
        if n != 'Head':
            base[n] = {'rotation': list(A.sample(ch, min(ch)))}
    base['MAllBody'] = {'rotation': [0, -roll, 0], 'position': [0, 0, comp]}

    def probe(hx, hy, hz):
        pose = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in base.items()}
        pose['AllHead'] = {'rotation': [0, 0, 0]}
        pose['Head'] = {'rotation': [hx, hy, hz]}
        w = P.world_matrices(bones, pose)
        fwd = P.dir_world(w, 'Head', (0, 0, -1))
        ov = max([x[0] for x in OB.report(bones, w, RARM, HEAD)], default=0.0)
        return fwd, ov

    best = None
    for hy in (0.0, 6.0, 10.0, 15.0, 20.0):
        for hx in range(-140, -9, 5):
            for hz in range(-150, 151, 5):
                fwd, ov = probe(hx, hy, hz)
                if abs(fwd[0]) > tol or fwd[2] > -0.9:
                    # 必须真的朝前：fwd[2] 为正说明脸朝后（180° 翻转也是"俯仰 0°"）
                    continue
                pitch = P.R.math.degrees(P.R.math.asin(max(-1.0, min(1.0, -fwd[1]))))
                if abs(pitch - pitch_deg) > 3.0:
                    continue
                cost = ov * 3.0 + abs(fwd[0]) * 5.0
                if best is None or cost < best[0]:
                    best = (cost, hx, hy, hz, pitch, ov, fwd)
    if best is None:
        raise SystemExit(f"没有找到视线俯仰 {pitch_deg}° 的解")
    _c, hx, hy, hz, pitch, ov, fwd = best
    return hx, hy, hz, pitch, ov, fwd


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('pose')
    ap.add_argument('--pitch', type=float, required=True, help='视线俯仰，正=向下')
    args = ap.parse_args()
    hx, hy, hz, pitch, ov, fwd = solve(args.pose, args.pitch)
    print(f"Head = [{hx}, {hy}, {hz}]  视线 {pitch:.1f}°  肩部穿模 {ov:.2f}  脸 {tuple(round(v, 2) for v in fwd)}")


if __name__ == '__main__':
    main()
