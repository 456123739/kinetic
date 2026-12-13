#!/usr/bin/env python3
"""Boundary strips: gait -> jump -> fall -> gait, rendered in one shared framing window.

This is the visual proof that the take-off and landing hand-overs do not pop. Every tile
uses the same camera, scale and ground plane, and each tile is labelled with the clip and
its local time so the transition can be read frame by frame.
"""
from __future__ import annotations

import argparse
import importlib.util
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
BG, FG, DIM = (24, 26, 30), (214, 220, 228), (132, 140, 150)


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
    ap.add_argument("--yaw", type=float, default=90.0)
    ap.add_argument("--pitch", type=float, default=4.0)
    ap.add_argument("--size", type=int, default=250)
    ap.add_argument("--zoom", type=float, default=1.13)
    args = ap.parse_args()

    spec = importlib.util.spec_from_file_location("anim_render", ROOT / "analysis/anim_render.py")
    ar = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(ar)

    bones, _, _ = ar.load_model(args.model)
    anims = ar.load_animations(args.anim)

    # Two strips: take-off (gait -> hop/leap) and landing (arc -> fall -> run).
    takeoff = [("walk", 0.40), ("walk", 0.50), ("walk", 0.58),
               ("walking_jump", 0.00), ("walking_jump", 0.08), ("walking_jump", 0.18),
               ("walking_jump", 0.30)]
    landing = [("sprint_jump", 0.42), ("sprint_jump", 0.52), ("sprint_jump", 0.60),
               ("fall", 0.00), ("fall", 0.25), ("fall", 0.50), ("fall", 1.00),
               ("walk", 0.00), ("walk", 0.25), ("walk", 0.50)]

    def poses(items):
        return [ar.sample_animation(anims[clip], t) for clip, t in items]

    all_poses = poses(takeoff) + poses(landing)
    bounds = ar.union_bounds([ar.pose_bounds(bones, p) for p in all_poses])
    texture = ar.Texture(args.texture) if args.texture else None

    def render(items):
        tiles = []
        for clip, t in items:
            rgb, w, h = ar.render_pose(bones, ar.sample_animation(anims[clip], t), size=args.size,
                                       yaw=args.yaw, pitch=args.pitch, zoom=args.zoom,
                                       texture=texture, bounds=bounds)
            tiles.append((f"{clip} {t:.2f}s", Image.frombytes("RGB", (w, h), rgb)))
        return tiles

    rows = [("take-off: walk -> walking hop", render(takeoff)),
            ("landing: sprint arc -> fall loop -> walk", render(landing))]

    pad, header, footer, label_h, cap_h = 14, 56, 26, 24, 20
    W = pad * 2 + max(len(r) for _t, r in rows) * args.size
    H = header + sum(label_h + cap_h + args.size + pad for _ in rows) + footer
    sheet = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(sheet)
    f_title, f_body, f_small = font(18), font(13), font(11)

    draw.text((pad, 8), "boundary continuity · identical camera, scale and ground", fill=FG, font=f_title)
    draw.text((pad, 30), "each tile labelled with clip and local time; offline software rasterizer",
              fill=DIM, font=f_small)

    y = header
    for title, tiles in rows:
        draw.text((pad, y), title, fill=FG, font=f_body)
        y += label_h
        for c, (label, tile) in enumerate(tiles):
            x = pad + c * args.size
            draw.text((x + 4, y), label, fill=DIM, font=f_small)
            sheet.paste(tile, (x, y + cap_h))
        y += cap_h + args.size + pad

    draw.text((pad, H - footer + 2), f"yaw {args.yaw:g}° · model faces -Z", fill=DIM, font=f_small)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(out)
    print(f"wrote {out} ({sheet.width}x{sheet.height})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
