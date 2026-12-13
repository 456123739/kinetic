#!/usr/bin/env python3
"""Author the shared jump arc and airborne fall clips for the Steve and Alex rigs.

Design contracts (verified by MovementAnimationAssetTest and offline renders):

* ``walking_jump`` — compact two-foot hop. Starts from a walk-like contact pose so the
  take-off blends with ``walk``, tucks both knees, and ends on the airborne fall pose.
* ``sprint_jump`` — explosive leap. Starts from a run-like stride, drives the lead knee high,
  keeps the trailing leg long, and ends on the same airborne fall pose.
* ``fall`` — looping airborne drift for long falls. It starts and ends on the pose the jump
  arcs end on, so the hand-over is pose-continuous and the jump never loops.
* Airborne arms are authored independently of the legs: elbows bent like the legacy jump,
  upper arms close to the body, **no back splay and no walk-like swinging**. Take-off/landing
  frames sit near the gait amplitudes so the 2-tick controller blend has almost nothing to fix.

Sign conventions (verified against the native pose transform and offline renders; do not flip
them by intuition):

* limb bones hang along -Y, so **negative X swings a limb forward** (model faces -Z);
* torso bones point along +Y, so **positive X leans the torso forward**;
* lower-leg bones point down from the knee, so **positive X bends the knee** (heel back);
* feet: positive X points the toes down, negative X lifts them;
* Z splays a limb sideways, Y twists the chest.

Reference for the *approach* (not the data): Fresh Animations' player pack keeps the airborne
arm pose authored separately from the legs and treats sprint jumps as their own state. This
file reproduces those ideas with hand-authored keys.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MODEL_ROOTS = [
    ROOT / "src/main/resources/assets/kinetic/builtin/misc/2_steve",
    ROOT / "src/main/resources/assets/kinetic/builtin/misc/1_alex",
]

JUMP_PHASES = [0.0, 0.06, 0.13, 0.24, 0.38, 0.50, 0.60]
JUMP_EASE = ["out4", "out3", "out2", "linear", "in2", "in2"]
FALL_PHASES = [0.0, 0.25, 0.50, 0.75, 1.0]

# Airborne arms: bent elbow, upper arm slightly forward and out to the side.
# NOTE the sign: on the LEFT arm a NEGATIVE Z splays outward (verified by render probe);
# positive Z folds the arm across the chest. Right arm mirrors it.
AIR_ARM_X = -8.0
AIR_SPLAY = 13.0
AIR_ELBOW = -26.0
# Trailing legs with bent knees and pointed toes: reads as "hanging in the air" even in a
# still frame, unlike a neutral standing pose.
# Landing hands over to walk/run within two ticks, so the airborne legs are already split:
# one leg slightly forward, one slightly back, knees soft, toes pointed.
AIR_LEG = {"left_leg": -6.0, "right_leg": 12.0, "left_lower": 14.0, "right_lower": 12.0,
           "left_foot": 18.0, "right_foot": 16.0}
AIR_UP = 3.3
AIR_UPPER = 2.7
AIR_HEAD = 8.0

WALKING = {
    "length": 0.60,
    "loop": False,
    "phases": JUMP_PHASES,
    "ease": JUMP_EASE,
    # First key == walk@0.50 (left-foot toe-off). The tuck peaks in four ticks and keeps
    # drifting open through the float, so the airborne pose never freezes.
    "up_body": [1.0, 3.0, 3.9, 3.6, 3.4, AIR_UP, AIR_UP],
    "upper_body": [0.0, 2.4, 3.1, 2.9, 2.8, AIR_UPPER, AIR_UPPER],
    "torso_y": [0, 0, 0, 0, 0, 0, 0],
    "torso_z": [0, 1, 1, 1, 0, 0, 0],
    "pelvis": [0.0, 1.6, 2.2, 2.0, 1.5, 1.0, 1.0],
    "head": [0.08, -3, -5, -3, 2, 6, AIR_HEAD],
    "left_arm": [-15, -8, -6, -6, -7, -8, AIR_ARM_X],
    "right_arm": [15, 6, -6, -6, -7, -8, AIR_ARM_X],
    "left_arm_out": [0, -9, -AIR_SPLAY, -AIR_SPLAY, -AIR_SPLAY, -AIR_SPLAY, -AIR_SPLAY],
    "right_arm_out": [0, 9, AIR_SPLAY, AIR_SPLAY, AIR_SPLAY, AIR_SPLAY, AIR_SPLAY],
    "left_elbow": [-20, -24, -28, -28, -27, -26, AIR_ELBOW],
    "right_elbow": [-20, -24, -28, -28, -27, -26, AIR_ELBOW],
    "left_leg": [21.55, -2, -26, -18, -12, -8, AIR_LEG["left_leg"]],
    "right_leg": [-30.0, -26, -16, -10, -2, 6, AIR_LEG["right_leg"]],
    "left_lower": [8.0, 30, 58, 48, 38, 30, AIR_LEG["left_lower"]],
    "right_lower": [10.0, 30, 50, 42, 33, 25, AIR_LEG["right_lower"]],
    "left_foot": [7.46, -2, -14, -2, 5, 9, AIR_LEG["left_foot"]],
    "right_foot": [-7.5, -4, -12, 0, 5, 8, AIR_LEG["right_foot"]],
    "root": [0, 1.08, 2.04, 2.88, 2.79, 1.67, 0],
}

SPRINT = {
    "length": 0.60,
    "loop": False,
    "phases": JUMP_PHASES,
    "ease": JUMP_EASE,
    # First key == run@0.29. The rear leg recovers forward in four ticks; the trailing leg
    # keeps driving back, then both gather under the body for a running landing.
    "up_body": [42.03, 26, 15, 13, 10, AIR_UP, AIR_UP],
    "upper_body": [-15.51, 2, 7, 11, 9, AIR_UPPER, AIR_UPPER],
    "torso_y": [0, -2, -4, -5, -3, 0, 0],
    "torso_z": [0, 1, 2, 2, 1, 0, 0],
    "pelvis": [-3.58, 0, 2, 2, 1, 1, 1],
    "head": [-21.71, -14, -12, -13, -8, 2, AIR_HEAD],
    "left_arm": [-61.66, -30, -22, -20, -12, -8, AIR_ARM_X],
    "right_arm": [76.2, 20, -12, -14, -8, -6, AIR_ARM_X],
    "left_arm_out": [0, -8, -9, -9, -10, -12, -AIR_SPLAY],
    "right_arm_out": [0, 8, 9, 9, 10, 12, AIR_SPLAY],
    "left_elbow": [-128.59, -78, -54, -48, -34, -26, AIR_ELBOW],
    "right_elbow": [-44.69, -56, -46, -42, -30, -26, AIR_ELBOW],
    "left_leg": [48.78, 4, -36, -46, -32, -14, AIR_LEG["left_leg"]],
    "right_leg": [-53.66, -36, 16, 32, 26, 18, AIR_LEG["right_leg"]],
    "left_lower": [26.99, 40, 66, 72, 54, 34, AIR_LEG["left_lower"]],
    "right_lower": [41.08, 26, 16, 14, 16, 18, AIR_LEG["right_lower"]],
    "left_foot": [27.21, 10, -16, -20, -12, 2, AIR_LEG["left_foot"]],
    "right_foot": [4.16, 14, 24, 28, 22, 16, AIR_LEG["right_foot"]],
    "root": [0, 1.22, 2.31, 3.26, 3.16, 1.89, 0],
}

FALL = {
    "length": 1.0,
    "loop": True,
    "phases": FALL_PHASES,
    # A calm airborne drift: legs trail, toes point, arms hang slightly out, tiny sway.
    "up_body": [AIR_UP, 4.1, AIR_UP, 2.5, AIR_UP],
    "upper_body": [AIR_UPPER, 3.4, AIR_UPPER, 2.0, AIR_UPPER],
    "torso_y": [0, 1, 0, -1, 0],
    "torso_z": [0, 1, 0, -1, 0],
    "pelvis": [1, 1, 1, 1, 1],
    "head": [AIR_HEAD, 13, AIR_HEAD, 5, AIR_HEAD],
    "head_z": [0, 1, 0, -1, 0],
    "left_arm": [AIR_ARM_X, -9, AIR_ARM_X, 1, AIR_ARM_X],
    "right_arm": [AIR_ARM_X, 1, AIR_ARM_X, -9, AIR_ARM_X],
    "left_arm_out": [-AIR_SPLAY, -(AIR_SPLAY + 5), -AIR_SPLAY, -(AIR_SPLAY - 5), -AIR_SPLAY],
    "right_arm_out": [AIR_SPLAY, AIR_SPLAY - 5, AIR_SPLAY, AIR_SPLAY + 5, AIR_SPLAY],
    "left_elbow": [AIR_ELBOW, -26, AIR_ELBOW, -14, AIR_ELBOW],
    "right_elbow": [AIR_ELBOW, -26, AIR_ELBOW, -14, AIR_ELBOW],
    "left_leg": [AIR_LEG["left_leg"], 12, AIR_LEG["left_leg"], 0, AIR_LEG["left_leg"]],
    "right_leg": [AIR_LEG["right_leg"], 20, AIR_LEG["right_leg"], 8, AIR_LEG["right_leg"]],
    "left_lower": [AIR_LEG["left_lower"], 42, AIR_LEG["left_lower"], 26, AIR_LEG["left_lower"]],
    "right_lower": [AIR_LEG["right_lower"], 36, AIR_LEG["right_lower"], 20, AIR_LEG["right_lower"]],
    "left_foot": [AIR_LEG["left_foot"], 20, AIR_LEG["left_foot"], 12, AIR_LEG["left_foot"]],
    "right_foot": [AIR_LEG["right_foot"], 18, AIR_LEG["right_foot"], 10, AIR_LEG["right_foot"]],
    "root": [0, 0.12, 0, -0.08, 0],
}

CLIPS = {"walking_jump": WALKING, "sprint_jump": SPRINT, "fall": FALL}


def _catmull(p0, p1, p2, p3, u):
    return 0.5 * ((2 * p1) + (-p0 + p2) * u + (2 * p0 - 5 * p1 + 4 * p2 - p3) * u * u
                  + (-p0 + 3 * p1 - 3 * p2 + p3) * u * u * u)


EASINGS = {
    # u -> eased u. Fast-start profiles make the limb snap; fast-end profiles make it whip.
    "linear": lambda u: u,
    "out4": lambda u: 1 - (1 - u) ** 4,
    "out3": lambda u: 1 - (1 - u) ** 3,
    "out2": lambda u: 1 - (1 - u) ** 2,
    "in2": lambda u: u * u,
    "in3": lambda u: u ** 3,
    "smooth": lambda u: u * u * (3 - 2 * u),
}


def _pchip_tangents(times, values):
    """Fritsch-Carlson tangents: monotone cubic, C1, no overshoot."""
    n = len(times)
    if n == 2:
        slope = (values[1] - values[0]) / (times[1] - times[0])
        return [slope, slope]
    d = [(values[i + 1] - values[i]) / (times[i + 1] - times[i]) for i in range(n - 1)]
    m = [0.0] * n
    m[0], m[-1] = d[0], d[-1]
    for i in range(1, n - 1):
        if d[i - 1] * d[i] <= 0:
            m[i] = 0.0
        else:
            w1 = 2 * (times[i + 1] - times[i]) + (times[i] - times[i - 1])
            w2 = (times[i + 1] - times[i]) + 2 * (times[i] - times[i - 1])
            m[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i])
    return m


def bake(keys, length, step, eases=None):
    """Bake a monotone cubic (PCHIP) through the control keys to dense linear keys.

    Timing is encoded by where the keys sit: a large value change across a short span is fast,
    a small change across a long span is the float. PCHIP keeps the curve C1 and never
    overshoots, so the motion stays snappy without the pulsing that per-segment easing caused.
    """
    times = [k[0] for k in keys]
    values = [k[1] for k in keys]
    m = _pchip_tangents(times, values)
    out = []
    t = 0.0
    while t < length - 1e-9:
        i = 0
        while i < len(times) - 1 and t > times[i + 1]:
            i += 1
        if t <= times[0]:
            value = values[0]
        elif t >= times[-1]:
            value = values[-1]
        else:
            h = times[i + 1] - times[i]
            u = 0.0 if h <= 0 else (t - times[i]) / h
            u2, u3 = u * u, u * u * u
            value = ((2 * u3 - 3 * u2 + 1) * values[i]
                     + (u3 - 2 * u2 + u) * h * m[i]
                     + (-2 * u3 + 3 * u2) * values[i + 1]
                     + (u3 - u2) * h * m[i + 1])
        out.append((round(t, 3), value))
        t += step
    out.append((length, values[-1]))
    return out


def keyed(values, times):
    return {str(t): value for t, value in zip(times, values)}


def rot(xs, ys=None, zs=None, times=None):
    """Per-key [x, y, z] rotation; y/z default to zero."""
    zeros = [0.0] * len(xs)
    ys = ys or zeros
    zs = zs or zeros
    return keyed(([x, y, z] for x, y, z in zip(xs, ys, zs)), times)


def split_lean(total):
    """UpBody/UpperBody rotations compose, so split one total lean across both bones."""
    return [v * 0.55 for v in total], [v * 0.45 for v in total]


def clip(name: str) -> dict:
    table = CLIPS[name]
    times = table["phases"]
    length = table["length"]
    assert times[-1] == length, f"{name}: phase table must end at the clip length"
    step = 0.05 if name == "fall" else 0.03
    zeros = [0.0] * len(times)

    eases = table.get("ease")

    def series(values):
        return [v for _t, v in bake(list(zip(times, values)), length, step, eases)]

    def channel_times():
        return [t for t, _v in bake(list(zip(times, zeros)), length, step, eases)]

    def rot3(xs, ys=None, zs=None):
        baked = [series(xs), series(ys or zeros), series(zs or zeros)]
        return keyed(([round(baked[0][i], 2), round(baked[1][i], 2), round(baked[2][i], 2)]
                      for i in range(len(baked[0]))), channel_times())

    def rot1(values):
        return rot3(values)

    head_z = table.get("head_z") or zeros
    left_out = table.get("left_arm_out") or zeros
    right_out = table.get("right_arm_out") or zeros

    bones = {
        "Root": {"position": keyed(([0.0, v, 0.0] for v in series(table["root"])), channel_times())},
        "UpBody": {"rotation": rot3(table["up_body"], table.get("torso_y"), table.get("torso_z"))},
        "UpperBody": {"rotation": rot3(table["upper_body"], table.get("torso_y"), zeros)},
        "DownBody": {"rotation": rot1(table["pelvis"])},
        "Head": {"rotation": rot3(table["head"], zeros, head_z)},
        "LeftArm": {"rotation": rot3(table["left_arm"], zeros, left_out)},
        "RightArm": {"rotation": rot3(table["right_arm"], zeros, right_out)},
        "LeftForeArm": {"rotation": rot1(table["left_elbow"])},
        "RightForeArm": {"rotation": rot1(table["right_elbow"])},
        "LeftLeg": {"rotation": rot1(table["left_leg"])},
        "RightLeg": {"rotation": rot1(table["right_leg"])},
        "LeftLowerLeg": {"rotation": rot1(table["left_lower"])},
        "RightLowerLeg": {"rotation": rot1(table["right_lower"])},
        "LeftFoot": {"rotation": rot1(table["left_foot"])},
        "RightFoot": {"rotation": rot1(table["right_foot"])},
    }
    return {"loop": table["loop"], "animation_length": length, "bones": bones}


def _number(value) -> str:
    """Trim float noise (1.6500000000000001) and keep a stable JSON spelling."""
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, float):
        text = f"{value:.3f}".rstrip("0").rstrip(".")
        return text if text not in ("", "-0") else "0"
    return str(value)


def _format(value, level: int = 0) -> str:
    """Pretty-print objects, but keep keyframe arrays on one line so the asset stays readable."""
    pad = "  " * level
    if isinstance(value, dict):
        if not value:
            return "{}"
        items = [f'{pad}  "{key}": {_format(item, level + 1)}' for key, item in value.items()]
        return "{\n" + ",\n".join(items) + "\n" + pad + "}"
    if isinstance(value, list):
        return "[" + ", ".join(_number(item) for item in value) + "]"
    return _number(value)


def update(path: Path) -> None:
    text = path.read_text(encoding="utf-8")
    marker = '    "jump": {'
    if marker not in text:
        raise ValueError(f"missing jump marker in {path}")
    blocks = []
    for name in ("walking_jump", "sprint_jump", "fall"):
        encoded = _format(clip(name), 0).replace("\n", "\n    ")
        blocks.append(f'    "{name}": {encoded},')
    body = "\n".join(blocks)
    start = text.find('    "walking_jump": {')
    if start >= 0:
        end = text.index(marker, start)
        text = text[:start] + body + "\n" + text[end:]
    else:
        text = text.replace(marker, body + "\n" + marker, 1)
    json.loads(text)
    path.write_text(text, encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    for root in MODEL_ROOTS:
        path = root / "animations/main.animation.json"
        if args.dry_run:
            data = json.loads(path.read_text(encoding="utf-8"))
            print(path, "would replace", [n for n in CLIPS if n in data["animations"]])
        else:
            update(path)
            print(f"updated {path}")


if __name__ == "__main__":
    main()
