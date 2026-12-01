#!/usr/bin/env python3
"""Compare two sampler CSV files without conflating RSS and private memory."""

import csv
import math
import statistics
import sys
from pathlib import Path


LINUX_COLUMNS = {
    "timestamp", "elapsed_seconds", "pid", "rss_kb", "rss_peak_kb", "private_kb", "swap_kb"
}
WINDOWS_COLUMNS = {
    "timestamp_utc", "elapsed_seconds", "pid", "working_set_bytes",
    "peak_working_set_bytes", "private_bytes", "paged_bytes"
}


def read_rows(path: Path):
    with path.open(newline="", encoding="utf-8-sig") as handle:
        reader = csv.DictReader(handle)
        fieldnames = reader.fieldnames or []
        if len(fieldnames) != len(set(fieldnames)):
            raise ValueError(f"duplicate CSV columns in {path}")
        columns = set(fieldnames)
        if columns not in (LINUX_COLUMNS, WINDOWS_COLUMNS):
            raise ValueError(
                f"unsupported memory sampler schema in {path}: {sorted(columns)}")
        rows = list(reader)
        if any(None in row for row in rows):
            raise ValueError(f"CSV row has extra columns in {path}")
        if any(any(value is None for value in row.values()) for row in rows):
            raise ValueError(f"CSV row has missing columns in {path}")
    if not rows:
        raise ValueError(f"no samples in {path}")
    return rows


def number(row, name, *, allow_na=False):
    value = row.get(name)
    if value in (None, "") or (value == "NA" and not allow_na):
        raise ValueError(f"missing required numeric field {name}")
    if value == "NA":
        return None
    try:
        parsed = float(value)
    except ValueError as error:
        raise ValueError(f"invalid numeric field {name}: {value!r}") from error
    if not math.isfinite(parsed):
        raise ValueError(f"non-finite numeric field {name}: {value!r}")
    if parsed < 0:
        raise ValueError(f"negative numeric field {name}: {value!r}")
    return parsed


def summarize(label, path):
    rows = read_rows(Path(path))
    windows = "working_set_bytes" in rows[0]
    rss_name = "working_set_bytes" if windows else "rss_kb"
    peak_name = "peak_working_set_bytes" if windows else "rss_peak_kb"
    private_name = "private_bytes" if windows else "private_kb"
    auxiliary_name = "paged_bytes" if windows else "swap_kb"
    timestamp_name = "timestamp_utc" if windows else "timestamp"
    if any(not row.get(timestamp_name, "").strip() for row in rows):
        raise ValueError(f"samples in {path} contain an empty timestamp")
    pids = {row.get("pid") for row in rows}
    if None in pids or "" in pids or len(pids) != 1:
        raise ValueError(f"samples in {path} contain missing or mixed PIDs")
    try:
        pid = int(next(iter(pids)))
    except ValueError as error:
        raise ValueError(f"samples in {path} contain a non-integer PID") from error
    if pid <= 0:
        raise ValueError(f"samples in {path} contain a non-positive PID")
    elapsed = [number(row, "elapsed_seconds") for row in rows]
    if any(current < previous for previous, current in zip(elapsed, elapsed[1:])):
        raise ValueError(f"elapsed_seconds is not monotonic in {path}")
    rss = [number(row, rss_name) for row in rows]
    lifetime_peak = [number(row, peak_name) for row in rows]
    private = [number(row, private_name, allow_na=True) for row in rows]
    for row in rows:
        number(row, auxiliary_name)
    divisor = 1024 * 1024 if windows else 1024
    rss = [value / divisor for value in rss]
    lifetime_peak = [value / divisor for value in lifetime_peak]
    private = [value / divisor for value in private if value is not None]
    summary = {
        "label": label,
        "samples": len(rows),
        "elapsed_span": elapsed[-1] - elapsed[0],
        "valid_private_samples": len(private),
        "private_coverage_percent": 100.0 * len(private) / len(rows),
        "rss_peak": max(rss),
        "rss_median": statistics.median(rss),
        "lifetime_peak": max(lifetime_peak),
        "private_peak": max(private) if private else None,
        "private_median": statistics.median(private) if private else None,
    }
    return windows, len(rows), summary


def print_summary(summary):
    label = summary["label"]
    print(f"{label}: samples={summary['samples']} elapsed_span={summary['elapsed_span']:.3f}s "
          f"valid_private_samples={summary['valid_private_samples']} "
          f"private_coverage_percent={summary['private_coverage_percent']:.1f}")
    print(f"  rss_or_working_set_mb: sampled_peak={summary['rss_peak']:.1f} median={summary['rss_median']:.1f}")
    print(f"  os_lifetime_peak_mb: {summary['lifetime_peak']:.1f}")
    if summary["private_peak"] is not None:
        print(f"  private_mb: sampled_peak={summary['private_peak']:.1f} median={summary['private_median']:.1f}")


def compare(off_path, on_path):
    off_windows, off_samples, off_summary = summarize("off", off_path)
    on_windows, on_samples, on_summary = summarize("on", on_path)
    if off_windows != on_windows:
        raise ValueError("off/on samples use different units or sampler schemas")
    if off_samples != on_samples:
        raise ValueError("off/on samples have different row counts")
    if abs(off_summary["elapsed_span"] - on_summary["elapsed_span"]) > 2.0:
        raise ValueError("off/on samples have different elapsed-time spans")
    coverage_differs = (
        off_summary["valid_private_samples"] != on_summary["valid_private_samples"])
    if coverage_differs:
        print("warning: off/on private memory coverage differs; do not compare private statistics")
    print_summary(off_summary)
    print_summary(on_summary)



def main(argv=None):
    argv = sys.argv[1:] if argv is None else list(argv)
    if len(argv) != 2:
        print(f"usage: {sys.argv[0]} <off.csv> <on.csv>", file=sys.stderr)
        return 2
    try:
        compare(*argv)
    except (OSError, ValueError, csv.Error) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
