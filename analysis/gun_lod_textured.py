#!/usr/bin/env python3
"""带**真实贴图**的离线渲染：完整（去标记）几何 vs 阶段 4 折叠后的 LOD。

与 gun_lod_compare.py 的区别只有两点：
  1. 用 TaCZ 的真实贴图采样（最近邻），而不是纯色填充；
  2. 逐面 UV 的角点映射按 **KINETIC 的 GeoBuilder**（不是原版 Java 的 ModelPart.Cube）——
     基岩逐面 UV 的角点顺序与 Java 版不同，见 GEO_UV_FRACTIONS 的注释。

贴图空间：GeoBuilder.CubeBuilder.addQuad 把 UV 除以 description.texture_width/height
（ak47=128、hk416d=256），而实际 PNG 是 256/512 —— 也就是说 PNG 是"2 倍分辨率"的
UV 图集。因此采样像素 = uv_texel * png_w / declared_w（= 2*uv_texel）。

输出（analysis/out/）：
  <key>_full_textured.png / <key>_lod_textured.png
  <key>_textured_compare.png        并排对比
  <key>_textured_crop2x.png         2x 最近邻裁剪，肉眼判断糊化
  <key>_lod_stretch_heatmap.png     逐像素拉伸热力图（蓝=密，红=稀）
  <key>_lod_stretch.txt             逐盒子 texel 密度
"""
from __future__ import annotations

import math
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import anim_render as R  # noqa: E402
import gun_lod_compare as G  # noqa: E402

TACZ_DIR = os.path.join(HERE, "..", "src", "test", "resources", "tacz")
TEXTURE_DIR = os.path.join(HERE, "textures")
OUT_DIR = os.path.join(HERE, "out")
# 真实贴图所在的 TaCZ jar；analysis/textures/ 里没有时自动从这里解出来（缓存）。
# TaCZ jar 的位置随工作区而异，用环境变量指出；未设置时脚本只用 analysis/textures/ 里已有的贴图。
TACZ_JAR = os.environ.get("KINETIC_TACZ_JAR", "")
JAR_TEXTURE_PREFIX = ("assets/tacz/custom/tacz_default_gun/assets/tacz/"
                      "textures/gun/uv/")

# 2x 最近邻裁剪窗口（原图坐标），用来肉眼判断拉伸/糊化。
CROPS = {"ak47": (150, 170, 640, 400), "hk416d": (150, 150, 620, 360)}

W, H, SS = 800, 500, 2
YAW, PITCH, MARGIN = 235.0, 16.0, 20
BG = (24, 26, 30)

LIGHT_KEY = R.normalize((0.50, 0.80, -0.45))
LIGHT_FILL = R.normalize((-0.55, 0.20, 0.75))

# ---------------------------------------------------------------------------
# GeoBuilder 逐面 UV 的四角比例。
#
# GeoBuilder.addPerFaceQuads（非 mirror 布局）给出的顶点顺序 + CubeBuilder.addQuad 的
# UV 顺序 [(u2,v1),(u1,v1),(u1,v2),(u2,v2)]，映射到 anim_render.cube_faces 的角点顺序：
#   west  (p3,p4,p2,p1) -> [(0,0),(1,0),(1,1),(0,1)]
#   east  (p8,p7,p5,p6) -> [(0,0),(1,0),(1,1),(0,1)]
#   north (p7,p3,p1,p5) -> [(0,0),(1,0),(1,1),(0,1)]
#   south (p4,p8,p6,p2) -> [(0,0),(1,0),(1,1),(0,1)]
#   up    (p4,p8,p7,p3) -> [(1,0),(0,0),(0,1),(1,1)]
#   down  (p1,p5,p6,p2) -> [(1,0),(0,0),(0,1),(1,1)]
# 其中 (0,0)=(u1,v1)、(1,0)=(u2,v1)、(0,1)=(u1,v2)、(1,1)=(u2,v2)。
# 注意 anim_render.FACE_UV_FRACTIONS 是**原版 Java** 的约定，north/up/down 与基岩差 180°，
# 枪械几何走的是 GeoBuilder，所以这里必须用基岩表。
# ---------------------------------------------------------------------------
GEO_UV_FRACTIONS = {
    "west": ((0, 0), (1, 0), (1, 1), (0, 1)),
    "east": ((0, 0), (1, 0), (1, 1), (0, 1)),
    "north": ((0, 0), (1, 0), (1, 1), (0, 1)),
    "south": ((0, 0), (1, 0), (1, 1), (0, 1)),
    "up": ((1, 0), (0, 0), (0, 1), (1, 1)),
    "down": ((1, 0), (0, 0), (0, 1), (1, 1)),
}


def face_uv_rects(cube):
    """返回 {face: (u1, v1, u2, v2)}（texel，声明贴图空间）；无 UV 返回 None。

    逐面 UV：rect = (uv[0], uv[1], uv[0]+size[0], uv[1]+size[1])。
    盒式 UV：按 GeoBuilder.addBoxQuads 展开（Bedrock 的盒式布局，与 Java 版不同）。
    """
    uv = cube.get("uv")
    if uv is None:
        return None
    if isinstance(uv, dict):
        out = {}
        for f in G.FACE_ORDER:
            r = uv.get(f)
            if not r:
                continue
            base = r.get("uv")
            size = r.get("uv_size")
            if not base or not size:
                continue
            out[f] = (float(base[0]), float(base[1]),
                      float(base[0]) + float(size[0]), float(base[1]) + float(size[1]))
        return out
    if isinstance(uv, (list, tuple)) and len(uv) >= 2:
        u, v = float(uv[0]), float(uv[1])
        size = cube.get("size") or (1.0, 1.0, 1.0)
        x = math.floor(float(size[0]))
        y = math.floor(float(size[1]))
        z = math.floor(float(size[2]))
        return {
            "west": (u + z + x, v + z, u + z + x + z, v + z + y),
            "east": (u, v + z, u + z, v + z + y),
            "north": (u + z, v + z, u + z + x, v + z + y),
            "south": (u + z + x + z, v + z, u + z + x + z + x, v + z + y),
            "up": (u + z, v, u + z + x, v + z),
            "down": (u + z + x, v + z, u + z + x + x, v),
        }
    return None


def corner_uv(rect, face, i):
    """第 i 个角点的 (u, v)（texel）。"""
    u1, v1, u2, v2 = rect
    fx, fy = GEO_UV_FRACTIONS[face][i]
    return (u1 + fx * (u2 - u1), v1 + fy * (v2 - v1))


def ensure_texture(name):
    """返回贴图路径；analysis/textures/ 里没有就从 TaCZ jar 解出来。"""
    os.makedirs(TEXTURE_DIR, exist_ok=True)
    path = os.path.join(TEXTURE_DIR, name)
    if os.path.exists(path):
        return path
    import zipfile
    if not TACZ_JAR or not os.path.isfile(TACZ_JAR):
        raise SystemExit(
            "未找到 TaCZ jar；请设置环境变量 KINETIC_TACZ_JAR 指向 tacz-*.jar")
    with zipfile.ZipFile(TACZ_JAR) as z:
        with z.open(JAR_TEXTURE_PREFIX + name) as src, open(path, "wb") as dst:
            dst.write(src.read())
    return path


class Texture:
    """带"声明 UV 空间"缩放的最近邻采样器。"""

    def __init__(self, path, declared_w, declared_h):
        self.tex = R.Texture(path)
        self.declared_w = float(declared_w)
        self.declared_h = float(declared_h)
        self.w, self.h = self.tex.w, self.tex.h
        self.px = self.tex.pixels
        self.ch = self.tex.channels

    def sample(self, u_texel, v_texel):
        """u_texel/v_texel 是声明 UV 空间的 texel 坐标；返回 (r,g,b,a, out_of_range)。"""
        if not (0.0 <= u_texel <= self.declared_w and 0.0 <= v_texel <= self.declared_h):
            return 0, 0, 0, 0, True
        x = int(u_texel * self.w / self.declared_w)
        y = int(v_texel * self.h / self.declared_h)
        if x >= self.w:
            x = self.w - 1
        if y >= self.h:
            y = self.h - 1
        if x < 0:
            x = 0
        if y < 0:
            y = 0
        i = (y * self.w + x) * self.ch
        p = self.px
        if self.ch == 4:
            return p[i], p[i + 1], p[i + 2], p[i + 3], False
        if self.ch == 3:
            return p[i], p[i + 1], p[i + 2], 255, False
        if self.ch == 2:
            return p[i], p[i], p[i], p[i + 1], False
        return p[i], p[i], p[i], 255, False


class TexCanvas:
    """颜色 + 深度 + 覆盖掩码（掩码与颜色无关，背景色不会污染统计）+ 每像素拉伸度。"""

    def __init__(self, w, h, bg=BG):
        self.w, self.h = w, h
        self.color = bytearray(w * h * 3)
        self.depth = [1e30] * (w * h)
        self.mask = bytearray(w * h)
        self.stretch = [0.0] * (w * h)
        self.bg = bytes(bg)
        for i in range(w * h):
            self.color[i * 3:i * 3 + 3] = self.bg

    def px(self, x, y, rgb, z, stretch=0.0):
        if x < 0 or y < 0 or x >= self.w or y >= self.h:
            return False
        i = y * self.w + x
        if z >= self.depth[i]:
            return False
        self.depth[i] = z
        self.mask[i] = 1
        self.stretch[i] = stretch
        self.color[i * 3:i * 3 + 3] = bytes(rgb)
        return True


def build_textured_triangles(bones, bone_inflate=None, cube_stretch=None):
    """返回 tris = [(v0,v1,v2, normal, uvs, bone_index, lam, stretch)]。

    只画"实际存在的面"：逐面 UV 的方块按 UV 里出现的面画，盒式 UV 画 6 面，
    没有 UV 的方块不画 —— 与 GunLodDecimator.faceCount 的口径一致。
    """
    bone_inflate = bone_inflate or {}
    mats = G.bone_matrices(bones)
    tris = []
    for bi, bone in enumerate(bones):
        m = mats[bone.name]
        inf = float(bone_inflate.get(bone.name, 0.0) or 0.0)
        for cube in bone.cubes or []:
            rects = face_uv_rects(cube)
            if not rects:
                continue
            st = cube_stretch.get(id(cube), 0.0) if cube_stretch else 0.0
            rc = dict(cube)
            if rc.get("inflate") is None and inf:
                rc["inflate"] = inf
            rc = G._mirror_rot(rc)
            for face, pts, _ub, _us in R.cube_faces(rc):
                if face not in rects:
                    continue
                rect = rects[face]
                uvs = [corner_uv(rect, face, i) for i in range(4)]
                wp = [G.mirror_x(R.mat_apply(m, p)) for p in pts]
                ref = G.mirror_x(R.mat_apply_dir(m, R.FACE_NORMALS[face]))
                n = R.cross(R.sub(wp[1], wp[0]), R.sub(wp[2], wp[0]))
                if R.dot(n, ref) < 0:
                    n = (-n[0], -n[1], -n[2])
                n = R.normalize(n)
                lam = (0.42
                       + 0.52 * max(0.0, R.dot(n, LIGHT_KEY))
                       + 0.14 * max(0.0, R.dot(n, LIGHT_FILL)))
                tris.append((wp[0], wp[1], wp[2], n, (uvs[0], uvs[1], uvs[2]), bi, lam, st))
                tris.append((wp[0], wp[2], wp[3], n, (uvs[0], uvs[2], uvs[3]), bi, lam, st))
    return tris


def _bary(p0, p1, p2, x, y):
    x0, y0 = p0[0], p0[1]
    x1, y1 = p1[0], p1[1]
    x2, y2 = p2[0], p2[1]
    area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    if abs(area) < 1e-9:
        return None
    inv = 1.0 / area
    w0 = ((x1 - x) * (y2 - y) - (x2 - x) * (y1 - y)) * inv
    w1 = ((x2 - x) * (y0 - y) - (x0 - x) * (y2 - y)) * inv
    w2 = 1.0 - w0 - w1
    if w0 < 0 or w1 < 0 or w2 < 0:
        return None
    return w0, w1, w2


def render_textured(tris, camera, texture, ss=SS, bg=BG, stretch_mode=False):
    """渲染。返回 (rgb, w, h, mask, stats, stretch_map)。

    stats 里的 white/black/invalid 都是对**采样到的 texel**（未加光照）统计的，
    分母是最终写入的像素（子采样计）。
    """
    canvas = TexCanvas(int(camera.w * ss), int(camera.h * ss), bg)
    stats = dict(written=0, covered=0, white=0, black=0, alpha0=0, oor=0,
                 lum_hist=[0] * 8, shaded_hist=[0] * 8)
    proj = []
    for (a, b, c, _n, uvs, bi, lam, st) in tris:
        pa, pb, pc = camera.project(a), camera.project(b), camera.project(c)
        if pa is None or pb is None or pc is None:
            continue
        pa = (pa[0] * ss, pa[1] * ss, pa[2])
        pb = (pb[0] * ss, pb[1] * ss, pb[2])
        pc = (pc[0] * ss, pc[1] * ss, pc[2])
        proj.append((pa, pb, pc, uvs, lam, st))
    for (pa, pb, pc, uvs, lam, st) in proj:
        minx = max(0, int(min(pa[0], pb[0], pc[0])))
        maxx = min(canvas.w - 1, int(max(pa[0], pb[0], pc[0])) + 1)
        miny = max(0, int(min(pa[1], pb[1], pc[1])))
        maxy = min(canvas.h - 1, int(max(pa[1], pb[1], pc[1])) + 1)
        if minx > maxx or miny > maxy:
            continue
        for y in range(miny, maxy + 1):
            for x in range(minx, maxx + 1):
                bar = _bary(pa, pb, pc, x + 0.5, y + 0.5)
                if bar is None:
                    continue
                w0, w1, w2 = bar
                stats["covered"] += 1
                u = w0 * uvs[0][0] + w1 * uvs[1][0] + w2 * uvs[2][0]
                v = w0 * uvs[0][1] + w1 * uvs[1][1] + w2 * uvs[2][1]
                r, g, bl, alpha, oor = texture.sample(u, v)
                if oor:
                    stats["oor"] += 1
                    r = g = bl = 255          # 越界：标成纯白，便于统计
                    alpha = 255
                if alpha < 128:
                    stats["alpha0"] += 1
                    continue                  # cutout：透明 texel 不画
                z = w0 * pa[2] + w1 * pb[2] + w2 * pc[2]
                rgb = (min(255, int(r * lam)), min(255, int(g * lam)),
                       min(255, int(bl * lam)))
                if canvas.px(x, y, rgb, z, st):
                    stats["written"] += 1
                    if r >= 250 and g >= 250 and bl >= 250:
                        stats["white"] += 1
                    if r <= 5 and g <= 5 and bl <= 5:
                        stats["black"] += 1
                    lum = (r * 299 + g * 587 + bl * 114) // 1000
                    stats["lum_hist"][min(7, lum // 32)] += 1
                    slum = (rgb[0] * 299 + rgb[1] * 587 + rgb[2] * 114) // 1000
                    stats["shaded_hist"][min(7, slum // 32)] += 1
    rgb, w, h = R.downsample(canvas, ss)
    mask = downsample_mask(canvas.mask, canvas.w, canvas.h, ss)
    smap = downsample_stretch(canvas.stretch, canvas.w, canvas.h, ss)
    return rgb, w, h, mask, stats, smap


def downsample_mask(mask, w, h, ss):
    m = np.frombuffer(bytes(mask), dtype=np.uint8).reshape(h, w)
    m = m.reshape(h // ss, ss, w // ss, ss).max(axis=(1, 3))
    return m


def downsample_stretch(stretch, w, h, ss):
    a = np.asarray(stretch, dtype=np.float32).reshape(h, w)
    return a.reshape(h // ss, ss, w // ss, ss).max(axis=(1, 3))


def stretch_heatmap(rgb, mask, smap, lo=0.5, hi=16.0):
    """把拉伸度画成热力图：蓝(1 真实 texel 覆盖 ≤0.5 模型单位) → 红(≥16)。"""
    a = np.frombuffer(rgb, dtype=np.uint8).reshape(-1, 3).copy()
    m = mask.reshape(-1).astype(bool)
    s = np.clip(np.log2(np.maximum(smap.reshape(-1), 1e-6) / 2.0), np.log2(lo), np.log2(hi))
    t = (s - math.log2(lo)) / (math.log2(hi) - math.log2(lo))
    t = np.clip(t, 0.0, 1.0)
    r = (255 * t).astype(np.uint8)
    b = (255 * (1 - t)).astype(np.uint8)
    g = (60 * (1 - np.abs(2 * t - 1))).astype(np.uint8)
    out = a.copy()
    out[m] = np.stack([r, g, b], axis=1)[m]
    return out.tobytes()


def foreground_stats(rgb, mask):
    """（保留给临时分析用）返回 (n_fg, white, black, mean_lum)。"""
    a = np.frombuffer(rgb, dtype=np.uint8).reshape(-1, 3).astype(np.int16)
    m = mask.reshape(-1).astype(bool)
    fg = a[m]
    if fg.size == 0:
        return 0, 0.0, 0.0, 0.0
    white = int(((fg >= 250).all(axis=1)).sum())
    black = int(((fg <= 5).all(axis=1)).sum())
    lum = float(fg.mean())
    return int(fg.shape[0]), white, black, lum


# --------------------------------------------------------------- 折叠细节（texel 密度）

def collapse_bones_detail(bones, bone_inflate=None, fill_threshold=G.FILL_THRESHOLD):
    """G.collapse_bones 的复制版，额外返回每个盒子的 (bone, blo, bhi, donor, level)。

    逻辑与 gun_lod_compare.collapse_bones 逐字相同（那边是生产 Java 的镜像）。
    """
    bone_inflate = bone_inflate or {}
    out = []
    for b in bones:
        cubes = b.cubes or []
        if len(cubes) < 2:
            continue
        inflate = float(bone_inflate.get(b.name, 0.0) or 0.0)
        fill, bbox_vol, vol, lo, hi = G.bone_fill(b, inflate)
        if bbox_vol <= 0.0 or fill < fill_threshold:
            continue
        total_faces = sum(G.face_count(c) for c in cubes)
        eps = G.SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
        chosen = None
        level = None
        for lc, sc in G.GRID_LADDER:
            boxes = G._grid_boxes(cubes, inflate, lo, hi, lc, sc, eps)
            if not boxes:
                continue
            boxes = G._merge_boxes(boxes, eps)
            new_faces = sum(G._collapsed_face_count(G._collapse_uv(d))
                            for _b0, _b1, d in boxes)
            if new_faces <= total_faces * G.COLLAPSE_FACE_TARGET:
                chosen = boxes
                level = (lc, sc)
                break
        if chosen is None:
            continue
        emitted = []
        for blo, bhi, donor in chosen:
            cube = G._box_cube(blo, bhi, donor)
            emitted.append(cube)
            out.append(dict(bone=b.name, blo=list(blo), bhi=list(bhi),
                            donor=donor, level=level, cube=cube))
        b.cubes = emitted
    return out


# 面的 UV 轴 -> 模型轴。必须按 GeoBuilder 的顶点/UV 对应关系推出来，不能想当然：
#   east/west : u 沿 z、v 沿 y（GeoBuilder east/west 的 uSize=z、vSize=y）
#   north/south: u 沿 x、v 沿 y（uSize=x、vSize=y）
#   up/down   : u 沿 x、v 沿 z（uSize=x、vSize=z）
# 若把 east 写成 (y,z)（直觉上"侧面的两个轴是 y,z"），就会把 patch 的 u 配到面宽、
# v 配到面长，rail 那种 10.5×0.5 的长条 patch 会被误判成 21 倍拉伸——实际只有 ~1 倍。
FACE_AXES = {
    "west": (2, 1), "east": (2, 1),
    "north": (0, 1), "south": (0, 1),
    "up": (0, 2), "down": (0, 2),
}


def stretch_report(details, tex):
    """逐盒子的 texel 密度：face_size(模型单位) / patch_size(texel)。

    对每个面按 GeoBuilder 的轴对应关系比较两个方向，取更糟的那个
    （模型单位/texel），再对一个盒子的 6 个面取最大。
    """
    rows = []
    for d in details:
        rects = face_uv_rects({"uv": G._collapse_uv(d["donor"]),
                               "size": [d["bhi"][k] - d["blo"][k] for k in range(3)]})
        if not rects:
            rows.append(dict(bone=d["bone"], worst=float("inf"), face=None,
                             box=d["blo"] + d["bhi"], patch=None))
            continue
        worst = 0.0
        worst_face = None
        for face, (u1, v1, u2, v2) in rects.items():
            ua, va = FACE_AXES[face]
            a = abs(d["bhi"][ua] - d["blo"][ua])
            b = abs(d["bhi"][va] - d["blo"][va])
            pu = max(abs(u2 - u1), 1e-6)
            pv = max(abs(v2 - v1), 1e-6)
            r = max(a / pu, b / pv)
            if r > worst:
                worst = r
                worst_face = (face, a, b, pu, pv)
        rows.append(dict(bone=d["bone"], worst=worst, face=worst_face,
                         box=list(d["blo"]) + list(d["bhi"]),
                         patch=(u2 - u1, v2 - v1)))
    return rows


# --------------------------------------------------------------- 主流程

def process(key, file, texture_name):
    from PIL import Image, ImageDraw
    path = os.path.join(TACZ_DIR, file)
    bones, tw, th = G.load_geo(path)
    bone_inflate = G.load_bone_inflate(path)
    tex = Texture(ensure_texture(texture_name), tw, th)
    print(f"### {key}: geometry texture {tw}x{th}, png {tex.w}x{tex.h} "
          f"(scale {tex.w/tw:g}x), bones {len(bones)}")

    # 完整（去标记）几何
    bones0, _, _ = G.load_geo(path)
    G.decimate_bones_only(bones0, 0.0)
    full_cubes, full_faces, full_bones = G.counts(bones0)
    full_tris = build_textured_triangles(bones0, bone_inflate)

    # LOD
    bones1, _, _ = G.load_geo(path)
    for b in bones1:
        if b.cubes and G.is_replaced_by_functional_renderer(b.name):
            b.cubes = []
    total_faces = sum(G.face_count(c) for b in bones1 for c in (b.cubes or []))
    details = collapse_bones_detail(bones1, bone_inflate)
    G.cull_occluded_faces(bones1, bone_inflate)
    thr = G.adaptive_threshold(bones1, total_faces, G.THRESHOLD, False)
    for b in bones1:
        if b.cubes and G.bone_metric(b) < thr:
            b.cubes = []
    lod_cubes, lod_faces, lod_bones = G.counts(bones1)
    rows = stretch_report(details, tex)
    stretch_by_cube = {id(d["cube"]): r["worst"]
                       for d, r in zip(details, rows)}
    lod_tris = build_textured_triangles(bones1, bone_inflate, stretch_by_cube)
    print(f"[geom] full {full_cubes}c/{full_faces}f ({full_bones} bones) | "
          f"lod {lod_cubes}c/{lod_faces}f ({lod_bones} bones) | "
          f"stage2 threshold {thr:.2f} | collapsed boxes {len(details)} | "
          f"quads full {len(full_tris)} lod {len(lod_tris)}")

    # 同一相机：由完整几何取景
    _, full_verts = G.build_triangles(bones0)
    camera = G.Camera(full_verts, W, H, YAW, PITCH, MARGIN)

    rgb_f, w, h, mask_f, st_f, smap_f = render_textured(full_tris, camera, tex)
    rgb_l, w2, h2, mask_l, st_l, smap_l = render_textured(lod_tris, camera, tex)
    R.write_png(os.path.join(OUT_DIR, f"{key}_full_textured.png"), rgb_f, w, h)
    R.write_png(os.path.join(OUT_DIR, f"{key}_lod_textured.png"), rgb_l, w2, h2)
    R.write_png(os.path.join(OUT_DIR, f"{key}_lod_stretch_heatmap.png"),
                stretch_heatmap(rgb_l, mask_l, smap_l), w2, h2)

    def fmt(tag, st, mask):
        wr = max(st["written"], 1)
        print(f"[texture] {tag} written={st['written']} "
              f"white_texel={st['white']} ({100.0*st['white']/wr:.3f}%) "
              f"black_texel={st['black']} ({100.0*st['black']/wr:.3f}%) "
              f"transparent_texel={st['alpha0']} ({100.0*st['alpha0']/max(st['covered'],1):.3f}% of covered) "
              f"uv_out_of_range={st['oor']} overdraw={st['covered']/wr:.2f}x")
        lh = st["lum_hist"]
        print(f"[texture] {tag} raw-texel luminance buckets (0-31,32-63,...,224-255): "
              f"{[f'{100.0*v/wr:.2f}%' for v in lh]}")
        bright = sum(lh[5:])
        print(f"[texture] {tag} raw texel lum >= 160: {bright}/{wr} = {100.0*bright/wr:.3f}%")
    fmt("full", st_f, mask_f)
    fmt(" lod", st_l, mask_l)

    # texel 密度
    vals = sorted(r["worst"] for r in rows if math.isfinite(r["worst"]))
    def pct(p):
        if not vals:
            return float("nan")
        k = (len(vals) - 1) * p
        f = int(math.floor(k))
        c = min(f + 1, len(vals) - 1)
        return vals[f] + (vals[c] - vals[f]) * (k - f)
    print(f"[stretch] model-units-per-declared-texel over {len(vals)} boxes: "
          f"p50={pct(0.5):.2f} p90={pct(0.9):.2f} p99={pct(0.99):.2f} "
          f"max={vals[-1] if vals else float('nan'):.2f} "
          f"(PNG is 2x -> real texel density = /2)")
    worst = sorted(rows, key=lambda r: -r["worst"])[:12]
    print("[stretch] worst boxes (model units per declared texel; real = /2):")
    for r in worst:
        print(f"    {r['bone']:26s} {r['worst']:8.2f}  face={r['face']}  "
              f"box={[round(v,2) for v in r['box']]}")
    # 有多少 LOD 前景像素落在"高拉伸"的面上
    fg = mask_l.reshape(-1).astype(bool)
    real = smap_l.reshape(-1) / 2.0
    n_fg = int(fg.sum())
    for t in (1.0, 2.0, 4.0, 8.0):
        n = int((fg & (real > t)).sum())
        print(f"[stretch] LOD foreground pixels on faces stretched > {t:g} model units "
              f"per real texel (< {16.0/t:g} texels/block): "
              f"{n}/{n_fg} = {100.0*n/max(n_fg,1):.2f}%")
    with open(os.path.join(OUT_DIR, f"{key}_lod_stretch.txt"), "w", encoding="utf-8") as fh:
        fh.write(f"# {key}: model units per declared texel (PNG scale {tex.w/tw:g}x; "
                 f"real texel density = /{tex.w/tw:g})\n")
        fh.write("bone\tworst\tface\tbox_lo_x\tbox_lo_y\tbox_lo_z\tbox_hi_x\tbox_hi_y\tbox_hi_z\n")
        for r in sorted(rows, key=lambda r: -r["worst"]):
            fh.write(f"{r['bone']}\t{r['worst']:.4f}\t{r['face']}\t"
                     + "\t".join(f"{v:.4f}" for v in r["box"]) + "\n")

    G.compose_side_by_side([
        (Image.frombytes("RGB", (w, h), rgb_f),
         f"FULL marker-free ({full_cubes}c/{full_faces}f)",
         f"{full_bones} bones | white texel {100.0*st_f['white']/max(st_f['written'],1):.2f}%"),
        (Image.frombytes("RGB", (w2, h2), rgb_l),
         f"LOD ({lod_cubes}c/{lod_faces}f)",
         f"{lod_bones} bones | white texel {100.0*st_l['white']/max(st_l['written'],1):.2f}%"),
    ], os.path.join(OUT_DIR, f"{key}_textured_compare.png"),
        f"{key} | same camera | REAL texture {texture_name} ({tex.w}x{tex.h}) | "
        f"GeoBuilder per-face UV convention | nearest sampling | no outlines")
    print(f"wrote {key}_textured_compare.png")
    # 2x 最近邻裁剪，便于肉眼判断糊化
    box = CROPS.get(key)
    if box:
        ca = Image.frombytes("RGB", (w, h), rgb_f).crop(box).resize(
            ((box[2] - box[0]) * 2, (box[3] - box[1]) * 2), Image.NEAREST)
        cb = Image.frombytes("RGB", (w2, h2), rgb_l).crop(box).resize(
            ((box[2] - box[0]) * 2, (box[3] - box[1]) * 2), Image.NEAREST)
        cw, chh = ca.size
        crop = Image.new("RGB", (cw * 2 + 24, chh + 34), BG)
        crop.paste(ca, (0, 30))
        crop.paste(cb, (cw + 24, 30))
        cd = ImageDraw.Draw(crop)
        cd.text((4, 8), "FULL (2x nearest crop)", fill=(236, 238, 242))
        cd.text((cw + 28, 8), "LOD (2x nearest crop)", fill=(236, 238, 242))
        crop.save(os.path.join(OUT_DIR, f"{key}_textured_crop2x.png"))
        print(f"wrote {key}_textured_crop2x.png")
    return dict(key=key, full=st_f, lod=st_l,
                stretch=dict(p50=pct(0.5), p90=pct(0.9), p99=pct(0.99),
                             max=vals[-1] if vals else None, n=len(vals)),
                worst=worst[:5])


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    results = []
    for key, file, texture in (
            ("ak47", "ak47_geo.json", "ak47.png"),
            ("hk416d", "hk416d_geo.json", "hk416d.png")):
        results.append(process(key, file, texture))
    print("=" * 78)
    for r in results:
        f, l = r["full"], r["lod"]
        fw = 100.0 * f["white"] / max(f["written"], 1)
        lw = 100.0 * l["white"] / max(l["written"], 1)
        fb = 100.0 * f["black"] / max(f["written"], 1)
        lb = 100.0 * l["black"] / max(l["written"], 1)
        print(f"  {r['key']:8s} white texel full {fw:.3f}% -> lod {lw:.3f}% | "
              f"black texel full {fb:.3f}% -> lod {lb:.3f}% | "
              f"stretch p50={r['stretch']['p50']:.2f} p90={r['stretch']['p90']:.2f} "
              f"max={r['stretch']['max']:.2f}")
    print("OK")


if __name__ == "__main__":
    main()
