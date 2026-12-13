#!/usr/bin/env python3
"""生成交付用的多角度检查图：同一姿态从 4 个方位看，避免单一视角造成错觉。"""
from __future__ import annotations
import os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import anim_render as R
import prone_pose as P

POSES = {"front": 180.0, "left": 90.0, "right": 270.0, "top": 180.0}
PITCH = {"front": 22.0, "left": 10.0, "right": 10.0, "top": 78.0}
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "renders")


def sheet(rows, path, size=280):
    rgb, w, h = R.compose([[r] for r in rows], size, size)
    R.write_png(path, rgb, w, h)
    print(f"写出 {path} ({w}x{h})")


def frame(bones, world, view, size=280, dist=210.0):
    return P.render_fixed(bones, world, size=size, yaw=POSES[view], pitch=PITCH[view],
                          dist=dist, center=(0, 6, 5))


def rolled(act, t, roll, head_pitch=4.0):
    bones, anims = P.load_all()
    pose, _ = P.compose(anims, ["climbing@0", f"{act}@{t}"])
    pose, comp = P.apply_roll(bones, pose, roll, head_pitch=head_pitch, head_roll=1.12)
    return bones, P.world_matrices(bones, pose)


def main():
    os.makedirs(OUT, exist_ok=True)
    roll = -45.0

    # 1) 打药：侧躺过渡序列（roll 0/25/50/75/100%），每档 4 个方位
    for i, frac in enumerate((0.0, 0.25, 0.5, 0.75, 1.0)):
        bones, world = rolled("use_mainhand:medical", 0.62, roll * frac)
        sheet([frame(bones, world, v) for v in ("front", "left", "right", "top")],
              os.path.join(OUT, f"1_medical_roll_{int(frac*100):03d}.png"))

    # 2) 三个动作的终态（侧躺到位）各 4 方位
    for name, (act, t) in {
            "2_medical_hold": ("use_mainhand:medical", 0.62),
            "3_reload_hold": ("tac:reload:rifle", 0.85),
            "4_grenade_hold": ("tac:mainhand:grenade", 0.9)}.items():
        bones, world = rolled(act, t, roll)
        sheet([frame(bones, world, v) for v in ("front", "left", "right", "top")],
              os.path.join(OUT, f"{name}.png"))

    # 3) 趴下挥刀：时间轴 6 帧 × 2 方位
    bones, anims = P.load_all()
    rows = []
    for t in (0.0, 0.14, 0.28, 0.42, 0.56, 0.70):
        pose, _ = P.compose(anims, ["climbing@0", f"prone:swing@{t}"])
        world = P.world_matrices(bones, pose)
        rows.append([frame(bones, world, "top"), frame(bones, world, "left")])
    rgb, w, h = R.compose(rows, 280, 280)
    R.write_png(os.path.join(OUT, "5_swing_arc.png"), rgb, w, h)
    print(f"写出 {OUT}/5_swing_arc.png ({w}x{h})")

    # 4) 开火时腿部仍在爬行：同一开火动画下 4 个爬行相位
    rows = []
    for t in (0.0, 0.25, 0.5, 0.75):
        pose, _ = P.compose(anims, [f"climb@{t}", "tac:climbing:fire:rifle@0"])
        world = P.world_matrices(bones, pose)
        rows.append([frame(bones, world, "top"), frame(bones, world, "left")])
    rgb, w, h = R.compose(rows, 280, 280)
    R.write_png(os.path.join(OUT, "6_fire_legs.png"), rgb, w, h)
    print(f"写出 {OUT}/6_fire_legs.png ({w}x{h})")


if __name__ == "__main__":
    main()
