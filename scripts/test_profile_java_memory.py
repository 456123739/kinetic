#!/usr/bin/env python3
"""Unit and smoke tests for scripts/profile-java-memory.py."""

import importlib.util
import json
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts" / "profile-java-memory.py"

spec = importlib.util.spec_from_file_location("profile_java_memory", SCRIPT)
profiler = importlib.util.module_from_spec(spec)
# dataclasses resolves the defining module through sys.modules during class creation.
sys.modules[spec.name] = profiler
spec.loader.exec_module(profiler)


G1_HEAP_INFO = """ garbage-first heap   total 4194304K, used 524288K [0x0000000700000000, 0x0000000800000000)
  region size 2048K, 128 young (262144K), 4 survivors (8192K)
 Metaspace       used 123456K, committed 130000K, reserved 1056768K
  class space    used 12345K, committed 14000K, reserved 1048576K
"""

HISTOGRAM = """ num     #instances         #bytes  class name (module)
-------------------------------------------------------
   1:          1234        9876543  [B (java.base@17.0.2)
   2:           500        1234567  com.kinetic.client.entity.CustomPlayerEntity (app)
   3:           120         654321  com.kinetic.model.resource.client.AnimationStore (app)
   4:            40         120000  us.hebi.quickbuf.RepeatedByte (app)
   5:            10          90000  com.mojang.blaze3d.platform.NativeImage (minecraft)
"""


def sample(elapsed, rss, heap=0):
    os_sample = profiler.OsSample("t", elapsed, 42, rss, rss, rss, 0, 0)
    jvm = profiler.JvmSample(elapsed_seconds=elapsed, heap_used_bytes=heap) if heap else None
    return profiler.Sample(os_sample, jvm)


class HeapInfoParsingTest(unittest.TestCase):
    def test_parses_g1_heap_metaspace_and_class_space(self):
        parsed = profiler.parse_heap_info(G1_HEAP_INFO)
        self.assertEqual(4 * 1024 * 1024 * 1024, parsed.heap_committed_bytes)
        self.assertEqual(512 * 1024 * 1024, parsed.heap_used_bytes)
        self.assertEqual(123456 * 1024, parsed.metaspace_used_bytes)
        self.assertEqual(12345 * 1024, parsed.class_space_used_bytes)

    def test_unknown_output_yields_zeroes_instead_of_crashing(self):
        parsed = profiler.parse_heap_info("OpenJDK 64-Bit Server VM warning: ...")
        self.assertEqual(0, parsed.heap_used_bytes)
        self.assertFalse(parsed.any())


ZGC_HEAP_INFO = """ZHeap           used 6457M, capacity 8192M, max capacity 8192M
Metaspace       used 123456K, committed 130000K, reserved 1056768K
  class space    used 12345K, committed 14000K, reserved 1048576K
"""


class ZgcHeapInfoTest(unittest.TestCase):
    def test_parses_zgc_heap_with_units(self):
        parsed = profiler.parse_heap_info(ZGC_HEAP_INFO)
        self.assertEqual(6457 * 1024 ** 2, parsed.heap_used_bytes)
        self.assertEqual(8192 * 1024 ** 2, parsed.heap_committed_bytes)
        self.assertEqual(8192 * 1024 ** 2, parsed.heap_max_bytes)
        self.assertEqual(123456 * 1024, parsed.metaspace_used_bytes)

    def test_unknown_heap_printouts_stay_zero(self):
        parsed = profiler.parse_heap_info("something else entirely")
        self.assertEqual(0, parsed.heap_used_bytes)


class JvmAuditTest(unittest.TestCase):
    GRAAL = ("-XX:+UseZGC -XX:+AlwaysPreTouch -XX:+UseJVMCICompiler "
             "-XX:ReservedCodeCacheSize=400M")

    def test_flags_are_detected_in_both_print_forms(self):
        self.assertTrue(profiler.flag_enabled("-XX:+AlwaysPreTouch", "AlwaysPreTouch"))
        self.assertTrue(profiler.flag_enabled("bool UseZGC = true", "UseZGC"))
        self.assertFalse(profiler.flag_enabled("bool UseZGC = false", "UseZGC"))

    def test_always_pretouch_with_big_heap_is_flagged(self):
        findings = profiler.audit_jvm(self.GRAAL, 8 * 1024 ** 3, 4,
                                      {"total": 16 * 1024 ** 3, "commit_available": 1 * 1024 ** 3})
        text = " ".join(message for _level, message in findings)
        self.assertIn("AlwaysPreTouch", text)
        self.assertIn("ZGC", text)
        self.assertIn("JVMCI", text)
        self.assertIn("提交可用量", text)
        self.assertTrue(all(level in ("警告", "建议") for level, _m in findings))

    def test_clean_config_produces_no_findings(self):
        findings = profiler.audit_jvm("-XX:+UseG1GC", 4 * 1024 ** 3, 8,
                                      {"total": 32 * 1024 ** 3,
                                       "commit_available": 8 * 1024 ** 3})
        self.assertEqual([], findings)


class HistogramTest(unittest.TestCase):
    def test_parses_and_sorts_by_bytes(self):
        entries = profiler.parse_histogram(HISTOGRAM)
        self.assertEqual(5, len(entries))
        self.assertEqual("[B", entries[0].klass)
        self.assertEqual(9876543, entries[0].bytes_)

    def test_aggregates_by_package_prefix(self):
        entries = profiler.parse_histogram(HISTOGRAM)
        grouped = dict((label, (instances, bytes_)) for label, instances, bytes_ in
                       profiler.aggregate(entries, ["com.kinetic.", "us.hebi.quickbuf"]))
        self.assertEqual((620, 1234567 + 654321), grouped["com.kinetic."])
        self.assertEqual((40, 120000), grouped["us.hebi.quickbuf"])

    def test_missing_prefix_is_omitted(self):
        entries = profiler.parse_histogram(HISTOGRAM)
        labels = [label for label, _i, _b in profiler.aggregate(entries, ["does.not.exist."])]
        self.assertEqual([], labels)


class PlateauTest(unittest.TestCase):
    def test_finds_the_point_after_which_rss_is_stable(self):
        samples = [sample(0, 100), sample(1, 300), sample(2, 510), sample(3, 520),
                   sample(4, 521), sample(5, 522)]
        index = profiler.plateau_index(samples, threshold_bytes=10)
        self.assertEqual(3, index)

    def test_returns_none_when_still_growing(self):
        samples = [sample(i, 100 + i * 100) for i in range(6)]
        # The trailing sample has nothing after it; a real plateau needs a flat stretch.
        self.assertIsNone(profiler.plateau_index(samples, threshold_bytes=10))
        self.assertIsNone(profiler.plateau_index(samples, threshold_bytes=10, min_flat_samples=2))

    def test_needs_at_least_three_samples(self):
        self.assertIsNone(profiler.plateau_index([sample(0, 1), sample(1, 2)], 10))

    def test_growth_windows_bucket_by_time(self):
        samples = [sample(i, 1000 + i) for i in range(11)]
        windows = profiler.growth_windows(samples, 5.0)
        self.assertTrue(windows)
        self.assertEqual(5, windows[0][2])


class ReportTest(unittest.TestCase):
    def make_run(self):
        run = profiler.Run(pid=42, command_line="java ... net.minecraft.client.main.Main",
                           started_at=time.time())
        for i in range(6):
            run.samples.append(sample(i, 1000 + i * 100, heap=500 + i * 10))
        run.histogram = profiler.parse_histogram(HISTOGRAM)
        run.histogram_reason = "test"
        return run

    def test_summary_reports_peak_and_plateau(self):
        run = self.make_run()
        summary = profiler.summarize(run, threshold_bytes=200)
        self.assertEqual(6, summary["samples"])
        self.assertEqual(1500, summary["peak_rss"])
        self.assertEqual(1000, summary["first_rss"])
        self.assertEqual(550, summary["heap_last"])
        self.assertIsNotNone(summary["plateau_seconds"])

    def test_report_starts_with_environment_and_audit(self):
        run = self.make_run()
        run.cores = 4
        run.memory = {"total": 16 * 1024 ** 3, "available": 4 * 1024 ** 3,
                      "commit_total": 24 * 1024 ** 3, "commit_available": 1 * 1024 ** 3}
        run.heap_max_bytes = 8 * 1024 ** 3
        run.jvm_version = "GraalVM 25.1.3 Java 25"
        run.audit = profiler.audit_jvm("-XX:+AlwaysPreTouch -XX:+UseZGC", 8 * 1024 ** 3, 4,
                                       run.memory)
        summary = profiler.summarize(run, threshold_bytes=200)
        report = profiler.format_report(run, summary, ["com.kinetic."], 200)
        self.assertIn("## 0. 运行环境与 JVM 体检", report)
        self.assertIn("GraalVM 25.1.3", report)
        self.assertIn("AlwaysPreTouch", report)
        self.assertLess(report.index("## 0."), report.index("## 1. 总体"))

    def test_report_contains_attribution_sections(self):
        run = self.make_run()
        summary = profiler.summarize(run, threshold_bytes=200)
        report = profiler.format_report(run, summary, ["com.kinetic."], 200)
        self.assertIn("# 启动内存与归因报告", report)
        self.assertIn("com.kinetic.", report)
        self.assertIn("启动平台期", report)
        self.assertIn("Java heap used", report)


class ManualSelectionTest(unittest.TestCase):
    CANDIDATES = [
        {"pid": 111, "image": "C:/jdk17/bin/java.exe", "cmdline": "gradle", "jcmd": None},
        {"pid": 222, "image": "C:/graalvm/bin/java.exe", "cmdline": "--gameDir run", "jcmd": "x"},
    ]

    def test_accepts_list_index_or_raw_pid(self):
        self.assertEqual(222, profiler.parse_selection("2", self.CANDIDATES))
        self.assertEqual(111, profiler.parse_selection("111", self.CANDIDATES))
        self.assertIsNone(profiler.parse_selection("", self.CANDIDATES))
        self.assertIsNone(profiler.parse_selection("9", self.CANDIDATES))
        self.assertIsNone(profiler.parse_selection("junk", self.CANDIDATES))

    def test_matches_game_by_command_line(self):
        self.assertTrue(profiler.looks_like_game(self.CANDIDATES[1], ("--gamedir",)))
        self.assertFalse(profiler.looks_like_game(self.CANDIDATES[0], ("--gamedir",)))

    def test_prefers_jcmd_shipped_next_to_the_java_launcher(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            java = Path(tmp) / "bin" / ("java.exe" if sys.platform == "win32" else "java")
            java.parent.mkdir(parents=True)
            java.write_text("", encoding="utf-8")
            self.assertIsNone(profiler.jcmd_next_to(str(java)))
            jcmd = java.parent / ("jcmd.exe" if sys.platform == "win32" else "jcmd")
            jcmd.write_text("", encoding="utf-8")
            self.assertEqual(str(jcmd), profiler.jcmd_next_to(str(java)))


class SmokeTest(unittest.TestCase):
    """Runs the real sampler against a throw-away Python process (OS path only)."""

    @unittest.skipIf(sys.platform == "win32", "smoke test uses a POSIX child process")
    def test_end_to_end_writes_csv_and_report(self):
        child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(6)"])
        try:
            with tempfile.TemporaryDirectory() as tmp:
                out = Path(tmp) / "run"
                stop_file = Path(tmp) / "stop"
                process = subprocess.Popen(
                    [sys.executable, str(SCRIPT), "--pid", str(child.pid), "--out", str(out),
                     "--interval", "0.2", "--jvm-interval", "60", "--no-enter",
                     "--no-histogram", "--stop-file", str(stop_file)],
                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
                time.sleep(1.5)
                stop_file.write_text("stop", encoding="utf-8")
                stdout, stderr = process.communicate(timeout=30)
                self.assertEqual(0, process.returncode, stderr)
                report = (out / "report.md").read_text(encoding="utf-8")
                self.assertIn("启动内存与归因报告", report)
                rows = (out / "memory-samples.csv").read_text(encoding="utf-8").splitlines()
                self.assertGreaterEqual(len(rows), 3)
                payload = json.loads((out / "report.json").read_text(encoding="utf-8"))
                self.assertEqual(child.pid, payload["summary"]["pid"])
                self.assertGreater(payload["summary"]["samples"], 0)
        finally:
            child.terminate()
            child.wait(timeout=10)


if __name__ == "__main__":
    unittest.main()
