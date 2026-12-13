
from pathlib import Path as _Path

REPO_ROOT = _Path(__file__).resolve().parents[1]
#!/usr/bin/env python3
"""把 KINETIC 与 Visual Health 的受伤外观放在同一张图里对照。

两边的合成都走各自的真实规则：
  * KINETIC：`wound_preview.composite`（两层遮罩 + 深度裁决 + alpha 混合）；
  * VH：`wound_vh_reference`（它自己的 8×8 格洗牌 + 素材 + 不透明度 + lerp 合成）。
同一张皮肤、同一套视图、同一组档位，所以两列可以直接比。

用法：
    python3 analysis/wound_compare.py --masks /tmp/wounddump/masks --vh /tmp/vh/src \\
        --skin /tmp/user_skin.png --out analysis/out/wounds
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import anim_render as ar  # noqa: E402
import wound_preview as kinetic  # noqa: E402
import wound_vh_reference as vh  # noqa: E402

BUILTIN = str(REPO_ROOT / "src/main/resources/assets/kinetic/builtin/misc")
TINT = (0x9F, 0x00, 0x00)
MODELS = [(f"{BUILTIN}/2_steve/models/main.json", "2_steve"),
          (f"{BUILTIN}/1_alex/models/main.json", "1_alex")]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--masks", required=True)
    ap.add_argument("--vh", required=True)
    ap.add_argument("--skin", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--tiers", type=int, default=5)
    ap.add_argument("--size", type=int, default=260)
    ap.add_argument("--zoom", type=float, default=1.35)
    ap.add_argument("--pitch", type=float, default=10.0)
    ap.add_argument("--seed", type=lambda v: int(v), default=0x1234ABCD)
    args = ap.parse_args()

    asset_dir = os.path.join(args.vh, "common/src/main/resources/assets/visualhealth/damage/generic")
    assets = []
    for name in sorted(n for n in os.listdir(asset_dir) if n.endswith(".png")):
        w, h, ch, pixels = vh.load_png(os.path.join(asset_dir, name))
        assets.append((name, pixels, w, h))
    print(f"载入 {len(assets)} 张 VH generic 素材")

    skin = ar.Texture(args.skin)
    skin_alpha = [skin.pixels[i * 4 + 3] == 255 for i in range(kinetic.SIZE * kinetic.SIZE)]
    os.makedirs(args.out, exist_ok=True)

    for model_path, name in MODELS:
        bones, _, _ = ar.load_model(model_path)
        model_rows = []
        texture_rows = []
        for tier in range(args.tiers + 1):
            base = kinetic.load_mask(os.path.join(args.masks, f"mask-base-t{tier}.raw"))
            overlay = kinetic.load_mask(os.path.join(args.masks, f"mask-overlay-t{tier}.raw"))
            mine = kinetic.composite(skin, base, overlay, TINT)
            if tier == 0:
                other_pixels = bytes(skin.pixels)
            else:
                vh_overlay = vh.vh_overlay(skin_alpha, tier, args.seed, assets)
                other_pixels, _stamped = vh.composite(skin.pixels, vh_overlay)
            other = ar.Texture.__new__(ar.Texture)
            other.w, other.h, other.channels = kinetic.SIZE, kinetic.SIZE, 4
            other.pixels = bytes(other_pixels)
            # 模型视图：KINETIC 正面 / 3/4，VH 正面 / 3/4
            row = []
            for tex in (mine, other):
                for yaw in (180.0, 145.0):
                    row.append(ar.render_pose(bones, {}, size=args.size, yaw=yaw, pitch=args.pitch,
                                              zoom=args.zoom, show_ground=False, texture=tex))
            model_rows.append(row)
            # 贴图视图：放大到与模型视图同宽
            texture_rows.append([kinetic.texture_view(mine.pixels, args.size),
                                 kinetic.texture_view(other.pixels, args.size)])
            print(f"{name} tier {tier}: KINETIC 可见 {mine.painted} / VH 可见 "
                  f"{len(vh.visible_pixels(skin.pixels, vh_overlay)) if tier else 0}")

        for rows, tag in ((model_rows, "compare-model"), (texture_rows, "compare-texture")):
            rgb, w, h = ar.compose(rows, args.size, args.size)
            out = os.path.join(args.out, f"{tag}-{name}.png")
            ar.write_png(out, rgb, w, h)
            print(f"写出 {out} ({w}x{h})")


if __name__ == "__main__":
    main()
