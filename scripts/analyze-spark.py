#!/usr/bin/env python3
"""Decode a spark sampler report and print self-time hotspots.

Spark's viewer stores sampler data as a protobuf blob (``application/x-spark-sampler``)
served by bytebin; the viewer decodes it in JavaScript. This script decodes the same blob
with the standard library so a report can be analysed offline / in CI:

    python scripts/analyze-spark.py --url https://spark.lucko.me/HLmTguReno --out report.md
    python scripts/analyze-spark.py --file profile.spark --top 40

Known limits of the wire format (reverse-engineered, stable across spark 1.10/2.x):

* field 1 = metadata message, field 2 = thread envelope, field 3 = repeated node messages;
* a node carries class name (3), method name (4), descriptor (7) and packed little-endian
  float64 self-times (8), one value per aggregation window;
* units are spark's internal sampling units, so only the ratios are meaningful here.

The script also warns when the dump only contains one thread or when spark was started with
``--only-ticks-over``, because such a report cannot describe average frame cost.
"""

from __future__ import annotations

import argparse
import collections
import json
import struct
import sys
import urllib.request
from dataclasses import dataclass
from pathlib import Path

BYTEBIN = "https://bytebin.lucko.me/{code}"
RAW_METADATA = "https://spark.lucko.me/{code}?raw=1"


# ---------------------------------------------------------------------------------------------
# Minimal protobuf reader


def _varint(buf: bytes, index: int) -> tuple[int, int]:
    shift = 0
    value = 0
    while True:
        byte = buf[index]
        index += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return value, index
        shift += 7
        if shift > 63:
            raise ValueError("varint too long")


def fields(buf: bytes) -> list[tuple[int, bytes | int]]:
    index = 0
    result: list[tuple[int, bytes | int]] = []
    while index < len(buf):
        key, index = _varint(buf, index)
        field, wire = key >> 3, key & 7
        if wire == 2:
            length, index = _varint(buf, index)
            result.append((field, buf[index:index + length]))
            index += length
        elif wire == 0:
            value, index = _varint(buf, index)
            result.append((field, value))
        elif wire == 5:
            result.append((field, buf[index:index + 4]))
            index += 4
        elif wire == 1:
            result.append((field, buf[index:index + 8]))
            index += 8
        else:
            break
    return result


# ---------------------------------------------------------------------------------------------
# Sampler model


@dataclass
class Node:
    klass: str
    method: str
    desc: str
    times: list[float]

    @property
    def self_time(self) -> float:
        return sum(self.times)


@dataclass
class Thread:
    name: str
    nodes: list[Node]

    @property
    def total(self) -> float:
        return sum(n.self_time for n in self.nodes)


@dataclass
class Report:
    threads: list[Thread]
    windows: int

    @property
    def nodes(self) -> list[Node]:
        return [n for t in self.threads for n in t.nodes]

    @property
    def thread_count(self) -> int:
        return len(self.threads)

    @property
    def total(self) -> float:
        return sum(t.total for t in self.threads)


def decode(raw: bytes) -> Report:
    top = fields(raw)
    envelopes = [payload for field, payload in top if field == 2 and isinstance(payload, bytes)]
    threads: list[Thread] = []
    for envelope in envelopes:
        name = ""
        nodes: list[Node] = []
        for field, payload in fields(envelope):
            if field == 1 and isinstance(payload, bytes):
                name = payload.decode("utf-8", "replace")
            if field != 3 or not isinstance(payload, bytes):
                continue
            klass = method = desc = ""
            times: list[float] = []
            for node_field, value in fields(payload):
                if node_field == 3 and isinstance(value, bytes):
                    klass = value.decode("utf-8", "replace")
                elif node_field == 4 and isinstance(value, bytes):
                    method = value.decode("utf-8", "replace")
                elif node_field == 7 and isinstance(value, bytes):
                    desc = value.decode("utf-8", "replace")
                elif node_field == 8 and isinstance(value, bytes) and len(value) % 8 == 0:
                    times = list(struct.unpack("<%dd" % (len(value) // 8), value))
            nodes.append(Node(klass, method, desc, times))
        threads.append(Thread(name or "?", nodes))
    windows = max((len(n.times) for t in threads for n in t.nodes), default=0)
    return Report(threads, windows)


USER_AGENT = "kinetic-spark-analyzer/1.0 (+https://github.com/)"


def fetch(url: str, timeout: float = 40) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.read()


def fetch_metadata(code: str) -> dict:
    try:
        return json.loads(fetch(RAW_METADATA.format(code=code), timeout=30)
                          .decode("utf-8")).get("metadata", {})
    except Exception:
        return {}


def package_of(klass: str) -> str:
    if "/" in klass:  # lambda / hidden classes: com.foo.Bar$$Lambda/0x... -> com.foo
        parts = klass.split("$$")[0].split(".")
    else:
        parts = klass.split(".")
    if len(parts) >= 3:
        return ".".join(parts[:3])
    return ".".join(parts)


def build_report(report: Report, metadata: dict, top: int, prefixes: list[str]) -> str:
    total = report.total or 1.0
    lines: list[str] = []
    add = lines.append

    add("# spark 采样报告分析")
    add("")
    platform = (metadata.get("platform") or {}).get("name", "?")
    version = (metadata.get("platform") or {}).get("version", "?")
    mc = (metadata.get("platform") or {}).get("minecraftVersion", "?")
    add(f"- 平台：{platform} {version} / MC {mc}")
    start, end = metadata.get("startTime"), metadata.get("endTime")
    if start and end:
        add(f"- 采样时长：{(end - start) / 1000:.1f}s，采样间隔 "
            f"{(metadata.get('interval') or 0) / 1000:.1f}ms")
    add(f"- 线程数：**{report.thread_count}**，聚合窗口：{report.windows}，节点：{len(report.nodes)}")
    busiest = sorted(report.threads, key=lambda t: t.total, reverse=True)[:3]
    if busiest and report.total:
        summary = "，".join(f"{t.name} {t.total / report.total * 100:.0f}%" for t in busiest)
        add(f"- 最忙线程：{summary}")
    aggregator = metadata.get("dataAggregator") or {}
    threshold = aggregator.get("tickLengthThreshold")
    ticks = aggregator.get("numberOfIncludedTicks")
    if threshold:
        add(f"- ⚠ 聚合器：只统计超过 **{threshold / 1000:.0f}ms** 的 tick，共 {ticks} 个；"
            "这不是平均帧/平均 tick 采样。")
    stats = (metadata.get("platformStatistics") or {})
    tps = stats.get("tps") or {}
    mspt = stats.get("mspt") or {}
    if tps:
        add(f"- TPS：1m {tps.get('last1m', 0):.2f} / 5m {tps.get('last5m', 0):.2f} / "
            f"15m {tps.get('last15m', 0):.2f}")
    if mspt.get("last5m"):
        last = mspt["last5m"]
        add(f"- MSPT（5m）：均值 {last.get('mean', 0):.2f} / p95 {last.get('percentile95', 0):.2f} / "
            f"最大 {last.get('max', 0):.2f}")
    memory = (stats.get("memory") or {}).get("heap") or {}
    if memory:
        add(f"- 堆：used {memory.get('used', 0) / 2**30:.2f} GiB / "
            f"committed {memory.get('committed', 0) / 2**30:.2f} GiB")
    system = (metadata.get("systemStatistics") or {})
    cpu = (system.get("cpu") or {})
    if cpu.get("modelName"):
        add(f"- CPU：{cpu['modelName']}（{cpu.get('threads', '?')} 线程）")
    sysmem = ((system.get("memory") or {}).get("physical") or {})
    swap = ((system.get("memory") or {}).get("swap") or {})
    if sysmem:
        add(f"- 物理内存：used {sysmem.get('used', 0) / 2**30:.1f} GiB / "
            f"total {sysmem.get('total', 0) / 2**30:.1f} GiB")
    if swap and swap.get("used"):
        add(f"- **Swap：used {swap['used'] / 2**30:.1f} GiB / total "
            f"{swap.get('total', 0) / 2**30:.1f} GiB**")
    if report.thread_count <= 1:
        add("- ⚠ 只有 1 个线程：该报告只能说明这个线程，不能代表渲染/客户端帧耗时。")
    add("")

    for thread in sorted(report.threads, key=lambda t: t.total, reverse=True)[:4]:
        thread_total = thread.total or 1.0
        if thread_total <= 0:
            continue
        add(f"## 热点：{thread.name}（占全局 {thread.total / total * 100:.1f}%）")
        add("")
        add("| # | 占本线程 | 类.方法 |")
        add("| ---: | ---: | --- |")
        ranked_thread = sorted((n for n in thread.nodes if n.self_time > 0),
                               key=lambda n: n.self_time, reverse=True)
        for index, node in enumerate(ranked_thread[:top], start=1):
            add(f"| {index} | {node.self_time / thread_total * 100:.1f}% | "
                f"`{node.klass}.{node.method}` |")
        add("")

    add("## 全局热点（self time）")
    add("")
    add("| # | 占比 | 类.方法 |")
    add("| ---: | ---: | --- |")
    ranked = sorted((n for n in report.nodes if n.self_time > 0),
                    key=lambda n: n.self_time, reverse=True)
    for index, node in enumerate(ranked[:top], start=1):
        share = node.self_time / total * 100
        add(f"| {index} | {share:.1f}% | `{node.klass}.{node.method}` |")
    add("")

    add("## 按包聚合")
    add("")
    grouped: dict[str, float] = collections.defaultdict(float)
    for node in ranked:
        grouped[package_of(node.klass)] += node.self_time
    add("| 包 | 占比 |")
    add("| --- | ---: |")
    for package, value in sorted(grouped.items(), key=lambda kv: kv[1], reverse=True)[:20]:
        add(f"| `{package}` | {value / total * 100:.1f}% |")
    add("")

    add("## 指定前缀")
    add("")
    add("| 前缀 | 节点数 | 占比 |")
    add("| --- | ---: | ---: |")
    for prefix in prefixes:
        matched = [n for n in ranked if n.klass.startswith(prefix)]
        add(f"| `{prefix}` | {len(matched)} | "
            f"{sum(n.self_time for n in matched) / total * 100:.2f}% |")
    add("")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--url", help="spark 报告链接，如 https://spark.lucko.me/XXXX")
    source.add_argument("--file", help="本地 .spark（bytebin 原始 protobuf）文件")
    parser.add_argument("--out", help="写出 Markdown 报告；省略则打印到标准输出")
    parser.add_argument("--top", type=int, default=30, help="热点条数")
    parser.add_argument("--prefix", action="append", default=None,
                        help="额外关注的前缀，可多次；默认 com.kinetic")
    args = parser.parse_args(argv)

    prefixes = args.prefix or ["com.kinetic"]
    metadata: dict = {}
    if args.url:
        code = args.url.rstrip("/").rsplit("/", 1)[-1].split("?")[0]
        raw = fetch(BYTEBIN.format(code=code))
        metadata = fetch_metadata(code)
    else:
        raw = Path(args.file).read_bytes()

    report = decode(raw)
    if not report.nodes:
        print("未解析到任何节点：确认这是 sampler（不是 heap）报告。", file=sys.stderr)
        return 1
    text = build_report(report, metadata, args.top, prefixes)
    if args.out:
        Path(args.out).write_text(text, encoding="utf-8")
        print(f"wrote {args.out}")
    else:
        print(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
