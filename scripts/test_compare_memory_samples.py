import csv
import importlib.util
import io
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from pathlib import Path


SCRIPT = Path(__file__).with_name("compare-memory-samples.py")
SPEC = importlib.util.spec_from_file_location("compare_memory_samples", SCRIPT)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


LINUX_HEADER = "timestamp,elapsed_seconds,pid,rss_kb,rss_peak_kb,private_kb,swap_kb\n"
WINDOWS_HEADER = (
    "timestamp_utc,elapsed_seconds,pid,working_set_bytes,"
    "peak_working_set_bytes,private_bytes,paged_bytes\n"
)
POWERSHELL_SAMPLER = Path(__file__).with_name("sample-process-memory.ps1")


class PowerShellSamplerContractTest(unittest.TestCase):
    def test_windows_sampler_preserves_csv_and_exit_contract(self):
        source = POWERSHELL_SAMPLER.read_text(encoding="utf-8")
        self.assertIn(WINDOWS_HEADER.strip(), source)
        self.assertIn("[System.IO.FileMode]::CreateNew", source)
        self.assertIn("[System.IO.FileShare]::Read", source)
        self.assertEqual(source.count("CultureInfo]::InvariantCulture"), 5)
        for exception in (
            "System.ArgumentException",
            "System.InvalidOperationException",
            "System.ComponentModel.Win32Exception",
        ):
            self.assertIn(f"catch [{exception}]", source)
        sample_start = source.index("$sample = [pscustomobject]@{")
        catch_start = source.index("catch [System.ArgumentException]", sample_start)
        write_start = source.index("$writer.WriteLine(('", catch_start)
        self.assertLess(sample_start, catch_start)
        self.assertLess(catch_start, write_start)
        self.assertIn("finally {\n    try {\n        $writer.Dispose()\n    }\n    finally {\n        $process.Dispose()", source)


class CompareMemorySamplesTest(unittest.TestCase):
    def write(self, root, name, content, bom=False):
        path = root / name
        encoding = "utf-8-sig" if bom else "utf-8"
        path.write_text(content, encoding=encoding, newline="")
        return path

    def test_linux_schema_and_na_private_are_valid(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            content = LINUX_HEADER + "x,0,1,1024,2048,NA,0\n"
            path = self.write(root, "linux.csv", content)
            self.assertEqual(MODULE.read_rows(path)[0]["rss_kb"], "1024")
            self.assertIsNone(MODULE.number(MODULE.read_rows(path)[0], "private_kb", allow_na=True))
            _, _, summary = MODULE.summarize("linux", path)
            self.assertEqual(summary["private_coverage_percent"], 0.0)

    def test_windows_bom_schema_is_valid(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            content = WINDOWS_HEADER + '"x",0,1,1048576,2097152,NA,0\n'
            path = self.write(root, "windows.csv", content, bom=True)
            self.assertEqual(set(MODULE.read_rows(path)[0]), set(MODULE.WINDOWS_COLUMNS))
            _, _, summary = MODULE.summarize("windows", path)
            self.assertEqual(summary["private_coverage_percent"], 0.0)

    def test_rejects_malformed_rows_and_mixed_or_unequal_inputs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            good = self.write(root, "good.csv", LINUX_HEADER
                              + "x,0,1,1024,2048,512,0\n"
                              + "y,1,1,1536,2048,512,0\n")
            short = self.write(root, "short.csv", LINUX_HEADER + "x,0,1,1024,2048,512,0\n")
            bad = self.write(root, "bad.csv", LINUX_HEADER
                             + "x,0,1,-1,2048,512,0\n"
                             + "y,1,1,1536,2048,512,0\n")
            windows = self.write(root, "windows.csv", WINDOWS_HEADER
                                 + '"x",0,1,1024,2048,512,0\n'
                                 + '"y",1,1,1536,2048,512,0\n')
            mixed_pids = self.write(root, "mixed-pids.csv", LINUX_HEADER
                                    + "x,0,1,1024,2048,512,0\n"
                                    + "y,1,2,1536,2048,512,0\n")
            with self.assertRaises(ValueError):
                MODULE.compare(good, short)
            with self.assertRaises(ValueError):
                MODULE.compare(good, bad)
            with self.assertRaises(ValueError):
                MODULE.compare(good, windows)
            with self.assertRaises(ValueError):
                MODULE.compare(mixed_pids, mixed_pids)
            different_process = self.write(root, "different-process.csv", LINUX_HEADER
                                           + "x,0,99,1024,2048,512,0\n"
                                           + "y,1,99,1536,2048,512,0\n")
            MODULE.compare(good, different_process)

    def test_rejects_nonfinite_values_bad_pid_and_wrong_row_width(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, row in (
                ("nan.csv", "x,0,1,nan,2048,512,0\n"),
                ("infinity.csv", "x,0,1,inf,2048,512,0\n"),
                ("bad-pid.csv", "x,0,pid,1024,2048,512,0\n"),
                ("extra.csv", "x,0,1,1024,2048,512,0,unexpected\n"),
                ("duplicate-header.csv", "timestamp,elapsed_seconds,pid,rss_kb,rss_kb,private_kb,swap_kb\n"),
                ("empty-timestamp.csv", ",0,1,1024,2048,512,0\n"),
                ("bad-swap.csv", "x,0,1,1024,2048,512,bad\n"),
            ):
                path = self.write(root, name, LINUX_HEADER + row)
                with self.assertRaises(ValueError):
                    MODULE.compare(path, path)
            bad_paged = self.write(
                root, "bad-paged.csv",
                WINDOWS_HEADER + '"x",0,1,1024,2048,512,not-a-number\n', bom=True)
            with self.assertRaises(ValueError):
                MODULE.compare(bad_paged, bad_paged)

    def test_rejects_nonmonotonic_or_mismatched_time_windows(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            nonmonotonic = self.write(root, "nonmonotonic.csv", LINUX_HEADER
                                     + "x,1,1,1024,2048,512,0\n"
                                     + "y,0,1,1536,2048,512,0\n")
            normal = self.write(root, "normal.csv", LINUX_HEADER
                                + "x,0,1,1024,2048,512,0\n"
                                + "y,1,1,1536,2048,512,0\n")
            long_window = self.write(root, "long-window.csv", LINUX_HEADER
                                     + "x,0,1,1024,2048,512,0\n"
                                     + "y,4,1,1536,2048,512,0\n")
            with self.assertRaises(ValueError):
                MODULE.compare(nonmonotonic, normal)
            with self.assertRaises(ValueError):
                MODULE.compare(normal, long_window)

    def test_warns_when_private_coverage_differs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            off = self.write(root, "off.csv", LINUX_HEADER
                             + "x,0,1,1024,2048,512,0\n"
                             + "y,1,1,1536,2048,512,0\n")
            on = self.write(root, "on.csv", LINUX_HEADER
                            + "x,0,1,1024,2048,NA,0\n"
                            + "y,1,1,1536,2048,NA,0\n")
            output = io.StringIO()
            with mock.patch("sys.stdout", output):
                MODULE.compare(off, on)
            rendered = output.getvalue()
            warning = "warning: off/on private memory coverage differs"
            self.assertIn(warning, rendered)
            self.assertLess(rendered.index(warning), rendered.index("private_mb:"))
            self.assertEqual(rendered.count("rss_or_working_set_mb:"), 2)
            self.assertGreater(rendered.index("rss_or_working_set_mb:"), rendered.index(warning))

    def test_cli_emits_no_partial_summary_on_mismatch(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            off = self.write(root, "off.csv", LINUX_HEADER + "x,0,1,1024,2048,512,0\n")
            on = self.write(root, "on.csv", LINUX_HEADER + "x,0,1,1024,2048,512,0\n"
                            + "y,1,1,1536,2048,512,0\n")
            result = subprocess.run(
                [sys.executable, str(SCRIPT), str(off), str(on)],
                capture_output=True, text=True, check=False)
            self.assertEqual(result.returncode, 1)
            self.assertEqual(result.stdout, "")
            self.assertIn("different row counts", result.stderr)

    def test_cli_reports_usage_for_wrong_arity(self):
        self.assertEqual(MODULE.main([]), 2)


if __name__ == "__main__":
    unittest.main()
