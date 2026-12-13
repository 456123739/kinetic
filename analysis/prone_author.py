#!/usr/bin/env python3
"""匍匐侧躺动画的写作 / 检查 / 生成工具。

候选姿势文件写的是**目标姿态**（roll=1 时的数值），只写旋转：

    {
      "base": "shared.json",                     # 继承侧滚角度、补偿、头的处理、腿
      "live": ["use_mainhand:medical@0.62"],     # 底层站姿动画（角度分支归一的参照）
      "duration": 1.55,
      "loop": "LOOP",
      "bones": {
        "LeftArm": {"0.0": [-260, 0, 40], "0.4": [-262, 2, 42]},
        "LeftForeArm": [0, 0, -100]
      }
    }

## 为什么需要 `live`（角度分支归一）

运行期的混合是逐分量角度插值（引擎本身就这么插）：

    value = kinetic.bone_rot('<骨骼>').<轴> * (1 - roll) + 目标 * roll

若目标写 `+101°` 而底层是 `-180°`，插值会走 281° 的长弧，中途手臂会穿进地面。
工具因此对每个分量在 `目标 ± 360k` 里挑"到站姿动画与到爬行姿态距离之和最小"的写法——
同一个姿态，但插值走短弧。

## 子命令

  info    当前侧滚下的数值体检      render  三视角渲染
  sweep   沿 roll 0→1 采样过渡      wrap    生成最终动画片段

坐标约定与原生渲染一致（见 anim_render.py / prone_pose.py）。
"""
from __future__ import annotations

import argparse
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_pose as P

HEAD_BASE_PITCH = -90.0
# 侧躺时的离地余量：比爬行姿势（1.05）再高 1 单位，让压在地面那一侧的
# 手臂/袖子不至于穿进地面；1 单位 = 1/16 格，肉眼看只是"贴在地上"。
GROUND_FLOAT = 0.60
# 侧躺角度/补偿曲线默认继承 base，但**允许每个动作覆盖**：挥砍投掷需要 70° 腾空间，
# 打药只需要露出腹部，70° 会让下侧肩低到 1.9（手臂根本放不平）。
BODY_KEYS = ("roll", "comp", "comp_shape")

LEG_TEMPLATE = {
    "LeftLeg": [-20.0, -14.0, 0.0],
    "LeftLowerLeg": [16.0, 0.0, 0.0],
    "LeftFoot": [18.0, 0.0, 0.0],
    "RightLeg": [-2.0, 8.0, 0.0],
    "RightLowerLeg": [26.0, 0.0, 0.0],
    "RightFoot": [14.0, 0.0, 0.0],
}


# ------------------------------------------------------------------ 姿势文件

def load_pose(path):
    with open(path, encoding="utf-8") as fp:
        data = json.load(fp)
    base = data.get("base")
    if not base:
        return data
    base_path = base if os.path.isabs(base) else os.path.join(os.path.dirname(os.path.abspath(path)), base)
    parent = load_pose(base_path)
    merged = dict(parent)
    merged.update({k: v for k, v in data.items() if k not in ("bones", "base")})
    for key in BODY_KEYS:
        # 子文件显式写了就以子文件为准，否则继承 base
        if key not in data and key in parent:
            merged[key] = parent[key]
    bones = dict(parent.get("bones") or {})
    bones.update(data.get("bones") or {})
    merged["bones"] = bones
    merged.setdefault("live", parent.get("live") or [])
    return merged


def channels_of(entry):
    if isinstance(entry, dict):
        if any(k in entry for k in ("rotation", "position", "scale")):
            raise SystemExit("候选姿势里直接写旋转三元组，不要再包 rotation/position")
        return {float(t): [float(v[0]), float(v[1]), float(v[2])] for t, v in entry.items()}, False
    return {0.0: [float(entry[0]), float(entry[1]), float(entry[2])]}, True


def sample(chans, t):
    times = sorted(chans)
    if t <= times[0]:
        return list(chans[times[0]])
    if t >= times[-1]:
        return list(chans[times[-1]])
    for i in range(len(times) - 1):
        a, b = times[i], times[i + 1]
        if a <= t <= b:
            k = (t - a) / (b - a) if b > a else 0.0
            return [chans[a][j] * (1 - k) + chans[b][j] * k for j in range(3)]
    return list(chans[times[-1]])


def head_rotation(pose_file, roll, head_pitch=None):
    """头部的目标旋转。

    优先用显式的 ``"head": [x, y, z]``：侧躺看前方要绕**世界竖直轴**转头（Head 的 X/Z 组合），
    而不是绕身体长轴（Head 的 Y）——后者会把头转到肩膀上，实测右臂∩头从 1.1 涨到 4.4。
    ``head_roll``/``head_pitch`` 只是旧路径的回退，新数据不再使用。
    """
    explicit = pose_file.get("head")
    if explicit:
        return [float(explicit[0]), float(explicit[1]), float(explicit[2])]
    if head_pitch is None:
        head_pitch = pose_file.get("head_pitch", 6.0)
    head_roll = pose_file.get("head_roll", 0.55)
    return [HEAD_BASE_PITCH + head_pitch, head_roll * roll, 0.0]


def neutral_targets(pose_file, roll, head_pitch=None):
    """与动作无关、必须由侧躺动画接管的通道。

    AllBody 归零是必须的：TaCZ 的站姿动画在 AllBody 上写了
    (kinetic.head_yaw<0)?(-kinetic.head_yaw):(0)（站着时让肩膀跟着头转）。趴下时
    AllBody 的局部 Y 轴正好是世界侧滚轴，那条补偿会把侧躺的身体再拧一次——玩家往左看
    就会多滚最多 75°。侧躺朝向由 MAllBody 负责，所以这里必须压平。
    """
    return {
        "Head": head_rotation(pose_file, roll, head_pitch),
        "AllHead": [0.0, 0.0, 0.0],
        "AllBody": [0.0, 0.0, 0.0],
    }


# ------------------------------------------------------------------ 角度分支归一

def live_pose_of(pose_file, bones, anims):
    specs = ["climbing@0"] + [s for s in (pose_file.get("live") or []) if s]
    return P.compose(anims, specs)[0]


def shortest_branch(value, refs):
    best = None
    for k in (-1, 0, 1):
        candidate = value + 360.0 * k
        cost = sum(abs(candidate - r) for r in refs)
        if best is None or cost < best[0]:
            best = (cost, candidate)
    return best[1]


def enforce_continuity(chans):
    """让相邻关键帧的每个分量都落在 ±180 之内。

    只按首帧做分支归一是**不够**的：后面的关键帧仍可能落到差 300° 的分支上，插值就会走长弧、
    手臂在中间几帧甩到诡异的方位（实测投掷的随挥段因此穿头 6.2）。这里按时间顺序逐个吸附。
    """
    times = sorted(chans)
    if len(times) < 2:
        return chans
    out = {}
    prev = None
    for t in times:
        value = list(chans[t])
        if prev is not None:
            for i in range(3):
                value[i] = prev[i] + ((value[i] - prev[i] + 180.0) % 360.0) - 180.0
        out[t] = value
        prev = value
    return out


def resolved_targets(pose_file):
    """目标通道（已做角度分支归一）：{骨骼: {时间: [x,y,z]}}。"""
    bones, anims = P.load_all()
    roll = pose_file.get("roll", 0.0)
    head_pitch = pose_file.get("head_pitch", 6.0)

    # "legs": false 表示不写腿部通道：腿会跟着 MAllBody 一起侧转，同时继续播主频道的爬行循环。
    spec = dict(LEG_TEMPLATE) if pose_file.get("legs", True) else {}
    spec.update(pose_file.get("bones") or {})
    if not pose_file.get("legs", True):
        # base 里继承来的腿部通道也要去掉，否则 "legs": false 形同虚设
        for leg in LEG_TEMPLATE:
            spec.pop(leg, None)
    spec.pop("Head", None)

    live = live_pose_of(pose_file, bones, anims)
    crawl = P.compose(anims, ["climbing@0"])[0]

    def refs_of(bone):
        out = []
        for src in (live, crawl):
            entry = src.get(bone, {}).get("rotation")
            if entry:
                out.append(list(entry))
        return out or [[0.0, 0.0, 0.0]]

    result = {}
    for bone, entry in spec.items():
        chans, _static = channels_of(entry)
        refs = refs_of(bone)
        first = chans[min(chans)]
        shifts = [shortest_branch(first[i], [r[i] for r in refs]) - first[i] for i in range(3)]
        shifted = {t: [v[i] + shifts[i] for i in range(3)] for t, v in chans.items()}
        result[bone] = enforce_continuity(shifted)
    for bone, value in neutral_targets(pose_file, roll, head_pitch).items():
        result[bone] = {0.0: list(value)}
    return result


# ------------------------------------------------------------------ 世界姿态

LEFT_ARM_BONES = {"LeftArm", "LeftForeArm", "LeftHand", "LeftSleeve", "LeftForeSleeve"}


def ground_min(bones, world, pose_file):
    """按动作真实的支撑关系求身体最低点。

    默认左臂是撑地臂；换弹/拔销时左手要离开地面去操作物品，此时它不再参与
    落地补偿，否则把"手动"错误地当成"身体该抬多高"。右臂与头始终由
    prone_pose.EXCLUDE_BODY 排除。
    """
    excluded = P.EXCLUDE_BODY
    if pose_file.get("left_support") is False:
        excluded = excluded | LEFT_ARM_BONES
    return min(min(p[1] for p in pts) for n, pts in P.all_vertices(bones, world)
               if n not in excluded)



def build_world(pose_file, roll=None, comp=None, time=None):
    """(bones, pose, world, roll, comp)。absolute 姿势不参与侧滚。"""
    bones, anims = P.load_all()
    roll = pose_file.get("roll", 0.0) if roll is None else roll

    if pose_file.get("absolute"):
        pose = {k: {kk: list(vv) for kk, vv in v.items()}
                for k, v in P.compose(anims, ["climbing@0"])[0].items()}
        for name, entry in (pose_file.get("bones") or {}).items():
            chans, _static = channels_of(entry)
            pose[name] = {"rotation": sample(chans, min(chans) if time is None else time)}
        return bones, pose, P.world_matrices(bones, pose), 0.0, 0.0

    live = live_pose_of(pose_file, bones, anims)
    pose = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in live.items()}
    for name, chans in resolved_targets(pose_file).items():
        pose[name] = {"rotation": sample(chans, min(chans))}
    if roll:
        pose["MAllBody"] = {"rotation": [0.0, -roll, 0.0], "position": [0.0, 0.0, 0.0]}
        world = P.world_matrices(bones, pose)
        low = ground_min(bones, world, pose_file)
        if comp is None:
            comp = pose_file.get("comp")
        use_comp = (GROUND_FLOAT - low) if comp is None else comp
        pose["MAllBody"]["position"] = [0.0, 0.0, use_comp]
        return bones, pose, P.world_matrices(bones, pose), roll, use_comp
    return bones, pose, P.world_matrices(bones, pose), roll, 0.0


# ------------------------------------------------------------------ 生成

def blend(bone, axis, target_expr, factor="kinetic.prone_roll"):
    return (f"kinetic.bone_rot('{bone}').{axis}*(1-{factor})+({target_expr})*{factor}")


# 头部单独用更快的混合系数：它是"歪着头朝下"最刺眼的部分，等 0.24s 才摆正会显得迟钝。
# 1.8 倍速下约 0.13s 就位；roll=0 时系数仍是 0，所以不会有任何跳变。
HEAD_FACTOR = "math.min(1,kinetic.prone_roll*1.8)"


def wrap(args):
    pose_file = load_pose(args.pose)
    if pose_file.get("absolute"):
        return wrap_absolute(args, pose_file)

    _bones, _pose, _world, roll, comp = build_world(pose_file, roll=args.roll, comp=args.comp)
    targets = resolved_targets(pose_file)
    duration = float(pose_file.get("duration") or 0.0)
    comp_value = comp if args.comp is None else args.comp
    shape = pose_file.get("comp_shape")
    if shape == "cos":
        comp_expr = (f"({comp_value:.4f})*(1-math.cos({abs(roll):.2f}*kinetic.prone_roll))"
                     f"/(1-math.cos({abs(roll):.2f}))")
    elif shape == "sqrt":
        # 中段抬得比线性更高：侧滚进行到一半时"最低点"出现在斜下方的肩/袖子，
        # 线性补偿会在这几帧里欠抬（实测最低 -1.87，两端却是 -0.79）。
        comp_expr = f"({comp_value:.4f})*math.sqrt(kinetic.prone_roll)"
    elif shape and shape.startswith("pow:"):
        # 支撑臂接管贴地之后，侧滚中段的下沉主要发生在最初两帧：手臂从站姿摇到体前，
        # 中途必然扫过"斜下方"。指数越小前段抬得越快。实测 generic 1.12→0.73、
        # swing 1.49→1.15、throw 1.87→1.43，且终值不变。
        exponent = float(shape.split(":", 1)[1])
        comp_expr = f"({comp_value:.4f})*math.pow(kinetic.prone_roll,{exponent:.4f})"
    else:
        comp_expr = f"({comp_value:.4f})*kinetic.prone_roll"

    bones_out = {
        "MAllBody": {
            "rotation": [0.0, f"{-roll:.4f}*kinetic.prone_roll", 0.0],
            "position": [0.0, 0.0, comp_expr],
        }
    }
    head_roll = pose_file.get("head_roll", 0.55)
    for bone, chans in targets.items():
        if bone == "Head":
            head = chans[min(chans)]
            # 显式 head 目标的 y 必须真的用上。历史实现一律写 head_roll*roll，把 pose 里
            # 设好的 y 丢掉了——侧躺 70° 时那就是 -45.5° 的侧转，观感"头像扭到肩膀上"。
            # 只有没给显式 head 的旧数据才回退到 head_roll*roll。
            head_y = head[1] if pose_file.get("head") else head_roll * roll
            bones_out["Head"] = {"rotation": [
                blend("Head", "x", f"{head[0]:.2f}", HEAD_FACTOR),
                blend("Head", "y", f"{head_y:.2f}+kinetic.head_yaw", HEAD_FACTOR),
                blend("Head", "z", f"{head[2]:.2f}", HEAD_FACTOR),
            ]}
            continue
        times = sorted(chans)
        if len(times) == 1:
            value = chans[times[0]]
            bones_out[bone] = {"rotation": [blend(bone, "xyz"[i], f"{value[i]:.4f}") for i in range(3)]}
        else:
            bones_out[bone] = {"rotation": {
                f"{t:.4f}": {"post": [blend(bone, "xyz"[i], f"{chans[t][i]:.4f}") for i in range(3)],
                             "lerp_mode": "catmullrom"}
                for t in times}}

    # 中段抬臂：侧滚进行到一半时，下侧手臂会从"撑地"扫到"压地"，把最低点压得比两端更深
    # （实测 swing 两端 -0.79、中段 -1.76）。sin(pi*roll) 在 roll=0/1 处为 0，只在过程中抬起，
    # 所以首尾姿势与最终姿态完全不变。
    for bone, vec in (pose_file.get("lift") or {}).items():
        entry = bones_out.get(bone)
        if not entry:
            continue
        rot = entry["rotation"]
        if isinstance(rot, list):
            entry["rotation"] = [f"({rot[i]})+({vec[i]:.4f})*math.sin(3.14159265*kinetic.prone_roll)"
                                 for i in range(3)]
        else:
            for key, value in rot.items():
                post = value["post"]
                value["post"] = [f"({post[i]})+({vec[i]:.4f})*math.sin(3.14159265*kinetic.prone_roll)"
                                 for i in range(3)]

    anim = {"loop": pose_file.get("loop") or "LOOP", "bones": bones_out}
    if duration > 0:
        anim["animation_length"] = duration
    _emit({args.name: anim}, args.out, f"（roll={roll} comp={comp_value:.2f} 骨骼 {len(bones_out)}）")


def wrap_absolute(args, pose_file):
    duration = float(pose_file.get("duration") or 0.0)
    bones_out = {}
    for name, entry in (pose_file.get("bones") or {}).items():
        chans, _static = channels_of(entry)
        if len(chans) == 1:
            bones_out[name] = {"rotation": [round(v, 4) for v in chans[min(chans)]]}
        else:
            bones_out[name] = {"rotation": {
                f"{t:.4f}": {"post": [round(v, 4) for v in chans[t]], "lerp_mode": "catmullrom"}
                for t in sorted(chans)}}
    anim = {"loop": pose_file.get("loop") or "PLAY_ONCE", "bones": bones_out}
    if duration > 0:
        anim["animation_length"] = duration
    _emit({args.name: anim}, args.out, f"（绝对姿势 {duration}s，骨骼 {len(bones_out)}）")


def _emit(snippet, out, note):
    if out:
        with open(out, "w", encoding="utf-8") as fp:
            json.dump(snippet, fp, ensure_ascii=False, indent=1)
            fp.write("\n")
        print(f"写出 {out}{note}")
    else:
        print(json.dumps(snippet, ensure_ascii=False, indent=1))


# ------------------------------------------------------------------ 检查

def info(args):
    pose_file = load_pose(args.pose)
    bones, _pose, world, roll, comp = build_world(pose_file, roll=args.roll, comp=args.comp)
    m = P.metrics(bones, world)
    print(f"roll={roll:.1f} comp={comp:.2f}")
    print(f"最低点 {m['min_y']:7.2f}   最高点 {m['max_y']:7.2f}   头前倾角 {P.head_forward_deg(m):6.1f}°")
    print(f"头 pivot {P.fmt(m['head_pivot'])}")
    print(f"左手 {P.fmt(m['left_hand'])}  右手 {P.fmt(m['right_hand'])}")
    print(f"左/右脚 {P.fmt(m['left_foot'])} / {P.fmt(m['right_foot'])}")
    if m["bones_below_ground"]:
        print("穿过地面:", m["bones_below_ground"])
    print("最低骨骼:", [(k, round(v, 2)) for k, v in m["lowest_bones"]])


def sweep(args):
    pose_file = load_pose(args.pose)
    if pose_file.get("absolute"):
        return sweep_time(args, pose_file)

    bones, anims = P.load_all()
    live = {k: {kk: list(vv) for kk, vv in v.items()}
            for k, v in live_pose_of(pose_file, bones, anims).items()}
    targets = resolved_targets(pose_file)
    roll = pose_file.get("roll", 0.0)
    comp = build_world(pose_file, roll=roll, comp=args.comp)[4]

    worst = 99.0
    first = None
    last = None
    steps = max(2, args.steps)
    for i in range(steps + 1):
        t = i / steps
        pose = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in live.items()}
        for name, chans in targets.items():
            value = sample(chans, min(chans))
            current = pose.get(name, {}).get("rotation") or [0.0, 0.0, 0.0]
            pose[name] = {"rotation": [current[a] * (1 - t) + value[a] * t for a in range(3)]}
        for name, vec in (pose_file.get("lift") or {}).items():
            rot = pose.get(name, {}).get("rotation")
            if rot:
                pose[name]["rotation"] = [rot[a] + vec[a] * math.sin(math.pi * t) for a in range(3)]
        shape = pose_file.get("comp_shape")
        if shape == "sqrt":
            comp_t = comp * (t ** 0.5)
        elif shape and shape.startswith("pow:"):
            comp_t = comp * (t ** float(shape.split(":", 1)[1]))
        elif shape == "cos":
            comp_t = comp * (1 - math.cos(math.radians(abs(roll)) * t)) / (
                1 - math.cos(math.radians(abs(roll))))
        else:
            comp_t = comp * t
        pose["MAllBody"] = {"rotation": [0.0, -roll * t, 0.0], "position": [0.0, 0.0, comp_t]}
        world = P.world_matrices(bones, pose)
        m = P.metrics(bones, world)
        worst = min(worst, m["min_y"])
        first = m["min_y"] if first is None else first
        last = m["min_y"]
        if i % max(1, steps // 5) == 0 or i == steps:
            print(f"roll {t * 100:5.1f}%  最低 {m['min_y']:6.2f}  头 {P.head_forward_deg(m):6.1f}°  "
                  f"左手 {P.fmt(m['left_hand'])}  右手 {P.fmt(m['right_hand'])}")
    # 起点是"站姿动画叠在躺姿上"——那正是要修的那个坏姿势，因此不能拿它当验收线。
    # 真正要保证的是：过渡过程中不会比两端更差（允许一点余量）。
    floor = min(first, last) - args.tolerance
    verdict = "OK" if worst >= floor else f"FAIL（低于两端最差值 {floor:.2f}）"
    print(f"起点 {first:.2f} → 终点 {last:.2f}，过程最小 {worst:.2f}  验收线 {floor:.2f}  {verdict}")
    return worst


def sweep_time(args, pose_file):
    times = sorted({t for entry in (pose_file.get("bones") or {}).values()
                    for t in channels_of(entry)[0]})
    worst = 99.0
    for t in times:
        bones, _pose, world, _r, _c = build_world(pose_file, time=t)
        m = P.metrics(bones, world)
        worst = min(worst, m["min_y"])
        print(f"t={t:5.2f}s  最低 {m['min_y']:6.2f}  头 {P.head_forward_deg(m):6.1f}°  "
              f"右手 {P.fmt(m['right_hand'])}")
    print(f"最小离地 {worst:.2f}")
    return worst


def render(args):
    pose_file = load_pose(args.pose)
    rows = []
    for yaw in (90.0, 180.0, 235.0):
        bones, _pose, world, _roll, _comp = build_world(pose_file, roll=args.roll, comp=args.comp)
        rgb, w, h = P.render_fixed(bones, world, size=args.size, yaw=yaw, pitch=args.pitch,
                                   dist=args.dist, zoom=args.zoom, center=(0, 6, 6))
        rows.append([(rgb, w, h)])
    rgb, w, h = R.compose(rows, args.size, args.size)
    R.write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h}) 视角 90/180/235")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)

    def common(p):
        p.add_argument("pose")
        p.add_argument("--roll", type=float, default=None)
        p.add_argument("--comp", type=float, default=None)

    p = sub.add_parser("info"); common(p); p.set_defaults(func=info)
    p = sub.add_parser("sweep"); common(p)
    p.add_argument("--steps", type=int, default=10)
    p.add_argument("--tolerance", type=float, default=0.8, help="过程中允许比两端最差值再深多少")
    p.set_defaults(func=sweep)
    p = sub.add_parser("render"); common(p)
    p.add_argument("--out", required=True)
    p.add_argument("--size", type=int, default=320)
    p.add_argument("--pitch", type=float, default=24.0)
    p.add_argument("--dist", type=float, default=300.0)
    p.add_argument("--zoom", type=float, default=1.0)
    p.set_defaults(func=render)
    p = sub.add_parser("wrap"); common(p)
    p.add_argument("--name", required=True)
    p.add_argument("--out", default=None); p.set_defaults(func=wrap)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
