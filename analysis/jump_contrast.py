#!/usr/bin/env python3
"""Side-by-side contrast sheet for two clips of the same rig.

Both rows share one camera and one framing window, so the silhouettes can be compared
directly: walking hop vs sprint leap must read as different actions, not one pose at two
amplitudes.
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
    ap.add_argument("--clips", default="walking_jump,sprint_jump")
    ap.add_argument("--labels", default="")
    ap.add_argument("--out", required=True)
    ap.add_argument("--frames", type=int, default=8)
    ap.add_argument("--size", type=int, default=300)
    ap.add_argument("--yaw", type=float, default=90.0)
    ap.add_argument("--pitch", type=float, default=4.0)
    ap.add_argument("--zoom", type=float, default=1.13)
    args = ap.parse_args()

    spec = importlib.util.spec_from_file_location("anim_render", ROOT / "analysis/anim_render.py")
    ar = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(ar)

    bones, _, _ = ar.load_model(args.model)
    anims = ar.load_animations(args.anim)
    names = [n.strip() for n in args.clips.split(",") if n.strip()]
    labels = [s.strip() for s in args.labels.split("|")] if args.labels else []
    rows = []
    for i, name in enumerate(names):
        clip = anims.get(name)
        if clip is None:
            print(f"!! missing clip {name}")
            return 2
        length = float(clip["animation_length"])
        times = [length * k / max(1, args.frames - 1) for k in range(args.frames)]
        label = labels[i] if i < len(labels) else f"{name} · {length:.2f}s"
        rows.append((label, [ar.sample_animation(clip, t) for t in times]))

    bounds = ar.union_bounds([ar.pose_bounds(bones, p) for _l, poses in rows for p in poses])
    texture = ar.Texture(args.texture) if args.texture else None

    tiles = []
    for label, poses in rows:
        strip = []
        for pose in poses:
            rgb, w, h = ar.render_pose(bones, pose, size=args.size, yaw=args.yaw,
                                       pitch=args.pitch, zoom=args.zoom,
                                       texture=texture, bounds=bounds)
            strip.append(Image.frombytes("RGB", (w, h), rgb))
        tiles.append((label, strip))

    pad, header, footer, label_h = 14, 58, 28, 28
    W = pad * 2 + args.frames * args.size
    H = header + len(tiles) * (label_h + args.size + pad) + footer
    sheet = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(sheet)
    f_title, f_body, f_small = font(19), font(14), font(12)

    draw.text((pad, 10), "walking hop vs sprint leap · same camera and scale", fill=FG, font=f_title)
    draw.text((pad, 34), "offline software rasterizer · fixed framing window shared by both rows",
              fill=DIM, font=f_small)

    y = header
    for label, strip in tiles:
        draw.text((pad, y), label, fill=FG, font=f_body)
        y += label_h
        for c, tile in enumerate(strip):
            sheet.paste(tile, (pad + c * args.size, y))
        y += args.size + pad

    draw.text((pad, H - footer + 4),
              f"yaw {args.yaw:g}° · model faces -Z · ground grid fixed · {args.frames} frames per row",
              fill=DIM, font=f_small)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(out)
    print(f"wrote {out} ({sheet.width}x{sheet.height})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
