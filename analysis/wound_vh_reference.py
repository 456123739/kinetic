
from pathlib import Path as _Path

REPO_ROOT = _Path(__file__).resolve().parents[1]
#!/usr/bin/env python3
"""Visual Health 的离线参考实现，只用于和 KINETIC 的效果做对比，不参与构建、不随制品分发。

这里按 VH 自己的算法（`WoundTextureGenerator` / `WoundTextureUtils`）在 Python 里重跑一遍：
8×8 格洗牌 → 格心 + nextInt(17)-8 抖动 → 取一张 generic 素材 → 以 0.30~0.50 的不透明度
盖到一张透明画布上（source-over）→ 最后按 alpha 混进皮肤。素材直接读 VH 源码树里的 PNG。

用法：
    python3 analysis/wound_vh_reference.py --vh /tmp/vh/src \
        --skin /tmp/user_skin.png --out analysis/out/wounds/vh-reference
"""
import argparse
import os
import struct
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import anim_render as ar  # noqa: E402

SIZE = 64
DENSITY = 50
MAX_TIERS = 5
GENERIC_MIN_OPACITY = 0.30
GENERIC_MAX_OPACITY = 0.50
RED_TINT = 0x9F  # VH 的 RED 是 0xFF00009F（ABGR），换算成 RGB 就是 #9F0000


class JavaRandom:
    """java.util.Random 的精确复刻：种子混淆 + 48 位 LCG。"""

    MULT = 0x5DEECE66D
    ADD = 0xB
    MASK = (1 << 48) - 1

    def __init__(self, seed):
        self.seed = (seed ^ self.MULT) & self.MASK

    def _next(self, bits):
        self.seed = (self.seed * self.MULT + self.ADD) & self.MASK
        return self.seed >> (48 - bits)

    def next_int(self, bound=None):
        if bound is None:
            return self._next(32)
        r = self._next(31)
        m = bound - 1
        if (bound & m) == 0:
            return (bound * r) >> 31
        while True:
            u = r
            r = u % bound
            if _signed32(u - r + m) >= 0:
                return r
            r = self._next(31)

    def next_float(self):
        return self._next(24) / float(1 << 24)


def _signed32(value):
    value &= 0xFFFFFFFF
    return value - 0x100000000 if value >= 0x80000000 else value


def java_hash(text):
    h = 0
    for ch in text:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return _signed32(h)


def load_png(path):
    data = open(path, "rb").read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a png"
    pos, idat = 8, bytearray()
    w = h = 0
    channels = 4
    while pos < len(data):
        length = struct.unpack(">I", data[pos:pos + 4])[0]
        tag = data[pos + 4:pos + 8]
        body = data[pos + 8:pos + 8 + length]
        if tag == b"IHDR":
            w, h, depth, color = struct.unpack(">IIBB", body[:10])
            assert depth == 8, "only 8-bit png"
            channels = {0: 1, 2: 3, 4: 2, 6: 4}[color]
        elif tag == b"IDAT":
            idat.extend(body)
        elif tag == b"IEND":
            break
        pos += 12 + length
    raw = zlib.decompress(bytes(idat))
    stride = w * channels
    out = bytearray(stride * h)
    prev = bytearray(stride)
    src = 0
    for y in range(h):
        ftype = raw[src]
        src += 1
        line = bytearray(raw[src:src + stride])
        src += stride
        for i in range(stride):
            a = line[i - channels] if i >= channels else 0
            b = prev[i]
            c = prev[i - channels] if i >= channels else 0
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
    return w, h, channels, bytes(out)


def shuffle_grid(random):
    total = (SIZE // 8) * (SIZE // 8)
    cells = list(range(total))
    for i in range(total - 1, 0, -1):
        j = random.next_int(i + 1)
        cells[i], cells[j] = cells[j], cells[i]
    return cells


def fuzzy_position(asset_w, asset_h, cells, index, random):
    grid_cols = SIZE // 8
    cell = cells[index % len(cells)]
    row, col = cell // grid_cols, cell % grid_cols
    center_x = col * 8 + 4
    center_y = row * 8 + 4
    x = center_x + random.next_int(17) - 8 - asset_w // 2
    y = center_y + random.next_int(17) - 8 - asset_h // 2
    x = max(0, min(SIZE - asset_w, x))
    y = max(0, min(SIZE - asset_h, y))
    return x, y


def stamp(canvas, asset, asset_w, asset_h, x, y, opacity):
    for ay in range(asset_h):
        for ax in range(asset_w):
            px, py = x + ax, y + ay
            if px >= SIZE or py >= SIZE:
                continue
            sa = asset[(ay * asset_w + ax) * 4 + 3]
            if sa == 0:
                continue
            grey = asset[(ay * asset_w + ax) * 4]
            tinted = (grey * RED_TINT) // 255
            eff = min(255, int(sa * opacity))
            if eff == 0:
                continue
            i = (py * SIZE + px) * 4
            base_a = canvas[i + 3]
            if base_a == 0:
                canvas[i] = tinted
                canvas[i + 1] = tinted
                canvas[i + 2] = tinted
                canvas[i + 3] = eff
            else:
                ratio = eff / 255.0
                for ch in range(3):
                    canvas[i + ch] = int(canvas[i + ch] * (1.0 - ratio) + tinted * ratio)
                canvas[i + 3] = min(255, base_a + eff)


def vh_overlay(skin_alpha, damage_tier, seed, assets):
    """返回 VH 会生成的那张叠加画布（透明底，只有伤口）。"""
    canvas = bytearray(SIZE * SIZE * 4)
    # cellGrid：8×8 格中只要有一个 alpha==255 的像素，该格就可用。
    grid_cols = SIZE // 8
    cell_grid = []
    for row in range(SIZE // 8):
        for col in range(SIZE // 8):
            opaque = False
            for dy in range(8):
                for dx in range(8):
                    if skin_alpha[((row * 8 + dy) * SIZE + col * 8 + dx)]:
                        opaque = True
            cell_grid.append(opaque)

    base_wounds = (DENSITY * 115) // 100
    wounds_per_tier = int(base_wounds * 1.0 * 5.0 / MAX_TIERS)
    damage_types = ["GENERIC"] * damage_tier

    for tier in range(len(damage_types)):
        tier_seed = seed
        for t in range(tier + 1):
            tier_seed = _signed32(tier_seed * 31 + java_hash(damage_types[t]))
        random = JavaRandom(tier_seed)
        cells = shuffle_grid(random)
        for i in range(wounds_per_tier):
            name, asset, aw, ah = assets[random.next_int(len(assets))]
            x, y = fuzzy_position(aw, ah, cells, i, random)
            visible = False
            for cy in range(y // 8, (y + ah - 1) // 8 + 1):
                for cx in range(x // 8, (x + aw - 1) // 8 + 1):
                    if cell_grid[cy * grid_cols + cx]:
                        visible = True
            if not visible:
                continue
            opacity = GENERIC_MIN_OPACITY + random.next_float() * (GENERIC_MAX_OPACITY - GENERIC_MIN_OPACITY)
            stamp(canvas, asset, aw, ah, x, y, opacity)
    return canvas


# 与 WoundMaskPainter.PARTS 一致的部位表：(x, y, w, h, overlay_dx, overlay_dy, has_overlay)
_PARTS = [
    (8, 8, 8, 8, 32, 0, True), (24, 8, 8, 8, 32, 0, True), (16, 8, 8, 8, 32, 0, True),
    (0, 8, 8, 8, 32, 0, True), (8, 0, 8, 8, 32, 0, True),
    (20, 20, 8, 12, 0, 16, True), (32, 20, 8, 12, 0, 16, True),
    (16, 20, 4, 12, 0, 16, True), (28, 20, 4, 12, 0, 16, True),
    (40, 20, 4, 12, 0, 16, True), (44, 20, 4, 12, 0, 16, True),
    (48, 20, 4, 12, 0, 16, True), (52, 20, 2, 12, 0, 16, True),
    (32, 52, 4, 12, 16, 0, True), (36, 52, 4, 12, 16, 0, True),
    (40, 52, 4, 12, 16, 0, True), (44, 52, 2, 12, 16, 0, True),
    (4, 20, 4, 12, 0, 16, True), (12, 20, 4, 12, 0, 16, True),
    (0, 20, 4, 12, 0, 16, True), (8, 20, 4, 12, 0, 16, True),
    (20, 52, 4, 12, -16, 0, True), (28, 52, 4, 12, -16, 0, True),
    (16, 52, 4, 12, -16, 0, True), (24, 52, 4, 12, -16, 0, True),
]


def _build_overlay_map():
    mapping = [None] * (SIZE * SIZE)
    for (x, y, w, h, dx, dy, has_overlay) in _PARTS:
        for py in range(y, y + h):
            for px in range(x, x + w):
                mapping[py * SIZE + px] = ((px + dx, py + dy) if has_overlay else None)
    return mapping


_OVERLAY_MAP = _build_overlay_map()


def _opaque(pixels, x, y):
    if x < 0 or y < 0 or x >= SIZE or y >= SIZE:
        return False
    return pixels[(y * SIZE + x) * 4 + 3] >= 26


def visible_pixels(skin_pixels, overlay):
    """VH 合成结果里真正会显示出来的伤口像素：第二层优先，第二层不透明时挡住基础层。"""
    visible = set()
    for i in range(SIZE * SIZE):
        if overlay[i * 4 + 3] == 0:
            continue
        x, y = i % SIZE, i // SIZE
        if not _opaque(skin_pixels, x, y):
            continue
        counterpart = _OVERLAY_MAP[i]
        if counterpart is None:
            visible.add(i)          # 头部：没有第二层
        elif _opaque(skin_pixels, x, y) and _is_overlay_texel(x, y):
            visible.add(i)          # 落在第二层上，且第二层不透明
        elif not _opaque(skin_pixels, counterpart[0], counterpart[1]):
            visible.add(i)          # 基础层，且第二层透明
    return visible


def _is_overlay_texel(x, y):
    for (px, py, w, h, dx, dy, has_overlay) in _PARTS:
        if has_overlay and px + dx <= x < px + dx + w and py + dy <= y < py + dy + h:
            return True
    return False


def composite(skin_pixels, overlay):
    px = bytearray(skin_pixels)
    painted = 0
    for i in range(SIZE * SIZE):
        oa = overlay[i * 4 + 3]
        if oa == 0:
            continue
        ratio = oa / 255.0
        for ch in range(3):
            base = px[i * 4 + ch]
            px[i * 4 + ch] = max(0, min(255, int(base * (1.0 - ratio) + overlay[i * 4 + ch] * ratio)))
        px[i * 4 + 3] = min(255, px[i * 4 + 3] + oa)
        painted += 1
    return px, painted


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--vh", required=True, help="Visual Health 源码树根目录（只读素材）")
    ap.add_argument("--skin", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--tiers", type=int, default=5)
    ap.add_argument("--seed", type=lambda v: int(v), default=0x1234ABCD)
    ap.add_argument("--size", type=int, default=320)
    ap.add_argument("--zoom", type=float, default=1.35)
    ap.add_argument("--pitch", type=float, default=10.0)
    args = ap.parse_args()

    asset_dir = os.path.join(args.vh, "common/src/main/resources/assets/visualhealth/damage/generic")
    names = sorted(n for n in os.listdir(asset_dir) if n.endswith(".png"))
    assets = []
    for name in names:
        w, h, ch, pixels = load_png(os.path.join(asset_dir, name))
        assert ch == 4, name
        assets.append((name, pixels, w, h))
    print(f"载入 {len(assets)} 张 generic 素材: {', '.join(n for n, _p, _w, _h in assets)}")

    skin = ar.Texture(args.skin)
    skin_alpha = [skin.pixels[i * 4 + 3] == 255 for i in range(SIZE * SIZE)]

    builtin = str(REPO_ROOT / "src/main/resources/assets/kinetic/builtin/misc")
    models = [(f"{builtin}/2_steve/models/main.json", "2_steve"),
              (f"{builtin}/1_alex/models/main.json", "1_alex")]
    os.makedirs(args.out, exist_ok=True)

    for model_path, name in models:
        bones, _, _ = ar.load_model(model_path)
        rows = []
        for tier in range(args.tiers + 1):
            if tier == 0:
                px = bytearray(skin.pixels)
                painted = 0
            else:
                overlay = vh_overlay(skin_alpha, tier, args.seed, assets)
                px, _stamped = composite(skin.pixels, overlay)
                painted = len(visible_pixels(skin.pixels, overlay))
            tex = ar.Texture.__new__(ar.Texture)
            tex.w, tex.h, tex.channels = SIZE, SIZE, 4
            tex.pixels = bytes(px)
            row = [texture_view(tex.pixels, args.size)]
            for yaw in (180.0, 145.0):
                row.append(ar.render_pose(bones, {}, size=args.size, yaw=yaw, pitch=args.pitch,
                                          zoom=args.zoom, show_ground=False, texture=tex))
            rows.append(row)
            print(f"{name} tier {tier}: VH 可见伤口像素 {painted}")
        rgb, w, h = ar.compose(rows, args.size, args.size)
        out = os.path.join(args.out, f"vh-{name}.png")
        ar.write_png(out, rgb, w, h)
        print(f"写出 {out} ({w}x{h})")


def texture_view(pixels, side, bg=(24, 26, 30)):
    out = bytearray(side * side * 3)
    for y in range(side):
        sy = y * SIZE // side
        for x in range(side):
            sx = x * SIZE // side
            i = (sy * SIZE + sx) * 4
            o = (y * side + x) * 3
            out[o:o + 3] = bytes(bg) if pixels[i + 3] < 128 else pixels[i:i + 3]
    return bytes(out), side, side


if __name__ == "__main__":
    main()
