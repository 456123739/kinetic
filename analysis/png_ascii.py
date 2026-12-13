#!/usr/bin/env python3
"""把真实渲染 PNG 降采样成语义色 ASCII，供不支持图片输入的模型做视觉审查。

H=头  B=胸  L=左臂  R=右臂  l/r=腿  .=地  空格=背景
颜色来自 prone_pose.group_color，因此每个符号对应确定的解剖部位。
"""
from __future__ import annotations

import argparse
import subprocess
import sys


def classify(r, g, b):
    if r < 45 and g < 45 and b < 50:
        return ' '
    # 地面棋盘格：低饱和、明暗接近
    if abs(r-g) < 18 and abs(g-b) < 22 and abs(r-b) < 28:
        return '.' if max(r,g,b) > 60 else ' '
    if r > g*1.35 and r > b*1.25:
        return 'H'
    if g > r*1.2 and g > b*1.1:
        return 'L' if g > 110 else 'R'
    if r > 100 and g > 85 and b < g*0.75:
        return 'l' if g > 120 else 'r'
    if b > r*1.25 and b > g*1.1:
        return 'B'
    if max(r,g,b) < 75:
        return ' '
    return 'x'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('png')
    ap.add_argument('--width', type=int, default=100)
    ap.add_argument('--height', type=int, default=44)
    ap.add_argument('--crop', help='ffmpeg crop=w:h:x:y')
    args = ap.parse_args()
    vf = []
    if args.crop:
        vf.append('crop=' + args.crop)
    vf.append(f'scale={args.width}:{args.height}:flags=area')
    raw = subprocess.run(['ffmpeg','-v','error','-i',args.png,'-vf',','.join(vf),
                          '-f','rawvideo','-pix_fmt','rgb24','-'], check=True,
                         capture_output=True).stdout
    w,h=args.width,args.height
    for y in range(h):
        print(''.join(classify(*raw[(y*w+x)*3:(y*w+x)*3+3]) for x in range(w)).rstrip())


if __name__ == '__main__':
    main()
