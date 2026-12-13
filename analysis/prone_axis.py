#!/usr/bin/env python3
"""右臂三轴的实测标定：固定侧躺底座，只改一根骨骼的角度，打印关键点世界坐标。

世界约定（由 info 输出反推）：-Z 是身体前方（头在 -Z），+X 是身体右侧，+Y 是高度。
"""
import os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import prone_author as A
import prone_pose as P
import prone_probe as PR

SHARED = os.path.join(os.path.dirname(os.path.abspath(__file__)), "prone", "shared.json")


def probe(arm, fore=(0, 0, -35)):
    pose = A.load_pose(SHARED)
    bones_override = dict(pose.get("bones") or {})
    bones_override["RightArm"] = list(arm)
    bones_override["RightForeArm"] = list(fore)
    bones_override["LeftArm"] = [0, 0, 45]
    bones_override["LeftForeArm"] = [0, 0, -50]
    pose["bones"] = bones_override
    pose["legs"] = True
    bones, _p, world = PR.build_at(pose, 0.0)
    m = P.metrics(bones, world)
    return m["right_hand"], m["right_elbow"] if "right_elbow" in m else None


def show(label, arm, fore=(0, 0, -35)):
    hand, _ = probe(arm, fore)
    print(f"{label:26s} arm={str(arm):18s} fore={str(fore):16s} 右手=({hand[0]:6.2f},{hand[1]:6.2f},{hand[2]:6.2f})")


if __name__ == "__main__":
    print("--- 右臂 X 轴 ---")
    for x in (-90, -60, -30, 0, 30, 60, 90):
        show(f"X={x}", (x, 0, 0))
    print("--- 右臂 Y 轴 ---")
    for y in (-90, -45, 0, 45, 90):
        show(f"Y={y}", (0, y, 0))
    print("--- 右臂 Z 轴 ---")
    for z in (-90, -45, 0, 45, 90):
        show(f"Z={z}", (0, 0, z))
    print("--- 前臂 Z（弯曲）---")
    for fz in (-90, -45, 0, 45):
        show(f"foreZ={fz}", (0, 0, 0), (0, 0, fz))

def sweep_positions():
    print("--- (X, Z) 网格，前臂伸直 ---")
    for x in (-40, -20, 0, 20):
        for z in (-30, -50, -70):
            hand, _ = probe((x, 0, z), (0, 0, 0))
            print(f"arm=({x:4d},0,{z:4d}) 右手=({hand[0]:6.2f},{hand[1]:6.2f},{hand[2]:6.2f})")
