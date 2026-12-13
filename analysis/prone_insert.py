#!/usr/bin/env python3
"""把生成的动画片段合并进内置模型的 main.animation.json（保持原文件格式，只改需要改的地方）。

内置模型的两个变体（misc/2_steve、misc/1_alex）动画数据基本一致，所以默认同时对两处生效。
合并是幂等的：同名动画会被整段替换，不再存在则插到 "animations" 之后。

用法：
  python3 analysis/prone_insert.py --snippet /tmp/idle.json
  python3 analysis/prone_insert.py --snippet a.json b.json --dry-run
"""
from __future__ import annotations

import argparse
import json
import os

ROOT = "src/main/resources/assets/kinetic/builtin/misc"
MODELS = ("2_steve", "1_alex")


def animation_span(text, name):
    """在 main.animation.json 文本里定位 "<name>": {...} 的 [start, end) 区间。"""
    marker = f'\n    "{name}": '
    idx = text.find(marker)
    if idx < 0:
        return None
    start = idx + 1
    brace = text.find("{", idx)
    depth = 0
    i = brace
    in_string = False
    escape = False
    while i < len(text):
        ch = text[i]
        if in_string:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_string = False
        else:
            if ch == '"':
                in_string = True
            elif ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    end = i + 1
                    # 连带吃掉后面的逗号（如果是最后一项则保留花括号结构）
                    while end < len(text) and text[end] in " \t":
                        end += 1
                    if end < len(text) and text[end] == ",":
                        end += 1
                    return start, end
        i += 1
    raise SystemExit(f"无法定位动画块: {name}")


def render_block(name, anim, indent="    "):
    body = json.dumps(anim, ensure_ascii=False, indent=2)
    body = "\n".join(indent + line for line in body.splitlines())
    return f'{indent}"{name}": {body.lstrip()}'


def merge(path, snippet, dry_run=False):
    text = open(path, encoding="utf-8").read()
    for name, anim in snippet.items():
        span = animation_span(text, name)
        block = render_block(name, anim)
        if span:
            text = text[:span[0]] + block + "," + text[span[1]:]
        else:
            anchor = '"animations": {'
            idx = text.index(anchor) + len(anchor)
            text = text[:idx] + "\n" + block + "," + text[idx:]
    if dry_run:
        return text
    with open(path, "w", encoding="utf-8") as fp:
        fp.write(text)
    return text


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--snippet", nargs="+", required=True)
    ap.add_argument("--models", nargs="+", default=list(MODELS))
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    snippet = {}
    for path in args.snippet:
        with open(path, encoding="utf-8") as fp:
            data = json.load(fp)
        if "animations" in data and isinstance(data["animations"], dict):
            data = data["animations"]
        snippet.update(data)

    for model in args.models:
        target = os.path.join(ROOT, model, "animations/main.animation.json")
        merge(target, snippet, args.dry_run)
        print(f"{'检查' if args.dry_run else '写入'} {target}: {', '.join(sorted(snippet))}")


if __name__ == "__main__":
    main()
