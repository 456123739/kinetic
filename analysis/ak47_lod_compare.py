#!/usr/bin/env python3
"""兼容入口：ak47 的 LOD 渲染对比。

真正的实现已经通用化到 gun_lod_compare.py（ak47 / hk416d / eos 附属包，
并包含连通域分析与 handAnchor 验算）。这里只做转发，避免两份减面规则各写一遍而走样。

    python3 ak47_lod_compare.py        # 等价于 python3 gun_lod_compare.py

只写入仓库根下的 analysis/ 目录。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from gun_lod_compare import main  # noqa: E402

if __name__ == "__main__":
    main()
