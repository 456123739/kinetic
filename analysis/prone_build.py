#!/usr/bin/env python3
"""一次性重生成所有匍匐动画并合并进两个内置模型。

源头只有一个：`analysis/prone/<名字>.json`（美术迭代的对象）。这个脚本负责把它们
统一 wrap 成动画片段再写进 `main.animation.json`，保证四段动画用的是同一套混合表达式、
同一个侧滚角度与落地补偿。

用法：
  python3 analysis/prone_build.py            # 生成 + 写入
  python3 analysis/prone_build.py --dry-run  # 只打印会写什么
"""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
POSES = [
    # 三套"使用类"动作共用一段通用姿态：只写侧滚/头/躯干/腿，手臂留给原动作动画。
    # 这样注射、拔弹匣、抬雷这些原有动作细节全部保留，也不存在"角度插值走长弧把手甩进地面"的路径问题。
    ("generic", "prone:action:idle"),
    # 打药：手臂要有自己的姿势（手臂跟着躯干转进侧躺让出来的那块空间），
    # 通用姿态让手臂留在原动画的位置，会压在身体下面、肩膀挤到头里。
    ("medical", "prone:action:medical"),
    ("reload", "prone:action:reload"),
    ("grenade", "prone:action:grenade"),
    # 挥刀必须独立：站姿挥砍的弧线在躺姿下是朝地面砍的。
    # 趴下持剑预备位：只写持刀手臂，不写躯干/侧滚；挥刀首末帧与它一致。
    ("hold_sword", "prone:hold:sword"),
    ("swing", "prone:swing"),
    # 第二段（反手）：和站姿挥砍一样左右交替，两段各挥一个方向
    ("swing_alt", "prone:swing:alt"),
    # 投掷（手雷/药水）：站姿投掷是往身体前下方甩，趴着时正好往地里扔。
    ("throw", "prone:throw"),
]
GENERATED = os.path.join(HERE, "prone", "generated")


def run(args):
    result = subprocess.run([sys.executable, os.path.join(HERE, "prone_author.py"), *args],
                            capture_output=True, text=True, cwd=ROOT)
    if result.returncode != 0:
        raise SystemExit(f"失败: {' '.join(args)}\n{result.stdout}\n{result.stderr}")
    return result.stdout.strip()


def sync_swing_alt():
    """第二段是第一段的时间反向（上撩），两段共享全部指标与首末预备位。"""
    src = os.path.join(HERE, "prone", "swing.json")
    dst = os.path.join(HERE, "prone", "swing_alt.json")
    with open(src, encoding="utf-8") as fp:
        swing = json.load(fp)
    duration = float(swing["duration"])
    bones = {}
    for name, entry in (swing.get("bones") or {}).items():
        if isinstance(entry, dict):
            bones[name] = {f"{duration - float(t):.4f}": v for t, v in entry.items()}
    with open(dst, "w", encoding="utf-8") as fp:
        json.dump({"base": "swing.json", "bones": bones}, fp, ensure_ascii=False, indent=2)
        fp.write("\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--only", nargs="*", default=None)
    args = ap.parse_args()

    os.makedirs(GENERATED, exist_ok=True)
    if not args.only or "swing" in args.only or "swing_alt" in args.only:
        sync_swing_alt()
    snippets = []
    for name, animation in POSES:
        pose = os.path.join(HERE, "prone", f"{name}.json")
        if not os.path.exists(pose):
            print(f"跳过 {name}: 没有 {pose}")
            continue
        if args.only and name not in args.only:
            continue
        out = os.path.join(GENERATED, f"{name}.json")
        print(run(["wrap", pose, "--name", animation, "--out", out]))
        print(run(["info", pose]).replace("\n", "\n    "))
        snippets.append(out)

    if not snippets:
        raise SystemExit("没有可写入的片段")

    insert = [sys.executable, os.path.join(HERE, "prone_insert.py"), "--snippet", *snippets]
    if args.dry_run:
        insert.append("--dry-run")
    result = subprocess.run(insert, capture_output=True, text=True, cwd=ROOT)
    print(result.stdout.strip())
    if result.returncode != 0:
        raise SystemExit(result.stderr)


if __name__ == "__main__":
    main()
