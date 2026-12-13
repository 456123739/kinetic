#!/usr/bin/env python3
"""重解趴姿挥砍的右臂弧线：以"爬行支撑位"为首末帧，中段按逐帧手位求解。

为什么不能只改几个欧拉角：
  · 底层（爬行/持枪）姿势里右手在 (3.5, 11.6, -10.1)，而旧弧线的首帧在 (5.0, 9.6, +5.0)——
    挥砍一开始右手就瞬移 15.3 格，结束时再瞬移 14.4 格回来。两帧位移超过半个身体。
  · 旧弧线中间还上下抖了三次（y 5.4 → 8.7 → 9.2 → 6.0 → 9.1），单帧速度有 8.9 和 12.4 格。

这里改成：给定一串"每 tick 一个"的手腕世界坐标目标，逐帧在上一帧解的邻域里搜
(上臂 x/y/z, 前臂 z)，让手沿一条单调、先加速后减速的弧线走，首末帧强制等于底层姿势。

用法：
  python3 analysis/prone_swing_solve.py --pose analysis/prone/swing.json --write
"""
from __future__ import annotations

import argparse
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import prone_author as A
import prone_pose as P
import prone_solve as S

# 每 tick 一个目标（0.05s）。首末帧 = 底层支撑位。
ARC = [
    (0.0000, (4.33,  4.64, -1.47)),   # 起手 = 持剑姿势
    (0.0375, (4.50,  6.60, -2.60)),   # 抬刀
    (0.0750, (4.70,  8.60, -3.80)),
    (0.1125, (4.80, 10.40, -5.00)),
    (0.1500, (4.60, 11.80, -6.20)),   # 顶点：身前上方
    (0.1875, (4.20, 11.20, -7.40)),   # 往前下劈
    (0.2250, (3.70,  9.80, -8.40)),
    (0.2625, (3.20,  7.80, -9.10)),   # 命中：最低、最前
    (0.3000, (3.40,  8.40, -7.60)),   # 收势
    (0.3375, (3.70,  9.20, -6.00)),
    (0.3750, (4.00,  8.00, -4.40)),
    (0.4125, (4.20,  6.20, -2.80)),
    (0.4500, (4.33,  4.64, -1.47)),   # 收尾 = 持剑姿势
]


FORE_XY = (0.0, 0.0)   # 前臂的 X/Y（由 main 设成持剑那一支）
FORE_Z = 0.0


FORE_Y = 0.0
# 逐帧期望的**前臂方向**（世界单位向量）。刀身沿着小臂延长线，所以这一条直接决定刀往哪砍。
WANT_FORE = {}
FORE_WEIGHT = 250.0


def fore_vec(b):
    """b = 前臂的 X（Z 由 FORE_Z 给），Y 固定。"""
    return (float(b), FORE_Y, FORE_Z)


SHOULDER = None      # 由 main 填：右肩世界坐标（不随手臂旋转变）
FLEX_LIMIT = 120.0   # 肘最多屈到 120°：超过就是"手贴到肩膀上"，不像挥砍
# 下劈那几帧必须是"肘高于腕"：腕低于肘，前臂才朝下，刀才有可能往下走。
# 否则前臂朝上，无论怎么握，刀尖都甩到头顶上方（实测命中帧刀尖 y=18，那是"举"不是"劈"）。
ELBOW_ABOVE = None   # {帧序号: 需要高出的量}
# 上臂方向（世界，单位向量）。手只平移不转的话，握什么刀都做不出劈砍：
# 实测原来从起手到命中，手框只转了 46.8°，刀最多换 47° 方向。
# 所以要直接约束"上臂扫过多少"：抬到前上方 → 前伸 → 前下方，全程在身前的竖直面里。
WANT_ARM = {
    1: (0.10, 0.55, -0.83),
    2: (0.10, 0.88, -0.46),
    3: (0.10, 0.95, -0.29),
    4: (0.10, 0.55, -0.83),
    5: (0.05, 0.10, -0.99),
    6: (0.05, -0.45, -0.89),
    7: (0.05, -0.80, -0.60),
}
ARM_WEIGHT = 40.0


def util(v):
    n = math.sqrt(sum(c * c for c in v)) or 1.0
    return [c / n for c in v]


def cost_of(bones, world, arm, b, target, elbow_floor):
    global FORE_Z
    fx, fz = b
    elbow, wrist = S.chain(bones, world, "R", arm, (float(fx), FORE_Y, float(fz)))
    d = sum((wrist[i] - target[i]) ** 2 for i in range(3))
    if elbow[1] < elbow_floor:
        d += 8.0 * (elbow_floor - elbow[1])
    if WANT_ARM is not None and CURRENT_FRAME in WANT_ARM:
        want = WANT_ARM[CURRENT_FRAME]
        u = util([elbow[i] - SHOULDER[i] for i in range(3)])
        d += ARM_WEIGHT * (1.0 - sum(u[i] * want[i] for i in range(3)))
    if WANT_FORE:
        want = WANT_FORE.get(CURRENT_FRAME)
        if want is not None and SHOULDER is not None:
            u = util([elbow[i] - SHOULDER[i] for i in range(3)])
            f = util([wrist[i] - elbow[i] for i in range(3)])
            d += FORE_WEIGHT * (1.0 - sum(f[i] * want[i] for i in range(3)))
    if ELBOW_ABOVE is not None:
        need = ELBOW_ABOVE.get(CURRENT_FRAME)
        if need is not None and elbow[1] < wrist[1] + need:
            d += 12.0 * (wrist[1] + need - elbow[1]) ** 2
    if SHOULDER is not None:
        u = util([elbow[i] - SHOULDER[i] for i in range(3)])
        f = util([wrist[i] - elbow[i] for i in range(3)])
        cosang = max(-1.0, min(1.0, sum(-u[i] * f[i] for i in range(3))))
        flex = 180.0 - math.degrees(math.acos(cosang))
        if flex > FLEX_LIMIT:
            d += 6.0 * (flex - FLEX_LIMIT)
    return d, elbow, wrist


CURRENT_FRAME = -1


def solve_frame(bones, world, target, seed, ranges, elbow_floor=1.0):
    """ranges = (x_list, y_list, z_list, bend_list)。返回 (arm, fore, elbow, wrist, err)。"""
    ax_r, ay_r, az_r, b_r = ranges
    best = None
    for ax in ax_r:
        for ay in ay_r:
            for az in az_r:
                for b in b_r:
                    d, e, w = cost_of(bones, world, (ax, ay, az), b, target, elbow_floor)
                    if best is None or d < best[0]:
                        best = (d, (float(ax), float(ay), float(az)), tuple(float(v) for v in b), e, w)
    dy_r = (-2, -1, 0, 1, 2) if len(list(ay_r)) > 1 else (0,)
    for _ in range(3):
        d0, arm0, b0, _e, _w = best
        for dx in (-2, -1, 0, 1, 2):
            for dy in dy_r:
                for dz in (-2, -1, 0, 1, 2):
                    for db in (-2, -1, 0, 1, 2):
                        arm = (arm0[0] + dx, arm0[1] + dy, arm0[2] + dz)
                        b = (b0[0] + db, b0[1] + db)
                        if not (-178 <= b[1] <= 30):
                            continue
                        d, e, w = cost_of(bones, world, arm, b, target, elbow_floor)
                        if d < d0:
                            d0, arm0, b0, best = d, arm, b, (d, arm, b, e, w)
    _d, arm, b, elbow, wrist = best
    return arm, b, elbow, wrist, math.sqrt(_d)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pose", required=True)
    ap.add_argument("--write", action="store_true")
    ap.add_argument("--verbose", action="store_true")
    args = ap.parse_args()

    pose_file = A.load_pose(args.pose)
    bones, anims = P.load_all()
    live = A.live_pose_of(pose_file, bones, anims)
    bones, _pose, world, roll, comp = A.build_world(pose_file)
    # 趴着持剑时右臂播的是 hold_mainhand:sword，不是爬行支撑姿势——弧线的首末帧必须落在
    # 这里，否则挥砍一开始/结束各瞬移 10 格。
    hold = P.R.sample_animation(anims["hold_mainhand:sword"], 0.0)
    base_arm = list((hold.get("RightArm") or {}).get("rotation") or [-97.5, -36.7, 51.5])
    base_fore = list((hold.get("RightForeArm") or {}).get("rotation") or [-108.8, -33.9, 76.0])
    global FORE_XY, SHOULDER, ELBOW_ABOVE, FORE_Y
    FORE_XY = (base_fore[0], base_fore[1])
    FORE_Y = base_fore[1]
    SHOULDER = P.pivot_world(world, bones, "RightArm")
    ELBOW_ABOVE = {4: 1.0, 5: 2.0, 6: 3.0, 7: 1.5}
    print(f"底层右臂 {[round(v,1) for v in base_arm]}  前臂 z={base_fore[2]:.1f}   roll={roll} comp={comp:.2f}")

    arm_keys, fore_keys = {}, {}
    solved = {}
    prev = (base_arm, (base_fore[0], base_fore[2]))
    for i in range(0, len(ARC) - 1):
        t, target = ARC[i]
        if i == 0 or i == 1:
            ranges = (S.frange(base_arm[0] - 70, base_arm[0] + 70, 10),
                      [base_arm[1]],
                      S.frange(base_arm[2] - 70, base_arm[2] + 70, 10),
                      [(fx, fz) for fx in S.frange(base_fore[0] - 60, base_fore[0] + 60, 15)
                       for fz in S.frange(base_fore[2] - 60, base_fore[2] + 60, 15)])
        else:
            # 上臂 Y 是绕自身轴的扭转。放开它，求解器会一路转到 86°（单帧 93° 的自旋），
            # 而且首末帧要回到 -36.7°，收不回来。干脆全程锁在底层值：手臂不再自转，
            # 刀跟着手臂走。代价是可达范围小一点，靠目标点选取补偿。
            ranges = (S.frange(prev[0][0] - 26, prev[0][0] + 26, 7),
                      [base_arm[1]],
                      S.frange(prev[0][2] - 26, prev[0][2] + 26, 7),
                      [(fx, fz) for fx in S.frange(prev[1][0] - 26, prev[1][0] + 26, 9)
                       for fz in S.frange(prev[1][1] - 26, prev[1][1] + 26, 9)])
        if args.verbose:
            print(f'    [dbg] i={i} prev_y={prev[0][1]:.1f} y_range={ranges[1][:3]}..{ranges[1][-1]}')
        CURRENT_FRAME = i
        arm, fore, _e, wrist, err = solve_frame(bones, world, target, prev, ranges)
        solved[i] = (arm, fore, wrist, err)
        prev = (list(arm), tuple(fore))
    # 回程从首帧的解反向解回来：这样最后一帧与第一帧是同一支欧拉解，循环处不会跳。
    solved[len(ARC) - 1] = solved[0]

    for i, (t, target) in enumerate(ARC):
        arm, fore, wrist, err = solved[i]
        arm_keys[f"{t:.2f}"] = [round(v, 1) for v in arm]
        fore_keys[f"{t:.2f}"] = [round(fore[0], 1), round(FORE_Y, 1), round(fore[1], 1)]
        print(f"  t={t:4.2f} 目标{P.fmt(target)} → 上臂{tuple(arm_keys[f'{t:.2f}'])} "
              f"前臂({fore[0]:.0f},{FORE_Y:.0f},{fore[1]:.0f}) 腕{P.fmt(wrist)} 误差{err:.2f}")
    # 刀身朝哪由"手持物品在 RightHandLocator 上的变换"决定（见 CustomPlayerItemInHandLayer），
    # 模型里没有刀身骨，无法在解析层面验证；所以扭转 Y 保持底层值不动——放开它解出来的解
    # 每帧要转 40°，而且刀尖会甩到身体侧面 8 格外。刀跟着手臂走即可。

    if args.write:
        with open(args.pose, encoding="utf-8") as f:
            data = json.load(f)
        data["duration"] = ARC[-1][0]
        data["bones"]["RightArm"] = arm_keys
        data["bones"]["RightForeArm"] = fore_keys
        with open(args.pose, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print(f"写入 {args.pose}")


if __name__ == "__main__":
    main()
