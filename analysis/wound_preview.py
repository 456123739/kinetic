
from pathlib import Path as _Path

REPO_ROOT = _Path(__file__).resolve().parents[1]
#!/usr/bin/env python3
"""受伤外观的离线出图：把 Java 侧生成的两层遮罩合成到皮肤上，再用 anim_render 的软件光栅器渲染。

遮罩来自 `WoundMaskPainter`（由 Dump 导出成 `mask-base-t*.raw` / `mask-overlay-t*.raw`，
每像素 4 字节：灰度, 灰度, 灰度, alpha），所以这里出的图和游戏里画出来的<b>是同一份遮罩</b>。

**合成必须复现游戏里的两遍深度裁决**，否则出图会比实机多画一层血：
  1. 身体那一遍先画，只有皮肤不透明（cutout 阈值 0.1）的像素才会写深度；
  2. 第二层那一遍用深度相等测试 —— 只有第二层皮肤本身不透明的地方才画得出来；
  3. 基础层那一遍画在被第二层挡住的地方之外 —— 同一个身体位置，第二层不透明就看不到基础层。
于是"外层皮肤存在就贴在外层、不存在才贴在内层"完全由深度缓冲决定，不存在浮在半空的那一层。

用法：
    javac -d /tmp/wounddump/classes \\
        src/main/java/com/kinetic/client/wound/WoundMaskPainter.java \\
        src/main/java/com/kinetic/client/wound/WoundTier.java /tmp/wounddump/Dump.java
    java -cp /tmp/wounddump/classes Dump /tmp/wounddump/masks 5 50
    python3 analysis/wound_preview.py --masks /tmp/wounddump/masks --skin /tmp/user_skin.png \\
        --out analysis/out/wounds
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import anim_render as ar  # noqa: E402

SIZE = 64
DEFAULT_TINT = (0x9F, 0x00, 0x00)
BUILTIN = str(REPO_ROOT / "src/main/resources/assets/kinetic/builtin/misc")

# 裁剪渲染的丢弃阈值：alpha/255 < 0.1 的像素被丢掉，等价于 alpha < 26。
CUTOUT_ALPHA = 26

# 视图：(偏航角, 说明)。模型面朝 -Z，180 = 正面。
VIEWS = [(180.0, "front"), (145.0, "three-quarter")]

# 与 WoundMaskPainter.PARTS 一致的部位表：(x, y, w, h, overlay_dx, overlay_dy, has_overlay)
PARTS = [
    (8, 8, 8, 8, 32, 0, True),
    (24, 8, 8, 8, 32, 0, True),
    (16, 8, 8, 8, 32, 0, True),
    (0, 8, 8, 8, 32, 0, True),
    (8, 0, 8, 8, 32, 0, True),
    (20, 20, 8, 12, 0, 16, True),
    (32, 20, 8, 12, 0, 16, True),
    (16, 20, 4, 12, 0, 16, True),
    (28, 20, 4, 12, 0, 16, True),
    (40, 20, 4, 12, 0, 16, True),
    (44, 20, 4, 12, 0, 16, True),
    (48, 20, 4, 12, 0, 16, True),
    (52, 20, 2, 12, 0, 16, True),
    (32, 52, 4, 12, 16, 0, True),
    (36, 52, 4, 12, 16, 0, True),
    (40, 52, 4, 12, 16, 0, True),
    (44, 52, 2, 12, 16, 0, True),
    (4, 20, 4, 12, 0, 16, True),
    (12, 20, 4, 12, 0, 16, True),
    (0, 20, 4, 12, 0, 16, True),
    (8, 20, 4, 12, 0, 16, True),
    (20, 52, 4, 12, -16, 0, True),
    (28, 52, 4, 12, -16, 0, True),
    (16, 52, 4, 12, -16, 0, True),
    (24, 52, 4, 12, -16, 0, True),
]


def build_overlay_map():
    """基础层贴图坐标 -> 同一身体位置在第二层上的坐标；没有第二层的部位映射到 None。"""
    mapping = [None] * (SIZE * SIZE)
    for (x, y, w, h, dx, dy, has_overlay) in PARTS:
        for py in range(y, y + h):
            for px in range(x, x + w):
                mapping[py * SIZE + px] = ((px + dx, py + dy) if has_overlay else None)
    return mapping


OVERLAY_MAP = build_overlay_map()


def load_mask(path):
    """读 Java 侧导出的遮罩：每像素 4 字节（灰度, 灰度, 灰度, alpha）。"""
    raw = open(path, "rb").read()
    assert len(raw) == SIZE * SIZE * 4, f"{path}: 期望 {SIZE * SIZE * 4} 字节，实际 {len(raw)}"
    return raw


def skin_is_opaque(skin_pixels, x, y):
    if x < 0 or y < 0 or x >= SIZE or y >= SIZE:
        return False
    return skin_pixels[(y * SIZE + x) * 4 + 3] >= CUTOUT_ALPHA


def visible_wound_pixels(skin_pixels, base, overlay):
    """按两遍深度裁决算出真正会显示出来的伤口像素下标集合。"""
    visible = set()
    # 第二层那一遍：只有第二层皮肤不透明的地方深度相等，画得出来。
    for i in range(SIZE * SIZE):
        if overlay[i * 4 + 3] == 0:
            continue
        if skin_is_opaque(skin_pixels, i % SIZE, i // SIZE):
            visible.add(i)
    # 基础层那一遍：同一个身体位置的第二层不透明时会被它挡住。
    for i in range(SIZE * SIZE):
        if base[i * 4 + 3] == 0:
            continue
        counterpart = OVERLAY_MAP[i]
        if counterpart is not None and skin_is_opaque(skin_pixels, counterpart[0], counterpart[1]):
            continue
        visible.add(i)
    return visible


def composite(skin, base, overlay, tint):
    """按 alpha 把血色混进皮肤：out = skin·(1-A) + 血色·灰度/255·A。

    与游戏里的 GPU 混合逐项一致（遮罩 RGB 乘顶点色得到血色深浅，alpha 决定覆盖多少皮肤）。
    """
    px = bytearray(skin.pixels)
    assert skin.w == SIZE and skin.h == SIZE and skin.channels == 4, "皮肤必须是 64x64 RGBA"
    visible = visible_wound_pixels(skin.pixels, base, overlay)
    for i in visible:
        mask = overlay if overlay[i * 4 + 3] != 0 else base
        alpha = mask[i * 4 + 3]
        grey = mask[i * 4]
        ratio = alpha / 255.0
        for channel in range(3):
            wound = tint[channel] * grey / 255.0
            base_colour = px[i * 4 + channel]
            px[i * 4 + channel] = max(0, min(255, round(base_colour * (1.0 - ratio) + wound * ratio)))
    tex = ar.Texture.__new__(ar.Texture)
    tex.w, tex.h, tex.channels = SIZE, SIZE, 4
    tex.pixels = bytes(px)
    tex.painted = len(visible)
    return tex


def texture_view(pixels, side, bg=(24, 26, 30)):
    """把 64×64 皮肤放大成 side×side 的最近邻视图（透明处画背景色）。"""
    out = bytearray(side * side * 3)
    for y in range(side):
        sy = y * SIZE // side
        for x in range(side):
            sx = x * SIZE // side
            i = (sy * SIZE + sx) * 4
            o = (y * side + x) * 3
            out[o:o + 3] = bytes(bg) if pixels[i + 3] < 128 else pixels[i:i + 3]
    return bytes(out), side, side


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--masks", required=True, help="mask-base-t*.raw / mask-overlay-t*.raw 所在目录")
    ap.add_argument("--skin", required=True)
    ap.add_argument("--out", required=True, help="输出目录")
    ap.add_argument("--models", default=None,
                    help="逗号分隔的 model.json；默认渲染内置宽/细手臂模型")
    ap.add_argument("--tiers", type=int, default=5)
    ap.add_argument("--size", type=int, default=320)
    ap.add_argument("--zoom", type=float, default=1.35)
    ap.add_argument("--pitch", type=float, default=10.0)
    ap.add_argument("--tint", default="9F0000")
    args = ap.parse_args()

    tint = tuple(int(args.tint[i:i + 2], 16) for i in (0, 2, 4)) if args.tint else DEFAULT_TINT
    models = (args.models.split(",") if args.models else
              [f"{BUILTIN}/2_steve/models/main.json", f"{BUILTIN}/1_alex/models/main.json"])
    os.makedirs(args.out, exist_ok=True)
    skin = ar.Texture(args.skin)

    for model_path in models:
        name = os.path.basename(os.path.dirname(os.path.dirname(model_path)))
        bones, _, _ = ar.load_model(model_path)
        rows = []
        for tier in range(args.tiers + 1):
            base = load_mask(os.path.join(args.masks, f"mask-base-t{tier}.raw"))
            overlay = load_mask(os.path.join(args.masks, f"mask-overlay-t{tier}.raw"))
            tex = composite(skin, base, overlay, tint)
            row = [texture_view(tex.pixels, args.size)]
            for yaw, _label in VIEWS:
                row.append(ar.render_pose(bones, {}, size=args.size, yaw=yaw, pitch=args.pitch,
                                          zoom=args.zoom, show_ground=False, texture=tex))
            rows.append(row)
            print(f"{name} tier {tier}: 可见伤口像素 {tex.painted}")
        rgb, w, h = ar.compose(rows, args.size, args.size)
        out = os.path.join(args.out, f"wounds-{name}.png")
        ar.write_png(out, rgb, w, h)
        print(f"写出 {out} ({w}x{h})  行=档位 0..{args.tiers}，列=皮肤+遮罩 / " +
              " / ".join(label for _y, label in VIEWS))


if __name__ == "__main__":
    main()
