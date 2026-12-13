#!/usr/bin/env python3
"""把一段匍匐动作按运行期语义渲染成逐帧条带，用于视觉审查。

与 prone_author.py 的 build_world 同源，区别只有一处：目标通道按给定时间采样，
因此能看出整段动作的节奏，而不只是第一关键帧。

用法：
  python3 analysis/prone_review.py sway --out /tmp/swing.png --frames 13
  python3 analysis/prone_review.py medical --views top,side --frames 8
"""
from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import anim_render as R
import prone_author as A
import prone_pose as P

OUT_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "renders")

VIEWS = {
    "side": (90.0, 12.0),
    "front": (180.0, 22.0),
    "top": (180.0, 78.0),
    "back": (0.0, 22.0),
    "q": (235.0, 24.0),
}


def sample_runtime(chans, t):
    """与生成动画一致的 Catmull-Rom 采样；不能用线性近似冒充运行期姿态。"""
    times = sorted(chans)
    if t <= times[0]:
        return list(chans[times[0]])
    if t >= times[-1]:
        return list(chans[times[-1]])
    for i in range(len(times)-1):
        t1, t2 = times[i], times[i+1]
        if t1 <= t <= t2:
            u = (t-t1)/(t2-t1)
            p0, p1, p2, p3 = (chans[times[max(0,i-1)]], chans[t1], chans[t2],
                              chans[times[min(len(times)-1,i+2)]])
            out=[]
            for a,b,c,d in zip(p0,p1,p2,p3):
                v0=(c-a)*.5; v1=(d-b)*.5; u2=u*u; u3=u2*u
                out.append((2*b-2*c+v0+v1)*u3+(-3*b+3*c-2*v0-v1)*u2+v0*u+b)
            return out
    return list(chans[times[-1]])


def world_at(pose_file, t, roll=None, comp=None):
    """按时间 t 采样目标通道，并施加侧滚与落地补偿。"""
    bones, anims = P.load_all()
    roll = pose_file.get("roll", 0.0) if roll is None else roll
    if pose_file.get("absolute"):
        pose = {k: {kk: list(vv) for kk, vv in v.items()}
                for k, v in P.compose(anims, ["climbing@0"])[0].items()}
        for name, entry in (pose_file.get("bones") or {}).items():
            chans, _static = A.channels_of(entry)
            pose[name] = {"rotation": sample_runtime(chans, t)}
        return bones, P.world_matrices(bones, pose), 0.0, 0.0
    pose = {k: {kk: list(vv) for kk, vv in v.items()}
            for k, v in A.live_pose_of(pose_file, bones, anims).items()}
    for name, chans in A.resolved_targets(pose_file).items():
        pose[name] = {"rotation": sample_runtime(chans, t)}
    if not roll:
        return bones, P.world_matrices(bones, pose), 0.0, 0.0
    pose["MAllBody"] = {"rotation": [0.0, -roll, 0.0], "position": [0.0, 0.0, 0.0]}
    low = A.ground_min(bones, P.world_matrices(bones, pose), pose_file)
    use_comp = (A.GROUND_FLOAT - low) if comp is None else comp
    pose["MAllBody"]["position"] = [0.0, 0.0, use_comp]
    return bones, P.world_matrices(bones, pose), roll, use_comp


def render_strip(pose_path, out, frames=12, views=("top",), size=280, dist=300.0,
                 pitch=None, roll=None, comp=None, t0=0.0, t1=None, sword=False):
    pose_file = A.load_pose(pose_path)
    length = pose_file.get("duration") or t1 or 1.0
    if comp is None:
        _b, _w, _r, comp = world_at(pose_file, 0.0, roll=roll, comp=None)
    import sword_model
    t1 = length if t1 is None else t1
    by_view = {v: [] for v in views}
    _roll = _comp = 0.0
    for i in range(frames):
        t = t0 if frames == 1 else t0 + (t1 - t0) * i / (frames - 1)
        bones, world, _roll, _comp = world_at(pose_file, t, roll=roll, comp=comp)
        for v in views:
            yaw, p = VIEWS[v]
            extras = sword_model.world_quads(world, bones) if sword else None
            by_view[v].append(P.render_fixed(bones, world, size=size, yaw=yaw,
                                             pitch=(p if pitch is None else pitch),
                                             dist=dist, center=(0, 6, 6), extras=extras))
    rows = [by_view[v] for v in views]
    rgb, w, h = R.compose(rows, size, size)
    R.write_png(out, rgb, w, h)
    print(f"写出 {out} ({w}x{h})  {frames} 帧 x{len(views)} 视角  t={t0}..{t1}  roll={_roll:.0f} comp={_comp:.2f}")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("pose", help="analysis/prone/<名字>.json")
    ap.add_argument("--out", default=None)
    ap.add_argument("--frames", type=int, default=12)
    ap.add_argument("--views", default="top,side")
    ap.add_argument("--size", type=int, default=280)
    ap.add_argument("--dist", type=float, default=300.0)
    ap.add_argument("--pitch", type=float, default=None)
    ap.add_argument("--roll", type=float, default=None)
    ap.add_argument("--comp", type=float, default=None)
    ap.add_argument("--t0", type=float, default=0.0)
    ap.add_argument("--t1", type=float, default=None)
    ap.add_argument("--sword", action="store_true", help="按手持挂点叠加测试长刀")
    args = ap.parse_args()

    path = args.pose
    if not os.path.exists(path):
        cand = os.path.join(os.path.dirname(os.path.abspath(__file__)), "prone", path + ".json")
        if os.path.exists(cand):
            path = cand
        else:
            raise SystemExit(f"找不到 {args.pose}")
    views = [v.strip() for v in args.views.split(",") if v.strip()]
    for v in views:
        if v not in VIEWS:
            raise SystemExit(f"未知视角 {v}，可选：{', '.join(VIEWS)}")
    out = args.out or os.path.join(OUT_DIR, "review_" + os.path.basename(path).replace(".json", "") + ".png")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    render_strip(path, out, frames=args.frames, views=views, size=args.size, dist=args.dist,
                 pitch=args.pitch, roll=args.roll, comp=args.comp, t0=args.t0, t1=args.t1,
                 sword=args.sword)


if __name__ == "__main__":
    main()
