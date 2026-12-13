#!/usr/bin/env python3
"""离线渲染 KINETIC/基岩模型在指定动画姿态下的图像。

用途：在没有游戏客户端的情况下检查动画姿态（肢体位置、是否只动上半身、道具落点等）。

坐标约定必须和原生渲染一致：骨骼 pivot 与立方体顶点都按 GeoBuilder 的 ``(-x, y, z)``
做 X 镜像，旋转按 ``(-rx, -ry, +rz)`` 走 ``Rz·Ry·Rx``。若这里用基岩原始坐标，
左右会镜像错位——实机看起来"手臂往外张"而这里画成"交叉"，据此调出来的动画全是反的。
不依赖任何第三方库：自己解析模型/动画 JSON、自己做 FK 与软件光栅化、自己写 PNG。

用法示例：
  python3 anim_render.py --model <main.json> --anim <animation.json> \
      --sheet "idle:0,0.25,0.5;run:0,0.2,0.4" --out /tmp/sheet.png
"""
from __future__ import annotations

import argparse
import json
import math
import re
import struct
import zlib
from typing import Dict, List, Optional, Sequence, Tuple

# ---------------------------------------------------------------- 数学


def mat_identity():
    return [1.0, 0, 0, 0, 0, 1.0, 0, 0, 0, 0, 1.0, 0, 0, 0, 0, 1.0]


def mat_mul(a, b):
    """4x4 row-major 矩阵相乘：a·b（先应用 b）。"""
    out = [0.0] * 16
    for r in range(4):
        for c in range(4):
            out[r * 4 + c] = sum(a[r * 4 + k] * b[k * 4 + c] for k in range(4))
    return out


def mat_translate(x, y, z):
    m = mat_identity()
    m[3], m[7], m[11] = x, y, z
    return m


def mat_scale(x, y, z):
    m = mat_identity()
    m[0], m[5], m[10] = x, y, z
    return m


def mat_rot_x(a):
    c, s = math.cos(a), math.sin(a)
    m = mat_identity()
    m[5], m[6], m[9], m[10] = c, -s, s, c
    return m


def mat_rot_y(a):
    c, s = math.cos(a), math.sin(a)
    m = mat_identity()
    m[0], m[2], m[8], m[10] = c, s, -s, c
    return m


def mat_rot_z(a):
    c, s = math.cos(a), math.sin(a)
    m = mat_identity()
    m[0], m[1], m[4], m[5] = c, -s, s, c
    return m


def mat_apply(m, p):
    x, y, z = p
    return (
        m[0] * x + m[1] * y + m[2] * z + m[3],
        m[4] * x + m[5] * y + m[6] * z + m[7],
        m[8] * x + m[9] * y + m[10] * z + m[11],
    )


def mat_apply_dir(m, p):
    x, y, z = p
    return (
        m[0] * x + m[1] * y + m[2] * z,
        m[4] * x + m[5] * y + m[6] * z,
        m[8] * x + m[9] * y + m[10] * z,
    )


def rotation_matrix(rot_deg: Sequence[float]):
    """与原生 PoseStack.RotateZYX 一致：Rz(z)·Ry(y)·Rx(x)，且 X/Y 取反（属性约定）。"""
    x = math.radians(-rot_deg[0])
    y = math.radians(-rot_deg[1])
    z = math.radians(rot_deg[2])
    return mat_mul(mat_rot_z(z), mat_mul(mat_rot_y(y), mat_rot_x(x)))


# ---------------------------------------------------------------- 模型

FACE_NORMALS = {
    "north": (0, 0, -1),
    "south": (0, 0, 1),
    "west": (-1, 0, 0),
    "east": (1, 0, 0),
    "up": (0, 1, 0),
    "down": (0, -1, 0),
}


class Bone:
    __slots__ = ("name", "parent", "pivot", "rotation", "cubes", "depth")

    def __init__(self, name, parent, pivot, rotation, cubes, depth):
        self.name = name
        self.parent = parent
        self.pivot = pivot
        self.rotation = rotation
        self.cubes = cubes
        self.depth = depth


def bone_pivot(bone):
    """骨骼 pivot 在原生空间中的坐标。

    GeoBuilder 把基岩模型的 pivot 写成 ``(-x, y, z)``，原生 ApplyLocalState 直接用它；
    渲染/校验必须用同一份坐标，否则左右会镜像错位。
    """
    x, y, z = bone.pivot
    return (-x, y, z)


def flatten_bones(bones, parent, depth, out):
    """层级来自每个骨骼的 parent 字段（KINETIC/基岩模型不一定用 children 嵌套）。"""
    for b in bones:
        name = b["name"]
        declared = b.get("parent") or parent
        out.append(Bone(
            name=name,
            parent=declared,
            pivot=[float(v) for v in (b.get("pivot") or (0, 0, 0))],
            rotation=[float(v) for v in (b.get("rotation") or (0, 0, 0))],
            cubes=b.get("cubes") or [],
            depth=depth,
        ))
        children = b.get("children")
        if children:
            flatten_bones(children, name, depth + 1, out)
    return out


def load_model(path):
    data = json.load(open(path, encoding="utf-8"))
    geo = data["minecraft:geometry"][0]
    desc = geo.get("description", {})
    bones = flatten_bones(geo["bones"], None, 0, [])
    return bones, int(desc.get("texture_width", 64)), int(desc.get("texture_height", 64))


def cube_faces(cube):
    """返回 [(face_name, [4 个顶点])]，顶点为模型空间坐标（1/16 格）。"""
    ox, oy, oz = [float(v) for v in cube["origin"]]
    sx, sy, sz = [float(v) for v in cube.get("size", (0, 0, 0))]
    inflate = float(cube.get("inflate", 0.0))
    # GeoBuilder: ox' = -(origin + size)，即整个立方体沿 X 镜像；原生渲染的就是这份坐标。
    x0, y0, z0 = -(ox + sx + inflate), oy - inflate, oz - inflate
    x1, y1, z1 = -(ox - inflate), oy + sy + inflate, oz + sz + inflate
    corners = {
        "north": [(x1, y1, z0), (x0, y1, z0), (x0, y0, z0), (x1, y0, z0)],
        "south": [(x0, y1, z1), (x1, y1, z1), (x1, y0, z1), (x0, y0, z1)],
        "west": [(x0, y1, z0), (x0, y1, z1), (x0, y0, z1), (x0, y0, z0)],
        "east": [(x1, y1, z1), (x1, y1, z0), (x1, y0, z0), (x1, y0, z1)],
        "up": [(x0, y1, z1), (x1, y1, z1), (x1, y1, z0), (x0, y1, z0)],
        "down": [(x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)],
    }
    # 立方体自身的 pivot/rotation（先绕自身 pivot 旋转）
    rot = cube.get("rotation")
    if rot:
        raw_pivot = cube.get("pivot") or (ox + sx / 2, oy + sy / 2, oz + sz / 2)
        pivot = [-float(raw_pivot[0]), float(raw_pivot[1]), float(raw_pivot[2])]
        m = mat_mul(mat_translate(*pivot), mat_mul(rotation_matrix(rot), mat_translate(-pivot[0], -pivot[1], -pivot[2])))
        corners = {k: [mat_apply(m, v) for v in vs] for k, vs in corners.items()}
    uv = cube.get("uv") or {}
    if not isinstance(uv, dict):
        # 盒式 UV（[u, v]）：六个面都存在，具体 UV 由 addBoxQuads 展开。
        # 纯色渲染不需要 UV 坐标，这里只需要"面存在"这个事实。
        uv = {}
    out = []
    for name in ("north", "south", "west", "east", "up", "down"):
        rect = uv.get(name) or {}
        base = rect.get("uv")
        size = rect.get("uv_size")
        out.append((name, corners[name], base, size))
    return out


# ---------------------------------------------------------------- 动画

_IDENT = re.compile(r"[A-Za-z_][A-Za-z_0-9.]*")

# 求值时给 molang 变量的默认值（可用 --var 覆盖）
DEFAULT_VARS = {
    "v.qh": 1.0, "v.qh2": 0.0, "v.jump": 0.0, "v.random": 0.0,
    "q.is_jumping": 0.0, "q.is_on_ground": 1.0, "q.is_sneaking": 0.0,
    "kinetic.head_pitch": 0.0, "kinetic.head_yaw": 0.0, "kinetic.limb_swing": 0.0,
    "kinetic.limb_swing_amount": 0.0, "kinetic.delta_time": 0.0, "kinetic.life_time": 0.0,
    "kinetic.anim_time": 0.0, "kinetic.time": 0.0,
}
_VARS = dict(DEFAULT_VARS)

_TOKEN = re.compile(r"""
    \s*(?:
      (?P<num>\d+\.\d*|\.\d+|\d+)
    | (?P<ident>[A-Za-z_][A-Za-z_0-9.]*)
    | (?P<op>==|!=|<=|>=|&&|\|\||[-+*/%()?:<>!])
    )""", re.X)


def _tokenize(expr: str):
    tokens, pos = [], 0
    while pos < len(expr):
        m = _TOKEN.match(expr, pos)
        if not m:
            pos += 1
            continue
        pos = m.end()
        if m.group("num"):
            tokens.append(("num", float(m.group("num"))))
        elif m.group("ident"):
            tokens.append(("ident", m.group("ident")))
        else:
            tokens.append(("op", m.group("op")))
    return tokens


def _eval_tokens(tokens):
    """递归下降求值 molang 子集：三元 / 逻辑 / 比较 / 四则 / 一元 / 括号 / 变量。"""
    pos = [0]

    def peek():
        return tokens[pos[0]] if pos[0] < len(tokens) else (None, None)

    def eat(kind=None, value=None):
        k, v = peek()
        if kind is not None and k != kind:
            raise ValueError(f"expected {kind} got {k}")
        if value is not None and v != value:
            raise ValueError(f"expected {value} got {v}")
        pos[0] += 1
        return v

    def primary():
        k, v = peek()
        if k == "num":
            eat()
            return v
        if k == "ident":
            eat()
            nxt = peek()
            if nxt == ("op", "("):  # 函数调用：按 0 处理（如 math.random）
                depth = 0
                while pos[0] < len(tokens):
                    kk, vv = tokens[pos[0]]
                    pos[0] += 1
                    if vv == "(":
                        depth += 1
                    elif vv == ")":
                        depth -= 1
                        if depth == 0:
                            break
                return 0.0
            return float(_VARS.get(v, 0.0))
        if (k, v) == ("op", "("):
            eat()
            val = ternary()
            if peek() == ("op", ")"):
                eat()
            return val
        if (k, v) == ("op", "-"):
            eat()
            return -unary()
        if (k, v) == ("op", "!"):
            eat()
            return 0.0 if unary() else 1.0
        raise ValueError(f"unexpected token {k}:{v}")

    def unary():
        return primary()

    def multiplicative():
        val = unary()
        while peek() in (("op", "*"), ("op", "/"), ("op", "%")):
            op = eat()
            rhs = unary()
            if op == "*":
                val *= rhs
            elif op == "/":
                val = val / rhs if rhs else 0.0
            else:
                val = val % rhs if rhs else 0.0
        return val

    def additive():
        val = multiplicative()
        while peek() in (("op", "+"), ("op", "-")):
            op = eat()
            rhs = multiplicative()
            val = val + rhs if op == "+" else val - rhs
        return val

    def comparison():
        val = additive()
        while peek()[1] in ("==", "!=", "<", ">", "<=", ">="):
            op = eat()
            rhs = additive()
            val = {
                "==": val == rhs, "!=": val != rhs, "<": val < rhs,
                ">": val > rhs, "<=": val <= rhs, ">=": val >= rhs,
            }[op]
        return val

    def logical_and():
        val = comparison()
        while peek() == ("op", "&&"):
            eat()
            rhs = comparison()
            val = 1.0 if (val and rhs) else 0.0
        return val

    def logical_or():
        val = logical_and()
        while peek() == ("op", "||"):
            eat()
            rhs = logical_and()
            val = 1.0 if (val or rhs) else 0.0
        return val

    def ternary():
        cond = logical_or()
        if peek() == ("op", "?"):
            eat()
            a = ternary()
            # molang 允许省略 else 分支：`cond ? a` 等价于 `cond ? a : 0`
            if peek() == ("op", ":"):
                eat()
                b = ternary()
            else:
                b = 0.0
            return a if cond else b
        return cond

    return ternary()


def eval_value(value):
    """关键帧值可能是数字、数组或 molang 字符串。"""
    if isinstance(value, (int, float)):
        return float(value)
    if isinstance(value, str):
        try:
            return float(_eval_tokens(_tokenize(value)))
        except Exception:
            return 0.0
    if isinstance(value, (list, tuple)):
        return [eval_value(v) for v in value]
    if isinstance(value, dict):
        for key in ("post", "pre"):
            if key in value:
                return eval_value(value[key])
    return 0.0


def channel_at(keys: Dict[str, object], time_s: float, loop_len: float) -> Optional[List[float]]:
    """线性插值取某一时刻的通道值。"""
    if not keys:
        return None
    entries = sorted(((float(k), k) for k in keys), key=lambda kv: kv[0])
    # 不在这里取模：一次性动画的"最后一帧"正好等于 length，取模会把它读成第一帧，
    # 让接缝审查得出完全错误的结论。循环展开由调用方决定时间。
    t = time_s
    if t <= entries[0][0]:
        return eval_value(keys[entries[0][1]])
    if t >= entries[-1][0]:
        return eval_value(keys[entries[-1][1]])
    for i in range(len(entries) - 1):
        ta, ka = entries[i]
        tb, kb = entries[i + 1]
        if ta <= t <= tb:
            va = eval_value(keys[ka])
            vb = eval_value(keys[kb])
            if not isinstance(va, list):
                va = [va]
            if not isinstance(vb, list):
                vb = [vb]
            f = 0.0 if tb == ta else (t - ta) / (tb - ta)
            return [va[j] + (vb[j] - va[j]) * f for j in range(min(len(va), len(vb)))]
    return None


def load_animations(path):
    data = json.load(open(path, encoding="utf-8"))
    return data.get("animations", {})


def sample_animation(anim: dict, time_s: float) -> Dict[str, object]:
    """返回 {骨骼名: {"rotation": [...], "position": [...], "scale": [...]}}。

    rotation 为度（X/Y 取反由 rotation_matrix 处理）；position 为模型单位，符号约定
    (-x, +y, +z) 由 world_of 处理；scale 缺省为 1。只返回动画实际写到的通道，
    其余通道由 pose_channels 回退到默认值。

    注意：本函数只做线性插值。带 ``lerp_mode: catmullrom`` 的关键帧在关键帧之间会有
    细微差异，因此核对姿态时优先取关键帧时刻。
    """
    length = anim.get("animation_length") or 0.0
    out: Dict[str, object] = {}
    for bone_name, channels in (anim.get("bones") or {}).items():
        entry: Dict[str, List[float]] = {}
        for kind in ("rotation", "position", "scale"):
            channel = channels.get(kind)
            if channel is None:
                continue
            if isinstance(channel, dict):
                value = channel_at(channel, time_s, float(length))
            elif isinstance(channel, (list, tuple)):
                # 静态通道：元素可能是 molang 字符串（如 '-71.0563-0.8*kinetic.head_pitch'）。
                value = eval_value(channel)
            else:
                value = eval_value(channel)
            if isinstance(value, (int, float)):
                value = [float(value)] * 3
            if value and len(value) >= 3:
                entry[kind] = [float(value[0]), float(value[1]), float(value[2])]
        if entry:
            out[bone_name] = entry
    return out



# ---------------------------------------------------------------- 贴图

class Texture:
    """极简 PNG 解码（8bit RGB/RGBA），够用于检查皮肤与 UV。"""

    def __init__(self, path):
        data = open(path, "rb").read()
        assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a png"
        pos, idat = 8, bytearray()
        palette, trns = [], []
        self.w = self.h = 0
        self.channels = 4
        while pos < len(data):
            length = struct.unpack(">I", data[pos:pos + 4])[0]
            tag = data[pos + 4:pos + 8]
            body = data[pos + 8:pos + 8 + length]
            if tag == b"IHDR":
                self.w, self.h, depth, color = struct.unpack(">IIBB", body[:10])
                assert depth == 8, "only 8-bit png"
                self.channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[color]
                self.color_type = color
            elif tag == b"PLTE":
                palette = [tuple(body[i:i + 3]) for i in range(0, len(body) - 2, 3)]
            elif tag == b"tRNS":
                trns = list(body)
            elif tag == b"IDAT":
                idat.extend(body)
            elif tag == b"IEND":
                break
            pos += 12 + length
        raw = zlib.decompress(bytes(idat))
        stride = self.w * self.channels
        out = bytearray(stride * self.h)
        prev = bytearray(stride)
        src = 0
        for y in range(self.h):
            ftype = raw[src]
            src += 1
            line = bytearray(raw[src:src + stride])
            src += stride
            for i in range(stride):
                a = line[i - self.channels] if i >= self.channels else 0
                b = prev[i]
                c = prev[i - self.channels] if i >= self.channels else 0
                x = line[i]
                if ftype == 1:
                    x = (x + a) & 0xFF
                elif ftype == 2:
                    x = (x + b) & 0xFF
                elif ftype == 3:
                    x = (x + ((a + b) >> 1)) & 0xFF
                elif ftype == 4:
                    pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                    pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                    x = (x + pr) & 0xFF
                line[i] = x
            out[y * stride:(y + 1) * stride] = line
            prev = line
        if getattr(self, "color_type", None) == 3:
            # 调色板 PNG：像素是索引，展开成 RGBA（项目自带的默认皮肤就是这种）。
            expanded = bytearray(self.w * self.h * 4)
            for i, index in enumerate(out):
                if palette and index < len(palette):
                    r, g, b = palette[index]
                    a = trns[index] if index < len(trns) else 255
                else:
                    r = g = b = a = 0
                expanded[i * 4:i * 4 + 4] = bytes((r, g, b, a))
            self.pixels = expanded
            self.channels = 4
        else:
            self.pixels = out

    def sample(self, u, v):
        x = int(u) % self.w
        y = int(v) % self.h
        i = (y * self.w + x) * self.channels
        px = self.pixels
        if self.channels == 4:
            return px[i], px[i + 1], px[i + 2], px[i + 3]
        if self.channels == 3:
            return px[i], px[i + 1], px[i + 2], 255
        if self.channels == 2:
            g, a = px[i], px[i + 1]
            return g, g, g, a
        g = px[i]
        return g, g, g, 255


# 面 -> 四角的 (du, dv) 比例（与原版 CubeListBuilder 展开一致）
FACE_UV_FRACTIONS = {
    "north": [(1, 0), (0, 0), (0, 1), (1, 1)],
    "south": [(0, 0), (1, 0), (1, 1), (0, 1)],
    "west":  [(0, 0), (1, 0), (1, 1), (0, 1)],
    "east":  [(0, 0), (1, 0), (1, 1), (0, 1)],
    "up":    [(0, 0), (1, 0), (1, 1), (0, 1)],
    "down":  [(0, 0), (1, 0), (1, 1), (0, 1)],
}

# ---------------------------------------------------------------- 渲染

class Canvas:
    def __init__(self, w, h, bg=(24, 26, 30)):
        self.w, self.h = w, h
        self.color = bytearray(w * h * 3)
        self.depth = [1e30] * (w * h)
        for i in range(w * h):
            self.color[i * 3:i * 3 + 3] = bytes(bg)

    def px(self, x, y, rgb, z):
        if x < 0 or y < 0 or x >= self.w or y >= self.h:
            return
        idx = y * self.w + x
        if z >= self.depth[idx]:
            return
        self.depth[idx] = z
        self.color[idx * 3:idx * 3 + 3] = bytes(rgb)


def bone_color(name: str):
    """按骨骼名给一个稳定且可区分的颜色；同族（左右）色相相同、明度不同。"""
    base = re.sub(r"^(Right|Left)", "", name)
    h = 0
    for ch in base:
        h = (h * 131 + ord(ch)) & 0xFFFFFFFF
    hue = (h % 360) / 360.0
    left = name.startswith("Left")
    right = name.startswith("Right")
    sat = 0.55 if (left or right) else 0.35
    val = 0.95 if right else (0.68 if left else 0.8)
    return hsv_to_rgb(hue, sat, val)


def hsv_to_rgb(h, s, v):
    i = int(h * 6.0) % 6
    f = h * 6.0 - int(h * 6.0)
    p, q, t = v * (1 - s), v * (1 - f * s), v * (1 - (1 - f) * s)
    r, g, b = [(v, t, p), (q, v, p), (p, v, t), (p, q, v), (t, p, v), (v, p, q)][i]
    return int(r * 255), int(g * 255), int(b * 255)


def pose_channels(entry, bone):
    """把 pose 条目归一化成 (rotation, position, scale)。

    条目可以是 dict（``{"rotation":..,"position":..,"scale":..}``）、三元旋转列表，
    或 None（回退到模型自身的默认旋转）。position 默认 (0,0,0)，scale 默认 (1,1,1)。
    """
    zero = (0.0, 0.0, 0.0)
    one = (1.0, 1.0, 1.0)
    if isinstance(entry, dict):
        rot = entry.get("rotation") or bone.rotation
        pos = entry.get("position") or zero
        scl = entry.get("scale") or one
    elif isinstance(entry, (list, tuple)) and len(entry) >= 3:
        rot, pos, scl = entry, zero, one
    else:
        rot, pos, scl = bone.rotation, zero, one
    return rot, pos, scl


def world_resolver(bones: List[Bone], pose: Dict[str, List[float]]):
    """返回 bone -> world matrix 的解析函数（与原生 ApplyLocalState 一致）。"""
    by_name = {b.name: b for b in bones}
    world: Dict[str, list] = {}

    def world_of(bone: Bone):
        cached = world.get(bone.name)
        if cached is not None:
            return cached
        rot, pos, scl = pose_channels(pose.get(bone.name), bone)
        p = bone_pivot(bone)
        # 与原生 ApplyLocalState 逐项一致（gfx/src/renderer/model_state_impl.inc:37-45）：
        #   T(pivot.x - pos.x, pivot.y + pos.y, pivot.z + pos.z) · Rz(z)·Ry(y)·Rx(x) · S · T(-pivot)
        # 注意 position 的符号是 (-x, +y, +z)，且 position 不参与旋转的 X/Y 取反。
        local = mat_mul(
                mat_translate(p[0] - pos[0], p[1] + pos[1], p[2] + pos[2]),
                mat_mul(rotation_matrix(rot),
                        mat_mul(mat_scale(scl[0], scl[1], scl[2]),
                                mat_translate(-p[0], -p[1], -p[2]))))
        parent = by_name.get(bone.parent) if bone.parent else None
        m = mat_mul(world_of(parent), local) if parent else local
        world[bone.name] = m
        return m

    return world_of


def pose_bounds(bones: List[Bone], pose: Dict[str, List[float]]):
    """姿态的 (center, extent)，用于跨帧固定取景。"""
    world_of = world_resolver(bones, pose)
    lo = [float("inf")] * 3
    hi = [float("-inf")] * 3
    for bone in bones:
        m = world_of(bone)
        for cube in bone.cubes:
            for _face, pts, _ub, _us in cube_faces(cube):
                for p in pts:
                    wp = mat_apply(m, p)
                    for i in range(3):
                        lo[i] = min(lo[i], wp[i])
                        hi[i] = max(hi[i], wp[i])
    if lo[0] == float("inf"):
        return (0.0, 0.0, 0.0), 1.0
    center = tuple((lo[i] + hi[i]) / 2 for i in range(3))
    extent = max(hi[i] - lo[i] for i in range(3))
    return center, max(extent, 1.0)


def union_bounds(bounds_list):
    """把多帧 bounds 合成一个固定取景窗，保证整段都入画且地面不动。"""
    lo = [float("inf")] * 3
    hi = [float("-inf")] * 3
    for center, extent in bounds_list:
        for i in range(3):
            lo[i] = min(lo[i], center[i] - extent / 2)
            hi[i] = max(hi[i], center[i] + extent / 2)
    center = tuple((lo[i] + hi[i]) / 2 for i in range(3))
    return center, max(hi[i] - lo[i] for i in range(3))


def render_pose(bones: List[Bone], pose: Dict[str, List[float]], size=320, yaw=180.0, pitch=14.0,
                zoom=1.0, bg=(24, 26, 30), show_ground=True, extra_boxes=(), texture=None,
                bounds=None, extra_textured_quads=()):
    """把模型在给定姿态下渲染成 (w,h,RGB bytes)。extra_boxes: [(matrix, size, color)] 附加盒体。

    朝向约定（已由模型数据验证，勿凭直觉）：Head cube 的 north 面 UV 为 (8,8)（皮肤的脸部区域），
    Bedrock 的 north 是 -Z，因此**模型面朝 -Z**。相机 yaw 的取值含义：
    180 = 正面，0 = 背面，90 = 模型左侧，270 = 模型右侧，145 = 左前，215 = 右前。
    默认值因此是 180（正面）。

    bounds 传入 (center, extent) 时使用固定取景；逐帧自动取景会把跳跃的高度变化归一化掉，
    序列图因此看不出腾空，所以跳跃审查必须用固定窗。
    """
    world_of = world_resolver(bones, pose)

    # 收集三角面
    tris = []  # (v0,v1,v2, color, normal, uv_triangle)
    all_pts = []
    for bone in bones:
        m = world_of(bone)
        color = bone_color(bone.name)
        for cube in bone.cubes:
            for face, pts, uvbase, uvsize in cube_faces(cube):
                wp = [mat_apply(m, p) for p in pts]
                all_pts.extend(wp)
                normal = mat_apply_dir(m, FACE_NORMALS[face])
                ln = math.sqrt(sum(c * c for c in normal)) or 1.0
                normal = tuple(c / ln for c in normal)
                uvs = None
                if texture is not None and uvbase and uvsize:
                    frac = FACE_UV_FRACTIONS[face]
                    uvs = [(uvbase[0] + f[0] * uvsize[0], uvbase[1] + f[1] * uvsize[1]) for f in frac]
                tris.append((wp[0], wp[1], wp[2], color, normal,
                             (uvs[0], uvs[1], uvs[2]) if uvs else None, None))
                tris.append((wp[0], wp[2], wp[3], color, normal,
                             (uvs[0], uvs[2], uvs[3]) if uvs else None, None))
    for matrix, box, color in extra_boxes:
        ox, oy, oz, sx, sy, sz = box
        cube = {"origin": [ox, oy, oz], "size": [sx, sy, sz]}
        for face, pts, _ub, _us in cube_faces(cube):
            wp = [mat_apply(matrix, p) for p in pts]
            all_pts.extend(wp)
            normal = mat_apply_dir(matrix, FACE_NORMALS[face])
            ln = math.sqrt(sum(c * c for c in normal)) or 1.0
            normal = tuple(c / ln for c in normal)
            tris.append((wp[0], wp[1], wp[2], color, normal, None, None))
            tris.append((wp[0], wp[2], wp[3], color, normal, None, None))

    for pts, uvs, normal, quad_tex in extra_textured_quads:
        wp = list(pts)
        all_pts.extend(wp)
        n = normal
        ln = math.sqrt(sum(c * c for c in n)) or 1.0
        n = tuple(c / ln for c in n)
        tris.append((wp[0], wp[1], wp[2], (255, 255, 255), n,
                     (uvs[0], uvs[1], uvs[2]), quad_tex))
        tris.append((wp[0], wp[2], wp[3], (255, 255, 255), n,
                     (uvs[0], uvs[2], uvs[3]), quad_tex))

    if not all_pts:
        return bytes(size * size * 3), size, size

    if bounds is not None:
        center, extent = bounds
    else:
        xs = [p[0] for p in all_pts]
        ys = [p[1] for p in all_pts]
        zs = [p[2] for p in all_pts]
        center = ((min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2, (min(zs) + max(zs)) / 2)
        extent = max(max(xs) - min(xs), max(ys) - min(ys), max(zs) - min(zs), 1.0)

    ss = 2  # 超采样
    W, H = size * ss, size * ss
    canvas = Canvas(W, H, bg)
    dist = extent * 1.9 / zoom
    ry, rp = math.radians(yaw), math.radians(pitch)
    eye = (center[0] + dist * math.sin(ry) * math.cos(rp),
           center[1] + dist * math.sin(rp),
           center[2] + dist * math.cos(ry) * math.cos(rp))
    fwd = normalize(sub(center, eye))
    right = normalize(cross(fwd, (0, 1, 0)))
    up = cross(right, fwd)
    focal = (H / 2) / math.tan(math.radians(24))

    def project(p):
        d = sub(p, eye)
        cx, cy, cz = dot(d, right), dot(d, up), dot(d, fwd)
        if cz <= 0.05:
            return None
        return (W / 2 + cx * focal / cz, H / 2 - cy * focal / cz, cz)

    light = normalize((0.45, 0.8, 0.5))
    for tri in tris:
        a, b, c, color, normal, uvs = tri[0], tri[1], tri[2], tri[3], tri[4], tri[5]
        tri_tex = tri[6] if len(tri) > 6 else None
        pa, pb, pc = project(a), project(b), project(c)
        if pa is None or pb is None or pc is None:
            continue
        lam = max(0.0, dot(normal, light)) * 0.65 + 0.42
        active_tex = tri_tex if tri_tex is not None else texture
        if active_tex is not None and uvs is not None:
            fill_triangle_textured(canvas, pa, pb, pc, uvs, active_tex, lam)
        else:
            rgb = tuple(min(255, int(ch * lam)) for ch in color)
            fill_triangle(canvas, pa, pb, pc, rgb)

    if show_ground:
        draw_ground(canvas, project, center, extent)

    return downsample(canvas, ss)


def fill_triangle(canvas, p0, p1, p2, rgb):
    minx = max(0, int(min(p0[0], p1[0], p2[0])))
    maxx = min(canvas.w - 1, int(max(p0[0], p1[0], p2[0])) + 1)
    miny = max(0, int(min(p0[1], p1[1], p2[1])))
    maxy = min(canvas.h - 1, int(max(p0[1], p1[1], p2[1])) + 1)
    if minx > maxx or miny > maxy:
        return
    x0, y0 = p0[0], p0[1]
    x1, y1 = p1[0], p1[1]
    x2, y2 = p2[0], p2[1]
    area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    if abs(area) < 1e-9:
        return
    inv = 1.0 / area
    for y in range(miny, maxy + 1):
        for x in range(minx, maxx + 1):
            px, py = x + 0.5, y + 0.5
            w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) * inv
            w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) * inv
            w2 = 1.0 - w0 - w1
            if w0 < 0 or w1 < 0 or w2 < 0:
                continue
            z = w0 * p0[2] + w1 * p1[2] + w2 * p2[2]
            canvas.px(x, y, rgb, z)


def fill_triangle_textured(canvas, p0, p1, p2, uvs, texture, lam):
    minx = max(0, int(min(p0[0], p1[0], p2[0])))
    maxx = min(canvas.w - 1, int(max(p0[0], p1[0], p2[0])) + 1)
    miny = max(0, int(min(p0[1], p1[1], p2[1])))
    maxy = min(canvas.h - 1, int(max(p0[1], p1[1], p2[1])) + 1)
    if minx > maxx or miny > maxy:
        return
    x0, y0 = p0[0], p0[1]
    x1, y1 = p1[0], p1[1]
    x2, y2 = p2[0], p2[1]
    area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    if abs(area) < 1e-9:
        return
    inv = 1.0 / area
    for y in range(miny, maxy + 1):
        for x in range(minx, maxx + 1):
            px, py = x + 0.5, y + 0.5
            w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) * inv
            w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) * inv
            w2 = 1.0 - w0 - w1
            if w0 < 0 or w1 < 0 or w2 < 0:
                continue
            u = w0 * uvs[0][0] + w1 * uvs[1][0] + w2 * uvs[2][0]
            v = w0 * uvs[0][1] + w1 * uvs[1][1] + w2 * uvs[2][1]
            r, g, b, alpha = texture.sample(u, v)
            if alpha < 128:
                continue          # 皮肤第二层透明处 = 该面不显示
            z = w0 * p0[2] + w1 * p1[2] + w2 * p2[2]
            canvas.px(x, y, (min(255, int(r * lam)), min(255, int(g * lam)), min(255, int(b * lam))), z)


def draw_ground(canvas, project, center, extent):
    step = 8.0
    n = int(extent / step) + 3
    y = 0.0
    for i in range(-n, n + 1):
        for axis in (0, 1):
            a = (i * step, y, -n * step) if axis == 0 else (-n * step, y, i * step)
            b = (i * step, y, n * step) if axis == 0 else (n * step, y, i * step)
            pa, pb = project(a), project(b)
            if pa and pb:
                line(canvas, pa, pb, (52, 58, 66))


def line(canvas, pa, pb, rgb):
    steps = int(max(abs(pb[0] - pa[0]), abs(pb[1] - pa[1]))) + 1
    for i in range(steps + 1):
        f = i / steps
        x = int(pa[0] + (pb[0] - pa[0]) * f)
        y = int(pa[1] + (pb[1] - pa[1]) * f)
        z = pa[2] + (pb[2] - pa[2]) * f
        canvas.px(x, y, rgb, z)


def downsample(canvas, ss):
    w, h = canvas.w // ss, canvas.h // ss
    out = bytearray(w * h * 3)
    for y in range(h):
        for x in range(w):
            r = g = b = 0
            for dy in range(ss):
                for dx in range(ss):
                    idx = ((y * ss + dy) * canvas.w + (x * ss + dx)) * 3
                    r += canvas.color[idx]
                    g += canvas.color[idx + 1]
                    b += canvas.color[idx + 2]
            n = ss * ss
            o = (y * w + x) * 3
            out[o] = r // n
            out[o + 1] = g // n
            out[o + 2] = b // n
    return bytes(out), w, h


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def normalize(v):
    ln = math.sqrt(dot(v, v)) or 1.0
    return (v[0] / ln, v[1] / ln, v[2] / ln)


# ---------------------------------------------------------------- PNG

def write_png(path, rgb, w, h):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw.extend(rgb[y * w * 3:(y + 1) * w * 3])
    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 6))
    png += chunk(b"IEND", b"")
    open(path, "wb").write(png)


def compose(sheet, w, h):
    """把多帧横排/网格拼成一张图。sheet: [[(rgb,w,h), ...], ...]"""
    cols = max(len(row) for row in sheet)
    W, H = cols * w, len(sheet) * h
    out = bytearray(W * H * 3)
    for i in range(W * H):
        out[i * 3:i * 3 + 3] = b"\x18\x1a\x1e"
    for r, row in enumerate(sheet):
        for c, (rgb, fw, fh) in enumerate(row):
            for y in range(min(fh, h)):
                src = y * fw * 3
                dst = ((r * h + y) * W + c * w) * 3
                out[dst:dst + min(fw, w) * 3] = rgb[src:src + min(fw, w) * 3]
    return bytes(out), W, H



def render_row(name, times, anims, args, texture):
    anim = anims.get(name)
    if anim is None:
        print(f"!! 动画不存在: {name}")
        return None
    length = float(anim.get("animation_length") or 1.0)
    if times.strip() == "*":
        n = args.frames or 4
        ts = [length * i / max(1, n - 1) for i in range(n)] if n > 1 else [0.0]
    else:
        ts = [float(t) for t in times.split(",") if t.strip()]
    bones, _, _ = load_model(args.model)
    bounds = None
    if getattr(args, "fixed_frame", False):
        bounds = union_bounds([
                pose_bounds(bones, sample_animation(anim, t)) for t in ts])
    row = []
    for t in ts:
        pose = sample_animation(anim, t)
        rgb, w, h = render_pose(bones, pose, size=args.size, yaw=args.yaw, pitch=args.pitch,
                                zoom=args.zoom, texture=texture, bounds=bounds)
        row.append((rgb, w, h))
    return row


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--anim", required=True, action="append", help="动画 JSON 路径，可多次")
    ap.add_argument("--sheet", required=True,
                    help="分号分隔的条目：动画名:时间1,时间2,...（时间可用 * 表示等分采样）")
    ap.add_argument("--frames", type=int, default=0, help="* 采样时的帧数")
    ap.add_argument("--out", required=True)
    ap.add_argument("--size", type=int, default=300)
    ap.add_argument("--yaw", type=float, default=180.0,
                    help="相机偏航角。模型面朝 -Z：180=正面(默认) 0=背面 90=模型左侧 270=模型右侧 "
                         "145=左前 215=右前")
    ap.add_argument("--pitch", type=float, default=14.0)
    ap.add_argument("--zoom", type=float, default=1.1)
    ap.add_argument("--fixed-frame", action="store_true",
                    help="整行共用同一取景窗（跳跃序列必用，否则高度变化会被逐帧取景吃掉）")
    ap.add_argument("--texture", help="可选 8-bit PNG 皮肤纹理；省略时使用骨骼诊断色")
    ap.add_argument("--var", action="append", default=[],
                    help="覆盖 molang 变量，如 --var v.jump=1（可多次）")
    args = ap.parse_args()

    for override in args.var:
        key, _, val = override.partition("=")
        _VARS[key.strip()] = float(val)
    bones, _, _ = load_model(args.model)
    texture = Texture(args.texture) if args.texture else None
    anims = {}
    for path in args.anim:
        anims.update(load_animations(path))

    rows = []
    for item in args.sheet.split(";"):
        item = item.strip()
        if not item:
            continue
        # 条目格式：动画名|时间列表[|变量覆盖]，动画名本身可能含 ':'（如 swing:sword）
        parts = item.split("|")
        name = parts[0]
        times = parts[1] if len(parts) > 1 else "0"
        saved = dict(_VARS)
        if len(parts) > 2:
            for override in parts[2].split(","):
                key, _, val = override.partition("=")
                if key.strip():
                    _VARS[key.strip()] = float(val)
        try:
            row = render_row(name, times, anims, args, texture)
        finally:
            _VARS.clear()
            _VARS.update(saved)
        if row is None:
            continue
        rows.append(row)
        print(f"{name}{' [' + parts[2] + ']' if len(parts) > 2 else ''}: {len(row)} 帧")
        continue
        anim = anims.get(name)
        if anim is None:
            print(f"!! 动画不存在: {name}")
            continue

    rgb, w, h = compose(rows, args.size, args.size)
    write_png(args.out, rgb, w, h)
    print(f"写出 {args.out} ({w}x{h})")


if __name__ == "__main__":
    main()
