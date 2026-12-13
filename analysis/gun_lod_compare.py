
from pathlib import Path as _Path

REPO_ROOT = _Path(__file__).resolve().parents[1]
#!/usr/bin/env python3
"""TaCZ 枪械 LOD 离线渲染对比（ak47 + hk416d + eos 附属包）。

- 复用 anim_render.py 的基岩模型解析 / 坐标约定 / 软件光栅化原语。
- 渲染坐标逐位对齐 KINETIC 的 `GeoBuilder`（解析基岩几何时取反 X）。等价写法是
  "把旋转的 Y/Z 两个角取反，最后再把世界坐标的 X 取反"。
- 减面规则逐字照抄 GunLodDecimator（四阶段，顺序固定）：
  1) **标记骨骼**：isReplacedByFunctionalRenderer（名字以 "_pos" 结尾，或等于
     "muzzle_flash"/"shell"）→ 清空该骨骼全部方块；骨骼本身保留。
  2) **实心零件粗体素化（阶段 4）**：按 GeoBuilder 的约定算出每个方块**真实**的紧包围盒
     （取反 X、inflate、绕枢轴旋转八个角），骨骼包围盒 = 全部方块包围盒的并集；
     fill = 方块体积和 / 包围盒体积 >= FILL_THRESHOLD (0.63) 时把骨骼换成粗体素网格的盒子：
     每个"有料"的格子发一个盒子 = 与该格子相交的方块 AABB 裁剪到该格子后的并集，
     再把截面相同且相接的相邻盒子合并。表面沟壑被抹平，凹/弯轮廓留下台阶。
     UV 取该格子体积最大的方块（缺的面用已有面补齐到 6 面）。
  3) **面级遮挡剔除（阶段 3）**：骨骼内，若某面被同骨骼另一方块完全盖住，就把该面的逐面 UV
     条目置空（没有条目 = 不生成该面）；六面全被盖住的方块整块删除。
     单骨骼方块数 > 2048 时跳过（判定是 O(n²)）。
  4) **自适应整体取舍（阶段 2）**：threshold = max(下限, min(0.55 × p95(骨骼体量), 面数预算))，
     面数预算 = 按体量从大到小保留到累计面数达到 45% 原始面数。低于阈值的骨骼整体丢掉，
     绝无"半个零件"。
- 无贴图：纯色（浅灰）+ 按面法线的 lambert 定向明暗 + 淡描边。
- 每个武器各自取景（相机由该武器【完整模型】的包围盒算出），两个模型共用同一相机。

输出（out/ 下）：
  <key>_full.png            完整模型
  <key>_lod.png             减面后模型
  <key>_lod_compare.png     并排对比（带标签）
  <key>_lod_compare_closeup.png  补充图：去掉占位方块后的真实几何 vs LOD，取景更近

只写入仓库根下的 analysis/ 目录。
"""
from __future__ import annotations

import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import anim_render as R  # noqa: E402

TACZ_DIR = str(REPO_ROOT / "src/test/resources/tacz")
OUT_DIR = os.path.join(HERE, "out")

# GunLodDecimator.DEFAULT_MIN_BONE_METRIC（绝对下限；docs 声明的默认值就是 3.0）
THRESHOLD = 3.0
# GunLodDecimator.RELATIVE_PERCENTILE / RELATIVE_FRACTION：自适应的相对阈值
RELATIVE_PERCENTILE = 0.95
RELATIVE_FRACTION = 0.55
# GunLodDecimator.KEEP_FACE_FRACTION：面数预算上限（防止相对阈值过度削减）
KEEP_FACE_FRACTION = 0.45
# GunLodDecimator.FILL_THRESHOLD：stage 4 的"实心度"阈值。
# 实测 170 根骨骼的分布 p25=0.242 / p50=0.585 / p75=1.009；0.63 落在 0.615~0.643 的间隔里。
FILL_THRESHOLD = 0.63
# GunLodDecimator.SLICE_MERGE_EPSILON：网格相交/合并的容差，按骨骼最长边长的比例取。
# 绝对值（1e-3 模型单位）在 float32/float64 之间会翻边，实测 group14 合并出 8/10 个盒子；
# 取 1e-3 × 最长边（group14 约 6e-3）后两个精度下都稳定在 8 个。
SLICE_MERGE_EPSILON = 1e-3
# GunLodDecimator.GRID_LADDER：粗体素网格的分辨率阶梯（最长轴格数, 其余轴格数），从细到粗。
GRID_LADDER = ((5, 3), (5, 2), (4, 2), (3, 2), (2, 1), (1, 1))
# GunLodDecimator.COLLAPSE_FACE_TARGET：换盒子后至少要省到这个比例才值得折叠。
COLLAPSE_FACE_TARGET = 0.70

W, H = 800, 500
SS = 2
YAW, PITCH = 235.0, 16.0
MARGIN = 18
BG = (24, 26, 30)

BODY = (198, 200, 206)
FACE_ORDER = ("north", "south", "east", "west", "up", "down")
# GunLodDecimator 里的方向编号：0=west(-X) 1=east(+X) 2=north(-Z) 3=south(+Z) 4=up(+Y) 5=down(-Y)
DIRS = (("west", 0), ("east", 1), ("north", 2), ("south", 3), ("up", 4), ("down", 5))
# GunLodDecimator.FACE_AXIS / FACE_POSITIVE（必须显式写，dir>>1 是错的）
#
# X 那一对是反的：GeoBuilder 解析基岩几何时取反 X，并把 west/east 的贴图对调以保持镜像后的贴图
# 正确，所以 `west` 这个条目实际画在 origin.x 的最大侧、`east` 画在最小侧。这里用原始 JSON 坐标
# 判定覆盖，于是两个 X 面的正负号与直觉相反；写反会"删掉外侧可见面、留下内侧看不到的面"。
FACE_AXIS = (0, 0, 2, 2, 1, 1)
FACE_POSITIVE = (True, False, False, True, True, False)
# 镜像布局（bone.mirror 或 cube.mirror）下 GeoBuilder 把 west/east 与 up/down 再对调一次。
FACE_POSITIVE_MIRRORED = (False, True, False, True, False, True)
FACE_EPSILON = 1e-4
FACE_CULL_CUBE_LIMIT = 2048

LIGHT_KEY = R.normalize((0.50, 0.80, -0.45))
LIGHT_FILL = R.normalize((-0.55, 0.20, 0.75))

HAND_NODE_NAME = "thirdperson_hand"
ANCHOR_FALLBACKS = ("thirdperson", "fixed", "ground")

WEAPONS = [
    dict(key="ak47", file="ak47_geo.json",
         expect_full=(617, 2455), expect_real=(615, 2443), expect_lod=(278, 1210)),
    dict(key="hk416d", file="hk416d_geo.json",
         expect_full=(786, 3844), expect_real=(784, 3832), expect_lod=(255, 1320)),
    dict(key="eos_nail", file="eos_helenas_nail_geo.json",
         expect_full=(3053, 5765), expect_real=(3051, 5753), expect_lod=(1767, 3084)),
    dict(key="eos_bayonet", file="eos_bayonet_eternity_geo.json",
         expect_full=(399, 2394), expect_real=(399, 2394), expect_lod=(235, 1410)),
]


# ---------------------------------------------------------------- 解析

def strip_json_comments(text: str) -> str:
    """去掉 // 行注释与 /* */ 块注释（字符串内的不动）。"""
    out, i, n, in_str = [], 0, len(text), False
    while i < n:
        ch = text[i]
        if in_str:
            out.append(ch)
            if ch == "\\" and i + 1 < n:
                out.append(text[i + 1])
                i += 2
                continue
            if ch == '"':
                in_str = False
            i += 1
            continue
        if ch == '"':
            in_str = True
            out.append(ch)
            i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] not in "\r\n":
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            j = text.find("*/", i + 2)
            i = n if j < 0 else j + 2
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def load_geo(path):
    raw = open(path, encoding="utf-8").read()
    data = json.loads(strip_json_comments(raw))
    geo = data["minecraft:geometry"][0]
    desc = geo.get("description", {})
    bones = R.flatten_bones(geo["bones"], None, 0, [])
    return bones, int(desc.get("texture_width", 64)), int(desc.get("texture_height", 64))


def load_bone_inflate(path):
    """骨骼级 inflate 表（R.Bone 用 __slots__，装不下这个字段，所以单独取）。"""
    raw = open(path, encoding="utf-8").read()
    data = json.loads(strip_json_comments(raw))
    geo = data["minecraft:geometry"][0]
    out = {}
    for b in geo["bones"]:
        name = b.get("name")
        if name is not None:
            out[name] = float(b.get("inflate") or 0.0)
    return out


def longest_edge(cube) -> float:
    """GunLodDecimator.longestEdge"""
    size = cube.get("size")
    if not size or len(size) < 3:
        return 0.0
    return max(abs(float(size[0])), abs(float(size[1])), abs(float(size[2])))


def cube_area(cube) -> float:
    """GunLodDecimator.cubeArea：方块六面面积（模型单位平方）。"""
    size = cube.get("size")
    if not size or len(size) < 3:
        return 0.0
    w, h, d = abs(float(size[0])), abs(float(size[1])), abs(float(size[2]))
    return 2.0 * (w * h + h * d + w * d)


def bone_max_edge(bone) -> float:
    """GunLodDecimator.boneMaxEdge：该骨骼所有方块里最长边最大的一条。"""
    edge = 0.0
    for c in bone.cubes or []:
        edge = max(edge, longest_edge(c))
    return edge


def bone_area(bone) -> float:
    """GunLodDecimator.boneArea：该骨骼所有方块六面面积之和。"""
    return sum(cube_area(c) for c in bone.cubes or [])


def bone_metric(bone) -> float:
    """GunLodDecimator.boneMetric：max(最长边, sqrt(表面积)/2)。"""
    return max(bone_max_edge(bone), math.sqrt(max(bone_area(bone), 0.0)) / 2.0)


def face_count(cube) -> int:
    """GunLodDecimator.faceCount：逐面 UV 按实际存在的面计，盒式 UV 固定 6 面。"""
    uv = cube.get("uv")
    if uv is None:
        return 0
    if isinstance(uv, dict):
        return sum(1 for f in FACE_ORDER if uv.get(f) is not None)
    if isinstance(uv, (list, tuple)):
        return 6
    return 0


def counts(bones):
    cubes = faces = 0
    non_empty = 0
    for b in bones:
        cs = b.cubes or []
        if cs:
            non_empty += 1
        for c in cs:
            cubes += 1
            faces += face_count(c)
    return cubes, faces, non_empty


# ------------------------------------------------- stage 4：真实旋转包围盒

def _rotation_matrix_kinetic(rotation):
    """GeoBuilder.applyTransform：Rz(rz)·Ry(ry)·Rx(rx)，rx=-a0, ry=-a1, rz=+a2。"""
    return R.mat_mul(R.mat_rot_z(math.radians(rotation[2])),
                     R.mat_mul(R.mat_rot_y(math.radians(-rotation[1])),
                               R.mat_rot_x(math.radians(-rotation[0]))))


def true_aabb(cube, bone_inflate=0.0):
    """方块真实渲染形状的紧 AABB（KINETIC 坐标系），逐字复刻 GeoBuilder.buildCube。

    - 位置：ox = -(origin.x + size.x)，即 KINETIC 解析基岩几何时取反 X。
    - inflate：cube.inflate 优先，否则用骨骼级 inflate；都按均匀外扩。
    - 旋转：pivot=(-px,py,pz)（缺省 (0,0,0)），角度 rx=-a0, ry=-a1, rz=+a2，
      变换八个角后取 min/max。未旋转时结果就是普通 origin/size 的 AABB。
    """
    o = [float(v) for v in (cube.get("origin") or (0.0, 0.0, 0.0))]
    s = [float(v) for v in (cube.get("size") or (1.0, 1.0, 1.0))]
    inf = float(cube["inflate"]) if cube.get("inflate") is not None else float(bone_inflate)
    ox = -(o[0] + s[0])
    xs = (ox - inf, ox + s[0] + inf)
    ys = (o[1] - inf, o[1] + s[1] + inf)
    zs = (o[2] - inf, o[2] + s[2] + inf)
    corners = [(x, y, z) for x in xs for y in ys for z in zs]
    rot = cube.get("rotation")
    if rot and any(abs(float(a)) > 1e-6 for a in rot):
        p = cube.get("pivot") or (0.0, 0.0, 0.0)
        pivot = (-float(p[0]), float(p[1]), float(p[2]))
        m = R.mat_mul(R.mat_translate(*pivot),
                      R.mat_mul(_rotation_matrix_kinetic([float(a) for a in rot]),
                                R.mat_translate(-pivot[0], -pivot[1], -pivot[2])))
        corners = [R.mat_apply(m, c) for c in corners]
    lo = [min(c[k] for c in corners) for k in range(3)]
    hi = [max(c[k] for c in corners) for k in range(3)]
    return lo, hi


def cube_volume(cube) -> float:
    """方块体积（旋转不改变体积）。"""
    s = cube.get("size") or (0.0, 0.0, 0.0)
    return abs(float(s[0])) * abs(float(s[1])) * abs(float(s[2]))


def bone_fill(bone, bone_inflate=0.0):
    """骨骼的"实心度" = 所有方块体积和 / 真实包围盒体积。

    返回 (fill, bbox_vol, sum_vol, lo, hi)。
    """
    cubes = bone.cubes or []
    if not cubes:
        return 0.0, 0.0, 0.0, [0.0] * 3, [0.0] * 3
    lo = [float("inf")] * 3
    hi = [float("-inf")] * 3
    vol = 0.0
    for c in cubes:
        clo, chi = true_aabb(c, bone_inflate)
        for k in range(3):
            lo[k] = min(lo[k], clo[k])
            hi[k] = max(hi[k], chi[k])
        vol += cube_volume(c)
    bbox_vol = 1.0
    for k in range(3):
        bbox_vol *= max(0.0, hi[k] - lo[k])
    if bbox_vol <= 0.0:
        return 0.0, 0.0, vol, lo, hi
    return vol / bbox_vol, bbox_vol, vol, lo, hi


def _collapse_uv(donor):
    """折叠盒子的 UV：供体的六个面必须齐全。

    原模型里很多方块只写"看得见的那几个面"（barrel4 的供体只有 4 个面），照抄会让盒子缺面、
    从缺的那一侧看过去是空的——离线渲染实测 ak47 会因此丢 1232 个可见像素。缺的面用供体
    已有的面补齐（同一小块贴图），这也正是"没有凹槽的实心条"该有的样子。

    补面优先用**对面**（west<->east、north<->south、up<->down），找不到才退回"第一个非空面"。
    因为 UV 的轴对应是 west/east: u=z,v=y、north/south: u=x,v=y、up/down: u=x,v=z；
    用 west 去补 up 会把 patch 的两条轴整个配错。见 gun_lod_stretch_options.py 的实测。
    """
    uv = donor.get("uv")
    if not isinstance(uv, dict):
        return uv
    present = [f for f in FACE_ORDER if uv.get(f) is not None]
    if not present:
        return uv
    fallback = uv[present[0]]
    opposite = {"west": "east", "east": "west", "north": "south",
                "south": "north", "up": "down", "down": "up"}
    out = {}
    for f in FACE_ORDER:
        if uv.get(f) is not None:
            out[f] = uv[f]
        else:
            opp = opposite[f]
            out[f] = uv[opp] if uv.get(opp) is not None else fallback
    return out


def _collapsed_face_count(uv) -> int:
    """折叠盒子的面数：逐面 UV 补齐后是 6 面（只要有一个面），盒式 UV 也是 6 面。"""
    if uv is None:
        return 0
    if not isinstance(uv, dict):
        return 6
    return 6 if any(uv.get(f) is not None for f in FACE_ORDER) else 0


def _slice_axis(lo, hi) -> int:
    """包围盒最长的那条轴（网格里切得最细的方向）。"""
    return max(range(3), key=lambda k: hi[k] - lo[k])


def _grid_boxes(cubes, inflate, lo, hi, long_count, short_count, eps=None):
    """把骨骼包围盒切成粗体素网格，每个"有料"的格子发出一个盒子。

    规则（明确写死）：
    - 最长轴切 `long_count` 格，另外两轴各切 `short_count` 格。
    - 格子盒子 = 所有与该格子**相交**的方块的真实 AABB **裁剪到该格子**后的并集。
      裁剪是必须的：一根贯穿整根骨骼的长条（导轨底座）若按"中心落在哪个格子"分配，
      只会进一个格子，那个格子就横跨整根骨骼，轮廓就丢了。
    - 空格子不发盒子。所以凹截面/弯截面只会在有料的地方留下台阶，不会被填平。
    - 供体必须有面：无面方块（uv == null 或逐面 UV 六面全缺）在 GeoBuilder 里生成 0 个四边形，
      复制它的 UV 只会得到隐形盒子。整个格子只有无面方块时也不发盒子（那部分本来就不画）。

    每个盒子一定装得下它覆盖的那部分几何，所以所有盒子并起来一定装得下整根骨骼——
    轮廓只会变大，绝不会丢可见像素。返回 [(blo, bhi, donor_cube)]。
    """
    axis = _slice_axis(lo, hi)
    counts = [short_count, short_count, short_count]
    counts[axis] = long_count
    if eps is None:
        eps = SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
    edges = []
    for k in range(3):
        count = max(1, int(counts[k]))
        span = hi[k] - lo[k]
        if span <= 0.0:
            edges.append([lo[k], hi[k]])
        else:
            edges.append([lo[k] + span * i / count for i in range(count + 1)])

    boxes = []
    for i in range(len(edges[0]) - 1):
        for j in range(len(edges[1]) - 1):
            for m in range(len(edges[2]) - 1):
                slabs = ((0, i), (1, j), (2, m))
                blo = [float("inf")] * 3
                bhi = [float("-inf")] * 3
                donor = None
                donor_vol = -1.0
                for c in cubes:
                    clo, chi = true_aabb(c, inflate)
                    if any(chi[k] <= edges[k][idx] + eps or clo[k] >= edges[k][idx + 1] - eps
                           for k, idx in slabs):
                        continue
                    for k, idx in slabs:
                        blo[k] = min(blo[k], max(clo[k], edges[k][idx]))
                        bhi[k] = max(bhi[k], min(chi[k], edges[k][idx + 1]))
                    vol = cube_volume(c)
                    cand_faces = face_count(c) > 0
                    # 供体必须至少有一个面（无面方块生成 0 个四边形，复制它的 UV = 隐形盒子）。
                    # 整个格子只有无面方块时不发盒子：那部分几何在原模型里本来就不画。
                    if cand_faces and (donor is None or vol > donor_vol):
                        donor = c
                        donor_vol = vol
                if donor is not None:
                    boxes.append((blo, bhi, donor))
    return boxes


def _merge_boxes(boxes, eps):
    """把"截面相同且贴在一起"的相邻盒子合并。

    网格本身不发合并，所以一根直的零件会被切成好几段。合并只在不改变并集的前提下进行
    （两轴截面逐位相同、第三轴相接），因此轮廓一个像素都不会变，只是面数变少——
    省下来的面数预算可以拿去换更细的网格。
    """
    boxes = [([float(v) for v in blo], [float(v) for v in bhi], donor)
             for blo, bhi, donor in boxes]
    changed = True
    while changed:
        changed = False
        out = []
        used = [False] * len(boxes)
        for i in range(len(boxes)):
            if used[i]:
                continue
            cur = boxes[i]
            for j in range(i + 1, len(boxes)):
                if used[j]:
                    continue
                other = boxes[j]
                for axis in range(3):
                    touching = (abs(cur[1][axis] - other[0][axis]) <= eps
                                or abs(other[1][axis] - cur[0][axis]) <= eps)
                    if not touching:
                        continue
                    same_cross = all(abs(cur[0][k] - other[0][k]) <= eps
                                     and abs(cur[1][k] - other[1][k]) <= eps
                                     for k in range(3) if k != axis)
                    if not same_cross:
                        continue
                    cur = ([min(cur[0][k], other[0][k]) for k in range(3)],
                           [max(cur[1][k], other[1][k]) for k in range(3)],
                           cur[2] if cube_volume(cur[2]) >= cube_volume(other[2]) else other[2])
                    used[j] = True
                    changed = True
                    break
            out.append(cur)
        boxes = out
    return boxes


def _box_cube(blo, bhi, donor):
    """把 KINETIC 空间的盒子写成基岩坐标系的 cube（X 要再取反一次，见 GeoBuilder）。"""
    return {
        "origin": [-bhi[0], blo[1], blo[2]],
        "size": [bhi[0] - blo[0], bhi[1] - blo[1], bhi[2] - blo[2]],
        "inflate": 0.0,
        "uv": _collapse_uv(donor),
        "mirror": donor.get("mirror", False),
    }


def collapse_bones(bones, bone_inflate=None, fill_threshold=FILL_THRESHOLD):
    """GunLodDecimator.collapseBoxLikeBones（阶段 4）。

    通过实心度检验的骨骼换成粗体素网格的盒子：凹/弯截面只在有料处留台阶，表面沟壑全部抹平。
    分辨率从 GRID_LADDER 里取**最细且满足面数目标**的那一档；一档都不满足就放弃折叠。
    返回 [(名字, 原方块数, fill, bbox体积, 方块体积和, 盒子数, 网格档位)]。
    """
    bone_inflate = bone_inflate or {}
    collapsed = []
    for b in bones:
        cubes = b.cubes or []
        if len(cubes) < 2:
            continue
        inflate = float(bone_inflate.get(b.name, 0.0) or 0.0)
        fill, bbox_vol, vol, lo, hi = bone_fill(b, inflate)
        if bbox_vol <= 0.0 or fill < fill_threshold:
            continue
        total_faces = sum(face_count(c) for c in cubes)
        eps = SLICE_MERGE_EPSILON * max(1e-6, max(hi[k] - lo[k] for k in range(3)))
        chosen = None
        chosen_level = None
        for level, (long_count, short_count) in enumerate(GRID_LADDER):
            boxes = _grid_boxes(cubes, inflate, lo, hi, long_count, short_count, eps)
            if not boxes:
                continue
            boxes = _merge_boxes(boxes, eps)
            new_faces = sum(_collapsed_face_count(_collapse_uv(donor))
                            for _blo, _bhi, donor in boxes)
            if new_faces <= total_faces * COLLAPSE_FACE_TARGET:
                chosen = boxes
                chosen_level = (long_count, short_count)
                break
        if chosen is None:
            continue
        b.cubes = [_box_cube(blo, bhi, donor) for blo, bhi, donor in chosen]
        collapsed.append((b.name, len(cubes), fill, bbox_vol, vol,
                          len(chosen), chosen_level))
    return collapsed



def is_replaced_by_functional_renderer(bone_name) -> bool:
    """GunLodDecimator.isReplacedByFunctionalRenderer"""
    return bool(bone_name) and (bone_name.endswith("_pos")
                                or bone_name == "muzzle_flash"
                                or bone_name == "shell")


ATTACHMENT_NODES = frozenset((
    "attachment_adapter", "additional_magazine",
    "mag_standard", "mag_extended_1", "mag_extended_2", "mag_extended_3",
    "handguard_default", "handguard_tactical",
    "carry", "sight", "sight_folded", "laser_beam",
    "bullet_in_mag", "bullet_in_barrel", "bullet_chain",
    "muzzle_flash", "shell",
))


def is_attachment_bone(bone_name, parents) -> bool:
    """GunLodDecimator.isAttachmentBone：沿 parent 链向上查 TaCZ 的可安装配件节点。"""
    current, guard = bone_name, 0
    while current is not None and guard < 256:
        if current in ATTACHMENT_NODES:
            return True
        current = parents.get(current)
        guard += 1
    return False



def decimate_bones_only(bones, min_bone_metric=THRESHOLD):
    """GunLodDecimator.decimateBonesOnly（阶段 1+2，不碰面级剔除）。

    返回 (被清空的骨骼名, 被清空的方块数, 被保留的方块数)。
    """
    emptied, dropped, kept = [], 0, 0
    for b in bones:
        cs = b.cubes or []
        if not cs:
            continue
        if is_replaced_by_functional_renderer(b.name) \
                or (min_bone_metric > 0.0 and bone_metric(b) < min_bone_metric):
            emptied.append(b.name)
            dropped += len(cs)
            b.cubes = []
        else:
            kept += len(cs)
    return emptied, dropped, kept


def _is_face_covered(lo, hi, index, direction, mirrored=False) -> bool:
    """GunLodDecimator.isFaceCovered：方块 index 的 direction 面是否被同骨骼另一方块盖住。

    方向 -> 轴 / 正负号必须查显式表（Java 的 FACE_AXIS / FACE_POSITIVE）：
    方向表是 0=west(-X) 1=east(+X) 2=north(-Z) 3=south(+Z) 4=up(+Y) 5=down(-Y)。
    判据是"覆盖方在外侧贴住或越过该面所在平面"（flush-or-beyond），
    而不是"跨越"——面贴面相邻的两个方块（A 占 [0,2]、B 占 [2,4]）B 并不跨越 x=2。
    """
    axis = FACE_AXIS[direction]
    positive = (FACE_POSITIVE_MIRRORED if mirrored else FACE_POSITIVE)[direction]
    plane = hi[index][axis] if positive else lo[index][axis]
    oa, ob = (axis + 1) % 3, (axis + 2) % 3
    for j in range(len(lo)):
        if j == index or lo[j] is None:
            continue
        if positive:
            if lo[j][axis] > plane + FACE_EPSILON or hi[j][axis] < plane + FACE_EPSILON:
                continue
        else:
            if hi[j][axis] < plane - FACE_EPSILON or lo[j][axis] > plane - FACE_EPSILON:
                continue
        if (lo[j][oa] <= lo[index][oa] + FACE_EPSILON
                and hi[j][oa] >= hi[index][oa] - FACE_EPSILON
                and lo[j][ob] <= lo[index][ob] + FACE_EPSILON
                and hi[j][ob] >= hi[index][ob] - FACE_EPSILON):
            return True
    return False


def is_axis_aligned_box(cube) -> bool:
    """GunLodDecimator.isAxisAlignedBox：只有轴对齐时 origin/size 才等于实际画出来的盒子。"""
    rotation = cube.get("rotation")
    if rotation is None:
        return True
    return all(abs(float(a)) <= 1e-6 for a in rotation)


def cull_occluded_faces(bones, bone_inflate=None):
    """GunLodDecimator.cullOccludedFaces（阶段 3）：骨骼内面级遮挡剔除。

    - 带旋转的方块不参与（既不当被剔除方，也不当覆盖方）：它的 origin/size 包围盒
      不等于实际画出的盒子，两边都会判错。
    - cube.inflate 是均匀外扩，直接并进包围盒（精确）。
    - 骨骼级 inflate 的骨骼整块跳过。
    返回 (整块删掉的方块数, 被抹掉的 UV 面条目数)。
    """
    bone_inflate = bone_inflate or {}
    dropped_cubes = nulled_faces = 0
    for b in bones:
        cubes = b.cubes or []
        if len(cubes) < 2 or len(cubes) > FACE_CULL_CUBE_LIMIT:
            continue
        if abs(float(bone_inflate.get(b.name, 0.0) or 0.0)) > 1e-6:
            continue
        lo, hi, mirrored = [], [], []
        for c in cubes:
            mirrored.append(bool(getattr(b, "mirror", False)) or bool(c.get("mirror")))
            if not is_axis_aligned_box(c):
                lo.append(None)
                hi.append(None)
                continue
            o = c.get("origin") or [0, 0, 0]
            s = c.get("size") or [1, 1, 1]
            # inflate 是有符号的：负值内缩，取绝对值会误判覆盖关系。
            inf = float(c.get("inflate") or 0.0)
            lo.append([float(o[0]) - inf, float(o[1]) - inf, float(o[2]) - inf])
            hi.append([float(o[0]) + float(s[0]) + inf,
                       float(o[1]) + float(s[1]) + inf,
                       float(o[2]) + float(s[2]) + inf])
        kept = []
        for i, cube in enumerate(cubes):
            if lo[i] is None:
                kept.append(cube)          # 旋转方块：原样保留，不做面级剔除
                continue
            uv = cube.get("uv")
            faces = uv if isinstance(uv, dict) else None
            covered = [_is_face_covered(lo, hi, i, d, mirrored[i]) for d in range(6)]
            covered_count = sum(covered)
            if covered_count == 6:
                dropped_cubes += 1
                continue
            if faces is not None and covered_count > 0:
                for d, (name, _num) in enumerate(DIRS):
                    if covered[d] and faces.get(name) is not None:
                        faces[name] = None
                        nulled_faces += 1
                if not any(faces.get(n) is not None for n in FACE_ORDER):
                    dropped_cubes += 1
                    continue
            kept.append(cube)
        b.cubes = kept
    return dropped_cubes, nulled_faces


def _percentile(values, p):
    """线性插值分位数（与 Java 端逐字一致）。"""
    if not values:
        return 0.0
    s = sorted(values)
    if len(s) == 1:
        return s[0]
    k = (len(s) - 1) * p
    f = int(math.floor(k))
    c = min(f + 1, len(s) - 1)
    return s[f] + (s[c] - s[f]) * (k - f)


def _candidate_bones(bones, skip_attachments):
    """参与体量取舍的骨骼：有方块、不是标记骨骼、（可选）不是可安装配件子树。"""
    parents = {}
    for b in bones:
        if b.name and b.parent:
            parents[b.name] = b.parent
    out = []
    for b in bones:
        if not b.cubes or is_replaced_by_functional_renderer(b.name):
            continue
        if skip_attachments and is_attachment_bone(b.name, parents):
            continue
        out.append(b)
    return out


def adaptive_threshold(bones, total_faces, min_bone_metric, skip_attachments=False):
    """GunLodDecimator 的自适应体量阈值（阶段 2）。

    相对项：`RELATIVE_FRACTION × p95(本模型骨骼体量)`——随模型自适应，但实测
    单独用它在 hk416d 与 eos 之间拉不开（两者 p95 只差 2 倍，需要的阈值差 3 倍），
    因此再加一个"面数预算"上限：按体量从大到小保留，直到累计面数达到
    `KEEP_FACE_FRACTION × 原始面数`。取两者较小值 = 更保守的那个，
    于是"绝不因为相对阈值而过度削减"。
    """
    cands = _candidate_bones(bones, skip_attachments)
    metrics = [bone_metric(b) for b in cands]
    relative = RELATIVE_FRACTION * _percentile(metrics, RELATIVE_PERCENTILE)
    need = KEEP_FACE_FRACTION * total_faces
    budget = 0.0
    if need > 0.0:
        acc = 0.0
        for b in sorted(cands, key=lambda x: -bone_metric(x)):
            acc += sum(face_count(c) for c in (b.cubes or []))
            if acc >= need:
                budget = bone_metric(b)
                break
    return max(float(min_bone_metric), min(relative, budget))


def decimate(bones, min_bone_metric=THRESHOLD, bone_inflate=None, skip_attachments=False):
    """GunLodDecimator.decimate：阶段 1（标记）→ 4（折叠）→ 3（面剔除）→ 2（整体取舍）。

    顺序说明：阶段 4 必须在阶段 3 之前。折叠后的方块要拿到供体方块**完整**的 UV；
    若先做面级剔除，供体被剔除过的 UV 会被复制到盒子上，盒子会缺面（出现洞）。
    阶段 2 放在最后，是因为面数预算要按"折叠+剔除之后"的每骨骼面数来算。
    """
    bone_inflate = bone_inflate or {}
    parents = {}
    for b in bones:
        if b.name and b.parent:
            parents[b.name] = b.parent
    for b in bones:
        if not b.cubes:
            continue
        if is_replaced_by_functional_renderer(b.name) \
                or (skip_attachments and is_attachment_bone(b.name, parents)):
            b.cubes = []
    total_faces = sum(face_count(c) for b in bones for c in (b.cubes or []))
    collapsed = collapse_bones(bones, bone_inflate)
    culled, nulled = cull_occluded_faces(bones, bone_inflate)
    threshold = adaptive_threshold(bones, total_faces, min_bone_metric, skip_attachments)
    dropped = 0
    for b in bones:
        if b.cubes and bone_metric(b) < threshold:
            dropped += len(b.cubes)
            b.cubes = []
    return collapsed, culled, nulled, threshold, dropped



# ---------------------------------------------------------------- 变换 / 几何

def bone_matrices(bones):
    """静止姿态（无动画）：等价于 anim_render.render_pose 的 pose={} 分支。

    注意：为了和 KINETIC 的 `GeoBuilder` 完全一致（它解析基岩几何时取反 X），
    这里用"只取反 Y/Z 旋转角 + 最后镜像 X"的等价写法：`M·R(a)·M` 正好等于
    取反 Y/Z 之后的 R，于是世界坐标逐位等于 KINETIC 的渲染结果。
    """
    by_name = {b.name: b for b in bones}
    cache = {}

    def world_of(bone):
        if bone.name in cache:
            return cache[bone.name]
        p = bone.pivot
        local = R.mat_mul(
            R.mat_translate(p[0], p[1], p[2]),
            R.mat_mul(R.rotation_matrix([bone.rotation[0], -bone.rotation[1],
                                         -bone.rotation[2]]),
                      R.mat_mul(R.mat_scale(1.0, 1.0, 1.0),
                                R.mat_translate(-p[0], -p[1], -p[2]))))
        parent = by_name.get(bone.parent) if bone.parent else None
        m = R.mat_mul(world_of(parent), local) if parent else local
        cache[bone.name] = m
        return m

    return {b.name: world_of(b) for b in bones}


def _mirror_rot(cube):
    """浅拷贝并把 rotation 的 Y/Z 两个角取反。

    KINETIC 渲染 = 先镜像 X、再按 GeoBuilder 的约定旋转。把镜像折进旋转里就是
    `M·R(a)·M`；因为 `M·Rx·M = Rx`、`M·Ry(a)·M = Ry(-a)`、`M·Rz(a)·M = Rz(-a)`，
    所以等价于"只取反 Y/Z、最后再镜像 X"。X 角绝不能取反。
    """
    rot = cube.get("rotation")
    if not rot:
        return cube
    out = dict(cube)
    out["rotation"] = [float(rot[0]), -float(rot[1]), -float(rot[2])]
    return out


def mirror_x(p):
    return (-p[0], p[1], p[2])


def build_triangles(bones):
    """返回 (tris, verts)。tris 元素 = (v0,v1,v2,normal,color,bone_index)。

    只画"实际存在的面"：逐面 UV 的方块按 UV 里出现的面画，盒式 UV 画 6 面，
    没有 UV 的方块不画——与 GunLodDecimator.faceCount 的口径完全一致，
    于是"渲染的四边形数"== "统计的面数"。
    """
    mats = bone_matrices(bones)
    tris, verts = [], []
    for bi, bone in enumerate(bones):
        m = mats[bone.name]
        for cube in bone.cubes or []:
            uv = cube.get("uv")
            per_face = uv if isinstance(uv, dict) else None
            if uv is None:
                continue
            for face, pts, _uvbase, _uvsize in R.cube_faces(_mirror_rot(cube)):
                if per_face is not None and per_face.get(face) is None:
                    continue
                wp = [mirror_x(R.mat_apply(m, p)) for p in pts]
                verts.extend(wp)
                ref = mirror_x(R.mat_apply_dir(m, R.FACE_NORMALS[face]))
                n = R.cross(R.sub(wp[1], wp[0]), R.sub(wp[2], wp[0]))
                if R.dot(n, ref) < 0:
                    n = (-n[0], -n[1], -n[2])
                n = R.normalize(n)
                lam = (0.38
                       + 0.55 * max(0.0, R.dot(n, LIGHT_KEY))
                       + 0.15 * max(0.0, R.dot(n, LIGHT_FILL)))
                color = tuple(min(255, int(ch * lam)) for ch in BODY)
                tris.append((wp[0], wp[1], wp[2], n, color, bi))
                tris.append((wp[0], wp[2], wp[3], n, color, bi))
    return tris, verts



def bbox(verts):
    xs = [v[0] for v in verts]
    ys = [v[1] for v in verts]
    zs = [v[2] for v in verts]
    return (min(xs), min(ys), min(zs)), (max(xs), max(ys), max(zs))


# ---------------------------------------------------------------- 渲染

class Camera:
    def __init__(self, verts, w, h, yaw_deg, pitch_deg, margin):
        lo, hi = bbox(verts)
        center = tuple((lo[i] + hi[i]) / 2.0 for i in range(3))
        extent = max(hi[i] - lo[i] for i in range(3))
        self.center, self.extent = center, extent
        self.w, self.h = w, h
        dist = extent * 2.6
        ry, rp = math.radians(yaw_deg), math.radians(pitch_deg)
        self.eye = (center[0] + dist * math.sin(ry) * math.cos(rp),
                    center[1] + dist * math.sin(rp),
                    center[2] + dist * math.cos(ry) * math.cos(rp))
        self.fwd = R.normalize(R.sub(center, self.eye))
        self.right = R.normalize(R.cross(self.fwd, (0.0, 1.0, 0.0)))
        self.up = R.cross(self.right, self.fwd)
        half_w, half_h = w / 2.0 - margin, h / 2.0 - margin
        focal = float("inf")
        for v in verts:
            d = R.sub(v, self.eye)
            cz = R.dot(d, self.fwd)
            if cz <= 0.05:
                continue
            cx, cy = abs(R.dot(d, self.right)), abs(R.dot(d, self.up))
            if cx > 1e-9:
                focal = min(focal, half_w * cz / cx)
            if cy > 1e-9:
                focal = min(focal, half_h * cz / cy)
        self.focal = focal

    def project(self, p):
        d = R.sub(p, self.eye)
        cx, cy, cz = R.dot(d, self.right), R.dot(d, self.up), R.dot(d, self.fwd)
        if cz <= 0.05:
            return None
        return (self.w / 2.0 + cx * self.focal / cz,
                self.h / 2.0 - cy * self.focal / cz,
                cz)

    def on_screen_bbox(self, verts):
        xs, ys = [], []
        for v in verts:
            q = self.project(v)
            if q:
                xs.append(q[0])
                ys.append(q[1])
        if not xs:
            return (0.0, 0.0, 0.0, 0.0)
        return (min(xs), min(ys), max(xs), max(ys))


class TaggedCanvas(R.Canvas):
    """R.Canvas + 每个像素记录写它的骨骼索引（用于给孤立连通域归因）。"""

    def __init__(self, w, h, bg):
        super().__init__(w, h, bg)
        self.owner = [-1] * (w * h)
        self.oid = -1

    def px(self, x, y, rgb, z):
        if x < 0 or y < 0 or x >= self.w or y >= self.h:
            return
        idx = y * self.w + x
        if z >= self.depth[idx]:
            return
        self.depth[idx] = z
        self.owner[idx] = self.oid
        self.color[idx * 3:idx * 3 + 3] = bytes(rgb)


def render(tris, camera, ss=SS, bg=BG, edges=True, tagged=False):
    canvas = TaggedCanvas(int(camera.w * ss), int(camera.h * ss), bg) if tagged \
        else R.Canvas(int(camera.w * ss), int(camera.h * ss), bg)
    proj = []
    for (a, b, c, _n, color, bi) in tris:
        pa, pb, pc = camera.project(a), camera.project(b), camera.project(c)
        if pa is None or pb is None or pc is None:
            continue
        pa = (pa[0] * ss, pa[1] * ss, pa[2])
        pb = (pb[0] * ss, pb[1] * ss, pb[2])
        pc = (pc[0] * ss, pc[1] * ss, pc[2])
        if tagged:
            canvas.oid = bi
        R.fill_triangle(canvas, pa, pb, pc, color)
        proj.append((pa, pb, pc, color, bi))
    if edges:
        for (pa, pb, pc, color, bi) in proj:
            if tagged:
                canvas.oid = bi
            ec = tuple(int(ch * 0.45) for ch in color)
            for u, v in ((pa, pb), (pb, pc), (pc, pa)):
                R.line(canvas, (u[0], u[1], u[2] * 0.985), (v[0], v[1], v[2] * 0.985), ec)
    rgb, w, h = R.downsample(canvas, ss)
    owner_ds = None
    if tagged:
        owner_ds = downsample_owner(canvas.owner, canvas.w, canvas.h, ss)
    return rgb, w, h, owner_ds


def downsample_owner(owner, w, h, ss):
    """把超采样层的 owner 图按 2x2 众数降到目标分辨率。"""
    ow, oh = w // ss, h // ss
    out = [-1] * (ow * oh)
    for y in range(oh):
        for x in range(ow):
            tally = {}
            for dy in range(ss):
                for dx in range(ss):
                    o = owner[(y * ss + dy) * w + (x * ss + dx)]
                    if o >= 0:
                        tally[o] = tally.get(o, 0) + 1
            if tally:
                out[y * ow + x] = max(tally.items(), key=lambda kv: kv[1])[0]
    return out


def non_bg_fraction(rgb, w, h, bg=BG):
    n = 0
    for i in range(0, len(rgb), 3):
        if (rgb[i], rgb[i + 1], rgb[i + 2]) != bg:
            n += 1
    return n / (w * h), n, w * h


# ---------------------------------------------------------------- 连通域

def components(rgb, w, h, bg=BG, owner=None, bones=None, max_report=8):
    """非背景像素的 4-邻接连通域。返回 (总数, [ {size,bbox,owners} ] 按大小降序)。"""
    fg = bytearray(w * h)
    for i in range(w * h):
        j = i * 3
        if (rgb[j], rgb[j + 1], rgb[j + 2]) != bg:
            fg[i] = 1
    lab = [0] * (w * h)
    comps = []
    for start in range(w * h):
        if not fg[start] or lab[start]:
            continue
        cid = len(comps) + 1
        stack = [start]
        lab[start] = cid
        size = 0
        x0 = y0 = 10 ** 9
        x1 = y1 = -1
        tally = {}
        while stack:
            i = stack.pop()
            size += 1
            y, x = divmod(i, w)
            if x < x0: x0 = x
            if x > x1: x1 = x
            if y < y0: y0 = y
            if y > y1: y1 = y
            if owner is not None and owner[i] >= 0:
                tally[owner[i]] = tally.get(owner[i], 0) + 1
            if x > 0 and fg[i - 1] and not lab[i - 1]:
                lab[i - 1] = cid; stack.append(i - 1)
            if x < w - 1 and fg[i + 1] and not lab[i + 1]:
                lab[i + 1] = cid; stack.append(i + 1)
            if y > 0 and fg[i - w] and not lab[i - w]:
                lab[i - w] = cid; stack.append(i - w)
            if y < h - 1 and fg[i + w] and not lab[i + w]:
                lab[i + w] = cid; stack.append(i + w)
        top = sorted(tally.items(), key=lambda kv: -kv[1])[:3]
        comps.append(dict(size=size, bbox=(x0, y0, x1, y1),
                          owners=[(bones[k] if bones else k, v) for k, v in top]))
    comps.sort(key=lambda c: -c["size"])
    return len(comps), comps[:max_report]


# ---------------------------------------------------------------- 锚点验证

def hand_anchor(bones):
    """GunLodDecimator.handAnchor：thirdperson_hand -> thirdperson/fixed/ground -> root -> 几何中心。

    返回 (anchor, source_name)。anchor 是模型单位、KINETIC 坐标系下"把该节点搬到原点"的平移。
    """
    by_name = {b.name: b for b in bones}
    for name in (HAND_NODE_NAME,) + ANCHOR_FALLBACKS + ("root",):
        b = by_name.get(name)
        if b is not None and b.pivot and len(b.pivot) >= 3:
            p = b.pivot
            return [p[0], -p[1], -p[2]], name
    # 几何中心兜底（KINETIC 空间中心的相反数）
    lo = [float("inf")] * 3
    hi = [float("-inf")] * 3
    any_cube = False
    for b in bones:
        for c in b.cubes or []:
            o = c.get("origin")
            if not o or len(o) < 3:
                continue
            s = c.get("size") if c.get("size") and len(c["size"]) >= 3 else [0, 0, 0]
            for k in range(3):
                lo[k] = min(lo[k], float(o[k]))
                hi[k] = max(hi[k], float(o[k]) + float(s[k]))
            any_cube = True
    if not any_cube:
        return [0.0, 0.0, 0.0], "zero"
    return [(lo[0] + hi[0]) / 2.0, -(lo[1] + hi[1]) / 2.0, -(lo[2] + hi[2]) / 2.0], "geometryCenter"


def anchor_report(bones, scale=(1.0, 1.0, 1.0)):
    """独立验算 GunLodDecimator.handAnchor + 渲染端 translate(anchor*s/16); scale(s)。

    KINETIC 解析基岩几何时取反 X（GeoBuilder: addPivot(-pivot[0])），所以该节点在 KINETIC
    坐标系里的枢轴是 (-x, y, z)。handAnchor 返回 (x, -y, -z)（模型单位）。
    渲染端先 translate(anchor_i*s_i/16) 再 scale(s)，于是
        结果_i = anchor_i*s_i/16 + s_i * P_i/16
    其中 P 是该节点在 KINETIC 空间中的世界位置（模型单位）。这里逐骨骼建矩阵求出 P。
    """
    by_name = {b.name: b for b in bones}
    anchor, source = hand_anchor(bones)
    node = by_name.get(source)
    if node is None:
        return None
    # 链条上不允许有旋转，否则"纯平移"的前提不成立
    chain, cur = [], node
    while cur is not None:
        chain.append(cur)
        cur = by_name.get(cur.parent) if cur.parent else None
    rotations = [(b.name, b.rotation) for b in chain
                 if any(abs(v) > 1e-9 for v in (b.rotation or (0, 0, 0)))]

    # KINETIC 空间：X 取反
    def kinetic_pivot(b):
        p = b.pivot
        return (-p[0], p[1], p[2])

    # 建 KINETIC 空间的骨骼世界矩阵（链条上无旋转时 L_b == I，但仍按完整公式算）
    cache = {}

    def world(b):
        if b.name in cache:
            return cache[b.name]
        p = kinetic_pivot(b)
        rot = b.rotation or (0, 0, 0)
        local = R.mat_mul(
            R.mat_translate(p[0], p[1], p[2]),
            R.mat_mul(R.rotation_matrix(rot),
                      R.mat_mul(R.mat_scale(1.0, 1.0, 1.0),
                                R.mat_translate(-p[0], -p[1], -p[2]))))
        par = by_name.get(b.parent) if b.parent else None
        m = R.mat_mul(world(par), local) if par else local
        cache[b.name] = m
        return m

    P = R.mat_apply(world(node), kinetic_pivot(node))          # 该节点世界位置（模型单位）
    raw_pivot = node.pivot
    res = tuple(anchor[i] * scale[i] / 16.0 + scale[i] * P[i] / 16.0 for i in range(3))
    return dict(
        source=source, pivot=list(raw_pivot), anchor=list(anchor),
        anchor_blocks=[a / 16.0 for a in anchor],
        node_world_kinetic=P, own_pivot_kinetic=kinetic_pivot(node),
        parent_offset=tuple(P[i] - kinetic_pivot(node)[i] for i in range(3)),
        chain=[b.name for b in chain], rotations_on_chain=rotations,
        residual=res, residual_norm=math.sqrt(sum(v * v for v in res)),
        residual_model_units=math.sqrt(sum(v * v for v in res)) * 16.0,
        scale=list(scale),
    )


# ---------------------------------------------------------------- 拼图

def load_font(size):
    for path in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                 "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"):
        if os.path.exists(path):
            try:
                from PIL import ImageFont
                return ImageFont.truetype(path, size)
            except Exception:
                pass
    from PIL import ImageFont
    return ImageFont.load_default()


def compose_side_by_side(panels, out_path, caption):
    """panels: [(PIL.Image, title, subtitle)]"""
    from PIL import Image, ImageDraw
    pad, gap, bar = 16, 24, 62
    pw, ph = W, H
    total_w = pad * 2 + pw * len(panels) + gap * (len(panels) - 1)
    total_h = pad * 2 + bar + ph + 34
    img = Image.new("RGB", (total_w, total_h), BG)
    draw = ImageDraw.Draw(img)
    f_title, f_sub, f_cap = load_font(24), load_font(17), load_font(15)
    for i, (panel, title, subtitle) in enumerate(panels):
        x = pad + i * (pw + gap)
        y = pad + bar
        draw.text((x + 2, pad + 6), title, font=f_title, fill=(236, 238, 242))
        draw.text((x + 2, pad + 34), subtitle, font=f_sub, fill=(150, 200, 240))
        img.paste(panel.convert("RGB"), (x, y))
        draw.rectangle([x - 1, y - 1, x + pw, y + ph], outline=(70, 76, 86))
        if i:
            sx = x - gap // 2
            draw.line([sx, pad + 4, sx, pad + bar + ph], fill=(58, 64, 74), width=1)
    draw.text((pad + 2, total_h - pad - 20), caption, font=f_cap, fill=(150, 156, 166))
    img.save(out_path)
    return total_w, total_h


# ---------------------------------------------------------------- 单个武器

def process(weapon):
    from PIL import Image
    key, path = weapon["key"], os.path.join(TACZ_DIR, weapon["file"])
    print("=" * 78)
    print(f"### {key}   ({weapon['file']})")
    bones, tw, th = load_geo(path)
    print(f"geometry: texture {tw}x{th}  bones {len(bones)}")

    # ---- 完整模型
    full_cubes, full_faces, full_bones = counts(bones)
    print(f"[full] cubes={full_cubes} faces={full_faces} non-empty bones={full_bones}")
    assert (full_cubes, full_faces) == weapon["expect_full"], \
        f"{key} 完整模型解析错误：{full_cubes}/{full_faces}（期望 {weapon['expect_full']}）"

    full_tris, full_verts = build_triangles(bones)
    assert len(full_tris) // 2 == full_faces, \
        f"{key} 渲染面数 {len(full_tris)//2} != 统计面数 {full_faces}"
    print(f"[full] rendered quads={len(full_tris)//2} (== counted faces)")
    camera = Camera(full_verts, W, H, YAW, PITCH, MARGIN)
    sb = camera.on_screen_bbox(full_verts)
    print(f"camera: yaw={YAW} pitch={PITCH} focal={camera.focal:.1f} | "
          f"screen bbox x {sb[0]:.1f}..{sb[2]:.1f}  y {sb[1]:.1f}..{sb[3]:.1f}")

    rgb_full, w, h, _ = render(full_tris, camera)
    p_full = os.path.join(OUT_DIR, f"{key}_full.png")
    R.write_png(p_full, rgb_full, w, h)
    frac_full, n_full, tot = non_bg_fraction(rgb_full, w, h)
    print(f"[full] non-background pixels: {n_full}/{tot} = {frac_full:.4f}")

    # ---- 真实几何对照（只去标记骨骼，不做体量取舍、不做面级剔除）
    #      这就是"完整模型减掉 TaCZ 从不绘制的标记方块"的样子，用作轮廓/细节的基准。
    bones0, _, _ = load_geo(path)
    e0, d0, k0 = decimate_bones_only(bones0, 0.0)
    c0, f0, b0 = counts(bones0)
    print(f"[real] markers emptied={e0} -> cubes={c0} faces={f0} non-empty bones={b0}")
    assert (c0, f0) == weapon["expect_real"], \
        f"{key} 真实几何结果错误：{c0}/{f0}（期望 {weapon['expect_real']}）"

    # ---- LOD：阶段 1（标记）→ 4（折叠）→ 3（面剔除）→ 2（整体取舍）
    bones, _, _ = load_geo(path)
    bone_inflate = load_bone_inflate(path)
    markers = [b.name for b in bones if b.cubes and is_replaced_by_functional_renderer(b.name)]
    for b in bones:
        if b.cubes and is_replaced_by_functional_renderer(b.name):
            b.cubes = []
    total_faces = sum(face_count(c) for b in bones for c in (b.cubes or []))
    collapsed = collapse_bones(bones, bone_inflate)
    culled, nulled = cull_occluded_faces(bones, bone_inflate)
    threshold = adaptive_threshold(bones, total_faces, THRESHOLD, False)
    kept_names = {b.name for b in bones if b.cubes and bone_metric(b) >= threshold}
    # 阶段 2 必须"整体取舍"：对照"折叠 + 剔除之后"的每骨骼方块数，只能是 0 或原值
    before2 = {b.name: len(b.cubes or []) for b in bones if b.cubes}
    for b in bones:
        if b.cubes and b.name not in kept_names:
            b.cubes = []
    partial = [(b.name, len(b.cubes or []), before2[b.name])
               for b in bones if 0 < len(b.cubes or []) < before2.get(b.name, 0)]
    assert not partial, f"{key} 阶段 2 出现被部分保留的骨骼：{partial}"
    print(f"[lod ] stage1 markers emptied: {markers}")
    print(f"[lod ] stage4 collapsed {len(collapsed)} bones "
          f"(fill >= {FILL_THRESHOLD:g}, grid ladder {GRID_LADDER}):")
    for name, n, fill, bbox_vol, vol, nboxes, level in collapsed:
        print(f"        {name:26s} cubes {n:4d} -> {nboxes:2d} box(es)   fill={fill:.3f} "
              f"bbox={bbox_vol:9.2f} union={vol:9.2f} grid={level}")
    print(f"[lod ] stage2 threshold={threshold:.3f} "
          f"(min(floor {THRESHOLD:g}, min({RELATIVE_FRACTION}×p"
          f"{int(RELATIVE_PERCENTILE*100)}, budget {KEEP_FACE_FRACTION}))) "
          f"-> kept {len(kept_names)}/{len(before2)} bones, no partially-kept bones")
    print(f"[stage3] culled whole cubes={culled} nulled UV faces={nulled} "
          f"(stage 3 may drop individual fully-enclosed cubes)")
    lod_cubes, lod_faces, lod_bones = counts(bones)
    print(f"[lod ] cubes={lod_cubes} faces={lod_faces} non-empty bones={lod_bones}")
    assert (lod_cubes, lod_faces) == weapon["expect_lod"], \
        f"{key} 减面结果错误：{lod_cubes}/{lod_faces}（期望 {weapon['expect_lod']}）"
    for name in ("lefthand_pos", "righthand_pos"):
        b = next((x for x in bones if x.name == name), None)
        if b is not None:
            assert not b.cubes, f"{key} {name} 在 LOD 中仍有方块"

    # ---- 轨道 / 弹匣专项报告
    collapsed_names = {c[0] for c in collapsed}
    print("[named] rail/magazine bones (original -> LOD):")
    for b in bones0:
        low = (b.name or "").lower()
        if "rail" not in low and "mag" not in low:
            continue
        orig_c = len(b.cubes or [])
        orig_f = sum(face_count(c) for c in (b.cubes or []))
        after = next((x for x in bones if x.name == b.name), None)
        after_c = len(after.cubes or []) if after is not None else 0
        after_f = sum(face_count(c) for c in (after.cubes or [])) if after is not None else 0
        tag = ("COLLAPSED" if b.name in collapsed_names
               else ("dropped" if after_c == 0 else "kept"))
        print(f"     {b.name:26s} {orig_c:4d}c/{orig_f:4d}f -> {after_c:4d}c/{after_f:4d}f  {tag}")


    # ---- 两个对照：
    #      core   = 同一批骨骼、不折叠、不剔除（阶段 4 的"无折叠"基准）
    #      nocull = 同一批骨骼、折叠、不剔除（阶段 3 的"无剔除"基准）
    def control(do_collapse, do_cull):
        bs, _, _ = load_geo(path)
        for x in bs:
            if x.cubes and is_replaced_by_functional_renderer(x.name):
                x.cubes = []
        if do_collapse:
            collapse_bones(bs, bone_inflate)
        if do_cull:
            cull_occluded_faces(bs, bone_inflate)
        for x in bs:
            if x.cubes and x.name not in kept_names:
                x.cubes = []
        return bs

    core_tris, _ = build_triangles(control(False, False))
    rgb_core, _, _, _ = render(core_tris, camera)
    fg_core = set(i for i in range(tot) if tuple(rgb_core[i*3:i*3+3]) != BG)
    nocull_tris, _ = build_triangles(control(True, False))
    rgb_nc, wnc, hnc, _ = render(nocull_tris, camera)
    fg_nc = set(i for i in range(tot) if tuple(rgb_nc[i*3:i*3+3]) != BG)

    lod_tris, lod_verts = build_triangles(bones)
    assert len(lod_tris) // 2 == lod_faces, \
        f"{key} LOD 渲染面数 {len(lod_tris)//2} != 统计面数 {lod_faces}"
    print(f"[lod ] rendered quads={len(lod_tris)//2} (== counted faces)")
    rgb_lod, w2, h2, _ = render(lod_tris, camera)
    p_lod = os.path.join(OUT_DIR, f"{key}_lod.png")
    R.write_png(p_lod, rgb_lod, w2, h2)
    frac_lod, n_lod, tot2 = non_bg_fraction(rgb_lod, w2, h2)
    print(f"[lod ] non-background pixels: {n_lod}/{tot2} = {frac_lod:.4f}")

    # ---- 无变形证明：未折叠骨骼的顶点必须逐位仍在完整模型里；折叠盒的角点必须落在
    #      "该骨骼原局部包围盒经同一骨骼矩阵变换"后的世界包围盒内。
    fset = set(full_verts)
    missing = [v for v in lod_verts if v not in fset]
    sb_lod = camera.on_screen_bbox(lod_verts)
    full_lo, full_hi = bbox(full_verts)
    lod_lo, lod_hi = bbox(lod_verts)
    mats0 = bone_matrices(bones0)
    allowed_lo, allowed_hi = list(full_lo), list(full_hi)
    for name in collapsed_names:
        bone = next((x for x in bones0 if x.name == name), None)
        if bone is None or bone.name not in mats0:
            continue
        _f, _bv, _vol, blo, bhi = bone_fill(bone, float(bone_inflate.get(bone.name, 0.0) or 0.0))
        m = mats0[bone.name]
        for xx in (blo[0], bhi[0]):
            for yy in (blo[1], bhi[1]):
                for zz in (blo[2], bhi[2]):
                    wpt = mirror_x(R.mat_apply(m, (xx, yy, zz)))
                    for k in range(3):
                        allowed_lo[k] = min(allowed_lo[k], wpt[k])
                        allowed_hi[k] = max(allowed_hi[k], wpt[k])
    emitted_boxes = sum(c[5] for c in collapsed)
    print(f"[deform] LOD verts={len(lod_verts)} full verts={len(full_verts)} | "
          f"verts not present in full: {len(missing)} "
          f"(<= 24 per emitted box = {24*emitted_boxes})")
    print(f"[deform] model bbox full    {[round(v,3) for v in full_lo]}..{[round(v,3) for v in full_hi]}")
    print(f"[deform] model bbox  lod    {[round(v,3) for v in lod_lo]}..{[round(v,3) for v in lod_hi]}")
    print(f"[deform] model bbox allowed {[round(v,3) for v in allowed_lo]}..{[round(v,3) for v in allowed_hi]}")
    assert len(missing) <= 24 * emitted_boxes, \
        f"{key} 出现了折叠盒之外的位移顶点：{len(missing)} > {24*emitted_boxes}"
    for k in range(3):
        assert lod_lo[k] >= allowed_lo[k] - 1e-4 and lod_hi[k] <= allowed_hi[k] + 1e-4, \
            f"{key} LOD 包围盒超出允许范围 —— 发生了放大/位移"
    print("[deform] LOD bbox inside full bbox ∪ collapsed bones' transformed local bounds")
    print(f"[deform] screen bbox full x {sb[0]:.1f}..{sb[2]:.1f} y {sb[1]:.1f}..{sb[3]:.1f}")
    print(f"[deform] screen bbox  lod x {sb_lod[0]:.1f}..{sb_lod[2]:.1f} y {sb_lod[1]:.1f}..{sb_lod[3]:.1f}")

    # ---- 像素级：阶段 4 只应"多画"（盒子装得下原几何），阶段 3 只应"少画"
    added = len(fg_nc - fg_core)
    lost_to_collapse = len(fg_core - fg_nc)
    print(f"[stage4] pixels added by collapsing (nocull - core): {added} "
          f"(core fg={len(fg_core)}, nocull fg={len(fg_nc)})")
    print(f"[stage4] pixels lost by collapsing (core - nocull): {lost_to_collapse} "
          f"(只可能是描边的 2x2 降采样噪声；几何上盒子是原几何的超集)")
    assert lost_to_collapse <= len(fg_core) // 1000 + 8, \
        f"{key} 折叠后丢了 {lost_to_collapse} 个可见像素"

    fg_f = [i for i in range(tot) if tuple(rgb_full[i*3:i*3+3]) != BG]
    fg_l = [i for i in range(tot) if tuple(rgb_lod[i*3:i*3+3]) != BG]
    sf, sl = set(fg_f), set(fg_l)
    only_full = len(sf - sl)
    only_lod = len(sl - sf)
    print(f"[pixels] vs FULL  full-only={only_full} lod-only={only_lod} shared={len(sf & sl)}")
    assert only_lod <= added, \
        f"{key} LOD 超出完整模型的像素({only_lod})多于折叠新增({added})"
    print("[pixels] LOD never exceeds the full model beyond the collapsed-box growth")

    # 面级剔除是否误删可见面：对照"同骨骼 + 折叠但不剔除"
    fg_nc_set = set(i for i in range(tot) if tuple(rgb_nc[i*3:i*3+3]) != BG)
    lost = len(fg_nc_set - sl)
    print(f"[stage3] pixels present without face-culling but gone with it: {lost} "
          f"(no-cull fg={len(fg_nc_set)}, lod fg={len(sl)})")
    assert sl <= fg_nc_set, f"{key} 面级剔除后出现了对照图没有的像素"
    assert lost == 0, f"{key} 面级剔除删掉了 {lost} 个可见像素"
    print("[stage3] culled faces only ever removed pixels; nothing new appeared")

    # ---- 连通域
    ncf, cf = components(rgb_full, w, h)
    ncl, cl = components(rgb_lod, w2, h2)
    print(f"[components] full={ncf}  lod={ncl}")
    print(f"   full: {[(c['size'], c['bbox']) for c in cf]}")
    print(f"   lod : {[(c['size'], c['bbox']) for c in cl]}")
    detached = []
    if ncl > 1:
        bones_by_idx = [b.name for b in bones]
        rgb_t, wt, ht, owner = render(lod_tris, camera, tagged=True)
        nct, ct = components(rgb_t, wt, ht, owner=owner, bones=bones_by_idx)
        print(f"[components] lod (tagged render, {nct} comps):")
        for c in ct:
            tag = "  <== DETACHED" if c is not cl[0] else ""
            print(f"     size={c['size']:6d} bbox={c['bbox']} owners={c['owners']}{tag}")
        detached = [c for i, c in enumerate(ct) if i > 0]

    # ---- 补充图：按真实几何取景
    all_tris, all_verts = build_triangles(bones0)
    cam2 = Camera(all_verts, W, H, YAW, PITCH, MARGIN)
    rgb_a, wa, ha, _ = render(all_tris, cam2)
    rgb_b, wb, hb, _ = render(lod_tris, cam2)
    fa, _, _ = non_bg_fraction(rgb_a, wa, ha)
    fb, _, _ = non_bg_fraction(rgb_b, wb, hb)
    p_close = os.path.join(OUT_DIR, f"{key}_lod_compare_closeup.png")
    compose_side_by_side([
        (Image.frombytes("RGB", (wa, ha), rgb_a),
         f"ALL GEOMETRY ({c0} cubes / {f0} faces)", f"{b0} non-empty bones | {fa*100:.1f}% covered"),
        (Image.frombytes("RGB", (wb, hb), rgb_b),
         f"LOD ({lod_cubes} cubes / {lod_faces} faces)", f"{lod_bones} non-empty bones | {fb*100:.1f}% covered"),
    ], p_close,
        f"{key} supplementary view | camera framed on marker-free geometry | "
        f"left = all real geometry (no stage 2/3/4), right = LOD "
        f"(adaptive threshold {threshold:.2f}, fill >= {FILL_THRESHOLD:g})")
    print(f"wrote {p_close}")

    # ---- 必需图
    p_cmp = os.path.join(OUT_DIR, f"{key}_lod_compare.png")
    cw, ch = compose_side_by_side([
        (Image.open(p_full), f"FULL ({full_cubes} cubes / {full_faces} faces)",
         f"{full_bones} non-empty bones | {frac_full*100:.1f}% covered"),
        (Image.open(p_lod), f"LOD ({lod_cubes} cubes / {lod_faces} faces)",
         f"{lod_bones} non-empty bones | {frac_lod*100:.1f}% covered"),
    ], p_cmp,
        f"{key} | rest pose | same camera for both | stage 4 box collapse "
        f"(fill >= {FILL_THRESHOLD:g}) + adaptive stage 2 (threshold {threshold:.2f}) "
        f"+ face culling | no texture")
    print(f"wrote {p_cmp} ({cw}x{ch})")

    # ---- 锚点验算
    anc = anchor_report(bones)
    if anc is None:
        print("[anchor] no anchor node found")
    else:
        print(f"[anchor] source={anc['source']} chain={anc['chain']} "
              f"rotations_on_chain={anc['rotations_on_chain']}")
        print(f"[anchor] pivot(Bedrock)={anc['pivot']}  "
              f"handAnchor={ [round(v,4) for v in anc['anchor']] } model units = "
              f"{[round(v,4) for v in anc['anchor_blocks']]} blocks")
        print(f"[anchor] node world pos (KINETIC)={[round(v,4) for v in anc['node_world_kinetic']]}  "
              f"own pivot (KINETIC)={[round(v,4) for v in anc['own_pivot_kinetic']]}  "
              f"parent-chain offset={[round(v,6) for v in anc['parent_offset']]}")
        print(f"[anchor] after translate(anchor*s/16); scale(s) with s={anc['scale']}: "
              f"residual={[f'{v:.3e}' for v in anc['residual']]}  "
              f"|residual|={anc['residual_norm']:.3e} blocks = "
              f"{anc['residual_model_units']:.3e} model units")

    return dict(key=key, full=(full_cubes, full_faces, full_bones), real=(c0, f0, b0),
                lod=(lod_cubes, lod_faces, lod_bones), frac_full=frac_full, frac_lod=frac_lod,
                ncomp_full=ncf, ncomp_lod=ncl, detached=detached,
                only_full=only_full, only_lod=only_lod, missing=len(missing),
                anchor=anc, collapsed=[c[0] for c in collapsed], threshold=threshold,
                added=added, lost=lost, sb=sb, sb_lod=sb_lod)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    results = [process(w) for w in WEAPONS]
    print("=" * 78)
    print("SUMMARY")
    for r in results:
        kept = 100.0 * r["lod"][1] / r["full"][1]
        print(f"  {r['key']:12s} full {r['full'][0]}/{r['full'][1]}  "
              f"lod {r['lod'][0]}/{r['lod'][1]}  kept {kept:5.1f}%  "
              f"coverage {r['frac_full']:.4f} -> {r['frac_lod']:.4f}  "
              f"components {r['ncomp_full']} -> {r['ncomp_lod']}  "
              f"collapsed {len(r['collapsed'])}")
    print("OK")


if __name__ == "__main__":
    main()
