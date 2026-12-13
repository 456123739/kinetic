#!/usr/bin/env python3
"""匍匐姿态分析器：把多个动画频道的姿态按运行期语义叠加，做数值检查 + 固定机位渲染。

运行期语义（见 geckolib3/core/processor/AnimationProcessor#tickAnimation）：
  * 控制器按注册顺序依次处理（main → hold_mainhand → fire → swing → use …）；
  * 每个控制器只写自己动画里出现过的骨骼/通道，且是**绝对值覆盖**（不是相加）；
  * 没有任何动画写到的骨骼回到模型默认值。

本工具与 anim_render.py 共用模型/动画解析与坐标约定（原生空间：pivot 与顶点 X 镜像，
旋转 Rz·Ry·Rx 且 X/Y 取反）。区别在于：
  1) 支持多频道叠加；
  2) 机位固定在世界原点，地面 y=0 参与深度排序，因此能直接看出"手插进地里"；
  3) 输出数值指标（最低点、头朝向、手的位置），供断言脚本使用。

用法：
  python3 analysis/prone_pose.py info   --layers "climbing@0" "tac:climbing:fire:rifle@0"
  python3 analysis/prone_pose.py render --layers "climbing@0" --out /tmp/a.png --yaw 90
  python3 analysis/prone_pose.py sheet  --layers "climbing@0" --anim name@* --frames 8 --out /tmp/s.png
"""
from __future__ import annotations

import argparse
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R

# 渲染用的模型变体。默认细手臂（1_alex）——这是要交付对比的那一套；
# 想换粗手臂就把环境变量 KINETIC_PRONE_MODEL 指到 2_steve。
MODEL_DIR = os.environ.get("KINETIC_PRONE_MODEL",
                           "src/main/resources/assets/kinetic/builtin/misc/1_alex")
ANIM_FILES = ["main", "arm", "tac", "parcool", "extra", "slashblade"]

UNIT = 1.0  # 模型单位（1/16 格）


# ------------------------------------------------------------------ 载入

def load_all(model="main"):
    bones, _, _ = R.load_model(os.path.join(MODEL_DIR, f"models/{model}.json"))
    anims = {}
    for name in ANIM_FILES:
        path = os.path.join(MODEL_DIR, f"animations/{name}.animation.json")
        if os.path.exists(path):
            anims.update(R.load_animations(path))
    return bones, anims


# ------------------------------------------------------------------ 姿态

def layer_pose(anims, spec):
    """'anim@time' -> (name, pose)。time 支持 '*<n>/<i>' 由调用方展开。"""
    name, _, t = spec.partition("@")
    anim = anims[name]
    return name, R.sample_animation(anim, float(t or 0))


def compose(anims, specs):
    """按顺序叠加，后写的通道覆盖先写的。"""
    pose = {}
    order = []
    for spec in specs:
        name, part = layer_pose(anims, spec)
        order.append((name, part))
        for bone, chans in part.items():
            dst = pose.setdefault(bone, {})
            for k, v in chans.items():
                dst[k] = list(v)
    return pose, order


# ------------------------------------------------------------------ FK

def world_matrices(bones, pose):
    by_name = {b.name: b for b in bones}
    world = {}

    def world_of(bone):
        cached = world.get(bone.name)
        if cached is not None:
            return cached
        rot, pos, scl = R.pose_channels(pose.get(bone.name), bone)
        p = R.bone_pivot(bone)
        local = R.mat_mul(
                R.mat_translate(p[0] - pos[0], p[1] + pos[1], p[2] + pos[2]),
                R.mat_mul(R.rotation_matrix(rot),
                          R.mat_mul(R.mat_scale(scl[0], scl[1], scl[2]),
                                    R.mat_translate(-p[0], -p[1], -p[2]))))
        parent = by_name.get(bone.parent) if bone.parent else None
        m = R.mat_mul(world_of(parent), local) if parent else local
        world[bone.name] = m
        return m

    for b in bones:
        world_of(b)
    return world


def pivot_world(world, bones, name):
    by_name = {b.name: b for b in bones}
    b = by_name.get(name)
    if b is None or name not in world:
        return None
    return R.mat_apply(world[name], R.bone_pivot(b))


def dir_world(world, name, vec):
    m = world.get(name)
    if m is None:
        return None
    d = R.mat_apply_dir(m, vec)
    n = math.sqrt(sum(c * c for c in d)) or 1.0
    return tuple(c / n for c in d)


def all_vertices(bones, world):
    out = []
    for bone in bones:
        m = world.get(bone.name)
        if m is None:
            continue
        for cube in bone.cubes:
            for _face, pts, _ub, _us in R.cube_faces(cube):
                out.append((bone.name, [R.mat_apply(m, p) for p in pts]))
    return out


def metrics(bones, world):
    verts = all_vertices(bones, world)
    ys = [v[1] for _n, pts in verts for v in pts]
    res = {"min_y": min(ys), "max_y": max(ys)}
    # 每个骨骼的最低点：找出穿地的是哪些骨骼
    per_bone = {}
    for name, pts in verts:
        low = min(p[1] for p in pts)
        if name not in per_bone or low < per_bone[name]:
            per_bone[name] = low
    res["bones_below_ground"] = {k: round(v, 2) for k, v in sorted(per_bone.items(), key=lambda kv: kv[1]) if v < -0.01}
    res["lowest_bones"] = sorted(per_bone.items(), key=lambda kv: kv[1])[:6]
    head = pivot_world(world, bones, "Head")
    res["head_pivot"] = head
    res["head_fwd"] = dir_world(world, "Head", (0, 0, -1))
    res["head_up"] = dir_world(world, "Head", (0, 1, 0))
    res["eye"] = pivot_world(world, bones, "Eyes")
    res["left_hand"] = pivot_world(world, bones, "LeftHand")
    res["right_hand"] = pivot_world(world, bones, "RightHand")
    res["left_foot"] = pivot_world(world, bones, "LeftFoot")
    res["right_foot"] = pivot_world(world, bones, "RightFoot")
    return res


def head_forward_deg(m):
    """头的朝向前倾角：0=水平看向前方(-Z)，正=朝地，负=朝天。"""
    f = m["head_fwd"]
    if f is None:
        return None
    return math.degrees(math.asin(max(-1.0, min(1.0, -f[1]))))


def fmt(v):
    if v is None:
        return "None"
    return "(" + ", ".join(f"{c:6.2f}" for c in v) + ")"


# ------------------------------------------------------------------ 渲染

GROUPS = [
    ("Head", (206, 96, 96)),
    ("Eyes", (150, 60, 60)),
    ("Hair", (150, 116, 170)),
    ("Sleeve", (0, 0, 0)),
]


def group_color(name):
    """把骨骼映射到"看动画时真正需要区分的部位"，比哈希色直观得多。"""
    n = name
    if n in ("Head", "AllHead", "MHead", "Hat", "Face"):
        return (206, 96, 96)
    if "Hair" in n:
        return (150, 116, 170)
    if n.startswith("LeftArm") or n == "LeftSleeve" or n.startswith("LeftFore") or n.startswith("LeftHand"):
        return (118, 186, 118)
    if n.startswith("RightArm") or n == "RightSleeve" or n.startswith("rightFore") or n.startswith("RightFore") or n.startswith("RightHand"):
        return (72, 142, 84)
    if n.startswith("LeftLeg") or n.startswith("LeftFoot") or n.startswith("LeftPants") or n.startswith("LeftLowerPants"):
        return (206, 184, 92)
    if n.startswith("RightLeg") or n.startswith("RightFoot") or n.startswith("RightPants") or n.startswith("RightLowerPants"):
        return (170, 148, 62)
    if n in ("UpperBody", "UpBody"):
        return (86, 116, 190)
    if n in ("DownBody", "AllBody", "MAllBody"):
        return (66, 92, 150)
    if n in ("Arm",):
        return (110, 110, 130)
    if n in ("Root", "molang"):
        return (60, 60, 70)
    return (128, 128, 138)


def render_fixed(bones, world, size=420, yaw=90.0, pitch=18.0, zoom=1.0,
                 center=(0.0, 7.0, 6.0), ground=True, bg=(22, 24, 29), tint=1.0,
                 groups=True, axis=True, dist=None, fov=11.0, texture=None, flat_light=False,
                 extras=None):
    """固定机位的画家算法渲染：地面按 8 单位切成棋盘格参与深度排序。

    ``texture`` 传一个 ``R.Texture`` 就按模型自带 UV 采样皮肤（逐像素 alpha 剔除，
    皮肤第二层透明处不显示）；不传则按骨骼分色做纯色渲染。

    ``extras`` 是 [(四个顶点, rgb), ...]，直接并进这份三角形列表（手里那把刀用得上）。
    """
    tris = []
    if ground:
        for gx in range(-7, 8):
            for gz in range(-7, 8):
                x0, z0 = gx * 8.0, gz * 8.0
                base = 46 if (gx + gz) % 2 == 0 else 38
                col = (base, base + 2, base + 6)
                quad = [(x0, 0, z0), (x0 + 8, 0, z0), (x0 + 8, 0, z0 + 8), (x0, 0, z0 + 8)]
                tris.append((quad[0], quad[1], quad[2], col, (0, 1, 0), None))
                tris.append((quad[0], quad[2], quad[3], col, (0, 1, 0), None))
    for bone in bones:
        m = world.get(bone.name)
        if m is None:
            continue
        col = group_color(bone.name) if groups else R.bone_color(bone.name)
        col = tuple(min(255, max(0, int(c * tint))) for c in col)
        for cube in bone.cubes:
            for face, pts, uvbase, uvsize in R.cube_faces(cube):
                wp = [R.mat_apply(m, p) for p in pts]
                nrm = R.mat_apply_dir(m, R.FACE_NORMALS[face])
                ln = math.sqrt(sum(c * c for c in nrm)) or 1.0
                nrm = tuple(c / ln for c in nrm)
                uvs = None
                if texture is not None and uvbase and uvsize:
                    frac = R.FACE_UV_FRACTIONS[face]
                    uvs = [(uvbase[0] + fu * uvsize[0], uvbase[1] + fv * uvsize[1]) for fu, fv in frac]
                if uvs:
                    tris.append((wp[0], wp[1], wp[2], col, nrm, (uvs[0], uvs[1], uvs[2])))
                    tris.append((wp[0], wp[2], wp[3], col, nrm, (uvs[0], uvs[2], uvs[3])))
                else:
                    tris.append((wp[0], wp[1], wp[2], col, nrm, None))
                    tris.append((wp[0], wp[2], wp[3], col, nrm, None))
    for quad, col in (extras or []):
        a, b, c, d = quad
        nrm = R.normalize(R.cross(R.sub(b, a), R.sub(c, a)))
        n = tuple(min(255, max(0, int(ch))) for ch in col)
        tris.append((a, b, c, n, nrm, None))
        tris.append((a, c, d, n, nrm, None))

    ss = 2
    W = H = size * ss
    canvas = R.Canvas(W, H, bg)
    ry, rp = math.radians(yaw), math.radians(pitch)
    dist = (dist or 150.0) / zoom
    cx, cy, cz = center
    eye = (cx + dist * math.sin(ry) * math.cos(rp), cy + dist * math.sin(rp),
           cz + dist * math.cos(ry) * math.cos(rp))
    fwd = R.normalize(R.sub(center, eye))
    right = R.normalize(R.cross(fwd, (0, 1, 0)))
    up = R.cross(right, fwd)
    focal = (H / 2) / math.tan(math.radians(fov * 0.5))

    def project(p):
        d = R.sub(p, eye)
        a, b, c = R.dot(d, right), R.dot(d, up), R.dot(d, fwd)
        if c <= 0.5:
            return None
        return (W / 2 + a * focal / c, H / 2 - b * focal / c, c)

    light = R.normalize((0.4, 0.85, 0.45))

    def depth(t):
        a, b, c = t[0], t[1], t[2]
        return -((R.dot(R.sub(a, eye), fwd) + R.dot(R.sub(b, eye), fwd) + R.dot(R.sub(c, eye), fwd)) / 3.0)

    for tri in sorted(tris, key=depth):
        pa, pb, pc = project(tri[0]), project(tri[1]), project(tri[2])
        if pa is None or pb is None or pc is None:
            continue
        lam = 1.0 if flat_light else abs(R.dot(tri[4], light)) * 0.55 + 0.45
        uvs = tri[5]
        if texture is not None and uvs is not None:
            R.fill_triangle_textured(canvas, pa, pb, pc, uvs, texture, lam)
        else:
            rgb = tuple(min(255, int(ch * lam)) for ch in tri[3])
            R.fill_triangle(canvas, pa, pb, pc, rgb)

    if axis:
        def line3(a, b, rgb):
            pa, pb = project(a), project(b)
            if pa and pb:
                R.line(canvas, pa, pb, rgb)

        spine_a = pivot_world(world, bones, "Root")
        spine_b = pivot_world(world, bones, "Head")
        if spine_a and spine_b:
            line3(spine_a, spine_b, (240, 240, 240))
        hp = pivot_world(world, bones, "Head")
        hf = dir_world(world, "Head", (0, 0, -1))
        if hp and hf:
            line3(hp, (hp[0] + hf[0] * 7, hp[1] + hf[1] * 7, hp[2] + hf[2] * 7), (255, 214, 64))
    return R.downsample(canvas, ss)


# ------------------------------------------------------------------ CLI

EXCLUDE_BODY = {
    # 贴地补偿只排除"动作侧"（右臂）与头部。
    #
    # 右臂要排除：挥砍/投掷时它会主动往地面方向扫，若参与补偿，身体会跟着它一帧一跳。
    # 头要排除：侧躺时头本来就枕在地上，而头的朝向每段动作都不一样（打药低头看手、
    # 挥砍平视），让它参与会把整个身体的高度一起拖走——实测医疗 comp 从 2.06 掉到 0.30。
    #
    # 左臂（支撑侧）**必须参与**。此前四条手臂全被排除，于是身体按躯干落位、左臂无人
    # 约束，六个动作的左臂全部插进地面 1.09~2.17，游戏里就是前臂整个埋进方块。
    # 肩点离地只有约 1.0，4 厚的手臂无论怎么转都垂到地面以下，所以正确解不是"把手臂
    # 收起来"，而是让躯干压在支撑臂上——补偿把身体抬到左臂着地为止，这就是侧躺的真实样子。
    "RightArm", "RightForeArm", "RightHand",
    "RightSleeve", "rightForeSleeve", "RightItem",
    "LongHair", "FLongHair", "MLongHair",
    "Head", "AllHead", "MHead", "Hat", "Eyes", "Eyelid",
}


def apply_roll(bones, pose, deg, head_pitch=6.0, head_roll=0.45, ground_float=2.05):
    """把"侧滚 deg 度"按最终动画的写法加到叠好的姿态上，并求出落地补偿。

    与动画里实际写的一致：MAllBody 只写 Y（世界侧滚轴）与 Z（世界 +Y 抬升），
    头用 Y = roll（反向抵消侧滚，因为头骨骼的局部 Y 轴正好是世界侧滚轴）。
    """
    if deg == 0.0:
        return pose, 0.0
    pose = {k: {kk: list(vv) for kk, vv in v.items()} for k, v in pose.items()}
    pose["MAllBody"] = {"rotation": [0.0, -deg, 0.0], "position": [0.0, 0.0, 0.0]}
    head = pose.get("Head", {})
    rot = list(head.get("rotation") or [0.0, 0.0, 0.0])
    rot[0] = -90.0 + head_pitch
    rot[1] = head_roll * deg
    pose["Head"] = {"rotation": rot}
    pose["AllHead"] = {"rotation": [0.0, 0.0, 0.0]}
    world = world_matrices(bones, pose)
    low = min(min(p[1] for p in pts) for n, pts in all_vertices(bones, world) if n not in EXCLUDE_BODY)
    comp = ground_float - low
    pose["MAllBody"]["position"] = [0.0, 0.0, comp]
    return pose, comp


def build(specs, roll=0.0, head_pitch=6.0):
    bones, anims = load_all()
    pose, order = compose(anims, specs)
    comp = 0.0
    if roll:
        pose, comp = apply_roll(bones, pose, roll, head_pitch)
    world = world_matrices(bones, pose)
    return bones, world, order, comp


def cmd_info(args):
    bones, world, order, comp = build(args.layers, args.roll, args.head_pitch)
    m = metrics(bones, world)
    print("layers:", " -> ".join(n for n, _ in order))
    if args.roll:
        print(f"侧滚 {args.roll:.0f}°  落地补偿 {comp:.2f}")
    print(f"地面 y=0   最低点 {m['min_y']:7.2f}   最高点 {m['max_y']:7.2f}")
    print(f"头 pivot {fmt(m['head_pivot'])}  前倾角 {head_forward_deg(m):7.1f}°")
    print(f"头 fwd   {fmt(m['head_fwd'])}")
    print(f"眼       {fmt(m['eye'])}")
    print(f"左手     {fmt(m['left_hand'])}")
    print(f"右手     {fmt(m['right_hand'])}")
    print(f"左/右脚  {fmt(m['left_foot'])} / {fmt(m['right_foot'])}")
    if m["bones_below_ground"]:
        print("穿过地面的骨骼:", m["bones_below_ground"])
    print("最低的骨骼:", [(k, round(v, 2)) for k, v in m["lowest_bones"]])


def cmd_render(args):
    bones, world, _order, comp = build(args.layers, args.roll, args.head_pitch)
    if args.roll:
        print(f"落地补偿 {comp:.2f}")
    rgb, w, h = render_fixed(bones, world, size=args.size, yaw=args.yaw, pitch=args.pitch,
                             zoom=args.zoom, ground=not args.no_ground, dist=args.dist, fov=args.fov)
    R.write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h})")


def cmd_sheet(args):
    """把一组姿态横向拼成一张图，方便逐帧检查连贯性。"""
    rows = []
    for spec_list in args.rows:
        specs = spec_list.split(",")
        bones, world, _, _c = build(specs, args.roll, args.head_pitch)
        rgb, w, h = render_fixed(bones, world, size=args.size, yaw=args.yaw, pitch=args.pitch,
                                 zoom=args.zoom, ground=not args.no_ground, dist=args.dist, fov=args.fov)
        rows.append([(rgb, w, h)])
    rgb, w, h = R.compose(rows, args.size, args.size)
    R.write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h})")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("info")
    p.add_argument("layers", nargs="+", help="按顺序叠加的 '动画名@时间'")
    p.add_argument("--roll", type=float, default=0.0, help="额外叠加的侧滚角度（度）")
    p.add_argument("--head-pitch", type=float, default=6.0, dest="head_pitch")
    p.set_defaults(func=cmd_info)

    p = sub.add_parser("render")
    p.add_argument("layers", nargs="+")
    p.add_argument("--roll", type=float, default=0.0)
    p.add_argument("--head-pitch", type=float, default=6.0, dest="head_pitch")
    p.add_argument("--out", required=True)
    p.add_argument("--size", type=int, default=420)
    p.add_argument("--yaw", type=float, default=90.0)
    p.add_argument("--pitch", type=float, default=18.0)
    p.add_argument("--zoom", type=float, default=1.0)
    p.add_argument("--dist", type=float, default=300.0)
    p.add_argument("--fov", type=float, default=11.0)
    p.add_argument("--no-ground", action="store_true")
    p.set_defaults(func=cmd_render)

    p = sub.add_parser("sheet")
    p.add_argument("--rows", nargs="+", required=True, help="每行是一组逗号分隔的 layer")
    p.add_argument("--roll", type=float, default=0.0)
    p.add_argument("--head-pitch", type=float, default=6.0, dest="head_pitch")
    p.add_argument("--out", required=True)
    p.add_argument("--size", type=int, default=300)
    p.add_argument("--yaw", type=float, default=90.0)
    p.add_argument("--pitch", type=float, default=18.0)
    p.add_argument("--zoom", type=float, default=1.0)
    p.add_argument("--dist", type=float, default=300.0)
    p.add_argument("--fov", type=float, default=11.0)
    p.add_argument("--no-ground", action="store_true")
    p.set_defaults(func=cmd_sheet)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
