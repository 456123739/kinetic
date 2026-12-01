#!/usr/bin/env python3
"""Startup memory / attribution profiler for a Java game process (Minecraft).

Why this exists: total RSS alone cannot answer "did the mod make startup heavier?".
This tool samples OS memory and the JVM heap for a running game, marks the startup plateau,
and finishes with a class histogram so the report can say how much of the live heap belongs
to which package (``com.kinetic`` in particular).

Typical use on Windows + GraalVM 25 (start it *before* the game, pick the process yourself):

    python scripts/profile-java-memory.py --manual --out evidence/startup-on

It lists every ``java.exe`` / ``javaw.exe`` ("Java(TM) SE Binary" in Task Manager) with PID,
image, whether that JVM's own ``jcmd`` was found, and the command line; type the index or PID.
Then it waits one Enter to start sampling (so you can reach the main menu first) and one more
Enter to stop. Automation: ``--pid <pid> --auto-start --no-enter --stop-file <file>``.

``--manual`` is not required: without it the tool waits up to ``--timeout`` seconds for a
process whose command line looks like Minecraft/Forge, and falls back to the same menu.

Outputs:

    <out>/memory-samples.csv    raw timeline (OS + JVM heap)
    <out>/report.md             human-readable analysis
    <out>/report.json           machine-readable summary
    <out>/startup.jfr           only with --jfr

Only the Python standard library is used. Java introspection needs ``jcmd`` from the *same*
JDK as the game (GraalVM ships one next to ``java.exe``); without it the OS half still works
and the report says which parts were skipped.
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import platform
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
from dataclasses import dataclass, field, asdict
from datetime import datetime, timezone
from pathlib import Path

IS_WINDOWS = os.name == "nt"
DEFAULT_MATCH = ("minecraft", "BootstrapLauncher", "--gameDir", "net.minecraft.client")

# ---------------------------------------------------------------------------------------------
# Data model


@dataclass
class OsSample:
    timestamp: str
    elapsed_seconds: float
    pid: int
    rss_bytes: int
    peak_rss_bytes: int
    private_bytes: int
    swap_bytes: int = 0
    threads: int = 0


@dataclass
class JvmSample:
    elapsed_seconds: float
    heap_used_bytes: int = 0
    heap_committed_bytes: int = 0
    heap_max_bytes: int = 0
    jvm_version: str = ""
    cores: int = 0
    memory: dict = field(default_factory=dict)
    audit: list = field(default_factory=list)
    metaspace_used_bytes: int = 0
    metaspace_committed_bytes: int = 0
    class_space_used_bytes: int = 0
    code_cache_used_bytes: int = 0
    code_cache_known: bool = False

    def any(self) -> bool:
        return bool(self.heap_used_bytes or self.heap_committed_bytes or self.metaspace_used_bytes)


@dataclass
class Sample:
    os: OsSample
    jvm: JvmSample | None = None


@dataclass
class HistogramEntry:
    instances: int
    bytes_: int
    klass: str
    module: str = ""


@dataclass
class Run:
    pid: int
    command_line: str
    started_at: float
    java_home: str = ""
    jvm_flags: str = ""
    heap_max_bytes: int = 0
    jvm_version: str = ""
    cores: int = 0
    memory: dict = field(default_factory=dict)
    audit: list = field(default_factory=list)
    samples: list[Sample] = field(default_factory=list)
    histogram: list[HistogramEntry] = field(default_factory=list)
    histogram_reason: str = ""
    notes: list[str] = field(default_factory=list)


# ---------------------------------------------------------------------------------------------
# Java tool discovery


def _candidate_java_homes() -> list[Path]:
    homes: list[Path] = []
    for name in ("JAVA_HOME", "JDK_HOME"):
        value = os.environ.get(name)
        if value:
            homes.append(Path(value))
    if IS_WINDOWS:
        roots = [Path(r"C:\Program Files\Java"), Path(r"C:\Program Files\Eclipse Adoptium"),
                 Path(r"C:\Program Files\Microsoft"), Path(r"C:\Program Files\Zulu"),
                 Path(r"C:\Program Files\BellSoft"), Path(r"C:\Program Files\Amazon Corretto")]
        local = os.environ.get("LOCALAPPDATA")
        if local:
            roots.append(Path(local) / "Programs")
    else:
        roots = [Path("/usr/lib/jvm"), Path("/opt/java"), Path("/usr/local/openjdk")]
    for root in roots:
        try:
            homes.extend(sorted(p for p in root.iterdir() if p.is_dir()))
        except OSError:
            continue
    return homes


def find_tool(name: str) -> str | None:
    found = shutil.which(name)
    if found:
        return found
    exe = f"{name}.exe" if IS_WINDOWS else name
    for home in _candidate_java_homes():
        candidate = home / "bin" / exe
        if candidate.is_file():
            return str(candidate)
    return None


def run_tool(tool: str, *args: str, timeout: float = 10.0) -> str | None:
    try:
        result = subprocess.run([tool, *args], capture_output=True, text=True,
                                timeout=timeout, errors="replace")
    except (OSError, subprocess.SubprocessError):
        return None
    if result.returncode != 0:
        return None
    return result.stdout


# ---------------------------------------------------------------------------------------------
# Process discovery


def list_java_pids(jps: str | None) -> list[int]:
    """Union of `jps` and the OS process list.

    `jps` only sees JVMs of the *same* JDK family it was started from; a GraalVM 25 game
    launched next to a JDK 17 install is invisible to that jps. The OS scan is therefore
    always merged in, never used only as a fallback.
    """
    pids: set[int] = set()
    if jps:
        output = run_tool(jps, "-q", timeout=8)
        if output:
            for line in output.splitlines():
                line = line.strip()
                if line.isdigit():
                    pids.add(int(line))
    if IS_WINDOWS:
        output = subprocess.run(["tasklist", "/fo", "csv", "/nh"],
                                capture_output=True, text=True, errors="replace").stdout
        for line in output.splitlines():
            parts = [p.strip('"') for p in line.split('","')]
            if len(parts) >= 2 and parts[0].lower() in ("java.exe", "javaw.exe"):
                try:
                    pids.add(int(parts[1]))
                except ValueError:
                    pass
        return sorted(pids)
    else:
        for entry in Path("/proc").iterdir():
            if entry.name.isdigit() and (entry / "cmdline").exists():
                try:
                    cmd = (entry / "cmdline").read_bytes().replace(b"\x00", b" ").decode(
                        "utf-8", "replace")
                except OSError:
                    continue
                if "java" in cmd:
                    pids.add(int(entry.name))
    return sorted(pids)


def process_image_path(pid: int) -> str:
    """Full executable path of a process (used to find the *same* JDK's jcmd)."""
    if not IS_WINDOWS:
        try:
            return os.readlink(f"/proc/{pid}/exe")
        except OSError:
            return ""
    import ctypes
    from ctypes import wintypes

    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.OpenProcess.restype = wintypes.HANDLE
    kernel32.QueryFullProcessImageNameW.argtypes = [
        wintypes.HANDLE, wintypes.DWORD, wintypes.LPWSTR, ctypes.POINTER(wintypes.DWORD)]
    kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    handle = kernel32.OpenProcess(0x1000, False, pid)
    if not handle:
        return ""
    try:
        size = wintypes.DWORD(32768)
        buffer = ctypes.create_unicode_buffer(size.value)
        if not kernel32.QueryFullProcessImageNameW(handle, 0, buffer, ctypes.byref(size)):
            return ""
        return buffer.value
    finally:
        kernel32.CloseHandle(handle)


def jcmd_next_to(image_path: str) -> str | None:
    """GraalVM/JDK launchers usually ship jcmd beside java.exe; prefer that over PATH."""
    if not image_path:
        return None
    folder = Path(image_path).parent
    for name in ("jcmd.exe", "jcmd"):
        candidate = folder / name
        if candidate.is_file():
            return str(candidate)
    return None


def java_pid_candidates(jps: str | None) -> list[dict]:
    """[{pid, image, cmdline, jcmd}] for every Java-looking process."""
    seen: list[dict] = []
    for pid in list_java_pids(jps):
        if pid == os.getpid():
            continue
        image = process_image_path(pid)
        jcmd = jcmd_next_to(image) or find_tool("jcmd")
        seen.append({
            "pid": pid,
            "image": image or "?",
            "cmdline": command_line_of(jcmd, pid),
            "jcmd": jcmd,
        })
    return seen


def command_line_of(jcmd: str | None, pid: int) -> str:
    if jcmd:
        output = run_tool(jcmd, str(pid), "VM.command_line", timeout=8)
        if output:
            for line in output.splitlines():
                if line.startswith("Command line:"):
                    return line.split(":", 1)[1].strip()
    if not IS_WINDOWS:
        try:
            return (Path("/proc") / str(pid) / "cmdline").read_bytes().replace(
                b"\x00", b" ").decode("utf-8", "replace").strip()
        except OSError:
            return ""
    return ""


def looks_like_game(candidate: dict, patterns: tuple[str, ...]) -> bool:
    haystack = (candidate["cmdline"] + " " + candidate["image"]).lower()
    return any(pattern.lower() in haystack for pattern in patterns)


def describe_candidate(candidate: dict, index: int) -> str:
    image = Path(candidate["image"]).name if candidate["image"] != "?" else "?"
    has_jcmd = "jcmd" if candidate["jcmd"] else "no-jcmd"
    command = candidate["cmdline"] or "(command line unavailable)"
    return f"  [{index}] pid={candidate['pid']:<7} {image:<12} {has_jcmd:<8} {command[:110]}"


def parse_selection(text: str, candidates: list[dict]) -> int | None:
    """Accept a 1-based list index, a raw PID, or blank (= rescan)."""
    text = text.strip()
    if not text:
        return None
    if text.isdigit():
        value = int(text)
        if 1 <= value <= len(candidates):
            return candidates[value - 1]["pid"]
        if any(candidate["pid"] == value for candidate in candidates):
            return value
    return None


def ask_for_process(candidates: list[dict], patterns: tuple[str, ...]) -> tuple[int, dict]:
    print("\n检测到以下 Java 进程（GraalVM 的启动器通常显示为 java.exe / javaw.exe）：")
    for index, candidate in enumerate(candidates, start=1):
        mark = "*" if looks_like_game(candidate, patterns) else " "
        print(f"{mark}{describe_candidate(candidate, index)}")
    print("\n输入序号或 PID 后回车；直接回车重新扫描；输入 q 退出。")
    while True:
        try:
            choice = input("选择进程> ").strip()
        except EOFError:
            raise SystemExit("没有可读的输入，已取消；可改用 --pid。")
        if choice.lower() in ("q", "quit", "exit"):
            raise SystemExit("已取消。")
        pid = parse_selection(choice, candidates)
        if pid is not None:
            for candidate in candidates:
                if candidate["pid"] == pid:
                    return pid, candidate
        candidates = java_pid_candidates(find_tool("jps"))
        if not candidates:
            print("仍然没有 Java 进程；请先启动游戏，再回车重试。")
        else:
            print("已重新扫描：")
            for index, candidate in enumerate(candidates, start=1):
                print(describe_candidate(candidate, index))


def wait_for_process(jcmd: str | None, jps: str | None, patterns: tuple[str, ...],
                     timeout: float, poll: float = 1.0) -> tuple[int, str]:
    deadline = time.time() + timeout
    blind_polls = 0
    while time.time() < deadline:
        candidates = [pid for pid in list_java_pids(jps) if pid != os.getpid()]
        readable = 0
        for pid in candidates:
            image = process_image_path(pid)
            local_jcmd = jcmd_next_to(image) or jcmd
            cmd = command_line_of(local_jcmd, pid)
            if not cmd:
                continue
            readable += 1
            if any(pattern.lower() in cmd.lower() for pattern in patterns):
                return pid, cmd
        if candidates and readable == 0:
            # Java 进程在，但一个命令行都读不到（缺 jcmd / 版本不匹配）：继续等也不会匹配。
            blind_polls += 1
            if blind_polls >= 3:
                raise TimeoutError(
                    f"找到 {len(candidates)} 个 Java 进程，但读不到命令行，无法自动判断哪个是游戏")
        else:
            blind_polls = 0
        time.sleep(poll)
    raise TimeoutError(
        "no matching Java process appeared within %.0fs (patterns: %s)"
        % (timeout, ", ".join(patterns)))


# ---------------------------------------------------------------------------------------------
# OS memory readers


class WindowsReader:
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    PROCESS_VM_READ = 0x0010

    def __init__(self) -> None:
        import ctypes
        from ctypes import wintypes

        class PROCESS_MEMORY_COUNTERS_EX(ctypes.Structure):
            _fields_ = [
                ("cb", wintypes.DWORD),
                ("PageFaultCount", wintypes.DWORD),
                ("PeakWorkingSetSize", ctypes.c_size_t),
                ("WorkingSetSize", ctypes.c_size_t),
                ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
                ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                ("PagefileUsage", ctypes.c_size_t),
                ("PeakPagefileUsage", ctypes.c_size_t),
                ("PrivateUsage", ctypes.c_size_t),
            ]

        self._ctypes = ctypes
        self._counters = PROCESS_MEMORY_COUNTERS_EX
        self._kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        self._psapi = ctypes.WinDLL("psapi", use_last_error=True)
        self._kernel32.OpenProcess.restype = wintypes.HANDLE
        self._kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
        self._psapi.GetProcessMemoryInfo.argtypes = [
            wintypes.HANDLE, ctypes.POINTER(PROCESS_MEMORY_COUNTERS_EX), wintypes.DWORD]
        self._handle = None
        self._pid = 0

    def sample(self, pid: int) -> tuple[int, int, int, int, int]:
        ctypes = self._ctypes
        if self._handle is None or self._pid != pid:
            self.close()
            self._handle = self._kernel32.OpenProcess(
                self.PROCESS_QUERY_LIMITED_INFORMATION | self.PROCESS_VM_READ, False, pid)
            if not self._handle:
                raise ProcessLookupError(f"OpenProcess failed for {pid}")
            self._pid = pid
        counters = self._counters()
        counters.cb = ctypes.sizeof(counters)
        if not self._psapi.GetProcessMemoryInfo(
                self._handle, ctypes.byref(counters), counters.cb):
            raise OSError(ctypes.get_last_error(), "GetProcessMemoryInfo failed")
        return (counters.WorkingSetSize, counters.PeakWorkingSetSize,
                counters.PrivateUsage, counters.PagefileUsage, 0)

    def close(self) -> None:
        if self._handle:
            self._kernel32.CloseHandle(self._handle)
            self._handle = None
            self._pid = 0


class PosixReader:
    def __init__(self) -> None:
        self._pid = 0

    def sample(self, pid: int) -> tuple[int, int, int, int, int]:
        status = Path(f"/proc/{pid}/status").read_text(encoding="utf-8", errors="replace")
        values: dict[str, int] = {}
        for line in status.splitlines():
            key, _, rest = line.partition(":")
            if key in ("VmRSS", "VmHWM", "VmSwap", "Threads"):
                values[key] = int(rest.split()[0])
        private = 0
        try:
            rollup = Path(f"/proc/{pid}/smaps_rollup").read_text(
                encoding="utf-8", errors="replace")
            for line in rollup.splitlines():
                if line.startswith("Private_Clean:") or line.startswith("Private_Dirty:"):
                    private += int(line.split()[1]) * 1024
        except OSError:
            private = values.get("VmRSS", 0) * 1024
        return (values.get("VmRSS", 0) * 1024, values.get("VmHWM", 0) * 1024,
                private, values.get("VmSwap", 0) * 1024, values.get("Threads", 0))

    def close(self) -> None:
        pass


def system_memory() -> dict:
    """Physical / commit (swap) totals so the report can flag swapping."""
    info = {"total": 0, "available": 0, "commit_total": 0, "commit_available": 0}
    if IS_WINDOWS:
        import ctypes
        from ctypes import wintypes

        class MEMORYSTATUSEX(ctypes.Structure):
            _fields_ = [("dwLength", wintypes.DWORD), ("dwMemoryLoad", wintypes.DWORD),
                        ("ullTotalPhys", ctypes.c_ulonglong),
                        ("ullAvailPhys", ctypes.c_ulonglong),
                        ("ullTotalPageFile", ctypes.c_ulonglong),
                        ("ullAvailPageFile", ctypes.c_ulonglong),
                        ("ullTotalVirtual", ctypes.c_ulonglong),
                        ("ullAvailVirtual", ctypes.c_ulonglong),
                        ("ullAvailExtendedVirtual", ctypes.c_ulonglong)]

        status = MEMORYSTATUSEX()
        status.dwLength = ctypes.sizeof(status)
        if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status)):
            info = {"total": status.ullTotalPhys, "available": status.ullAvailPhys,
                    "commit_total": status.ullTotalPageFile,
                    "commit_available": status.ullAvailPageFile}
        return info
    try:
        values = {}
        for line in Path("/proc/meminfo").read_text(encoding="utf-8").splitlines():
            key, _, rest = line.partition(":")
            values[key] = int(rest.split()[0]) * 1024
        info = {"total": values.get("MemTotal", 0),
                "available": values.get("MemAvailable", 0),
                "commit_total": values.get("SwapTotal", 0) + values.get("MemTotal", 0),
                "commit_available": values.get("SwapFree", 0) + values.get("MemAvailable", 0)}
    except OSError:
        pass
    return info


def os_reader():
    return WindowsReader() if IS_WINDOWS else PosixReader()


# ---------------------------------------------------------------------------------------------
# JVM probes


KB = 1024


UNIT_SCALE = {"": 1, "K": KB, "M": KB * 1024, "G": KB * 1024 * 1024}


def parse_kb(text: str) -> int:
    match = re.search(r"(\d+)\s*([KMG]?)", text)
    return int(match.group(1)) * UNIT_SCALE[match.group(2)] if match else 0


def parse_heap_info(text: str) -> JvmSample:
    """Parse ``jcmd GC.heap_info`` for heap, metaspace, class space and code cache."""
    sample = JvmSample(elapsed_seconds=0.0)
    for line in text.splitlines():
        stripped = line.strip()
        # ZGC (GraalVM 25 / JDK 21+): "ZHeap used 6457M, capacity 8192M, max capacity 8192M"
        zgc = re.match(r"ZHeap\s+used\s+(\d+)([KMG]?),\s*capacity\s+(\d+)([KMG]?)", stripped)
        if zgc:
            sample.heap_used_bytes = int(zgc.group(1)) * UNIT_SCALE[zgc.group(2)]
            sample.heap_committed_bytes = int(zgc.group(3)) * UNIT_SCALE[zgc.group(4)]
            maximum = re.search(r"max capacity\s+(\d+)([KMG]?)", stripped)
            if maximum:
                sample.heap_max_bytes = int(maximum.group(1)) * UNIT_SCALE[maximum.group(2)]
            continue
        if "heap" in stripped and "total" in stripped and "used" in stripped:
            total = re.search(r"total\s+(\d+)([KMG]?)", stripped)
            used = re.search(r"used\s+(\d+)([KMG]?)", stripped)
            if total:
                sample.heap_committed_bytes += int(total.group(1)) * UNIT_SCALE[total.group(2)]
            if used:
                sample.heap_used_bytes += int(used.group(1)) * UNIT_SCALE[used.group(2)]
        elif stripped.startswith(("PSYoungGen", "ParOldGen", "eden", "from", "to")) and "used" in stripped:
            used = re.search(r"used\s+(\d+)([KMG]?)", stripped)
            if used:
                sample.heap_used_bytes += int(used.group(1)) * UNIT_SCALE[used.group(2)]
        m = re.match(r"Metaspace\s+used\s+(\d+)([KMG]?),\s+committed\s+(\d+)([KMG]?)", stripped)
        if m:
            sample.metaspace_used_bytes = int(m.group(1)) * UNIT_SCALE[m.group(2)]
            sample.metaspace_committed_bytes = int(m.group(3)) * UNIT_SCALE[m.group(4)]
        m = re.match(r"class space\s+used\s+(\d+)([KMG]?),\s+committed\s+(\d+)([KMG]?)", stripped)
        if m:
            sample.class_space_used_bytes = int(m.group(1)) * UNIT_SCALE[m.group(2)]
        m = re.match(r"(?:CodeHeap|code cache).*?used\s+(\d+)([KMG]?)", stripped)
        if m:
            sample.code_cache_used_bytes += int(m.group(1)) * UNIT_SCALE[m.group(2)]
            sample.code_cache_known = True
        m = re.search(r"max(?:imum)?\s+(?:capacity\s+)?(\d+)([KMG]?)", stripped)
        if m and "heap" in stripped.lower():
            sample.heap_max_bytes = int(m.group(1)) * UNIT_SCALE[m.group(2)]
    return sample


HIST_LINE = re.compile(r"^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)(?:\s+\(([^)]*)\))?\s*$")


def parse_histogram(text: str) -> list[HistogramEntry]:
    entries: list[HistogramEntry] = []
    for line in text.splitlines():
        match = HIST_LINE.match(line)
        if not match:
            continue
        entries.append(HistogramEntry(int(match.group(1)), int(match.group(2)),
                                      match.group(3), match.group(4) or ""))
    entries.sort(key=lambda e: e.bytes_, reverse=True)
    return entries


def aggregate(entries: list[HistogramEntry], prefixes: list[str]) -> list[tuple[str, int, int]]:
    """(label, instances, bytes) for each prefix, including all sub-packages."""
    result = []
    for prefix in prefixes:
        instances = sum(e.instances for e in entries if e.klass.startswith(prefix))
        bytes_ = sum(e.bytes_ for e in entries if e.klass.startswith(prefix))
        if instances or bytes_:
            result.append((prefix, instances, bytes_))
    return sorted(result, key=lambda item: item[2], reverse=True)


# ---------------------------------------------------------------------------------------------
# Sampling / analysis


def human_bytes(value: float) -> str:
    for unit in ("B", "KiB", "MiB", "GiB"):
        if abs(value) < 1024 or unit == "GiB":
            return f"{value:.1f} {unit}" if unit != "B" else f"{int(value)} B"
        value /= 1024
    return f"{value:.1f} GiB"


def plateau_index(samples: list[Sample], threshold_bytes: int,
                  min_flat_samples: int = 3) -> int | None:
    """First sample followed by a flat stretch of at least ``min_flat_samples`` samples.

    The final sample of a still-growing run trivially "plateaus" (nothing follows it), so a
    minimum flat span keeps the reported startup end honest.
    """
    if len(samples) < min_flat_samples:
        return None
    rss = [s.os.rss_bytes for s in samples]
    for i in range(len(rss) - min_flat_samples + 1):
        if max(rss[i:]) - rss[i] <= threshold_bytes:
            return i
    return None


def growth_windows(samples: list[Sample], window_seconds: float) -> list[tuple[float, float, int]]:
    """(start elapsed, end elapsed, bytes grown) for consecutive windows."""
    out = []
    if not samples:
        return out
    start = samples[0]
    for sample in samples:
        if sample.os.elapsed_seconds - start.os.elapsed_seconds >= window_seconds:
            out.append((start.os.elapsed_seconds, sample.os.elapsed_seconds,
                        sample.os.rss_bytes - start.os.rss_bytes))
            start = sample
    return out


def summarize(run: Run, threshold_bytes: int) -> dict:
    samples = run.samples
    if not samples:
        raise ValueError("no samples collected")
    first, last = samples[0], samples[-1]
    peak = max(samples, key=lambda s: s.os.rss_bytes)
    jvm = [s.jvm for s in samples if s.jvm and s.jvm.any()]
    heap_peak = max((j.heap_used_bytes for j in jvm), default=0)
    plateau = plateau_index(samples, threshold_bytes)
    return {
        "pid": run.pid,
        "duration_seconds": last.os.elapsed_seconds,
        "samples": len(samples),
        "first_rss": first.os.rss_bytes,
        "peak_rss": peak.os.rss_bytes,
        "peak_at_seconds": peak.os.elapsed_seconds,
        "last_rss": last.os.rss_bytes,
        "delta_rss": last.os.rss_bytes - first.os.rss_bytes,
        "private_first": first.os.private_bytes,
        "private_last": last.os.private_bytes,
        "heap_peak": heap_peak,
        "heap_last": jvm[-1].heap_used_bytes if jvm else 0,
        "heap_committed_last": jvm[-1].heap_committed_bytes if jvm else 0,
        "metaspace_last": jvm[-1].metaspace_used_bytes if jvm else 0,
        "plateau_seconds": samples[plateau].os.elapsed_seconds if plateau is not None else None,
        "jvm_samples": len(jvm),
    }


# ---------------------------------------------------------------------------------------------
# JVM configuration audit


def flag_enabled(flags: str, name: str) -> bool:
    """True for both `-XX:+Name` (VM.flags) and `bool Name = true` (VM.flags -all)."""
    return (re.search(r"\+" + re.escape(name) + r"\b", flags) is not None
            or re.search(re.escape(name) + r"\s*=\s*true", flags) is not None)


def audit_jvm(flags: str, heap_max: int, cores: int, memory: dict) -> list[tuple[str, str]]:
    """Evidence-based advice, not measured gains: each entry quotes the flag it reacts to."""
    findings: list[tuple[str, str]] = []
    pre_touch = flag_enabled(flags, "AlwaysPreTouch")
    zgc = flag_enabled(flags, "UseZGC") or flag_enabled(flags, "UseZGCGenerational")
    jvmci = flag_enabled(flags, "UseJVMCICompiler") or flag_enabled(flags, "EnableJVMCI")
    code_cache = re.search(r"ReservedCodeCacheSize\s*=\s*(\d+)", flags)

    if pre_touch and heap_max >= 2 * 1024 ** 3:
        findings.append((
            "警告",
            f"`-XX:+AlwaysPreTouch` 在启动时逐页触碰整个堆（上限 {heap_max / 2**30:.1f} GiB）："
            "RSS 从第一秒就接近堆上限，启动时间也要为这几 GiB 付费。"
            "若目标是启动速度与常驻内存，先去掉它再用本脚本复测平台期。"))
    if zgc and cores <= 4:
        findings.append((
            "建议",
            f"`-XX:+UseZGC` + {cores} 线程 CPU：ZGC 的并发线程数受核数限制，在 4 核上"
            "吞吐与启动都不占优；同样堆大小下 G1 通常更稳（需实测对比）。"))
    if jvmci:
        findings.append((
            "建议",
            "`-XX:+UseJVMCICompiler`（Graal JIT）编译质量高但预热更慢；"
            "若在意启动耗时而非长时间峰值性能，可去掉后对比平台期时间。"))
    if heap_max and memory.get("total") and heap_max > memory["total"] * 0.5:
        findings.append((
            "警告",
            f"堆上限 {heap_max / 2**30:.1f} GiB 超过物理内存 {memory['total'] / 2**30:.1f} GiB 的一半，"
            "存活集一涨就会触发换页；叠加 `AlwaysPreTouch` 时尤其明显。"))
    commit_available = memory.get("commit_available") or 0
    if commit_available and commit_available < 2 * 1024 ** 3:
        findings.append((
            "警告",
            f"提交可用量只剩 {commit_available / 2**30:.1f} GiB：继续分配就会走页面文件，"
            "表现为启动卡顿与 MSPT 尖刺，而不是某一帧的代码问题。"))
    if code_cache and pre_touch:
        reserved = int(code_cache.group(1))
        if reserved >= 256 * 1024 ** 2:
            findings.append((
                "建议",
                f"`-XX:ReservedCodeCacheSize={reserved // 2**20}M` 叠加 `AlwaysPreTouch` 也会被预先触碰；"
                "没有超长 JIT 负载时 128–192M 通常足够（需实测）。"))
    return findings


# ---------------------------------------------------------------------------------------------
# Report


def format_report(run: Run, summary: dict, prefixes: list[str], threshold_bytes: int) -> str:
    lines: list[str] = []
    add = lines.append
    add("# 启动内存与归因报告")
    add("")
    add(f"- 生成时间：{datetime.now(timezone.utc).astimezone().isoformat(timespec='seconds')}")
    add(f"- 平台：{platform.platform()}")
    add(f"- PID：{run.pid}")
    add(f"- 采样：{summary['samples']} 次，跨度 {summary['duration_seconds']:.1f}s")
    if run.java_home:
        add(f"- JDK：`{run.java_home}`")
    add(f"- 命令行：`{run.command_line[:300]}`")
    add("")

    add("## 0. 运行环境与 JVM 体检")
    add("")
    add("| 项 | 值 |")
    add("| --- | --- |")
    add(f"| CPU 线程 | {run.cores or '?'} |")
    if run.memory.get("total"):
        add(f"| 物理内存 | {human_bytes(run.memory['total'])}，可用 "
            f"{human_bytes(run.memory.get('available', 0))} |")
        commit_total = run.memory.get("commit_total", 0)
        commit_available = run.memory.get("commit_available", 0)
        if commit_total:
            add(f"| 提交上限 / 可用 | {human_bytes(commit_total)} / {human_bytes(commit_available)} |")
    if run.heap_max_bytes:
        add(f"| 堆上限 | {human_bytes(run.heap_max_bytes)} |")
    if run.jvm_version:
        add(f"| JVM | `{run.jvm_version[:140]}` |")
    add("")
    if run.audit:
        add("体检发现（**建议**，不是实测收益；改完请用同一脚本复测平台期与峰值）：")
        add("")
        for level, text in run.audit:
            add(f"- **{level}**：{text}")
        add("")
    else:
        add("未发现需要提示的 JVM 配置问题（或未取到 `VM.flags`）。")
        add("")

    add("## 1. 总体")
    add("")
    add("| 指标 | 起始 | 峰值 | 结束 |")
    add("| --- | ---: | ---: | ---: |")
    add(f"| RSS / Working set | {human_bytes(summary['first_rss'])} | "
        f"{human_bytes(summary['peak_rss'])} | {human_bytes(summary['last_rss'])} |")
    add(f"| Private | {human_bytes(summary['private_first'])} | — | "
        f"{human_bytes(summary['private_last'])} |")
    if summary["jvm_samples"]:
        add(f"| Java heap used | — | {human_bytes(summary['heap_peak'])} | "
            f"{human_bytes(summary['heap_last'])} |")
        add(f"| Metaspace | — | — | {human_bytes(summary['metaspace_last'])} |")
    add("")
    if summary["plateau_seconds"] is not None:
        add(f"- **启动平台期**：约 {summary['plateau_seconds']:.1f}s 之后 RSS 增长不再超过 "
            f"{human_bytes(threshold_bytes)}（此后的增长视为游戏内新内容，而非启动）。")
    else:
        add("- 采样期间 RSS 持续增长，未出现平台期；请延长采样或确认已进入主菜单。")
    add("")

    add("## 2. 增长窗口（RSS）")
    add("")
    add("| 时间段 (s) | RSS 增长 |")
    add("| --- | ---: |")
    for start, end, delta in growth_windows(run.samples, 5.0):
        add(f"| {start:.1f} – {end:.1f} | {human_bytes(delta)} |")
    add("")

    jvm_samples = [s for s in run.samples if s.jvm and s.jvm.any()]
    if jvm_samples:
        add("## 3. JVM 构成（最后一次采样）")
        add("")
        last = jvm_samples[-1].jvm
        assert last is not None
        # committed 是虚拟预留，不能从 RSS 里减；用已用堆做近似，差额即 native/图形/线程栈上限。
        other = summary["last_rss"] - last.heap_used_bytes - last.metaspace_used_bytes \
            - last.code_cache_used_bytes
        other = max(0, other)
        add("| 区域 | 大小 | 说明 |")
        add("| --- | ---: | --- |")
        heap_max = last.heap_max_bytes or run.heap_max_bytes
        ceiling = human_bytes(heap_max) if heap_max else "未报告（用 `VM.flags -all` 的 MaxHeapSize 兜底）"
        add(f"| Heap committed | {human_bytes(last.heap_committed_bytes)} | "
            f"已用 {human_bytes(last.heap_used_bytes)}，上限 {ceiling} |")
        add(f"| Metaspace committed | {human_bytes(last.metaspace_committed_bytes)} | "
            f"其中 class space {human_bytes(last.class_space_used_bytes)} |")
        code_cache = human_bytes(last.code_cache_used_bytes) if last.code_cache_known \
            else "不可得（该 JVM 的 GC.heap_info 不含 code cache）"
        add(f"| Code cache | {code_cache} | JIT |")
        remainder = human_bytes(other) if other > 0 else "不可拆分（RSS ≤ 已用堆，口径差异）"
        add(f"| 其余（native / 线程栈 / 图形 / 映射） | {remainder} | "
            "RSS 减去已用堆与元空间的差值，含 LWJGL 与驱动分配 |")
        add("")
        add("> 这是近似拆分：committed 是虚拟预留、不等于驻留；线程栈与 direct buffer 未单独可见。"
            "需要精确 native 归因时加 `-XX:NativeMemoryTracking=summary` 再 `jcmd VM.native_memory`。")
        add("")

    if run.histogram:
        total = sum(e.bytes_ for e in run.histogram)
        add("## 4. 存活对象直方图（强制 GC 之后）")
        add("")
        add(f"- 统计对象总大小：{human_bytes(total)}（{run.histogram_reason}）")
        add("")
        grouped = aggregate(run.histogram, prefixes)
        if grouped:
            add("| 包 / 类前缀 | 实例数 | 字节 | 占直方图 |")
            add("| --- | ---: | ---: | ---: |")
            for label, instances, bytes_ in grouped:
                share = (bytes_ / total * 100) if total else 0
                add(f"| `{label}` | {instances:,} | {human_bytes(bytes_)} | {share:.1f}% |")
        else:
            add("（本次存活集里没有出现这些前缀的类。）")
        add("")
        add("| 最大的单个类 | 实例数 | 字节 |")
        add("| --- | ---: | ---: |")
        for entry in run.histogram[:15]:
            add(f"| `{entry.klass}` | {entry.instances:,} | {human_bytes(entry.bytes_)} |")
        add("")
        add("> 直方图在结束时触发一次 full GC，因此反映的是**存活集**，与结束时的 RSS 不可直接相加。")
        add("")

    if run.notes:
        add("## 5. 说明与跳过项")
        add("")
        for note in run.notes:
            add(f"- {note}")
        add("")

    add("## 6. 如何用这份报告判断“负优化”")
    add("")
    add("1. 比较两次运行（关闭 / 开启目标功能）的 **平台期时间** 与 **峰值 RSS**；只看任务管理器"
        "的瞬时值会把 GC 波动误当成差异。")
    add("2. 若 RSS 没降但 `Java heap used` 降了，说明省下的是堆，被 native / 图形占用掩盖；"
        "反之则要查 `com.kinetic` 前缀的直方图占比。")
    add("3. 启动变慢请看增长窗口表：某几秒内的陡增对应资源加载阶段；需要方法级归因时用 "
        "`--jfr` 生成 `startup.jfr`，再用 JMC 打开看 CPU/分配采样。")
    add("")
    return "\n".join(lines)


# ---------------------------------------------------------------------------------------------
# Main loop


def csv_writer(path: Path):
    handle = path.open("w", newline="", encoding="utf-8")
    writer = csv.writer(handle)
    writer.writerow(["timestamp_utc", "elapsed_seconds", "pid", "rss_bytes", "peak_rss_bytes",
                     "private_bytes", "swap_bytes", "threads", "heap_used_bytes",
                     "heap_committed_bytes", "heap_max_bytes", "metaspace_used_bytes",
                     "class_space_used_bytes", "code_cache_used_bytes"])
    return handle, writer


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", required=True, help="输出目录（不存在会创建）")
    parser.add_argument("--pid", type=int, help="已知进程 PID；省略则等待匹配进程出现")
    parser.add_argument("--match", action="append", default=None,
                        help="命令行匹配片段，可多次；默认匹配 Minecraft/Forge")
    parser.add_argument("--interval", type=float, default=1.0, help="OS 采样间隔秒")
    parser.add_argument("--jvm-interval", type=float, default=5.0, help="jcmd 采样间隔秒")
    parser.add_argument("--timeout", type=float, default=180.0,
                        help="自动等待进程出现的超时秒（超时后转为手动选择）")
    parser.add_argument("--stop-file", help="检测到该文件即停止（便于脚本化）")
    parser.add_argument("--no-enter", action="store_true", help="不监听回车，仅靠 Ctrl+C/进程退出")
    parser.add_argument("--manual", action="store_true",
                        help="启动时列出所有 Java 进程，手动选择（自动检测失败时用）")
    parser.add_argument("--auto-start", action="store_true",
                        help="选好进程后立即开始采样，不再等待开始回车")
    parser.add_argument("--histogram", dest="histogram", action="store_true", default=True)
    parser.add_argument("--no-histogram", dest="histogram", action="store_false")
    parser.add_argument("--jfr", action="store_true", help="用 jcmd 录制 CPU/分配采样到 startup.jfr")
    parser.add_argument("--prefix", action="append", default=None,
                        help="直方图按包聚合的前缀，可多次；默认含 com.kinetic")
    parser.add_argument("--plateau-mb", type=float, default=32.0,
                        help="判定启动平台期的 RSS 增长阈值（MiB）")
    args = parser.parse_args(argv)

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    prefixes = args.prefix or ["com.kinetic.", "us.hebi.quickbuf", "org.lwjgl",
                               "com.mojang.blaze3d", "net.minecraft."]
    patterns = tuple(args.match) if args.match else DEFAULT_MATCH
    threshold = int(args.plateau_mb * 1024 * 1024)

    jcmd = find_tool("jcmd")
    jps = find_tool("jps")
    notes: list[str] = []
    if not jcmd:
        notes.append("未找到 `jcmd`：跳过 Java 堆、元空间与直方图，只保留 OS 内存时间线。")
    if not jps and not jcmd:
        notes.append("未找到 `jps`/`jcmd`：进程发现退化为系统进程列表，可能较慢。")

    interactive = sys.stdin is not None and not args.no_enter
    candidate: dict | None = None
    if args.pid:
        image = process_image_path(args.pid)
        local_jcmd = jcmd_next_to(image) or jcmd
        candidate = {"pid": args.pid, "image": image or "?", "jcmd": local_jcmd,
                     "cmdline": command_line_of(local_jcmd, args.pid)}
        print(f"[profile] 附加到 PID {args.pid}")
    elif args.manual:
        if not interactive:
            print("[profile] --manual 需要交互终端", file=sys.stderr)
            return 2
        candidates = java_pid_candidates(jps)
        pid, candidate = ask_for_process(candidates, patterns)
    else:
        print("[profile] 等待游戏进程启动…（最多 %.0fs，超时可手动选择）" % args.timeout)
        try:
            pid, command_line = wait_for_process(jcmd, jps, patterns, args.timeout)
            image = process_image_path(pid)
            candidate = {"pid": pid, "image": image or "?", "jcmd": jcmd_next_to(image) or jcmd,
                         "cmdline": command_line}
        except TimeoutError as timeout:
            if not interactive:
                print(f"[profile] {timeout}", file=sys.stderr)
                print("[profile] 可改用 --manual 手动选择进程。", file=sys.stderr)
                return 2
            print(f"[profile] {timeout}")
            candidates = java_pid_candidates(jps)
            if not candidates:
                print("[profile] 现在还没有 Java 进程；请先启动游戏。", file=sys.stderr)
                return 2
            pid, candidate = ask_for_process(candidates, patterns)

    assert candidate is not None
    pid = candidate["pid"]
    command_line = candidate["cmdline"]
    jcmd = candidate["jcmd"] or jcmd
    print(f"[profile] 已选择 PID {pid}（{candidate['image']}）")
    print(f"[profile] {command_line[:200] or '(命令行不可用，仍可采样 OS 内存)'}")
    if not jcmd:
        notes.append("该进程旁边与 PATH 上都没有 `jcmd`：跳过堆/直方图，只采 OS 内存。")

    run = Run(pid=pid, command_line=command_line, started_at=time.time(), notes=notes)
    run.cores = os.cpu_count() or 0
    run.memory = system_memory()
    run.java_home = str(Path(jcmd).parent.parent) if jcmd else ""
    all_flags = ""
    if jcmd:
        version = run_tool(jcmd, str(pid), "VM.version", timeout=8) or ""
        run.jvm_version = " ".join(line.strip() for line in version.splitlines() if line.strip())
        all_flags = run_tool(jcmd, str(pid), "VM.flags", "-all", timeout=10) or ""
        flags = run_tool(jcmd, str(pid), "VM.flags", timeout=8) or all_flags
        if all_flags:
            match = re.search(r"MaxHeapSize\s*=\s*(\d+)", all_flags)
            if match:
                run.heap_max_bytes = int(match.group(1))
        if flags:
            run.jvm_flags = flags.strip()
        run.audit = audit_jvm(all_flags or run.jvm_flags, run.heap_max_bytes or 0,
                              run.cores, run.memory)

    stop = threading.Event()
    if interactive and not args.auto_start:
        try:
            input("\n[profile] 游戏进入主菜单后按回车开始采样（现在按也行）…\n")
        except EOFError:
            pass
    if interactive:
        def wait_enter() -> None:
            try:
                input("\n[profile] 主菜单就绪后按回车结束采样…\n")
            except EOFError:
                pass
            stop.set()

        threading.Thread(target=wait_enter, daemon=True).start()

    def handle_signal(_signum, _frame):
        stop.set()

    signal.signal(signal.SIGINT, handle_signal)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, handle_signal)

    reader = os_reader()
    csv_handle, writer = csv_writer(out / "memory-samples.csv")
    started = time.time()
    last_jvm = -1e9
    jfr_started = False
    if args.jfr and jcmd:
        started_ok = run_tool(jcmd, str(pid), "JFR.start",
                              "name=kinetic-startup", "settings=profile",
                              f"filename={out / 'startup.jfr'}", timeout=15)
        jfr_started = started_ok is not None
        if not jfr_started:
            notes.append("JFR.start 失败（可能已有录制或该 JDK 不支持），未生成 startup.jfr。")

    try:
        while not stop.is_set():
            elapsed = time.time() - started
            try:
                rss, peak, private, swap, threads = reader.sample(pid)
            except (ProcessLookupError, FileNotFoundError, OSError):
                notes.append(f"进程在 {elapsed:.1f}s 结束，采样停止。")
                break
            jvm_sample = None
            if jcmd and elapsed - last_jvm >= args.jvm_interval:
                last_jvm = elapsed
                info = run_tool(jcmd, str(pid), "GC.heap_info", timeout=10)
                if info:
                    jvm_sample = parse_heap_info(info)
                    jvm_sample.elapsed_seconds = elapsed
            stamp = datetime.now(timezone.utc).isoformat(timespec="seconds")
            sample = Sample(OsSample(stamp, elapsed, pid, rss, peak, private, swap, threads),
                            jvm_sample)
            run.samples.append(sample)
            writer.writerow([stamp, f"{elapsed:.3f}", pid, rss, peak, private, swap, threads,
                             jvm_sample.heap_used_bytes if jvm_sample else "",
                             jvm_sample.heap_committed_bytes if jvm_sample else "",
                             jvm_sample.heap_max_bytes if jvm_sample else "",
                             jvm_sample.metaspace_used_bytes if jvm_sample else "",
                             jvm_sample.class_space_used_bytes if jvm_sample else "",
                             jvm_sample.code_cache_used_bytes if jvm_sample else ""])
            csv_handle.flush()
            if args.stop_file and Path(args.stop_file).exists():
                stop.set()
            time.sleep(max(0.2, args.interval))
    finally:
        csv_handle.close()
        reader.close()

    if args.histogram and jcmd and run.samples:
        # Run after the final OS sample so the GC does not distort the timeline.
        histogram = run_tool(jcmd, str(pid), "GC.class_histogram", timeout=120)
        if histogram:
            run.histogram = parse_histogram(histogram)
            run.histogram_reason = "结束时的存活对象"
        else:
            notes.append("GC.class_histogram 失败，未包含对象直方图。")
    if jfr_started and jcmd:
        run_tool(jcmd, str(pid), "JFR.stop", "name=kinetic-startup", timeout=20)

    if not run.samples:
        print("[profile] 没有采样数据，未生成报告。", file=sys.stderr)
        return 1
    summary = summarize(run, threshold)
    report = format_report(run, summary, prefixes, threshold)
    (out / "report.md").write_text(report, encoding="utf-8")
    payload = {
        "summary": summary,
        "command_line": run.command_line,
        "jvm_flags": run.jvm_flags,
        "prefixes": prefixes,
        "notes": run.notes,
        "histogram_top": [asdict(e) for e in run.histogram[:50]],
    }
    (out / "report.json").write_text(json.dumps(payload, ensure_ascii=False, indent=2),
                                     encoding="utf-8")
    print(f"[profile] 已写出 {out / 'report.md'}")
    print(f"[profile] 已写出 {out / 'memory-samples.csv'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
