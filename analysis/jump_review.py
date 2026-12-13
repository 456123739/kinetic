#!/usr/bin/env python3
"""Multi-angle contact sheet for a jump clip.

Why this exists: `anim_render.py` reframes each frame from its own bounding box, which
normalizes away the vertical travel of a jump. This driver renders every angle through a
single shared framing window (union over all angles and frames), so height changes and
limb overlap are directly comparable across the sheet.

Usage:
    python3 analysis/jump_review.py \
        --model src/main/resources/assets/kinetic/builtin/misc/2_steve/models/main.json \
        --anim  src/main/resources/assets/kinetic/builtin/misc/2_steve/animations/main.animation.json \
        --texture src/main/resources/assets/kinetic/builtin/misc/2_steve/textures/tartaric_acid.png \
        --clip walking_jump --out build/verification/animation/walking_jump-angles.png
"""
from __future__ import annotations

import argparse
import importlib.util
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]

# 文档约定的相机 yaw：180 正面，90 模型左侧，270 模型右侧，0 背面，145 左前。
ANGLES = [
    ("front", 180.0),
    ("left", 90.0),
    ("right", 270.0),
    ("back", 0.0),
    ("3/4 left", 145.0),
]

BG = (24, 26, 30)
LABEL_BG = (16, 18, 21)
FG = (210, 216, 224)
DIM = (130, 138, 148)


def load_module():
    spec = importlib.util.spec_from_file_location("anim_render", ROOT / "analysis/anim_render.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def font(size: int):
    try:
        return ImageFont.load_default(size=size)
    except TypeError:  # older Pillow
        return ImageFont.load_default()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--anim", required=True)
    ap.add_argument("--texture")
    ap.add_argument("--clip", default="walking_jump")
    ap.add_argument("--out", required=True)
    ap.add_argument("--frames", type=int, default=8)
    ap.add_argument("--size", type=int, default=240)
    ap.add_argument("--pitch", type=float, default=5.0)
    ap.add_argument("--zoom", type=float, default=1.14)
    args = ap.parse_args()

    ar = load_module()
    bones, _, _ = ar.load_model(args.model)
    anims = ar.load_animations(args.anim)
    anim = anims.get(args.clip)
    if anim is None:
        print(f"!! missing animation {args.clip}", file=sys.stderr)
        return 2

    length = float(anim.get("animation_length") or 1.0)
    times = [length * i / max(1, args.frames - 1) for i in range(args.frames)]
    poses = {t: ar.sample_animation(anim, t) for t in times}

    # One framing window for the whole sheet: same scale, same ground, all angles.
    bounds = ar.union_bounds([ar.pose_bounds(bones, p) for p in poses.values()])
    texture = ar.Texture(args.texture) if args.texture else None

    tiles = []
    for label, yaw in ANGLES:
        row = []
        for t in times:
            rgb, w, h = ar.render_pose(bones, poses[t], size=args.size, yaw=yaw,
                                       pitch=args.pitch, zoom=args.zoom,
                                       texture=texture, bounds=bounds)
            row.append(Image.frombytes("RGB", (w, h), rgb))
        tiles.append((label, row))

    pad = 12
    header = 46
    label_w = 92
    footer = 26
    cols = len(times)
    W = label_w + cols * args.size + pad * 2
    H = header + len(tiles) * args.size + pad * (len(tiles) + 1) + footer
    sheet = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(sheet)
    f_title = font(18)
    f_body = font(14)
    f_small = font(12)

    draw.text((pad, 10), f"{args.clip}  ·  {length:.2f}s  ·  {cols} frames  ·  fixed framing",
              fill=FG, font=f_title)
    draw.text((pad, 30), "offline software rasterizer (no GPU); time step = length/(frames-1)",
              fill=DIM, font=f_small)

    for r, (label, row) in enumerate(tiles):
        y0 = header + pad + r * (args.size + pad)
        draw.rectangle([0, y0, label_w - 6, y0 + args.size], fill=LABEL_BG)
        draw.text((10, y0 + args.size // 2 - 10), label, fill=FG, font=f_body)
        if r == 0:
            for c, t in enumerate(times):
                x = label_w + c * args.size
                draw.text((x + 6, y0 - 16), f"{t:.2f}s", fill=DIM, font=f_small)
        for c, tile in enumerate(row):
            x = label_w + c * args.size
            sheet.paste(tile, (x, y0))

    draw.text((pad, H - footer + 4),
              "angles: front 180 / left 90 / right 270 / back 0 / 3-4 left 145 (model faces -Z)",
              fill=DIM, font=f_small)

    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(out)
    print(f"wrote {out} ({sheet.width}x{sheet.height})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
