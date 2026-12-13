#!/usr/bin/env python3
"""Before/after contact sheet for the walking-jump rework.

The "before" table is the clip as originally authored (0.82 s, torso leaning backward,
both legs at similar angles, no forearms). It is kept here literally so the comparison
stays reproducible after the assets are regenerated.

Both rows share one framing window and one camera, so the silhouettes are directly
comparable: scale, ground plane and viewing angle are identical.
"""
from __future__ import annotations

import argparse
import importlib.util
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
BG = (24, 26, 30)
FG = (214, 220, 228)
DIM = (132, 140, 150)

LEGACY_TIMES = [0.0, 0.14, 0.30, 0.48, 0.64, 0.82]


def legacy_clip() -> dict:
    def keyed(values):
        return {str(t): v for t, v in zip(LEGACY_TIMES, values)}

    def rot(values):
        return keyed([[v, 0, 0] for v in values])

    body = [0, -4, -8, -5, -2, 0]
    return {
        "loop": True,
        "animation_length": 0.82,
        "bones": {
            "Root": {"position": keyed([[0, v, 0] for v in [0, 0.35, 0.85, 0.50, 0.18, 0]])},
            "UpBody": {"rotation": rot(body)},
            "UpperBody": {"rotation": rot(body)},
            "LeftArm": {"rotation": rot([26, 38, 52, 38, 22, 26])},
            "RightArm": {"rotation": rot([-24, -36, -50, -36, -20, -24])},
            "LeftLeg": {"rotation": rot([-24, -42, -58, -44, -22, -24])},
            "RightLeg": {"rotation": rot([20, 34, 48, 36, 18, 20])},
            "LeftLowerLeg": {"rotation": rot([12, 24, 42, 30, 14, 12])},
            "RightLowerLeg": {"rotation": rot([22, 36, 50, 34, 16, 22])},
            "LeftFoot": {"rotation": rot([-6, -10, -16, -9, -4, -6])},
            "RightFoot": {"rotation": rot([8, 12, 18, 10, 4, 8])},
            "Head": {"rotation": rot([0, 1, 2, 1, 0, 0])},
            "DownBody": {"rotation": rot([v * 0.45 for v in body])},
        },
    }


def font(size):
    try:
        return ImageFont.load_default(size=size)
    except TypeError:
        return ImageFont.load_default()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--anim", required=True)
    ap.add_argument("--texture")
    ap.add_argument("--out", required=True)
    ap.add_argument("--frames", type=int, default=7)
    ap.add_argument("--size", type=int, default=280)
    ap.add_argument("--yaw", type=float, default=90.0)
    ap.add_argument("--pitch", type=float, default=5.0)
    ap.add_argument("--zoom", type=float, default=1.14)
    args = ap.parse_args()

    spec = importlib.util.spec_from_file_location("anim_render", ROOT / "analysis/anim_render.py")
    ar = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(ar)

    bones, _, _ = ar.load_model(args.model)
    new = ar.load_animations(args.anim)
    clips = [
        ("before · 0.82 s · backward lean, straight scissor", legacy_clip()),
        ("after · 0.62 s · forward lean, staggered knee tuck", new["walking_jump"]),
    ]

    rows = []
    for _label, clip in clips:
        length = float(clip["animation_length"])
        times = [length * i / max(1, args.frames - 1) for i in range(args.frames)]
        poses = [ar.sample_animation(clip, t) for t in times]
        rows.append((times, poses))

    # One window for BOTH rows: identical scale and ground for a fair comparison.
    bounds = ar.union_bounds([ar.pose_bounds(bones, p) for _t, poses in rows for p in poses])
    texture = ar.Texture(args.texture) if args.texture else None

    tiles = []
    for (label, _clip), (times, poses) in zip(clips, rows):
        strip = []
        for pose in poses:
            rgb, w, h = ar.render_pose(bones, pose, size=args.size, yaw=args.yaw,
                                       pitch=args.pitch, zoom=args.zoom,
                                       texture=texture, bounds=bounds)
            strip.append(Image.frombytes("RGB", (w, h), rgb))
        tiles.append((label, strip))

    pad, header, footer, label_h = 14, 52, 28, 26
    W = pad * 2 + args.frames * args.size
    H = header + len(tiles) * (label_h + args.size + pad) + footer
    sheet = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(sheet)
    f_title, f_body, f_small = font(19), font(14), font(12)

    draw.text((pad, 10), "walking_jump · side view · fixed framing", fill=FG, font=f_title)
    draw.text((pad, 32), "identical camera and scale; offline software rasterizer", fill=DIM, font=f_small)

    y = header
    for label, strip in tiles:
        draw.text((pad, y), label, fill=FG, font=f_body)
        y += label_h
        for c, tile in enumerate(strip):
            sheet.paste(tile, (pad + c * args.size, y))
        y += args.size + pad

    draw.text((pad, H - footer + 4), "left 90° · model faces -Z · ground grid fixed",
              fill=DIM, font=f_small)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(out)
    print(f"wrote {out} ({sheet.width}x{sheet.height})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
