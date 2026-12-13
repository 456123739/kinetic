#!/usr/bin/env python3
"""滑铲锁定（持枪滑铲）的姿态核验。

没有游戏客户端时，这份脚本用**真实模型与真实动画数据**重放动画控制器的合成过程，
并对最终骨骼矩阵做断言：

  1. 滑铲本体（parcool:sliding）；
  2. 修复前的合成：滑铲 + 静止持枪（tac:hold:rifle）。AllBody 被持枪轨道的
     head_yaw 改写，于是"脚在前、头在后"翻成"头在前、脚在后、身体下拱"；
  3. 修复后的合成：滑铲 + 静止持枪，再把 [Root, AllBody, UpBody, UpperBody, DownBody,
     双腿] 回写成滑铲的数值（AnimationProcessor 的滑铲回写）。

断言：
  * 修复后，锁定骨骼的世界矩阵与滑铲本体**逐元素相等**；
  * 修复后，头/脚的相对朝向与滑铲本体一致（脚在前、头在后）；
  * 修复前的合成确实会翻向（负向对照，证明断言能抓到该缺陷）；
  * 手臂骨骼由持枪姿势控制（与滑铲本体不同），证明上半身确实换成了持枪。

用法：
  python3 analysis/slide_lock_verify.py \
      --model src/main/resources/assets/kinetic/builtin/misc/2_steve/models/main.json \
      --parcool src/main/resources/assets/kinetic/builtin/misc/2_steve/animations/parcool.animation.json \
      --tac src/main/resources/assets/kinetic/builtin/misc/2_steve/animations/tac.animation.json \
      --out build/slide-lock
"""
from __future__ import annotations

import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as ar

# 与 SlideLock.LOCKED_BONES 保持一致：躯干与下肢必须来自滑铲。
LOCKED_BONES = [
    "Root", "MAllBody", "AllBody", "UpBody", "UpperBody", "DownBody",
    "LeftLeg", "LeftLowerLeg", "LeftFoot", "RightLeg", "RightLowerLeg", "RightFoot",
    "AllHead", "MHead", "Head",
]
# 上半身必须来自持枪姿势（夹具只校验其中一部分，手臂的旋转确实会被持枪改写）。
UPPER_BODY_BONES = ["RightArm", "LeftArm", "RightForeArm", "RightHand"]

EPS = 1e-6


def world_matrices(bones, pose):
    """与 anim_render.render_pose 内部完全一致的 FK；返回 {骨骼名: 4x4}。"""
    by_name = {b.name: b for b in bones}
    world = {}

    def world_of(bone):
        cached = world.get(bone.name)
        if cached is not None:
            return cached
        rot, pos, scl = ar.pose_channels(pose.get(bone.name), bone)
        p = ar.bone_pivot(bone)
        local = ar.mat_mul(
            ar.mat_translate(p[0] - pos[0], p[1] + pos[1], p[2] + pos[2]),
            ar.mat_mul(ar.rotation_matrix(rot),
                       ar.mat_mul(ar.mat_scale(scl[0], scl[1], scl[2]),
                                  ar.mat_translate(-p[0], -p[1], -p[2]))))
        parent = by_name.get(bone.parent) if bone.parent else None
        m = ar.mat_mul(world_of(parent), local) if parent else local
        world[bone.name] = m
        return m

    for bone in bones:
        world_of(bone)
    return world


def origin(m):
    return (m[3], m[7], m[11])


def joint(bones, world, name):
    """骨骼关节在模型空间的位置：骨骼自身矩阵作用到它的 pivot 上。

    不能直接用矩阵平移列——基岩骨骼的变换是 T(p-pos)·R·S·T(-p)，平移列会随旋转
    变化，只有 pivot 处的点才是稳定的关节位置。
    """
    bone = next(b for b in bones if b.name == name)
    return ar.mat_apply(world[name], ar.bone_pivot(bone))


def max_diff(a, b):
    return max(abs(x - y) for x, y in zip(a, b))


def compose(base_pose, overlay_pose, locked_after_overlay=True):
    """控制器按顺序写骨骼：后写的覆盖先写的；最后执行滑铲回写。"""
    pose = dict(base_pose)
    pose.update(overlay_pose)
    if locked_after_overlay:
        for bone in LOCKED_BONES:
            if bone in base_pose:
                pose[bone] = base_pose[bone]
    return pose


def render(name, bones, pose, out, yaw=270.0, size=420, zoom=0.85, pitch=6.0):
    rgb, w, h = ar.render_pose(bones, pose, size=size, yaw=yaw, pitch=pitch, zoom=zoom)
    ar.write_png(out, rgb, w, h)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True)
    parser.add_argument("--parcool", required=True)
    parser.add_argument("--tac", required=True)
    parser.add_argument("--hold", action="append", default=[],
                        help="要验证的持枪姿态动画名，可多次；默认 tac:hold:rifle")
    parser.add_argument("--out", required=True)
    parser.add_argument("--no-render", action="store_true", help="只做矩阵断言，不渲染 PNG")
    parser.add_argument("--times", default="0.10,0.17,0.25,0.35,0.50,0.75,1.00")
    args = parser.parse_args()
    os.makedirs(args.out, exist_ok=True)

    bones, _, _ = ar.load_model(args.model)
    parcool = ar.load_animations(args.parcool)
    tac = ar.load_animations(args.tac)
    slide_anim = parcool["parcool:sliding"]
    hold_names = args.hold or ["tac:hold:rifle"]

    times = [float(t) for t in args.times.split(",")]
    report = []
    failures = []

    for hold_name in hold_names:
      hold_anim = tac[hold_name]
      for time_s in times:
        base = ar.sample_animation(slide_anim, time_s)
        hold = ar.sample_animation(hold_anim, 0.0)
        bug = compose(base, hold, locked_after_overlay=False)
        fixed = compose(base, hold, locked_after_overlay=True)

        base_w = world_matrices(bones, base)
        bug_w = world_matrices(bones, bug)
        fixed_w = world_matrices(bones, fixed)

        # 1) 锁定骨骼必须与滑铲本体逐元素相等
        locked_diff = max(
            max_diff(base_w[bone], fixed_w[bone])
            for bone in LOCKED_BONES if bone in base_w
        )
        # 2) 头部与脚（锁定骨骼的子骨骼/自身）姿态
        head_base = joint(bones, base_w, "Head")
        head_fixed = joint(bones, fixed_w, "Head")
        head_bug = joint(bones, bug_w, "Head")
        foot_names = ["LeftFoot", "RightFoot"]
        foot_base = tuple(sum(joint(bones, base_w, n)[i] for n in foot_names) / 2 for i in range(3))
        foot_fixed = tuple(sum(joint(bones, fixed_w, n)[i] for n in foot_names) / 2 for i in range(3))
        foot_bug = tuple(sum(joint(bones, bug_w, n)[i] for n in foot_names) / 2 for i in range(3))
        # 模型面朝 -Z：head.z - foot.z > 0 表示"头在脚后面"（滑铲的正确朝向）
        slide_facing = head_base[2] - foot_base[2]
        fixed_facing = head_fixed[2] - foot_fixed[2]
        bug_facing = head_bug[2] - foot_bug[2]
        facing_diff = abs(fixed_facing - slide_facing)
        # 3) 上半身确实被持枪改写（否则说明持枪频道没生效）
        arm_diff = max(
            max_diff(base_w[bone], fixed_w[bone])
            for bone in UPPER_BODY_BONES if bone in base_w
        )

        def head_forward(world):
            d = ar.mat_apply_dir(world["Head"], (0.0, 0.0, -1.0))
            length = sum(v * v for v in d) ** 0.5
            return tuple(v / length for v in d)

        base_face = head_forward(base_w)
        fixed_face = head_forward(fixed_w)
        bug_face = head_forward(bug_w)
        face_delta = max(abs(a - b) for a, b in zip(base_face, fixed_face))

        row = {
            "hold": hold_name,
            "time": time_s,
            "lockedMatrixMaxDiff": locked_diff,
            "slideHeadMinusFootZ": slide_facing,
            "fixedHeadMinusFootZ": fixed_facing,
            "bugHeadMinusFootZ": bug_facing,
            "headFacingDelta": facing_diff,
            "armMatrixMaxDiff": arm_diff,
            "bugHeadDelta": max_diff(head_base, head_bug),
            "slideHeadForwardY": base_face[1],
            "fixedHeadForwardY": fixed_face[1],
            "bugHeadForwardY": bug_face[1],
            "headForwardDelta": face_delta,
        }
        report.append(row)

        if locked_diff > EPS:
            failures.append(f"t={time_s}: 锁定骨骼被改写，最大差 {locked_diff}")
        if facing_diff > EPS:
            failures.append(f"t={time_s}: 修复后头脚朝向漂移 {facing_diff}")
        # 0.1s 还处在滑铲的入场翻转里（动画自身的过渡）；0.1667s 之后才是稳定姿态。
        if time_s >= 0.1667 and not (slide_facing > 0 and fixed_facing > 0):
            failures.append(f"t={time_s}: 滑铲朝向不是'脚在前头在后'（base={slide_facing}, fixed={fixed_facing}）")
        # 负向对照只对带 AllBody 轨道的持枪姿态有意义：rifle 会改写 AllBody，正是它把
        # "脚在前"翻成"头在前"；pistol/rpg 不写 AllBody，不锁也不会翻。
        if "AllBody" in (hold_anim.get("bones") or {}) and time_s >= 0.1667 and bug_facing >= 0:
            failures.append(f"t={time_s} {hold_name}: 负向对照没有复现'头在前'的缺陷（bug={bug_facing}）")
        if arm_diff <= 1e-3:
            failures.append(f"t={time_s}: 上半身没有被持枪姿势替换")
        if face_delta > EPS:
            failures.append(f"t={time_s}: 锁定后头部朝向漂移 {face_delta}")
        if fixed_face[1] < -0.3:
            failures.append(f"t={time_s}: 锁定后头部朝下（forward.y={fixed_face[1]:.2f}）")
        # 负向对照：不锁时持枪头部叠在躺姿上，正是"低头朝后下方"。
        if "AllBody" in (hold_anim.get("bones") or {}) and time_s >= 0.1667 and bug_face[1] > -0.4:
            failures.append(f"t={time_s}: 负向对照没有复现'低头'（forward.y={bug_face[1]:.2f}）")

        # 关键帧渲染（每种持枪姿态一组）
        if not args.no_render:
            tag = f"{hold_name.replace(':', '_')}-t{int(round(time_s * 100)):03d}"
            render("slide", bones, base, os.path.join(args.out, f"slide-{tag}.png"))
            render("bug", bones, bug, os.path.join(args.out, f"BUG-before-fix-{tag}.png"))
            render("fixed", bones, fixed, os.path.join(args.out, f"FIXED-{tag}.png"))

    # 三连对比图（取中间时刻）：滑铲本体 / 修复前 / 修复后
    mid_time = times[len(times) // 2]
    tag = f"t{int(round(mid_time * 100)):03d}"
    base = ar.sample_animation(slide_anim, mid_time)
    hold = ar.sample_animation(tac[hold_names[0]], 0.0)
    shots = [
        ar.render_pose(bones, base, size=420, yaw=270, pitch=6, zoom=0.85),
        ar.render_pose(bones, compose(base, hold, False), size=420, yaw=270, pitch=6, zoom=0.85),
        ar.render_pose(bones, compose(base, hold, True), size=420, yaw=270, pitch=6, zoom=0.85),
    ]
    if not args.no_render:
        comparison, width, height = ar.compose([shots], shots[0][1], shots[0][2])
        ar.write_png(os.path.join(args.out, "compare-slide-bug-fixed.png"), comparison, width, height)
    print(f"对比图: compare-slide-bug-fixed.png（左=滑铲本体，中=修复前，右=修复后，t={mid_time}）")

    with open(os.path.join(args.out, "report.json"), "w", encoding="utf-8") as f:
        json.dump({"times": times, "rows": report, "failures": failures}, f,
                  ensure_ascii=False, indent=2)

    print("hold                time  lockedDiff  slideFacing  fixedFacing  bugFacing  headDelta  armDiff  headFwdY(fixed/bug)")
    for row in report:
        print(f"{row['hold']:19s} {row['time']:.2f}  {row['lockedMatrixMaxDiff']:.3e}  "
              f"{row['slideHeadMinusFootZ']:+.4f}  {row['fixedHeadMinusFootZ']:+.4f}  "
              f"{row['bugHeadMinusFootZ']:+.4f}  {row['bugHeadDelta']:.4f}  "
              f"{row['armMatrixMaxDiff']:.4f}  {row['fixedHeadForwardY']:+.2f}/{row['bugHeadForwardY']:+.2f}")
    if failures:
        print("\nFAILED:")
        for failure in failures:
            print(" -", failure)
        return 1
    print("\nOK: 锁定期间下肢/躯干与滑铲本体完全一致；头脚朝向未被翻转；上半身由持枪姿势控制。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
